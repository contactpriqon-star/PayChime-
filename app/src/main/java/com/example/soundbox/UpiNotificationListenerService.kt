package com.example.soundbox

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.example.accounting.AccountingSyncService
import com.example.data.CachedTransactionSyncStatus
import com.example.data.MerchantRepository
import com.example.data.SettingsAndQueueStore
import com.example.data.TransactionSyncCacheManager
import com.example.data.local.LocalTransactionEntity
import com.example.data.local.OfflineTransactionRepository
import com.example.data.local.PayChimeDatabase
import com.example.data.model.AccountingProvider
import com.example.data.model.ParsedUpiEvent
import com.example.data.model.PaymentTransaction
import com.example.pos.BluetoothThermalPrinterService
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.auth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import java.util.UUID

object SoundboxEventBus {
    private val _events = MutableSharedFlow<ParsedUpiEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<ParsedUpiEvent> = _events.asSharedFlow()

    fun emit(event: ParsedUpiEvent) {
        _events.tryEmit(event)
    }

    fun isNotificationAccessEnabled(context: Context): Boolean {
        val enabledListeners = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ) ?: return false
        val flat = ComponentName(context, UpiNotificationListenerService::class.java).flattenToString()
        return enabledListeners.contains(flat) || enabledListeners.contains(context.packageName)
    }

    fun openNotificationAccessSettings(context: Context) {
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}

