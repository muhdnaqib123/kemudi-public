package my.kemudi.aa

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Collections
import kotlin.concurrent.thread

class AudioPumpTest {
    private class FakeSink(var results: ArrayDeque<Int> = ArrayDeque()) : PcmSink {
        val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
        override fun write(b: ByteArray, off: Int, len: Int): Int {
            val n = results.removeFirstOrNull() ?: len
            if (n > 0) events += "w${b[off]}"
            return n
        }
        override fun play() { events += "play" }
        override fun stop() { events += "stop" }
    }

    private fun pcm(v: Int) = ByteArray(4) { v.toByte() }

    /** Queues everything first, then plays [chunks] chunks. */
    private fun run(sink: FakeSink, chunks: Int, capacity: Int = 16, feed: (AudioPump) -> Unit): AudioPump {
        val p = AudioPump(sink, capacity) {}
        feed(p)
        var n = 0
        val t = thread { p.loop { if (++n == chunks) p.close() } }
        t.join(5000)
        assertEquals(false, t.isAlive)
        return p
    }

    @Test fun stopWaitsForQueuedSoundAndDataRestarts() {
        val s = FakeSink()
        run(s, 3) { it.offer(pcm(1)); it.offer(pcm(2)); it.end(); it.offer(pcm(3)) }
        assertEquals(listOf("play", "w1", "w2", "stop", "play", "w3"), s.events)
    }

    @Test fun refusedWriteIsRetriedWithoutLosingSound() {
        val s = FakeSink(ArrayDeque(listOf(2, 0)))
        val p = run(s, 2) { it.offer(pcm(1)); it.offer(pcm(2)) }
        assertEquals(listOf("play", "w1", "play", "w1", "w2"), s.events)
        assertEquals(8L, p.bytes)
    }

    @Test fun failedWriteLosesOnlyThatChunk() {
        val s = FakeSink(ArrayDeque(listOf(-1)))
        run(s, 3) { it.offer(pcm(1)); it.offer(pcm(2)); it.offer(pcm(3)) }
        assertEquals(listOf("play", "w2", "w3"), s.events)
    }

    @Test fun fullQueueDropsOldestOnly() {
        val s = FakeSink()
        run(s, 2, capacity = 2) { it.offer(pcm(1)); it.offer(pcm(2)); it.offer(pcm(3)) }
        assertEquals(listOf("play", "w2", "w3"), s.events)
    }
}
