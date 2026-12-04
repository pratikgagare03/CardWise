package `in`.pratik.smartexpenses.engine

// ─────────────────────────────────────────────────────────────────────────────
// CashbackEngine.kt
//
// Kotlin port of engine.js.  Pure functions, no Android dependencies.
// All amounts are unrounded Doubles (Axis rounds down per transaction in reality).
// ─────────────────────────────────────────────────────────────────────────────

import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.floor

// ── Date helpers ──────────────────────────────────────────────────────────────

private val ISO = DateTimeFormatter.ISO_LOCAL_DATE

fun LocalDate.toIso(): String = format(ISO)
fun String.toLocalDate(): LocalDate = LocalDate.parse(this, ISO)

/** Cycle that contains [date] for a card whose statement closes on [stmtDay].
 *  If [stmtDay] <= 0, uses the calendar month (1st to last day of month). */
fun cycleOf(date: LocalDate, stmtDay: Int): Pair<LocalDate, LocalDate> {
    if (stmtDay <= 0) {
        return date.withDayOfMonth(1) to date.withDayOfMonth(date.lengthOfMonth())
    }
    val end = if (date.dayOfMonth <= stmtDay)
        date.withDayOfMonth(stmtDay)
    else
        date.plusMonths(1).withDayOfMonth(stmtDay)
    val start = end.minusMonths(1).withDayOfMonth(stmtDay).plusDays(1)
    return start to end
}

fun daysBetween(a: LocalDate, b: LocalDate): Long = ChronoUnit.DAYS.between(a, b)

// ── Card definitions ──────────────────────────────────────────────────────────

enum class CardId { AIRTEL, HSBC, SUPER }

data class CardDef(
    val id: CardId,
    val name: String,
    val short: String,
    val last4: String,
    val stmtDay: Int,
    val annualFee: Int,          // 0 for lifetime-free
    val feeWaiverSpend: Int?,    // null = no waiver
    /** Additional last-4 digits of add-on / supplementary cards on this account. */
    val addonLast4s: List<String> = emptyList(),
)

val CARDS = listOf(
    CardDef(CardId.AIRTEL, "Airtel Axis RuPay",    "Airtel Axis",  "1738", 11, 589,  200_000),
    CardDef(CardId.HSBC,   "HSBC Live+ Visa",      "HSBC Live+",   "6291",  9, 1180, 200_000,
            addonLast4s = listOf("7369", "9072")),
    CardDef(CardId.SUPER,  "Axis Supermoney",       "Supermoney",   "9180", 15, 0,    null),
)

/** Returns the primary CardDef for a given last-4, checking add-on cards too. */
fun cardByLast4(last4: String): CardDef? =
    CARDS.find { it.last4 == last4 || it.addonLast4s.contains(last4) }
fun cardById(id: CardId): CardDef = CARDS.first { it.id == id }

// ── Category & channel ────────────────────────────────────────────────────────

enum class Category {
    FOOD, TANISHQ,
    /** Legacy values are retained so older backups and merchant-memory entries remain readable. */
    DINING, GROCERY, SHOPPING,
    SHOPPING_ONLINE, UTILITY, AIRTEL, FUEL, OTHER, INSURANCE_EDU, NOREWARD, UNSORTED;

    val label: String get() = when (this) {
        FOOD, DINING, GROCERY, SHOPPING -> "Food, grocery & in-store shopping"
        TANISHQ         -> "Tanishq"
        SHOPPING_ONLINE -> "Shopping online (Amazon/Flipkart/Myntra — no HSBC 10%)"
        UTILITY         -> "Utility bill"
        AIRTEL          -> "Airtel bill"
        FUEL            -> "Fuel"
        OTHER           -> "Other spend"
        INSURANCE_EDU   -> "Insurance / Education (no cashback, counts for waiver)"
        NOREWARD        -> "Excluded (rent, wallet load, gift card, EMI)"
        UNSORTED        -> "Not sorted yet"
    }

    companion object {
        val editable: List<Category> = entries.filterNot { it in setOf(DINING, GROCERY, SHOPPING) }
    }
}

fun Category.canonical(): Category = when (this) {
    Category.DINING, Category.GROCERY, Category.SHOPPING -> Category.FOOD
    else -> this
}

enum class Channel { NORMAL, THANKS, SUPERAPP;
    val label: String get() = when (this) {
        NORMAL   -> "Normal payment"
        THANKS   -> "Airtel Thanks App"
        SUPERAPP -> "super.money app"
    }
}

enum class FuelPaymentMode { UNKNOWN, BPCL_POS, RUPAY_UPI }

fun inferFuelPaymentMode(message: String, merchant: String): FuelPaymentMode {
    val isBpclMerchant = listOf("BPCL", "BHARAT PETROLEUM", "CHAITANYA PETROLEUM")
        .any { merchant.contains(it, ignoreCase = true) }
    if (!isBpclMerchant) return FuelPaymentMode.UNKNOWN
    return if (Regex("""\bUPI\b""", RegexOption.IGNORE_CASE).containsMatchIn(message)) {
        FuelPaymentMode.RUPAY_UPI
    } else {
        FuelPaymentMode.BPCL_POS
    }
}

private val KEYWORD_RULES: List<Pair<Category, List<String>>> = listOf(
    Category.NOREWARD        to listOf(
        "RENT", "CRED RENT", "NOBROKER", "HOUSING", "WALLET", "ADD MONEY",
        "GIFT", "GYFTR", "WOOHOO", "EMI", "LOAN", "CASH ADVANCE", "FASTAG", "NHAI",
    ),
    Category.INSURANCE_EDU   to listOf("INSURANCE", "LIC ", "SCHOOL", "COLLEGE", "TUITION"),
    Category.AIRTEL          to listOf("AIRTEL"),
    Category.UTILITY         to listOf(
        "UTILIT", "ELECTRIC", "MSEDCL", "MAHADISCOM", "BESCOM", "TORRENT", "GAS ", "WATER",
        "BROADBAND", "BBPS", "MOBIKWIK", "PAYTM BILL", "GPAY UTIL", "BILL PAY", "BILLPAY",
        "RECHARGE", "DTH", "TATA PLAY", "PIPED GAS", "MAHANAGAR",
    ),
    // Generic Amazon/Flipkart descriptors are ambiguous (grocery vs marketplace), so they
    // deliberately stay in Pending. Explicit grocery services are recognized below.
    Category.TANISHQ         to listOf("TANISHQ"),
    Category.SHOPPING_ONLINE to listOf("MYNTRA", "AJIO", "NYKAA", "MEESHO", "TATA CLIQ", "SNAPDEAL", "SHOPSY"),
    Category.FOOD            to listOf(
        "ZOMATO", "SWIGGY", "RESTAURANT", "CAFE", "COFFEE", "STARBUCKS", "MCDONALD", "DOMINO",
        "PIZZA", "KFC", "BURGER", "BAKERY", "DINE", "HOTEL", "DHABA", "KITCHEN", "KITC", "FOOD",
        "SNACK", " SNA", "CHAI", "TEA POT", "TEA ", "AASWAD", "EATING", "BIRYANI", "CANTEEN",
        "DABBA", "BARBEQUE", "HALDIRAM", "CHAAYOS", "THALI", "UDUPI", "TIFFIN", "SWEETS", "DOSA",
    ),
    Category.FOOD            to listOf("FLIPKART MINUTES", "FLIPKARTMINUTES", "AMAZON NOW", "AMAZON FRESH", "AMAZONFRESH", "BLINKIT", "ZEPTO", "BIGBASKET", "BB DAILY", "INSTAMART", "DMART", "AVENUE SUPERMARTS", "GROCER", "SUPERMARKET", "JIOMART", "FRESH", "NATURE'S BASKET"),
    Category.FUEL            to listOf("PETROL", "FUEL", "HPCL", "BPCL", "IOCL", "INDIAN OIL", "SHELL", "NAYARA"),
    Category.FOOD            to listOf("RELIANCE", "CROMA", "VIJAY SALES", "DECATHLON", "LIFESTYLE", "WESTSIDE", "PANTALOON", "SHOPPERS STOP", "MAX FASHION"),
)

