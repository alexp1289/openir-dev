package com.openir.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import com.openir.core.isSequence
import com.openir.device.NucPhase
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.focusable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.animateFloat
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.openir.diag.DiagnosticLogger
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.openir.device.GainMode
import com.openir.platform.FileKind
import com.openir.platform.PlatformBackHandler
import com.openir.platform.PlatformOverscroll
import com.openir.platform.PlatformLiveEffects
import com.openir.platform.PlatformServices
import com.openir.platform.SaveResult
import com.openir.platform.platformColorScheme
import com.openir.settings.AppSettings
import com.openir.settings.ThemeMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.TimeSource

@Composable
fun App(services: PlatformServices) {
    val settings = remember { AppSettings() }
    val scope = rememberCoroutineScope()
    val state = remember { OpenIrState(services, settings, scope) }
    val dark = when (settings.themeMode) { ThemeMode.SYSTEM -> isSystemInDarkTheme(); ThemeMode.DARK -> true; ThemeMode.LIGHT -> false }
    MaterialTheme(colorScheme = platformColorScheme(dark, services.capabilities.dynamicColor)) {
        OpenIrScreen(state)
    }
}

@Composable
private fun OpenIrScreen(state: OpenIrState) {
    val s = state.settings
    val hud = remember { HudController() }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val focus = remember { FocusRequester() }
    var askAllFiles by remember { mutableStateOf(state.services.allFilesAccess != null && !s.allFilesPrompted && !state.allFilesGranted) }

    PlatformLiveEffects(s.brightnessBoost, overlayOpen = state.screen != Screen.LIVE)
    // System Back (Android) returns from any sub-screen to the live thermal view instead of exiting the app.
    PlatformBackHandler(enabled = state.screen != Screen.LIVE || askAllFiles || state.pipPanelOpen || state.playback != null) {
        if (askAllFiles) { askAllFiles = false; s.allFilesPrompted = true } else if (state.screen == Screen.SETTINGS && state.settingsSearch.consumeBack()) { /* first Back clears the query */ } else if (state.screen != Screen.LIVE) { s.flush(); state.screen = state.screen.parent } else if (state.pipPanelOpen) state.pipPanelOpen = false else state.exitPlayback()
    }
    // Leaving Settings entirely forgets the query; sub-pages keep it so Back returns to the same results.
    LaunchedEffect(state.screen) { if (state.screen == Screen.LIVE) state.settingsSearch.reset() }
    // Safety net: a jump to a row that is not on screen (hidden by a toggle) must not leave a stale highlight behind.
    LaunchedEffect(state.settingsSearch.anchor) { if (state.settingsSearch.anchor != null) { delay(3000); state.settingsSearch.anchor = null } }
    LaunchedEffect(askAllFiles, state.screen) { while (askAllFiles || state.screen == Screen.SETTINGS || state.screen == Screen.SETTINGS_CAPTURE) { state.refreshPermissions(); delay(800) } }

    DisposableEffect(state) {
        state.start()
        onDispose { state.exitPlayback(); state.stop() }
    }
    // Backgrounding the app finalises an open CSV log so the file is complete if the OS later kills the process.
    LaunchedEffect(state) { state.services.appInForeground.collect { fg -> if (!fg) state.stopCsvLog("app in background") } }
    // Frame pump: picks up each *new* genuine frame (at most once) from the lock-free triple buffer.
    LaunchedEffect(state) {
        val t0 = TimeSource.Monotonic.markNow()
        while (true) {
            androidx.compose.runtime.withFrameNanos { }
            val now = t0.elapsedNow().inWholeMilliseconds
            // The camera keeps running while a file is open; its frames are drained and dropped so the triple buffer never holds a stale one for exit.
            val live = state.camera.frames.poll()
            if (state.playback != null) state.pumpPlayback(now) else live?.let { state.consume(it, now) }
            state.updateNuc(now)
        }
    }
    val camStatus by state.camera.status.collectAsState()
    LaunchedEffect(camStatus) { if (camStatus is com.openir.device.CameraStatus.Idle) state.clearFrame() }
    LaunchedEffect(s.palette, s.invertPalette) { state.render() }
    // Idle timer is paused (and restarted on return) while Settings / Files / Help / other sub-screens are open.
    val diagCapture by com.openir.diag.OpenIrLogger.captureState.collectAsState()
    LaunchedEffect(s.hudTimeout, state.screen, diagCapture.active) { while (true) { if (state.screen != Screen.LIVE) hud.wake() else hud.tick(effectiveHudTimeout(s.hudTimeout.seconds, diagCapture.active)); delay(250) } }
    // Drives the automatic 4-step subject sequence (gain switches, completion, abort); it is independent of whether the HUD is composed.
    LaunchedEffect(state) { while (true) { state.tickSubjectSequence(); delay(100) } }
    // Log HUD visibility transitions (skip the initial state).
    LaunchedEffect(hud) {
        var last = hud.visible
        snapshotFlow { hud.visible }.collect { v -> if (v != last) { last = v; DiagnosticLogger.i("UI", if (v) "HUD shown (wake tap)" else "HUD hidden (inactivity)") } }
    }
    LaunchedEffect(state.toast) { if (state.toast != null) { delay(3200); state.toast = null } }
    LaunchedEffect(Unit) { focus.requestFocus() }

    fun record() { state.toggleRecording(measurer, density) }
    fun snap() { if (camStatus is com.openir.device.CameraStatus.Idle && state.playback == null) return; state.flashCount++; state.scope.launch { state.toast = when (val r = capturePhoto(state, measurer, density)) { is SaveResult.Saved -> r.description; is SaveResult.Failed -> r.message } } }
    fun pickFolder() { state.scope.launch { state.services.folderPicker.pickFolder()?.let { s.photoFolder = it; state.toast = "Save folder: " + state.services.storage.describe(it, FileKind.DATA) } } }

    val multiWindow by state.services.multiWindow.collectAsState()
    val camDemo by state.camera.demoMode.collectAsState()
    // Split-screen: thermal image + on-canvas spot markers only; all chrome and reveal gestures are off.
    val hudShown = diagnosticHudShown(hud.visible, s.cleanView, multiWindow, diagCapture.active)
    val alpha by animateFloatAsState(if (hudShown) 1f else 0f)

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .pointerInput(multiWindow) { // any click / touch wakes the HUD and resets the idle countdown (no swipe gestures)
                awaitPointerEventScope {
                    while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        if (multiWindow) continue
                        if (ev.changes.any { it.pressed && !it.previousPressed }) hud.onPress()
                    }
                }
            }
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                // Typing in the Rename dialog must not trigger bench hotkeys.
                if (state.renameTarget != null) return@onPreviewKeyEvent false
                // Typing in the Settings search box must not trigger bench hotkeys (Space, R, P, H, N, L, 3). Escape still works.
                if (state.settingsSearch.inputFocused && e.key != Key.Escape) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.Spacebar -> { state.playback?.let { if (it.source.isSequence) it.toggle() else snap() } ?: snap(); true }
                    Key.DirectionLeft -> state.playback?.let { it.step(-1); true } ?: false
                    Key.DirectionRight -> state.playback?.let { it.step(1); true } ?: false
                    Key.R -> { if (state.playback == null) record(); true }
                    Key.P -> { state.nextPalette(); true }
                    Key.H -> { s.cleanView = !s.cleanView; true }
                    Key.N -> { state.triggerShutter(); true } // no-op while a file is open
                    Key.L -> { state.toggleSpanLock(); true }
                    Key.B -> { state.toggleBaseline(); true }
                    Key.Escape -> if (state.screen == Screen.SETTINGS && state.settingsSearch.consumeBack()) true else if (state.screen != Screen.LIVE) { state.screen = state.screen.parent; true } else if (state.pipPanelOpen) { state.pipPanelOpen = false; true } else if (state.playback != null) { state.exitPlayback(); true } else false
                    Key.Three -> { state.view3d = !state.view3d; true }
                    else -> false
                }
            }
            .focusRequester(focus).focusable(),
    ) {
        if (state.view3d) Surface3DView(state) else ThermalView(state, hud = hud)
        if (camStatus is com.openir.device.CameraStatus.Idle && state.playback == null) IdleScreen(onDemo = { state.camera.setDemoMode(true) }, onHelp = { state.screen = Screen.SETTINGS_HELP })
        if (!s.firstRunTipShown && state.screen == Screen.LIVE && state.playback == null && !multiWindow && !diagCapture.active) FirstRunTip(
            demoOn = camDemo, onHelp = { s.firstRunTipShown = true; state.screen = Screen.SETTINGS_HELP }, onDismiss = { s.firstRunTipShown = true },
            modifier = Modifier.align(Alignment.Center).windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp))
        if (alpha > 0.01f) {
            Box(Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha }) {
                Hud(state, hud, onSnap = ::snap, onRecord = ::record, onOpenSettings = { state.screen = Screen.SETTINGS }, onOpenFiles = {
                    val st = state.services.storage
                    if (!st.openFolder(s.photoFolder, FileKind.PHOTO))
                        state.toast = "No file manager found. Files are in " + st.describe(s.photoFolder, FileKind.PHOTO)
                })
            }
        }
        if (s.cleanView && !multiWindow && !diagCapture.active) {
            HudPill(hud, Modifier.align(Alignment.BottomEnd).windowInsetsPadding(WindowInsets.safeDrawing).padding(10.dp)) { HudButton("Show controls") { s.cleanView = false } }
        }
        FlashOverlay(state.flashCount)
        if (!multiWindow && state.pipPanelOpen && state.screen == Screen.LIVE) PipPanel(state, hud, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = 120.dp, start = 8.dp, end = 8.dp))
        if (!multiWindow && state.screen == Screen.LIVE && (state.alarmHigh || state.alarmLow)) AlarmBadge(state, Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 8.dp))
        if (!multiWindow && state.customCorrectionActive) CorrectionBadge(Modifier.align(Alignment.BottomStart).windowInsetsPadding(WindowInsets.safeDrawing).padding(start = 12.dp, bottom = if (state.pipPanelOpen) 470.dp else 130.dp), state.settings.environment.isDefault)
        val nuc by state.camera.nucPhase.collectAsState()
        if (!multiWindow && state.screen == Screen.LIVE && nuc != NucPhase.IDLE) NucBadge(nuc, Modifier.align(Alignment.TopEnd).windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 10.dp, end = 12.dp))
        if (state.recording != null) RecordingBadge(state.recordElapsedMs, Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 10.dp))
        Toast(state.toast, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = 120.dp))
    }
    if (state.playbackPicker) PlaybackFilesDialog(state, hud)
    SurfacePickerDialog(state, hud)
    SpanDialog(state, hud)
    androidx.compose.runtime.CompositionLocalProvider(LocalSettingsSearch provides state.settingsSearch) { PlatformOverscroll { when (state.screen) {
        Screen.SETTINGS -> SettingsDialog(state, hud, { state.screen = Screen.LIVE })
        Screen.SETTINGS_DISPLAY -> DisplaySettingsScreen(state, hud)
        Screen.SETTINGS_HUD -> HudSettingsScreen(state, hud)
        Screen.SETTINGS_CAPTURE -> CaptureSettingsScreen(state, hud) { pickFolder() }
        Screen.SETTINGS_DEMO -> DemoSettingsScreen(state, hud)
        Screen.SETTINGS_HELP -> HelpGuideScreen(state, hud)
        Screen.SETTINGS_REFLECTED -> ReflectedSettingsScreen(state, hud)
        Screen.SETTINGS_PROFILE -> ProfileSettingsScreen(state, hud)
        Screen.CAMERA_DETAILS -> CameraDetailsScreen(state, hud)
        Screen.SETTINGS_USB -> UsbSetupScreen(state, hud)
        Screen.CALIBRATION -> CalibrationScreen(state, hud) { state.screen = Screen.LIVE }
        Screen.DIAGNOSTICS -> DiagnosticsScreen(state, hud)
        Screen.DEBUG_LOGS -> DebugLogsScreen(state, hud)
        Screen.DESCRIBE_LOG -> DescribeLogScreen(state, hud)
        Screen.USB_INFO -> UsbInfoScreen(state, hud)
        Screen.SUPPORTED_CAMERAS -> SupportedCamerasScreen(state, hud)
        Screen.SUPPORTED_MODELS -> SupportedModelsScreen(state, hud)
        else -> {}
    } } }
    state.renameTarget?.let { RenameTagDialog(state, hud, it) }
    // Linux: camera attached but the OS denied USB access -> one-click udev setup. "Not now" hides it until the camera is re-plugged.
    state.services.usbAccessHelper?.let { helper ->
        val denied by state.camera.usbAccessDenied.collectAsState()
        val present by state.camera.cameraPresent.collectAsState()
        var dismissed by remember { mutableStateOf(false) }
        LaunchedEffect(present) { if (!present) dismissed = false }
        if (denied && present && !dismissed) UsbAccessDialog(helper, state.camera.usbAccessDenied) { dismissed = true }
    }
    if (askAllFiles) AllFilesPrompt(
        onGrant = { askAllFiles = false; s.allFilesPrompted = true; state.services.allFilesAccess?.request() },
        onSkip = { askAllFiles = false; s.allFilesPrompted = true },
    )
}

