package com.openir.device

/** Mechanical shutter position as the camera itself reports it. */
enum class ShutterState { CLOSED, OPEN, UNKNOWN }

/** Where a camera is in its non-uniformity-correction (shutter) cycle, from the camera's own status, not from a timer. */
enum class NucPhase {
    /** Normal streaming. */
    IDLE,
    /** The camera announced that its shutter is about to close (drives the subtle pre-shutter HUD indicator). */
    IMMINENT,
    /** Shutter closed / calibrating: the last genuine frame is held and nothing new is shown. */
    RUNNING,
}

/**
 * Housekeeping values a camera can report on request, read by [ThermalCameraDriver.readTelemetry] while streaming.
 * Every field is optional: a driver fills only what its hardware really provides, and the Diagnostics page lists only those.
 * Temperatures that the camera reports as uncalibrated counts are exposed as raw counts, never mislabelled as degrees.
 */
data class CameraTelemetry(
    /** Internal board / housing temperature in deg C. */
    val deviceTempC: Double? = null,
    /** Raw sensor "VTEMP" reading (uncalibrated counts). */
    val sensorTempRaw: Int? = null,
    /** Raw flexible-circuit (FPC) temperature reading (uncalibrated counts). */
    val fpcTempRaw: Int? = null,
    val shutter: ShutterState? = null,
    /** The sensor is being protected from the sun (software flag from the frame info line). */
    val sunProtect: Boolean = false,
    /** The hardware sun-protection limiter is active (frame info line). */
    val hardwareSunProtect: Boolean = false,
) {
    val hasAnySunProtect: Boolean get() = sunProtect || hardwareSunProtect
    val isEmpty: Boolean get() = deviceTempC == null && sensorTempRaw == null && fpcTempRaw == null && shutter == null

    /** Warning lines for the Diagnostics page (sun protection is active: stop pointing the camera at the sun). */
    fun warnings(): List<String> = listOfNotNull(
        if (sunProtect) "Sun protection active: the camera reports that the sensor is facing a very bright source" else null,
        if (hardwareSunProtect) "Hardware sun protection engaged" else null,
    )

    /** Label / value rows for the Diagnostics page (only the fields the camera provided). */
    fun rows(): List<Pair<String, String>> = listOfNotNull(
        deviceTempC?.let { "Device temperature" to "${kotlin.math.round(it * 10) / 10.0} °C" },
        sensorTempRaw?.let { "Sensor VTEMP (raw counts)" to it.toString() },
        fpcTempRaw?.let { "FPC temperature (raw counts)" to it.toString() },
        shutter?.let { "Shutter" to when (it) { ShutterState.OPEN -> "Open"; ShutterState.CLOSED -> "Closed"; ShutterState.UNKNOWN -> "Unknown" } },
    )
}

/**
 * Per-frame facts a camera embeds next to the thermal matrix (its "info line"): decoded entirely inside the driver, so the
 * core never sees offsets or endianness. Measurements always read [ThermalFrame.raw]; this is only for status and diagnostics.
 */
data class FrameHardwareStatus(
    /** The camera's own frame counter, when it provides one and the layout was validated. */
    val frameCounter: Int? = null,
    /** Camera-reported countdown to its next automatic shutter cycle, in the camera's own ticks. */
    val ffcCountdown: Int? = null,
    val sunProtect: Boolean = false,
    val hardwareSunProtect: Boolean = false,
    val nucPhase: NucPhase = NucPhase.IDLE,
)
