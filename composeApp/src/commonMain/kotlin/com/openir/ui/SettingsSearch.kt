package com.openir.ui

/**
 * Single source of truth for everything a user can find with the Settings search box.
 *
 * Each [SettingEntry] owns the visible **title** of its control: the screens render rows through
 * `SwitchRow(entry, ...)` / `SettingAnchor(entry)`, so the search index and the UI read the same string and cannot drift.
 * Section headings are shared the same way through [SettingsSections]. Everything here is pure (no Compose, no platform
 * types) so matching and routing are unit-tested in `commonTest`.
 */
internal object SettingsSections {
    const val DISPLAY_DENOISE = "1 · Temporal denoiser (CPU)"
    const val DISPLAY_IMAGE = "2 · Image processing"
    const val DISPLAY_SUPER_RES = "3 · Super resolution"
    const val DISPLAY_SCALING = "Scaling to screen"
    const val DISPLAY_COLORMAP = "Colormap"
    const val DISPLAY_ORIENTATION = "Orientation (saved for this camera)"
    const val DISPLAY_APPEARANCE = "Appearance"
    const val HUD_CONTROLS = "Controls"
    const val HUD_READOUTS = "Readouts"
    const val HUD_ISOTHERM = "Isotherm / Threshold Alarm"
    const val HUD_ALARMS = "Temperature alarms"
    const val CAPTURE_PHOTOS = "Photos & storage"
    const val CAPTURE_VIDEO = "Video recording"
    const val CAPTURE_CSV = "CSV temperature log"
}

/**
 * One searchable destination.
 *
 * @property id stable key (also the scroll / highlight anchor).
 * @property screen the Settings page that hosts the control; [Screen.SETTINGS] itself for root-level cards.
 * @property section heading on that page, or null for a whole-page entry.
 * @property title the label shown on the control and in the result list.
 * @property summary short description matched by the search but shown only as the result subtitle.
 * @property keywords aliases and synonyms (never shown), e.g. "fahrenheit" for the temperature unit.
 * @property parentId for rows that only exist while another toggle is on (e.g. the histogram log option): the id of that toggle.
 *   While the parent is off the jump lands on the parent and says why; while it is on the jump lands on the row itself.
 * @property available hides the entry on platforms / states where the control is not rendered.
 */
internal class SettingEntry(
    val id: String,
    val screen: Screen,
    val title: String,
    val section: String? = null,
    val summary: String = "",
    val keywords: List<String> = emptyList(),
    val parentId: String? = null,
    val available: (SettingsAvailability) -> Boolean = { true },
)

/** The runtime facts that decide whether an entry is shown (pure data, so tests can construct it). */
internal data class SettingsAvailability(
    val hasUsbSetup: Boolean = false,
    val hasBrightnessBoost: Boolean = false,
    val hasMicrophone: Boolean = false,
    val hasAllFilesAccess: Boolean = false,
    val hasVisibleCamera: Boolean = false,
    val hasTextFilePicker: Boolean = true,
)

/** A [SettingEntry] that matched, with its score and the breadcrumb shown under the title. */
internal class SearchResult(val entry: SettingEntry, val score: Int, val breadcrumb: String)

/** Where a result click goes: open [screen], bring [anchorId] into view and pulse it. [note] explains a redirect to a parent toggle. */
internal class SettingsJump(val screen: Screen, val anchorId: String, val note: String? = null)

