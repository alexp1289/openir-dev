package com.openir.ui

/** One 90 s gain step shown on the Diagnostic HUD. */
internal data class GainStep(val high: Boolean, val startedAtMs: Long) {
    val label: String get() = if (high) "High Gain" else "Low Gain"
}

/** HUD row for one step: the text and whether its 90 s countdown has completed (checkmark). Pure for unit tests. */
internal data class GainStepRow(val text: String, val done: Boolean)

/**
 * Ordered gain steps (High -> Low -> High ...) of the active subject. Only the newest step counts down; earlier ones are complete
 * once a later step exists or their 90 s elapsed. Display-only bookkeeping: it never sends a camera command itself.
 */
internal class GainStepLog {
    var steps: List<GainStep> = emptyList(); private set
    /** Set when the run was stopped early: the rows freeze at that moment and the unfinished step reads "stopped" instead of counting down. */
    private var stoppedAtMs: Long? = null

    /** Starts a fresh sequence with a single step (subject start, or a gain toggle outside a subject). */
    fun begin(high: Boolean, nowMs: Long) { steps = listOf(GainStep(high, nowMs)); stoppedAtMs = null }
    /** Marks the run as stopped at [nowMs] (aborted sequence); the finished steps keep their checkmarks. */
    fun stop(nowMs: Long) { if (steps.isNotEmpty()) stoppedAtMs = nowMs }
    /** Appends the next step when the gain actually changed. */
    fun switchTo(high: Boolean, nowMs: Long) { if (steps.lastOrNull()?.high != high) steps = steps + GainStep(high, nowMs) }
    fun clear() { steps = emptyList(); stoppedAtMs = null }

    fun rows(nowMs: Long): List<GainStepRow> = steps.map { s ->
        val stopped = stoppedAtMs
        val left = gainCountdownSeconds(s.startedAtMs, stopped ?: nowMs) ?: 0
        if (left > 0) GainStepRow(if (stopped != null) "${s.label} · stopped" else "${s.label} · ${left}s", false) else GainStepRow("${s.label} · 0s ✓", true)
    }

    /** Guidance under the stacked rows: what the plan (High, Low, High, Low) asks for next, or that it is complete. Null while the current step still counts down. */
    fun nextHint(nowMs: Long): String? {
        val last = steps.lastOrNull() ?: return null
        if ((gainCountdownSeconds(last.startedAtMs, nowMs) ?: 0) > 0) return null
        val plan = com.openir.diag.GainSequence.PLAN
        return if (steps.size >= plan.size) "All ${plan.size} steps done · tap Subject to end"
        else "Next: ${if (plan[steps.size]) "High Gain" else "Low Gain"} (step ${steps.size + 1} of ${plan.size})"
    }
}
