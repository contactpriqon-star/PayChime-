package com.example.invoice

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import androidx.core.content.FileProvider
import com.example.data.model.Outlet
import com.example.data.model.PaymentTransaction
import com.example.data.model.TaxInvoice
import com.example.tax.formatInr
import com.example.tax.formatTaxRate
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object InvoicePdfGenerator {

    /**
     * Generates a styled A4 GST Tax Invoice PDF file in cacheDir/exports/ from database invoice details.
     */
    fun generateInvoicePdfFile(
        context: Context,
        invoice: TaxInvoice,
        outlet: Outlet? = null,
        transaction: PaymentTransaction? = null,
    ): Result<File> {
        val pdf = PdfDocument()
        return try {
            val pageInfo = PdfDocument.PageInfo.Builder(595, 842, 1).create()
            val page = pdf.startPage(pageInfo)
            val canvas = page.canvas

            val emerald = Color.rgb(6, 95, 70)
            val lightEmerald = Color.rgb(236, 253, 245)
            val slateDark = Color.rgb(15, 23, 42)
            val slateMuted = Color.rgb(71, 85, 105)
            val borderGray = Color.rgb(203, 213, 225)

            // Header Banner
            val headerBg = Paint().apply { color = emerald }
            canvas.drawRect(0f, 0f, 595f, 118f, headerBg)

            val headerTitle = Paint().apply {
                color = Color.WHITE
                textSize = 24f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                isAntiAlias = true
            }
            val headerSub = Paint().apply {
                color = Color.rgb(209, 250, 229)
                textSize = 12f
                isAntiAlias = true
            }
            val sectionLabel = Paint().apply {
                color = emerald
                textSize = 11f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                isAntiAlias = true
            }
            val boldText = Paint().apply {
                color = slateDark
                textSize = 13f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                isAntiAlias = true
            }
            val bodyText = Paint().apply {
                color = slateMuted
                textSize = 12f
                isAntiAlias = true
            }
            val amountBold = Paint().apply {
                color = emerald
                textSize = 17f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.RIGHT
                isAntiAlias = true
            }
            val rightBody = Paint().apply {
                color = slateDark
                textSize = 12f
                textAlign = Paint.Align.RIGHT
                isAntiAlias = true
            }
            val linePaint = Paint().apply {
                color = borderGray
                strokeWidth = 1f
            }

            canvas.drawText("TAX INVOICE", 44f, 54f, headerTitle)
            canvas.drawText("PayChime Verified UPI Merchant Receipt", 44f, 76f, headerSub)
            canvas.drawText("Invoice #${invoice.invoiceNumber}", 44f, 96f, headerSub)

            val dateStr = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.US)
                .format(invoice.createdAt?.toDate() ?: Date())
            val rightHeader = Paint(headerSub).apply { textAlign = Paint.Align.RIGHT }
            canvas.drawText("Issued: $dateStr", 551f, 54f, rightHeader)
            canvas.drawText("Status: ${invoice.status}", 551f, 76f, rightHeader)

            var y = 154f

            // Two-column Merchant & Customer Block
            canvas.drawText("ISSUED BY (MERCHANT OUTLET)", 44f, y, sectionLabel)
            canvas.drawText("BILLED TO (CUSTOMER)", 315f, y, sectionLabel)
            y += 18f

            canvas.drawText(invoice.outletName, 44f, y, boldText)
            canvas.drawText(invoice.customerName, 315f, y, boldText)
            y += 16f

            val outletGstin = invoice.outletGstin?.ifBlank { null } ?: outlet?.gstin?.ifBlank { null }
            if (outletGstin != null) {
                canvas.drawText("GSTIN: $outletGstin", 44f, y, bodyText)
            }
            if (!invoice.customerGstin.isNullOrBlank()) {
                canvas.drawText("GSTIN: ${invoice.customerGstin}", 315f, y, bodyText)
            }
            y += 16f

            if (outlet != null && (outlet.address.isNotBlank() || outlet.city.isNotBlank())) {
                val loc = listOf(outlet.address, outlet.city).filter { it.isNotBlank() }.joinToString(", ")
                canvas.drawText(loc.take(44), 44f, y, bodyText)
            }
            if (transaction != null) {
                canvas.drawText("Paid via: ${transaction.upiApp}", 315f, y, bodyText)
                y += 16f
                canvas.drawText("UTR Ref: ${transaction.utrNumber}", 315f, y, bodyText)
            }

            y += 32f
            canvas.drawLine(44f, y, 551f, y, linePaint)
            y += 22f

            // Tax Breakdown Table Header
            val tableBg = Paint().apply { color = lightEmerald }
            canvas.drawRoundRect(RectF(44f, y - 16f, 551f, y + 12f), 6f, 6f, tableBg)
            canvas.drawText("DESCRIPTION", 56f, y, sectionLabel)
            val rightHeaderLabel = Paint(sectionLabel).apply { textAlign = Paint.Align.RIGHT }
            canvas.drawText("AMOUNT (INR)", 539f, y, rightHeaderLabel)
            y += 32f

            // Line Items
            canvas.drawText("UPI Merchant Sale — Taxable Value", 56f, y, boldText)
            canvas.drawText(formatInr(invoice.subtotalPaise), 539f, y, rightBody)
            y += 24f

            canvas.drawText(
                "Applicable GST Rate: ${formatTaxRate(invoice.taxRateBps)} (${if (invoice.taxMode == "INTRA_STATE") "Intra-State" else "Inter-State"})",
                56f,
                y,
                bodyText
            )
            y += 24f

            if (invoice.taxMode == "INTRA_STATE") {
                canvas.drawText("CGST (${formatTaxRate(invoice.taxRateBps / 2)})", 56f, y, bodyText)
                canvas.drawText(formatInr(invoice.cgstPaise), 539f, y, rightBody)
                y += 22f
                canvas.drawText("SGST (${formatTaxRate(invoice.taxRateBps / 2)})", 56f, y, bodyText)
                canvas.drawText(formatInr(invoice.sgstPaise), 539f, y, rightBody)
                y += 24f
            } else {
                canvas.drawText("IGST (${formatTaxRate(invoice.taxRateBps)})", 56f, y, bodyText)
                canvas.drawText(formatInr(invoice.igstPaise), 539f, y, rightBody)
                y += 24f
            }

            canvas.drawLine(44f, y, 551f, y, linePaint)
            y += 28f

            // Grand Total Box
            canvas.drawRoundRect(RectF(44f, y - 20f, 551f, y + 18f), 8f, 8f, tableBg)
            canvas.drawText("GRAND TOTAL (PAID VIA UPI)", 56f, y + 3f, boldText)
            canvas.drawText(formatInr(invoice.totalPaise), 539f, y + 4f, amountBold)
            y += 48f

            if (!invoice.notes.isNullOrBlank()) {
                canvas.drawText("NOTES", 44f, y, sectionLabel)
                y += 16f
                canvas.drawText(invoice.notes.take(88), 44f, y, bodyText)
                y += 28f
            }

            canvas.drawLine(44f, 770f, 551f, 770f, linePaint)
            canvas.drawText(
                "Electronically generated GST tax invoice via PayChime Merchant Suite.",
                44f,
                792f,
                bodyText
            )

            pdf.finishPage(page)

            val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
            val safeName = invoice.invoiceNumber.replace(Regex("[^A-Za-z0-9_\\-]"), "_")
            val outFile = File(exportDir, "Invoice_$safeName.pdf")
            FileOutputStream(outFile).use { stream ->
                pdf.writeTo(stream)
            }
            Result.success(outFile)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            pdf.close()
        }
    }

    /**
     * Generates the PDF invoice and launches an email/share chooser with the PDF attached via FileProvider.
     */
    fun shareInvoiceViaEmail(
        context: Context,
        invoice: TaxInvoice,
        recipientEmail: String? = null,
        outlet: Outlet? = null,
        transaction: PaymentTransaction? = null,
    ): Result<String> {
        val fileResult = generateInvoicePdfFile(context, invoice, outlet, transaction)
        val pdfFile = fileResult.getOrElse { return Result.failure(it) }

        return try {
            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                pdfFile
            )
            val taxSummary = if (invoice.taxMode == "INTRA_STATE") {
                "CGST: ${formatInr(invoice.cgstPaise)} | SGST: ${formatInr(invoice.sgstPaise)}"
            } else {
                "IGST: ${formatInr(invoice.igstPaise)}"
            }
            val bodyText = buildString {
                appendLine("Hello ${invoice.customerName},")
                appendLine()
                appendLine("Please find attached your GST Tax Invoice ${invoice.invoiceNumber} from ${invoice.outletName}.")
                appendLine()
                appendLine("Taxable Subtotal: ${formatInr(invoice.subtotalPaise)}")
                appendLine("GST (${formatTaxRate(invoice.taxRateBps)}): $taxSummary")
                appendLine("Grand Total Paid: ${formatInr(invoice.totalPaise)}")
                if (transaction != null) {
                    appendLine("UPI App: ${transaction.upiApp} | UTR: ${transaction.utrNumber}")
                }
                appendLine()
                appendLine("Thank you for your payment!")
            }

            val emailIntent = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, contentUri)
                putExtra(Intent.EXTRA_SUBJECT, "Tax Invoice ${invoice.invoiceNumber} — ${invoice.outletName}")
                putExtra(Intent.EXTRA_TEXT, bodyText)
                if (!recipientEmail.isNullOrBlank()) {
                    putExtra(Intent.EXTRA_EMAIL, arrayOf(recipientEmail.trim()))
                }
                clipData = ClipData.newRawUri(pdfFile.name, contentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

            val chooser = Intent.createChooser(emailIntent, "Email PDF Invoice ${invoice.invoiceNumber}").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(chooser)
            Result.success(pdfFile.name)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
