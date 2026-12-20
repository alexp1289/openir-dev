package com.openir.ui

import androidx.compose.foundation.background
import com.openir.core.SurfaceFinish
import androidx.compose.animation.core.animateFloat
import com.openir.core.formatFixed
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openir.core.Palette
import com.openir.core.PaletteGroup
import com.openir.core.TempUnit
import com.openir.device.CameraStatus

fun paletteBrush(p: Palette, inverted: Boolean, vertical: Boolean = false): Brush {
    val colors = (0..12).map { Color(p.colorAt(it / 12.0, inverted)) }
    return if (vertical) Brush.verticalGradient(colors.reversed()) else Brush.horizontalGradient(colors)
}

@Composable
fun HudPill(hud: HudController, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val hovered by src.collectIsHoveredAsState()
    DisposableEffect(hovered) {
        if (hovered) hud.lock()
        onDispose { if (hovered) hud.unlock() }
    }
    Surface(
        modifier.hoverable(src),
        shape = RoundedCornerShape(4.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.80f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 2.dp,
        shadowElevation = 4.dp,
    ) { content() }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HudButton(label: String, modifier: Modifier = Modifier, selected: Boolean = false, enabled: Boolean = true, compact: Boolean = false, fontSize: androidx.compose.ui.unit.TextUnit = androidx.compose.ui.unit.TextUnit.Unspecified, onLongClick: (() -> Unit)? = null, danger: Boolean = false, onClick: () -> Unit) {
    // danger = a red, always-filled button (End Log) so it stands out from the ordinary toggles.
    val bg = if (danger) EndLogRed else if (selected) MaterialTheme.colorScheme.primary else Color.Transparent
    val fg = if (danger) Color.White else if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Box(
        modifier.heightIn(min = 44.dp).widthIn(min = 44.dp)
            .background(bg, RoundedCornerShape(2.dp))
            .then(if (onLongClick != null) Modifier.combinedClickable(enabled = enabled, onLongClick = onLongClick, onClick = onClick) else Modifier.clickable(enabled = enabled, onClick = onClick))
            .padding(horizontal = if (compact) 2.dp else 14.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = if (enabled) fg else fg.copy(alpha = 0.4f), fontSize = if (fontSize != androidx.compose.ui.unit.TextUnit.Unspecified) fontSize else if (compact) 13.sp else 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false, textAlign = TextAlign.Center) }
}

private val EndLogRed = Color(0xFFC62828)

/** Edge-docked controls. Everything here fades out after the idle timeout; markers/readouts stay on the canvas. */
@Composable
fun Hud(state: OpenIrState, hud: HudController, onSnap: () -> Unit, onRecord: () -> Unit, onOpenSettings: () -> Unit, onOpenFiles: () -> Unit) {
    val s = state.settings
    val status by state.camera.status.collectAsState()
    val cameraPresent by state.camera.cameraPresent.collectAsState()
    // Dedicated minimal HUD while a diagnostic log capture is recording; the regular HUD returns the moment it ends.
    val captureNow = com.openir.diag.OpenIrLogger.captureState.collectAsState()
    // The Diagnostic HUD is shown only for a log session that started with it selected (its Stop control needs a running log).
    val diagnosticMode by remember { androidx.compose.runtime.derivedStateOf { captureNow.value.active && state.sessionHudMode == HudMode.DIAGNOSTIC } }
    if (diagnosticMode) { DiagnosticHud(state, hud, onOpenSettings); return }
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(10.dp)) {
        val narrow = maxWidth < 600.dp          // portrait phones: stack top containers, two-row action bar
        val portrait = maxHeight > maxWidth
        val wide = maxWidth >= 600.dp           // tablets / landscape: keep the button grid compact and centred
        val statusBox: @Composable () -> Unit = {
            HudPill(hud) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    val playing = state.playback
                    if (playing != null) {
                        Text("PLAYBACK · ${playing.source.profile.displayName}", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.tertiary, fontSize = 14.sp)
                        Text("${playing.source.profile.width}×${playing.source.profile.height} · recorded data, live camera paused · Close or Esc for live", fontSize = 12.sp)
                    } else when (val st = status) {
                        is CameraStatus.Demo -> {
                            Text(if (st.reconnecting) "DEMO MODE · reconnecting…" else "DEMO MODE · Plug in a thermal camera via USB", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.tertiary, fontSize = 14.sp)
                            Text(if (cameraPresent) "Camera attached. Simulated heat is shown—turn off Demo Mode in Settings." else "Simulated heat is shown until a camera is attached", fontSize = 12.sp)
                        }
                        CameraStatus.Idle -> {
                            Text("No thermal camera connected", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Text("Plug in a camera, or turn on Demo Mode in Settings", fontSize = 12.sp)
                        }
                        is CameraStatus.Live -> {
                            val p = st.profile
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(9.dp).background(Color(0xFF3DDC84), CircleShape)); Spacer(Modifier.size(8.dp))
                                Text("LIVE · ${p.displayName}", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            }
                            Text("${p.width}×${p.height} @ ${p.nativeFps} Hz", fontSize = 12.sp)
                        }
                        is CameraStatus.Connecting -> Text("Connecting to ${st.profile.displayName}…", fontSize = 14.sp)
                        CameraStatus.Starting -> Text("Starting…", fontSize = 14.sp)
                    }
                    state.spotDeltaC?.let { d -> Text("ΔT S1−S2  " + com.openir.core.SpotDelta.format(s.unit, d, s.decimals), fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Spot2Color) }
                    if (state.csvLogging) Text("Logging · ${formatElapsed(state.csvElapsedMs)} (${state.csvSamples})", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFFE53935))
                    if (s.isothermEnabled) IsothermPill(state, onOpenSettings)
                    if (state.nucActive) Text("NUC shutter…", fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary)
                    if (state.highTempHint) Text("High Temp · Switch to Low Gain", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.clickable { state.setGain(false) }.padding(vertical = 2.dp))
                    Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        SurfaceChip(state, hud)
                        if (state.playback == null) StatusChip("Rotate ${s.rotationDeg}°", s.rotationDeg != 0) { val o = s.orientation; state.setOrientation(o.copy(rotation = o.rotation.next)) }
                    }
                }
            }
        }
        val unitBox: @Composable () -> Unit = {
            HudPill(hud) {
                Row(Modifier.padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    TempUnit.entries.forEach { u -> HudButton(u.symbol, selected = s.unit == u) { s.unit = u } }
                    PaletteMenu(state, hud)
                    HudButton("Invert", selected = s.invertPalette) { s.invertPalette = !s.invertPalette; state.render() }
                    // Quick on/off for the Picture-in-Picture window. It is the same setting as Settings → HUD & Overlays, so the two always match.
                    if (state.visible.available) HudButton("PiP", selected = s.pipEnabled) { s.pipEnabled = !s.pipEnabled }
                }
            }
        }
        if (narrow) {
            Column(Modifier.align(Alignment.TopStart), verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.Start) {
                statusBox(); unitBox()
            }
        } else {
            Box(Modifier.align(Alignment.TopStart)) { statusBox() }
            Box(Modifier.align(Alignment.TopEnd)) { unitBox() }
        }

        // Bottom: eight equal-width rectangular buttons. One row in landscape, an exact 2x4 grid in portrait.
        val captureFlow = com.openir.diag.OpenIrLogger.captureState.collectAsState()
        val logCapturing by remember { androidx.compose.runtime.derivedStateOf { captureFlow.value.active } } // not every logged event
        val prof = status.profile
        val actions = listOf(
            Action("3D View", state.view3d, true) { state.view3d = !state.view3d },
            Action("ΔT Baseline", state.baselineActive, state.playback == null) { state.toggleBaseline() },
            Action("Lock Span", state.spanLockActive, true, onLongClick = { state.spanDialog = true }) { state.toggleSpanLock() },
            Action("NUC", false, prof?.capabilities?.manualShutter == true && state.playback == null) { state.triggerShutter() },
            Action(if (s.gainHigh) "High Gain" else "Low Gain", false, prof?.capabilities?.gainSwitching == true && state.playback == null) { state.setGain(!s.gainHigh) },
            Action("Log CSV", state.csvLogging, state.playback == null) { state.toggleCsvLog() },
        ) + (if (logCapturing) listOf(Action(if (state.subjectActive) "End Subject #${state.subjectNumber}" else "Start Subject", state.subjectActive, true) { state.tapSubject() }) else emptyList()) + listOf(
            // Two adjacent buttons: neither lit = measuring off; tap the lit one to turn it off (which clears placed spots and the line).
            Action("Spot", state.measureMode == com.openir.core.MeasureMode.SPOT, true, segment = Segment.START) { state.tapMeasureButton(com.openir.core.MeasureMode.SPOT) },
            Action("Line", state.measureMode == com.openir.core.MeasureMode.LINE, !s.spot2Enabled, segment = Segment.END) { state.tapMeasureButton(com.openir.core.MeasureMode.LINE) },
        ) + (if (state.measureMode != com.openir.core.MeasureMode.OFF && state.hasMeasurements) listOf(Action("Clear All", false, true) { state.clearAllMeasurements() }) else emptyList()) + listOf(
            Action("Files", false, true, onLongClick = { state.playbackPicker = true }, onClick = onOpenFiles), // long-press: open a .oir / .oirs for playback
            Action("Settings", false, true, onClick = onOpenSettings),
            Action("Hide HUD", false, true) { s.cleanView = true },
        ).let { base ->
            // End Log sits just before Settings so Settings / Hide HUD keep their place; same flow as the Diagnostic HUD's stop control; it opens the Describe a Log screen.
            if (standardHudShowsStopLog(logCapturing, state.sessionHudMode)) {
                val stop = Action("End Log", true, true, danger = true) { state.endLogAndDescribe() }
                base.take(base.size - 2) + stop + base.takeLast(2)
            } else base
        }
        val rows = if (portrait) com.openir.core.HudLayout.chunkKeepingPairs(actions, 5) { it.segment == Segment.START } else listOf(actions)
        val barHeight = (rows.size * 46 + 16).dp
        val transportH = playbackBarHeightDp(state) // 0 unless a file is open
        // Landscape keeps every item on one row: the cap is lifted so full labels fit, and the label size follows the width.
        val barCap = if (portrait && wide) 720.dp else 1200.dp
        val barFont = com.openir.core.HudLayout.bottomBarFontSp((minOf(maxWidth, barCap) - 8.dp).value, rows.maxOf { it.size })
        HudPill(hud, Modifier.align(Alignment.BottomCenter).then(if (wide) Modifier.widthIn(max = barCap) else Modifier).fillMaxWidth()) {
            Column(Modifier.padding(4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                rows.forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                        val cell: @Composable (Action, Modifier) -> Unit = { a, m -> HudButton(a.label, m, selected = a.selected, enabled = a.enabled, compact = true, fontSize = barFont.sp, onLongClick = a.onLongClick, danger = a.danger, onClick = a.onClick) }
                        // Spot and Line are ordinary borderless buttons like the rest; the lit one is filled, exactly like 3D View or Lock Span.
                        row.forEach { a -> cell(a, Modifier.weight(1f)) }
                    }
                }
            }
        }

        // Shutter: centred under the viewport in portrait, centred in the right-hand rail in landscape.
        val shutterBlock = 92.dp
        if (state.playback != null) PlaybackBar(state, hud, Modifier.align(Alignment.BottomCenter).padding(bottom = barHeight + 8.dp))
        if (portrait) ShutterCluster(state, hud, true, onSnap, onRecord, Modifier.align(Alignment.BottomCenter).padding(bottom = barHeight + 8.dp + transportH.dp))
        else ShutterCluster(state, hud, false, onSnap, onRecord, Modifier.align(Alignment.CenterEnd))

        // Optional live histogram (Settings > HUD & Overlays): centred above the bottom bar, above the shutter row in portrait.
        // It lives inside the HUD, so idle auto-hide, Clean View and the diagnostic HUD all hide it with everything else.
        val histPlanForClearance = if (s.showHistogram) com.openir.core.HistogramDock.plan(maxWidth.value, maxHeight.value, portrait, s.showScaleBar, barHeight.value + transportH, shutterBlock.value) else null
        val linePlotForClearance = if (com.openir.core.LineProbe.visible(state.line, s.showSpots, s.spot2Enabled))
            com.openir.core.LinePlotDock.plan(maxWidth.value, maxHeight.value, portrait, s.showScaleBar, barHeight.value + transportH, shutterBlock.value, histPlanForClearance?.heightDp) else null
        // Tell the Picture-in-Picture window how much bottom space the bar, shutter row, and docked plots take (the HUD box adds 10 dp of padding).
        val clearanceDp = 10f + maxOf(
            barHeight.value + transportH + 8f + (if (portrait) shutterBlock.value + 6f else 0f),
            linePlotForClearance?.let { it.bottomPadDp + it.heightDp + 8f } ?: 0f,
        )
        SideEffect { hud.hudBottomDp = clearanceDp }
        val histPlan = if (s.showHistogram) com.openir.core.HistogramDock.plan(maxWidth.value, maxHeight.value, portrait, s.showScaleBar, barHeight.value + transportH, shutterBlock.value) else null
        histPlan?.let { plan -> HistogramPanel(state, hud, plan, Modifier.align(Alignment.BottomCenter).padding(bottom = plan.bottomPadDp.dp, end = plan.endPadDp.dp)) }

        // Line profile plot: shown only while a line exists (and Spots is on); docks bottom-start, stacked above the histogram only when they would collide.
        if (com.openir.core.LineProbe.visible(state.line, s.showSpots, s.spot2Enabled)) {
            com.openir.core.LinePlotDock.plan(maxWidth.value, maxHeight.value, portrait, s.showScaleBar, barHeight.value + transportH, shutterBlock.value, histPlan?.heightDp)?.let { plan ->
                LinePlotPanel(state, hud, plan, Modifier.align(Alignment.BottomStart).padding(bottom = plan.bottomPadDp.dp))
            }
        }

        // Right edge: temperature scale bar (clear of the stacked top containers, and of the shutter rail in landscape)
        if (s.showScaleBar) {
            HudPill(hud, Modifier.align(Alignment.CenterEnd)
                .padding(top = if (narrow) 140.dp else 64.dp, bottom = if (portrait) barHeight + 8.dp + shutterBlock + transportH.dp else 72.dp + transportH.dp, end = if (portrait) 0.dp else 104.dp)
                .heightIn(max = com.openir.core.HudLayout.MAX_CARD_DP.dp).fillMaxHeight().clickable { state.nextPalette() }) { // tap the colour bar to cycle palettes
                // Card height is bounded by the free space between the top controls and bottom bar; only the gradient flexes,
                // so the Max / Min pills (measured first) can never be pushed out of the card.
                Column(Modifier.fillMaxHeight().padding(horizontal = 8.dp, vertical = com.openir.core.HudLayout.CARD_PAD_DP.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    SpanEndpointPill(state, hud, maxEnd = true)
                    Box(Modifier.weight(1f).heightIn(min = com.openir.core.HudLayout.MIN_GRADIENT_DP.dp).padding(vertical = com.openir.core.HudLayout.GAP_DP.dp).width(16.dp).background(paletteBrush(s.palette, s.invertPalette, vertical = true), RoundedCornerShape(2.dp)))
                    SpanEndpointPill(state, hud, maxEnd = false)
                }
            }
        }
    }
}

