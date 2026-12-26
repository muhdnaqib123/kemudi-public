package my.kemudi.wire

/**
 * Control channel framing used on tcp:10922. 16-byte little-endian head:
 * cmd, total length (head + body), cmd xor total, extra. Body follows.
 */
object Pxc {
    const val HEAD_SIZE = 16

    const val CHANNEL_C2P = 0x10000
    const val CHANNEL_P2C = 0x20000

    const val CLIENT_INFO = 0x10010
    const val HEARTBEAT = 0x70000000

    private val SILENT = setOf(0x40010, 0x30030, 0x30020, 0x30040, 0x102B0)

    class Head(val cmd: Int, val total: Int, val check: Int, val extra: Int) {
        val valid: Boolean get() = total >= HEAD_SIZE && (cmd xor total) == check
        val bodyLength: Int get() = total - HEAD_SIZE
    }

    fun parse(raw: ByteArray): Head {
        val b = leWrap(raw)
        return Head(b.int, b.int, b.int, b.int)
    }

    fun encode(cmd: Int, body: ByteArray = ByteArray(0), extra: Int = 0): ByteArray {
        val total = HEAD_SIZE + body.size
        val out = le(total).putInt(cmd).putInt(total).putInt(cmd xor total).putInt(extra)
        out.put(body)
        return out.array()
    }

    /** The car expects an answer (cmd + 1) for every request except these. */
    fun expectsReply(cmd: Int): Boolean =
        cmd !in SILENT && (cmd and 0xFF000000.toInt()) != 0x60000000

    fun describe(cmd: Int): String = when (cmd) {
        CHANNEL_C2P -> "channel car to phone"
        CHANNEL_P2C -> "channel phone to car"
        CLIENT_INFO -> "car info"
        HEARTBEAT -> "heartbeat"
        else -> hex(cmd)
    }
}
