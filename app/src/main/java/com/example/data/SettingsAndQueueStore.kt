package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.AccountingProvider
import com.example.data.model.AppThemeMode
import com.example.data.model.ChimePreset
import com.example.data.model.SoundboxSettings
import com.example.data.model.VoiceLanguage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.payChimeDataStore: DataStore<Preferences> by preferencesDataStore(name = "paychime_prefs")

data class AccountingTokenBundle(
    val qbAccessToken: String = "",
    val qbRefreshToken: String = "",
    val qbRealmId: String = "",
    val xeroAccessToken: String = "",
    val xeroRefreshToken: String = "",
    val xeroTenantId: String = "",
    val pendingOAuthState: String = "",
    val pendingPkceVerifier: String = "",
)

class SettingsAndQueueStore(context: Context) {
    private val appContext = context.applicationContext
    private val dataStore = appContext.payChimeDataStore

    private object Keys {
        val ACTIVE_OUTLET_ID = stringPreferencesKey("active_outlet_id")
        val ACTIVE_OUTLET_NAME = stringPreferencesKey("active_outlet_name")
        val CHIME_PRESET = stringPreferencesKey("chime_preset")
        val CUSTOM_AUDIO_URI = stringPreferencesKey("custom_audio_uri")
        val CUSTOM_AUDIO_LABEL = stringPreferencesKey("custom_audio_label")
        val VOICE_ENABLED = booleanPreferencesKey("voice_enabled")
        val VOICE_LANGUAGE = stringPreferencesKey("voice_language")
        val SPEECH_RATE = floatPreferencesKey("speech_rate")
        val BOOST_VOLUME = booleanPreferencesKey("boost_volume")
        val VIBRATE_ON_PAYMENT = booleanPreferencesKey("vibrate_on_payment")
        val AUTO_GENERATE_INVOICE = booleanPreferencesKey("auto_generate_invoice")
        val OFFLINE_MODE_ENABLED = booleanPreferencesKey("offline_mode_enabled")
        val AUTO_SYNC_ACCOUNTING = booleanPreferencesKey("auto_sync_accounting")
        val AUTO_SYNC_PROVIDER = stringPreferencesKey("auto_sync_provider")
        val DAILY_SUMMARY_ENABLED = booleanPreferencesKey("daily_summary_enabled")
        val DAILY_SUMMARY_HOUR = intPreferencesKey("daily_summary_hour")
        val DAILY_SUMMARY_MINUTE = intPreferencesKey("daily_summary_minute")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DYNAMIC_COLOR_ENABLED = booleanPreferencesKey("dynamic_color_enabled")
        val AUTO_PRINT_RECEIPT = booleanPreferencesKey("auto_print_receipt")
        val DEFAULT_PRINTER_NAME = stringPreferencesKey("default_printer_name")
        val DEFAULT_PRINTER_ADDRESS = stringPreferencesKey("default_printer_address")
        val PRINTER_PAPER_WIDTH_MM = intPreferencesKey("printer_paper_width_mm")

        // Accounting OAuth session metadata (app-private storage)
        val QB_ACCESS_TOKEN = stringPreferencesKey("qb_access_token")
        val QB_REFRESH_TOKEN = stringPreferencesKey("qb_refresh_token")
        val QB_REALM_ID = stringPreferencesKey("qb_realm_id")
        val XERO_ACCESS_TOKEN = stringPreferencesKey("xero_access_token")
        val XERO_REFRESH_TOKEN = stringPreferencesKey("xero_refresh_token")
        val XERO_TENANT_ID = stringPreferencesKey("xero_tenant_id")
        val OAUTH_PENDING_STATE = stringPreferencesKey("oauth_pending_state")
        val OAUTH_PENDING_VERIFIER = stringPreferencesKey("oauth_pending_verifier")
    }

