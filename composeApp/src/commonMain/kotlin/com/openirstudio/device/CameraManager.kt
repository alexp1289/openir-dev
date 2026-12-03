package com.openirstudio.device

import com.openirstudio.protocol.ThermalMasterProtocol as P
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface CameraStatus {
    val profile: CameraDeviceProfile?
    data object Starting : CameraStatus { override val profile: CameraDeviceProfile? = null }
    /** Demo Mode: no physical camera attached. [reconnecting] is true if a real camera was just lost. */
    data class Demo(val reconnecting: Boolean) : CameraStatus { override val profile = CameraDeviceProfile.Demo }
    /** Demo Mode switched off with no camera attached: nothing is streaming (idle "No thermal camera connected" screen). */
    data object Idle : CameraStatus { override val profile: CameraDeviceProfile? = null }
    data class Connecting(override val profile: CameraDeviceProfile) : CameraStatus
    data class Live(override val profile: CameraDeviceProfile) : CameraStatus
}

/**
 * Owns camera selection, acquisition and reconnection. USB reading runs on a dedicated I/O coroutine and
 * hands genuine frames to the UI through a lock-free [TripleBuffer].
 */
class CameraManager(private val usb: UsbTransport) {
    val frames = TripleBuffer<ThermalFrame>()
    private val _status = MutableStateFlow<CameraStatus>(CameraStatus.Starting)
    val status: StateFlow<CameraStatus> = _status

    @Volatile private var driver: ThermalCameraDriver? = null
    @Volatile private var requestedGain = GainMode.HIGH
    private var job: Job? = null

    fun start(scope: CoroutineScope) {
        if (job != null) return
        job = scope.launch(Dispatchers.Default) { supervise() }
    }

    fun stop() { job?.cancel(); job = null }

    suspend fun setGain(gain: GainMode) {
        requestedGain = gain
        runCatching { driver?.setGain(gain) }
    }

    suspend fun triggerShutter() { runCatching { driver?.triggerShutter() } }

    /** User override of Demo Mode for the current plug state. Null = automatic (on only while no camera is attached). */
    @Volatile private var demoOverride: Boolean? = null
    private val _cameraPresent = MutableStateFlow(false)
    private val _demoMode = MutableStateFlow(true)
    /** True while a supported USB camera is attached. */
    val cameraPresent: StateFlow<Boolean> = _cameraPresent
    /** Effective Demo Mode (what the Settings switch shows). */
    val demoMode: StateFlow<Boolean> = _demoMode

    /** Manual Demo Mode switch. The override lasts until the camera is next plugged in or removed, which re-applies the automatic rule. */
    fun setDemoMode(on: Boolean) { demoOverride = on; _demoMode.value = on }

    private fun findCamera(): UsbDeviceDescriptor? =
        runCatching { usb.listDevices().firstOrNull { it.vendorId == P.VENDOR_ID && ThermalMasterDriver.profileFor(it.productId) != null } }.getOrNull()

    private fun wantDemo(present: Boolean) = demoOverride ?: !present

    /** Applies the plug/unplug rule: any presence change resets the manual override to automatic. */
    private fun updatePresence(present: Boolean) {
        if (present != _cameraPresent.value) { _cameraPresent.value = present; demoOverride = null }
        _demoMode.value = wantDemo(present)
    }

    private suspend fun supervise() {
        var lostReal = false
        while (currentCoroutineContext().isActive) {
            val found = findCamera()
            updatePresence(found != null)
            when {
                wantDemo(found != null) -> runDemo(lostReal)
                found != null -> { lostReal = true; runReal(found); delay(500) }
                else -> runIdle()
            }
        }
    }

    /** Polls (USB every 2 s, override every 250 ms) until the desired mode no longer matches [stillWanted]. */
    private suspend fun waitForModeChange(stillWanted: (present: Boolean) -> Boolean) {
        var sinceScan = 0L
        var present = _cameraPresent.value
        while (currentCoroutineContext().isActive) {
            delay(250)
            sinceScan += 250
            if (sinceScan >= 2000) { sinceScan = 0; present = findCamera() != null; updatePresence(present) } else _demoMode.value = wantDemo(present)
            if (!stillWanted(present)) return
        }
    }

    private suspend fun runIdle() {
        driver = null
        _status.value = CameraStatus.Idle
        waitForModeChange { present -> !wantDemo(present) && !present }
    }

    /** Returns when the camera session ended: lost / failed, or the user switched Demo Mode on. */
    private suspend fun runReal(dev: UsbDeviceDescriptor) {
        val profile = ThermalMasterDriver.profileFor(dev.productId) ?: return
        _status.value = CameraStatus.Connecting(profile)
        val conn = runCatching { usb.open(dev) }.getOrNull() ?: return
        val d = ThermalMasterDriver(conn, profile)
        try {
            withContext(Dispatchers.IO) { d.open(); d.setGain(requestedGain) }
            driver = d
            _status.value = CameraStatus.Live(profile)
            withContext(Dispatchers.IO) {
                while (isActive && demoOverride != true) { d.readFrame()?.let { frames.publish(it) } }
            }
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) { /* camera lost: supervise() re-scans every 500 ms-2 s */
        } finally { driver = null; d.close() }
    }

    private suspend fun runDemo(reconnecting: Boolean) = coroutineScope {
        val demo = DemoCameraDriver()
        demo.open(); demo.setGain(requestedGain)
        driver = demo
        _status.value = CameraStatus.Demo(reconnecting && demoOverride == null)
        val pump = launch(Dispatchers.Default) { while (isActive) demo.readFrame()?.let { frames.publish(it) } }
        try { waitForModeChange { present -> wantDemo(present) } } finally { pump.cancel(); driver = null }
    }
}
