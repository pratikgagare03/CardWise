package `in`.pratik.smartexpenses.engine

// ─────────────────────────────────────────────────────────────────────────────
// SmsParser.kt
//
// Kotlin port of engine.js parseSmsText / parseOne / buildTx.
// Pure functions — no Android dependencies — so they can be unit-tested on JVM.
// ─────────────────────────────────────────────────────────────────────────────

import java.time.LocalDate

sealed class ParseResult {
    data class Success(
        val last4: String,
        val merchant: String,
        val amount: Double,
        val date: LocalDate,
        val time: String,     // "HH:mm:ss" or "" (HSBC messages carry no time)
        val avl: Double? = null,
        val fuelPaymentMode: FuelPaymentMode = FuelPaymentMode.UNKNOWN,
    ) : ParseResult()

    data class Alert(
        val type: AlertType,
        val last4: String,
        val amount: Double,
        val date: LocalDate,
        val time: String,
        val merchant: String,
        val details: String,
    ) : ParseResult()

    data class BillDue(
        val last4: String,
        val amountDue: Double,
        val dueDate: LocalDate,
        val billDate: LocalDate,
    ) : ParseResult()

    data class BillPayment(
        val last4: String,
        val amountPaid: Double,
        val payDate: LocalDate,
    ) : ParseResult()

    data class Failure(val reason: String) : ParseResult()
}

private fun normYear(y: Int) = if (y < 100) 2000 + y else y

private val MONTH_MAP = mapOf(
    "JAN" to 1, "FEB" to 2, "MAR" to 3, "APR" to 4, "MAY" to 5, "JUN" to 6,
    "JUL" to 7, "AUG" to 8, "SEP" to 9, "OCT" to 10, "NOV" to 11, "DEC" to 12,
)

private fun buildDate(dd: String, mm: String, yy: String): LocalDate? = runCatching {
    val monthInt = mm.toIntOrNull() ?: MONTH_MAP[mm.uppercase().take(3)] ?: return null
    LocalDate.of(normYear(yy.toInt()), monthInt, dd.toInt())
}.getOrNull()

private fun cleanMerchant(s: String) =
    s.replace(Regex("""\s+"""), " ").trim().trimEnd('.').trimEnd()

/** Extract date from YYYY-MM-DD, dd/MM/yyyy, dd-MM-yyyy, or dd-MMM-yyyy anywhere in SMS. */
private fun extractDateFromText(text: String, fallback: LocalDate): LocalDate {
    val isoMatch = Regex("""\b(20\d{2})[\/\-](\d{1,2})[\/\-](\d{1,2})\b""").find(text)
    if (isoMatch != null) {
        runCatching {
            LocalDate.of(isoMatch.groupValues[1].toInt(), isoMatch.groupValues[2].toInt(), isoMatch.groupValues[3].toInt())
        }.getOrNull()?.let { return it }
    }
    val numMatch = Regex("""\b(\d{1,2})[\/\-](\d{1,2})[\/\-](\d{2,4})\b""").find(text)
    if (numMatch != null) {
        buildDate(numMatch.groupValues[1], numMatch.groupValues[2], numMatch.groupValues[3])?.let { return it }
    }
    val txtMatch = Regex("""\b(\d{1,2})[\/\-\s]([A-Za-z]{3,9})[\/\-\s](\d{2,4})\b""").find(text)
    if (txtMatch != null) {
        buildDate(txtMatch.groupValues[1], txtMatch.groupValues[2], txtMatch.groupValues[3])?.let { return it }
    }
    return fallback
}

private fun extractTimeFromText(text: String): String =
    Regex("""(?<!\d)(?=(\d{1,2}:\d{2}:\d{2}))""").findAll(text)
        .map { it.groupValues[1] }
        .lastOrNull(::isValidClockTime)
        ?: ""

