package my.kemudi.wire

import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal fun le(size: Int): ByteBuffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

internal fun leWrap(b: ByteArray): ByteBuffer = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)

/** Reads exactly [n] bytes or throws. A zero-length read returns an empty array. */
fun InputStream.readExact(n: Int): ByteArray {
    val out = ByteArray(n)
    var got = 0
    while (got < n) {
        val r = read(out, got, n - got)
        if (r < 0) throw EOFException("stream ended after $got of $n bytes")
        got += r
    }
    return out
}

fun hex(v: Int): String = "0x" + Integer.toHexString(v)
