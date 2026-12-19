package com.openir.diag

import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

enum class LogLevel(val letter: Char) { VERBOSE('V'), DEBUG('D'), INFO('I'), WARN('W'), ERROR('E') }

/**
 * One structured log event. [tag] is a component (`USB`, `CameraManager`) or a camera driver id (`thermal_master_p3`);
 * [meta] carries the structured fields (see [LogMeta]).
 */
data class LogEntry(
    val epochMs: Long,
    val level: LogLevel,
    val tag: String,
    val message: String,
    val meta: Map<String, String> = emptyMap(),
    val stackTrace: String? = null,
) {
    /** `2026-12-04 15:30:18.123 W/thermal_master_p3 [vidPid=3474:45A2 frameSerial=42]: message` (+ stack trace lines). */
    fun format(zone: TimeZone = TimeZone.currentSystemDefault()): String = buildString {
        append(DiagnosticReports.stamp(epochMs, zone, millis = true)); append(' ')
        append(level.letter); append('/'); append(tag)
        if (meta.isNotEmpty()) meta.entries.joinTo(this, " ", " [", "]") { "${it.key}=${it.value}" }
        append(": "); append(message)
        if (stackTrace != null) { append('\n'); append(stackTrace.trimEnd()) }
    }
}

/** Keys of the structured metadata attached to log entries. */
object LogMeta {
    const val VID_PID = "vidPid"
    const val FRAME_SERIAL = "frameSerial"
    const val GAIN_MODE = "gainMode"
    const val USB_ENDPOINT = "usbEndpoint"

    /** Builds a metadata map from the optional well-known fields; null fields are left out. */
    fun of(vidPid: String? = null, frameSerial: Long? = null, gainMode: String? = null, usbEndpoint: String? = null): Map<String, String> =
        buildMap {
            vidPid?.let { put(VID_PID, it) }
            frameSerial?.let { put(FRAME_SERIAL, it.toString()) }
            gainMode?.let { put(GAIN_MODE, it) }
            usbEndpoint?.let { put(USB_ENDPOINT, it) }
        }

    fun vidPid(vendorId: Int, productId: Int) = "${hex(vendorId)}:${hex(productId)}"
    private fun hex(v: Int) = (v and 0xFFFF).toString(16).uppercase().padStart(4, '0')
}

/** Which kind of report a saved file is; each kind has its own subfolder under `OpenIR/Diagnostics/Logs/`. */
enum class ReportCategory(val dir: String, val label: String) {
    MANUAL("Manual", "Manual"),
    BACKGROUND("Background", "Background"),
    CRASH("Crashes", "Crash"),
}

/**
 * A saved report. [legacy] files sit directly in the root `Logs/` folder (written before the subfolders existed); their
 * [category] is inferred from the file name. New files always live in `Logs/<category.dir>/`.
 */
data class SavedReport(val category: ReportCategory, val fileName: String, val legacy: Boolean = false) {
    /** Folder relative to the `Logs/` root; empty for legacy files. */
    val subDir: String get() = if (legacy) "" else category.dir
}

/** Where `openir-log-*.md` and `openir-crash-*.md` reports are kept. All calls may come from any thread and must not throw. */
interface ReportStore {
    /** The `OpenIR/Diagnostics/Logs/` root; the `Manual/`, `Background/`, and `Crashes/` subfolders live inside it. */
    fun describeReportLocation(): String
    /** Appends UTF-8 [text] to [fileName] in the [category] subfolder, creating the subfolder (`mkdirs`) and file when missing. */
    fun appendReport(category: ReportCategory, fileName: String, text: String): Boolean
    /** Every saved report: the three subfolders plus legacy `.md` files in the root. Any order. */
    fun listReports(): List<SavedReport>
    fun readReport(report: SavedReport): String?
    fun deleteReport(report: SavedReport): Boolean
    /** Creates `Manual/`, `Background/`, and `Crashes/` (`mkdirs`) so the logs folder always holds exactly those three. Called on init and after clearing. */
    fun prepareFolders()
    /**
     * Deletes every saved report in all subfolders, plus any stray files left in the logs root by older versions
     * (the three subfolders stay or are recreated), and returns how many files were removed.
     */
    fun clearReports(): Int
    /** Android: share sheet. Desktop: reveals the folder. Returns a message to show, or null. */
    fun shareReport(report: SavedReport, subject: String): String?
}

