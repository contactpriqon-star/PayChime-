package com.example.viewmodel

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.accounting.AccountingSyncService
import com.example.data.AccountingTokenBundle
import com.example.data.CachedTransactionSyncStatus
import com.example.data.MerchantRepository
import com.example.data.SettingsAndQueueStore
import com.example.data.SyncCacheSummary
import com.example.data.TransactionSyncCacheManager
import com.example.data.local.LocalTransactionEntity
import com.example.data.local.OfflineTransactionRepository
import com.example.data.model.AccountingProvider
import com.example.data.model.AccountingSyncLog
import com.example.data.model.AppThemeMode
import com.example.data.model.ChimePreset
import com.example.data.model.DateRangePreset
import com.example.data.model.OfflineQueuedPayment
import com.example.data.model.Outlet
import com.example.data.model.PaymentTransaction
import com.example.data.model.SoundboxSettings
import com.example.data.model.TaxInvoice
import com.example.data.model.TaxMode
import com.example.data.model.UiState
import com.example.data.model.VoiceLanguage
import com.example.invoice.InvoicePdfGenerator
import com.example.notifications.DailySummaryScheduler
import com.example.pos.AudioOutputRoute
import com.example.pos.BluetoothThermalPrinterService
import com.example.pos.PairedPosDevice
import com.example.pos.PosHardwareManager
import com.example.pos.PrinterConnectionState
import com.example.pos.ThermalPrinterDevice
import com.example.soundbox.SoundboxAudioEngine
import com.example.soundbox.SoundboxEventBus
import com.example.soundbox.TtsStatusSnapshot
import com.example.soundbox.UpiNotificationParser
import com.example.tax.TaxCalculator
import com.example.tax.formatInr
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

data class DailyBucket(
    val label: String,
    val amountPaise: Long,
    val count: Int,
)

data class OutletPerformance(
    val outletId: String,
    val outletName: String,
    val revenuePaise: Long,
    val count: Int,
)

data class DashboardAnalytics(
    val todayRevenuePaise: Long = 0L,
    val todayCount: Int = 0,
    val totalRevenuePaise: Long = 0L,
    val totalCount: Int = 0,
    val averageTicketPaise: Long = 0L,
    val unreconciledCount: Int = 0,
    val roomCachedCount: Int = 0,
    val rangeLabel: String = "Last 7 Days",
    val dailyTrend: List<DailyBucket> = emptyList(),
    val outletBreakdown: List<OutletPerformance> = emptyList(),
    val upiAppBreakdown: List<Pair<String, Long>> = emptyList(),
)

private data class AnalyticsFilterParams(
    val preset: DateRangePreset,
    val customStartMs: Long?,
    val customEndMs: Long?,
    val outletId: String?,
)

