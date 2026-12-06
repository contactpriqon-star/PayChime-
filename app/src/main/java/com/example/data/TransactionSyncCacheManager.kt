package com.example.data

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.AccountingProvider
import com.example.data.model.PaymentTransaction
import com.google.firebase.Timestamp
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Date

private val Context.transactionSyncCacheDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "paychime_sync_status_cache"
)

@JsonClass(generateAdapter = true)
data class CachedTransactionSyncStatus(
    val transactionKey: String,
    val firestoreDocId: String? = null,
    val outletId: String,
    val outletName: String,
    val amountPaise: Long,
    val payerName: String,
    val payerVpa: String? = null,
    val upiApp: String,
    val utrNumber: String,
    val rawSnippet: String? = null,
    val sourceMode: String = "OFFLINE_SYNC",
    val capturedAtMs: Long,
    val firestoreStatus: String = STATUS_PENDING,
    val accountingStatus: String = STATUS_NOT_REQUIRED,
    val accountingProvider: String? = null,
    val externalAccountingRef: String? = null,
    val lastError: String? = null,
    val retryCount: Int = 0,
    val updatedAtMs: Long = System.currentTimeMillis(),
) {
    fun toPaymentTransaction(userId: String): PaymentTransaction = PaymentTransaction(
        id = firestoreDocId ?: transactionKey,
        userId = userId,
        outletId = outletId,
        outletName = outletName,
        amountPaise = amountPaise,
        payerName = payerName,
        payerVpa = payerVpa,
        upiApp = upiApp,
        utrNumber = utrNumber,
        rawSnippet = rawSnippet,
        status = "SUCCESS",
        sourceMode = sourceMode,
        accountingProvider = if (accountingStatus == STATUS_SYNCED) accountingProvider else "NONE",
        accountingExternalId = if (accountingStatus == STATUS_SYNCED) externalAccountingRef else null,
        createdAt = Timestamp(Date(capturedAtMs)),
    )

    companion object {
        const val STATUS_NOT_REQUIRED = "NOT_REQUIRED"
        const val STATUS_PENDING = "PENDING"
        const val STATUS_SYNCED = "SYNCED"
        const val STATUS_FAILED = "FAILED"
    }
}

data class SyncCacheSummary(
    val pendingFirestoreCount: Int = 0,
    val pendingAccountingCount: Int = 0,
    val failedCount: Int = 0,
    val syncedCount: Int = 0,
    val lastAutoSyncAtMs: Long = 0L,
    val lastSyncSummary: String = "",
) {
    val totalPendingCount: Int
        get() = pendingFirestoreCount + pendingAccountingCount

    val hasPendingWork: Boolean
        get() = pendingFirestoreCount > 0 || pendingAccountingCount > 0 || failedCount > 0
}

/**
 * Jetpack DataStore manager that durably caches per-transaction sync statuses for both
 * Firebase Firestore and accounting platforms (QuickBooks Online / Xero) when the network
 * is unavailable, enabling deterministic automatic reconciliation upon reconnection.
 */
class TransactionSyncCacheManager(context: Context) {
    private val dataStore = context.applicationContext.transactionSyncCacheDataStore

    private val moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val listType = Types.newParameterizedType(
        List::class.java,
        CachedTransactionSyncStatus::class.java,
    )
    private val listAdapter = moshi.adapter<List<CachedTransactionSyncStatus>>(listType)

    private object Keys {
        val CACHED_STATUSES_JSON = stringPreferencesKey("cached_txn_sync_statuses_json")
        val LAST_AUTO_SYNC_AT_MS = longPreferencesKey("last_auto_sync_at_ms")
        val LAST_SYNC_SUMMARY = stringPreferencesKey("last_sync_summary")
    }

    val cachedStatusesFlow: Flow<List<CachedTransactionSyncStatus>> = dataStore.data.map { prefs ->
        decodeEntries(prefs[Keys.CACHED_STATUSES_JSON])
    }

