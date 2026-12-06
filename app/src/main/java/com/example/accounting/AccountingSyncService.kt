package com.example.accounting

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import androidx.core.content.FileProvider
import com.example.BuildConfig
import com.example.data.AccountingTokenBundle
import com.example.data.SettingsAndQueueStore
import com.example.data.model.AccountingProvider
import com.example.data.model.PaymentTransaction
import com.example.data.model.TaxInvoice
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.Body
import retrofit2.http.Field
import retrofit2.http.FormUrlEncoded
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Headers
import retrofit2.http.POST
import retrofit2.http.Path
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

// --- Shared OAuth2 Token DTO ---

@JsonClass(generateAdapter = true)
data class OAuthTokenResponse(
    @Json(name = "access_token") val accessToken: String? = null,
    @Json(name = "refresh_token") val refreshToken: String? = null,
    @Json(name = "expires_in") val expiresIn: Long? = null,
    @Json(name = "token_type") val tokenType: String? = null,
)

// --- QuickBooks Online Accounting API v3 & Intuit OAuth2 ---

@JsonClass(generateAdapter = true)
data class QbSalesReceiptRequest(
    @Json(name = "DocNumber") val docNumber: String,
    @Json(name = "TxnDate") val txnDate: String,
    @Json(name = "PrivateNote") val privateNote: String,
    @Json(name = "Line") val line: List<QbLineItem>,
)

@JsonClass(generateAdapter = true)
data class QbLineItem(
    @Json(name = "Amount") val amount: Double,
    @Json(name = "DetailType") val detailType: String = "SalesItemLineDetail",
    @Json(name = "Description") val description: String,
)

@JsonClass(generateAdapter = true)
data class QbSalesReceiptResponse(
    @Json(name = "SalesReceipt") val salesReceipt: QbCreatedReceipt? = null,
)

@JsonClass(generateAdapter = true)
data class QbCreatedReceipt(
    @Json(name = "Id") val id: String? = null,
    @Json(name = "DocNumber") val docNumber: String? = null,
)

@JsonClass(generateAdapter = true)
data class QbCompanyInfoEnvelope(
    @Json(name = "CompanyInfo") val companyInfo: QbCompanyInfo? = null,
)

@JsonClass(generateAdapter = true)
data class QbCompanyInfo(
    @Json(name = "CompanyName") val companyName: String? = null,
    @Json(name = "Country") val country: String? = null,
)

interface QuickBooksOAuthApi {
    @FormUrlEncoded
    @Headers("Accept: application/json")
    @POST("oauth2/v1/tokens/bearer")
    suspend fun exchangeAuthCode(
        @Field("grant_type") grantType: String = "authorization_code",
        @Field("code") code: String,
        @Field("redirect_uri") redirectUri: String,
        @Field("client_id") clientId: String,
        @Field("code_verifier") codeVerifier: String,
    ): Response<OAuthTokenResponse>

    @FormUrlEncoded
    @Headers("Accept: application/json")
    @POST("oauth2/v1/tokens/bearer")
    suspend fun refreshToken(
        @Field("grant_type") grantType: String = "refresh_token",
        @Field("refresh_token") refreshToken: String,
        @Field("client_id") clientId: String,
    ): Response<OAuthTokenResponse>
}

interface QuickBooksApi {
    @Headers("Accept: application/json")
    @GET("v3/company/{realmId}/companyinfo/{realmId}?minorversion=73")
    suspend fun getCompanyInfo(
        @Path("realmId") realmId: String,
        @Header("Authorization") bearerToken: String,
    ): Response<QbCompanyInfoEnvelope>

    @Headers("Accept: application/json", "Content-Type: application/json")
    @POST("v3/company/{realmId}/salesreceipt?minorversion=73")
    suspend fun createSalesReceipt(
        @Path("realmId") realmId: String,
        @Header("Authorization") bearerToken: String,
        @Body payload: QbSalesReceiptRequest,
    ): Response<QbSalesReceiptResponse>
}

