package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.FilterListOff
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.model.AccountingProvider
import com.example.data.model.PaymentTransaction
import com.example.data.model.UiState
import com.example.tax.formatInr
import com.example.ui.components.StatusPill
import com.example.ui.components.TransactionRowCard
import com.example.ui.components.formatTimestamp
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.StatusOfflineAmber
import com.example.viewmodel.PayChimeViewModel
import java.util.Date
import kotlin.math.roundToLong

private enum class AmountRangePreset(
    val label: String,
    val minPaise: Long?,
    val maxPaise: Long?,
) {
    ALL("All Amounts", null, null),
    UNDER_500("< ₹500", 0L, 49_999L),
    RANGE_500_2000("₹500 – ₹2k", 50_000L, 200_000L),
    RANGE_2000_10000("₹2k – ₹10k", 200_000L, 1_000_000L),
    OVER_10000("₹10k+", 1_000_000L, null),
    CUSTOM("Custom ₹", null, null),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LedgerScreen(
    viewModel: PayChimeViewModel,
) {
    val context = LocalContext.current
    val txnState by viewModel.transactionsState.collectAsStateWithLifecycle()
    val offlineQueue by viewModel.offlineQueue.collectAsStateWithLifecycle()
    val selectedOutletId by viewModel.selectedOutletId.collectAsStateWithLifecycle()

    var searchQuery by remember { mutableStateOf("") }
    var selectedAppFilter by remember { mutableStateOf<String?>(null) }
    var selectedAmountPreset by remember { mutableStateOf(AmountRangePreset.ALL) }
    var showCustomAmountInputs by remember { mutableStateOf(false) }
    var minAmountText by remember { mutableStateOf("") }
    var maxAmountText by remember { mutableStateOf("") }

    var selectedTxn by remember { mutableStateOf<PaymentTransaction?>(null) }
    var confirmRefundTxn by remember { mutableStateOf<PaymentTransaction?>(null) }
    var emailPdfTargetTxn by remember { mutableStateOf<PaymentTransaction?>(null) }

    val allTxns = (txnState as? UiState.Success)?.data.orEmpty()
    val distinctApps = remember(allTxns) { allTxns.map { it.upiApp }.distinct().sorted() }

    val effectiveMinPaise: Long? = remember(selectedAmountPreset, minAmountText) {
        if (selectedAmountPreset == AmountRangePreset.CUSTOM) {
            minAmountText.replace(",", "").trim().toDoubleOrNull()?.let { (it * 100.0).roundToLong() }
        } else {
            selectedAmountPreset.minPaise
        }
    }
    val effectiveMaxPaise: Long? = remember(selectedAmountPreset, maxAmountText) {
        if (selectedAmountPreset == AmountRangePreset.CUSTOM) {
            maxAmountText.replace(",", "").trim().toDoubleOrNull()?.let { (it * 100.0).roundToLong() }
        } else {
            selectedAmountPreset.maxPaise
        }
    }

    val hasActiveFilters = searchQuery.isNotBlank() ||
        selectedAppFilter != null ||
        selectedAmountPreset != AmountRangePreset.ALL

    val filteredTxns = remember(
        allTxns,
        selectedOutletId,
        selectedAppFilter,
        searchQuery,
        effectiveMinPaise,
        effectiveMaxPaise,
    ) {
        val q = searchQuery.trim()
        allTxns.filter { txn ->
            val matchesOutlet = selectedOutletId == null || txn.outletId == selectedOutletId
            val matchesApp = selectedAppFilter == null || txn.upiApp == selectedAppFilter
            val matchesAmount = (effectiveMinPaise == null || txn.amountPaise >= effectiveMinPaise) &&
                (effectiveMaxPaise == null || txn.amountPaise <= effectiveMaxPaise)
            val matchesQuery = q.isBlank() ||
                txn.id.contains(q, ignoreCase = true) ||
                txn.utrNumber.contains(q, ignoreCase = true) ||
                txn.payerName.contains(q, ignoreCase = true) ||
                txn.outletName.contains(q, ignoreCase = true) ||
                (txn.payerVpa?.contains(q, ignoreCase = true) == true)
            matchesOutlet && matchesApp && matchesAmount && matchesQuery
        }
    }

    val filteredOfflineQueue = remember(
        offlineQueue,
        selectedOutletId,
        selectedAppFilter,
        searchQuery,
        effectiveMinPaise,
        effectiveMaxPaise,
    ) {
        val q = searchQuery.trim()
        offlineQueue.filter { queued ->
            val matchesOutlet = selectedOutletId == null || queued.outletId == selectedOutletId
            val matchesApp = selectedAppFilter == null || queued.upiApp == selectedAppFilter
            val matchesAmount = (effectiveMinPaise == null || queued.amountPaise >= effectiveMinPaise) &&
                (effectiveMaxPaise == null || queued.amountPaise <= effectiveMaxPaise)
            val matchesQuery = q.isBlank() ||
                queued.localId.contains(q, ignoreCase = true) ||
                queued.utrNumber.contains(q, ignoreCase = true) ||
                queued.payerName.contains(q, ignoreCase = true) ||
                queued.outletName.contains(q, ignoreCase = true) ||
                (queued.payerVpa?.contains(q, ignoreCase = true) == true)
            matchesOutlet && matchesApp && matchesAmount && matchesQuery
        }
    }

    fun clearAllFilters() {
        searchQuery = ""
        selectedAppFilter = null
        selectedAmountPreset = AmountRangePreset.ALL
        minAmountText = ""
        maxAmountText = ""
        showCustomAmountInputs = false
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 840.dp)
                .align(Alignment.TopCenter),
        ) {
            // Anchored Top Search Bar & Amount Range Filter Header
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 2.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "UPI Transaction History",
                            style = MaterialTheme.typography.headlineSmall,
                        )
                        if (hasActiveFilters) {
                            TextButton(
                                onClick = { clearAllFilters() },
                                modifier = Modifier.testTag("clear_ledger_filters_button"),
                            ) {
                                Text("Reset")
                            }
                        }
                    }

                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        trailingIcon = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (searchQuery.isNotBlank()) {
                                    IconButton(
                                        onClick = { searchQuery = "" },
                                        modifier = Modifier.testTag("clear_search_query_button"),
                                    ) {
                                        Icon(Icons.Filled.Close, contentDescription = "Clear search")
                                    }
                                }
                                IconButton(
                                    onClick = {
                                        showCustomAmountInputs = !showCustomAmountInputs
                                        if (showCustomAmountInputs && selectedAmountPreset != AmountRangePreset.CUSTOM) {
                                            selectedAmountPreset = AmountRangePreset.CUSTOM
                                        }
                                    },
                                    modifier = Modifier.testTag("toggle_amount_filter_button"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Tune,
                                        contentDescription = "Filter by custom amount range",
                                        tint = if (selectedAmountPreset != AmountRangePreset.ALL || showCustomAmountInputs) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                }
                            }
                        },
                        placeholder = { Text("Search Transaction ID, UTR, customer name...") },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ledger_search_input"),
                    )

                    // Quick Amount Range Preset Strip
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(AmountRangePreset.entries) { preset ->
                            val isSelected = selectedAmountPreset == preset
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    selectedAmountPreset = preset
                                    showCustomAmountInputs = (preset == AmountRangePreset.CUSTOM)
                                    if (preset != AmountRangePreset.CUSTOM) {
                                        minAmountText = ""
                                        maxAmountText = ""
                                    }
                                },
                                label = { Text(preset.label) },
                                modifier = Modifier.testTag("amount_preset_${preset.name.lowercase()}"),
                            )
                        }
                    }

                    // Expandable Min / Max Amount Range Inputs
                    AnimatedVisibility(visible = showCustomAmountInputs || selectedAmountPreset == AmountRangePreset.CUSTOM) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedTextField(
                                value = minAmountText,
                                onValueChange = {
                                    minAmountText = it
                                    selectedAmountPreset = AmountRangePreset.CUSTOM
                                },
                                label = { Text("Min Amount (₹)") },
                                placeholder = { Text("0") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("min_amount_filter_input"),
                            )
                            OutlinedTextField(
                                value = maxAmountText,
                                onValueChange = {
                                    maxAmountText = it
                                    selectedAmountPreset = AmountRangePreset.CUSTOM
                                },
                                label = { Text("Max Amount (₹)") },
                                placeholder = { Text("50000") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("max_amount_filter_input"),
                            )
                        }
                    }

                    // UPI App Chips
                    if (distinctApps.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            item {
                                FilterChip(
                                    selected = selectedAppFilter == null,
                                    onClick = { selectedAppFilter = null },
                                    label = { Text("All Apps") },
                                )
                            }
                            items(distinctApps) { app ->
                                FilterChip(
                                    selected = selectedAppFilter == app,
                                    onClick = { selectedAppFilter = app },
                                    label = { Text(app) },
                                )
                            }
                        }
                    }

                    if (hasActiveFilters) {
                        val matchedTotalPaise = filteredTxns.filter { it.status != "REFUNDED" }.sumOf { it.amountPaise } +
                            filteredOfflineQueue.sumOf { it.amountPaise }
                        val totalMatches = filteredTxns.size + filteredOfflineQueue.size
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Showing $totalMatches matching transaction(s)",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = formatInr(matchedTotalPaise),
                                style = MaterialTheme.typography.labelLarge,
                                fontFamily = MonoFontFamily,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }

            HorizontalDivider()

            // Scrolling Transaction Results List
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Offline Pending Queue Items
                if (filteredOfflineQueue.isNotEmpty()) {
                    item {
                        Text(
                            text = "Queued Offline (${filteredOfflineQueue.size})",
                            style = MaterialTheme.typography.titleSmall,
                            color = StatusOfflineAmber,
                        )
                    }
                    items(filteredOfflineQueue, key = { it.localId }) { queued ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = StatusOfflineAmber.copy(alpha = 0.10f),
                            border = BorderStroke(1.dp, StatusOfflineAmber.copy(alpha = 0.4f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(Icons.Filled.CloudOff, contentDescription = null, tint = StatusOfflineAmber)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(queued.payerName, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "${queued.outletName} • ${queued.upiApp} • ${queued.utrNumber}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        formatTimestamp(Date(queued.capturedAtMs)),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    text = "+${formatInr(queued.amountPaise)}",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontFamily = MonoFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    color = StatusOfflineAmber,
                                )
                            }
                        }
                    }
                }

                when (txnState) {
                    is UiState.Loading -> {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 48.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator()
                            }
                        }
                    }
                    is UiState.Error -> {
                        item {
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = (txnState as UiState.Error).message,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(16.dp),
                                )
                            }
                        }
                    }
                    is UiState.Success -> {
                        if (filteredTxns.isEmpty() && filteredOfflineQueue.isEmpty()) {
                            if (hasActiveFilters && (allTxns.isNotEmpty() || offlineQueue.isNotEmpty())) {
                                item {
                                    Surface(
                                        shape = RoundedCornerShape(20.dp),
                                        color = MaterialTheme.colorScheme.surface,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(24.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.FilterListOff,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(36.dp),
                                            )
                                            Text(
                                                text = "No Matching Transactions",
                                                style = MaterialTheme.typography.titleMedium,
                                            )
                                            Text(
                                                text = "Try adjusting your Transaction ID / customer search query or expanding the amount range filter.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            FilledTonalButton(onClick = { clearAllFilters() }) {
                                                Text("Clear Search & Filters")
                                            }
                                        }
                                    }
                                }
                            } else {
                                item {
                                    Surface(
                                        shape = RoundedCornerShape(22.dp),
                                        color = MaterialTheme.colorScheme.surface,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(24.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            Image(
                                                painter = painterResource(id = R.drawable.img_ledger_empty_1796531205574),
                                                contentDescription = "Empty transaction ledger illustration",
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(170.dp)
                                                    .clip(RoundedCornerShape(16.dp)),
                                            )
                                            Text(
                                                text = "No UPI Payments Logged Yet",
                                                style = MaterialTheme.typography.titleMedium,
                                            )
                                            Text(
                                                text = "Enable UPI Notification Access or tap 'Test / Log UPI' on the Dashboard to capture and announce your first payment.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            items(filteredTxns, key = { it.id }) { txn ->
                                TransactionRowCard(
                                    txn = txn,
                                    onClick = { selectedTxn = txn },
                                    onReplayClick = { viewModel.replayPaymentAudio(txn) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Transaction Detail Bottom Sheet
    val detail = selectedTxn
    if (detail != null) {
        ModalBottomSheet(onDismissRequest = { selectedTxn = null }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = formatInr(detail.amountPaise),
                            style = MaterialTheme.typography.headlineMedium,
                            fontFamily = MonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = "Paid by ${detail.payerName}",
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                    StatusPill(
                        label = detail.status,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }

                HorizontalDivider()

                DetailLine("Transaction ID", detail.id)
                DetailLine("Outlet", detail.outletName)
                DetailLine("UPI App", detail.upiApp)
                DetailLine("UTR / Reference", detail.utrNumber)
                if (!detail.payerVpa.isNullOrBlank()) {
                    DetailLine("Payer VPA", detail.payerVpa)
                }
                DetailLine("Captured Via", detail.sourceMode)
                DetailLine("Timestamp", formatTimestamp(detail.createdAt?.toDate()))
                DetailLine(
                    "Accounting Sync",
                    if (detail.accountingProvider.isNullOrBlank() || detail.accountingProvider == "NONE") {
                        "Not yet reconciled"
                    } else {
                        "${detail.accountingProvider} (${detail.accountingExternalId ?: "Synced"})"
                    }
                )
                if (!detail.rawSnippet.isNullOrBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = detail.rawSnippet,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FilledTonalButton(
                        onClick = { viewModel.replayPaymentAudio(detail) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Filled.VolumeUp, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Replay Voice")
                    }
                    FilledTonalButton(
                        onClick = {
                            viewModel.printEscPosReceipt(context, detail)
                            selectedTxn = null
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Filled.Print, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("POS Print")
                    }
                }

                if (detail.status != "REFUNDED") {
                    Button(
                        onClick = {
                            emailPdfTargetTxn = detail
                            selectedTxn = null
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("email_txn_invoice_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Email,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            if (detail.invoiceId.isNullOrBlank()) {
                                "Generate & Email GST PDF Invoice"
                            } else {
                                "Email GST PDF Invoice"
                            }
                        )
                    }
                }

                if (detail.status == "SUCCESS") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                viewModel.syncSingleTransactionToAccounting(
                                    detail,
                                    AccountingProvider.QUICKBOOKS,
                                )
                                selectedTxn = null
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Sync QuickBooks", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = {
                                viewModel.syncSingleTransactionToAccounting(
                                    detail,
                                    AccountingProvider.XERO,
                                )
                                selectedTxn = null
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Sync Xero", maxLines = 1)
                        }
                    }
                }

                if (detail.status != "REFUNDED") {
                    OutlinedButton(
                        onClick = {
                            confirmRefundTxn = detail
                            selectedTxn = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Mark as Refunded", color = MaterialTheme.colorScheme.error)
                    }
                }
                Spacer(modifier = Modifier.height(20.dp))
            }
        }
    }

    val emailTxn = emailPdfTargetTxn
    if (emailTxn != null) {
        var recipientEmail by remember(emailTxn.id) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { emailPdfTargetTxn = null },
            title = { Text("Email GST PDF Invoice") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Auto-calculates GST for ${formatInr(emailTxn.amountPaise)} (${emailTxn.payerName}), generates a PDF invoice, and attaches it to an email.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = recipientEmail,
                        onValueChange = { recipientEmail = it },
                        label = { Text("Customer Email (Optional)") },
                        placeholder = { Text("customer@example.com") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ledger_invoice_email_input"),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.generateAndEmailInvoiceForTransaction(
                            context = context,
                            txn = emailTxn,
                            recipientEmail = recipientEmail.trim().ifBlank { null },
                        )
                        emailPdfTargetTxn = null
                    },
                    modifier = Modifier.testTag("confirm_ledger_email_invoice"),
                ) {
                    Text("Generate & Email PDF")
                }
            },
            dismissButton = {
                TextButton(onClick = { emailPdfTargetTxn = null }) { Text("Cancel") }
            },
        )
    }

    val refundTarget = confirmRefundTxn
    if (refundTarget != null) {
        AlertDialog(
            onDismissRequest = { confirmRefundTxn = null },
            title = { Text("Mark Payment Refunded?") },
            text = {
                Text("This permanently locks ${formatInr(refundTarget.amountPaise)} from ${refundTarget.payerName} as REFUNDED and excludes it from revenue totals.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.markTransactionRefunded(refundTarget.id)
                        confirmRefundTxn = null
                    }
                ) { Text("Confirm Refund") }
            },
            dismissButton = {
                TextButton(onClick = { confirmRefundTxn = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
    }
}