object DiagnosticReports {
    const val LOG_PREFIX = "openir-log-"
    const val CRASH_PREFIX = "openir-crash-"
    const val EXT = ".md"

    /** Category inferred from a legacy root-folder file name. */
    fun legacyCategory(name: String) = if (name.startsWith(CRASH_PREFIX)) ReportCategory.CRASH else ReportCategory.MANUAL

    fun isReport(name: String) = (name.startsWith(LOG_PREFIX) || name.startsWith(CRASH_PREFIX)) && name.endsWith(EXT)

    private fun p(v: Int, n: Int = 2) = v.toString().padStart(n, '0')

    /** `YYYY-MM-DD_HH-mm-ss` in [zone] (the user's local time by default). */
    fun fileStamp(epochMs: Long, zone: TimeZone = TimeZone.currentSystemDefault()): String {
        val t = Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(zone)
        return "${p(t.year, 4)}-${p(t.monthNumber)}-${p(t.dayOfMonth)}_${p(t.hour)}-${p(t.minute)}-${p(t.second)}"
    }

    /** `YYYY-MM-DD HH:mm:ss` (optionally with `.SSS`) for display. */
    fun stamp(epochMs: Long, zone: TimeZone = TimeZone.currentSystemDefault(), millis: Boolean = false): String {
        val t = Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(zone)
        return "${p(t.year, 4)}-${p(t.monthNumber)}-${p(t.dayOfMonth)} ${p(t.hour)}:${p(t.minute)}:${p(t.second)}" +
            if (millis) "." + p(t.nanosecond / 1_000_000, 3) else ""
    }

    fun logFileName(epochMs: Long, zone: TimeZone = TimeZone.currentSystemDefault()) = LOG_PREFIX + fileStamp(epochMs, zone) + EXT
    fun crashFileName(epochMs: Long, zone: TimeZone = TimeZone.currentSystemDefault()) = CRASH_PREFIX + fileStamp(epochMs, zone) + EXT

    /** Display timestamp parsed back out of a report file name (`2026-12-04 15:30:18`), or null if it does not match. */
    fun stampOfFileName(name: String): String? {
        val m = Regex("""^openir-(?:log|crash)-(\d{4}-\d{2}-\d{2})_(\d{2})-(\d{2})-(\d{2})\.md$""").matchEntire(name) ?: return null
        return "${m.groupValues[1]} ${m.groupValues[2]}:${m.groupValues[3]}:${m.groupValues[4]}"
    }

    /** First free name for a report made at [epochMs]: a clash within the same second moves to the next second. */
    fun uniqueName(existing: Collection<String>, epochMs: Long, name: (Long) -> String): String {
        var at = epochMs
        while (name(at) in existing) at += 1000
        return name(at)
    }

    private fun quote(text: String) = text.trim().lines().joinToString("\n") { "> $it".trimEnd() }

    private fun entriesBlock(entries: List<LogEntry>, zone: TimeZone) =
        "```text\n" + entries.joinToString("\n") { it.format(zone) } + (if (entries.isEmpty()) "(no events)" else "") + "\n```"

    /** `## Hardware verification` with the driver's lines in a text block; nothing at all when the driver contributed none. */
    private fun StringBuilder.hardwareSection(lines: List<String>) {
        if (lines.isEmpty()) return
        appendLine("## Hardware verification")
        appendLine("```text")
        lines.forEach { appendLine(it) }
        appendLine("```")
        appendLine()
    }

    private fun headerBlock(header: List<String>) = if (header.isEmpty()) "(none)" else header.joinToString("\n") { if (it.startsWith("- ") || it.startsWith("#") || it.isBlank()) it else "- $it" }

    /** Report for a manual `Start Log` → `End Log` capture. The user's [description] is the first thing in the file. */
    fun manualReport(description: String, capture: FrozenCapture, zone: TimeZone = TimeZone.currentSystemDefault()): String = buildString {
        appendLine("# OpenIR Diagnostic Log")
        appendLine()
        appendLine("## Description")
        appendLine(quote(description))
        appendLine()
        appendLine("## Capture")
        appendLine("- Started: ${stamp(capture.startedAtMs, zone)}")
        appendLine("- Ended: ${stamp(capture.endedAtMs, zone)}")
        appendLine("- Duration: ${(capture.endedAtMs - capture.startedAtMs) / 1000} s")
        appendLine("- Events: ${capture.entries.size}" + if (capture.droppedEvents > 0) " (${capture.droppedEvents} oldest dropped)" else "")
        appendLine()
        appendLine("## Session header")
        appendLine(headerBlock(capture.header))
        appendLine()
        hardwareSection(capture.hardware)
        appendLine("## Log")
        appendLine(entriesBlock(capture.entries, zone))
    }

