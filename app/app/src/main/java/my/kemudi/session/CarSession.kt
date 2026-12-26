package my.kemudi.session

import android.content.Context
import android.os.Build
import my.kemudi.aa.AaLink
import my.kemudi.aa.AaProfile
import my.kemudi.aa.AaScaler
import my.kemudi.aa.AaSession
import my.kemudi.aa.AaVideoFeed
import my.kemudi.link.AdbLink
import my.kemudi.link.AdbStream
import my.kemudi.video.TestPattern
import my.kemudi.video.VideoEncoder
import my.kemudi.wire.MirrorFrame
import my.kemudi.wire.Pxc
import my.kemudi.wire.hex
import my.kemudi.wire.readExact
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * One connection to the head unit, from the CNXN handshake to the cable being pulled.
 * Shows Android Auto on the car when its head unit server answers, otherwise the Kemudi status screen.
 */
class CarSession(
    private val ctx: Context,
    input: InputStream,
    output: OutputStream,
) {
    private val link = AdbLink(input, output, Diag::log, ::onStream, ::onConnected)
    private val pattern = TestPattern()
    @Volatile private var encoder: VideoEncoder? = null
    @Volatile private var capture: MirrorFrame.Capture? = null
    @Volatile private var alive = true
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    /** Android Auto, when its head unit server answered. Null means the Kemudi status screen is shown. */
    @Volatile private var aa: AaSession? = null
    @Volatile private var aaMode = false
    @Volatile private var aaTried = false

    /** How Android Auto draws for this car. Passthrough only when the car is exactly 800x480. */
    @Volatile private var aaProfile: AaProfile? = null
    @Volatile private var scaler: AaScaler? = null
    private val aaScaled: Boolean get() = aaMode && aaProfile?.passthrough == false

    fun run() {
        try {
            link.run()
        } catch (e: Exception) {
            if (alive) {
                Diag.log("connection lost: ${e.message}")
                Diag.update { it.copy(phase = Phase.ENDED, error = e.message ?: e.javaClass.simpleName) }
            }
        } finally {
            stop()
        }
    }

    fun stop() {
        alive = false
        link.stop()
        aa?.stop()
        aa = null
        scaler?.release()
        scaler = null
        encoder?.release()
        encoder = null
    }

    private fun onConnected(hostId: String, maxData: Int) {
        Diag.update { it.copy(phase = Phase.HANDSHAKE, hostId = hostId) }
    }

    private fun onStream(s: AdbStream) {
        Diag.update { it.copy(channels = it.channels + s.destination) }
        val port = s.destination.substringAfter("tcp:", "").toIntOrNull()
        val job: () -> Unit = when (port) {
            10922 -> { { pxc(s) } }
            10921 -> { { mirrorControl(s) } }
            10920 -> { { mirrorData(s) } }
            else -> { { Diag.log("unsupported channel: ${s.destination}"); s.close() } }
        }
        thread(name = "kemudi-${s.destination}") {
            try {
                job()
            } catch (e: Exception) {
                if (alive && !s.closed) Diag.log("${s.destination}: ${e.message}")
            } finally {
                s.close()
            }
        }
    }

    // ---- control channel (tcp:10922) ----

    private fun pxc(s: AdbStream) {
        val first = Pxc.parse(s.input.readExact(Pxc.HEAD_SIZE))
        if (!first.valid) throw IllegalStateException("bad control head ${hex(first.cmd)}")
        if (first.bodyLength > 0) s.input.readExact(first.bodyLength)
        s.write(Pxc.encode(first.cmd + 1))
        when (first.cmd) {
            Pxc.CHANNEL_C2P -> carRequests(s)
            Pxc.CHANNEL_P2C -> phoneChannel(s)
            else -> {
                Diag.log("control channel ${hex(first.cmd)} opened, ignored")
                drain(s)
            }
        }
    }

    private fun carRequests(s: AdbStream) {
        while (alive && !s.closed) {
            val h = Pxc.parse(s.input.readExact(Pxc.HEAD_SIZE))
            if (!h.valid) throw IllegalStateException("bad control head ${hex(h.cmd)}")
            val body = if (h.bodyLength > 0) s.input.readExact(h.bodyLength) else ByteArray(0)
            val reply: ByteArray? = when (h.cmd) {
                Pxc.CLIENT_INFO -> carInfo(body)
                Pxc.HEARTBEAT -> ByteArray(0)
                else -> {
                    Diag.log("car command ${hex(h.cmd)}, ${body.size} bytes" + preview(redact(body)))
                    ByteArray(0)
                }
            }
            if (reply != null && Pxc.expectsReply(h.cmd)) s.write(Pxc.encode(h.cmd + 1, reply, h.extra))
        }
    }

    private fun carInfo(body: ByteArray): ByteArray {
        val json = runCatching { JSONObject(String(body, Charsets.UTF_8)) }.getOrNull()
        if (json != null) {
            Diag.update {
                it.copy(
                    phase = Phase.CAR_INFO,
                    carName = json.optString("HUName"),
                    carBrand = json.optString("carBrand"),
                    carModel = json.optString("carModel"),
                )
            }
            Diag.log("car info: " + json.keys().asSequence().filter { k -> k !in PRIVATE_KEYS }
                .joinToString { k -> "$k=${json.opt(k)}" })
        } else {
            Diag.log("car info unreadable, ${body.size} bytes")
        }
        return JSONObject().apply {
            put("pxcVersion", "1.0.2")
            put("phoneUUID", phoneId())
            put("phoneBrand", Build.BRAND)
            put("phoneModel", Build.MODEL)
            put("phoneOsVersion", Build.VERSION.SDK_INT.toString())
            put("phoneOs", "Android")
            put("package", ctx.packageName)
            put("versionCode", 1)
            put("token", 0)
            put("supportH264IFrame", true)
            put("supportFunction", 0)
        }.toString().toByteArray(Charsets.UTF_8)
    }

    /** The car disconnects after about five seconds without a heartbeat from the phone. */
    private fun phoneChannel(s: AdbStream) {
        thread(name = "kemudi-heartbeat-reader") {
            runCatching {
                while (alive && !s.closed) {
                    val h = Pxc.parse(s.input.readExact(Pxc.HEAD_SIZE))
                    if (h.bodyLength > 0) s.input.readExact(h.bodyLength)
                }
            }
        }
        while (alive && !s.closed) {
            s.write(Pxc.encode(Pxc.HEARTBEAT))
            Thread.sleep(1000)
        }
    }

    // ---- projection control (tcp:10921) ----

    private fun mirrorControl(s: AdbStream) {
        while (alive && !s.closed) {
            val h = MirrorFrame.parse(s.input.readExact(MirrorFrame.HEAD_SIZE))
            val body = if (h.length > 0) s.input.readExact(h.length) else ByteArray(0)
            when (h.type) {
                MirrorFrame.GET_VERSION ->
                    s.write(MirrorFrame.encode(MirrorFrame.GET_VERSION_REPLY, MirrorFrame.versionReply(), h.token))
                MirrorFrame.HEARTBEAT ->
                    s.write(MirrorFrame.encode(MirrorFrame.HEARTBEAT_REPLY, token = h.token))
                MirrorFrame.CONFIG_CAPTURE -> {
                    val c = MirrorFrame.parseCapture(body)
                    if (!aaTried) {
                        val prof = AaProfile.forCar(c.alignedWidth, c.alignedHeight)
                        aaProfile = prof
                        aaTried = true
                        aaMode = startAndroidAuto(prof)
                    }
                    // Android Auto at exactly the car's size goes straight through; any other size is scaled
                    // to the car's own screen by Kemudi, so the car gets the size it asked for.
                    val prof = aaProfile
                    val sent = if (aaMode && prof != null && prof.passthrough) c.copy(width = prof.videoW, height = prof.videoH) else c
                    applyCapture(c, sent)
                    s.write(MirrorFrame.encode(MirrorFrame.CONFIG_CAPTURE_REPLY, MirrorFrame.captureReply(sent), h.token))
                }
                MirrorFrame.DATA_START -> {
                    encoder?.requestKeyFrame()
                    s.write(MirrorFrame.encode(MirrorFrame.DATA_START_REPLY, token = h.token))
                    Diag.log("car asked to start video")
                }
                MirrorFrame.SCREEN_EVENT -> touch(MirrorFrame.parseTouch(body))
                else -> {
                    Diag.log("screen command ${hex(h.type)} not supported" + preview(body))
                    s.write(MirrorFrame.encode(MirrorFrame.UNSUPPORTED, token = h.token))
                }
            }
        }
    }

    /** Size of the car's own screen, used to map touches. */
    @Volatile private var carScreen: MirrorFrame.Capture? = null

    /** The car may resend the same capture config mid-session; only rebuild when something changed. */
    private fun applyCapture(car: MirrorFrame.Capture, c: MirrorFrame.Capture) {
        carScreen = car
        if (c == capture && (encoder != null || aaMode)) {
            Diag.log("screen config repeated, no change")
            return
        }
        capture = c
        Diag.log("screen config: ${c.width}x${c.height}, fps=${c.wantFps}, encoder=${c.wantEncoder}, " +
            "bitrate=${c.bitRate}, orientation=${c.orientation}")
        Diag.update {
            it.copy(
                capture = "${c.width}x${c.height}",
                videoSize = "${c.alignedWidth}x${c.alignedHeight}",
                pullMode = c.pullMode,
            )
        }
        if (aaMode && !aaScaled) {
            Diag.log("Android Auto: ${c.alignedWidth}x${c.alignedHeight} sent to the car unchanged")
            return
        }
        rebuildEncoder("new config")
    }

    private fun startAndroidAuto(prof: AaProfile): Boolean {
        val l = try {
            AaLink.connect()
        } catch (e: Exception) {
            Diag.log("Android Auto head unit server not answering, showing the Kemudi screen")
            Diag.update { it.copy(aaState = AaState.OFF) }
            pattern.message = "Android Auto is not running. Open Android Auto, tap Start head unit server, then replug the cable."
            return false
        }
        val feed = AaVideoFeed()
        val session = AaSession(ctx, l, feed, prof,
            onStateCb = { st -> Diag.update { it.copy(aaState = st) } },
            onEnd = { why -> aaEnded(why) })
        aa = session
        Prefs.markServerSeen(ctx)
        Prefs.markDevMode(ctx)
        Diag.update { it.copy(aaState = AaState.CONNECTING) }
        session.start()
        return true
    }

    /** Android Auto stopped mid-drive: show the Kemudi screen at the same size so the car link stays up. */
    private fun aaEnded(why: String) {
        if (!alive) return
        aa = null
        aaMode = false
        scaler?.release()
        scaler = null
        val stuck = why.startsWith(my.kemudi.aa.STUCK_PREFIX)
        Diag.update { it.copy(aaState = if (stuck) AaState.STUCK else AaState.LOST, error = why) }
        pattern.message = if (stuck) "Android Auto is stuck. On the phone: force stop Android Auto, open it, tap Start head unit server, replug the cable."
            else "Android Auto stopped. Open Android Auto, tap Start head unit server, then replug the cable."
        rebuildEncoder("Android Auto stopped")
        configSentFor = null
    }

    private val encoderLock = Any()
    @Volatile private var rebuilds = 0

    /** Called on first config, when the encoder dies (often when the camera app takes the hardware codec), or when it stalls. */
    private fun rebuildEncoder(why: String) {
        val c = capture ?: return
        synchronized(encoderLock) {
            if (!alive) return
            encoder?.release()
            encoder = null
            val drawer = if (aaScaled) null else pattern
            // 30 fps unless the car itself asks for a different rate.
            //
            // A pull-mode car asks for frames faster than it needs them (his Saga asks ~37/s), but
            // that is a request ceiling, not a target. Encoding at 40 to "keep one ready" cost 33%
            // more encoder work for duplicate frames, and every duplicate is heat and CPU that the
            // decoder and the GL compositor then have to share. Answering the extra requests with an
            // immediate empty reply is nearly free and the car repeats its last frame, which is
            // exactly how any 30 fps source looks on a faster panel.
            val fps = if (c.wantFps in 1..60) c.wantFps else 30
            val rate = if (c.bitRate in 500_000..20_000_000) c.bitRate else 4_000_000
            var attempt = 0
            while (alive && encoder == null && attempt < 20) {
                attempt++
                try {
                    encoder = VideoEncoder(c.alignedWidth, c.alignedHeight, fps, rate, drawer,
                        sharpChanges = Prefs.quality(ctx) != Prefs.Quality.SMOOTH) { dead, reason ->
                        thread(name = "kemudi-rebuild") { if (encoder === dead) rebuildEncoder(reason) }
                    }.also { it.start() }
                } catch (e: Exception) {
                    Diag.log("video encoder not available yet (${e.javaClass.simpleName}), retry $attempt/20")
                    Thread.sleep(250)
                }
            }
            if (aaScaled) encoder?.let { e ->
                val sc = scaler
                val feed = aa?.video
                val prof = aaProfile
                if (sc != null) sc.setOutput(e.inputSurface)
                else if (feed != null && prof != null) scaler = AaScaler(feed, prof, e.inputSurface)
                // Throttle at the source: a decoded frame the car cannot take yet is thrown away
                // before it reaches the encoder, so the backlog never fills and the link never has
                // to be dropped and restarted from a key frame.
                scaler?.gate { encoder?.room() != false }
            }
            if (why != "new config") {
                rebuilds++
                Diag.update { it.copy(encoderRestarts = rebuilds) }
                Diag.log("video encoder rebuilt ($why)")
            }
        }
    }

    private fun touch(t: MirrorFrame.Touch) {
        val session = aa
        val car = carScreen
        if (session != null && car != null && t.type != MirrorFrame.TOUCH_KEY) {
            val action = when (t.type) {
                MirrorFrame.TOUCH_DOWN -> 0
                MirrorFrame.TOUCH_UP -> 1
                else -> 2
            }
            val p = session.profile
            // Car touch is in the car's reported size; the profile works in the aligned video size.
            val x = p.touchX((t.x.toLong() * p.carW / maxOf(1, car.width)).toInt())
            val y = p.touchY((t.y.toLong() * p.carH / maxOf(1, car.height)).toInt())
            session.touch(action, x, y, t.slot.coerceAtLeast(0))
        }
        pattern.touch(t)
        if (t.type == MirrorFrame.TOUCH_DOWN) Diag.log("touch ${t.x},${t.y}")
        Diag.update { it.copy(touches = it.touches + 1, lastTouch = "${t.x},${t.y}") }
    }

    // ---- video (tcp:10920) ----

    private fun mirrorData(s: AdbStream) {
        Diag.update { it.copy(phase = Phase.VIDEO) }
        Prefs.markCarSeen(ctx)
        Diag.log("video channel open")
        if (aaMode && !aaScaled) {
            aa?.video?.startConsumer()
            configSentFor = null
        } else {
            if (waitForEncoder() == null) return
            // The car can close and reopen the video channel (for example around its own camera view).
            // Every new channel needs codec config and a key frame before ordinary frames.
            configSentFor = null
            encoder?.restartStream()
        }
        if (watchdogStarted.compareAndSet(false, true)) thread(name = "kemudi-watchdog") { watchdog() }
        if (capture?.pullMode != false) pullLoop(s) else pushLoop(s)
    }

    private fun waitForEncoder(): VideoEncoder? {
        repeat(100) {
            encoder?.let { e -> if (e.codecConfigReady()) return e }
            Thread.sleep(50)
        }
        Diag.log("video encoder not ready")
        return null
    }

    /** Encoder that the car last received codec config for. A new encoder needs its own config first. */
    @Volatile private var configSentFor: VideoEncoder? = null
    private val watchdogStarted = AtomicBoolean(false)

    /** Returns the next chunk to send: codec config for a fresh encoder, then frames. */
    private fun nextChunk(waitMs: Long): ByteArray? {
        if (!aaScaled) aa?.let { return it.video.next(waitMs) }
        val e = encoder ?: run { Thread.sleep(waitMs); return null }
        if (configSentFor !== e) {
            if (!e.codecConfigReady()) { Thread.sleep(waitMs); return null }
            configSentFor = e
            return e.codecConfig()
        }
        return e.nextFrame(waitMs)
    }

    /** Rebuilds the encoder if it has produced nothing for 1.5 s while the session is live. */
    private fun watchdog() {
        var carBusyAt = 0L
        var powerAt = 0L
        while (alive) {
            Thread.sleep(500)
            if (System.currentTimeMillis() - powerAt > 60_000) {
                powerAt = System.currentTimeMillis()
                runCatching { Diag.log(Power.describe(ctx)) }
            }
            if (aa != null && !aaScaled) continue
            val e = encoder ?: continue
            val now = System.currentTimeMillis()
            // Frames still waiting: the car stopped asking (its reverse camera, for example), so
            // drawing is paused on purpose. The encoder is fine.
            if (e.queued > 0) carBusyAt = now
            if (!e.failed && now - maxOf(e.lastOutputAt, carBusyAt) > 1500) {
                rebuildEncoder("no frames for 1.5 s")
            }
        }
    }

    /** Pull mode: the car asks for each frame. Answer with a new frame, or "none" after a short wait. */
    private fun pullLoop(s: AdbStream) {
        while (alive && !s.closed) {
            val h = MirrorFrame.parse(s.input.readExact(MirrorFrame.HEAD_SIZE))
            if (h.length > 0) s.input.readExact(h.length)
            if (h.type != MirrorFrame.DATA_NEXT) {
                Diag.log("video channel: ${MirrorFrame.describe(h.type)}")
                continue
            }
            val t0 = System.nanoTime()
            // 8 ms, not 50: the car asks ~37 times a second and Android Auto produces ~30, so a few
            // requests always arrive between frames. Holding each one for up to 50 ms put the reply
            // loop behind by most of a second per second, which is the stutter. An empty answer is
            // cheap and the car repeats its last frame.
            val frame = nextChunk(8)
            s.write(if (frame != null) MirrorFrame.videoChunk(frame) else MirrorFrame.NO_FRAME)
            speed.onRequest(frame != null, (System.nanoTime() - t0) / 1_000_000)
            Diag.update {
                it.copy(
                    frameRequests = it.frameRequests + 1,
                    framesSent = it.framesSent + if (frame != null) 1 else 0,
                    emptyReplies = it.emptyReplies + if (frame == null) 1 else 0,
                )
            }
        }
    }

    /**
     * Measures how fast this head unit really takes frames, and adapts the bitrate to it.
     * Logged every 5 s so a report shows whether delay comes from the car or from Kemudi.
     */
    private val speed = object {
        var windowStart = System.currentTimeMillis()
        var requests = 0
        var sent = 0
        var waitMs = 0L
        var slowWindows = 0
        var rate = 0

        fun onRequest(gotFrame: Boolean, waitedMs: Long) {
            requests++
            if (gotFrame) sent++
            waitMs += waitedMs
            val now = System.currentTimeMillis()
            val span = now - windowStart
            if (span < 5000) return
            val pulls = (requests * 1000 / span).toInt()
            val fps = (sent * 1000 / span).toInt()
            val avgWait = if (requests > 0) waitMs / requests else 0
            val e = encoder
            Diag.log("car speed: asks $pulls/s, gets $fps frames/s, average wait $avgWait ms, " +
                "queue ${e?.queued ?: 0}, dropped ${e?.dropped ?: 0}, skipped ${scaler?.skipped ?: 0}" + (if (rate > 0) ", bitrate ${rate / 1000} kbps" else ""))
            Diag.update { it.copy(carFps = pulls) }
            adapt(pulls, e)
            windowStart = now; requests = 0; sent = 0; waitMs = 0
        }

        // A car that asks for fewer than 20 frames a second is struggling to decode: step the bitrate down.
        // Once it keeps up again, step back up towards what the car asked for.
        // Settings > Video quality: Sharp keeps the car's bitrate, Smooth starts lower and may go lower still.
        fun adapt(pulls: Int, e: VideoEncoder?) {
            val c = capture ?: return
            if (e == null) return
            val q = Prefs.quality(ctx)
            val ceiling = if (c.bitRate in 500_000..20_000_000) c.bitRate else 4_000_000
            val floor = if (q == Prefs.Quality.SMOOTH) 1_000_000 else 1_500_000
            if (rate == 0) {
                rate = if (q == Prefs.Quality.SMOOTH) ceiling * 3 / 5 else ceiling
                if (rate != ceiling) e.setBitRate(rate)
            }
            if (q == Prefs.Quality.SHARP) return
            slowWindows = if (pulls in 1 until 20) slowWindows + 1 else 0
            val top = if (q == Prefs.Quality.SMOOTH) ceiling * 3 / 5 else ceiling
            val next = when {
                slowWindows >= 2 -> maxOf(floor, rate * 3 / 4)
                pulls >= 28 && rate < top -> minOf(top, rate * 5 / 4)
                else -> rate
            }
            if (next != rate) {
                rate = next
                e.setBitRate(rate)
                Diag.log("bitrate set to ${rate / 1000} kbps for this car")
            }
        }
    }

    private fun pushLoop(s: AdbStream) {
        while (alive && !s.closed) {
            val frame = nextChunk(500) ?: continue
            s.write(MirrorFrame.videoChunk(frame))
            Diag.update { it.copy(framesSent = it.framesSent + 1) }
        }
    }

    private fun drain(s: AdbStream) {
        val buf = ByteArray(4096)
        while (alive && s.input.read(buf) >= 0) Unit
    }

    private fun phoneId(): String {
        val p = ctx.getSharedPreferences("kemudi", Context.MODE_PRIVATE)
        return p.getString("phone_id", null) ?: UUID.randomUUID().toString().also {
            p.edit().putString("phone_id", it).apply()
        }
    }

    /** Hides serial numbers and similar ids in JSON bodies before they reach the shareable log. */
    private fun redact(b: ByteArray): ByteArray {
        val json = runCatching { JSONObject(String(b, Charsets.UTF_8)) }.getOrNull() ?: return b
        for (k in json.keys().asSequence().toList()) if (k in PRIVATE_KEYS) json.put(k, "(hidden)")
        return json.toString().toByteArray(Charsets.UTF_8)
    }

    private fun preview(b: ByteArray): String {
        if (b.isEmpty()) return ""
        val t = String(b, Charsets.UTF_8)
        return if (t.all { it.code in 32..126 || it == '\n' }) ": " + t.take(160) else ""
    }

    private companion object {
        /** Car identifiers we keep out of the shareable log. */
        val PRIVATE_KEYS = setOf("HUID", "btAddress", "btPin", "key", "uuid", "licenseId", "sn", "pwd")
    }
}
