package com.example.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.database.AppDatabase
import com.example.data.model.FundSourceDefaults
import com.example.data.model.FundSourceModel
import com.example.data.model.TransactionEntity
import com.example.data.model.UserRole
import com.example.data.repository.BkuSyncRepository
import com.example.data.repository.GoogleSheetsSyncRepository
import com.example.data.repository.SyncState
import com.example.data.repository.TransactionRepository
import com.example.network.GeminiNlpService
import com.example.network.ParsedTransactionResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class PagingQueryParam(
    val fund: String,
    val query: String,
    val limit: Int,
    val offset: Int,
    val secretFunds: Set<String>
)

data class FundSourceBalance(
    val fundSource: String,
    val initialBudget: Double,
    val totalIncome: Double,
    val totalExpense: Double,
    val currentBalance: Double,
    val absorptionRate: Float, // 0.0f to 1.0f
    val isSecret: Boolean = false
)

data class TransactionWithBalance(
    val transaction: TransactionEntity,
    val runningBalance: Double
)

data class BkuReportState(
    val selectedFundSource: String = "BOS Reguler",
    val itemsWithBalance: List<TransactionWithBalance> = emptyList(),
    val totalIncome: Double = 0.0,
    val totalExpense: Double = 0.0,
    val netBalance: Double = 0.0,
    val isLoading: Boolean = false
)

sealed class UiEvent {
    data class ShowToast(val message: String) : UiEvent()
    data class BalanceWarning(val fundSource: String, val currentBalance: Double, val requestedAmount: Double) : UiEvent()
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val repository: TransactionRepository
    private var bkuSyncRepository: GoogleSheetsSyncRepository? = null
    private val nlpService = GeminiNlpService()

    val currentRole = MutableStateFlow(UserRole.BENDAHARA)
    val schoolProfile = MutableStateFlow(com.example.data.model.SchoolProfile())
    val userSession = MutableStateFlow(com.example.data.model.UserAccountSession())


    val selectedFundFilter = MutableStateFlow("Semua")
    val selectedCategoryFilter = MutableStateFlow("")
    val googleSheetsUrl = MutableStateFlow("") // Apps Script Web App URL for Sync
    val spreadsheetDocUrl = MutableStateFlow("") // Direct Google Spreadsheet URL for opening/editing

    val customFundSources = MutableStateFlow<List<FundSourceModel>>(FundSourceDefaults.DEFAULT_FUND_MODELS)

    // Pagination State
    val currentPage = MutableStateFlow(0)
    val pageSize = MutableStateFlow(30)
    val searchQuery = MutableStateFlow("")

    // Selected Fund Source for BKU Report Running Balance calculation
    val reportSelectedFundSource = MutableStateFlow("BOS Reguler")

    // Kunci Peran Perangkat: "ALL" (Bebas/Dual), "BENDAHARA" (Khusus HP Bendahara), "KEPALA_SEKOLAH" (Khusus HP Kepala Sekolah)
    val deviceRoleLock = MutableStateFlow("ALL")

    val isAppUnlocked = MutableStateFlow(false)

    private val _eventFlow = MutableSharedFlow<UiEvent>()
    val eventFlow: SharedFlow<UiEvent> = _eventFlow.asSharedFlow()

    val syncState: StateFlow<SyncState> get() = bkuSyncRepository?.syncState ?: MutableStateFlow<SyncState>(SyncState.Idle).asStateFlow()

    init {
        val database = AppDatabase.getDatabase(application, viewModelScope)
        val dao = database.transactionDao()
        repository = TransactionRepository(dao)

        try {
            bkuSyncRepository = GoogleSheetsSyncRepository(dao)
            val prefs = application.getSharedPreferences("bku_settings", Application.MODE_PRIVATE)
            googleSheetsUrl.value = prefs.getString("google_sheets_url", "") ?: ""
            spreadsheetDocUrl.value = prefs.getString("spreadsheet_doc_url", "") ?: ""

            // Load saved school profile
            val sName = prefs.getString("school_name", "SD Negeri 33/III Air Tenang") ?: "SD Negeri 33/III Air Tenang"
            val sNpsn = prefs.getString("school_npsn", "10103214") ?: "10103214"
            val sAddr = prefs.getString("school_address", "Kec. Air Hangat, Kab. Kerinci, Prov. Jambi") ?: "Kec. Air Hangat, Kab. Kerinci, Prov. Jambi"
            val sKepsek = prefs.getString("school_kepsek", "H. Ahmad S.Pd., M.Pd.") ?: "H. Ahmad S.Pd., M.Pd."
            val sKepsekNip = prefs.getString("school_kepsek_nip", "197203151998031002") ?: "197203151998031002"
            val sBendahara = prefs.getString("school_bendahara", "Siti Rahma S.Pd.") ?: "Siti Rahma S.Pd."
            val sBendaharaNip = prefs.getString("school_bendahara_nip", "198507202010012015") ?: "198507202010012015"

            // Pairing key per sekolah (default BKU-<NPSN>)

            schoolProfile.value = com.example.data.model.SchoolProfile(
                schoolName = sName,
                npsn = sNpsn,
                address = sAddr,
                kepalaSekolahName = sKepsek,
                kepalaSekolahNip = sKepsekNip,
                bendaharaName = sBendahara,
                bendaharaNip = sBendaharaNip
            )

            // Load saved user session
            val savedLock = prefs.getString("device_role_lock", "ALL") ?: "ALL"
            deviceRoleLock.value = savedLock

            val activeRoleStr = prefs.getString("active_role", UserRole.BENDAHARA.name) ?: UserRole.BENDAHARA.name
            val activeRole = if (savedLock == "BENDAHARA") {
                UserRole.BENDAHARA
            } else if (savedLock == "KEPALA_SEKOLAH") {
                UserRole.KEPALA_SEKOLAH
            } else {
                try { UserRole.valueOf(activeRoleStr) } catch (e: Exception) { UserRole.BENDAHARA }
            }
            val userName = prefs.getString("user_name", if (activeRole == UserRole.BENDAHARA) sBendahara else sKepsek) ?: sBendahara
            val bPin = prefs.getString("bendahara_pin", "123456") ?: "123456"
            val kPin = prefs.getString("kepsek_pin", "123456") ?: "123456"

            currentRole.value = activeRole
            userSession.value = com.example.data.model.UserAccountSession(
                userName = userName,
                role = activeRole,
                isLoggedIn = true,
                bendaharaPin = bPin,
                kepsekPin = kPin
            )

            // Load saved custom fund sources with isSecret metadata
            val savedSourcesStr = prefs.getString("custom_fund_sources", null)
            val sourcesList = if (!savedSourcesStr.isNullOrBlank()) {
                savedSourcesStr.split(";;;").mapNotNull { token ->
                    val trimmed = token.trim()
                    if (trimmed.isBlank()) null
                    else if (trimmed.contains(":::")) {
                        val parts = trimmed.split(":::")
                        val name = parts[0].trim()
                        val isSecret = parts.getOrNull(1)?.toBoolean() ?: false
                        FundSourceModel(name = name, isSecret = isSecret)
                    } else {
                        FundSourceModel(name = trimmed, isSecret = false)
                    }
                }
            } else {
                FundSourceDefaults.DEFAULT_FUND_MODELS
            }
            customFundSources.value = sourcesList.ifEmpty { FundSourceDefaults.DEFAULT_FUND_MODELS }

            // Silent background license check ke Server Master Google Sheets
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    com.example.util.LicenseManager.checkLicenseOnline(application, sNpsn)
                } catch (ignored: Exception) {}
            }

