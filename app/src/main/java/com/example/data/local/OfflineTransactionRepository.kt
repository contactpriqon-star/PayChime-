package com.example.data.local

import android.util.Log
import com.example.data.MerchantRepository
import com.example.data.model.OfflineQueuedPayment
import com.example.data.model.PaymentTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class RoomSyncResult(
    val syncedCount: Int,
    val failedCount: Int,
    val syncedTransactions: List<Pair<LocalTransactionEntity, String>> = emptyList(),
    val failedTransactions: List<Pair<LocalTransactionEntity, String>> = emptyList(),
)

class OfflineTransactionRepository(
    private val dao: LocalTransactionDao,
) {
    val pendingTransactionsFlow: Flow<List<OfflineQueuedPayment>> =
        dao.observePendingTransactions().map { entities ->
            entities.map { it.toOfflineQueuedPayment() }
        }

    val pendingCountFlow: Flow<Int> = dao.observePendingCount()

    val totalCachedCountFlow: Flow<Int> = dao.observeTotalCachedCount()

    val allLocalTransactionsFlow: Flow<List<LocalTransactionEntity>> =
        dao.observeAllLocalTransactions()

    fun observeFilteredTransactions(
        startMs: Long,
        endMs: Long,
        outletId: String?,
    ): Flow<List<LocalTransactionEntity>> = dao.observeFilteredTransactions(startMs, endMs, outletId)

    fun observeTransactionsInDateRange(
        startMs: Long,
        endMs: Long,
    ): Flow<List<LocalTransactionEntity>> = dao.observeTransactionsInDateRange(startMs, endMs)

    suspend fun saveOfflineTransaction(entity: LocalTransactionEntity) {
        dao.insertTransaction(entity)
    }

    suspend fun saveOfflineTransaction(payment: OfflineQueuedPayment) {
        dao.insertTransaction(
            LocalTransactionEntity(
                localId = payment.localId,
                outletId = payment.outletId,
                outletName = payment.outletName,
                amountPaise = payment.amountPaise,
                payerName = payment.payerName,
                payerVpa = payment.payerVpa,
                upiApp = payment.upiApp,
                utrNumber = payment.utrNumber,
                rawSnippet = payment.rawSnippet,
                sourceMode = payment.sourceMode,
                capturedAtMs = payment.capturedAtMs,
                txStatus = LocalTransactionEntity.TX_STATUS_SUCCESS,
                syncStatus = LocalTransactionEntity.SYNC_STATUS_PENDING,
            )
        )
    }

    /**
     * Mirrors synced Firestore transactions into local Room SQLite so the Dashboard charts
     * query all historical and offline-pending records uniformly via Room date-range & outlet filters.
     */
    suspend fun cacheFirestoreTransactions(transactions: List<PaymentTransaction>) {
        if (transactions.isEmpty()) {
            dao.clearAllSyncedMirrorRows()
            return
        }
        val entities = transactions.map { txn ->
            val canonicalLocalId = "fs_${txn.id}"
            LocalTransactionEntity(
                localId = canonicalLocalId,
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
                txStatus = txn.status,
                syncStatus = LocalTransactionEntity.SYNC_STATUS_SYNCED,
                firestoreDocId = txn.id,
            )
        }
        dao.upsertAll(entities)
        // Clean up any pre-existing off_* row that now maps to the same Firestore doc
        entities.forEach { entity ->
            val docId = entity.firestoreDocId
            if (!docId.isNullOrBlank()) {
                dao.deleteDuplicateSyncedForDoc(docId = docId, keepLocalId = entity.localId)
            }
        }
        // Remove stale synced rows that no longer exist in the current user's Firestore snapshot
        // Guard against SQLite's 999 bind-parameter limit
        val activeIds = transactions.map { it.id }
        if (activeIds.size <= 900) {
            dao.deleteSyncedNotIn(activeIds)
        }
    }

    suspend fun clearSyncedMirrorOnSignOut() {
        dao.clearAllSyncedMirrorRows()
    }

    /**
     * Thread-safe, mutex-guarded batch sync of pending Room SQLite transactions to Firestore.
     * Prevents duplicate cloud uploads when NetworkCallback, Service, and UI trigger concurrently.
     */
    suspend fun syncPendingToFirestore(
        merchantRepository: MerchantRepository,
    ): RoomSyncResult = syncMutex.withLock {
        val pending = dao.getPendingTransactionsSnapshot()
        if (pending.isEmpty()) {
            return@withLock RoomSyncResult(syncedCount = 0, failedCount = 0)
        }

        var synced = 0
        var failed = 0
        val syncedPairs = mutableListOf<Pair<LocalTransactionEntity, String>>()
        val failedPairs = mutableListOf<Pair<LocalTransactionEntity, String>>()

        for (item in pending) {
            try {
                val result = merchantRepository.recordTransaction(
                    outletId = item.outletId,
                    outletName = item.outletName,
                    amountPaise = item.amountPaise,
                    payerName = item.payerName,
                    payerVpa = item.payerVpa,
                    upiApp = item.upiApp,
                    utrNumber = item.utrNumber,
                    rawSnippet = item.rawSnippet,
                    sourceMode = item.sourceMode,
                )
                result.onSuccess { docId ->
                    // Replace offline key with canonical fs_<docId> to prevent duplicates on Firestore snapshot mirror
                    dao.deleteByLocalId(item.localId)
                    dao.insertTransaction(
                        item.copy(
                            localId = "fs_$docId",
                            syncStatus = LocalTransactionEntity.SYNC_STATUS_SYNCED,
                            firestoreDocId = docId,
                            lastSyncError = null,
                        )
                    )
                    synced++
                    syncedPairs.add(item to docId)
                }.onFailure { err ->
                    val errMsg = (err.localizedMessage ?: "Sync error").take(200)
                    dao.markSyncFailed(item.localId, errMsg)
                    failed++
                    failedPairs.add(item to errMsg)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed syncing local Room txn ${item.localId}: ${e.message}")
                val errMsg = (e.localizedMessage ?: "Sync exception").take(200)
                dao.markSyncFailed(item.localId, errMsg)
                failed++
                failedPairs.add(item to errMsg)
            }
        }

        RoomSyncResult(
            syncedCount = synced,
            failedCount = failed,
            syncedTransactions = syncedPairs,
            failedTransactions = failedPairs,
        )
    }

    companion object {
        private const val TAG = "OfflineTxnRepo"
        // Process-wide mutex shared between UpiNotificationListenerService and PayChimeViewModel
        private val syncMutex = Mutex()
    }
}
