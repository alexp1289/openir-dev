package com.openir.diag

/**
 * Logging-only Start / End Subject marker for manual log captures: brackets the time window around each target so a captured log
 * can be read per subject. It only writes `OpenIrLogger` entries; it never talks to a camera and changes no setting.
 * Pure logic with an injected clock; taps closer together than [debounceMs] are ignored.
 */
class SubjectMarker(private val nowMs: () -> Long = { OpenIrLogger.clock() }, private val debounceMs: Long = DEBOUNCE_MS) {
    var number = 0; private set
    var active = false; private set
    /** True while the source is Demo Mode: START / END lines then carry [SimulatedData.TAG]. Set by the caller before each tap / close. */
    var simulated = false
    private var startedAt = 0L
    private var lastTapAt = Long.MIN_VALUE

    /** Result of a tap: false when it was swallowed by the debounce. */
    fun tap(frameSerial: Long?, gainMode: String?, tag: String = TAG, scene: String? = null): Boolean {
        val now = nowMs()
        if (lastTapAt != Long.MIN_VALUE && now - lastTapAt < debounceMs) return false
        lastTapAt = now
        if (active) end(now, frameSerial, gainMode, tag, autoClosed = false, scene)
        else start(now, frameSerial, gainMode, tag, scene)
        return true
    }

    /** True when a tap right now would be swallowed by the debounce (lets callers skip their own side effects for it). */
    fun isDebounced(): Boolean = lastTapAt != Long.MIN_VALUE && nowMs() - lastTapAt < debounceMs

    /** Starts the next subject; a still-open one is closed first with `autoClosed=true`. */
    fun start(frameSerial: Long?, gainMode: String?, tag: String = TAG, scene: String? = null) {
        val now = nowMs(); lastTapAt = now
        start(now, frameSerial, gainMode, tag, scene)
    }

    private fun start(now: Long, frameSerial: Long?, gainMode: String?, tag: String, scene: String?) {
        if (active) end(now, frameSerial, gainMode, tag, autoClosed = true, scene)
        number++; active = true; startedAt = now
        OpenIrLogger.i(tag, "Subject #$number START at ${Instants.iso(now)} (UTC)${SimulatedData.note(simulated)}${scene?.let { " $it" } ?: ""}", LogMeta.of(frameSerial = frameSerial, gainMode = gainMode))
    }

    /** Ends the open subject (no-op when none). Used when the capture stops or the camera goes away. */
    fun close(frameSerial: Long?, gainMode: String?, tag: String = TAG, autoClosed: Boolean = true, scene: String? = null) {
        if (active) end(nowMs(), frameSerial, gainMode, tag, autoClosed, scene)
    }

    /** Forgets everything (a new capture starts numbering at #1 again). */
    fun reset() { number = 0; active = false; lastTapAt = Long.MIN_VALUE }

    private fun end(now: Long, frameSerial: Long?, gainMode: String?, tag: String, autoClosed: Boolean, scene: String?) {
        OpenIrLogger.i(tag, "Subject #$number END elapsed=${now - startedAt} ms autoClosed=$autoClosed${SimulatedData.note(simulated)}${scene?.let { " $it" } ?: ""}; during it: ${eventCounts(startedAt)}", LogMeta.of(frameSerial = frameSerial, gainMode = gainMode))
        active = false
    }

    /** Counts of the notable events logged since [sinceMs] (read from the ring buffer), so each subject carries its own tally. */
    private fun eventCounts(sinceMs: Long): String {
        val e = OpenIrLogger.snapshot().filter { it.epochMs >= sinceMs }
        fun n(prefix: String) = e.count { it.message.startsWith(prefix) }
        return "stalls=${n("Frame-counter stall")} gainCommands=${n("Gain command:")} gainTransitions=${n("Gain transition")} nucHolds=${n("NUC hold started")} outOfRangeEpisodes=${n("Reading outside")} warnings=${e.count { it.level >= LogLevel.WARN }}"
    }

    companion object {
        const val TAG = "Subject"
        const val DEBOUNCE_MS = 400L
    }
}

internal object Instants {
    fun iso(epochMs: Long): String = kotlinx.datetime.Instant.fromEpochMilliseconds(epochMs).toString()
}