    val settingsFlow: Flow<SoundboxSettings> = dataStore.data.map { prefs ->
        SoundboxSettings(
            activeOutletId = prefs[Keys.ACTIVE_OUTLET_ID] ?: "",
            activeOutletName = prefs[Keys.ACTIVE_OUTLET_NAME] ?: "Main Counter",
            chimePreset = ChimePreset.fromRaw(prefs[Keys.CHIME_PRESET]),
            customAudioUri = prefs[Keys.CUSTOM_AUDIO_URI] ?: "",
            customAudioLabel = prefs[Keys.CUSTOM_AUDIO_LABEL] ?: "",
            voiceEnabled = prefs[Keys.VOICE_ENABLED] ?: true,
            voiceLanguage = VoiceLanguage.fromRaw(prefs[Keys.VOICE_LANGUAGE]),
            speechRate = (prefs[Keys.SPEECH_RATE] ?: 1.0f).coerceIn(0.6f, 1.5f),
            boostVolume = prefs[Keys.BOOST_VOLUME] ?: true,
            vibrateOnPayment = prefs[Keys.VIBRATE_ON_PAYMENT] ?: true,
            autoGenerateInvoice = prefs[Keys.AUTO_GENERATE_INVOICE] ?: false,
            offlineModeEnabled = prefs[Keys.OFFLINE_MODE_ENABLED] ?: false,
            autoSyncAccountingEnabled = prefs[Keys.AUTO_SYNC_ACCOUNTING] ?: false,
            autoSyncProvider = AccountingProvider.fromRaw(prefs[Keys.AUTO_SYNC_PROVIDER]),
            dailySummaryEnabled = prefs[Keys.DAILY_SUMMARY_ENABLED] ?: true,
            dailySummaryHour = (prefs[Keys.DAILY_SUMMARY_HOUR] ?: 21).coerceIn(0, 23),
            dailySummaryMinute = (prefs[Keys.DAILY_SUMMARY_MINUTE] ?: 0).coerceIn(0, 59),
            themeMode = AppThemeMode.fromRaw(prefs[Keys.THEME_MODE]),
            dynamicColorEnabled = prefs[Keys.DYNAMIC_COLOR_ENABLED] ?: true,
            autoPrintReceipt = prefs[Keys.AUTO_PRINT_RECEIPT] ?: false,
            defaultPrinterName = prefs[Keys.DEFAULT_PRINTER_NAME] ?: "",
            defaultPrinterAddress = prefs[Keys.DEFAULT_PRINTER_ADDRESS] ?: "",
            printerPaperWidthMm = if ((prefs[Keys.PRINTER_PAPER_WIDTH_MM] ?: 58) == 80) 80 else 58,
        )
    }

    val accountingTokensFlow: Flow<AccountingTokenBundle> = dataStore.data.map { prefs ->
        AccountingTokenBundle(
            qbAccessToken = prefs[Keys.QB_ACCESS_TOKEN] ?: "",
            qbRefreshToken = prefs[Keys.QB_REFRESH_TOKEN] ?: "",
            qbRealmId = prefs[Keys.QB_REALM_ID] ?: "",
            xeroAccessToken = prefs[Keys.XERO_ACCESS_TOKEN] ?: "",
            xeroRefreshToken = prefs[Keys.XERO_REFRESH_TOKEN] ?: "",
            xeroTenantId = prefs[Keys.XERO_TENANT_ID] ?: "",
            pendingOAuthState = prefs[Keys.OAUTH_PENDING_STATE] ?: "",
            pendingPkceVerifier = prefs[Keys.OAUTH_PENDING_VERIFIER] ?: "",
        )
    }

    suspend fun getCurrentSettings(): SoundboxSettings = settingsFlow.first()

    suspend fun getAccountingTokens(): AccountingTokenBundle = accountingTokensFlow.first()

