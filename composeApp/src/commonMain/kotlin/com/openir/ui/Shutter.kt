package com.openir.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import com.openir.device.CameraStatus
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val RecRed = Color(0xFFE53935)
private val PhotoBlue = Color(0xFF2196F3)

/** Mm:ss for the recording timer. */
fun formatElapsed(ms: Long): String {
    val t = ms / 1000
    return "${(t / 60).toString().padStart(2, '0')}:${(t % 60).toString().padStart(2, '0')}"
}

/** One rectangular mode button (Photo or Video, 4 dp corners). Highlighted when active; inert while recording. */
@Composable
fun ModeButton(label: String, selected: Boolean, locked: Boolean, onClick: () -> Unit) {
    val fg = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface.copy(alpha = if (locked) 0.4f else 1f)
    Box(
        Modifier.width(64.dp).height(40.dp)
            .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = if (locked) 0.6f else 1f) else Color.Transparent, RoundedCornerShape(4.dp))
            .clickable(enabled = !locked && !selected, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = fg, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1) }
}

/**
 * Camera-style shutter: outer ring + inner shape. Photo = solid blue disc; Video idle = red dot;
 * Video recording = the dot morphs into a rounded red stop square.
 */
@Composable
fun ShutterButton(video: Boolean, recording: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val morph by animateFloatAsState(if (recording) 1f else 0f, tween(180))
    val ringColor = MaterialTheme.colorScheme.onSurface
    val inner by animateColorAsState(if (video) RecRed else PhotoBlue, tween(150))
    Canvas(modifier.size(76.dp).alpha(if (enabled) 1f else 0.35f).clickable(enabled = enabled, onClick = onClick)) {
        val d = size.minDimension
        val c = Offset(d / 2f, d / 2f)
        drawCircle(ringColor, radius = d / 2f - 3.dp.toPx(), center = c, style = Stroke(4.dp.toPx()))
        val disc = d * 0.34f                        // radius of the idle inner disc
        val half = disc + (d * 0.20f - disc) * morph // half-side of the stop square (smaller than the disc)
        val corner = disc + (6.dp.toPx() - disc) * morph
        drawRoundRect(inner, Offset(c.x - half, c.y - half), Size(half * 2, half * 2), CornerRadius(corner))
    }
}

/** Shutter + mode toggle + timer. Portrait: one centred row under the viewport. Landscape: a vertical right-hand rail. */
@Composable
fun ShutterCluster(state: OpenIrState, hud: HudController, portrait: Boolean, onSnap: () -> Unit, onRecord: () -> Unit, modifier: Modifier = Modifier) {
    val s = state.settings
    val canVideo = state.services.videoEncoder != null && state.playback == null // a file under review can be photographed, not recorded
    val video = s.captureVideo && canVideo
    val recording = state.recording != null
    // No camera and Demo Mode off (or no frame yet): nothing to capture, so grey the shutter out.
    // Never lock the button while a recording is running, so it can always be stopped.
    val status by state.camera.status.collectAsState()
    val noSource = ((status is CameraStatus.Idle && state.playback == null) || state.frame == null) && !recording
    val click = { if (video) onRecord() else onSnap() }
    val timer: @Composable () -> Unit = {
        if (recording) Text(
            formatElapsed(state.recordElapsedMs), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.background(RecRed, RoundedCornerShape(4.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
    val photoBtn: @Composable () -> Unit = { HudPill(hud) { Box(Modifier.padding(2.dp)) { ModeButton("Photo", !video, recording) { s.captureVideo = false } } } }
    val videoBtn: @Composable () -> Unit = { HudPill(hud) { Box(Modifier.padding(2.dp)) { ModeButton("Video", video, recording) { s.captureVideo = true } } } }
    val shutter: @Composable () -> Unit = { HudPill(hud) { ShutterButton(video, recording, click, Modifier.padding(4.dp), enabled = !noSource) } }
    if (portrait) {
        // [ Photo ]  ( Shutter )  [ Video ] -- shutter dead-centre, mode buttons mirrored either side.
        Box(modifier.fillMaxWidth()) {
            Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (canVideo) photoBtn()
                shutter()
                if (canVideo) videoBtn()
            }
            Box(Modifier.align(Alignment.CenterEnd)) { timer() }
        }
    } else {
        // Photo / ( Shutter ) / Video stacked top-to-bottom around the centred shutter.
        Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (canVideo) photoBtn()
            shutter()
            if (canVideo) videoBtn()
            if (recording) timer()
        }
    }
}