/** Normalises a merchant name to a stable map key. */
fun merchantKey(merchant: String): String =
    merchant.uppercase().replace(Regex("""[.\/$#\[\]]"""), "_").trim()

/**
 * Returns (category, needsConfirmation).
 * Memory hits and explicit keyword matches (Zomato, Swiggy, Hotel, Utilities, Amazon/Flipkart/Myntra)
 * are categorized automatically (needsConfirmation = false). Unknown merchants stay UNSORTED (true).
 */
fun guessCategory(merchant: String, memory: Map<String, Category>): Pair<Category, Boolean> {
    val key = merchantKey(merchant)
    val explicitGroceryService = listOf("FLIPKART MINUTES", "FLIPKARTMINUTES", "AMAZON NOW", "AMAZON FRESH", "AMAZONFRESH")
        .any { key.contains(it) }
    if (explicitGroceryService) return Category.FOOD to false
    if (key.contains("TANISHQ")) return Category.TANISHQ to false
    memory[key]?.let { return it.canonical() to false }
    val padded = " $key "
    for ((cat, words) in KEYWORD_RULES) {
        if (words.any { padded.contains(it) }) return cat to false
    }
    if (key.contains("AMAZON") || key.contains("FLIPKART")) return Category.UNSORTED to true
    return Category.UNSORTED to true
}

fun defaultChannel(card: CardId, category: Category): Channel = when {
    card == CardId.AIRTEL && category == Category.AIRTEL -> Channel.THANKS
    card == CardId.SUPER                                 -> Channel.SUPERAPP
    else                                                 -> Channel.NORMAL
}

fun defaultChannel(cardKey: String, category: Category): Channel =
    runCatching { CardId.valueOf(cardKey) }.getOrNull()?.let { defaultChannel(it, category) }
        ?: Channel.NORMAL

// ── Cashback rule classifier ───────────────────────────────────────────────────

/** Date from which HSBC widened categories to include shopping + utility. */
val HSBC_NEW_FROM: LocalDate = LocalDate.of(2026, 7, 26)

/** Older records remain in history but do not influence card comparisons. */
val COMPARE_HISTORY_START: LocalDate = LocalDate.of(2026, 11, 1)

enum class Kind { ACCEL, BASE, A25, U10, S3, NONE }

data class CustomCardDef(
    val id: String,              // e.g. "CUSTOM_4250"
    val name: String,            // e.g. "HDFC Tata Neu"
    val last4: String,           // 4 digits (primary)
    val stmtDay: Int = 15,       // 1..28, or 0 for calendar month (debit cards)
    val baseRatePct: Double = 1.0,
    val monthlyCap: Double? = null,
    val perTxCap: Double? = null,
    val isDebit: Boolean = false,
    /** RuPay card — UPI spends earn cashback (unlike Visa/Mastercard which exclude UPI). */
    val isRuPay: Boolean = false,
    val dueDay: Int? = null,
    val feeWaiverSpend: Int? = null,
    val annualFee: Int = 0,
    val anniversary: LocalDate? = null,
    val yearOffset: Double = 0.0,
    /** Add-on / supplementary card last-4s whose spends aggregate into this card's bill. */
    val addonLast4s: List<String> = emptyList(),
    /** SBI BPCL Octane fuel reward value, separate from the surcharge waiver. */
    val fuelRatePct: Double = 0.0,
    /** Reward-value cap for fuel in a statement cycle. */
    val fuelMonthlyCap: Double? = null,
    /** SBI Reward Points earned per ₹100 of eligible BPCL fuel spend. */
    val fuelRewardPointsPer100: Double = 0.0,
    /** Rupee value of one BPCL fuel reward point. */
    val fuelRewardPointValueInr: Double = 0.0,
    /** Fuel surcharge charged as a percentage of the transaction amount. */
    val fuelSurchargeRatePct: Double = 0.0,
    /** Percentage of the fuel surcharge waived for eligible transactions. */
    val fuelSurchargeWaiverPct: Double = 0.0,
    /** Maximum fuel surcharge waiver per statement cycle. */
    val fuelSurchargeWaiverCap: Double? = null,
    /** Maximum transaction amount eligible for a fuel surcharge waiver. */
    val fuelSurchargeWaiverMaxTransaction: Double? = null,
    /** GST charged on the fuel surcharge; it is not waived. */
    val fuelSurchargeGstPct: Double = 18.0,
    /** Partner Tata brand reward for Tanishq: 5% Infinity or 2% Plus. */
    val tanishqRatePct: Double = 0.0,
    /** NeuCoins are reward points, so keep them out of the dashboard's cash total. */
    val rewardsArePoints: Boolean = false,
    /** Display name for non-cash rewards such as NeuCoins or EDGE Reward points. */
    val rewardPointsLabel: String = "Reward points",
    /** User confirmed this custom-card rate against their current card terms. */
    val rateVerified: Boolean = false,
    /** Import this primary card's purchases from Gmail when SMS alerts are unavailable. */
    val emailSyncPrimary: Boolean = false,
)

fun CustomCardDef.fuelRewardValueRatePct(): Double {
    if (fuelMonthlyCap != null && fuelMonthlyCap <= 0.0) return 0.0
    return if (fuelRewardPointsPer100 > 0.0) {
        fuelRewardPointsPer100 * fuelRewardPointValueInr
    } else fuelRatePct
}

fun CustomCardDef.fuelNetReturnRatePct(paymentMode: FuelPaymentMode): Double {
    val surchargePct = if (paymentMode == FuelPaymentMode.RUPAY_UPI) {
        0.0
    } else {
        fuelSurchargeRatePct.coerceAtLeast(0.0)
    }
    val canWaive = paymentMode == FuelPaymentMode.BPCL_POS &&
        fuelSurchargeWaiverPct > 0.0 &&
        (fuelSurchargeWaiverCap == null || fuelSurchargeWaiverCap > 0.0) &&
        (fuelSurchargeWaiverMaxTransaction == null || fuelSurchargeWaiverMaxTransaction > 0.0)
    val waiverPct = if (canWaive) surchargePct * fuelSurchargeWaiverPct / 100.0 else 0.0
    val gstPct = surchargePct * fuelSurchargeGstPct / 100.0
    return fuelRewardValueRatePct() + waiverPct - gstPct
}

data class AppConfig(
    val hsbcNewFrom: LocalDate = HSBC_NEW_FROM,
    val airtelAnniversary: LocalDate? = null,
    val hsbcAnniversary: LocalDate? = null,
    /** Pre-tracking spend to add to yearly fee-waiver totals. */
    val airtelYearOffset: Double = 0.0,
    val hsbcYearOffset: Double = 0.0,
    val salaryDay: Int = 5,
    val cardDueDays: Map<String, Int> = emptyMap(),
    val customCards: List<CustomCardDef> = emptyList(),
    /** Apps Script web app endpoint used for optional Gmail alert sync. */
    val emailSyncUrl: String = "",
    val cardNumberAssignments: Map<String, String> = emptyMap(),
    val compareLastAmount: Double = 1000.0,
    val compareLastType: PayType = PayType.DINING,
)

fun cardDisplayName(cardKey: String, cfg: AppConfig): String =
    runCatching { cardById(CardId.valueOf(cardKey)).short }.getOrNull()
        ?: cfg.customCards.firstOrNull { it.id == cardKey }?.name
        ?: cardKey

