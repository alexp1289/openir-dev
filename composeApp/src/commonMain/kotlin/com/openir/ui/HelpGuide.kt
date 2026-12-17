package com.openir.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private class HelpTopic(val title: String, val body: String, val tip: String)

private val topics = listOf(
    HelpTopic(
        "Shutter & Photo / Video toggle",
        "The round button is your shutter, just like on a phone camera. The small Photo | Video switch next to it chooses what the shutter does: Photo snaps a still thermal picture, Video records a thermal movie. While a video is recording the switch is locked, the red dot turns into a stop square, and a little timer counts up.",
        "Use Photo to capture a moment you want to keep or share. Use Video when something changes over time, like a circuit board warming up.",
    ),
    HelpTopic(
        "Lock Span (Freeze Colors)",
        "Normally the camera automatically adjusts its colors to fit the hottest and coldest things in view. If something super hot, like a soldering iron, enters the frame, everything else suddenly changes color. Tap Lock Span to freeze the color scale so temperatures stay consistent while you look around.",
        "Turn it on when you want to compare several things with the same colors. Tap it again to go back to automatic.",
    ),
    HelpTopic(
        "NUC (Refresh Image)",
        "Thermal sensors slowly build up grain or faint lines as they warm up. Tap NUC to briefly click the camera's tiny internal shutter and refresh the picture so it looks crisp and reads accurately again. The picture freezes for about half a second while it happens.",
        "Use it when the image looks grainy, streaky or blotchy, or after moving from a cold place to a warm one.",
    ),
    HelpTopic(
        "High Gain / Low Gain (Temperature Range)",
        "High Gain gives you maximum detail for everyday temperatures, like checking walls, pets or circuit boards. Switch to Low Gain if you are looking at extreme heat, like engines, exhausts or ovens, so the sensor doesn't max out.",
        "Start with High Gain. If hot things look washed out or stuck at the top of the scale, try Low Gain.",
    ),
    HelpTopic(
        "Calibration & Emissivity (Surface Type)",
        "Different surfaces radiate heat differently. Matte surfaces, like electrical tape or skin, read accurately right away, while shiny bare metal reflects heat around it like a mirror. Open Settings → Calibrate to pick your surface type, or to fine-tune temperature accuracy against something whose temperature you already know. A small CAL badge appears on screen while you're using a custom setting.",
        "Use it when measuring shiny metal, or when a reading looks off compared with a thermometer. For tape, paint and skin you can usually leave it alone.",
    ),
    HelpTopic(
        "How to Pick a Surface Finish",
        "• Matte (0.95) works for 90% of checks, including finding hot shorts on circuit boards.\n• For exact degrees on Shiny / Mirror metal, either tap the spot's temperature tag to switch it to Shiny / Mirror, or put a small piece of black electrical tape on the metal and measure the tape on Matte.",
        "Tap the Surface button in the top bar to change the whole view, or tap S1's temperature tag to change just that spot.",
    ),
    HelpTopic(
        "3D View & Camera Overlay",
        "3D View turns heat into a 3D terrain map where hot spots rise up like peaks; drag to look around and pinch to zoom. Camera Overlay (Settings → Camera overlay) blends your phone's or webcam's regular camera outline on top of the thermal view so you can easily recognize objects in the dark or up close.",
        "Use 3D View to spot the single hottest point at a glance. Use Camera Overlay when you can't tell what you're looking at in the thermal picture.",
    ),
    HelpTopic(
        "Denoising (Smooth Picture)",
        "Smooths out static snow or grain on stationary objects by averaging a few frames together. You'll find it in Settings → Image quality. It's off by default so the picture stays instant.",
        "Leave it off while moving around quickly, and turn it on when holding still on a tiny target.",
    ),
    HelpTopic(
        "Spot Markers & Color Bar",
        "Tap or drag the S1 crosshair anywhere on screen to measure an exact spot's temperature (press and hold to remove it). Tap the side color bar to switch between color styles, like Ironbow or White Hot. The hottest and coldest points are marked for you automatically.",
        "Use S1 when you care about one specific place, such as a single chip. Try different color styles if details are hard to see.",
    ),
    HelpTopic(
        "Play Back & Measure a Saved Capture",
        "Playback lets you look back at a photo or video you saved earlier and measure it, with no camera connected. Hover over anything, add spots, draw a box or a line, change colors, switch units: it all works on the saved capture just like live.\n\nFirst, turn on saving for playback. It is off by default, so nothing is saved for playback until you do. It keeps the full temperature data with each new photo and video. Video playback files are large, so they use more storage than the video alone.\n• Quickest way: open Settings → Capture & Media → Open a saved capture for playback, then tap \"Turn on saving for playback\".\n• Or switch on both options yourself in Settings → Capture & Media: \"Also save raw 16-bit sidecar\" (photos) and \"Also save synchronized radiometric stream\" (videos).\n\nThen capture something:\n• Photo: set the switch next to the round shutter to Photo and tap the shutter.\n• Video: set the switch to Video, tap the shutter to start and tap it again to stop. (No Video switch means video recording isn't available on this device.)\n\nThen play it back:\n1. Settings → Capture & Media → Open a saved capture for playback, or press and hold Files on the main screen.\n2. Pick a capture. A video shows Play / Pause, frame step, a slider to scrub and a speed button (0.25x to 4x). On desktop, Space plays or pauses and the left / right arrows step.\n3. Measure as normal. The live camera is paused while a capture is open.\n4. Tap Close, press Esc or use Back to return to live.\n\nFor the curious: photos save as .oir files and videos as .oirs files, next to your normal photos and videos.",
        "Turn saving on before you capture, because it only applies to new photos and videos. Open captures from your computer's SSD or your phone's internal storage; SD cards and other slower storage can stutter.",
    ),
)

/** Subtitle of the "Controls & Help Guide" row on the main Settings page. */
internal fun helpGuideSummary() = "${topics.size} guides · Tap to learn what controls do"

/** Settings → Controls & Help Guide: beginner-friendly, collapsible explanations of every control. */
@Composable
internal fun HelpGuideScreen(state: OpenIrState, hud: HudController) {
    SubPage(state, hud, "Controls & Help Guide", { state.screen = Screen.SETTINGS }) {
        Text("New here? Tap any card to learn what a control does and when to use it.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 6.dp))
        topics.forEach { HelpCard(it) }
    }
}

@Composable
private fun HelpCard(t: HelpTopic) {
    var open by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxWidth().padding(bottom = 6.dp), shape = RoundedCornerShape(4.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column {
            Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 12.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(t.title, Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text(if (open) "▾" else "▸", fontSize = 16.sp, color = MaterialTheme.colorScheme.primary)
            }
            AnimatedVisibility(open) {
                Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
                    Text(t.body, fontSize = 14.sp, lineHeight = 20.sp)
                    Column(Modifier.padding(top = 8.dp).fillMaxWidth().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), RoundedCornerShape(2.dp)).padding(10.dp)) {
                        Text("When to use it", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        Text(t.tip, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
                    }
                }
            }
        }
    }
}
