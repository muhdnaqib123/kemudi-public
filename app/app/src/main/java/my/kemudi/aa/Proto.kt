package my.kemudi.aa

import java.io.ByteArrayOutputStream

/** Minimal protobuf writer. Fields must be written in ascending field-number order to match the reference encoding. */
class ProtoWriter {
    private val out = ByteArrayOutputStream()

    private fun varint(v: Long) {
        var x = v
        while (true) {
            if (x and 0x7FL.inv() == 0L) { out.write(x.toInt()); return }
            out.write(((x and 0x7F) or 0x80).toInt())
            x = x ushr 7
        }
    }

    private fun tag(field: Int, wire: Int) = varint(((field shl 3) or wire).toLong())

    fun int(field: Int, v: Long): ProtoWriter { tag(field, 0); varint(v); return this }
    fun int(field: Int, v: Int): ProtoWriter = int(field, v.toLong())
    fun bool(field: Int, v: Boolean): ProtoWriter = int(field, if (v) 1L else 0L)
    fun bytes(field: Int, v: ByteArray): ProtoWriter { tag(field, 2); varint(v.size.toLong()); out.write(v); return this }
    fun string(field: Int, v: String): ProtoWriter = bytes(field, v.toByteArray(Charsets.UTF_8))
    fun msg(field: Int, build: ProtoWriter.() -> Unit): ProtoWriter = bytes(field, ProtoWriter().apply(build).toByteArray())
    fun packed(field: Int, values: List<Int>): ProtoWriter {
        val p = ProtoWriter()
        values.forEach { p.varint(it.toLong()) }
        return bytes(field, p.toByteArray())
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}

/** Minimal protobuf reader: varint and length-delimited fields; fixed fields are skipped. */
class ProtoReader(private val b: ByteArray) {
    private val ints = HashMap<Int, MutableList<Long>>()
    private val blobs = HashMap<Int, MutableList<ByteArray>>()

    init {
        var i = 0
        fun varint(): Long {
            var shift = 0
            var r = 0L
            while (i < b.size) {
                val c = b[i++].toInt() and 0xff
                r = r or ((c and 0x7f).toLong() shl shift)
                if (c and 0x80 == 0) return r
                shift += 7
            }
            return r
        }
        while (i < b.size) {
            val key = varint()
            val field = (key ushr 3).toInt()
            when ((key and 7).toInt()) {
                0 -> ints.getOrPut(field) { mutableListOf() } += varint()
                1 -> i += 8
                2 -> {
                    val n = varint().toInt()
                    if (n < 0 || i + n > b.size) break
                    blobs.getOrPut(field) { mutableListOf() } += b.copyOfRange(i, i + n)
                    i += n
                }
                5 -> i += 4
                else -> break
            }
        }
    }

    fun int(field: Int, def: Long = 0): Long = ints[field]?.firstOrNull() ?: def
    fun bool(field: Int): Boolean = int(field) != 0L
    fun bytes(field: Int): ByteArray? = blobs[field]?.firstOrNull()
    fun string(field: Int): String = bytes(field)?.toString(Charsets.UTF_8) ?: ""
    fun has(field: Int): Boolean = ints.containsKey(field) || blobs.containsKey(field)
}
