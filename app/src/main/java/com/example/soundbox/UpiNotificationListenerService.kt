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
import com.example.data.MerchantRepository
import com.example.data.SettingsAndQueueStore
import com.example.data.local.LocalTransactionEntity
import com.example.data.local.OfflineTransactionRepository
import com.example.data.local.PayChimeDatabase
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

            // 4. If internet is available and user is signed in, sync from Room to Firestore immediately
            if (!isOfflineNow) {
                syncRoomToFirestoreIfOnline()
            }
        }
    }

    private suspend fun syncRoomToFirestoreIfOnline() {
        val settings = settingsStore.getCurrentSettings()
        if (settings.offlineModeEnabled || !isDeviceOnline()) return
        if (Firebase.auth.currentUser == null) return

        val res = offlineRepository.syncPendingToFirestore(merchantRepository)
        if (res.syncedCount > 0) {
            Log.i(TAG, "Background sync pushed ${res.syncedCount} Room transaction(s) to Firestore.")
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
