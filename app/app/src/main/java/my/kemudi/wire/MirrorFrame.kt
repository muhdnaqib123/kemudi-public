package my.kemudi.wire

/**
 * Screen-projection framing used on tcp:10921 (control) and tcp:10920 (video).
 * 8-byte little-endian head: short type, short body length, int token.
 */
object MirrorFrame {
    const val HEAD_SIZE = 8

    const val CONFIG_CAPTURE = 0x10
    const val CONFIG_CAPTURE_REPLY = 0x11
    const val SCREEN_EVENT = 0x20
    const val GET_VERSION = 0x30
    const val GET_VERSION_REPLY = 0x31
    const val HEARTBEAT = 0x40
    const val HEARTBEAT_REPLY = 0x41
    const val DATA_START = 0x70
    const val DATA_START_REPLY = 0x71
    const val DATA_NEXT = 0x72
    const val UNSUPPORTED = 0x7F02

    const val ENCODER_H264 = 2

    const val TOUCH_UP = 1
    const val TOUCH_DOWN = 2
    const val TOUCH_MOVE = 3
    const val TOUCH_KEY = 4

    class Head(val type: Int, val length: Int, val token: Int)

    fun parse(raw: ByteArray): Head {
        val b = leWrap(raw)
        return Head(b.short.toInt() and 0xffff, b.short.toInt() and 0xffff, b.int)
    }

    fun encode(type: Int, body: ByteArray = ByteArray(0), token: Int = 0): ByteArray {
        val out = le(HEAD_SIZE + body.size)
        out.putShort(type.toShort()).putShort(body.size.toShort()).putInt(token)
        out.put(body)
        return out.array()
    }

    data class Capture(
        val width: Int,
        val height: Int,
        val wantFps: Int,
        val wantEncoder: Int,
        val supportCodec: Int,
        val minQuality: Int,
        val maxQuality: Int,
        val bitRate: Int,
        val captureMode: Int = 0,
        val touchMode: Int = 0,
        val orientation: Int = 0,
        val displayId: Int = 0,
        val videoType: Int = 0,
        val extendProtocol: Int = 0,
    ) {
        /** Encoder size: the car wants dimensions rounded down to a multiple of 16. */
        val alignedWidth: Int get() = width and 15.inv()
        val alignedHeight: Int get() = height and 15.inv()
        val pullMode: Boolean get() = wantFps == 0
    }

    fun parseCapture(body: ByteArray): Capture {
        require(body.size >= 24) { "capture config too short: ${body.size}" }
        val b = leWrap(body)
        val w = b.short.toInt() and 0xffff
        val h = b.short.toInt() and 0xffff
        val fps = b.int
        val enc = b.int
        val codec = b.int
        val minQ = b.short.toInt() and 0xffff
        val maxQ = b.short.toInt() and 0xffff
        val rate = b.int
        fun next(): Int = if (b.hasRemaining()) b.get().toInt() and 0xff else 0
        return Capture(w, h, fps, enc, codec, minQ, maxQ, rate, next(), next(), next(), next(), next(), next())
    }

    fun captureReply(c: Capture): ByteArray {
        val withExt = c.extendProtocol != 0
        val out = le(if (withExt) 9 else 8)
        out.putInt(ENCODER_H264).putShort(c.alignedWidth.toShort()).putShort(c.alignedHeight.toShort())
        if (withExt) out.put(c.extendProtocol.toByte())
        return out.array()
    }

    fun versionReply(): ByteArray = le(8).putInt(5002).putInt(1).array()

    data class Touch(val type: Int, val x: Int, val y: Int, val slot: Int, val key: Int)

    fun parseTouch(body: ByteArray): Touch {
        require(body.size >= 10) { "screen event too short: ${body.size}" }
        val b = leWrap(body)
        return Touch(b.short.toInt(), b.short.toInt(), b.short.toInt(), b.short.toInt(), b.short.toInt())
    }

    /** One video chunk on the data stream: int32 little-endian length, then H.264 Annex-B bytes. */
    fun videoChunk(nal: ByteArray): ByteArray {
        val out = le(4 + nal.size)
        out.putInt(nal.size).put(nal)
        return out.array()
    }

    val NO_FRAME: ByteArray = ByteArray(4)

    fun describe(type: Int): String = when (type) {
        CONFIG_CAPTURE -> "capture config"
        SCREEN_EVENT -> "touch"
        GET_VERSION -> "version"
        HEARTBEAT -> "heartbeat"
        DATA_START -> "video start"
        DATA_NEXT -> "frame request"
        else -> hex(type)
    }
}