fun classify(
    card: CardId,
    category: Category,
    channel: Channel,
    amount: Double,
    date: LocalDate,
    cfg: AppConfig,
): Kind = when (card) {
    CardId.HSBC -> when {
        category == Category.NOREWARD || category == Category.INSURANCE_EDU || category == Category.FUEL -> Kind.NONE
        category.canonical() == Category.FOOD -> Kind.ACCEL
        category == Category.TANISHQ && date >= cfg.hsbcNewFrom -> Kind.ACCEL
        // Online marketplaces (Amazon, Flipkart, Myntra) are excluded from HSBC 10% accel
        category == Category.SHOPPING_ONLINE -> Kind.BASE
        (category == Category.SHOPPING || category == Category.UTILITY) && date >= cfg.hsbcNewFrom -> Kind.ACCEL
        else -> Kind.BASE
    }
    CardId.AIRTEL -> when {
        category == Category.NOREWARD || category == Category.INSURANCE_EDU || category == Category.FUEL -> Kind.NONE
        category == Category.AIRTEL  -> Kind.A25
        category == Category.UTILITY -> Kind.U10
        else -> Kind.BASE
    }
    CardId.SUPER -> when {
        amount < 100.0                               -> Kind.NONE
        category in listOf(Category.NOREWARD, Category.INSURANCE_EDU, Category.FUEL, Category.UTILITY, Category.AIRTEL) -> Kind.NONE
        channel == Channel.SUPERAPP                  -> Kind.S3
        else                                         -> Kind.BASE
    }
}

// ── Per-cycle summary ─────────────────────────────────────────────────────────

data class Transaction(
    val id: String,
    val cardKey: String,             // CardId.name or CustomCardDef.id
    val amount: Double,
    val date: LocalDate,
    val time: String,
    val merchant: String,
    val category: Category,
    val channel: Channel,
    val guessed: Boolean,
    val reviewStatus: String = "",   // "" | "RESOLVED"
    val status: String = "ACTIVE",
    val sources: String = "",
    val avl: Double? = null,
    val outstanding: Double? = null,
    val holder: String? = null,
    val heldMatchId: String? = null,
    val arrivedAt: String? = null,
    val recheckCategory: Boolean = false,
    val fuelPaymentMode: FuelPaymentMode = FuelPaymentMode.UNKNOWN,
) {
    val card: CardId? get() = runCatching { CardId.valueOf(cardKey) }.getOrNull()

    constructor(
        id: String,
        card: CardId,
        amount: Double,
        date: LocalDate,
        time: String,
        merchant: String,
        category: Category,
        channel: Channel,
        guessed: Boolean,
        reviewStatus: String = "",
    ) : this(id, card.name, amount, date, time, merchant, category, channel, guessed, reviewStatus)
}

fun Transaction.isEmailOnlyPrimary(): Boolean {
    val origins = sources.split('|').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
    val hasEmail = "email" in origins || reviewStatus.startsWith("EMAIL", ignoreCase = true)
    return hasEmail && "sms" !in origins && "manual" !in origins &&
        !holder.equals("add-on", ignoreCase = true) &&
        !holder.equals("email-primary", ignoreCase = true)
}

enum class AlertType { REFUND, DECLINED }

data class TransactionAlert(
    val id: String,
    val cardKey: String,
    val type: AlertType,
    val amount: Double,
    val date: LocalDate,
    val time: String,
    val merchant: String,
    val matchedTxId: String?,
    val details: String,
    val status: String,              // "PENDING" | "DISMISSED"
) {
    val card: CardId? get() = runCatching { CardId.valueOf(cardKey) }.getOrNull()

    constructor(
        id: String,
        card: CardId,
        type: AlertType,
        amount: Double,
        date: LocalDate,
        time: String,
        merchant: String,
        matchedTxId: String?,
        details: String,
        status: String,
    ) : this(id, card.name, type, amount, date, time, merchant, matchedTxId, details, status)
}

sealed class CycleSummary {
    abstract val cardKey: String
    open val card: CardId? get() = runCatching { CardId.valueOf(cardKey) }.getOrNull()
    abstract val cycleStart: LocalDate
    abstract val cycleEnd: LocalDate
    abstract val daysLeft: Long
    abstract val totalSpend: Double
    abstract val cashback: Double

    data class Hsbc(
        override val cardKey: String = CardId.HSBC.name,
        override val card: CardId = CardId.HSBC,
        override val cycleStart: LocalDate, override val cycleEnd: LocalDate, override val daysLeft: Long,
        override val totalSpend: Double,
        val accelSpend: Double,
        val baseSpend: Double,
        val capAmount: Double = 1200.0,
        val earned: Double,          // min(10% × accel, cap)
        val room: Double,            // cap − earned
        val spendLeft: Double,       // room / 0.10
        val baseCashback: Double,    // 1.5% × (baseSpend + overflowAccel)
        override val cashback: Double,
    ) : CycleSummary()

    data class Airtel(
        override val cardKey: String = CardId.AIRTEL.name,
        override val card: CardId = CardId.AIRTEL,
        override val cycleStart: LocalDate, override val cycleEnd: LocalDate, override val daysLeft: Long,
        override val totalSpend: Double,
        val baseSpend: Double,
        val airtelBillSpend: Double, // kind A25
        val utilityBillSpend: Double, // kind U10
        val effectiveBase: Double,   // eligible non-bill spend used to determine bill reward caps
        val baseCashback: Double,    // 1% × effectiveBase
        val cap25: Double,           // 2 × baseCashback
        val raw25: Double, val earned25: Double,
        val cap10: Double,           // 1 × baseCashback
        val raw10: Double, val earned10: Double,
        val room25: Double, val spendLeft25: Double,
        val room10: Double, val spendLeft10: Double,
        val lostCashback: Double,
        val needMoreBase: Double,    // extra base spend to fully unlock existing bills
        override val cashback: Double,
    ) : CycleSummary()

    data class Super(
        override val cardKey: String = CardId.SUPER.name,
        override val card: CardId = CardId.SUPER,
        override val cycleStart: LocalDate, override val cycleEnd: LocalDate, override val daysLeft: Long,
        override val totalSpend: Double,
        val superAppSpend: Double,  // kind S3
        val otherSpend: Double,     // kind BASE
        val other1Cashback: Double, // 1% × otherSpend
        val cap3: Double,           // max(₹100, other1Cashback)
        val raw3: Double,
        val earned3: Double,
        val room3: Double,
        val spendLeft3: Double,
        val surplus: Double,        // raw3 − earned3 (carries forward 2 cycles)
        override val cashback: Double,
    ) : CycleSummary()

    data class Custom(
        val def: CustomCardDef,
        override val cardKey: String = def.id,
        override val cycleStart: LocalDate,
        override val cycleEnd: LocalDate,
        override val daysLeft: Long,
        override val totalSpend: Double,
        val eligibleSpend: Double,
        val rawCashback: Double,
        val earned: Double,
        val room: Double?,
        override val cashback: Double,
        val fuelSpend: Double = 0.0,
        val fuelRewardPoints: Double = 0.0,
        val fuelRewardValue: Double = 0.0,
        val fuelSurcharge: Double = 0.0,
        val fuelSurchargeWaiver: Double = 0.0,
        val fuelSurchargeGst: Double = 0.0,
        val fuelNetBenefit: Double = 0.0,
    ) : CycleSummary()
}