    suspend fun updateSettings(transform: (SoundboxSettings) -> SoundboxSettings) {
        dataStore.edit { prefs ->
            val current = SoundboxSettings(
                activeOutletId = prefs[Keys.ACTIVE_OUTLET_ID] ?: "",
                activeOutletName = prefs[Keys.ACTIVE_OUTLET_NAME] ?: "Main Counter",
                chimePreset = ChimePreset.fromRaw(prefs[Keys.CHIME_PRESET]),
                customAudioUri = prefs[Keys.CUSTOM_AUDIO_URI] ?: "",
                customAudioLabel = prefs[Keys.CUSTOM_AUDIO_LABEL] ?: "",
                voiceEnabled = prefs[Keys.VOICE_ENABLED] ?: true,
                voiceLanguage = VoiceLanguage.fromRaw(prefs[Keys.VOICE_LANGUAGE]),
                speechRate = prefs[Keys.SPEECH_RATE] ?: 1.0f,
                boostVolume = prefs[Keys.BOOST_VOLUME] ?: true,
                vibrateOnPayment = prefs[Keys.VIBRATE_ON_PAYMENT] ?: true,
                autoGenerateInvoice = prefs[Keys.AUTO_GENERATE_INVOICE] ?: false,
                offlineModeEnabled = prefs[Keys.OFFLINE_MODE_ENABLED] ?: false,
                autoSyncAccountingEnabled = prefs[Keys.AUTO_SYNC_ACCOUNTING] ?: false,
                autoSyncProvider = AccountingProvider.fromRaw(prefs[Keys.AUTO_SYNC_PROVIDER]),
                dailySummaryEnabled = prefs[Keys.DAILY_SUMMARY_ENABLED] ?: true,
                dailySummaryHour = (prefs[Keys.DAILY_SUMMARY_HOUR] ?: 21).coerceIn(0, 23),
                dailySummaryMinute = (prefs[Keys.DAILY_SUMMARY_MINUTE] ?: 0).coerceIn(0, 59),
                themeMode = AppThemeMode.fromRaw(prefs[Keys.THEME_MODE]),
                dynamicColorEnabled = prefs[Keys.DYNAMIC_COLOR_ENABLED] ?: true,
                autoPrintReceipt = prefs[Keys.AUTO_PRINT_RECEIPT] ?: false,
                defaultPrinterName = prefs[Keys.DEFAULT_PRINTER_NAME] ?: "",
                defaultPrinterAddress = prefs[Keys.DEFAULT_PRINTER_ADDRESS] ?: "",
                printerPaperWidthMm = if ((prefs[Keys.PRINTER_PAPER_WIDTH_MM] ?: 58) == 80) 80 else 58,
            )
            val updated = transform(current)
            prefs[Keys.ACTIVE_OUTLET_ID] = updated.activeOutletId
            prefs[Keys.ACTIVE_OUTLET_NAME] = updated.activeOutletName
            prefs[Keys.CHIME_PRESET] = updated.chimePreset.name
            prefs[Keys.CUSTOM_AUDIO_URI] = updated.customAudioUri
            prefs[Keys.CUSTOM_AUDIO_LABEL] = updated.customAudioLabel
            prefs[Keys.VOICE_ENABLED] = updated.voiceEnabled
            prefs[Keys.VOICE_LANGUAGE] = updated.voiceLanguage.name
            prefs[Keys.SPEECH_RATE] = updated.speechRate.coerceIn(0.6f, 1.5f)
            prefs[Keys.BOOST_VOLUME] = updated.boostVolume
            prefs[Keys.VIBRATE_ON_PAYMENT] = updated.vibrateOnPayment
            prefs[Keys.AUTO_GENERATE_INVOICE] = updated.autoGenerateInvoice
            prefs[Keys.OFFLINE_MODE_ENABLED] = updated.offlineModeEnabled
            prefs[Keys.AUTO_SYNC_ACCOUNTING] = updated.autoSyncAccountingEnabled
            prefs[Keys.AUTO_SYNC_PROVIDER] = updated.autoSyncProvider.name
            prefs[Keys.DAILY_SUMMARY_ENABLED] = updated.dailySummaryEnabled
            prefs[Keys.DAILY_SUMMARY_HOUR] = updated.dailySummaryHour.coerceIn(0, 23)
            prefs[Keys.DAILY_SUMMARY_MINUTE] = updated.dailySummaryMinute.coerceIn(0, 59)
            prefs[Keys.THEME_MODE] = updated.themeMode.name
            prefs[Keys.DYNAMIC_COLOR_ENABLED] = updated.dynamicColorEnabled
            prefs[Keys.AUTO_PRINT_RECEIPT] = updated.autoPrintReceipt
            prefs[Keys.DEFAULT_PRINTER_NAME] = updated.defaultPrinterName
            prefs[Keys.DEFAULT_PRINTER_ADDRESS] = updated.defaultPrinterAddress
            prefs[Keys.PRINTER_PAPER_WIDTH_MM] = if (updated.printerPaperWidthMm == 80) 80 else 58
        }
    }

    suspend fun saveOAuthPendingPkce(state: String, verifier: String) {
        dataStore.edit { prefs ->
            prefs[Keys.OAUTH_PENDING_STATE] = state
            prefs[Keys.OAUTH_PENDING_VERIFIER] = verifier
        }
    }

    suspend fun clearOAuthPendingPkce() {
        dataStore.edit { prefs ->
            prefs[Keys.OAUTH_PENDING_STATE] = ""
            prefs[Keys.OAUTH_PENDING_VERIFIER] = ""
        }
    }

    suspend fun saveQuickBooksSession(accessToken: String, refreshToken: String, realmId: String) {
        dataStore.edit { prefs ->
            prefs[Keys.QB_ACCESS_TOKEN] = accessToken
            if (refreshToken.isNotBlank()) prefs[Keys.QB_REFRESH_TOKEN] = refreshToken
            if (realmId.isNotBlank()) prefs[Keys.QB_REALM_ID] = realmId
            prefs[Keys.OAUTH_PENDING_STATE] = ""
            prefs[Keys.OAUTH_PENDING_VERIFIER] = ""
        }
    }

    suspend fun saveXeroSession(accessToken: String, refreshToken: String, tenantId: String) {
        dataStore.edit { prefs ->
            prefs[Keys.XERO_ACCESS_TOKEN] = accessToken
            if (refreshToken.isNotBlank()) prefs[Keys.XERO_REFRESH_TOKEN] = refreshToken
            if (tenantId.isNotBlank()) prefs[Keys.XERO_TENANT_ID] = tenantId
            prefs[Keys.OAUTH_PENDING_STATE] = ""
            prefs[Keys.OAUTH_PENDING_VERIFIER] = ""
        }
    }

    suspend fun clearAccountingSession(provider: AccountingProvider) {
        dataStore.edit { prefs ->
            when (provider) {
                AccountingProvider.QUICKBOOKS -> {
                    prefs[Keys.QB_ACCESS_TOKEN] = ""
                    prefs[Keys.QB_REFRESH_TOKEN] = ""
                    prefs[Keys.QB_REALM_ID] = ""
                }
                AccountingProvider.XERO -> {
                    prefs[Keys.XERO_ACCESS_TOKEN] = ""
                    prefs[Keys.XERO_REFRESH_TOKEN] = ""
                    prefs[Keys.XERO_TENANT_ID] = ""
                }
            }
        }
    }
}