/** Shown when Demo Mode is off and no camera is attached. */
@Composable
private fun IdleScreen(onDemo: () -> Unit, onHelp: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.widthIn(max = 420.dp).padding(horizontal = 72.dp, vertical = 24.dp)) { // symmetric inset keeps clear of the right-hand scale bar
            Text("No thermal camera connected", color = Color.White, fontSize = 20.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Text("Plug in a camera via USB, or try the app first with simulated heat. No camera needed.", color = Color.White.copy(alpha = 0.7f), fontSize = 14.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            androidx.compose.material3.Button(onDemo, Modifier.padding(top = 8.dp), shape = RoundedCornerShape(4.dp)) { Text("Try Demo Mode") }
            TextButton(onHelp, shape = RoundedCornerShape(2.dp)) { Text("How does this work? Open the Help guide") }
        }
    }
}

/**
 * One-time welcome tip: no splash, no account, nothing blocks the app. It names Demo Mode (which is what a user without a camera is looking at)
 * and the Help guide, then never shows again once dismissed.
 */
@Composable
private fun FirstRunTip(demoOn: Boolean, onHelp: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    androidx.compose.material3.Surface(modifier.widthIn(max = 380.dp), shape = RoundedCornerShape(8.dp), tonalElevation = 6.dp, shadowElevation = 6.dp, color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Welcome to OpenIR", fontSize = 18.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            Text(
                (if (demoOn) "You are looking at Demo Mode: simulated heat, so you can explore without a camera. It switches to your camera automatically when you plug one in."
                else "Plug in a thermal camera to see live heat. You can also try the app with simulated heat from Settings → Demo Mode.") +
                    " New to thermal imaging? The Help guide explains every button in plain language.",
                fontSize = 14.sp,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onDismiss, shape = RoundedCornerShape(2.dp)) { Text("Got it") }
                TextButton(onHelp, shape = RoundedCornerShape(2.dp)) { Text("Open Help guide") }
            }
        }
    }
}

