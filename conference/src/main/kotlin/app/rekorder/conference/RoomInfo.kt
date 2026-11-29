package app.rekorder.conference

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Inhalt des QR-Codes, den der Master anzeigt:
 * `rekorder-conf://join?host=…&port=…&room=…&code=…&fp=…` (fp = SHA-256-Fingerabdruck des TLS-Zertifikats).
 */
data class RoomInfo(
    val host: String,
    val port: Int,
    val room: String,
    val code: String,
    val fp: String,
) {
    fun toUri(): String =
        "rekorder-conf://join?host=${enc(host)}&port=$port&room=${enc(room)}&code=${enc(code)}&fp=${enc(fp)}"

    companion object {
        const val SCHEME = "rekorder-conf://join"

        fun fromUri(uri: String): RoomInfo {
            require(uri.startsWith("$SCHEME?")) { "Kein Konferenz-URI: $uri" }
            val map = uri.substringAfter('?')
                .split('&')
                .filter { it.contains('=') }
                .associate { it.substringBefore('=') to dec(it.substringAfter('=')) }
            return RoomInfo(
                host = map["host"] ?: throw ProtocolException("host fehlt"),
                port = (map["port"] ?: throw ProtocolException("port fehlt")).toInt(),
                room = map["room"] ?: throw ProtocolException("room fehlt"),
                code = map["code"] ?: throw ProtocolException("code fehlt"),
                fp = map["fp"] ?: throw ProtocolException("fp fehlt"),
            )
        }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        private fun dec(s: String) = URLDecoder.decode(s, "UTF-8")
    }
}
