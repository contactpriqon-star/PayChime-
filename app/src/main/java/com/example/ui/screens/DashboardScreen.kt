package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Storefront
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.AppThemeMode
import com.example.data.model.DateRangePreset
import com.example.data.model.Outlet
import com.example.data.model.UiState
import com.example.soundbox.SoundboxEventBus
import com.example.tax.TaxCalculator
import com.example.tax.formatInr
import com.example.tax.formatTaxRate
import com.example.ui.components.InteractiveRevenueChart
import com.example.ui.components.KpiMetricCard
import com.example.ui.components.OutletPerformanceRow
import com.example.ui.components.StatusPill
import com.example.ui.components.UpiChannelDonutChart
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.SoundboxGoldGlow
import com.example.ui.theme.SoundboxHeroDeep
import com.example.ui.theme.SoundboxHeroMid
import com.example.ui.theme.StatusLiveGreen
import com.example.ui.theme.StatusOfflineAmber
import com.example.viewmodel.PayChimeViewModel
import kotlin.math.roundToLong

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    viewModel: PayChimeViewModel,
    onNavigateToLedger: () -> Unit,
    onNavigateToSettings: () -> Unit,
) {
    val context = LocalContext.current
    val outletsState by viewModel.outletsState.collectAsStateWithLifecycle()
    val selectedOutletId by viewModel.selectedOutletId.collectAsStateWithLifecycle()
    val selectedDateRange by viewModel.selectedDateRangePreset.collectAsStateWithLifecycle()
    val analytics by viewModel.analytics.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val offlineQueue by viewModel.offlineQueue.collectAsStateWithLifecycle()
    val syncCacheSummary by viewModel.syncCacheSummary.collectAsStateWithLifecycle()
    val isOffline by viewModel.effectiveOfflineMode.collectAsStateWithLifecycle()
    val hasNotifAccess by viewModel.notificationAccessGranted.collectAsStateWithLifecycle()

    val outlets = (outletsState as? UiState.Success)?.data.orEmpty()
    val selectedOutletName = outlets.firstOrNull { it.id == selectedOutletId }?.name ?: "All Outlets"

    var showTestAlertDialog by remember { mutableStateOf(false) }
    var showAddOutletDialog by remember { mutableStateOf(false) }
    var showDateRangePicker by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 840.dp)
                .align(Alignment.TopCenter),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // 1. Soundbox Command Hero Card
            item {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    shadowElevation = 6.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.linearGradient(
                                    colors = listOf(SoundboxHeroDeep, SoundboxHeroMid)
                                )
                            )
                            .padding(20.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            val systemDark = isSystemInDarkTheme()
                            val isDarkNow = when (settings.themeMode) {
                                AppThemeMode.SYSTEM -> systemDark
                                AppThemeMode.LIGHT -> false
                                AppThemeMode.DARK -> true
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                StatusPill(
                                    label = if (hasNotifAccess) "SOUNDBOX ACTIVE" else "ACCESS NEEDED",
                                    containerColor = if (hasNotifAccess) {
                                        StatusLiveGreen.copy(alpha = 0.22f)
                                    } else {
                                        SoundboxGoldGlow.copy(alpha = 0.22f)
                                    },
                                    contentColor = if (hasNotifAccess) Color(0xFF6EE7B7) else Color(0xFFFDE68A),
                                    dotColor = if (hasNotifAccess) StatusLiveGreen else SoundboxGoldGlow,
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    StatusPill(
                                        label = "${settings.chimePreset.displayName} • ${settings.voiceLanguage.localeTag}",
                                        containerColor = Color.White.copy(alpha = 0.12f),
                                        contentColor = Color.White.copy(alpha = 0.9f),
                                    )
                                    IconButton(
                                        onClick = { viewModel.toggleQuickDarkTheme(isDarkNow) },
                                        modifier = Modifier.testTag("dashboard_theme_toggle_button"),
                                    ) {
                                        Icon(
                                            imageVector = if (isDarkNow) Icons.Filled.LightMode else Icons.Filled.DarkMode,
                                            contentDescription = if (isDarkNow) "Switch to Light Theme" else "Switch to Dark Theme",
                                            tint = Color.White,
                                        )
                                    }
                                }
                            }

                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "Today's UPI Revenue ($selectedOutletName)",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White.copy(alpha = 0.78f),
                                )
                                Text(
                                    text = formatInr(analytics.todayRevenuePaise),
                                    style = MaterialTheme.typography.displaySmall,
                                    fontFamily = MonoFontFamily,
                                    color = Color.White,
                                )
                                Text(
                                    text = "${analytics.todayCount} payments received today • Avg ${formatInr(analytics.averageTicketPaise)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFFA7F3D0),
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Button(
                                    onClick = { showTestAlertDialog = true },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = SoundboxGoldGlow,
                                        contentColor = Color(0xFF291600),
                                    ),
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("test_soundbox_button"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.VolumeUp,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Test / Log UPI", maxLines = 1)
                                }

                                if (!hasNotifAccess) {
                                    OutlinedButton(
                                        onClick = { SoundboxEventBus.openNotificationAccessSettings(context) },
                                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.45f)),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier
                                            .height(48.dp)
                                            .testTag("enable_notification_access_button"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.NotificationsOff,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Enable Listener")
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = onNavigateToSettings,
                                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier
                                            .height(48.dp)
                                            .testTag("sound_studio_shortcut"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.NotificationsActive,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Audio")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 2. Offline Mode & DataStore Pending Sync Status Banner
            val pendingFsCount = maxOf(offlineQueue.size, syncCacheSummary.pendingFirestoreCount)
            val pendingAccCount = syncCacheSummary.pendingAccountingCount + syncCacheSummary.failedCount
            if (isOffline || pendingFsCount > 0 || pendingAccCount > 0) {
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = StatusOfflineAmber.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, StatusOfflineAmber.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.CloudOff,
                                contentDescription = "Offline sync status",
                                tint = StatusOfflineAmber,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (isOffline) "Offline Mode • DataStore Cache Active" else "Pending Cloud & Accounting Sync",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "$pendingFsCount Firestore pending • $pendingAccCount QuickBooks/Xero pending. Voice alerts continue offline.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if ((pendingFsCount > 0 || pendingAccCount > 0) && !isOffline) {
                                FilledTonalButton(
                                    onClick = { viewModel.flushOfflineQueueNow() },
                                    modifier = Modifier.testTag("sync_offline_queue_button"),
                                ) {
                                    Icon(Icons.Filled.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Sync All")
                                }
                            }
                        }
                    }
                }
            }

            // 3. Multi-Outlet Switcher Strip
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Merchant Outlets",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        TextButton(
                            onClick = { showAddOutletDialog = true },
                            modifier = Modifier.testTag("add_outlet_button"),
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Add Outlet")
                        }
                    }

                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            FilterChip(
                                selected = selectedOutletId == null,
                                onClick = { viewModel.selectOutletFilter(null) },
                                label = { Text("All Outlets (${outlets.size})") },
                                leadingIcon = {
                                    Icon(Icons.Filled.Storefront, contentDescription = null, modifier = Modifier.size(16.dp))
                                },
                                modifier = Modifier.testTag("outlet_chip_all"),
                            )
                        }
                        items(outlets, key = { it.id }) { outlet ->
                            FilterChip(
                                selected = selectedOutletId == outlet.id,
                                onClick = { viewModel.selectOutletFilter(outlet.id) },
                                label = { Text("${outlet.name} (${outlet.code})") },
                                modifier = Modifier.testTag("outlet_chip_${outlet.id}"),
                            )
                        }
                    }
                }
            }

            // 3b. Date Range Filter Strip (Queries Local Room SQLite DB)
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Date Range Filter",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        StatusPill(
                            label = "Room DB • ${analytics.roomCachedCount} rows",
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }

                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(DateRangePreset.entries) { preset ->
                            val isSelected = selectedDateRange == preset
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    if (preset == DateRangePreset.CUSTOM) {
                                        showDateRangePicker = true
                                    } else {
                                        viewModel.selectDateRangePreset(preset)
                                    }
                                },
                                label = {
                                    Text(
                                        if (preset == DateRangePreset.CUSTOM && isSelected) {
                                            analytics.rangeLabel
                                        } else {
                                            preset.label
                                        }
                                    )
                                },
                                leadingIcon = if (preset == DateRangePreset.CUSTOM) {
                                    {
                                        Icon(
                                            imageVector = Icons.Filled.CalendarMonth,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                } else null,
                                modifier = Modifier.testTag("date_range_chip_${preset.name.lowercase()}"),
                            )
                        }
                    }
                }
            }

            // 4. KPI Grid (2x2)
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        KpiMetricCard(
                            title = "${analytics.rangeLabel} Revenue",
                            value = formatInr(analytics.totalRevenuePaise, includeDecimals = false),
                            subtitle = "${analytics.totalCount} Room DB receipt(s)",
                            icon = Icons.Filled.AccountBalanceWallet,
                            accentColor = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        KpiMetricCard(
                            title = "Avg Ticket",
                            value = formatInr(analytics.averageTicketPaise, includeDecimals = false),
                            subtitle = "Per UPI transaction",
                            icon = Icons.Filled.TrendingUp,
                            accentColor = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        KpiMetricCard(
                            title = "Active Stores",
                            value = "${outlets.count { it.active }}",
                            subtitle = if (outlets.isEmpty()) "Add your first outlet" else "Multi-outlet live sync",
                            icon = Icons.Filled.Storefront,
                            accentColor = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.weight(1f),
                        )
                        KpiMetricCard(
                            title = "Pending Sync",
                            value = "${analytics.unreconciledCount}",
                            subtitle = "Ready for QB / Xero",
                            icon = Icons.Filled.ReceiptLong,
                            accentColor = StatusOfflineAmber,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // 5. Interactive Room-Backed Revenue Analytics Chart
            item {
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
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Revenue Analytics (${analytics.rangeLabel})",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Storage,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = "Room SQLite • $selectedOutletName",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            TextButton(onClick = onNavigateToLedger) {
                                Text("Full Log")
                            }
                        }
                        InteractiveRevenueChart(
                            buckets = analytics.dailyTrend,
                            rangeLabel = analytics.rangeLabel,
                        )
                    }
                }
            }

            // 6. Store-by-Store Revenue Comparison
            item {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Outlet Performance (${analytics.rangeLabel})",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        if (analytics.outletBreakdown.isEmpty()) {
                            Text(
                                text = "Capture or test a UPI payment alert to see store-by-store revenue comparison in real time.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            val maxRev = analytics.outletBreakdown.maxOfOrNull { it.revenuePaise } ?: 1L
                            analytics.outletBreakdown.forEach { perf ->
                                OutletPerformanceRow(
                                    item = perf,
                                    maxRevenue = maxRev,
                                    onClick = { viewModel.selectOutletFilter(perf.outletId) },
                                )
                            }
                        }
                    }
                }
            }

            // 7. UPI Channel Distribution Donut Chart
            if (analytics.upiAppBreakdown.isNotEmpty()) {
                item {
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
                            Text(
                                text = "Collections by UPI Channel (${analytics.rangeLabel})",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            UpiChannelDonutChart(slices = analytics.upiAppBreakdown)
                        }
                    }
                }
            }
        }
    }

    if (showDateRangePicker) {
        val dateRangeState = rememberDateRangePickerState()
        DatePickerDialog(
            onDismissRequest = { showDateRangePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        val start = dateRangeState.selectedStartDateMillis
                        val end = dateRangeState.selectedEndDateMillis ?: start
                        if (start != null && end != null) {
                            viewModel.setCustomDateRange(start, end)
                        }
                        showDateRangePicker = false
                    },
                    enabled = dateRangeState.selectedStartDateMillis != null,
                    modifier = Modifier.testTag("confirm_custom_date_range"),
                ) {
                    Text("Apply Range")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDateRangePicker = false }) {
                    Text("Cancel")
                }
            },
        ) {
            DateRangePicker(
                state = dateRangeState,
                title = {
                    Text(
                        text = "Select Analytics Date Range",
                        modifier = Modifier.padding(start = 20.dp, top = 16.dp),
                        style = MaterialTheme.typography.titleMedium,
                    )
                },
                modifier = Modifier.height(460.dp),
            )
        }
    }

    if (showTestAlertDialog) {
        TestSoundboxDialog(
            outlets = outlets,
            defaultOutletId = selectedOutletId ?: settings.activeOutletId,
            onDismiss = { showTestAlertDialog = false },
            onTriggerDirect = { amountPaise, payer, app, utr, outletId ->
                viewModel.capturePaymentAlert(
                    amountPaise = amountPaise,
                    payerName = payer,
                    payerVpa = null,
                    upiApp = app,
                    utrNumber = utr,
                    outletId = outletId,
                    sourceMode = "TEST_ALERT",
                )
                showTestAlertDialog = false
            },
            onParseRawText = { rawText, outletId ->
                viewModel.parseAndTriggerRawNotification(rawText, outletId)
                showTestAlertDialog = false
            },
        )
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
private fun TestSoundboxDialog(
    outlets: List<Outlet>,
    defaultOutletId: String,
    onDismiss: () -> Unit,
    onTriggerDirect: (Long, String, String, String, String?) -> Unit,
    onParseRawText: (String, String?) -> Unit,
) {
    var tabIndex by remember { mutableIntStateOf(0) }
    var amountText by remember { mutableStateOf("450.00") }
    var payerName by remember { mutableStateOf("Ananya Verma") }
    var selectedApp by remember { mutableStateOf("Google Pay") }
    var rawNotification by remember {
        mutableStateOf("Received Rs. 1,250.00 from Vikram Rao (vikram@okhdfcbank) via PhonePe UPI. Ref: 433910284756")
    }
    var chosenOutletId by remember { mutableStateOf(defaultOutletId.ifBlank { outlets.firstOrNull()?.id ?: "" }) }
    val apps = listOf("Google Pay", "PhonePe", "Paytm", "BHIM UPI", "BharatPe", "Amazon Pay")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Soundbox Payment Trigger") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TabRow(selectedTabIndex = tabIndex) {
                    Tab(selected = tabIndex == 0, onClick = { tabIndex = 0 }, text = { Text("Quick Alert") })
                    Tab(selected = tabIndex == 1, onClick = { tabIndex = 1 }, text = { Text("Parse Raw UPI") })
                }

                if (outlets.isNotEmpty()) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(outlets, key = { it.id }) { outlet ->
                            FilterChip(
                                selected = chosenOutletId == outlet.id,
                                onClick = { chosenOutletId = outlet.id },
                                label = { Text(outlet.name) },
                            )
                        }
                    }
                }

                if (tabIndex == 0) {
                    OutlinedTextField(
                        value = amountText,
                        onValueChange = { amountText = it },
                        label = { Text("Amount (INR)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("test_amount_input"),
                    )
                    OutlinedTextField(
                        value = payerName,
                        onValueChange = { payerName = it },
                        label = { Text("Payer Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("test_payer_input"),
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(apps) { app ->
                            FilterChip(
                                selected = selectedApp == app,
                                onClick = { selectedApp = app },
                                label = { Text(app) },
                            )
                        }
                    }
                } else {
                    Text(
                        text = "Paste any real UPI notification text to test the parser, chime, and voice announcer:",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = rawNotification,
                        onValueChange = { rawNotification = it },
                        label = { Text("Raw Notification Text") },
                        minLines = 3,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth().testTag("raw_notification_input"),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val targetOutlet = chosenOutletId.ifBlank { null }
                    if (tabIndex == 0) {
                        val paise = ((amountText.replace(",", "").toDoubleOrNull() ?: 0.0) * 100.0).roundToLong()
                        val utr = "UTR${System.currentTimeMillis().toString().takeLast(9)}"
                        onTriggerDirect(paise, payerName, selectedApp, utr, targetOutlet)
                    } else {
                        onParseRawText(rawNotification, targetOutlet)
                    }
                },
                modifier = Modifier.testTag("confirm_soundbox_trigger"),
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Play & Log")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
fun AddOutletDialog(
    onDismiss: () -> Unit,
    onSave: (String, String, String, String, String, Long) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var city by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var gstin by remember { mutableStateOf("") }
    var taxBps by remember { mutableLongStateOf(1800L) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Merchant Outlet") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Store Name *") },
                    placeholder = { Text("e.g. Koramangala Flagship") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("outlet_name_input"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it },
                        label = { Text("Code *") },
                        placeholder = { Text("BLR-01") },
                        singleLine = true,
                        modifier = Modifier.weight(1f).testTag("outlet_code_input"),
                    )
                    OutlinedTextField(
                        value = city,
                        onValueChange = { city = it },
                        label = { Text("City *") },
                        placeholder = { Text("Bengaluru") },
                        singleLine = true,
                        modifier = Modifier.weight(1f).testTag("outlet_city_input"),
                    )
                }
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    label = { Text("Address") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = gstin,
                    onValueChange = { gstin = it.uppercase() },
                    label = { Text("Outlet GSTIN (Optional)") },
                    placeholder = { Text("29ABCDE1234F1Z5") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Default GST Slab", style = MaterialTheme.typography.labelMedium)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(TaxCalculator.STANDARD_GST_SLABS_BPS) { slab ->
                        FilterChip(
                            selected = taxBps == slab,
                            onClick = { taxBps = slab },
                            label = { Text(formatTaxRate(slab)) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(name, code, city, address, gstin, taxBps) },
                enabled = name.isNotBlank() && code.isNotBlank() && city.isNotBlank(),
                modifier = Modifier.testTag("save_outlet_button"),
            ) {
                Text("Create Outlet")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
