package my.kemudi.aa

import android.content.Context
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Framing and encryption for one Android Auto connection, head unit side.
 * Frame: channel byte, flags byte, uint16 BE size (+ uint32 BE total on a first fragment), payload.
 * Payload starts with a uint16 BE message id. TLS records travel inside the frames.
 */
class AaLink(private val socket: Socket) {
    class Message(val channel: Int, val flags: Int, val id: Int, val body: ByteArray)

    private val input = DataInputStream(socket.getInputStream().buffered(65536))
    private val output: OutputStream = socket.getOutputStream()
    private val writeLock = Any()
    private var engine: SSLEngine? = null
    private var netIn: ByteBuffer = ByteBuffer.allocate(1 shl 17)
    private var appIn: ByteBuffer = ByteBuffer.allocate(1 shl 17)
    private val partial = HashMap<Int, java.io.ByteArrayOutputStream>()

    // ---- frames ----

    private fun writeFrame(channel: Int, flags: Int, payload: ByteArray) {
        require(payload.size <= 0xFFFF) { "frame too large: ${payload.size}" }
        val head = byteArrayOf(channel.toByte(), flags.toByte(), (payload.size shr 8).toByte(), payload.size.toByte())
        output.write(head)
        output.write(payload)
        output.flush()
    }

    private fun readFrame(): Triple<Int, Int, ByteArray> {
        val ch = input.readUnsignedByte()
        val flags = input.readUnsignedByte()
        val size = input.readUnsignedShort()
        if (flags and FIRST != 0 && flags and LAST == 0) input.readInt()
        val data = ByteArray(size)
        input.readFully(data)
        return Triple(ch, flags, data)
    }

    fun sendPlain(channel: Int, id: Int, body: ByteArray = ByteArray(0)) = synchronized(writeLock) {
        writeFrame(channel, FIRST or LAST, idBytes(id) + body)
    }

    /** Encrypted message. [control] marks a control-type message sent on a service channel. */
    fun send(channel: Int, id: Int, body: ByteArray = ByteArray(0), control: Boolean = false) = synchronized(writeLock) {
        val e = engine ?: throw IOException("not encrypted yet")
        val plain = ByteBuffer.wrap(idBytes(id) + body)
        val flags = FIRST or LAST or ENCRYPTED or (if (control) CONTROL else 0)
        while (plain.hasRemaining()) {
            val net = ByteBuffer.allocate(e.session.packetBufferSize + 64)
            val r = e.wrap(plain, net)
            if (r.status != SSLEngineResult.Status.OK) throw IOException("encrypt failed: ${r.status}")
            net.flip()
            writeFrame(channel, flags, ByteArray(net.remaining()).also { net.get(it) })
        }
    }

    /** Reads one whole message, reassembling fragments and decrypting. */
    fun read(): Message {
        while (true) {
            val (ch, flags, raw) = readFrame()
            val data = if (flags and ENCRYPTED != 0) decrypt(raw) else raw
            val first = flags and FIRST != 0
            val last = flags and LAST != 0
            val whole: ByteArray = when {
                first && last -> data
                first -> { partial[ch] = java.io.ByteArrayOutputStream().apply { write(data) }; continue }
                else -> {
                    val buf = partial[ch] ?: continue
                    buf.write(data)
                    if (!last) continue
                    partial.remove(ch)
                    buf.toByteArray()
                }
            }
            if (whole.size < 2) continue
            val id = ((whole[0].toInt() and 0xff) shl 8) or (whole[1].toInt() and 0xff)
            return Message(ch, flags, id, whole.copyOfRange(2, whole.size))
        }
    }

