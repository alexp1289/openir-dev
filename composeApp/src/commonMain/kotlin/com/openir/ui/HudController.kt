package com.openir.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.time.TimeSource

/**
 * Idle auto-hide for the edge HUD. Any pointer movement/click/touch calls [wake]. While a pill is hovered,
 * a slider is dragged or a menu/dialog is open ([lock]), the countdown is paused.
 */
class HudController {
    private var lastActivity = TimeSource.Monotonic.markNow()
    var visible by mutableStateOf(true); private set

    /** Height (dp, measured from the safe-area bottom) the drawn HUD currently occupies at the bottom edge; published by [Hud]. */
    var hudBottomDp by mutableStateOf(0f)
    /** Bottom space (dp) the Picture-in-Picture window must leave free right now: the HUD when shown, the Show Controls pill in Clean View, else none. */
    var pipClearanceDp by mutableStateOf(0f)
    private var locks by mutableIntStateOf(0)

    /** True when the most recent press arrived while the HUD was idle-hidden: that press only wakes the HUD. */
    var pressWokeHud = false; private set

    /** Called for every press (touch / mouse click) before child handlers see it. */
    fun onPress() { pressWokeHud = !visible; wake() }

    fun wake() { lastActivity = TimeSource.Monotonic.markNow(); visible = true }
    fun lock() { locks++; wake() }
    fun unlock() { if (locks > 0) locks--; wake() }

    /** Re-evaluates visibility; call periodically with the configured timeout (null = never hide). */
    fun tick(timeoutSeconds: Int?) {
        visible = timeoutSeconds == null || locks > 0 || lastActivity.elapsedNow().inWholeMilliseconds < timeoutSeconds * 1000L
    }
}

/**
 * Effective idle timeout for the HUD: while a manual diagnostic log capture is running the Diagnostic HUD never auto-hides
 * (null = keep visible); otherwise the user's configured timeout applies unchanged. Pure UI policy: no camera commands.
 */
fun effectiveHudTimeout(configuredSeconds: Int?, diagnosticCaptureActive: Boolean): Int? =
    if (diagnosticCaptureActive) null else configuredSeconds

/**
 * Whether the Standard HUD's bottom bar offers **End Log**: only while a log session is running and it was started on the Standard HUD
 * (the Diagnostic HUD has its own Stop control and is never given this one). Tapping it runs [OpenIrState.endLogAndDescribe],
 * the only End Log control outside the Diagnostic HUD (it opens the Describe a Log screen).
 */
fun standardHudShowsStopLog(logActive: Boolean, sessionHudMode: HudMode?): Boolean =
    logActive && sessionHudMode != HudMode.DIAGNOSTIC

/**
 * Whether the edge HUD is drawn. While a manual diagnostic log capture is active the Diagnostic HUD stays up regardless of the idle timer
 * and Clean View (its Subject / Stop controls and the sequence status must never be hidden mid-run); split-screen still shows the image only.
 */
fun diagnosticHudShown(hudVisible: Boolean, cleanView: Boolean, multiWindow: Boolean, diagnosticCaptureActive: Boolean): Boolean =
    !multiWindow && (diagnosticCaptureActive || (hudVisible && !cleanView))