    /** Report of the rolling background buffer (last [RING] events), optionally with a user [description]. */
    fun backgroundReport(description: String?, header: List<String>, entries: List<LogEntry>, nowMs: Long, zone: TimeZone = TimeZone.currentSystemDefault(), hardware: List<String> = emptyList()): String = buildString {
        appendLine("# OpenIR Diagnostic Log (recent background events)")
        appendLine()
        appendLine("## Description")
        appendLine(if (description.isNullOrBlank()) "> (no description given; exported from the rolling background log)" else quote(description))
        appendLine()
        appendLine("## Capture")
        appendLine("- Exported: ${stamp(nowMs, zone)}")
        appendLine("- Events: ${entries.size} (rolling buffer keeps the last ${OpenIrLogger.RING_CAPACITY})")
        appendLine()
        appendLine("## Session header")
        appendLine(headerBlock(header))
        appendLine()
        hardwareSection(hardware)
        appendLine("## Log")
        appendLine(entriesBlock(entries, zone))
    }

    /** First report of an automatic WARN/ERROR file or a fatal crash: auto [description], environment, ring-buffer snapshot. */
    fun crashReport(description: String, header: List<String>, snapshot: List<LogEntry>, nowMs: Long, fatal: Boolean, zone: TimeZone = TimeZone.currentSystemDefault(), hardware: List<String> = emptyList()): String = buildString {
        appendLine(if (fatal) "# OpenIR Crash Report" else "# OpenIR Error Report")
        appendLine()
        appendLine("## Description")
        appendLine(quote(description))
        appendLine()
        appendLine("## Capture")
        appendLine("- Saved automatically: ${stamp(nowMs, zone)}")
        appendLine("- Events leading up to it: ${snapshot.size}")
        appendLine()
        appendLine("## Session header")
        appendLine(headerBlock(header))
        appendLine()
        hardwareSection(hardware)
        appendLine("## Log")
        appendLine(entriesBlock(snapshot, zone))
    }

    /** The user/auto description of a saved report (text of the blockquote under `## Description`), or "" when absent. */
    fun extractDescription(markdown: String): String {
        val lines = markdown.lineSequence().toList()
        val start = lines.indexOfFirst { it.trim() == "## Description" }
        if (start < 0) return ""
        return lines.drop(start + 1).takeWhile { !it.startsWith("## ") }
            .filter { it.startsWith(">") }.joinToString(" ") { it.removePrefix(">").trim() }.trim()
    }
}

/** The session header written at the top of a manual capture: platform, camera, driver, capabilities, USB devices, saved settings. */
fun buildSessionHeader(
    environment: List<String>,
    cameraStatus: String,
    driverId: String?,
    modelName: String?,
    capabilities: List<Pair<String, Boolean>>,
    usbDevices: List<String>,
    savedSettings: List<String>,
    simulated: Boolean = false,
    /** Optional `Display:` line (palette, histogram, line tool) from [FeatureDiagnostics.displayLine]; omitted when null. */
    display: String? = null,
    /** HUD-mode marker lines (`hud_mode=...` plus a readable line); written right after the environment block, omitted when empty. */
    hudMode: List<String> = emptyList(),
): List<String> = buildList {
    addAll(environment)
    addAll(hudMode)
    add(SimulatedData.header(simulated))
    add("Camera status: $cameraStatus")
    add("Driver id: ${driverId ?: "none"}")
    add("Camera model: ${modelName ?: "none"}")
    display?.let { add("Display: $it") }
    add("Capabilities: " + if (capabilities.isEmpty()) "n/a" else capabilities.joinToString(", ") { "${it.first}=${if (it.second) "yes" else "no"}" })
    add("Attached USB devices: " + if (usbDevices.isEmpty()) "none" else "")
    usbDevices.forEach { add("  - $it") }
    add("Saved settings for active camera: " + if (savedSettings.isEmpty()) "none" else "")
    savedSettings.forEach { add("  - $it") }
}