// --- Xero Accounting API v2.0 & Identity OAuth2 ---

@JsonClass(generateAdapter = true)
data class XeroTenantConnection(
    @Json(name = "tenantId") val tenantId: String? = null,
    @Json(name = "tenantName") val tenantName: String? = null,
)

@JsonClass(generateAdapter = true)
data class XeroInvoicesEnvelope(
    @Json(name = "Invoices") val invoices: List<XeroInvoicePayload>,
)

@JsonClass(generateAdapter = true)
data class XeroInvoicePayload(
    @Json(name = "Type") val type: String = "ACCREC",
    @Json(name = "Contact") val contact: XeroContact,
    @Json(name = "Date") val date: String,
    @Json(name = "DueDate") val dueDate: String,
    @Json(name = "Reference") val reference: String,
    @Json(name = "Status") val status: String = "AUTHORISED",
    @Json(name = "LineItems") val lineItems: List<XeroLineItem>,
)

@JsonClass(generateAdapter = true)
data class XeroContact(
    @Json(name = "Name") val name: String,
)

@JsonClass(generateAdapter = true)
data class XeroLineItem(
    @Json(name = "Description") val description: String,
    @Json(name = "Quantity") val quantity: Double = 1.0,
    @Json(name = "UnitAmount") val unitAmount: Double,
    @Json(name = "AccountCode") val accountCode: String = "200",
)

@JsonClass(generateAdapter = true)
data class XeroInvoicesResponse(
    @Json(name = "Invoices") val invoices: List<XeroCreatedInvoice>? = null,
)

@JsonClass(generateAdapter = true)
data class XeroCreatedInvoice(
    @Json(name = "InvoiceID") val invoiceId: String? = null,
    @Json(name = "InvoiceNumber") val invoiceNumber: String? = null,
)

interface XeroOAuthApi {
    @FormUrlEncoded
    @Headers("Accept: application/json")
    @POST("connect/token")
    suspend fun exchangeAuthCode(
        @Field("grant_type") grantType: String = "authorization_code",
        @Field("code") code: String,
        @Field("redirect_uri") redirectUri: String,
        @Field("client_id") clientId: String,
        @Field("code_verifier") codeVerifier: String,
    ): Response<OAuthTokenResponse>

    @FormUrlEncoded
    @Headers("Accept: application/json")
    @POST("connect/token")
    suspend fun refreshToken(
        @Field("grant_type") grantType: String = "refresh_token",
        @Field("refresh_token") refreshToken: String,
        @Field("client_id") clientId: String,
    ): Response<OAuthTokenResponse>
}

interface XeroApi {
    @Headers("Accept: application/json")
    @GET("connections")
    suspend fun getConnections(
        @Header("Authorization") bearerToken: String,
    ): Response<List<XeroTenantConnection>>

    @Headers("Accept: application/json", "Content-Type: application/json")
    @POST("api.xro/2.0/Invoices")
    suspend fun createInvoices(
        @Header("Authorization") bearerToken: String,
        @Header("Xero-tenant-id") tenantId: String,
        @Body envelope: XeroInvoicesEnvelope,
    ): Response<XeroInvoicesResponse>
}

data class AccountingSyncResult(
    val syncedCount: Int,
    val totalAmountPaise: Long,
    val externalReference: String,
    val message: String,
    val apiExecuted: Boolean,
)

