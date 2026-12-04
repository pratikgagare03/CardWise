package `in`.pratik.smartexpenses.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import `in`.pratik.smartexpenses.engine.*

private val PRESET_AMOUNTS = listOf(500.0, 1000.0, 2500.0, 5000.0)
private val COMPARE_TYPES = listOf(
    PayType.DINING to "Dining",
    PayType.GROCERY to "Grocery",
    PayType.SHOPPING_ONLINE to "Online shop",
    PayType.UPI to "UPI",
    PayType.AIRTEL_BILL to "Airtel bill",
    PayType.UTILITY to "Utility",
    PayType.OTHER to "Other",
    PayType.FUEL to "Fuel POS",
    PayType.FUEL_UPI to "Fuel UPI",
)

@Composable
@OptIn(ExperimentalLayoutApi::class)
fun CompareScreen(
    state: CompareUiState,
    onAmountChange: (Double) -> Unit,
    onTypeChange: (PayType) -> Unit,
    modifier: Modifier = Modifier,
) {
    var amountText by remember(state.amount) { mutableStateOf(if (state.amount % 1.0 == 0.0) state.amount.toLong().toString() else state.amount.toString()) }
    var expanded by remember { mutableStateOf(false) }
    val colors = expenseColors
    val cashResults = state.results.filter { it.rewardPointsLabel == null }
    val winner = cashResults.firstOrNull()
    val initialResults = state.results.take(3)
    val hiddenCount = (state.results.size - initialResults.size).coerceAtLeast(0)
    val visibleResults = if (expanded) state.results else initialResults

    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SectionCard(accentColor = colors.accent) {
            Text("Which card for this payment?", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("Ranks cards using the cap room left right now.", style = MaterialTheme.typography.bodySmall, color = colors.muted)
            OutlinedTextField(
                value = amountText,
                onValueChange = { value ->
                    amountText = value.filter { it.isDigit() || it == '.' }.take(12)
                    amountText.toDoubleOrNull()?.takeIf { it > 0 }?.let(onAmountChange)
                },
                label = { Text("Amount (₹)") },
                prefix = { Text("₹") },
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                PRESET_AMOUNTS.forEach { preset ->
                    FilterChip(
                        selected = state.amount == preset,
                        onClick = { amountText = preset.toLong().toString(); onAmountChange(preset) },
                        label = { Text(inr0(preset), maxLines = 1) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    )
                }
            }
            HorizontalDivider(color = colors.border)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                COMPARE_TYPES.forEach { (type, label) ->
                    FilterChip(
                        selected = state.payType == type,
                        onClick = { onTypeChange(type) },
                        label = { Text(label) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
        }

        if (visibleResults.isEmpty()) {
            Text("Enter an amount to compare cards.", style = MaterialTheme.typography.bodySmall, color = colors.muted)
        } else {
            visibleResults.forEach { result ->
                val isBest = result.cardKey == winner?.cardKey && result.value > 0
                CompareRow(
                    result = result,
                    isBest = isBest,
                    margin = if (isBest) (cashResults.getOrNull(1)?.let { result.value - it.value } ?: 0.0).coerceAtLeast(0.0) else null,
                    capRoom = state.capRooms[result.cardKey],
                    showUnverified = result.cardKey in state.unverifiedCustomCards,
                    gap = if (!isBest && winner != null && result.rewardPointsLabel == null) (winner.value - result.value).coerceAtLeast(0.0) else null,
                )
            }
            if (!expanded && hiddenCount > 0) {
                OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                    Text("Show $hiddenCount more cards")
                }
            } else if (expanded && state.results.size > 3) {
                TextButton(onClick = { expanded = false }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Show fewer cards") }
            }
        }
        Text("Values are estimates. SBI BPCL fuel points, surcharge waiver, and GST are shown separately.", style = MaterialTheme.typography.labelSmall, color = colors.muted)
    }
}

@Composable
private fun CompareRow(
    result: CompareResult,
    isBest: Boolean,
    margin: Double?,
    capRoom: Pair<Double, Double>?,
    showUnverified: Boolean,
    gap: Double?,
) {
    val colors = expenseColors
    SectionCard(accentColor = if (isBest) colors.good else colors.border) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(result.cardName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                if (isBest) StatusBadge("USE THIS", colors.good, colors.onGood)
                if (showUnverified) StatusBadge("UNVERIFIED RATE", colors.warn, colors.onWarn)
                Text(result.note.replace("1% base + ₹", "1% plus ₹").replace(" unlocked on Airtel bills", " of extra Airtel bill cashback"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
                result.benefitComponents.forEach { component ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(component.label, style = MaterialTheme.typography.labelSmall, color = colors.muted)
                        val amountText = component.rewardPointsLabel?.let {
                            "${formatRewardPoints(component.amount)} $it"
                        } ?: "${if (component.isDeduction) "−" else ""}${inr(component.amount)}"
                        Text(amountText, style = MaterialTheme.typography.labelSmall, color = colors.text)
                    }
                }
                if (isBest && capRoom != null) {
                    val used = minOf(result.value, capRoom.first.coerceAtLeast(0.0))
                    Text("Uses ${inr(used)} of your ${inr(capRoom.first)} cap room, leaving ${inr((capRoom.first - used).coerceAtLeast(0.0))}.", style = MaterialTheme.typography.bodySmall, color = colors.text)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    if (result.rewardPointsLabel != null) formatRewardPoints(result.value) else inr(result.value),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (isBest) colors.good else colors.text,
                    textAlign = TextAlign.End,
                )
                margin?.takeIf { it > 0.005 }?.let { Text("+${inr(it)} vs next best", color = colors.good, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold) }
                gap?.takeIf { it > 0.005 }?.let { Text("−${inr(it)}", color = colors.muted, style = MaterialTheme.typography.bodySmall) }
                if (result.rewardPointsLabel != null) Text(result.rewardPointsLabel, color = colors.muted, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun StatusBadge(text: String, background: androidx.compose.ui.graphics.Color, foreground: androidx.compose.ui.graphics.Color) {
    Surface(color = background, contentColor = foreground, shape = MaterialTheme.shapes.small) {
        Text(text, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
    }
}
