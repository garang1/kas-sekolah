package com.example

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.TransactionEntity
import com.example.network.ParsedTransactionResult
import com.example.ui.components.AppLockScreen
import com.example.ui.components.ReceiptViewerModal
import com.example.ui.components.VoiceTransactionDialog
import com.example.ui.screens.ApprovalScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.ReportScreen
import com.example.ui.screens.TransactionEntryScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.viewmodel.MainViewModel
import com.example.viewmodel.UiEvent
import java.text.NumberFormat
import java.util.Locale

import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.ExistingPeriodicWorkPolicy
import java.util.concurrent.TimeUnit
import com.example.worker.SyncWorker

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Inisialisasi Notification Channel
        com.example.util.AppNotificationHelper.createNotificationChannel(this)

        // Setup Background Sync Worker for Push Notifications simulation
        val syncWorkRequest = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "bku_sync_worker",
            ExistingPeriodicWorkPolicy.KEEP,
            syncWorkRequest
        )

        // Minta Izin Notifikasi untuk Android 13+ (Tiramisu)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            if (androidx.core.content.ContextCompat.checkSelfPermission(
                    this,
                    android.Manifest.permission.POST_NOTIFICATIONS
                ) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                androidx.core.app.ActivityCompat.requestPermissions(
                    this,
                    arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                    101
                )
            }
        }

        setContent {
            MyApplicationTheme {
                BukuKasPintarApp(viewModel = viewModel)
            }
        }
    }
}

