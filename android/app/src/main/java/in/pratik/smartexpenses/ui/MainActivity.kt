package `in`.pratik.smartexpenses.ui

// ─────────────────────────────────────────────────────────────────────────────
// MainActivity.kt — Root Compose UI with glassy cyber backdrop, cycle browser,
//                   total-cycle hero card, Settings tab, and widget pinning.
// ─────────────────────────────────────────────────────────────────────────────

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.IntentSenderRequest
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import `in`.pratik.smartexpenses.auth.AuthRepository
import `in`.pratik.smartexpenses.auth.AuthState
import `in`.pratik.smartexpenses.backup.DriveBackupManager
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import `in`.pratik.smartexpenses.engine.CardId
import `in`.pratik.smartexpenses.engine.Category
import `in`.pratik.smartexpenses.engine.Transaction
import `in`.pratik.smartexpenses.notification.CategoryNotification
import `in`.pratik.smartexpenses.receiver.InboxBackfillWorker
import `in`.pratik.smartexpenses.receiver.EmailSyncWorker
import `in`.pratik.smartexpenses.receiver.EmailSyncStatusStore
import `in`.pratik.smartexpenses.widget.WidgetUpdater
import java.time.format.DateTimeFormatter
import java.time.LocalDate
import kotlinx.coroutines.launch

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var authRepository: AuthRepository
    @Inject lateinit var driveBackupManager: DriveBackupManager

    private val vm: HomeViewModel by viewModels()
    private val initialTabState = mutableStateOf(Dest.HOME)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results[Manifest.permission.READ_SMS] == true) {
            InboxBackfillWorker.enqueue(this)
        }
    }

    private val driveAuthorizationLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            runCatching {
                Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(result.data)
            }.onSuccess {
                vm.enableDriveBackup()
            }.onFailure {
                vm.driveAuthorizationFailed("Drive permission was not granted. Try connecting again.")
            }
        } else {
            vm.driveAuthorizationFailed("Drive permission was cancelled.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        EmailSyncWorker.enqueue(this)

        resolveDestination(intent)?.let { initialTabState.value = it }

        val perms = mutableListOf(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_SMS,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms += Manifest.permission.POST_NOTIFICATIONS
        }
        if (checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED) {
            InboxBackfillWorker.enqueue(this)
        }
        val missingPermissions = perms.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missingPermissions.isNotEmpty()) {
            permissionLauncher.launch(missingPermissions.toTypedArray())
        }

        setContent {
            SmartExpensesTheme {
                val colors = expenseColors
                val darkTheme = isSystemInDarkTheme()
                SideEffect {
                    window.statusBarColor = colors.background.toArgb()
                    window.navigationBarColor = colors.background.toArgb()
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !darkTheme
                        isAppearanceLightNavigationBars = !darkTheme
                    }
                }
                val authState by authRepository.state.collectAsState()
                val appState by vm.homeState.collectAsState()
                when (val currentAuth = authState) {
                    is AuthState.SignedIn -> SmartExpensesApp(
                        vm = vm,
                        tabState = initialTabState,
                        signedInEmail = currentAuth.email,
                        onAuthorizeDrive = ::requestDriveAuthorization,
                        onSignOut = {
                            lifecycleScope.launch {
                                authRepository.signOut(this@MainActivity)
                                EmailSyncWorker.cancel(this@MainActivity)
                            }
                        },
                        onSaveEmailSync = { url, syncNow ->
                            lifecycleScope.launch {
                                vm.saveEmailSyncSettings(url)
                                if (syncNow) startEmailSyncFromActivity()
                            }
                        },
                    )
                    else -> SignInScreen(
                        authState = currentAuth,
                        savedEndpoint = appState.config.emailSyncUrl,
                        onSignIn = { endpoint ->
                            lifecycleScope.launch {
                                try {
                                    authRepository.signIn(this@MainActivity, endpoint)
                                    EmailSyncWorker.enqueue(this@MainActivity)
                                    EmailSyncWorker.syncNow(this@MainActivity)
                                } catch (_: Exception) {
                                    // AuthRepository exposes a user-safe message through AuthState.Error.
                                }
                            }
                        },
                    )
                }
            }
        }
    }

    private fun requestDriveAuthorization() {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(DriveBackupManager.DRIVE_FILE_SCOPE)))
            .build()
        Identity.getAuthorizationClient(this).authorize(request)
            .addOnSuccessListener { authResult ->
                if (authResult.hasResolution()) {
                    val pendingIntent = authResult.pendingIntent
                    if (pendingIntent == null) {
                        vm.driveAuthorizationFailed("Google did not return a Drive permission prompt.")
                    } else {
                        driveAuthorizationLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
                    }
                } else {
                    vm.enableDriveBackup()
                }
            }
            .addOnFailureListener {
                vm.driveAuthorizationFailed("Could not connect to Google Drive. Check your account and try again.")
            }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        resolveDestination(intent)?.let { initialTabState.value = it }
    }

    private fun resolveDestination(intent: Intent?): Dest? {
        if (intent == null) return null
        val extra = intent.getStringExtra(WidgetUpdater.EXTRA_DEST_TAB)
        if (extra != null) {
            return runCatching { Dest.valueOf(extra) }.getOrNull()
        }
        if (intent.action == CategoryNotification.ACTION_OPEN) {
            return Dest.PENDING
        }
        return null
    }

    private suspend fun startEmailSyncFromActivity() {
        try {
            val endpoint = authRepository.syncEndpoint()
            authRepository.ensureSyncSession(this, endpoint)
            EmailSyncWorker.syncNow(this)
        } catch (error: Exception) {
            val message = error.message?.takeIf { it.isNotBlank() }
                ?: "Google could not refresh sign-in. Tap Sync now and approve the account prompt."
            EmailSyncStatusStore.get(this).failed(message)
            android.widget.Toast.makeText(this, "Gmail sync could not start: $message", android.widget.Toast.LENGTH_LONG).show()
        }
    }
}

