package com.openir.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openir.core.PlaybackTransport
import com.openir.core.durationMs
import com.openir.core.isSequence
import com.openir.core.playbackClock
import com.openir.platform.StoredFile
import kotlinx.coroutines.launch

/** Height (dp) the transport bar takes at the bottom of the HUD; the dock maths of the other panels adds it so nothing overlaps. 0 when not in playback. */
fun playbackBarHeightDp(state: OpenIrState): Int = state.playback?.let { if (it.source.isSequence) 104 else 52 } ?: 0

/**
 * Transport bar, composed only while a file is open (so the live HUD gains no permanent control). A snapshot shows just its name and Close;
 * a sequence adds the scrubber, step / play / speed. Lives inside the HUD fade layer: it hides with everything else, and the idle timer is
 * paused while the scrubber is dragged.
 */
@Composable
fun PlaybackBar(state: OpenIrState, hud: HudController, modifier: Modifier = Modifier) {
    val pb = state.playback ?: return
    val src = pb.source
    HudPill(hud, modifier.widthIn(max = 720.dp).fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
            if (src.isSequence) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(src.name, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Text("  ${playbackClock(src.timeMs(pb.index))} / ${playbackClock(src.durationMs)} · ${pb.index + 1}/${src.frameCount}", fontSize = 12.sp)
                }
                Slider(
                    value = pb.index.toFloat(), onValueChange = { hud.lock(); pb.seek(it.toInt()) }, onValueChangeFinished = { hud.unlock() },
                    valueRange = 0f..(src.frameCount - 1).toFloat(), modifier = Modifier.fillMaxWidth().heightIn(max = 28.dp),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                    HudButton("|◀", Modifier.weight(1f), compact = true) { pb.restart() }
                    HudButton("◀", Modifier.weight(1f), compact = true) { pb.step(-1) }
                    HudButton(if (pb.playing) "Pause" else "Play", Modifier.weight(1.4f), selected = pb.playing, compact = true) { pb.toggle() }
                    HudButton("▶", Modifier.weight(1f), compact = true) { pb.step(1) }
                    HudButton(PlaybackTransport.label(pb.speed), Modifier.weight(1f), compact = true) { pb.cycleSpeed() }
                    HudButton("Close", Modifier.weight(1.2f), compact = true) { state.exitPlayback() }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(src.name, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    HudButton("Close", compact = true) { state.exitPlayback() }
                }
            }
        }
    }
}

/** Picker for saved `.oir` / `.oirs` files, opened from Settings → Capture & Media or by long-pressing Files on the HUD. */
@Composable
fun PlaybackFilesDialog(state: OpenIrState, hud: HudController) {
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) { hud.lock(); onDispose { hud.unlock() } }
    var files by remember { mutableStateOf<List<StoredFile>?>(null) }
    var enabled by remember { mutableStateOf(false) }
    LaunchedEffect(state.filesVersion) { files = state.services.storage.listRadiometric(state.settings.photoFolder) }
    fun dismiss() { state.playbackPicker = false }
    AlertDialog(
        onDismissRequest = ::dismiss,
        shape = RoundedCornerShape(4.dp),
        title = { Text("Play back a saved capture") },
        text = {
            val list = files
            when {
                list == null -> Text("Looking for .oir / .oirs files…", fontSize = 13.sp)
                list.isEmpty() -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val s = state.settings
                    val saving = enabled || (s.saveRawSidecar && s.recordRadiometric)
                    Text(
                        if (saving) "Nothing to play back yet. Saving for playback is on, so take a photo or record a video, then come back and open it here."
                        else "Nothing to play back yet. Photos and videos can only be played back if “saving for playback” was on when you took them. Turn it on, then take a photo or record a video.",
                        fontSize = 13.sp,
                    )
                    if (!saving) TextButton({ s.saveRawSidecar = true; s.recordRadiometric = true; enabled = true; state.toast = "Saving for playback is on. New photos and videos will be playable." }, shape = RoundedCornerShape(2.dp)) {
                        Text("Turn on saving for playback")
                    }
                    if (!saving) Text("This keeps the full temperature data with each new photo and video so you can measure them later. You can change it any time in Settings → Capture & Media. Only new captures are affected; video playback files are large.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                else -> Column {
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(list, key = { it.id }) { f ->
                            Column(Modifier.fillMaxWidth().clickable { dismiss(); scope.launch { state.openPlayback(f) } }.padding(vertical = 8.dp)) {
                                Text(f.name, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text((if (f.extension.equals("oirs", true)) "Video (.oirs)" else "Photo (.oir)") + " · " + humanSize(f.sizeBytes), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    // Only one of the two save options is on: say which capture type is not being saved, with a one-tap fix.
                    val s = state.settings
                    val missing = listOfNotNull(if (!s.saveRawSidecar) "photos" else null, if (!s.recordRadiometric) "videos" else null)
                    if (missing.isNotEmpty()) {
                        Text("New ${missing.joinToString(" and ")} are not being saved for playback.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                        TextButton({ s.saveRawSidecar = true; s.recordRadiometric = true; state.toast = "Saving for playback is on. New photos and videos will be playable." }, shape = RoundedCornerShape(2.dp)) {
                            Text("Turn on saving for playback")
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(::dismiss, shape = RoundedCornerShape(2.dp)) { Text("Cancel") } },
    )
}

private fun humanSize(b: Long): String = when {
    b >= 1L shl 20 -> "${b * 10 / (1L shl 20) / 10.0} MB"
    b >= 1L shl 10 -> "${b / 1024} KB"
    else -> "$b B"
}
