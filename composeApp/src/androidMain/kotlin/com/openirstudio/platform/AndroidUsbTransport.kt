package com.openirstudio.platform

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
import android.os.Build
import androidx.core.content.ContextCompat
import com.openirstudio.device.UsbConnection
import com.openirstudio.device.UsbDeviceDescriptor
import com.openirstudio.device.UsbTransport
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Native Android USB host transport (UsbManager / UsbDeviceConnection). */
class AndroidUsbTransport(private val context: Context) : UsbTransport {
    private val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager

    override fun listDevices(): List<UsbDeviceDescriptor> =
        manager.deviceList.values.map { UsbDeviceDescriptor(it.vendorId, it.productId, it.deviceName, it) }

    override suspend fun open(device: UsbDeviceDescriptor): UsbConnection? {
        val dev = device.handle as? UsbDevice ?: return null
        if (!manager.hasPermission(dev) && !requestPermission(dev)) return null
        val conn = manager.openDevice(dev) ?: return null
        return AndroidUsbConnection(dev, conn)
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
            val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            manager.requestPermission(dev, PendingIntent.getBroadcast(context, 0, Intent(action).setPackage(context.packageName), flags))
            cont.invokeOnCancellation { runCatching { context.unregisterReceiver(receiver) } }
        }
    } ?: false
}

private class AndroidUsbConnection(private val dev: UsbDevice, private val conn: UsbDeviceConnection) : UsbConnection {
    private val claimed = mutableListOf<UsbInterface>()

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
        val itf = findInterface(number, 0) ?: return false
        return conn.claimInterface(itf, true).also { if (it) claimed += itf }
    }

    override fun setAlternateSetting(number: Int, alternate: Int): Boolean {
        val itf = findInterface(number, alternate) ?: return false
        return conn.setInterface(itf)
    }

    override fun controlTransfer(requestType: Int, request: Int, value: Int, index: Int, data: ByteArray?, length: Int, timeoutMs: Int): Int =
        conn.controlTransfer(requestType, request, value, index, data, length, timeoutMs)

    override fun bulkRead(endpoint: Int, buffer: ByteArray, length: Int, timeoutMs: Int): Int {
        val ep = findEndpoint(endpoint) ?: return -1
        val n = conn.bulkTransfer(ep, buffer, length, timeoutMs)
        return if (n < 0) UsbConnection.TIMEOUT else n // Android reports timeouts and errors alike as -1
    }

    override fun clearHalt(endpoint: Int) {}

    override fun close() {
        claimed.forEach { runCatching { conn.releaseInterface(it) } }
        conn.close()
    }
}
