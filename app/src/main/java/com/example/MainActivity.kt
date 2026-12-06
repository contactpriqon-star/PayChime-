package com.example

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.ViewList
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.accounting.AccountingSyncService
import com.example.auth.GoogleAuthHelper
import com.example.data.MerchantRepository
import com.example.data.SettingsAndQueueStore
import com.example.data.TransactionSyncCacheManager
import com.example.data.model.AppThemeMode
import com.example.data.model.SoundboxSettings
import com.example.pos.BluetoothThermalPrinterService
import com.example.soundbox.SoundboxAudioEngine
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.InvoicingTaxScreen
import com.example.ui.screens.LedgerScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.PayChimeTheme
import com.example.viewmodel.PayChimeViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val _pendingOAuthRedirect = MutableStateFlow<Uri?>(null)
    private val pendingOAuthRedirect: StateFlow<Uri?> = _pendingOAuthRedirect.asStateFlow()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        captureOAuthIntent(intent)
        val rootSettingsStore = SettingsAndQueueStore(applicationContext)
        setContent {
            val rootSettings by rootSettingsStore.settingsFlow
                .collectAsStateWithLifecycle(initialValue = SoundboxSettings())
            val systemDark = isSystemInDarkTheme()
            val darkTheme = when (rootSettings.themeMode) {
                AppThemeMode.SYSTEM -> systemDark
                AppThemeMode.LIGHT -> false
                AppThemeMode.DARK -> true
            }
            PayChimeTheme(
                darkTheme = darkTheme,
                dynamicColor = rootSettings.dynamicColorEnabled,
            ) {
                AppContent(
                    pendingOAuthRedirect = pendingOAuthRedirect,
                    onConsumeOAuthRedirect = { _pendingOAuthRedirect.value = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureOAuthIntent(intent)
    }

    private fun captureOAuthIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme == "paychime" && data.host == "oauth") {
            _pendingOAuthRedirect.value = data
        }
    }
}

private enum class PayChimeTab(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
) {
    DASHBOARD("dashboard", R.string.nav_dashboard, Icons.Filled.Dashboard, Icons.Outlined.Dashboard),
    LEDGER("ledger", R.string.nav_ledger, Icons.Filled.ViewList, Icons.Outlined.ViewList),
    INVOICING("invoicing", R.string.nav_invoicing, Icons.Filled.ReceiptLong, Icons.Outlined.ReceiptLong),
    SETTINGS("settings", R.string.nav_settings, Icons.Filled.Settings, Icons.Outlined.Settings),
}

@Composable
private fun AppContent(
    pendingOAuthRedirect: StateFlow<Uri?>,
    onConsumeOAuthRedirect: () -> Unit,
) {
    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }

    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    val user = currentUser
    if (user == null) {
        AuthScreen(
            onAuthSuccess = { currentUser = Firebase.auth.currentUser }
        )
    } else {
        val uid = user.uid
        // Key by uid so signing out or switching accounts disposes old Firestore listeners cleanly
        key(uid) {
            PayChimeAuthenticatedShell(
                currentUserId = uid,
                userEmail = user.email,
                pendingOAuthRedirect = pendingOAuthRedirect,
                onConsumeOAuthRedirect = onConsumeOAuthRedirect,
                onSignedOut = { currentUser = null },
            )
        }
    }
}

@Composable
private fun PayChimeAuthenticatedShell(
    currentUserId: String,
    userEmail: String?,
    pendingOAuthRedirect: StateFlow<Uri?>,
    onConsumeOAuthRedirect: () -> Unit,
    onSignedOut: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }
    val snackbarHostState = remember { SnackbarHostState() }

    val viewModel: PayChimeViewModel = viewModel(
        key = currentUserId,
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY]) {
                    "APPLICATION_KEY missing from CreationExtras"
                }
                val databaseId = app.getString(R.string.firestore_database_id)
                val db = FirebaseFirestore.getInstance(databaseId)
                val offlineRepo = com.example.data.local.OfflineTransactionRepository(
                    com.example.data.local.PayChimeDatabase.getInstance(app).localTransactionDao()
                )
                val settingsStore = SettingsAndQueueStore(app)
                val syncCacheManager = TransactionSyncCacheManager(app)
                PayChimeViewModel(
                    repository = MerchantRepository(db),
                    offlineTransactionRepository = offlineRepo,
                    settingsStore = settingsStore,
                    syncCacheManager = syncCacheManager,
                    audioEngine = SoundboxAudioEngine(app),
                    accountingService = AccountingSyncService(settingsStore),
                    printerService = BluetoothThermalPrinterService(app),
                    appContext = app,
                    currentUserId = currentUserId,
                )
            }
        }
    )

    var activeTab by rememberSaveable { mutableStateOf(PayChimeTab.DASHBOARD) }
    val bannerMessage by viewModel.bannerMessage.collectAsStateWithLifecycle()
    val oauthRedirectUri by pendingOAuthRedirect.collectAsStateWithLifecycle()

    LaunchedEffect(oauthRedirectUri) {
        val uri = oauthRedirectUri
        if (uri != null) {
            onConsumeOAuthRedirect()
            viewModel.handleOAuthRedirectUri(uri)
        }
    }

    LaunchedEffect(bannerMessage) {
        val msg = bannerMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.dismissBanner()
        }
    }

    // Refresh Notification Access & Bluetooth POS state when returning from Android Settings
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshHardwareAndPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Handle system Back on secondary tabs by returning to Dashboard
    BackHandler(enabled = activeTab != PayChimeTab.DASHBOARD) {
        activeTab = PayChimeTab.DASHBOARD
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (!useRail) {
                    NavigationBar {
                        PayChimeTab.entries.forEach { tab ->
                            val selected = activeTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { activeTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes),
                                    )
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                modifier = Modifier.testTag("nav_${tab.route}"),
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (useRail) {
                    NavigationRail(
                        modifier = Modifier.fillMaxHeight(),
                        containerColor = MaterialTheme.colorScheme.surface,
                    ) {
                        PayChimeTab.entries.forEach { tab ->
                            val selected = activeTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { activeTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes),
                                    )
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                modifier = Modifier.testTag("rail_${tab.route}"),
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    when (activeTab) {
                        PayChimeTab.DASHBOARD -> DashboardScreen(
                            viewModel = viewModel,
                            onNavigateToLedger = { activeTab = PayChimeTab.LEDGER },
                            onNavigateToSettings = { activeTab = PayChimeTab.SETTINGS },
                        )
                        PayChimeTab.LEDGER -> LedgerScreen(viewModel = viewModel)
                        PayChimeTab.INVOICING -> InvoicingTaxScreen(viewModel = viewModel)
                        PayChimeTab.SETTINGS -> SettingsScreen(
                            viewModel = viewModel,
                            userEmail = userEmail,
                            onSignOutClick = {
                                scope.launch {
                                    viewModel.clearLocalSessionCaches()
                                    GoogleAuthHelper.signOut(
                                        credentialManager = credentialManager,
                                        scope = scope,
                                        onSignOutComplete = onSignedOut,
                                    )
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}