internal object SettingsCatalog {
    // ---- Root cards ----
    val CAMERA = SettingEntry("camera", Screen.CAMERA_DETAILS, "Connected Camera", summary = "Model, connection state, firmware, serial", keywords = listOf("device", "usb", "details", "firmware", "serial"))
    val SUPPORTED = SettingEntry("supported", Screen.SUPPORTED_CAMERAS, "Supported Cameras", summary = "Manufacturers and models", keywords = listOf("compatibility", "models", "manufacturers", "brands", "hardware", "which cameras"))
    val HELP = SettingEntry("help", Screen.SETTINGS_HELP, "Controls & Help Guide", summary = "Gestures, hotkeys and how to use the app", keywords = listOf("hotkeys", "shortcuts", "keyboard", "gestures", "tutorial", "how to"))
    val DEMO = SettingEntry("demo", Screen.SETTINGS_DEMO, "Demo Mode (simulated thermal feed)", summary = "Simulated feed for testing without a camera", keywords = listOf("simulated", "fake", "test", "no camera"))
    val REFLECTED = SettingEntry("reflected", Screen.SETTINGS_REFLECTED, "Reflected Ambient Temperature", summary = "Surroundings reflected by the target", keywords = listOf("reflected", "ambient", "environment", "compensation", "background temperature"))
    val PROFILE = SettingEntry("profile", Screen.SETTINGS_PROFILE, "Calibration & Profile", summary = "Calibrate, export / import a .json profile", keywords = listOf("calibrate", "offset", "slope", "emissivity", "wizard", "export", "import", "backup", "restore", "json", "reset to factory"))
    val USB = SettingEntry("usb", Screen.SETTINGS_USB, "USB Driver & Access", summary = "WinUSB driver helper, Linux udev rule", keywords = listOf("driver", "permissions", "winusb", "udev", "wdi", "access denied"), available = { it.hasUsbSetup })
    val DIAGNOSTICS = SettingEntry("diagnostics", Screen.DIAGNOSTICS, "Diagnostics & Logs", summary = "Capture logs, saved reports & USB IR camera info", keywords = listOf("bug", "report", "crash", "debug", "troubleshoot"))
    val DEBUG_LOGS = SettingEntry("debug_logs", Screen.DEBUG_LOGS, "Debug Logs", "Diagnostics & Logs", "Capture a log or save a background log", listOf("start log", "end log", "save log", "clear logs"))
    val USB_INFO = SettingEntry("usb_info", Screen.USB_INFO, "USB IR Camera Info", "Diagnostics & Logs", "Inspect attached USB thermal cameras & export descriptors", listOf("descriptors", "vid", "pid", "unknown camera"))

    // ---- Display & GPU ----
    val MIN_SPAN = SettingEntry("min_auto_span", Screen.SETTINGS_DISPLAY, "Minimum Auto-Span", SettingsSections.DISPLAY_DENOISE, "Keeps the colour bar at least this wide while auto-ranging", listOf("span", "range", "noise", "auto range"))
    val DENOISE = SettingEntry("denoise", Screen.SETTINGS_DISPLAY, "Temporal denoising", SettingsSections.DISPLAY_DENOISE, "Averages recent frames to reveal faint heat signatures", listOf("noise", "filter", "frames", "low", "high", "ghosting"))
    val DDE = SettingEntry("dde", Screen.SETTINGS_DISPLAY, "Detail Enhancement (DDE)", SettingsSections.DISPLAY_IMAGE, "Boosts subtle trace & component contrast", listOf("dde", "sharpen", "contrast", "detail", "pcb", "gpu", "cpu"))
    val SUPER_RES = SettingEntry("super_res", Screen.SETTINGS_DISPLAY, "Super Resolution", SettingsSections.DISPLAY_SUPER_RES, "Display-only 2x upscaling (Off / CPU / GPU)", listOf("upscale", "fsr", "sgsr", "gpu", "cpu", "sharp", "resolution"))
    val SCALING = SettingEntry("scaling", Screen.SETTINGS_DISPLAY, "Scaling to screen", SettingsSections.DISPLAY_SCALING, "Auto, Smooth (bicubic) or Crisp pixels (nearest)", listOf("bicubic", "nearest", "pixels", "smooth", "crisp", "filter", "fit", "interpolation"))
    val BRIGHTNESS = SettingEntry("brightness", Screen.SETTINGS_DISPLAY, "Boost brightness while live", SettingsSections.DISPLAY_SCALING, "Raise screen brightness while streaming", listOf("screen", "backlight", "dim"), available = { it.hasBrightnessBoost })
    val COLORMAP = SettingEntry("colormap", Screen.SETTINGS_DISPLAY, "Colormap", SettingsSections.DISPLAY_COLORMAP, "Palette and favourites for the P hotkey", listOf("palette", "ironbow", "white hot", "black hot", "lava", "rainbow", "inferno", "viridis", "arctic", "grayscale", "favorite", "favourite", "color"))
    val INVERT = SettingEntry("invert_palette", Screen.SETTINGS_DISPLAY, "Invert palette", SettingsSections.DISPLAY_COLORMAP, keywords = listOf("reverse", "flip colors", "negative", "palette"))
    val ROTATION = SettingEntry("rotation", Screen.SETTINGS_DISPLAY, "Rotation", SettingsSections.DISPLAY_ORIENTATION, "Rotate 0° / 90° / 180° / 270°", listOf("orientation", "rotate", "upside down", "mount", "adapter", "90"))
    val MIRROR_H = SettingEntry("mirror_h", Screen.SETTINGS_DISPLAY, "Mirror horizontally", SettingsSections.DISPLAY_ORIENTATION, keywords = listOf("flip", "left right", "selfie", "orientation"))
    val MIRROR_V = SettingEntry("mirror_v", Screen.SETTINGS_DISPLAY, "Mirror vertically", SettingsSections.DISPLAY_ORIENTATION, keywords = listOf("flip", "up down", "orientation"))
    val THEME = SettingEntry("theme", Screen.SETTINGS_DISPLAY, "Theme", SettingsSections.DISPLAY_APPEARANCE, "Follow System, Dark or Light", listOf("dark mode", "light mode", "appearance", "night", "color scheme"))

