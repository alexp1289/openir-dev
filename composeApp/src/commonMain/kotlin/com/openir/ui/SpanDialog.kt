package com.openir.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openir.core.SpanBounds
import com.openir.core.TempUnit

/** Compact "Set Temperature Span" dialog: exact Min / Max in the active display unit. */
@Composable
fun SpanDialog(state: OpenIrState, hud: HudController) {
    if (!state.spanDialog) return
    DisposableEffect(Unit) { hud.lock(); onDispose { hud.unlock() } }
    val unit = state.settings.unit
    val dec = state.settings.decimals
    val cur = remember { state.currentSpanBounds() }
    var min by remember { mutableStateOf(cur.minText(unit, dec)) }
    var max by remember { mutableStateOf(cur.maxText(unit, dec)) }
    val bounds = SpanBounds.parse(unit, min, max)
    val spread = if (unit == TempUnit.FAHRENHEIT) "1 °F" else if (unit == TempUnit.KELVIN) "0.5 K" else "0.5 °C"
    fun close() { state.spanDialog = false }
    AlertDialog(
        onDismissRequest = ::close,
        shape = RoundedCornerShape(4.dp),
        title = { Text("Set Temperature Span") },
        text = {
            Column {
                Row {
                    OutlinedTextField(min, { min = it }, Modifier.weight(1f).padding(end = 4.dp), label = { Text("Min (${unit.symbol})") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    OutlinedTextField(max, { max = it }, Modifier.weight(1f).padding(start = 4.dp), label = { Text("Max (${unit.symbol})") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                }
                if (bounds == null) Text("Enter numbers with Max at least $spread above Min.", Modifier.fillMaxWidth().padding(top = 6.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton({ bounds?.let { if (state.applyManualSpan(it)) close() } }, enabled = bounds != null) { Text("Apply") } },
        dismissButton = {
            Row {
                TextButton({ state.toggleSpanLockOff(); close() }) { Text("Auto Range") }
                TextButton(::close) { Text("Cancel") }
            }
        },
    )
}
