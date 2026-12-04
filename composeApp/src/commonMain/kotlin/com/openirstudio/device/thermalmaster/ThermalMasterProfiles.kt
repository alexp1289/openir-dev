package com.openirstudio.device.thermalmaster

import com.openirstudio.device.*
import com.openirstudio.device.thermalmaster.ThermalMasterProtocol as P

/**
 * Thermal Master camera models (VID/PID, native geometry and factory radiometry); all protocol facts come from [P].
 * Each model is its own `val` (P3 `0x3474:0x45A2`, P1 `0x3474:0x45C2`); a future model (e.g. P2 Pro) is one more `val`
 * plus an entry in [ThermalMasterDriverFactory.profiles]. Models must never share or mutate another model's profile.
 */
object ThermalMasterProfiles {
    private fun profile(id: String, name: String, pid: Int, w: Int, h: Int) = CameraDeviceProfile(
        id = id, displayName = name, manufacturer = "Thermal Master",
        driverName = "Thermal Master driver", protocolName = "Raw radiometric USB stream (vendor control + bulk)",
        vendorId = P.VENDOR_ID, productId = pid, width = w, height = h, nativeFps = P.NATIVE_FPS,
        gainModes = listOf(GainMode.HIGH, GainMode.LOW), capabilities = CameraCapabilities(manualShutter = true, gainSwitching = true), isSimulated = false,
        autoNucIntervalSeconds = P.AUTO_NUC_INTERVAL_SECONDS,
        highGainRange = P.HIGH_GAIN_MIN_C..P.HIGH_GAIN_MAX_C, lowGainRange = P.LOW_GAIN_MIN_C..P.LOW_GAIN_MAX_C,
        factoryRawToCelsius = { raw, _ -> P.rawToCelsius(raw) },
    )
    val P3 = profile("thermalmaster-p3", "Thermal Master P3", P.PRODUCT_ID_P3, 256, 192)
    val P1 = profile("thermalmaster-p1", "Thermal Master P1", P.PRODUCT_ID_P1, 160, 120)
}
