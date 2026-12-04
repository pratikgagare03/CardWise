package `in`.pratik.smartexpenses.receiver

// ─────────────────────────────────────────────────────────────────────────────
// SmsReceiver.kt
//
// Receives android.provider.Telephony.SMS_RECEIVED for every incoming SMS.
// Filters to known bank senders or configured custom card last-4 digits,
// inserts spends / alerts / bill due / bill payments, refreshes widgets, and notifies.
// ─────────────────────────────────────────────────────────────────────────────

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import dagger.hilt.android.AndroidEntryPoint
import `in`.pratik.smartexpenses.data.TransactionRepository
import `in`.pratik.smartexpenses.engine.CustomCardDef
import `in`.pratik.smartexpenses.engine.ParseResult
import `in`.pratik.smartexpenses.engine.parseSmsBlock
import `in`.pratik.smartexpenses.engine.CARDS
import `in`.pratik.smartexpenses.notification.CategoryNotification
import kotlinx.coroutines.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject

/**
 * Builds a map of lowercase name fragment → card last-4 for bill SMS that carry
 * no last-4 digits (Kotak relay, HDFC direct bill). We index by common tokens in
 * the bank name so the parser can resolve the card even without last-4.
 *
 * Example: CustomCardDef(name="HDFC Tata Neu", last4="4250") →  entries:
 *   "hdfc" -> "4250", "tata neu" -> "4250"
 */
internal fun buildNameToLast4Map(customCards: List<CustomCardDef>): Map<String, String> {
    val map = mutableMapOf<String, String>()
    // Built-in known mappings for common relay patterns
    for (card in customCards) {
        val tokens = card.name.uppercase().split(Regex("""\s+""")).filter { it.length >= 3 }
        tokens.forEach { token -> map[token.lowercase()] = card.last4 }
        map[card.name.lowercase()] = card.last4
    }
    return map
}

@AndroidEntryPoint
class SmsReceiver : BroadcastReceiver() {

    @Inject lateinit var repository: TransactionRepository
    @Inject lateinit var notifier: CategoryNotification

    private val KNOWN_SENDER_FRAGMENTS = listOf(
        "HSBCIM", "HSBCIN",
        "AXISBK", "AXIBNK",
        "AXMAXT", "AIRBNK",
        "HDFCBK", "SBICRD",
        "KOTAKB", "KOTAKD",
    )

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        val byAddress = messages.groupBy { it.originatingAddress ?: "" }

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            try {
                val cfg = repository.currentConfig()
                val customLast4s = (cfg.customCards.map { it.last4 } +
                    cfg.customCards.flatMap { it.addonLast4s } +
                    CARDS.flatMap { it.addonLast4s }  // built-in add-ons e.g. HSBC 7369/9072
                ).toSet()
                // Build name-fragment→last4 for bill SMS that carry no last-4 digits
                // (Kotak relay, HDFC direct bill). Key = uppercase name fragment in SMS body.
                val nameToLast4 = buildNameToLast4Map(cfg.customCards)

                for ((sender, parts) in byAddress) {
                    val senderUp = sender.uppercase()
                    val body = parts.joinToString("") { it.messageBody }
                    val matchesKnownSender = KNOWN_SENDER_FRAGMENTS.any { senderUp.contains(it) }
                    val matchesCustomLast4 = customLast4s.any { body.contains(it) }
                    val matchesBillKeyword = body.contains("bill", ignoreCase = true) ||
                        body.contains("total due", ignoreCase = true)
                    if (!matchesKnownSender && !matchesCustomLast4 && !matchesBillKeyword) continue

                    val ts = parts.firstOrNull()?.timestampMillis ?: System.currentTimeMillis()
                    val smsDate = Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()).toLocalDate()
                    processBody(body, smsDate, customLast4s, nameToLast4, senderUp,
                        "sms-live:$senderUp:$ts:${body.hashCode()}", Instant.ofEpochMilli(ts).toString())
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private suspend fun processBody(
        body: String,
        smsDate: LocalDate,
        customLast4s: Set<String>,
        nameToLast4: Map<String, String> = emptyMap(),
        sender: String = "",
        eventKey: String = "",
        arrivedAt: String? = null,
    ) {
        val results = parseSmsBlock(body, smsDate, customLast4s, nameToLast4, sender)
        for (result in results) {
            when (result) {
                is ParseResult.Success -> {
                    val tx = repository.insertFromSms(
                        last4     = result.last4,
                        merchant  = result.merchant,
                        amount    = result.amount,
                        date      = result.date,
                        time      = result.time,
                        eventKey = "$eventKey:${result.date}:${result.amount}:${result.merchant}",
                        sender = sender,
                        arrivedAt = arrivedAt,
                        avl = result.avl,
                        fuelPaymentMode = result.fuelPaymentMode,
                    ) ?: continue

                    val suspect = repository.findSuspectDuplicateFor(tx)
                    if (suspect != null) {
                        notifier.showDuplicateAlert(tx, suspect.reason)
                    } else {
                        notifier.show(tx)
                    }
                }
                is ParseResult.Alert -> {
                    val alert = repository.insertAlertFromSms(result) ?: continue
                    notifier.showTransactionAlert(alert)
                }
                is ParseResult.BillDue -> {
                    repository.recordBillDue(result.last4, result.amountDue, result.dueDate, result.billDate)
                }
                is ParseResult.BillPayment -> {
                    repository.recordBillPayment(result.last4, result.amountPaid, result.payDate)
                }
                is ParseResult.Failure -> Unit
            }
        }
    }
}