    val syncCacheSummaryFlow: Flow<SyncCacheSummary> = dataStore.data.map { prefs ->
        val items = decodeEntries(prefs[Keys.CACHED_STATUSES_JSON])
        val pendingFs = items.count { it.firestoreStatus == CachedTransactionSyncStatus.STATUS_PENDING }
        val pendingAcc = items.count { it.accountingStatus == CachedTransactionSyncStatus.STATUS_PENDING }
        val failed = items.count {
            it.firestoreStatus == CachedTransactionSyncStatus.STATUS_FAILED ||
                it.accountingStatus == CachedTransactionSyncStatus.STATUS_FAILED
        }
        val synced = items.count {
            it.firestoreStatus == CachedTransactionSyncStatus.STATUS_SYNCED &&
                (it.accountingStatus == CachedTransactionSyncStatus.STATUS_SYNCED ||
                    it.accountingStatus == CachedTransactionSyncStatus.STATUS_NOT_REQUIRED)
        }
        SyncCacheSummary(
            pendingFirestoreCount = pendingFs,
            pendingAccountingCount = pendingAcc,
            failedCount = failed,
            syncedCount = synced,
            lastAutoSyncAtMs = prefs[Keys.LAST_AUTO_SYNC_AT_MS] ?: 0L,
            lastSyncSummary = prefs[Keys.LAST_SYNC_SUMMARY].orEmpty(),
        )
    }

    suspend fun recordOfflineCaptured(
        localId: String,
        outletId: String,
        outletName: String,
        amountPaise: Long,
        payerName: String,
        payerVpa: String?,
        upiApp: String,
        utrNumber: String,
        rawSnippet: String?,
        sourceMode: String,
        capturedAtMs: Long,
        requiresAccountingSync: Boolean,
        accountingProvider: AccountingProvider?,
    ) = mutateEntries { list ->
        val entry = CachedTransactionSyncStatus(
            transactionKey = localId,
            firestoreDocId = null,
            outletId = outletId,
            outletName = outletName,
            amountPaise = amountPaise,
            payerName = payerName,
            payerVpa = payerVpa,
            upiApp = upiApp,
            utrNumber = utrNumber,
            rawSnippet = rawSnippet,
            sourceMode = sourceMode,
            capturedAtMs = capturedAtMs,
            firestoreStatus = CachedTransactionSyncStatus.STATUS_PENDING,
            accountingStatus = if (requiresAccountingSync) {
                CachedTransactionSyncStatus.STATUS_PENDING
            } else {
                CachedTransactionSyncStatus.STATUS_NOT_REQUIRED
            },
            accountingProvider = if (requiresAccountingSync) accountingProvider?.name else null,
            updatedAtMs = System.currentTimeMillis(),
        )
        upsert(list, entry)
    }

    suspend fun recordOnlineFirestoreSuccess(
        txn: PaymentTransaction,
        requiresAccountingSync: Boolean,
        accountingProvider: AccountingProvider?,
    ) = mutateEntries { list ->
        val entry = CachedTransactionSyncStatus(
            transactionKey = txn.id,
            firestoreDocId = txn.id,
            outletId = txn.outletId,
            outletName = txn.outletName,
            amountPaise = txn.amountPaise,
            payerName = txn.payerName,
            payerVpa = txn.payerVpa,
            upiApp = txn.upiApp,
            utrNumber = txn.utrNumber,
            rawSnippet = txn.rawSnippet,
            sourceMode = txn.sourceMode,
            capturedAtMs = txn.createdAt?.toDate()?.time ?: System.currentTimeMillis(),
            firestoreStatus = CachedTransactionSyncStatus.STATUS_SYNCED,
            accountingStatus = if (requiresAccountingSync) {
                CachedTransactionSyncStatus.STATUS_PENDING
            } else {
                CachedTransactionSyncStatus.STATUS_NOT_REQUIRED
            },
            accountingProvider = if (requiresAccountingSync) accountingProvider?.name else null,
            updatedAtMs = System.currentTimeMillis(),
        )
        upsert(list, entry)
    }

