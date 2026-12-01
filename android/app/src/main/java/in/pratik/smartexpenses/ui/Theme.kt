package `in`.pratik.smartexpenses.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** Semantic design tokens shared by all screens. */
data class ExpenseColors(
    val background: Color,
    val card: Color,
    val border: Color,
    val text: Color,
    val muted: Color,
    val inset: Color,
    val track: Color,
    val accent: Color,
    val onAccent: Color,
    val good: Color,
    val onGood: Color,
    val warn: Color,
    val onWarn: Color,
    val warnBackground: Color,
    val danger: Color,
    val onDanger: Color,
)

private val GraphiteIndigo = ExpenseColors(
    background = Color(0xFF0E1014), card = Color(0xFF171A21), border = Color(0xFF2A2F3B),
    text = Color(0xFFEEF1F6), muted = Color(0xFFA6AFBF), inset = Color(0xFF0B0D11),
    track = Color(0xFF262B36), accent = Color(0xFF8B93FF), onAccent = Color(0xFF101323),
    good = Color(0xFF4ADE80), onGood = Color(0xFF062512), warn = Color(0xFFF5B942),
    onWarn = Color(0xFF241805), warnBackground = Color(0xFF241C0A),
    danger = Color(0xFFFF6B6B), onDanger = Color(0xFF2A0808),
)

private val LightPaper = ExpenseColors(
    background = Color(0xFFF5F6F8), card = Color(0xFFFFFFFF), border = Color(0xFFDDE1E8),
    text = Color(0xFF11151C), muted = Color(0xFF566070), inset = Color(0xFFF0F2F6),
    track = Color(0xFFE3E7EE), accent = Color(0xFF2F5BEA), onAccent = Color.White,
    good = Color(0xFF15803D), onGood = Color.White, warn = Color(0xFFB45309),
    onWarn = Color(0xFFFFFFFF), warnBackground = Color(0xFFFFF4DE),
    danger = Color(0xFFB91C1C), onDanger = Color.White,
)

private val LocalExpenseColors = staticCompositionLocalOf { GraphiteIndigo }
val expenseColors: ExpenseColors @Composable get() = LocalExpenseColors.current

private val DarkScheme = darkColorScheme(
    primary = GraphiteIndigo.accent, onPrimary = GraphiteIndigo.onAccent,
    secondary = GraphiteIndigo.good, onSecondary = GraphiteIndigo.onGood,
    error = GraphiteIndigo.danger, onError = GraphiteIndigo.onDanger,
    background = GraphiteIndigo.background, onBackground = GraphiteIndigo.text,
    surface = GraphiteIndigo.card, onSurface = GraphiteIndigo.text,
    surfaceVariant = GraphiteIndigo.inset, onSurfaceVariant = GraphiteIndigo.muted,
    outline = GraphiteIndigo.border, outlineVariant = GraphiteIndigo.track,
)

private val LightScheme = lightColorScheme(
    primary = LightPaper.accent, onPrimary = LightPaper.onAccent,
    secondary = LightPaper.good, onSecondary = LightPaper.onGood,
    error = LightPaper.danger, onError = LightPaper.onDanger,
    background = LightPaper.background, onBackground = LightPaper.text,
    surface = LightPaper.card, onSurface = LightPaper.text,
    surfaceVariant = LightPaper.inset, onSurfaceVariant = LightPaper.muted,
    outline = LightPaper.border, outlineVariant = LightPaper.track,
)

@Composable
fun SmartExpensesTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colors = if (darkTheme) GraphiteIndigo else LightPaper
    val base = Typography()
    val tabular = base.copy(
        displayLarge = base.displayLarge.copy(fontFeatureSettings = "tnum"),
        displayMedium = base.displayMedium.copy(fontFeatureSettings = "tnum"),
        displaySmall = base.displaySmall.copy(fontFeatureSettings = "tnum"),
        headlineLarge = base.headlineLarge.copy(fontFeatureSettings = "tnum"),
        headlineMedium = base.headlineMedium.copy(fontFeatureSettings = "tnum"),
        headlineSmall = base.headlineSmall.copy(fontFeatureSettings = "tnum"),
        titleLarge = base.titleLarge.copy(fontFeatureSettings = "tnum"),
        titleMedium = base.titleMedium.copy(fontFeatureSettings = "tnum"),
        titleSmall = base.titleSmall.copy(fontFeatureSettings = "tnum"),
        bodyLarge = base.bodyLarge.copy(fontFeatureSettings = "tnum"),
        bodyMedium = base.bodyMedium.copy(fontFeatureSettings = "tnum"),
        bodySmall = base.bodySmall.copy(fontFeatureSettings = "tnum"),
        labelLarge = base.labelLarge.copy(fontFeatureSettings = "tnum"),
        labelMedium = base.labelMedium.copy(fontFeatureSettings = "tnum"),
        labelSmall = base.labelSmall.copy(fontFeatureSettings = "tnum"),
    )
    CompositionLocalProvider(LocalExpenseColors provides colors) {
        MaterialTheme(colorScheme = if (darkTheme) DarkScheme else LightScheme, typography = tabular, content = content)
    }
}

// Compatibility names keep the existing composables on the same semantic tokens while screens
// are migrated. These are composable getters, so light/dark mode is resolved from the current theme.
val VoidBg @Composable get() = expenseColors.background
val GlassTop @Composable get() = expenseColors.card
val GlassBottom @Composable get() = expenseColors.card
val TrackDark @Composable get() = expenseColors.track
val TextMuted @Composable get() = expenseColors.muted
val NeonCyan @Composable get() = expenseColors.accent
val NeonAqua @Composable get() = expenseColors.accent
val NeonSky @Composable get() = expenseColors.accent
val NeonMint @Composable get() = expenseColors.good
val NeonPink @Composable get() = expenseColors.danger
val NeonCoral @Composable get() = expenseColors.warn
val NeonViolet @Composable get() = expenseColors.accent
val NeonIndigo @Composable get() = expenseColors.accent
val NeonAmber @Composable get() = expenseColors.warn
val NeonRed @Composable get() = expenseColors.danger

@Composable fun goodColor() = expenseColors.good
@Composable fun warnColor() = expenseColors.warn
@Composable fun badColor() = expenseColors.danger
@Composable fun goodBg() = expenseColors.good.copy(alpha = .12f)
@Composable fun warnBg() = expenseColors.warnBackground
@Composable fun badBg() = expenseColors.danger.copy(alpha = .12f)
