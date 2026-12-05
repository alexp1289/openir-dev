package com.openir.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openir.core.SurfaceFinish
import com.openir.core.formatFixed

/** Plain-English surface finish picker: global (top bar) or S1-only (tap the spot's temperature pill). */
@Composable
fun SurfacePickerDialog(state: OpenIrState, hud: HudController) {
    val target = state.surfacePicker ?: return
    DisposableEffect(Unit) { hud.lock(); onDispose { hud.unlock() } }
    val spot = target == SurfaceTarget.SPOT
    val current = if (spot) state.spotEmissivity else state.settings.environment.emissivity
    fun set(e: Double) { if (spot) state.customSpotEmissivity = e else state.settings.emissivity = e }
    AlertDialog(
        onDismissRequest = { state.surfacePicker = null },
        shape = RoundedCornerShape(4.dp),
        title = { Text(if (spot) "Surface finish · S1" else "Surface finish") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SurfaceFinish.entries.forEach { f ->
                    val sel = SurfaceFinish.match(current) == f
                    Column(
                        Modifier.fillMaxWidth().padding(bottom = 6.dp)
                            .background(if (sel) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(2.dp))
                            .clickable { set(f.emissivity); state.surfacePicker = null }.padding(10.dp),
                    ) {
                        Text("${f.label} (${formatFixed(f.emissivity, 2)})", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Text(f.subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                val custom = SurfaceFinish.match(current) == null
                Column(
                    Modifier.fillMaxWidth().padding(bottom = 6.dp)
                        .background(if (custom) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(2.dp))
                        .clickable { if (!custom) set(SurfaceFinish.customSeed(current)) }.padding(10.dp),
                ) {
                    Text("Custom (${formatFixed(current, 2)})", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text("Any emissivity from 0.01 to 1.00 using the slider below", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Slider(current.toFloat(), { set(kotlin.math.round(it * 100) / 100.0) }, valueRange = 0.01f..1f)
            }
        },
        confirmButton = { TextButton({ state.surfacePicker = null }) { Text("Done") } },
    )
}