    suspend fun markFirestoreSynced(
        localId: String,
        firestoreDocId: String,
        outletId: String,
        outletName: String,
        amountPaise: Long,
        payerName: String,
        payerVpa: String?,
        upiApp: String,
        utrNumber: String,
        rawSnippet: String?,
        sourceMode: String,
        capturedAtMs: Long,
        requiresAccountingSync: Boolean,
        accountingProvider: AccountingProvider?,
    ) = mutateEntries { list ->
        val existing = list.firstOrNull {
            it.transactionKey == localId || it.firestoreDocId == firestoreDocId
        }
        val nextAccountingStatus = when {
            existing?.accountingStatus == CachedTransactionSyncStatus.STATUS_SYNCED ->
                CachedTransactionSyncStatus.STATUS_SYNCED
            requiresAccountingSync ->
                CachedTransactionSyncStatus.STATUS_PENDING
            else ->
                existing?.accountingStatus ?: CachedTransactionSyncStatus.STATUS_NOT_REQUIRED
        }
        val updated = (existing ?: CachedTransactionSyncStatus(
            transactionKey = firestoreDocId,
            firestoreDocId = firestoreDocId,
            outletId = outletId,
            outletName = outletName,
            amountPaise = amountPaise,
            payerName = payerName,
            payerVpa = payerVpa,
            upiApp = upiApp,
            utrNumber = utrNumber,
            rawSnippet = rawSnippet,
            sourceMode = sourceMode,
            capturedAtMs = capturedAtMs,
        )).copy(
            transactionKey = firestoreDocId,
            firestoreDocId = firestoreDocId,
            firestoreStatus = CachedTransactionSyncStatus.STATUS_SYNCED,
            accountingStatus = nextAccountingStatus,
            accountingProvider = if (nextAccountingStatus == CachedTransactionSyncStatus.STATUS_PENDING) {
                accountingProvider?.name ?: existing?.accountingProvider
            } else {
                existing?.accountingProvider
            },
            lastError = null,
            updatedAtMs = System.currentTimeMillis(),
        )
        val filtered = list.filterNot {
            it.transactionKey == localId || it.transactionKey == firestoreDocId || it.firestoreDocId == firestoreDocId
        }
        (listOf(updated) + filtered)
    }

    suspend fun markFirestoreSyncFailed(localId: String, error: String) = mutateEntries { list ->
        list.map { item ->
            if (item.transactionKey == localId) {
                item.copy(
                    firestoreStatus = CachedTransactionSyncStatus.STATUS_FAILED,
                    lastError = error.take(220),
                    retryCount = item.retryCount + 1,
                    updatedAtMs = System.currentTimeMillis(),
                )
            } else {
                item
            }
        }
    }

    suspend fun markAccountingPending(
        txn: PaymentTransaction,
        provider: AccountingProvider,
        error: String? = null,
    ) = mutateEntries { list ->
        val existing = list.firstOrNull {
            it.transactionKey == txn.id || it.firestoreDocId == txn.id
        }
        val updated = (existing ?: CachedTransactionSyncStatus(
            transactionKey = txn.id,
            firestoreDocId = txn.id,
            outletId = txn.outletId,
            outletName = txn.outletName,
            amountPaise = txn.amountPaise,
            payerName = txn.payerName,
            payerVpa = txn.payerVpa,
            upiApp = txn.upiApp,
            utrNumber = txn.utrNumber,
            rawSnippet = txn.rawSnippet,
            sourceMode = txn.sourceMode,
            capturedAtMs = txn.createdAt?.toDate()?.time ?: System.currentTimeMillis(),
            firestoreStatus = CachedTransactionSyncStatus.STATUS_SYNCED,
        )).copy(
            accountingStatus = CachedTransactionSyncStatus.STATUS_PENDING,
            accountingProvider = provider.name,
            lastError = error?.take(220),
            updatedAtMs = System.currentTimeMillis(),
        )
        upsert(list, updated)
    }

    suspend fun markAccountingSynced(
        transactionKey: String,
        provider: AccountingProvider,
        externalRef: String?,
    ) = mutateEntries { list ->
        list.map { item ->
            if (item.transactionKey == transactionKey || item.firestoreDocId == transactionKey) {
                item.copy(
                    accountingStatus = CachedTransactionSyncStatus.STATUS_SYNCED,
                    accountingProvider = provider.name,
                    externalAccountingRef = externalRef,
                    lastError = null,
                    updatedAtMs = System.currentTimeMillis(),
                )
            } else {
                item
            }
        }
    }

