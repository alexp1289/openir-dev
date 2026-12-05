package com.openir.device

/** Platform-neutral description of an attached USB device. [handle] is opaque to common code. */
class UsbDeviceDescriptor(
    val vendorId: Int, val productId: Int, val name: String, val handle: Any?,
    /** USB interface classes the device exposes (e.g. 0x0E video, 0x06 still image, 0xFF vendor); empty when the platform can't tell cheaply. */
    val interfaceClasses: Set<Int> = emptySet(),
    val productName: String? = null,
    val manufacturerName: String? = null,
) {
    /** Video, still-image or vendor-specific interface: what an unsupported thermal / imaging camera looks like. */
    val looksLikeImagingDevice: Boolean get() = interfaceClasses.any { it == CLASS_VIDEO || it == CLASS_IMAGE || it == CLASS_VENDOR }
    val vidPid: String get() = "${hex4(vendorId)}:${hex4(productId)}"
    val displayName: String get() = listOfNotNull(productName?.takeIf { it.isNotBlank() }, manufacturerName?.takeIf { it.isNotBlank() }).joinToString(" · ").ifEmpty { "Unnamed USB device" }

    companion object {
        const val CLASS_IMAGE = 0x06; const val CLASS_VIDEO = 0x0E; const val CLASS_VENDOR = 0xFF
        private fun hex4(v: Int) = (v and 0xFFFF).toString(16).uppercase().padStart(4, '0')
    }
}

/** Raw USB access, implemented by usb4java (desktop) and Android UsbManager. */
interface UsbTransport {
    /** True while the OS refused to open the camera for lack of USB access rights (Linux `LIBUSB_ERROR_ACCESS`). Cleared by the next successful open. */
    val accessDenied: kotlinx.coroutines.flow.StateFlow<Boolean> get() = NeverDenied
    /** OS plug / unplug notifications (Android `ACTION_USB_DEVICE_ATTACHED` / `DETACHED`). Lets the manager react at once instead of on its 2 s poll. */
    val hotplug: kotlinx.coroutines.flow.Flow<UsbHotplug> get() = kotlinx.coroutines.flow.emptyFlow()
    fun listDevices(): List<UsbDeviceDescriptor>
    /** Interface / endpoint layout of [device] as text lines (read from the OS descriptor cache; never opens the device). Empty when unreadable. */
    fun describeDescriptors(device: UsbDeviceDescriptor): List<String> = emptyList()
    /** Opens the device (requesting permission when the platform needs it). Returns null on failure. */
    suspend fun open(device: UsbDeviceDescriptor): UsbConnection?
}

/** Standard USB descriptor facts of an opened device, independent of any camera protocol. */
class UsbIdentity(
    /** `iSerialNumber` string as reported by the firmware (may carry padding garbage; see [sanitizeUsbSerial]). */
    val serialNumber: String? = null,
    /** `bcdDevice` formatted like "2.00". */
    val bcdDevice: String? = null,
)

/** Strips firmware descriptor padding: stops at the first control char, then drops trailing characters outside `[A-Za-z0-9_-]`. Null when nothing is left. */
fun sanitizeUsbSerial(raw: String?): String? {
    val printable = raw?.takeWhile { it.code >= 0x20 && it.code != 0x7F } ?: return null
    return printable.trim().trimEnd { it !in 'A'..'Z' && it !in 'a'..'z' && it !in '0'..'9' && it != '_' && it != '-' }.ifEmpty { null }
}

interface UsbConnection {
    /** Descriptor-level identity (serial, bcdDevice). Cheap, never touches the bulk stream; empty when the platform can't read it. */
    fun identity(): UsbIdentity = UsbIdentity()
    fun claimInterface(number: Int): Boolean
    fun setAlternateSetting(number: Int, alternate: Int): Boolean
    /** Returns bytes transferred, or a negative value on error. For IN transfers [data] receives the payload. */
    fun controlTransfer(requestType: Int, request: Int, value: Int, index: Int, data: ByteArray?, length: Int, timeoutMs: Int): Int
    /** Returns bytes read, [TIMEOUT] on timeout, or another negative value on error. */
    fun bulkRead(endpoint: Int, buffer: ByteArray, length: Int, timeoutMs: Int): Int
    fun clearHalt(endpoint: Int)
    fun close()

    companion object { const val TIMEOUT = -7 }
}

/** A USB device was plugged in ([attached]) or removed. */
data class UsbHotplug(val attached: Boolean, val vendorId: Int, val productId: Int)

class UsbIoException(message: String) : Exception(message)

private val NeverDenied: kotlinx.coroutines.flow.StateFlow<Boolean> = kotlinx.coroutines.flow.MutableStateFlow(false)
