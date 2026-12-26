package my.kemudi.wire

import my.kemudi.link.AdbLink
import my.kemudi.link.AdbStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.DataInputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Plays the head unit against AdbLink over in-memory pipes. */
class LinkTest {
    private class Car {
        val toPhone = PipedOutputStream()
        val phoneIn = PipedInputStream(toPhone, 1 shl 16)
        val fromPhoneOut = PipedOutputStream()
        val fromPhone = DataInputStream(PipedInputStream(fromPhoneOut, 1 shl 16))

        fun send(cmd: Int, a0: Int, a1: Int, payload: ByteArray = ByteArray(0)) {
            toPhone.write(AdbFrame.header(cmd, a0, a1, payload))
            toPhone.write(payload)
            toPhone.flush()
        }

        fun read(): Pair<AdbFrame.Header, ByteArray> {
            val h = AdbFrame.parse(fromPhone.readExact(AdbFrame.HEADER_SIZE))
            return h to (if (h.length > 0) fromPhone.readExact(h.length) else ByteArray(0))
        }
    }

    @Test fun handshakeOpenAndWrite() {
        val car = Car()
        val streams = LinkedBlockingQueue<AdbStream>()
        var host = ""
        val link = AdbLink(car.phoneIn, car.fromPhoneOut, {}, { streams.put(it) }, { id, _ -> host = id })
        val t = thread { runCatching { link.run() } }

        assertArrayEquals(ByteArray(24), car.fromPhone.readExact(24))

        car.send(AdbFrame.CNXN, 0x01000000, 0x4000, "host::N9r8\u0000".toByteArray())
        val (cn, banner) = car.read()
        assertEquals(AdbFrame.CNXN, cn.command)
        assertEquals(0x01000001, cn.arg0)
        assertEquals(0x4000, cn.arg1)
        assertEquals("device::ro.product.name=jadbd", String(banner))
        assertEquals(AdbFrame.checksum(banner), cn.checksum)

        car.send(AdbFrame.OPEN, 77, 0, "tcp:10922\u0000".toByteArray())
        val (ok, _) = car.read()
        assertEquals(AdbFrame.OKAY, ok.command)
        assertEquals(77, ok.arg1)
        val s = streams.poll(2, TimeUnit.SECONDS)!!
        assertEquals("tcp:10922", s.destination)
        assertEquals(host, "N9r8")

        car.send(AdbFrame.WRTE, 77, ok.arg0, byteArrayOf(9, 8, 7))
        val (ack, _) = car.read()
        assertEquals(AdbFrame.OKAY, ack.command)
        assertArrayEquals(byteArrayOf(9, 8, 7), s.input.readExact(3))

        val big = ByteArray(0x4000 + 10) { it.toByte() }
        val w = thread { s.write(big) }
        val (w1, p1) = car.read()
        assertEquals(AdbFrame.WRTE, w1.command)
        assertEquals(0x4000, p1.size)
        car.send(AdbFrame.OKAY, 77, ok.arg0)
        val (w2, p2) = car.read()
        assertEquals(10, p2.size)
        assertEquals(w1.arg0, w2.arg0)
        car.send(AdbFrame.OKAY, 77, ok.arg0)
        w.join(2000)

        car.toPhone.close()
        t.join(2000)
    }
}
