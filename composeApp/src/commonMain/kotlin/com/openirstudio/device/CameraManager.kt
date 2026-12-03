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

    private suspend fun supervise() {
        var lostReal = false
        while (currentCoroutineContext().isActive) {
            val found = runCatching { usb.listDevices().firstOrNull { it.vendorId == P.VENDOR_ID && ThermalMasterDriver.profileFor(it.productId) != null } }.getOrNull()
            if (found != null) {
                lostReal = true
                runReal(found)
                // Auto-reconnect every 2 s; meanwhile keep a live (simulated) view so the UI is never blank.
                runDemoUntilCameraAppears(reconnecting = true, retryAfterMs = 2000)
            } else {
                runDemoUntilCameraAppears(lostReal, retryAfterMs = null)
            }
        }
    }

    /** Returns true if the session ended cleanly (cancelled), false if the camera was lost / failed. */
    private suspend fun runReal(dev: UsbDeviceDescriptor): Boolean {
        val profile = ThermalMasterDriver.profileFor(dev.productId) ?: return false
        _status.value = CameraStatus.Connecting(profile)
        val conn = runCatching { usb.open(dev) }.getOrNull() ?: return false
        val d = ThermalMasterDriver(conn, profile)
        try {
            withContext(Dispatchers.IO) { d.open(); d.setGain(requestedGain) }
            driver = d
            _status.value = CameraStatus.Live(profile)
            withContext(Dispatchers.IO) {
                while (isActive) { d.readFrame()?.let { frames.publish(it) } }
            }
            return true
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) { return false
        } finally { driver = null; d.close() }
    }

    private suspend fun runDemoUntilCameraAppears(reconnecting: Boolean, retryAfterMs: Long?) = coroutineScope {
        val demo = DemoCameraDriver()
        demo.open(); demo.setGain(requestedGain)
        driver = demo
        _status.value = CameraStatus.Demo(reconnecting)
        val pump = launch(Dispatchers.Default) { while (isActive) demo.readFrame()?.let { frames.publish(it) } }
        try {
            var waited = 0L
            while (pump.isActive) {
                delay(2000)
                waited += 2000
                if (retryAfterMs != null && waited >= retryAfterMs) break
                val present = runCatching { usb.listDevices().any { it.vendorId == P.VENDOR_ID && ThermalMasterDriver.profileFor(it.productId) != null } }.getOrDefault(false)
                if (present) break
            }
        } finally { pump.cancel(); driver = null }
    }
}
