package `in`.pratik.smartexpenses.data

// ─────────────────────────────────────────────────────────────────────────────
// TransactionRepository.kt
//
// Single source of truth. UI, SmsReceiver, NotificationActionReceiver,
// InboxBackfillWorker, and WidgetUpdater all coordinate through here.
// ─────────────────────────────────────────────────────────────────────────────

import `in`.pratik.smartexpenses.engine.*
import `in`.pratik.smartexpenses.widget.WidgetUpdater
import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

data class IngestOutcome(val action: DedupeAction, val transaction: TransactionEntity? = null)
data class ReviewExtras(val unassigned: List<UnassignedAlertEntity>, val dismissedGapKeys: Set<String>)
enum class EmailCardNumberRole { PRIMARY, PRIMARY_EMAIL, ADD_ON, UNKNOWN }

private fun TransactionEntity.asDedupe() = DedupeTransaction(
    id = id, card = card, account = card, amount = amount, date = date.toLocalDate(), merchant = merchant,
    avl = avl, outstanding = outstanding, holder = holder, time = time, arrivedAt = arrivedAt,
    source = sources.split('|').firstOrNull { it.isNotBlank() } ?: if (reviewStatus == "EMAIL_IMPORTED") "email" else "sms",
    sources = sources.split('|').filter { it.isNotBlank() }, category = category, channel = channel,
    guessed = guessed, recheckCategory = recheckCategory,
)