/**
 * Max (top) / Min (bottom) readout of the colour bar, styled as a draggable control: tap opens the span dialog, a vertical
 * drag moves just this bound (engaging the manual span lock when it starts in Auto). Auto shows a muted outline and a
 * "⇅" cue; Lock Span shows the accent border / tint with ▲ (Max) or ▼ (Min).
 */
@Composable
private fun SpanEndpointPill(state: OpenIrState, hud: HudController, maxEnd: Boolean) {
    val s = state.settings
    val locked = state.spanLockActive
    val accent = MaterialTheme.colorScheme.primary
    val shape = RoundedCornerShape(8.dp)
    val barPx = with(androidx.compose.ui.platform.LocalDensity.current) { 200.dp.toPx() } // the gradient's height: one bar = one span
    val drag = androidx.compose.foundation.gestures.rememberDraggableState { dy ->
        val span = state.currentSpanBounds().let { it.maxC - it.minC }
        state.dragSpanEndpoint(maxEnd, -dy / barPx * span) // screen y grows downwards, temperature upwards
    }
    val cue = com.openir.core.spanEndpointCue(locked, maxEnd)
    Row(
        Modifier.heightIn(min = com.openir.core.HudLayout.ENDPOINT_PILL_DP.dp).widthIn(min = 84.dp) // wide enough for "-20.0°C" / "212.0°F" without wrapping
            .background(if (locked) accent.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.06f), shape)
            .border(if (locked) 1.5.dp else 1.dp, if (locked) accent else MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), shape)
            .clickable { state.spanDialog = true }
            .draggable(drag, androidx.compose.foundation.gestures.Orientation.Vertical,
                onDragStarted = { hud.lock() }, onDragStopped = { hud.unlock() })
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Text(cue, fontSize = 11.sp, color = if (locked) accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
        Spacer(Modifier.size(4.dp))
        Text(if (state.baselineActive) com.openir.core.BaselineDelta.signed(s.unit, if (maxEnd) state.baselineHalfC.toDouble() else -state.baselineHalfC.toDouble(), s.decimals)
            else s.unit.format(state.celsius(if (maxEnd) state.spanHi else state.spanLo), s.decimals), fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
    }
}

