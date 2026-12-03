package com.openirstudio.settings

/** Minimal flat JSON for settings profiles: {"format":"openir-settings","version":1,"settings":{"key":"value",...}}. */
object SettingsJson {
    fun encode(settings: Map<String, String>): String = buildString {
        append("{\n  \"format\": \"openir-settings\",\n  \"version\": 1,\n  \"settings\": {")
        settings.entries.forEachIndexed { i, (k, v) ->
            append(if (i == 0) "\n    " else ",\n    ")
            append(quote(k)); append(": "); append(quote(v))
        }
        append(if (settings.isEmpty()) "}\n}\n" else "\n  }\n}\n")
    }

    private fun quote(s: String) = buildString {
        append('"')
        for (c in s) when (c) {
            '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
            else -> if (c < ' ') append("\\u" + c.code.toString(16).padStart(4, '0')) else append(c)
        }
        append('"')
    }

    /** Returns the "settings" object of a profile. Throws IllegalArgumentException for anything else. */
    fun decode(text: String): Map<String, String> {
        val p = Parser(text)
        val root = p.value() as? Map<*, *> ?: throw IllegalArgumentException("Not an Open IR Studio settings file")
        if (root["format"] != "openir-settings") throw IllegalArgumentException("Not an Open IR Studio settings file")
        val settings = root["settings"] as? Map<*, *> ?: throw IllegalArgumentException("Missing settings")
        return settings.entries.associate { (k, v) -> k.toString() to (v?.toString() ?: "") }
    }

    private class Parser(val s: String) {
        var i = 0
        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun value(): Any? {
            ws()
            if (i >= s.length) throw IllegalArgumentException("Unexpected end of file")
            return when (s[i]) {
                '{' -> obj()
                '"' -> str()
                else -> literal()
            }
        }
        fun obj(): Map<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            i++; ws()
            if (s.getOrNull(i) == '}') { i++; return out }
            while (true) {
                ws(); val k = str(); ws()
                if (s.getOrNull(i) != ':') throw IllegalArgumentException("Expected ':' at $i")
                i++
                out[k] = value(); ws()
                when (s.getOrNull(i)) { ',' -> i++; '}' -> { i++; return out }; else -> throw IllegalArgumentException("Expected ',' or '}' at $i") }
            }
        }
        fun str(): String {
            if (s.getOrNull(i) != '"') throw IllegalArgumentException("Expected string at $i")
            i++
            val sb = StringBuilder()
            while (i < s.length && s[i] != '"') {
                var c = s[i++]
                if (c == '\\') {
                    c = s.getOrNull(i++) ?: throw IllegalArgumentException("Bad escape")
                    when (c) {
                        'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r')
                        'u' -> { sb.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                        else -> sb.append(c)
                    }
                } else sb.append(c)
            }
            if (i >= s.length) throw IllegalArgumentException("Unterminated string")
            i++
            return sb.toString()
        }
        fun literal(): String {
            val st = i
            while (i < s.length && s[i] != ',' && s[i] != '}' && !s[i].isWhitespace()) i++
            return s.substring(st, i)
        }
    }
}
