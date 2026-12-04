package `in`.pratik.smartexpenses.engine

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import java.time.LocalDate

class DedupeTest {
    private val date = LocalDate.of(2026, 11, 30)

    private fun tx(
        id: String = "",
        card: String = "HSBC",
        amount: Double = 859.0,
        date: LocalDate = this.date,
        merchant: String = "ZOMATO",
        avl: Double? = null,
        holder: String? = null,
        source: String = "email",
        messageId: String? = null,
        category: String = Category.UNSORTED.name,
        arrivedAt: String? = null,
    ) = DedupeTransaction(
        id = id, card = card, account = card, amount = amount, date = date,
        merchant = merchant, avl = avl, holder = holder, source = source, messageId = messageId,
        category = category, arrivedAt = arrivedAt,
    )

    @Test fun `HSBC email and SMS same event merge by equal available limit`() {
        val sms = tx(id = "sms", avl = 12000.0, source = "sms", merchant = "ZOMATO CYBS")
        val email = tx(avl = 12000.0, source = "email", messageId = "gmail-1")
        assertEquals(DedupeAction.MERGE, decide(listOf(sms), email).action)
    }

    @Test fun `HSBC SMS parser preserves available limit for email matching`() {
        val parsed = parseSmsBlock(
            "HSBC Credit Card xx6291 used at ZOMATO for INR 859.00 on 30/11/26. Avl limit INR 12,000.00; due INR 15,000.00",
            date,
        ).single() as ParseResult.Success
        assertEquals(12000.0, parsed.avl!!, 0.001)
    }

    @Test fun `same email message id is skipped`() {
        val saved = tx(id = "email", messageId = "gmail-1")
        assertEquals(DedupeAction.SKIP, decide(listOf(saved), tx(messageId = "gmail-1")).action)
    }

    @Test fun `different available limits represent separate same day purchases`() {
        val first = tx(id = "first", avl = 12000.0)
        val second = tx(avl = 11141.0, messageId = "gmail-2")
        assertEquals(DedupeAction.INSERT, decide(listOf(first), second).action)
    }

    @Test fun `same source purchases with different known times are not merged`() {
        val first = tx(id = "first", source = "sms").copy(time = "10:00:00")
        val second = tx(source = "sms", messageId = "sms-2").copy(time = "11:00:00")
        val samePurchase = tx(source = "sms", messageId = "sms-replay").copy(time = "10:00:00")

        assertEquals(DedupeAction.INSERT, decide(listOf(first), second).action)
        assertEquals(DedupeAction.MERGE, decide(listOf(first), samePurchase).action)
    }

    @Test fun `Kotak email and SMS merge at the same time but repeated charges stay reviewable`() {
        val firstSms = tx(
            id = "kotak-sms", card = "CUSTOM_KOTAK", amount = 1500.0,
            merchant = "TEST STORE", holder = "primary", source = "sms",
        ).copy(time = "10:15:30")
        val matchingEmail = tx(
            card = "CUSTOM_KOTAK", amount = 1500.0,
            merchant = "TEST STORE", holder = "primary", source = "email",
            messageId = "kotak-email-1",
        ).copy(time = "10:15:30")
        val secondEmail = matchingEmail.copy(messageId = "kotak-email-2", time = "10:20:45")

        assertEquals(DedupeAction.MERGE, decide(listOf(firstSms), matchingEmail).action)
        assertEquals(DedupeAction.INSERT, decide(listOf(firstSms), secondEmail).action)

        val transactions = listOf(
            Transaction(
                id = "first", cardKey = "CUSTOM_KOTAK", amount = 1500.0, date = date,
                time = "10:15:30", merchant = "TEST STORE",
                category = Category.OTHER, channel = Channel.NORMAL, guessed = false, sources = "email",
            ),
            Transaction(
                id = "second", cardKey = "CUSTOM_KOTAK", amount = 1500.0, date = date,
                time = "10:20:45", merchant = "TEST STORE",
                category = Category.OTHER, channel = Channel.NORMAL, guessed = false, sources = "email",
            ),
        )
        assertTrue(detectSuspectDuplicates(transactions).containsKey("second"))
    }

    @Test fun `Kotak primary email transactions participate in summaries and balance review`() {
        val kotakEmail = Transaction(
            id = "kotak-email", cardKey = "CUSTOM_KOTAK", amount = 100.0, date = date,
            time = "12:00:00", merchant = "TEST STORE",
            category = Category.OTHER, channel = Channel.NORMAL, guessed = false,
            sources = "email", holder = "email-primary",
        )
        val otherPrimaryEmail = kotakEmail.copy(cardKey = "CUSTOM_OTHER", holder = "primary")
        assertFalse(kotakEmail.isEmailOnlyPrimary())
        assertTrue(otherPrimaryEmail.isEmailOnlyPrimary())
        val kotakDef = CustomCardDef(
            id = "CUSTOM_KOTAK", name = "Kotak 811", last4 = "5678",
            stmtDay = 0, baseRatePct = 5.0, monthlyCap = 500.0, isDebit = true,
        )
        assertEquals(5.0, summarizeCustom(kotakDef, listOf(kotakEmail), date).cashback, 0.01)

        val start = tx(
            id = "start", card = "CUSTOM_KOTAK", amount = 0.0, merchant = "Opening",
            avl = 5000.0, holder = "email-primary", source = "email", arrivedAt = "2026-11-30T12:00:00Z",
        )
        val spend = tx(
            id = "spend", card = "CUSTOM_KOTAK", amount = 100.0, merchant = "TEST STORE",
            avl = 4800.0, holder = "email-primary", source = "email", arrivedAt = "2026-11-30T12:05:00Z",
        )
        assertEquals("missing spend", findGaps(listOf(start, spend)).single().kind)
    }

