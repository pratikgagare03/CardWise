package `in`.pratik.smartexpenses.receiver

// ─────────────────────────────────────────────────────────────────────────────
// InboxBackfillWorker.kt
//
// WorkManager one-shot job run on launch or when a new card is added.
// Reads content://sms/inbox, imports spend SMS (built-in + custom cards),
// refund/decline alerts, and bill due / payment events, then refreshes widgets.
// ─────────────────────────────────────────────────────────────────────────────

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.provider.Telephony
import androidx.core.content.ContextCompat
import androidx.hilt.work.HiltWorker
import androidx.work.*
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import `in`.pratik.smartexpenses.data.TransactionRepository
import `in`.pratik.smartexpenses.engine.CARDS
import `in`.pratik.smartexpenses.engine.ParseResult
import `in`.pratik.smartexpenses.engine.parseSmsBlock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
@HiltWorker
class InboxBackfillWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val repository: TransactionRepository,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        repository.reclassifyGuessedTransactions(triggerWidgetRefresh = false)

        if (ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.READ_SMS)
            != PackageManager.PERMISSION_GRANTED) {
            repository.refreshWidgets()
            return Result.success()
        }

        val cfg = repository.currentConfig()
        val customLast4s = (cfg.customCards.map { it.last4 } +
            cfg.customCards.flatMap { it.addonLast4s } +
            CARDS.flatMap { it.addonLast4s }  // built-in add-ons e.g. HSBC 7369/9072
        ).toSet()
        val nameToLast4 = buildNameToLast4Map(cfg.customCards)

        val uri = Telephony.Sms.Inbox.CONTENT_URI
        val projection = arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE)
        val cursor: Cursor = applicationContext.contentResolver.query(
            uri, projection, null, null, "${Telephony.Sms.DATE} DESC"
        ) ?: return Result.failure()

        var imported = 0
        // Collect bill due / payment events to replay chronologically (oldest -> newest)
        val billEvents = mutableListOf<ParseResult>()

        cursor.use {
            val colId      = it.getColumnIndex(Telephony.Sms._ID)
            val colAddress = it.getColumnIndex(Telephony.Sms.ADDRESS)
            val colBody    = it.getColumnIndex(Telephony.Sms.BODY)
            val colDate    = it.getColumnIndex(Telephony.Sms.DATE)
            while (it.moveToNext()) {
                val sender = it.getString(colAddress) ?: continue
                val body   = it.getString(colBody)   ?: continue
                val ts     = if (colDate >= 0) it.getLong(colDate) else System.currentTimeMillis()
                val smsId  = if (colId >= 0) it.getString(colId) else null
                val smsDate = runCatching {
                    Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()).toLocalDate()
                }.getOrElse { LocalDate.now() }

                if (!looksLikeCardSms(sender, body, customLast4s)) continue

                val results = parseSmsBlock(body, smsDate, customLast4s, nameToLast4, sender)
                for (result in results) {
                    when (result) {
                        is ParseResult.Success -> {
                            val inserted = repository.insertFromSms(
                                last4                = result.last4,
                                merchant             = result.merchant,
                                amount               = result.amount,
                                date                 = result.date,
                                time                 = result.time,
                                triggerWidgetRefresh = false,
                                eventKey = smsId?.let { "sms-db:$it" },
                                sender = sender,
                                arrivedAt = Instant.ofEpochMilli(ts).toString(),
                                avl = result.avl,
                                fuelPaymentMode = result.fuelPaymentMode,
                            )
                            if (inserted != null) imported++
                        }
                        is ParseResult.Alert -> {
                            repository.insertAlertFromSms(result, triggerWidgetRefresh = false)
                        }
                        is ParseResult.BillDue, is ParseResult.BillPayment -> {
                            billEvents += result
                        }
                        is ParseResult.Failure -> Unit
                    }
                }
            }
        }

        // Replay oldest -> newest so payment confirmations apply to their generated bills
        for (ev in billEvents.asReversed()) {
            when (ev) {
                is ParseResult.BillDue ->
                    repository.recordBillDue(ev.last4, ev.amountDue, ev.dueDate, ev.billDate, triggerWidgetRefresh = false)
                is ParseResult.BillPayment ->
                    repository.recordBillPayment(ev.last4, ev.amountPaid, ev.payDate, triggerWidgetRefresh = false)
                else -> Unit
            }
        }

        repository.refreshWidgets()
        return Result.success(workDataOf("imported" to imported))
    }

    private fun looksLikeCardSms(sender: String, body: String, customLast4s: Set<String>): Boolean {
        val s = sender.uppercase()
        val knownBankCodes = listOf(
            "HSBCIM", "HSBCIN", "AXISBK", "AXIBNK", "AXMAXT", "AIRBNK",
            "HDFCBK", "SBICRD", "KOTAKB", "KOTAKD",
        )
        val matchesBuiltIn = knownBankCodes.any { s.contains(it) }
        val matchesCustom  = customLast4s.any { body.contains(it) }
        if (!matchesBuiltIn && !matchesCustom) return false

        return body.contains("Credit Card", ignoreCase = true) ||
               body.contains("Debit Card", ignoreCase = true) ||
               body.contains("Spent", ignoreCase = true) ||
               body.contains("debited", ignoreCase = true) ||
               body.contains("transaction", ignoreCase = true) ||
               body.contains("refund", ignoreCase = true) ||
               body.contains("revers", ignoreCase = true) ||
               body.contains("declined", ignoreCase = true) ||
               body.contains("used", ignoreCase = true) ||
               body.contains("bill ready", ignoreCase = true) ||
               body.contains("bill of", ignoreCase = true) ||      // Kotak relay
               body.contains("total due", ignoreCase = true) ||    // HDFC direct bill
               body.contains("payment", ignoreCase = true)
    }

    companion object {
        const val WORK_NAME = "inbox_backfill"

        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<InboxBackfillWorker>()
                .setConstraints(Constraints.Builder().build())
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
