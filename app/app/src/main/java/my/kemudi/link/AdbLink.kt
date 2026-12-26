package my.kemudi.link

import my.kemudi.wire.AdbFrame
import my.kemudi.wire.readExact
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Phone side of the ADB transport over a USB accessory file descriptor.
 * The head unit is the host: it sends CNXN, then OPENs one stream per service.
 */
class AdbLink(
    private val input: InputStream,
    private val output: OutputStream,
    private val log: (String) -> Unit,
    private val onStream: (AdbStream) -> Unit,
    private val onConnected: (hostId: String, maxData: Int) -> Unit,
) {
    @Volatile var maxData: Int = AdbFrame.OLD_MAX_DATA
        private set

    private val streams = ConcurrentHashMap<Int, AdbStream>()
    private val ids = AtomicInteger(1)
    private val writeLock = Any()
    @Volatile private var running = true

    /** Blocks until the link drops. Always throws or returns when the cable is gone. */
    fun run() {
        try {
            kick()
            while (running) {
                val h = AdbFrame.parse(input.readExact(AdbFrame.HEADER_SIZE))
                if (!h.magicOk) throw IOException("bad packet magic: $h")
                val payload = if (h.length > 0) input.readExact(h.length) else ByteArray(0)
                handle(h, payload)
            }
        } finally {
            running = false
            streams.values.forEach { it.peerClosed() }
            streams.clear()
        }
    }

    fun stop() {
        running = false
    }

    /**
     * The head unit only starts talking after the phone writes 24 zero bytes.
     * The first write can fail while the accessory settles, so retry briefly.
     */
    private fun kick() {
        var last: IOException? = null
        repeat(50) {
            try {
                synchronized(writeLock) {
                    output.write(ByteArray(AdbFrame.HEADER_SIZE))
                    output.flush()
                }
                return
            } catch (e: IOException) {
                last = e
                Thread.sleep(20)
            }
        }
        throw IOException("could not start the link", last)
    }

    private fun handle(h: AdbFrame.Header, payload: ByteArray) {
        when (h.command) {
            AdbFrame.CNXN -> {
                val reply = AdbFrame.connectReply(h.arg0, h.arg1)
                    ?: throw IOException("unknown head unit protocol ${h.arg0}")
                maxData = reply.maxData
                val hostId = AdbFrame.hostId(payload)
                log("handshake: version ${Integer.toHexString(h.arg0)}, size ${h.arg1}, id $hostId")
                send(AdbFrame.CNXN, reply.version, reply.maxData, AdbFrame.DEVICE_BANNER)
                onConnected(hostId, maxData)
            }
            AdbFrame.OPEN -> {
                val dest = String(payload, Charsets.UTF_8).trimEnd('\u0000')
                val id = ids.getAndIncrement()
                val s = AdbStream(this, id, h.arg0, dest)
                streams[id] = s
                send(AdbFrame.OKAY, id, h.arg0)
                log("channel open: $dest")
                onStream(s)
            }
            AdbFrame.OKAY -> streams[h.arg1]?.acked()
            AdbFrame.WRTE -> {
                val s = streams[h.arg1]
                if (s == null) {
                    send(AdbFrame.CLSE, 0, h.arg0)
                } else {
                    s.input.push(payload)
                    send(AdbFrame.OKAY, h.arg1, h.arg0)
                }
            }
            AdbFrame.CLSE -> {
                streams.remove(h.arg1)?.let {
                    log("channel closed: ${it.destination}")
                    it.peerClosed()
                }
            }
            else -> log("unknown packet: $h")
        }
    }

    /** Header and payload go out as two separate writes, as the head unit expects. */
    internal fun send(command: Int, arg0: Int, arg1: Int, payload: ByteArray = ByteArray(0)) {
        synchronized(writeLock) {
            output.write(AdbFrame.header(command, arg0, arg1, payload))
            if (payload.isNotEmpty()) output.write(payload)
            output.flush()
        }
    }

    internal fun forget(id: Int) {
        streams.remove(id)
    }
}

class AdbStream internal constructor(
    private val link: AdbLink,
    val localId: Int,
    val remoteId: Int,
    val destination: String,
) {
    val input = ChunkInputStream()
    private val acks = Semaphore(0)
    @Volatile var closed = false
        private set

    /** Sends [data], split to the negotiated size, waiting for the peer's OKAY after each piece. */
    @Synchronized
    fun write(data: ByteArray) {
        var off = 0
        while (off < data.size) {
            if (closed) throw StreamClosedException("$destination closed")
            val n = minOf(link.maxData, data.size - off)
            link.send(AdbFrame.WRTE, localId, remoteId, data.copyOfRange(off, off + n))
            if (!acks.tryAcquire(3, TimeUnit.SECONDS)) throw IOException("$destination: no reply from car")
            off += n
        }
    }

    internal fun acked() = acks.release()

    internal fun peerClosed() {
        closed = true
        input.end()
        acks.release(1000)
    }

    fun close() {
        if (closed) return
        closed = true
        runCatching { link.send(AdbFrame.CLSE, localId, remoteId) }
        link.forget(localId)
        input.end()
    }
}
