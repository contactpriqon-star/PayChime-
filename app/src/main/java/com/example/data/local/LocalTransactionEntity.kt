package com.example.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.data.model.OfflineQueuedPayment

@Entity(
    tableName = "offline_transactions",
    indices = [
        Index(value = ["syncStatus"]),
        Index(value = ["utrNumber"]),
        Index(value = ["outletId"]),
        Index(value = ["capturedAtMs"]),
    ],
)
data class LocalTransactionEntity(
    @PrimaryKey val localId: String,
    val outletId: String,
    val outletName: String,
    val amountPaise: Long,
    val payerName: String,
    val payerVpa: String?,
    val upiApp: String,
    val utrNumber: String,
    val rawSnippet: String?,
    val sourceMode: String,
    val capturedAtMs: Long = System.currentTimeMillis(),
    val txStatus: String = TX_STATUS_SUCCESS, // SUCCESS, RECONCILED, REFUNDED
    val syncStatus: String = SYNC_STATUS_PENDING, // PENDING, SYNCED, FAILED
    val firestoreDocId: String? = null,
    val retryCount: Int = 0,
    val lastSyncError: String? = null,
) {
    fun toOfflineQueuedPayment(): OfflineQueuedPayment = OfflineQueuedPayment(
        localId = localId,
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
    )

    companion object {
        const val SYNC_STATUS_PENDING = "PENDING"
        const val SYNC_STATUS_SYNCED = "SYNCED"
        const val SYNC_STATUS_FAILED = "FAILED"

        const val TX_STATUS_SUCCESS = "SUCCESS"
        const val TX_STATUS_RECONCILED = "RECONCILED"
        const val TX_STATUS_REFUNDED = "REFUNDED"
    }
}
