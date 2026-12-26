package my.kemudi.wire

import my.kemudi.aa.Aa
import my.kemudi.aa.AaVideoFeed
import my.kemudi.aa.ProtoReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AaTest {
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    /** Reference bytes produced from the published .proto definitions with the official protobuf library;
     *  this exact response was accepted by Android Auto 18.1 on the owner's phone (1 Dec 2026). */
    @Test fun discoveryMatchesAcceptedReference() {
        val ref = "0a0c080112080a02080d0a02080a0a1708031a130803220b0801100218002000288c01280138000a16080822120a06030454555758120808a00610e00318010a1208041a0e080110031a080880f702101018020a1108051a0d080110011a0708807d101018010a1108061a0d080110021a0708807d101018010a0f08072a0b0801120708807d10101801300172064b656d756469780082010d0a0b08b81710e80718c80120058a01340a0650726f746f6e1204536167611a043230323422066b656d7564692a064b656d75646932064b656d7564693a01314203302e32"
        assertEquals(ref, hex(Aa.discoveryResponse(my.kemudi.aa.AaProfile.DEFAULT)))
    }

    @Test fun smallMessages() {
        assertEquals("0800", hex(Aa.authComplete()))
        assertEquals("00010007", hex(Aa.version(1, 7)))
        assertEquals("080210081800", hex(Aa.mediaConfig(8)))
        assertEquals("08011000", hex(Aa.videoFocus(projected = true, unsolicited = false)))
        assertEquals("6a020800", hex(Aa.drivingStatusUnrestricted()))
        assertEquals("08031000", hex(Aa.audioFocus(3)))
        assertEquals("08011000", hex(Aa.audioFocus(1)))
        assertEquals("08071000", hex(Aa.audioFocus(7)))
    }

    @Test fun touchReport() {
        val r = ProtoReader(Aa.touch(0, 400, 240, 0))
        assertTrue(r.int(1) > 0)
        val t = ProtoReader(r.bytes(3)!!)
        assertEquals(0L, t.int(3))
        val p = ProtoReader(t.bytes(1)!!)
        assertEquals(400L, p.int(1))
        assertEquals(240L, p.int(2))
    }

    @Test fun keyFrameDetection() {
        assertTrue(AaVideoFeed.isKeyFrame(byteArrayOf(0, 0, 0, 1, 0x67, 1, 2)))
        assertTrue(AaVideoFeed.isKeyFrame(byteArrayOf(0, 0, 1, 0x65, 9)))
        assertFalse(AaVideoFeed.isKeyFrame(byteArrayOf(0, 0, 0, 1, 0x41, 9, 9)))
    }

    @Test fun earlyConsumerGetsConfigFirst() {
        val f = AaVideoFeed()
        f.startConsumer()
        f.onConfig(byteArrayOf(0, 0, 0, 1, 0x67))
        f.onFrame(byteArrayOf(0, 0, 0, 1, 0x65)) {}
        assertEquals(0x67, f.next(10)!![4].toInt())
        assertEquals(0x65, f.next(10)!![4].toInt())
    }

    @Test fun lateConsumerGetsConfigThenKeyFrame() {
        val f = AaVideoFeed()
        f.onConfig(byteArrayOf(0, 0, 0, 1, 0x67))
        f.onFrame(byteArrayOf(0, 0, 0, 1, 0x41)) {}
        f.onFrame(byteArrayOf(0, 0, 0, 1, 0x65)) {}
        f.onFrame(byteArrayOf(0, 0, 0, 1, 0x41, 1)) {}
        f.startConsumer()
        assertEquals(0x67, f.next(10)!![4].toInt())
        assertEquals(0x65, f.next(10)!![4].toInt())
        assertEquals(1, f.next(10)!![5].toInt())
    }
}