            // OTOMATIS PENUH: Background Auto-Sync loop tanpa perlu klik tombol manual
            viewModelScope.launch {
                // Fetch saat aplikasi pertama kali dibuka
                kotlinx.coroutines.delay(1500)
                try {
                    val url = googleSheetsUrl.value.trim()
                    if (url.isNotBlank() && !url.contains("docs.google.com/spreadsheets")) {
                        syncNowSilently()
                    }
                } catch (ignored: Exception) {}

                // Cek data masuk atau perubahan/penghapusan dari Google Sheets setiap 10 detik secara senyap di latar belakang
                while (kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.isActive == true) {
                    kotlinx.coroutines.delay(10000)
                    try {
                        val url = googleSheetsUrl.value.trim()
                        if (url.isNotBlank() && !url.contains("docs.google.com/spreadsheets")) {
                            syncNowSilently()
                        }
                    } catch (ignored: Exception) {}
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("MainViewModel", "Could not initialize Google Sheets sync repository", e)
        }
        
    }

    fun updateSchoolProfile(profile: com.example.data.model.SchoolProfile) {
        schoolProfile.value = profile
        val prefs = getApplication<Application>().getSharedPreferences("bku_settings", Application.MODE_PRIVATE)
        prefs.edit()
            .putString("school_name", profile.schoolName)
            .putString("school_npsn", profile.npsn)
            .putString("school_address", profile.address)
            .putString("school_kepsek", profile.kepalaSekolahName)
            .putString("school_kepsek_nip", profile.kepalaSekolahNip)
            .putString("school_bendahara", profile.bendaharaName)
            .putString("school_bendahara_nip", profile.bendaharaNip)
            .apply()

        // Sync active user name if it was matching default
        if (currentRole.value == UserRole.BENDAHARA) {
            userSession.value = userSession.value.copy(userName = profile.bendaharaName)
        } else if (currentRole.value == UserRole.KEPALA_SEKOLAH) {
            userSession.value = userSession.value.copy(userName = profile.kepalaSekolahName)
        }

        viewModelScope.launch {
            _eventFlow.emit(UiEvent.ShowToast("Profil Identitas ${profile.schoolName} Berhasil Diperbarui!"))
            if (profile.npsn.isNotBlank()) {
                withContext(Dispatchers.IO) {
                    try {
                        com.example.util.LicenseManager.checkLicenseOnline(
                            getApplication(),
                            profile.npsn
                        )
                    } catch (ignored: Exception) {}
                }
            }
        }
    }

    fun loginUserAccount(role: UserRole, name: String, pinInput: String): Boolean {
        val currentSession = userSession.value
        val expectedPin = if (role == UserRole.BENDAHARA) currentSession.bendaharaPin else currentSession.kepsekPin

        if (pinInput != expectedPin && expectedPin.isNotBlank()) {
            viewModelScope.launch {
                _eventFlow.emit(UiEvent.ShowToast("PIN Login Salah! Silakan coba lagi."))
            }
            return false
        }

        currentRole.value = role
        val newSession = currentSession.copy(
            userName = name,
            role = role,
            isLoggedIn = true
        )
        userSession.value = newSession

        val prefs = getApplication<Application>().getSharedPreferences("bku_settings", Application.MODE_PRIVATE)
        prefs.edit()
            .putString("active_role", role.name)
            .putString("user_name", name)
            .apply()

        sanitizeSelectedFiltersForRole(role)

        viewModelScope.launch {
            _eventFlow.emit(UiEvent.ShowToast("Berhasil Login sebagai ${role.label} (${name})"))
        }
        return true
    }

    fun unlockApp(role: UserRole? = null) {
        if (role != null) {
            currentRole.value = role
            val profile = schoolProfile.value
            val name = if (role == UserRole.BENDAHARA) profile.bendaharaName else profile.kepalaSekolahName
            userSession.value = userSession.value.copy(
                userName = name,
                role = role
            )
            val prefs = getApplication<Application>().getSharedPreferences("bku_settings", Application.MODE_PRIVATE)
            prefs.edit()
                .putString("active_role", role.name)
                .putString("user_name", name)
                .apply()
        }
        sanitizeSelectedFiltersForRole(currentRole.value)
        isAppUnlocked.value = true
    }

    fun lockApp() {
        isAppUnlocked.value = false
    }

    fun setDeviceRoleLock(lockMode: String) {
        // "ALL", "BENDAHARA", "KEPALA_SEKOLAH"
        deviceRoleLock.value = lockMode
        val prefs = getApplication<Application>().getSharedPreferences("bku_settings", Application.MODE_PRIVATE)
        prefs.edit().putString("device_role_lock", lockMode).apply()

        if (lockMode == "BENDAHARA") {
            currentRole.value = UserRole.BENDAHARA
            val name = schoolProfile.value.bendaharaName
            userSession.value = userSession.value.copy(role = UserRole.BENDAHARA, userName = name)
            prefs.edit()
                .putString("active_role", UserRole.BENDAHARA.name)
                .putString("user_name", name)
                .apply()
            sanitizeSelectedFiltersForRole(UserRole.BENDAHARA)
        } else if (lockMode == "KEPALA_SEKOLAH") {
            currentRole.value = UserRole.KEPALA_SEKOLAH
            val name = schoolProfile.value.kepalaSekolahName
            userSession.value = userSession.value.copy(role = UserRole.KEPALA_SEKOLAH, userName = name)
            prefs.edit()
                .putString("active_role", UserRole.KEPALA_SEKOLAH.name)
                .putString("user_name", name)
                .apply()
        }

        viewModelScope.launch {
            val label = when (lockMode) {
                "BENDAHARA" -> "Khusus HP Bendahara (Peran Terkunci)"
                "KEPALA_SEKOLAH" -> "Khusus HP Kepala Sekolah (Peran Terkunci)"
                else -> "Mode Terbuka (Dual Role)"
            }
            _eventFlow.emit(UiEvent.ShowToast("Pengaturan Perangkat: $label"))
        }
    }

