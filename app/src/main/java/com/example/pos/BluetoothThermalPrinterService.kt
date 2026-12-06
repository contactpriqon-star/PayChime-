package com.example.pos

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.data.model.PaymentTransaction
import com.example.data.model.TaxInvoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class ThermalPrinterDevice(
    val name: String,
    val address: String,
    val deviceClass: String,
    val isBonded: Boolean,
    val isLikelyPrinter: Boolean,
)

sealed interface PrinterConnectionState {
    data object Idle : PrinterConnectionState
    data object Scanning : PrinterConnectionState
    data class Pairing(val deviceName: String) : PrinterConnectionState
    data class Printing(val deviceName: String) : PrinterConnectionState
    data class Ready(val deviceName: String, val address: String) : PrinterConnectionState
    data class Error(val message: String) : PrinterConnectionState
}

/**
 * Service managing Bluetooth Classic (RFCOMM SPP) discovery, bonding/pairing,
 * and ESC/POS thermal receipt printing for 58mm and 80mm POS receipt printers.
 */
class BluetoothThermalPrinterService(context: Context) {
    private val appContext = context.applicationContext
    private val printMutex = Mutex()
    private var receiverRegistered = false

    private val _pairedPrinters = MutableStateFlow<List<ThermalPrinterDevice>>(emptyList())
    val pairedPrinters: StateFlow<List<ThermalPrinterDevice>> = _pairedPrinters.asStateFlow()

    private val _discoveredPrinters = MutableStateFlow<List<ThermalPrinterDevice>>(emptyList())
    val discoveredPrinters: StateFlow<List<ThermalPrinterDevice>> = _discoveredPrinters.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _connectionState = MutableStateFlow<PrinterConnectionState>(PrinterConnectionState.Idle)
    val connectionState: StateFlow<PrinterConnectionState> = _connectionState.asStateFlow()

