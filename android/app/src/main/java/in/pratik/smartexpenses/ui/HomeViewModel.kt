package `in`.pratik.smartexpenses.ui

// ─────────────────────────────────────────────────────────────────────────────
// HomeViewModel.kt
// ─────────────────────────────────────────────────────────────────────────────

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.lifecycle.HiltViewModel
import `in`.pratik.smartexpenses.data.ConfigStore
import `in`.pratik.smartexpenses.data.TransactionRepository
import `in`.pratik.smartexpenses.data.UnassignedAlertEntity
import `in`.pratik.smartexpenses.backup.DriveBackupManager
import `in`.pratik.smartexpenses.backup.DriveBackupStatus
import `in`.pratik.smartexpenses.receiver.DriveBackupWorker
import `in`.pratik.smartexpenses.receiver.EmailSyncWorker
import `in`.pratik.smartexpenses.receiver.EmailSyncStatusStore
import `in`.pratik.smartexpenses.engine.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth
import javax.inject.Inject

// ── UI state types ────────────────────────────────────────────────────────────

data class HomeUiState(
    val asOf: LocalDate                          = LocalDate.now(),
    val isCurrentCycle: Boolean                  = true,
    val hsbc: CycleSummary.Hsbc?                 = null,
    val airtel: CycleSummary.Airtel?             = null,
    val supermoney: CycleSummary.Super?          = null,
    val customCards: List<CycleSummary.Custom>   = emptyList(),
    val hsbcWaiver: FeeWaiverProgress?           = null,
    val airtelWaiver: FeeWaiverProgress?         = null,
    val customWaivers: List<Pair<String, FeeWaiverProgress>> = emptyList(),
    val salaryCashflow: SalaryCashflowSummary?   = null,
    val unconfirmed: List<Transaction>           = emptyList(),
    val suspectDuplicates: Map<String, SuspectDuplicate> = emptyMap(),
    val pendingAlerts: List<TransactionAlert>    = emptyList(),
    val currentCycleTxs: List<Transaction>       = emptyList(),
    val statementTxs: List<Transaction>          = emptyList(),
    val allTxs: List<Transaction>                = emptyList(),
    val config: AppConfig                        = AppConfig(),
    val isLoading: Boolean                       = true,
) {
    val pendingCount: Int get() = unconfirmed.size + pendingAlerts.size
}

data class CompareUiState(
    val payType: PayType                         = PayType.DINING,
    val amount: Double                           = 1000.0,
    val results: List<CompareResult>             = emptyList(),
    val capRooms: Map<String, Pair<Double, Double>> = emptyMap(),
    val unverifiedCustomCards: Set<String> = emptySet(),
)

