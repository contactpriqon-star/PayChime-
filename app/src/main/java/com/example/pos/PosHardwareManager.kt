package com.example.pos

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import androidx.core.content.ContextCompat
import com.example.data.model.PaymentTransaction
import com.example.data.model.TaxInvoice
import com.example.tax.MonthlyTaxReport
import com.example.tax.formatInr
import com.example.tax.formatTaxRate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class PairedPosDevice(
    val name: String,
    val address: String,
    val deviceClass: String,
)

data class AudioOutputRoute(
    val name: String,
    val typeLabel: String,
    val externalHardware: Boolean,
)

object PosHardwareManager {

    private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    fun hasBluetoothConnectPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    @SuppressLint("MissingPermission")
    fun getPairedBluetoothPrinters(context: Context): List<PairedPosDevice> {
        if (!hasBluetoothConnectPermission(context)) return emptyList()
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btManager?.adapter ?: return emptyList()
        if (!adapter.isEnabled) return emptyList()

        return try {
            adapter.bondedDevices.orEmpty().map { device: BluetoothDevice ->
                PairedPosDevice(
                    name = device.name ?: "POS Device",
                    address = device.address ?: "00:00:00:00:00:00",
                    deviceClass = when (device.bluetoothClass?.majorDeviceClass) {
                        0x0600 -> "Thermal / Imaging POS"
                        0x0400 -> "Bluetooth Soundbox Speaker"
                        else -> "Bluetooth Peripheral"
                    }
                )
            }.sortedBy { it.name.lowercase() }
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    fun getActiveAudioOutputs(context: Context): List<AudioOutputRoute> {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return emptyList()
        val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return devices.mapNotNull { info ->
            val (label, isExternal) = when (info.type) {
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth Speaker (A2DP)" to true
                AudioDeviceInfo.TYPE_BLE_SPEAKER -> "BLE Soundbox Speaker" to true
                AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB POS Audio" to true
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_AUX_LINE ->
                    "Wired AUX Speaker" to true
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Built-in Device Speaker" to false
                else -> return@mapNotNull null
            }
            AudioOutputRoute(
                name = info.productName?.toString()?.ifBlank { label } ?: label,
                typeLabel = label,
                externalHardware = isExternal,
            )
        }.distinctBy { "${it.name}|${it.typeLabel}" }
    }

    /**
     * Generates standard 58mm/80mm ESC/POS binary receipt payload.
     */
    fun buildEscPosReceipt(
        outletName: String,
        outletGstin: String?,
        txn: PaymentTransaction,
        invoice: TaxInvoice? = null,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val dateStr = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.US)
            .format(txn.createdAt?.toDate() ?: Date())

        // ESC @ (Initialize printer)
        out.write(byteArrayOf(0x1B, 0x40))
        // Center align
        out.write(byteArrayOf(0x1B, 0x61, 0x01))
        // Bold ON
        out.write(byteArrayOf(0x1B, 0x45, 0x01))
        out.write("${outletName.uppercase()}\n".toByteArray(Charsets.US_ASCII))
        // Bold OFF
        out.write(byteArrayOf(0x1B, 0x45, 0x00))
        if (!outletGstin.isNullOrBlank()) {
            out.write("GSTIN: $outletGstin\n".toByteArray(Charsets.US_ASCII))
        }
        out.write("UPI PAYMENT RECEIPT\n".toByteArray(Charsets.US_ASCII))
        out.write("--------------------------------\n".toByteArray(Charsets.US_ASCII))

        // Left align
        out.write(byteArrayOf(0x1B, 0x61, 0x00))
        out.write("Date   : $dateStr\n".toByteArray(Charsets.US_ASCII))
        out.write("Payer  : ${txn.payerName}\n".toByteArray(Charsets.US_ASCII))
        out.write("App    : ${txn.upiApp}\n".toByteArray(Charsets.US_ASCII))
        out.write("UTR    : ${txn.utrNumber}\n".toByteArray(Charsets.US_ASCII))
        if (invoice != null) {
            out.write("Invoice: ${invoice.invoiceNumber}\n".toByteArray(Charsets.US_ASCII))
        }
        out.write("--------------------------------\n".toByteArray(Charsets.US_ASCII))

        if (invoice != null) {
            val sub = String.format(Locale.US, "Rs. %.2f", invoice.subtotalPaise / 100.0)
            out.write("Taxable: $sub\n".toByteArray(Charsets.US_ASCII))
            if (invoice.taxMode == "INTRA_STATE") {
                val cgst = String.format(Locale.US, "Rs. %.2f", invoice.cgstPaise / 100.0)
                val sgst = String.format(Locale.US, "Rs. %.2f", invoice.sgstPaise / 100.0)
                out.write("CGST   : $cgst\n".toByteArray(Charsets.US_ASCII))
                out.write("SGST   : $sgst\n".toByteArray(Charsets.US_ASCII))
            } else {
                val igst = String.format(Locale.US, "Rs. %.2f", invoice.igstPaise / 100.0)
                out.write("IGST   : $igst\n".toByteArray(Charsets.US_ASCII))
            }
        }

        // Bold ON for total
        out.write(byteArrayOf(0x1B, 0x45, 0x01))
        val total = String.format(Locale.US, "Rs. %.2f", txn.amountPaise / 100.0)
        out.write("PAID   : $total\n".toByteArray(Charsets.US_ASCII))
        out.write(byteArrayOf(0x1B, 0x45, 0x00))
        out.write("--------------------------------\n".toByteArray(Charsets.US_ASCII))
        out.write(byteArrayOf(0x1B, 0x61, 0x01))
        out.write("Verified by PayChime Soundbox\n\n\n".toByteArray(Charsets.US_ASCII))
        // Partial paper cut (GS V 66 0)
        out.write(byteArrayOf(0x1D, 0x56, 0x42, 0x00))
        return out.toByteArray()
    }

    @SuppressLint("MissingPermission")
    suspend fun sendToBluetoothPosPrinter(
        context: Context,
        printerAddress: String,
        escPosBytes: ByteArray,
    ): Result<String> = withContext(Dispatchers.IO) {
        if (!hasBluetoothConnectPermission(context)) {
            return@withContext Result.failure(IllegalStateException("Bluetooth permission not granted."))
        }
        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btManager?.adapter
            ?: return@withContext Result.failure(IllegalStateException("Bluetooth adapter unavailable."))
        if (!adapter.isEnabled) {
            return@withContext Result.failure(IllegalStateException("Turn on Bluetooth to print via ESC/POS."))
        }

        try {
            val device = adapter.getRemoteDevice(printerAddress)
            val socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
            socket.use { s ->
                s.connect()
                s.outputStream.write(escPosBytes)
                s.outputStream.flush()
            }
            Result.success("Printed ESC/POS receipt to ${device.name ?: printerAddress}")
        } catch (e: Exception) {
            Result.failure(IllegalStateException("POS printer connection failed: ${e.localizedMessage}"))
        }
    }

    /**
     * Opens the native Android Print / Save-as-PDF dialog (works on Sunmi/PAX/Wi-Fi POS & any Android device).
     */
    fun printInvoicePdf(context: Context, invoice: TaxInvoice) {
        val activity = context.findActivity() ?: return
        val printManager = activity.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return
        val jobName = "PayChime_Invoice_${invoice.invoiceNumber}"
        try {
            printManager.print(
                jobName,
                SimplePdfPrintAdapter(jobName) { canvas ->
                    drawInvoicePage(canvas, invoice)
                },
                PrintAttributes.Builder()
                    .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                    .build()
            )
        } catch (_: Exception) {
        }
    }

    fun printMonthlyTaxReportPdf(
        context: Context,
        outletScopeName: String,
        report: MonthlyTaxReport,
    ) {
        val activity = context.findActivity() ?: return
        val printManager = activity.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return
        val jobName = "PayChime_GST_Report_${outletScopeName.replace(" ", "_")}"
        try {
            printManager.print(
                jobName,
                SimplePdfPrintAdapter(jobName) { canvas ->
                    drawTaxReportPage(canvas, outletScopeName, report)
                },
                PrintAttributes.Builder()
                    .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                    .build()
            )
        } catch (_: Exception) {
        }
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

    private fun drawInvoicePage(canvas: Canvas, invoice: TaxInvoice) {
        val titlePaint = Paint().apply {
            color = Color.rgb(6, 95, 70)
            textSize = 24f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val boldPaint = Paint().apply {
            color = Color.BLACK
            textSize = 14f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val bodyPaint = Paint().apply {
            color = Color.DKGRAY
            textSize = 13f
        }
        val linePaint = Paint().apply {
            color = Color.LTGRAY
            strokeWidth = 1.5f
        }

        var y = 64f
        canvas.drawText("TAX INVOICE", 48f, y, titlePaint)
        y += 28f
        canvas.drawText(invoice.outletName, 48f, y, boldPaint)
        y += 20f
        if (!invoice.outletGstin.isNullOrBlank()) {
            canvas.drawText("GSTIN: ${invoice.outletGstin}", 48f, y, bodyPaint)
            y += 20f
        }
        canvas.drawText("Invoice No: ${invoice.invoiceNumber}", 48f, y, bodyPaint)
        y += 18f
        val dateText = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.US)
            .format(invoice.createdAt?.toDate() ?: Date())
        canvas.drawText("Issued On: $dateText", 48f, y, bodyPaint)
        y += 24f
        canvas.drawLine(48f, y, 540f, y, linePaint)
        y += 26f

        canvas.drawText("Billed To: ${invoice.customerName}", 48f, y, boldPaint)
        y += 20f
        if (!invoice.customerGstin.isNullOrBlank()) {
            canvas.drawText("Customer GSTIN: ${invoice.customerGstin}", 48f, y, bodyPaint)
            y += 20f
        }
        y += 16f

        canvas.drawText("Taxable Value", 48f, y, bodyPaint)
        canvas.drawText(formatInr(invoice.subtotalPaise), 380f, y, bodyPaint)
        y += 22f
        canvas.drawText("Tax Rate (${formatTaxRate(invoice.taxRateBps)} — ${invoice.taxMode})", 48f, y, bodyPaint)
        y += 22f
        if (invoice.taxMode == "INTRA_STATE") {
            canvas.drawText("CGST", 48f, y, bodyPaint)
            canvas.drawText(formatInr(invoice.cgstPaise), 380f, y, bodyPaint)
            y += 20f
            canvas.drawText("SGST", 48f, y, bodyPaint)
            canvas.drawText(formatInr(invoice.sgstPaise), 380f, y, bodyPaint)
            y += 22f
        } else {
            canvas.drawText("IGST", 48f, y, bodyPaint)
            canvas.drawText(formatInr(invoice.igstPaise), 380f, y, bodyPaint)
            y += 22f
        }
        canvas.drawLine(48f, y, 540f, y, linePaint)
        y += 26f
        canvas.drawText("Grand Total (UPI Paid)", 48f, y, boldPaint)
        canvas.drawText(formatInr(invoice.totalPaise), 380f, y, titlePaint)
        y += 38f
        canvas.drawText("Generated by PayChime Merchant Suite", 48f, y, bodyPaint)
    }

    private fun drawTaxReportPage(canvas: Canvas, outletScopeName: String, report: MonthlyTaxReport) {
        val titlePaint = Paint().apply {
            color = Color.rgb(6, 95, 70)
            textSize = 22f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val boldPaint = Paint().apply {
            color = Color.BLACK
            textSize = 14f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val bodyPaint = Paint().apply {
            color = Color.DKGRAY
            textSize = 13f
        }

        var y = 64f
        canvas.drawText("END-OF-MONTH GST TAX SUMMARY", 48f, y, titlePaint)
        y += 28f
        canvas.drawText("Scope: $outletScopeName", 48f, y, boldPaint)
        y += 20f
        canvas.drawText("Generated: ${SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.US).format(Date())}", 48f, y, bodyPaint)
        y += 30f

        val rows = listOf(
            "Active Invoices" to "${report.invoiceCount}",
            "Total Taxable Subtotal" to formatInr(report.taxableSubtotalPaise),
            "Total CGST" to formatInr(report.totalCgstPaise),
            "Total SGST" to formatInr(report.totalSgstPaise),
            "Total IGST" to formatInr(report.totalIgstPaise),
            "Total Tax Liability" to formatInr(report.totalTaxPaise),
            "Gross Invoiced Revenue" to formatInr(report.grossRevenuePaise),
        )
        rows.forEach { (label, value) ->
            canvas.drawText(label, 48f, y, boldPaint)
            canvas.drawText(value, 360f, y, bodyPaint)
            y += 24f
        }
        y += 16f
        canvas.drawText("Tax Collected by Slab:", 48f, y, boldPaint)
        y += 22f
        report.slabBreakdown.forEach { (bps, taxPaise) ->
            canvas.drawText("GST ${formatTaxRate(bps)}", 64f, y, bodyPaint)
            canvas.drawText(formatInr(taxPaise), 360f, y, bodyPaint)
            y += 20f
        }
    }
}

private class SimplePdfPrintAdapter(
    private val documentName: String,
    private val renderPage: (Canvas) -> Unit,
) : PrintDocumentAdapter() {
    override fun onLayout(
        oldAttributes: PrintAttributes?,
        newAttributes: PrintAttributes,
        cancellationSignal: CancellationSignal?,
        callback: LayoutResultCallback,
        extras: Bundle?,
    ) {
        if (cancellationSignal?.isCanceled == true) {
            callback.onLayoutCancelled()
            return
        }
        val info = PrintDocumentInfo.Builder("$documentName.pdf")
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(1)
            .build()
        callback.onLayoutFinished(info, true)
    }

    override fun onWrite(
        pages: Array<out PageRange>,
        destination: ParcelFileDescriptor,
        cancellationSignal: CancellationSignal?,
        callback: WriteResultCallback,
    ) {
        val pdf = PdfDocument()
        try {
            val pageInfo = PdfDocument.PageInfo.Builder(595, 842, 1).create()
            val page = pdf.startPage(pageInfo)
            renderPage(page.canvas)
            pdf.finishPage(page)
            FileOutputStream(destination.fileDescriptor).use { out ->
                pdf.writeTo(out)
            }
            callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
        } catch (e: Exception) {
            callback.onWriteFailed(e.localizedMessage)
        } finally {
            pdf.close()
        }
    }
}
