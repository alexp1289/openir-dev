package com.openirstudio.platform

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.openirstudio.diag.UsbConfigInfo
import com.openirstudio.diag.UsbDeviceInfo
import com.openirstudio.diag.UsbEndpointInfo
import com.openirstudio.diag.UsbInspector
import com.openirstudio.diag.UsbInterfaceInfo
import com.openirstudio.diag.shareTextFile

/** Reads `UsbManager` for the USB IR Camera Info page. The serial number is read only when an export is written. */
class AndroidUsbInspector(context: Context) : UsbInspector {
    private val context = context.applicationContext
    private val manager = this.context.getSystemService(Context.USB_SERVICE) as UsbManager
    private val permissionAction = "${this.context.packageName}.USB_INSPECT_PERMISSION"

    override val liveInspection = true
    override val canShare = true

    override fun hostSupportLine() = "FEATURE_USB_HOST: ${context.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)}"

    private fun typeName(t: Int) = when (t) {
        UsbConstants.USB_ENDPOINT_XFER_BULK -> "BULK"
        UsbConstants.USB_ENDPOINT_XFER_ISOC -> "ISOC"
        UsbConstants.USB_ENDPOINT_XFER_INT -> "INTR"
        else -> "CTRL"
    }

    private fun interfaces(count: Int, get: (Int) -> android.hardware.usb.UsbInterface) = (0 until count).map { get(it) }.map { itf ->
        UsbInterfaceInfo(
            itf.id, itf.alternateSetting, itf.interfaceClass, itf.interfaceSubclass, itf.interfaceProtocol, itf.name,
            (0 until itf.endpointCount).map { itf.getEndpoint(it) }.map {
                UsbEndpointInfo(it.address, it.direction == UsbConstants.USB_DIR_IN, typeName(it.type), it.maxPacketSize, it.interval)
            },
        )
    }

    private fun describe(d: UsbDevice): UsbDeviceInfo {
        val configs = (0 until d.configurationCount).map { d.getConfiguration(it) }.map { c ->
            UsbConfigInfo(c.id, c.name, c.maxPower, interfaces(c.interfaceCount) { c.getInterface(it) })
        }.ifEmpty { listOf(UsbConfigInfo(0, null, 0, interfaces(d.interfaceCount) { d.getInterface(it) })).filter { it.interfaces.isNotEmpty() } }
        return UsbDeviceInfo(
            d.deviceName, d.vendorId, d.productId, d.productName, d.manufacturerName, d.version,
            d.deviceClass, d.deviceSubclass, d.deviceProtocol, manager.hasPermission(d), configs,
        )
    }

    override fun scan(): List<UsbDeviceInfo> = manager.deviceList.values.sortedBy { it.deviceName }.map(::describe)

    override fun requestPermission(device: UsbDeviceInfo, onDone: (Boolean) -> Unit) {
        val dev = manager.deviceList[device.deviceName] ?: return onDone(false)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                runCatching { context.unregisterReceiver(this) }
                onDone(i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(permissionAction), ContextCompat.RECEIVER_NOT_EXPORTED)
        // The system fills the grant result into the intent, so the PendingIntent must be mutable on Android 12+ (always).
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        manager.requestPermission(dev, PendingIntent.getBroadcast(context, 1, Intent(permissionAction).setPackage(context.packageName), flags))
    }

    override fun watch(onChange: () -> Unit): () -> Unit {
        val main = Handler(Looper.getMainLooper())
        val receiver = object : BroadcastReceiver() {
            // The device list can lag the broadcast slightly, so refresh now and once more shortly after.
            override fun onReceive(c: Context, i: Intent) { onChange(); main.postDelayed(onChange, 400) }
        }
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        // Registered only while the page is open (no manifest filter: the app never auto-launches on plug-in).
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        return { runCatching { context.unregisterReceiver(receiver) }; main.removeCallbacksAndMessages(null) }
    }

    override fun rawDescriptors(device: UsbDeviceInfo): ByteArray? {
        val dev = manager.deviceList[device.deviceName]?.takeIf { manager.hasPermission(it) } ?: return null
        val conn = manager.openDevice(dev) ?: return null
        return try { conn.rawDescriptors } finally { conn.close() }
    }

    override fun serialNumber(device: UsbDeviceInfo): String? {
        val dev = manager.deviceList[device.deviceName]?.takeIf { manager.hasPermission(it) } ?: return null
        val conn = manager.openDevice(dev) ?: return null
        return try { conn.serial } catch (_: Exception) { null } finally { conn.close() }
    }

    override fun share(fileName: String, bytes: ByteArray, subject: String) = shareTextFile(context, fileName, bytes, subject)
}