data class ReviewUiState(val gaps: List<SpendGap> = emptyList(), val unassigned: List<UnassignedAlertEntity> = emptyList())

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val repository: TransactionRepository,
    private val configStore: ConfigStore,
    private val driveBackupManager: DriveBackupManager,
    @ApplicationContext private val appContext: Context,
) : ViewModel() {

    val driveBackupStatus: StateFlow<DriveBackupStatus> = driveBackupManager.status
    val emailSyncStatus = EmailSyncStatusStore.get(appContext).state
    val reviewState: StateFlow<ReviewUiState> = combine(repository.allTransactions, repository.reviewExtras) { txs, extras ->
        val events = txs.filter { it.status == "ACTIVE" && it.avl != null && it.arrivedAt != null }.map { tx ->
            DedupeTransaction(
                id = tx.id, card = tx.cardKey, account = tx.cardKey, amount = tx.amount, date = tx.date,
                merchant = tx.merchant, avl = tx.avl, outstanding = tx.outstanding, holder = tx.holder,
                time = tx.time, arrivedAt = tx.arrivedAt, source = tx.sources.split('|').firstOrNull() ?: "sms",
                sources = tx.sources.split('|').filter { it.isNotBlank() }, category = tx.category.name,
                channel = tx.channel.name, guessed = tx.guessed,
            )
        }
        ReviewUiState(findGaps(events).filterNot { it.key in extras.dismissedGapKeys }, extras.unassigned)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReviewUiState())

    init {
        viewModelScope.launch { configStore.clearLegacyEmailToken() }
        viewModelScope.launch {
            val saved = configStore.config()
            _compareAmount.value = saved.compareLastAmount
            _compareType.value = saved.compareLastType
        }
        if (driveBackupManager.status.value.enabled) DriveBackupWorker.scheduleDaily(appContext)
    }

    private val _asOf = MutableStateFlow(LocalDate.now())

    val homeState: StateFlow<HomeUiState> = combine(
        repository.allTransactions,
        repository.pendingAlerts,
        repository.allBills,
        configStore.configFlow,
        _asOf,
    ) { txs, alerts, bills, cfg, asOf ->
        val today = LocalDate.now()
        val currentMonth = YearMonth.from(today)
        val selectedMonth = YearMonth.from(asOf)
        val isCurrentMonth = selectedMonth == currentMonth
        // Current view shows the live upcoming statement. Past months show each card's
        // latest statement close in that month, so selecting history changes the values too.
        val snap = if (isCurrentMonth) {
            buildCycleSnapshot(txs, alerts, today, cfg)
        } else {
            buildCycleSnapshot(txs, alerts, asOf, cfg, statementMonth = selectedMonth)
        }
        val statementSnap = snap
        val customMap = snap.customSummaries.associateBy { it.def.id }
        val inCycle = txs.filter { tx ->
            !tx.date.isBefore(COMPARE_HISTORY_START) && !tx.isEmailOnlyPrimary() && when (tx.cardKey) {
                CardId.HSBC.name   -> tx.date in snap.hsbc.cycleStart..snap.hsbc.cycleEnd
                CardId.AIRTEL.name -> tx.date in snap.airtel.cycleStart..snap.airtel.cycleEnd
                CardId.SUPER.name  -> tx.date in snap.supermoney.cycleStart..snap.supermoney.cycleEnd
                else               -> customMap[tx.cardKey]?.let { tx.date in it.cycleStart..it.cycleEnd } ?: false
            }
        }
        val statementCustomMap = statementSnap.customSummaries.associateBy { it.def.id }
        val statementTxs = txs.filter { tx ->
            !tx.date.isBefore(COMPARE_HISTORY_START) && !tx.isEmailOnlyPrimary() && when (tx.cardKey) {
                CardId.HSBC.name   -> tx.date in statementSnap.hsbc.cycleStart..statementSnap.hsbc.cycleEnd
                CardId.AIRTEL.name -> tx.date in statementSnap.airtel.cycleStart..statementSnap.airtel.cycleEnd
                CardId.SUPER.name  -> tx.date in statementSnap.supermoney.cycleStart..statementSnap.supermoney.cycleEnd
                else -> statementCustomMap[tx.cardKey]?.let { tx.date in it.cycleStart..it.cycleEnd } ?: false
            }
        }
        HomeUiState(
            asOf              = asOf,
            isCurrentCycle    = isCurrentMonth,
            hsbc              = statementSnap.hsbc,
            airtel            = statementSnap.airtel,
            supermoney        = statementSnap.supermoney,
            customCards       = statementSnap.customSummaries,
            hsbcWaiver        = yearProgress(CardId.HSBC,   txs, today, cfg),
            airtelWaiver      = yearProgress(CardId.AIRTEL, txs, today, cfg),
            customWaivers     = cfg.customCards.mapNotNull { def ->
                customYearProgress(def, txs, today)?.let { def.name to it }
            },
            salaryCashflow    = computeSalaryCashflow(bills, today, cfg),
            unconfirmed       = (snap.pendingTxs + txs.filter { it.status == "HELD" && it in inCycle }).distinctBy { it.id },
            suspectDuplicates = snap.suspectDuplicates,
            pendingAlerts     = snap.pendingAlerts,
            currentCycleTxs   = inCycle,
            statementTxs      = statementTxs,
            allTxs            = txs,
            config            = cfg,
            isLoading         = false,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())

    // ── Comparison ────────────────────────────────────────────────────────────

    private val _compareType   = MutableStateFlow(PayType.DINING)
    private val _compareAmount = MutableStateFlow(1000.0)

    private val compareBaseState = combine(
        _compareType,
        _compareAmount,
        repository.allTransactions,
        configStore.configFlow,
        _asOf,
    ) { type, amount, txs, cfg, asOf ->
        val comparisonTxs = txs.filter { it.date >= COMPARE_HISTORY_START }
        CompareUiState(
            payType = type,
            amount  = amount,
            results = if (amount > 0) compare(type, amount, comparisonTxs, asOf, cfg) else emptyList(),
            capRooms = run {
                val h = summarize(CardId.HSBC, comparisonTxs, asOf, cfg) as CycleSummary.Hsbc
                val a = summarize(CardId.AIRTEL, comparisonTxs, asOf, cfg) as CycleSummary.Airtel
                val s = summarize(CardId.SUPER, comparisonTxs, asOf, cfg) as CycleSummary.Super
                buildMap {
                    put(CardId.HSBC.name, h.room to h.capAmount)
                    put(CardId.AIRTEL.name, a.room25 to a.cap25)
                    put(CardId.SUPER.name, s.room3 to s.cap3)
                    cfg.customCards.forEach { def ->
                        val custom = summarizeCustom(def, comparisonTxs, asOf) as CycleSummary.Custom
                        custom.room?.let { put(def.id, it to (def.monthlyCap ?: 0.0)) }
                    }
                }
            },
            unverifiedCustomCards = cfg.customCards.filterNot { it.rateVerified }.map { it.id }.toSet(),
        )
    }

    val compareState: StateFlow<CompareUiState> = compareBaseState
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CompareUiState())

    fun setPayType(type: PayType) {
        _compareType.value = type
        viewModelScope.launch { configStore.updateConfig { it.copy(compareLastType = type) } }
    }
    fun setAmount(amount: Double) {
        _compareAmount.value = amount
        viewModelScope.launch { configStore.updateConfig { it.copy(compareLastAmount = amount.coerceAtLeast(0.0)) } }
    }
    fun setAsOf(date: LocalDate)  { _asOf.value = date }

    fun shiftMonth(delta: Long) {
        val today = LocalDate.now()
        val nextMonth = YearMonth.from(_asOf.value).plusMonths(delta)
        val thisMonth = YearMonth.from(today)
        _asOf.value = when {
            nextMonth >= thisMonth -> today
            else -> nextMonth.atEndOfMonth()
        }
    }

    fun resetToCurrentCycle() {
        _asOf.value = LocalDate.now()
    }

    // ── Mutations ─────────────────────────────────────────────────────────────

    fun confirm(tx: Transaction, category: Category, channel: Channel) {
        viewModelScope.launch {
            repository.confirm(tx.id, category, channel, tx.merchant)
        }
    }

    fun recategorize(tx: Transaction, category: Category) {
        viewModelScope.launch {
            repository.recategorize(tx.id, category, defaultChannel(tx.cardKey, category), tx.merchant)
        }
    }

    fun keepDuplicate(tx: Transaction, category: Category, channel: Channel) {
        viewModelScope.launch {
            if (tx.guessed) {
                repository.confirm(tx.id, category, channel, tx.merchant)
            } else {
                repository.resolveDuplicateKeep(tx.id)
            }
        }
    }

    fun markPossibleDuplicate(id: String) {
        viewModelScope.launch { repository.markPossibleDuplicate(id) }
    }

    fun delete(id: String) {
        viewModelScope.launch { repository.delete(id) }
    }

    fun restoreTransaction(tx: Transaction) {
        viewModelScope.launch { repository.restoreTransaction(tx) }
    }

    fun samePurchase(id: String) { viewModelScope.launch { repository.resolveHeldSamePurchase(id) } }
    fun separatePurchase(id: String) { viewModelScope.launch { repository.resolveHeldAsSeparate(id) } }
    fun deleteMineAndKeepAlert(id: String) { viewModelScope.launch { repository.resolveHeldDeleteMine(id) } }
    fun dismissGap(key: String) { viewModelScope.launch { repository.dismissGap(key) } }
    fun addGapSpend(gap: SpendGap) {
        viewModelScope.launch {
            repository.insertManualTransaction(gap.after.card, "Unknown spend", gap.amount, gap.before.date, Category.UNSORTED)
            repository.dismissGap(gap.key)
        }
    }
    fun assignUnassigned(messageId: String, cardId: String) {
        viewModelScope.launch { repository.assignUnassignedAlert(messageId, cardId) }
    }

    fun addManualTransaction(
        cardKey: String,
        merchant: String,
        amount: Double,
        date: LocalDate,
        category: Category,
        channel: Channel,
        fuelPaymentMode: FuelPaymentMode = FuelPaymentMode.UNKNOWN,
    ) {
        viewModelScope.launch {
            repository.insertManualTransaction(cardKey, merchant, amount, date, category, channel, fuelPaymentMode)
        }
    }

    fun removeRefundedTx(alertId: String, txId: String) {
        viewModelScope.launch { repository.removeRefundedTransaction(alertId, txId) }
    }

    fun dismissAlert(alertId: String) {
        viewModelScope.launch { repository.dismissAlert(alertId) }
    }

    fun markBillPaid(cardKey: String) {
        viewModelScope.launch { repository.markBillPaid(cardKey) }
    }

    fun updateConfig(block: suspend (AppConfig) -> AppConfig) {
        viewModelScope.launch {
            configStore.updateConfig(block)
            repository.refreshWidgets()
        }
    }

    suspend fun saveEmailSyncSettings(url: String) {
        configStore.updateConfig { it.copy(emailSyncUrl = url.trim()) }
        EmailSyncWorker.enqueue(appContext)
    }

    fun addCustomCard(card: CustomCardDef) {
        viewModelScope.launch {
            configStore.updateConfig { cfg ->
                val filtered = cfg.customCards.filterNot { it.last4 == card.last4 || it.id == card.id }
                cfg.copy(customCards = filtered + card)
            }
            repository.refreshWidgets()
        }
    }

    fun updateCustomCard(card: CustomCardDef) {
        viewModelScope.launch {
            configStore.updateConfig { cfg ->
                cfg.copy(customCards = cfg.customCards.map { if (it.id == card.id) card else it })
            }
            repository.refreshWidgets()
        }
    }

    fun removeCustomCard(cardId: String) {
        viewModelScope.launch {
            configStore.updateConfig { cfg ->
                cfg.copy(customCards = cfg.customCards.filterNot { it.id == cardId })
            }
            repository.refreshWidgets()
        }
    }

    fun saveDriveBackupPassword(password: String) = runCatching {
        driveBackupManager.saveEncryptionPassword(password)
    }

    fun driveAuthorizationFailed(message: String) = driveBackupManager.showMessage(message)

    fun enableDriveBackup() {
        driveBackupManager.enableDaily()
        DriveBackupWorker.scheduleDaily(appContext)
    }

    fun pauseDriveBackup() {
        driveBackupManager.disableDaily()
        DriveBackupWorker.pause(appContext)
    }

    fun backupToDriveNow() = DriveBackupWorker.backupNow(appContext)

    fun restoreDriveBackup() = DriveBackupWorker.restoreLatest(appContext)
}