@OptIn(ExperimentalCoroutinesApi::class)
class PayChimeViewModel(
    private val repository: MerchantRepository,
    private val offlineTransactionRepository: OfflineTransactionRepository,
    private val settingsStore: SettingsAndQueueStore,
    private val syncCacheManager: TransactionSyncCacheManager,
    private val audioEngine: SoundboxAudioEngine,
    private val accountingService: AccountingSyncService,
    private val printerService: BluetoothThermalPrinterService,
    private val appContext: Context,
    val currentUserId: String,
) : ViewModel() {

    private val _selectedOutletId = MutableStateFlow<String?>(null)
    val selectedOutletId: StateFlow<String?> = _selectedOutletId.asStateFlow()

    private val _selectedDateRangePreset = MutableStateFlow(DateRangePreset.LAST_7_DAYS)
    val selectedDateRangePreset: StateFlow<DateRangePreset> = _selectedDateRangePreset.asStateFlow()

    private val _customStartMs = MutableStateFlow<Long?>(null)
    val customStartMs: StateFlow<Long?> = _customStartMs.asStateFlow()

    private val _customEndMs = MutableStateFlow<Long?>(null)
    val customEndMs: StateFlow<Long?> = _customEndMs.asStateFlow()

    private val _isDeviceOnline = MutableStateFlow(checkCurrentConnectivity())
    val isDeviceOnline: StateFlow<Boolean> = _isDeviceOnline.asStateFlow()

    private val _notificationAccessGranted = MutableStateFlow(
        SoundboxEventBus.isNotificationAccessEnabled(appContext)
    )
    val notificationAccessGranted: StateFlow<Boolean> = _notificationAccessGranted.asStateFlow()

    private val _dailySummaryScheduled = MutableStateFlow(
        DailySummaryScheduler.isScheduled(appContext)
    )
    val dailySummaryScheduled: StateFlow<Boolean> = _dailySummaryScheduled.asStateFlow()

    private val _pairedPrinters = MutableStateFlow<List<PairedPosDevice>>(emptyList())
    val pairedPrinters: StateFlow<List<PairedPosDevice>> = _pairedPrinters.asStateFlow()

    val thermalPrinters: StateFlow<List<ThermalPrinterDevice>> = printerService.pairedPrinters
    val discoveredPrinters: StateFlow<List<ThermalPrinterDevice>> = printerService.discoveredPrinters
    val isScanningPrinters: StateFlow<Boolean> = printerService.isScanning
    val printerConnectionState: StateFlow<PrinterConnectionState> = printerService.connectionState

    private val _audioOutputs = MutableStateFlow<List<AudioOutputRoute>>(emptyList())
    val audioOutputs: StateFlow<List<AudioOutputRoute>> = _audioOutputs.asStateFlow()

    private val _bannerMessage = MutableStateFlow<String?>(null)
    val bannerMessage: StateFlow<String?> = _bannerMessage.asStateFlow()

    private val _busyAction = MutableStateFlow(false)
    val busyAction: StateFlow<Boolean> = _busyAction.asStateFlow()

    private val lastInvoiceSeq = AtomicInteger(0)

    val settings: StateFlow<SoundboxSettings> = settingsStore.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), SoundboxSettings())

    val accountingTokens: StateFlow<AccountingTokenBundle> = settingsStore.accountingTokensFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), AccountingTokenBundle())

    val offlineQueue: StateFlow<List<OfflineQueuedPayment>> = offlineTransactionRepository.pendingTransactionsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    val syncCacheSummary: StateFlow<SyncCacheSummary> = syncCacheManager.syncCacheSummaryFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), SyncCacheSummary())

    val cachedSyncStatuses: StateFlow<List<CachedTransactionSyncStatus>> = syncCacheManager.cachedStatusesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    val ttsStatus: StateFlow<TtsStatusSnapshot> = audioEngine.ttsStatus

    val outletsState: StateFlow<UiState<List<Outlet>>> = repository.observeOutlets(currentUserId)
        .toSafeUiState("Failed to load merchant outlets")
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), UiState.Loading)

    val transactionsState: StateFlow<UiState<List<PaymentTransaction>>> = repository.observeTransactions(currentUserId)
        .toSafeUiState("Failed to load UPI transaction ledger")
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), UiState.Loading)

    val invoicesState: StateFlow<UiState<List<TaxInvoice>>> = repository.observeInvoices(currentUserId)
        .toSafeUiState("Failed to load GST invoices")
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), UiState.Loading)

    val syncLogsState: StateFlow<UiState<List<AccountingSyncLog>>> = repository.observeSyncLogs(currentUserId)
        .toSafeUiState("Failed to load accounting sync logs")
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), UiState.Loading)

    val effectiveOfflineMode: StateFlow<Boolean> = combine(isDeviceOnline, settings) { online, cfg ->
        !online || cfg.offlineModeEnabled
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), false)

    /**
     * Reactive Room SQLite-backed analytics stream that re-queries local Room whenever
     * the date range filter, outlet filter, or local Room table changes.
     */
    val analytics: StateFlow<DashboardAnalytics> = combine(
        selectedDateRangePreset,
        customStartMs,
        customEndMs,
        selectedOutletId,
    ) { preset, customStart, customEnd, outletId ->
        AnalyticsFilterParams(preset, customStart, customEnd, outletId)
    }.flatMapLatest { params ->
        val (startMs, endMs, rangeLabel) = resolveDateRangeBounds(
            preset = params.preset,
            customStartMs = params.customStartMs,
            customEndMs = params.customEndMs,
        )
        val todayStart = startOfTodayMs()
        combine(
            offlineTransactionRepository.observeFilteredTransactions(startMs, endMs, params.outletId),
            offlineTransactionRepository.observeTransactionsInDateRange(startMs, endMs),
            offlineTransactionRepository.observeFilteredTransactions(todayStart, Long.MAX_VALUE, params.outletId),
            offlineTransactionRepository.totalCachedCountFlow,
        ) { filteredRoomTxns, allInRangeRoomTxns, todayRoomTxns, totalCached ->
            computeRoomAnalytics(
                filteredRoomTxns = filteredRoomTxns,
                allInRangeRoomTxns = allInRangeRoomTxns,
                todayRoomTxns = todayRoomTxns,
                totalCachedCount = totalCached,
                preset = params.preset,
                startMs = startMs,
                endMs = endMs,
                rangeLabel = rangeLabel,
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), DashboardAnalytics())

    fun isQuickBooksConfigured(tokens: AccountingTokenBundle): Boolean =
        accountingService.isQuickBooksConfigured(tokens)

    fun isXeroConfigured(tokens: AccountingTokenBundle): Boolean =
        accountingService.isXeroConfigured(tokens)

    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            _isDeviceOnline.value = true
            viewModelScope.launch {
                flushOfflineQueueInternal(includeFailedAccountingRetries = true)
            }
        }

        override fun onLost(network: Network) {
            _isDeviceOnline.value = checkCurrentConnectivity()
        }
    }

    init {
        registerNetworkMonitor()
        refreshHardwareAndPermissions()
        observeAutoFlush()
        observeInitialOutletSelection()
        observeFirestoreMirrorToRoom()
        ensureDailySummaryScheduled()
    }

    private fun <T> Flow<T>.toSafeUiState(fallbackMsg: String): Flow<UiState<T>> =
        this.map<T, UiState<T>> { UiState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val rootError = firestoreError ?: error
                Log.w(TAG, fallbackMsg, rootError)
                emit(UiState.Error(rootError.localizedMessage ?: fallbackMsg))
            }

    private fun registerNetworkMonitor() {
        try {
            connectivityManager?.registerDefaultNetworkCallback(networkCallback)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to register network callback: ${e.message}")
        }
    }

    private fun checkCurrentConnectivity(): Boolean {
        return try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            true
        }
    }

    private fun observeAutoFlush() {
        viewModelScope.launch {
            combine(effectiveOfflineMode, offlineQueue, syncCacheSummary) { offline, queue, summary ->
                !offline && (queue.isNotEmpty() || summary.pendingAccountingCount > 0)
            }.collect { shouldFlush ->
                if (shouldFlush) {
                    flushOfflineQueueInternal()
                }
            }
        }
    }

    private fun observeInitialOutletSelection() {
        viewModelScope.launch {
            outletsState.collect { state ->
                val outlets = (state as? UiState.Success)?.data ?: return@collect
                val currentCfg = settings.value
                if (outlets.isNotEmpty() && currentCfg.activeOutletId.isBlank()) {
                    val first = outlets.first()
                    settingsStore.updateSettings {
                        it.copy(activeOutletId = first.id, activeOutletName = first.name)
                    }
                }
            }
        }
    }

    private fun observeFirestoreMirrorToRoom() {
        viewModelScope.launch {
            transactionsState.collect { state ->
                val synced = (state as? UiState.Success)?.data ?: return@collect
                if (synced.isNotEmpty() || !effectiveOfflineMode.value) {
                    try {
                        offlineTransactionRepository.cacheFirestoreTransactions(synced)
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed mirroring Firestore txns into Room: ${e.message}")
                    }
                }
            }
        }
    }

    suspend fun clearLocalSessionCaches() {
        try {
            offlineTransactionRepository.clearSyncedMirrorOnSignOut()
            syncCacheManager.clearSyncedEntries()
        } catch (e: Exception) {
            Log.w(TAG, "Failed clearing local session caches on sign-out: ${e.message}")
        }
    }

    private fun ensureDailySummaryScheduled() {
        viewModelScope.launch {
            val cfg = settingsStore.getCurrentSettings()
            if (cfg.dailySummaryEnabled && !DailySummaryScheduler.isScheduled(appContext)) {
                DailySummaryScheduler.scheduleNextDailySummary(
                    context = appContext,
                    hourOfDay = cfg.dailySummaryHour,
                    minute = cfg.dailySummaryMinute,
                )
            }
            _dailySummaryScheduled.value = DailySummaryScheduler.isScheduled(appContext)
        }
    }

    fun refreshHardwareAndPermissions() {
        _notificationAccessGranted.value = SoundboxEventBus.isNotificationAccessEnabled(appContext)
        _dailySummaryScheduled.value = DailySummaryScheduler.isScheduled(appContext)
        _pairedPrinters.value = PosHardwareManager.getPairedBluetoothPrinters(appContext)
        printerService.refreshPairedPrinters()
        _audioOutputs.value = PosHardwareManager.getActiveAudioOutputs(appContext)
    }

    fun hasBluetoothPermissions(): Boolean =
        printerService.hasConnectPermission() && printerService.hasScanPermission()

    fun requiredBluetoothPermissions(): Array<String> =
        printerService.requiredBluetoothPermissions()

    fun openBluetoothSettings(context: Context) {
        printerService.openSystemBluetoothSettings(context)
    }

    fun dismissBanner() {
        _bannerMessage.value = null
    }

    fun selectOutletFilter(outletId: String?) {
        _selectedOutletId.value = outletId
        val outlets = (outletsState.value as? UiState.Success)?.data.orEmpty()
        val chosen = outlets.firstOrNull { it.id == outletId }
        if (chosen != null) {
            viewModelScope.launch {
                settingsStore.updateSettings {
                    it.copy(activeOutletId = chosen.id, activeOutletName = chosen.name)
                }
            }
        }
    }

    fun selectDateRangePreset(preset: DateRangePreset) {
        _selectedDateRangePreset.value = preset
    }

    fun setCustomDateRange(startMs: Long, endMs: Long) {
        val normalizedStart = minOf(startMs, endMs)
        val normalizedEnd = maxOf(startMs, endMs)
        // Extend endMs to end of that day (23:59:59.999)
        val endCal = Calendar.getInstance().apply {
            timeInMillis = normalizedEnd
            set(Calendar.HOUR_OF_DAY, 23)
            set(Calendar.MINUTE, 59)
            set(Calendar.SECOND, 59)
            set(Calendar.MILLISECOND, 999)
        }
        _customStartMs.value = normalizedStart
        _customEndMs.value = endCal.timeInMillis
        _selectedDateRangePreset.value = DateRangePreset.CUSTOM
    }

    // --- Soundbox Settings & Audio Preview ---

    fun updateChimePreset(preset: ChimePreset) {
        viewModelScope.launch {
            settingsStore.updateSettings { it.copy(chimePreset = preset) }
            audioEngine.previewChime(preset, settings.value.customAudioUri)
        }
    }

    fun setCustomAudioFile(uri: String, displayName: String) {
        viewModelScope.launch {
            settingsStore.updateSettings {
                it.copy(
                    chimePreset = ChimePreset.CUSTOM_AUDIO,
                    customAudioUri = uri,
                    customAudioLabel = displayName,
                )
            }
            audioEngine.previewChime(ChimePreset.CUSTOM_AUDIO, uri)
            _bannerMessage.value = "Custom alert sound set to $displayName"
        }
    }

    fun updateVoiceLanguage(language: VoiceLanguage) {
        viewModelScope.launch {
            settingsStore.updateSettings { it.copy(voiceLanguage = language) }
        }
    }

    fun updateSpeechRate(rate: Float) {
        viewModelScope.launch {
            settingsStore.updateSettings { it.copy(speechRate = rate) }
        }
    }

    fun toggleVoiceEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsStore.updateSettings { it.copy(voiceEnabled = enabled) } }
    }

    fun testVoiceAnnouncement() {
        val cfg = settings.value
        audioEngine.previewVoiceAnnouncement(cfg)
        _bannerMessage.value = "Playing voice confirmation test (${cfg.voiceLanguage.displayName})."
    }

    fun toggleBoostVolume(enabled: Boolean) {
        viewModelScope.launch { settingsStore.updateSettings { it.copy(boostVolume = enabled) } }
    }

    fun toggleVibrate(enabled: Boolean) {
        viewModelScope.launch { settingsStore.updateSettings { it.copy(vibrateOnPayment = enabled) } }
    }

    fun toggleAutoInvoice(enabled: Boolean) {
        viewModelScope.launch { settingsStore.updateSettings { it.copy(autoGenerateInvoice = enabled) } }
    }

    fun toggleAutoSyncAccounting(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.updateSettings { it.copy(autoSyncAccountingEnabled = enabled) }
            val providerName = settings.value.autoSyncProvider.displayName
            _bannerMessage.value = if (enabled) {
                "Auto-sync enabled for $providerName on every new UPI transaction."
            } else {
                "Automatic accounting sync paused."
            }
        }
    }

    fun setAutoSyncProvider(provider: AccountingProvider) {
        viewModelScope.launch {
            settingsStore.updateSettings { it.copy(autoSyncProvider = provider) }
        }
    }

    fun toggleDailySummary(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.updateSettings { it.copy(dailySummaryEnabled = enabled) }
            val cfg = settingsStore.getCurrentSettings()
            if (enabled) {
                DailySummaryScheduler.scheduleNextDailySummary(
                    context = appContext,
                    hourOfDay = cfg.dailySummaryHour,
                    minute = cfg.dailySummaryMinute,
                )
                val timeLabel = DailySummaryScheduler.formatScheduleTime(cfg.dailySummaryHour, cfg.dailySummaryMinute)
                _bannerMessage.value = "Daily summary notification scheduled for $timeLabel."
            } else {
                DailySummaryScheduler.cancelDailySummary(appContext)
                _bannerMessage.value = "Daily summary push notifications paused."
            }
            _dailySummaryScheduled.value = DailySummaryScheduler.isScheduled(appContext)
        }
    }

    fun updateDailySummaryTime(hourOfDay: Int, minute: Int) {
        viewModelScope.launch {
            settingsStore.updateSettings {
                it.copy(
                    dailySummaryEnabled = true,
                    dailySummaryHour = hourOfDay,
                    dailySummaryMinute = minute,
                )
            }
            DailySummaryScheduler.scheduleNextDailySummary(
                context = appContext,
                hourOfDay = hourOfDay,
                minute = minute,
            )
            _dailySummaryScheduled.value = DailySummaryScheduler.isScheduled(appContext)
            val timeLabel = DailySummaryScheduler.formatScheduleTime(hourOfDay, minute)
            _bannerMessage.value = "Daily summary rescheduled for $timeLabel."
        }
    }

    fun sendDailySummaryNow() {
        viewModelScope.launch {
            _busyAction.value = true
            val res = DailySummaryScheduler.runDailySummaryNow(appContext)
            _busyAction.value = false
            res.onSuccess { (report, posted) ->
                val totalStr = formatInr(report.totalRevenuePaise, includeDecimals = false)
                _bannerMessage.value = if (posted) {
                    "Daily summary sent: $totalStr across ${report.transactionCount} payment(s) today."
                } else {
                    "Aggregated $totalStr (${report.transactionCount} payments). Grant notification permission to display alerts."
                }
            }.onFailure { err ->
                _bannerMessage.value = err.localizedMessage ?: "Failed to aggregate daily summary."
            }
        }
    }

    // --- Theme & Night Accessibility ---

    fun updateThemeMode(mode: AppThemeMode) {
        viewModelScope.launch {
            settingsStore.updateSettings { it.copy(themeMode = mode) }
        }
    }

    fun toggleQuickDarkTheme(isCurrentlyDark: Boolean) {
        val next = if (isCurrentlyDark) AppThemeMode.LIGHT else AppThemeMode.DARK
        updateThemeMode(next)
        _bannerMessage.value = if (next == AppThemeMode.DARK) {
            "Dark theme enabled for night readability."
        } else {
            "Light theme enabled."
        }
    }

    fun toggleDynamicColor(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.updateSettings { it.copy(dynamicColorEnabled = enabled) }
        }
    }

    // --- Bluetooth Thermal Printer Pairing & Auto-Print ---

    fun toggleAutoPrintReceipt(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.updateSettings { it.copy(autoPrintReceipt = enabled) }
            _bannerMessage.value = if (enabled) {
                "Auto-print enabled: receipts will print automatically after every processed payment."
            } else {
                "Automatic thermal receipt printing turned off."
            }
        }
    }

    fun updatePrinterPaperWidth(widthMm: Int) {
        val normalized = if (widthMm == 80) 80 else 58
        viewModelScope.launch {
            settingsStore.updateSettings { it.copy(printerPaperWidthMm = normalized) }
        }
    }

    fun startBluetoothPrinterScan() {
        val res = printerService.startDiscovery()
        res.onSuccess { msg -> _bannerMessage.value = msg }
            .onFailure { err -> _bannerMessage.value = err.localizedMessage ?: "Unable to scan for printers." }
    }

    fun stopBluetoothPrinterScan() {
        printerService.stopDiscovery()
    }

    fun pairBluetoothPrinter(device: ThermalPrinterDevice) {
        val res = printerService.pairPrinter(device.address)
        res.onSuccess { msg -> _bannerMessage.value = msg }
            .onFailure { err -> _bannerMessage.value = err.localizedMessage ?: "Unable to pair ${device.name}." }
    }

    fun selectDefaultThermalPrinter(device: ThermalPrinterDevice) {
        viewModelScope.launch {
            settingsStore.updateSettings {
                it.copy(
                    defaultPrinterName = device.name,
                    defaultPrinterAddress = device.address,
                )
            }
            val outlets = (outletsState.value as? UiState.Success)?.data.orEmpty()
            val targetId = _selectedOutletId.value
                ?: settings.value.activeOutletId.ifBlank { outlets.firstOrNull()?.id ?: "" }
            if (targetId.isNotBlank()) {
                repository.updateOutletPosPrinter(targetId, device.name, device.address)
            }
            _bannerMessage.value = "Selected '${device.name}' as active thermal receipt printer."
        }
    }

    fun printTestThermalReceipt(device: ThermalPrinterDevice) {
        viewModelScope.launch {
            _busyAction.value = true
            val cfg = settings.value
            val res = printerService.printTestReceipt(
                printerAddress = device.address,
                outletName = cfg.activeOutletName.ifBlank { "PayChime Counter" },
                paperWidthMm = cfg.printerPaperWidthMm,
            )
            _busyAction.value = false
            res.onSuccess { msg -> _bannerMessage.value = msg }
                .onFailure { err -> _bannerMessage.value = err.localizedMessage ?: "Test receipt print failed." }
        }
    }

    fun toggleOfflineMode(offline: Boolean) {
        viewModelScope.launch {
            settingsStore.updateSettings { it.copy(offlineModeEnabled = offline) }
            repository.setFirestoreOfflineMode(offline)
            _bannerMessage.value = if (offline) {
                "Offline Mode enabled. Payments will announce and queue locally in Room DB until reconnected."
            } else {
                "Online Mode restored. Syncing queued payments to cloud ledger."
            }
            if (!offline) {
                flushOfflineQueueInternal()
            }
        }
    }

    fun replayPaymentAudio(txn: PaymentTransaction) {
        audioEngine.announcePayment(
            amountPaise = txn.amountPaise,
            payerName = txn.payerName,
            upiApp = txn.upiApp,
            settings = settings.value,
        )
        _bannerMessage.value = "Replaying soundbox alert for ${txn.payerName}"
    }

    // --- Payment Capture (Live Alert / Raw Notification Tester / Offline Queue) ---

    fun capturePaymentAlert(
        amountPaise: Long,
        payerName: String,
        payerVpa: String?,
        upiApp: String,
        utrNumber: String,
        outletId: String?,
        sourceMode: String,
        rawSnippet: String? = null,
    ) {
        if (amountPaise <= 0L) {
            _bannerMessage.value = "Enter a valid positive UPI amount."
            return
        }
        viewModelScope.launch {
            val outlets = (outletsState.value as? UiState.Success)?.data.orEmpty()
            val cfg = settings.value
            val targetOutlet = outlets.firstOrNull { it.id == outletId }
                ?: outlets.firstOrNull { it.id == cfg.activeOutletId }
                ?: outlets.firstOrNull()

            val resolvedOutletId = targetOutlet?.id ?: "default_outlet"
            val resolvedOutletName = targetOutlet?.name ?: cfg.activeOutletName.ifBlank { "Main Counter" }
            val resolvedPayer = payerName.trim().ifBlank { "UPI Customer" }
            val resolvedUtr = utrNumber.trim().ifBlank {
                "UTR${System.currentTimeMillis().toString().takeLast(10)}"
            }

            // Always announce immediately even when offline!
            audioEngine.announcePayment(
                amountPaise = amountPaise,
                payerName = resolvedPayer,
                upiApp = upiApp,
                settings = cfg,
            )

            if (effectiveOfflineMode.value) {
                val nowMs = System.currentTimeMillis()
                val queued = OfflineQueuedPayment(
                    localId = "off_${UUID.randomUUID().toString().replace("-", "").take(10)}",
                    outletId = resolvedOutletId,
                    outletName = resolvedOutletName,
                    amountPaise = amountPaise,
                    payerName = resolvedPayer,
                    payerVpa = payerVpa?.ifBlank { null },
                    upiApp = upiApp,
                    utrNumber = resolvedUtr,
                    rawSnippet = rawSnippet,
                    sourceMode = "OFFLINE_SYNC",
                    capturedAtMs = nowMs,
                )
                offlineTransactionRepository.saveOfflineTransaction(queued)
                syncCacheManager.recordOfflineCaptured(
                    localId = queued.localId,
                    outletId = resolvedOutletId,
                    outletName = resolvedOutletName,
                    amountPaise = amountPaise,
                    payerName = resolvedPayer,
                    payerVpa = queued.payerVpa,
                    upiApp = upiApp,
                    utrNumber = resolvedUtr,
                    rawSnippet = rawSnippet,
                    sourceMode = "OFFLINE_SYNC",
                    capturedAtMs = nowMs,
                    requiresAccountingSync = cfg.autoSyncAccountingEnabled,
                    accountingProvider = cfg.autoSyncProvider,
                )
                if (cfg.autoPrintReceipt) {
                    val offlineTxn = PaymentTransaction(
                        id = queued.localId,
                        userId = currentUserId,
                        outletId = resolvedOutletId,
                        outletName = resolvedOutletName,
                        amountPaise = amountPaise,
                        payerName = resolvedPayer,
                        payerVpa = queued.payerVpa,
                        upiApp = upiApp,
                        utrNumber = resolvedUtr,
                        sourceMode = "OFFLINE_SYNC",
                        createdAt = Timestamp.now(),
                    )
                    autoPrintReceiptIfConfigured(offlineTxn, targetOutlet, null)
                }
                _bannerMessage.value = "Announced offline & cached in Room + DataStore for auto-sync."
            } else {
                val res = repository.recordTransaction(
                    outletId = resolvedOutletId,
                    outletName = resolvedOutletName,
                    amountPaise = amountPaise,
                    payerName = resolvedPayer,
                    payerVpa = payerVpa,
                    upiApp = upiApp,
                    utrNumber = resolvedUtr,
                    rawSnippet = rawSnippet,
                    sourceMode = sourceMode,
                )
                res.onSuccess { txnId ->
                    val createdTxn = PaymentTransaction(
                        id = txnId,
                        userId = currentUserId,
                        outletId = resolvedOutletId,
                        outletName = resolvedOutletName,
                        amountPaise = amountPaise,
                        payerName = resolvedPayer,
                        payerVpa = payerVpa,
                        upiApp = upiApp,
                        utrNumber = resolvedUtr,
                        rawSnippet = rawSnippet,
                        status = "SUCCESS",
                        sourceMode = sourceMode,
                        createdAt = Timestamp.now(),
                    )
                    syncCacheManager.recordOnlineFirestoreSuccess(
                        txn = createdTxn,
                        requiresAccountingSync = cfg.autoSyncAccountingEnabled,
                        accountingProvider = cfg.autoSyncProvider,
                    )
                    if (cfg.autoGenerateInvoice) {
                        autoCreateInvoiceForTransaction(
                            txnId = txnId,
                            outlet = targetOutlet,
                            outletId = resolvedOutletId,
                            outletName = resolvedOutletName,
                            customerName = resolvedPayer,
                            amountPaise = amountPaise,
                        )
                    }
                    if (cfg.autoSyncAccountingEnabled) {
                        autoSyncTransactionsIfEnabled(listOf(createdTxn))
                    }
                    if (cfg.autoPrintReceipt) {
                        autoPrintReceiptIfConfigured(createdTxn, targetOutlet, null)
                    }
                    _bannerMessage.value = "Payment logged & announced on $resolvedOutletName."
                }.onFailure { err ->
                    // Network dropped mid-write: durably cache in Room + DataStore for automatic sync
                    val nowMs = System.currentTimeMillis()
                    val fallbackId = "off_${UUID.randomUUID().toString().replace("-", "").take(10)}"
                    offlineTransactionRepository.saveOfflineTransaction(
                        OfflineQueuedPayment(
                            localId = fallbackId,
                            outletId = resolvedOutletId,
                            outletName = resolvedOutletName,
                            amountPaise = amountPaise,
                            payerName = resolvedPayer,
                            payerVpa = payerVpa?.ifBlank { null },
                            upiApp = upiApp,
                            utrNumber = resolvedUtr,
                            rawSnippet = rawSnippet,
                            sourceMode = "OFFLINE_SYNC",
                            capturedAtMs = nowMs,
                        )
                    )
                    syncCacheManager.recordOfflineCaptured(
                        localId = fallbackId,
                        outletId = resolvedOutletId,
                        outletName = resolvedOutletName,
                        amountPaise = amountPaise,
                        payerName = resolvedPayer,
                        payerVpa = payerVpa?.ifBlank { null },
                        upiApp = upiApp,
                        utrNumber = resolvedUtr,
                        rawSnippet = rawSnippet,
                        sourceMode = "OFFLINE_SYNC",
                        capturedAtMs = nowMs,
                        requiresAccountingSync = cfg.autoSyncAccountingEnabled,
                        accountingProvider = cfg.autoSyncProvider,
                    )
                    _bannerMessage.value = "Connection interrupted (${err.localizedMessage ?: "offline"}). Cached locally for auto-sync."
                }
            }
        }
    }

    fun parseAndTriggerRawNotification(rawNotificationText: String, selectedOutletId: String?) {
        val parsed = UpiNotificationParser.parseNotification(
            packageName = "manual.test",
            title = "UPI Payment Alert",
            body = rawNotificationText,
            allowGenericText = true,
        )
        if (parsed == null) {
            _bannerMessage.value = "No incoming UPI credit detected in text (debits/requests are filtered out)."
            return
        }
        capturePaymentAlert(
            amountPaise = parsed.amountPaise,
            payerName = parsed.payerName,
            payerVpa = parsed.payerVpa,
            upiApp = parsed.upiApp,
            utrNumber = parsed.utrNumber,
            outletId = selectedOutletId,
            sourceMode = "NOTIFICATION",
            rawSnippet = parsed.rawSnippet,
        )
    }

    fun flushOfflineQueueNow() {
        viewModelScope.launch {
            if (effectiveOfflineMode.value) {
                _bannerMessage.value = "Switch off Offline Mode or reconnect to sync cached payments."
                return@launch
            }
            _busyAction.value = true
            val summary = flushOfflineQueueInternal(includeFailedAccountingRetries = true)
            _busyAction.value = false
            if (summary != null) {
                _bannerMessage.value = summary
            } else {
                _bannerMessage.value = "All cached Firestore and accounting statuses are up to date."
            }
        }
    }

    private suspend fun flushOfflineQueueInternal(
        includeFailedAccountingRetries: Boolean = false,
    ): String? {
        if (effectiveOfflineMode.value) return null
        val cfg = settings.value
        val result = offlineTransactionRepository.syncPendingToFirestore(repository)
        val outlets = (outletsState.value as? UiState.Success)?.data.orEmpty()

        if (result.failedTransactions.isNotEmpty()) {
            result.failedTransactions.forEach { (localItem, errMsg) ->
                syncCacheManager.markFirestoreSyncFailed(localItem.localId, errMsg)
            }
        }

        if (result.syncedCount > 0) {
            result.syncedTransactions.forEach { (localItem, firestoreDocId) ->
                syncCacheManager.markFirestoreSynced(
                    localId = localItem.localId,
                    firestoreDocId = firestoreDocId,
                    outletId = localItem.outletId,
                    outletName = localItem.outletName,
                    amountPaise = localItem.amountPaise,
                    payerName = localItem.payerName,
                    payerVpa = localItem.payerVpa,
                    upiApp = localItem.upiApp,
                    utrNumber = localItem.utrNumber,
                    rawSnippet = localItem.rawSnippet,
                    sourceMode = localItem.sourceMode,
                    capturedAtMs = localItem.capturedAtMs,
                    requiresAccountingSync = cfg.autoSyncAccountingEnabled,
                    accountingProvider = cfg.autoSyncProvider,
                )
                if (cfg.autoGenerateInvoice) {
                    val outlet = outlets.firstOrNull { it.id == localItem.outletId }
                    autoCreateInvoiceForTransaction(
                        txnId = firestoreDocId,
                        outlet = outlet,
                        outletId = localItem.outletId,
                        outletName = localItem.outletName,
                        customerName = localItem.payerName,
                        amountPaise = localItem.amountPaise,
                    )
                }
            }
        }

        val accountingSyncedCount = flushPendingAccountingCacheInternal(
            includeFailedRetries = includeFailedAccountingRetries
        )

        if (result.syncedCount > 0 || accountingSyncedCount > 0) {
            val parts = buildList {
                if (result.syncedCount > 0) add("${result.syncedCount} to Firestore")
                if (accountingSyncedCount > 0) add("$accountingSyncedCount to ${cfg.autoSyncProvider.displayName}")
            }
            val summaryText = "Auto-synced ${parts.joinToString(" & ")}."
            syncCacheManager.recordSyncRunResult(summaryText)
            _bannerMessage.value = summaryText
            return summaryText
        }
        return null
    }

    private suspend fun flushPendingAccountingCacheInternal(
        includeFailedRetries: Boolean,
    ): Int = syncCacheManager.withAccountingSyncLock {
        val pendingItems = syncCacheManager.getPendingAccountingSnapshot().filter { item ->
            includeFailedRetries || item.accountingStatus == CachedTransactionSyncStatus.STATUS_PENDING
        }
        if (pendingItems.isEmpty()) return@withAccountingSyncLock 0

        val cfg = settings.value
        val grouped = pendingItems.groupBy { entry ->
            AccountingProvider.entries.firstOrNull { it.name == entry.accountingProvider }
                ?: cfg.autoSyncProvider
        }

        var totalPushed = 0
        for ((provider, items) in grouped) {
            val txns = items.map { it.toPaymentTransaction(currentUserId) }
            val result = when (provider) {
                AccountingProvider.QUICKBOOKS -> accountingService.pushTransactionsToQuickBooks(txns)
                AccountingProvider.XERO -> accountingService.pushTransactionsToXero(txns)
            }
            val firstOutletId = txns.firstOrNull()?.outletId
            val firstOutletName = txns.firstOrNull()?.outletName ?: "Outlet"

            result.onSuccess { syncRes ->
                totalPushed += syncRes.syncedCount
                items.take(syncRes.syncedCount).forEach { cached ->
                    val docId = cached.firestoreDocId ?: cached.transactionKey
                    repository.markTransactionReconciled(docId, provider.name, syncRes.externalReference)
                    syncCacheManager.markAccountingSynced(
                        transactionKey = docId,
                        provider = provider,
                        externalRef = syncRes.externalReference,
                    )
                }
                repository.addSyncLog(
                    provider = provider.name,
                    action = "AUTO_SYNC",
                    outletId = firstOutletId,
                    outletName = firstOutletName,
                    recordCount = syncRes.syncedCount.toLong(),
                    totalAmountPaise = syncRes.totalAmountPaise,
                    status = "SUCCESS",
                    externalReference = syncRes.externalReference,
                    message = "Auto-synced ${syncRes.syncedCount} cached payment(s) to ${provider.displayName}.",
                )
            }.onFailure { err ->
                val reason = (err.localizedMessage ?: "Accounting auto-sync failed").take(220)
                items.forEach { cached ->
                    syncCacheManager.markAccountingFailed(
                        transactionKey = cached.firestoreDocId ?: cached.transactionKey,
                        provider = provider,
                        error = reason,
                    )
                }
                repository.addSyncLog(
                    provider = provider.name,
                    action = "AUTO_SYNC",
                    outletId = firstOutletId,
                    outletName = firstOutletName,
                    recordCount = txns.size.toLong(),
                    totalAmountPaise = txns.sumOf { it.amountPaise },
                    status = "FAILED",
                    externalReference = null,
                    message = reason,
                )
            }
        }
        totalPushed
    }

    // --- Outlets ---

    fun createOutlet(
        name: String,
        code: String,
        city: String,
        address: String,
        gstin: String,
        defaultTaxRateBps: Long,
    ) {
        viewModelScope.launch {
            _busyAction.value = true
            val res = repository.createOutlet(name, code, city, address, gstin, defaultTaxRateBps)
            _busyAction.value = false
            res.onSuccess { newId ->
                settingsStore.updateSettings {
                    it.copy(activeOutletId = newId, activeOutletName = name.trim())
                }
                _bannerMessage.value = "Outlet '${name.trim()}' added."
            }.onFailure { err ->
                _bannerMessage.value = err.localizedMessage ?: "Unable to create outlet."
            }
        }
    }

    fun deleteOutlet(outlet: Outlet) {
        viewModelScope.launch {
            val res = repository.deleteOutlet(outlet.id)
            res.onSuccess {
                if (_selectedOutletId.value == outlet.id) _selectedOutletId.value = null
                _bannerMessage.value = "Removed outlet '${outlet.name}'."
            }.onFailure { err ->
                _bannerMessage.value = err.localizedMessage ?: "Unable to remove outlet."
            }
        }
    }

    fun bindPosPrinterToActiveOutlet(printer: PairedPosDevice) {
        viewModelScope.launch {
            val outlets = (outletsState.value as? UiState.Success)?.data.orEmpty()
            val targetId = _selectedOutletId.value
                ?: settings.value.activeOutletId.ifBlank { outlets.firstOrNull()?.id ?: "" }
            if (targetId.isBlank()) {
                _bannerMessage.value = "Create an outlet first to assign a POS thermal printer."
                return@launch
            }
            val res = repository.updateOutletPosPrinter(targetId, printer.name, printer.address)
            res.onSuccess {
                _bannerMessage.value = "Assigned POS printer '${printer.name}' to outlet."
            }.onFailure { err ->
                _bannerMessage.value = err.localizedMessage ?: "Failed to save POS printer."
            }
        }
    }

    // --- Invoicing, Tax & PDF Email Sharing ---

    fun generateInvoiceForTransaction(
        txn: PaymentTransaction,
        taxRateBps: Long? = null,
        taxMode: TaxMode = TaxMode.INTRA_STATE,
        taxInclusive: Boolean = true,
        customerGstin: String? = null,
    ) {
        viewModelScope.launch {
            val outlets = (outletsState.value as? UiState.Success)?.data.orEmpty()
            val outlet = outlets.firstOrNull { it.id == txn.outletId }
            val rate = taxRateBps ?: outlet?.defaultTaxRateBps ?: 1800L
            val breakdown = TaxCalculator.calculate(
                amountPaise = txn.amountPaise,
                taxRateBps = rate,
                taxMode = taxMode,
                taxInclusive = taxInclusive,
            )
            val invNumber = buildNextInvoiceNumber()
            val res = repository.createInvoice(
                invoiceNumber = invNumber,
                outletId = txn.outletId,
                outletName = txn.outletName,
                outletGstin = outlet?.gstin,
                customerName = txn.payerName,
                customerGstin = customerGstin,
                subtotalPaise = breakdown.subtotalPaise,
                taxRateBps = breakdown.taxRateBps,
                cgstPaise = breakdown.cgstPaise,
                sgstPaise = breakdown.sgstPaise,
                igstPaise = breakdown.igstPaise,
                totalPaise = breakdown.grandTotalPaise,
                taxMode = taxMode.name,
                transactionId = txn.id,
                notes = "Auto-generated from UPI UTR ${txn.utrNumber}",
            )
            res.onSuccess { invoiceId ->
                repository.linkInvoiceToTransaction(txn.id, invoiceId)
                _bannerMessage.value = "Generated GST Invoice $invNumber."
            }.onFailure { err ->
                _bannerMessage.value = err.localizedMessage ?: "Failed to generate invoice."
            }
        }
    }

    fun emailInvoicePdf(
        context: Context,
        invoice: TaxInvoice,
        recipientEmail: String? = null,
    ) {
        val outlets = (outletsState.value as? UiState.Success)?.data.orEmpty()
        val outlet = outlets.firstOrNull { it.id == invoice.outletId }
        val txns = (transactionsState.value as? UiState.Success)?.data.orEmpty()
        val linkedTxn = txns.firstOrNull { it.id == invoice.transactionId || it.invoiceId == invoice.id }

        val res = InvoicePdfGenerator.shareInvoiceViaEmail(
            context = context,
            invoice = invoice,
            recipientEmail = recipientEmail,
            outlet = outlet,
            transaction = linkedTxn,
        )
        res.onSuccess { fileName ->
            _bannerMessage.value = "Prepared PDF $fileName for email sharing."
        }.onFailure { err ->
            _bannerMessage.value = err.localizedMessage ?: "Failed to generate PDF invoice."
        }
    }

    fun generateAndEmailInvoiceForTransaction(
        context: Context,
        txn: PaymentTransaction,
        recipientEmail: String? = null,
    ) {
        viewModelScope.launch {
            val outlets = (outletsState.value as? UiState.Success)?.data.orEmpty()
            val outlet = outlets.firstOrNull { it.id == txn.outletId }
            val existingInvoices = (invoicesState.value as? UiState.Success)?.data.orEmpty()
            val existing = existingInvoices.firstOrNull {
                it.id == txn.invoiceId || it.transactionId == txn.id
            }

            if (existing != null) {
                emailInvoicePdf(context, existing, recipientEmail)
                return@launch
            }

            _busyAction.value = true
            val rate = outlet?.defaultTaxRateBps ?: 1800L
            val breakdown = TaxCalculator.calculate(
                amountPaise = txn.amountPaise,
                taxRateBps = rate,
                taxMode = TaxMode.INTRA_STATE,
                taxInclusive = true,
            )
            val invNumber = buildNextInvoiceNumber()
            val createRes = repository.createInvoice(
                invoiceNumber = invNumber,
                outletId = txn.outletId,
                outletName = txn.outletName,
                outletGstin = outlet?.gstin,
                customerName = txn.payerName,
                customerGstin = null,
                subtotalPaise = breakdown.subtotalPaise,
                taxRateBps = breakdown.taxRateBps,
                cgstPaise = breakdown.cgstPaise,
                sgstPaise = breakdown.sgstPaise,
                igstPaise = breakdown.igstPaise,
                totalPaise = breakdown.grandTotalPaise,
                taxMode = TaxMode.INTRA_STATE.name,
                transactionId = txn.id,
                notes = "Auto-generated GST PDF from UPI UTR ${txn.utrNumber}",
            )
            _busyAction.value = false

            createRes.onSuccess { invoiceId ->
                repository.linkInvoiceToTransaction(txn.id, invoiceId)
                val freshInvoice = TaxInvoice(
                    id = invoiceId,
                    userId = currentUserId,
                    invoiceNumber = invNumber,
                    outletId = txn.outletId,
                    outletName = txn.outletName,
                    outletGstin = outlet?.gstin,
                    customerName = txn.payerName,
                    subtotalPaise = breakdown.subtotalPaise,
                    taxRateBps = breakdown.taxRateBps,
                    cgstPaise = breakdown.cgstPaise,
                    sgstPaise = breakdown.sgstPaise,
                    igstPaise = breakdown.igstPaise,
                    totalPaise = breakdown.grandTotalPaise,
                    taxMode = TaxMode.INTRA_STATE.name,
                    status = "ISSUED",
                    transactionId = txn.id,
                    notes = "Auto-generated GST PDF from UPI UTR ${txn.utrNumber}",
                    createdAt = Timestamp.now(),
                )
                val shareRes = InvoicePdfGenerator.shareInvoiceViaEmail(
                    context = context,
                    invoice = freshInvoice,
                    recipientEmail = recipientEmail,
                    outlet = outlet,
                    transaction = txn,
                )
                shareRes.onSuccess { fileName ->
                    _bannerMessage.value = "Generated $invNumber and attached $fileName to email."
                }.onFailure { err ->
                    _bannerMessage.value = err.localizedMessage ?: "Invoice saved, but PDF email failed."
                }
            }.onFailure { err ->
                _bannerMessage.value = err.localizedMessage ?: "Failed to generate invoice."
            }
        }
    }

    private suspend fun autoCreateInvoiceForTransaction(
        txnId: String,
        outlet: Outlet?,
        outletId: String,
        outletName: String,
        customerName: String,
        amountPaise: Long,
    ) {
        val rate = outlet?.defaultTaxRateBps ?: 1800L
        val breakdown = TaxCalculator.calculate(
            amountPaise = amountPaise,
            taxRateBps = rate,
            taxMode = TaxMode.INTRA_STATE,
            taxInclusive = true,
        )
        val invNumber = buildNextInvoiceNumber()
        val res = repository.createInvoice(
            invoiceNumber = invNumber,
            outletId = outletId,
            outletName = outletName,
            outletGstin = outlet?.gstin,
            customerName = customerName,
            customerGstin = null,
            subtotalPaise = breakdown.subtotalPaise,
            taxRateBps = breakdown.taxRateBps,
            cgstPaise = breakdown.cgstPaise,
            sgstPaise = breakdown.sgstPaise,
            igstPaise = breakdown.igstPaise,
            totalPaise = breakdown.grandTotalPaise,
            taxMode = TaxMode.INTRA_STATE.name,
            transactionId = txnId,
            notes = "Auto-invoiced by PayChime Soundbox",
        )
        res.onSuccess { invId ->
            repository.linkInvoiceToTransaction(txnId, invId)
        }
    }

    fun createStandaloneInvoice(
        customerName: String,
        customerGstin: String?,
        amountPaise: Long,
        taxRateBps: Long,
        taxMode: TaxMode,
        taxInclusive: Boolean,
        outletId: String?,
        notes: String?,
    ) {
        viewModelScope.launch {
            val outlets = (outletsState.value as? UiState.Success)?.data.orEmpty()
            val outlet = outlets.firstOrNull { it.id == outletId } ?: outlets.firstOrNull()
            val breakdown = TaxCalculator.calculate(amountPaise, taxRateBps, taxMode, taxInclusive)
            val invNumber = buildNextInvoiceNumber()
            val res = repository.createInvoice(
                invoiceNumber = invNumber,
                outletId = outlet?.id ?: "default_outlet",
                outletName = outlet?.name ?: settings.value.activeOutletName.ifBlank { "Main Counter" },
                outletGstin = outlet?.gstin,
                customerName = customerName,
                customerGstin = customerGstin,
                subtotalPaise = breakdown.subtotalPaise,
                taxRateBps = breakdown.taxRateBps,
                cgstPaise = breakdown.cgstPaise,
                sgstPaise = breakdown.sgstPaise,
                igstPaise = breakdown.igstPaise,
                totalPaise = breakdown.grandTotalPaise,
                taxMode = taxMode.name,
                transactionId = null,
                notes = notes,
            )
            res.onSuccess {
                _bannerMessage.value = "Created Tax Invoice $invNumber."
            }.onFailure { err ->
                _bannerMessage.value = err.localizedMessage ?: "Failed to create invoice."
            }
        }
    }

    fun voidInvoice(invoiceId: String, reason: String) {
        viewModelScope.launch {
            val res = repository.voidInvoice(invoiceId, reason.ifBlank { "Voided by merchant" })
            res.onSuccess { _bannerMessage.value = "Invoice marked as VOID." }
                .onFailure { err -> _bannerMessage.value = err.localizedMessage ?: "Unable to void invoice." }
        }
    }

    fun markTransactionRefunded(txnId: String) {
        viewModelScope.launch {
            val res = repository.markTransactionRefunded(txnId)
            res.onSuccess { _bannerMessage.value = "Transaction marked as REFUNDED." }
                .onFailure { err -> _bannerMessage.value = err.localizedMessage ?: "Unable to mark refunded." }
        }
    }

    // --- POS Thermal Printing ---

    private suspend fun autoPrintReceiptIfConfigured(
        txn: PaymentTransaction,
        outlet: Outlet?,
        invoice: TaxInvoice?,
    ) {
        val cfg = settings.value
        val address = outlet?.posPrinterAddress?.ifBlank { null }
            ?: cfg.defaultPrinterAddress.ifBlank { null }
            ?: printerService.pairedPrinters.value.firstOrNull()?.address
            ?: return

        printerService.printTransactionReceipt(
            printerAddress = address,
            outletName = txn.outletName,
            outletGstin = outlet?.gstin,
            txn = txn,
            invoice = invoice,
            paperWidthMm = cfg.printerPaperWidthMm,
        )
    }

    fun printEscPosReceipt(context: Context, txn: PaymentTransaction) {
        viewModelScope.launch {
            val outlets = (outletsState.value as? UiState.Success)?.data.orEmpty()
            val outlet = outlets.firstOrNull { it.id == txn.outletId }
            val invoices = (invoicesState.value as? UiState.Success)?.data.orEmpty()
            val linkedInvoice = invoices.firstOrNull { it.id == txn.invoiceId || it.transactionId == txn.id }
            val cfg = settings.value

            val printerAddress = outlet?.posPrinterAddress?.ifBlank { null }
                ?: cfg.defaultPrinterAddress.ifBlank { null }
                ?: printerService.pairedPrinters.value.firstOrNull()?.address
                ?: _pairedPrinters.value.firstOrNull()?.address

            if (printerAddress.isNullOrBlank()) {
                _bannerMessage.value = "No paired Bluetooth thermal printer found. Scan & pair a printer in Settings."
                return@launch
            }

            _busyAction.value = true
            val res = printerService.printTransactionReceipt(
                printerAddress = printerAddress,
                outletName = txn.outletName,
                outletGstin = outlet?.gstin,
                txn = txn,
                invoice = linkedInvoice,
                paperWidthMm = cfg.printerPaperWidthMm,
            )
            _busyAction.value = false
            res.onSuccess { msg -> _bannerMessage.value = msg }
                .onFailure { err -> _bannerMessage.value = err.localizedMessage ?: "Thermal print failed." }
        }
    }

    // --- QuickBooks & Xero Accounting Reconciliation (OAuth2 + Manual + Auto-Sync) ---

    fun launchAccountingOAuth(context: Context, provider: AccountingProvider) {
        viewModelScope.launch {
            val res = accountingService.launchOAuthConsent(context, provider)
            res.onSuccess { msg -> _bannerMessage.value = msg }
                .onFailure { err -> _bannerMessage.value = err.localizedMessage ?: "OAuth launch failed." }
        }
    }

    fun handleOAuthRedirectUri(uri: Uri) {
        viewModelScope.launch {
            _busyAction.value = true
            val res = accountingService.handleOAuthRedirect(uri)
            _busyAction.value = false
            res.onSuccess { msg -> _bannerMessage.value = msg }
                .onFailure { err -> _bannerMessage.value = err.localizedMessage ?: "OAuth callback failed." }
        }
    }

    fun verifyAccountingConnection(provider: AccountingProvider) {
        viewModelScope.launch {
            _busyAction.value = true
            val res = accountingService.verifyConnection(provider)
            _busyAction.value = false
            res.onSuccess { msg -> _bannerMessage.value = msg }
                .onFailure { err -> _bannerMessage.value = err.localizedMessage ?: "Auth check failed." }
        }
    }

    fun disconnectAccounting(provider: AccountingProvider) {
        viewModelScope.launch {
            settingsStore.clearAccountingSession(provider)
            _bannerMessage.value = "Disconnected ${provider.displayName} OAuth session."
        }
    }

    fun syncSingleTransactionToAccounting(txn: PaymentTransaction, provider: AccountingProvider) {
        viewModelScope.launch {
            if (effectiveOfflineMode.value) {
                syncCacheManager.markAccountingPending(txn, provider, "Queued offline for ${provider.displayName}")
                _bannerMessage.value = "Device offline. Cached UTR ${txn.utrNumber} in DataStore for ${provider.displayName} auto-sync."
                return@launch
            }
            _busyAction.value = true
            val result = when (provider) {
                AccountingProvider.QUICKBOOKS -> accountingService.pushTransactionsToQuickBooks(listOf(txn))
                AccountingProvider.XERO -> accountingService.pushTransactionsToXero(listOf(txn))
            }
            _busyAction.value = false

            result.onSuccess { syncRes ->
                repository.markTransactionReconciled(txn.id, provider.name, syncRes.externalReference)
                syncCacheManager.markAccountingSynced(txn.id, provider, syncRes.externalReference)
                syncCacheManager.recordSyncRunResult("Synced UTR ${txn.utrNumber} to ${provider.displayName}")
                repository.addSyncLog(
                    provider = provider.name,
                    action = "API_PUSH_SINGLE",
                    outletId = txn.outletId,
                    outletName = txn.outletName,
                    recordCount = 1L,
                    totalAmountPaise = txn.amountPaise,
                    status = "SUCCESS",
                    externalReference = syncRes.externalReference,
                    message = "Synced UTR ${txn.utrNumber} to ${provider.displayName}.",
                )
                _bannerMessage.value = "Synced UTR ${txn.utrNumber} to ${provider.displayName}."
            }.onFailure { err ->
                syncCacheManager.markAccountingFailed(txn.id, provider, err.localizedMessage ?: "Accounting sync failed")
                _bannerMessage.value = err.localizedMessage ?: "Accounting sync failed."
            }
        }
    }

    private suspend fun autoSyncTransactionsIfEnabled(txns: List<PaymentTransaction>) {
        val cfg = settings.value
        if (!cfg.autoSyncAccountingEnabled || txns.isEmpty()) return

        val provider = cfg.autoSyncProvider
        if (effectiveOfflineMode.value) {
            txns.forEach { syncCacheManager.markAccountingPending(it, provider, "Awaiting network reconnection") }
            return
        }

        syncCacheManager.withAccountingSyncLock {
            val pendingKeys = syncCacheManager.getPendingAccountingSnapshot()
                .mapTo(mutableSetOf()) { it.firestoreDocId ?: it.transactionKey }
            val eligibleTxns = txns.filter { it.id in pendingKeys }
            if (eligibleTxns.isEmpty()) return@withAccountingSyncLock

            val result = when (provider) {
                AccountingProvider.QUICKBOOKS -> accountingService.pushTransactionsToQuickBooks(eligibleTxns)
                AccountingProvider.XERO -> accountingService.pushTransactionsToXero(eligibleTxns)
            }
            val firstOutletId = eligibleTxns.firstOrNull()?.outletId
            val firstOutletName = eligibleTxns.firstOrNull()?.outletName ?: "Outlet"

            result.onSuccess { syncRes ->
                eligibleTxns.take(syncRes.syncedCount).forEach { txn ->
                    repository.markTransactionReconciled(txn.id, provider.name, syncRes.externalReference)
                    syncCacheManager.markAccountingSynced(txn.id, provider, syncRes.externalReference)
                }
                syncCacheManager.recordSyncRunResult(
                    "Auto-synced ${syncRes.syncedCount} payment(s) to ${provider.displayName}"
                )
                repository.addSyncLog(
                    provider = provider.name,
                    action = "AUTO_SYNC",
                    outletId = firstOutletId,
                    outletName = firstOutletName,
                    recordCount = syncRes.syncedCount.toLong(),
                    totalAmountPaise = syncRes.totalAmountPaise,
                    status = "SUCCESS",
                    externalReference = syncRes.externalReference,
                    message = "Auto-synced ${syncRes.syncedCount} payment(s) to ${provider.displayName}.",
                )
            }.onFailure { err ->
                val reason = (err.localizedMessage ?: "Auto-sync failed").take(260)
                eligibleTxns.forEach { txn ->
                    syncCacheManager.markAccountingFailed(txn.id, provider, reason)
                }
                repository.addSyncLog(
                    provider = provider.name,
                    action = "AUTO_SYNC",
                    outletId = firstOutletId,
                    outletName = firstOutletName,
                    recordCount = eligibleTxns.size.toLong(),
                    totalAmountPaise = eligibleTxns.sumOf { it.amountPaise },
                    status = "FAILED",
                    externalReference = null,
                    message = reason,
                )
            }
        }
    }

    fun syncToAccountingApi(provider: AccountingProvider) {
        viewModelScope.launch {
            val allTxns = (transactionsState.value as? UiState.Success)?.data.orEmpty()
            val filterId = _selectedOutletId.value
            val pendingTxns = allTxns.filter { txn ->
                txn.status == "SUCCESS" &&
                    (filterId == null || txn.outletId == filterId)
            }
            val outlets = (outletsState.value as? UiState.Success)?.data.orEmpty()
            val outletScopeName = outlets.firstOrNull { it.id == filterId }?.name ?: "All Outlets"

            if (pendingTxns.isEmpty()) {
                _bannerMessage.value = "All transactions in $outletScopeName are already reconciled."
                return@launch
            }

            if (effectiveOfflineMode.value) {
                pendingTxns.forEach { syncCacheManager.markAccountingPending(it, provider, "Queued offline for ${provider.displayName}") }
                _bannerMessage.value = "Device offline. Cached ${pendingTxns.size} transaction(s) in DataStore for ${provider.displayName} auto-sync."
                return@launch
            }

            _busyAction.value = true
            val result = when (provider) {
                AccountingProvider.QUICKBOOKS -> accountingService.pushTransactionsToQuickBooks(pendingTxns)
                AccountingProvider.XERO -> accountingService.pushTransactionsToXero(pendingTxns)
            }
            _busyAction.value = false

            result.onSuccess { syncRes ->
                pendingTxns.take(syncRes.syncedCount).forEach { txn ->
                    repository.markTransactionReconciled(txn.id, provider.name, syncRes.externalReference)
                    syncCacheManager.markAccountingSynced(txn.id, provider, syncRes.externalReference)
                }
                syncCacheManager.recordSyncRunResult(syncRes.message)
                repository.addSyncLog(
                    provider = provider.name,
                    action = "API_PUSH_BATCH",
                    outletId = filterId,
                    outletName = outletScopeName,
                    recordCount = syncRes.syncedCount.toLong(),
                    totalAmountPaise = syncRes.totalAmountPaise,
                    status = "SUCCESS",
                    externalReference = syncRes.externalReference,
                    message = syncRes.message,
                )
                _bannerMessage.value = syncRes.message
            }.onFailure { err ->
                val reason = (err.localizedMessage ?: "Sync failed").take(280)
                pendingTxns.forEach { txn ->
                    syncCacheManager.markAccountingFailed(txn.id, provider, reason)
                }
                repository.addSyncLog(
                    provider = provider.name,
                    action = "API_PUSH_BATCH",
                    outletId = filterId,
                    outletName = outletScopeName,
                    recordCount = pendingTxns.size.toLong(),
                    totalAmountPaise = pendingTxns.sumOf { it.amountPaise },
                    status = "FAILED",
                    externalReference = null,
                    message = reason,
                )
                _bannerMessage.value = err.localizedMessage ?: "Accounting sync failed."
            }
        }
    }

    fun exportAccountingBatch(context: Context, provider: AccountingProvider) {
        viewModelScope.launch {
            val filterId = _selectedOutletId.value
            val txns = (transactionsState.value as? UiState.Success)?.data.orEmpty()
                .filter { filterId == null || it.outletId == filterId }
            val invoices = (invoicesState.value as? UiState.Success)?.data.orEmpty()
                .filter { filterId == null || it.outletId == filterId }
            val outlets = (outletsState.value as? UiState.Success)?.data.orEmpty()
            val outletScopeName = outlets.firstOrNull { it.id == filterId }?.name ?: "All Outlets"

            val res = accountingService.exportReconciliationBatch(context, provider, txns, invoices)
            res.onSuccess { fileName ->
                repository.addSyncLog(
                    provider = provider.name,
                    action = if (provider == AccountingProvider.QUICKBOOKS) "EXPORT_IIF" else "EXPORT_CSV",
                    outletId = filterId,
                    outletName = outletScopeName,
                    recordCount = txns.size.toLong(),
                    totalAmountPaise = txns.filter { it.status != "REFUNDED" }.sumOf { it.amountPaise },
                    status = "EXPORTED",
                    externalReference = fileName,
                    message = "Exported ${txns.size} UPI ledger records as $fileName for ${provider.displayName}.",
                )
                _bannerMessage.value = "Exported $fileName for ${provider.displayName}."
            }.onFailure { err ->
                _bannerMessage.value = err.localizedMessage ?: "Unable to export file."
            }
        }
    }

    private fun buildNextInvoiceNumber(): String {
        val existingCount = (invoicesState.value as? UiState.Success)?.data?.size ?: 0
        val nextSeq = lastInvoiceSeq.updateAndGet { prev -> maxOf(prev, existingCount) + 1 }
        val ym = SimpleDateFormat("yyMM", Locale.US).format(Date())
        return "PC-$ym-${nextSeq.toString().padStart(4, '0')}"
    }

    private fun startOfTodayMs(): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun resolveDateRangeBounds(
        preset: DateRangePreset,
        customStartMs: Long?,
        customEndMs: Long?,
    ): Triple<Long, Long, String> {
        val nowMs = System.currentTimeMillis()
        val todayStart = startOfTodayMs()
        val endOfToday = todayStart + DAY_MS - 1L

        return when (preset) {
            DateRangePreset.TODAY -> Triple(todayStart, maxOf(nowMs, endOfToday), "Today")
            DateRangePreset.LAST_7_DAYS -> Triple(todayStart - 6L * DAY_MS, maxOf(nowMs, endOfToday), "Last 7 Days")
            DateRangePreset.LAST_30_DAYS -> Triple(todayStart - 29L * DAY_MS, maxOf(nowMs, endOfToday), "Last 30 Days")
            DateRangePreset.ALL_TIME -> Triple(0L, Long.MAX_VALUE, "All Time")
            DateRangePreset.CUSTOM -> {
                val s = customStartMs ?: (todayStart - 6L * DAY_MS)
                val e = customEndMs ?: maxOf(nowMs, endOfToday)
                val fmt = SimpleDateFormat("dd MMM", Locale.US)
                Triple(s, e, "${fmt.format(Date(s))} – ${fmt.format(Date(e))}")
            }
        }
    }

    private fun computeRoomAnalytics(
        filteredRoomTxns: List<LocalTransactionEntity>,
        allInRangeRoomTxns: List<LocalTransactionEntity>,
        todayRoomTxns: List<LocalTransactionEntity>,
        totalCachedCount: Int,
        preset: DateRangePreset,
        startMs: Long,
        endMs: Long,
        rangeLabel: String,
    ): DashboardAnalytics {
        val todayRevenue = todayRoomTxns.sumOf { it.amountPaise }
        val todayCount = todayRoomTxns.size

        val totalRevenue = filteredRoomTxns.sumOf { it.amountPaise }
        val totalCount = filteredRoomTxns.size
        val avgTicket = if (totalCount > 0) totalRevenue / totalCount else 0L
        val unreconciled = filteredRoomTxns.count {
            it.txStatus == LocalTransactionEntity.TX_STATUS_SUCCESS ||
                it.syncStatus != LocalTransactionEntity.SYNC_STATUS_SYNCED
        }

        val buckets = buildTrendBuckets(filteredRoomTxns, preset, startMs, endMs)

        // Store-by-store comparison across ALL outlets in the selected date range
        val outletMap = mutableMapOf<String, Pair<String, MutableList<Long>>>()
        allInRangeRoomTxns.forEach { row ->
            val entry = outletMap.getOrPut(row.outletId) { row.outletName to mutableListOf() }
            entry.second.add(row.amountPaise)
        }
        val outletBreakdown = outletMap.map { (id, pair) ->
            OutletPerformance(
                outletId = id,
                outletName = pair.first,
                revenuePaise = pair.second.sum(),
                count = pair.second.size,
            )
        }.sortedByDescending { it.revenuePaise }

        // UPI App Share for filtered Room rows
        val appMap = mutableMapOf<String, Long>()
        filteredRoomTxns.forEach { row ->
            appMap[row.upiApp] = (appMap[row.upiApp] ?: 0L) + row.amountPaise
        }
        val appShare = appMap.entries.sortedByDescending { it.value }.map { it.key to it.value }

        return DashboardAnalytics(
            todayRevenuePaise = todayRevenue,
            todayCount = todayCount,
            totalRevenuePaise = totalRevenue,
            totalCount = totalCount,
            averageTicketPaise = avgTicket,
            unreconciledCount = unreconciled,
            roomCachedCount = totalCachedCount,
            rangeLabel = rangeLabel,
            dailyTrend = buckets,
            outletBreakdown = outletBreakdown,
            upiAppBreakdown = appShare,
        )
    }

    private fun buildTrendBuckets(
        rows: List<LocalTransactionEntity>,
        preset: DateRangePreset,
        startMs: Long,
        endMs: Long,
    ): List<DailyBucket> {
        val todayStart = startOfTodayMs()

        return when (preset) {
            DateRangePreset.TODAY -> {
                val labels = listOf("12a", "4a", "8a", "12p", "4p", "8p")
                val fourHours = 4L * 3_600_000L
                labels.mapIndexed { idx, label ->
                    val bStart = todayStart + idx * fourHours
                    val bEnd = bStart + fourHours
                    val inBucket = rows.filter { it.capturedAtMs in bStart until bEnd }
                    DailyBucket(label, inBucket.sumOf { it.amountPaise }, inBucket.size)
                }
            }
            DateRangePreset.LAST_7_DAYS -> {
                val dayFmt = SimpleDateFormat("EEE", Locale.US)
                (6 downTo 0).map { daysAgo ->
                    val bStart = todayStart - daysAgo * DAY_MS
                    val bEnd = bStart + DAY_MS
                    val inBucket = rows.filter { it.capturedAtMs in bStart until bEnd }
                    DailyBucket(dayFmt.format(Date(bStart)), inBucket.sumOf { it.amountPaise }, inBucket.size)
                }
            }
            DateRangePreset.LAST_30_DAYS -> {
                val dateFmt = SimpleDateFormat("dd MMM", Locale.US)
                val bucketDays = 3L
                (9 downTo 0).map { idx ->
                    val bEnd = todayStart + DAY_MS - idx * bucketDays * DAY_MS
                    val bStart = bEnd - bucketDays * DAY_MS
                    val inBucket = rows.filter { it.capturedAtMs in bStart until bEnd }
                    DailyBucket(dateFmt.format(Date(bStart)), inBucket.sumOf { it.amountPaise }, inBucket.size)
                }
            }
            DateRangePreset.CUSTOM -> {
                val spanMs = (endMs - startMs).coerceAtLeast(DAY_MS)
                val spanDays = ((spanMs / DAY_MS).toInt() + 1).coerceAtLeast(1)
                if (spanDays <= 1) {
                    val labels = listOf("12a", "4a", "8a", "12p", "4p", "8p")
                    val fourHours = 4L * 3_600_000L
                    labels.mapIndexed { idx, label ->
                        val bStart = startMs + idx * fourHours
                        val bEnd = bStart + fourHours
                        val inBucket = rows.filter { it.capturedAtMs in bStart until bEnd }
                        DailyBucket(label, inBucket.sumOf { it.amountPaise }, inBucket.size)
                    }
                } else {
                    val dateFmt = SimpleDateFormat("dd MMM", Locale.US)
                    val bucketCount = spanDays.coerceIn(2, 10)
                    val stepMs = (spanMs / bucketCount).coerceAtLeast(1L)
                    (0 until bucketCount).map { idx ->
                        val bStart = startMs + idx * stepMs
                        val bEnd = if (idx == bucketCount - 1) endMs + 1L else bStart + stepMs
                        val inBucket = rows.filter { it.capturedAtMs in bStart until bEnd }
                        DailyBucket(dateFmt.format(Date(bStart)), inBucket.sumOf { it.amountPaise }, inBucket.size)
                    }
                }
            }
            DateRangePreset.ALL_TIME -> {
                val minMs = rows.minOfOrNull { it.capturedAtMs } ?: (todayStart - 6L * DAY_MS)
                val spanDays = ((todayStart - minMs) / DAY_MS).toInt()
                if (spanDays <= 14) {
                    val dayFmt = SimpleDateFormat("EEE", Locale.US)
                    (6 downTo 0).map { daysAgo ->
                        val bStart = todayStart - daysAgo * DAY_MS
                        val bEnd = bStart + DAY_MS
                        val inBucket = rows.filter { it.capturedAtMs in bStart until bEnd }
                        DailyBucket(dayFmt.format(Date(bStart)), inBucket.sumOf { it.amountPaise }, inBucket.size)
                    }
                } else {
                    val monthFmt = SimpleDateFormat("MMM yy", Locale.US)
                    (5 downTo 0).map { monthsAgo ->
                        val calStart = Calendar.getInstance().apply {
                            set(Calendar.DAY_OF_MONTH, 1)
                            set(Calendar.HOUR_OF_DAY, 0)
                            set(Calendar.MINUTE, 0)
                            set(Calendar.SECOND, 0)
                            set(Calendar.MILLISECOND, 0)
                            add(Calendar.MONTH, -monthsAgo)
                        }
                        val calEnd = (calStart.clone() as Calendar).apply { add(Calendar.MONTH, 1) }
                        val bStart = calStart.timeInMillis
                        val bEnd = calEnd.timeInMillis
                        val inBucket = rows.filter { it.capturedAtMs in bStart until bEnd }
                        DailyBucket(monthFmt.format(calStart.time), inBucket.sumOf { it.amountPaise }, inBucket.size)
                    }
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        try {
            connectivityManager?.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {
        }
        printerService.release()
        audioEngine.release()
    }

    private companion object {
        const val TAG = "PayChimeVM"
        const val STOP_TIMEOUT_MS = 5000L
        const val DAY_MS = 86_400_000L
    }
}
