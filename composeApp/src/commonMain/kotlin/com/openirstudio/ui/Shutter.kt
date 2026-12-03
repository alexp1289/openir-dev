package com.openirstudio.ui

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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val RecRed = Color(0xFFE53935)

/** Mm:ss for the recording timer. */
fun formatElapsed(ms: Long): String {
    val t = ms / 1000
    return "${(t / 60).toString().padStart(2, '0')}:${(t % 60).toString().padStart(2, '0')}"
}

/** Compact rectangular Photo | Video toggle (4 dp corners). Locked while recording. */
@Composable
fun ModeToggle(video: Boolean, locked: Boolean, vertical: Boolean, onChange: (Boolean) -> Unit) {
    val items = listOf("Photo" to false, "Video" to true)
    val cell: @Composable (String, Boolean) -> Unit = { label, isVideo ->
        val sel = video == isVideo
        val fg = if (sel) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface.copy(alpha = if (locked) 0.4f else 1f)
        Box(
            Modifier.width(64.dp).height(40.dp).background(if (sel) MaterialTheme.colorScheme.primary.copy(alpha = if (locked) 0.6f else 1f) else Color.Transparent, RoundedCornerShape(2.dp))
                .clickable(enabled = !locked && !sel) { onChange(isVideo) },
            contentAlignment = Alignment.Center,
        ) { Text(label, color = fg, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1) }
    }
    if (vertical) Column(Modifier.padding(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) { items.forEach { (l, v) -> cell(l, v) } }
    else Row(Modifier.padding(2.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) { items.forEach { (l, v) -> cell(l, v) } }
}

/**
 * Camera-style shutter: outer ring + inner shape. Photo = solid disc; Video idle = red dot;
 * Video recording = the dot morphs into a rounded red stop square.
 */
@Composable
fun ShutterButton(video: Boolean, recording: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val morph by animateFloatAsState(if (recording) 1f else 0f, tween(180))
    val ringColor = MaterialTheme.colorScheme.onSurface
    val inner by animateColorAsState(if (video) RecRed else ringColor, tween(150))
    Canvas(modifier.size(76.dp).clickable(onClick = onClick)) {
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
fun ShutterCluster(state: StudioState, hud: HudController, portrait: Boolean, onSnap: () -> Unit, onRecord: () -> Unit, modifier: Modifier = Modifier) {
    val s = state.settings
    val canVideo = state.services.videoEncoder != null
    val video = s.captureVideo && canVideo
    val recording = state.recording != null
    val click = { if (video) onRecord() else onSnap() }
    val timer: @Composable () -> Unit = {
        if (recording) Text(
            formatElapsed(state.recordElapsedMs), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.background(RecRed, RoundedCornerShape(4.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
    if (portrait) {
        Box(modifier.fillMaxWidth()) {
            Box(Modifier.align(Alignment.CenterStart)) { if (canVideo) HudPill(hud) { ModeToggle(video, recording, false) { s.captureVideo = it } } }
            Box(Modifier.align(Alignment.Center)) { HudPill(hud) { ShutterButton(video, recording, click, Modifier.padding(4.dp)) } }
            Box(Modifier.align(Alignment.CenterEnd)) { timer() }
        }
    } else {
        HudPill(hud, modifier) {
            Column(Modifier.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (canVideo) ModeToggle(video, recording, true) { s.captureVideo = it }
                ShutterButton(video, recording, click)
                if (recording) timer()
            }
        }
    }
}
