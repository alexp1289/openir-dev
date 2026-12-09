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
import com.openir.diag.GainSequenceRunner
import com.openir.diag.OpenIrLogger
import kotlinx.coroutines.delay

/** One diagnostic-HUD button: pure data so the layout rules are unit-testable. */
internal data class DiagnosticHudAction(val id: String, val label: String, val selected: Boolean, val enabled: Boolean)

/** Ids of every control the diagnostic HUD may show; nothing else (palette, measurements, settings, ...) appears while logging. */
internal val DiagnosticHudIds = listOf("subject", "nuc", "gain", "stop")

internal fun diagnosticHudActions(
    subjectActive: Boolean, subjectNumber: Int, gainHigh: Boolean, manualShutter: Boolean, gainSwitching: Boolean,
    sequence: SequenceHud = SequenceHud.Idle,
): List<DiagnosticHudAction> = listOf(
    DiagnosticHudAction("subject", subjectButtonLabel(subjectActive, subjectNumber, sequence), subjectActive, true),
    DiagnosticHudAction("nuc", "NUC", false, manualShutter),
    // While the automatic sequence runs it owns the gain: a manual toggle would break the High, Low, High, Low plan.
    DiagnosticHudAction("gain", if (gainHigh) "High Gain" else "Low Gain", false, gainSwitching && !sequence.running),
    DiagnosticHudAction("stop", "Stop & Export Log", false, true),
)

/**
 * Display snapshot of the automatic 4-step subject sequence for the Diagnostic HUD. Pure data so labels and banners are unit-testable.
 * [stepLabel] is the current step's gain ("High Gain" / "Low Gain"); [switching] is true from a gain command until the first frame
 * carrying the new gain arrives (the camera's switch freeze).
 */
internal data class SequenceHud(
    val phase: GainSequenceRunner.Phase = GainSequenceRunner.Phase.IDLE,
    val step: Int = 0, val total: Int = 0, val stepLabel: String = "", val secondsLeft: Int = 0,
    val abortArmed: Boolean = false, val switching: Boolean = false,
) {
    val running: Boolean get() = phase == GainSequenceRunner.Phase.RUNNING
    companion object { val Idle = SequenceHud() }
}

/** Label of the Subject button. Idle after a finished subject already names the next one, so it doubles as the "ready" cue. */
internal fun subjectButtonLabel(subjectActive: Boolean, subjectNumber: Int, seq: SequenceHud): String = when {
    seq.running && seq.abortArmed -> "Tap again to stop Subject #$subjectNumber"
    seq.running -> "Subject #$subjectNumber · Step ${seq.step}/${seq.total} · ${seq.secondsLeft}s"
    subjectActive -> "End Subject #$subjectNumber"
    subjectNumber > 0 -> "Start Subject #${subjectNumber + 1}"
    else -> "Start Subject"
}

/** Persistent status-pill banner shown once a subject sequence has finished, so it is obvious when the next subject may start. */
internal data class SequenceBanner(val title: String, val detail: String, val ok: Boolean)

internal fun sequenceBanner(subjectNumber: Int, seq: SequenceHud): SequenceBanner? = when (seq.phase) {
    GainSequenceRunner.Phase.COMPLETE -> SequenceBanner("Subject #$subjectNumber COMPLETE ✓", "All ${seq.total} steps done · ready for Subject #${subjectNumber + 1}", true)
    GainSequenceRunner.Phase.ABORTED -> SequenceBanner("Subject #$subjectNumber STOPPED at step ${seq.step}/${seq.total}", "Partial data logged · ready for Subject #${subjectNumber + 1}", false)
    else -> null
}

/** Seconds each gain step lasts before the next switch (90 s; see GainSequence). */
internal const val GAIN_SETTLE_SECONDS = com.openir.diag.GainSequence.STEP_SECONDS

/** Whole seconds left (90 → 0, rounded up) of the post-gain-switch window, or null when no switch happened. Pure for unit tests. */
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
    val seq = state.sequenceHud(now)
    val actions = diagnosticHudActions(state.subjectActive, state.subjectNumber, state.settings.gainHigh, caps?.manualShutter == true, caps?.gainSwitching == true, seq)
    val banner = sequenceBanner(state.subjectNumber, seq)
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
                // Demo Mode output is simulated: say so on screen for the whole capture (the log lines carry the same tag).
                if (status.profile?.isSimulated == true) Text("DEMO · simulated data (UI / timing test only)", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = androidx.compose.material3.MaterialTheme.colorScheme.tertiary, maxLines = 1)
                state.gainStepsVersion // read so the stacked rows recompose when steps change
                // Step rows stay up after the sequence finishes (all checkmarks) until the next subject starts.
                (if (state.subjectActive || banner != null) state.gainSteps.rows(now) else emptyList()).forEach { r ->
                    Text(r.text, fontWeight = FontWeight.Bold, fontSize = 13.sp,
                        color = if (r.done) green else androidx.compose.material3.MaterialTheme.colorScheme.tertiary, maxLines = 1)
                }
                if (seq.running && seq.switching) Text("Switching gain… settling", fontSize = 12.sp, color = androidx.compose.material3.MaterialTheme.colorScheme.secondary, maxLines = 1)
                if (state.subjectActive && !seq.running) state.gainSteps.nextHint(now)?.let { Text(it, fontSize = 12.sp, maxLines = 1) }
                banner?.let { b ->
                    Text(b.title, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = if (b.ok) green else androidx.compose.material3.MaterialTheme.colorScheme.tertiary, maxLines = 1)
                    Text(b.detail, fontSize = 12.sp, maxLines = 1)
                }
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
                                    "subject" -> state.tapSubject() // while a sequence runs: first tap arms the stop, second confirms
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
