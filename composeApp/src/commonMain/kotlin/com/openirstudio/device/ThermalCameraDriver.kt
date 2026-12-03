package com.openirstudio.device

/**
 * Hardware abstraction. A new camera family only needs a new implementation of this interface plus a
 * [CameraDeviceProfile]; UI, analysis and recording code never see vendor protocol details.
 */
interface ThermalCameraDriver {
    val profile: CameraDeviceProfile

    /** Runs the camera start sequence. Throws on failure. */
    suspend fun open()

    /**
     * Suspends until the next genuine sensor frame and returns it, or returns null if a partial/duplicate
     * frame was discarded (e.g. right after a shutter click). Throws when the device is gone.
     */
    suspend fun readFrame(): ThermalFrame?

    suspend fun setGain(gain: GainMode)
    suspend fun triggerShutter()
    fun close()
}
