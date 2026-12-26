package my.kemudi.wire

import my.kemudi.link.ChunkInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WireTest {
    private fun hexBytes(s: String) = s.split(" ").map { it.toInt(16).toByte() }.toByteArray()

    @Test fun parsesRealHeadUnitConnect() {
        // Captured bytes from a CarbitLink head unit, published in the protocol notes.
        val raw = hexBytes("43 4E 58 4E 00 00 00 01 00 40 00 00 0B 00 00 00 00 00 00 00 BC B1 A7 B1")
        val h = AdbFrame.parse(raw)
        assertEquals(AdbFrame.CNXN, h.command)
        assertEquals(0x01000000, h.arg0)
        assertEquals(0x4000, h.arg1)
        assertEquals(11, h.length)
        assertTrue(h.magicOk)
        assertEquals("sRgV", AdbFrame.hostId("host::sRgV\u0000".toByteArray()))
    }

    @Test fun connectReplyFollowsHostSize() {
        val r = AdbFrame.connectReply(0x01000000, 0x4000)!!
        assertEquals(0x01000001, r.version)
        assertEquals(0x4000, r.maxData)
        val old = AdbFrame.connectReply(0x01000000, 0x1000)!!
        assertEquals(0x01000000, old.version)
        assertEquals(0x1000, old.maxData)
        assertNull(AdbFrame.connectReply(0x02000000, 0x4000))
    }

    @Test fun headerHasChecksumAndMagic() {
        val payload = AdbFrame.DEVICE_BANNER
        val h = AdbFrame.parse(AdbFrame.header(AdbFrame.CNXN, 0x01000001, 0x4000, payload))
        assertEquals(29, payload.size)
        assertEquals(payload.size, h.length)
        assertEquals(AdbFrame.checksum(payload), h.checksum)
        assertTrue(h.magicOk)
    }

    @Test fun pxcRoundTrip() {
        val body = "{\"a\":1}".toByteArray()
        val raw = Pxc.encode(Pxc.CLIENT_INFO + 1, body, 7)
        val h = Pxc.parse(raw.copyOf(16))
        assertTrue(h.valid)
        assertEquals(Pxc.CLIENT_INFO + 1, h.cmd)
        assertEquals(16 + body.size, h.total)
        assertEquals(body.size, h.bodyLength)
        assertEquals(7, h.extra)
        assertArrayEquals(body, raw.copyOfRange(16, raw.size))
        assertFalse(Pxc.parse(ByteArray(16).also { it[0] = 1 }).valid)
    }

    @Test fun silentCommandsGetNoReply() {
        assertTrue(Pxc.expectsReply(Pxc.CLIENT_INFO))
        assertFalse(Pxc.expectsReply(0x40010))
        assertFalse(Pxc.expectsReply(0x60001234))
    }

    @Test fun captureConfigParsedAndAligned() {
        val b = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(1920).putShort(721).putInt(0).putInt(2).putInt(2)
            .putShort(10).putShort(90).putInt(4194304)
            .put(0).put(1).put(1).put(0).put(0).put(0).put(0).put(0)
        val c = MirrorFrame.parseCapture(b.array())
        assertEquals(1920, c.width)
        assertEquals(721, c.height)
        assertTrue(c.pullMode)
        assertEquals(4194304, c.bitRate)
        assertEquals(1, c.touchMode)
        assertEquals(1, c.orientation)
        assertEquals(720, c.alignedHeight)
        val reply = ByteBuffer.wrap(MirrorFrame.captureReply(c)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(8, reply.capacity())
        assertEquals(MirrorFrame.ENCODER_H264, reply.int)
        assertEquals(1920, reply.short.toInt())
        assertEquals(720, reply.short.toInt())
    }

    @Test fun captureReplyCarriesExtension() {
        val c = MirrorFrame.Capture(800, 480, 0, 2, 2, 0, 0, 1, extendProtocol = 3)
        assertEquals(9, MirrorFrame.captureReply(c).size)
    }

    @Test fun touchAndFraming() {
        val b = ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(2).putShort(640).putShort(360).putShort(0).putShort(0)
        val t = MirrorFrame.parseTouch(b.array())
        assertEquals(MirrorFrame.TOUCH_DOWN, t.type)
        assertEquals(640, t.x)
        assertEquals(360, t.y)

        val f = MirrorFrame.encode(MirrorFrame.HEARTBEAT_REPLY, token = 5)
        val h = MirrorFrame.parse(f)
        assertEquals(MirrorFrame.HEARTBEAT_REPLY, h.type)
        assertEquals(0, h.length)
        assertEquals(5, h.token)

        val chunk = MirrorFrame.videoChunk(byteArrayOf(0, 0, 0, 1, 0x67))
        assertEquals(5, ByteBuffer.wrap(chunk).order(ByteOrder.LITTLE_ENDIAN).int)
        assertEquals(9, chunk.size)
    }

    @Test fun chunkStreamReassembles() {
        val s = ChunkInputStream()
        s.push(byteArrayOf(1, 2))
        s.push(byteArrayOf(3, 4, 5))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), s.readExact(4))
        s.end()
        assertEquals(5, s.read())
        assertEquals(-1, s.read())
    }
}
