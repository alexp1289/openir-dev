package com.openir.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.openir.core.FrameSource
import com.openir.core.PlaybackTransport

/** The file under review: a [FrameSource] plus its [PlaybackTransport], mirrored into Compose state for the transport bar. */
@Stable
class PlaybackSession(val source: FrameSource) {
    val transport = PlaybackTransport(source)
    var index by mutableStateOf(0); private set
    var playing by mutableStateOf(false); private set
    var speed by mutableStateOf(1f); private set
    /** Frame currently on screen (-1 until the first one has loaded); the pump loads whenever it differs from the transport's target. */
    internal var shownIndex = -1
    private var snapPending = true

    internal fun sync() { index = transport.index; playing = transport.playing; speed = transport.speed }

    /** True when the frame about to be shown was reached by a jump (first frame, seek, step) rather than by time passing, so auto-span smoothing restarts. */
    internal fun takeSnap(target: Int): Boolean {
        val jump = snapPending || shownIndex < 0 || target != shownIndex + 1
        snapPending = false
        return jump
    }

    fun play() { transport.play(); sync() }
    fun pause() { transport.pause(); sync() }
    fun toggle() { transport.toggle(); sync() }
    fun seek(i: Int) { transport.seek(i); sync() }
    fun step(delta: Int) { transport.step(delta); sync() }
    fun chooseSpeed(s: Float) { transport.setSpeed(s); sync() }
    fun cycleSpeed() { transport.cycleSpeed(); sync() }
    /** Back to frame 0, paused. */
    fun restart() { transport.pause(); transport.seek(0); sync() }
}
