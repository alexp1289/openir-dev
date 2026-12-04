package com.openirstudio.platform

import com.openirstudio.diag.UsbConfigInfo
import com.openirstudio.diag.UsbDeviceInfo
import com.openirstudio.diag.UsbEndpointInfo
import com.openirstudio.diag.UsbInspector
import com.openirstudio.diag.UsbInterfaceInfo
import org.usb4java.BufferUtils
import org.usb4java.ConfigDescriptor
import org.usb4java.Context
import org.usb4java.Device
import org.usb4java.DeviceDescriptor
import org.usb4java.DeviceHandle
import org.usb4java.DeviceList
import org.usb4java.LibUsb

/**
 * USB IR Camera Info on Windows / Linux via libusb. Devices are opened only briefly (no interface is claimed, nothing
 * but standard GET_DESCRIPTOR requests is sent) so strings and raw descriptors can be read; a device that cannot be
 * opened still gets its configuration tree from the OS descriptor cache. Own libusb context: never touches the camera stream.
 */
class DesktopUsbInspector : UsbInspector {
    private val ctx: Context? = runCatching { Context().also { check(LibUsb.init(it) == 0) } }.getOrNull()

    override val liveInspection get() = ctx != null
    override val permissionPrompt = false
    override val canShare = false
    override fun hostSupportLine() = "USB host: usb4java (libusb)" + if (ctx == null) " (failed to initialise)" else ""
    override fun requestPermission(device: UsbDeviceInfo, onDone: (Boolean) -> Unit) = onDone(false)
    override fun watch(onChange: () -> Unit): () -> Unit = {}
    override fun share(fileName: String, bytes: ByteArray, subject: String): String? = null

    private fun key(dev: Device) = "${LibUsb.getBusNumber(dev)}:${LibUsb.getDeviceAddress(dev)}"
    private fun u(b: Byte) = b.toInt() and 0xFF

    private inline fun <T> withDevice(name: String, block: (Device, DeviceHandle?) -> T): T? {
        val c = ctx ?: return null
        val list = DeviceList()
        if (LibUsb.getDeviceList(c, list) < 0) return null
        try {
            val dev = list.firstOrNull { key(it) == name } ?: return null
            val h = DeviceHandle()
            val opened = LibUsb.open(dev, h) == 0
            try { return block(dev, if (opened) h else null) } finally { if (opened) LibUsb.close(h) }
        } finally { LibUsb.freeDeviceList(list, true) }
    }

    private fun str(h: DeviceHandle?, index: Byte): String? =
        if (h == null || index.toInt() == 0) null else runCatching { LibUsb.getStringDescriptor(h, index) }.getOrNull()?.takeIf { it.isNotBlank() }

    override fun scan(): List<UsbDeviceInfo> {
        val c = ctx ?: return emptyList()
        val list = DeviceList()
        if (LibUsb.getDeviceList(c, list) < 0) return emptyList()
        try {
            return list.mapNotNull { dev -> runCatching { describe(dev) }.getOrNull() }.sortedBy { it.deviceName }
        } finally { LibUsb.freeDeviceList(list, true) }
    }

    private fun describe(dev: Device): UsbDeviceInfo? {
        val d = DeviceDescriptor()
        if (LibUsb.getDeviceDescriptor(dev, d) != 0) return null
        val h = DeviceHandle()
        val opened = LibUsb.open(dev, h) == 0
        try {
            val handle = if (opened) h else null
            val configs = (0 until u(d.bNumConfigurations())).mapNotNull { idx ->
                val cfg = ConfigDescriptor()
                if (LibUsb.getConfigDescriptor(dev, idx.toByte(), cfg) != 0) return@mapNotNull null
                try {
                    val interfaces = cfg.iface().flatMap { itf ->
                        itf.altsetting().map { alt ->
                            UsbInterfaceInfo(
                                u(alt.bInterfaceNumber()), u(alt.bAlternateSetting()), u(alt.bInterfaceClass()), u(alt.bInterfaceSubClass()), u(alt.bInterfaceProtocol()),
                                str(handle, alt.iInterface()),
                                alt.endpoint().map { ep ->
                                    val a = u(ep.bEndpointAddress())
                                    val type = when (u(ep.bmAttributes()) and 3) { 0 -> "CTRL"; 1 -> "ISOC"; 2 -> "BULK"; else -> "INTR" }
                                    UsbEndpointInfo(a, a and 0x80 != 0, type, ep.wMaxPacketSize().toInt() and 0xFFFF, u(ep.bInterval()))
                                },
                            )
                        }
                    }
                    UsbConfigInfo(u(cfg.bConfigurationValue()), str(handle, cfg.iConfiguration()), u(cfg.bMaxPower()) * 2, interfaces)
                } finally { LibUsb.freeConfigDescriptor(cfg) }
            }
            val bcd = d.bcdDevice().toInt() and 0xFFFF
            return UsbDeviceInfo(
                key(dev), d.idVendor().toInt() and 0xFFFF, d.idProduct().toInt() and 0xFFFF,
                str(handle, d.iProduct()), str(handle, d.iManufacturer()), "${bcd shr 8}.${(bcd and 0xFF).toString(16).padStart(2, '0')}",
                u(d.bDeviceClass()), u(d.bDeviceSubClass()), u(d.bDeviceProtocol()), opened, configs,
            )
        } finally { if (opened) LibUsb.close(h) }
    }

    /** Device descriptor followed by every configuration descriptor (with its interface / endpoint / class-specific blocks), as the OS returns them. */
    override fun rawDescriptors(device: UsbDeviceInfo): ByteArray? = withDevice(device.deviceName) { _, h ->
        h ?: return@withDevice null
        val out = java.io.ByteArrayOutputStream()
        val dd = BufferUtils.allocateByteBuffer(18)
        if (LibUsb.getDescriptor(h, LibUsb.DT_DEVICE.toByte(), 0, dd) < 18) return@withDevice null
        val devBytes = ByteArray(18).also { dd.rewind(); dd.get(it) }
        out.write(devBytes)
        for (idx in 0 until (devBytes[17].toInt() and 0xFF)) {
            val head = BufferUtils.allocateByteBuffer(9)
            if (LibUsb.getDescriptor(h, LibUsb.DT_CONFIG.toByte(), idx.toByte(), head) < 9) break
            val total = (head.get(2).toInt() and 0xFF) or ((head.get(3).toInt() and 0xFF) shl 8)
            val full = BufferUtils.allocateByteBuffer(total)
            val n = LibUsb.getDescriptor(h, LibUsb.DT_CONFIG.toByte(), idx.toByte(), full)
            if (n <= 0) break
            out.write(ByteArray(n).also { full.rewind(); full.get(it) })
        }
        out.toByteArray()
    }

    override fun serialNumber(device: UsbDeviceInfo): String? = withDevice(device.deviceName) { dev, h ->
        val d = DeviceDescriptor()
        if (LibUsb.getDeviceDescriptor(dev, d) != 0) null else str(h, d.iSerialNumber())
    }
}