/** Parses refund, reversal, or declined/failed transaction SMS (never matches bill payments or cashback). */
private fun parseAlertSms(seg: String, fallbackDate: LocalDate): ParseResult? {
    val lower = seg.lowercase()
    // Exclude card bill payments, due reminders, cashback credits, OTPs, and KYC declines
    val ignoreKeywords = listOf(
        "otp", "one time password", "due on", "minimum amount", "received a payment",
        "has been received towards", "cashback", "congratulations", "bill ready",
        "e-statement", "statement", "kyc verification", "add-on credit card"
    )
    if (ignoreKeywords.any { lower.contains(it) }) return null

    val isRefund = listOf("refund", "revers", "credited back", "credit back", "adjusted against", "credit adjustment")
        .any { lower.contains(it) }
    val isDeclined = listOf("declined", "transaction failed", "txn failed", "unsuccessful", "not completed")
        .any { lower.contains(it) }

    if (!isRefund && !isDeclined) return null
    if (!lower.contains("card") && !lower.contains("hsbc") && !lower.contains("axis")) return null

    val cardMatch = Regex("""(?:xx|XX|\*+|ending\s+(?:with\s+)?|card\s+(?:no\.?\s*)?)(\d{4})\b""", RegexOption.IGNORE_CASE).find(seg)
        ?: return null
    val last4 = cardMatch.groupValues[1]

    val amountMatch = Regex("""(?:INR|Rs\.?)\s*([\d,]*(?:\.\d+)?)""", RegexOption.IGNORE_CASE).find(seg)
        ?: return null
    val amount = amountMatch.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
    if (amount <= 0.0) return null

    val date = extractDateFromText(seg, fallbackDate)
    val time = extractTimeFromText(seg)
    val merchantMatch = Regex(
        """\b(?:at|from|by)\s+([A-Za-z0-9][A-Za-z0-9 &*._-]{1,35}?)(?=\s+(?:on|for|using|via|to|with|Avl|Not|has|was|is|&|\.|$))""",
        RegexOption.IGNORE_CASE
    ).find(seg)
    val merchant = merchantMatch?.groupValues?.get(1)?.let(::cleanMerchant) ?: ""

    return ParseResult.Alert(
        type     = if (isRefund) AlertType.REFUND else AlertType.DECLINED,
        last4    = last4,
        amount   = amount,
        date     = date,
        time     = time,
        merchant = merchant,
        details  = cleanMerchant(seg).take(140),
    )
}