@Singleton
class TransactionRepository @Inject constructor(
    private val database: AppDatabase,
    private val dao: TransactionDao,
    private val configStore: ConfigStore,
    private val widgetUpdater: WidgetUpdater,
) {

    // ── Streams ───────────────────────────────────────────────────────────────

    val allTransactions: Flow<List<Transaction>> = dao.allTransactions().map { it.map { e -> e.toDomain() } }
    val unconfirmed:     Flow<List<Transaction>> = dao.unconfirmed().map    { it.map { e -> e.toDomain() } }
    val pendingAlerts:   Flow<List<TransactionAlert>> = dao.pendingAlerts().map { it.map { e -> e.toDomain() } }
    val allBills:        Flow<List<CardBill>> = dao.allBills().map { it.map { e -> e.toDomain() } }
    val unassignedAlerts: Flow<List<UnassignedAlertEntity>> = dao.unassignedAlerts()
    val reviewExtras: Flow<ReviewExtras> = combine(dao.unassignedAlerts(), dao.dismissedGaps()) { unassigned, dismissed ->
        ReviewExtras(unassigned, dismissed.map { it.key }.toSet())
    }

    suspend fun currentConfig(): AppConfig = configStore.config()

    suspend fun emailCardNumberRole(last4: String): EmailCardNumberRole {
        val cfg = configStore.config()
        val cardKey = resolveCardKey(last4, cfg) ?: return EmailCardNumberRole.UNKNOWN
        return when {
            isAddonCardNumber(last4, cardKey, cfg) -> EmailCardNumberRole.ADD_ON
            allowsPrimaryEmail(cardKey, cfg) -> EmailCardNumberRole.PRIMARY_EMAIL
            else -> EmailCardNumberRole.PRIMARY
        }
    }

    private fun resolveCardKey(last4: String, cfg: AppConfig): String? =
        // Check built-in cards (primary + add-on last4s)
        cardByLast4(last4)?.id?.name
            // Check custom cards by primary last4
            ?: cfg.customCards.firstOrNull { it.last4 == last4 }?.id
            // Check custom cards by add-on last4 — spend on add-on aggregates to primary
            ?: cfg.customCards.firstOrNull { it.addonLast4s.contains(last4) }?.id
            ?: cfg.cardNumberAssignments[last4]

    private fun primaryLast4(cardKey: String, cfg: AppConfig): String? {
        val builtIn = runCatching { cardById(CardId.valueOf(cardKey)) }.getOrNull()
        return builtIn?.last4 ?: cfg.customCards.firstOrNull { it.id == cardKey }?.last4
    }

    private fun isAddonCardNumber(last4: String, cardKey: String, cfg: AppConfig): Boolean =
        last4 != primaryLast4(cardKey, cfg) && resolveCardKey(last4, cfg) == cardKey

    private fun allowsPrimaryEmail(cardKey: String, cfg: AppConfig): Boolean =
        cfg.customCards.any { it.id == cardKey && it.emailSyncPrimary }

    // ── Insert spend ──────────────────────────────────────────────────────────

    suspend fun ingest(alert: IncomingAlert, allowPreviouslySeen: Boolean = false, triggerWidgetRefresh: Boolean = true): IngestOutcome? {
        val cfg = configStore.config()
        val cardKey = resolveCardKey(alert.last4, cfg) ?: return null
        val isEmail = alert.source.equals("email", ignoreCase = true)
        if (isEmail && !isAddonCardNumber(alert.last4, cardKey, cfg) && !allowsPrimaryEmail(cardKey, cfg)) return null
        if (alert.messageId.isBlank()) return null
        val entity = TransactionEntity(
            id = UUID.randomUUID().toString(), card = cardKey, amount = alert.amount,
            date = alert.date.toIso(), time = alert.time, merchant = alert.merchant,
            category = alert.category.name, channel = alert.channel.name, guessed = alert.guessed,
            reviewStatus = "", avl = alert.avl, outstanding = alert.outstanding, holder = alert.holder,
            sources = alert.source, status = "ACTIVE", arrivedAt = alert.arrivedAt,
            fuelPaymentMode = alert.fuelPaymentMode.name,
        )
        val outcome = withSerializedIngest { database.withTransaction {
            if (isEmail && !allowPreviouslySeen && dao.hasImportedEmail(alert.messageId)) {
                return@withTransaction IngestOutcome(DedupeAction.SKIP)
            }
            val existing = dao.forDedupeWindow(cardKey, alert.date.minusDays(1).toIso(), alert.date.plusDays(1).toIso())
            val candidate = entity.asDedupe().copy(messageId = alert.messageId)
            val decision = decide(existing.map { it.asDedupe() }, candidate)
            val result = when (decision.action) {
                DedupeAction.SKIP -> IngestOutcome(DedupeAction.SKIP)
                DedupeAction.MERGE -> {
                    val old = existing.first { it.id == decision.match!!.id }
                    val merged = mergeTx(old.asDedupe(), candidate)
                    if (alert.source.equals("sms", ignoreCase = true) && entity.arrivedAt != null) {
                        existing.filter { duplicate ->
                            duplicate.id != old.id &&
                                duplicate.arrivedAt == entity.arrivedAt &&
                                duplicate.merchant.equals(entity.merchant, ignoreCase = true) &&
                                duplicate.sources.split("|").any { it.equals("sms", ignoreCase = true) } &&
                                isLegacyDatePrefixedClock(duplicate.time, alert.date, alert.time)
                        }.forEach { dao.delete(it.id) }
                    }
                    val updated = old.copy(
                        merchant = merged.merchant,
                        holder = merged.holder ?: old.holder, avl = merged.avl ?: old.avl,
                        outstanding = merged.outstanding ?: old.outstanding, time = merged.time,
                        sources = merged.sources.joinToString("|"), arrivedAt = old.arrivedAt ?: entity.arrivedAt,
                        recheckCategory = merged.recheckCategory,
                        category = if (alert.source == "manual") entity.category else old.category,
                        channel = if (alert.source == "manual") entity.channel else old.channel,
                        guessed = if (alert.source == "manual") entity.guessed else old.guessed,
                        fuelPaymentMode = if (alert.fuelPaymentMode != FuelPaymentMode.UNKNOWN) {
                            alert.fuelPaymentMode.name
                        } else old.fuelPaymentMode,
                    )
                    dao.update(updated)
                    IngestOutcome(DedupeAction.MERGE, updated)
                }
                DedupeAction.HOLD -> {
                    val held = entity.copy(status = "HELD", heldMatchId = decision.match?.id, reviewStatus = "EMAIL_DUPLICATE")
                    val inserted = dao.insert(held)
                    IngestOutcome(if (inserted == -1L) DedupeAction.SKIP else DedupeAction.HOLD, held.takeIf { inserted != -1L })
                }
                DedupeAction.INSERT -> {
                    val inserted = dao.insert(entity.copy(status = "ACTIVE"))
                    IngestOutcome(if (inserted == -1L) DedupeAction.SKIP else DedupeAction.INSERT, entity.takeIf { inserted != -1L })
                }
            }
            if (isEmail) dao.markEmailImported(EmailImportEntity(alert.messageId))
            result
        } }
        if (outcome.transaction != null && triggerWidgetRefresh) widgetUpdater.refreshAll()
        return outcome
    }

    suspend fun insertFromSms(
        last4: String,
        merchant: String,
        amount: Double,
        date: LocalDate,
        time: String,
        triggerWidgetRefresh: Boolean = true,
        eventKey: String? = null,
        sender: String = "",
        arrivedAt: String? = null,
        avl: Double? = null,
        fuelPaymentMode: FuelPaymentMode = FuelPaymentMode.UNKNOWN,
    ): Transaction? {
        val cfg = configStore.config()
        val cardKey = resolveCardKey(last4, cfg) ?: return null
        val memory = configStore.merchantMemory()
        val (category, guessed) = guessCategory(merchant, memory)
        val channel = defaultChannel(cardKey, category)
        val key = eventKey ?: "sms:" + sha256("$sender|${date.toIso()}|$time|$amount|$merchant")
        val outcome = ingest(IncomingAlert(
            messageId = key, last4 = last4, card = cardKey, merchant = merchant, amount = amount,
            date = date, time = time, avl = avl, holder = if (isAddonCardNumber(last4, cardKey, cfg)) "add-on" else "primary",
            arrivedAt = arrivedAt, source = "sms", category = category, channel = channel, guessed = guessed,
            fuelPaymentMode = fuelPaymentMode,
        ), triggerWidgetRefresh = triggerWidgetRefresh) ?: return null
        return outcome.transaction?.toDomain()
    }

    /** Imports one Gmail alert. Gmail message IDs and matching SMS/manual rows are never inserted twice. */
    suspend fun insertFromEmail(
        messageId: String,
        last4: String,
        merchant: String,
        amount: Double,
        date: LocalDate,
        arrivalTime: String,
        time: String = "",
        avl: Double? = null,
        outstanding: Double? = null,
        holder: String? = null,
    ): IngestOutcome? {
        val cfg = configStore.config()
        val cardKey = resolveCardKey(last4, cfg) ?: return null
        val memory = configStore.merchantMemory()
        val (category, guessed) = guessCategory(merchant, memory)
        return ingest(IncomingAlert(
            messageId = messageId, last4 = last4, card = cardKey, merchant = merchant.trim(), amount = amount,
            date = date, time = time.takeIf(::isValidClockTime).orEmpty(), avl = avl, outstanding = outstanding,
            holder = when {
                isAddonCardNumber(last4, cardKey, cfg) -> "add-on"
                allowsPrimaryEmail(cardKey, cfg) -> "email-primary"
                else -> holder
            },
            arrivedAt = arrivalTime, source = "email", category = category,
            channel = defaultChannel(cardKey, category), guessed = guessed,
        ))
    }

    suspend fun saveUnassignedAlert(alert: UnassignedAlertEntity) = database.withTransaction {
        dao.addUnassignedAlert(alert)
        dao.markEmailImported(EmailImportEntity(alert.messageId))
    }

    suspend fun currentSpendGaps(): List<SpendGap> {
        val dismissed = dao.allDismissedGaps().map { it.key }.toSet()
        return findGaps(
            dao.all().asSequence().filter { it.status == "ACTIVE" && it.avl != null && it.arrivedAt != null }
                .map { it.asDedupe() }.toList(),
        ).filterNot { it.key in dismissed }
    }

    suspend fun scanLegacyDuplicatesOnce() {
        if (configStore.legacyDedupeScanDone()) return
        val changed = database.withTransaction {
            val rows = dao.all().sortedWith(compareBy<TransactionEntity> { it.date }.thenBy { it.time }.thenBy { it.id })
            val prior = mutableListOf<TransactionEntity>()
            var held = 0
            rows.forEach { row ->
                if (row.status == "ACTIVE" && row.reviewStatus !in setOf("EMAIL_DUPLICATE", "SMS_DUPLICATE", "MANUAL_DUPLICATE")) {
                    val date = row.date.toLocalDate()
                    val candidates = prior.filter { it.card == row.card && kotlin.math.abs(java.time.temporal.ChronoUnit.DAYS.between(it.date.toLocalDate(), date)) <= 1 }
                    val decision = decide(candidates.map { it.asDedupe() }, row.asDedupe())
                    if (decision.action == DedupeAction.MERGE || decision.action == DedupeAction.HOLD) {
                        val partnerId = decision.match?.id
                        if (partnerId != null) {
                            dao.update(row.copy(status = "HELD", reviewStatus = "EMAIL_DUPLICATE", heldMatchId = partnerId))
                            held++
                        }
                    }
                }
                prior += row
            }
            held
        }
        configStore.markLegacyDedupeScanDone()
        if (changed > 0) widgetUpdater.refreshAll()
    }

    suspend fun resolveHeldSamePurchase(heldId: String) = database.withTransaction {
        val held = dao.transactionById(heldId) ?: return@withTransaction
        val match = held.heldMatchId?.let { dao.transactionById(it) } ?: return@withTransaction
        val merged = mergeTx(match.asDedupe(), held.asDedupe())
        dao.update(match.copy(
            merchant = merged.merchant, holder = merged.holder ?: match.holder,
            avl = merged.avl ?: match.avl, outstanding = merged.outstanding ?: match.outstanding,
            sources = merged.sources.joinToString("|"), arrivedAt = match.arrivedAt ?: held.arrivedAt,
            recheckCategory = merged.recheckCategory,
        ))
        dao.delete(heldId)
    }.also { widgetUpdater.refreshAll() }

    suspend fun resolveHeldAsSeparate(heldId: String) {
        val held = dao.transactionById(heldId) ?: return
        dao.update(held.copy(status = "ACTIVE", reviewStatus = "RESOLVED", heldMatchId = null))
        widgetUpdater.refreshAll()
    }

    suspend fun resolveHeldDeleteMine(heldId: String) = database.withTransaction {
        val held = dao.transactionById(heldId) ?: return@withTransaction
        val partner = held.heldMatchId?.let { dao.transactionById(it) }
        if (partner != null && partner.sources.split('|').any { it.equals("manual", true) }) dao.delete(partner.id)
        dao.update(held.copy(status = "ACTIVE", reviewStatus = "RESOLVED", heldMatchId = null))
    }.also { widgetUpdater.refreshAll() }

    suspend fun dismissGap(key: String) { dao.dismissGap(DismissedGapEntity(key)) }

    suspend fun assignUnassignedAlert(messageId: String, targetCardId: String) {
        val alert = dao.allUnassignedAlertsForBackup().firstOrNull { it.messageId == messageId } ?: return
        val cfg = configStore.config()
        val validTarget = runCatching { CardId.valueOf(targetCardId) }.isSuccess || cfg.customCards.any { it.id == targetCardId }
        if (!validTarget) return
        if (alert.last4 == primaryLast4(targetCardId, cfg)) return
        configStore.updateConfig { current -> current.copy(
            cardNumberAssignments = current.cardNumberAssignments + (alert.last4 to targetCardId),
            customCards = current.customCards.map { card ->
                if (card.id == targetCardId && alert.last4 != card.last4) card.copy(addonLast4s = (card.addonLast4s + alert.last4).distinct()) else card
            },
        ) }
        val memory = configStore.merchantMemory()
        val (category, guessed) = guessCategory(alert.merchant, memory)
        ingest(IncomingAlert(
            messageId = alert.messageId, last4 = alert.last4, card = targetCardId,
            merchant = alert.merchant, amount = alert.amount, date = alert.date.toLocalDate(),
            avl = alert.avl, holder = "add-on", arrivedAt = alert.arrivedAt, source = "email",
            category = category, channel = defaultChannel(targetCardId, category), guessed = guessed,
        ), allowPreviouslySeen = true)
        dao.deleteUnassignedAlert(messageId)
        widgetUpdater.refreshAll()
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun merchantsLikelySame(a: String, b: String): Boolean {
        val left = a.uppercase().filter(Char::isLetterOrDigit)
        val right = b.uppercase().filter(Char::isLetterOrDigit)
        return left.isNotBlank() && right.isNotBlank() &&
            (left == right || (minOf(left.length, right.length) >= 4 &&
                (left.contains(right) || right.contains(left))))
    }

    /** Inserts a user-entered missed transaction (e.g. add-on card spend without SMS). */
    suspend fun insertManualTransaction(
        cardKey: String,
        merchant: String,
        amount: Double,
        date: LocalDate,
        category: Category,
        channel: Channel = defaultChannel(cardKey, category),
        fuelPaymentMode: FuelPaymentMode = FuelPaymentMode.UNKNOWN,
    ): Transaction? {
        val cfg = configStore.config()
        val card = runCatching { CardId.valueOf(cardKey) }.getOrNull()
        val last4 = card?.let { cardById(it).last4 } ?: cfg.customCards.firstOrNull { it.id == cardKey }?.last4 ?: return null
        val cleanMerchant = merchant.trim().ifBlank { "Add-on spend" }
        val outcome = ingest(IncomingAlert(
            messageId = "manual:${UUID.randomUUID()}", last4 = last4, card = cardKey,
            merchant = cleanMerchant, amount = amount, date = date,
            time = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")),
            source = "manual", category = category, channel = channel,
            guessed = category == Category.UNSORTED,
            fuelPaymentMode = fuelPaymentMode,
        )) ?: return null
        if (category != Category.UNSORTED && cleanMerchant != "Add-on spend") {
            configStore.setMerchantCategory(merchantKey(cleanMerchant), category)
        }
        return outcome.transaction?.toDomain()
    }

    /** Returns duplicate metadata if [tx] matches another spend on the same card within 15 min. */
    suspend fun findSuspectDuplicateFor(tx: Transaction): SuspectDuplicate? {
        val cardTxs = dao.forCard(tx.cardKey).map { it.toDomain() }
        val suspects = detectSuspectDuplicates(cardTxs)
        return suspects[tx.id] ?: suspects.values.firstOrNull { it.partnerTxId == tx.id }
            ?.let {
                SuspectDuplicate(
                    txId = tx.id,
                    partnerTxId = it.txId,
                    reason = "Another transaction has the same card, amount, and merchant; confirm whether both succeeded",
                )
            }
    }

    // ── Insert refund / decline alert ─────────────────────────────────────────

    suspend fun insertAlertFromSms(
        alert: ParseResult.Alert,
        triggerWidgetRefresh: Boolean = true,
    ): TransactionAlert? {
        val cfg = configStore.config()
        val cardKey = resolveCardKey(alert.last4, cfg) ?: return null
        val cardTxs = dao.forCard(cardKey).map { it.toDomain() }

        val minDate = if (alert.type == AlertType.DECLINED) alert.date.minusDays(1) else alert.date.minusDays(60)
        val candidates = cardTxs.filter { tx ->
            abs(tx.amount - alert.amount) < 0.05 &&
                tx.date >= minDate &&
                tx.date <= alert.date.plusDays(1)
        }
        val matchedTx = if (alert.merchant.isNotBlank()) {
            val mk = merchantKey(alert.merchant)
            candidates.firstOrNull {
                val txk = merchantKey(it.merchant)
                txk == mk || (mk.length >= 4 && txk.startsWith(mk.take(4)))
            } ?: candidates.firstOrNull()
        } else {
            candidates.firstOrNull()
        }

        if (alert.type == AlertType.DECLINED && matchedTx == null) {
            return null
        }

        val entity = AlertEntity(
            id          = UUID.randomUUID().toString(),
            card        = cardKey,
            type        = alert.type.name,
            amount      = alert.amount,
            date        = alert.date.toIso(),
            time        = alert.time,
            merchant    = alert.merchant,
            matchedTxId = matchedTx?.id,
            details     = alert.details,
            status      = "PENDING",
        )
        val rowId = dao.insertAlert(entity)
        if (rowId == -1L) return null
        if (triggerWidgetRefresh) widgetUpdater.refreshAll()
        return entity.toDomain()
    }

    // ── Confirmation & Duplicate / Refund resolution ──────────────────────────

    suspend fun recategorize(id: String, category: Category, channel: Channel, merchant: String) {
        dao.updateClassification(id, category.name, channel.name, guessed = false)
        configStore.setMerchantCategory(merchantKey(merchant), category)
        widgetUpdater.refreshAll()
    }

    suspend fun confirm(id: String, category: Category, channel: Channel, merchant: String) {
        dao.confirm(id, category.name, channel.name)
        configStore.setMerchantCategory(merchantKey(merchant), category)
        widgetUpdater.refreshAll()
    }

    suspend fun resolveDuplicateKeep(id: String) {
        dao.setReviewStatus(id, "RESOLVED")
        widgetUpdater.refreshAll()
    }

    suspend fun markPossibleDuplicate(id: String) {
        dao.setReviewStatus(id, "MANUAL_DUPLICATE")
        widgetUpdater.refreshAll()
    }

    suspend fun delete(id: String) {
        dao.delete(id)
        dao.dismissAlertsForTx(id)
        widgetUpdater.refreshAll()
    }

    suspend fun restoreTransaction(tx: Transaction) {
        dao.restoreTransaction(TransactionEntity(
            id = tx.id, card = tx.cardKey, amount = tx.amount, date = tx.date.toIso(), time = tx.time,
            merchant = tx.merchant, category = tx.category.name, channel = tx.channel.name,
            guessed = tx.guessed, reviewStatus = tx.reviewStatus, status = tx.status, sources = tx.sources,
            avl = tx.avl, outstanding = tx.outstanding, holder = tx.holder, heldMatchId = tx.heldMatchId,
            arrivedAt = tx.arrivedAt, recheckCategory = tx.recheckCategory,
            fuelPaymentMode = tx.fuelPaymentMode.name,
        ))
        widgetUpdater.refreshAll()
    }

    suspend fun removeRefundedTransaction(alertId: String, txId: String) {
        dao.delete(txId)
        dao.dismissAlert(alertId)
        widgetUpdater.refreshAll()
    }

    suspend fun dismissAlert(alertId: String) {
        dao.dismissAlert(alertId)
        widgetUpdater.refreshAll()
    }

    suspend fun reclassifyGuessedTransactions(triggerWidgetRefresh: Boolean = false): Int {
        val memory = configStore.merchantMemory()
        val rows = dao.allGuessed()
        var updated = 0
        for (row in rows) {
            val (newCat, newGuessed) = guessCategory(row.merchant, memory)
            val newChan = if (newCat == Category.UNSORTED) row.channel else defaultChannel(row.card, newCat).name
            if (newCat.name != row.category || newGuessed != row.guessed || newChan != row.channel) {
                dao.updateClassification(row.id, newCat.name, newChan, newGuessed)
                updated++
            }
        }
        if (updated > 0 && triggerWidgetRefresh) widgetUpdater.refreshAll()
        return updated
    }

    // ── Card Bills & Payments ─────────────────────────────────────────────────

    suspend fun recordBillDue(
        last4: String,
        amountDue: Double,
        dueDate: LocalDate,
        billDate: LocalDate,
        triggerWidgetRefresh: Boolean = true,
    ) {
        val cfg = configStore.config()
        val cardKey = resolveCardKey(last4, cfg) ?: return
        // Debit cards do not have bills to pay
        if (cfg.customCards.any { it.id == cardKey && it.isDebit }) return

        val existing = dao.getBill(cardKey)
        val billDateIso = billDate.toIso()
        if (existing == null || billDateIso > existing.billDate ||
            (billDateIso == existing.billDate && abs(amountDue - existing.amountDue) > 0.5)
        ) {
            dao.upsertBill(
                CardBillEntity(
                    cardKey         = cardKey,
                    amountDue       = amountDue,
                    dueDate         = dueDate.toIso(),
                    billDate        = billDateIso,
                    paidAmount      = 0.0,
                    appliedPayments = "",
                )
            )
            if (triggerWidgetRefresh) widgetUpdater.refreshAll()
        }
    }

    suspend fun recordBillPayment(
        last4: String,
        amountPaid: Double,
        payDate: LocalDate,
        triggerWidgetRefresh: Boolean = true,
    ) {
        val cfg = configStore.config()
        val cardKey = resolveCardKey(last4, cfg) ?: return
        val existing = dao.getBill(cardKey) ?: return
        // Only apply payments received on/after the current bill was generated (with 2-day tolerance)
        if (payDate.isBefore(existing.billDate.toLocalDate().minusDays(2))) return

        val payKey = "${payDate.toIso()}|${amountPaid.toLong()}"
        val applied = existing.appliedPayments.split(",").filter { it.isNotBlank() }
        if (payKey in applied) return

        val newPaid = (existing.paidAmount + amountPaid).coerceAtMost(existing.amountDue)
        dao.upsertBill(
            existing.copy(
                paidAmount      = newPaid,
                appliedPayments = (applied + payKey).joinToString(","),
            )
        )
        if (triggerWidgetRefresh) widgetUpdater.refreshAll()
    }

    suspend fun markBillPaid(cardKey: String) {
        val existing = dao.getBill(cardKey) ?: return
        dao.upsertBill(existing.copy(paidAmount = existing.amountDue))
        widgetUpdater.refreshAll()
    }

    // ── Snapshot / Widget ─────────────────────────────────────────────────────

    suspend fun snapshot(): List<Transaction> = dao.all().map { it.toDomain() }

    suspend fun refreshWidgets() = widgetUpdater.refreshAll()
}
