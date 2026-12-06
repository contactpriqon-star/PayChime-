package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.TaxInvoice
import com.example.data.model.TaxMode
import com.example.data.model.UiState
import com.example.pos.PosHardwareManager
import com.example.tax.TaxCalculator
import com.example.tax.formatInr
import com.example.tax.formatTaxRate
import com.example.ui.components.StatusPill
import com.example.ui.components.formatTimestamp
import com.example.ui.theme.MonoFontFamily
import com.example.viewmodel.PayChimeViewModel
import kotlin.math.roundToLong

@Composable
fun InvoicingTaxScreen(
    viewModel: PayChimeViewModel,
) {
    val context = LocalContext.current
    val invoicesState by viewModel.invoicesState.collectAsStateWithLifecycle()
    val outletsState by viewModel.outletsState.collectAsStateWithLifecycle()
    val selectedOutletId by viewModel.selectedOutletId.collectAsStateWithLifecycle()

    val outlets = (outletsState as? UiState.Success)?.data.orEmpty()
    val allInvoices = (invoicesState as? UiState.Success)?.data.orEmpty()
    val scopedInvoices = remember(allInvoices, selectedOutletId) {
        allInvoices.filter { selectedOutletId == null || it.outletId == selectedOutletId }
    }
    val outletScopeName = outlets.firstOrNull { it.id == selectedOutletId }?.name ?: "All Outlets"
    val taxReport = remember(scopedInvoices) { TaxCalculator.summarizeInvoices(scopedInvoices) }

    // Interactive GST Calculator & Instant Invoice Creator State
    var calcAmountText by remember { mutableStateOf("1000.00") }
    var calcCustomerName by remember { mutableStateOf("Walk-in Customer") }
    var calcCustomerGstin by remember { mutableStateOf("") }
    var calcSlabBps by remember { mutableLongStateOf(1800L) }
    var calcTaxMode by remember { mutableStateOf(TaxMode.INTRA_STATE) }
    var calcTaxInclusive by remember { mutableStateOf(true) }
    var emailTargetInvoice by remember { mutableStateOf<TaxInvoice?>(null) }

    val amountPaise = ((calcAmountText.replace(",", "").toDoubleOrNull() ?: 0.0) * 100.0).roundToLong()
    val breakdown = remember(amountPaise, calcSlabBps, calcTaxMode, calcTaxInclusive) {
        TaxCalculator.calculate(amountPaise, calcSlabBps, calcTaxMode, calcTaxInclusive)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 840.dp)
                .align(Alignment.TopCenter),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Text(
                    text = "Invoicing & GST Tax Studio",
                    style = MaterialTheme.typography.headlineSmall,
                )
            }

            // 1. End-of-Month GST Liability Summary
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
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column {
                                Text("End-of-Month Tax Summary", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "$outletScopeName • ${taxReport.invoiceCount} active invoice(s)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            FilledTonalButton(
                                onClick = {
                                    PosHardwareManager.printMonthlyTaxReportPdf(
                                        context = context,
                                        outletScopeName = outletScopeName,
                                        report = taxReport,
                                    )
                                },
                                modifier = Modifier.testTag("print_monthly_tax_report_button"),
                            ) {
                                Icon(Icons.Filled.PictureAsPdf, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("PDF Report")
                            }
                        }

                        HorizontalDivider()

                        TaxSummaryRow("Taxable Value", formatInr(taxReport.taxableSubtotalPaise))
                        TaxSummaryRow("CGST Liability", formatInr(taxReport.totalCgstPaise))
                        TaxSummaryRow("SGST Liability", formatInr(taxReport.totalSgstPaise))
                        TaxSummaryRow("IGST Liability", formatInr(taxReport.totalIgstPaise))
                        HorizontalDivider()
                        TaxSummaryRow("Total GST Payable", formatInr(taxReport.totalTaxPaise), emphasize = true)
                        TaxSummaryRow("Gross Invoiced Sales", formatInr(taxReport.grossRevenuePaise), emphasize = true)
                    }
                }
            }

            // 2. Interactive GST Calculator & Automated Invoice Generator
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
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Calculate,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Text("GST Calculator & Instant Invoice", style = MaterialTheme.typography.titleMedium)
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedTextField(
                                value = calcAmountText,
                                onValueChange = { calcAmountText = it },
                                label = { Text("Amount (INR)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("tax_calc_amount_input"),
                            )
                            OutlinedTextField(
                                value = calcCustomerName,
                                onValueChange = { calcCustomerName = it },
                                label = { Text("Customer") },
                                singleLine = true,
                                modifier = Modifier.weight(1.2f),
                            )
                        }

                        OutlinedTextField(
                            value = calcCustomerGstin,
                            onValueChange = { calcCustomerGstin = it.uppercase() },
                            label = { Text("Customer GSTIN (Optional B2B)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(TaxCalculator.STANDARD_GST_SLABS_BPS) { slab ->
                                FilterChip(
                                    selected = calcSlabBps == slab,
                                    onClick = { calcSlabBps = slab },
                                    label = { Text("GST ${formatTaxRate(slab)}") },
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(
                                selected = calcTaxMode == TaxMode.INTRA_STATE,
                                onClick = { calcTaxMode = TaxMode.INTRA_STATE },
                                label = { Text("CGST + SGST") },
                                modifier = Modifier.weight(1f),
                            )
                            FilterChip(
                                selected = calcTaxMode == TaxMode.INTER_STATE,
                                onClick = { calcTaxMode = TaxMode.INTER_STATE },
                                label = { Text("IGST (Inter-State)") },
                                modifier = Modifier.weight(1f),
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (calcTaxInclusive) "Amount is Tax-Inclusive (MRP)" else "Add Tax on Top (Exclusive)",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Switch(
                                checked = calcTaxInclusive,
                                onCheckedChange = { calcTaxInclusive = it },
                            )
                        }

                        // Live Computed Breakdown Box
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                TaxSummaryRow("Base Taxable Amount", formatInr(breakdown.subtotalPaise))
                                if (calcTaxMode == TaxMode.INTRA_STATE) {
                                    TaxSummaryRow("CGST (${formatTaxRate(calcSlabBps / 2)})", formatInr(breakdown.cgstPaise))
                                    TaxSummaryRow("SGST (${formatTaxRate(calcSlabBps / 2)})", formatInr(breakdown.sgstPaise))
                                } else {
                                    TaxSummaryRow("IGST (${formatTaxRate(calcSlabBps)})", formatInr(breakdown.igstPaise))
                                }
                                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                                TaxSummaryRow("Invoice Grand Total", formatInr(breakdown.grandTotalPaise), emphasize = true)
                            }
                        }

                        Button(
                            onClick = {
                                if (amountPaise > 0L) {
                                    viewModel.createStandaloneInvoice(
                                        customerName = calcCustomerName,
                                        customerGstin = calcCustomerGstin.ifBlank { null },
                                        amountPaise = amountPaise,
                                        taxRateBps = calcSlabBps,
                                        taxMode = calcTaxMode,
                                        taxInclusive = calcTaxInclusive,
                                        outletId = selectedOutletId,
                                        notes = "Issued via PayChime GST Studio",
                                    )
                                }
                            },
                            enabled = amountPaise > 0L && calcCustomerName.isNotBlank(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("create_gst_invoice_button"),
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Generate & Save GST Invoice")
                        }
                    }
                }
            }

            // 3. Generated Invoices History
            item {
                Text(
                    text = "Issued Invoices (${scopedInvoices.size})",
                    style = MaterialTheme.typography.titleMedium,
                )
            }

            if (scopedInvoices.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ReceiptLong,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "Generate an invoice above or enable Auto-Invoice in Settings to generate GST receipts on every UPI credit.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {
                items(scopedInvoices, key = { it.id }) { inv ->
                    InvoiceCard(
                        invoice = inv,
                        onEmailPdf = { emailTargetInvoice = inv },
                        onPrintPdf = { PosHardwareManager.printInvoicePdf(context, inv) },
                        onVoid = { viewModel.voidInvoice(inv.id, "Voided from Invoicing Studio") },
                    )
                }
            }
        }
    }

    val emailInvoice = emailTargetInvoice
    if (emailInvoice != null) {
        EmailInvoiceDialog(
            invoiceNumber = emailInvoice.invoiceNumber,
            customerName = emailInvoice.customerName,
            onDismiss = { emailTargetInvoice = null },
            onSend = { recipient ->
                viewModel.emailInvoicePdf(context, emailInvoice, recipient)
                emailTargetInvoice = null
            },
        )
    }
}

