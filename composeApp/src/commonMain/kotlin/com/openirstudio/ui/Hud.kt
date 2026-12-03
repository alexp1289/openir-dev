package com.openirstudio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.fillMaxSize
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
import com.openirstudio.core.Palette
import com.openirstudio.core.TempUnit
import com.openirstudio.device.CameraStatus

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

@Composable
fun HudButton(label: String, modifier: Modifier = Modifier, selected: Boolean = false, enabled: Boolean = true, compact: Boolean = false, onClick: () -> Unit) {
    val bg = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent
    val fg = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Box(
        modifier.heightIn(min = 44.dp).widthIn(min = 44.dp)
            .background(bg, RoundedCornerShape(2.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = if (compact) 4.dp else 14.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = if (enabled) fg else fg.copy(alpha = 0.4f), fontSize = if (compact) 13.sp else 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, textAlign = TextAlign.Center) }
}

/** Edge-docked controls. Everything here fades out after the idle timeout; markers/readouts stay on the canvas. */
@Composable
fun Hud(state: StudioState, hud: HudController, onSnap: () -> Unit, onRecord: () -> Unit, onOpenSettings: () -> Unit, onPickFolder: () -> Unit, onOpenFolder: () -> Unit) {
    val s = state.settings
    val status by state.camera.status.collectAsState()
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(10.dp)) {
        val narrow = maxWidth < 600.dp          // portrait phones: stack top containers, two-row action bar
        val portrait = maxHeight > maxWidth
        val statusBox: @Composable () -> Unit = {
            HudPill(hud) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    when (val st = status) {
                        is CameraStatus.Demo -> {
                            Text(if (st.reconnecting) "DEMO MODE · reconnecting…" else "DEMO MODE", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.tertiary, fontSize = 14.sp)
                            val p = st.profile
                            Text("No camera attached · simulated ${p.width}×${p.height} @ ${p.nativeFps} Hz", fontSize = 12.sp)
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
                    if (state.nucActive) Text("NUC shutter…", fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary)
                }
            }
        }
        val unitBox: @Composable () -> Unit = {
            HudPill(hud) {
                Row(Modifier.padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    TempUnit.entries.forEach { u -> HudButton(u.symbol, selected = s.unit == u) { s.unit = u } }
                    PaletteMenu(state, hud)
                    HudButton("Invert", selected = s.invertPalette) { s.invertPalette = !s.invertPalette; state.render() }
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

        // Bottom: full-width rectangular action bar; one row in landscape, two rows in portrait.
        var toolsOpen by remember { mutableStateOf(false) }
        val prof = status.profile
        val actions = buildList<Triple<String, Boolean, () -> Unit>> {
            add(Triple("Snap Photo", false, onSnap))
            if (state.services.videoEncoder != null) add(Triple(if (state.recording != null) "■ Stop" else "● Record", state.recording != null, onRecord))
            add(Triple(if (s.spanLocked) "Span Locked" else "Lock Span", s.spanLocked) { state.toggleSpanLock() })
            if (prof?.supportsShutter == true) add(Triple("NUC", false) { state.triggerShutter() })
            if (prof != null && prof.gainModes.size > 1) add(Triple(if (s.gainHigh) "High Gain" else "Low Gain", false) { state.setGain(!s.gainHigh) })
            add(Triple("Save Folder", false, onPickFolder))
            add(Triple("Open Folder", false, onOpenFolder))
            add(Triple("Settings", false, onOpenSettings))
            add(Triple("Tools", toolsOpen) { toolsOpen = true })
            add(Triple("Hide HUD", false) { s.cleanView = true })
        }
        // Compact phones get shorter rows so labels never clip; wider screens use two rows (or one on desktop).
        val perRow = if (maxWidth < 400.dp) 4 else 5
        val rows = if (narrow) actions.chunked(perRow) else listOf(actions)
        HudPill(hud, Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            Column(Modifier.padding(4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                rows.forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        row.forEach { (label, sel, click) ->
                            Box(Modifier.weight(1f)) {
                                HudButton(label, Modifier.fillMaxWidth(), selected = sel, compact = true, onClick = click)
                                if (label == "Tools") ToolsMenu(state, hud, toolsOpen) { toolsOpen = false }
                            }
                        }
                    }
                }
            }
        }
        // Right edge: temperature scale bar (clear of the stacked top containers on narrow screens)
        if (s.showScaleBar) {
            HudPill(hud, Modifier.align(Alignment.CenterEnd).padding(top = if (narrow) 140.dp else 64.dp, bottom = if (narrow) (rows.size * 46 + 24).dp else if (portrait) 120.dp else 72.dp).heightIn(max = 360.dp)) {
                Column(Modifier.padding(horizontal = 10.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(s.unit.format(state.celsius(state.spanHi), s.decimals), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    Box(Modifier.padding(vertical = 6.dp).size(width = 16.dp, height = 200.dp).background(paletteBrush(s.palette, s.invertPalette, vertical = true), RoundedCornerShape(2.dp)))
                    Text(s.unit.format(state.celsius(state.spanLo), s.decimals), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }
        }

    }
}

@Composable
private fun PaletteMenu(state: StudioState, hud: HudController) {
    var open by remember { mutableStateOf(false) }
    DisposableEffect(open) { if (open) hud.lock(); onDispose { if (open) hud.unlock() } }
    val s = state.settings
    Box {
        Row(Modifier.heightIn(min = 44.dp).clickable { open = true }.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(width = 36.dp, height = 14.dp).background(paletteBrush(s.palette, s.invertPalette), RoundedCornerShape(2.dp)))
            Spacer(Modifier.size(8.dp))
            Text(s.palette.label, fontSize = 14.sp, maxLines = 1)
        }
        DropdownMenu(open, { open = false }) {
            Palette.entries.forEach { p ->
                DropdownMenuItem(
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(width = 64.dp, height = 14.dp).background(paletteBrush(p, s.invertPalette), RoundedCornerShape(2.dp)))
                            Spacer(Modifier.size(10.dp)); Text(p.label)
                        }
                    },
                    onClick = { s.palette = p; state.render(); open = false },
                )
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

/** Extra views: 3D surface, visible-light camera overlay and the calibration page. */
@Composable
private fun ToolsMenu(state: StudioState, hud: HudController, open: Boolean, onDismiss: () -> Unit) {
    DisposableEffect(open) { if (open) hud.lock(); onDispose { if (open) hud.unlock() } }
    DropdownMenu(open, onDismiss) {
        DropdownMenuItem({ Text(if (state.view3d) "2D thermal view" else "3D surface view") }, { state.view3d = !state.view3d; onDismiss() })
        if (state.visible.available) DropdownMenuItem({ Text("Camera overlay…") }, { state.pipPanelOpen = true; onDismiss() })
        DropdownMenuItem({ Text("Calibration & emissivity…") }, { state.screen = Screen.CALIBRATION; onDismiss() })
    }
}