// ── Navigation destinations ───────────────────────────────────────────────────

enum class Dest(val label: String, val icon: ImageVector) {
    HOME     ("Summary",  Icons.Default.Home),
    COMPARE  ("Compare",  Icons.Default.Star),
    PENDING  ("To review",  Icons.Default.Notifications),
    SETTINGS ("Settings", Icons.Default.Settings),
}

// ── Root composable ───────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SmartExpensesApp(
    vm: HomeViewModel,
    tabState: MutableState<Dest>,
    signedInEmail: String,
    onSignOut: () -> Unit,
    onAuthorizeDrive: () -> Unit,
    onSaveEmailSync: (String, Boolean) -> Unit,
) {
    val homeState    by vm.homeState.collectAsState()
    val compareState by vm.compareState.collectAsState()
    val reviewState  by vm.reviewState.collectAsState()
    val driveBackupStatus by vm.driveBackupStatus.collectAsState()
    var current      by tabState
    var addTxCardKey by remember { mutableStateOf<String?>(null) }

    val pendingCount = homeState.pendingCount
    val colors = expenseColors

    CyberBackdrop {
        Scaffold(
            containerColor = colors.background,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = colors.background,
                        titleContentColor = colors.text,
                    ),
                    title = {
                        Text(
                            when (current) {
                                Dest.HOME     -> "CardWise"
                                Dest.COMPARE  -> "Which card to use?"
                                Dest.PENDING  -> "To review"
                                Dest.SETTINGS -> "Settings & cards"
                            },
                            fontWeight = FontWeight.Bold,
                        )
                    },
                    actions = {
                        if (current == Dest.HOME || current == Dest.PENDING) {
                            TextButton(onClick = { addTxCardKey = CardId.HSBC.name }) {
                                Icon(Icons.Default.Add, contentDescription = "Add missed transaction", tint = NeonCyan)
                                Spacer(Modifier.width(4.dp))
                                Text("Add tx", color = NeonCyan, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    },
                )
            },
            bottomBar = {
                NavigationBar(
                    containerColor = colors.background,
                    tonalElevation = 0.dp,
                ) {
                    Dest.entries.forEach { dest ->
                        NavigationBarItem(
                            selected  = current == dest,
                            onClick   = { current = dest },
                            colors    = NavigationBarItemDefaults.colors(
                                selectedIconColor   = NeonCyan,
                                selectedTextColor   = NeonCyan,
                                indicatorColor      = colors.accent.copy(alpha = .16f),
                                unselectedIconColor = TextMuted,
                                unselectedTextColor = TextMuted,
                            ),
                            icon = {
                                BadgedBox(
                                    badge = {
                                        if (dest == Dest.PENDING && pendingCount > 0)
                                            Badge(containerColor = colors.danger, contentColor = colors.onDanger) {
                                                Text(pendingCount.toString())
                                            }
                                    }
                                ) { Icon(dest.icon, contentDescription = dest.label) }
                            },
                            label = { Text(dest.label, maxLines = 1) },
                        )
                    }
                }
            },
        ) { innerPadding ->
            Box(modifier = Modifier.padding(innerPadding)) {
                when (current) {
                    Dest.HOME -> HomeScreen(
                        state          = homeState,
                        onOpenPending  = { current = Dest.PENDING },
                        onOpenCompare  = { current = Dest.COMPARE },
                        onOpenSettings = { current = Dest.SETTINGS },
                        onPrevCycle    = { vm.shiftMonth(-1) },
                        onNextCycle    = { vm.shiftMonth(+1) },
                        onResetCycle   = vm::resetToCurrentCycle,
                        onMarkBillPaid = vm::markBillPaid,
                        onRecategorize = vm::recategorize,
                        onDeleteTransaction = vm::delete,
                    )
                    Dest.COMPARE -> CompareScreen(
                        state          = compareState,
                        onAmountChange = vm::setAmount,
                        onTypeChange   = vm::setPayType,
                    )
                    Dest.PENDING -> UnconfirmedScreen(
                        unconfirmed        = homeState.unconfirmed,
                        suspectDuplicates  = homeState.suspectDuplicates,
                        pendingAlerts      = homeState.pendingAlerts,
                        currentCycleTxs    = homeState.currentCycleTxs,
                        allTxs             = homeState.allTxs,
                        gaps               = reviewState.gaps,
                        unassignedAlerts   = reviewState.unassigned,
                        config             = homeState.config,
                        onConfirm          = { tx, cat, chan -> vm.confirm(tx, cat, chan) },
                        onKeepDuplicate    = { tx, cat, chan -> vm.keepDuplicate(tx, cat, chan) },
                        onMarkDuplicate    = vm::markPossibleDuplicate,
                        onDeleteTx         = vm::delete,
                        onRestoreTx       = vm::restoreTransaction,
                        onSamePurchase     = vm::samePurchase,
                        onSeparatePurchase = vm::separatePurchase,
                        onDeleteMineHeld   = vm::deleteMineAndKeepAlert,
                        onAddGapSpend      = vm::addGapSpend,
                        onDismissGap       = vm::dismissGap,
                        onAssignUnassigned = vm::assignUnassigned,
                        onRemoveRefundedTx = vm::removeRefundedTx,
                        onDismissAlert     = vm::dismissAlert,
                    )
                    Dest.SETTINGS -> SettingsScreen(
                        config             = homeState.config,
                        signedInEmail      = signedInEmail,
                        onSignOut          = onSignOut,
                        onUpdateConfig     = vm::updateConfig,
                        onSaveEmailSync    = onSaveEmailSync,
                        unassignedAlerts = reviewState.unassigned,
                        onAssignUnassigned = vm::assignUnassigned,
                        emailSyncStatus = vm.emailSyncStatus.collectAsState().value,
                        onAddCustomCard    = vm::addCustomCard,
                        onUpdateCustomCard = vm::updateCustomCard,
                        onRemoveCustomCard = vm::removeCustomCard,
                        driveBackupStatus = driveBackupStatus,
                        onSaveBackupPassword = vm::saveDriveBackupPassword,
                        onAuthorizeDrive = onAuthorizeDrive,
                        onPauseDriveBackup = vm::pauseDriveBackup,
                        onBackupNow = vm::backupToDriveNow,
                        onRestoreBackup = vm::restoreDriveBackup,
                    )
                }
            }
        }
    }

    addTxCardKey?.let { initialKey ->
        AddTransactionDialog(
            initialCardKey = initialKey,
            config         = homeState.config,
            onDismiss      = { addTxCardKey = null },
            onSave         = { cardKey, merchant, amount, date, category, channel, fuelPaymentMode ->
                vm.addManualTransaction(cardKey, merchant, amount, date, category, channel, fuelPaymentMode)
                addTxCardKey = null
            },
        )
    }
}