    private fun sanitizeSelectedFiltersForRole(role: UserRole) {
        if (role != UserRole.KEPALA_SEKOLAH) {
            val secretNames = customFundSources.value.filter { it.isSecret }.map { it.name }.toSet()
            if (selectedFundFilter.value in secretNames) {
                selectedFundFilter.value = "Semua"
            }
            if (reportSelectedFundSource.value in secretNames) {
                val firstPublic = customFundSources.value.firstOrNull { !it.isSecret }?.name ?: "BOS Reguler"
                reportSelectedFundSource.value = firstPublic
            }
        }
    }

    private fun isSecretFundSource(fundSource: String): Boolean {
        return customFundSources.value.any { it.isSecret && it.name.equals(fundSource.trim(), ignoreCase = true) }
    }

    fun updatePin(role: UserRole, newPin: String) {
        val prefs = getApplication<Application>().getSharedPreferences("bku_settings", Application.MODE_PRIVATE)
        if (role == UserRole.BENDAHARA) {
            userSession.value = userSession.value.copy(bendaharaPin = newPin)
            prefs.edit().putString("bendahara_pin", newPin).apply()
        } else {
            userSession.value = userSession.value.copy(kepsekPin = newPin)
            prefs.edit().putString("kepsek_pin", newPin).apply()
        }
        viewModelScope.launch {
            _eventFlow.emit(UiEvent.ShowToast("PIN Login ${role.label} Berhasil Diubah!"))
        }
    }

    fun saveGoogleSheetsUrl(appsScriptUrl: String, spreadsheetUrl: String = "") {
        googleSheetsUrl.value = appsScriptUrl.trim()
        if (spreadsheetUrl.isNotBlank() || spreadsheetDocUrl.value.isBlank()) {
            spreadsheetDocUrl.value = spreadsheetUrl.trim()
        }
        val prefs = getApplication<Application>().getSharedPreferences("bku_settings", Application.MODE_PRIVATE)
        prefs.edit()
            .putString("google_sheets_url", appsScriptUrl.trim())
            .putString("spreadsheet_doc_url", spreadsheetDocUrl.value.trim())
            .apply()
        viewModelScope.launch {
            _eventFlow.emit(UiEvent.ShowToast("Pengaturan URL berhasil disimpan"))
            if (appsScriptUrl.trim().isNotBlank()) {
                val currentList = repository.allTransactions.first()
                if (currentList.isEmpty()) {
                    // Jika data lokal di HP ini masih kosong (misal HP Bendahara baru pasang),
                    // otomatis TARIK data dari Google Sheets agar tidak menimpa data yang sudah dibuat Kepala Sekolah!
                    fetchFromGoogleSheets()
                } else {
                    syncAllToGoogleSheets()
                }
            }
        }
    }

    fun manualSync() {
        val sheetsUrl = googleSheetsUrl.value.trim()
        if (sheetsUrl.isNotBlank() && !sheetsUrl.contains("docs.google.com/spreadsheets")) {
            syncAllToGoogleSheets()
        } else {
            viewModelScope.launch {
                _eventFlow.emit(UiEvent.ShowToast("Silakan atur URL Google Sheets terlebih dahulu di menu pengaturan."))
            }
        }
    }

    private fun triggerAutoSyncIfConfigured() {
        // 2. Google Sheets sync (jika URL dikonfigurasi)
        val url = googleSheetsUrl.value.trim()
        val useGoogleSheets = url.isNotBlank() && !url.contains("docs.google.com/spreadsheets")

        if (!useGoogleSheets) {
            viewModelScope.launch {
                try {
                            } catch (ignored: Exception) {}
            }
        }
        if (url.isNotBlank() && !url.contains("docs.google.com/spreadsheets")) {
            viewModelScope.launch {
                try {
                    val freshList = repository.allTransactions.first()
                    val secretSources = customFundSources.value.filter { it.isSecret }.map { it.name }.toSet()
                    val nonSecretList = freshList.filter { it.fundSource !in secretSources }
                    val nonSecretFundNames = customFundSources.value.filter { !it.isSecret }.map { it.name }
                    bkuSyncRepository?.syncToGoogleSheets(url, nonSecretList, nonSecretFundNames)
                } catch (e: Exception) {
                    android.util.Log.e("MainViewModel", "Auto sync background error", e)
                }
            }
        }
    }

    private fun saveFundSourcesToPrefs(models: List<FundSourceModel>) {
        val prefs = getApplication<Application>().getSharedPreferences("bku_settings", Application.MODE_PRIVATE)
        val serialized = models.joinToString(";;;") { "${it.name}:::${it.isSecret}" }
        prefs.edit().putString("custom_fund_sources", serialized).apply()
    }