class AccountingSyncService(
    private val settingsStore: SettingsAndQueueStore,
) {
    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val quickBooksOAuthApi: QuickBooksOAuthApi = Retrofit.Builder()
        .baseUrl("https://oauth.platform.intuit.com/")
        .client(httpClient)
        .addConverterFactory(MoshiConverterFactory.create(moshi))
        .build()
        .create(QuickBooksOAuthApi::class.java)

    private val quickBooksApi: QuickBooksApi = Retrofit.Builder()
        .baseUrl("https://quickbooks.api.intuit.com/")
        .client(httpClient)
        .addConverterFactory(MoshiConverterFactory.create(moshi))
        .build()
        .create(QuickBooksApi::class.java)

    private val xeroOAuthApi: XeroOAuthApi = Retrofit.Builder()
        .baseUrl("https://identity.xero.com/")
        .client(httpClient)
        .addConverterFactory(MoshiConverterFactory.create(moshi))
        .build()
        .create(XeroOAuthApi::class.java)

    private val xeroApi: XeroApi = Retrofit.Builder()
        .baseUrl("https://api.xero.com/")
        .client(httpClient)
        .addConverterFactory(MoshiConverterFactory.create(moshi))
        .build()
        .create(XeroApi::class.java)

    fun isQuickBooksConfigured(tokens: AccountingTokenBundle = AccountingTokenBundle()): Boolean {
        val hasOAuth = tokens.qbAccessToken.isNotBlank() && tokens.qbRealmId.isNotBlank()
        val hasBuildConfig = isConfiguredSecret(BuildConfig.QUICKBOOKS_CLIENT_ID) &&
            isConfiguredSecret(BuildConfig.QUICKBOOKS_REALM_ID) &&
            isConfiguredSecret(BuildConfig.QUICKBOOKS_ACCESS_TOKEN)
        return hasOAuth || hasBuildConfig
    }

    fun isXeroConfigured(tokens: AccountingTokenBundle = AccountingTokenBundle()): Boolean {
        val hasOAuth = tokens.xeroAccessToken.isNotBlank() && tokens.xeroTenantId.isNotBlank()
        val hasBuildConfig = isConfiguredSecret(BuildConfig.XERO_CLIENT_ID) &&
            isConfiguredSecret(BuildConfig.XERO_TENANT_ID) &&
            isConfiguredSecret(BuildConfig.XERO_ACCESS_TOKEN)
        return hasOAuth || hasBuildConfig
    }

    /**
     * Initiates OAuth2 Authorization Code + PKCE (S256) flow for QuickBooks or Xero.
     */
    suspend fun launchOAuthConsent(context: Context, provider: AccountingProvider): Result<String> {
        val pkceVerifier = generatePkceVerifier()
        val pkceChallenge = computePkceChallenge(pkceVerifier)
        val state = "${provider.name.lowercase(Locale.ROOT)}_${generateRandomToken(16)}"

        val url = when (provider) {
            AccountingProvider.QUICKBOOKS -> {
                val clientId = BuildConfig.QUICKBOOKS_CLIENT_ID
                if (!isConfiguredSecret(clientId)) {
                    return Result.failure(
                        IllegalStateException(
                            "Set QUICKBOOKS_CLIENT_ID in the AI Studio Secrets panel to authorize QuickBooks Online OAuth2."
                        )
                    )
                }
                Uri.parse("https://appcenter.intuit.com/connect/oauth2").buildUpon()
                    .appendQueryParameter("client_id", clientId)
                    .appendQueryParameter("response_type", "code")
                    .appendQueryParameter("scope", "com.intuit.quickbooks.accounting")
                    .appendQueryParameter("redirect_uri", QB_REDIRECT_URI)
                    .appendQueryParameter("state", state)
                    .appendQueryParameter("code_challenge", pkceChallenge)
                    .appendQueryParameter("code_challenge_method", "S256")
                    .build()
                    .toString()
            }
            AccountingProvider.XERO -> {
                val clientId = BuildConfig.XERO_CLIENT_ID
                if (!isConfiguredSecret(clientId)) {
                    return Result.failure(
                        IllegalStateException(
                            "Set XERO_CLIENT_ID in the AI Studio Secrets panel to authorize Xero OAuth2."
                        )
                    )
                }
                Uri.parse("https://login.xero.com/identity/connect/authorize").buildUpon()
                    .appendQueryParameter("response_type", "code")
                    .appendQueryParameter("client_id", clientId)
                    .appendQueryParameter("redirect_uri", XERO_REDIRECT_URI)
                    .appendQueryParameter("scope", "openid profile email accounting.transactions offline_access")
                    .appendQueryParameter("state", state)
                    .appendQueryParameter("code_challenge", pkceChallenge)
                    .appendQueryParameter("code_challenge_method", "S256")
                    .build()
                    .toString()
            }
        }

        settingsStore.saveOAuthPendingPkce(state = state, verifier = pkceVerifier)

        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            Result.success("Opened ${provider.displayName} OAuth2 PKCE consent flow.")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Completes OAuth2 callback deep-link (paychime://oauth/quickbooks or paychime://oauth/xero)
     * with CSRF state validation and PKCE token exchange.
     */
    suspend fun handleOAuthRedirect(uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        if (uri.scheme != "paychime" || uri.host != "oauth") {
            return@withContext Result.failure(IllegalArgumentException("Unsupported OAuth redirect URI."))
        }
        val provider = when (uri.path?.trim('/')) {
            "quickbooks" -> AccountingProvider.QUICKBOOKS
            "xero" -> AccountingProvider.XERO
            else -> return@withContext Result.failure(IllegalArgumentException("Unknown accounting OAuth path."))
        }
        val code = uri.getQueryParameter("code")
            ?: return@withContext Result.failure(IllegalStateException("Authorization code missing in callback."))
        val returnedState = uri.getQueryParameter("state").orEmpty()
        val bundle = settingsStore.getAccountingTokens()

        if (bundle.pendingOAuthState.isBlank() || returnedState != bundle.pendingOAuthState) {
            return@withContext Result.failure(SecurityException("OAuth state mismatch; authorization rejected."))
        }

        // Consume one-time state & PKCE verifier so callbacks cannot be replayed
        settingsStore.clearOAuthPendingPkce()

        return@withContext try {
            when (provider) {
                AccountingProvider.QUICKBOOKS -> {
                    val realmId = uri.getQueryParameter("realmId") ?: BuildConfig.QUICKBOOKS_REALM_ID
                    val resp = quickBooksOAuthApi.exchangeAuthCode(
                        code = code,
                        redirectUri = QB_REDIRECT_URI,
                        clientId = BuildConfig.QUICKBOOKS_CLIENT_ID,
                        codeVerifier = bundle.pendingPkceVerifier,
                    )
                    val body = resp.body()
                    if (resp.isSuccessful && !body?.accessToken.isNullOrBlank()) {
                        settingsStore.saveQuickBooksSession(
                            accessToken = body!!.accessToken!!,
                            refreshToken = body.refreshToken.orEmpty(),
                            realmId = realmId,
                        )
                        Result.success("Connected QuickBooks Online (Realm $realmId).")
                    } else {
                        Result.failure(IllegalStateException("QuickBooks token exchange failed (HTTP ${resp.code()})."))
                    }
                }
                AccountingProvider.XERO -> {
                    val resp = xeroOAuthApi.exchangeAuthCode(
                        code = code,
                        redirectUri = XERO_REDIRECT_URI,
                        clientId = BuildConfig.XERO_CLIENT_ID,
                        codeVerifier = bundle.pendingPkceVerifier,
                    )
                    val body = resp.body()
                    if (resp.isSuccessful && !body?.accessToken.isNullOrBlank()) {
                        val token = body!!.accessToken!!
                        val connResp = xeroApi.getConnections("Bearer $token")
                        val tenant = connResp.body()?.firstOrNull()
                        val tenantId = tenant?.tenantId ?: BuildConfig.XERO_TENANT_ID
                        settingsStore.saveXeroSession(
                            accessToken = token,
                            refreshToken = body.refreshToken.orEmpty(),
                            tenantId = tenantId,
                        )
                        Result.success("Connected Xero (${tenant?.tenantName ?: tenantId}).")
                    } else {
                        Result.failure(IllegalStateException("Xero token exchange failed (HTTP ${resp.code()})."))
                    }
                }
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException("${provider.displayName} OAuth callback failed: ${e.localizedMessage}"))
        }
    }

    /**
     * Verifies live API connectivity & authentication against QuickBooks CompanyInfo or Xero Connections.
     */
    suspend fun verifyConnection(provider: AccountingProvider): Result<String> = withContext(Dispatchers.IO) {
        val tokens = settingsStore.getAccountingTokens()
        return@withContext try {
            when (provider) {
                AccountingProvider.QUICKBOOKS -> {
                    val (token, realmId) = resolveQuickBooksCredentials(tokens)
                        ?: return@withContext Result.failure(
                            IllegalStateException("QuickBooks credentials not configured. Authorize OAuth2 or add secrets in AI Studio.")
                        )
                    val resp = quickBooksApi.getCompanyInfo(realmId, "Bearer $token")
                    if (resp.isSuccessful) {
                        val name = resp.body()?.companyInfo?.companyName ?: "Realm $realmId"
                        Result.success("QuickBooks Online verified: $name")
                    } else {
                        Result.failure(IllegalStateException("QuickBooks auth check returned HTTP ${resp.code()}."))
                    }
                }
                AccountingProvider.XERO -> {
                    val (token, _) = resolveXeroCredentials(tokens)
                        ?: return@withContext Result.failure(
                            IllegalStateException("Xero credentials not configured. Authorize OAuth2 or add secrets in AI Studio.")
                        )
                    val resp = xeroApi.getConnections("Bearer $token")
                    if (resp.isSuccessful) {
                        val org = resp.body()?.firstOrNull()?.tenantName ?: "Xero Organisation"
                        Result.success("Xero API verified: $org")
                    } else {
                        Result.failure(IllegalStateException("Xero auth check returned HTTP ${resp.code()}."))
                    }
                }
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException("${provider.displayName} connection failed: ${e.localizedMessage}"))
        }
    }

    suspend fun pushTransactionsToQuickBooks(
        transactions: List<PaymentTransaction>,
    ): Result<AccountingSyncResult> = withContext(Dispatchers.IO) {
        if (transactions.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("No unreconciled UPI transactions selected."))
        }
        val tokens = settingsStore.getAccountingTokens()
        val creds = resolveQuickBooksCredentials(tokens)
            ?: return@withContext Result.failure(
                IllegalStateException(
                    "QuickBooks API credentials are not configured yet. Authorize OAuth2, configure AI Studio Secrets, or export a QuickBooks IIF batch."
                )
            )
        var (accessToken, realmId) = creds
        var currentRefreshToken = tokens.qbRefreshToken

        val dateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val batch = transactions.take(25)
        val createdIds = mutableListOf<String>()
        var syncedTotal = 0L

        for (txn in batch) {
            val docDate = dateFmt.format(txn.createdAt?.toDate() ?: Date())
            val req = QbSalesReceiptRequest(
                docNumber = "UPI-${txn.utrNumber.takeLast(8)}",
                txnDate = docDate,
                privateNote = "PayChime Outlet: ${txn.outletName} | App: ${txn.upiApp} | UTR: ${txn.utrNumber}",
                line = listOf(
                    QbLineItem(
                        amount = txn.amountPaise / 100.0,
                        description = "UPI Payment from ${txn.payerName} (${txn.upiApp})"
                    )
                )
            )
            try {
                var resp = quickBooksApi.createSalesReceipt(realmId, "Bearer $accessToken", req)
                if (resp.code() == 401 && currentRefreshToken.isNotBlank() && isConfiguredSecret(BuildConfig.QUICKBOOKS_CLIENT_ID)) {
                    val refreshed = quickBooksOAuthApi.refreshToken(
                        refreshToken = currentRefreshToken,
                        clientId = BuildConfig.QUICKBOOKS_CLIENT_ID,
                    ).body()
                    if (!refreshed?.accessToken.isNullOrBlank()) {
                        accessToken = refreshed!!.accessToken!!
                        currentRefreshToken = refreshed.refreshToken?.takeIf { it.isNotBlank() } ?: currentRefreshToken
                        settingsStore.saveQuickBooksSession(accessToken, currentRefreshToken, realmId)
                        resp = quickBooksApi.createSalesReceipt(realmId, "Bearer $accessToken", req)
                    }
                }

                if (resp.isSuccessful) {
                    createdIds.add(resp.body()?.salesReceipt?.id ?: "QB-${txn.utrNumber.takeLast(6)}")
                    syncedTotal += txn.amountPaise
                } else if (createdIds.isNotEmpty()) {
                    // Return partial success so already-created QuickBooks receipts are marked reconciled
                    return@withContext Result.success(
                        AccountingSyncResult(
                            syncedCount = createdIds.size,
                            totalAmountPaise = syncedTotal,
                            externalReference = createdIds.first(),
                            message = "Synced ${createdIds.size}/${batch.size} receipts to QuickBooks before HTTP ${resp.code()}.",
                            apiExecuted = true,
                        )
                    )
                } else {
                    return@withContext Result.failure(
                        IllegalStateException("QuickBooks API HTTP ${resp.code()}: verify OAuth token and Realm ID.")
                    )
                }
            } catch (e: Exception) {
                if (createdIds.isNotEmpty()) {
                    return@withContext Result.success(
                        AccountingSyncResult(
                            syncedCount = createdIds.size,
                            totalAmountPaise = syncedTotal,
                            externalReference = createdIds.first(),
                            message = "Synced ${createdIds.size}/${batch.size} receipts before network interruption.",
                            apiExecuted = true,
                        )
                    )
                }
                return@withContext Result.failure(
                    IllegalStateException("QuickBooks network error: ${e.localizedMessage}")
                )
            }
        }

        Result.success(
            AccountingSyncResult(
                syncedCount = createdIds.size,
                totalAmountPaise = syncedTotal,
                externalReference = createdIds.firstOrNull() ?: "QB-SYNC",
                message = "Synced ${createdIds.size} UPI receipt(s) to QuickBooks Online.",
                apiExecuted = true,
            )
        )
    }

    suspend fun pushTransactionsToXero(
        transactions: List<PaymentTransaction>,
    ): Result<AccountingSyncResult> = withContext(Dispatchers.IO) {
        if (transactions.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("No unreconciled UPI transactions selected."))
        }
        val tokens = settingsStore.getAccountingTokens()
        val creds = resolveXeroCredentials(tokens)
            ?: return@withContext Result.failure(
                IllegalStateException(
                    "Xero API credentials are not configured yet. Authorize OAuth2, configure AI Studio Secrets, or export a Xero CSV batch."
                )
            )
        var (accessToken, tenantId) = creds

        val dateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val batch = transactions.take(25)
        val xeroInvoices = batch.map { txn ->
            val dateStr = dateFmt.format(txn.createdAt?.toDate() ?: Date())
            XeroInvoicePayload(
                contact = XeroContact(name = txn.payerName),
                date = dateStr,
                dueDate = dateStr,
                reference = "UPI-${txn.utrNumber} (${txn.outletName})",
                lineItems = listOf(
                    XeroLineItem(
                        description = "UPI Receipt via ${txn.upiApp} — Outlet ${txn.outletName}",
                        unitAmount = txn.amountPaise / 100.0,
                    )
                )
            )
        }

        return@withContext try {
            var resp = xeroApi.createInvoices(
                bearerToken = "Bearer $accessToken",
                tenantId = tenantId,
                envelope = XeroInvoicesEnvelope(invoices = xeroInvoices),
            )
            if (resp.code() == 401 && tokens.xeroRefreshToken.isNotBlank() && isConfiguredSecret(BuildConfig.XERO_CLIENT_ID)) {
                val refreshed = xeroOAuthApi.refreshToken(
                    refreshToken = tokens.xeroRefreshToken,
                    clientId = BuildConfig.XERO_CLIENT_ID,
                ).body()
                if (!refreshed?.accessToken.isNullOrBlank()) {
                    accessToken = refreshed!!.accessToken!!
                    val nextRefresh = refreshed.refreshToken?.takeIf { it.isNotBlank() } ?: tokens.xeroRefreshToken
                    settingsStore.saveXeroSession(accessToken, nextRefresh, tenantId)
                    resp = xeroApi.createInvoices(
                        bearerToken = "Bearer $accessToken",
                        tenantId = tenantId,
                        envelope = XeroInvoicesEnvelope(invoices = xeroInvoices),
                    )
                }
            }

            if (resp.isSuccessful) {
                val created = resp.body()?.invoices.orEmpty()
                val firstId = created.firstOrNull()?.invoiceId ?: "XERO-${System.currentTimeMillis()}"
                Result.success(
                    AccountingSyncResult(
                        syncedCount = batch.size,
                        totalAmountPaise = batch.sumOf { it.amountPaise },
                        externalReference = firstId,
                        message = "Synced ${batch.size} UPI entries to Xero Accounting.",
                        apiExecuted = true,
                    )
                )
            } else {
                Result.failure(
                    IllegalStateException("Xero API HTTP ${resp.code()}: verify OAuth token and Tenant ID.")
                )
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException("Xero network error: ${e.localizedMessage}"))
        }
    }

    fun exportReconciliationBatch(
        context: Context,
        provider: AccountingProvider,
        transactions: List<PaymentTransaction>,
        invoices: List<TaxInvoice>,
    ): Result<String> {
        if (transactions.isEmpty() && invoices.isEmpty()) {
            return Result.failure(IllegalArgumentException("No records available to export."))
        }
        return try {
            val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
            val (fileName, mimeType, content) = when (provider) {
                AccountingProvider.QUICKBOOKS -> Triple(
                    "paychime_quickbooks_$stamp.iif",
                    "text/plain",
                    buildQuickBooksIif(transactions)
                )
                AccountingProvider.XERO -> Triple(
                    "paychime_xero_$stamp.csv",
                    "text/csv",
                    buildXeroCsv(transactions, invoices)
                )
            }

            val outFile = File(exportDir, fileName)
            outFile.writeText(content, Charsets.UTF_8)

            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                outFile
            )
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "PayChime ${provider.displayName} Reconciliation Batch")
                clipData = ClipData.newRawUri(fileName, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(shareIntent, "Export to ${provider.displayName}").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(chooser)
            Result.success(fileName)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun resolveQuickBooksCredentials(tokens: AccountingTokenBundle): Pair<String, String>? {
        if (tokens.qbAccessToken.isNotBlank() && tokens.qbRealmId.isNotBlank()) {
            return tokens.qbAccessToken to tokens.qbRealmId
        }
        if (isConfiguredSecret(BuildConfig.QUICKBOOKS_ACCESS_TOKEN) && isConfiguredSecret(BuildConfig.QUICKBOOKS_REALM_ID)) {
            return BuildConfig.QUICKBOOKS_ACCESS_TOKEN to BuildConfig.QUICKBOOKS_REALM_ID
        }
        return null
    }

    private fun resolveXeroCredentials(tokens: AccountingTokenBundle): Pair<String, String>? {
        if (tokens.xeroAccessToken.isNotBlank() && tokens.xeroTenantId.isNotBlank()) {
            return tokens.xeroAccessToken to tokens.xeroTenantId
        }
        if (isConfiguredSecret(BuildConfig.XERO_ACCESS_TOKEN) && isConfiguredSecret(BuildConfig.XERO_TENANT_ID)) {
            return BuildConfig.XERO_ACCESS_TOKEN to BuildConfig.XERO_TENANT_ID
        }
        return null
    }

    private fun buildQuickBooksIif(transactions: List<PaymentTransaction>): String {
        val dateFmt = SimpleDateFormat("MM/dd/yyyy", Locale.US)
        val sb = StringBuilder()
        sb.appendLine("!TRNS\tTRNSTYPE\tDATE\tACCNT\tNAME\tAMOUNT\tDOCNUM\tMEMO")
        sb.appendLine("!SPL\tTRNSTYPE\tDATE\tACCNT\tNAME\tAMOUNT\tDOCNUM\tMEMO")
        sb.appendLine("!ENDTRNS")
        transactions.filter { it.status != "REFUNDED" }.forEach { txn ->
            val date = dateFmt.format(txn.createdAt?.toDate() ?: Date())
            val amt = String.format(Locale.US, "%.2f", txn.amountPaise / 100.0)
            val payer = sanitizeIifField(txn.payerName)
            val utr = sanitizeIifField(txn.utrNumber)
            val memo = sanitizeIifField("${txn.outletName} | ${txn.upiApp} | UTR ${txn.utrNumber}")
            sb.appendLine("TRNS\tDEPOSIT\t$date\tUndeposited Funds\t$payer\t$amt\t$utr\t$memo")
            sb.appendLine("SPL\tDEPOSIT\t$date\tUPI Sales Income\t$payer\t-$amt\t$utr\t$memo")
            sb.appendLine("ENDTRNS")
        }
        return sb.toString()
    }

    private fun buildXeroCsv(transactions: List<PaymentTransaction>, invoices: List<TaxInvoice>): String {
        val dateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val invoiceByTxn = invoices.associateBy { it.transactionId }
        val sb = StringBuilder()
        sb.appendLine("*ContactName,*InvoiceNumber,*InvoiceDate,*DueDate,*Description,*Quantity,*UnitAmount,*AccountCode,*TaxType,Outlet,UTR")
        transactions.filter { it.status != "REFUNDED" }.forEachIndexed { index, txn ->
            val date = dateFmt.format(txn.createdAt?.toDate() ?: Date())
            val linked = invoiceByTxn[txn.id]
            val invNum = linked?.invoiceNumber ?: "UPI-${index + 1}-${txn.utrNumber.takeLast(6)}"
            val amt = String.format(Locale.US, "%.2f", txn.amountPaise / 100.0)
            val taxType = if (linked != null) "GST ${linked.taxRateBps / 100}%" else "Tax Exempt"
            val desc = escapeCsvField("UPI Receipt via ${txn.upiApp} (${txn.outletName})")
            val contact = escapeCsvField(txn.payerName)
            val outlet = escapeCsvField(txn.outletName)
            val safeInvNum = escapeCsvField(invNum)
            val safeUtr = escapeCsvField(txn.utrNumber)
            sb.appendLine("$contact,$safeInvNum,$date,$date,$desc,1,$amt,200,$taxType,$outlet,$safeUtr")
        }
        return sb.toString()
    }

    private fun sanitizeIifField(raw: String): String {
        val cleaned = raw.replace(Regex("[\\t\\r\\n]+"), " ").trim()
        return if (cleaned.firstOrNull() in setOf('=', '+', '-', '@')) "'$cleaned" else cleaned
    }

    private fun escapeCsvField(raw: String): String {
        val cleaned = raw.replace(Regex("[\\r\\n]+"), " ").trim()
        val safeFormula = if (cleaned.firstOrNull() in setOf('=', '+', '-', '@')) "'$cleaned" else cleaned
        val escaped = safeFormula.replace("\"", "\"\"")
        return if (escaped.contains(',') || escaped.contains('"')) "\"$escaped\"" else escaped
    }

    private fun generatePkceVerifier(): String = generateRandomToken(48)

    private fun computePkceChallenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun generateRandomToken(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun isConfiguredSecret(value: String?): Boolean {
        if (value.isNullOrBlank()) return false
        return !value.startsWith("YOUR_") && !value.startsWith("MY_")
    }

    companion object {
        const val QB_REDIRECT_URI = "paychime://oauth/quickbooks"
        const val XERO_REDIRECT_URI = "paychime://oauth/xero"
    }
}
