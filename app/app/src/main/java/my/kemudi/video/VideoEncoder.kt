package my.kemudi.video

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.view.Surface
import my.kemudi.session.Diag
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Hardware H.264 encoder fed by drawing on its input surface.
 * Output is Annex-B: codec config once, then frames, starting at a key frame.
 */
class VideoEncoder(
    private val width: Int,
    private val height: Int,
    private val fps: Int,
    private val bitRate: Int,
    /** Null means something else (the car display) draws on [inputSurface]. */
    private val pattern: TestPattern?,
    /** Let a frame that changes the whole screen use more bits instead of going blocky. */
    private val sharpChanges: Boolean,
    private val onFailure: (VideoEncoder, String) -> Unit,
) {
    /** Time of the last encoded output, used by the session watchdog. */
    @Volatile var lastOutputAt: Long = System.currentTimeMillis()
        private set
    @Volatile var failed = false
        private set

    private fun fail(why: String) {
        if (failed || !running) return
        failed = true
        Diag.log("video encoder stopped: $why")
        onFailure(this, why)
    }

    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    private lateinit var surface: Surface
    val inputSurface: Surface get() = surface
    /**
     * Frames waiting for the car. Kept short on purpose: when the head unit decodes slower than we encode,
     * a long queue turns into seconds of delay. Past [MAX_QUEUE] we drop the backlog and restart from the
     * next key frame, so the car always shows what is on screen now.
     */
    private val frames = LinkedBlockingDeque<ByteArray>(MAX_QUEUE + 1)
    @Volatile private var waitKey = false
    @Volatile var dropped = 0L
        private set
    val queued: Int get() = frames.size

    /** True while the car still has room for another frame. Keeps the backlog, and so the delay, short. */
    fun room(): Boolean = running && frames.size < MAX_QUEUE - 1
    @Volatile private var config: ByteArray? = null
    @Volatile private var sawKeyFrame = false
    @Volatile private var running = false

    fun start() {
        try {
            configure()
        } catch (e: Exception) {
            // The caller retries with a new encoder. An unreleased one would keep the hardware busy.
            runCatching { codec.release() }
            throw e
        }
        running = true
        if (pattern != null) thread(name = "kemudi-draw") { drawLoop() }
        thread(name = "kemudi-encode") { drainLoop() }
    }

    private fun configure() {
        var mode = "steady bitrate"
        if (sharpChanges) {
            try {
                val f = format()
                mode = allowBursts(f)
                codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            } catch (e: Exception) {
                Diag.log("video encoder refused the sharper settings (${e.javaClass.simpleName}), using steady bitrate")
                mode = "steady bitrate"
                codec.reset()
                codec.configure(format(), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
        } else codec.configure(format(), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        surface = codec.createInputSurface()
        codec.start()
        Diag.log("video encoder started: ${width}x$height, $fps fps, ${bitRate / 1000} kbps, $mode")
    }

    /**
     * Switching apps replaces the whole picture at once. At a constant bitrate that one frame gets the
     * same bits as a still one, so it comes out blocky and sharpens over the next second. Variable
     * bitrate, plus a limit on how coarse a frame may get, spends the bits when they are needed.
     */
    private fun allowBursts(f: MediaFormat): String {
        val caps = codec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val vbr = MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
        if (!caps.encoderCapabilities.isBitrateModeSupported(vbr)) return "steady bitrate"
        f.setInteger(MediaFormat.KEY_BITRATE_MODE, vbr)
        if (android.os.Build.VERSION.SDK_INT >= 31 &&
            caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_QpBounds)
        ) {
            f.setInteger(MediaFormat.KEY_VIDEO_QP_MAX, MAX_QP)
            return "variable bitrate, QP up to $MAX_QP"
        }
        return "variable bitrate"
    }

    private fun format(): MediaFormat =
        MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            // 1 s, not 2: when the queue is dropped we wait for the next key frame, and that wait is
            // a frozen picture. Halving it halves the worst freeze.
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
            setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel41)
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L / fps)
            // Ask the encoder to hand out each frame as soon as it is done, and to run at real-time priority.
            if (android.os.Build.VERSION.SDK_INT >= 30) setInteger(MediaFormat.KEY_LATENCY, 1)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
        }

    fun codecConfigReady(): Boolean = config != null

    fun codecConfig(): ByteArray = config ?: ByteArray(0)

    /** Next encoded frame, or null if none arrives within [waitMs]. */
    fun nextFrame(waitMs: Long): ByteArray? = frames.poll(waitMs, TimeUnit.MILLISECONDS)

    fun requestKeyFrame() {
        if (!running) return
        runCatching {
            codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        }
    }

    /**
     * The car opened a new video channel: whatever was queued for the old one refers to pictures the
     * car's fresh decoder never saw, and shows as blocks. Start again from a key frame.
     */
    fun restartStream() {
        synchronized(frames) {
            waitKey = true
            dropped += frames.size
            frames.clear()
        }
        requestKeyFrame()
    }

    fun release() {
        if (!running) return
        running = false
        runCatching { codec.signalEndOfInputStream() }
        Thread.sleep(50)
        runCatching { codec.stop() }
        runCatching { codec.release() }
        runCatching { surface.release() }
        frames.clear()
    }

    private fun drawLoop() {
        val period = 1000L / fps
        while (running) {
            val t0 = System.currentTimeMillis()
            try {
                val c = surface.lockHardwareCanvas()
                try {
                    pattern!!.draw(c, width, height)
                } finally {
                    surface.unlockCanvasAndPost(c)
                }
            } catch (e: Exception) {
                fail("drawing failed (${e.javaClass.simpleName}: ${e.message})")
                return
            }
            val left = period - (System.currentTimeMillis() - t0)
            if (left > 0) Thread.sleep(left)
        }
    }

    private fun drainLoop() {
        val info = MediaCodec.BufferInfo()
        while (running) {
            val idx = try {
                codec.dequeueOutputBuffer(info, 100_000)
            } catch (e: Exception) {
                fail(describe(e))
                return
            }
            if (idx < 0) continue
            lastOutputAt = System.currentTimeMillis()
            val buf = try {
                codec.getOutputBuffer(idx)
            } catch (e: Exception) {
                fail(describe(e))
                return
            }
            if (buf != null && info.size > 0) {
                val out = ByteArray(info.size)
                buf.position(info.offset)
                buf.get(out)
                val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                val isKey = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                synchronized(frames) { when {
                    isConfig -> config = out
                    !sawKeyFrame && !isKey -> Unit
                    waitKey && !isKey -> dropped++
                    else -> {
                        sawKeyFrame = true
                        if (isKey) waitKey = false
                        if (frames.size >= MAX_QUEUE) {
                            // The car is behind. A P-frame cannot be skipped on its own, so drop the
                            // whole backlog and resume at the next key frame.
                            dropped += frames.size
                            frames.clear()
                            if (!isKey) {
                                waitKey = true
                                dropped++
                                requestKeyFrame()
                            } else frames.offerLast(out)
                        } else frames.offerLast(out)
                    }
                } }
            }
            runCatching { codec.releaseOutputBuffer(idx, false) }
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
        }
    }

    /** Lower the bitrate on a head unit that cannot keep up; a smaller stream decodes faster. */
    fun setBitRate(bps: Int) {
        if (!running) return
        runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bps) }) }
    }

    private fun describe(e: Exception): String {
        if (e is MediaCodec.CodecException) {
            val code = e.errorCode
            val reason = if (code == MediaCodec.CodecException.ERROR_RECLAIMED) "taken by another app" else "code $code"
            return "encoder $reason (pulih=${e.isRecoverable}, sementara=${e.isTransient})"
        }
        return "${e.javaClass.simpleName}: ${e.message}"
    }

    companion object {
        const val MAX_QUEUE = 3
        /** H.264 quantiser limit, 51 is the coarsest. Blocks get easy to see above the high 30s. */
        private const val MAX_QP = 38
    }
}