fun summarize(card: CardId, txs: List<Transaction>, asOf: LocalDate, cfg: AppConfig): CycleSummary {
    val cardDef = cardById(card)
    val (start, end) = cycleOf(asOf, cardDef.stmtDay)
    val list = txs.filter {
        !it.isEmailOnlyPrimary() && it.reviewStatus !in setOf("EMAIL_DUPLICATE", "SMS_DUPLICATE", "MANUAL_DUPLICATE") &&
            it.cardKey == card.name && it.date in start..end
    }
    val total = list.sumOf { it.amount }
    val daysLeft = daysBetween(asOf, end)

    fun sumWhere(kind: Kind) = list.filter {
        classify(card, it.category, it.channel, it.amount, it.date, cfg) == kind
    }.sumOf { it.amount }

    return when (card) {
        CardId.HSBC -> {
            val accel = sumWhere(Kind.ACCEL)
            val base  = sumWhere(Kind.BASE)
            val cap   = 1200.0
            val raw   = 0.10 * accel
            val earned = raw.coerceAtMost(cap)
            val overflow = (accel - cap / 0.10).coerceAtLeast(0.0)
            val baseCb = 0.015 * (base + overflow)
            CycleSummary.Hsbc(
                cycleStart = start, cycleEnd = end, daysLeft = daysLeft, totalSpend = total,
                accelSpend = accel, baseSpend = base,
                earned = earned, room = cap - earned, spendLeft = (cap - earned) / 0.10,
                baseCashback = baseCb, cashback = earned + baseCb,
            )
        }
        CardId.AIRTEL -> {
            val base = sumWhere(Kind.BASE)
            val a    = sumWhere(Kind.A25)
            val u    = sumWhere(Kind.U10)
            fun earnedPerTransaction(kind: Kind, rate: Double) = list
                .filter { classify(card, it.category, it.channel, it.amount, it.date, cfg) == kind }
                .sumOf { floor(it.amount * rate) }
            val effBase = base
            val B = earnedPerTransaction(Kind.BASE, 0.01)
            val cap25 = 2 * B;  val raw25 = earnedPerTransaction(Kind.A25, 0.25);  val earned25 = raw25.coerceAtMost(cap25)
            val cap10 = B;      val raw10 = earnedPerTransaction(Kind.U10, 0.10);  val earned10 = raw10.coerceAtMost(cap10)
            val need = (maxOf(12.5 * a, 10.0 * u) - effBase).coerceAtLeast(0.0)
            CycleSummary.Airtel(
                cycleStart = start, cycleEnd = end, daysLeft = daysLeft, totalSpend = total,
                baseSpend = base, airtelBillSpend = a, utilityBillSpend = u,
                effectiveBase = effBase, baseCashback = B,
                cap25 = cap25, raw25 = raw25, earned25 = earned25,
                cap10 = cap10, raw10 = raw10, earned10 = earned10,
                room25 = (cap25 - raw25).coerceAtLeast(0.0),
                spendLeft25 = (cap25 - raw25).coerceAtLeast(0.0) / 0.25,
                room10 = (cap10 - raw10).coerceAtLeast(0.0),
                spendLeft10 = (cap10 - raw10).coerceAtLeast(0.0) / 0.10,
                lostCashback = (raw25 - earned25) + (raw10 - earned10),
                needMoreBase = need,
                cashback = B + earned25 + earned10,
            )
        }
        CardId.SUPER -> {
            val s3   = sumWhere(Kind.S3)
            val base = sumWhere(Kind.BASE)
            val other1 = 0.01 * base
            val cap3 = maxOf(100.0, other1)
            val raw3 = 0.03 * s3
            val earned3 = raw3.coerceAtMost(cap3)
            CycleSummary.Super(
                cycleStart = start, cycleEnd = end, daysLeft = daysLeft, totalSpend = total,
                superAppSpend = s3, otherSpend = base,
                other1Cashback = other1, cap3 = cap3, raw3 = raw3, earned3 = earned3,
                room3 = cap3 - earned3, spendLeft3 = (cap3 - earned3) / 0.03,
                surplus = (raw3 - earned3).coerceAtLeast(0.0),
                cashback = other1 + earned3,
            )
        }
    }
}

fun summarizeCustom(def: CustomCardDef, txs: List<Transaction>, asOf: LocalDate): CycleSummary.Custom {
    val (start, end) = cycleOf(asOf, if (def.stmtDay <= 0) 0 else def.stmtDay.coerceIn(1, 28))
    val list = txs.filter {
        !it.isEmailOnlyPrimary() && it.reviewStatus !in setOf("EMAIL_DUPLICATE", "SMS_DUPLICATE", "MANUAL_DUPLICATE") &&
            it.cardKey == def.id && it.date in start..end
    }
    val total = list.sumOf { it.amount }
    // Some BPCL fuel transactions arrive with the individual outlet's trading name rather than
    // BPCL in the SMS merchant field (for example, "Chaitanya Petroleum").
    fun isBpclFuel(tx: Transaction): Boolean = tx.category == Category.FUEL &&
        listOf("BPCL", "BHARAT PETROLEUM", "CHAITANYA PETROLEUM")
            .any { tx.merchant.contains(it, ignoreCase = true) }
    val isAxisPrivilegePoints = def.rewardsArePoints && def.rewardPointsLabel == "EDGE Reward points"
    val eligibleTxs = list.filter { tx ->
        if (isAxisPrivilegePoints) {
            tx.category !in listOf(Category.NOREWARD, Category.INSURANCE_EDU, Category.FUEL, Category.UTILITY, Category.AIRTEL, Category.TANISHQ)
        } else if (def.isDebit) {
            tx.category !in listOf(Category.NOREWARD, Category.INSURANCE_EDU, Category.FUEL, Category.UTILITY, Category.AIRTEL)
        } else {
            tx.category != Category.NOREWARD && tx.category != Category.INSURANCE_EDU &&
                (tx.category != Category.FUEL ||
                    ((def.fuelRatePct > 0.0 || def.fuelRewardPointsPer100 > 0.0) && isBpclFuel(tx)))
        }
    }
    val eligible = eligibleTxs.sumOf { it.amount }
    val rate = def.baseRatePct / 100.0
    val fuelTxs = list.filter(::isBpclFuel)
    val fuelSpend = fuelTxs.sumOf { it.amount }
    val rawFuelPoints = if (def.fuelRewardPointsPer100 > 0.0) {
        fuelTxs.sumOf { it.amount * def.fuelRewardPointsPer100 / 100.0 }
    } else 0.0
    val rawFuelValue = if (def.fuelRewardPointsPer100 > 0.0 && def.fuelRewardPointValueInr > 0.0) {
        rawFuelPoints * def.fuelRewardPointValueInr
    } else {
        fuelTxs.sumOf { it.amount * def.fuelRatePct / 100.0 }
    }
    val fuelRewardValue = def.fuelMonthlyCap?.let { rawFuelValue.coerceAtMost(it.coerceAtLeast(0.0)) }
        ?: rawFuelValue
    val fuelRewardPoints = if (rawFuelValue > 0.0 && rawFuelPoints > 0.0) {
        rawFuelPoints * fuelRewardValue / rawFuelValue
    } else 0.0
    val fuelEarned = when {
        def.rewardsArePoints && rawFuelPoints > 0.0 -> fuelRewardPoints
        else -> fuelRewardValue
    }
    val fuelSurcharge = fuelTxs
        .filter { it.fuelPaymentMode != FuelPaymentMode.RUPAY_UPI }
        .sumOf { it.amount * def.fuelSurchargeRatePct / 100.0 }
    val fuelSurchargeGst = fuelSurcharge * def.fuelSurchargeGstPct / 100.0
    var waiverRoom = def.fuelSurchargeWaiverCap ?: Double.POSITIVE_INFINITY
    var fuelSurchargeWaiver = 0.0
    if (def.fuelSurchargeRatePct > 0.0 && def.fuelSurchargeWaiverPct > 0.0) {
        fuelTxs.asSequence()
            .filter { it.fuelPaymentMode == FuelPaymentMode.BPCL_POS }
            .filter { def.fuelSurchargeWaiverMaxTransaction?.let { limit -> it.amount <= limit } ?: true }
            .sortedWith(compareBy<Transaction> { it.date }.thenBy { it.time }.thenBy { it.id })
            .forEach { tx ->
                val waiver = minOf(
                    tx.amount * def.fuelSurchargeRatePct / 100.0 * def.fuelSurchargeWaiverPct / 100.0,
                    waiverRoom,
                )
                fuelSurchargeWaiver += waiver
                waiverRoom = (waiverRoom - waiver).coerceAtLeast(0.0)
            }
    }
    val raw = eligibleTxs.filter { it.category != Category.FUEL }.sumOf { tx ->
        val txRate = if (tx.category == Category.TANISHQ && def.tanishqRatePct > 0) def.tanishqRatePct / 100.0 else rate
        val rawPointsOrCashback = tx.amount * txRate
        val cb = if (def.rewardsArePoints) kotlin.math.round(rawPointsOrCashback) else rawPointsOrCashback
        def.perTxCap?.let { cap -> cb.coerceAtMost(cap) } ?: cb
    } + fuelEarned
    val cap = def.monthlyCap
    val earned = if (cap != null && cap > 0) raw.coerceAtMost(cap) else raw
    val room = if (cap != null && cap > 0) (cap - earned).coerceAtLeast(0.0) else null
    return CycleSummary.Custom(
        def           = def,
        cycleStart    = start,
        cycleEnd      = end,
        daysLeft      = daysBetween(asOf, end),
        totalSpend    = total,
        eligibleSpend = eligible,
        rawCashback   = raw,
        earned        = earned,
        room          = room,
        cashback      = earned,
        fuelSpend = fuelSpend,
        fuelRewardPoints = fuelRewardPoints,
        fuelRewardValue = fuelRewardValue,
        fuelSurcharge = fuelSurcharge,
        fuelSurchargeWaiver = fuelSurchargeWaiver,
        fuelSurchargeGst = fuelSurchargeGst,
        fuelNetBenefit = fuelRewardValue + fuelSurchargeWaiver - fuelSurchargeGst,
    )
}