/** Tries to parse a single HSBC SMS segment. */
private fun parseHsbc(seg: String): ParseResult {
    val m = Regex(
        """HSBC\s+Credit\s+Card\s+(?:xx|XX|\*+)?(\d{4})\s+used\s+at\s+(.+?)\s+for\s+INR\s*([\d,]+(?:\.\d+)?)\s+on\s+(\d{1,2})[\/\-](\d{1,2})[\/\-](\d{2,4})""",
        RegexOption.IGNORE_CASE
    ).find(seg) ?: return ParseResult.Failure("HSBC message format not recognised.")
    val amount = m.groupValues[3].replace(",", "").toDoubleOrNull()
        ?: return ParseResult.Failure("Could not read amount from HSBC SMS.")
    val date = buildDate(m.groupValues[4], m.groupValues[5], m.groupValues[6])
        ?: return ParseResult.Failure("Could not read date from HSBC SMS.")
    val avl = Regex("""(?:Avl|Available)\s+limit\s*:?\s*INR\s*([\d,]+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
        .find(seg)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()
    val merchant = cleanMerchant(m.groupValues[2])
    return ParseResult.Success(
        m.groupValues[1], merchant, amount, date, "", avl,
        inferFuelPaymentMode(seg, merchant),
    )
}

/** Tries to parse a single Axis SMS segment (Airtel Axis or Supermoney). */
private fun parseAxis(seg: String): ParseResult {
    val amountMatch = Regex("""Spent\s+INR\s*([\d,]+(?:\.\d+)?)""", RegexOption.IGNORE_CASE).find(seg)
        ?: return ParseResult.Failure("Axis message format not recognised.")
    val cardMatch = Regex("""(?:XX|xx|\*+)(\d{4})""").find(seg)
        ?: return ParseResult.Failure("Could not find card digits in Axis SMS.")
    val dateMatch = Regex("""(\d{1,2})[-\/](\d{1,2})[-\/](\d{2,4})\s+(\d{1,2}:\d{2}:\d{2})\s*IST""", RegexOption.IGNORE_CASE).find(seg)
        ?: return ParseResult.Failure("Could not read date/time from Axis SMS.")

    val amount = amountMatch.groupValues[1].replace(",", "").toDoubleOrNull()
        ?: return ParseResult.Failure("Could not read amount from Axis SMS.")
    val date = buildDate(dateMatch.groupValues[1], dateMatch.groupValues[2], dateMatch.groupValues[3])
        ?: return ParseResult.Failure("Could not read date from Axis SMS.")
    val time = dateMatch.groupValues[4]

    // Everything after the timestamp up to "Avl" or "Not you" is the merchant.
    var rest = seg.substring(dateMatch.range.last + 1)
        .split(Regex("""Avl\b|Not\s+you""", RegexOption.IGNORE_CASE))[0]
    rest = rest.replace(Regex("""^\s*(?:at\s+)?""", RegexOption.IGNORE_CASE), "")

    val avl = Regex("""(?:Avl|Available)\s+limit\s*:?\s*INR\s*([\d,]+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
        .find(seg)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()
    val merchant = cleanMerchant(rest)
    return ParseResult.Success(
        cardMatch.groupValues[1], merchant, amount, date, time, avl,
        inferFuelPaymentMode(seg, merchant),
    )
}

/**
 * Parses credit card bill due alerts and bill payment confirmations.
 *
 * Handles three SMS families:
 *  A. Direct bank SMS containing last-4 digits (Axis, HSBC, HDFC standard).
 *     e.g. "PAYMENT OF Rs. 4389.00 RECEIVED TOWARDS YOUR CREDIT CARD ENDING WITH 4250 ON 1-11-2026"
 *  B. HDFC direct bill SMS: "Total due Rs. 28,637 by 04-12-2026" (no "credit card" text, no last-4).
 *  C. Kotak relay SMS for other banks:
 *     "Bill of INR 28637.00 for HDFC BANK CREDIT CARD has been generated. Pay 3 days before 04-Dec-2026"
 *     "Bill of INR 34404.03 for SBI Card has been generated. Pay 3 days before 10-Dec-2026"
 *     (no last-4 — resolved via [nameToLast4] e.g. "HDFC BANK" -> "4250", "SBI" -> "6592")
 *
 * @param nameToLast4 bank-name fragment (uppercase) → card last-4 for Kotak relay & HDFC direct SMS.
 */
private fun parseBillSms(
    text: String,
    fallbackDate: LocalDate,
    nameToLast4: Map<String, String> = emptyMap(),
    sender: String = "",
): ParseResult? {
    val lower = text.lowercase()

    // ── Family C: Kotak relay SMS ─────────────────────────────────────────────
    // "Bill of INR 28637.00 for HDFC BANK CREDIT CARD has been generated. Pay 3 days before 04-Dec-2026"
    if (lower.contains("bill of") && lower.contains("generated") && lower.contains("before")) {
        val amtMatch = Regex("""(?:INR|Rs\.?)\s*([\d,]+(?:\.\d+)?)""", RegexOption.IGNORE_CASE).find(text)
            ?: return null
        val amountDue = amtMatch.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
        if (amountDue <= 0.0) return null
        // The relay SMS says "Pay 3 days before <actual due date>" so actual due = reminderDate + 3
        val dueSegment = Regex("""\bbefore\s+(.{6,20})""", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1) ?: text
        val reminderDate = extractDateFromText(dueSegment, fallbackDate)
        val dueDate = reminderDate.plusDays(3)
        val last4 = nameToLast4.entries.firstOrNull { (name, _) -> lower.contains(name.lowercase()) }?.value
            ?: return null
        return ParseResult.BillDue(last4, amountDue, dueDate, fallbackDate)
    }

    // ── Family B: HDFC direct bill SMS ───────────────────────────────────────
    // "Total due Rs. 28,637 by 04-12-2026"
    // This SMS carries no bank name — resolved by sender (e.g. "HDFCBK") or nameToLast4.
    if (lower.contains("total due") && !lower.contains("credit card")) {
        val amtMatch = Regex("""[Tt]otal\s+due\s+(?:INR|Rs\.?)\s*([\d,]+(?:\.\d+)?)""").find(text)
            ?: return null
        val amountDue = amtMatch.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
        if (amountDue <= 0.0) return null
        val dueSegment = Regex("""\bby\s+(.{6,20})""", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1) ?: text
        val dueDate = extractDateFromText(dueSegment, fallbackDate)
        // Resolve last-4 from sender code first, then nameToLast4 body scan
        val senderUp = sender.uppercase()
        val last4 = when {
            senderUp.contains("HDFCBK") || senderUp.contains("HDFCCC") ->
                nameToLast4.entries.firstOrNull { (n, _) -> n.contains("hdfc") }?.value
            senderUp.contains("SBICRD") || senderUp.contains("SBICC") ->
                nameToLast4.entries.firstOrNull { (n, _) -> n.contains("sbi") }?.value
            else -> nameToLast4.entries.firstOrNull { (name, _) -> lower.contains(name.lowercase()) }?.value
        } ?: return null
        return ParseResult.BillDue(last4, amountDue, dueDate, fallbackDate)
    }

    // ── Family A: standard SMS containing "credit card" ──────────────────────
    if (!lower.contains("credit card")) return null

    // Try to extract last-4 from the SMS text directly
    val cardMatch = Regex(
        """(?:ending\s+with\s+|ending\s+|xx|XX|\*+|credit\s+card\s+(?:no\.?\s*)?)(\d{4})\b""",
        RegexOption.IGNORE_CASE
    ).find(text)
    val last4 = cardMatch?.groupValues?.get(1)
        ?: nameToLast4.entries.firstOrNull { (name, _) -> lower.contains(name.lowercase()) }?.value
        ?: return null   // Can't identify the card

    // 1. Payment received
    // "PAYMENT OF Rs. 4389.00 RECEIVED TOWARDS YOUR CREDIT CARD ENDING WITH 4250"
    // "Payment of INR 23539.67 has been received towards your Axis Bank Credit Card XX1738"
    if ((lower.contains("payment") && lower.contains("received")) ||
        lower.contains("has been received towards")) {
        val amtMatch = Regex("""(?:INR|Rs\.?)\s*([\d,]+(?:\.\d+)?)""", RegexOption.IGNORE_CASE).find(text)
            ?: return null
        val amt = amtMatch.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
        if (amt <= 0.0) return null
        val payDate = extractDateFromText(text, fallbackDate)
        return ParseResult.BillPayment(last4, amt, payDate)
    }

    // 2. Bill ready / Payment due SMS
    val isBillDue = (lower.contains("bill ready") && lower.contains("total due")) ||
        (lower.contains("payment of") && lower.contains("is due on")) ||
        (lower.contains("total due") && lower.contains("by"))
    if (!isBillDue) return null

    val amtMatch = Regex("""(?:Total\s+due|Payment\s+of)\s+(?:INR|Rs\.?)\s*([\d,]+(?:\.\d+)?)""", RegexOption.IGNORE_CASE).find(text)
        ?: return null
    val amountDue = amtMatch.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
    if (amountDue <= 0.0) return null

    val dueSegment = Regex("""\b(?:by|due\s+on)\s+(.{6,20})""", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)
        ?: text
    val dueDate = extractDateFromText(dueSegment, fallbackDate)
    return ParseResult.BillDue(last4, amountDue, dueDate, fallbackDate)
}

/** Generic spend parser for user-added custom cards (HDFC, SBI, ICICI, Kotak, etc.). */
private fun parseGenericCustomCard(
    text: String,
    customLast4s: Set<String>,
    fallbackDate: LocalDate,
): ParseResult.Success? {
    if (customLast4s.isEmpty()) return null
    val lower = text.lowercase()
    val ignoreKeywords = listOf(
        "otp", "one time password", "due on", "minimum amount", "received a payment",
        "has been received", "cashback", "congratulations", "bill ready", "e-statement",
        "statement", "declined", "failed", "unsuccessful", "refund", "revers",
    )
    if (ignoreKeywords.any { lower.contains(it) }) return null

    val spendKeywords = listOf("spent", "used", "debited", "txn of", "transaction of", "purchase", "charged")
    if (spendKeywords.none { lower.contains(it) }) return null

    val cardMatch = Regex(
        """(?:xx|XX|\*+|ending\s+(?:with\s+)?|card\s+(?:no\.?\s*)?|xxxx[-\s]?)(\d{4})\b""",
        RegexOption.IGNORE_CASE
    ).findAll(text).firstOrNull { it.groupValues[1] in customLast4s } ?: return null

    val amountMatch = Regex("""(?:INR|Rs\.?)\s*([\d,]+(?:\.\d+)?)""", RegexOption.IGNORE_CASE).find(text)
        ?: return null
    val amount = amountMatch.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
    if (amount <= 0.0) return null

    val date = extractDateFromText(text, fallbackDate)
    val time = extractTimeFromText(text)
    val merchantMatch = Regex(
        """\b(?:at|on|to|towards)\s+([A-Za-z0-9][A-Za-z0-9 &*._-]{1,35}?)(?=\s+(?:on|for|using|via|Avl|Not|has|was|is|&|\.|$))""",
        RegexOption.IGNORE_CASE
    ).find(text)
    val merchant = merchantMatch?.groupValues?.get(1)?.let(::cleanMerchant)
        ?.takeIf { !it.matches(Regex("""\d{1,2}[/-]\d{1,2}[/-]\d{2,4}""")) }
        ?: "Card Spend"

    return ParseResult.Success(
        cardMatch.groupValues[1], merchant, amount, date, time,
        fuelPaymentMode = inferFuelPaymentMode(text, merchant),
    )
}

/**
 * Entry point. Splits a pasted block into individual SMS segments and parses each.
 *
 * @param customLast4s last-4 digits of user-configured custom cards (for spend parsing).
 * @param nameToLast4  bank-name fragment → last-4, used for bill SMS that carry no last-4
 *                     (Kotak relay, HDFC direct bill). e.g. mapOf("hdfc bank" to "4250", "sbi" to "6592")
 * @param sender       SMS originating address (e.g. "HDFCBK"), used to disambiguate bill SMS
 *                     that carry no bank name (e.g. HDFC "Total due Rs. X by DD-MM-YYYY").
 */
fun parseSmsBlock(
    text: String,
    fallbackDate: LocalDate = LocalDate.now(),
    customLast4s: Set<String> = emptySet(),
    nameToLast4: Map<String, String> = emptyMap(),
    sender: String = "",
): List<ParseResult> {
    // Check for credit card bill due / payment received first
    parseBillSms(text, fallbackDate, nameToLast4, sender)?.let { return listOf(it) }

    // Check if the whole text is a refund/reversal/declined alert SMS
    parseAlertSms(text, fallbackDate)?.let { return listOf(it) }

    // Split on the leading token that starts each known spend SMS type.
    // Also match "Spent Rs." (HDFC Bank Card format) alongside "Spent INR" (Axis format).
    val splitRe = Regex("""HSBC\s+Credit\s+Card|Spent\s+(?:INR|Rs\.?)""", RegexOption.IGNORE_CASE)
    val positions = splitRe.findAll(text).map { it.range.first }.toList()
    if (positions.isEmpty()) {
        parseGenericCustomCard(text, customLast4s, fallbackDate)?.let { return listOf(it) }
        return listOf(ParseResult.Failure("No card spend message found in that text."))
    }

    val parsed = positions.mapIndexed { i, start ->
        val end = if (i + 1 < positions.size) positions[i + 1] else text.length
        val seg = text.substring(start, end).replace("\r", "")
        when {
            seg.trimStart().startsWith("HSBC", ignoreCase = true) -> parseHsbc(seg)
            // "Spent Rs." without IST timestamp = not Axis → try generic custom
            seg.contains("IST", ignoreCase = true) -> parseAxis(seg)
            else -> parseGenericCustomCard(seg, customLast4s, fallbackDate)
                ?: ParseResult.Failure("No matching card pattern.")
        }
    }
    if (parsed.all { it is ParseResult.Failure } && customLast4s.isNotEmpty()) {
        parseGenericCustomCard(text, customLast4s, fallbackDate)?.let { return listOf(it) }
    }
    return parsed
}
