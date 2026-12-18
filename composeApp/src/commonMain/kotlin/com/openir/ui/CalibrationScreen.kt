package com.openir.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openir.core.Calibration
import com.openir.core.Environment
import com.openir.core.formatFixed

private fun String.toTemp(): Double? = trim().replace(',', '.').toDoubleOrNull()

@Composable
private fun H(title: String) = Text(title, Modifier.padding(top = 18.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)

@Composable
private fun Note(text: String) = Text(text, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 6.dp))

@Composable
private fun SquareButton(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.heightIn(min = 48.dp).background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(2.dp))
            .clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, fontSize = 13.sp, textAlign = TextAlign.Center, color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant) }
}

@Composable
private fun ValueSlider(label: String, value: Double, range: ClosedFloatingPointRange<Double>, shown: String, step: Double, onChange: (Double) -> Unit) {
    Column(Modifier.padding(vertical = 2.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), fontSize = 14.sp)
            TextButton({ onChange((value - step).coerceIn(range)) }, shape = RoundedCornerShape(2.dp)) { Text("−") }
            Text(shown, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.heightIn(min = 20.dp))
            TextButton({ onChange((value + step).coerceIn(range)) }, shape = RoundedCornerShape(2.dp)) { Text("+") }
        }
        Slider(value.toFloat().coerceIn(range.start.toFloat(), range.endInclusive.toFloat()), { onChange(it.toDouble()) }, valueRange = range.start.toFloat()..range.endInclusive.toFloat())
    }
}

/** Full-screen emissivity / environment / calibration page (rectangular, like Settings). */
@Composable
fun CalibrationScreen(state: OpenIrState, hud: HudController, onClose: () -> Unit) {
    DisposableEffect(Unit) { hud.lock(); onDispose { hud.unlock() } }
    val s = state.settings
    val frame = state.frame
    Surface(Modifier.fillMaxSize(), shape = RoundedCornerShape(0.dp), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) { // header paints edge-to-edge; content below applies its own insets
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Calibration & Emissivity", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleLarge, maxLines = 1)
                if (!state.services.capabilities.systemBack) TextButton({ s.flush(); onClose() }, shape = RoundedCornerShape(2.dp)) { Text("✕ Close") }
            }
            HorizontalDivider()
            Column(Modifier.weight(1f).fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
                // ---- Emissivity -------------------------------------------------------------------------------
                H("Emissivity")
                Note("Material of the surface you are measuring. Same presets as the Surface button on the main screen. Factory default is 0.95 (Matte / Skin).")
                val presets = com.openir.core.SurfaceFinish.presets
                presets.chunked(2).forEach { row ->
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        row.forEach { (name, e) ->
                            SquareButton("$name\n${formatFixed(e, 2)}", kotlin.math.abs(s.emissivity - e) < 0.005, Modifier.weight(1f).fillMaxHeight()) { s.emissivity = e }
                        }
                    }
                }
                ValueSlider("Custom emissivity", s.emissivity, 0.01..1.0, formatFixed(s.emissivity, 2), 0.01) { s.emissivity = (kotlin.math.round(it * 100) / 100.0) }

                // ---- Environment ------------------------------------------------------------------------------
                H("Environment")
                Note("Reflected ambient, distance, and humidity refine the reading for low-emissivity or distant targets. Defaults (22 °C, 1 m, 50 %) apply no correction.")
                ValueSlider("Reflected ambient", s.reflectedC, -20.0..120.0, s.unit.format(s.reflectedC, 0), 1.0) { s.reflectedC = kotlin.math.round(it) }
                ValueSlider("Distance", s.distanceM, 0.1..30.0, formatFixed(s.distanceM, 1) + " m", 0.1) { s.distanceM = kotlin.math.round(it * 10) / 10.0 }
                ValueSlider("Humidity", s.humidityPct, 0.0..100.0, formatFixed(s.humidityPct, 0) + " %", 1.0) { s.humidityPct = kotlin.math.round(it) }
                TextButton({ s.resetEnvironment() }, shape = RoundedCornerShape(2.dp)) { Text("Reset Emissivity & Environment") }

                // ---- Calibration ------------------------------------------------------------------------------
                H("User Calibration")
                if (frame == null) {
                    Note("Waiting for the first frame…")
                } else {
                    val id = frame.profile.id; val gain = frame.gain
                    val cal = s.calibration(id, gain)
                    Note("Applies to ${frame.profile.displayName} · ${gain.label} only:  T = slope × T_factory + offset.  Factory default: slope 1.000, offset 0.0 °C.")
                    Text("Current: slope ${formatFixed(cal.slope, 4)}, offset ${formatFixed(cal.offsetC, 2)} °C" + if (cal.isDefault) "  (factory)" else "  (custom)", fontSize = 14.sp)
                    LiveReading(state)
                    ManualOffset(cal) { s.setCalibration(id, gain, it) }
                    Wizard(state) { s.setCalibration(id, gain, it) }
                    OutlinedButton({ s.setCalibration(id, gain, Calibration()); state.toast = "Calibration reset to factory defaults" }, shape = RoundedCornerShape(2.dp), modifier = Modifier.padding(top = 10.dp)) { Text("Reset to Factory Defaults") }
                }
                HorizontalDivider(Modifier.padding(top = 16.dp))
                Note("A CAL badge is shown on the live view whenever a non-default correction is active. Export or import all of this from Settings → Calibration & Profile (.json).")
            }
        }
    }
}

