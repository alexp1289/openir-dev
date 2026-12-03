package com.openirstudio.platform

import com.openirstudio.device.UsbConnection
import com.openirstudio.device.UsbDeviceDescriptor
import com.openirstudio.device.UsbTransport
import org.usb4java.BufferUtils
import org.usb4java.Context
import org.usb4java.Device
import org.usb4java.DeviceDescriptor
import org.usb4java.DeviceHandle
import org.usb4java.DeviceList
import org.usb4java.LibUsb

/** libusb (usb4java) transport shared by Windows and Linux. Any native-load failure degrades to "no devices". */
class Usb4JavaTransport : UsbTransport {
    private val ctx: Context? = runCatching { Context().also { check(LibUsb.init(it) == 0) } }.getOrNull()

    override fun listDevices(): List<UsbDeviceDescriptor> {
        val c = ctx ?: return emptyList()
        val list = DeviceList()
        if (LibUsb.getDeviceList(c, list) < 0) return emptyList()
        try {
            return list.mapNotNull { dev: Device ->
                val d = DeviceDescriptor()
                if (LibUsb.getDeviceDescriptor(dev, d) != 0) null
                else UsbDeviceDescriptor(d.idVendor().toInt() and 0xFFFF, d.idProduct().toInt() and 0xFFFF, "USB device", null)
            }
        } finally { LibUsb.freeDeviceList(list, true) }
    }

    override suspend fun open(device: UsbDeviceDescriptor): UsbConnection? {
        val c = ctx ?: return null
        val h = LibUsb.openDeviceWithVidPid(c, device.vendorId.toShort(), device.productId.toShort()) ?: return null
        return LibUsbConnection(h)
    }
}

private class LibUsbConnection(private val h: DeviceHandle) : UsbConnection {
    init {
        if (LibUsb.hasCapability(LibUsb.CAP_SUPPORTS_DETACH_KERNEL_DRIVER)) LibUsb.setAutoDetachKernelDriver(h, true)
        LibUsb.setConfiguration(h, 1) // ignore failure: may already be configured
    }

    override fun claimInterface(number: Int) = LibUsb.claimInterface(h, number) == 0
    override fun setAlternateSetting(number: Int, alternate: Int) = LibUsb.setInterfaceAltSetting(h, number, alternate) == 0

    override fun controlTransfer(requestType: Int, request: Int, value: Int, index: Int, data: ByteArray?, length: Int, timeoutMs: Int): Int {
        val buf = BufferUtils.allocateByteBuffer(maxOf(length, 1))
        val isIn = requestType and 0x80 != 0
        if (!isIn && data != null) { buf.put(data, 0, length); buf.rewind() }
        val r = LibUsb.controlTransfer(h, requestType.toByte(), request.toByte(), value.toShort(), index.toShort(), buf, timeoutMs.toLong())
        if (r > 0 && isIn && data != null) { buf.rewind(); buf.get(data, 0, minOf(r, data.size)) }
        return r
    }

    override fun bulkRead(endpoint: Int, buffer: ByteArray, length: Int, timeoutMs: Int): Int {
        val buf = BufferUtils.allocateByteBuffer(length)
        val got = BufferUtils.allocateIntBuffer()
        val r = LibUsb.bulkTransfer(h, endpoint.toByte(), buf, got, timeoutMs.toLong())
        if (r == LibUsb.ERROR_TIMEOUT && got.get(0) == 0) return UsbConnection.TIMEOUT
        if (r != 0 && r != LibUsb.ERROR_TIMEOUT) return r
        val n = got.get(0)
        buf.rewind(); buf.get(buffer, 0, n)
        return n
    }

    override fun clearHalt(endpoint: Int) { LibUsb.clearHalt(h, endpoint.toByte()) }

    override fun close() {
        LibUsb.releaseInterface(h, 1); LibUsb.releaseInterface(h, 0)
        LibUsb.close(h)
    }
}
