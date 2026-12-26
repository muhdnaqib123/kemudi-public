package my.kemudi.aa

import java.util.concurrent.ArrayBlockingQueue

/** The few AudioTrack calls [AudioPump] needs, so its logic can be tested without a phone. */
interface PcmSink {
    /** Bytes accepted, 0 when the track is not accepting data, negative on error. */
    fun write(b: ByteArray, off: Int, len: Int): Int
    fun play()
    /** Stops after everything already written has been heard. */
    fun stop()
}

/**
 * Orders sound, start and stop for one Android Auto stream.
 *
 * Only the thread inside [loop] ever starts, writes or stops the track. The link thread just queues.
 * With both threads changing the track, a write that lost the race against a resume marked a playing
 * track as paused, and the next chunk then threw away the whole queue: a hole in the sound.
 */
class AudioPump(private val sink: PcmSink, capacity: Int = 256, private val log: (String) -> Unit) {
    private val queue = ArrayBlockingQueue<ByteArray>(capacity)
    @Volatile private var alive = true
    @Volatile var bytes = 0L
        private set
    private var playing = false
    private var lastErrorAt = 0L

    /** Queues sound. When full the oldest chunk goes, never the whole queue. */
    fun offer(pcm: ByteArray) {
        if (alive && pcm.isNotEmpty()) put(pcm)
    }

    /** End of the stream: what is queued still plays, so the last word is not cut or replayed later. */
    fun end() {
        if (alive) put(END)
    }

    fun close() {
        alive = false
        queue.clear()
        queue.offer(END)
    }

    private fun put(b: ByteArray) {
        while (!queue.offer(b)) queue.poll()
    }

    /** Runs until [close]. [onChunk] is called after every chunk, for logging. */
    fun loop(onChunk: () -> Unit = {}) {
        while (alive) {
            val b = queue.take()
            if (!alive) return
            if (b === END) {
                if (playing) sink.stop()
                playing = false
                continue
            }
            // Android Auto may send data again without a new start message, so data itself starts the track.
            if (!playing) {
                sink.play()
                playing = true
            }
            writeAll(b)
            onChunk()
        }
    }

    private fun writeAll(b: ByteArray) {
        var off = 0
        var tries = 0
        while (off < b.size && alive) {
            val n = sink.write(b, off, b.size - off)
            if (n > 0) {
                off += n
                bytes += n
                tries = 0
                continue
            }
            if (n < 0 || ++tries > MAX_TRIES) {
                // One lost chunk, not the queue. Logged at most every 5 s: a failing track must not
                // also flood the log.
                val now = System.currentTimeMillis()
                if (now - lastErrorAt > 5000) {
                    lastErrorAt = now
                    log("write returned $n, chunk dropped")
                }
                return
            }
            sink.play()
            Thread.sleep(5)
        }
    }

    private companion object {
        val END = ByteArray(0)
        const val MAX_TRIES = 20
    }
}
