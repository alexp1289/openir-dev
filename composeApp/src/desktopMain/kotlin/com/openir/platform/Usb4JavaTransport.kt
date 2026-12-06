package com.openir.platform

import com.openir.device.UsbConnection
import com.openir.device.UsbDeviceDescriptor
import com.openir.device.UsbTransport
import com.openir.diag.DiagnosticLogger
import org.usb4java.BufferUtils
import org.usb4java.ConfigDescriptor
import org.usb4java.Context
import org.usb4java.Device
import org.usb4java.DeviceDescriptor
import org.usb4java.DeviceHandle
import org.usb4java.DeviceList
import org.usb4java.LibUsb

/** libusb (usb4java) transport shared by Windows and Linux. Any native-load failure degrades to "no devices". */
class Usb4JavaTransport : UsbTransport {
    private val ctx: Context? = runCatching { Context().also { check(LibUsb.init(it) == 0) } }
        .onFailure { DiagnosticLogger.e("USB", "libusb failed to initialise: no USB cameras will be found", it) }
        .getOrNull()

    private val _accessDenied = kotlinx.coroutines.flow.MutableStateFlow(false)
    override val accessDenied: kotlinx.coroutines.flow.StateFlow<Boolean> = _accessDenied

    override fun listDevices(): List<UsbDeviceDescriptor> {
        val c = ctx ?: return emptyList()
        val list = DeviceList()
        if (LibUsb.getDeviceList(c, list) < 0) return emptyList()
        try {
            return list.mapNotNull { dev: Device ->
                val d = DeviceDescriptor()
                if (LibUsb.getDeviceDescriptor(dev, d) != 0) null
                else UsbDeviceDescriptor(d.idVendor().toInt() and 0xFFFF, d.idProduct().toInt() and 0xFFFF, "USB device", null, interfaceClasses(dev, d))
            }
        } finally { LibUsb.freeDeviceList(list, true) }
    }

    override fun describeDescriptors(device: UsbDeviceDescriptor): List<String> {
        val c = ctx ?: return emptyList()
        val list = DeviceList()
        if (LibUsb.getDeviceList(c, list) < 0) return emptyList()
        try {
            for (dev in list) {
                val d = DeviceDescriptor()
                if (LibUsb.getDeviceDescriptor(dev, d) != 0) continue
                if ((d.idVendor().toInt() and 0xFFFF) != device.vendorId || (d.idProduct().toInt() and 0xFFFF) != device.productId) continue
                val cfg = ConfigDescriptor()
                if (LibUsb.getActiveConfigDescriptor(dev, cfg) != 0) return listOf("Device class ${d.bDeviceClass().toInt() and 0xFF}; no active configuration descriptor readable")
                try {
                    return buildList {
                        add("Device class ${d.bDeviceClass().toInt() and 0xFF} subclass ${d.bDeviceSubClass().toInt() and 0xFF} protocol ${d.bDeviceProtocol().toInt() and 0xFF}, ${cfg.bNumInterfaces().toInt()} interface(s)")
                        for (itf in cfg.iface()) for (alt in itf.altsetting()) {
                            val eps = alt.endpoint().joinToString { ep ->
                                val a = ep.bEndpointAddress().toInt() and 0xFF
                                val type = when (ep.bmAttributes().toInt() and 3) { 0 -> "ctrl"; 1 -> "isoc"; 2 -> "bulk"; else -> "int" }
                                "0x${a.toString(16)} $type ${if (a and 0x80 != 0) "IN" else "OUT"} maxPacket=${ep.wMaxPacketSize().toInt() and 0xFFFF}"
                            }
                            add("Interface ${alt.bInterfaceNumber().toInt()} alt ${alt.bAlternateSetting().toInt()} class=${alt.bInterfaceClass().toInt() and 0xFF} subclass=${alt.bInterfaceSubClass().toInt() and 0xFF} endpoints=${alt.bNumEndpoints().toInt()}" + if (eps.isNotEmpty()) " [$eps]" else "")
                        }
                    }
                } finally { LibUsb.freeConfigDescriptor(cfg) }
            }
        } finally { LibUsb.freeDeviceList(list, true) }
        return emptyList()
    }

    /** Interface classes of the active configuration (read from the OS descriptor cache; no device open). Empty if unreadable. */
    private fun interfaceClasses(dev: Device, d: DeviceDescriptor): Set<Int> {
        val out = mutableSetOf(d.bDeviceClass().toInt() and 0xFF)
        val cfg = ConfigDescriptor()
        if (LibUsb.getActiveConfigDescriptor(dev, cfg) == 0) {
            try { for (itf in cfg.iface()) for (alt in itf.altsetting()) out += alt.bInterfaceClass().toInt() and 0xFF }
            finally { LibUsb.freeConfigDescriptor(cfg) }
        }
        return out
    }

    override suspend fun open(device: UsbDeviceDescriptor): UsbConnection? {
        val c = ctx ?: return null
        val id = "VID 0x${device.vendorId.toString(16).padStart(4, '0')} PID 0x${device.productId.toString(16).padStart(4, '0')}"
        val (h, err) = openByVidPid(c, device.vendorId, device.productId)
        if (h == null) {
            // LIBUSB_ERROR_ACCESS on Linux = missing udev rule: lets the UI offer the one-click "Grant USB Access" setup.
            _accessDenied.value = err == LibUsb.ERROR_ACCESS
            DiagnosticLogger.e("USB", "Could not open $id: ${if (err == 0) "device not found" else LibUsb.strError(err)} (missing udev rule / WinUSB driver, or device busy)")
            return null
        }
        _accessDenied.value = false
        DiagnosticLogger.i("USB", "Opened $id")
        logDescriptors(h)
        return LibUsbConnection(h)
    }
}

