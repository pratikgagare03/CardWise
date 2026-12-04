package `in`.pratik.smartexpenses.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import `in`.pratik.smartexpenses.engine.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val TX_DATE_FMT = DateTimeFormatter.ofPattern("d MMM yyyy")

private data class CardOption(val key: String, val label: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddTransactionDialog(
    initialCardKey: String,
    config: AppConfig,
    onDismiss: () -> Unit,
    onSave: (
        cardKey: String,
        merchant: String,
        amount: Double,
        date: LocalDate,
        category: Category,
        channel: Channel,
        fuelPaymentMode: FuelPaymentMode,
    ) -> Unit,
) {
    val cardOptions = remember(config.customCards) {
        buildList {
            add(CardOption(CardId.HSBC.name, "HSBC Live+ (6291)"))
            config.customCards.forEach { def ->
                val suffix = if (def.addonLast4s.isNotEmpty()) " · add-ons ${def.addonLast4s.joinToString("/")}" else ""
                add(CardOption(def.id, "${def.name} (${def.last4}$suffix)"))
            }
            add(CardOption(CardId.AIRTEL.name, "Airtel Axis (9012)"))
            add(CardOption(CardId.SUPER.name, "Axis Supermoney (1111)"))
        }
    }

    var selectedCardKey by remember(initialCardKey) {
        mutableStateOf(cardOptions.firstOrNull { it.key == initialCardKey }?.key ?: CardId.HSBC.name)
    }
    var amountText by remember { mutableStateOf("") }
    var merchant by remember { mutableStateOf("") }
    var selectedDate by remember { mutableStateOf(LocalDate.now()) }
    var selectedCat by remember { mutableStateOf(Category.OTHER) }
    var userPickedCategory by remember { mutableStateOf(false) }
    var selectedChannel by remember { mutableStateOf(defaultChannel(selectedCardKey, selectedCat)) }
    var fuelPaymentMode by remember { mutableStateOf(FuelPaymentMode.UNKNOWN) }

    var cardExpanded by remember { mutableStateOf(false) }
    var catExpanded by remember { mutableStateOf(false) }
    var chanExpanded by remember { mutableStateOf(false) }
    var fuelModeExpanded by remember { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }

    val selectedCardLabel = cardOptions.firstOrNull { it.key == selectedCardKey }?.label ?: selectedCardKey
    val fuelWaiverConfigured = config.customCards.any {
        it.id == selectedCardKey && it.fuelSurchargeRatePct > 0.0 && it.fuelSurchargeWaiverPct > 0.0
    }
    val parsedAmount = amountText.trim().toDoubleOrNull()
    val canSave = parsedAmount != null && parsedAmount > 0.0

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("Add missed transaction", fontWeight = FontWeight.Bold)
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "For add-on card or missed SMS spends.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMuted,
                )

                // Card picker
                Column {
                    Text("Card", style = MaterialTheme.typography.labelSmall, color = TextMuted)
                    Box {
                        OutlinedButton(
                            onClick = { cardExpanded = true },
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text(selectedCardLabel, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            Text("▾", style = MaterialTheme.typography.bodySmall)
                        }
                        DropdownMenu(expanded = cardExpanded, onDismissRequest = { cardExpanded = false }) {
                            cardOptions.forEach { opt ->
                                DropdownMenuItem(
                                    text = { Text(opt.label, style = MaterialTheme.typography.bodySmall) },
                                    onClick = {
                                        selectedCardKey = opt.key
                                        selectedChannel = defaultChannel(opt.key, selectedCat)
                                        fuelPaymentMode = FuelPaymentMode.UNKNOWN
                                        cardExpanded = false
                                    },
                                    leadingIcon = if (opt.key == selectedCardKey) ({
                                        Icon(Icons.Default.Check, null, modifier = Modifier.size(16.dp))
                                    }) else null,
                                )
                            }
                        }
                    }
                }

                // Amount
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { raw ->
                        if (raw.isEmpty() || raw.matches(Regex("""^\d*\.?\d{0,2}$"""))) {
                            amountText = raw
                        }
                    },
                    label = { Text("Amount (₹)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )

                // Merchant (auto-guesses category until user picks manually)
                OutlinedTextField(
                    value = merchant,
                    onValueChange = { next ->
                        merchant = next
                        if (!userPickedCategory && next.isNotBlank()) {
                            val (guessed, _) = guessCategory(next, emptyMap())
                            if (guessed != Category.UNSORTED) {
                                selectedCat = guessed
                                selectedChannel = defaultChannel(selectedCardKey, guessed)
                                if (guessed != Category.FUEL) fuelPaymentMode = FuelPaymentMode.UNKNOWN
                            }
                        }
                    },
                    label = { Text("Merchant (optional)") },
                    placeholder = { Text("e.g. Zomato, BPCL, Grocery") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                // Date quick chips + picker
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "Date: ${selectedDate.format(TX_DATE_FMT)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextMuted,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val today = LocalDate.now()
                        FilterChip(
                            selected = selectedDate == today,
                            onClick = { selectedDate = today },
                            label = { Text("Today", style = MaterialTheme.typography.labelSmall) },
                        )
                        FilterChip(
                            selected = selectedDate == today.minusDays(1),
                            onClick = { selectedDate = today.minusDays(1) },
                            label = { Text("Yesterday", style = MaterialTheme.typography.labelSmall) },
                        )
                        OutlinedButton(
                            onClick = { showDatePicker = true },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text("Pick date", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                // Category picker
                Column {
                    Text("Category", style = MaterialTheme.typography.labelSmall, color = TextMuted)
                    Box {
                        OutlinedButton(
                            onClick = { catExpanded = true },
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text(selectedCat.label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            Text("▾", style = MaterialTheme.typography.bodySmall)
                        }
                        DropdownMenu(expanded = catExpanded, onDismissRequest = { catExpanded = false }) {
                            Category.editable.filter { it != Category.UNSORTED }.forEach { cat ->
                                DropdownMenuItem(
                                    text = { Text(cat.label, style = MaterialTheme.typography.bodySmall) },
                                    onClick = {
                                        selectedCat = cat
                                        userPickedCategory = true
                                        selectedChannel = defaultChannel(selectedCardKey, cat)
                                        if (cat != Category.FUEL) fuelPaymentMode = FuelPaymentMode.UNKNOWN
                                        catExpanded = false
                                    },
                                    leadingIcon = if (cat == selectedCat) ({
                                        Icon(Icons.Default.Check, null, modifier = Modifier.size(16.dp))
                                    }) else null,
                                )
                            }
                        }
                    }
                }

                if (fuelWaiverConfigured && selectedCat == Category.FUEL) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Fuel payment route", style = MaterialTheme.typography.labelSmall, color = TextMuted)
                        Text(
                            "Only BPCL POS transactions qualify for the surcharge waiver; UPI and unknown routes do not.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextMuted,
                        )
                        Box {
                            OutlinedButton(
                                onClick = { fuelModeExpanded = true },
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    when (fuelPaymentMode) {
                                        FuelPaymentMode.BPCL_POS -> "BPCL POS"
                                        FuelPaymentMode.RUPAY_UPI -> "RuPay UPI"
                                        FuelPaymentMode.UNKNOWN -> "Unknown (no waiver)"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f),
                                )
                                Text("▾", style = MaterialTheme.typography.bodySmall)
                            }
                            DropdownMenu(expanded = fuelModeExpanded, onDismissRequest = { fuelModeExpanded = false }) {
                                listOf(
                                    FuelPaymentMode.UNKNOWN to "Unknown (no waiver)",
                                    FuelPaymentMode.BPCL_POS to "BPCL POS",
                                    FuelPaymentMode.RUPAY_UPI to "RuPay UPI",
                                ).forEach { (mode, label) ->
                                    DropdownMenuItem(
                                        text = { Text(label, style = MaterialTheme.typography.bodySmall) },
                                        onClick = { fuelPaymentMode = mode; fuelModeExpanded = false },
                                        leadingIcon = if (mode == fuelPaymentMode) ({
                                            Icon(Icons.Default.Check, null, modifier = Modifier.size(16.dp))
                                        }) else null,
                                    )
                                }
                            }
                        }
                    }
                }

                // Channel picker (Supermoney only)
                if (selectedCardKey == CardId.SUPER.name) {
                    Column {
                        Text("Paid in", style = MaterialTheme.typography.labelSmall, color = TextMuted)
                        Box {
                            OutlinedButton(
                                onClick = { chanExpanded = true },
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Text(selectedChannel.label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                Text("▾", style = MaterialTheme.typography.bodySmall)
                            }
                            DropdownMenu(expanded = chanExpanded, onDismissRequest = { chanExpanded = false }) {
                                listOf(Channel.NORMAL, Channel.SUPERAPP).forEach { ch ->
                                    DropdownMenuItem(
                                        text = { Text(ch.label, style = MaterialTheme.typography.bodySmall) },
                                        onClick = { selectedChannel = ch; chanExpanded = false },
                                        leadingIcon = if (ch == selectedChannel) ({
                                            Icon(Icons.Default.Check, null, modifier = Modifier.size(16.dp))
                                        }) else null,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = canSave,
                onClick = {
                    parsedAmount?.let { amt ->
                        onSave(selectedCardKey, merchant, amt, selectedDate, selectedCat, selectedChannel, fuelPaymentMode)
                    }
                },
            ) {
                Text("Add")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )

    if (showDatePicker) {
        val initialMillis = selectedDate.atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli()
        val pickerState = rememberDatePickerState(initialSelectedDateMillis = initialMillis)
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        pickerState.selectedDateMillis?.let { millis ->
                            selectedDate = Instant.ofEpochMilli(millis).atZone(ZoneId.of("UTC")).toLocalDate()
                        }
                        showDatePicker = false
                    },
                ) { Text("OK") }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) { Text("Cancel") }
            },
        ) {
            DatePicker(state = pickerState)
        }
    }
}