    private val bluetoothReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val device = getParcelableDevice(intent) ?: return
                    if (!hasConnectPermission()) return
                    val address = device.address ?: return
                    val rawName = try {
                        device.name
                    } catch (_: SecurityException) {
                        null
                    }
                    val item = device.toThermalPrinterDevice(fallbackName = rawName)
                    val current = _discoveredPrinters.value
                    if (current.none { it.address.equals(address, ignoreCase = true) } &&
                        _pairedPrinters.value.none { it.address.equals(address, ignoreCase = true) }
                    ) {
                        _discoveredPrinters.value = (current + item)
                            .sortedByDescending { it.isLikelyPrinter }
                    }
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                    _isScanning.value = false
                    if (_connectionState.value is PrinterConnectionState.Scanning) {
                        _connectionState.value = PrinterConnectionState.Idle
                    }
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val device = getParcelableDevice(intent) ?: return
                    val bondState = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
                    val name = if (hasConnectPermission()) {
                        try {
                            device.name ?: device.address
                        } catch (_: SecurityException) {
                            device.address
                        }
                    } else {
                        "Thermal Printer"
                    }
                    when (bondState) {
                        BluetoothDevice.BOND_BONDING -> {
                            _connectionState.value = PrinterConnectionState.Pairing(name)
                        }
                        BluetoothDevice.BOND_BONDED -> {
                            refreshPairedPrinters()
                            _discoveredPrinters.value = _discoveredPrinters.value.filterNot {
                                it.address.equals(device.address, ignoreCase = true)
                            }
                            _connectionState.value = PrinterConnectionState.Ready(name, device.address)
                        }
                        BluetoothDevice.BOND_NONE -> {
                            refreshPairedPrinters()
                            if (_connectionState.value is PrinterConnectionState.Pairing) {
                                _connectionState.value = PrinterConnectionState.Error("Pairing cancelled or failed for $name.")
                            }
                        }
                    }
                }
            }
        }
    }

    fun hasConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun hasScanPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_SCAN
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun requiredBluetoothPermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN,
            )
        } else {
            emptyArray()
        }
    }

    private fun bluetoothAdapter(): BluetoothAdapter? {
        val manager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return manager?.adapter
    }

    @SuppressLint("MissingPermission")
    fun refreshPairedPrinters(): List<ThermalPrinterDevice> {
        if (!hasConnectPermission()) {
            _pairedPrinters.value = emptyList()
            return emptyList()
        }
        val adapter = bluetoothAdapter()
        if (adapter == null || !adapter.isEnabled) {
            _pairedPrinters.value = emptyList()
            return emptyList()
        }

        val devices = try {
            adapter.bondedDevices.orEmpty().map { it.toThermalPrinterDevice() }
                .sortedWith(compareByDescending<ThermalPrinterDevice> { it.isLikelyPrinter }.thenBy { it.name.lowercase() })
        } catch (_: SecurityException) {
            emptyList()
        }
        _pairedPrinters.value = devices
        return devices
    }

    @SuppressLint("MissingPermission")
    fun startDiscovery(): Result<String> {
        if (!hasConnectPermission() || !hasScanPermission()) {
            return Result.failure(IllegalStateException("Grant Bluetooth Scan & Connect permissions to discover nearby thermal printers."))
        }
        val adapter = bluetoothAdapter()
            ?: return Result.failure(IllegalStateException("Bluetooth hardware is not available on this device."))
        if (!adapter.isEnabled) {
            return Result.failure(IllegalStateException("Turn on Bluetooth to scan for thermal printers."))
        }

        ensureReceiverRegistered()
        refreshPairedPrinters()
        _discoveredPrinters.value = emptyList()

        return try {
            if (adapter.isDiscovering) {
                adapter.cancelDiscovery()
            }
            val started = adapter.startDiscovery()
            if (started) {
                _isScanning.value = true
                _connectionState.value = PrinterConnectionState.Scanning
                Result.success("Scanning for nearby Bluetooth thermal printers...")
            } else {
                Result.failure(IllegalStateException("Unable to start Bluetooth discovery. Open Bluetooth Settings to pair."))
            }
        } catch (e: SecurityException) {
            Result.failure(IllegalStateException("Bluetooth discovery permission denied."))
        }
    }

    @SuppressLint("MissingPermission")
    fun stopDiscovery() {
        if (!hasScanPermission()) return
        try {
            val adapter = bluetoothAdapter()
            if (adapter?.isDiscovering == true) {
                adapter.cancelDiscovery()
            }
        } catch (_: SecurityException) {
        }
        _isScanning.value = false
        if (_connectionState.value is PrinterConnectionState.Scanning) {
            _connectionState.value = PrinterConnectionState.Idle
        }
    }

    @SuppressLint("MissingPermission")
    fun pairPrinter(address: String): Result<String> {
        if (!hasConnectPermission()) {
            return Result.failure(IllegalStateException("Bluetooth Connect permission is required to pair printers."))
        }
        val adapter = bluetoothAdapter()
            ?: return Result.failure(IllegalStateException("Bluetooth adapter unavailable."))
        if (!adapter.isEnabled) {
            return Result.failure(IllegalStateException("Turn on Bluetooth before pairing."))
        }

        ensureReceiverRegistered()
        stopDiscovery()

        return try {
            val device = adapter.getRemoteDevice(address)
            val label = device.name ?: address
            if (device.bondState == BluetoothDevice.BOND_BONDED) {
                refreshPairedPrinters()
                _connectionState.value = PrinterConnectionState.Ready(label, address)
                return Result.success("$label is already paired.")
            }
            _connectionState.value = PrinterConnectionState.Pairing(label)
            val initiated = device.createBond()
            if (initiated) {
                Result.success("Pairing requested with $label. Confirm the Bluetooth prompt if shown.")
            } else {
                _connectionState.value = PrinterConnectionState.Error("Pairing could not start for $label.")
                Result.failure(IllegalStateException("Could not initiate pairing with $label."))
            }
        } catch (e: Exception) {
            _connectionState.value = PrinterConnectionState.Error(e.localizedMessage ?: "Pairing failed")
            Result.failure(e)
        }
    }

    fun openSystemBluetoothSettings(context: Context) {
        val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    suspend fun printTransactionReceipt(
        printerAddress: String,
        outletName: String,
        outletGstin: String?,
        txn: PaymentTransaction,
        invoice: TaxInvoice? = null,
        paperWidthMm: Int = 58,
    ): Result<String> {
        val payload = buildEscPosReceipt(
            outletName = outletName,
            outletGstin = outletGstin,
            txn = txn,
            invoice = invoice,
            paperWidthMm = paperWidthMm,
        )
        return writeRawEscPos(printerAddress, payload)
    }

    suspend fun printTestReceipt(
        printerAddress: String,
        outletName: String,
        paperWidthMm: Int = 58,
    ): Result<String> {
        val cols = if (paperWidthMm >= 80) 48 else 32
        val divider = "-".repeat(cols)
        val now = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.US).format(Date())
        val out = ByteArrayOutputStream()

        out.write(ESC_INIT)
        out.write(ALIGN_CENTER)
        out.write(BOLD_ON)
        out.write(DOUBLE_SIZE_ON)
        out.write("PAYCHIME POS\n".toByteArray(Charsets.US_ASCII))
        out.write(NORMAL_SIZE)
        out.write("${sanitizeAscii(outletName.ifBlank { "MERCHANT COUNTER" }.uppercase())}\n".toByteArray(Charsets.US_ASCII))
        out.write(BOLD_OFF)
        out.write("$divider\n".toByteArray(Charsets.US_ASCII))
        out.write(ALIGN_LEFT)
        out.write("Status : Thermal Printer OK\n".toByteArray(Charsets.US_ASCII))
        out.write("Roll   : ${paperWidthMm}mm ($cols cols)\n".toByteArray(Charsets.US_ASCII))
        out.write("Time   : $now\n".toByteArray(Charsets.US_ASCII))
        out.write("$divider\n".toByteArray(Charsets.US_ASCII))
        out.write(ALIGN_CENTER)
        out.write("Ready for automatic UPI receipts\n\n\n".toByteArray(Charsets.US_ASCII))
        out.write(PARTIAL_CUT)

        return writeRawEscPos(printerAddress, out.toByteArray())
    }

    /**
     * Builds an ESC/POS binary receipt formatted cleanly for 58mm (32-col) or 80mm (48-col) paper rolls.
     */
    fun buildEscPosReceipt(
        outletName: String,
        outletGstin: String?,
        txn: PaymentTransaction,
        invoice: TaxInvoice? = null,
        paperWidthMm: Int = 58,
    ): ByteArray {
        val cols = if (paperWidthMm >= 80) 48 else 32
        val divider = "-".repeat(cols)
        val out = ByteArrayOutputStream()
        val dateStr = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.US)
            .format(txn.createdAt?.toDate() ?: Date())

        fun writePair(left: String, right: String) {
            val cleanLeft = sanitizeAscii(left)
            val cleanRight = sanitizeAscii(right)
            val spaces = (cols - cleanLeft.length - cleanRight.length).coerceAtLeast(1)
            out.write("$cleanLeft${" ".repeat(spaces)}$cleanRight\n".toByteArray(Charsets.US_ASCII))
        }

        out.write(ESC_INIT)
        out.write(ALIGN_CENTER)
        out.write(BOLD_ON)
        out.write("${sanitizeAscii(outletName.uppercase())}\n".toByteArray(Charsets.US_ASCII))
        out.write(BOLD_OFF)
        if (!outletGstin.isNullOrBlank()) {
            out.write("GSTIN: ${sanitizeAscii(outletGstin)}\n".toByteArray(Charsets.US_ASCII))
        }
        out.write("UPI PAYMENT RECEIPT\n".toByteArray(Charsets.US_ASCII))
        out.write("$divider\n".toByteArray(Charsets.US_ASCII))

        out.write(ALIGN_LEFT)
        writePair("Date", dateStr)
        writePair("Txn ID", txn.id.takeLast(12).ifBlank { txn.utrNumber.takeLast(12) })
        writePair("Customer", txn.payerName.take(cols - 10))
        writePair("UPI App", txn.upiApp)
        writePair("UTR Ref", txn.utrNumber)
        if (invoice != null) {
            writePair("Invoice", invoice.invoiceNumber)
        }
        out.write("$divider\n".toByteArray(Charsets.US_ASCII))

        if (invoice != null) {
            writePair("Taxable", formatAsciiRs(invoice.subtotalPaise))
            if (invoice.taxMode == "INTRA_STATE") {
                writePair("CGST", formatAsciiRs(invoice.cgstPaise))
                writePair("SGST", formatAsciiRs(invoice.sgstPaise))
            } else {
                writePair("IGST", formatAsciiRs(invoice.igstPaise))
            }
            out.write("$divider\n".toByteArray(Charsets.US_ASCII))
        }

        out.write(BOLD_ON)
        writePair("TOTAL PAID", formatAsciiRs(txn.amountPaise))
        out.write(BOLD_OFF)
        out.write("$divider\n".toByteArray(Charsets.US_ASCII))

        out.write(ALIGN_CENTER)
        out.write("Thank you! Verified by PayChime\n\n\n".toByteArray(Charsets.US_ASCII))
        out.write(PARTIAL_CUT)
        return out.toByteArray()
    }

    @SuppressLint("MissingPermission")
    private suspend fun writeRawEscPos(
        printerAddress: String,
        escPosBytes: ByteArray,
    ): Result<String> = withContext(Dispatchers.IO) {
        printMutex.withLock {
            if (!hasConnectPermission()) {
                return@withLock Result.failure(IllegalStateException("Bluetooth Connect permission is not granted."))
            }
            val adapter = bluetoothAdapter()
                ?: return@withLock Result.failure(IllegalStateException("Bluetooth adapter is unavailable on this device."))
            if (!adapter.isEnabled) {
                return@withLock Result.failure(IllegalStateException("Turn on Bluetooth to print thermal receipts."))
            }

            stopDiscovery()
            val device = try {
                adapter.getRemoteDevice(printerAddress)
            } catch (e: IllegalArgumentException) {
                return@withLock Result.failure(IllegalStateException("Invalid Bluetooth printer address: $printerAddress"))
            }
            val label = device.name ?: printerAddress
            _connectionState.value = PrinterConnectionState.Printing(label)

            var socket: BluetoothSocket? = null
            try {
                socket = openRfcommSocket(device)
                socket.outputStream.write(escPosBytes)
                socket.outputStream.flush()
                _connectionState.value = PrinterConnectionState.Ready(label, printerAddress)
                Result.success("Printed receipt on $label")
            } catch (e: Exception) {
                Log.w(TAG, "Bluetooth thermal print failed for $printerAddress: ${e.message}")
                val msg = "Thermal print failed for $label: ${e.localizedMessage ?: "Ensure printer is powered on and nearby."}"
                _connectionState.value = PrinterConnectionState.Error(msg)
                Result.failure(IllegalStateException(msg))
            } finally {
                try {
                    socket?.close()
                } catch (_: IOException) {
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun openRfcommSocket(device: BluetoothDevice): BluetoothSocket {
        val secure = device.createRfcommSocketToServiceRecord(SPP_UUID)
        return try {
            secure.connect()
            secure
        } catch (_: IOException) {
            try {
                secure.close()
            } catch (_: IOException) {
            }
            // Fallback for 58mm thermal printers requiring insecure RFCOMM SPP channels
            val insecure = device.createInsecureRfcommSocketToServiceRecord(SPP_UUID)
            try {
                insecure.connect()
                insecure
            } catch (e: IOException) {
                try {
                    insecure.close()
                } catch (_: IOException) {
                }
                throw e
            }
        }
    }

    private fun ensureReceiverRegistered() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        }
        ContextCompat.registerReceiver(
            appContext,
            bluetoothReceiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED,
        )
        receiverRegistered = true
    }

    fun release() {
        stopDiscovery()
        if (receiverRegistered) {
            try {
                appContext.unregisterReceiver(bluetoothReceiver)
            } catch (_: Exception) {
            }
            receiverRegistered = false
        }
    }

    @SuppressLint("MissingPermission")
    private fun BluetoothDevice.toThermalPrinterDevice(fallbackName: String? = null): ThermalPrinterDevice {
        val safeAddr = address ?: "00:00:00:00:00:00"
        val resolvedName = (fallbackName ?: try { name } catch (_: SecurityException) { null })
            ?.ifBlank { null } ?: "Bluetooth Device (${safeAddr.takeLast(5)})"
        val majorClass = try {
            bluetoothClass?.majorDeviceClass
        } catch (_: SecurityException) {
            null
        }
        val lower = resolvedName.lowercase(Locale.US)
        val likelyPrinter = majorClass == 0x0600 ||
            listOf("print", "pos", "thermal", "mpt", "rp", "rpp", "bixolon", "epson", "star", "sunmi", "xprinter", "mtp", "58", "80")
                .any { lower.contains(it) }
        val classLabel = when {
            majorClass == 0x0600 || likelyPrinter -> "ESC/POS Thermal Printer"
            majorClass == 0x0400 -> "Bluetooth Audio / Soundbox"
            else -> "Bluetooth Peripheral"
        }
        val bonded = try {
            bondState == BluetoothDevice.BOND_BONDED
        } catch (_: SecurityException) {
            false
        }
        return ThermalPrinterDevice(
            name = resolvedName,
            address = address ?: "00:00:00:00:00:00",
            deviceClass = classLabel,
            isBonded = bonded,
            isLikelyPrinter = likelyPrinter,
        )
    }

    private fun getParcelableDevice(intent: Intent): BluetoothDevice? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
    }

    private fun formatAsciiRs(paise: Long): String =
        String.format(Locale.US, "Rs.%.2f", paise / 100.0)

    private fun sanitizeAscii(input: String): String =
        input.replace(Regex("[^\\x20-\\x7E]"), " ").trim()

    companion object {
        private const val TAG = "BtThermalPrinter"
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

        private val ESC_INIT = byteArrayOf(0x1B, 0x40)
        private val ALIGN_LEFT = byteArrayOf(0x1B, 0x61, 0x00)
        private val ALIGN_CENTER = byteArrayOf(0x1B, 0x61, 0x01)
        private val BOLD_ON = byteArrayOf(0x1B, 0x45, 0x01)
        private val BOLD_OFF = byteArrayOf(0x1B, 0x45, 0x00)
        private val DOUBLE_SIZE_ON = byteArrayOf(0x1D, 0x21, 0x11)
        private val NORMAL_SIZE = byteArrayOf(0x1D, 0x21, 0x00)
        private val PARTIAL_CUT = byteArrayOf(0x1D, 0x56, 0x42, 0x00)
    }
}
