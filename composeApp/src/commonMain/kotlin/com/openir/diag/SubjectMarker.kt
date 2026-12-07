package com.openir.diag

/**
 * Logging-only Start / End Subject marker for manual log captures: brackets the time window around each target so a captured log
 * can be read per subject. It only writes `OpenIrLogger` entries; it never talks to a camera and changes no setting.
 * Pure logic with an injected clock; taps closer together than [debounceMs] are ignored.
 */
class SubjectMarker(private val nowMs: () -> Long = { OpenIrLogger.clock() }, private val debounceMs: Long = DEBOUNCE_MS) {
    var number = 0; private set
    var active = false; private set
    private var startedAt = 0L
    private var lastTapAt = Long.MIN_VALUE

    /** Result of a tap: false when it was swallowed by the debounce. */
    fun tap(frameSerial: Long?, gainMode: String?, tag: String = TAG): Boolean {
        val now = nowMs()
        if (lastTapAt != Long.MIN_VALUE && now - lastTapAt < debounceMs) return false
        lastTapAt = now
        if (active) end(now, frameSerial, gainMode, tag, autoClosed = false)
        else start(now, frameSerial, gainMode, tag)
        return true
    }

    /** Starts the next subject; a still-open one is closed first with `autoClosed=true`. */
    fun start(frameSerial: Long?, gainMode: String?, tag: String = TAG) {
        val now = nowMs(); lastTapAt = now
        start(now, frameSerial, gainMode, tag)
    }

    private fun start(now: Long, frameSerial: Long?, gainMode: String?, tag: String) {
        if (active) end(now, frameSerial, gainMode, tag, autoClosed = true)
        number++; active = true; startedAt = now
        OpenIrLogger.i(tag, "Subject #$number START at ${Instants.iso(now)} (UTC)", LogMeta.of(frameSerial = frameSerial, gainMode = gainMode))
    }

    /** Ends the open subject (no-op when none). Used when the capture stops or the camera goes away. */
    fun close(frameSerial: Long?, gainMode: String?, tag: String = TAG, autoClosed: Boolean = true) {
        if (active) end(nowMs(), frameSerial, gainMode, tag, autoClosed)
    }

    /** Forgets everything (a new capture starts numbering at #1 again). */
    fun reset() { number = 0; active = false; lastTapAt = Long.MIN_VALUE }

    private fun end(now: Long, frameSerial: Long?, gainMode: String?, tag: String, autoClosed: Boolean) {
        OpenIrLogger.i(tag, "Subject #$number END elapsed=${now - startedAt} ms autoClosed=$autoClosed", LogMeta.of(frameSerial = frameSerial, gainMode = gainMode))
        active = false
    }

    companion object {
        const val TAG = "Subject"
        const val DEBOUNCE_MS = 400L
    }
}

internal object Instants {
    fun iso(epochMs: Long): String = kotlinx.datetime.Instant.fromEpochMilliseconds(epochMs).toString()
}