// ── Home screen: Cycle browser + Hero banner + card panels + fee waivers ──────

private val MONTH_YEAR = DateTimeFormatter.ofPattern("MMM yyyy")
private val SHORT_DAY_MON = DateTimeFormatter.ofPattern("d MMM")

@Composable
fun HomeScreen(
    state: HomeUiState,
    onOpenPending: () -> Unit,
    onOpenCompare: () -> Unit,
    onOpenSettings: () -> Unit,
    onPrevCycle: () -> Unit,
    onNextCycle: () -> Unit,
    onResetCycle: () -> Unit,
    onMarkBillPaid: (String) -> Unit,
    onRecategorize: (Transaction, Category) -> Unit,
    onDeleteTransaction: (String) -> Unit,
) {
    var detailCardKey by remember { mutableStateOf<String?>(null) }
    if (state.isLoading) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = NeonCyan)
        }
        return
    }

    val totalCashback = (state.hsbc?.cashback ?: 0.0) +
        (state.airtel?.cashback ?: 0.0) +
        (state.supermoney?.cashback ?: 0.0)

    LazyColumn(
        contentPadding      = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Current totals are live; older months show the latest statement generated in that month.
        item {
            SectionCard(accentColor = if (state.isCurrentCycle) NeonCyan else NeonAmber) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onPrevCycle, contentPadding = PaddingValues(horizontal = 8.dp)) {
                        Text("‹ Prev", color = NeonCyan, fontWeight = FontWeight.SemiBold)
                    }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.clickable(enabled = !state.isCurrentCycle, onClick = onResetCycle),
                    ) {
                        Text(
                            if (state.isCurrentCycle) "Upcoming statements" else state.asOf.format(MONTH_YEAR),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            if (state.isCurrentCycle) "Live totals · reset after each statement" else "Latest statement generated · tap for upcoming",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (state.isCurrentCycle) NeonMint else NeonAmber,
                        )
                    }
                    TextButton(
                        onClick = onNextCycle,
                        enabled = !state.isCurrentCycle,
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    ) {
                        Text(
                            "Next ›",
                            color = if (!state.isCurrentCycle) NeonCyan else TextMuted.copy(alpha = 0.4f),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }

        item {
            SectionCard {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Estimated cashback this cycle", color = TextMuted, style = MaterialTheme.typography.bodyMedium)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(inr(totalCashback), color = goodColor(), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                        Text("Estimate. Axis rounds down per transaction.", color = TextMuted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.widthIn(max = 150.dp))
                    }
                }
            }
        }

        if (state.salaryCashflow != null) {
            item {
                SalaryCashflowCard(
                    cashflow = state.salaryCashflow,
                    salaryDay = state.config.salaryDay,
                    onMarkBillPaid = onMarkBillPaid,
                )
            }
        }

        state.hsbc?.let { summary -> item { HsbcCard(summary, Modifier.clickable { detailCardKey = CardId.HSBC.name }) } }
        state.airtel?.let { summary -> item { AirtelCard(summary, Modifier.clickable { detailCardKey = CardId.AIRTEL.name }) } }
        state.supermoney?.let { summary -> item { SuperCard(summary, Modifier.clickable { detailCardKey = CardId.SUPER.name }) } }

        val nudges = buildList {
            state.hsbc?.takeIf { it.daysLeft <= 3 && it.room > 0 }?.let { add(Triple(it.daysLeft, it.cycleEnd.dayOfMonth, "${inr(it.room)} of HSBC room expires with this statement. About ${inr0(it.spendLeft)} of dining, grocery or in-store spend would use it.")) }
            state.airtel?.takeIf { it.daysLeft <= 3 && it.room25 > 0 }?.let { add(Triple(it.daysLeft, it.cycleEnd.dayOfMonth, "${inr(it.room25)} of Airtel bill cashback room expires with this statement. About ${inr0(it.spendLeft25)} of Airtel bill spend would use it.")) }
            state.supermoney?.takeIf { it.daysLeft <= 3 && it.room3 > 0 }?.let { add(Triple(it.daysLeft, it.cycleEnd.dayOfMonth, "${inr(it.room3)} of Supermoney room expires with this statement. About ${inr0(it.spendLeft3)} of eligible spend would use it.")) }
        }
        items(nudges.size) { index ->
            val (_, statementDay, text) = nudges[index]
            NudgeCard(statementDay, text, onOpenCompare)
        }

        // Unconfirmed / duplicate / refund banner
        if (state.pendingCount > 0) {
            item {
                Callout(
                    text        = "⚠ ${state.pendingCount} item${if (state.pendingCount > 1) "s" else ""} need confirmation/verification — tap here to review.",
                    background  = warnBg(),
                    borderColor = NeonAmber,
                    modifier    = Modifier.clickable(onClick = onOpenPending),
                )
            }
        }

        if (state.customCards.isNotEmpty()) item {
            Text("OTHER TRACKED CARDS", style = MaterialTheme.typography.labelLarge, color = TextMuted, fontWeight = FontWeight.Bold)
        }
        items(state.customCards, key = { it.def.id }) { custom ->
            CustomCardPanel(custom, modifier = Modifier.clickable { detailCardKey = custom.def.id })
        }

        // Fee waiver section
        item { Text("YEARLY FEE WAIVER", style = MaterialTheme.typography.labelLarge, color = TextMuted, fontWeight = FontWeight.Bold) }
        if (state.hsbcWaiver == null && state.airtelWaiver == null && state.customWaivers.isEmpty()) {
            item {
                Callout(
                    text        = "Set card anniversary dates in Settings to track yearly fee waivers (₹2,00,000/yr).",
                    background  = expenseColors.card,
                    borderColor = NeonSky,
                    modifier    = Modifier.clickable(onClick = onOpenSettings),
                )
            }
        } else {
            item {
                SectionCard {
                    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                        state.airtelWaiver?.let { FeeWaiverPaceRow("Airtel Axis", it, state.asOf) }
                        state.hsbcWaiver?.let { FeeWaiverPaceRow("HSBC Live+", it, state.asOf) }
                        state.customWaivers.forEach { (name, progress) -> FeeWaiverPaceRow(name, progress, state.asOf) }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(8.dp)) }
    }

    detailCardKey?.let { key ->
        val cardTxs = state.statementTxs.filter { it.cardKey == key }
        val title = state.config.customCards.find { it.id == key }?.let { "${it.name} · ${it.last4}" }
            ?: runCatching { CardId.valueOf(key).let { `in`.pratik.smartexpenses.engine.cardById(it).name } }.getOrDefault(key)
        val cashback = when (key) {
            CardId.HSBC.name -> state.hsbc?.cashback ?: 0.0
            CardId.AIRTEL.name -> state.airtel?.cashback ?: 0.0
            CardId.SUPER.name -> state.supermoney?.cashback ?: 0.0
            else -> state.customCards.find { it.def.id == key }?.cashback ?: 0.0
        }
        val isPoints = state.customCards.find { it.def.id == key }?.def?.rewardsArePoints == true
        val pointsLabel = state.customCards.find { it.def.id == key }?.def?.rewardPointsLabel ?: "Reward points"
        CardTransactionsDialog(
            cardName = title,
            cashback = cashback,
            transactions = cardTxs,
            isPoints = isPoints,
            pointsLabel = pointsLabel,
            onRecategorize = onRecategorize,
            onDelete = { tx -> onDeleteTransaction(tx.id) },
            onDismiss = { detailCardKey = null },
        )
    }
}

