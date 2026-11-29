package app.rekorder.conference

/**
 * Minimaler JSON-Encoder/Decoder für flache Objekte (String, Long, Double, Boolean, null).
 * Reicht für das Steuer-Protokoll und vermeidet eine externe Abhängigkeit im reinen JVM-Modul.
 */
object Json {

    fun encode(map: Map<String, Any?>): String {
        val sb = StringBuilder("{")
        var first = true
        for ((k, v) in map) {
            if (!first) sb.append(',')
            first = false
            sb.append('"').append(escape(k)).append("\":")
            sb.append(
                when (v) {
                    null -> "null"
                    is String -> "\"" + escape(v) + "\""
                    is Boolean -> v.toString()
                    is Number -> v.toString()
                    else -> throw ProtocolException("Nicht unterstützter Typ für '$k': ${v::class.simpleName}")
                }
            )
        }
        return sb.append('}').toString()
    }

    fun parseObject(s: String): Map<String, Any?> {
        val p = Parser(s)
        p.expect('{')
        val out = LinkedHashMap<String, Any?>()
        if (p.peek() == '}') {
            p.next()
            return out
        }
        while (true) {
            val key = p.string()
            p.expect(':')
            out[key] = p.value()
            if (p.peek() == ',') {
                p.next()
                continue
            }
            p.expect('}')
            break
        }
        return out
    }

    private fun escape(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c < ' ') sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
            }
        }
        return sb.toString()
    }

    private class Parser(private val s: String) {
        var pos = 0

        fun peek(): Char {
            skipWs()
            require(pos < s.length) { "Unerwartetes Ende der Eingabe" }
            return s[pos]
        }

        fun next(): Char {
            skipWs()
            require(pos < s.length) { "Unerwartetes Ende der Eingabe" }
            return s[pos++]
        }

        fun expect(c: Char) {
            val a = next()
            require(a == c) { "Erwartet '$c', gefunden '$a' an Position $pos" }
        }

        fun string(): String {
            expect('"')
            val sb = StringBuilder()
            while (true) {
                require(pos < s.length) { "Unbeendeter String" }
                val c = s[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        require(pos < s.length) { "Unbeendetes Escape" }
                        val e = s[pos++]
                        sb.append(
                            when (e) {
                                'n' -> '\n'
                                't' -> '\t'
                                'r' -> '\r'
                                '"' -> '"'
                                '\\' -> '\\'
                                '/' -> '/'
                                'u' -> {
                                    require(pos + 4 <= s.length) { "Ungültiges \\u-Escape" }
                                    val h = s.substring(pos, pos + 4)
                                    pos += 4
                                    h.toInt(16).toChar()
                                }
                                else -> throw ProtocolException("Ungültiges Escape: \\$e")
                            }
                        )
                    }
                    else -> sb.append(c)
                }
            }
        }

        fun value(): Any? {
            return when (peek()) {
                '"' -> string()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                else -> number()
            }
        }

        private fun word(w: String, v: Any?): Any? {
            require(s.startsWith(w, pos)) { "Erwartet '$w' an Position $pos" }
            pos += w.length
            return v
        }

        private fun number(): Number {
            val start = pos
            while (pos < s.length && (s[pos].isDigit() || s[pos] in "+-.eE")) pos++
            require(pos > start) { "Keine Zahl an Position $start" }
            val txt = s.substring(start, pos)
            return if (txt.any { it in ".eE" }) txt.toDouble() else txt.toLong()
        }

        private fun skipWs() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }
    }
}
