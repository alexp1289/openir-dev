package com.openirstudio.device

/** Platform-neutral description of an attached USB device. [handle] is opaque to common code. */
class UsbDeviceDescriptor(val vendorId: Int, val productId: Int, val name: String, val handle: Any?)

/** Raw USB access, implemented by usb4java (desktop) and Android UsbManager. */
interface UsbTransport {
    /** True while the OS refused to open the camera for lack of USB access rights (Linux `LIBUSB_ERROR_ACCESS`). Cleared by the next successful open. */
    val accessDenied: kotlinx.coroutines.flow.StateFlow<Boolean> get() = NeverDenied
    fun listDevices(): List<UsbDeviceDescriptor>
    /** Opens the device (requesting permission when the platform needs it). Returns null on failure. */
    suspend fun open(device: UsbDeviceDescriptor): UsbConnection?
}

interface UsbConnection {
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

class UsbIoException(message: String) : Exception(message)

private val NeverDenied: kotlinx.coroutines.flow.StateFlow<Boolean> = kotlinx.coroutines.flow.MutableStateFlow(false)