/** Marks the Spot / Line buttons: adjacent, and kept on the same row in portrait (see [com.openir.core.HudLayout.chunkKeepingPairs]). */
private enum class Segment { NONE, START, END }

private class Action(val label: String, val selected: Boolean, val enabled: Boolean, val onLongClick: (() -> Unit)? = null, val segment: Segment = Segment.NONE, val danger: Boolean = false, val onClick: () -> Unit)

@Composable
private fun PaletteMenu(state: OpenIrState, hud: HudController) {
    var open by remember { mutableStateOf(false) }
    DisposableEffect(open) { if (open) hud.lock(); onDispose { if (open) hud.unlock() } }
    val s = state.settings
    Box {
        Row(Modifier.heightIn(min = 44.dp).clickable { open = true }.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(width = 36.dp, height = 14.dp).background(paletteBrush(s.palette, s.invertPalette), RoundedCornerShape(2.dp)))
            Spacer(Modifier.size(8.dp))
            Text(s.palette.label, fontSize = 14.sp, maxLines = 1)
        }
        // Grouped (Thermal / Scientific), capped in height so it scrolls on short landscape phone screens. A star marks the palettes
        // the palette-cycle hotkey (P) steps through; stars are edited in Settings, so the HUD stays uncluttered.
        DropdownMenu(open, { open = false }, modifier = Modifier.heightIn(max = 360.dp)) {
            val favorites = s.paletteFavorites
            PaletteGroup.entries.forEach { group ->
                Text(group.label.uppercase(), Modifier.padding(start = 12.dp, top = 8.dp, bottom = 2.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Palette.inGroup(group).forEach { p ->
                    val brush = remember(p, s.invertPalette) { paletteBrush(p, s.invertPalette) }
                    DropdownMenuItem(
                        text = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(width = 64.dp, height = 14.dp).background(brush, RoundedCornerShape(2.dp)))
                                Spacer(Modifier.size(10.dp)); Text(p.label)
                                if (p in favorites) { Spacer(Modifier.size(8.dp)); Text("★", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary) }
                            }
                        },
                        onClick = { s.palette = p; state.render(); open = false },
                    )
                }
            }
        }
    }
}