/** One-time first-launch prompt for the root /OpenIR folder (Android All Files Access). */
@Composable
private fun AllFilesPrompt(onGrant: () -> Unit, onSkip: () -> Unit) {
    AlertDialog(
        onDismissRequest = onSkip,
        shape = RoundedCornerShape(4.dp),
        title = { Text("OpenIR Storage Access") },
        text = {
            Text("To save captures and logs directly in /OpenIR on your internal storage, allow All Files Access in settings. " +
                "Your data never leaves your phone. " +
                "If you skip this, OpenIR will use Downloads/OpenIR with the exact same folder layout instead.")
        },
        confirmButton = { TextButton(onGrant, shape = RoundedCornerShape(2.dp)) { Text("Open settings") } },
        dismissButton = { TextButton(onSkip, shape = RoundedCornerShape(2.dp)) { Text("Not now") } },
    )
}

/** Subtle pre-shutter indicator, driven by the camera's own NUC state; the last genuine frame stays on screen while it calibrates. */
@Composable
private fun NucBadge(phase: NucPhase, modifier: Modifier = Modifier) {
    Text(if (phase == NucPhase.IMMINENT) "Shutter soon" else "NUC…", modifier.background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(2.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
        color = Color(0xFF80DEEA), fontSize = 11.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
}

/** Red recording indicator + timer. Stays visible even when the HUD has auto-hidden. */
@Composable
private fun RecordingBadge(elapsedMs: Long, modifier: Modifier = Modifier) {
    val total = elapsedMs / 1000
    val text = "${(total / 60).toString().padStart(2, '0')}:${(total % 60).toString().padStart(2, '0')}"
    Row(modifier.background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp)).padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).background(Color(0xFFFF2D2D), CircleShape))
        Text("  REC $text", color = Color.White, fontSize = 14.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
    }
}

