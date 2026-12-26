package my.kemudi.aa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class AaVideoFeedTest {
    private fun frame(v: Int) = byteArrayOf(0, 0, 0, 1, 1, v.toByte())

    /** Android Auto sends at most 8 unacknowledged frames, so a slow reader must never lose one. */
    @Test fun slowReaderLosesNothing() {
        val f = AaVideoFeed()
        var inFlight = 0
        val sent = ArrayDeque<ByteArray>()
        repeat(200) { i ->
            if (i % 5 == 0) f.next(0)?.let { assertSame(sent.removeFirst(), it) }
            while (inFlight < 8 && sent.size < 100) {
                val b = frame(i); sent.addLast(b); inFlight++
                f.onFrame(b) { inFlight-- }
            }
        }
        while (sent.isNotEmpty()) assertSame(sent.removeFirst(), f.next(0))
        assertEquals(0, inFlight)
    }

    @Test fun acksAtOnceWhenNobodyReads() {
        val f = AaVideoFeed()
        var acks = 0
        repeat(50) { f.onFrame(frame(it)) { acks++ } }
        assertEquals(50, acks)
    }
}
