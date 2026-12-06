package com.example.tax

import com.example.data.model.TaxInvoice
import com.example.data.model.TaxMode
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToLong

data class TaxBreakdown(
    val subtotalPaise: Long,
    val totalTaxPaise: Long,
    val cgstPaise: Long,
    val sgstPaise: Long,
    val igstPaise: Long,
    val grandTotalPaise: Long,
    val taxRateBps: Long,
    val taxMode: TaxMode,
)

data class MonthlyTaxReport(
    val invoiceCount: Int,
    val taxableSubtotalPaise: Long,
    val totalCgstPaise: Long,
    val totalSgstPaise: Long,
    val totalIgstPaise: Long,
    val totalTaxPaise: Long,
    val grossRevenuePaise: Long,
    val slabBreakdown: Map<Long, Long>, // taxRateBps -> taxPaise collected
)

object TaxCalculator {

    val STANDARD_GST_SLABS_BPS = listOf(0L, 500L, 1200L, 1800L, 2800L)

    /**
     * Exact integer-paise GST calculation.
     * taxRateBps: basis points (e.g. 1800L = 18.00%).
     */
    fun calculate(
        amountPaise: Long,
        taxRateBps: Long,
        taxMode: TaxMode,
        taxInclusive: Boolean,
    ): TaxBreakdown {
        val safeAmount = amountPaise.coerceAtLeast(0L)
        val safeBps = taxRateBps.coerceIn(0L, 5000L)

        val subtotal: Long
        val totalTax: Long
        val grandTotal: Long

        if (taxInclusive) {
            grandTotal = safeAmount
            val divisor = 10_000.0 + safeBps.toDouble()
            subtotal = ((safeAmount.toDouble() * 10_000.0) / divisor).roundToLong()
            totalTax = (grandTotal - subtotal).coerceAtLeast(0L)
        } else {
            subtotal = safeAmount
            totalTax = ((safeAmount.toDouble() * safeBps.toDouble()) / 10_000.0).roundToLong()
            grandTotal = subtotal + totalTax
        }

        val cgst: Long
        val sgst: Long
        val igst: Long
        if (taxMode == TaxMode.INTRA_STATE) {
            cgst = totalTax / 2L
            sgst = totalTax - cgst
            igst = 0L
        } else {
            cgst = 0L
            sgst = 0L
            igst = totalTax
        }

        return TaxBreakdown(
            subtotalPaise = subtotal,
            totalTaxPaise = totalTax,
            cgstPaise = cgst,
            sgstPaise = sgst,
            igstPaise = igst,
            grandTotalPaise = grandTotal,
            taxRateBps = safeBps,
            taxMode = taxMode,
        )
    }

    fun summarizeInvoices(invoices: List<TaxInvoice>): MonthlyTaxReport {
        val activeInvoices = invoices.filter { it.status != "VOID" }
        val subtotal = activeInvoices.sumOf { it.subtotalPaise }
        val cgst = activeInvoices.sumOf { it.cgstPaise }
        val sgst = activeInvoices.sumOf { it.sgstPaise }
        val igst = activeInvoices.sumOf { it.igstPaise }
        val totalTax = cgst + sgst + igst
        val gross = activeInvoices.sumOf { it.totalPaise }
        val bySlab = activeInvoices
            .groupBy { it.taxRateBps }
            .mapValues { (_, list) -> list.sumOf { it.cgstPaise + it.sgstPaise + it.igstPaise } }
            .toSortedMap()

        return MonthlyTaxReport(
            invoiceCount = activeInvoices.size,
            taxableSubtotalPaise = subtotal,
            totalCgstPaise = cgst,
            totalSgstPaise = sgst,
            totalIgstPaise = igst,
            totalTaxPaise = totalTax,
            grossRevenuePaise = gross,
            slabBreakdown = bySlab,
        )
    }
}

fun formatInr(paise: Long, includeDecimals: Boolean = true): String {
    val rupees = paise / 100.0
    val format = NumberFormat.getCurrencyInstance(Locale("en", "IN"))
    format.maximumFractionDigits = if (includeDecimals) 2 else 0
    format.minimumFractionDigits = if (includeDecimals) 2 else 0
    return format.format(rupees)
}

fun formatTaxRate(bps: Long): String {
    val pct = bps / 100.0
    return if (bps % 100L == 0L) "${bps / 100}%" else String.format(Locale.US, "%.2f%%", pct)
}
