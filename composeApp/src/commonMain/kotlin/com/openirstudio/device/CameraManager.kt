package com.openirstudio.device

import com.openirstudio.diag.DiagnosticLogger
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
    data class Demo(val reconnecting: Boolean) : CameraStatus { override val profile = DemoProfile }
    /** Demo Mode switched off with no camera attached: nothing is streaming (idle "No thermal camera connected" screen). */
    data object Idle : CameraStatus { override val profile: CameraDeviceProfile? = null }
    data class Connecting(override val profile: CameraDeviceProfile) : CameraStatus
    data class Live(override val profile: CameraDeviceProfile) : CameraStatus
}

private const val TAG = "Camera"

/**
 * Owns camera selection, acquisition and reconnection. USB reading runs on a dedicated I/O coroutine and
 * hands genuine frames to the UI through a lock-free [TripleBuffer].
 */
class CameraManager(private val usb: UsbTransport, private val registry: CameraDriverRegistry = CameraDriverRegistry.Default) {
    val frames = TripleBuffer<ThermalFrame>()
    private val _status = MutableStateFlow<CameraStatus>(CameraStatus.Starting)
    val status: StateFlow<CameraStatus> = _status
    private val _lastError = MutableStateFlow<String?>(null)
    /** Most recent connection / stream failure (cleared when a stream starts); shown in Diagnostics. */
    val lastError: StateFlow<String?> = _lastError

    private val _details = MutableStateFlow<ConnectedCameraDetails?>(null)
    /**
     * Hardware / protocol details of the physical camera on the bus (null when none is attached). Rebuilt from the
     * driver of whichever camera is attached, so plugging in or swapping models updates it without any UI change.
     */
    val cameraDetails: StateFlow<ConnectedCameraDetails?> = _details

    /** True while the OS denied access to an attached camera (Linux udev rule missing); drives the "Grant USB Access" dialog. */
    val usbAccessDenied: StateFlow<Boolean> get() = usb.accessDenied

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
        DiagnosticLogger.i(TAG, "Gain command: $gain" + if (driver == null) " (stored, no active driver)" else "")
        try { driver?.takeIf { it.capabilities.gainSwitching && gain in it.profile.gainModes }?.setGain(gain) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { DiagnosticLogger.e(TAG, "Gain command failed", e) }
    }

    suspend fun triggerShutter() {
        DiagnosticLogger.i(TAG, "NUC shutter command" + if (driver == null) " (ignored, no active driver)" else "")
        try { driver?.takeIf { it.capabilities.manualShutter }?.triggerShutter() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { DiagnosticLogger.e(TAG, "NUC shutter command failed", e) }
    }

    /** Pushes the emissivity to the camera's own register, only if this camera has one. Returns whether it was sent. */
    suspend fun setHardwareEmissivity(emissivity: Double): Boolean = sendIfSupported("Hardware emissivity", { it.hardwareEmissivity }) { it.setHardwareEmissivity(emissivity) }

    /** Pushes a temperature offset (deg C) to the camera's own register, only if this camera has one. Returns whether it was sent. */
    suspend fun setHardwareOffset(offsetC: Double): Boolean = sendIfSupported("Hardware offset", { it.hardwareOffset }) { it.setHardwareOffset(offsetC) }

    private suspend fun sendIfSupported(what: String, supported: (CameraCapabilities) -> Boolean, send: suspend (ThermalCameraDriver) -> Unit): Boolean {
        val d = driver?.takeIf { supported(it.capabilities) } ?: return false
        return try { send(d); true }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { DiagnosticLogger.e(TAG, "$what command failed", e); false }
    }

    /** User override of Demo Mode for the current plug state. Null = automatic (on only while no camera is attached). */
    @Volatile private var demoOverride: Boolean? = null
    private val _cameraPresent = MutableStateFlow(false)
    private val _demoMode = MutableStateFlow(true)
    /** True while a supported USB camera is attached. */
    val cameraPresent: StateFlow<Boolean> = _cameraPresent
    /** Effective Demo Mode (what the Settings switch shows). */
    val demoMode: StateFlow<Boolean> = _demoMode

    /** Manual Demo Mode switch. The override lasts until the camera is next plugged in or removed, which re-applies the automatic rule. */
    fun setDemoMode(on: Boolean) { demoOverride = on; _demoMode.value = on; DiagnosticLogger.i(TAG, "Demo Mode manually ${if (on) "on" else "off"}") }

    /** VID/PID of the camera seen on the previous scan (for attach / detach logging), or -1 when none. */
    private var lastSeenId = -1
    private var scanFailing = false

    private fun findCamera(): UsbDeviceDescriptor? {
        val found = try {
            usb.listDevices().firstOrNull { registry.profileFor(it.vendorId, it.productId) != null }
                .also { scanFailing = false }
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            if (!scanFailing) DiagnosticLogger.e(TAG, "USB device scan failed", e)
            scanFailing = true
            null
        }
        val id = found?.let { (it.vendorId shl 16) or it.productId } ?: -1
        if (id != lastSeenId) {
            if (found != null) DiagnosticLogger.i(TAG, "USB camera attached: VID ${hex4(found.vendorId)} PID ${hex4(found.productId)} (${registry.profileFor(found.vendorId, found.productId)?.displayName})")
            else DiagnosticLogger.i(TAG, "USB camera detached (was VID ${hex4(lastSeenId ushr 16)} PID ${hex4(lastSeenId and 0xFFFF)})")
            lastSeenId = id
        }
        // No session is active while scanning, so the card shows the camera as merely detected (or clears when unplugged).
        _details.value = found?.let { d -> registry.profileFor(d.vendorId, d.productId)?.let { p -> ConnectedCameraDetails.from(p, CameraConnectionState.DETECTED) } }
        return found
    }

    private fun hex4(v: Int) = "0x" + v.toString(16).padStart(4, '0')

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
        DiagnosticLogger.i(TAG, "Idle: no camera attached and Demo Mode off")
        waitForModeChange { present -> !wantDemo(present) && !present }
    }