class UpiNotificationListenerService : NotificationListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var audioEngine: SoundboxAudioEngine
    private lateinit var settingsStore: SettingsAndQueueStore
    private lateinit var syncCacheManager: TransactionSyncCacheManager
    private lateinit var accountingService: AccountingSyncService
    private lateinit var offlineRepository: OfflineTransactionRepository
    private lateinit var merchantRepository: MerchantRepository
    private lateinit var printerService: BluetoothThermalPrinterService

    private var connectivityManager: ConnectivityManager? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            serviceScope.launch {
                syncRoomToFirestoreIfOnline()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioEngine = SoundboxAudioEngine(applicationContext)
        settingsStore = SettingsAndQueueStore(applicationContext)
        syncCacheManager = TransactionSyncCacheManager(applicationContext)
        accountingService = AccountingSyncService(settingsStore)
        offlineRepository = OfflineTransactionRepository(
            PayChimeDatabase.getInstance(applicationContext).localTransactionDao()
        )
        merchantRepository = MerchantRepository(applicationContext)
        printerService = BluetoothThermalPrinterService(applicationContext)

        connectivityManager = applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        try {
            connectivityManager?.registerDefaultNetworkCallback(networkCallback)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to register service network callback: ${e.message}")
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        if (pkg == applicationContext.packageName) return

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()

        val parsed = UpiNotificationParser.parseNotification(
            packageName = pkg,
            title = title,
            body = text,
            allowGenericText = false,
        ) ?: return

        Log.i(TAG, "Intercepted UPI payment: ${parsed.amountPaise} paise from ${parsed.payerName} via ${parsed.upiApp}")

        serviceScope.launch {
            val settings = settingsStore.getCurrentSettings()

            // 1. Play chime + Text-to-Speech voice alert ("Received X rupees...") immediately, even offline
            audioEngine.announcePayment(
                amountPaise = parsed.amountPaise,
                payerName = parsed.payerName,
                upiApp = parsed.upiApp,
                settings = settings,
            )

            // 2. Persist transaction durably to local Room SQLite database first (offline-first)
            val isOfflineNow = settings.offlineModeEnabled || !isDeviceOnline()
            val localEntity = LocalTransactionEntity(
                localId = "upi_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                outletId = settings.activeOutletId.ifBlank { "default_outlet" },
                outletName = settings.activeOutletName.ifBlank { "Main Counter" },
                amountPaise = parsed.amountPaise,
                payerName = parsed.payerName,
                payerVpa = parsed.payerVpa,
                upiApp = parsed.upiApp,
                utrNumber = parsed.utrNumber,
                rawSnippet = parsed.rawSnippet,
                sourceMode = if (isOfflineNow) "OFFLINE_SYNC" else "NOTIFICATION",
                capturedAtMs = parsed.timestampMs,
                syncStatus = LocalTransactionEntity.SYNC_STATUS_PENDING,
            )
            offlineRepository.saveOfflineTransaction(localEntity)
            syncCacheManager.recordOfflineCaptured(
                localId = localEntity.localId,
                outletId = localEntity.outletId,
                outletName = localEntity.outletName,
                amountPaise = localEntity.amountPaise,
                payerName = localEntity.payerName,
                payerVpa = localEntity.payerVpa,
                upiApp = localEntity.upiApp,
                utrNumber = localEntity.utrNumber,
                rawSnippet = localEntity.rawSnippet,
                sourceMode = localEntity.sourceMode,
                capturedAtMs = localEntity.capturedAtMs,
                requiresAccountingSync = settings.autoSyncAccountingEnabled,
                accountingProvider = settings.autoSyncProvider,
            )
            SoundboxEventBus.emit(parsed)

            // 3. Auto-print physical ESC/POS thermal receipt if enabled and a Bluetooth printer is paired
            if (settings.autoPrintReceipt && settings.defaultPrinterAddress.isNotBlank()) {
                val receiptTxn = PaymentTransaction(
                    id = localEntity.localId,
                    outletId = localEntity.outletId,
                    outletName = localEntity.outletName,
                    amountPaise = localEntity.amountPaise,
                    payerName = localEntity.payerName,
                    payerVpa = localEntity.payerVpa,
                    upiApp = localEntity.upiApp,
                    utrNumber = localEntity.utrNumber,
                    sourceMode = localEntity.sourceMode,
                    createdAt = Timestamp.now(),
                )
                printerService.printTransactionReceipt(
                    printerAddress = settings.defaultPrinterAddress,
                    outletName = localEntity.outletName,
                    outletGstin = null,
                    txn = receiptTxn,
                    invoice = null,
                    paperWidthMm = settings.printerPaperWidthMm,
                )
            }

            // 4. If internet is available and user is signed in, sync to Firestore and accounting platforms
            if (!isOfflineNow) {
                syncRoomToFirestoreIfOnline()
            }
        }
    }

    private suspend fun syncRoomToFirestoreIfOnline() {
        val settings = settingsStore.getCurrentSettings()
        if (settings.offlineModeEnabled || !isDeviceOnline()) return
        val user = Firebase.auth.currentUser ?: return

        val res = offlineRepository.syncPendingToFirestore(merchantRepository)
        if (res.failedTransactions.isNotEmpty()) {
            res.failedTransactions.forEach { (localItem, errMsg) ->
                syncCacheManager.markFirestoreSyncFailed(localItem.localId, errMsg)
            }
        }
        if (res.syncedCount > 0) {
            res.syncedTransactions.forEach { (localItem, firestoreDocId) ->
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
                    requiresAccountingSync = settings.autoSyncAccountingEnabled,
                    accountingProvider = settings.autoSyncProvider,
                )
            }
            Log.i(TAG, "Background sync pushed ${res.syncedCount} Room transaction(s) to Firestore.")
        }

        // Flush any DataStore-cached pending accounting sync records to QuickBooks / Xero under a shared lock
        val accountingSynced = syncCacheManager.withAccountingSyncLock {
            val pendingAccounting = syncCacheManager.getPendingAccountingSnapshot().filter {
                it.accountingStatus == CachedTransactionSyncStatus.STATUS_PENDING
            }
            if (pendingAccounting.isEmpty()) return@withAccountingSyncLock 0

            val grouped = pendingAccounting.groupBy { entry ->
                AccountingProvider.entries.firstOrNull { it.name == entry.accountingProvider }
                    ?: settings.autoSyncProvider
            }
            var pushedCount = 0
            for ((provider, entries) in grouped) {
                val txns = entries.map { it.toPaymentTransaction(user.uid) }
                val pushRes = when (provider) {
                    AccountingProvider.QUICKBOOKS -> accountingService.pushTransactionsToQuickBooks(txns)
                    AccountingProvider.XERO -> accountingService.pushTransactionsToXero(txns)
                }
                pushRes.onSuccess { syncRes ->
                    pushedCount += syncRes.syncedCount
                    entries.take(syncRes.syncedCount).forEach { cached ->
                        val docId = cached.firestoreDocId ?: cached.transactionKey
                        merchantRepository.markTransactionReconciled(docId, provider.name, syncRes.externalReference)
                        syncCacheManager.markAccountingSynced(docId, provider, syncRes.externalReference)
                    }
                    merchantRepository.addSyncLog(
                        provider = provider.name,
                        action = "AUTO_SYNC",
                        outletId = txns.firstOrNull()?.outletId,
                        outletName = txns.firstOrNull()?.outletName ?: "Outlet",
                        recordCount = syncRes.syncedCount.toLong(),
                        totalAmountPaise = syncRes.totalAmountPaise,
                        status = "SUCCESS",
                        externalReference = syncRes.externalReference,
                        message = "Background auto-synced ${syncRes.syncedCount} payment(s) to ${provider.displayName}.",
                    )
                }.onFailure { err ->
                    val reason = (err.localizedMessage ?: "Background accounting sync failed").take(220)
                    entries.forEach { cached ->
                        syncCacheManager.markAccountingFailed(
                            cached.firestoreDocId ?: cached.transactionKey,
                            provider,
                            reason,
                        )
                    }
                }
            }
            pushedCount
        }

        if (res.syncedCount > 0 && accountingSynced > 0) {
            syncCacheManager.recordSyncRunResult(
                "Background synced ${res.syncedCount} to Firestore & $accountingSynced to accounting."
            )
        } else if (accountingSynced > 0) {
            syncCacheManager.recordSyncRunResult(
                "Background synced $accountingSynced payment(s) to accounting."
            )
        } else if (res.syncedCount > 0) {
            syncCacheManager.recordSyncRunResult(
                "Background synced ${res.syncedCount} payment(s) to Firestore."
            )
        }
    }

    private fun isDeviceOnline(): Boolean {
        return try {
            val cm = connectivityManager ?: return false
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            false
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            connectivityManager?.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {
        }
        serviceScope.cancel()
        printerService.release()
        audioEngine.release()
    }

    companion object {
        private const val TAG = "UpiNotificationListener"
    }
}
