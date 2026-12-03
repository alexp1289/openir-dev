package com.openirstudio.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.focusable
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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
import com.openirstudio.device.GainMode
import com.openirstudio.platform.FileKind
import com.openirstudio.platform.PlatformLiveEffects
import com.openirstudio.platform.PlatformServices
import com.openirstudio.platform.SaveResult
import com.openirstudio.platform.platformColorScheme
import com.openirstudio.settings.AppSettings
import com.openirstudio.settings.ThemeMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.TimeSource

@Composable
fun App(services: PlatformServices) {
    val settings = remember { AppSettings() }
    val scope = rememberCoroutineScope()
    val state = remember { StudioState(services, settings, scope) }
    val dark = when (settings.themeMode) { ThemeMode.SYSTEM -> isSystemInDarkTheme(); ThemeMode.DARK -> true; ThemeMode.LIGHT -> false }
    MaterialTheme(colorScheme = platformColorScheme(dark, settings.dynamicColor && services.capabilities.dynamicColor)) {
        Studio(state)
    }
}

@Composable
private fun Studio(state: StudioState) {
    val s = state.settings
    val hud = remember { HudController() }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val focus = remember { FocusRequester() }
    var showSettings by remember { mutableStateOf(false) }

    PlatformLiveEffects(s.brightnessBoost)

    DisposableEffect(state) {
        state.start()
        state.scope.launch { state.camera.setGain(if (s.gainHigh) GainMode.HIGH else GainMode.LOW) }
        onDispose { state.stop() }
    }
    // Frame pump: picks up each *new* genuine frame (at most once) from the lock-free triple buffer.
    LaunchedEffect(state) {
        val t0 = TimeSource.Monotonic.markNow()
        while (true) {
            androidx.compose.runtime.withFrameNanos { }
            val now = t0.elapsedNow().inWholeMilliseconds
            state.camera.frames.poll()?.let { state.consume(it, now) }
            state.updateNuc(now)
        }
    }
    LaunchedEffect(s.palette, s.invertPalette) { state.render() }
    LaunchedEffect(s.hudTimeout) { while (true) { hud.tick(s.hudTimeout.seconds); delay(250) } }
    LaunchedEffect(state.toast) { if (state.toast != null) { delay(3200); state.toast = null } }
    LaunchedEffect(Unit) { focus.requestFocus() }

    fun snap() { state.scope.launch { state.toast = when (val r = capturePhoto(state, measurer, density)) { is SaveResult.Saved -> r.description; is SaveResult.Failed -> r.message } } }
    fun pickFolder(video: Boolean) { state.scope.launch { state.services.folderPicker.pickFolder()?.let { if (video) s.videoFolder = it else s.photoFolder = it; state.toast = "Save folder: " + state.services.storage.describe(it, FileKind.PHOTO) } } }
    fun openFolder() { if (!state.services.storage.openFolder(s.photoFolder, FileKind.PHOTO)) state.toast = "Cannot open folder on this device" }

    val hudShown = hud.visible && !s.cleanView
    val alpha by animateFloatAsState(if (hudShown) 1f else 0f)

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .pointerInput(Unit) { // any mouse move / click / touch wakes the HUD and resets the idle countdown
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial)
                        hud.wake()
                    }
                }
            }
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.Spacebar -> { snap(); true }
                    Key.P -> { state.nextPalette(); true }
                    Key.H -> { s.cleanView = !s.cleanView; true }
                    Key.N -> { state.triggerShutter(); true }
                    Key.L -> { state.toggleSpanLock(); true }
                    else -> false
                }
            }
            .focusRequester(focus).focusable(),
    ) {
        ThermalView(state)
        if (alpha > 0.01f) {
            Box(Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha }) {
                Hud(state, hud, onSnap = ::snap, onOpenSettings = { showSettings = true }, onPickFolder = { pickFolder(false) }, onOpenFolder = ::openFolder)
            }
        }
        if (s.cleanView) {
            HudPill(hud, Modifier.align(Alignment.BottomEnd).windowInsetsPadding(WindowInsets.safeDrawing).padding(10.dp)) { HudButton("Show controls") { s.cleanView = false } }
        }
        Toast(state.toast, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = 84.dp))
    }
    if (showSettings) SettingsDialog(state, hud, { showSettings = false }, { pickFolder(false) }, { pickFolder(true) })
}