    /** Returns when the camera session ended: lost / failed, or the user switched Demo Mode on. */
    private suspend fun runReal(dev: UsbDeviceDescriptor) {
        val profile = registry.profileFor(dev.vendorId, dev.productId) ?: return
        _status.value = CameraStatus.Connecting(profile)
        _details.value = ConnectedCameraDetails.from(profile, CameraConnectionState.CONNECTING)
        DiagnosticLogger.i(TAG, "Connecting to ${profile.displayName} (VID ${hex4(dev.vendorId)} PID ${hex4(dev.productId)})")
        val conn = try { usb.open(dev) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { DiagnosticLogger.e(TAG, "USB open threw", e); null }
        if (conn == null) { _lastError.value = "Could not open the USB device (permission denied?)"; DiagnosticLogger.e(TAG, "Could not open ${profile.displayName}; will retry"); return }
        val d = registry.createDriver(profile, conn) // fresh driver per plug-in / swap: no state leaks between cameras
        var streaming = false
        try {
            withContext(Dispatchers.IO) { d.open(); if (d.capabilities.gainSwitching) d.setGain(requestedGain) }
            driver = d
            _details.value = d.describe(CameraConnectionState.STREAMING)
            _status.value = CameraStatus.Live(profile)
            _lastError.value = null
            streaming = true
            DiagnosticLogger.i(TAG, "Stream started (${profile.width}x${profile.height} @ ${profile.nativeFps} Hz, gain $requestedGain)")
            withContext(Dispatchers.IO) {
                while (isActive && demoOverride != true) { d.readFrame()?.let { frames.publish(it) } }
            }
            DiagnosticLogger.i(TAG, "Stream stopped: Demo Mode switched on")
        } catch (e: CancellationException) { if (streaming) DiagnosticLogger.i(TAG, "Stream stopped: app closing"); throw e
        } catch (e: Exception) { /* camera lost: supervise() re-scans every 500 ms-2 s */
            _lastError.value = e.message ?: e::class.simpleName
            DiagnosticLogger.e(TAG, if (streaming) "Stream stopped: camera error" else "Camera initialisation failed", e)
        } finally { driver = null; d.close(); _details.value = ConnectedCameraDetails.from(profile, CameraConnectionState.DETECTED) }
    }

    private suspend fun runDemo(reconnecting: Boolean) = coroutineScope {
        val demo = DemoCameraDriver()
        demo.open(); if (demo.capabilities.gainSwitching) demo.setGain(requestedGain)
        driver = demo
        DiagnosticLogger.i(TAG, "Demo Mode started" + if (reconnecting) " (camera lost, reconnecting)" else "")
        _status.value = CameraStatus.Demo(reconnecting && demoOverride == null)
        val pump = launch(Dispatchers.Default) { while (isActive) demo.readFrame()?.let { frames.publish(it) } }
        try { waitForModeChange { present -> wantDemo(present) } } finally { pump.cancel(); driver = null; DiagnosticLogger.i(TAG, "Demo Mode stopped") }
    }
}
