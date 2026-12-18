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
        "Shutter & Photo / Video Toggle",
        "The round button is your shutter, just like on a phone camera. The small Photo | Video switch next to it chooses what the shutter does: Photo snaps a still thermal picture, Video records a thermal movie. While a video is recording the switch is locked, the red dot turns into a stop square, and a little timer counts up.",
        "Use Photo to capture a moment you want to keep or share. Use Video when something changes over time, like a circuit board warming up.",
    ),
    HelpTopic(
        "Lock Span (Freeze Colors)",
        "Normally the camera automatically adjusts its colors to fit the hottest and coldest things in view. If something super hot, like a soldering iron, enters the frame, everything else suddenly changes color. Tap Lock Span to freeze the color scale so temperatures stay consistent while you look around.",
        "Turn it on when you want to compare several things with the same colors. Tap it again to go back to automatic. Press and hold Lock Span to type an exact lowest and highest temperature for the color scale.",
    ),
    HelpTopic(
        "ΔT Baseline (What Changed Since Now)",
        "Tap ΔT Baseline (or press B) to remember how things look right now. The colors then show how much each spot has changed since that moment: warmer than before toward the hot end of the color bar, cooler toward the cold end, and no change in the middle. It is great for seeing what a circuit, battery, or motor heats up while it runs.",
        "The color bar shows the change (for example +2.0° to -2.0°) instead of absolute temperatures, but spots, boxes, CSV, and saved photos still measure the real temperature. Tap ΔT Baseline or press B again to go back to normal. It also clears if you rotate or mirror the picture, change camera, or open a saved capture.",
    ),
    HelpTopic(
        "NUC (Refresh Image)",
        "Thermal sensors slowly build up grain or faint lines as they warm up. Tap NUC to briefly click the camera's tiny internal shutter and refresh the picture so it looks crisp and reads accurately again. The picture freezes for about half a second while it happens.",
        "Use it when the image looks grainy, streaky, or blotchy, or after moving from a cold place to a warm one.",
    ),
    HelpTopic(
        "High Gain / Low Gain (Temperature Range)",
        "High Gain gives you maximum detail for everyday temperatures, like checking walls, pets, or circuit boards. Switch to Low Gain if you are looking at extreme heat, like engines, exhausts, or ovens, so the sensor doesn't max out.",
        "Start with High Gain. If hot things look washed out or stuck at the top of the scale, try Low Gain.",
    ),
    HelpTopic(
        "Calibration & Emissivity (Surface Type)",
        "Different surfaces radiate heat differently. Matte surfaces, like electrical tape or skin, read accurately right away, while shiny bare metal reflects heat around it like a mirror. Open Settings → Calibration & Profile → Calibrate to pick your surface type, or to fine-tune temperature accuracy against something whose temperature you already know. A small CAL badge appears on screen while you're using a custom setting.",
        "Use it when measuring shiny metal, or when a reading looks off compared with a thermometer. For tape, paint, and skin, you can usually leave it alone.",
    ),
    HelpTopic(
        "How to Pick a Surface Finish",
        "• Matte (0.95) works for 90% of checks, including finding hot shorts on circuit boards.\n• For exact degrees on Shiny / Mirror metal, either tap the spot's temperature tag to switch it to Shiny / Mirror, or put a small piece of black electrical tape on the metal and measure the tape on Matte.",
        "Tap the Surface button in the top bar to change the whole view, or tap S1's temperature tag to change just that spot.",
    ),
    HelpTopic(
        "3D View & Picture-in-Picture Camera",
        "3D View turns heat into a 3D terrain map where hot spots rise up like peaks; drag to look around and pinch to zoom. Picture-in-Picture Camera (Settings → HUD & Overlays → Picture-in-Picture camera) shows your phone's rear camera or a webcam in a small window in the lower-left corner. The PiP button next to Invert at the top of the screen turns it on and off without opening Settings, and it always matches the Settings switch. The window grows to fit your screen and stays clear of the controls, so you can easily recognize objects in the dark or up close.",
        "Use 3D View to spot the single hottest point at a glance. Use Picture-in-Picture Camera when you can't tell what you're looking at in the thermal picture.",
    ),
    HelpTopic(
        "Denoising (Smooth Picture)",
        "Smooths out static snow or grain on stationary objects by averaging a few frames together. You'll find it in Settings → Display & GPU. It's off by default so the picture stays instant.",
        "Leave it off while moving around quickly, and turn it on when holding still on a tiny target.",
    ),
    HelpTopic(
        "Spots, Boxes & the Color Bar",
        "Tap Spot in the bottom bar to turn on spot meters. It lights up while it is on, and tapping it again turns it off and clears your spots. Then tap the image to place a spot meter (up to 5). Drag a spot to move it, tap it or press and hold to remove it. Drag across empty image to draw a box that shows the lowest, highest, and average temperature inside it. Clear All removes every spot, box, and line while leaving Spot on. The hottest and coldest points can also be marked automatically, whether or not Spot is on (Settings → HUD & Overlays).\n\nThe color bar on the right shows which color means which temperature. Tap the bar to switch color styles, like Ironbow or White Hot. Tap the top or bottom temperature on the bar to type exact limits, or drag it up and down to move that limit (this also locks the span).",
        "Use spots when you care about one specific place, such as a single chip. Try different color styles if details are hard to see.",
    ),
    HelpTopic(
        "Line Profile (Temperature Along a Line)",
        "A line profile graphs the temperature along any line you draw, handy for checking how heat spreads along a wire, trace, or pipe. Tap Line in the bottom bar, next to Spot, so it lights up. Then drag across the image. A graph appears at the bottom-left. Touch or hover over the graph or line to read the temperature at that point, and tap the graph readout to switch its bottom axis between pixels and percent. Tap away from the line to remove it.",
        "Use it to compare many points at once instead of placing lots of spots. Tap Spot instead of Line to place spots again, and tap the lit button to turn measuring off.",
    ),
    HelpTopic(
        "Histogram (How Much Is How Hot)",
        "The histogram is a small chart of how many pixels are at each temperature. A tall bar means a lot of the picture is at that temperature, and a lone bar far to the right is a small hot area. Markers show your color limits and any highlight or alarm temperatures. Turn it on in Settings → HUD & Overlays → Live histogram. Tap the chart to switch between linear and log (log makes small hot areas easier to see).",
        "Look at it when the image looks washed out—it shows whether the scene has one big temperature or several.",
    ),
    HelpTopic(
        "Highlight Hot or Cold Areas (Isotherm)",
        "This paints every pixel above (or below) a temperature you choose in a bright color, so anything past your limit jumps out. Turn it on in Settings → HUD & Overlays → Highlight pixels crossing a temperature, pick Above or Below, set the temperature with the + and − buttons, and choose a color. An ALARM pill appears on the main screen while something crosses the line; tap it to adjust.",
        "Great for finding anything hotter than a safe limit, like a part over 60°C.",
    ),
    HelpTopic(
        "Temperature Alarms",
        "Alarms warn you when something gets too hot or too cold. In Settings → HUD & Overlays, turn on the High alarm, the Low alarm, or both, and set each limit. A banner shows while the hottest or coldest point in view is past a limit. Audible alert adds a beep.",
        "Use the High alarm to watch something that might overheat while you do other work.",
    ),
    HelpTopic(
        "Temperature Difference (S1, S2 and ΔT)",
        "ΔT means the temperature difference between two places. Turn on Second spot S2 with ΔT readout in Settings → HUD & Overlays, then tap the image to place S1 and tap again to place S2. The difference appears in the top-left box. With S2 on, the app uses this simple two-spot mode instead of the 5-spot mode.",
        "Use it to compare a part against a known-good reference, like one chip against its neighbor.",
    ),
    HelpTopic(
        "Log CSV (Temperature Over Time)",
        "Log CSV saves the center, hottest, and coldest temperature to a spreadsheet file (CSV) as time passes—a tiny alternative to video. Tap Log CSV in the bottom bar to start and tap it again to stop. Choose how often it saves in Settings → Capture & Media. The file is saved in the CSV folder inside your save folder and opens in any spreadsheet app.",
        "Use it to see how a part warms up over minutes or hours, then make a chart in your spreadsheet.",
    ),
    HelpTopic(
        "Demo Mode (Try It Without a Camera)",
        "Demo Mode shows simulated heat so you can try every feature without a camera. It is on automatically when no camera is plugged in, and it switches to your real camera as soon as you plug one in. You can turn it off or on in Settings → Demo Mode, or tap Try Demo Mode on the no-camera screen.",
        "Demo temperatures are made up. Never use them to judge a real device.",
    ),
    HelpTopic(
        "Rotate & Mirror",
        "If the picture is sideways or upside down, such as with a right-angle USB-C adapter, tap the Rotate chip in the top-left box to turn it 90° at a time. For mirror options, go to Settings → Display & GPU → Orientation. Spots and boxes follow the picture. The setting is saved separately for each camera.",
        "Rotate before you start recording—a video keeps one fixed orientation.",
    ),
    HelpTopic(
        "Clean View (Hide the Buttons)",
        "Hide HUD in the bottom bar hides all the buttons for a clean picture, with spot readouts left in place. Tap Show Controls at the bottom-right to bring them back. On desktop, the H key does the same. Buttons also fade by themselves after a few seconds of no touching; change how long in Settings → HUD & Overlays.",
        "Use Clean View when you want to screenshot or show the picture without buttons covering it.",
    ),
    HelpTopic(
        "Keyboard Shortcuts & Hidden Gestures",
        "Keyboard (desktop):\n• Space: take a photo\n• R: start or stop a video\n• N: refresh the image (NUC)\n• L: lock or unlock the color span\n• B: set or clear the change-since-now (ΔT baseline) view\n• P: next color style\n• H: hide or show the buttons\n• 3: 3D view\n• Esc: go back, or leave playback\n• While a saved capture is open: Space plays or pauses, and ← / → step one frame\n\nTouch or mouse:\n• Press and hold Lock Span: type exact color limits\n• Tap the color bar: next color style\n• Drag the top or bottom temperature on the color bar: move that limit\n• Press and hold Files: open a saved capture for playback\n• Tap or press and hold a spot: remove it",
        "Keyboard shortcuts only work when no text box is active.",
    ),
    HelpTopic(
        "Play Back & Measure a Saved Capture",
        "Playback lets you look back at a photo or video you saved earlier and measure it, with no camera connected. Add spots, draw a box or a line, change colors, or switch units—it all works on the saved capture just like live.\n\nSaving for playback:\n• Photos: on by default. Every photo also saves a small data file with its full temperature data.\n• Videos: off by default, because these data files are large (much bigger than the video itself). To turn it on: Settings → Capture & Media → Open a Saved Capture for Playback → Turn On Saving for Playback, or switch on \"Save data for playback with videos\" in Settings → Capture & Media.\n\nThen capture something:\n• Photo: set the switch next to the round shutter to Photo and tap the shutter.\n• Video: set the switch to Video, tap the shutter to start and tap it again to stop. (No Video switch means video recording isn't available on this device.)\n\nThen play it back:\n1. Settings → Capture & Media → Open a Saved Capture for Playback, or press and hold Files on the main screen.\n2. Pick a capture. A video shows Play / Pause, frame step, a slider to scrub, and a speed button (0.25x to 4x). On desktop, Space plays or pauses and the left / right arrows step.\n3. Measure as normal. The live camera is paused while a capture is open.\n4. Tap Close, press Esc or use Back to return to live.\n\nFor the curious: photos save as .oir files and videos as .oirs files, next to your normal photos and videos.",
        "Turn video saving on before you record, because it only applies to new videos. Open captures from your computer's SSD or your phone's internal storage—SD cards and other slower storage can stutter.",
    ),
)

/** Titles and full text of every Help card (read-only view for tests that guard coverage and wording). */
internal fun helpGuideTexts(): List<Pair<String, String>> = topics.map { it.title to (it.title + "\n" + it.body + "\n" + it.tip) }

/** Subtitle of the "Controls & Help Guide" row on the main Settings page. */
internal fun helpGuideSummary() = "${topics.size} guides · Tap to learn what controls do"

/** Settings → Controls & Help Guide: beginner-friendly, collapsible explanations of every control. */
@Composable
internal fun HelpGuideScreen(state: OpenIrState, hud: HudController) {
    SubPage(state, hud, "Controls & Help Guide", { state.screen = Screen.SETTINGS }) {
        Text("New here? Tap any card to learn what a control does and when to use it.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 6.dp))
        topics.forEach { HelpCard(it) }
        androidx.compose.material3.OutlinedButton({ state.openOnboarding() }, Modifier.padding(top = 8.dp), shape = RoundedCornerShape(4.dp)) { Text("Replay the welcome & save-folder setup") }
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
