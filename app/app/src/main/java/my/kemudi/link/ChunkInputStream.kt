package my.kemudi.link

import java.io.IOException
import java.io.InputStream
import java.util.concurrent.LinkedBlockingQueue

/** Blocking InputStream fed with byte chunks from the link reader thread. */
class ChunkInputStream : InputStream() {
    private val queue = LinkedBlockingQueue<ByteArray>()
    private var current: ByteArray = EMPTY
    private var pos = 0
    @Volatile private var ended = false

    fun push(chunk: ByteArray) {
        if (chunk.isNotEmpty()) queue.put(chunk)
    }

    fun end() {
        ended = true
        queue.put(END)
    }

    private fun fill(): Boolean {
        while (pos >= current.size) {
            val next = queue.take()
            if (next === END) {
                queue.put(END)
                return false
            }
            current = next
            pos = 0
        }
        return true
    }

    override fun read(): Int {
        if (!fill()) return -1
        return current[pos++].toInt() and 0xff
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (!fill()) return -1
        val n = minOf(len, current.size - pos)
        System.arraycopy(current, pos, b, off, n)
        pos += n
        return n
    }

    override fun available(): Int = if (ended) 0 else current.size - pos

    override fun close() {
        if (!ended) end()
    }

    private companion object {
        val EMPTY = ByteArray(0)
        val END = ByteArray(0)
    }
}

class StreamClosedException(msg: String) : IOException(msg)
