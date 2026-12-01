package `in`.pratik.smartexpenses.data

// ─────────────────────────────────────────────────────────────────────────────
// TransactionDao.kt
// ─────────────────────────────────────────────────────────────────────────────

import androidx.room.*
import `in`.pratik.smartexpenses.engine.*
import kotlinx.coroutines.flow.Flow

@Dao
interface TransactionDao {

    // Live stream of all transactions, newest first
    @Query("SELECT * FROM transactions ORDER BY date DESC, time DESC")
    fun allTransactions(): Flow<List<TransactionEntity>>

    // All transactions for a given card (for cycle summary)
    @Query("SELECT * FROM transactions WHERE card = :card ORDER BY date DESC, time DESC")
    suspend fun forCard(card: String): List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE card = :card AND date BETWEEN :start AND :end")
    suspend fun forDedupeWindow(card: String, start: String, end: String): List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE id = :id LIMIT 1")
    suspend fun transactionById(id: String): TransactionEntity?

    // All transactions — used for year-progress, cross-card compare, and widget summary
    @Query("SELECT * FROM transactions ORDER BY date DESC, time DESC")
    suspend fun all(): List<TransactionEntity>

    @Query("SELECT * FROM transaction_alerts")
    suspend fun allAlertsForBackup(): List<AlertEntity>

    @Query("SELECT * FROM card_bills")
    suspend fun allBillsForBackup(): List<CardBillEntity>

    @Query("SELECT * FROM email_imports")
    suspend fun allEmailImportsForBackup(): List<EmailImportEntity>

    @Query("SELECT * FROM unassigned_alerts ORDER BY date DESC")
    fun unassignedAlerts(): Flow<List<UnassignedAlertEntity>>
    @Query("SELECT * FROM unassigned_alerts")
    suspend fun allUnassignedAlertsForBackup(): List<UnassignedAlertEntity>
    @Query("DELETE FROM unassigned_alerts")
    suspend fun deleteAllUnassignedAlerts()
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertUnassignedAlertsForBackup(rows: List<UnassignedAlertEntity>)
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addUnassignedAlert(alert: UnassignedAlertEntity): Long
    @Query("DELETE FROM unassigned_alerts WHERE messageId = :messageId")
    suspend fun deleteUnassignedAlert(messageId: String)
    @Query("SELECT * FROM dismissed_gaps")
    suspend fun allDismissedGaps(): List<DismissedGapEntity>
    @Query("SELECT * FROM dismissed_gaps")
    fun dismissedGaps(): Flow<List<DismissedGapEntity>>
    @Query("DELETE FROM dismissed_gaps")
    suspend fun deleteAllDismissedGaps()
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDismissedGapsForBackup(rows: List<DismissedGapEntity>)
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun dismissGap(gap: DismissedGapEntity): Long

    @Query("DELETE FROM transactions")
    suspend fun deleteAllTransactions()

    @Query("DELETE FROM transaction_alerts")
    suspend fun deleteAllAlerts()

    @Query("DELETE FROM card_bills")
    suspend fun deleteAllBills()

    @Query("DELETE FROM email_imports")
    suspend fun deleteAllEmailImports()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTransactionsForBackup(rows: List<TransactionEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAlertsForBackup(rows: List<AlertEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBillsForBackup(rows: List<CardBillEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEmailImportsForBackup(rows: List<EmailImportEntity>)

    // Pending confirmation (guessed = true)
    @Query("SELECT * FROM transactions WHERE guessed = 1 ORDER BY date DESC")
    fun unconfirmed(): Flow<List<TransactionEntity>>

    // All unconfirmed rows (for re-running updated auto-categorization rules)
    @Query("SELECT * FROM transactions WHERE guessed = 1")
    suspend fun allGuessed(): List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE card = :card AND date = :date AND merchant = :merchant AND ABS(amount - :amount) < 0.01 LIMIT 1")
    suspend fun findMatchSameDay(card: String, date: String, merchant: String, amount: Double): TransactionEntity?

    @Query("SELECT * FROM transactions WHERE reviewStatus = :status")
    suspend fun withReviewStatus(status: String): List<TransactionEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(tx: TransactionEntity): Long   // -1 if duplicate (UNIQUE constraint)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun restoreTransaction(tx: TransactionEntity)

    @Update
    suspend fun update(tx: TransactionEntity)

    @Query("UPDATE transactions SET category = :cat, channel = :chan, guessed = 0, reviewStatus = CASE WHEN reviewStatus IN ('EMAIL_DUPLICATE', 'SMS_DUPLICATE', 'MANUAL_DUPLICATE') THEN reviewStatus || '_RESOLVED' ELSE 'RESOLVED' END WHERE id = :id")
    suspend fun confirm(id: String, cat: String, chan: String)

    @Query("UPDATE transactions SET category = :cat, channel = :chan, guessed = :guessed WHERE id = :id")
    suspend fun updateClassification(id: String, cat: String, chan: String, guessed: Boolean)

    @Query("UPDATE transactions SET reviewStatus = CASE WHEN reviewStatus IN ('EMAIL_DUPLICATE', 'SMS_DUPLICATE', 'MANUAL_DUPLICATE') AND :status = 'RESOLVED' THEN reviewStatus || '_RESOLVED' ELSE :status END WHERE id = :id")
    suspend fun setReviewStatus(id: String, status: String)

    @Query("DELETE FROM transactions WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT COUNT(*) FROM transactions")
    suspend fun count(): Int

    @Query("SELECT EXISTS(SELECT 1 FROM email_imports WHERE messageId = :messageId)")
    suspend fun hasImportedEmail(messageId: String): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun markEmailImported(item: EmailImportEntity): Long


    // ── Alerts (refund / reversal / declined) ─────────────────────────────────

    @Query("SELECT * FROM transaction_alerts WHERE status = 'PENDING' ORDER BY date DESC, createdAt DESC")
    fun pendingAlerts(): Flow<List<AlertEntity>>

    @Query("SELECT * FROM transaction_alerts WHERE status = 'PENDING' ORDER BY date DESC, createdAt DESC")
    suspend fun pendingAlertsList(): List<AlertEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAlert(alert: AlertEntity): Long

    @Query("UPDATE transaction_alerts SET status = 'DISMISSED' WHERE id = :id")
    suspend fun dismissAlert(id: String)

    @Query("UPDATE transaction_alerts SET status = 'DISMISSED' WHERE matchedTxId = :txId")
    suspend fun dismissAlertsForTx(txId: String)

    // ── Card bills & due tracking ─────────────────────────────────────────────

    @Query("SELECT * FROM card_bills")
    fun allBills(): Flow<List<CardBillEntity>>

    @Query("SELECT * FROM card_bills WHERE cardKey = :cardKey LIMIT 1")
    suspend fun getBill(cardKey: String): CardBillEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBill(bill: CardBillEntity)
}
