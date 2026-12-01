package `in`.pratik.smartexpenses.ui

// ─────────────────────────────────────────────────────────────────────────────
// Components.kt  — Glassy, neon-accented Compose components shared across screens
// ─────────────────────────────────────────────────────────────────────────────

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

// ── INR formatting helpers ────────────────────────────────────────────────────

fun formatInr(amount: Double, decimals: Int = 2): String {
    val places = decimals.coerceAtLeast(0)
    val rounded = BigDecimal.valueOf(amount).setScale(places, RoundingMode.HALF_UP).abs().toPlainString().split('.')
    val digits = rounded[0]
    val grouped = if (digits.length <= 3) digits else {
        val head = digits.dropLast(3).reversed().chunked(2).asReversed().joinToString(",") { it.reversed() }
        "$head,${digits.takeLast(3)}"
    }
    val sign = if (amount < 0) "-" else ""
    val fraction = if (places > 0) ".${rounded.getOrElse(1) { "" }.padEnd(places, '0')}" else ""
    val formatted = "$sign$grouped$fraction"
    return "₹$formatted"
}
fun inr(a: Double) = formatInr(a, 2)
fun inr0(a: Double) = formatInr(a, 0)
fun formatRewardPoints(points: Double): String = NumberFormat.getNumberInstance(Locale.forLanguageTag("en-IN")).apply {
    maximumFractionDigits = 2
}.format(points)

// ── Ambient Cyber Backdrop ────────────────────────────────────────────────────

@Composable
fun CyberBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier.fillMaxSize().background(expenseColors.background),
        content = content,
    )
}

// ── CapMeter (animated neon gradient bar) ─────────────────────────────────────

enum class MeterTone { DEFAULT, GOOD, WARN, BAD }

@Composable
fun CapMeter(
    label: String,
    valueText: String,
    fraction: Float,
    tone: MeterTone = MeterTone.DEFAULT,
    gradientColors: List<Color>? = null,
    modifier: Modifier = Modifier,
) {
    val barGradient = gradientColors ?: when (tone) {
        MeterTone.GOOD    -> listOf(NeonMint, NeonAqua)
        MeterTone.WARN    -> listOf(NeonAmber, NeonCoral)
        MeterTone.BAD     -> listOf(NeonPink, NeonRed)
        MeterTone.DEFAULT -> listOf(NeonAqua, NeonSky)
    }
    val animFrac by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(450), label = "meter")
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = TextMuted)
            Text(valueText, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = expenseColors.text)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(CircleShape)
                .background(expenseColors.track)
        ) {
            if (animFrac > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(animFrac)
                        .clip(CircleShape)
                        .background(Brush.horizontalGradient(barGradient))
                )
            }
        }
    }
}

// ── FactRow ───────────────────────────────────────────────────────────────────

@Composable
fun FactRow(label: String, value: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = TextMuted)
        Text(value, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, color = expenseColors.text)
    }
}

// ── Glassy SectionCard ────────────────────────────────────────────────────────

@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    accentColor: Color = NeonCyan,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(expenseColors.card)
            .border(
                width = 1.dp,
                color = accentColor.copy(alpha = 0.55f),
                shape = shape,
            )
    ) {
        CompositionLocalProvider(LocalContentColor provides expenseColors.text) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
        }
    }
}

// ── CashbackHero ──────────────────────────────────────────────────────────────

@Composable
fun CashbackHero(
    cashback: Double,
    cycleLabel: String,
    accentColor: Color = NeonMint,
    valueLabel: String = "expected this cycle",
    valueText: String = inr(cashback),
) {
    Column {
        Text(
            text  = valueText,
            style = MaterialTheme.typography.displaySmall,
            fontWeight = FontWeight.Bold,
            color = accentColor,
        )
        Text(
            text  = "$valueLabel · $cycleLabel",
            style = MaterialTheme.typography.bodySmall,
            color = TextMuted,
        )
    }
}

// ── Neon Pill Badge ───────────────────────────────────────────────────────────

@Composable
fun NeonBadge(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.16f))
            .border(0.8.dp, color.copy(alpha = 0.45f), CircleShape)
            .padding(horizontal = 9.dp, vertical = 3.dp)
    ) {
        Text(
            text       = text,
            style      = MaterialTheme.typography.labelSmall,
            color      = color,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

// ── Callout box ───────────────────────────────────────────────────────────────

@Composable
fun Callout(
    text: String,
    background: Color,
    borderColor: Color = NeonAmber,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(background)
            .border(0.8.dp, borderColor.copy(alpha = 0.45f), shape)
            .padding(12.dp)
    ) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = expenseColors.text)
    }
}

// ── Cycle label helper ────────────────────────────────────────────────────────

fun cycleLabelShort(start: java.time.LocalDate, end: java.time.LocalDate, daysLeft: Long): String {
    val mon = arrayOf("Jan","Feb","Mar","Apr","May","Jun","Jul","Aug","Sep","Oct","Nov","Dec")
    fun fmt(d: java.time.LocalDate) = "${d.dayOfMonth} ${mon[d.monthValue-1]}"
    val left = when {
        daysLeft < 0 -> "ended"
        daysLeft == 0L -> "ends today"
        daysLeft == 1L -> "1 day left"
        else -> "$daysLeft days left"
    }
    return "${fmt(start)} – ${fmt(end)} · $left"
}