    private fun decrypt(raw: ByteArray): ByteArray {
        val e = engine ?: throw IOException("encrypted frame before TLS")
        ensureNet(raw.size)
        netIn.put(raw)
        netIn.flip()
        val out = java.io.ByteArrayOutputStream()
        while (netIn.hasRemaining()) {
            appIn.clear()
            val r = e.unwrap(netIn, appIn)
            if (r.status == SSLEngineResult.Status.BUFFER_UNDERFLOW) break
            if (r.status == SSLEngineResult.Status.BUFFER_OVERFLOW) {
                appIn = ByteBuffer.allocate(appIn.capacity() * 2); continue
            }
            if (r.status != SSLEngineResult.Status.OK) throw IOException("decrypt failed: ${r.status}")
            appIn.flip()
            out.write(appIn.array(), 0, appIn.limit())
            if (r.bytesConsumed() == 0 && r.bytesProduced() == 0) break
        }
        netIn.compact()
        return out.toByteArray()
    }

    private fun ensureNet(extra: Int) {
        if (netIn.remaining() < extra) {
            val bigger = ByteBuffer.allocate(netIn.position() + extra + 4096)
            netIn.flip(); bigger.put(netIn); netIn = bigger
        }
    }

    // ---- TLS handshake inside control messages ----

    fun handshake(ctx: Context) {
        val e = sslContext(ctx).createSSLEngine().apply {
            useClientMode = true
            enabledProtocols = arrayOf("TLSv1.2")
        }
        e.beginHandshake()
        val empty = ByteBuffer.allocate(0)
        while (true) {
            when (e.handshakeStatus) {
                SSLEngineResult.HandshakeStatus.NEED_WRAP -> {
                    val net = ByteBuffer.allocate(e.session.packetBufferSize)
                    e.wrap(empty, net)
                    net.flip()
                    if (net.hasRemaining()) sendPlain(0, Aa.SSL, ByteArray(net.remaining()).also { net.get(it) })
                }
                SSLEngineResult.HandshakeStatus.NEED_UNWRAP -> {
                    // Use buffered bytes first: the phone may already have sent the next flight.
                    netIn.flip()
                    val r = if (netIn.hasRemaining()) e.unwrap(netIn, appIn.also { it.clear() }) else null
                    netIn.compact()
                    if (r == null || r.status == SSLEngineResult.Status.BUFFER_UNDERFLOW) {
                        val m = read()
                        if (m.id != Aa.SSL) throw IOException("expected TLS data, got message ${m.id}")
                        ensureNet(m.body.size)
                        netIn.put(m.body)
                    }
                }
                SSLEngineResult.HandshakeStatus.NEED_TASK -> {
                    while (true) (e.delegatedTask ?: break).run()
                }
                else -> break
            }
        }
        engine = e
    }

    /** 0 = wait forever. Used to stop a silent head unit server from hanging the setup. */
    fun readTimeout(ms: Int) { runCatching { socket.soTimeout = ms } }

    fun close() = runCatching { socket.close() }

    companion object {
        const val FIRST = 0x01
        const val LAST = 0x02
        const val CONTROL = 0x04
        const val ENCRYPTED = 0x08

        private fun idBytes(id: Int) = byteArrayOf((id shr 8).toByte(), id.toByte())

        fun connect(port: Int = 5277, timeoutMs: Int = 1500): AaLink {
            val s = Socket()
            s.tcpNoDelay = true
            s.connect(InetSocketAddress("127.0.0.1", port), timeoutMs)
            s.soTimeout = 0
            return AaLink(s)
        }

        private fun sslContext(ctx: Context): SSLContext {
            val cert = ctx.assets.open("aa/hu.crt").use {
                CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
            }
            val key = ctx.assets.open("aa/hu.key").use {
                KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(it.readBytes()))
            }
            val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null)
                setKeyEntry("hu", key, CharArray(0), arrayOf(cert))
            }
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, CharArray(0)) }
            // The phone's own certificate is not checked: this link only ever goes to 127.0.0.1.
            val trustAll = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            return SSLContext.getInstance("TLSv1.2").apply { init(kmf.keyManagers, arrayOf<TrustManager>(trustAll), null) }
        }
    }
}
