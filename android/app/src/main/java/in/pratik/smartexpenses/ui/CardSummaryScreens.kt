package `in`.pratik.smartexpenses.ui

// ─────────────────────────────────────────────────────────────────────────────
// CardSummaryScreens.kt
//
// Three glassy neon-accented card panels — HSBC Live+, Airtel Axis, Axis Supermoney.
// ─────────────────────────────────────────────────────────────────────────────

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import `in`.pratik.smartexpenses.engine.CycleSummary
import `in`.pratik.smartexpenses.engine.FuelPaymentMode
import `in`.pratik.smartexpenses.engine.fuelNetReturnRatePct
import `in`.pratik.smartexpenses.engine.fuelRewardValueRatePct

// ── HSBC Live+ ────────────────────────────────────────────────────────────────

@Composable
fun HsbcCard(s: CycleSummary.Hsbc, modifier: Modifier = Modifier) {
    SectionCard(modifier = modifier, accentColor = NeonCyan) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "HSBC Live+",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = Color(0xFFE0F2FE),
            )
            NeonBadge(
                text  = "${s.daysLeft.coerceAtLeast(0)}d left",
                color = NeonSky,
            )
        }

        CashbackHero(
            cashback    = s.cashback,
            cycleLabel  = cycleLabelShort(s.cycleStart, s.cycleEnd, s.daysLeft),
            accentColor = NeonAqua,
        )

        val frac = if (s.capAmount > 0) (s.earned / s.capAmount).toFloat() else 0f
        val tone = when {
            s.room <= 0       -> MeterTone.BAD
            frac > 0.8f       -> MeterTone.WARN
            else              -> MeterTone.DEFAULT
        }
        CapMeter(
            label          = "10% cashback used",
            valueText      = "${inr(s.earned)} of ${inr0(s.capAmount)}",
            fraction       = frac,
            tone           = tone,
            gradientColors = if (tone == MeterTone.DEFAULT) listOf(NeonAqua, NeonSky) else null,
        )

        Text(
            text  = "${inr(s.room)} cap room left · ${inr0(s.spendLeft)} more dining/grocery/in-store shopping/utility earns 10%",
            style = MaterialTheme.typography.bodySmall,
            color = if (s.room <= 0) badColor() else NeonSky,
        )

        HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
        FactRow("Eligible spend at 10%",   inr0(s.accelSpend))
        FactRow("Other spend at 1.5%",     inr0(s.baseSpend))
        FactRow("1.5% base cashback",      inr(s.baseCashback))
    }
}

// ── Airtel Axis ───────────────────────────────────────────────────────────────

@Composable
fun AirtelCard(s: CycleSummary.Airtel, modifier: Modifier = Modifier) {
    SectionCard(modifier = modifier, accentColor = NeonPink) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Airtel Axis",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = Color(0xFFFCE7F3),
            )
            NeonBadge(
                text  = "${s.daysLeft.coerceAtLeast(0)}d left",
                color = NeonPink,
            )
        }

        CashbackHero(
            cashback    = s.cashback,
            cycleLabel  = cycleLabelShort(s.cycleStart, s.cycleEnd, s.daysLeft),
            accentColor = Color(0xFFFF6B9E),
        )

        val frac25 = if (s.raw25 > 0) (s.earned25 / s.raw25).toFloat() else 0f
        CapMeter(
            label          = "25% on Airtel bills",
            valueText      = "${inr(s.earned25)} of ${inr(s.raw25)}",
            fraction       = frac25,
            gradientColors = listOf(NeonPink, NeonCoral),
        )

        when {
            s.needMoreBase > 0 ->
                Callout(
                    text        = "Spend ${inr0(Math.ceil(s.needMoreBase))} more (other purchases) to fully unlock cashback on existing Airtel bills.",
                    background  = warnBg(),
                    borderColor = NeonAmber,
                )
            s.airtelBillSpend == 0.0 ->
                Text(
                    "No Airtel bills yet. Your base spend allows ${inr0(s.cap25 / 0.25)} of Airtel bills at 25%.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMuted,
                )
            else ->
                Text(
                    "${inr(s.room25)} cap room · ${inr0(s.spendLeft25)} more Airtel bills still earn 25%",
                    style = MaterialTheme.typography.bodySmall,
                    color = NeonMint,
                )
        }

        HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
        FactRow("Airtel bill spend",   inr0(s.airtelBillSpend))
        FactRow("Other spend",         inr0(s.baseSpend))
        FactRow("1% base cashback",    inr(s.baseCashback))
        FactRow("25% cap (2× base)",   inr(s.cap25))
        if (s.lostCashback > 0.005)
            FactRow("⚠ Uncapped cashback lost", inr(s.lostCashback))
    }
}