@Composable
fun BukuKasPintarApp(viewModel: MainViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val currentRole by viewModel.currentRole.collectAsStateWithLifecycle()
    val schoolProfile by viewModel.schoolProfile.collectAsStateWithLifecycle()
    val userSession by viewModel.userSession.collectAsStateWithLifecycle()
    val transactions by viewModel.visibleTransactions.collectAsStateWithLifecycle()
    val pagedTransactions by viewModel.pagedTransactions.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val selectedFundFilter by viewModel.selectedFundFilter.collectAsStateWithLifecycle()
    val pendingTransactions by viewModel.pendingApprovalTransactions.collectAsStateWithLifecycle()
    val fundBalances by viewModel.fundBalances.collectAsStateWithLifecycle()
    val syncState by viewModel.syncState.collectAsStateWithLifecycle()
    val googleSheetsUrl by viewModel.googleSheetsUrl.collectAsStateWithLifecycle()
    val spreadsheetDocUrl by viewModel.spreadsheetDocUrl.collectAsStateWithLifecycle()
    val customFundSources by viewModel.customFundSources.collectAsStateWithLifecycle()
    val visibleFundSources by viewModel.visibleFundSources.collectAsStateWithLifecycle()
    val secretFundNames by viewModel.secretFundNames.collectAsStateWithLifecycle()
    val deviceRoleLock by viewModel.deviceRoleLock.collectAsStateWithLifecycle()
    val isAppUnlocked by viewModel.isAppUnlocked.collectAsStateWithLifecycle()
    val bkuReportState by viewModel.bkuReportState.collectAsStateWithLifecycle()

    var activeTab by remember { mutableStateOf(0) } // 0: Dashboard, 1: Entry, 2: Approval, 3: Report
    var showAccountDialog by remember { mutableStateOf(false) }
    var showGoogleSheetsDialog by remember { mutableStateOf(false) }
    var showVoiceInputDialog by remember { mutableStateOf(false) }
    var pendingVoiceResult by remember { mutableStateOf<ParsedTransactionResult?>(null) }
    var selectedReceiptTx by remember { mutableStateOf<TransactionEntity?>(null) }

    // Saldo Tidak Cukup Warning Alert Dialog
    var showBalanceWarningDialog by remember { mutableStateOf(false) }
    var warningSource by remember { mutableStateOf("") }
    var warningAvailable by remember { mutableStateOf(0.0) }
    var warningRequested by remember { mutableStateOf(0.0) }

    val currencyFormatter = NumberFormat.getCurrencyInstance(Locale("id", "ID")).apply {
        maximumFractionDigits = 0
    }

    // Jika aplikasi belum di-unlock dengan PIN, tampilkan Layar Kunci Keamanan
    if (!isAppUnlocked) {
        AppLockScreen(
            schoolName = schoolProfile.schoolName,
            userSession = userSession,
            deviceRoleLock = deviceRoleLock,
            onUnlockSuccess = { role ->
                viewModel.unlockApp(role)
            }
        )
        return
    }

    // Auto-sync refresh when switching tabs or viewing screens
    LaunchedEffect(activeTab) {
        viewModel.syncNowSilently()
    }

    // Event listener for toasts, balance warnings, and voice parsing
    LaunchedEffect(Unit) {
        viewModel.eventFlow.collect { event ->
            when (event) {
                is UiEvent.ShowToast -> {
                    Toast.makeText(context, event.message, Toast.LENGTH_SHORT).show()
                }
                is UiEvent.BalanceWarning -> {
                    warningSource = event.fundSource
                    warningAvailable = event.currentBalance
                    warningRequested = event.requestedAmount
                    showBalanceWarningDialog = true
                }
            }
        }
    }

    Scaffold(
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface,
                tonalElevation = 8.dp
            ) {
                NavigationBarItem(
                    selected = activeTab == 0,
                    onClick = { activeTab = 0 },
                    icon = { Icon(imageVector = Icons.Default.Dashboard, contentDescription = "Beranda") },
                    label = { Text("Beranda") },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.primaryContainer
                    )
                )

                NavigationBarItem(
                    selected = activeTab == 1,
                    onClick = { activeTab = 1 },
                    icon = { Icon(imageVector = Icons.Default.AddCircle, contentDescription = "Pencatatan") },
                    label = { Text("Catat Kas") },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.primaryContainer
                    )
                )

                NavigationBarItem(
                    selected = activeTab == 2,
                    onClick = { activeTab = 2 },
                    icon = {
                        if (pendingTransactions.isNotEmpty()) {
                            BadgedBox(badge = { Badge { Text("${pendingTransactions.size}") } }) {
                                Icon(imageVector = Icons.Default.AdminPanelSettings, contentDescription = "Verifikasi")
                            }
                        } else {
                            Icon(imageVector = Icons.Default.AdminPanelSettings, contentDescription = "Verifikasi")
                        }
                    },
                    label = { Text("Verifikasi") },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.primaryContainer
                    )
                )

                NavigationBarItem(
                    selected = activeTab == 3,
                    onClick = { activeTab = 3 },
                    icon = { Icon(imageVector = Icons.Default.Assessment, contentDescription = "BKU / SPJ") },
                    label = { Text("BKU Kas") },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.primaryContainer
                    )
                )
            }
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            when (activeTab) {
                0 -> DashboardScreen(
                    currentRole = currentRole,
                    schoolProfile = schoolProfile,
                    userSession = userSession,
                    fundBalances = fundBalances,
                    fundSources = visibleFundSources,
                    secretFundNames = secretFundNames,
                    transactions = pagedTransactions,
                    searchQuery = searchQuery,
                    onSearchQueryChange = { query -> viewModel.setSearchQuery(query) },
                    selectedFundFilter = selectedFundFilter,
                    onSelectFundFilter = { fund -> viewModel.setSelectedFundFilter(fund) },
                    onLoadNextPage = { viewModel.nextPage() },
                    pendingTransactionsCount = pendingTransactions.size,
                    onRoleSwitched = { role -> viewModel.switchRole(role) },
                    onOpenAccountDialog = { showAccountDialog = true },
                    onSyncNow = { viewModel.manualSync() },
                    onOpenGoogleSheetsSetup = {
                        
                        showGoogleSheetsDialog = true
                    },
                    onLockApp = { viewModel.lockApp() },
                    onNavigateToEntry = { activeTab = 1 },
                    onNavigateToApproval = { activeTab = 2 },
                    onViewReceipt = { tx -> selectedReceiptTx = tx },
                    onEditTransaction = { tx -> viewModel.updateTransaction(tx) },
                    onDeleteTransaction = { tx -> viewModel.deleteTransaction(tx) },
                    onOpenVoiceInput = { showVoiceInputDialog = true }
                )

                1 -> TransactionEntryScreen(
                    initialParsedResult = pendingVoiceResult,
                    userSession = userSession,
                    currentRole = currentRole,
                    fundSources = visibleFundSources,
                    secretFundNames = secretFundNames,
                    onBack = {
                        pendingVoiceResult = null
                        activeTab = 0
                    },
                    onSubmitTransaction = { title, amount, type, fundSource, category, volume, unitName, unitPrice, notes, receiptUri, date ->
                        viewModel.submitTransaction(title, amount, type, fundSource, category, volume, unitName, unitPrice, notes, receiptUri, date)
                        pendingVoiceResult = null
                        activeTab = 0
                    }
                )

                2 -> ApprovalScreen(
                    pendingTransactions = pendingTransactions,
                    currentRole = currentRole,
                    schoolProfile = schoolProfile,
                    onOpenAccountDialog = { showAccountDialog = true },
                    onApprove = { id -> viewModel.approveTransaction(id) },
                    onReject = { id -> viewModel.rejectTransaction(id) },
                    onViewReceipt = { tx -> selectedReceiptTx = tx }
                )

                3 -> ReportScreen(
                    transactions = transactions,
                    schoolProfile = schoolProfile,
                    fundSources = visibleFundSources,
                    secretFundNames = secretFundNames,
                    currentRole = currentRole,
                    bkuReportState = bkuReportState,
                    onSelectFundSource = { fund -> viewModel.setReportFundSource(fund) },
                    syncState = syncState,
                    googleSheetsUrl = googleSheetsUrl,
                    spreadsheetDocUrl = spreadsheetDocUrl,
                    onSaveGoogleSheetsUrl = { scriptUrl, docUrl -> viewModel.saveGoogleSheetsUrl(scriptUrl, docUrl) },
                    onExportCsv = { ctx, fundName -> viewModel.exportToCsv(ctx, fundName) },
                    onExportJson = { ctx -> viewModel.exportDatabaseToJson(ctx, shareImmediately = true) },
                    onSyncAllToGoogleSheets = { viewModel.syncAllToGoogleSheets() },
                    onFetchFromGoogleSheets = { viewModel.fetchFromGoogleSheets() },
                    onDeleteAllData = { viewModel.deleteAllData() },
                    onSyncRkasToSheets = { items -> viewModel.syncRkasToGoogleSheets(items) },
                    onFetchRkasFromSheets = { callback -> viewModel.fetchRkasFromGoogleSheets(callback) }
                )
            }
        }

        // Account & School Profile Dialog Modal
        if (showAccountDialog) {
            com.example.ui.components.SchoolAccountDialog(
                schoolProfile = schoolProfile,
                userSession = userSession,
                deviceRoleLock = deviceRoleLock,
                googleSheetsUrl = googleSheetsUrl,
                spreadsheetDocUrl = spreadsheetDocUrl,
                customFundSources = customFundSources,
                onDismiss = { showAccountDialog = false },
                onLoginAccount = { role, name, pin -> viewModel.loginUserAccount(role, name, pin) },
                onSetDeviceRoleLock = { lockMode -> viewModel.setDeviceRoleLock(lockMode) },
                onUpdateProfile = { profile -> viewModel.updateSchoolProfile(profile) },
                onOpenGoogleSheetsSetup = {
                    showGoogleSheetsDialog = true
                },
                onSaveGoogleSheetsUrl = { scriptUrl, docUrl -> viewModel.saveGoogleSheetsUrl(scriptUrl, docUrl) },
                onUpdatePin = { role, newPin -> viewModel.updatePin(role, newPin) },
                onUpdateFundSources = { list -> viewModel.updateFundSources(list) },
                onRenameFundSource = { old, new -> viewModel.renameFundSource(old, new) },
                onSyncAllToGoogleSheets = { viewModel.syncAllToGoogleSheets() },
                onFetchFromGoogleSheets = { viewModel.fetchFromGoogleSheets() },
                onExportJsonFile = { viewModel.exportDatabaseToJson(context, shareImmediately = true) },
                onBackupData = { uri -> viewModel.backupData(context, uri) },
                onRestoreData = { uri -> viewModel.restoreData(context, uri) }
            )
        }

        // Google Sheets Setup Dialog Modal
        if (showGoogleSheetsDialog) {
            val googleSheetsUrl by viewModel.googleSheetsUrl.collectAsStateWithLifecycle()
            val spreadsheetDocUrl by viewModel.spreadsheetDocUrl.collectAsStateWithLifecycle()
            
            com.example.ui.components.GoogleSheetsSetupDialog(
                googleSheetsUrl = googleSheetsUrl,
                spreadsheetDocUrl = spreadsheetDocUrl,
                onSaveGoogleSheetsUrl = { scriptUrl, docUrl -> 
                    viewModel.saveGoogleSheetsUrl(scriptUrl, docUrl) 
                },
                onDismiss = { showGoogleSheetsDialog = false }
            )
        }

        // Voice Transaction Input Modal Dialog
        if (showVoiceInputDialog) {
            VoiceTransactionDialog(
                availableFundSources = visibleFundSources,
                secretFundNames = secretFundNames,
                onDismiss = { showVoiceInputDialog = false },
                onApplyToForm = { result ->
                    showVoiceInputDialog = false
                    pendingVoiceResult = result
                    activeTab = 1
                },
                onDirectSave = { result ->
                    showVoiceInputDialog = false
                    val proofSummary = "Kwitansi: Ada | Nota: Ada"
                    val parts = listOf(result.notes, proofSummary).filter { it.isNotBlank() }
                    val finalNotes = parts.joinToString(" • ")

                    val rawUnit = result.unitName.trim()
                    val isIncome = result.type == "PEMASUKAN"
                    val isRupiahOrNum = rawUnit.startsWith("Rp", ignoreCase = true) || rawUnit.matches(Regex("^[0-9.,\\s]+$"))
                    val cleanUnit = if (isRupiahOrNum || rawUnit.isBlank()) {
                        if (isIncome) "transaksi" else "buah"
                    } else {
                        rawUnit
                    }

                    viewModel.submitTransaction(
                        result.title.trim().ifBlank { if (result.type == "PEMASUKAN") "Penerimaan Kas" else "Pengeluaran Kas" },
                        result.amount,
                        result.type,
                        result.fundSource,
                        result.category,
                        result.volume,
                        cleanUnit,
                        result.unitPrice,
                        finalNotes,
                        proofSummary,
                        System.currentTimeMillis()
                    )
                }
            )
        }

        // Receipt Preview Modal Component
        if (selectedReceiptTx != null) {
            ReceiptViewerModal(
                transaction = selectedReceiptTx!!,
                onDismiss = { selectedReceiptTx = null }
            )
        }

        // Saldo Tidak Cukup Warning Dialog
        if (showBalanceWarningDialog) {
            AlertDialog(
                onDismissRequest = { showBalanceWarningDialog = false },
                icon = {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = "Peringatan Saldo",
                        tint = Color(0xFFDC2626),
                        modifier = Modifier.size(36.dp)
                    )
                },
                title = {
                    Text(
                        text = "Saldo Tidak Cukup!",
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFDC2626)
                    )
                },
                text = {
                    Text(
                        text = "Sumber dana $warningSource tidak mencukupi untuk pengeluaran ini.\n\n" +
                                "• Saldo Tersedia: ${currencyFormatter.format(warningAvailable)}\n" +
                                "• Nominal Usulan: ${currencyFormatter.format(warningRequested)}\n\n" +
                                "Silakan periksa kembali alokasi anggaran atau pilih sumber dana lain."
                    )
                },
                confirmButton = {
                    TextButton(onClick = { showBalanceWarningDialog = false }) {
                        Text("Mengerti", fontWeight = FontWeight.Bold)
                    }
                }
            )
        }
    }
}

// Local Context Helper Object for Toast in composable
object LocalContextHolder {
    var context: android.content.Context? = null
}
