package com.openir.device

/** Lifecycle of the physical camera as seen by the Settings camera card. */
enum class CameraConnectionState(val label: String) {
    /** Attached to USB and recognised, but not streaming (initialising, retrying, or Demo Mode is overriding it). */
    DETECTED("Detected"),
    CONNECTING("Connecting…"),
    STREAMING("Connected · streaming"),
}

/**
 * Everything OpenIR knows about the camera on the bus, built by the active driver. The UI renders this
 * model verbatim, so a new driver only has to fill it in; it never needs UI changes.
 */
data class ConnectedCameraDetails(
    val modelName: String,
    val manufacturer: String,
    val vendorId: Int,
    val productId: Int,
    val width: Int,
    val height: Int,
    val nativeFps: Int,
    val gainRanges: List<Pair<GainMode, ClosedFloatingPointRange<Double>>>,
    val capabilities: CameraCapabilities,
    val autoNucIntervalSeconds: Int?,
    val driverName: String,
    val protocolName: String,
    val connectionState: CameraConnectionState,
    /** Firmware version, when the driver can read it; null otherwise. */
    val firmwareVersion: String? = null,
    val serialNumber: String? = null,
    /** Extra driver-specific facts discovered at connect time (label to value). */
    val extras: List<Pair<String, String>> = emptyList(),
) {
    /**
     * Fills what the driver did not report from the USB descriptors: the serial falls back to the sanitized `iSerialNumber`,
     * and the firmware falls back to the `bcdDevice` revision ("2.00 (USB)").
     */
    fun withUsbIdentity(id: UsbIdentity): ConnectedCameraDetails = copy(
        serialNumber = serialNumber?.takeIf { it.isNotBlank() } ?: sanitizeUsbSerial(id.serialNumber),
        firmwareVersion = firmwareVersion?.takeIf { it.isNotBlank() } ?: id.bcdDevice?.let { "$it (USB)" },
    )

    val resolutionLabel get() = "$width×$height"
    val aspectRatio: Float get() = width.toFloat() / height

    companion object {
        /** Baseline details straight from a profile (what is known before / without talking to the camera). */
        fun from(
            profile: CameraDeviceProfile,
            state: CameraConnectionState,
            firmwareVersion: String? = null,
            serialNumber: String? = null,
            extras: List<Pair<String, String>> = emptyList(),
        ) = ConnectedCameraDetails(
            modelName = profile.displayName, manufacturer = profile.manufacturer,
            vendorId = profile.vendorId, productId = profile.productId,
            width = profile.width, height = profile.height, nativeFps = profile.nativeFps,
            gainRanges = profile.gainModes.map { it to profile.rangeCelsius(it) },
            capabilities = profile.capabilities, autoNucIntervalSeconds = profile.autoNucIntervalSeconds,
            driverName = profile.driverName, protocolName = profile.protocolName, connectionState = state,
            firmwareVersion = firmwareVersion, serialNumber = serialNumber, extras = extras,
        )
    }
}