private val WAIVER_EXCLUDED_MERCHANT_WORDS = listOf(
    "RENT", "WALLET", "ADD MONEY", "GIFT", "GYFTR", "WOOHOO", "EMI", "LOAN", "CASH ADVANCE"
)

/**
 * Per Axis & HSBC MITC: Rent, Wallet loads, Gift cards, EMI conversions, and Cash advances
 * do NOT count toward the annual fee waiver spend threshold.
 */
fun countsTowardFeeWaiver(tx: Transaction): Boolean {
    if (tx.category == Category.NOREWARD) return false
    val key = " ${merchantKey(tx.merchant)} "
    return WAIVER_EXCLUDED_MERCHANT_WORDS.none { key.contains(it) }
}

fun customYearProgress(def: CustomCardDef, txs: List<Transaction>, asOf: LocalDate): FeeWaiverProgress? {
    val anniversary = def.anniversary ?: return null
    val waiver = def.feeWaiverSpend ?: return null
    if (waiver <= 0) return null
    val thisAnniv = anniversary.withYear(asOf.year).let { if (it > asOf) it.minusYears(1) else it }
    val nextAnniv = thisAnniv.plusYears(1)
    val inYear = txs.filter {
        !it.isEmailOnlyPrimary() && it.reviewStatus !in setOf("EMAIL_DUPLICATE", "SMS_DUPLICATE", "MANUAL_DUPLICATE") &&
            it.cardKey == def.id && it.date >= thisAnniv && it.date < nextAnniv
    }
    val tracked = inYear.filter(::countsTowardFeeWaiver).sumOf { it.amount }
    val excluded = inYear.filterNot(::countsTowardFeeWaiver).sumOf { it.amount }
    val total = tracked + def.yearOffset
    val toGo = (waiver - total).coerceAtLeast(0.0)
    val days = daysBetween(asOf, nextAnniv)
    return FeeWaiverProgress(
        yearStart      = thisAnniv,
        yearEnd        = nextAnniv.minusDays(1),
        spentTracked   = tracked,
        excludedSpend  = excluded,
        spentTotal     = total,
        target         = waiver,
        toGo           = toGo,
        daysLeft       = days,
        perMonthNeeded = if (toGo > 0) toGo / (days / 30.4).coerceAtLeast(0.1) else 0.0,
        annualFee      = def.annualFee,
        reached        = toGo == 0.0,
    )
}

// ── Yearly fee-waiver progress ────────────────────────────────────────────────

data class FeeWaiverProgress(
    val yearStart: LocalDate,
    val yearEnd: LocalDate,
    val spentTracked: Double,
    val excludedSpend: Double = 0.0,
    val spentTotal: Double,         // includes pre-tracking offset
    val target: Int,
    val toGo: Double,
    val daysLeft: Long,
    val perMonthNeeded: Double,
    val annualFee: Int,
    val reached: Boolean,
)

fun yearProgress(card: CardId, txs: List<Transaction>, asOf: LocalDate, cfg: AppConfig): FeeWaiverProgress? {
    val cardDef = cardById(card)
    val anniversary = when (card) { CardId.AIRTEL -> cfg.airtelAnniversary; CardId.HSBC -> cfg.hsbcAnniversary; else -> null } ?: return null
    val waiver = cardDef.feeWaiverSpend ?: return null
    val offset = when (card) { CardId.AIRTEL -> cfg.airtelYearOffset; CardId.HSBC -> cfg.hsbcYearOffset; else -> 0.0 }

    val thisAnniv = anniversary.withYear(asOf.year).let { if (it > asOf) it.minusYears(1) else it }
    val nextAnniv = thisAnniv.plusYears(1)
    val inYear = txs.filter {
        !it.isEmailOnlyPrimary() && it.reviewStatus !in setOf("EMAIL_DUPLICATE", "SMS_DUPLICATE", "MANUAL_DUPLICATE") &&
            it.cardKey == card.name && it.date >= thisAnniv && it.date < nextAnniv
    }
    val tracked = inYear.filter(::countsTowardFeeWaiver).sumOf { it.amount }
    val excluded = inYear.filterNot(::countsTowardFeeWaiver).sumOf { it.amount }
    val total = tracked + offset
    val toGo = (waiver - total).coerceAtLeast(0.0)
    val days = daysBetween(asOf, nextAnniv)

    return FeeWaiverProgress(
        yearStart = thisAnniv, yearEnd = nextAnniv.minusDays(1),
        spentTracked = tracked, excludedSpend = excluded, spentTotal = total,
        target = waiver, toGo = toGo, daysLeft = days,
        perMonthNeeded = if (toGo > 0) toGo / (days / 30.4).coerceAtLeast(0.1) else 0.0,
        annualFee = cardDef.annualFee, reached = toGo == 0.0,
    )
}

// ── Card comparison advisor ───────────────────────────────────────────────────

enum class PayType(val label: String) {
    DINING("Food, grocery & in-store shopping"),
    GROCERY("Grocery"),
    SHOPPING("Shopping (in-store / mall)"),
    FUEL("Fuel · BPCL POS"),
    FUEL_UPI("Fuel · RuPay UPI"),
    SHOPPING_ONLINE("Shopping online (Amazon / Flipkart / Myntra)"),
    UTILITY("Utility bill"),
    AIRTEL_BILL("Airtel bill"),
    UPI("UPI or QR payment in super.money app"),
    OTHER("Anything else");

    companion object {
        /** Keep legacy category variants in the engine, but offer the merged categories in the UI. */
        val pickerOptions = listOf(DINING, GROCERY, SHOPPING_ONLINE, UPI, AIRTEL_BILL, UTILITY, OTHER)
    }
}

data class CompareResult(
    val cardKey: String,
    val cardName: String,
    val value: Double,
    val note: String,
    /** Non-null when [value] is a reward-point count rather than cash. */
    val rewardPointsLabel: String? = null,
    val benefitComponents: List<CompareBenefit> = emptyList(),
) {
    val card: CardId? get() = runCatching { CardId.valueOf(cardKey) }.getOrNull()

    constructor(card: CardId, value: Double, note: String) :
        this(card.name, cardById(card).name, value, note)
}

