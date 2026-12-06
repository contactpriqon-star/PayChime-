package com.example.ui.screens

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothSearching
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Storefront
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.AccountingProvider
import com.example.data.model.AppThemeMode
import com.example.data.model.ChimePreset
import com.example.data.model.UiState
import com.example.data.model.VoiceLanguage
import com.example.notifications.DailySummaryNotificationHelper
import com.example.notifications.DailySummaryScheduler
import com.example.pos.PosHardwareManager
import com.example.pos.PrinterConnectionState
import com.example.soundbox.SoundboxEventBus
import com.example.soundbox.TtsEngineState
import com.example.tax.formatInr
import com.example.tax.formatTaxRate
import com.example.ui.components.StatusPill
import com.example.ui.components.formatTimestamp
import com.example.ui.theme.StatusLiveGreen
import com.example.ui.theme.StatusOfflineAmber
import com.example.viewmodel.PayChimeViewModel
import java.util.Date
import java.util.Locale

@Composable
fun SettingsScreen(
    viewModel: PayChimeViewModel,
    userEmail: String?,
    onSignOutClick: () -> Unit,
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val hasNotifAccess by viewModel.notificationAccessGranted.collectAsStateWithLifecycle()
    val outletsState by viewModel.outletsState.collectAsStateWithLifecycle()
    val syncLogsState by viewModel.syncLogsState.collectAsStateWithLifecycle()
    val thermalPrinters by viewModel.thermalPrinters.collectAsStateWithLifecycle()
    val discoveredPrinters by viewModel.discoveredPrinters.collectAsStateWithLifecycle()
    val isScanningPrinters by viewModel.isScanningPrinters.collectAsStateWithLifecycle()
    val printerConnectionState by viewModel.printerConnectionState.collectAsStateWithLifecycle()
    val audioOutputs by viewModel.audioOutputs.collectAsStateWithLifecycle()
    val accountingTokens by viewModel.accountingTokens.collectAsStateWithLifecycle()
    val dailySummaryScheduled by viewModel.dailySummaryScheduled.collectAsStateWithLifecycle()
    val syncCacheSummary by viewModel.syncCacheSummary.collectAsStateWithLifecycle()
    val offlineQueue by viewModel.offlineQueue.collectAsStateWithLifecycle()
    val isOffline by viewModel.effectiveOfflineMode.collectAsStateWithLifecycle()
    val ttsStatus by viewModel.ttsStatus.collectAsStateWithLifecycle()
    val busy by viewModel.busyAction.collectAsStateWithLifecycle()

    val outlets = (outletsState as? UiState.Success)?.data.orEmpty()
    val syncLogs = (syncLogsState as? UiState.Success)?.data.orEmpty()

    var showAddOutletDialog by remember { mutableStateOf(false) }
    var pendingSummaryAction by remember { mutableStateOf<String?>(null) }
    var pendingBtScanAfterGrant by remember { mutableStateOf(false) }

    // Zero-permission SAF audio picker for custom alert chimes
    val customAudioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
            val displayName = context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (cursor.moveToFirst() && nameIndex >= 0) cursor.getString(nameIndex) else null
            } ?: "Custom Tone"
            viewModel.setCustomAudioFile(uri.toString(), displayName)
        }
    }

    // Android 12+ Bluetooth Connect + Scan runtime permissions for Thermal Printers
    val btPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val allGranted = results.values.all { it }
        viewModel.refreshHardwareAndPermissions()
        if (allGranted && pendingBtScanAfterGrant) {
            pendingBtScanAfterGrant = false
            viewModel.startBluetoothPrinterScan()
        } else {
            pendingBtScanAfterGrant = false
        }
    }

    // Android 13+ POST_NOTIFICATIONS runtime permission for Daily Summary Push Alerts
    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        val action = pendingSummaryAction
        pendingSummaryAction = null
        if (granted) {
            when (action) {
                "ENABLE" -> viewModel.toggleDailySummary(true)
                "SEND_NOW" -> viewModel.sendDailySummaryNow()
            }
        } else if (action == "SEND_NOW") {
            viewModel.sendDailySummaryNow()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 840.dp)
                .align(Alignment.TopCenter),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Text(
                    text = "Soundbox, POS & Accounting",
                    style = MaterialTheme.typography.headlineSmall,
                )
            }

            // 0. Appearance & Night Accessibility (Light / Dark / System + Material 3 Dynamic Color)
            item {
                SettingsSectionCard(title = "Appearance & Night Mode", icon = Icons.Filled.DarkMode) {
                    Text(
                        text = "Theme Mode",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AppThemeMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.themeMode == mode,
                                onClick = { viewModel.updateThemeMode(mode) },
                                label = { Text(mode.displayName) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("theme_mode_${mode.name.lowercase()}"),
                            )
                        }
                    }

                    SettingSwitchRow(
                        title = "Material 3 Dynamic Color",
                        subtitle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            "Adapt dashboard surfaces and night contrast to your Android wallpaper palette"
                        } else {
                            "Available on Android 12+; using PayChime high-contrast palette"
                        },
                        checked = settings.dynamicColorEnabled,
                        onCheckedChange = viewModel::toggleDynamicColor,
                        testTag = "dynamic_color_switch",
                    )
                }
            }

            // 1. Soundbox Alert Studio
            item {
                SettingsSectionCard(title = "Soundbox Alert Studio", icon = Icons.Filled.VolumeUp) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("UPI Notification Listener", style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = if (hasNotifAccess) {
                                    "Active — Monitoring GPay, PhonePe, Paytm, BHIM & all UPI notifications"
                                } else {
                                    "Grant Android Notification Access to announce incoming UPI payments automatically"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        FilledTonalButton(
                            onClick = { SoundboxEventBus.openNotificationAccessSettings(context) },
                            modifier = Modifier.testTag("settings_notif_access_button"),
                        ) {
                            Icon(Icons.Filled.NotificationsActive, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(if (hasNotifAccess) "Manage" else "Enable")
                        }
                    }

                    HorizontalDivider()

                    Text("Alert Chime Preset (Tap to preview)", style = MaterialTheme.typography.labelLarge)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(ChimePreset.entries) { preset ->
                            FilterChip(
                                selected = settings.chimePreset == preset,
                                onClick = { viewModel.updateChimePreset(preset) },
                                label = { Text(preset.displayName) },
                                modifier = Modifier.testTag("chime_preset_${preset.name.lowercase()}"),
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = { customAudioPicker.launch(arrayOf("audio/*")) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("pick_custom_audio_button"),
                    ) {
                        Icon(Icons.Filled.AudioFile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            if (settings.customAudioLabel.isNotBlank()) {
                                "Custom Audio: ${settings.customAudioLabel}"
                            } else {
                                "Pick Custom Alert Sound (MP3 / WAV)"
                            }
                        )
                    }

                    SettingSwitchRow(
                        title = "Voice Amount Announcement (TTS)",
                        subtitle = "Android TextToSpeech announces received amount, payer name, and UPI app in real time",
                        checked = settings.voiceEnabled,
                        onCheckedChange = viewModel::toggleVoiceEnabled,
                    )

                    if (settings.voiceEnabled) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Android TTS Engine", style = MaterialTheme.typography.labelLarge)
                            val ttsHealthy = ttsStatus.state == TtsEngineState.READY ||
                                ttsStatus.state == TtsEngineState.SPEAKING
                            StatusPill(
                                label = "${ttsStatus.state.label} • ${ttsStatus.activeLocale}",
                                containerColor = if (ttsHealthy) {
                                    StatusLiveGreen.copy(alpha = 0.16f)
                                } else {
                                    StatusOfflineAmber.copy(alpha = 0.16f)
                                },
                                contentColor = if (ttsHealthy) StatusLiveGreen else StatusOfflineAmber,
                            )
                        }

                        Text("Announcement Language", style = MaterialTheme.typography.labelMedium)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(VoiceLanguage.entries) { lang ->
                                FilterChip(
                                    selected = settings.voiceLanguage == lang,
                                    onClick = { viewModel.updateVoiceLanguage(lang) },
                                    label = { Text(lang.displayName) },
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Voice Speed", style = MaterialTheme.typography.bodySmall)
                            Text("${String.format(Locale.US, "%.1f", settings.speechRate)}x", style = MaterialTheme.typography.labelSmall)
                        }
                        Slider(
                            value = settings.speechRate,
                            onValueChange = viewModel::updateSpeechRate,
                            valueRange = 0.7f..1.4f,
                        )

                        FilledTonalButton(
                            onClick = { viewModel.testVoiceAnnouncement() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("test_tts_voice_button"),
                        ) {
                            Icon(Icons.Filled.VolumeUp, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Test Payment Voice Confirmation")
                        }
                    }

                    SettingSwitchRow(
                        title = "Auto-Boost Speaker Volume",
                        subtitle = "Raise media volume for loud counter announcements",
                        checked = settings.boostVolume,
                        onCheckedChange = viewModel::toggleBoostVolume,
                    )
                    SettingSwitchRow(
                        title = "Haptic Vibration Confirmation",
                        subtitle = "Vibrate device on every verified UPI credit",
                        checked = settings.vibrateOnPayment,
                        onCheckedChange = viewModel::toggleVibrate,
                    )
                    SettingSwitchRow(
                        title = "Auto-Generate GST Invoice",
                        subtitle = "Issue a GST invoice automatically for every captured payment",
                        checked = settings.autoGenerateInvoice,
                        onCheckedChange = viewModel::toggleAutoInvoice,
                    )
                }
            }

            // 1b. Scheduled Daily Transaction Summary Push Notification
            item {
                val summaryTimePresets = listOf(18 to 0, 20 to 0, 21 to 0, 22 to 0, 23 to 0)
                val formattedTime = DailySummaryScheduler.formatScheduleTime(
                    settings.dailySummaryHour,
                    settings.dailySummaryMinute,
                )
                SettingsSectionCard(title = "Daily Summary Push Notifications", icon = Icons.Filled.Schedule) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Background Job Status", style = MaterialTheme.typography.titleSmall)
                        StatusPill(
                            label = if (settings.dailySummaryEnabled && dailySummaryScheduled) {
                                "SCHEDULED • $formattedTime"
                            } else if (settings.dailySummaryEnabled) {
                                "ACTIVE • $formattedTime"
                            } else {
                                "PAUSED"
                            },
                            containerColor = if (settings.dailySummaryEnabled) {
                                StatusLiveGreen.copy(alpha = 0.16f)
                            } else {
                                StatusOfflineAmber.copy(alpha = 0.16f)
                            },
                            contentColor = if (settings.dailySummaryEnabled) StatusLiveGreen else StatusOfflineAmber,
                        )
                    }

                    SettingSwitchRow(
                        title = "Daily Revenue Summary Alert",
                        subtitle = "Scheduled background job aggregates daily Room transaction totals and sends an end-of-day push notification",
                        checked = settings.dailySummaryEnabled,
                        onCheckedChange = { enable ->
                            if (enable &&
                                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                !DailySummaryNotificationHelper.hasNotificationPermission(context)
                            ) {
                                pendingSummaryAction = "ENABLE"
                                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                viewModel.toggleDailySummary(enable)
                            }
                        },
                        testTag = "daily_summary_switch",
                    )

                    if (settings.dailySummaryEnabled) {
                        Text("Daily Summary Delivery Time", style = MaterialTheme.typography.labelLarge)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(summaryTimePresets) { (hour, minute) ->
                                FilterChip(
                                    selected = settings.dailySummaryHour == hour && settings.dailySummaryMinute == minute,
                                    onClick = { viewModel.updateDailySummaryTime(hour, minute) },
                                    label = { Text(DailySummaryScheduler.formatScheduleTime(hour, minute)) },
                                    modifier = Modifier.testTag("daily_summary_time_${hour}_${minute}"),
                                )
                            }
                        }
                    }

                    FilledTonalButton(
                        onClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                !DailySummaryNotificationHelper.hasNotificationPermission(context)
                            ) {
                                pendingSummaryAction = "SEND_NOW"
                                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                viewModel.sendDailySummaryNow()
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("send_daily_summary_now_button"),
                    ) {
                        Icon(Icons.Filled.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Aggregate & Send Summary Notification Now")
                    }
                }
            }

            // 2. Offline Mode & DataStore + Room Sync Status Cache
            item {
                val pendingFs = maxOf(offlineQueue.size, syncCacheSummary.pendingFirestoreCount)
                val pendingAcc = syncCacheSummary.pendingAccountingCount + syncCacheSummary.failedCount
                SettingsSectionCard(title = "Offline DataStore & Room Sync Cache", icon = Icons.Filled.CloudOff) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Cache Status", style = MaterialTheme.typography.titleSmall)
                        StatusPill(
                            label = if (isOffline) {
                                "OFFLINE CACHING"
                            } else if (pendingFs > 0 || pendingAcc > 0) {
                                "${pendingFs + pendingAcc} PENDING"
                            } else {
                                "ALL SYNCED"
                            },
                            containerColor = if (!isOffline && pendingFs == 0 && pendingAcc == 0) {
                                StatusLiveGreen.copy(alpha = 0.16f)
                            } else {
                                StatusOfflineAmber.copy(alpha = 0.16f)
                            },
                            contentColor = if (!isOffline && pendingFs == 0 && pendingAcc == 0) {
                                StatusLiveGreen
                            } else {
                                StatusOfflineAmber
                            },
                        )
                    }

                    SettingSwitchRow(
                        title = "Force Offline Mode",
                        subtitle = "Cache transaction payloads in Room SQLite and sync statuses in DataStore; auto-syncs to Firestore & QuickBooks/Xero on reconnect",
                        checked = settings.offlineModeEnabled,
                        onCheckedChange = viewModel::toggleOfflineMode,
                        testTag = "offline_mode_switch",
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StatusPill(
                            label = "Firestore Pending: $pendingFs",
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        StatusPill(
                            label = "QB/Xero Pending: $pendingAcc",
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    }

                    if (syncCacheSummary.lastAutoSyncAtMs > 0L) {
                        Text(
                            text = "Last sync: ${formatTimestamp(Date(syncCacheSummary.lastAutoSyncAtMs))}" +
                                if (syncCacheSummary.lastSyncSummary.isNotBlank()) " • ${syncCacheSummary.lastSyncSummary}" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    FilledTonalButton(
                        onClick = { viewModel.flushOfflineQueueNow() },
                        enabled = !busy && !isOffline,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("sync_datastore_cache_button"),
                    ) {
                        Icon(Icons.Filled.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Sync Cached Firestore & Accounting Queue Now")
                    }
                }
            }

            // 3. Multi-Outlet Store Directory
            item {
                SettingsSectionCard(title = "Merchant Outlets (${outlets.size})", icon = Icons.Filled.Storefront) {
                    if (outlets.isEmpty()) {
                        Text(
                            text = "Add store locations to monitor revenue, GSTINs, and POS thermal printers independently per outlet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        outlets.forEach { outlet ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "${outlet.name} (${outlet.code})",
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                    Text(
                                        "${outlet.city} • Default GST ${formatTaxRate(outlet.defaultTaxRateBps)}" +
                                            if (outlet.gstin.isNotBlank()) " • ${outlet.gstin}" else "",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (!outlet.posPrinterName.isNullOrBlank()) {
                                        Text(
                                            "POS Printer: ${outlet.posPrinterName}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                                IconButton(onClick = { viewModel.deleteOutlet(outlet) }) {
                                    Icon(
                                        imageVector = Icons.Filled.DeleteOutline,
                                        contentDescription = "Delete outlet ${outlet.name}",
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                            HorizontalDivider()
                        }
                    }

                    OutlinedButton(
                        onClick = { showAddOutletDialog = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Add Store Outlet")
                    }
                }
            }

            // 4. Bluetooth Thermal Printer Pairing & POS Hardware Service
            item {
                val (printerStatusText, printerStatusOk) = when (val st = printerConnectionState) {
                    is PrinterConnectionState.Scanning -> "SCANNING..." to true
                    is PrinterConnectionState.Pairing -> "PAIRING..." to true
                    is PrinterConnectionState.Printing -> "PRINTING..." to true
                    is PrinterConnectionState.Ready -> "READY • ${st.deviceName}" to true
                    is PrinterConnectionState.Error -> "ERROR" to false
                    is PrinterConnectionState.Idle -> {
                        if (settings.defaultPrinterName.isNotBlank()) {
                            "DEFAULT • ${settings.defaultPrinterName}" to true
                        } else if (thermalPrinters.isNotEmpty()) {
                            "${thermalPrinters.size} PAIRED" to true
                        } else {
                            "NO PRINTER" to false
                        }
                    }
                }

                SettingsSectionCard(title = "Bluetooth Thermal Printers & POS", icon = Icons.Filled.Print) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusPill(
                            label = printerStatusText,
                            containerColor = if (printerStatusOk) {
                                StatusLiveGreen.copy(alpha = 0.16f)
                            } else {
                                StatusOfflineAmber.copy(alpha = 0.16f)
                            },
                            contentColor = if (printerStatusOk) StatusLiveGreen else StatusOfflineAmber,
                        )
                        IconButton(onClick = { viewModel.refreshHardwareAndPermissions() }) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Refresh Bluetooth printers")
                        }
                    }

                    SettingSwitchRow(
                        title = "Auto-Print Customer Receipt",
                        subtitle = "Automatically print an ESC/POS thermal receipt immediately after every processed UPI payment",
                        checked = settings.autoPrintReceipt,
                        onCheckedChange = viewModel::toggleAutoPrintReceipt,
                        testTag = "auto_print_receipt_switch",
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Paper Roll",
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.weight(1f),
                        )
                        FilterChip(
                            selected = settings.printerPaperWidthMm == 58,
                            onClick = { viewModel.updatePrinterPaperWidth(58) },
                            label = { Text("58mm") },
                            modifier = Modifier.testTag("paper_width_58"),
                        )
                        FilterChip(
                            selected = settings.printerPaperWidthMm == 80,
                            onClick = { viewModel.updatePrinterPaperWidth(80) },
                            label = { Text("80mm") },
                            modifier = Modifier.testTag("paper_width_80"),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilledTonalButton(
                            onClick = {
                                if (isScanningPrinters) {
                                    viewModel.stopBluetoothPrinterScan()
                                } else if (!viewModel.hasBluetoothPermissions() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                    pendingBtScanAfterGrant = true
                                    btPermissionLauncher.launch(viewModel.requiredBluetoothPermissions())
                                } else {
                                    viewModel.startBluetoothPrinterScan()
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("scan_bt_printers_button"),
                        ) {
                            Icon(Icons.Filled.BluetoothSearching, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (isScanningPrinters) "Stop Scan" else "Scan Printers", maxLines = 1)
                        }

                        OutlinedButton(
                            onClick = { viewModel.openBluetoothSettings(context) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Filled.Bluetooth, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("BT Settings", maxLines = 1)
                        }
                    }

                    if (discoveredPrinters.isNotEmpty()) {
                        HorizontalDivider()
                        Text("Nearby Discovered Printers (${discoveredPrinters.size})", style = MaterialTheme.typography.titleSmall)
                        discoveredPrinters.forEach { device ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(device.name, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        "${device.deviceClass} • ${device.address}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                FilledTonalButton(
                                    onClick = { viewModel.pairBluetoothPrinter(device) },
                                    modifier = Modifier.testTag("pair_printer_${device.address}"),
                                ) {
                                    Text("Pair")
                                }
                            }
                        }
                    }

                    HorizontalDivider()
                    Text("Paired Thermal Printers (${thermalPrinters.size})", style = MaterialTheme.typography.titleSmall)

                    if (thermalPrinters.isEmpty()) {
                        Text(
                            text = "No paired Bluetooth ESC/POS printers found. Tap 'Scan Printers' to pair a 58mm/80mm thermal printer, or use Android System Print / PDF.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        thermalPrinters.forEach { printer ->
                            val isDefault = settings.defaultPrinterAddress.equals(printer.address, ignoreCase = true)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Bluetooth,
                                        contentDescription = null,
                                        tint = if (isDefault) StatusLiveGreen else MaterialTheme.colorScheme.primary,
                                    )
                                    Column {
                                        Text(
                                            text = if (isDefault) "${printer.name} (Active)" else printer.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (isDefault) FontWeight.SemiBold else FontWeight.Normal,
                                        )
                                        Text(
                                            "${printer.deviceClass} • ${printer.address}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    TextButton(
                                        onClick = { viewModel.selectDefaultThermalPrinter(printer) },
                                    ) {
                                        Text(if (isDefault) "Assigned" else "Use")
                                    }
                                    TextButton(
                                        onClick = { viewModel.printTestThermalReceipt(printer) },
                                        enabled = !busy,
                                        modifier = Modifier.testTag("test_print_${printer.address}"),
                                    ) {
                                        Text("Test")
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider()
                    Text("Detected Soundbox Audio Outputs", style = MaterialTheme.typography.titleSmall)
                    audioOutputs.forEach { route ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Speaker,
                                contentDescription = null,
                                tint = if (route.externalHardware) StatusLiveGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            Text("${route.name} (${route.typeLabel})", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            // 5. QuickBooks & Xero Accounting API Integration (Manual & Auto-Sync)
            item {
                SettingsSectionCard(title = "QuickBooks & Xero Accounting", icon = Icons.Filled.AccountBalance) {
                    SettingSwitchRow(
                        title = "Auto-Sync New Payments",
                        subtitle = "Automatically push every captured UPI transaction to ${settings.autoSyncProvider.displayName}",
                        checked = settings.autoSyncAccountingEnabled,
                        onCheckedChange = viewModel::toggleAutoSyncAccounting,
                        testTag = "auto_sync_accounting_switch",
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AccountingProvider.entries.forEach { provider ->
                            FilterChip(
                                selected = settings.autoSyncProvider == provider,
                                onClick = { viewModel.setAutoSyncProvider(provider) },
                                label = { Text(provider.displayName, maxLines = 1) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("auto_sync_provider_${provider.name.lowercase()}"),
                            )
                        }
                    }

                    HorizontalDivider()

                    val qbConfigured = viewModel.isQuickBooksConfigured(accountingTokens)
                    val qbHasOAuth = accountingTokens.qbAccessToken.isNotBlank()
                    AccountingProviderBlock(
                        provider = AccountingProvider.QUICKBOOKS,
                        configured = qbConfigured,
                        oauthConnected = qbHasOAuth,
                        busy = busy,
                        exportLabel = "Export IIF",
                        onConnectOAuth = { viewModel.launchAccountingOAuth(context, AccountingProvider.QUICKBOOKS) },
                        onVerifyAuth = { viewModel.verifyAccountingConnection(AccountingProvider.QUICKBOOKS) },
                        onDisconnectOAuth = { viewModel.disconnectAccounting(AccountingProvider.QUICKBOOKS) },
                        onPushApi = { viewModel.syncToAccountingApi(AccountingProvider.QUICKBOOKS) },
                        onExportFile = { viewModel.exportAccountingBatch(context, AccountingProvider.QUICKBOOKS) },
                    )

                    HorizontalDivider()

                    val xeroConfigured = viewModel.isXeroConfigured(accountingTokens)
                    val xeroHasOAuth = accountingTokens.xeroAccessToken.isNotBlank()
                    AccountingProviderBlock(
                        provider = AccountingProvider.XERO,
                        configured = xeroConfigured,
                        oauthConnected = xeroHasOAuth,
                        busy = busy,
                        exportLabel = "Export CSV",
                        onConnectOAuth = { viewModel.launchAccountingOAuth(context, AccountingProvider.XERO) },
                        onVerifyAuth = { viewModel.verifyAccountingConnection(AccountingProvider.XERO) },
                        onDisconnectOAuth = { viewModel.disconnectAccounting(AccountingProvider.XERO) },
                        onPushApi = { viewModel.syncToAccountingApi(AccountingProvider.XERO) },
                        onExportFile = { viewModel.exportAccountingBatch(context, AccountingProvider.XERO) },
                    )

                    if (syncLogs.isNotEmpty()) {
                        HorizontalDivider()
                        Text("Recent Reconciliation Logs", style = MaterialTheme.typography.titleSmall)
                        syncLogs.take(5).forEach { log ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "${log.provider} • ${log.action} (${log.recordCount} items)",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        "${log.message} • ${formatTimestamp(log.createdAt?.toDate())}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                StatusPill(
                                    label = log.status,
                                    containerColor = if (log.status == "FAILED") {
                                        MaterialTheme.colorScheme.errorContainer
                                    } else {
                                        MaterialTheme.colorScheme.primaryContainer
                                    },
                                    contentColor = if (log.status == "FAILED") {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // 6. Account & Sign Out
            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Signed-In Merchant Account", style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = userEmail ?: "Google Authenticated Merchant",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedButton(
                            onClick = onSignOutClick,
                            modifier = Modifier.testTag("sign_out_button"),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Sign Out")
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }

    if (showAddOutletDialog) {
        AddOutletDialog(
            onDismiss = { showAddOutletDialog = false },
            onSave = { name, code, city, address, gstin, taxBps ->
                viewModel.createOutlet(name, code, city, address, gstin, taxBps)
                showAddOutletDialog = false
            },
        )
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            content()
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = if (testTag != null) Modifier.testTag(testTag) else Modifier,
        )
    }
}

@Composable
private fun AccountingProviderBlock(
    provider: AccountingProvider,
    configured: Boolean,
    oauthConnected: Boolean,
    busy: Boolean,
    exportLabel: String,
    onConnectOAuth: () -> Unit,
    onVerifyAuth: () -> Unit,
    onDisconnectOAuth: () -> Unit,
    onPushApi: () -> Unit,
    onExportFile: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(provider.displayName, style = MaterialTheme.typography.titleSmall)
            StatusPill(
                label = when {
                    oauthConnected -> "OAUTH CONNECTED"
                    configured -> "API READY"
                    else -> "SECRETS NEEDED"
                },
                containerColor = if (configured) StatusLiveGreen.copy(alpha = 0.16f) else StatusOfflineAmber.copy(alpha = 0.16f),
                contentColor = if (configured) StatusLiveGreen else StatusOfflineAmber,
            )
        }
        Text(
            text = when {
                oauthConnected -> "OAuth2 PKCE session active with automatic token refresh. Ready for manual or automatic sync."
                configured -> "REST API credentials loaded via BuildConfig. Verify auth or push unreconciled UPI receipts."
                else -> "Add ${provider.name} credentials in AI Studio Secrets for OAuth2 / REST API sync, or export a batch file below."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onPushApi,
                enabled = !busy,
                modifier = Modifier
                    .weight(1f)
                    .testTag("sync_${provider.name.lowercase()}_button"),
            ) {
                Icon(Icons.Filled.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Push Sync", maxLines = 1)
            }
            OutlinedButton(
                onClick = onExportFile,
                enabled = !busy,
                modifier = Modifier
                    .weight(1f)
                    .testTag("export_${provider.name.lowercase()}_button"),
            ) {
                Icon(Icons.Filled.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(exportLabel, maxLines = 1)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = onConnectOAuth,
                modifier = Modifier.testTag("oauth_${provider.name.lowercase()}_button"),
            ) {
                Text(if (oauthConnected) "Re-Authorize OAuth2" else "Authorize OAuth2")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = onVerifyAuth,
                    enabled = !busy,
                    modifier = Modifier.testTag("verify_${provider.name.lowercase()}_button"),
                ) {
                    Text("Test Auth")
                }
                if (oauthConnected) {
                    TextButton(onClick = onDisconnectOAuth) {
                        Text("Disconnect", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}