/** Like `LibUsb.openDeviceWithVidPid` but also returns the libusb error code (0 = device not found). */
private fun openByVidPid(c: Context, vid: Int, pid: Int): Pair<DeviceHandle?, Int> {
    val list = DeviceList()
    if (LibUsb.getDeviceList(c, list) < 0) return null to 0
    try {
        for (dev in list) {
            val d = DeviceDescriptor()
            if (LibUsb.getDeviceDescriptor(dev, d) != 0) continue
            if ((d.idVendor().toInt() and 0xFFFF) != vid || (d.idProduct().toInt() and 0xFFFF) != pid) continue
            val handle = DeviceHandle()
            val r = LibUsb.open(dev, handle)
            return if (r == 0) handle to 0 else null to r
        }
        return null to 0
    } finally { LibUsb.freeDeviceList(list, true) }
}

/** Logs interface / endpoint layout of the active configuration (descriptor data only). */
private fun logDescriptors(h: DeviceHandle) {
    runCatching {
        val dd = DeviceDescriptor()
        if (LibUsb.getDeviceDescriptor(LibUsb.getDevice(h), dd) == 0) {
            val vid = dd.idVendor().toInt() and 0xFFFF
            val pid = dd.idProduct().toInt() and 0xFFFF
            val product = runCatching { LibUsb.getStringDescriptor(h, dd.iProduct()) }.getOrNull()
            val maker = runCatching { LibUsb.getStringDescriptor(h, dd.iManufacturer()) }.getOrNull()
            DiagnosticLogger.i("USB", "Descriptor summary: VID 0x${vid.toString(16).padStart(4, '0')} PID 0x${pid.toString(16).padStart(4, '0')} manufacturer=\"${maker ?: "?"}\" product=\"${product ?: "?"}\"")
        }
        val cfg = ConfigDescriptor()
        if (LibUsb.getActiveConfigDescriptor(LibUsb.getDevice(h), cfg) != 0) { DiagnosticLogger.w("USB", "No active configuration descriptor"); return }
        try {
            for (itf in cfg.iface()) for (alt in itf.altsetting()) {
                val eps = alt.endpoint().joinToString { ep ->
                    val a = ep.bEndpointAddress().toInt() and 0xFF
                    val type = when (ep.bmAttributes().toInt() and 3) { 0 -> "ctrl"; 1 -> "isoc"; 2 -> "bulk"; else -> "int" }
                    "0x${a.toString(16)} $type ${if (a and 0x80 != 0) "IN" else "OUT"} maxPacket=${ep.wMaxPacketSize().toInt() and 0xFFFF}"
                }
                DiagnosticLogger.i("USB", "Interface ${alt.bInterfaceNumber().toInt()} alt ${alt.bAlternateSetting().toInt()} class=${alt.bInterfaceClass().toInt() and 0xFF} endpoints=${alt.bNumEndpoints().toInt()}" + if (eps.isNotEmpty()) " [$eps]" else "")
            }
        } finally { LibUsb.freeConfigDescriptor(cfg) }
    }.onFailure { DiagnosticLogger.w("USB", "Could not read interface descriptors", it) }
}

private class LibUsbConnection(private val h: DeviceHandle) : UsbConnection {
    init {
        if (LibUsb.hasCapability(LibUsb.CAP_SUPPORTS_DETACH_KERNEL_DRIVER)) LibUsb.setAutoDetachKernelDriver(h, true)
        LibUsb.setConfiguration(h, 1) // ignore failure: may already be configured
    }

    override fun identity() = runCatching {
        val dd = DeviceDescriptor()
        if (LibUsb.getDeviceDescriptor(LibUsb.getDevice(h), dd) != 0) return@runCatching com.openir.device.UsbIdentity()
        val bcd = dd.bcdDevice().toInt() and 0xFFFF
        com.openir.device.UsbIdentity(
            serialNumber = dd.iSerialNumber().takeIf { it.toInt() != 0 }?.let { LibUsb.getStringDescriptor(h, it) },
            bcdDevice = "${bcd shr 8}.${(bcd and 0xFF).toString(16).padStart(2, '0')}",
        )
    }.getOrDefault(com.openir.device.UsbIdentity())

    override fun claimInterface(number: Int): Boolean {
        val r = LibUsb.claimInterface(h, number)
        DiagnosticLogger.i("USB", "claimInterface($number) " + if (r == 0) "ok" else "FAILED: ${LibUsb.strError(r)}")
        return r == 0
    }
    override fun setAlternateSetting(number: Int, alternate: Int): Boolean {
        val r = LibUsb.setInterfaceAltSetting(h, number, alternate)
        DiagnosticLogger.i("USB", "setInterface($number alt $alternate) " + if (r == 0) "ok" else "FAILED: ${LibUsb.strError(r)}")
        return r == 0
    }

    override fun controlTransfer(requestType: Int, request: Int, value: Int, index: Int, data: ByteArray?, length: Int, timeoutMs: Int): Int {
        val buf = BufferUtils.allocateByteBuffer(maxOf(length, 1))
        val isIn = requestType and 0x80 != 0
        if (!isIn && data != null) { buf.put(data, 0, length); buf.rewind() }
        val r = LibUsb.controlTransfer(h, requestType.toByte(), request.toByte(), value.toShort(), index.toShort(), buf, timeoutMs.toLong())
        if (r < 0) DiagnosticLogger.w("USB", "controlTransfer type=0x${requestType.toString(16)} req=0x${request.toString(16)} failed: ${LibUsb.strError(r)}")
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
        DiagnosticLogger.i("USB", "Closing connection")
        LibUsb.releaseInterface(h, 1); LibUsb.releaseInterface(h, 0)
        LibUsb.close(h)
    }
}