data class CompareBenefit(
    val label: String,
    val amount: Double,
    val rewardPointsLabel: String? = null,
    val isDeduction: Boolean = false,
)

fun compare(type: PayType, amount: Double, txs: List<Transaction>, asOf: LocalDate, cfg: AppConfig): List<CompareResult> {
    val isFuel = type == PayType.FUEL || type == PayType.FUEL_UPI
    val comparisonTxs = txs.filter { it.date >= COMPARE_HISTORY_START && !it.isEmailOnlyPrimary() }
    val h = summarize(CardId.HSBC,   comparisonTxs, asOf, cfg) as CycleSummary.Hsbc
    val a = summarize(CardId.AIRTEL, comparisonTxs, asOf, cfg) as CycleSummary.Airtel
    val s = summarize(CardId.SUPER,  comparisonTxs, asOf, cfg) as CycleSummary.Super

    val results = mutableListOf<CompareResult>()

    // HSBC
    results += if (type == PayType.UPI) {
        CompareResult(CardId.HSBC, 0.0, "Cannot pay by UPI.")
    } else if (isFuel) {
        CompareResult(CardId.HSBC, 0.0, "Fuel is excluded.")
    } else if (type == PayType.SHOPPING_ONLINE) {
        // Amazon/Flipkart/Myntra excluded from HSBC 10% accel — only base 1.5%
        CompareResult(CardId.HSBC, 0.015 * amount, "Base 1.5% only — online marketplaces excluded from 10%.")
    } else {
        val isAccel = type == PayType.DINING || type == PayType.GROCERY ||
            ((type == PayType.SHOPPING || type == PayType.UTILITY) && asOf >= cfg.hsbcNewFrom)
        if (isAccel) {
            val inCap = (0.10 * amount).coerceAtMost(h.room)
            val spendInCap = inCap / 0.10
            val value = inCap + 0.015 * (amount - spendInCap)
            val note = if (h.room <= 0) "Cap used up — base 1.5% only." else "10% while ₹${h.room.toLong()} of cap room lasts."
            CompareResult(CardId.HSBC, value, note)
        } else {
            CompareResult(CardId.HSBC, 0.015 * amount, "Base 1.5%.")
        }
    }

    // Airtel
    results += when (type) {
        PayType.FUEL, PayType.FUEL_UPI -> CompareResult(CardId.AIRTEL, 0.0, "Fuel is excluded.")
        PayType.AIRTEL_BILL -> {
            val value = floor(0.25 * amount).coerceAtMost(a.room25)
            val need = (12.5 * (a.airtelBillSpend + amount) - a.effectiveBase).coerceAtLeast(0.0)
            val note = if (need > 0) "Earns ₹${"%.2f".format(value)} now. Full 25% needs ₹${need.toLong()} more base spend." else "25% fully covered."
            CompareResult(CardId.AIRTEL, value, note)
        }
        PayType.UTILITY -> {
            val value = floor(0.10 * amount).coerceAtMost(a.room10)
            val need = (10.0 * (a.utilityBillSpend + amount) - a.effectiveBase).coerceAtLeast(0.0)
            val note = if (need > 0) "Earns ₹${"%.2f".format(value)} now. Full 10% needs ₹${need.toLong()} more base spend." else "10% fully covered."
            CompareResult(CardId.AIRTEL, value, note)
        }
        else -> {
            val d = floor(0.01 * amount)
            val un25 = (2 * d).coerceAtMost((a.raw25 - a.earned25).coerceAtLeast(0.0))
            val un10 = d.coerceAtMost((a.raw10 - a.earned10).coerceAtLeast(0.0))
            val unlocked = un25 + un10
            val note = if (unlocked > 0) "1% base + ₹${"%.2f".format(unlocked)} unlocked on Airtel bills." else "1% base."
            CompareResult(CardId.AIRTEL, d + unlocked, note)
        }
    }

    // Supermoney
    results += when {
        amount < 100 -> CompareResult(CardId.SUPER, 0.0, "Payments under ₹100 earn nothing.")
        type in listOf(PayType.UTILITY, PayType.AIRTEL_BILL, PayType.FUEL, PayType.FUEL_UPI) ->
            CompareResult(CardId.SUPER, 0.0, "Utility and telecom are excluded.")
        type == PayType.UPI -> {
            val value = (0.03 * amount).coerceAtMost(s.room3)
            val note = if (s.room3 <= 0) "Cap is full this cycle." else "3%, limited by ₹${"%.2f".format(s.room3)} cap room."
            CompareResult(CardId.SUPER, value, note)
        }
        else -> {
            val d = 0.01 * amount
            val newCap = maxOf(100.0, s.other1Cashback + d)
            val unlock = (newCap - s.cap3).coerceAtMost(s.surplus).coerceAtLeast(0.0)
            val note = if (unlock > 0) "1% base + ₹${"%.2f".format(unlock)} of capped cashback released." else "1% base."
            CompareResult(CardId.SUPER, d + unlock, note)
        }
    }

    // Custom cards
    for (custom in cfg.customCards) {
        if (isFuel) {
            val summary = summarizeCustom(custom, comparisonTxs, asOf) as CycleSummary.Custom
            val fuelPointsRaw = if (custom.fuelRewardPointsPer100 > 0.0) {
                amount * custom.fuelRewardPointsPer100 / 100.0
            } else 0.0
            val fuelValueRaw = if (fuelPointsRaw > 0.0 && custom.fuelRewardPointValueInr > 0.0) {
                fuelPointsRaw * custom.fuelRewardPointValueInr
            } else amount * custom.fuelRatePct / 100.0
            val fuelRoom = custom.fuelMonthlyCap
                ?.let { (it - summary.fuelRewardValue).coerceAtLeast(0.0) }
                ?: Double.POSITIVE_INFINITY
            val rewardValue = if (custom.fuelRatePct > 0.0 || custom.fuelRewardPointsPer100 > 0.0) {
                minOf(fuelValueRaw, fuelRoom)
            } else 0.0
            val rewardPoints = if (fuelValueRaw > 0.0 && fuelPointsRaw > 0.0) {
                fuelPointsRaw * rewardValue / fuelValueRaw
            } else 0.0
            val isPos = type == PayType.FUEL
            val surcharge = if (isPos) amount * custom.fuelSurchargeRatePct / 100.0 else 0.0
            val surchargeGst = surcharge * custom.fuelSurchargeGstPct / 100.0
            val amountEligibleForWaiver = custom.fuelSurchargeWaiverMaxTransaction
                ?.let { amount <= it } ?: true
            val waiverRoom = custom.fuelSurchargeWaiverCap
                ?.let { (it - summary.fuelSurchargeWaiver).coerceAtLeast(0.0) }
                ?: Double.POSITIVE_INFINITY
            val surchargeWaiver = if (
                isPos && amountEligibleForWaiver && custom.fuelSurchargeRatePct > 0.0 &&
                custom.fuelSurchargeWaiverPct > 0.0
            ) {
                minOf(surcharge * custom.fuelSurchargeWaiverPct / 100.0, waiverRoom)
            } else 0.0
            val netBenefit = rewardValue + surchargeWaiver - surchargeGst
            val netReturnPct = if (amount > 0.0) netBenefit / amount * 100.0 else 0.0
            val note = when {
                custom.fuelRatePct <= 0.0 && custom.fuelRewardPointsPer100 <= 0.0 -> "No fuel reward configured."
                type == PayType.FUEL_UPI && custom.fuelSurchargeWaiverPct > 0.0 ->
                    "RuPay UPI earns fuel rewards; the surcharge waiver applies only to eligible POS transactions."
                amountEligibleForWaiver && isPos && surchargeWaiver == 0.0 && custom.fuelSurchargeWaiverCap != null ->
                    "Fuel reward cap or surcharge-waiver cap used up."
                !amountEligibleForWaiver -> "Fuel reward applies; POS surcharge waiver is limited to ₹${custom.fuelSurchargeWaiverMaxTransaction?.toLong()} per transaction."
                custom.fuelRewardPointsPer100 > 0.0 ->
                    "${custom.fuelRewardPointsPer100} ${custom.rewardPointsLabel} per ₹100; POS waiver limited by the remaining cycle cap."
                else -> "${custom.fuelRatePct}% fuel reward value."
            } + " Net effective return ${"%.2f".format(java.util.Locale.ROOT, netReturnPct)}%."
            val components = buildList {
                if (rewardPoints > 0.0) add(CompareBenefit("Fuel reward points", rewardPoints, custom.rewardPointsLabel))
                add(CompareBenefit("Reward value", rewardValue))
                if (surcharge > 0.0) add(CompareBenefit("Fuel surcharge", surcharge))
                if (isPos && custom.fuelSurchargeWaiverPct > 0.0) add(CompareBenefit("Surcharge waiver", surchargeWaiver))
                if (surchargeGst > 0.0) add(CompareBenefit("GST on surcharge", surchargeGst, isDeduction = true))
            }
            results += CompareResult(custom.id, custom.name, netBenefit, note, benefitComponents = components)
        } else if (type == PayType.UPI && !custom.isDebit) {
            results += CompareResult(custom.id, custom.name, 0.0, "Custom card UPI rewards not configured.")
        } else if (custom.isDebit && type in listOf(PayType.UPI, PayType.UTILITY, PayType.AIRTEL_BILL)) {
            results += CompareResult(custom.id, custom.name, 0.0, "Debit card 5% applies on online/POS only (excludes UPI/utility).")
        } else {
            val cs = summarizeCustom(custom, comparisonTxs, asOf)
            val perTxRaw = amount * (custom.baseRatePct / 100.0)
            val cappedPerTx = custom.perTxCap?.let { perTxRaw.coerceAtMost(it) } ?: perTxRaw
            val value = if (cs.room != null) cappedPerTx.coerceAtMost(cs.room) else cappedPerTx
            val note = buildString {
                if (custom.rewardsArePoints) append("${custom.baseRatePct} ${custom.rewardPointsLabel} per ₹100 eligible spend")
                else append("${custom.baseRatePct}% cashback")
                custom.perTxCap?.let {
                    if (custom.rewardsArePoints) append(" (max ${it.toLong()} ${custom.rewardPointsLabel}/tx)")
                    else append(" (max ₹${it.toLong()}/tx)")
                }
                cs.room?.let {
                    if (custom.rewardsArePoints) append(" · ${it.toLong()} ${custom.rewardPointsLabel} cap left")
                    else append(" · ₹${it.toLong()} monthly cap left")
                }
            }
            results += CompareResult(
                custom.id,
                custom.name,
                value,
                note,
                rewardPointsLabel = custom.rewardPointsLabel.takeIf { custom.rewardsArePoints },
            )
        }
    }

    // Cash recommendations must not rank nominal point counts as if they were rupees.
    return results.sortedWith(compareBy<CompareResult> { it.rewardPointsLabel != null }.thenByDescending { it.value })
}