    // ---- HUD & Overlays ----
    val HUD_TIMEOUT = SettingEntry("hud_timeout", Screen.SETTINGS_HUD, "Auto-hide controls after", SettingsSections.HUD_CONTROLS, "Idle time before the HUD fades", listOf("hud", "idle", "timeout", "hide", "5s", "10s", "30s", "always visible", "clean view"))
    val PRECISE = SettingEntry("precise_decimals", Screen.SETTINGS_HUD, "Precise temperature (0.1°)", SettingsSections.HUD_READOUTS, keywords = listOf("decimal", "precision", "digits", "0.1"))
    val SCALE_BAR = SettingEntry("scale_bar", Screen.SETTINGS_HUD, "Temperature scale bar", SettingsSections.HUD_READOUTS, keywords = listOf("colour bar", "color bar", "legend", "gradient"))
    val HISTOGRAM = SettingEntry("histogram", Screen.SETTINGS_HUD, "Live histogram", SettingsSections.HUD_READOUTS, "Distribution of the sensor's raw values", listOf("distribution", "graph", "chart"))
    val HISTOGRAM_LOG = SettingEntry("histogram_log", Screen.SETTINGS_HUD, "Histogram: logarithmic counts", SettingsSections.HUD_READOUTS, "Shown while the live histogram is on", listOf("log", "linear", "scale"), parentId = "histogram")
    val CENTER_SPOT = SettingEntry("center_spot", Screen.SETTINGS_HUD, "Center spot", SettingsSections.HUD_READOUTS, keywords = listOf("crosshair", "middle", "spot meter"))
    val HOT_SPOT = SettingEntry("hot_spot", Screen.SETTINGS_HUD, "Auto hot spot", SettingsSections.HUD_READOUTS, keywords = listOf("max", "maximum", "hottest", "warmest"))
    val COLD_SPOT = SettingEntry("cold_spot", Screen.SETTINGS_HUD, "Auto cold spot", SettingsSections.HUD_READOUTS, keywords = listOf("min", "minimum", "coldest", "coolest"))
    val SPOT2 = SettingEntry("spot2", Screen.SETTINGS_HUD, "Second spot S2 with ΔT readout", SettingsSections.HUD_READOUTS, "ΔT = |S1 − S2|", listOf("delta", "difference", "s1", "s2", "spot to spot", "dt"))
    val ISOTHERM = SettingEntry("isotherm", Screen.SETTINGS_HUD, "Highlight pixels crossing a temperature", SettingsSections.HUD_ISOTHERM, "Isotherm above / below a threshold", listOf("isotherm", "threshold", "alarm", "paint", "above", "below", "neon", "cyan", "magenta", "color", "level"))
    val ALARM_HIGH = SettingEntry("alarm_high", Screen.SETTINGS_HUD, "High temperature alarm", SettingsSections.HUD_ALARMS, "Banner while the hottest pixel crosses a limit", listOf("alert", "warning", "overheat", "limit", "above"))
    val ALARM_LOW = SettingEntry("alarm_low", Screen.SETTINGS_HUD, "Low temperature alarm", SettingsSections.HUD_ALARMS, "Banner while the coldest pixel crosses a limit", listOf("alert", "warning", "freeze", "limit", "below"))
    val ALARM_SOUND = SettingEntry("alarm_sound", Screen.SETTINGS_HUD, "Audible alert (beep)", SettingsSections.HUD_ALARMS, keywords = listOf("sound", "beep", "audio", "mute", "alarm"))
    val VISIBLE_CAMERA = SettingEntry("visible_camera", Screen.SETTINGS_HUD, "Camera overlay & alignment…", "Visible-light camera", "Webcam / phone camera PiP and edge overlay", listOf("webcam", "pip", "picture in picture", "dual vision", "visible light", "edge overlay", "msx"), available = { it.hasVisibleCamera })