@Composable
private fun LiveReading(state: OpenIrState) {
    val raw = state.spotRaw()
    val s = state.settings
    if (raw == null) return
    val where = if (s.userSpotX >= 0) "S1" else "center"
    Text("Live $where reading: ${s.unit.format(state.uncalibratedCelsius(raw), 2)} factory → ${s.unit.format(state.celsius(raw), 2)} calibrated", fontSize = 13.sp, modifier = Modifier.padding(vertical = 4.dp))
}

@Composable
private fun ManualOffset(cal: Calibration, onSet: (Calibration) -> Unit) {
    var text by remember(cal.offsetC) { mutableStateOf(formatFixed(cal.offsetC, 2)) }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(text, { text = it }, label = { Text("Offset (°C)") }, singleLine = true, modifier = Modifier.weight(1f),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), shape = RoundedCornerShape(2.dp))
        Button({ text.toTemp()?.let { onSet(cal.copy(offsetC = it.coerceIn(-50.0, 50.0))) } }, shape = RoundedCornerShape(2.dp)) { Text("Set") }
    }
}

@Composable
private fun Wizard(state: OpenIrState, onApply: (Calibration) -> Unit) {
    var twoPoint by remember { mutableStateOf(false) }
    var ref by remember { mutableStateOf("") }
    var firstMeasured by remember { mutableStateOf<Double?>(null) }
    var firstRef by remember { mutableStateOf<Double?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    fun reset() { ref = ""; firstMeasured = null; firstRef = null; message = null }

    H("Calibration Wizard")
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        SquareButton("1-Point (Offset)", !twoPoint, Modifier.weight(1f).fillMaxHeight()) { twoPoint = false; reset() }
        SquareButton("2-Point (Slope + Offset)", twoPoint, Modifier.weight(1f).fillMaxHeight()) { twoPoint = true; reset() }
    }
    val step2 = twoPoint && firstMeasured != null
    Note(
        if (!twoPoint) "Aim the center (or your S1 spot) at a surface of known temperature, such as an ice-water bath (0 °C) or a reference blackbody. Enter its true temperature, let the reading settle, then capture."
        else if (!step2) "Step 1 of 2: aim at the first reference (e.g. ice-water bath, 0 °C), enter its true temperature and capture."
        else "Step 2 of 2: aim at a second reference at least 2 °C away (e.g. 37 °C or boiling water), enter its true temperature and capture.",
    )
    OutlinedTextField(ref, { ref = it }, label = { Text("Reference temperature (°C)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), shape = RoundedCornerShape(2.dp))
    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({
            val r = ref.toTemp(); val raw = state.spotRaw()
            if (r == null || raw == null) { message = "Enter a valid reference temperature first."; return@Button }
            val m = state.uncalibratedCelsius(raw)
            if (!twoPoint) {
                val frame = state.frame ?: return@Button
                val current = state.settings.calibration(frame.profile.id, frame.gain)
                val cal = Calibration.fromOnePoint(m, r, current.slope)
                onApply(cal)
                reset(); message = "Calibration applied: offset ${formatFixed(cal.offsetC, 2)} °C"
            } else if (firstMeasured == null) {
                firstMeasured = m; firstRef = r; ref = ""; message = "Point 1 captured (${formatFixed(m, 2)} °C read as ${formatFixed(r, 2)} °C)"
            } else {
                val cal = Calibration.fromTwoPoints(firstMeasured!!, firstRef!!, m, r)
                if (cal == null) message = "Points are too close together (need ≥ 2 °C apart and a sensible slope). Try a different second reference."
                else { onApply(cal); reset(); message = "Calibration applied: slope ${formatFixed(cal.slope, 4)}, offset ${formatFixed(cal.offsetC, 2)} °C" }
            }
        }, shape = RoundedCornerShape(2.dp)) { Text(if (!twoPoint) "Capture & Apply" else if (!step2) "Capture Point 1" else "Capture Point 2 & Apply") }
        TextButton({ reset() }, shape = RoundedCornerShape(2.dp)) { Text("Cancel") }
    }
    message?.let { Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.secondary, modifier = Modifier.padding(top = 6.dp)) }
}
