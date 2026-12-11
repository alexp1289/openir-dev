package com.openir.platform

/** Optional organising info for a saved capture, stored in a `<name>.meta.json` sidecar next to it. */
data class CaptureMeta(val tags: List<String> = emptyList(), val note: String = "") {
    val isEmpty get() = tags.isEmpty() && note.isBlank()
}

/** A saved photo or video listed by the Files screen. [id] is a path or SAF/MediaStore URI understood by the storage service. */
data class StoredFile(
    val id: String,
    val name: String,
    val isVideo: Boolean,
    val sizeBytes: Long,
    val modifiedMs: Long,
    val meta: CaptureMeta = CaptureMeta(),
) {
    val extension get() = name.substringAfterLast('.', "")
    val baseName get() = name.substringBeforeLast('.')
    /** True for a `.oir` snapshot or `.oirs` sequence that Playback can open. */
    val isRadiometric get() = extension.lowercase() in CaptureNames.radiometricExtensions
}

sealed interface RenameResult {
    data class Ok(val newName: String) : RenameResult
    data object Exists : RenameResult
    data class Failed(val message: String) : RenameResult
}

object CaptureNames {
    /** Capture file extensions shown in the Files screen. */
    val captureExtensions = setOf("png", "mp4")
    /** Radiometric files Playback opens: `.oir` (one frame) and `.oirs` (a recorded sequence). */
    val radiometricExtensions = setOf("oir", "oirs")
    /** Companion files that follow a capture when it is renamed. */
    val companionExtensions = listOf("oir", "oirs", "meta.json", "radiometric.json")
    const val META_SUFFIX = ".meta.json"
    val quickTags = listOf("Board / PCB", "Short / Hot Spot", "Automotive", "Before", "After")

    private val invalid = Regex("[/\\\\:*?\"<>|\\p{Cntrl}]")

    /** Replaces characters invalid in filenames, trims spaces/dots at the ends and strips a typed capture extension. */
    fun sanitize(input: String, extension: String): String {
        var s = input.replace(invalid, "_").trim().trimEnd('.', ' ')
        if (extension.isNotEmpty() && s.endsWith(".$extension", ignoreCase = true)) s = s.dropLast(extension.length + 1).trimEnd('.', ' ')
        return s.take(120)
    }

    /** Tag text safe for a filename (no spaces around separators). */
    fun tagToken(tag: String) = tag.replace(invalid, "-").replace(Regex("\\s+"), "").trim('-', '_')

    /** Appends [tag] to the name (idempotent: repeating it removes it, so chips toggle). */
    fun toggleTag(name: String, tag: String): String {
        val t = tagToken(tag)
        if (t.isEmpty()) return name
        val suffix = "_$t"
        return if (name.endsWith(suffix)) name.removeSuffix(suffix) else if (name.isEmpty()) t else name + suffix
    }

    fun matches(f: StoredFile, query: String): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return true
        return q.split(Regex("\\s+")).all { w ->
            f.name.contains(w, true) || f.meta.note.contains(w, true) || f.meta.tags.any { it.contains(w, true) }
        }
    }
}

/** Minimal JSON for `.meta.json` (no extra dependency): `{"tags":["a"],"note":"text"}`. */
object CaptureMetaJson {
    fun encode(m: CaptureMeta): String {
        fun q(s: String) = buildString {
            append('"')
            for (c in s) when (c) {
                '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
                else -> if (c < ' ') append("\\u" + c.code.toString(16).padStart(4, '0')) else append(c)
            }
            append('"')
        }
        return "{\"tags\":[" + m.tags.joinToString(",") { q(it) } + "],\"note\":" + q(m.note) + "}\n"
    }

    fun decode(text: String?): CaptureMeta {
        if (text.isNullOrBlank()) return CaptureMeta()
        var i = 0
        fun ws() { while (i < text.length && text[i].isWhitespace()) i++ }
        fun str(): String? {
            ws(); if (i >= text.length || text[i] != '"') return null
            i++; val sb = StringBuilder()
            while (i < text.length && text[i] != '"') {
                var c = text[i++]
                if (c == '\\' && i < text.length) {
                    c = when (val e = text[i++]) {
                        'n' -> '\n'; 'r' -> '\r'; 't' -> '\t'
                        'u' -> { val h = text.substring(i, minOf(i + 4, text.length)); i += h.length; h.toIntOrNull(16)?.toChar() ?: '?' }
                        else -> e
                    }
                }
                sb.append(c)
            }
            i++; return sb.toString()
        }
        val tags = mutableListOf<String>(); var note = ""
        runCatching {
            while (i < text.length) {
                val key = str()
                if (key == null) { i++; continue }
                ws(); if (i < text.length && text[i] == ':') i++
                ws()
                when (key) {
                    "note" -> note = str() ?: ""
                    "tags" -> if (i < text.length && text[i] == '[') {
                        i++
                        while (true) { ws(); if (i >= text.length || text[i] == ']') { i++; break }; if (text[i] == ',') { i++; continue }; str()?.let { tags += it } ?: break }
                    }
                }
            }
        }
        return CaptureMeta(tags, note)
    }
}