    // ---- Capture & Media ----
    val OVERLAYS_IN_MEDIA = SettingEntry("overlays_in_media", Screen.SETTINGS_CAPTURE, "Include HUD overlays in saved media", SettingsSections.CAPTURE_PHOTOS, "Burn crosshair, spots, ROI and scale into photos and videos", listOf("burn in", "clean frame", "watermark", "png", "photo"))
    val RAW_SIDECAR = SettingEntry("raw_sidecar", Screen.SETTINGS_CAPTURE, "Also save raw 16-bit sidecar (.oir)", SettingsSections.CAPTURE_PHOTOS, keywords = listOf("oir", "raw", "radiometric", "reanalysis"))
    val RADIOMETRIC_JSON = SettingEntry("radiometric_json", Screen.SETTINGS_CAPTURE, "Also save temperatures (.radiometric.json)", SettingsSections.CAPTURE_PHOTOS, keywords = listOf("json", "celsius matrix", "sidecar", "data"))
    val PROMPT_RENAME = SettingEntry("prompt_rename", Screen.SETTINGS_CAPTURE, "Prompt to name after capture", SettingsSections.CAPTURE_PHOTOS, keywords = listOf("rename", "tag", "filename", "label"))
    val SAVE_FOLDER = SettingEntry("save_folder", Screen.SETTINGS_CAPTURE, "Save folder (Photos/ and Videos/ inside)", SettingsSections.CAPTURE_PHOTOS, "Where photos, videos, CSV and logs are written", listOf("directory", "path", "storage", "sd card", "usb drive", "otg", "external", "network share", "choose folder", "location"))
    val RECORD_RADIOMETRIC = SettingEntry("record_radiometric", Screen.SETTINGS_CAPTURE, "Also save synchronized radiometric stream (.oirs)", SettingsSections.CAPTURE_VIDEO, keywords = listOf("oirs", "video", "mp4", "recording", "raw"))
    val RECORD_AUDIO = SettingEntry("record_audio", Screen.SETTINGS_CAPTURE, "Record microphone audio (narration)", SettingsSections.CAPTURE_VIDEO, keywords = listOf("mic", "sound", "voice", "narration", "video"), available = { it.hasMicrophone })
    val CSV_RATE = SettingEntry("csv_rate", Screen.SETTINGS_CAPTURE, "CSV sample interval", SettingsSections.CAPTURE_CSV, "Log CSV sample rate (0.5 / 1 / 2 / 5 s)", listOf("log", "csv", "sample rate", "interval", "temperature log", "export", "spreadsheet"))
    val ALL_FILES = SettingEntry("all_files", Screen.SETTINGS_CAPTURE, "All Files Access", SettingsSections.CAPTURE_CSV, "Android storage permission for the root /OpenIR folder", listOf("permission", "android", "storage"), available = { it.hasAllFilesAccess })

    /** Declaration order = root-menu order = tie-break order. */
    val all: List<SettingEntry> = listOf(
        CAMERA, SUPPORTED, HELP, DEMO, REFLECTED, PROFILE, USB, DIAGNOSTICS, DEBUG_LOGS, USB_INFO,
        MIN_SPAN, DENOISE, DDE, SUPER_RES, SCALING, BRIGHTNESS, COLORMAP, INVERT, ROTATION, MIRROR_H, MIRROR_V, THEME,
        HUD_TIMEOUT, PRECISE, SCALE_BAR, HISTOGRAM, HISTOGRAM_LOG, CENTER_SPOT, HOT_SPOT, COLD_SPOT, SPOT2, ISOTHERM, ALARM_HIGH, ALARM_LOW, ALARM_SOUND, VISIBLE_CAMERA,
        OVERLAYS_IN_MEDIA, RAW_SIDECAR, RADIOMETRIC_JSON, PROMPT_RENAME, SAVE_FOLDER, RECORD_RADIOMETRIC, RECORD_AUDIO, CSV_RATE, ALL_FILES,
    )

