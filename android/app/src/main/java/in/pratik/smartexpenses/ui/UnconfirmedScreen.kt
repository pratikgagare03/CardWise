package `in`.pratik.smartexpenses.ui

// ─────────────────────────────────────────────────────────────────────────────
// UnconfirmedScreen.kt
//
// Shows:
//   1. Refund / reversal / decline alerts asking whether original charge succeeded
//   2. Current-cycle spends needing category check OR duplicate confirmation
//   3. Collapsible list of all current-cycle transactions so auto-categorized items
//      can still be adjusted anytime.
// ─────────────────────────────────────────────────────────────────────────────

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import `in`.pratik.smartexpenses.engine.*
import `in`.pratik.smartexpenses.data.UnassignedAlertEntity
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

private val SHORT_DATE = DateTimeFormatter.ofPattern("d MMM")
private fun categoryChipLabel(category: Category): String = when (category) {
    Category.FOOD -> "Food"
    Category.SHOPPING_ONLINE -> "Online"
    Category.INSURANCE_EDU -> "Insurance"
    Category.NOREWARD -> "Excluded"
    Category.UNSORTED -> "Unsorted"
    else -> category.label
}

@Composable
private fun ReviewSectionTitle(
    text: String,
    accent: Color = expenseColors.accent,
    expanded: Boolean? = null,
    onToggle: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .background(expenseColors.inset, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .let { rowModifier ->
                if (onToggle == null) rowModifier else rowModifier.clickable(onClick = onToggle)
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.width(3.dp).height(18.dp).background(accent, RoundedCornerShape(2.dp)))
        Text(text, modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = expenseColors.text, fontWeight = FontWeight.Bold)
        if (onToggle != null) {
            Text(
                if (expanded == true) "Hide" else "Show",
                style = MaterialTheme.typography.labelSmall,
                color = expenseColors.accent,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun SpendListDialog(
    transactions: List<Transaction>, config: AppConfig, snackbar: SnackbarHostState,
    onConfirm: (Transaction, Category, Channel) -> Unit,
    onDelete: (Transaction) -> Unit, onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var selectedCard by remember { mutableStateOf("All cards") }
    var cardMenu by remember { mutableStateOf(false) }
    val cards = listOf("All cards") + transactions.map { cardDisplayName(it.cardKey, config) }.distinct()
    val filtered = transactions.filter { tx ->
        (selectedCard == "All cards" || cardDisplayName(tx.cardKey, config) == selectedCard) &&
            (query.isBlank() || listOf(tx.merchant, cardDisplayName(tx.cardKey, config), tx.category.label, inr(tx.amount)).any { it.contains(query, true) })
    }.sortedWith(compareByDescending<Transaction> { it.date }.thenByDescending { it.time })
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Spends this cycle") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search merchant or amount") })
                Box {
                    OutlinedButton(onClick = { cardMenu = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(selectedCard) }
                    DropdownMenu(expanded = cardMenu, onDismissRequest = { cardMenu = false }) {
                        cards.forEach { label -> DropdownMenuItem(text = { Text(label) }, onClick = { selectedCard = label; cardMenu = false }) }
                    }
                }
                Text("Swipe right to confirm · left to delete", style = MaterialTheme.typography.labelSmall, color = expenseColors.muted)
                LazyColumn(Modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    filtered.groupBy { it.date }.forEach { (date, rows) ->
                        item(key = "day_$date") { Text(date.format(SHORT_DATE), color = TextMuted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 6.dp)) }
                        items(rows, key = { "spend_${it.id}" }) { tx -> SwipeSpendRow(tx, config, snackbar, onConfirm, onDelete) }
                    }
                }
                SnackbarHost(snackbar)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("Done") } },
    )
}