    @Test fun `merge replaces malformed legacy time with valid SMS time`() {
        val legacy = tx(id = "legacy", source = "sms").copy(time = "25:19:29")
        val incoming = tx(source = "sms", messageId = "sms-replay").copy(time = "19:29:30")

        val decision = decide(listOf(legacy), incoming)
        assertEquals(DedupeAction.MERGE, decision.action)
        assertEquals("19:29:30", mergeTx(legacy, incoming).time)
    }

    @Test fun `reimport repairs a valid-looking date-prefixed HDFC time and prefers its corrected row`() {
        val purchaseDate = LocalDate.of(2026, 11, 23)
        val malformed = tx(
            id = "malformed", card = "CUSTOM_4250", amount = 5000.0, date = purchaseDate,
            merchant = "TITAN COMPANY LIMITED", source = "sms",
        ).copy(time = "23:18:18", arrivedAt = "2026-11-23T12:48:43.469Z")
        val corrected = malformed.copy(id = "corrected", time = "18:18:38")
        val replay = corrected.copy(id = "", messageId = "sms-replay")

        assertEquals(MatchKind.SAME, matchKind(malformed, replay))
        assertEquals(DedupeAction.MERGE, decide(listOf(malformed, corrected), replay).action)
        assertEquals("corrected", decide(listOf(malformed, corrected), replay).match?.id)
        assertEquals("18:18:38", mergeTx(malformed, replay).time)
    }

    @Test fun `generic manual add on spend merges and retains its category`() {
        val manual = tx(id = "manual", merchant = "Add-on spend", source = "manual", category = Category.FOOD.name)
        val email = tx(merchant = "TANISHQ JEWELLERS", messageId = "gmail-3")
        val decision = decide(listOf(manual), email)
        assertEquals(DedupeAction.MERGE, decision.action)
        val merged = mergeTx(decision.match!!, email)
        assertEquals(Category.FOOD.name, merged.category)
        assertEquals("TANISHQ JEWELLERS", merged.merchant)
        assertTrue(merged.recheckCategory)
    }

    @Test fun `add-on SMS and email for the same transaction merge`() {
        val sms = tx(id = "sms", source = "sms", holder = "add-on", avl = 12000.0)
        val email = tx(id = "email", source = "email", holder = "add-on", avl = 12000.0, messageId = "gmail-addon")

        val decision = decide(listOf(sms), email)
        assertEquals(DedupeAction.MERGE, decision.action)

        val merged = mergeTx(decision.match!!, email)
        assertEquals(setOf("sms", "email"), merged.sources.toSet())
        assertEquals("add-on", merged.holder)
    }

    @Test fun `primary SMS and add-on email do not merge`() {
        val primarySms = tx(id = "primary-sms", source = "sms", holder = "primary", avl = 12000.0)
        val addonEmail = tx(id = "addon-email", source = "email", holder = "add-on", avl = 12000.0)

        assertEquals(DedupeAction.INSERT, decide(listOf(primarySms), addonEmail).action)
    }

    @Test fun `different merchant against manual row is held`() {
        val dinner = tx(id = "manual", merchant = "Dinner", source = "manual")
        assertEquals(DedupeAction.HOLD, decide(listOf(dinner), tx(messageId = "gmail-4")).action)
    }

    @Test fun `different amount date or card is never matched`() {
        val existing = tx(id = "existing", merchant = "ZOMATO")
        assertEquals(DedupeAction.INSERT, decide(listOf(existing), tx(amount = 860.0)).action)
        assertEquals(DedupeAction.INSERT, decide(listOf(existing), tx(date = date.plusDays(1))).action)
        assertEquals(DedupeAction.INSERT, decide(listOf(existing), tx(card = "SBI")).action)
    }

    @Test fun `gap detection returns both missing spend and payment`() {
        val events = listOf(
            tx(id = "a", amount = 0.0, merchant = "start", avl = 1000.0, source = "sms", arrivedAt = "2026-11-30T10:00:00Z"),
            tx(id = "b", amount = 100.0, merchant = "purchase", avl = 850.0, source = "sms", arrivedAt = "2026-11-30T11:00:00Z"),
            tx(id = "c", amount = 100.0, merchant = "purchase", avl = 900.0, source = "sms", arrivedAt = "2026-11-30T12:00:00Z"),
        )
        val gaps = findGaps(events)
        assertEquals(listOf("missing spend", "payment or refund"), gaps.map { it.kind })
        assertEquals(listOf(50.0, 150.0), gaps.map { it.amount })
    }

    @Test fun `gap detection ignores events before November 1 2026`() {
        val events = listOf(
            tx(id = "old", amount = 0.0, date = LocalDate.of(2026, 10, 31), merchant = "start", avl = 1000.0, source = "sms", arrivedAt = "2026-10-31T23:59:00Z"),
            tx(id = "new", date = LocalDate.of(2026, 11, 1), avl = 850.0, source = "sms", arrivedAt = "2026-11-01T00:01:00Z"),
        )

        assertTrue(findGaps(events).isEmpty())
    }

    @Test fun `two concurrent ingests of the same alert leave one row`() = runBlocking {
        val rows = mutableListOf<DedupeTransaction>()
        val imported = mutableSetOf<String>()
        val alert = tx(messageId = "same-message")
        coroutineScope {
            List(2) {
                async {
                    withSerializedIngest {
                        if (!imported.add(alert.messageId!!)) return@withSerializedIngest
                        if (decide(rows, alert).action == DedupeAction.INSERT) rows += alert
                    }
                }
            }.awaitAll()
        }
        assertEquals(1, rows.size)
    }
}
