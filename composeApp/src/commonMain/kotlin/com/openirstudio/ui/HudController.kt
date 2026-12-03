package com.openirstudio.ui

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
    private var locks by mutableIntStateOf(0)

    fun wake() { lastActivity = TimeSource.Monotonic.markNow(); visible = true }
    fun lock() { locks++; wake() }
    fun unlock() { if (locks > 0) locks--; wake() }

    /** Re-evaluates visibility; call periodically with the configured timeout (null = never hide). */
    fun tick(timeoutSeconds: Int?) {
        visible = timeoutSeconds == null || locks > 0 || lastActivity.elapsedNow().inWholeMilliseconds < timeoutSeconds * 1000L
    }
}
