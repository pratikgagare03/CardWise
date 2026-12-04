package `in`.pratik.smartexpenses.engine

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class CashbackAndParserTest {

    private val cfg = AppConfig()
    private val sbiBpcl = CustomCardDef(
        id = "BPCL", name = "SBI BPCL Octane", last4 = "1234",
        stmtDay = 20, baseRatePct = 1.0, fuelRatePct = 6.25, fuelMonthlyCap = 625.0,
        rewardsArePoints = true, rewardPointsLabel = "SBI Reward Points",
        fuelRewardPointsPer100 = 25.0, fuelRewardPointValueInr = 0.25,
        fuelSurchargeRatePct = 1.0, fuelSurchargeWaiverPct = 100.0,
        fuelSurchargeWaiverCap = 100.0, fuelSurchargeWaiverMaxTransaction = 4000.0,
        fuelSurchargeGstPct = 18.0,
    )

    @Test
    fun `BPCL fuel comparison shows points waiver GST and net benefit separately`() {
        assertEquals(
            listOf(PayType.DINING, PayType.GROCERY, PayType.SHOPPING_ONLINE, PayType.UPI, PayType.AIRTEL_BILL, PayType.UTILITY, PayType.OTHER),
            PayType.pickerOptions,
        )
        assertEquals("Food, grocery & in-store shopping", PayType.DINING.label)

        val date = LocalDate.of(2026, 11, 25)
        val posResult = compare(
            PayType.FUEL,
            3000.0,
            emptyList(),
            date,
            cfg.copy(customCards = listOf(sbiBpcl)),
        ).first { it.cardKey == "BPCL" }
        val upiResult = compare(
            PayType.FUEL_UPI,
            3000.0,
            emptyList(),
            date,
            cfg.copy(customCards = listOf(sbiBpcl)),
        ).first { it.cardKey == "BPCL" }

        assertEquals(212.1, posResult.value, 0.01)
        assertEquals(750.0, posResult.benefitComponents.first { it.label == "Fuel reward points" }.amount, 0.01)
        assertEquals(187.5, posResult.benefitComponents.first { it.label == "Reward value" }.amount, 0.01)
        assertEquals(30.0, posResult.benefitComponents.first { it.label == "Surcharge waiver" }.amount, 0.01)
        assertEquals(5.4, posResult.benefitComponents.first { it.label == "GST on surcharge" }.amount, 0.01)
        assertTrue(posResult.note.contains("7.07%"))
        assertEquals(187.5, upiResult.value, 0.01)
        assertTrue(upiResult.note.contains("6.25%"))
        assertFalse(upiResult.benefitComponents.any {
            it.label == "Fuel surcharge" || it.label == "Surcharge waiver" || it.label == "GST on surcharge"
        })
        assertEquals(6.25, sbiBpcl.fuelRewardValueRatePct(), 0.01)
        assertEquals(7.07, sbiBpcl.fuelNetReturnRatePct(FuelPaymentMode.BPCL_POS), 0.01)
        assertEquals(6.25, sbiBpcl.fuelNetReturnRatePct(FuelPaymentMode.RUPAY_UPI), 0.01)
    }

    @Test
    fun `BPCL surcharge waiver enforces transaction and statement cycle limits`() {
        val date = LocalDate.of(2026, 11, 25)
        val previousPosFuel = (1..3).map { index ->
            Transaction(
                "pos-$index", "BPCL", 3000.0, date.plusDays(index.toLong()), "",
                "BPCL PUMP", Category.FUEL, Channel.NORMAL, false,
                fuelPaymentMode = FuelPaymentMode.BPCL_POS,
            )
        }
        val config = cfg.copy(customCards = listOf(sbiBpcl))
        val capped = compare(
            PayType.FUEL,
            3000.0,
            previousPosFuel,
            LocalDate.of(2026, 12, 1),
            config,
        ).first { it.cardKey == "BPCL" }
        val overTransactionLimit = compare(
            PayType.FUEL,
            5000.0,
            emptyList(),
            date,
            config,
        ).first { it.cardKey == "BPCL" }

        assertEquals(10.0, capped.benefitComponents.first { it.label == "Surcharge waiver" }.amount, 0.01)
        assertEquals(67.1, capped.value, 0.01)
        assertEquals(0.0, overTransactionLimit.benefitComponents.firstOrNull { it.label == "Surcharge waiver" }?.amount ?: 0.0, 0.01)
        assertEquals(303.5, overTransactionLimit.value, 0.01)
    }

    @Test
    fun `BPCL summary counts fuel points and only eligible POS waivers`() {
        val date = LocalDate.of(2026, 11, 25)
        val txs = listOf(
            Transaction("pos-1", "BPCL", 3000.0, date, "", "BPCL PUMP", Category.FUEL, Channel.NORMAL, false, fuelPaymentMode = FuelPaymentMode.BPCL_POS),
            Transaction("upi-1", "BPCL", 3000.0, date.plusDays(1), "", "BPCL PUMP", Category.FUEL, Channel.NORMAL, false, fuelPaymentMode = FuelPaymentMode.RUPAY_UPI),
            Transaction("pos-2", "BPCL", 5000.0, date.plusDays(2), "", "BPCL PUMP", Category.FUEL, Channel.NORMAL, false, fuelPaymentMode = FuelPaymentMode.BPCL_POS),
        )
        val summary = summarizeCustom(sbiBpcl, txs, LocalDate.of(2026, 12, 1))

        assertEquals(11000.0, summary.fuelSpend, 0.01)
        assertEquals(2500.0, summary.fuelRewardPoints, 0.01)
        assertEquals(625.0, summary.fuelRewardValue, 0.01)
        assertEquals(30.0, summary.fuelSurchargeWaiver, 0.01)
        assertEquals(80.0, summary.fuelSurcharge, 0.01)
        assertEquals(14.4, summary.fuelSurchargeGst, 0.01)
        assertEquals(640.6, summary.fuelNetBenefit, 0.01)
        assertEquals(2500.0, summary.cashback, 0.01)
    }

    @Test
    fun `BPCL SMS mode inference excludes UPI from POS surcharge eligibility`() {
        val pos = parseSmsBlock(
            "Your SBI card XX1234 transaction of INR 3000 at BPCL PUMP on 25-Nov-2026",
            LocalDate.of(2026, 11, 25),
            customLast4s = setOf("1234"),
        ).filterIsInstance<ParseResult.Success>().single()
        val upi = parseSmsBlock(
            "Your SBI card XX1234 transaction of INR 3000 at BPCL PUMP via UPI on 25-Nov-2026",
            LocalDate.of(2026, 11, 25),
            customLast4s = setOf("1234"),
        ).filterIsInstance<ParseResult.Success>().single()

        assertEquals(FuelPaymentMode.BPCL_POS, pos.fuelPaymentMode)
        assertEquals(FuelPaymentMode.RUPAY_UPI, upi.fuelPaymentMode)
        assertEquals(FuelPaymentMode.UNKNOWN, inferFuelPaymentMode("Spent Rs 3000 at IOCL", "IOCL"))
    }

    @Test
    fun `BPCL fuel rewards and surcharge waiver policies can be configured independently`() {
        val date = LocalDate.of(2026, 11, 25)
        val rewardOnlyCard = sbiBpcl.copy(
            fuelSurchargeRatePct = 0.0,
            fuelSurchargeWaiverPct = 0.0,
            fuelSurchargeWaiverCap = null,
            fuelSurchargeWaiverMaxTransaction = null,
        )
        val waiverOnlyCard = sbiBpcl.copy(
            fuelRatePct = 0.0,
            fuelMonthlyCap = 0.0,
            fuelRewardPointsPer100 = 0.0,
            fuelRewardPointValueInr = 0.0,
        )
        val rewardOnly = compare(
            PayType.FUEL,
            3000.0,
            emptyList(),
            date,
            cfg.copy(customCards = listOf(rewardOnlyCard)),
        ).first { it.cardKey == "BPCL" }
        val waiverOnly = compare(
            PayType.FUEL,
            3000.0,
            emptyList(),
            date,
            cfg.copy(customCards = listOf(waiverOnlyCard)),
        ).first { it.cardKey == "BPCL" }

        assertEquals(187.5, rewardOnly.value, 0.01)
        assertFalse(rewardOnly.benefitComponents.any { it.label == "Surcharge waiver" })
        assertEquals(24.6, waiverOnly.value, 0.01)
        assertEquals(0.0, waiverOnly.benefitComponents.first { it.label == "Reward value" }.amount, 0.01)
        assertEquals(30.0, waiverOnly.benefitComponents.first { it.label == "Surcharge waiver" }.amount, 0.01)
    }

    @Test
    fun `compare ignores transactions before November 1 2026 but keeps newer transactions`() {
        val asOf = LocalDate.of(2026, 11, 2)
        val oldSpend = Transaction(
            "old", CardId.HSBC, 12000.0, LocalDate.of(2026, 10, 31), "", "ZOMATO",
            Category.DINING, Channel.NORMAL, false,
        )
        val recentSpend = oldSpend.copy(id = "recent", date = LocalDate.of(2026, 11, 1))
        val baseline = compare(PayType.DINING, 1000.0, emptyList(), asOf, cfg)
            .first { it.cardKey == CardId.HSBC.name }

        assertEquals(
            baseline.value,
            compare(PayType.DINING, 1000.0, listOf(oldSpend), asOf, cfg)
                .first { it.cardKey == CardId.HSBC.name }.value,
            0.01,
        )
        assertNotEquals(
            baseline.value,
            compare(PayType.DINING, 1000.0, listOf(recentSpend), asOf, cfg)
                .first { it.cardKey == CardId.HSBC.name }.value,
            0.01,
        )
    }

    @Test
    fun `compare ignores primary-only email rows but counts SMS and add-on rows`() {
        val date = LocalDate.of(2026, 11, 1)
        val primaryEmail = Transaction(
            id = "email-primary",
            cardKey = CardId.HSBC.name,
            amount = 12000.0,
            date = date,
            time = "",
            merchant = "ZOMATO",
            category = Category.DINING,
            channel = Channel.NORMAL,
            guessed = false,
            sources = "email",
            holder = "primary",
        )
        val baseline = compare(PayType.DINING, 1000.0, emptyList(), date, cfg)
            .first { it.cardKey == CardId.HSBC.name }.value
        val fromPrimaryEmail = compare(PayType.DINING, 1000.0, listOf(primaryEmail), date, cfg)
            .first { it.cardKey == CardId.HSBC.name }.value
        val fromAddonEmail = compare(PayType.DINING, 1000.0, listOf(primaryEmail.copy(holder = "add-on")), date, cfg)
            .first { it.cardKey == CardId.HSBC.name }.value
        val fromSmsAndEmail = compare(PayType.DINING, 1000.0, listOf(primaryEmail.copy(sources = "email|sms")), date, cfg)
            .first { it.cardKey == CardId.HSBC.name }.value

        assertEquals(baseline, fromPrimaryEmail, 0.01)
        assertNotEquals(baseline, fromAddonEmail, 0.01)
        assertNotEquals(baseline, fromSmsAndEmail, 0.01)
    }

    @Test
    fun `Airtel Axis UPI earns one percent base cashback`() {
        val result = compare(
            PayType.UPI,
            1000.0,
            emptyList(),
            LocalDate.of(2026, 11, 29),
            cfg,
        ).first { it.cardKey == CardId.AIRTEL.name }

        assertEquals(10.0, result.value, 0.01)
        assertEquals("1% base.", result.note)
    }

    @Test
    fun `Airtel cashback rounds down per transaction without a 100 rupee minimum`() {
        val date = LocalDate.of(2026, 11, 29)
        val txs = listOf(
            Transaction("base-1", CardId.AIRTEL, 99.0, date, "", "OTHER", Category.OTHER, Channel.NORMAL, false),
            Transaction("base-2", CardId.AIRTEL, 99.0, date, "", "OTHER", Category.OTHER, Channel.NORMAL, false),
            Transaction("base-3", CardId.AIRTEL, 100.0, date, "", "OTHER", Category.OTHER, Channel.NORMAL, false),
            Transaction("base-4", CardId.AIRTEL, 1200.0, date, "", "OTHER", Category.OTHER, Channel.NORMAL, false),
            Transaction("airtel-1", CardId.AIRTEL, 99.0, date, "", "AIRTEL", Category.AIRTEL, Channel.THANKS, false),
        )
        val summary = summarize(CardId.AIRTEL, txs, date, cfg) as CycleSummary.Airtel
        val comparison = compare(PayType.UPI, 99.0, emptyList(), date, cfg)
            .first { it.cardKey == CardId.AIRTEL.name }

        assertEquals(13.0, summary.baseCashback, 0.01)
        assertEquals(24.0, summary.earned25, 0.01)
        assertEquals(37.0, summary.cashback, 0.01)
        assertEquals(0.0, comparison.value, 0.01)
    }

    @Test
    fun `auto categorization maps food hotels utilities and excluded online shopping`() {
        val cases = listOf(
            "ZOMATO CYBS"               to Category.DINING,
            "SWIGGY INSTA"              to Category.DINING,
            "HOTEL SWAMI"               to Category.DINING,
            "Hotel kalya"               to Category.DINING,
            "AASWAD KITC"               to Category.DINING,
            "AAPULKI SNA"               to Category.DINING,
            "Tea pot Cha"               to Category.DINING,
            "AMAZON UTILITIES"          to Category.UTILITY,
            "GPAY UTILITIES"            to Category.UTILITY,
            "HSBC BILL PAY"             to Category.UTILITY,
            "MSEDCL"                    to Category.UTILITY,
            "MYNTRA DESIGNS"            to Category.SHOPPING_ONLINE,
            "CROMA"                     to Category.SHOPPING,
        )
        for ((merchant, expected) in cases) {
            val (cat, needsConfirm) = guessCategory(merchant, emptyMap())
            assertEquals("Merchant: $merchant", expected, cat)
            assertFalse("Expected auto-confirm for $merchant", needsConfirm)
        }

        for (merchant in listOf("AMAZON PAY INDIA PRIVATET", "AMAZON", "FLIPKART")) {
            val (category, needsConfirm) = guessCategory(merchant, emptyMap())
            assertEquals("Merchant: $merchant", Category.UNSORTED, category)
            assertTrue("Expected review for $merchant", needsConfirm)
        }
        assertEquals(Category.GROCERY to false, guessCategory("FLIPKART MINUTES", emptyMap()))
        assertEquals(Category.GROCERY to false, guessCategory("AMAZON FRESH", emptyMap()))

        val (unknownCat, unknownNeedsConfirm) = guessCategory("PAWAR RAHUL", emptyMap())
        assertEquals(Category.UNSORTED, unknownCat)
        assertTrue(unknownNeedsConfirm)
    }

    @Test
    fun `hsbc excludes amazon flipkart myntra from 10 percent cap while earning 1_5 percent base`() {
        val d = LocalDate.of(2026, 11, 29)
        assertEquals(Kind.BASE, classify(CardId.HSBC, Category.SHOPPING_ONLINE, Channel.NORMAL, 1000.0, d, cfg))
        assertEquals(Kind.ACCEL, classify(CardId.HSBC, Category.SHOPPING, Channel.NORMAL, 1000.0, d, cfg))
        assertEquals(Kind.ACCEL, classify(CardId.HSBC, Category.DINING, Channel.NORMAL, 1000.0, d, cfg))

        // Supermoney & Airtel still treat online shopping normally (not 0%)
        assertEquals(Kind.BASE, classify(CardId.AIRTEL, Category.SHOPPING_ONLINE, Channel.NORMAL, 1000.0, d, cfg))
        assertEquals(Kind.BASE, classify(CardId.SUPER, Category.SHOPPING_ONLINE, Channel.NORMAL, 1000.0, d, cfg))
        assertEquals(Kind.S3, classify(CardId.SUPER, Category.SHOPPING_ONLINE, Channel.SUPERAPP, 1000.0, d, cfg))

        val sum = summarize(
            CardId.HSBC,
            listOf(
                Transaction("1", CardId.HSBC, 10000.0, d, "", "AMAZON", Category.SHOPPING_ONLINE, Channel.NORMAL, false),
                Transaction("2", CardId.HSBC, 1000.0,  d, "", "ZOMATO", Category.DINING,          Channel.NORMAL, false),
            ),
            d,
            cfg,
        ) as CycleSummary.Hsbc

        assertEquals(1000.0, sum.accelSpend, 0.01)
        assertEquals(10000.0, sum.baseSpend, 0.01)
        assertEquals(100.0, sum.earned, 0.01)
        assertEquals(150.0, sum.baseCashback, 0.01)
        assertEquals(250.0, sum.cashback, 0.01)
    }

    @Test
    fun `duplicate detector flags close charges within 15 mins and skips resolved or distant ones`() {
        val d = LocalDate.of(2026, 11, 22)
        val t1 = Transaction("a", CardId.AIRTEL, 12.0, d, "06:13:41", "SHINDESHAHI", Category.UNSORTED, Channel.NORMAL, true)
        val t2 = Transaction("b", CardId.AIRTEL, 12.0, d, "06:16:14", "SHINDESHAHI", Category.UNSORTED, Channel.NORMAL, true)
        val t3 = Transaction("c", CardId.AIRTEL, 18.0, d, "10:47:33", "PUNE METRO",  Category.UNSORTED, Channel.NORMAL, true)
        val t4 = Transaction("d", CardId.AIRTEL, 18.0, d, "17:19:40", "PUNE METRO",  Category.UNSORTED, Channel.NORMAL, true)

        val suspects = detectSuspectDuplicates(listOf(t1, t2, t3, t4))
        assertTrue(suspects.containsKey("b"))
        assertFalse(suspects.containsKey("a"))
        assertFalse(suspects.containsKey("d")) // > 6 hours apart

        // Once resolved, no longer flagged
        val resolved = detectSuspectDuplicates(listOf(t1, t2.copy(reviewStatus = "RESOLVED")))
        assertTrue(resolved.isEmpty())
    }

    @Test
    fun `sms parser parses refund and decline alerts while ignoring bill payments and cashback credits`() {
        val today = LocalDate.of(2026, 11, 30)

        val refundSms = "Refund of INR 540.00 from ZOMATO has been credited back to your HSBC Credit Card xx6291 on 28/11/26."
        val r1 = parseSmsBlock(refundSms, today)
        assertEquals(1, r1.size)
        val alert1 = r1[0] as ParseResult.Alert
        assertEquals(AlertType.REFUND, alert1.type)
        assertEquals("6291", alert1.last4)
        assertEquals(540.0, alert1.amount, 0.01)
        assertEquals("ZOMATO", alert1.merchant)
        assertEquals(LocalDate.of(2026, 11, 28), alert1.date)

        val axisReverseSms = "Transaction of INR 399 on Axis Bank Credit Card XX1738 at SWIGGY has been reversed on 29-11-26."
        val alert2 = parseSmsBlock(axisReverseSms, today)[0] as ParseResult.Alert
        assertEquals(AlertType.REFUND, alert2.type)
        assertEquals("1738", alert2.last4)
        assertEquals(399.0, alert2.amount, 0.01)

        // Bill payments must be parsed as BillPayment (not as spend/alert, and not Failure)
        val billSms = "Payment of INR 23539.67 has been received towards your Axis Bank Credit Card XX1738 on 29-11-26 - Axis Bank"
        val billResult = parseSmsBlock(billSms, today)[0]
        assertTrue("Expected BillPayment, got $billResult", billResult is ParseResult.BillPayment)
        assertEquals("1738", (billResult as ParseResult.BillPayment).last4)
        assertEquals(23539.67, billResult.amountPaid, 0.01)

        val cbSms = "Congratulations! INR 149 cashback has been credited to your Airtel Axis Bank Credit Card no. XX1738 for OCT'26 spends."
        assertTrue(parseSmsBlock(cbSms, today)[0] is ParseResult.Failure)
    }

    @Test
    fun `bill SMS parser handles Kotak relay, HDFC direct bill, and HDFC direct payment formats`() {
        val today = LocalDate.of(2026, 11, 30)
        // name-fragment → last4 for relay/direct-bill resolution
        val nameMap = mapOf("hdfc bank" to "4250", "hdfc" to "4250", "sbi" to "6592")

        // Kotak relay for HDFC: "Bill of INR 28637.00 for HDFC BANK CREDIT CARD has been generated. Pay 3 days before 04-Dec-2026"
        val kotakHdfc = "Bill of INR 28637.00 for HDFC BANK CREDIT CARD has been generated. Pay 3 days before 04-Dec-2026"
        val r1 = parseSmsBlock(kotakHdfc, today, nameToLast4 = nameMap)[0]
        assertTrue("Expected BillDue, got $r1", r1 is ParseResult.BillDue)
        val bd1 = r1 as ParseResult.BillDue
        assertEquals("4250", bd1.last4)
        assertEquals(28637.0, bd1.amountDue, 0.01)
        // 04-Dec-2026 + 3 days = 07-Dec-2026
        assertEquals(LocalDate.of(2026, 12, 7), bd1.dueDate)

        // Kotak relay for SBI: "Bill of INR 34404.03 for SBI Card has been generated. Pay 3 days before 10-Dec-2026"
        val kotakSbi = "Bill of INR 34404.03 for SBI Card has been generated. Pay 3 days before 10-Dec-2026"
        val r2 = parseSmsBlock(kotakSbi, today, nameToLast4 = nameMap)[0]
        assertTrue("Expected BillDue, got $r2", r2 is ParseResult.BillDue)
        val bd2 = r2 as ParseResult.BillDue
        assertEquals("6592", bd2.last4)
        assertEquals(34404.03, bd2.amountDue, 0.01)
        assertEquals(LocalDate.of(2026, 12, 13), bd2.dueDate)

        // HDFC direct bill: "Total due Rs. 28,637 by 04-12-2026"
        val hdfcDirect = "Total due Rs. 28,637 by 04-12-2026"
        val r3 = parseSmsBlock(hdfcDirect, today, nameToLast4 = nameMap, sender = "HDFCBK")[0]
        assertTrue("Expected BillDue, got $r3", r3 is ParseResult.BillDue)
        val bd3 = r3 as ParseResult.BillDue
        assertEquals("4250", bd3.last4)
        assertEquals(28637.0, bd3.amountDue, 0.01)
        assertEquals(LocalDate.of(2026, 12, 4), bd3.dueDate)

        // HDFC direct payment: "DEAR HDFCBANK CARDMEMBER, PAYMENT OF Rs. 4389.00 RECEIVED TOWARDS YOUR CREDIT CARD ENDING WITH 4250 ON 1-11-2026"
        val hdfcPayment = "DEAR HDFCBANK CARDMEMBER, PAYMENT OF Rs. 4389.00 RECEIVED TOWARDS YOUR CREDIT CARD ENDING WITH 4250 ON 1-11-2026"
        val r4 = parseSmsBlock(hdfcPayment, today, nameToLast4 = nameMap)[0]
        assertTrue("Expected BillPayment, got $r4", r4 is ParseResult.BillPayment)
        val bp4 = r4 as ParseResult.BillPayment
        assertEquals("4250", bp4.last4)
        assertEquals(4389.0, bp4.amountPaid, 0.01)
        assertEquals(LocalDate.of(2026, 11, 1), bp4.payDate)
    }

    @Test
    fun `buildCycleSnapshot restricts pending items to current statement cycle`() {
        val asOf = LocalDate.of(2026, 11, 30)
        val oldUnknown = Transaction("old", CardId.AIRTEL, 100.0, LocalDate.of(2026, 10, 5), "12:00:00", "SOMEONE", Category.UNSORTED, Channel.NORMAL, true)
        val curUnknown = Transaction("cur", CardId.AIRTEL, 200.0, LocalDate.of(2026, 11, 20), "12:00:00", "SOMEONE", Category.UNSORTED, Channel.NORMAL, true)
        val oldAlert   = TransactionAlert("a1", CardId.AIRTEL, AlertType.REFUND, 50.0, LocalDate.of(2026, 10, 5), "", "ZOMATO", null, "old refund", "PENDING")
        val curAlert   = TransactionAlert("a2", CardId.HSBC,   AlertType.REFUND, 80.0, LocalDate.of(2026, 11, 25), "", "AMAZON", null, "cur refund", "PENDING")

        val snap = buildCycleSnapshot(listOf(oldUnknown, curUnknown), listOf(oldAlert, curAlert), asOf, cfg)
        assertEquals(listOf("cur"), snap.pendingTxs.map { it.id })
        assertEquals(listOf("a2"), snap.pendingAlerts.map { it.id })
        assertEquals(2, snap.totalPendingCount)
    }

    @Test
    fun `custom cards parse generic bank sms and compute cycle summary and fee waiver`() {
        val today = LocalDate.of(2026, 11, 30)
        val hdfc = CustomCardDef(
            id             = "CUSTOM_4250",
            name           = "HDFC Millennia",
            last4          = "4250",
            stmtDay        = 15,
            baseRatePct    = 5.0,
            monthlyCap     = 1000.0,
            feeWaiverSpend = 100000,
            anniversary    = LocalDate.of(2026, 1, 10),
            yearOffset     = 40000.0,
        )
        val sms = "Rs.2500.00 spent on HDFC Bank Credit Card ending 4250 at AMAZON on 25-11-26."
        val parsed = parseSmsBlock(sms, today, setOf("4250"))
        assertEquals(1, parsed.size)
        val ok = parsed[0] as ParseResult.Success
        assertEquals("4250", ok.last4)
        assertEquals(2500.0, ok.amount, 0.01)

        val tx = Transaction("t1", hdfc.id, 2500.0, LocalDate.of(2026, 11, 25), "", "AMAZON", Category.SHOPPING_ONLINE, Channel.NORMAL, false)
        val sum = summarizeCustom(hdfc, listOf(tx), today)
        assertEquals(125.0, sum.cashback, 0.01)
        assertEquals(875.0, sum.room!!, 0.01)

        val waiver = customYearProgress(hdfc, listOf(tx), today)!!
        assertEquals(42500.0, waiver.spentTotal, 0.01)
        assertEquals(57500.0, waiver.toGo, 0.01)

        // EMI / Rent / Wallet loads must be excluded from fee waiver sum per T&C
        val emiTx = Transaction("t2", hdfc.id, 15000.0, LocalDate.of(2026, 11, 26), "", "AMAZON EMI", Category.NOREWARD, Channel.NORMAL, false)
        val waiverWithEmi = customYearProgress(hdfc, listOf(tx, emiTx), today)!!
        assertEquals(42500.0, waiverWithEmi.spentTotal, 0.01)
        assertEquals(15000.0, waiverWithEmi.excludedSpend, 0.01)
    }

    @Test
    fun `parses Kotak debit, SBI add-on, HDFC Spent Rs, and resolves HSBC add-ons`() {
        val today = LocalDate.of(2026, 11, 10)
        val customLast4s = setOf("1234", "5678", "1357", "2468")

        val kotakSms = "Rs.1234.00 spent via Kotak Debit Card XX5678 at TEST STORE on 01/11/2026. Avl bal Rs.23456.78 Not you?Tap https://kotak.bank.in/KBANKT/Fraud"
        val r1 = parseSmsBlock(kotakSms, today, customLast4s)
        assertEquals(1, r1.size)
        val ok1 = r1[0] as ParseResult.Success
        assertEquals("5678", ok1.last4)
        assertEquals(1234.0, ok1.amount, 0.01)
        assertEquals(LocalDate.of(2026, 11, 1), ok1.date)

        val sbiAddonSms = "Rs.321.45 spent on your SBI Credit Card ending 1357 at TEST PETROL on 08/11/26. Trxn. not done by you? Report at https://sbicard.com/Dispute"
        val r2 = parseSmsBlock(sbiAddonSms, today, customLast4s)
        assertEquals(1, r2.size)
        val ok2 = r2[0] as ParseResult.Success
        assertEquals("1357", ok2.last4)
        assertEquals(321.45, ok2.amount, 0.01)
        assertEquals(LocalDate.of(2026, 11, 8), ok2.date)

        val hdfcSms = "Spent Rs.1234 On HDFC Bank Card 2468 At TEST STORE On 2026-11-06:16:23:01."
        val r3 = parseSmsBlock(hdfcSms, today, customLast4s)
        assertEquals(1, r3.size)
        val ok3 = r3[0] as ParseResult.Success
        assertEquals("2468", ok3.last4)
        assertEquals(1234.0, ok3.amount, 0.01)
        assertEquals(LocalDate.of(2026, 11, 6), ok3.date)
        assertEquals("16:23:01", ok3.time)

        assertEquals(CardId.HSBC, cardByLast4("7369")?.id)
        assertEquals(CardId.HSBC, cardByLast4("9072")?.id)
        assertEquals(CardId.HSBC, cardByLast4("6291")?.id)
    }

    @Test
    fun `parses repeated HDFC same-day charges with their individual timestamps`() {
        val sms = """
            Spent Rs.2500 On HDFC Bank Card 4250 At TITAN COMPANY LIMITED On 2026-11-25:14:47:34.Not You? To Block+Reissue Call 18002586161/SMS BLOCK CC 4250 to 7308080808
            Spent Rs.2500 On HDFC Bank Card 4250 At TITAN COMPANY LIMITED On 2026-11-25:19:29:18.Not You? To Block+Reissue Call 18002586161/SMS BLOCK CC 4250 to 7308080808
            Spent Rs.5000 On HDFC Bank Card 4250 At TITAN COMPANY LIMITED On 2026-11-23:18:18:38.Not You? To Block+Reissue Call 18002586161/SMS BLOCK CC 4250 to 7308080808
        """.trimIndent()

        val parsed = parseSmsBlock(sms, LocalDate.of(2026, 11, 30), customLast4s = setOf("4250"))
        val spends = parsed.map { it as ParseResult.Success }

        assertEquals(listOf(2500.0, 2500.0, 5000.0), spends.map { it.amount })
        assertEquals(listOf("14:47:34", "19:29:18", "18:18:38"), spends.map { it.time })
    }
}
