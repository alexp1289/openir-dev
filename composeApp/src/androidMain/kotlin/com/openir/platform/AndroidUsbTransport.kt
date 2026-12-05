package com.openir.platform

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import androidx.core.content.ContextCompat
import com.openir.device.UsbConnection
import com.openir.device.UsbDeviceDescriptor
import com.openir.device.UsbHotplug
import com.openir.device.UsbTransport
import com.openir.diag.DiagnosticLogger
import com.openir.diag.LogMeta
import com.openir.diag.OpenIrLogger
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

private fun vidPid(d: UsbDevice) = "VID 0x${d.vendorId.toString(16).padStart(4, '0')} PID 0x${d.productId.toString(16).padStart(4, '0')}"

/** Native Android USB host transport (UsbManager / UsbDeviceConnection). */
class AndroidUsbTransport(private val context: Context) : UsbTransport {
    private val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager

    private val events = kotlinx.coroutines.flow.MutableSharedFlow<UsbHotplug>(extraBufferCapacity = 8)
    override val hotplug: kotlinx.coroutines.flow.Flow<UsbHotplug> = events
    private val openConnections = java.util.concurrent.CopyOnWriteArrayList<AndroidUsbConnection>()

    init {
        // Plug / unplug while OpenIR is open. (The manifest deliberately has no USB_DEVICE_ATTACHED launch filter.)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val dev = i.getParcelableExtraCompat<UsbDevice>(UsbManager.EXTRA_DEVICE) ?: return
                val attached = i.action == UsbManager.ACTION_USB_DEVICE_ATTACHED
                if (!attached) openConnections.filter { it.matches(dev) }.forEach { runCatching { it.close() } } // tears the transfers down; unblocks the read
                events.tryEmit(UsbHotplug(attached, dev.vendorId, dev.productId))
            }
        }
        val filter = IntentFilter().apply { addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
    }

    override fun listDevices(): List<UsbDeviceDescriptor> =
        manager.deviceList.values.map { d ->
            val classes = (0 until d.interfaceCount).map { d.getInterface(it).interfaceClass }.toSet() + d.deviceClass
            UsbDeviceDescriptor(d.vendorId, d.productId, d.deviceName, d, classes, d.productName, d.manufacturerName)
        }

    override fun describeDescriptors(device: UsbDeviceDescriptor): List<String> {
        val dev = device.handle as? UsbDevice ?: return emptyList()
        return (0 until dev.interfaceCount).map { i ->
            val itf = dev.getInterface(i)
            val eps = (0 until itf.endpointCount).joinToString { e ->
                val ep = itf.getEndpoint(e)
                "0x${ep.address.toString(16)} type=${ep.type} ${if (ep.direction == UsbConstants.USB_DIR_IN) "IN" else "OUT"} maxPacket=${ep.maxPacketSize}"
            }
            "Interface ${itf.id} alt ${itf.alternateSetting} class=${itf.interfaceClass} subclass=${itf.interfaceSubclass} endpoints=${itf.endpointCount}" + if (eps.isNotEmpty()) " [$eps]" else ""
        }
    }

    override suspend fun open(device: UsbDeviceDescriptor): UsbConnection? {
        val dev = device.handle as? UsbDevice ?: return null
        val id = vidPid(dev)
        val meta = LogMeta.of(vidPid = LogMeta.vidPid(dev.vendorId, dev.productId))
        if (manager.hasPermission(dev)) OpenIrLogger.i("USB", "Permission already granted for $id", meta)
        else {
            OpenIrLogger.i("USB", "Requesting USB permission for $id", meta)
            val granted = requestPermission(dev)
            if (granted) OpenIrLogger.i("USB", "USB permission granted for $id", meta)
            else OpenIrLogger.w("USB", "USB permission denied or timed out for $id", meta)
            if (!granted) return null
        }
        val conn = try { manager.openDevice(dev) } catch (e: Exception) { OpenIrLogger.e("USB", "openDevice threw for $id", meta, e); null }
        if (conn == null) { OpenIrLogger.e("USB", "openDevice returned null for $id", meta); return null }
        OpenIrLogger.i("USB", "Opened $id, ${dev.interfaceCount} interface descriptor(s)", meta)
        logDescriptors(dev)
        return AndroidUsbConnection(dev, conn) { openConnections -= it }.also { openConnections += it }
    }

    private fun logDescriptors(dev: UsbDevice) {
        DiagnosticLogger.i("USB", "Descriptor summary: ${vidPid(dev)} manufacturer=\"${dev.manufacturerName ?: "?"}\" product=\"${dev.productName ?: "?"}\"")
        for (i in 0 until dev.interfaceCount) {
            val itf = dev.getInterface(i)
            val eps = (0 until itf.endpointCount).joinToString { e ->
                val ep = itf.getEndpoint(e)
                val type = when (ep.type) {
                    UsbConstants.USB_ENDPOINT_XFER_BULK -> "bulk"
                    UsbConstants.USB_ENDPOINT_XFER_ISOC -> "isoc"
                    UsbConstants.USB_ENDPOINT_XFER_INT -> "int"
                    else -> "ctrl"
                }
                "0x${ep.address.toString(16)} $type ${if (ep.direction == UsbConstants.USB_DIR_IN) "IN" else "OUT"} maxPacket=${ep.maxPacketSize}"
            }
            DiagnosticLogger.i("USB", "Interface ${itf.id} alt ${itf.alternateSetting} class=${itf.interfaceClass} endpoints=${itf.endpointCount}" + if (eps.isNotEmpty()) " [$eps]" else "")
        }
    }

    private suspend fun requestPermission(dev: UsbDevice): Boolean = withTimeoutOrNull(30_000) {
        suspendCancellableCoroutine { cont ->
            val action = "${context.packageName}.USB_PERMISSION"
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    runCatching { context.unregisterReceiver(this) }
                    if (cont.isActive) cont.resume(i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
                }
            }
            ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
            val flags = PendingIntent.FLAG_MUTABLE
            manager.requestPermission(dev, PendingIntent.getBroadcast(context, 0, Intent(action).setPackage(context.packageName), flags))
            cont.invokeOnCancellation { runCatching { context.unregisterReceiver(receiver) } }
        }
    } ?: false
}