// ── Axis Supermoney ───────────────────────────────────────────────────────────

@Composable
fun SuperCard(s: CycleSummary.Super, modifier: Modifier = Modifier) {
    SectionCard(modifier = modifier, accentColor = NeonViolet) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Axis Supermoney",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = Color(0xFFF3E8FF),
            )
            NeonBadge(
                text  = "${s.daysLeft.coerceAtLeast(0)}d left",
                color = NeonViolet,
            )
        }

        CashbackHero(
            cashback    = s.cashback,
            cycleLabel  = cycleLabelShort(s.cycleStart, s.cycleEnd, s.daysLeft),
            accentColor = Color(0xFFC084FC),
        )

        val frac = if (s.cap3 > 0) (s.earned3 / s.cap3).toFloat() else 0f
        val tone = when {
            s.room3 <= 0  -> MeterTone.BAD
            frac > 0.8f   -> MeterTone.WARN
            else          -> MeterTone.DEFAULT
        }
        CapMeter(
            label          = "3% on super.money payments",
            valueText      = "${inr(s.earned3)} of ${inr(s.cap3)}",
            fraction       = frac,
            tone           = tone,
            gradientColors = if (tone == MeterTone.DEFAULT) listOf(NeonViolet, NeonSky) else null,
        )

        Text(
            text  = "${inr(s.room3)} cap room left · ${inr0(s.spendLeft3)} more in ≥₹100 payments earns 3%",
            style = MaterialTheme.typography.bodySmall,
            color = if (s.room3 <= 0) badColor() else Color(0xFFC084FC),
        )

        if (s.surplus > 0.005) {
            Callout(
                text        = "${inr(s.surplus)} of 3% cashback is over the cap. Axis carries it forward for two statement cycles.",
                background  = warnBg(),
                borderColor = NeonAmber,
            )
        }

        HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
        FactRow("super.money payments at 3%", inr0(s.superAppSpend))
        FactRow("Other spend at 1%",          inr0(s.otherSpend))
        FactRow("Cap: ₹100 or 1% cashback",   inr(s.cap3))
        FactRow("1% cashback on other spend", inr(s.other1Cashback))
    }
}

// ── Custom User Card ──────────────────────────────────────────────────────────

