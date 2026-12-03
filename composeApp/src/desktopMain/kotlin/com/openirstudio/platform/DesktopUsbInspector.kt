package com.openirstudio.platform

import com.openirstudio.diag.UsbDeviceInfo
import com.openirstudio.diag.UsbInspector

/** Desktop has no live inspection page; the report still records the environment. */
class DesktopUsbInspector : UsbInspector {
    override val liveInspection = false
    override val canShare = false
    override fun hostSupportLine() = "USB host: usb4java (libusb); live inspection not available on desktop"
    override fun scan(): List<UsbDeviceInfo> = emptyList()
    override fun requestPermission(device: UsbDeviceInfo, onDone: (Boolean) -> Unit) = onDone(false)
    override fun watch(onChange: () -> Unit): () -> Unit = {}
    override fun rawDescriptors(device: UsbDeviceInfo): ByteArray? = null
    override fun share(fileName: String, bytes: ByteArray, subject: String): String? = null
}
