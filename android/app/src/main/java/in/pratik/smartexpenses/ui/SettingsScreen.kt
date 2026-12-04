package `in`.pratik.smartexpenses.ui

// ─────────────────────────────────────────────────────────────────────────────
// SettingsScreen.kt
//
// Configure:
//   1. Yearly fee waiver anniversary dates & pre-tracking spend offsets
//   2. Rule toggles (Airtel bill base cashback)
//   3. Add / remove additional credit cards (with auto SMS scanning)
// ─────────────────────────────────────────────────────────────────────────────

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import `in`.pratik.smartexpenses.receiver.EmailSyncStatus
import `in`.pratik.smartexpenses.data.UnassignedAlertEntity
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import `in`.pratik.smartexpenses.engine.*
import `in`.pratik.smartexpenses.receiver.InboxBackfillWorker
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.Instant
import java.time.ZoneId

private val INPUT_MY = DateTimeFormatter.ofPattern("MM/yy")

private fun formatDateInput(d: LocalDate?): String = d?.format(INPUT_MY) ?: ""

private fun parseMonthYearFlexible(raw: String): LocalDate? {
    val s = raw.trim()
    if (s.isEmpty()) return null
    // Match MM/YY, M/YY, MM/YYYY, MM-YY, MM-YYYY (card expiry format)
    val my = Regex("""^(\d{1,2})[\/\-](\d{2}|\d{4})$""").find(s)
    if (my != null) {
        val month = my.groupValues[1].toIntOrNull() ?: return null
        val yRaw  = my.groupValues[2].toIntOrNull() ?: return null
        val year  = if (my.groupValues[2].length == 2) 2000 + yRaw else yRaw
        return runCatching { LocalDate.of(year, month, 1) }.getOrNull()
    }
    // Fallback for full dates if entered
    return runCatching { LocalDate.parse(s, DateTimeFormatter.ofPattern("dd-MM-yyyy")) }.getOrNull()
        ?: runCatching { LocalDate.parse(s, DateTimeFormatter.ofPattern("dd/MM/yyyy")) }.getOrNull()
        ?: runCatching { LocalDate.parse(s) }.getOrNull()
}

@Composable
private fun CollapsibleSettingsSection(
    title: String,
    summary: String,
    accentColor: Color,
    initiallyExpanded: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by rememberSaveable(title) { mutableStateOf(initiallyExpanded) }
    SectionCard(accentColor = accentColor) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    if (summary.isNotBlank()) Text(summary, style = MaterialTheme.typography.labelSmall, color = TextMuted, maxLines = 1)
                }
                Text(if (expanded) "⌃" else "⌄", color = accentColor, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
            if (expanded) {
                HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                Column(verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
            }
        }
    }
}

@Composable
private fun SyncCountTile(value: String, label: String, modifier: Modifier = Modifier) {
    Surface(modifier = modifier, color = expenseColors.inset, shape = RoundedCornerShape(12.dp), border = androidx.compose.foundation.BorderStroke(1.dp, expenseColors.border)) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(label, style = MaterialTheme.typography.labelSmall, color = TextMuted)
        }
    }
}

@Composable
private fun CardNumberLine(last4: String, cardName: String, holder: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Column {
            Text("••$last4", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text("$cardName · $holder", style = MaterialTheme.typography.bodySmall, color = TextMuted)
        }
    }
}

@Composable
private fun UnknownCardAssignment(alert: UnassignedAlertEntity, config: AppConfig, onAssign: (String, String) -> Unit) {
    var expanded by remember(alert.messageId) { mutableStateOf(false) }
    val options = CARDS.map { it.id.name to it.name } + config.customCards.map { it.id to it.name }
    SectionCard(accentColor = expenseColors.warn) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("••${alert.last4} · not assigned", color = expenseColors.warn, fontWeight = FontWeight.Bold)
                Text("${alert.bank} · ${alert.merchant} · ${inr(alert.amount)}", style = MaterialTheme.typography.bodySmall, color = TextMuted, maxLines = 2)
            }
            Box {
                TextButton(onClick = { expanded = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Assign") }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    options.forEach { (id, name) -> DropdownMenuItem(text = { Text("$name · add-on") }, onClick = { expanded = false; onAssign(alert.messageId, id) }) }
                }
            }
        }
    }
}

