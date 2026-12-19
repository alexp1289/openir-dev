package com.openir.ui

/** Which HUD a log session uses. Pure selection only: choosing a mode never starts, stops, or changes logging. */
enum class HudMode(val id: String, val label: String) {
    STANDARD("standard", "Standard HUD"),
    DIAGNOSTIC("diagnostic", "Diagnostic HUD");

    companion object {
        fun fromId(id: String?): HudMode = entries.firstOrNull { it.id == id } ?: STANDARD
    }
}

/** One of the two mutually exclusive toggles on the Debug Logs screen. */
internal data class HudToggle(val mode: HudMode, val on: Boolean, val enabled: Boolean)

/** Helper note shown while the toggles are locked. */
internal const val HUD_LOCKED_NOTE = "Locked while a log is recording. End the log to switch HUDs."

/** Helper note shown while the toggles are free. */
internal const val HUD_FREE_NOTE = "Applies to the next log you start. Only one HUD can be on at a time."

/** Toggle states for [selected]: exactly one is on, and both are disabled while [logActive]. */
internal fun hudToggles(selected: HudMode, logActive: Boolean): List<HudToggle> =
    HudMode.entries.map { HudToggle(it, it == selected, !logActive) }

/**
 * Result of tapping a toggle: the new selection, or [current] when the change is refused (log active).
 * Turning one on always turns the other off; tapping the one already on keeps it on (never both off).
 */
internal fun selectHudMode(current: HudMode, requested: HudMode, logActive: Boolean): HudMode =
    if (logActive) current else requested

/** Header lines written at the top of a log file: a machine-readable `hud_mode=` marker plus a human-readable line. */
internal fun hudModeHeaderLines(mode: HudMode): List<String> =
    listOf("hud_mode=${mode.id}", "HUD mode: ${mode.label}")