@Composable
private fun EmailInvoiceDialog(
    invoiceNumber: String,
    customerName: String,
    onDismiss: () -> Unit,
    onSend: (String?) -> Unit,
) {
    var recipientEmail by remember { mutableStateOf("") }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Email PDF Invoice") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Generate GST Tax Invoice $invoiceNumber for $customerName as a PDF attachment and open your email app.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = recipientEmail,
                    onValueChange = { recipientEmail = it },
                    label = { Text("Recipient Email (Optional)") },
                    placeholder = { Text("customer@example.com") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("invoice_recipient_email_input"),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSend(recipientEmail.trim().ifBlank { null }) },
                modifier = Modifier.testTag("confirm_email_invoice_button"),
            ) {
                Text("Send PDF via Email")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun TaxSummaryRow(label: String, value: String, emphasize: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = if (emphasize) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodySmall,
            color = if (emphasize) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = if (emphasize) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodySmall,
            fontFamily = MonoFontFamily,
            fontWeight = if (emphasize) FontWeight.Bold else FontWeight.Medium,
            color = if (emphasize) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun InvoiceCard(
    invoice: TaxInvoice,
    onEmailPdf: () -> Unit,
    onPrintPdf: () -> Unit,
    onVoid: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = invoice.invoiceNumber,
                        style = MaterialTheme.typography.titleSmall,
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "${invoice.customerName} • ${invoice.outletName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StatusPill(
                    label = invoice.status,
                    containerColor = when (invoice.status) {
                        "VOID" -> MaterialTheme.colorScheme.errorContainer
                        "SYNCED" -> MaterialTheme.colorScheme.primaryContainer
                        else -> MaterialTheme.colorScheme.secondaryContainer
                    },
                    contentColor = when (invoice.status) {
                        "VOID" -> MaterialTheme.colorScheme.error
                        "SYNCED" -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.secondary
                    },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "GST ${formatTaxRate(invoice.taxRateBps)} (${if (invoice.taxMode == "INTRA_STATE") "CGST+SGST" else "IGST"})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = formatInr(invoice.totalPaise),
                    style = MaterialTheme.typography.titleSmall,
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            Text(
                text = formatTimestamp(invoice.createdAt?.toDate()),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalButton(
                    onClick = onEmailPdf,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("email_pdf_invoice_${invoice.id}"),
                ) {
                    Icon(
                        imageVector = androidx.compose.material.icons.Icons.Filled.Email,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Email PDF", maxLines = 1)
                }
                OutlinedButton(
                    onClick = onPrintPdf,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Filled.PictureAsPdf, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Print PDF", maxLines = 1)
                }
                if (invoice.status != "VOID") {
                    TextButton(onClick = onVoid) {
                        Text("Void", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}