    val allTransactions: StateFlow<List<TransactionEntity>> = repository.allTransactions
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val pendingApprovalTransactions: StateFlow<List<TransactionEntity>> = kotlinx.coroutines.flow.combine(
        repository.getPendingApprovalTransactions(),
        customFundSources,
        currentRole
    ) { pendingList, sources, role ->
        if (role == UserRole.KEPALA_SEKOLAH) {
            pendingList
        } else {
            val secretFundNames = sources.filter { it.isSecret }.map { it.name }.toSet()
            pendingList.filter { it.fundSource !in secretFundNames }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    // Secret fund names visible only to Kepala Sekolah
    val secretFundNames: StateFlow<Set<String>> = kotlinx.coroutines.flow.combine(customFundSources, currentRole) { sources, role ->
        if (role == UserRole.KEPALA_SEKOLAH) {
            sources.filter { it.isSecret }.map { it.name }.toSet()
        } else {
            emptySet()
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptySet()
    )

    // Filtered fund sources according to current role (Bendahara cannot see secret funds)
    val visibleFundSources: StateFlow<List<String>> = kotlinx.coroutines.flow.combine(customFundSources, currentRole) { sources, role ->
        if (role == UserRole.KEPALA_SEKOLAH) {
            sources.map { it.name }
        } else {
            sources.filter { !it.isSecret }.map { it.name }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    // Filtered transactions according to current role (Bendahara cannot see transactions from secret funds)
    val visibleTransactions: StateFlow<List<TransactionEntity>> = kotlinx.coroutines.flow.combine(allTransactions, customFundSources, currentRole) { txs, sources, role ->
        if (role == UserRole.KEPALA_SEKOLAH) {
            txs
        } else {
            val secretFundNames = sources.filter { it.isSecret }.map { it.name }.toSet()
            txs.filter { it.fundSource !in secretFundNames }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    // Paged Transactions Flow (Excludes secret funds at SQL level for non-Kepsek so pagination limit stays accurate)
    @OptIn(ExperimentalCoroutinesApi::class)
    val pagedTransactions: StateFlow<List<TransactionEntity>> = kotlinx.coroutines.flow.combine(
        selectedFundFilter,
        searchQuery,
        currentPage,
        pageSize,
        kotlinx.coroutines.flow.combine(currentRole, customFundSources) { role, sources ->
            if (role == UserRole.KEPALA_SEKOLAH) emptySet()
            else sources.filter { it.isSecret }.map { it.name }.toSet()
        }
    ) { fund, query, page, size, secretFunds ->
        val totalLimit = (page + 1) * size
        val effectiveFund = if (fund.isBlank() || fund.equals("Semua", ignoreCase = true) || fund.equals("Semua Kas", ignoreCase = true)) "" else fund
        PagingQueryParam(
            fund = effectiveFund,
            query = query.trim(),
            limit = totalLimit,
            offset = 0,
            secretFunds = secretFunds
        )
    }.flatMapLatest { param ->
        val excludedList = param.secretFunds.toList()
        repository.getTransactionsPaged(
            fundSource = param.fund,
            searchQuery = param.query,
            limit = param.limit,
            offset = param.offset,
            hasExcluded = if (excludedList.isNotEmpty()) 1 else 0,
            excludedFunds = if (excludedList.isNotEmpty()) excludedList else listOf("")
        )
    }.flowOn(Dispatchers.Default)
    .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    // Running Balance (Saldo Kas BKU) Calculated on Dispatchers.Default to prevent UI freeze on large datasets
    val bkuReportState: StateFlow<BkuReportState> = kotlinx.coroutines.flow.combine(
        allTransactions,
        reportSelectedFundSource,
        customFundSources,
        currentRole
    ) { txs, selectedFund, sources, role ->
        // Return raw data to process on Default dispatcher
        listOf(txs, selectedFund, sources, role)
    }.map { params ->
        withContext(Dispatchers.Default) {
            @Suppress("UNCHECKED_CAST")
            val txs = params[0] as List<TransactionEntity>
            val selectedFund = params[1] as String
            @Suppress("UNCHECKED_CAST")
            val sources = params[2] as List<FundSourceModel>
            val role = params[3] as UserRole

            val secretFundNames = sources.filter { it.isSecret }.map { it.name }.toSet()
            if (role != UserRole.KEPALA_SEKOLAH && selectedFund in secretFundNames) {
                return@withContext BkuReportState(selectedFundSource = selectedFund)
            }

            val filteredList = txs.filter { tx ->
                tx.fundSource == selectedFund && tx.approvalStatus != "DITOLAK"
            }.sortedBy { it.date }

            var runningBalance = 0.0
            val itemsWithBal = ArrayList<TransactionWithBalance>(filteredList.size)
            var totalInc = 0.0
            var totalExp = 0.0

            for (tx in filteredList) {
                if (tx.type == "PEMASUKAN") {
                    runningBalance += tx.amount
                    totalInc += tx.amount
                } else {
                    runningBalance -= tx.amount
                    totalExp += tx.amount
                }
                itemsWithBal.add(TransactionWithBalance(tx, runningBalance))
            }

            BkuReportState(
                selectedFundSource = selectedFund,
                itemsWithBalance = itemsWithBal,
                totalIncome = totalInc,
                totalExpense = totalExp,
                netBalance = totalInc - totalExp,
                isLoading = false
            )
        }
    }.flowOn(Dispatchers.Default)
    .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = BkuReportState()
    )

    fun setReportFundSource(fundSource: String) {
        reportSelectedFundSource.value = fundSource
    }

    fun setPage(page: Int) {
        if (page >= 0) {
            currentPage.value = page
        }
    }

    fun nextPage() {
        currentPage.value = currentPage.value + 1
    }

    fun previousPage() {
        if (currentPage.value > 0) {
            currentPage.value = currentPage.value - 1
        }
    }

    fun setSearchQuery(query: String) {
        searchQuery.value = query
        currentPage.value = 0 // Reset to first page on search
    }

    fun setSelectedFundFilter(fund: String) {
        selectedFundFilter.value = fund
        currentPage.value = 0 // Reset to first page on fund change
    }

    val fundBalances: StateFlow<List<FundSourceBalance>> = kotlinx.coroutines.flow.combine(allTransactions, customFundSources, currentRole) { transactions, sources, role ->
        val relevantSources = if (role == UserRole.KEPALA_SEKOLAH) sources else sources.filter { !it.isSecret }
        relevantSources.map { sourceModel ->
            val source = sourceModel.name
            val sourceTxs = transactions.filter { it.fundSource == source && it.approvalStatus != "DITOLAK" }
            val initialAlloc = FundSourceDefaults.INITIAL_BUDGETS[source] ?: 0.0
            val totalIncome = sourceTxs.filter { it.type == "PEMASUKAN" }.sumOf { it.amount }
            val totalExpense = sourceTxs.filter { it.type == "PENGELUARAN" }.sumOf { it.amount }
            
            val totalAvailable = initialAlloc + totalIncome
            val balance = totalAvailable - totalExpense
            val rate = if (totalAvailable > 0) (totalExpense / totalAvailable).toFloat().coerceIn(0f, 1f) else 0f

            FundSourceBalance(
                fundSource = source,
                initialBudget = initialAlloc,
                totalIncome = totalIncome,
                totalExpense = totalExpense,
                currentBalance = balance,
                absorptionRate = rate,
                isSecret = sourceModel.isSecret
            )
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    fun updateFundSources(newSources: List<FundSourceModel>) {
        val rawClean = newSources.filter { it.name.isNotBlank() }
        if (rawClean.isEmpty()) return

        val finalSources = if (currentRole.value == UserRole.KEPALA_SEKOLAH) {
            rawClean
        } else {
            // Bendahara tidak boleh melihat, menghapus, atau mengubah status Pos Rahasia Kepala Sekolah
            val existingSecrets = customFundSources.value.filter { it.isSecret }
            val existingSecretNames = existingSecrets.map { it.name.lowercase() }.toSet()
            val sanitizedPublic = rawClean
                .filter { it.name.trim().lowercase() !in existingSecretNames }
                .map { it.copy(isSecret = false) }
            sanitizedPublic + existingSecrets
        }

        customFundSources.value = finalSources
        saveFundSourcesToPrefs(finalSources)
        sanitizeSelectedFiltersForRole(currentRole.value)

        val nonSecretNames = finalSources.filter { !it.isSecret }.map { it.name }
        val url = googleSheetsUrl.value
        viewModelScope.launch {
            _eventFlow.emit(UiEvent.ShowToast("Daftar Pos Sumber Dana berhasil disimpan"))
            if (url.isNotBlank() && nonSecretNames.isNotEmpty()) {
                val repo = bkuSyncRepository as? GoogleSheetsSyncRepository
                repo?.syncFundSources(url, nonSecretNames)
            }
        }
    }

    fun syncFundSourcesFromSheets(fetchedSources: List<String>) {
        if (fetchedSources.isEmpty()) return
        val fetchedSet = fetchedSources.map { it.trim() }.filter { it.isNotBlank() }.toSet()
        val current = customFundSources.value

        // Simpan sumber dana rahasia milik Kepala Sekolah agar tidak terhapus atau tertimpa statusnya
        val secretFunds = current.filter { it.isSecret }
        val secretNamesLower = secretFunds.map { it.name.trim().lowercase() }.toSet()

        // Pos dana non-rahasia: hanya pertahankan yang masih aktif di Google Sheets
        val updatedList = mutableListOf<FundSourceModel>()
        val addedNamesLower = mutableSetOf<String>()

        current.filter { !it.isSecret }.forEach { model ->
            if (fetchedSet.contains(model.name)) {
                updatedList.add(model)
                addedNamesLower.add(model.name.trim().lowercase())
            }
        }

        // Tambahkan jika ada pos dana baru dari Google Sheets (abaikan jika namanya sama dengan pos rahasia Kepsek)
        fetchedSources.forEach { src ->
            val clean = src.trim()
            val cleanLower = clean.lowercase()
            if (clean.isNotBlank() && !addedNamesLower.contains(cleanLower) && !secretNamesLower.contains(cleanLower)) {
                updatedList.add(FundSourceModel(name = clean, isSecret = false))
                addedNamesLower.add(cleanLower)
            }
        }

        // Pastikan pos rahasia tetap utuh dan bertanda isSecret = true
        secretFunds.forEach { sf ->
            if (!updatedList.any { it.name.equals(sf.name, ignoreCase = true) }) {
                updatedList.add(sf)
            }
        }

        val deletedNonSecretFunds = current.filter { !it.isSecret && !fetchedSet.contains(it.name) }.map { it.name }

        customFundSources.value = updatedList
        saveFundSourcesToPrefs(updatedList)

        // Jika ada Judul Kas yang dihapus di Google Sheets, hapus semua transaksi lokal yang terkait
        if (deletedNonSecretFunds.isNotEmpty()) {
            viewModelScope.launch {
                val allLocal = repository.allTransactions.first()
                val txsToDelete = allLocal.filter { it.fundSource in deletedNonSecretFunds }
                txsToDelete.forEach { tx ->
                    repository.deleteTransaction(tx)
                }
            }
        }
    }

    fun mergeCustomFundSources(newSources: List<String>) {
        syncFundSourcesFromSheets(newSources)
    }

    fun renameFundSource(oldName: String, newName: String) {
        val cleanNew = newName.trim()
        if (cleanNew.isBlank() || oldName == cleanNew) return
        val current = customFundSources.value.toMutableList()
        val index = current.indexOfFirst { it.name == oldName }
        if (index != -1) {
            val oldModel = current[index]
            current[index] = oldModel.copy(name = cleanNew)
            customFundSources.value = current
            saveFundSourcesToPrefs(current)

            val url = googleSheetsUrl.value
            viewModelScope.launch {
                val txsToUpdate = allTransactions.value.filter { it.fundSource == oldName }
                txsToUpdate.forEach { tx ->
                    repository.updateTransaction(tx.copy(fundSource = cleanNew))
                }
                _eventFlow.emit(UiEvent.ShowToast("Pos Dana '$oldName' diubah menjadi '$cleanNew' (${txsToUpdate.size} transaksi diperbarui)"))
                if (url.isNotBlank() && !oldModel.isSecret) {
                    val repo = bkuSyncRepository as? GoogleSheetsSyncRepository
                    val nonSecretNames = current.filter { !it.isSecret }.map { it.name }
                    repo?.syncFundSources(url, nonSecretNames)
                }
            }
        }
    }

    fun switchRole(role: UserRole) {
        currentRole.value = role
        val profile = schoolProfile.value
        val name = if (role == UserRole.BENDAHARA) profile.bendaharaName else profile.kepalaSekolahName
        userSession.value = userSession.value.copy(
            userName = name,
            role = role
        )
        val prefs = getApplication<Application>().getSharedPreferences("bku_settings", Application.MODE_PRIVATE)
        prefs.edit()
            .putString("active_role", role.name)
            .putString("user_name", name)
            .apply()
        sanitizeSelectedFiltersForRole(role)
        viewModelScope.launch {
            _eventFlow.emit(UiEvent.ShowToast("Berpindah peran sebagai ${role.label}"))
        }
    }

    fun submitTransaction(
        title: String,
        amount: Double,
        type: String,
        fundSource: String,
        category: String,
        volume: Double = 1.0,
        unitName: String = "buah",
        unitPrice: Double = 0.0,
        notes: String,
        receiptUri: String?,
        date: Long = System.currentTimeMillis()
    ) {
        viewModelScope.launch {
            if (currentRole.value != UserRole.KEPALA_SEKOLAH && isSecretFundSource(fundSource)) {
                _eventFlow.emit(UiEvent.ShowToast("🔒 Akses Ditolak: Pos Sumber Dana Rahasia hanya dapat diakses oleh Kepala Sekolah!"))
                return@launch
            }
            if (amount <= 0) {
                _eventFlow.emit(UiEvent.ShowToast("Nominal transaksi harus lebih besar dari 0"))
                return@launch
            }

            // Pengeluaran kas oleh Bendahara membutuhkan verifikasi & persetujuan Kepala Sekolah
            val requiresApproval = (type == "PENGELUARAN") && currentRole.value == UserRole.BENDAHARA
            val approvalStatus = if (requiresApproval) "PENDING_APPROVAL" else "VERIFIED"

            val activeUserName = userSession.value.userName.trim()
            val roleLabel = when (currentRole.value) {
                UserRole.BENDAHARA -> {
                    if (activeUserName.isNotBlank() && !activeUserName.equals("Bendahara", ignoreCase = true)) {
                        "Bendahara ($activeUserName)"
                    } else {
                        "Bendahara"
                    }
                }
                UserRole.KEPALA_SEKOLAH -> {
                    if (activeUserName.isNotBlank() && !activeUserName.equals("Kepala Sekolah", ignoreCase = true)) {
                        "Kepala Sekolah ($activeUserName)"
                    } else {
                        "Kepala Sekolah"
                    }
                }
            }

            val rawUnit = unitName.trim()
            val isRupiahOrNumeric = rawUnit.startsWith("Rp", ignoreCase = true) || rawUnit.matches(Regex("^[0-9.,\\s]+$"))
            val effectiveUnit = if (isRupiahOrNumeric || rawUnit.isBlank()) {
                if (type == "PEMASUKAN") "transaksi" else "buah"
            } else {
                rawUnit
            }
            var effectivePrice = unitPrice
            if (isRupiahOrNumeric && effectivePrice <= 0.0) {
                val extracted = rawUnit.replace("[^0-9.]".toRegex(), "").toDoubleOrNull() ?: 0.0
                if (extracted > 0.0) effectivePrice = extracted
            }
            if (effectivePrice <= 0.0) {
                val vol = if (volume > 0.0) volume else 1.0
                effectivePrice = amount / vol
            }

            val newTx = TransactionEntity(
                title = title.ifBlank { "Transaksi Kas" },
                amount = amount,
                type = type,
                fundSource = fundSource,
                category = category,
                volume = volume,
                unitName = effectiveUnit,
                unitPrice = effectivePrice,
                date = date,
                notes = notes,
                receiptUri = receiptUri,
                approvalStatus = approvalStatus,
                recordedByRole = roleLabel
            )

            val insertedId = repository.insertTransaction(newTx)

            // Trigger system notification if fund source is NOT secret
            val isFundSecret = customFundSources.value.firstOrNull { it.name.equals(fundSource, ignoreCase = true) }?.isSecret ?: false
            if (!isFundSecret) {
                com.example.util.AppNotificationHelper.showTransactionNotification(
                    context = getApplication(),
                    type = type,
                    title = title.ifBlank { "Transaksi Kas" },
                    amount = amount,
                    fundSource = fundSource,
                    recordedBy = roleLabel
                )
            }

            val successMsg = if (requiresApproval) {
                "Pengeluaran kas dicatat! Menunggu verifikasi & persetujuan Kepala Sekolah."
            } else {
                "Transaksi kas berhasil dicatat & disinkronkan!"
            }
            _eventFlow.emit(UiEvent.ShowToast(successMsg))

            // Trigger background auto sync to Google Sheets
            triggerAutoSyncIfConfigured()
        }
    }

    fun approveTransaction(transactionId: Int) {
        if (currentRole.value != UserRole.KEPALA_SEKOLAH) {
            viewModelScope.launch {
                _eventFlow.emit(UiEvent.ShowToast("🔒 Akses Ditolak: Hanya Kepala Sekolah yang berwenang menyetujui transaksi!"))
            }
            return
        }
        viewModelScope.launch {
            repository.updateApprovalStatus(transactionId, "VERIFIED")
            _eventFlow.emit(UiEvent.ShowToast("Transaksi berhasil diverifikasi & disetujui oleh Kepala Sekolah!"))
            triggerAutoSyncIfConfigured()
        }
    }

    fun rejectTransaction(transactionId: Int) {
        if (currentRole.value != UserRole.KEPALA_SEKOLAH) {
            viewModelScope.launch {
                _eventFlow.emit(UiEvent.ShowToast("🔒 Akses Ditolak: Hanya Kepala Sekolah yang berwenang menolak transaksi!"))
            }
            return
        }
        viewModelScope.launch {
            repository.updateApprovalStatus(transactionId, "DITOLAK")
            _eventFlow.emit(UiEvent.ShowToast("Transaksi telah ditolak oleh Kepala Sekolah"))
            triggerAutoSyncIfConfigured()
        }
    }

    fun updateTransaction(transaction: TransactionEntity) {
        viewModelScope.launch {
            if (currentRole.value != UserRole.KEPALA_SEKOLAH && isSecretFundSource(transaction.fundSource)) {
                _eventFlow.emit(UiEvent.ShowToast("🔒 Akses Ditolak: Pos Sumber Dana Rahasia hanya dapat dikelola oleh Kepala Sekolah!"))
                return@launch
            }
            val rawUnit = transaction.unitName.trim()
            val isRupiahOrNumeric = rawUnit.startsWith("Rp", ignoreCase = true) || rawUnit.matches(Regex("^[0-9.,\\s]+$"))
            val effectiveUnit = if (isRupiahOrNumeric || rawUnit.isBlank()) {
                if (transaction.type == "PEMASUKAN") "transaksi" else "buah"
            } else {
                rawUnit
            }
            var effectivePrice = transaction.unitPrice
            if (isRupiahOrNumeric && effectivePrice <= 0.0) {
                val extracted = rawUnit.replace("[^0-9.]".toRegex(), "").toDoubleOrNull() ?: 0.0
                if (extracted > 0.0) effectivePrice = extracted
            }
            if (effectivePrice <= 0.0) {
                val vol = if (transaction.volume > 0.0) transaction.volume else 1.0
                effectivePrice = transaction.amount / vol
            }
            val sanitizedTx = transaction.copy(
                unitName = effectiveUnit,
                unitPrice = effectivePrice
            )

            repository.updateTransaction(sanitizedTx)
            _eventFlow.emit(UiEvent.ShowToast("Transaksi berhasil diperbarui"))
            triggerAutoSyncIfConfigured()
        }
    }

    fun syncNowSilently() {
        viewModelScope.launch {
            try {
                val url = googleSheetsUrl.value.trim()
                if (url.isNotBlank() && !url.contains("docs.google.com/spreadsheets")) {
                    val repo = bkuSyncRepository as? GoogleSheetsSyncRepository
                    val secretSources = customFundSources.value.filter { it.isSecret }.map { it.name }.toSet()
                    val fetchResult = repo?.fetchDetailedFromGoogleSheets(url, secretSources)
                    val sources = fetchResult?.getOrNull()?.fundSources ?: emptyList()
                    if (sources.isNotEmpty()) {
                        syncFundSourcesFromSheets(sources)
                    }
                }
            } catch (ignored: Exception) {}
        }
    }

    fun deleteTransaction(transaction: TransactionEntity) {
        viewModelScope.launch {
            if (currentRole.value != UserRole.KEPALA_SEKOLAH && isSecretFundSource(transaction.fundSource)) {
                _eventFlow.emit(UiEvent.ShowToast("🔒 Akses Ditolak: Pos Sumber Dana Rahasia hanya dapat dihapus oleh Kepala Sekolah!"))
                return@launch
            }
            repository.deleteTransaction(transaction)
            _eventFlow.emit(UiEvent.ShowToast("Transaksi berhasil dihapus"))
            triggerAutoSyncIfConfigured()
        }
    }

    fun deleteAllData() {
        viewModelScope.launch {
            if (currentRole.value == UserRole.KEPALA_SEKOLAH) {
                repository.deleteAllTransactions()
                _eventFlow.emit(UiEvent.ShowToast("Semua data transaksi & saldo berhasil dibersihkan (Rp 0)!"))
            } else {
                val secretNames = customFundSources.value.filter { it.isSecret }.map { it.name }
                repository.deleteNonSecretTransactions(secretNames)
                _eventFlow.emit(UiEvent.ShowToast("Semua data transaksi kas publik berhasil dibersihkan (Rp 0)!"))
            }
            triggerAutoSyncIfConfigured()
        }
    }

    fun exportDatabaseToJson(context: android.content.Context, shareImmediately: Boolean = true) {
        viewModelScope.launch {
            _eventFlow.emit(UiEvent.ShowToast("Mengekspor database Room ke file JSON..."))
            try {
                // Ambil semua transaksi langsung dari Room DAO secara sinkron di background IO
                val rawTxs = withContext(Dispatchers.IO) {
                    repository.getAllTransactionsSync()
                }
                val isKepsek = currentRole.value == UserRole.KEPALA_SEKOLAH
                val secretNames = customFundSources.value.filter { it.isSecret }.map { it.name }.toSet()
                val allTxs = if (isKepsek) rawTxs else rawTxs.filter { it.fundSource !in secretNames }
                val sources = if (isKepsek) customFundSources.value else customFundSources.value.filter { !it.isSecret }
                val profile = schoolProfile.value

                val totalInc = allTxs.filter { it.type == "PEMASUKAN" }.sumOf { it.amount }
                val totalExp = allTxs.filter { it.type == "PENGELUARAN" }.sumOf { it.amount }
                val balance = totalInc - totalExp

                val dateFormat = SimpleDateFormat("dd MMMM yyyy HH:mm:ss", Locale("id", "ID"))
                val summary = com.example.data.model.BackupSummary(
                    totalTransactions = allTxs.size,
                    totalIncome = totalInc,
                    totalExpense = totalExp,
                    balance = balance,
                    exportDateFormatted = dateFormat.format(Date())
                )

                val backupData = com.example.data.model.AppBackupData(
                    version = 2,
                    timestamp = System.currentTimeMillis(),
                    appVersion = "7.1",
                    schoolProfile = profile,
                    transactions = allTxs,
                    customFundSources = sources,
                    summary = summary
                )

                val result = BackupRestoreHelper.exportDatabaseToJsonFile(context, backupData, shareImmediately)
                if (result.isSuccess) {
                    val file = result.getOrNull()
                    _eventFlow.emit(UiEvent.ShowToast("Berhasil ekspor JSON ke Folder Download:\n${file?.name}"))
                } else {
                    _eventFlow.emit(UiEvent.ShowToast("Gagal ekspor JSON: ${result.exceptionOrNull()?.localizedMessage}"))
                }
            } catch (e: Exception) {
                _eventFlow.emit(UiEvent.ShowToast("Error ekspor JSON: ${e.localizedMessage}"))
            }
        }
    }

    fun backupData(context: android.content.Context, uri: android.net.Uri) {
        viewModelScope.launch {
            _eventFlow.emit(UiEvent.ShowToast("Memulai pencadangan data..."))
            try {
                val rawTxs = withContext(Dispatchers.IO) {
                    repository.getAllTransactionsSync()
                }
                val isKepsek = currentRole.value == UserRole.KEPALA_SEKOLAH
                val secretNames = customFundSources.value.filter { it.isSecret }.map { it.name }.toSet()
                val allTxs = if (isKepsek) rawTxs else rawTxs.filter { it.fundSource !in secretNames }
                val sources = if (isKepsek) customFundSources.value else customFundSources.value.filter { !it.isSecret }
                val profile = schoolProfile.value

                val totalInc = allTxs.filter { it.type == "PEMASUKAN" }.sumOf { it.amount }
                val totalExp = allTxs.filter { it.type == "PENGELUARAN" }.sumOf { it.amount }
                val balance = totalInc - totalExp

                val dateFormat = SimpleDateFormat("dd MMMM yyyy HH:mm:ss", Locale("id", "ID"))
                val summary = com.example.data.model.BackupSummary(
                    totalTransactions = allTxs.size,
                    totalIncome = totalInc,
                    totalExpense = totalExp,
                    balance = balance,
                    exportDateFormatted = dateFormat.format(Date())
                )

                val backupData = com.example.data.model.AppBackupData(
                    version = 2,
                    timestamp = System.currentTimeMillis(),
                    appVersion = "7.1",
                    schoolProfile = profile,
                    transactions = allTxs,
                    customFundSources = sources,
                    summary = summary
                )
                val success = BackupRestoreHelper.backupDataToUri(context, uri, backupData)
                if (success) {
                    _eventFlow.emit(UiEvent.ShowToast("Pencadangan Berhasil Disimpan ke File JSON!"))
                } else {
                    _eventFlow.emit(UiEvent.ShowToast("Gagal melakukan pencadangan data."))
                }
            } catch (e: Exception) {
                _eventFlow.emit(UiEvent.ShowToast("Gagal pencadangan: ${e.localizedMessage}"))
            }
        }
    }

    fun restoreData(context: android.content.Context, uri: android.net.Uri) {
        viewModelScope.launch {
            _eventFlow.emit(UiEvent.ShowToast("Membaca file cadangan JSON..."))
            val backupData = BackupRestoreHelper.restoreDataFromUri(context, uri)
            if (backupData != null) {
                // Update profile
                updateSchoolProfile(backupData.schoolProfile)
                
                // Pulihkan pos sumber dana jika tersedia
                if (backupData.customFundSources.isNotEmpty()) {
                    updateFundSources(backupData.customFundSources)
                }

                // Hapus transaksi saat ini dan masukkan data yang dipulihkan
                repository.deleteAllTransactions()
                backupData.transactions.forEach { t ->
                    val newT = t.copy(id = 0)
                    repository.insertTransaction(newT)
                }
                
                _eventFlow.emit(UiEvent.ShowToast("Restorasi Berhasil! ${backupData.transactions.size} transaksi dipulihkan."))
                triggerAutoSyncIfConfigured()
            } else {
                _eventFlow.emit(UiEvent.ShowToast("Gagal memulihkan data. File JSON tidak valid atau rusak."))
            }
        }
    }

    fun exportToCsv(context: android.content.Context, selectedFundSource: String? = null) {
        viewModelScope.launch {
            val all = withContext(Dispatchers.IO) {
                repository.getAllTransactionsSync()
            }
            val secretSources = customFundSources.value.filter { it.isSecret }.map { it.name }.toSet()

            // Jika pos dana yang dipilih adalah rahasia, pastikan hanya Kepsek yang bisa ekspor
            if (selectedFundSource != null && selectedFundSource in secretSources && currentRole.value != UserRole.KEPALA_SEKOLAH) {
                _eventFlow.emit(UiEvent.ShowToast("🔒 Akses Ditolak: Pos Sumber Dana Rahasia hanya dapat diekspor oleh Kepala Sekolah!"))
                return@launch
            }

            val filteredList = if (selectedFundSource != null) {
                all.filter { it.fundSource == selectedFundSource }
            } else {
                if (currentRole.value == UserRole.KEPALA_SEKOLAH) all else all.filter { it.fundSource !in secretSources }
            }

            val result = bkuSyncRepository?.exportToCsv(context, filteredList)
            if (result?.isFailure == true) {
                _eventFlow.emit(UiEvent.ShowToast("Gagal ekspor CSV: ${result.exceptionOrNull()?.localizedMessage}"))
            } else if (result?.isSuccess == true) {
                val label = selectedFundSource?.let { " untuk pos $it" } ?: ""
                _eventFlow.emit(UiEvent.ShowToast("Berhasil ekspor CSV BKU$label ke Memori HP"))
            }
        }
    }

    fun syncAllToGoogleSheets() {
        viewModelScope.launch {
            val url = googleSheetsUrl.value.trim()
            if (url.isBlank()) {
                _eventFlow.emit(UiEvent.ShowToast("Silakan masukkan URL Google Apps Script Web App terlebih dahulu."))
                return@launch
            }
            if (url.contains("docs.google.com/spreadsheets")) {
                _eventFlow.emit(UiEvent.ShowToast("⚠️ Gunakan URL Web App (script.google.com/.../exec), bukan URL Spreadsheet!"))
                return@launch
            }

            val repo = bkuSyncRepository as? GoogleSheetsSyncRepository
            val secretSources = customFundSources.value.filter { it.isSecret }.map { it.name }.toSet()

            // Langkah 1: Tarik data terbaru dari Google Sheets terlebih dahulu agar pengeluaran atau penghapusan dari Google Sheets atau perangkat lain diproses
            val fetchResult = repo?.fetchDetailedFromGoogleSheets(url, secretSources)
            val fetchedSources = fetchResult?.getOrNull()?.fundSources ?: emptyList()
            if (fetchedSources.isNotEmpty()) {
                syncFundSourcesFromSheets(fetchedSources)
            }

            // Langkah 2: Ambil semua transaksi lokal terbaru (sudah ter-merge dan tersinkronisasi dengan Google Sheets)
            val all = repository.allTransactions.first()
            val nonSecretTransactions = all.filter { it.fundSource !in secretSources }
            val nonSecretFundNames = customFundSources.value.filter { !it.isSecret }.map { it.name }

            if (nonSecretTransactions.isNotEmpty()) {
                val result = repo?.syncToGoogleSheets(url, nonSecretTransactions, nonSecretFundNames) ?: bkuSyncRepository?.syncToGoogleSheets(url, nonSecretTransactions)
                if (result?.isSuccess == true) {
                    _eventFlow.emit(UiEvent.ShowToast("Sinkronisasi berhasil! ${nonSecretTransactions.size} transaksi terhubung dengan Google Sheets."))
                } else if (result?.isFailure == true) {
                    _eventFlow.emit(UiEvent.ShowToast("Gagal Sync Google Sheets: ${result.exceptionOrNull()?.localizedMessage}"))
                }
            } else {
                val result = repo?.syncToGoogleSheets(url, emptyList(), nonSecretFundNames)
                _eventFlow.emit(UiEvent.ShowToast("Sinkronisasi selesai. Seluruh transaksi kas publik bersih di HP dan Google Sheets."))
            }
        }
    }

    fun syncRkasToGoogleSheets(rkasItems: List<com.example.data.model.RkasItem>) {
        viewModelScope.launch {
            val url = googleSheetsUrl.value
            if (url.isBlank()) {
                _eventFlow.emit(UiEvent.ShowToast("Silakan atur URL Google Sheets Web App di menu Laporan/Dashboard terlebih dahulu."))
                return@launch
            }
            val secretSources = customFundSources.value.filter { it.isSecret }.map { it.name }.toSet()
            // Filter out secret fund RKAS items from syncing to Google Sheets
            val nonSecretRkas = rkasItems.filter { it.fundSource !in secretSources }
            val nonSecretFundNames = customFundSources.value.filter { !it.isSecret }.map { it.name }

            val repo = bkuSyncRepository as? GoogleSheetsSyncRepository
            val result = repo?.syncRkasToGoogleSheets(url, nonSecretRkas, nonSecretFundNames)
            if (result?.isSuccess == true) {
                _eventFlow.emit(UiEvent.ShowToast("Berhasil ekspor ${result.getOrNull()} item RKAS ke Tab masing-masing Sumber Dana di Google Sheets!"))
            } else if (result?.isFailure == true) {
                _eventFlow.emit(UiEvent.ShowToast("Gagal Sync RKAS: ${result.exceptionOrNull()?.localizedMessage}"))
            }
        }
    }

    fun fetchRkasFromGoogleSheets(onSuccess: (List<com.example.data.model.RkasItem>) -> Unit) {
        viewModelScope.launch {
            val url = googleSheetsUrl.value
            if (url.isBlank()) {
                _eventFlow.emit(UiEvent.ShowToast("Silakan atur URL Google Sheets Web App terlebih dahulu."))
                return@launch
            }
            val repo = bkuSyncRepository as? GoogleSheetsSyncRepository
            val result = repo?.fetchRkasFromGoogleSheets(url)
            if (result?.isSuccess == true) {
                val items = result.getOrNull() ?: emptyList()
                if (items.isNotEmpty()) {
                    val sourcesFromRkas = items.map { it.fundSource.trim() }.filter { it.isNotBlank() }.distinct()
                    if (sourcesFromRkas.isNotEmpty()) {
                        syncFundSourcesFromSheets(sourcesFromRkas)
                    }
                    onSuccess(items)
                    _eventFlow.emit(UiEvent.ShowToast("Berhasil menarik ${items.size} item RKAS revisi dari Google Sheets!"))
                } else {
                    _eventFlow.emit(UiEvent.ShowToast("Tab RKAS di Google Sheets belum memiliki data."))
                }
            } else if (result?.isFailure == true) {
                _eventFlow.emit(UiEvent.ShowToast("Gagal Tarik RKAS: ${result.exceptionOrNull()?.localizedMessage}"))
            }
        }
    }

    fun fetchFromGoogleSheets() {
        viewModelScope.launch {
            val url = googleSheetsUrl.value
            if (url.isBlank()) {
                _eventFlow.emit(UiEvent.ShowToast("Silakan masukkan URL Google Apps Script Web App terlebih dahulu."))
                return@launch
            }
            val repo = bkuSyncRepository as? GoogleSheetsSyncRepository
            val secretSources = customFundSources.value.filter { it.isSecret }.map { it.name }.toSet()
            val detailedResult = repo?.fetchDetailedFromGoogleSheets(url, secretSources)
            if (detailedResult?.isSuccess == true) {
                val syncData = detailedResult.getOrNull()
                val txCount = syncData?.transactions?.size ?: 0
                val fetchedSources = syncData?.fundSources ?: emptyList()

                if (fetchedSources.isNotEmpty()) {
                    syncFundSourcesFromSheets(fetchedSources)
                }

                _eventFlow.emit(UiEvent.ShowToast("Berhasil sinkronisasi: $txCount transaksi & ${customFundSources.value.size} Judul Kas dari Google Sheets"))
            } else {
                val fallbackResult = bkuSyncRepository?.fetchFromGoogleSheets(url)
                if (fallbackResult?.isSuccess == true) {
                    val list = fallbackResult.getOrNull() ?: emptyList()
                    val sources = list.map { it.fundSource.trim() }.filter { it.isNotBlank() }.distinct()
                    if (sources.isNotEmpty()) {
                        syncFundSourcesFromSheets(sources)
                    }
                    _eventFlow.emit(UiEvent.ShowToast("Berhasil mengunduh ${list.size} transaksi dari Google Sheets"))
                } else {
                    _eventFlow.emit(UiEvent.ShowToast("Gagal mengunduh Google Sheets: ${fallbackResult?.exceptionOrNull()?.localizedMessage ?: detailedResult?.exceptionOrNull()?.localizedMessage}"))
                }
            }
        }
    }
}