@Composable
private fun SwipeSpendRow(
    tx: Transaction, config: AppConfig, snackbar: SnackbarHostState,
    onConfirm: (Transaction, Category, Channel) -> Unit, onDelete: (Transaction) -> Unit,
) {
    var horizontal by remember(tx.id) { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    SectionCard(modifier = Modifier.offset(x = horizontal.coerceIn(-48f, 48f).dp).pointerInput(tx.id, tx.category) {
        detectHorizontalDragGestures(
            onHorizontalDrag = { change, amount -> change.consume(); horizontal += amount },
            onDragEnd = {
                when {
                    horizontal < -72f -> onDelete(tx)
                    horizontal > 72f -> if (tx.category == Category.UNSORTED) {
                        scope.launch { snackbar.showSnackbar("Choose a category before confirming this spend") }
                    } else {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onConfirm(tx, tx.category, tx.channel)
                    }
                }
                horizontal = 0f
            },
        )
    }) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tx.merchant.ifBlank { "Transaction" }, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ReviewKindBadge(cardDisplayName(tx.cardKey, config), expenseColors.inset, expenseColors.text)
                    Text("${tx.category.label} · ${sourceBadge(tx)}", style = MaterialTheme.typography.labelSmall, color = expenseColors.muted, maxLines = 1)
                }
            }
            Text(inr(tx.amount), fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun UnconfirmedScreen(
    unconfirmed: List<Transaction>,
    suspectDuplicates: Map<String, SuspectDuplicate>,
    pendingAlerts: List<TransactionAlert>,
    currentCycleTxs: List<Transaction>,
    allTxs: List<Transaction>,
    gaps: List<SpendGap>,
    unassignedAlerts: List<UnassignedAlertEntity>,
    config: AppConfig,
    onConfirm: (Transaction, Category, Channel) -> Unit,
    onKeepDuplicate: (Transaction, Category, Channel) -> Unit,
    onMarkDuplicate: (String) -> Unit,
    onDeleteTx: (String) -> Unit,
    onRestoreTx: (Transaction) -> Unit,
    onSamePurchase: (String) -> Unit,
    onSeparatePurchase: (String) -> Unit,
    onDeleteMineHeld: (String) -> Unit,
    onAddGapSpend: (SpendGap) -> Unit,
    onDismissGap: (String) -> Unit,
    onAssignUnassigned: (String, String) -> Unit,
    onRemoveRefundedTx: (String, String) -> Unit,
    onDismissAlert: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showSpendList by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showPossibleGaps by remember { mutableStateOf(true) }
    var showCategoryRows by remember { mutableStateOf(true) }
    val heldRows = unconfirmed.filter { it.status == "HELD" }
    val duplicateRows = unconfirmed.filter { it.status != "HELD" && suspectDuplicates.containsKey(it.id) }
    val categoryRows = unconfirmed.filter {
        it.status != "HELD" && it.guessed && !suspectDuplicates.containsKey(it.id)
    }

    Box(modifier = modifier.fillMaxSize()) {
      LazyColumn(
        modifier            = Modifier.fillMaxSize(),
        contentPadding      = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (unconfirmed.isEmpty() && pendingAlerts.isEmpty() && gaps.isEmpty() && unassignedAlerts.isEmpty()) {
            item {
                Column(
                    modifier = Modifier.fillParentMaxHeight(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    SectionCard(accentColor = NeonMint) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Default.Check, contentDescription = null, tint = NeonMint)
                            Text(
                                "You’re all caught up",
                                style = MaterialTheme.typography.titleSmall,
                                color = goodColor(),
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "New purchases that need a category or duplicate check will appear here.",
                                style = MaterialTheme.typography.bodySmall,
                                color = expenseColors.muted,
                            )
                        }
                    }
                    if (currentCycleTxs.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = { showSpendList = true },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Text("View all ${currentCycleTxs.size} spends this cycle")
                        }
                    }
                }
            }
        } else {
            item {
                val total = unconfirmed.size + pendingAlerts.size + gaps.size + unassignedAlerts.size
                Text(
                    if (total == 0) "To review" else "$total item${if (total == 1) "" else "s"} need attention",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "Category checks, duplicate checks, card alerts and possible missed spends.",
                    style = MaterialTheme.typography.bodySmall,
                    color = expenseColors.muted,
                )
            }
        }

        if (heldRows.isNotEmpty()) item { ReviewSectionTitle("HELD DUPLICATES", expenseColors.warn) }
        items(heldRows, key = { "held_${it.id}" }) { tx ->
            val partnerId = tx.heldMatchId ?: suspectDuplicates[tx.id]?.partnerTxId
            val partner = allTxs.firstOrNull { it.id == partnerId }
            HeldDuplicateCard(tx, partner, config, onSamePurchase, onSeparatePurchase, { onDeleteMineHeld(tx.id) })
        }

        if (gaps.isNotEmpty()) {
            item {
                ReviewSectionTitle(
                    "POSSIBLE MISSED SPENDS",
                    expenseColors.warn,
                    expanded = showPossibleGaps,
                    onToggle = { showPossibleGaps = !showPossibleGaps },
                )
            }
            if (showPossibleGaps) {
                items(gaps, key = { "gap_${it.key}" }) { gap ->
                    PossibleGapCard(gap, onAdd = { onAddGapSpend(gap) }, onDismiss = { onDismissGap(gap.key) })
                }
            }
        }

        if (categoryRows.isNotEmpty()) {
            item {
                ReviewSectionTitle(
                    "CATEGORY REVIEW",
                    expanded = showCategoryRows,
                    onToggle = { showCategoryRows = !showCategoryRows },
                )
            }
            if (showCategoryRows) {
                items(categoryRows, key = { "category_${it.id}" }) { tx ->
                    TransactionReviewRow(tx, cardDisplayName(tx.cardKey, config), null, onConfirm, onKeepDuplicate, onMarkDuplicate, { onDeleteTx(tx.id) })
                }
            }
        }

        if (duplicateRows.isNotEmpty()) item { ReviewSectionTitle("DUPLICATE CHECKS", expenseColors.warn) }
        items(duplicateRows, key = { "duplicate_${it.id}" }) { tx ->
            TransactionReviewRow(tx, cardDisplayName(tx.cardKey, config), suspectDuplicates[tx.id], onConfirm, onKeepDuplicate, onMarkDuplicate, { onDeleteTx(tx.id) })
        }

        if (unassignedAlerts.isNotEmpty()) item { ReviewSectionTitle("UNASSIGNED CARDS", expenseColors.warn) }
        items(unassignedAlerts, key = { "unassigned_${it.messageId}" }) { alert ->
            val assignmentOptions = CARDS.filterNot { it.last4 == alert.last4 }.map { it.id.name to it.name } +
                config.customCards.filterNot { it.last4 == alert.last4 }.map { it.id to it.name }
            UnassignedAlertCard(alert, assignmentOptions, onAssign = { id -> onAssignUnassigned(alert.messageId, id) })
        }

        // ── Refund / Decline alerts ───────────────────────────────────────────
        items(pendingAlerts, key = { "alert_${it.id}" }) { alert ->
            val matchedTx = alert.matchedTxId?.let { id -> allTxs.find { it.id == id } }
            AlertReviewCard(
                alert              = alert,
                cardLabel          = cardDisplayName(alert.cardKey, config),
                matchedTx          = matchedTx,
                onRemoveRefundedTx = { txId -> onRemoveRefundedTx(alert.id, txId) },
                onDismiss          = { onDismissAlert(alert.id) },
            )
        }

        if (currentCycleTxs.isNotEmpty()) item {
            OutlinedButton(onClick = { showSpendList = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("View all ${currentCycleTxs.size} spends this cycle")
            }
        }
    }
      SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }

    if (showSpendList) SpendListDialog(
        currentCycleTxs, config, snackbar,
        onConfirm = onConfirm,
        onDelete = { tx -> scope.launch {
            onDeleteTx(tx.id)
            if (snackbar.showSnackbar("Spend deleted", "UNDO", withDismissAction = true) == SnackbarResult.ActionPerformed) onRestoreTx(tx)
        } },
        onDismiss = { showSpendList = false },
    )
}