@Suppress("DEPRECATION")
private inline fun <reified T : android.os.Parcelable> Intent.getParcelableExtraCompat(name: String): T? =
    if (android.os.Build.VERSION.SDK_INT >= 33) getParcelableExtra(name, T::class.java) else getParcelableExtra(name) as? T

private class AndroidUsbConnection(private val dev: UsbDevice, private val conn: UsbDeviceConnection, private val onClosed: (AndroidUsbConnection) -> Unit) : UsbConnection {
    private val claimed = mutableListOf<UsbInterface>()
    @Volatile private var closed = false
    fun matches(d: UsbDevice) = d.deviceName == dev.deviceName

    /** `conn.serial` reads the string descriptor on EP0 (permission already granted); `UsbDevice.version` is bcdDevice as "2.00". */
    override fun identity() = com.openir.device.UsbIdentity(
        serialNumber = runCatching { conn.serial }.getOrNull(),
        bcdDevice = runCatching { dev.version }.getOrNull()?.takeIf { it.isNotBlank() },
    )

    private fun findInterface(id: Int, alt: Int): UsbInterface? =
        (0 until dev.interfaceCount).map { dev.getInterface(it) }.firstOrNull { it.id == id && it.alternateSetting == alt }

    private fun findEndpoint(address: Int): UsbEndpoint? {
        for (i in 0 until dev.interfaceCount) {
            val itf = dev.getInterface(i)
            for (e in 0 until itf.endpointCount) {
                val ep = itf.getEndpoint(e)
                if (ep.address == address && ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) return ep
            }
        }
        return null
    }

    override fun claimInterface(number: Int): Boolean {
        val itf = findInterface(number, 0) ?: run { DiagnosticLogger.e("USB", "Interface $number alt 0 not found"); return false }
        return conn.claimInterface(itf, true).also {
            if (it) claimed += itf
            DiagnosticLogger.i("USB", "claimInterface($number) ${if (it) "ok" else "FAILED"}")
        }
    }

    override fun setAlternateSetting(number: Int, alternate: Int): Boolean {
        val itf = findInterface(number, alternate) ?: run { DiagnosticLogger.e("USB", "Interface $number alt $alternate not found"); return false }
        return conn.setInterface(itf).also { DiagnosticLogger.i("USB", "setInterface($number alt $alternate) ${if (it) "ok" else "FAILED"}") }
    }

    override fun controlTransfer(requestType: Int, request: Int, value: Int, index: Int, data: ByteArray?, length: Int, timeoutMs: Int): Int =
        conn.controlTransfer(requestType, request, value, index, data, length, timeoutMs).also {
            if (it < 0) DiagnosticLogger.w("USB", "controlTransfer type=0x${requestType.toString(16)} req=0x${request.toString(16)} failed ($it)")
        }

    override fun bulkRead(endpoint: Int, buffer: ByteArray, length: Int, timeoutMs: Int): Int {
        if (closed) return -1 // unplugged / closed: a hard error (not TIMEOUT) so the driver stops and the stream unwinds
        val ep = findEndpoint(endpoint) ?: return -1
        val n = conn.bulkTransfer(ep, buffer, length, timeoutMs)
        return if (n < 0) UsbConnection.TIMEOUT else n // Android reports timeouts and errors alike as -1
    }

    override fun clearHalt(endpoint: Int) {}

    @Synchronized override fun close() {
        if (closed) return
        closed = true; onClosed(this)
        DiagnosticLogger.i("USB", "Closing connection")
        claimed.forEach { runCatching { conn.releaseInterface(it) } }
        conn.close()
    }
}
