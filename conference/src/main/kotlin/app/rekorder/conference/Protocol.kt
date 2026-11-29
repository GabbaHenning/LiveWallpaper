package app.rekorder.conference

/** Steuer-Nachrichten des Konferenz-Protokolls (als JSON-Control-Frames, siehe [FrameCodec]). */
sealed class Msg {
    abstract val type: String

    data class Hello(val room: String, val code: String, val fp: String, val clientName: String) : Msg() {
        override val type = "hello"
    }

    data class Welcome(val sampleRate: Int, val assignedId: Int) : Msg() {
        override val type = "welcome"
    }

    data class Reject(val reason: String) : Msg() {
        override val type = "reject"
    }

    data class Ping(val t: Long) : Msg() {
        override val type = "ping"
    }

    data class Pong(val t0: Long, val t1: Long) : Msg() {
        override val type = "pong"
    }

    /** Teilnehmer meldet dem Master seinen per ClockSync ermittelten Uhren-Versatz. */
    data class Sync(val offsetMs: Double) : Msg() {
        override val type = "sync"
    }

    data class Start(val t0: Long) : Msg() {
        override val type = "start"
    }

    data class Stop(val t0: Long) : Msg() {
        override val type = "stop"
    }

    data object Bye : Msg() {
        override val type = "bye"
    }
}

/** Serialisiert [Msg] nach JSON und zurück. */
object Protocol {

    fun encode(m: Msg): String = Json.encode(
        when (m) {
            is Msg.Hello -> mapOf(
                "type" to m.type, "room" to m.room, "code" to m.code,
                "fp" to m.fp, "clientName" to m.clientName,
            )
            is Msg.Welcome -> mapOf("type" to m.type, "sampleRate" to m.sampleRate, "assignedId" to m.assignedId)
            is Msg.Reject -> mapOf("type" to m.type, "reason" to m.reason)
            is Msg.Ping -> mapOf("type" to m.type, "t" to m.t)
            is Msg.Pong -> mapOf("type" to m.type, "t0" to m.t0, "t1" to m.t1)
            is Msg.Sync -> mapOf("type" to m.type, "offsetMs" to m.offsetMs)
            is Msg.Start -> mapOf("type" to m.type, "t0" to m.t0)
            is Msg.Stop -> mapOf("type" to m.type, "t0" to m.t0)
            is Msg.Bye -> mapOf("type" to m.type)
        }
    )

    fun decode(json: String): Msg {
        val o = Json.parseObject(json)
        return when (val t = o["type"] as? String) {
            "hello" -> Msg.Hello(str(o, "room"), str(o, "code"), str(o, "fp"), str(o, "clientName"))
            "welcome" -> Msg.Welcome(int(o, "sampleRate"), int(o, "assignedId"))
            "reject" -> Msg.Reject(str(o, "reason"))
            "ping" -> Msg.Ping(long(o, "t"))
            "pong" -> Msg.Pong(long(o, "t0"), long(o, "t1"))
            "sync" -> Msg.Sync(double(o, "offsetMs"))
            "start" -> Msg.Start(long(o, "t0"))
            "stop" -> Msg.Stop(long(o, "t0"))
            "bye" -> Msg.Bye
            null -> throw ProtocolException("Feld 'type' fehlt")
            else -> throw ProtocolException("Unbekannter type: $t")
        }
    }

    private fun str(o: Map<String, Any?>, k: String) =
        o[k] as? String ?: throw ProtocolException("Feld '$k' fehlt oder ist kein String")

    private fun long(o: Map<String, Any?>, k: String) =
        (o[k] as? Number)?.toLong() ?: throw ProtocolException("Feld '$k' fehlt oder ist keine Zahl")

    private fun int(o: Map<String, Any?>, k: String) =
        (o[k] as? Number)?.toInt() ?: throw ProtocolException("Feld '$k' fehlt oder ist keine Zahl")

    private fun double(o: Map<String, Any?>, k: String) =
        (o[k] as? Number)?.toDouble() ?: throw ProtocolException("Feld '$k' fehlt oder ist keine Zahl")
}

class ProtocolException(message: String) : Exception(message)