@Composable
fun Toast(text: String?, modifier: Modifier = Modifier) {
    if (text == null) return
    Surface(modifier, shape = RoundedCornerShape(4.dp), color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface, shadowElevation = 6.dp) {
        Text(text, Modifier.padding(horizontal = 18.dp, vertical = 10.dp).widthIn(max = 520.dp), fontSize = 14.sp)
    }
}

@Composable
private fun StatusChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 32.dp).background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(2.dp))
            .clickable(onClick = onClick).padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant) }
}

/** Top-bar surface-finish button; opens the 4-preset picker for the global/default view. */
@Composable
private fun SurfaceChip(state: OpenIrState, hud: HudController) {
    val e = state.settings.environment.emissivity
    StatusChip("Surface: " + (SurfaceFinish.match(e)?.short ?: "ε" + formatFixed(e, 2)), false) { state.surfacePicker = SurfaceTarget.GLOBAL }
}

/** Compact "ALARM > 60.0°C" pill; pulses in the isotherm colour while a pixel crosses the threshold. Tap opens Settings. */
@Composable
private fun IsothermPill(state: OpenIrState, onOpen: () -> Unit) {
    val s = state.settings
    val hit = state.isothermCount > 0
    val pulse = androidx.compose.animation.core.rememberInfiniteTransition()
    val alpha by pulse.animateFloat(
        1f, if (hit) 0.45f else 1f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(600), androidx.compose.animation.core.RepeatMode.Reverse),
    )
    val color = Color(s.isothermColor.argb)
    Box(
        Modifier.padding(top = 4.dp).heightIn(min = 32.dp)
            .background(if (hit) color.copy(alpha = alpha) else MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(2.dp))
            .clickable(onClick = onOpen).padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(com.openir.core.Isotherm.pillText(s.isothermMode, s.isothermThresholdC, s.unit), fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1,
            color = if (hit) Color.Black else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