@Composable
private fun NudgeCard(statementDay: Int, detail: String, onOpenCompare: () -> Unit) {
    val colors = expenseColors
    SectionCard(accentColor = colors.warn) {
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text("Use it before the ${ordinalDay(statementDay)}", color = colors.warn, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(detail, color = colors.onWarn, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onOpenCompare, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Check which card to use  →", color = colors.accent, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun FeeWaiverPaceRow(name: String, progress: `in`.pratik.smartexpenses.engine.FeeWaiverProgress, asOf: LocalDate) {
    val colors = expenseColors
    val daysInYear = java.time.temporal.ChronoUnit.DAYS.between(progress.yearStart, progress.yearEnd.plusDays(1)).coerceAtLeast(1)
    val elapsed = (java.time.temporal.ChronoUnit.DAYS.between(progress.yearStart, asOf).coerceAtLeast(0) + 1).coerceAtMost(daysInYear)
    val behind = progress.spentTotal / progress.target.coerceAtLeast(1) < elapsed.toDouble() / daysInYear
    val tint = if (behind) colors.warn else colors.good
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("$name · fee ${inr0(progress.annualFee.toDouble())}", fontWeight = FontWeight.SemiBold)
            Text(inr0(progress.spentTotal), color = colors.muted)
        }
        androidx.compose.material3.LinearProgressIndicator(
            progress = { (progress.spentTotal / progress.target.coerceAtLeast(1)).toFloat().coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(8.dp), color = tint, trackColor = colors.track,
        )
        Text(
            "${inr0(progress.toGo)} to go · ${if (behind) "behind pace" else "on pace"}: needs ${inr0(progress.perMonthNeeded)} a month",
            color = if (behind) colors.warn else colors.muted,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun CardTransactionsDialog(
    cardName: String,
    cashback: Double,
    transactions: List<Transaction>,
    isPoints: Boolean,
    pointsLabel: String,
    onRecategorize: (Transaction, Category) -> Unit,
    onDelete: (Transaction) -> Unit,
    onDismiss: () -> Unit,
) {
    var recategorizingTxId by remember { mutableStateOf<String?>(null) }
    var deleteConfirmTx by remember { mutableStateOf<Transaction?>(null) }
    val byCategory = transactions.groupBy { it.category }.toList().sortedByDescending { (_, rows) -> rows.sumOf { it.amount } }
    if (deleteConfirmTx == null) AlertDialog(
        onDismissRequest = onDismiss,
        title = { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(cardName)
            Text("${transactions.size} statement transactions · ${inr0(transactions.sumOf { it.amount })} spend", style = MaterialTheme.typography.bodySmall, color = TextMuted)
            Text(
                "${if (isPoints) "Expected $pointsLabel" else "Expected cashback"} ${if (isPoints) formatRewardPoints(cashback) else inr(cashback)}",
                style = MaterialTheme.typography.titleSmall,
                color = NeonMint,
                fontWeight = FontWeight.Bold,
            )
        } },
        text = {
            if (transactions.isEmpty()) Text("No transactions in this selected statement cycle.")
            else LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.heightIn(max = 440.dp)) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                        Text("Spend included in card figures", style = MaterialTheme.typography.labelLarge, color = NeonCyan, fontWeight = FontWeight.Bold)
                        byCategory.forEach { (category, rows) ->
                            FactRow(category.label, inr0(rows.sumOf { it.amount }))
                        }
                        HorizontalDivider(color = Color.White.copy(alpha = 0.12f))
                    }
                }
                items(transactions.sortedWith(compareByDescending<Transaction> { it.date }.thenByDescending { it.time }), key = { it.id }) { tx ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(tx.merchant.ifBlank { "Transaction" }, modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text(inr(tx.amount), fontWeight = FontWeight.Bold, color = Color.White)
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${tx.date.format(DateTimeFormatter.ofPattern("d MMM yyyy"))} · ${tx.category.label}",
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.labelSmall,
                                color = TextMuted,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box {
                                    TextButton(
                                        onClick = { recategorizingTxId = tx.id },
                                        contentPadding = PaddingValues(horizontal = 8.dp),
                                    ) {
                                        Text("Change category", style = MaterialTheme.typography.labelSmall)
                                    }
                                    DropdownMenu(
                                        expanded = recategorizingTxId == tx.id,
                                        onDismissRequest = { recategorizingTxId = null },
                                    ) {
                                        Category.editable.forEach { category ->
                                            DropdownMenuItem(
                                                text = { Text(category.label) },
                                                onClick = {
                                                    recategorizingTxId = null
                                                    if (category != tx.category) onRecategorize(tx, category)
                                                },
                                                leadingIcon = if (category == tx.category) ({
                                                    Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                                }) else null,
                                            )
                                        }
                                    }
                                }
                                IconButton(onClick = { deleteConfirmTx = tx }) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = "Delete transaction",
                                        tint = NeonRed,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                        if (tx.channel != `in`.pratik.smartexpenses.engine.Channel.NORMAL) Text(tx.channel.label, style = MaterialTheme.typography.labelSmall, color = NeonSky)
                        HorizontalDivider(color = Color.White.copy(alpha = 0.07f))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        containerColor = Color(0xFF101827),
        titleContentColor = Color.White,
        textContentColor = Color.White,
    )
    else {
        val tx = deleteConfirmTx!!
        AlertDialog(
            onDismissRequest = { deleteConfirmTx = null },
            title = { Text("Delete transaction?") },
            text = {
                Text("${tx.merchant.ifBlank { "Transaction" }} · ${inr(tx.amount)} will be removed from this card and its totals.")
            },
            confirmButton = {
                TextButton(onClick = {
                    onDelete(tx)
                    deleteConfirmTx = null
                }) {
                    Text("Delete", color = NeonRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirmTx = null }) { Text("Cancel") }
            },
            containerColor = Color(0xFF101827),
            titleContentColor = Color.White,
            textContentColor = Color.White,
        )
    }
}

// ── Salary Cash-Flow Card ─────────────────────────────────────────────────────

@Composable
private fun SalaryCashflowCard(
    cashflow: `in`.pratik.smartexpenses.engine.SalaryCashflowSummary,
    salaryDay: Int,
    onMarkBillPaid: (String) -> Unit,
) {
    val hasDue = cashflow.totalDueBeforeSalary > 0
    val edge = if (hasDue) NeonAmber else NeonMint
    Box(
        Modifier.fillMaxWidth()
            .shadow(8.dp, RoundedCornerShape(22.dp))
            .clip(RoundedCornerShape(22.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF20283A), Color(0xFF141D2D), Color(0xFF101827))))
            .border(2.dp, edge, RoundedCornerShape(22.dp)),
    ) {
      Column(Modifier.padding(17.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            NeonBadge(text = if (hasDue) "BILL DEADLINE" else "BILL PLANNER", color = edge)
            NeonBadge(text = "Salary ${ordinalDay(salaryDay)}", color = NeonSky)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "PAY BEFORE SALARY",
                    style = MaterialTheme.typography.titleSmall,
                    color = Color(0xFFFFD28A),
                    fontWeight = FontWeight.Bold,
                )
                Text("Due by ${cashflow.nextSalaryDate.format(SHORT_DAY_MON)}", style = MaterialTheme.typography.labelMedium, color = Color(0xFFE2E8F0))
                Text(
                    inr0(cashflow.totalDueBeforeSalary),
                    style = MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (hasDue) NeonAmber else NeonMint,
                )
            }
        }

        if (cashflow.totalDueAfterSalary > 0) {
            Text(
                "Plus ${inr0(cashflow.totalDueAfterSalary)} due after ${cashflow.nextSalaryDate.format(SHORT_DAY_MON)}.",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFFD7E0EF),
            )
        }

        val activeBills = cashflow.items.filter { it.hasBillSms }
        if (activeBills.isNotEmpty()) {
            HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
            activeBills.forEach { item ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(item.cardName, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = Color.White)
                        val dueTxt = "Due ${item.dueDate.format(SHORT_DAY_MON)}" +
                            if (!item.dueBeforeSalary && !item.isPaid) " (after salary)" else ""
                        Text(dueTxt, style = MaterialTheme.typography.labelSmall, color = Color(0xFFD7E0EF))
                    }
                    if (item.isPaid) {
                        NeonBadge(text = "Paid ✓", color = NeonMint)
                    } else {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                inr0(item.remainingDue),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Bold,
                                color = if (item.dueBeforeSalary) NeonAmber else Color.White,
                            )
                            Text(
                                "Mark paid",
                                style = MaterialTheme.typography.labelSmall,
                                color = NeonCyan,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.clickable { onMarkBillPaid(item.cardKey) },
                            )
                        }
                    }
                }
            }
        } else {
            Text(
                "Bill due SMS will appear here automatically (debit cards excluded).",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFFE2E8F0),
            )
        }
      }
    }
}

// ── Fee waiver row ────────────────────────────────────────────────────────────

@Composable
private fun FeeWaiverRow(name: String, p: `in`.pratik.smartexpenses.engine.FeeWaiverProgress) {
    SectionCard(accentColor = NeonCyan) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            if (p.reached) {
                NeonBadge(text = "Fee waived ✓", color = NeonMint)
            }
        }
        CapMeter(
            label     = "Spent this card year",
            valueText = "${inr0(p.spentTotal)} of ${inr0(p.target.toDouble())}",
            fraction  = (p.spentTotal / p.target).toFloat(),
            tone      = if (p.reached) MeterTone.GOOD else MeterTone.DEFAULT,
        )
        if (!p.reached) {
            Text(
                "${inr0(p.toGo)} to go in ${p.daysLeft} days · ~${inr0(p.perMonthNeeded)}/month to waive the ${inr0(p.annualFee.toDouble())} fee",
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
            )
        }
        if (p.excludedSpend > 0) {
            FactRow("Excluded (rent/wallet/gift/EMI)", inr0(p.excludedSpend))
        }
    }
}