    private val pageNames = mapOf(
        Screen.SETTINGS_DISPLAY to "Display & GPU", Screen.SETTINGS_HUD to "HUD & Overlays", Screen.SETTINGS_CAPTURE to "Capture & Media",
        Screen.SETTINGS_REFLECTED to "Reflected Ambient Temperature", Screen.SETTINGS_PROFILE to "Calibration & Profile", Screen.SETTINGS_DEMO to "Demo Mode",
        Screen.SETTINGS_HELP to "Controls & Help Guide", Screen.SETTINGS_USB to "USB Driver & Access", Screen.DIAGNOSTICS to "Diagnostics & Logs",
        Screen.DEBUG_LOGS to "Debug Logs", Screen.USB_INFO to "USB IR Camera Info", Screen.SUPPORTED_CAMERAS to "Supported Cameras", Screen.CAMERA_DETAILS to "Connected Camera",
    )

    /** "Display & GPU › Colormap" style location line; root-level cards read "Settings". */
    fun breadcrumb(e: SettingEntry): String {
        val page = pageNames[e.screen]
        return when {
            page == null || e.title == page -> "Settings"
            e.section != null && e.section != page -> "$page › ${e.section}"
            else -> page
        }
    }

    /** [enabledParents] = ids of parent toggles that are currently on. */
    fun jump(e: SettingEntry, enabledParents: Set<String> = emptySet()): SettingsJump {
        val parent = e.parentId
        if (parent == null || parent in enabledParents) return SettingsJump(e.screen, e.id)
        val parentTitle = all.first { it.id == parent }.title
        return SettingsJump(e.screen, parent, "“${e.title}” appears below once “$parentTitle” is turned on.")
    }
}

/** Pure, allocation-light matcher. ~50 entries, so it is cheap enough to run on every keystroke without debouncing. */
internal object SettingsSearch {
    /** Lower-cases and strips punctuation / degree signs so "Auto-hide", "auto hide" and "autohide" agree. */
    fun normalize(s: String): String = buildString(s.length) {
        for (c in s.lowercase()) when {
            c.isLetterOrDigit() -> append(c)
            c == ' ' || c == '-' || c == '_' || c == '/' || c == '·' || c == '›' -> append(' ')
            // every other symbol (°, ΔT punctuation, parentheses) is dropped
        }
    }.trim()

    fun tokens(query: String): List<String> = normalize(query).split(' ').filter { it.isNotEmpty() }

    /** An entry with its strings normalised once, so a keystroke only does cheap `contains` / `startsWith` checks and no allocation per entry. */
    private class Indexed(val entry: SettingEntry) {
        val title = normalize(entry.title)
        val titleWords = title.split(' ')
        val keyWords: List<String> = entry.keywords.map(::normalize)
        val keyTokens: List<String> = keyWords.flatMap { it.split(' ') }
        val rest = normalize((entry.section ?: "") + " " + entry.summary + " " + SettingsCatalog.breadcrumb(entry))
        val restWords = rest.split(' ')
    }

    private val catalogIndex: List<Indexed> by lazy { SettingsCatalog.all.map(::Indexed) }

    /**
     * Live filter-as-you-type. Every query token must match somewhere (AND), so each extra letter or word can only remove results.
     * Tokens match as substrings at any length, which makes
     * filtering strictly monotonic (a longer query never adds a result); word-start matches simply rank first. Score: title word-prefix 100, title substring 60, alias 40, section / summary 20,
     * plus a bonus when the title starts with the first token. Equal scores keep catalog order. Blank queries return nothing.
     */
    fun search(query: String, availability: SettingsAvailability, entries: List<SettingEntry> = SettingsCatalog.all): List<SearchResult> {
        val toks = tokens(query)
        if (toks.isEmpty()) return emptyList()
        val index = if (entries === SettingsCatalog.all) catalogIndex else entries.map(::Indexed)
        val out = ArrayList<SearchResult>()
        for (ix in index) {
            val e = ix.entry
            if (!e.available(availability)) continue
            var total = 0
            var ok = true
            for (t in toks) {
                val s = when {
                    ix.titleWords.any { it.startsWith(t) } -> 100
                    ix.title.contains(t) -> 60
                    ix.keyTokens.any { it.startsWith(t) } || ix.keyWords.any { it.contains(t) } -> 40
                    ix.rest.contains(t) -> 20
                    else -> 0
                }
                if (s == 0) { ok = false; break }
                total += s
            }
            if (!ok) continue
            if (ix.title.startsWith(toks[0])) total += 25
            out += SearchResult(e, total, SettingsCatalog.breadcrumb(e))
        }
        return out.sortedByDescending { it.score } // stable: ties keep catalog order
    }
}
