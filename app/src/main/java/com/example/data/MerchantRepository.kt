package com.example.data

import android.content.Context
import com.example.R
import com.example.data.model.AccountingSyncLog
import com.example.data.model.Outlet
import com.example.data.model.PaymentTransaction
import com.example.data.model.TaxInvoice
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class MerchantRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth,
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String {
        val uid = auth.currentUser?.uid
        check(!uid.isNullOrBlank()) { "User must be signed in with Google before accessing Firestore." }
        return uid
    }

    suspend fun setFirestoreOfflineMode(offline: Boolean): Result<Unit> = try {
        if (offline) {
            db.disableNetwork().await()
        } else {
            db.enableNetwork().await()
        }
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    // --- Real-Time Scoped Streams ---

    fun observeOutlets(userId: String): Flow<List<Outlet>> = flow {
        require(userId.isNotBlank()) { "userId must not be blank" }
        val path = "users/$userId/outlets"
        emitAll(
            db.collection("users").document(userId).collection("outlets")
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(Outlet::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .sortedBy { it.name.lowercase() }
                }
                .catch { error ->
                    logStreamError(error, path, userId)
                    throw error
                }
        )
    }

    fun observeTransactions(userId: String): Flow<List<PaymentTransaction>> = flow {
        require(userId.isNotBlank()) { "userId must not be blank" }
        val path = "users/$userId/transactions"
        emitAll(
            db.collection("users").document(userId).collection("transactions")
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(PaymentTransaction::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .sortedByDescending { it.createdAt?.seconds ?: 0L }
                }
                .catch { error ->
                    logStreamError(error, path, userId)
                    throw error
                }
        )
    }

    fun observeInvoices(userId: String): Flow<List<TaxInvoice>> = flow {
        require(userId.isNotBlank()) { "userId must not be blank" }
        val path = "users/$userId/invoices"
        emitAll(
            db.collection("users").document(userId).collection("invoices")
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(TaxInvoice::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .sortedByDescending { it.createdAt?.seconds ?: 0L }
                }
                .catch { error ->
                    logStreamError(error, path, userId)
                    throw error
                }
        )
    }

    fun observeSyncLogs(userId: String): Flow<List<AccountingSyncLog>> = flow {
        require(userId.isNotBlank()) { "userId must not be blank" }
        val path = "users/$userId/sync_logs"
        emitAll(
            db.collection("users").document(userId).collection("sync_logs")
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(AccountingSyncLog::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .sortedByDescending { it.createdAt?.seconds ?: 0L }
                }
                .catch { error ->
                    logStreamError(error, path, userId)
                    throw error
                }
        )
    }

    private fun logStreamError(error: Throwable, path: String, uid: String) {
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val exceptionToLog = firestoreError ?: (error as? Exception)
        if (exceptionToLog != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(exceptionToLog, OperationType.LIST, path)
        }
    }

    // --- Outlets CRUD ---

    suspend fun createOutlet(
        name: String,
        code: String,
        city: String,
        address: String,
        gstin: String,
        defaultTaxRateBps: Long,
        posPrinterName: String? = null,
        posPrinterAddress: String? = null,
    ): Result<String> {
        var docPath = "users/unauthenticated/outlets"
        return try {
            val uid = requireUserId()
            val cleanName = name.trim().take(80)
            val cleanCode = code.trim().uppercase().take(24)
            val cleanCity = city.trim().take(60)
            require(cleanName.isNotEmpty()) { "Outlet name is required" }
            require(cleanCode.isNotEmpty()) { "Outlet code is required" }
            require(cleanCity.isNotEmpty()) { "City is required" }

            val docRef = db.collection("users").document(uid).collection("outlets").document()
            docPath = docRef.path

            val payload = mapOf(
                "userId" to uid,
                "name" to cleanName,
                "code" to cleanCode,
                "city" to cleanCity,
                "address" to address.trim().take(200),
                "gstin" to gstin.trim().uppercase().take(20),
                "defaultTaxRateBps" to defaultTaxRateBps.coerceIn(0L, 5000L),
                "active" to true,
                "posPrinterName" to posPrinterName?.trim()?.take(80)?.ifBlank { null },
                "posPrinterAddress" to posPrinterAddress?.trim()?.take(40)?.ifBlank { null },
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
            ).filterValues { it != null }

            docRef.set(payload).await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun updateOutletPosPrinter(
        outletId: String,
        printerName: String?,
        printerAddress: String?,
    ): Result<Unit> {
        var docPath = "users/unauthenticated/outlets/$outletId"
        return try {
            val uid = requireUserId()
            require(outletId.isNotBlank()) { "Outlet ID is required" }
            val docRef = db.collection("users").document(uid).collection("outlets").document(outletId)
            docPath = docRef.path
            docRef.update(
                mapOf(
                    "posPrinterName" to printerName?.trim()?.take(80),
                    "posPrinterAddress" to printerAddress?.trim()?.take(40),
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteOutlet(outletId: String): Result<Unit> {
        var docPath = "users/unauthenticated/outlets/$outletId"
        return try {
            val uid = requireUserId()
            require(outletId.isNotBlank())
            val docRef = db.collection("users").document(uid).collection("outlets").document(outletId)
            docPath = docRef.path
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    // --- Transactions CRUD ---

    suspend fun recordTransaction(
        outletId: String,
        outletName: String,
        amountPaise: Long,
        payerName: String,
        payerVpa: String?,
        upiApp: String,
        utrNumber: String,
        rawSnippet: String?,
        sourceMode: String,
    ): Result<String> {
        var docPath = "users/unauthenticated/transactions"
        return try {
            val uid = requireUserId()
            require(amountPaise in 1L..10_000_000_000L) { "Amount must be positive" }
            val safeOutletId = outletId.trim().ifBlank { "default_outlet" }.take(128)
            val safeOutletName = outletName.trim().ifBlank { "Main Counter" }.take(80)
            val safePayer = payerName.trim().ifBlank { "UPI Customer" }.take(100)
            val safeApp = upiApp.trim().ifBlank { "UPI App" }.take(40)
            val safeUtr = utrNumber.trim().ifBlank { "UPI${System.currentTimeMillis()}" }.take(64)
            val safeSource = if (sourceMode in setOf("NOTIFICATION", "MANUAL", "OFFLINE_SYNC", "TEST_ALERT")) {
                sourceMode
            } else {
                "NOTIFICATION"
            }

            val docRef = db.collection("users").document(uid).collection("transactions").document()
            docPath = docRef.path

            val payload = mapOf(
                "userId" to uid,
                "outletId" to safeOutletId,
                "outletName" to safeOutletName,
                "amountPaise" to amountPaise,
                "currency" to "INR",
                "payerName" to safePayer,
                "payerVpa" to payerVpa?.trim()?.take(100)?.ifBlank { null },
                "upiApp" to safeApp,
                "utrNumber" to safeUtr,
                "rawSnippet" to rawSnippet?.trim()?.take(300)?.ifBlank { null },
                "status" to "SUCCESS",
                "sourceMode" to safeSource,
                "accountingProvider" to "NONE",
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
            ).filterValues { it != null }

            docRef.set(payload).await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun linkInvoiceToTransaction(transactionId: String, invoiceId: String): Result<Unit> {
        var docPath = "users/unauthenticated/transactions/$transactionId"
        return try {
            val uid = requireUserId()
            require(transactionId.isNotBlank() && invoiceId.isNotBlank())
            val docRef = db.collection("users").document(uid).collection("transactions").document(transactionId)
            docPath = docRef.path
            docRef.update(
                mapOf(
                    "invoiceId" to invoiceId.take(128),
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun markTransactionReconciled(
        transactionId: String,
        provider: String,
        externalId: String,
    ): Result<Unit> {
        var docPath = "users/unauthenticated/transactions/$transactionId"
        return try {
            val uid = requireUserId()
            require(transactionId.isNotBlank())
            require(provider in setOf("QUICKBOOKS", "XERO"))
            val docRef = db.collection("users").document(uid).collection("transactions").document(transactionId)
            docPath = docRef.path
            docRef.update(
                mapOf(
                    "status" to "RECONCILED",
                    "accountingProvider" to provider,
                    "accountingExternalId" to externalId.take(128),
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun markTransactionRefunded(transactionId: String): Result<Unit> {
        var docPath = "users/unauthenticated/transactions/$transactionId"
        return try {
            val uid = requireUserId()
            require(transactionId.isNotBlank())
            val docRef = db.collection("users").document(uid).collection("transactions").document(transactionId)
            docPath = docRef.path
            docRef.update(
                mapOf(
                    "status" to "REFUNDED",
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    // --- Invoices CRUD ---

    suspend fun createInvoice(
        invoiceNumber: String,
        outletId: String,
        outletName: String,
        outletGstin: String?,
        customerName: String,
        customerGstin: String?,
        subtotalPaise: Long,
        taxRateBps: Long,
        cgstPaise: Long,
        sgstPaise: Long,
        igstPaise: Long,
        totalPaise: Long,
        taxMode: String,
        transactionId: String?,
        notes: String?,
    ): Result<String> {
        var docPath = "users/unauthenticated/invoices"
        return try {
            val uid = requireUserId()
            require(totalPaise in 1L..10_000_000_000L) { "Invoice total must be positive" }
            val safeTaxMode = if (taxMode in setOf("INTRA_STATE", "INTER_STATE")) taxMode else "INTRA_STATE"

            val docRef = db.collection("users").document(uid).collection("invoices").document()
            docPath = docRef.path

            val payload = mapOf(
                "userId" to uid,
                "invoiceNumber" to invoiceNumber.trim().take(40),
                "outletId" to outletId.trim().ifBlank { "default_outlet" }.take(128),
                "outletName" to outletName.trim().ifBlank { "Main Counter" }.take(80),
                "outletGstin" to outletGstin?.trim()?.uppercase()?.take(20)?.ifBlank { null },
                "customerName" to customerName.trim().ifBlank { "Walk-in Customer" }.take(100),
                "customerGstin" to customerGstin?.trim()?.uppercase()?.take(20)?.ifBlank { null },
                "subtotalPaise" to subtotalPaise.coerceAtLeast(0L),
                "taxRateBps" to taxRateBps.coerceIn(0L, 5000L),
                "cgstPaise" to cgstPaise.coerceAtLeast(0L),
                "sgstPaise" to sgstPaise.coerceAtLeast(0L),
                "igstPaise" to igstPaise.coerceAtLeast(0L),
                "totalPaise" to totalPaise,
                "taxMode" to safeTaxMode,
                "status" to "ISSUED",
                "transactionId" to transactionId?.trim()?.take(128)?.ifBlank { null },
                "accountingProvider" to "NONE",
                "notes" to notes?.trim()?.take(250)?.ifBlank { null },
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
            ).filterValues { it != null }

            docRef.set(payload).await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun markInvoiceSynced(
        invoiceId: String,
        provider: String,
        externalId: String,
    ): Result<Unit> {
        var docPath = "users/unauthenticated/invoices/$invoiceId"
        return try {
            val uid = requireUserId()
            require(invoiceId.isNotBlank())
            require(provider in setOf("QUICKBOOKS", "XERO"))
            val docRef = db.collection("users").document(uid).collection("invoices").document(invoiceId)
            docPath = docRef.path
            docRef.update(
                mapOf(
                    "status" to "SYNCED",
                    "accountingProvider" to provider,
                    "accountingExternalId" to externalId.take(128),
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun voidInvoice(invoiceId: String, reason: String): Result<Unit> {
        var docPath = "users/unauthenticated/invoices/$invoiceId"
        return try {
            val uid = requireUserId()
            require(invoiceId.isNotBlank())
            val docRef = db.collection("users").document(uid).collection("invoices").document(invoiceId)
            docPath = docRef.path
            docRef.update(
                mapOf(
                    "status" to "VOID",
                    "notes" to reason.trim().take(250),
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    // --- Accounting Sync Logs (Append-only) ---

    suspend fun addSyncLog(
        provider: String,
        action: String,
        outletId: String?,
        outletName: String,
        recordCount: Long,
        totalAmountPaise: Long,
        status: String,
        externalReference: String?,
        message: String,
    ): Result<String> {
        var docPath = "users/unauthenticated/sync_logs"
        return try {
            val uid = requireUserId()
            require(provider in setOf("QUICKBOOKS", "XERO"))
            val safeStatus = if (status in setOf("SUCCESS", "FAILED", "EXPORTED")) status else "EXPORTED"
            val docRef = db.collection("users").document(uid).collection("sync_logs").document()
            docPath = docRef.path

            val payload = mapOf(
                "userId" to uid,
                "provider" to provider,
                "action" to action.trim().take(60),
                "outletId" to outletId?.trim()?.take(128)?.ifBlank { null },
                "outletName" to outletName.trim().ifBlank { "All Outlets" }.take(80),
                "recordCount" to recordCount.coerceIn(0L, 10000L),
                "totalAmountPaise" to totalAmountPaise.coerceIn(0L, 10_000_000_000L),
                "status" to safeStatus,
                "externalReference" to externalReference?.trim()?.take(128)?.ifBlank { null },
                "message" to message.trim().take(300),
                "createdAt" to FieldValue.serverTimestamp(),
            ).filterValues { it != null }

            docRef.set(payload).await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }
}