@Composable
private fun HeldDuplicateCard(
    held: Transaction,
    partner: Transaction?,
    config: AppConfig,
    onSame: (String) -> Unit,
    onSeparate: (String) -> Unit,
    onDeleteMine: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    SectionCard(accentColor = NeonAmber) {
        Text("Possible duplicate · email + manual entry", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Text(
            "Both records are held out of totals until you decide whether this was one purchase or two.",
            style = MaterialTheme.typography.bodySmall,
            color = expenseColors.muted,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            listOfNotNull(partner, held).forEach { tx ->
                Column(Modifier.weight(1f)) {
                    Text(tx.merchant, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    ReviewKindBadge(cardDisplayName(tx.cardKey, config), expenseColors.inset, expenseColors.text)
                    Text("${inr(tx.amount)} · ${tx.date.format(SHORT_DATE)}", style = MaterialTheme.typography.labelSmall, color = expenseColors.muted)
                    Text(sourceBadge(tx), style = MaterialTheme.typography.labelSmall, color = expenseColors.accent)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(onClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onSame(held.id) }, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) { Text("Same\npurchase") }
            OutlinedButton(onClick = { onSeparate(held.id) }, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) { Text("Two\npurchases") }
            OutlinedButton(onClick = onDeleteMine, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) { Text("Delete\nmine", color = badColor()) }
        }
    }
}

@Composable
private fun PossibleGapCard(gap: SpendGap, onAdd: () -> Unit, onDismiss: () -> Unit) {
    SectionCard(accentColor = NeonAmber) {
        Text(if (gap.kind == "missing spend") "Possible missed spend · ${inr(gap.amount)}" else "Possible payment or refund · ${inr(gap.amount)}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Text("Available limit changed by more than the reported transaction. Between ${gap.after.date.format(SHORT_DATE)} and ${gap.before.date.format(SHORT_DATE)}.",
            style = MaterialTheme.typography.bodySmall, color = expenseColors.muted)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (gap.kind == "missing spend") Button(onClick = onAdd, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("Add it") }
            OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text(if (gap.kind == "missing spend") "It was a payment" else "Dismiss") }
        }
        if (gap.kind == "missing spend") TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Ignore") }
    }
}

@Composable
private fun UnassignedAlertCard(
    alert: UnassignedAlertEntity,
    cards: List<Pair<String, String>>,
    onAssign: (String) -> Unit,
) {
    var expanded by remember(alert.messageId) { mutableStateOf(false) }
    SectionCard(accentColor = NeonSky) {
        Text("Unassigned card · ending ${alert.last4}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Text("${alert.merchant} · ${inr(alert.amount)} · ${alert.date}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) { Text("Assign card") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            cards.forEach { (id, name) -> DropdownMenuItem(
                text = { Text("$name · add-on") },
                onClick = { expanded = false; onAssign(id) },
            ) }
        }
        if (cards.isEmpty()) Text(
            "Email alerts can only be assigned to an add-on card number, not a primary card number.",
            style = MaterialTheme.typography.bodySmall,
            color = expenseColors.muted,
        )
    }
}

private fun sourceBadge(tx: Transaction): String {
    val sources = tx.sources.split('|').filter { it.isNotBlank() }.map { it.lowercase() }.toSet()
    val labels = buildList {
        if ("sms" in sources || (sources.isEmpty() && !tx.reviewStatus.startsWith("EMAIL"))) add("SMS")
        if ("email" in sources || tx.reviewStatus.startsWith("EMAIL")) add("Mail")
        if ("manual" in sources) add("Hand")
    }
    return labels.distinct().joinToString(" · ").ifBlank { "SMS" }
}

@Composable
private fun AlertReviewCard(
    alert: TransactionAlert,
    cardLabel: String,
    matchedTx: Transaction?,
    onRemoveRefundedTx: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val title = if (alert.type == AlertType.REFUND) {
        "↩ Refund / Reversal · $cardLabel · ${inr(alert.amount)}"
    } else {
        "⚠ Failed / Declined SMS · $cardLabel · ${inr(alert.amount)}"
    }

    SectionCard(accentColor = NeonAmber) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Warning, contentDescription = null, tint = warnColor())
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        }

        if (matchedTx != null) {
            Callout(
                text = "Matches ${matchedTx.merchant} (${inr(matchedTx.amount)}) on ${matchedTx.date.format(SHORT_DATE)}. Was this transaction cancelled or refunded?",
                background = warnBg(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = { onRemoveRefundedTx(matchedTx.id) },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) {
                    Text("No, remove charge")
                }
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Yes, keep")
                }
            }
        } else {
            Callout(
                text = "${alert.details} (${alert.date.format(SHORT_DATE)}). Confirm whether this was resolved.",
                background = warnBg(),
            )
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Dismiss alert")
            }
        }
    }
}