@Composable
fun SettingsScreen(
    config: AppConfig,
    onUpdateConfig: (suspend (AppConfig) -> AppConfig) -> Unit,
    signedInEmail: String,
    onSignOut: () -> Unit,
    onSaveEmailSync: (String, Boolean) -> Unit,
    unassignedAlerts: List<UnassignedAlertEntity>,
    onAssignUnassigned: (String, String) -> Unit,
    emailSyncStatus: EmailSyncStatus,
    onAddCustomCard: (CustomCardDef) -> Unit,
    onUpdateCustomCard: (CustomCardDef) -> Unit,
    onRemoveCustomCard: (String) -> Unit,
    driveBackupStatus: `in`.pratik.smartexpenses.backup.DriveBackupStatus,
    onSaveBackupPassword: (String) -> Result<Unit>,
    onAuthorizeDrive: () -> Unit,
    onPauseDriveBackup: () -> Unit,
    onBackupNow: () -> Unit,
    onRestoreBackup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current

    // Fee waiver state
    var hsbcDateText    by remember(config.hsbcAnniversary)   { mutableStateOf(formatDateInput(config.hsbcAnniversary)) }
    var hsbcOffsetText  by remember(config.hsbcYearOffset)    { mutableStateOf(if (config.hsbcYearOffset > 0) config.hsbcYearOffset.toLong().toString() else "") }
    var airtelDateText  by remember(config.airtelAnniversary) { mutableStateOf(formatDateInput(config.airtelAnniversary)) }
    var airtelOffsetText by remember(config.airtelYearOffset){ mutableStateOf(if (config.airtelYearOffset > 0) config.airtelYearOffset.toLong().toString() else "") }

    // Salary & due dates state
    var salaryDayText  by remember(config.salaryDay) { mutableStateOf(config.salaryDay.toString()) }
    var hsbcDueText    by remember(config.cardDueDays) { mutableStateOf(config.cardDueDays[CardId.HSBC.name]?.toString() ?: "") }
    var airtelDueText  by remember(config.cardDueDays) { mutableStateOf(config.cardDueDays[CardId.AIRTEL.name]?.toString() ?: "") }
    var superDueText   by remember(config.cardDueDays) { mutableStateOf(config.cardDueDays[CardId.SUPER.name]?.toString() ?: "") }
    var emailUrl by remember(config.emailSyncUrl) { mutableStateOf(config.emailSyncUrl) }
    var editingEmailSync by remember(config.emailSyncUrl) { mutableStateOf(config.emailSyncUrl.isBlank()) }
    var backupPassword by remember { mutableStateOf("") }
    var confirmRestore by remember { mutableStateOf(false) }

    // Add custom card form state
    var newName     by remember { mutableStateOf("") }
    var newLast4    by remember { mutableStateOf("") }
    var newStmtDay  by remember { mutableStateOf("15") }
    var newRatePct  by remember { mutableStateOf("1.0") }
    var newCap      by remember { mutableStateOf("") }
    var newPerTxCap by remember { mutableStateOf("") }
    var newIsDebit  by remember { mutableStateOf(false) }
    var newDueDay   by remember { mutableStateOf("") }
    var newWaiver   by remember { mutableStateOf("") }
    var newAnniv    by remember { mutableStateOf("") }
    var editingCard by remember { mutableStateOf<CustomCardDef?>(null) }
    var showAxisPrivilegeDialog by rememberSaveable { mutableStateOf(false) }
    var axisPrivilegeLast4 by rememberSaveable { mutableStateOf("") }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // ── 0. Salary & Bill Due Dates ────────────────────────────────────────
        CollapsibleSettingsSection("Salary & bill due dates", "Salary ${config.salaryDay} · Card due-day overrides", NeonAmber) {
            Text(
                "Bill amounts come from SMS. Custom card cycle, due date, and waiver settings are under Tracked cards → Edit.",
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = salaryDayText,
                    onValueChange = { salaryDayText = it.filter(Char::isDigit).take(2) },
                    label = { Text("Salary day") },
                    placeholder = { Text("5") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = hsbcDueText,
                    onValueChange = { hsbcDueText = it.filter(Char::isDigit).take(2) },
                    label = { Text("HSBC due (opt)") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = airtelDueText,
                    onValueChange = { airtelDueText = it.filter(Char::isDigit).take(2) },
                    label = { Text("Airtel due (opt)") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = superDueText,
                    onValueChange = { superDueText = it.filter(Char::isDigit).take(2) },
                    label = { Text("Super due (opt)") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
            }
            Button(
                onClick = {
                    val sDay = (salaryDayText.toIntOrNull() ?: 5).coerceIn(1, 28)
                    val map = buildMap<String, Int> {
                        putAll(config.cardDueDays.filterKeys { it !in setOf(CardId.HSBC.name, CardId.AIRTEL.name, CardId.SUPER.name) })
                        hsbcDueText.toIntOrNull()?.takeIf { it in 1..28 }?.let { put(CardId.HSBC.name, it) }
                        airtelDueText.toIntOrNull()?.takeIf { it in 1..28 }?.let { put(CardId.AIRTEL.name, it) }
                        superDueText.toIntOrNull()?.takeIf { it in 1..28 }?.let { put(CardId.SUPER.name, it) }
                    }
                    onUpdateConfig { it.copy(salaryDay = sDay, cardDueDays = map) }
                    Toast.makeText(ctx, "Salary & due dates saved ✓", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.Check, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Save salary settings")
            }
        }

        CollapsibleSettingsSection("Google account", signedInEmail, NeonSky) {
            Text(signedInEmail, style = MaterialTheme.typography.bodyMedium, color = TextMuted)
            OutlinedButton(onClick = onSignOut, modifier = Modifier.fillMaxWidth()) { Text("Sign out") }
        }

        val backupSummary = when {
            driveBackupStatus.busy -> driveBackupStatus.message
            driveBackupStatus.message.contains("failed", ignoreCase = true) -> "Error · ${driveBackupStatus.message.removePrefix("Backup failed: ")}"
            driveBackupStatus.lastBackupAt > 0L -> "Daily · Last backup " + Instant.ofEpochMilli(driveBackupStatus.lastBackupAt).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM, h:mm a"))
            driveBackupStatus.enabled -> "Daily · No successful backup yet"
            else -> "Not connected"
        }
        CollapsibleSettingsSection("Google Drive backup", backupSummary, NeonMint) {
            Text(
                "A daily encrypted backup of transactions, card settings, bills, and category corrections. It is saved in a visible Smart Expenses Backups folder in Drive.",
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
            )
            OutlinedTextField(
                value = backupPassword,
                onValueChange = { backupPassword = it },
                label = { Text(if (driveBackupStatus.passwordSet) "Change / enter backup password" else "Create backup password") },
                supportingText = { Text("At least 10 characters. Keep it safe: you will need it to restore on another phone.") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(
                onClick = {
                    val result = onSaveBackupPassword(backupPassword)
                    result.onSuccess {
                        backupPassword = ""
                        Toast.makeText(ctx, "Backup password saved securely on this phone", Toast.LENGTH_LONG).show()
                    }.onFailure {
                        Toast.makeText(ctx, it.message ?: "Could not save backup password", Toast.LENGTH_LONG).show()
                    }
                },
                enabled = backupPassword.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Save encryption password") }

            if (driveBackupStatus.enabled) {
                FactRow("Schedule", "Daily")
                if (driveBackupStatus.lastBackupAt > 0L) {
                    val last = Instant.ofEpochMilli(driveBackupStatus.lastBackupAt).atZone(ZoneId.systemDefault())
                        .format(DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a"))
                    FactRow("Last successful backup", last)
                } else FactRow("Last successful backup", "Not yet created")
                OutlinedButton(onClick = onPauseDriveBackup, modifier = Modifier.fillMaxWidth()) { Text("Pause daily backup") }
            } else {
                Button(
                    onClick = onAuthorizeDrive,
                    enabled = driveBackupStatus.passwordSet,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Connect Drive and enable daily backup") }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onBackupNow,
                    enabled = driveBackupStatus.passwordSet && !driveBackupStatus.busy,
                    modifier = Modifier.weight(1f),
                ) { Text("Back up now") }
                OutlinedButton(
                    onClick = { confirmRestore = true },
                    enabled = driveBackupStatus.passwordSet && !driveBackupStatus.busy,
                    modifier = Modifier.weight(1f),
                ) { Text("Restore latest") }
            }
            if (driveBackupStatus.busy) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = NeonMint)
                    Text(driveBackupStatus.message, style = MaterialTheme.typography.bodySmall, color = NeonMint)
                }
            } else if (driveBackupStatus.message.isNotBlank()) {
                Text(driveBackupStatus.message, style = MaterialTheme.typography.bodySmall, color = if (driveBackupStatus.message.contains("failed", true)) NeonRed else NeonMint)
            }
        }

        CollapsibleSettingsSection("Gmail alert sync", if (config.emailSyncUrl.isBlank()) "Not configured" else "Last sync: ${emailSyncStatus.lastSuccessAt.takeIf { it > 0 }?.let { java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("d MMM, h:mm a")) } ?: "Never"}", NeonSky) {
            val syncIsStale = config.emailSyncUrl.isNotBlank() && (emailSyncStatus.lastSuccessAt == 0L ||
                System.currentTimeMillis() - emailSyncStatus.lastSuccessAt > 24L * 60L * 60L * 1000L)
            val statusColors = expenseColors
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.foundation.Canvas(Modifier.size(10.dp)) { drawCircle(if (syncIsStale) statusColors.warn else statusColors.good) }
                Text(when {
                    emailSyncStatus.running -> "Sync running"
                    syncIsStale -> "Needs attention · no success in 24 hours"
                    emailSyncStatus.lastSuccessAt > 0 -> "Healthy · last sync ${java.time.Instant.ofEpochMilli(emailSyncStatus.lastSuccessAt).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("d MMM, h:mm a"))}"
                    else -> "Waiting for first successful sync"
                }, style = MaterialTheme.typography.bodyMedium, color = if (syncIsStale) expenseColors.warn else expenseColors.text)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SyncCountTile("${emailSyncStatus.added}", "added", Modifier.weight(1f))
                SyncCountTile("${emailSyncStatus.skipped}", "duplicates", Modifier.weight(1f))
                SyncCountTile("${emailSyncStatus.held}", "held", Modifier.weight(1f))
            }
            Text(
                if (editingEmailSync) "Enter the HTTPS Apps Script web app URL. Access is authenticated with your Google account."
                else "Google ID tokens are never stored. Background sync uses an encrypted device session; Android may defer its six-hour schedule for battery conditions.",
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
            )
            if (emailSyncStatus.lastSuccessAt > 0L) {
                Text("Last result: ${emailSyncStatus.added} added · ${emailSyncStatus.skipped} duplicate merges/skips · ${emailSyncStatus.held} held for review",
                    style = MaterialTheme.typography.bodySmall, color = TextMuted)
            }
            if (syncIsStale) Callout("No successful Gmail sync in the last 24 hours.", warnBg())
            if (emailSyncStatus.running) Text("Gmail sync is running…", style = MaterialTheme.typography.bodySmall, color = NeonSky)
            if (emailSyncStatus.lastError.isNotBlank()) Text("Last sync error: ${emailSyncStatus.lastError}", style = MaterialTheme.typography.bodySmall, color = NeonRed)
            Text(
                "Gmail sync imports configured add-on cards and Kotak 811 primary-card transactions. Matching SMS and email alerts are combined.",
                style = MaterialTheme.typography.bodySmall,
                color = expenseColors.text,
            )
            if (editingEmailSync) {
                OutlinedTextField(
                    value = emailUrl,
                    onValueChange = { emailUrl = it.trim() },
                    label = { Text("Apps Script web app URL") },
                    placeholder = { Text("https://script.google.com/macros/s/…/exec") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            HorizontalDivider(color = expenseColors.border)
            Text("WHERE SPENDS COME FROM", style = MaterialTheme.typography.labelMedium, color = TextMuted, fontWeight = FontWeight.Bold)
            FactRow("SMS inbox", "On")
            FactRow("Gmail card alerts", if (config.emailSyncUrl.isBlank()) "Not configured" else "On · Apps Script")
            FactRow("Web app URL", if (config.emailSyncUrl.isBlank()) "Set up" else "Saved · hidden")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (editingEmailSync) {
                    Button(
                        onClick = {
                            if (!emailUrl.startsWith("https://")) {
                                Toast.makeText(ctx, "Enter the HTTPS Apps Script URL", Toast.LENGTH_SHORT).show()
                            } else {
                                onSaveEmailSync(emailUrl, false)
                                editingEmailSync = false
                                Toast.makeText(ctx, "Apps Script URL saved", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Save URL") }
                } else {
                    OutlinedButton(
                        onClick = { emailUrl = ""; editingEmailSync = true },
                        modifier = Modifier.weight(1f),
                    ) { Text("Replace URL") }
                }
                OutlinedButton(
                    onClick = {
                        if (editingEmailSync && !emailUrl.startsWith("https://")) {
                            Toast.makeText(ctx, "Enter the HTTPS Apps Script URL", Toast.LENGTH_SHORT).show()
                        } else {
                            val url = if (editingEmailSync) emailUrl else config.emailSyncUrl
                            onSaveEmailSync(url, true)
                            if (editingEmailSync) editingEmailSync = false
                            Toast.makeText(ctx, "Starting Gmail sync", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Sync now") }
            }
        }

        CollapsibleSettingsSection("Card numbers", "${4 + config.customCards.sumOf { 1 + it.addonLast4s.size }} mapped · ${unassignedAlerts.size} unknown", NeonCyan) {
            CardNumberLine("6291", "HSBC Live+", "Primary")
            CardNumberLine("7369", "HSBC Live+", "Add-on · shared limit")
            CardNumberLine("9072", "HSBC Live+", "Add-on · shared limit")
            CardNumberLine("1738", "Airtel Axis", "Primary")
            CardNumberLine("9180", "Axis Supermoney", "Primary")
            config.customCards.forEach { card ->
                CardNumberLine(card.last4, card.name, "Primary")
                card.addonLast4s.forEach { digits -> CardNumberLine(digits, card.name, "Add-on") }
            }
            config.cardNumberAssignments.forEach { (digits, target) ->
                if (listOf("6291", "7369", "9072", "1738", "9180").none { it == digits } && config.customCards.none { it.last4 == digits || digits in it.addonLast4s }) {
                    CardNumberLine(digits, cardDisplayName(target, config), "Assigned")
                }
            }
            if (unassignedAlerts.isNotEmpty()) HorizontalDivider(color = expenseColors.border)
            unassignedAlerts.forEach { alert ->
                UnknownCardAssignment(alert, config, onAssignUnassigned)
            }
        }

        // ── 1. Fee Waiver Tracking ────────────────────────────────────────────
        CollapsibleSettingsSection("Yearly fee waiver tracking", "Card anniversaries and waiver progress", NeonMint) {
            Text(
                "Track annual fee waivers by card anniversary. Configure HDFC, SBI, and other custom cards from Tracked cards → Edit.",
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
            )

            Text("HSBC Live+ (₹999 fee · ₹2L waiver)", style = MaterialTheme.typography.labelMedium, color = NeonSky)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = hsbcDateText,
                    onValueChange = { hsbcDateText = it },
                    label = { Text("Anniversary (MM/YY)") },
                    placeholder = { Text("03/28") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1.2f),
                )
                OutlinedTextField(
                    value = hsbcOffsetText,
                    onValueChange = { hsbcOffsetText = it },
                    label = { Text("Prior spend ₹") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
            }

            Text("Airtel Axis (₹500 fee · ₹2L waiver)", style = MaterialTheme.typography.labelMedium, color = NeonPink)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = airtelDateText,
                    onValueChange = { airtelDateText = it },
                    label = { Text("Anniversary (MM/YY)") },
                    placeholder = { Text("08/29") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1.2f),
                )
                OutlinedTextField(
                    value = airtelOffsetText,
                    onValueChange = { airtelOffsetText = it },
                    label = { Text("Prior spend ₹") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
            }

            Button(
                onClick = {
                    val hDate = parseMonthYearFlexible(hsbcDateText)
                    val aDate = parseMonthYearFlexible(airtelDateText)
                    if (hsbcDateText.isNotBlank() && hDate == null) {
                        Toast.makeText(ctx, "Invalid HSBC expiry. Use MM/YY (e.g. 03/28)", Toast.LENGTH_SHORT).show()
                        return@Button
                    }
                    if (airtelDateText.isNotBlank() && aDate == null) {
                        Toast.makeText(ctx, "Invalid Airtel expiry. Use MM/YY (e.g. 08/29)", Toast.LENGTH_SHORT).show()
                        return@Button
                    }
                    onUpdateConfig { cfg ->
                        cfg.copy(
                            hsbcAnniversary   = hDate,
                            hsbcYearOffset    = hsbcOffsetText.toDoubleOrNull() ?: 0.0,
                            airtelAnniversary = aDate,
                            airtelYearOffset  = airtelOffsetText.toDoubleOrNull() ?: 0.0,
                        )
                    }
                    Toast.makeText(ctx, "Fee waiver settings saved ✓", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.Check, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Save fee waiver settings")
            }
        }

        // ── Your Cards & Add Other Cards ──────────────────────────────────────
        CollapsibleSettingsSection("Tracked cards", "${3 + config.customCards.size} cards · Tap to manage", NeonCyan) {
            FactRow("HSBC Live+", "xx6291 · Statement closes ${ordinalDay(cardById(CardId.HSBC).stmtDay)} · Due ${config.cardDueDays[CardId.HSBC.name]?.let(::ordinalDay) ?: "from bill SMS"}")
            FactRow("Airtel Axis", "xx1738 · Statement closes ${ordinalDay(cardById(CardId.AIRTEL).stmtDay)} · Due ${config.cardDueDays[CardId.AIRTEL.name]?.let(::ordinalDay) ?: "from bill SMS"}")
            FactRow("Axis Supermoney", "xx9180 · Calendar month · Debit")

            if (config.customCards.isNotEmpty()) {
                HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                config.customCards.forEach { card ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${card.name} · xx${card.last4}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            val capNote = card.monthlyCap?.let { " · Cap ${inr0(it)}" } ?: ""
                            val rateLabel = (when {
                                card.fuelRewardPointsPer100 > 0.0 ->
                                    "${card.fuelRewardPointsPer100} ${card.rewardPointsLabel}/₹100 fuel"
                                card.fuelRatePct > 0.0 -> "${card.fuelRatePct}% fuel rewards after surcharge waiver"
                                card.fuelSurchargeRatePct > 0.0 -> "Fuel surcharge waiver configured"
                                card.rewardsArePoints -> "${card.baseRatePct} ${card.rewardPointsLabel} per ₹100"
                                card.baseRatePct <= 0.0 -> "Fee-waiver only"
                                else -> "${card.baseRatePct}% cashback"
                            }) + (if (card.tanishqRatePct > 0.0) " · Tanishq ${card.tanishqRatePct}%" else "")
                            val cycleLabel = if (card.isDebit) "Calendar month" else "Statement closes ${ordinalDay(card.stmtDay)}"
                            Text(
                                "$rateLabel · $cycleLabel · Due ${card.dueDay?.let(::ordinalDay) ?: "from bill SMS"}$capNote",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextMuted,
                            )
                        }
                        TextButton(onClick = { editingCard = card }) { Text("Edit") }
                        IconButton(onClick = { onRemoveCustomCard(card.id) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Remove card", tint = NeonRed)
                        }
                    }
                }
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
            Text("Quick add your cards", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = NeonMint)
            Text("Card cycle, due day, annual fee, and waiver spend can be edited after adding.", style = MaterialTheme.typography.bodySmall, color = TextMuted)
            val presets = listOf(
                CustomCardDef(
                    id = "CUSTOM_4250", name = "HDFC Tata Neu Plus", last4 = "4250",
                    stmtDay = 15, baseRatePct = 1.0, dueDay = 4,
                    feeWaiverSpend = 100000, annualFee = 589,
                    isRuPay = true, tanishqRatePct = 2.0, rewardsArePoints = true, rewardPointsLabel = "NeuCoins",
                ),
                CustomCardDef(
                    id = "CUSTOM_6592", name = "SBI BPCL Octane", last4 = "6592",
                    stmtDay = 20, baseRatePct = 1.0, fuelRatePct = 6.25, fuelMonthlyCap = 625.0, dueDay = 10,
                    feeWaiverSpend = 200000, annualFee = 1768,
                    isRuPay = true, addonLast4s = listOf("1732"),
                    rewardsArePoints = true, rewardPointsLabel = "SBI Reward Points",
                    fuelRewardPointsPer100 = 25.0, fuelRewardPointValueInr = 0.25,
                    fuelSurchargeRatePct = 1.0, fuelSurchargeWaiverPct = 100.0,
                    fuelSurchargeWaiverCap = 100.0, fuelSurchargeWaiverMaxTransaction = 4000.0,
                    fuelSurchargeGstPct = 18.0,
                ),
                CustomCardDef(
                    id = "CUSTOM_6845", name = "Kotak 811 Super Debit", last4 = "6845",
                    stmtDay = 0, baseRatePct = 5.0, monthlyCap = 500.0, perTxCap = 100.0, isDebit = true,
                    emailSyncPrimary = true,
                ),
            )
            presets.forEach { preset ->
                val alreadyAdded = config.customCards.any { it.last4 == preset.last4 }
                OutlinedButton(
                    onClick = {
                        onAddCustomCard(preset)
                        InboxBackfillWorker.enqueue(ctx)
                        Toast.makeText(ctx, "Added ${preset.name} & scanning SMS…", Toast.LENGTH_SHORT).show()
                    },
                    enabled = !alreadyAdded,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        if (alreadyAdded) "${preset.name} (${preset.last4}) ✓ Added"
                        else "+ ${preset.name} (${preset.last4})"
                    )
                }
            }

            OutlinedButton(
                onClick = { axisPrivilegeLast4 = ""; showAxisPrivilegeDialog = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("+ Axis Privilege Amex · lifetime free")
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
            Text("Add another card manually", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = NeonCyan)
            Text(
                "Reads spend SMS mentioning the card's last 4 digits (HDFC, SBI, ICICI, Kotak, Axis, etc.).",
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("Card name") },
                    placeholder = { Text("HDFC Tata Neu") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1.4f),
                )
                OutlinedTextField(
                    value = newLast4,
                    onValueChange = { if (it.length <= 4) newLast4 = it.filter(Char::isDigit) },
                    label = { Text("Last 4") },
                    placeholder = { Text("4250") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(0.8f),
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = newStmtDay,
                    onValueChange = { newStmtDay = it.filter(Char::isDigit).take(2) },
                    label = { Text("Statement close day") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = newRatePct,
                    onValueChange = { newRatePct = it },
                    label = { Text("Rate %") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = newCap,
                    onValueChange = { newCap = it },
                    label = { Text("Mo cap ₹") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1.1f),
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = newPerTxCap,
                    onValueChange = { newPerTxCap = it },
                    label = { Text("Tx cap ₹") },
                    placeholder = { Text("100") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = newDueDay,
                    onValueChange = { newDueDay = it.filter(Char::isDigit).take(2) },
                    label = { Text("Due day") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1.1f),
                ) {
                    Checkbox(checked = newIsDebit, onCheckedChange = { newIsDebit = it })
                    Text("Debit", style = MaterialTheme.typography.bodySmall)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = newWaiver,
                    onValueChange = { newWaiver = it.filter(Char::isDigit) },
                    label = { Text("Waiver ₹ (opt)") },
                    placeholder = { Text("100000") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = newAnniv,
                    onValueChange = { newAnniv = it },
                    label = { Text("Anniversary (MM/YY)") },
                    placeholder = { Text("05/28") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1.2f),
                )
            }

            Button(
                onClick = {
                    val cleanName = newName.trim()
                    if (cleanName.isEmpty() || newLast4.length != 4) {
                        Toast.makeText(ctx, "Enter card name and 4-digit card number", Toast.LENGTH_SHORT).show()
                        return@Button
                    }
                    if (cardByLast4(newLast4) != null) {
                        Toast.makeText(ctx, "Card $newLast4 is already a built-in card", Toast.LENGTH_SHORT).show()
                        return@Button
                    }
                    val stmtDay = if (newIsDebit) 0 else (newStmtDay.toIntOrNull() ?: 15).coerceIn(1, 28)
                    val rate = newRatePct.toDoubleOrNull() ?: 1.0
                    val cap = newCap.toDoubleOrNull()?.takeIf { it > 0 }
                    val txCap = newPerTxCap.toDoubleOrNull()?.takeIf { it > 0 }
                    val dueDay = newDueDay.toIntOrNull()?.takeIf { it in 1..28 }
                    val waiver = newWaiver.toIntOrNull()?.takeIf { it > 0 }
                    val anniv = parseMonthYearFlexible(newAnniv)

                    onAddCustomCard(
                        CustomCardDef(
                            id             = "CUSTOM_$newLast4",
                            name           = cleanName,
                            last4          = newLast4,
                            stmtDay        = stmtDay,
                            baseRatePct    = rate,
                            monthlyCap     = cap,
                            perTxCap       = txCap,
                            isDebit        = newIsDebit,
                            dueDay         = dueDay,
                            feeWaiverSpend = waiver,
                            anniversary    = anniv,
                        )
                    )
                    InboxBackfillWorker.enqueue(ctx)
                    newName = ""; newLast4 = ""; newCap = ""; newPerTxCap = ""; newDueDay = ""; newWaiver = ""; newAnniv = ""; newIsDebit = false
                    Toast.makeText(ctx, "Added $cleanName & scanning SMS…", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.Add, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Add card & scan SMS")
            }
        }

        Spacer(Modifier.height(12.dp))
    }

    editingCard?.let { card ->
        EditCustomCardDialog(
            card = card,
            onDismiss = { editingCard = null },
            onSave = { updated -> onUpdateCustomCard(updated); editingCard = null },
        )
    }

    if (showAxisPrivilegeDialog) {
        val duplicateLast4 = axisPrivilegeLast4.length == 4 &&
            (cardByLast4(axisPrivilegeLast4) != null || config.customCards.any { it.last4 == axisPrivilegeLast4 })
        AlertDialog(
            onDismissRequest = { showAxisPrivilegeDialog = false },
            title = { Text("Add Axis Privilege Amex") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Lifetime-free · 10 EDGE Reward points per ₹200 eligible spend. Enter the card’s last four digits so SMS transactions can be matched.", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                    OutlinedTextField(
                        value = axisPrivilegeLast4,
                        onValueChange = { axisPrivilegeLast4 = it.filter(Char::isDigit).take(4) },
                        label = { Text("Card last 4 digits") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (duplicateLast4) Text("This last four is already assigned to a tracked card.", color = NeonRed, style = MaterialTheme.typography.bodySmall)
                    Text("After adding, use Edit to set your statement close day and bill due day.", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                }
            },
            confirmButton = {
                TextButton(
                    enabled = axisPrivilegeLast4.length == 4 && !duplicateLast4,
                    onClick = {
                        val last4 = axisPrivilegeLast4
                        onAddCustomCard(
                            CustomCardDef(
                                id = "CUSTOM_$last4",
                                name = "Axis Privilege Amex",
                                last4 = last4,
                                stmtDay = 15,
                                baseRatePct = 5.0,
                                annualFee = 0,
                                rewardsArePoints = true,
                                rewardPointsLabel = "EDGE Reward points",
                            )
                        )
                        InboxBackfillWorker.enqueue(ctx)
                        showAxisPrivilegeDialog = false
                        Toast.makeText(ctx, "Axis Privilege Amex added & scanning SMS…", Toast.LENGTH_SHORT).show()
                    },
                ) { Text("Add card") }
            },
            dismissButton = { TextButton(onClick = { showAxisPrivilegeDialog = false }) { Text("Cancel") } },
        )
    }

    if (confirmRestore) {
        AlertDialog(
            onDismissRequest = { confirmRestore = false },
            title = { Text("Restore Drive backup?") },
            text = { Text("This replaces the transactions, bills, card settings, and category corrections currently on this phone with the latest Drive backup. Make a backup of the current phone first if you may need its data.") },
            confirmButton = {
                TextButton(onClick = { confirmRestore = false; onRestoreBackup() }) { Text("Restore", color = NeonAmber) }
            },
            dismissButton = { TextButton(onClick = { confirmRestore = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun EditCustomCardDialog(
    card: CustomCardDef,
    onDismiss: () -> Unit,
    onSave: (CustomCardDef) -> Unit,
) {
    var closeDay by remember(card.id) { mutableStateOf(if (card.isDebit) "0" else card.stmtDay.toString()) }
    var dueDay by remember(card.id) { mutableStateOf(card.dueDay?.toString().orEmpty()) }
    var annualFee by remember(card.id) { mutableStateOf(card.annualFee.toString()) }
    var waiver by remember(card.id) { mutableStateOf(card.feeWaiverSpend?.toString().orEmpty()) }
    var anniversary by remember(card.id) { mutableStateOf(formatDateInput(card.anniversary)) }
    var yearOffset by remember(card.id) { mutableStateOf(if (card.yearOffset > 0) card.yearOffset.toLong().toString() else "") }
    var rateVerified by remember(card.id) { mutableStateOf(card.rateVerified) }
    var fuelPointsPer100 by remember(card.id) { mutableStateOf(card.fuelRewardPointsPer100.takeIf { it > 0.0 }?.toString().orEmpty()) }
    var fuelPointValue by remember(card.id) { mutableStateOf(card.fuelRewardPointValueInr.toString()) }
    var fuelRewardCap by remember(card.id) { mutableStateOf(card.fuelMonthlyCap?.toString().orEmpty()) }
    var fuelSurchargeRate by remember(card.id) { mutableStateOf(card.fuelSurchargeRatePct.toString()) }
    var fuelWaiverRate by remember(card.id) { mutableStateOf(card.fuelSurchargeWaiverPct.toString()) }
    var fuelWaiverCap by remember(card.id) { mutableStateOf(card.fuelSurchargeWaiverCap?.toString().orEmpty()) }
    var fuelWaiverMaxTransaction by remember(card.id) { mutableStateOf(card.fuelSurchargeWaiverMaxTransaction?.toString().orEmpty()) }
    var fuelSurchargeGst by remember(card.id) { mutableStateOf(card.fuelSurchargeGstPct.toString()) }
    val hasFuelConfiguration = card.fuelRatePct > 0.0 ||
        card.fuelRewardPointsPer100 > 0.0 || card.fuelSurchargeRatePct > 0.0

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${card.name} settings") },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Statement and bill timing", style = MaterialTheme.typography.labelLarge, color = NeonCyan)
                OutlinedTextField(
                    value = closeDay,
                    onValueChange = { closeDay = it.filter(Char::isDigit).take(2) },
                    label = { Text(if (card.isDebit) "Cycle day (0 = calendar month)" else "Statement close day (1–28)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = dueDay,
                    onValueChange = { dueDay = it.filter(Char::isDigit).take(2) },
                    label = { Text("Bill due day (1–28)") },
                    placeholder = { Text("Leave blank to use bill SMS") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                HorizontalDivider()
                Text("Annual fee waiver", style = MaterialTheme.typography.labelLarge, color = NeonMint)
                OutlinedTextField(
                    value = annualFee,
                    onValueChange = { annualFee = it.filter(Char::isDigit) },
                    label = { Text("Annual fee ₹") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = waiver,
                    onValueChange = { waiver = it.filter(Char::isDigit) },
                    label = { Text("Spend for fee waiver ₹") },
                    placeholder = { Text("Blank if card has no waiver") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = anniversary,
                    onValueChange = { anniversary = it },
                    label = { Text("Card anniversary (MM/YY)") },
                    placeholder = { Text("05/28") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = yearOffset,
                    onValueChange = { yearOffset = it.filter(Char::isDigit) },
                    label = { Text("Spend before tracking started ₹") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (hasFuelConfiguration) {
                    HorizontalDivider()
                    Text("BPCL fuel rewards", style = MaterialTheme.typography.labelLarge, color = NeonSky)
                    Text(
                        "Reward points and surcharge-waiver eligibility are configured independently.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMuted,
                    )
                    OutlinedTextField(
                        value = fuelPointsPer100,
                        onValueChange = { if (it.matches(Regex("""^\d*\.?\d{0,2}$"""))) fuelPointsPer100 = it },
                        label = { Text("Reward points per ₹100") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = fuelPointValue,
                        onValueChange = { if (it.matches(Regex("""^\d*\.?\d{0,2}$"""))) fuelPointValue = it },
                        label = { Text("Value per reward point ₹") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = fuelRewardCap,
                        onValueChange = { if (it.matches(Regex("""^\d*\.?\d{0,2}$"""))) fuelRewardCap = it },
                        label = { Text("Fuel reward value cap / statement cycle ₹") },
                        placeholder = { Text("Blank for no cap") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("Fuel surcharge waiver", style = MaterialTheme.typography.labelLarge, color = NeonMint)
                    OutlinedTextField(
                        value = fuelSurchargeRate,
                        onValueChange = { if (it.matches(Regex("""^\d*\.?\d{0,2}$"""))) fuelSurchargeRate = it },
                        label = { Text("Fuel surcharge rate %") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = fuelWaiverRate,
                        onValueChange = { if (it.matches(Regex("""^\d*\.?\d{0,2}$"""))) fuelWaiverRate = it },
                        label = { Text("Surcharge amount waived %") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = fuelWaiverCap,
                        onValueChange = { if (it.matches(Regex("""^\d*\.?\d{0,2}$"""))) fuelWaiverCap = it },
                        label = { Text("Waiver cap / statement cycle ₹") },
                        placeholder = { Text("Blank for no cap") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = fuelWaiverMaxTransaction,
                        onValueChange = { if (it.matches(Regex("""^\d*\.?\d{0,2}$"""))) fuelWaiverMaxTransaction = it },
                        label = { Text("Maximum eligible POS transaction ₹") },
                        placeholder = { Text("Blank for no limit") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = fuelSurchargeGst,
                        onValueChange = { if (it.matches(Regex("""^\d*\.?\d{0,2}$"""))) fuelSurchargeGst = it },
                        label = { Text("GST on surcharge %") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = rateVerified, onCheckedChange = { rateVerified = it })
                    Text("I verified this card's cashback rate")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val close = closeDay.toIntOrNull() ?: if (card.isDebit) 0 else card.stmtDay
                val due = dueDay.toIntOrNull()?.takeIf { it in 1..28 }
                val parsedAnniversary = parseMonthYearFlexible(anniversary)
                if ((!card.isDebit && close !in 1..28) || (card.isDebit && close != 0) || (anniversary.isNotBlank() && parsedAnniversary == null)) return@TextButton
                onSave(
                    card.copy(
                        stmtDay = close,
                        dueDay = due,
                        annualFee = annualFee.toIntOrNull() ?: 0,
                        feeWaiverSpend = waiver.toIntOrNull()?.takeIf { it > 0 },
                        anniversary = parsedAnniversary,
                        yearOffset = yearOffset.toDoubleOrNull() ?: 0.0,
                        rateVerified = rateVerified,
                        fuelRatePct = if (hasFuelConfiguration) {
                            (fuelPointsPer100.toDoubleOrNull() ?: 0.0) * (fuelPointValue.toDoubleOrNull() ?: 0.0)
                        } else card.fuelRatePct,
                        fuelMonthlyCap = if (hasFuelConfiguration) fuelRewardCap.toDoubleOrNull() else card.fuelMonthlyCap,
                        fuelRewardPointsPer100 = if (hasFuelConfiguration) fuelPointsPer100.toDoubleOrNull() ?: 0.0 else card.fuelRewardPointsPer100,
                        fuelRewardPointValueInr = if (hasFuelConfiguration) fuelPointValue.toDoubleOrNull() ?: 0.0 else card.fuelRewardPointValueInr,
                        fuelSurchargeRatePct = if (hasFuelConfiguration) fuelSurchargeRate.toDoubleOrNull() ?: 0.0 else card.fuelSurchargeRatePct,
                        fuelSurchargeWaiverPct = if (hasFuelConfiguration) fuelWaiverRate.toDoubleOrNull() ?: 0.0 else card.fuelSurchargeWaiverPct,
                        fuelSurchargeWaiverCap = if (hasFuelConfiguration) fuelWaiverCap.toDoubleOrNull() else card.fuelSurchargeWaiverCap,
                        fuelSurchargeWaiverMaxTransaction = if (hasFuelConfiguration) fuelWaiverMaxTransaction.toDoubleOrNull() else card.fuelSurchargeWaiverMaxTransaction,
                        fuelSurchargeGstPct = if (hasFuelConfiguration) fuelSurchargeGst.toDoubleOrNull() ?: 0.0 else card.fuelSurchargeGstPct,
                    )
                )
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
