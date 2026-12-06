package com.openir.device

import com.openir.diag.DiagnosticLogger
import com.openir.diag.LogLevel
import com.openir.diag.LogMeta
import com.openir.diag.OpenIrLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource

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

private class DeliveryClock {
    @Volatile private var mark = TimeSource.Monotonic.markNow()
    fun touch() { mark = TimeSource.Monotonic.markNow() }
    fun sinceMs() = mark.elapsedNow().inWholeMilliseconds
}

private const val TAG = "Camera"
const val DEFAULT_WATCHDOG_TIMEOUT_MS = 3_000L
private const val WATCHDOG_POLL_MS = 250L
private const val RANGE_SLACK_C = 5.0
/** How often housekeeping telemetry is polled while streaming (slow on purpose: it shares the control channel with commands). */
const val TELEMETRY_POLL_MS = 2_000L
/** A session that ends within this long after a gain command is taken to have been reset by it (the P3 re-enumerates on a gain change). */
const val GAIN_RESET_WINDOW_MS = 10_000L

/**
 * Owns camera selection, acquisition and reconnection. USB reading runs on a dedicated I/O coroutine and
 * hands genuine frames to the UI through a lock-free [TripleBuffer].
 */
class CameraManager(
    private val usb: UsbTransport,
    private val registry: CameraDriverRegistry = CameraDriverRegistry.Default,
    /** A streaming camera that delivers no frame for this long is considered hung and its stream is reset. */
    private val watchdogTimeoutMs: Long = DEFAULT_WATCHDOG_TIMEOUT_MS,
) {
    val frames = TripleBuffer<ThermalFrame>()
    private val _status = MutableStateFlow<CameraStatus>(CameraStatus.Starting)
    val status: StateFlow<CameraStatus> = _status
    private val _lastError = MutableStateFlow<String?>(null)
    /** Most recent connection / stream failure (cleared when a stream starts); shown in Diagnostics. */
    val lastError: StateFlow<String?> = _lastError

    private val _unrecognized = MutableStateFlow<List<UsbDeviceDescriptor>>(emptyList())
    /** Attached video / imaging / vendor-specific USB devices that no registered driver recognises (drives the Settings notice). */
    val unrecognizedDevices: StateFlow<List<UsbDeviceDescriptor>> = _unrecognized
    private val _watchdogResets = MutableStateFlow(0)
    /** How many times the stream watchdog has reset a hung camera since start (diagnostics / tests). */
    val watchdogResets: StateFlow<Int> = _watchdogResets

    private val _details = MutableStateFlow<ConnectedCameraDetails?>(null)
    /**
     * Hardware / protocol details of the physical camera on the bus (null when none is attached). Rebuilt from the
     * driver of whichever camera is attached, so plugging in or swapping models updates it without any UI change.
     */
    val cameraDetails: StateFlow<ConnectedCameraDetails?> = _details

    private val _telemetry = MutableStateFlow<CameraTelemetry?>(null)
    /** Latest housekeeping values of the streaming camera (null when none is streaming or the camera has no telemetry). Shown in Diagnostics. */
    val telemetry: StateFlow<CameraTelemetry?> = _telemetry
    private val _nucPhase = MutableStateFlow(NucPhase.IDLE)
    /** The camera's own NUC / shutter phase (always [NucPhase.IDLE] for cameras without [CameraCapabilities.hardwareNucState]). Drives the pre-shutter HUD indicator. */
    val nucPhase: StateFlow<NucPhase> = _nucPhase

    /** True while the OS denied access to an attached camera (Linux udev rule missing); drives the "Grant USB Access" dialog. */
    val usbAccessDenied: StateFlow<Boolean> get() = usb.accessDenied

    @Volatile private var driver: ThermalCameraDriver? = null
    /** The last hardware-verification block of a camera that has since been unplugged, so a log saved after the unplug still has it. */
    @Volatile private var retainedDiagnostics: List<String> = emptyList()

    /**
     * Hardware-verification lines of the active camera for the Debug Logs export (the unplugged camera's last block while none is
     * attached). Empty unless the driver declares telemetry or hardware NUC state and reports something; camera-agnostic.
     */
    fun hardwareDiagnostics(): List<String> {
        val d = driver ?: return retainedDiagnostics
        return snapshotDiagnostics(d)
    }

    private fun snapshotDiagnostics(d: ThermalCameraDriver): List<String> =
        if (d.capabilities.telemetry || d.capabilities.hardwareNucState) runCatching { d.diagnosticReport() }.getOrDefault(emptyList()) else emptyList()
    @Volatile private var requestedGain = GainMode.HIGH
    /** When the last gain command of the current session was sent; a session that ends soon afterwards was probably reset by it. */
    @Volatile private var lastGainCommandAt: kotlin.time.TimeMark? = null
    /** Set when a gain command was followed by a lost session: the next session must not replay the stored gain (it would loop). */
    @Volatile private var gainResetSuspected = false
    private val _gainAdopted = MutableSharedFlow<GainMode>(extraBufferCapacity = 4)
    /** Emits the gain the camera is really in when the stored request was dropped (after a reset or when the camera is already in another gain), so the UI can show the truth. */
    val gainAdopted: SharedFlow<GainMode> = _gainAdopted
    private var job: Job? = null

    /** Wakes the supervisor's idle / demo wait so a plug or unplug is handled immediately (conflated: bursts count once). */
    private val rescan = Channel<Unit>(Channel.CONFLATED)
    private var hotplugJob: Job? = null

    fun start(scope: CoroutineScope) {
        if (job != null) return
        job = scope.launch(Dispatchers.Default) { supervise() }
        hotplugJob = scope.launch(Dispatchers.Default) { usb.hotplug.collect { onHotplug(it) } }
    }

    /**
     * Unplug: close the active driver right away, which fails its blocked read, so the stream, the USB connection and any
     * recording unwind within milliseconds (instead of waiting for the next bulk timeout) and the app falls back to Demo Mode.
     * Plug-in: re-scan now (opening requests USB permission when needed) and resume the live stream.
     */
    private fun onHotplug(e: UsbHotplug) {
        OpenIrLogger.i("USB", "Hot-plug event: ${if (e.attached) "attached" else "detached"} ${LogMeta.vidPid(e.vendorId, e.productId)}", LogMeta.of(vidPid = LogMeta.vidPid(e.vendorId, e.productId)))
        if (!e.attached) driver?.takeIf { it.profile.vendorId == e.vendorId && it.profile.productId == e.productId && !it.profile.isSimulated }?.let { d -> runCatching { d.close() } }
        rescan.trySend(Unit)
    }

    fun stop() { job?.cancel(); job = null; hotplugJob?.cancel(); hotplugJob = null }

    suspend fun setGain(gain: GainMode) {
        requestedGain = gain
        if (driver != null) lastGainCommandAt = TimeSource.Monotonic.markNow()
        OpenIrLogger.i(driverTag(), "Gain command: $gain" + if (driver == null) " (stored, no active driver)" else "", driverMeta(gain))
        try { driver?.takeIf { it.capabilities.gainSwitching && gain in it.profile.gainModes }?.setGain(gain) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { OpenIrLogger.e(driverTag(), "Gain command failed", driverMeta(gain), e) }
    }

    suspend fun triggerShutter() {
        OpenIrLogger.i(driverTag(), "NUC shutter command" + if (driver == null) " (ignored, no active driver)" else "", driverMeta())
        try { driver?.takeIf { it.capabilities.manualShutter }?.triggerShutter() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { OpenIrLogger.e(driverTag(), "NUC shutter command failed", driverMeta(), e) }
    }

    /** Pushes the emissivity to the camera's own register, only if this camera has one. Returns whether it was sent. */
    suspend fun setHardwareEmissivity(emissivity: Double): Boolean = sendIfSupported("Hardware emissivity", { it.hardwareEmissivity }) { it.setHardwareEmissivity(emissivity) }

    /** Pushes a temperature offset (deg C) to the camera's own register, only if this camera has one. Returns whether it was sent. */
    suspend fun setHardwareOffset(offsetC: Double): Boolean = sendIfSupported("Hardware offset", { it.hardwareOffset }) { it.setHardwareOffset(offsetC) }

    private suspend fun sendIfSupported(what: String, supported: (CameraCapabilities) -> Boolean, send: suspend (ThermalCameraDriver) -> Unit): Boolean {
        val d = driver?.takeIf { supported(it.capabilities) } ?: return false
        return try { send(d); true }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { OpenIrLogger.e(driverTag(), "$what command failed", driverMeta(), e); false }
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

    private fun driverTag(): String = driver?.let { driverIdOf(it.profile) } ?: TAG
    private fun driverMeta(gain: GainMode? = null): Map<String, String> =
        driver?.let { LogMeta.of(vidPid = LogMeta.vidPid(it.profile.vendorId, it.profile.productId), gainMode = (gain ?: requestedGain).name) } ?: emptyMap()

    /** Stable driver module id used to tag every log event of the camera (`unknown` when no driver is registered). */
    private fun driverIdOf(profile: CameraDeviceProfile?): String = profile?.let { registry.factoryFor(it)?.id ?: it.id } ?: "unknown"

    /** Logs the raw USB interface / endpoint layout of a newly seen device, even when no driver matches it. */
    private fun logDescriptors(dev: UsbDeviceDescriptor) {
        val meta = LogMeta.of(vidPid = dev.vidPid)
        runCatching { usb.describeDescriptors(dev) }.getOrDefault(emptyList()).forEach { OpenIrLogger.i("USB", "Descriptor: $it", meta) }
    }

    private fun findCamera(): UsbDeviceDescriptor? {
        val found = try {
            val all = usb.listDevices()
            val unknown = all.filter { registry.profileFor(it.vendorId, it.productId) == null && it.looksLikeImagingDevice }
            if (unknown.map { it.vidPid } != _unrecognized.value.map { it.vidPid }) {
                unknown.filter { n -> _unrecognized.value.none { it.vidPid == n.vidPid } }.forEach {
                    OpenIrLogger.i("USB", "Unrecognized USB imaging device attached: ${it.vidPid} (${it.displayName}); driver registry lookup: no driver registered", LogMeta.of(vidPid = it.vidPid))
                    logDescriptors(it)
                }
                _unrecognized.value = unknown
            }
            all.firstOrNull { registry.profileFor(it.vendorId, it.productId) != null }
                .also { scanFailing = false }
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            if (!scanFailing) DiagnosticLogger.e(TAG, "USB device scan failed", e)
            scanFailing = true
            null
        }
        val id = found?.let { (it.vendorId shl 16) or it.productId } ?: -1
        if (id != lastSeenId) {
            if (found != null) {
                val p = registry.profileFor(found.vendorId, found.productId)
                val meta = LogMeta.of(vidPid = found.vidPid)
                OpenIrLogger.i(TAG, "USB attach event: VID ${hex4(found.vendorId)} PID ${hex4(found.productId)} (${found.displayName})", meta)
                OpenIrLogger.i(driverIdOf(p), "Driver registry lookup: matched ${p?.displayName} (profile ${p?.id})", meta)
                logDescriptors(found)
            } else OpenIrLogger.i(TAG, "USB camera detached (was VID ${hex4(lastSeenId ushr 16)} PID ${hex4(lastSeenId and 0xFFFF)})", LogMeta.of(vidPid = LogMeta.vidPid(lastSeenId ushr 16, lastSeenId and 0xFFFF)))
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
            val signalled = withTimeoutOrNull(250) { rescan.receive() } != null
            sinceScan += 250
            if (signalled || sinceScan >= 2000) { sinceScan = 0; present = findCamera() != null; updatePresence(present) } else _demoMode.value = wantDemo(present)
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
        val driverId = driverIdOf(profile)
        val meta = LogMeta.of(vidPid = dev.vidPid, gainMode = requestedGain.name)
        OpenIrLogger.i(driverId, "Device open: connecting to ${profile.displayName} (VID ${hex4(dev.vendorId)} PID ${hex4(dev.productId)})", meta)
        val conn = try { usb.open(dev) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { OpenIrLogger.e(driverId, "USB open threw", meta, e); null }
        if (conn == null) { _lastError.value = "Could not open the USB device (permission denied?)"; OpenIrLogger.e(driverId, "Could not open ${profile.displayName} (permission denied or device busy); will retry", meta); return }
        val d = registry.createDriver(profile, conn) // fresh driver per plug-in / swap: no state leaks between cameras
        var streaming = false
        try {
            // Descriptor strings are read before the driver starts the stream, so they can never interleave with bulk reads.
            val usbId = withContext(Dispatchers.IO) { runCatching { conn.identity() }.getOrDefault(UsbIdentity()) }
            withContext(Dispatchers.IO) {
                d.open()
                // A rejected / failed initial gain command must never stop the stream: video keeps working with the camera's own gain.
                if (d.capabilities.gainSwitching) applyStartupGain(d, driverId, meta)
            }
            driver = d; retainedDiagnostics = emptyList()
            _details.value = d.describe(CameraConnectionState.STREAMING).withUsbIdentity(usbId)
            _status.value = CameraStatus.Live(profile)
            _lastError.value = null
            streaming = true
            OpenIrLogger.i(driverId, "Stream started (${profile.width}x${profile.height} @ ${profile.nativeFps} Hz, gain $requestedGain); waiting for first frame", meta)
            streamWithWatchdog(d)
            DiagnosticLogger.i(TAG, "Stream stopped: Demo Mode switched on")
        } catch (e: CancellationException) { if (streaming) DiagnosticLogger.i(TAG, "Stream stopped: app closing"); throw e
        } catch (e: Exception) { /* camera lost: supervise() re-scans every 500 ms-2 s */
            _lastError.value = e.message ?: e::class.simpleName
            OpenIrLogger.e(driverId, if (streaming) "Stream stopped: camera error" else "Camera initialisation failed", meta, e)
        } finally {
            // A session lost right after a gain command was most likely reset by it: do not replay the stored gain next time.
            lastGainCommandAt?.let { if (it.elapsedNow().inWholeMilliseconds < GAIN_RESET_WINDOW_MS) { gainResetSuspected = true; OpenIrLogger.w(driverId, "Camera session ended ${it.elapsedNow().inWholeMilliseconds} ms after a gain command; the next connection will not re-send the stored gain", meta) } }
            lastGainCommandAt = null
            retainedDiagnostics = snapshotDiagnostics(d); driver = null; d.close(); _telemetry.value = null; _nucPhase.value = NucPhase.IDLE; _details.value = ConnectedCameraDetails.from(profile, CameraConnectionState.DETECTED) }
    }

    /**
     * Applies the stored gain after the handshake, but only when it is really needed: never when the camera already reports it, and
     * never right after a session that a gain command had reset (the camera then keeps what it booted into and the UI adopts that),
     * so a re-attached camera can not be sent into a disconnect loop. A failing command never stops the stream.
     */
    private suspend fun applyStartupGain(d: ThermalCameraDriver, driverId: String, meta: Map<String, String>) {
        val actual = d.reportedGain
        val replayBlocked = gainResetSuspected
        gainResetSuspected = false
        when {
            actual == requestedGain -> OpenIrLogger.i(driverId, "Camera is already in $actual; stored gain not re-sent", meta)
            replayBlocked -> {
                OpenIrLogger.w(driverId, "Previous session was lost right after a gain command; not re-sending $requestedGain, staying in ${actual ?: "the camera's gain"}", meta)
                actual?.let { requestedGain = it; _gainAdopted.tryEmit(it) }
            }
            else -> try { lastGainCommandAt = TimeSource.Monotonic.markNow(); d.setGain(requestedGain) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { OpenIrLogger.w(driverId, "Initial gain command failed (${e.message}); streaming with the camera's current gain", meta, e) }
        }
    }

    /**
     * Reads frames on a dedicated I/O coroutine while a watchdog watches the delivery clock. If no genuine frame arrives for
     * [watchdogTimeoutMs] (USB glitch, loose OTG cable) the driver is closed, which makes the blocked read fail; the failure
     * unwinds into [supervise], which re-opens the camera with a fresh driver. The UI keeps the last frame, its markers and
     * every setting, and only sees status Connecting -> Live again.
     */
    /** Throttled WARN when a frame's coldest / hottest pixel converts outside the profile's declared range for its gain. */
    private fun warnIfOutOfRange(driverId: String, f: ThermalFrame, meta: Map<String, String>) {
        var lo = Int.MAX_VALUE; var hi = Int.MIN_VALUE
        for (v in f.raw) { if (v < lo) lo = v; if (v > hi) hi = v }
        val range = f.profile.rangeCelsius(f.gain)
        val tLo = f.profile.rawToCelsius(lo, f.gain); val tHi = f.profile.rawToCelsius(hi, f.gain)
        if (tLo < range.start - RANGE_SLACK_C || tHi > range.endInclusive + RANGE_SLACK_C)
            OpenIrLogger.throttled(LogLevel.WARN, driverId, "$driverId.range", "Out-of-range reading: ${tLo.toInt()}..${tHi.toInt()} C outside ${range.start.toInt()}..${range.endInclusive.toInt()} C", meta + LogMeta.of(frameSerial = f.serial, gainMode = f.gain.name))
    }

    private suspend fun streamWithWatchdog(d: ThermalCameraDriver) = coroutineScope {
        val lastFrame = DeliveryClock()
        val hardwareNuc = d.capabilities.hardwareNucState
        val lastHardware = MutableStateFlow<FrameHardwareStatus?>(null)
        val reader = launch(Dispatchers.IO) {
            var firstFrame = true
            val meta = LogMeta.of(vidPid = LogMeta.vidPid(d.profile.vendorId, d.profile.productId))
            val driverId = driverIdOf(d.profile)
            while (isActive && demoOverride != true) {
                val f = d.readFrame()
                if (hardwareNuc) _nucPhase.value = d.nucPhase
                if (f == null) { OpenIrLogger.throttled(LogLevel.DEBUG, driverId, "$driverId.dropped", "Dropped partial / duplicate frame", meta); continue }
                if (firstFrame) { firstFrame = false; OpenIrLogger.i(driverId, "First frame arrived", meta + LogMeta.of(frameSerial = f.serial, gainMode = f.gain.name)) }
                warnIfOutOfRange(driverId, f, meta)
                frames.publish(f); lastFrame.touch()
                if (hardwareNuc) f.hardware?.let { lastHardware.value = it }
            }
        }
        val poller = if (d.capabilities.telemetry) launch(Dispatchers.IO) {
            val driverId = driverIdOf(d.profile)
            while (isActive) {
                delay(TELEMETRY_POLL_MS)
                val t = try { d.readTelemetry() }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { OpenIrLogger.throttled(LogLevel.WARN, driverId, "$driverId.telemetry", "Telemetry read failed: ${e.message}", LogMeta.of(vidPid = LogMeta.vidPid(d.profile.vendorId, d.profile.productId))); null }
                val hw = lastHardware.value
                _telemetry.value = t?.copy(sunProtect = hw?.sunProtect ?: t.sunProtect, hardwareSunProtect = hw?.hardwareSunProtect ?: t.hardwareSunProtect)
            }
        } else null
        val dog = launch {
            while (isActive && reader.isActive) {
                delay(WATCHDOG_POLL_MS)
                val stalled = lastFrame.sinceMs()
                if (stalled > watchdogTimeoutMs && reader.isActive) {
                    _watchdogResets.value += 1
                    OpenIrLogger.w(driverIdOf(d.profile), "Watchdog: no frame for $stalled ms; resetting the camera stream", LogMeta.of(vidPid = LogMeta.vidPid(d.profile.vendorId, d.profile.productId)))
                    _lastError.value = "Stream stalled for ${stalled / 1000.0} s; reset automatically"
                    runCatching { d.close() }      // unblocks a hung USB read
                    reader.cancel()
                    throw UsbIoException("Camera stream stalled")
                }
            }
        }
        reader.join()
        dog.cancel(); poller?.cancel()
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
