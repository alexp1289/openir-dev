package com.openir.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openir.device.CameraStatus
import com.openir.diag.OpenIrLogger
import kotlinx.coroutines.delay

/** One diagnostic-HUD button: pure data so the layout rules are unit-testable. */
internal data class DiagnosticHudAction(val id: String, val label: String, val selected: Boolean, val enabled: Boolean)

/** Ids of every control the diagnostic HUD may show; nothing else (palette, measurements, settings, ...) appears while logging. */
internal val DiagnosticHudIds = listOf("subject", "nuc", "gain", "stop")

internal fun diagnosticHudActions(subjectActive: Boolean, subjectNumber: Int, gainHigh: Boolean, manualShutter: Boolean, gainSwitching: Boolean): List<DiagnosticHudAction> = listOf(
    DiagnosticHudAction("subject", if (subjectActive) "End Subject #$subjectNumber" else "Start Subject", subjectActive, true),
    DiagnosticHudAction("nuc", "NUC", false, manualShutter),
    DiagnosticHudAction("gain", if (gainHigh) "High Gain" else "Low Gain", false, gainSwitching),
    DiagnosticHudAction("stop", "Stop & Export Log", false, true),
)

/** Seconds each gain step lasts before the next switch (120 s; see GainSequence). */
internal const val GAIN_SETTLE_SECONDS = com.openir.diag.GainSequence.STEP_SECONDS

/** Whole seconds left (120 → 0, rounded up) of the post-gain-switch window, or null when no switch happened. Pure for unit tests. */
internal fun gainCountdownSeconds(switchedAtMs: Long?, nowMs: Long): Int? {
    if (switchedAtMs == null) return null
    val remainingMs = GAIN_SETTLE_SECONDS * 1000L - (nowMs - switchedAtMs).coerceAtLeast(0)
    return if (remainingMs <= 0) 0 else ((remainingMs + 999) / 1000).toInt()
}

/**
 * Minimal HUD shown ONLY while a manual diagnostic log capture is recording. Read-only/safe: Subject marks only write log entries;
 * NUC and gain use the same capability-gated camera commands as the regular HUD; Stop ends the capture and opens the Describe a Log screen.
 */
@Composable
fun DiagnosticHud(state: OpenIrState, hud: HudController, onOpenSettings: () -> Unit) {
    val status by state.camera.status.collectAsState()
    val capture by OpenIrLogger.captureState.collectAsState()
    var now by remember { mutableStateOf(OpenIrLogger.clock()) }
    LaunchedEffect(capture.active) { while (capture.active) { now = OpenIrLogger.clock(); delay(250) } }
    val caps = status.profile?.capabilities
    val actions = diagnosticHudActions(state.subjectActive, state.subjectNumber, state.settings.gainHigh, caps?.manualShutter == true, caps?.gainSwitching == true)
    val red = Color(0xFFE53935)
    val green = Color(0xFF2E7D32)

    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(10.dp)) {
        val narrow = maxWidth < 480.dp
        HudPill(hud, Modifier.align(Alignment.TopStart)) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(9.dp).background(red, CircleShape)); Spacer(Modifier.size(8.dp))
                    Text("LOGGING · ${formatElapsed((now - capture.startedAtMs).coerceAtLeast(0))}", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = red, maxLines = 1)
                }
                (status as? CameraStatus.Live)?.let { Text(it.profile.displayName, fontSize = 12.sp, maxLines = 1) }
                state.gainStepsVersion // read so the stacked rows recompose when steps change
                (if (state.subjectActive) state.gainSteps.rows(now) else emptyList()).forEach { r ->
                    Text(r.text, fontWeight = FontWeight.Bold, fontSize = 13.sp,
                        color = if (r.done) green else androidx.compose.material3.MaterialTheme.colorScheme.tertiary, maxLines = 1)
                }
                if (state.subjectActive) state.gainSteps.nextHint(now)?.let { Text(it, fontSize = 12.sp, maxLines = 1) }
                if (state.nucActive) Text("NUC shutter…", fontSize = 12.sp, color = androidx.compose.material3.MaterialTheme.colorScheme.secondary)
            }
        }
        // Bottom bar: one row of four on wide screens, a 2x2 grid on narrow portrait phones, so nothing clips.
        val rows = if (narrow) actions.chunked(2) else listOf(actions)
        HudPill(hud, Modifier.align(Alignment.BottomCenter).widthIn(max = 720.dp).fillMaxWidth()) {
            Column(Modifier.padding(4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                rows.forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        row.forEach { a ->
                            val tint = when (a.id) { "subject" -> if (a.selected) red else green; "stop" -> red; else -> null }
                            HudButton(a.label, Modifier.weight(1f).then(if (tint != null) Modifier.background(tint.copy(alpha = 0.85f), androidx.compose.foundation.shape.RoundedCornerShape(2.dp)) else Modifier),
                                selected = a.selected && tint == null, enabled = a.enabled, compact = true, fontSize = 13.sp) {
                                when (a.id) {
                                    "subject" -> state.tapSubject()
                                    "nuc" -> state.triggerShutter()
                                    "gain" -> state.setGain(!state.settings.gainHigh)
                                    "stop" -> state.endLogAndDescribe() // straight to the Describe a Log screen
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
