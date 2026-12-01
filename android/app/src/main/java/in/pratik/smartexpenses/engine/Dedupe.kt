package `in`.pratik.smartexpenses.engine

import java.time.LocalDate
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val ingestMutex = Mutex()

/** Serializes the decide-and-write critical section; Room still provides the durable transaction. */
suspend fun <T> withSerializedIngest(block: suspend () -> T): T = ingestMutex.withLock { block() }

internal fun isValidClockTime(value: String): Boolean {
    val match = Regex("""^(\d{1,2}):(\d{2}):(\d{2})$""").matchEntire(value) ?: return false
    val hour = match.groupValues[1].toInt()
    val minute = match.groupValues[2].toInt()
    val second = match.groupValues[3].toInt()
    return hour in 0..23 && minute in 0..59 && second in 0..59
}

internal fun isLegacyDatePrefixedClock(legacyTime: String, date: LocalDate, correctTime: String): Boolean {
    if (!isValidClockTime(legacyTime) || !isValidClockTime(correctTime)) return false
    val legacy = Regex("""^(\d{1,2}):(\d{2}):(\d{2})$""").matchEntire(legacyTime) ?: return false
    val correct = Regex("""^(\d{1,2}):(\d{2}):(\d{2})$""").matchEntire(correctTime) ?: return false
    return legacy.groupValues[1].toInt() == date.dayOfMonth &&
        legacy.groupValues[2].toInt() == correct.groupValues[1].toInt() &&
        legacy.groupValues[3].toInt() == correct.groupValues[2].toInt()
}

data class IncomingAlert(
    val messageId: String,
    val last4: String,
    val card: String,
    val merchant: String,
    val amount: Double,
    val date: LocalDate,
    val time: String = "",
    val avl: Double? = null,
    val outstanding: Double? = null,
    val holder: String? = null,
    val arrivedAt: String? = null,
    val source: String,
    val category: Category,
    val channel: Channel,
    val guessed: Boolean,
)

/** Pure representation used to compare SMS, Gmail, and manually entered spends. */
data class DedupeTransaction(
    val id: String = "",
    val card: String,
    val account: String = card,
    val amount: Double,
    val date: LocalDate,
    val merchant: String,
    val avl: Double? = null,
    val outstanding: Double? = null,
    val last4: String? = null,
    val holder: String? = null,
    val time: String = "",
    val arrivedAt: String? = null,
    val source: String = "manual",
    val sources: List<String> = emptyList(),
    val messageId: String? = null,
    val messageIds: List<String> = emptyList(),
    val category: String = Category.UNSORTED.name,
    val channel: String = Channel.NORMAL.name,
    val guessed: Boolean = true,
    val recheckCategory: Boolean = false,
)

enum class DedupeAction { SKIP, MERGE, HOLD, INSERT }
enum class MatchKind { SAME, MAYBE, DIFFERENT }

data class DedupeDecision(
    val action: DedupeAction,
    val match: DedupeTransaction? = null,
    val reason: String? = null,
)

data class SpendGap(
    val account: String,
    val amount: Double,
    val kind: String,
    val after: DedupeTransaction,
    val before: DedupeTransaction,
) {
    val key: String get() = "$account|${after.id}|${before.id}|${kind}|${"%.2f".format(java.util.Locale.ROOT, amount)}"
}

private val genericMerchants = setOf("ADDONSPEND", "MANUAL", "MANUALENTRY", "UNKNOWN", "")
private fun normalizedMerchant(value: String): String = value.uppercase().filter(Char::isLetterOrDigit)
private fun genericMerchant(value: String): Boolean = normalizedMerchant(value) in genericMerchants
private fun sourceKinds(tx: DedupeTransaction) =
    (tx.sources + tx.source).filter(String::isNotBlank).map(String::lowercase).toSet()

fun matchKind(stored: DedupeTransaction, incoming: DedupeTransaction): MatchKind {
    if (stored.card != incoming.card || stored.account != incoming.account) return MatchKind.DIFFERENT
    val storedIsAddon = stored.holder.equals("add-on", ignoreCase = true)
    val incomingIsAddon = incoming.holder.equals("add-on", ignoreCase = true)
    if (stored.holder != null && incoming.holder != null && storedIsAddon != incomingIsAddon) {
        return MatchKind.DIFFERENT
    }
    if (kotlin.math.abs(stored.amount - incoming.amount) > 0.005 || stored.date != incoming.date) return MatchKind.DIFFERENT
    if (stored.avl != null && incoming.avl != null) {
        return if (kotlin.math.abs(stored.avl - incoming.avl) < 0.005) MatchKind.SAME else MatchKind.DIFFERENT
    }
    val sharedTimeBearingSource = sourceKinds(stored).intersect(sourceKinds(incoming))
        .any { it == "sms" || it == "manual" }
    val sharedSmsSource = "sms" in sourceKinds(stored).intersect(sourceKinds(incoming))
    val a = normalizedMerchant(stored.merchant)
    val b = normalizedMerchant(incoming.merchant)
    val merchantAgrees = a.isNotEmpty() && b.isNotEmpty() &&
        (a == b || (minOf(a.length, b.length) >= 4 && (a.contains(b) || b.contains(a))))
    val sameMerchant = genericMerchant(stored.merchant) || genericMerchant(incoming.merchant) || merchantAgrees
    if (sharedSmsSource && sameMerchant &&
        (isLegacyDatePrefixedClock(stored.time, stored.date, incoming.time) ||
            isLegacyDatePrefixedClock(incoming.time, incoming.date, stored.time))
    ) return MatchKind.SAME
    if (isValidClockTime(stored.time) && isValidClockTime(incoming.time) &&
        stored.time != incoming.time && sharedTimeBearingSource
    ) return MatchKind.DIFFERENT
    if (genericMerchant(stored.merchant) || genericMerchant(incoming.merchant) || merchantAgrees) return MatchKind.SAME
    val manual = stored.source.equals("manual", true) || incoming.source.equals("manual", true) ||
        stored.sources.any { it.equals("manual", true) } || incoming.sources.any { it.equals("manual", true) }
    return if (manual) MatchKind.MAYBE else MatchKind.DIFFERENT
}