/** Subtle badge shown only while a non-default calibration or emissivity / environment correction is active. */
@Composable
private fun CorrectionBadge(modifier: Modifier, calibrationOnly: Boolean) {
    Text(if (calibrationOnly) "CAL" else "CAL · ENV", modifier.background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(2.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
        color = Color(0xFFFFD54F), fontSize = 11.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
}

/** Subtle high / low temperature alarm indicator; stays visible when the HUD auto-hides. */
@Composable
private fun AlarmBadge(state: OpenIrState, modifier: Modifier) {
    val s = state.settings; val a = state.analysis ?: return
    val pulse = androidx.compose.animation.core.rememberInfiniteTransition(label = "alarm")
    val alpha by pulse.animateFloat(0.55f, 1f, androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(700), androidx.compose.animation.core.RepeatMode.Reverse), label = "alarmAlpha")
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (state.alarmHigh) Text("▲ HIGH  ${s.unit.format(state.celsius(a.max.raw), s.decimals)} ≥ ${s.unit.format(s.alarmHighC, s.decimals)}", Modifier.background(Color(0xFFD32F2F).copy(alpha = alpha), RoundedCornerShape(4.dp)).padding(horizontal = 10.dp, vertical = 4.dp),
            color = Color.White, fontSize = 13.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
        if (state.alarmLow) Text("▼ LOW  ${s.unit.format(state.celsius(a.min.raw), s.decimals)} ≤ ${s.unit.format(s.alarmLowC, s.decimals)}", Modifier.background(Color(0xFF1976D2).copy(alpha = alpha), RoundedCornerShape(4.dp)).padding(horizontal = 10.dp, vertical = 4.dp),
            color = Color.White, fontSize = 13.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
    }
}

/** Brief white flash after a still capture. Never intercepts input. */
@Composable
private fun FlashOverlay(count: Int) {
    val a = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(count) {
        if (count > 0) { a.snapTo(0.55f); a.animateTo(0f, androidx.compose.animation.core.tween(220)) }
    }
    if (a.value > 0.01f) Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = a.value)))
}
