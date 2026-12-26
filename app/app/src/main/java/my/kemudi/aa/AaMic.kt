package my.kemudi.aa

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process

/**
 * Microphone capture for Android Auto voice input.
 *
 * Android Auto opens the mic channel when the driver taps the voice button or a message reply is
 * dictated. It wants 16 kHz mono 16-bit PCM in small chunks; 640 bytes is 20 ms, which is what the
 * protocol's own reference implementation uses.
 *
 * VOICE_RECOGNITION, not DEFAULT: it turns off the platform's own noise processing and AGC, because
 * Android Auto runs its own echo cancellation and automatic gain at its end and two stages in a row
 * make the far end sound pumped and hollow.
 */
class AaMic(
    private val ctx: Context,
    private val onChunk: (ByteArray) -> Unit,
    private val onLevel: (Int) -> Unit,
) {
    @Volatile private var running = false
    @Volatile private var record: AudioRecord? = null
    private var thread: Thread? = null

    val isRunning: Boolean get() = running

    companion object {
        const val RATE = 16000
        const val CHUNK = 640
        fun allowed(ctx: Context) =
            ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    /** True when capture actually started. False means no permission or the phone refused the mic. */
    @android.annotation.SuppressLint("MissingPermission") // guarded by allowed(ctx) on the next line
    fun start(): Boolean {
        if (running) return true
        if (!allowed(ctx)) {
            my.kemudi.session.Diag.log("mic: RECORD_AUDIO not granted, refusing to open")
            return false
        }
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) {
            my.kemudi.session.Diag.log("mic: getMinBufferSize failed $min")
            return false
        }
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 2, CHUNK * 8))
        } catch (e: Exception) {
            my.kemudi.session.Diag.log("mic: could not create AudioRecord ${e.javaClass.simpleName} ${e.message ?: ""}")
            return false
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            my.kemudi.session.Diag.log("mic: AudioRecord not initialised")
            runCatching { rec.release() }
            return false
        }
        record = rec
        running = true
        runCatching { rec.startRecording() }.onFailure {
            my.kemudi.session.Diag.log("mic: startRecording failed ${it.message ?: ""}")
            running = false
            runCatching { rec.release() }
            record = null
            return false
        }
        my.kemudi.session.Diag.log("mic: open, $RATE Hz mono, source VOICE_RECOGNITION")
        thread = Thread({ loop(rec) }, "kemudi-mic").apply {
            isDaemon = true
            start()
        }
        return true
    }

    private fun loop(rec: AudioRecord) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val buf = ByteArray(CHUNK)
        var sent = 0L
        var lastNote = 0L
        var peak = 0
        while (running) {
            val n = try {
                rec.read(buf, 0, CHUNK)
            } catch (e: Exception) {
                -1
            }
            if (n <= 0) {
                if (n < 0) my.kemudi.session.Diag.log("mic: read failed $n")
                break
            }
            // Peak level for the UI, so a dead mic looks different from a quiet driver.
            var i = 0
            while (i + 1 < n) {
                val v = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xff)).toShort().toInt()
                val a = if (v < 0) -v else v
                if (a > peak) peak = a
                i += 2
            }
            onLevel(peak * 100 / 32768)
            onChunk(if (n == CHUNK) buf.copyOf() else buf.copyOf(n))
            sent += n
            val now = System.currentTimeMillis()
            if (now - lastNote > 10_000) {
                lastNote = now
                my.kemudi.session.Diag.log("mic: ${sent / 1024} KB captured, peak $peak")
                peak = 0
            }
        }
        running = false
    }

    fun stop() {
        running = false
        thread?.let { runCatching { it.join(400) } }
        thread = null
        val rec = record
        record = null
        if (rec != null) {
            runCatching { rec.stop() }
            runCatching { rec.release() }
            my.kemudi.session.Diag.log("mic: closed")
        }
        onLevel(0)
    }
}