fun decide(existing: List<DedupeTransaction>, incoming: DedupeTransaction): DedupeDecision {
    val incomingIds = (incoming.messageIds + listOfNotNull(incoming.messageId)).toSet()
    if (incomingIds.isNotEmpty() && existing.any { row ->
            row.messageId in incomingIds || row.messageIds.any { it in incomingIds }
        }) return DedupeDecision(DedupeAction.SKIP, reason = "this message was already processed")

    if (isValidClockTime(incoming.time)) {
        existing.firstOrNull { row ->
            row.time == incoming.time && matchKind(row, incoming) == MatchKind.SAME
        }?.let { return DedupeDecision(DedupeAction.MERGE, it) }
    }

    var maybe: DedupeTransaction? = null
    existing.forEach { row ->
        when (matchKind(row, incoming)) {
            MatchKind.SAME -> return DedupeDecision(DedupeAction.MERGE, row)
            MatchKind.MAYBE -> if (maybe == null) maybe = row
            MatchKind.DIFFERENT -> Unit
        }
    }
    return maybe?.let { DedupeDecision(DedupeAction.HOLD, it, "same card, amount, and date as a manual entry") }
        ?: DedupeDecision(DedupeAction.INSERT)
}

/** Merge alert metadata into a saved row while preserving the user's classification. */
fun mergeTx(existing: DedupeTransaction, incoming: DedupeTransaction): DedupeTransaction {
    val replaceGeneric = genericMerchant(existing.merchant) && incoming.merchant.isNotBlank()
    val allSources = (existing.sources.ifEmpty { listOf(existing.source) } + incoming.sources.ifEmpty { listOf(incoming.source) })
        .filter(String::isNotBlank).distinct()
    val allIds = (existing.messageIds + listOfNotNull(existing.messageId) + incoming.messageIds + listOfNotNull(incoming.messageId)).distinct()
    return existing.copy(
        merchant = if (replaceGeneric) incoming.merchant else existing.merchant,
        last4 = existing.last4 ?: incoming.last4,
        holder = existing.holder ?: incoming.holder,
        avl = existing.avl ?: incoming.avl,
        outstanding = existing.outstanding ?: incoming.outstanding,
        time = when {
            isLegacyDatePrefixedClock(existing.time, existing.date, incoming.time) -> incoming.time
            isValidClockTime(existing.time) -> existing.time
            isValidClockTime(incoming.time) -> incoming.time
            else -> existing.time.ifBlank { incoming.time }
        },
        source = allSources.firstOrNull() ?: existing.source,
        sources = allSources,
        messageId = allIds.firstOrNull(),
        messageIds = allIds,
        recheckCategory = existing.recheckCategory || replaceGeneric,
    )
}

/** Detect balance discontinuities from chronologically ordered account alerts. */
fun findGaps(events: List<DedupeTransaction>): List<SpendGap> {
    val gaps = mutableListOf<SpendGap>()
    events.filter {
        val origins = (it.sources + it.source).map { source -> source.lowercase() }.toSet()
        val emailOnlyPrimary = "email" in origins && "sms" !in origins && "manual" !in origins &&
            !it.holder.equals("add-on", ignoreCase = true)
        it.date >= COMPARE_HISTORY_START && !emailOnlyPrimary && it.avl != null && it.arrivedAt != null
    }
        .groupBy { it.account }
        .forEach { (account, values) ->
            val sorted = values.sortedBy { it.arrivedAt }
            for (i in 1 until sorted.size) {
                val previous = sorted[i - 1]
                val next = sorted[i]
                val delta = kotlin.math.round(((previous.avl!! - next.avl!! - next.amount) * 100.0)) / 100.0
                if (kotlin.math.abs(delta) >= 1.0) gaps += SpendGap(
                    account, kotlin.math.abs(delta), if (delta > 0) "missing spend" else "payment or refund", previous, next,
                )
            }
        }
    return gaps
}
