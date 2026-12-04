package com.openirstudio.device.template

import com.openirstudio.device.CameraCapabilities
import com.openirstudio.device.CameraDeviceProfile
import com.openirstudio.device.GainMode
import com.openirstudio.device.ThermalCameraDriver
import com.openirstudio.device.ThermalCameraDriverFactory
import com.openirstudio.device.ThermalFrame
import com.openirstudio.device.UsbConnection

/*
 * ============================================================================================================
 *  TEMPLATE: how to add a new thermal camera to OpenIR.   *** NOT registered in CameraDriverRegistry.Default ***
 * ============================================================================================================
 *
 *  1. Copy this package to `device/<vendor>/` (one package per camera family) and rename the Template* types.
 *  2. Put EVERYTHING camera-specific in that package: VID/PID, sensor size, frame rate, temperature ranges, the factory
 *     raw -> deg C equation, command bytes, handshake, frame layout, endianness, NUC timing. Shared code must never learn them.
 *  3. Fill in the profile(s) below (one `CameraDeviceProfile` per USB product id) and declare honest `CameraCapabilities`.
 *  4. Implement [TemplateCameraDriver]: `open()` (start sequence), `readFrame()` (one genuine frame, or null for a dropped
 *     partial frame), `setGain` / `triggerShutter` (only if declared in the capabilities), `close()` (idempotent).
 *  5. Register the factory with ONE line in `CameraDriverRegistry.Default`. Detection, udev rules, Windows driver binding,
 *     USB diagnostics and the Supported Cameras menu are all derived from the registry.
 *  6. Add a `DeviceFixture` for your factory id in `DriverContractTest` (a simulated `UsbConnection` that streams known raw words)
 *     and make the contract suite pass. Add `packaging/linux/99-openir-studio.rules` lines for the new VID:PID (UdevRuleTest checks).
 *  7. Keep the PR inside your package + the registry line + your fixture. Do not touch another driver or shared rendering code.
 *
 *  Rules the contract tests enforce: raw matrix is exactly width*height in row-major order; `ThermalFrame.profile` is the profile
 *  object you were given; every pixel converts to a finite deg C inside the declared range; `close()` may be called twice;
 *  consecutive frames have consecutive serials; no frame is duplicated, blended or interpolated (native frame rate only).
 */

/** Placeholder USB identity. A real driver uses its camera's real VID/PID; 0:0 can never match hardware. */
private const val TEMPLATE_VENDOR_ID = 0x0000
private const val TEMPLATE_PRODUCT_ID = 0x0000

object TemplateProfiles {
    /** TODO: replace every value with the real camera's facts. */
    val Example = CameraDeviceProfile(
        id = "template-example", displayName = "Template Camera", manufacturer = "Template Vendor",
        driverName = "Template driver", protocolName = "Describe the wire protocol (e.g. bulk raw stream)",
        vendorId = TEMPLATE_VENDOR_ID, productId = TEMPLATE_PRODUCT_ID,
        width = 160, height = 120, nativeFps = 25,
        gainModes = listOf(GainMode.HIGH),
        capabilities = CameraCapabilities(manualShutter = false, gainSwitching = false),
        isSimulated = false, autoNucIntervalSeconds = null,
        highGainRange = -20.0..120.0, lowGainRange = -20.0..120.0,
        // The factory equation lives with the driver, never in shared code. Replace with the camera's real conversion.
        factoryRawToCelsius = { raw, _ -> raw / 100.0 - 273.15 },
    )
}

class TemplateCameraDriver(
    private val connection: UsbConnection,
    override val profile: CameraDeviceProfile,
) : ThermalCameraDriver {
    private var serial = 0L

    // Every driver reports through OpenIrLogger, tagged with its driver id (CLAUDE.md "Diagnostic logging"):
    //   lifecycle   OpenIrLogger.i(TAG, "Handshake 2/N: ...", meta)        every start-up step, in order
    //   errors      OpenIrLogger.e(TAG, "USB read error -9", meta, t)       protocol / transfer failures
    //   anomalies   OpenIrLogger.throttled(LogLevel.WARN, TAG, "$TAG.crc", "CRC mismatch", meta)   25 Hz paths MUST be throttled
    private val meta get() = com.openirstudio.diag.LogMeta.of(vidPid = com.openirstudio.diag.LogMeta.vidPid(profile.vendorId, profile.productId), frameSerial = serial)

    override suspend fun open() {
        com.openirstudio.diag.OpenIrLogger.i(TemplateDriverFactory.id, "Opening (template driver)", meta)
        // TODO: claim interfaces, run the camera's start sequence. Throw (e.g. UsbIoException) on failure.
        TODO("Implement the camera start sequence")
    }

    override suspend fun readFrame(): ThermalFrame? {
        // TODO: read one complete frame from the stream, unpack the raw words (mind endianness), and return
        //       ThermalFrame(profile, gain, rawWordsRowMajor, serial++). Return null to drop a partial / duplicate frame.
        //       Throw when the device is gone: CameraManager then reconnects and its watchdog resets a stalled stream.
        TODO("Implement frame reading and unpacking")
    }

    override suspend fun setGain(gain: GainMode) = Unit        // only called if capabilities.gainSwitching
    override suspend fun triggerShutter() = Unit               // only called if capabilities.manualShutter

    override fun close() {
        // TODO: leave the camera idle and release the interfaces. Must be safe to call more than once, and from another
        //       thread while a read is blocked (the watchdog does this to unblock a hung read).
        runCatching { connection.close() }
    }
}

/** Not part of `CameraDriverRegistry.Default`: add it there (one line) only when the driver is real. */
object TemplateDriverFactory : ThermalCameraDriverFactory {
    override val id = "template"
    override val profiles = listOf(TemplateProfiles.Example)
    override fun create(connection: UsbConnection, profile: CameraDeviceProfile): ThermalCameraDriver = TemplateCameraDriver(connection, profile)
}