@Composable
private fun TransactionReviewRow(
    tx: Transaction,
    cardLabel: String,
    duplicate: SuspectDuplicate?,
    onConfirm: (Transaction, Category, Channel) -> Unit,
    onKeepDuplicate: (Transaction, Category, Channel) -> Unit,
    onMarkDuplicate: (String) -> Unit,
    onDeleteTx: () -> Unit,
    compactLabel: String? = null,
) {
    var selectedCat     by remember(tx.id, tx.category) { mutableStateOf(tx.category) }
    var selectedChannel by remember(tx.id, tx.channel)  { mutableStateOf(tx.channel) }
    var catExpanded     by remember { mutableStateOf(false) }
    var chanExpanded    by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current

    SectionCard(accentColor = if (duplicate != null) NeonAmber else NeonCyan) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(tx.merchant, style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ReviewKindBadge(cardLabel, expenseColors.inset, expenseColors.text)
                    Text(sourceBadge(tx), style = MaterialTheme.typography.labelSmall, color = expenseColors.accent)
                }
                val timePart = if (tx.time.isNotBlank() && !tx.reviewStatus.startsWith("EMAIL_DUPLICATE") && !tx.reviewStatus.startsWith("SMS_DUPLICATE")) " · ${tx.time}" else ""
                Text(
                    "${inr(tx.amount)} · ${tx.date.format(SHORT_DATE)}$timePart",
                    style = MaterialTheme.typography.labelSmall,
                    color = expenseColors.muted,
                )
            }
        }

        if (duplicate != null) {
            Callout(
                text = "Possible duplicate: ${duplicate.reason}. Confirm only if both separate charges succeeded.",
                background = warnBg(),
            )
        } else {
            ReviewKindBadge("CATEGORY", expenseColors.accent, expenseColors.onAccent)
            Text(
                "Check the suggested category before confirming.",
                style = MaterialTheme.typography.bodySmall,
                color = expenseColors.muted,
            )
        }

        if (duplicate == null || tx.guessed) {
            val guessedCategory = guessCategory(tx.merchant, emptyMap()).first
            val suggestions = (listOfNotNull(guessedCategory.takeUnless { it == Category.UNSORTED }) +
                listOf(selectedCat.takeUnless { it == Category.UNSORTED }, Category.FOOD, Category.SHOPPING_ONLINE, Category.OTHER).filterNotNull())
                .distinct().take(3)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                suggestions.forEach { cat ->
                    FilterChip(
                        selected = selectedCat == cat,
                        onClick = { selectedCat = cat; selectedChannel = defaultChannel(tx.cardKey, cat) },
                        label = { Text(categoryChipLabel(cat), maxLines = 1) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = expenseColors.accent,
                            selectedLabelColor = expenseColors.onAccent,
                            labelColor = expenseColors.text,
                        ),
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
                Box {
                    OutlinedButton(
                        onClick = { catExpanded = true },
                        modifier = Modifier.heightIn(min = 48.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = expenseColors.text),
                    ) { Text("More…") }
                    DropdownMenu(expanded = catExpanded, onDismissRequest = { catExpanded = false }) {
                        Category.editable.filterNot { it in suggestions }.forEach { cat ->
                            DropdownMenuItem(text = { Text(cat.label) }, onClick = {
                                selectedCat = cat
                                selectedChannel = defaultChannel(tx.cardKey, cat)
                                catExpanded = false
                            })
                        }
                    }
                }
            }
        }

        if (tx.card == CardId.SUPER && (duplicate == null || tx.guessed)) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    val channelOptions = listOf(Channel.NORMAL, Channel.SUPERAPP)
                    Text("Paid in", style = MaterialTheme.typography.labelSmall,
                        color = expenseColors.muted)
                    Box {
                        OutlinedButton(
                            onClick = { chanExpanded = true },
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(selectedChannel.label, style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f))
                            Text("▾", style = MaterialTheme.typography.bodySmall)
                        }
                        DropdownMenu(expanded = chanExpanded, onDismissRequest = { chanExpanded = false }) {
                            channelOptions.forEach { ch ->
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

        if (duplicate != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onKeepDuplicate(tx, selectedCat, selectedChannel) },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Default.Check, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Both succeeded")
                }
                OutlinedButton(
                    onClick = onDeleteTx,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = badColor()),
                ) {
                    Icon(Icons.Default.Close, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Remove alert")
                }
            }

        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onConfirm(tx, selectedCat, selectedChannel) },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(compactLabel ?: "Confirm as ${selectedCat.label}")
                }
                if (compactLabel != null) {
                    OutlinedButton(
                        onClick = onDeleteTx,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = badColor()),
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Remove", modifier = Modifier.size(16.dp))
                    }
                }

            }
            if (compactLabel == null) {
                TextButton(
                    onClick = { onMarkDuplicate(tx.id) },
                    modifier = Modifier.align(Alignment.End).heightIn(min = 40.dp),
                ) {
                    Icon(Icons.Default.Warning, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Flag as duplicate")
                }
            }
        }
    }
}

@Composable
private fun ReviewKindBadge(text: String, background: androidx.compose.ui.graphics.Color, foreground: androidx.compose.ui.graphics.Color) {
    Surface(color = background, contentColor = foreground, shape = MaterialTheme.shapes.small) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
