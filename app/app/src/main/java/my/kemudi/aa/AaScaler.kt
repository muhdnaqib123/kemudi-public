package my.kemudi.aa

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import my.kemudi.video.Compositor
import my.kemudi.session.Diag
import kotlin.concurrent.thread

/**
 * Turns Android Auto's stream into the car's own screen size: decode, crop the margins,
 * scale on the GPU into [output] (the car's video encoder, or the on-phone preview).
 */
class AaScaler(private val feed: AaVideoFeed, private val p: AaProfile, output: Surface) {
    private val compositor = Compositor(p.carW, p.carH, 0, p.videoW, p.videoH, p.cropX, p.cropY)
    @Volatile private var running = true
    @Volatile var decoded = 0L
        private set

    /** Lets the session throttle drawing while the car is behind. */
    fun gate(f: () -> Boolean) { compositor.gate = f }

    val skipped: Long get() = compositor.skipped

    init {
        compositor.start(output)
        feed.startConsumer()
        thread(name = "kemudi-aa-skala") {
            // A decoder error (often another app taking the hardware) used to end this thread and leave
            // the car on a frozen picture for the rest of the drive.
            while (running) {
                loop()
                if (running) {
                    Thread.sleep(300)
                    feed.startConsumer()
                    Diag.log("Android Auto decoder restarted")
                }
            }
        }
        Diag.log("Android Auto scaled: ${p.describe()}")
    }

    /** New encoder after a rebuild: draw into it from the next frame on. */
    fun setOutput(s: Surface) = compositor.setOutput(s)

    fun release() {
        running = false
        compositor.release()
    }

    private fun loop() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY)
        var codec: MediaCodec? = null
        try {
            val c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec = c
            val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, p.videoW, p.videoH).apply {
                // Show each decoded frame immediately instead of buffering for smooth playback.
                if (android.os.Build.VERSION.SDK_INT >= 30) setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                setInteger(MediaFormat.KEY_PRIORITY, 0)
            }
            c.configure(fmt, compositor.input, null, 0)
            c.start()
            val info = MediaCodec.BufferInfo()
            while (running) {
                val nal = feed.next(50)
                if (nal != null) {
                    var queued = false
                    while (running && !queued) {
                        val i = c.dequeueInputBuffer(10_000)
                        if (i >= 0) {
                            val b = c.getInputBuffer(i)!!
                            b.clear(); b.put(nal)
                            // SPS (NAL type 7) goes in as codec config; some decoders drop it otherwise.
                            val flags = if (nalType(nal) == 7) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0
                            c.queueInputBuffer(i, 0, nal.size, System.nanoTime() / 1000, flags)
                            queued = true
                        }
                        drain(c, info)
                    }
                }
                drain(c, info)
            }
        } catch (e: Exception) {
            if (running) Diag.log("Android Auto scaler failed: ${e.javaClass.simpleName} ${e.message}")
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
        }
    }

    private fun nalType(b: ByteArray): Int {
        val start = when {
            b.size > 4 && b[0].toInt() == 0 && b[1].toInt() == 0 && b[2].toInt() == 0 && b[3].toInt() == 1 -> 4
            b.size > 3 && b[0].toInt() == 0 && b[1].toInt() == 0 && b[2].toInt() == 1 -> 3
            else -> return -1
        }
        return b[start].toInt() and 0x1f
    }

    private fun drain(c: MediaCodec, info: MediaCodec.BufferInfo) {
        while (true) {
            val o = c.dequeueOutputBuffer(info, 0)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
            if (o < 0) return
            c.releaseOutputBuffer(o, true)
            decoded++
        }
    }
}
