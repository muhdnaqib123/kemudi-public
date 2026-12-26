package my.kemudi.wire

/**
 * The head unit talks the public ADB transport protocol over the accessory link.
 * Header: six little-endian uint32 values (command, arg0, arg1, length, checksum, magic),
 * where magic is the bitwise inverse of command and checksum is the byte sum of the payload.
 */
object AdbFrame {
    const val HEADER_SIZE = 24

    const val CNXN = 0x4e584e43
    const val OPEN = 0x4e45504f
    const val OKAY = 0x59414b4f
    const val WRTE = 0x45545257
    const val CLSE = 0x45534c43

    const val VERSION_OLD = 0x01000000
    const val VERSION_NEW = 0x01000001
    const val OLD_MAX_DATA = 0x1000

    class Header(
        val command: Int,
        val arg0: Int,
        val arg1: Int,
        val length: Int,
        val checksum: Int,
        val magic: Int,
    ) {
        val magicOk: Boolean get() = magic == command.inv()
        override fun toString() = "${name(command)} a0=${hex(arg0)} a1=${hex(arg1)} len=$length"
    }

    fun checksum(payload: ByteArray): Int {
        var sum = 0
        for (b in payload) sum += b.toInt() and 0xff
        return sum
    }

    fun header(command: Int, arg0: Int, arg1: Int, payload: ByteArray): ByteArray =
        le(HEADER_SIZE)
            .putInt(command).putInt(arg0).putInt(arg1)
            .putInt(payload.size).putInt(checksum(payload)).putInt(command.inv())
            .array()

    fun parse(raw: ByteArray): Header {
        require(raw.size >= HEADER_SIZE) { "header too short: ${raw.size}" }
        val b = leWrap(raw)
        return Header(b.int, b.int, b.int, b.int, b.int, b.int)
    }

    fun name(command: Int): String = when (command) {
        CNXN -> "CNXN"
        OPEN -> "OPEN"
        OKAY -> "OKAY"
        WRTE -> "WRTE"
        CLSE -> "CLSE"
        else -> hex(command)
    }

    /** What we answer to the head unit's CNXN. Null when the host version is one we do not know. */
    class ConnectReply(val version: Int, val maxData: Int)

    fun connectReply(hostVersion: Int, hostMaxData: Int): ConnectReply? {
        if (hostMaxData == OLD_MAX_DATA) return ConnectReply(VERSION_OLD, OLD_MAX_DATA)
        if (hostVersion != VERSION_OLD && hostVersion != VERSION_NEW) return null
        return ConnectReply(VERSION_NEW, hostMaxData)
    }

    /** Text after "host::" in the head unit's banner, used as its session id. */
    fun hostId(banner: ByteArray): String {
        val s = String(banner, Charsets.UTF_8).trimEnd('\u0000')
        val i = s.indexOf("host::")
        return if (i < 0) "" else s.substring(i + 6)
    }

    /** Banner expected by CarbitLink head units from the phone side. */
    val DEVICE_BANNER: ByteArray = "device::ro.product.name=jadbd".toByteArray(Charsets.US_ASCII)
}