@Composable
fun CustomCardPanel(s: CycleSummary.Custom, modifier: Modifier = Modifier) {
    SectionCard(modifier = modifier, accentColor = if (s.def.isDebit) NeonMint else NeonSky) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${s.def.name} · ${s.def.last4}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFE0F2FE),
                )
                if (s.def.isDebit) {
                    NeonBadge(text = "DEBIT", color = NeonMint)
                }
            }
            NeonBadge(
                text  = "${s.daysLeft.coerceAtLeast(0)}d left",
                color = if (s.def.isDebit) NeonMint else NeonSky,
            )
        }

        val isFuelPointsCard = s.def.fuelRewardPointsPer100 > 0.0
        if (s.def.baseRatePct > 0.0 || s.def.rewardsArePoints) {
            val showCashEquivalent = isFuelPointsCard && s.def.fuelRewardPointValueInr > 0.0
            val cashEquivalent = s.cashback * s.def.fuelRewardPointValueInr
            CashbackHero(
                cashback    = if (showCashEquivalent) cashEquivalent else s.cashback,
                cycleLabel  = cycleLabelShort(s.cycleStart, s.cycleEnd, s.daysLeft),
                accentColor = NeonMint,
                valueLabel  = when {
                    showCashEquivalent -> "reward value expected"
                    s.def.rewardsArePoints -> "${s.def.rewardPointsLabel} expected"
                    else -> "expected this cycle"
                },
                valueText = when {
                    showCashEquivalent -> inr(cashEquivalent)
                    s.def.rewardsArePoints -> formatRewardPoints(s.cashback)
                    else -> inr(s.cashback)
                },
            )
        } else {
            Text(
                text  = "Reward points not tracked · ${cycleLabelShort(s.cycleStart, s.cycleEnd, s.daysLeft)}",
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
            )
        }

        if (!isFuelPointsCard) {
            val cap = s.def.monthlyCap
            if (cap != null && cap > 0) {
                val frac = (s.earned / cap).toFloat()
                val tone = when {
                    (s.room ?: 0.0) <= 0 -> MeterTone.BAD
                    frac > 0.8f          -> MeterTone.WARN
                    else                 -> MeterTone.DEFAULT
                }
                CapMeter(
                    label          = if (s.def.rewardsArePoints) "${s.def.rewardPointsLabel} cap" else "${s.def.baseRatePct}% cashback cap",
                    valueText      = if (s.def.rewardsArePoints) "${formatRewardPoints(s.earned)} of ${formatRewardPoints(cap)}" else "${inr(s.earned)} of ${inr0(cap)}",
                    fraction       = frac,
                    tone           = tone,
                    gradientColors = if (tone == MeterTone.DEFAULT) listOf(NeonMint, NeonSky) else null,
                )
            }

            s.def.perTxCap?.let { ptCap ->
                Text(
                    text  = "Max ${inr0(ptCap)} ${if (s.def.rewardsArePoints) s.def.rewardPointsLabel else "cashback"} per transaction",
                    style = MaterialTheme.typography.bodySmall,
                    color = NeonSky,
                )
            }
        }
        if (s.def.isDebit) {
            Text(
                text  = "Requires ₹10,000 single credit this month to earn cashback",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFFFBBF24),
            )
        }

        if (isFuelPointsCard) {
            HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
            FactRow("BPCL fuel spend", inr0(s.fuelSpend))
            FactRow("Fuel reward value", inr(s.fuelRewardValue))
            FactRow("POS surcharge waived", inr(s.fuelSurchargeWaiver))
        } else {
            HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
            if (s.def.baseRatePct > 0.0) {
                FactRow(
                    if (s.def.rewardsArePoints) "Base reward rate" else "Base cashback rate",
                    if (s.def.rewardsArePoints) {
                        "${s.def.baseRatePct} ${s.def.rewardPointsLabel} per ₹100"
                    } else "${s.def.baseRatePct}%",
                )
                FactRow("Eligible spend", inr0(s.eligibleSpend))
            }
            if (s.def.fuelRatePct > 0.0 || s.def.fuelRewardPointsPer100 > 0.0 || s.def.fuelSurchargeRatePct > 0.0) {
                if (s.def.fuelRewardPointsPer100 > 0.0) {
                    FactRow(
                        "BPCL fuel earn rate",
                        "${s.def.fuelRewardPointsPer100} ${s.def.rewardPointsLabel} per ₹100",
                    )
                    FactRow("Fuel reward value rate", "${s.def.fuelRewardValueRatePct()}%")
                    FactRow("Fuel reward points this cycle", formatRewardPoints(s.fuelRewardPoints))
                    FactRow("Fuel reward value", inr(s.fuelRewardValue))
                } else if (s.def.fuelRatePct > 0.0) {
                    FactRow("BPCL fuel reward value", "${s.def.fuelRatePct}%")
                }
                if (s.def.fuelRatePct > 0.0 || s.def.fuelRewardPointsPer100 > 0.0) {
                    s.def.fuelMonthlyCap?.let { FactRow("Fuel reward cap / cycle", inr0(it)) }
                }
                if (s.def.fuelSurchargeRatePct > 0.0) {
                    FactRow(
                        "POS net return / ₹100",
                        "${inr(s.def.fuelNetReturnRatePct(FuelPaymentMode.BPCL_POS))} (${String.format(java.util.Locale.ROOT, "%.2f%%", s.def.fuelNetReturnRatePct(FuelPaymentMode.BPCL_POS))})",
                    )
                    FactRow("Fuel surcharge", inr(s.fuelSurcharge))
                    FactRow("Surcharge waived", inr(s.fuelSurchargeWaiver))
                    FactRow("GST on surcharge", inr(s.fuelSurchargeGst))
                    FactRow("Fuel net benefit", inr(s.fuelNetBenefit))
                    if (s.fuelSpend > 0.0) {
                        FactRow(
                            "Net effective return",
                            "%.2f%%".format(java.util.Locale.ROOT, s.fuelNetBenefit / s.fuelSpend * 100.0),
                        )
                    }
                }
                Text(
                    buildString {
                        append("GST on the fuel surcharge is not waived.")
                        s.def.fuelSurchargeWaiverCap?.let { append(" POS waiver cap: ${inr0(it)} per statement cycle.") }
                        s.def.fuelSurchargeWaiverMaxTransaction?.let { append(" Eligible POS transactions are up to ${inr0(it)}; RuPay UPI does not qualify.") }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = NeonSky,
                )
            }
            if (s.def.tanishqRatePct > 0.0) {
                FactRow("Tanishq partner rewards", "${s.def.tanishqRatePct}% NeuCoins")
            }
            FactRow("Total spend", inr0(s.totalSpend))
        }
    }
}