// ── Duplicate detection (pure) ────────────────────────────────────────────────

data class SuspectDuplicate(
    val txId: String,
    val partnerTxId: String,
    val reason: String,
)

private fun parseTimeSafe(time: String): java.time.LocalTime? = runCatching {
    if (time.isBlank()) null else java.time.LocalTime.parse(time.trim())
}.getOrNull()

private fun merchantsMatch(a: String, b: String): Boolean {
    val ka = merchantKey(a)
    val kb = merchantKey(b)
    if (ka == kb) return true
    return ka.length >= 5 && kb.length >= 5 && (ka.startsWith(kb) || kb.startsWith(ka))
}

private fun formatGap(seconds: Long): String = when {
    seconds < 60 -> "${seconds}s"
    seconds < 3600 -> "${seconds / 60}m ${seconds % 60}s"
    else -> "${seconds / 3600}h"
}

/**
 * Finds unresolved transactions that have the same card, same amount, and same merchant
 * within [windowSeconds] (default 15 min) — or on the same day when SMS omits time (HSBC).
 * Returns a map of suspect txId -> [SuspectDuplicate] (flags the later entry in each pair).
 */
fun detectSuspectDuplicates(
    txs: List<Transaction>,
    windowSeconds: Long = 15 * 60L,
): Map<String, SuspectDuplicate> {
    if (txs.size < 2) return emptyMap()
    val sorted = txs.sortedWith(compareBy<Transaction> { it.date }.thenBy { it.time }.thenBy { it.id })
    val result = mutableMapOf<String, SuspectDuplicate>()

    // Email alerts without a reliable event ID can disagree on merchant text with a manual/SMS row.
    // The importer marks only same-card, same-date, same-amount conflicts for explicit confirmation.
    sorted.filter { it.reviewStatus in setOf("EMAIL_DUPLICATE", "SMS_DUPLICATE", "MANUAL_DUPLICATE") }.forEach { emailTx ->
        val partner = sorted.firstOrNull { other ->
            other.id != emailTx.id && other.cardKey == emailTx.cardKey &&
                kotlin.math.abs(daysBetween(emailTx.date, other.date)) <= 1 &&
                kotlin.math.abs(other.amount - emailTx.amount) < 0.01
        }
        if (partner != null) {
            result[emailTx.id] = SuspectDuplicate(
                txId = emailTx.id,
                partnerTxId = partner.id,
                reason = "Same card, amount, and date as ${partner.merchant}; verify whether both charges succeeded",
            )
        } else if (emailTx.reviewStatus == "MANUAL_DUPLICATE") {
            result[emailTx.id] = SuspectDuplicate(
                txId = emailTx.id,
                partnerTxId = emailTx.id,
                reason = "You marked this transaction as a possible duplicate",
            )
        }
    }

    for (i in sorted.indices) {
        val prev = sorted[i]
        for (j in (i + 1) until sorted.size) {
            val curr = sorted[j]
            if (daysBetween(prev.date, curr.date) > 1) break
            if (curr.cardKey != prev.cardKey) continue
            if (kotlin.math.abs(curr.amount - prev.amount) >= 0.01) continue
            if (curr.id in result) continue
            if (!merchantsMatch(curr.merchant, prev.merchant)) continue
            if (curr.reviewStatus.endsWith("RESOLVED")) continue

            val tPrev = parseTimeSafe(prev.time)
            val tCurr = parseTimeSafe(curr.time)
            val reason = if (tPrev != null && tCurr != null) {
                val dt1 = java.time.LocalDateTime.of(prev.date, tPrev)
                val dt2 = java.time.LocalDateTime.of(curr.date, tCurr)
                val sec = kotlin.math.abs(java.time.temporal.ChronoUnit.SECONDS.between(dt1, dt2))
                if (sec > windowSeconds) continue
                "Charged ${formatGap(sec)} after another charge at ${prev.time}"
            } else {
                if (prev.date != curr.date) continue
                "Same amount & merchant on the same day"
            }

            result[curr.id] = SuspectDuplicate(
                txId        = curr.id,
                partnerTxId = prev.id,
                reason      = reason,
            )
        }
    }
    return result
}

data class PendingSummary(
    val hsbc: CycleSummary.Hsbc,
    val airtel: CycleSummary.Airtel,
    val supermoney: CycleSummary.Super,
    val customSummaries: List<CycleSummary.Custom> = emptyList(),
    val pendingTxs: List<Transaction>,
    val suspectDuplicates: Map<String, SuspectDuplicate>,
    val pendingAlerts: List<TransactionAlert>,
) {
    val totalPendingCount: Int get() = pendingTxs.size + pendingAlerts.size
}

