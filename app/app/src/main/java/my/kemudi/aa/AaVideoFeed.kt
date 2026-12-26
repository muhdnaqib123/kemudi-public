package my.kemudi.aa

import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit

/**
 * Android Auto H.264 frames waiting for the consumer: the car in passthrough mode, or Kemudi's own
 * decoder when the picture has to be scaled.
 *
 * Keeps the codec config and the last key frame so a consumer that opens late can start decoding
 * straight away, but never more than that: replaying history is what made the car screen show a
 * frozen picture and then jump forward.
 */
class AaVideoFeed {
    private val lock = Object()
    private var config: ByteArray? = null
    private val pending = ArrayDeque<ByteArray>()
    /**
     * Live frames waiting for the consumer. Deliberately short: a deep queue here is a latency
     * reservoir, and anything older than a fraction of a second is worse than a dropped frame.
     */
    private val live = LinkedBlockingDeque<ByteArray>(12)
    /** Last key frame, so a consumer that opens late can start decoding immediately. */
    private var lastKey: ByteArray? = null
    @Volatile var framesIn = 0L
        private set
    @Volatile var lastFrameAt = 0L
        private set

    /** Acknowledgements held back because the consumer is behind. */
    private val owedAcks = ArrayDeque<() -> Unit>()
    @Volatile private var lastReadAt = 0L

    val hasConfig: Boolean get() = config != null

    /** Codec config goes to a consumer that is already reading as well as being kept for late ones. */
    fun onConfig(b: ByteArray) = synchronized(lock) {
        config = b
        if (!live.offerLast(b)) { live.clear(); live.offerLast(b) }
    }

    /**
     * [ack] tells Android Auto it may send another frame. While the consumer is reading but behind, it
     * is held back so Android Auto slows down by itself. Acknowledging at once let it overrun the
     * queue, and every frame dropped here leaves the decoder showing blocks until the next key frame.
     */
    fun onFrame(b: ByteArray, ack: () -> Unit) {
        val late = synchronized(lock) {
            queueFrame(b)
            val reading = System.nanoTime() - lastReadAt < 500_000_000L
            if (reading && live.size > ROOM) { owedAcks.addLast(ack); true } else false
        }
        if (!late) {
            payAcks()
            ack()
        }
    }

    private fun payAcks() {
        val due = synchronized(lock) { owedAcks.toList().also { owedAcks.clear() } }
        due.forEach { it() }
    }

    private fun queueFrame(b: ByteArray) {
        framesIn++
        lastFrameAt = System.currentTimeMillis()
        if (isKeyFrame(b)) lastKey = b
        // Behind: drop the oldest, keep the newest. Never clear the queue and replay history,
        // which showed up as the picture freezing and then jumping forward.
        if (!live.offerLast(b)) {
            live.pollFirst()
            live.offerLast(b)
        }
    }

    /**
     * Called when the car opens its video channel. Config, then the last key frame, then live
     * frames. Not the whole group of pictures: that meant a channel that reopened after the reverse
     * camera was fed a second of old video before it caught up with the screen.
     */
    fun startConsumer() {
        replayFromKey()
        payAcks()
    }

    private fun replayFromKey() = synchronized(lock) {
        pending.clear()
        config?.let { pending += it }
        val key = lastKey
        if (key != null) {
            pending += key
            // Drop everything up to and including the key frame: frames that came before it cannot
            // be decoded on their own, and the key frame itself is already queued above.
            while (true) {
                val head = live.pollFirst() ?: break
                if (head === key) break
            }
        } else {
            live.clear()
        }
    }

    fun next(waitMs: Long): ByteArray? {
        lastReadAt = System.nanoTime()
        synchronized(lock) { pending.removeFirstOrNull()?.let { return it } }
        val b = live.poll(waitMs, TimeUnit.MILLISECONDS)
        if (live.size <= ROOM) payAcks()
        return b
    }

    companion object {
        /** Frames that may wait before acks are held. Plus the 8 Android Auto may have in flight, it fits the queue. */
        private const val ROOM = 3

        /** True when the Annex-B buffer contains an IDR slice or an SPS. */
        fun isKeyFrame(b: ByteArray): Boolean {
            var i = 0
            while (i + 3 < b.size) {
                if (b[i].toInt() == 0 && b[i + 1].toInt() == 0) {
                    val start = when {
                        b[i + 2].toInt() == 1 -> i + 3
                        b[i + 2].toInt() == 0 && b[i + 3].toInt() == 1 -> i + 4
                        else -> -1
                    }
                    if (start in 1 until b.size) {
                        val type = b[start].toInt() and 0x1f
                        if (type == 5 || type == 7) return true
                        i = start
                        continue
                    }
                }
                i++
            }
            return false
        }
    }
}