    suspend fun markAccountingFailed(
        transactionKey: String,
        provider: AccountingProvider,
        error: String,
    ) = mutateEntries { list ->
        list.map { item ->
            if (item.transactionKey == transactionKey || item.firestoreDocId == transactionKey) {
                item.copy(
                    accountingStatus = CachedTransactionSyncStatus.STATUS_FAILED,
                    accountingProvider = provider.name,
                    lastError = error.take(220),
                    retryCount = item.retryCount + 1,
                    updatedAtMs = System.currentTimeMillis(),
                )
            } else {
                item
            }
        }
    }

    suspend fun getPendingAccountingSnapshot(): List<CachedTransactionSyncStatus> {
        val all = cachedStatusesFlow.first()
        return all.filter { item ->
            item.firestoreStatus == CachedTransactionSyncStatus.STATUS_SYNCED &&
                (item.accountingStatus == CachedTransactionSyncStatus.STATUS_PENDING ||
                    item.accountingStatus == CachedTransactionSyncStatus.STATUS_FAILED)
        }
    }

    suspend fun recordSyncRunResult(summary: String) {
        cacheMutex.withLock {
            dataStore.edit { prefs ->
                prefs[Keys.LAST_AUTO_SYNC_AT_MS] = System.currentTimeMillis()
                prefs[Keys.LAST_SYNC_SUMMARY] = summary.take(240)
            }
        }
    }

    suspend fun clearSyncedEntries() = mutateEntries { list ->
        list.filter { item ->
            item.firestoreStatus != CachedTransactionSyncStatus.STATUS_SYNCED ||
                item.accountingStatus == CachedTransactionSyncStatus.STATUS_PENDING ||
                item.accountingStatus == CachedTransactionSyncStatus.STATUS_FAILED
        }
    }

    suspend fun <T> withAccountingSyncLock(block: suspend () -> T): T =
        accountingSyncMutex.withLock { block() }

    private suspend fun mutateEntries(
        transform: (List<CachedTransactionSyncStatus>) -> List<CachedTransactionSyncStatus>,
    ) {
        cacheMutex.withLock {
            dataStore.edit { prefs ->
                val current = decodeEntries(prefs[Keys.CACHED_STATUSES_JSON])
                val transformed = pruneEntries(transform(current))
                prefs[Keys.CACHED_STATUSES_JSON] = encodeEntries(transformed)
            }
        }
    }

    private fun upsert(
        current: List<CachedTransactionSyncStatus>,
        entry: CachedTransactionSyncStatus,
    ): List<CachedTransactionSyncStatus> {
        val filtered = current.filterNot {
            it.transactionKey == entry.transactionKey ||
                (entry.firestoreDocId != null && it.firestoreDocId == entry.firestoreDocId)
        }
        return listOf(entry) + filtered
    }

    private fun pruneEntries(list: List<CachedTransactionSyncStatus>): List<CachedTransactionSyncStatus> {
        if (list.size <= MAX_CACHE_ENTRIES) return list
        val active = list.filter {
            it.firestoreStatus != CachedTransactionSyncStatus.STATUS_SYNCED ||
                it.accountingStatus == CachedTransactionSyncStatus.STATUS_PENDING ||
                it.accountingStatus == CachedTransactionSyncStatus.STATUS_FAILED
        }
        val completed = list.filterNot { item -> active.any { it.transactionKey == item.transactionKey } }
            .sortedByDescending { it.updatedAtMs }
            .take((MAX_CACHE_ENTRIES - active.size).coerceAtLeast(20))
        return (active + completed).sortedByDescending { it.updatedAtMs }
    }

    private fun decodeEntries(json: String?): List<CachedTransactionSyncStatus> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            listAdapter.fromJson(json).orEmpty()
        } catch (e: Exception) {
            Log.w(TAG, "Failed decoding DataStore sync status cache: ${e.message}")
            emptyList()
        }
    }

    private fun encodeEntries(entries: List<CachedTransactionSyncStatus>): String {
        return try {
            listAdapter.toJson(entries)
        } catch (e: Exception) {
            Log.w(TAG, "Failed encoding DataStore sync status cache: ${e.message}")
            "[]"
        }
    }

    companion object {
        private const val TAG = "TxnSyncCacheMgr"
        private const val MAX_CACHE_ENTRIES = 120
        private val cacheMutex = Mutex()
        private val accountingSyncMutex = Mutex()
    }
}
