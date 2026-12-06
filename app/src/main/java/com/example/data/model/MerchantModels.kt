package com.example.data.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@Keep
@IgnoreExtraProperties
data class Outlet(
    @DocumentId val id: String = "",
    val userId: String = "",
    val name: String = "",
    val code: String = "",
    val city: String = "",
    val address: String = "",
    val gstin: String = "",
    val defaultTaxRateBps: Long = 1800L, // 1800 bps = 18.00%
    val active: Boolean = true,
    val posPrinterName: String? = null,
    val posPrinterAddress: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class PaymentTransaction(
    @DocumentId val id: String = "",
    val userId: String = "",
    val outletId: String = "",
    val outletName: String = "",
    val amountPaise: Long = 0L,
    val currency: String = "INR",
    val payerName: String = "",
    val payerVpa: String? = null,
    val upiApp: String = "",
    val utrNumber: String = "",
    val rawSnippet: String? = null,
    val status: String = "SUCCESS", // SUCCESS, RECONCILED, REFUNDED
    val sourceMode: String = "NOTIFICATION", // NOTIFICATION, MANUAL, OFFLINE_SYNC, TEST_ALERT
    val invoiceId: String? = null,
    val accountingProvider: String? = "NONE", // NONE, QUICKBOOKS, XERO
    val accountingExternalId: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class TaxInvoice(
    @DocumentId val id: String = "",
    val userId: String = "",
    val invoiceNumber: String = "",
    val outletId: String = "",
    val outletName: String = "",
    val outletGstin: String? = null,
    val customerName: String = "",
    val customerGstin: String? = null,
    val subtotalPaise: Long = 0L,
    val taxRateBps: Long = 1800L,
    val cgstPaise: Long = 0L,
    val sgstPaise: Long = 0L,
    val igstPaise: Long = 0L,
    val totalPaise: Long = 0L,
    val taxMode: String = "INTRA_STATE", // INTRA_STATE, INTER_STATE
    val status: String = "ISSUED", // ISSUED, SYNCED, VOID
    val transactionId: String? = null,
    val accountingProvider: String? = "NONE",
    val accountingExternalId: String? = null,
    val notes: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class AccountingSyncLog(
    @DocumentId val id: String = "",
    val userId: String = "",
    val provider: String = "QUICKBOOKS", // QUICKBOOKS, XERO
    val action: String = "",
    val outletId: String? = null,
    val outletName: String = "",
    val recordCount: Long = 0L,
    val totalAmountPaise: Long = 0L,
    val status: String = "SUCCESS", // SUCCESS, FAILED, EXPORTED
    val externalReference: String? = null,
    val message: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
)

enum class ChimePreset(val displayName: String, val subtitle: String) {
    TEMPLE_BELL("Temple Bell", "Warm resonant brass chime"),
    CASH_REGISTER("Cash Register", "Classic dual-tone ka-ching"),
    FINTECH_PING("Fintech Ping", "Crisp ascending triad"),
    SOFT_LOUNGE("Soft Lounge", "Gentle acoustic chord"),
    CUSTOM_AUDIO("Custom Audio", "Your selected device tone");

    companion object {
        fun fromRaw(raw: String?): ChimePreset =
            entries.firstOrNull { it.name == raw } ?: FINTECH_PING
    }
}

enum class VoiceLanguage(
    val displayName: String,
    val localeTag: String,
    val receivedPrefix: String,
    val fromWord: String,
    val rupeesWord: String,
) {
    ENGLISH_IN("English (India)", "en-IN", "Payment received.", "from", "rupees"),
    HINDI("Hindi (हिन्दी)", "hi-IN", "भुगतान प्राप्त हुआ।", "से", "रुपये"),
    TAMIL("Tamil (தமிழ்)", "ta-IN", "பணம் பெறப்பட்டது.", "இடமிருந்து", "ரூபாய்"),
    TELUGU("Telugu (తెలుగు)", "te-IN", "చెల్లింపు అందింది.", "నుండి", "రూపాయలు"),
    BENGALI("Bengali (বাংলা)", "bn-IN", "পেমেন্ট পাওয়া গেছে।", "থেকে", "টাকা"),
    MARATHI("Marathi (मराठी)", "mr-IN", "पेमेंट प्राप्त झाले.", "कडून", "रुपये");

    companion object {
        fun fromRaw(raw: String?): VoiceLanguage =
            entries.firstOrNull { it.name == raw } ?: ENGLISH_IN
    }
}

enum class AccountingProvider(val displayName: String) {
    QUICKBOOKS("QuickBooks Online"),
    XERO("Xero Accounting");

    companion object {
        fun fromRaw(raw: String?): AccountingProvider =
            entries.firstOrNull { it.name == raw } ?: QUICKBOOKS
    }
}

enum class DateRangePreset(val label: String, val days: Int?) {
    TODAY("Today", 1),
    LAST_7_DAYS("7 Days", 7),
    LAST_30_DAYS("30 Days", 30),
    ALL_TIME("All Time", null),
    CUSTOM("Custom", null),
}

enum class TaxMode(val displayName: String) {
    INTRA_STATE("Intra-State (CGST + SGST)"),
    INTER_STATE("Inter-State (IGST)");

    companion object {
        fun fromRaw(raw: String?): TaxMode =
            entries.firstOrNull { it.name == raw } ?: INTRA_STATE
    }
}

enum class AppThemeMode(val displayName: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark");

    companion object {
        fun fromRaw(raw: String?): AppThemeMode =
            entries.firstOrNull { it.name == raw } ?: SYSTEM
    }
}

data class SoundboxSettings(
    val activeOutletId: String = "",
    val activeOutletName: String = "Main Counter",
    val chimePreset: ChimePreset = ChimePreset.FINTECH_PING,
    val customAudioUri: String = "",
    val customAudioLabel: String = "",
    val voiceEnabled: Boolean = true,
    val voiceLanguage: VoiceLanguage = VoiceLanguage.ENGLISH_IN,
    val speechRate: Float = 1.0f,
    val boostVolume: Boolean = true,
    val vibrateOnPayment: Boolean = true,
    val autoGenerateInvoice: Boolean = false,
    val offlineModeEnabled: Boolean = false,
    val autoSyncAccountingEnabled: Boolean = false,
    val autoSyncProvider: AccountingProvider = AccountingProvider.QUICKBOOKS,
    val dailySummaryEnabled: Boolean = true,
    val dailySummaryHour: Int = 21,
    val dailySummaryMinute: Int = 0,
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val dynamicColorEnabled: Boolean = true,
    val autoPrintReceipt: Boolean = false,
    val defaultPrinterName: String = "",
    val defaultPrinterAddress: String = "",
    val printerPaperWidthMm: Int = 58,
)

data class ParsedUpiEvent(
    val amountPaise: Long,
    val payerName: String,
    val payerVpa: String?,
    val upiApp: String,
    val utrNumber: String,
    val rawSnippet: String,
    val timestampMs: Long = System.currentTimeMillis(),
)

data class OfflineQueuedPayment(
    val localId: String,
    val outletId: String,
    val outletName: String,
    val amountPaise: Long,
    val payerName: String,
    val payerVpa: String?,
    val upiApp: String,
    val utrNumber: String,
    val rawSnippet: String?,
    val sourceMode: String,
    val capturedAtMs: Long,
)

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}
