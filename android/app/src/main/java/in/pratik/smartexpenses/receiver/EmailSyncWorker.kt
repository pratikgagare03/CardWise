package `in`.pratik.smartexpenses.receiver

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.*
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import `in`.pratik.smartexpenses.auth.AuthRepository
import `in`.pratik.smartexpenses.auth.AuthState
import `in`.pratik.smartexpenses.data.ConfigStore
import `in`.pratik.smartexpenses.data.EmailCardNumberRole
import `in`.pratik.smartexpenses.data.UnassignedAlertEntity
import `in`.pratik.smartexpenses.engine.DedupeAction
import `in`.pratik.smartexpenses.data.TransactionRepository
import `in`.pratik.smartexpenses.network.AuthApiClient
import `in`.pratik.smartexpenses.network.BackendException
import `in`.pratik.smartexpenses.notification.CategoryNotification
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/** Fetches the Apps Script Gmail feed and imports each message idempotently. */
@HiltWorker
class EmailSyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val repository: TransactionRepository,
    private val configStore: ConfigStore,
    private val notifications: CategoryNotification,
    private val authRepository: AuthRepository,
    private val api: AuthApiClient,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val syncStatus = EmailSyncStatusStore.get(applicationContext)
        val cfg = repository.currentConfig()
        val endpoint = cfg.emailSyncUrl.trim()
        if (endpoint.isBlank() || authRepository.state.value !is AuthState.SignedIn) {
            Log.w(TAG, "Gmail sync skipped: URL configured=${endpoint.isNotBlank()}, authenticated=${authRepository.state.value is AuthState.SignedIn}")
            return@withContext Result.success()
        }
        if (!endpoint.startsWith("https://")) {
            Log.e(TAG, "Gmail sync rejected: URL must use HTTPS")
            return@withContext Result.failure()
        }
        syncStatus.started()

        try {
            val sessionToken = authRepository.sessionTokenFor(endpoint)
            if (sessionToken == null) {
                syncStatus.failed("Open the app and tap Sync now to authorize scheduled Gmail sync")
                Log.w(TAG, "Gmail sync needs an authorized device session")
                return@withContext Result.success()
            }
            repository.scanLegacyDuplicatesOnce()
            val after = configStore.emailAfterRowForAddonBackfill()
            val rows = api.fetch(endpoint, sessionToken, after).rows
            var imported = 0
            var skipped = 0
            var held = 0
            var lastRow = after
            for (i in 0 until rows.length()) {
                val item = rows.optJSONObject(i) ?: continue
                val row = item.optLong("row", lastRow)
                val messageId = item.optString("messageId", "").trim()
                val last4 = item.optString("last4", "").trim()
                val amount = item.optDouble("amount", Double.NaN)
                val date = parseFeedDate(item.optString("date", ""))
                val merchant = item.optString("merchant", "").trim()
                val holder = item.optString("holder", "").trim().takeUnless { it.equals("null", true) }.orEmpty()
                val time = item.optString("time", "").trim()
                val arrivedAt = item.optString("arrivedAt", "").takeIf { it.isNotBlank() }
                val avl = item.optDouble("avl", Double.NaN).takeIf { it.isFinite() }
                val outstanding = item.optDouble("outstanding", Double.NaN).takeIf { it.isFinite() }
                if (messageId.isNotBlank() && last4.length == 4 && amount.isFinite() && amount > 0 && date != null) {
                    when (repository.emailCardNumberRole(last4)) {
                        EmailCardNumberRole.ADD_ON, EmailCardNumberRole.PRIMARY_EMAIL -> {
                            val outcome = repository.insertFromEmail(
                                messageId = messageId,
                                last4 = last4,
                                merchant = merchant,
                                amount = amount,
                                date = date,
                                arrivalTime = arrivedAt.orEmpty(),
                                time = time,
                                avl = avl,
                                outstanding = outstanding,
                                holder = holder,
                            )
                            if (outcome != null) {
                                when (outcome.action) {
                                    DedupeAction.INSERT -> imported++
                                    DedupeAction.MERGE, DedupeAction.SKIP -> skipped++
                                    DedupeAction.HOLD -> held++
                                }
                                outcome.transaction?.toDomain()?.let { tx ->
                                    when (outcome.action) {
                                        DedupeAction.HOLD -> notifications.showDuplicateAlert(
                                            tx,
                                            "Another transaction has the same card, amount, and date; verify whether both charges succeeded",
                                        )
                                        DedupeAction.INSERT -> repository.findSuspectDuplicateFor(tx)?.let { suspect ->
                                            notifications.showDuplicateAlert(tx, suspect.reason)
                                        }
                                        else -> Unit
                                    }
                                }
                            } else skipped++
                        }
                        EmailCardNumberRole.PRIMARY -> {
                            skipped++
                            Log.i(TAG, "Skipping primary-card email; SMS is authoritative for card ending $last4")
                        }
                        EmailCardNumberRole.UNKNOWN -> {
                            if (holder.isBlank()) {
                                repository.saveUnassignedAlert(UnassignedAlertEntity(
                                    messageId = messageId, last4 = last4, amount = amount, date = date.toString(),
                                    merchant = merchant, avl = avl, arrivedAt = arrivedAt,
                                    bank = item.optString("bank", item.optString("account", "unknown")),
                                ))
                            } else {
                                skipped++
                                Log.i(TAG, "Skipping email for unmapped card ending $last4")
                            }
                        }
                    }
                }
                // Cursor movement is monotonic. Message-ID records separately protect retries around a crash.
                if (row > lastRow) lastRow = row
            }
            if (lastRow > after) configStore.setEmailAfterRow(lastRow)
            val gaps = repository.currentSpendGaps()
            Log.i(TAG, "Gmail sync balance review: ${gaps.size} possible spend/payment gaps")
            repository.refreshWidgets()
            syncStatus.succeeded(imported, skipped, held)
            Log.i(TAG, "Gmail sync succeeded: ${rows.length()} feed rows; added=$imported skipped=$skipped held=$held")
            Result.success(workDataOf("email_imported" to imported, "email_skipped" to skipped, "email_held" to held))
        } catch (e: Exception) {
            if (e is IllegalStateException && e.message?.contains("Saved Gmail authorization") == true) {
                syncStatus.failed(e.message ?: "Saved Gmail authorization is unavailable; sign in again")
                Log.e(TAG, "Saved Gmail authorization could not be decrypted")
                return@withContext Result.success()
            }
            if (e is BackendException && (e.status == 401 || e.status == 403)) {
                authRepository.invalidateSession()
                syncStatus.failed("Sign-in expired; sign in again")
                Log.e(TAG, "Gmail sync session rejected (${e.status}); sign-in is required again")
                return@withContext Result.success()
            }
            Log.e(TAG, "Gmail sync failed; retrying (${e.javaClass.simpleName})")
            syncStatus.failed(e.message ?: e.javaClass.simpleName)
            Result.retry()
        }
    }

    private fun parseFeedDate(raw: String): LocalDate? {
        val value = raw.trim()
        if (value.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) {
            return runCatching { LocalDate.parse(value) }.getOrNull()
        }
        return runCatching {
            Instant.parse(value).atZone(ZoneId.systemDefault()).toLocalDate()
        }.getOrNull()
    }

    companion object {
        private const val TAG = "EmailSyncWorker"
        const val WORK_NAME = "gmail_alert_sync"

        fun enqueue(context: Context) {
            val request = PeriodicWorkRequestBuilder<EmailSyncWorker>(6, TimeUnit.HOURS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request,
            )
        }

        fun syncNow(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "$WORK_NAME-now", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<EmailSyncWorker>().build(),
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
            WorkManager.getInstance(context).cancelUniqueWork("$WORK_NAME-now")
        }
    }
}