/** Older imported history stays available for summaries, but is no longer sent to review. */
private val REVIEW_HISTORY_CUTOFF: LocalDate = COMPARE_HISTORY_START

fun buildCycleSnapshot(
    txs: List<Transaction>,
    alerts: List<TransactionAlert>,
    asOf: LocalDate,
    cfg: AppConfig,
    statementMonth: YearMonth? = null,
): PendingSummary {
    // Historical browsing is anchored to each card's last statement close within
    // the selected calendar month, so all figures show the completed statement.
    fun statementDate(stmtDay: Int): LocalDate = statementMonth?.let { month ->
        if (stmtDay <= 0) month.atEndOfMonth()
        else month.atDay(stmtDay.coerceAtMost(month.lengthOfMonth()))
    } ?: asOf

    val h0 = summarize(CardId.HSBC,   txs, statementDate(cardById(CardId.HSBC).stmtDay), cfg) as CycleSummary.Hsbc
    val a0 = summarize(CardId.AIRTEL, txs, statementDate(cardById(CardId.AIRTEL).stmtDay), cfg) as CycleSummary.Airtel
    val s0 = summarize(CardId.SUPER,  txs, statementDate(cardById(CardId.SUPER).stmtDay), cfg) as CycleSummary.Super
    val customs0 = cfg.customCards.map { summarizeCustom(it, txs, statementDate(it.stmtDay)) }
    val h = if (statementMonth == null) h0 else h0.copy(daysLeft = -1)
    val a = if (statementMonth == null) a0 else a0.copy(daysLeft = -1)
    val s = if (statementMonth == null) s0 else s0.copy(daysLeft = -1)
    val customs = if (statementMonth == null) customs0 else customs0.map { it.copy(daysLeft = -1) }
    val customMap = customs.associateBy { it.def.id }

    fun inCurrentCycle(cardKey: String, date: LocalDate): Boolean = when (cardKey) {
        CardId.HSBC.name   -> date in h.cycleStart..h.cycleEnd
        CardId.AIRTEL.name -> date in a.cycleStart..a.cycleEnd
        CardId.SUPER.name  -> date in s.cycleStart..s.cycleEnd
        else -> customMap[cardKey]?.let { date in it.cycleStart..it.cycleEnd } ?: false
    }

    val reviewableTxs = txs.filter { it.date >= REVIEW_HISTORY_CUTOFF && !it.isEmailOnlyPrimary() }
    val suspects = detectSuspectDuplicates(reviewableTxs)
    val pendingTxs = reviewableTxs.filter { tx ->
        inCurrentCycle(tx.cardKey, tx.date) && (tx.guessed || suspects.containsKey(tx.id))
    }
    val currentAlerts = alerts.filter {
        it.status == "PENDING" && it.date >= REVIEW_HISTORY_CUTOFF && inCurrentCycle(it.cardKey, it.date)
    }

    return PendingSummary(
        hsbc              = h,
        airtel            = a,
        supermoney        = s,
        customSummaries   = customs,
        pendingTxs        = pendingTxs,
        suspectDuplicates = suspects,
        pendingAlerts     = currentAlerts,
    )
}

// ── Salary cash-flow & credit card bills due ──────────────────────────────────

data class CardBill(
    val cardKey: String,
    val amountDue: Double,
    val dueDate: LocalDate,
    val billDate: LocalDate,
    val paidAmount: Double = 0.0,
) {
    val remainingDue: Double get() = (amountDue - paidAmount).coerceAtLeast(0.0)
    val isPaid: Boolean get() = amountDue > 0.0 && remainingDue < 1.0
}

data class BillStatusItem(
    val cardKey: String,
    val cardName: String,
    val amountDue: Double,
    val remainingDue: Double,
    val dueDate: LocalDate,
    val dueBeforeSalary: Boolean,
    val isPaid: Boolean,
    val hasBillSms: Boolean,
)

data class SalaryCashflowSummary(
    val nextSalaryDate: LocalDate,
    val totalDueBeforeSalary: Double,
    val totalDueAfterSalary: Double,
    val items: List<BillStatusItem>,
)

fun nextSalaryDate(asOf: LocalDate, salaryDay: Int): LocalDate {
    val day = salaryDay.coerceIn(1, 28)
    return if (asOf.dayOfMonth < day) {
        asOf.withDayOfMonth(day.coerceAtMost(asOf.lengthOfMonth()))
    } else {
        val nextMonth = asOf.plusMonths(1)
        nextMonth.withDayOfMonth(day.coerceAtMost(nextMonth.lengthOfMonth()))
    }
}

private fun estimatedDueDate(asOf: LocalDate, stmtDay: Int, configuredDueDay: Int?): LocalDate {
    if (configuredDueDay != null && configuredDueDay in 1..28) {
        val candidate = asOf.withDayOfMonth(configuredDueDay.coerceAtMost(asOf.lengthOfMonth()))
        return if (candidate.isBefore(asOf)) {
            val next = asOf.plusMonths(1)
            next.withDayOfMonth(configuredDueDay.coerceAtMost(next.lengthOfMonth()))
        } else candidate
    }
    // Standard Indian credit card grace period: ~20 days after statement close
    val (_, stmtEnd) = cycleOf(asOf, stmtDay.coerceIn(1, 28))
    return stmtEnd.minusMonths(1).plusDays(20).let {
        if (it.isBefore(asOf.minusDays(5))) stmtEnd.plusDays(20) else it
    }
}

fun computeSalaryCashflow(
    bills: List<CardBill>,
    asOf: LocalDate,
    cfg: AppConfig,
): SalaryCashflowSummary {
    val salaryDate = nextSalaryDate(asOf, cfg.salaryDay)
    val billMap = bills.associateBy { it.cardKey }

    val creditCards = buildList<Triple<String, String, Int>> {
        CARDS.forEach { add(Triple(it.id.name, it.short, it.stmtDay)) }
        cfg.customCards.filterNot { it.isDebit }.forEach {
            add(Triple(it.id, it.name, it.stmtDay.coerceIn(1, 28)))
        }
    }

    val items = creditCards.map { (key, name, stmtDay) ->
        val bill = billMap[key]
        val configuredDueDay = cfg.cardDueDays[key]
            ?: cfg.customCards.firstOrNull { it.id == key }?.dueDay

        val dueDate = if (bill != null && configuredDueDay == null) {
            bill.dueDate
        } else if (bill != null && configuredDueDay != null) {
            // Keep actual bill month/year, override day if user customized it
            bill.dueDate.withDayOfMonth(configuredDueDay.coerceIn(1, bill.dueDate.lengthOfMonth()))
        } else {
            estimatedDueDate(asOf, stmtDay, configuredDueDay)
        }

        val amountDue = bill?.amountDue ?: 0.0
        val remaining = bill?.remainingDue ?: 0.0
        val paid = bill?.isPaid ?: false
        val beforeSalary = remaining > 0.0 && !dueDate.isAfter(salaryDate)

        BillStatusItem(
            cardKey         = key,
            cardName        = name,
            amountDue       = amountDue,
            remainingDue    = remaining,
            dueDate         = dueDate,
            dueBeforeSalary = beforeSalary,
            isPaid          = paid,
            hasBillSms      = bill != null,
        )
    }.sortedWith(compareBy<BillStatusItem> { it.isPaid }.thenBy { it.dueDate })

    return SalaryCashflowSummary(
        nextSalaryDate       = salaryDate,
        totalDueBeforeSalary = items.filter { it.dueBeforeSalary }.sumOf { it.remainingDue },
        totalDueAfterSalary  = items.filter { !it.dueBeforeSalary && it.remainingDue > 0 }.sumOf { it.remainingDue },
        items                = items,
    )
}
