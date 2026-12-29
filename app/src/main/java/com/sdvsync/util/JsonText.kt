package com.sdvsync.util

/** Normalizes JSONC for parsing only. Never rewrite file bytes or hash normalized text.
 * Comments become whitespace, so they cannot concatenate tokens or change string values. */
object JsonText {
    fun comments(input: String, trailingCommas: Boolean = false): String {
        val out = StringBuilder(input.length)
        var quote = '\u0000'
        var i = 0
        while (i < input.length) {
            val c = input[i++]
            if (quote != '\u0000') {
                out.append(c)
                if (c == '\\' && i < input.length) out.append(input[i++])
                else if (c == quote) quote = '\u0000'
                continue
            }
            if (c == '"' || c == '\'') { quote = c; out.append(c); continue }
            if (i == 1 && c == '\uFEFF') { out.append(' '); continue }
            val next = input.getOrNull(i)
            if (c == '#' || (c == '/' && next == '/')) {
                out.append(' ')
                if (c == '/') { out.append(' '); i++ }
                while (i < input.length && input[i] != '\n' && input[i] != '\r') {
                    out.append(' '); i++
                }
            } else if (c == '/' && next == '*') {
                out.append("  "); i++
                var closed = false
                while (i < input.length) {
                    val ch = input[i++]
                    if (ch == '*' && input.getOrNull(i) == '/') {
                        out.append("  "); i++; closed = true; break
                    }
                    out.append(if (ch == '\n' || ch == '\r') ch else ' ')
                }
                require(closed) { "Unterminated JSON block comment" }
            } else out.append(c)
        }
        require(quote == '\u0000') { "Unterminated JSON string" }
        if (!trailingCommas) return out.toString()
        // SMAPI JSON also tolerates trailing commas. Only erase a delimiter
        // outside strings and never erase a comma before another token.
        i = 0
        while (i < out.length) {
            val c = out[i++]
            if (quote != '\u0000') {
                if (c == '\\' && i < out.length) i++
                else if (c == quote) quote = '\u0000'
            } else if (c == '"' || c == '\'') quote = c
            else if (c == ',') {
                var next = i
                while (next < out.length && out[next].isWhitespace()) next++
                if (next < out.length && (out[next] == '}' || out[next] == ']')) out[i - 1] = ' '
            }
        }
        return out.toString()
    }
}
