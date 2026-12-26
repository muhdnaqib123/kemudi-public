package my.kemudi.aa

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import my.kemudi.session.AaState
import my.kemudi.session.Diag
import java.util.Calendar
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/** Kemudi acting as an Android Auto head unit for the Android Auto app on the same phone. */
class AaSession(
    private val ctx: Context,
    private val link: AaLink,
    val video: AaVideoFeed,
    val profile: AaProfile,
    private val onStateCb: (String) -> Unit,
    private val onEnd: (String) -> Unit,
) {
    @Volatile private var running = true
    @Volatile private var secured = false
    @Volatile var stage: String = AaState.CONNECTING
        private set

    private fun onState(st: String) { stage = st; onStateCb(st) }
    private val audio = HashMap<Int, AudioOut>()
    private val sessions = HashMap<Int, Int>()
    private val focus = AudioFocus()
    /** Android Auto is sending music right now. */
    private var musicPlaying = false
    /** Current music volume, kept so a music track opened while Maps talks also starts lowered. */
    private var mediaLevel = 1f

    fun start() = thread(name = "kemudi-aa") {
        try {
            run()
            onEnd("Android Auto ended")
        } catch (e: Exception) {
            if (running) {
                Diag.log("Android Auto disconnected at '$stage': ${e.javaClass.simpleName} ${e.message ?: ""}")
                onEnd(if (e is java.net.SocketTimeoutException) "$STUCK_PREFIX ($stage)" else (e.message ?: e.javaClass.simpleName))
            }
        } finally {
            stop()
        }
    }

    fun stop() {
        val wasUp = running && secured
        running = false
        // Say goodbye first. A bare close leaves Android Auto's server holding the dead session
        // (CLOSE_WAIT) and it stops accepting new ones until it is restarted.
        if (wasUp) thread(name = "kemudi-aa-bye") {
            runCatching { link.send(Aa.CH_CONTROL, Aa.BYEBYE_REQUEST, byteArrayOf(0x08, 0x01)) }
        }.join(500)
        link.close()
        // Otherwise a session that ends while Android Auto listens leaves the phone recording.
        if (micSession != 0) mic.stop()
        synchronized(audio) { audio.values.forEach { it.release() }; audio.clear() }
    }

    private fun run() {
        // Every sound chunk passes through this thread. At normal priority a busy video pipeline starves it.
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
        onState(AaState.HANDSHAKE)
        // Until video starts, any 10 s silence from Android Auto means the server is stuck.
        link.readTimeout(10_000)
        link.sendPlain(Aa.CH_CONTROL, Aa.VERSION_REQUEST, Aa.version(1, 7))
        val v = link.read()
        if (v.id != Aa.VERSION_RESPONSE || v.body.size < 6) throw IllegalStateException("no version reply")
        val status = ((v.body[4].toInt() and 0xff) shl 8) or (v.body[5].toInt() and 0xff)
        Diag.log("Android Auto version ${v.body[1]}.${v.body[3]}, status $status")
        link.handshake(ctx)
        secured = true
        Diag.log("Android Auto: secure link ok")
        link.sendPlain(Aa.CH_CONTROL, Aa.AUTH_COMPLETE, Aa.authComplete())
        while (running) handle(link.read())
    }

    private fun handle(m: AaLink.Message) {
        if (m.channel == Aa.CH_CONTROL && m.flags and AaLink.CONTROL == 0) return control(m)
        when (m.id) {
            Aa.CHANNEL_OPEN_REQUEST -> {
                link.send(m.channel, Aa.CHANNEL_OPEN_RESPONSE, Aa.status(), control = true)
                return
            }
        }
        when (m.channel) {
            Aa.CH_VIDEO -> videoMessage(m)
            Aa.CH_SENSOR -> sensorMessage(m)
            Aa.CH_INPUT -> if (m.id == Aa.KEY_BINDING_REQUEST) link.send(m.channel, Aa.KEY_BINDING_RESPONSE, Aa.status())
            Aa.CH_MIC -> micMessage(m)
            Aa.CH_AUDIO_MEDIA, Aa.CH_AUDIO_GUIDANCE, Aa.CH_AUDIO_SYSTEM -> audioMessage(m)
            else -> Diag.log("Android Auto: message ${m.id} on channel ${m.channel}")
        }
    }

    private fun control(m: AaLink.Message) {
        when (m.id) {
            Aa.DISCOVERY_REQUEST -> {
                val r = ProtoReader(m.body)
                Diag.log("Android Auto phone: ${r.string(5)}")
                link.send(Aa.CH_CONTROL, Aa.DISCOVERY_RESPONSE, Aa.discoveryResponse(profile))
                onState(AaState.OPENING)
            }
            Aa.PING_REQUEST -> link.send(Aa.CH_CONTROL, Aa.PING_RESPONSE, Aa.pingResponse(ProtoReader(m.body).int(1)))
            Aa.AUDIO_FOCUS_REQUEST -> {
                val req = ProtoReader(m.body).int(1).toInt()
                val state = focus.request(req, musicPlaying)
                Diag.log("audio focus request $req -> state $state, music ${if (musicPlaying) "playing" else "stopped"}")
                // Maps talks over the music: lower the music ourselves, so two full-scale streams
                // do not add up and clip.
                duckMedia(if (focus.ducked) DUCKED else 1f)
                link.send(Aa.CH_CONTROL, Aa.AUDIO_FOCUS_NOTIFICATION, Aa.audioFocus(state))
            }
            Aa.NAV_FOCUS_REQUEST -> link.send(Aa.CH_CONTROL, Aa.NAV_FOCUS_NOTIFICATION, Aa.navFocus())
            Aa.BYEBYE_REQUEST -> {
                link.send(Aa.CH_CONTROL, Aa.BYEBYE_RESPONSE)
                running = false
            }
            Aa.VOICE_SESSION, Aa.PING_RESPONSE -> Unit
            else -> Diag.log("Android Auto: command ${m.id}")
        }
    }

    private fun videoMessage(m: AaLink.Message) {
        when (m.id) {
            Aa.MEDIA_SETUP -> {
                link.send(m.channel, Aa.MEDIA_CONFIG, Aa.mediaConfig(8))
                link.send(m.channel, Aa.VIDEO_FOCUS_NOTIFICATION, Aa.videoFocus(projected = true, unsolicited = false))
            }
            Aa.MEDIA_START -> {
                sessions[m.channel] = ProtoReader(m.body).int(1).toInt()
                link.readTimeout(0)
                onState(AaState.VIDEO)
                Diag.log("Android Auto video started: ${profile.describe()}")
            }
            Aa.MEDIA_CODEC_CONFIG -> {
                Diag.log("Android Auto codec config ${m.body.size} bytes: ${head(m.body)}")
                video.onConfig(m.body)
                ack(m.channel)
            }
            Aa.MEDIA_DATA -> {
                if (video.framesIn < 3) Diag.log("Android Auto frame ${m.body.size} bytes: ${head(m.body)}")
                val nal = annexB(m.body)
                if (nal != null) video.onFrame(nal) { runCatching { ack(m.channel) } } else ack(m.channel)
            }
            Aa.VIDEO_FOCUS_REQUEST ->
                link.send(m.channel, Aa.VIDEO_FOCUS_NOTIFICATION, Aa.videoFocus(projected = true, unsolicited = false))
            Aa.MEDIA_STOP -> Diag.log("Android Auto stopped video")
            else -> Unit
        }
    }

    private fun head(b: ByteArray) = b.take(24).joinToString("") { "%02x".format(it) }

    /** Media data carries an 8-byte timestamp before the H.264 bytes. Find where Annex-B starts. */
    private fun annexB(b: ByteArray): ByteArray? {
        fun startsAt(i: Int) = i + 3 < b.size && b[i].toInt() == 0 && b[i + 1].toInt() == 0 &&
            (b[i + 2].toInt() == 1 || (b[i + 2].toInt() == 0 && b[i + 3].toInt() == 1))
        // The timestamp itself can begin with 00 00 01, so check offset 8 first.
        return when {
            startsAt(8) -> b.copyOfRange(8, b.size)
            startsAt(0) -> b
            else -> null
        }
    }

    private fun ack(channel: Int) = link.send(channel, Aa.MEDIA_ACK, Aa.ack(sessions[channel] ?: 0))

    private fun sensorMessage(m: AaLink.Message) {
        if (m.id != Aa.SENSOR_REQUEST) return
        val type = ProtoReader(m.body).int(1).toInt()
        link.send(m.channel, Aa.SENSOR_RESPONSE, Aa.status())
        when (type) {
            Aa.SENSOR_DRIVING_STATUS -> link.send(m.channel, Aa.SENSOR_BATCH, Aa.drivingStatusUnrestricted())
            Aa.SENSOR_NIGHT_MODE -> {
                val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                val night = my.kemudi.session.Prefs.nightAuto(ctx) && (h >= 19 || h < 7)
                link.send(m.channel, Aa.SENSOR_BATCH, Aa.nightMode(night))
            }
        }
    }

    private fun audioMessage(m: AaLink.Message) {
        when (m.id) {
            Aa.MEDIA_SETUP -> link.send(m.channel, Aa.MEDIA_CONFIG, Aa.mediaConfig(8))
            Aa.MEDIA_START -> {
                sessions[m.channel] = ProtoReader(m.body).int(1).toInt()
                if (m.channel == Aa.CH_AUDIO_MEDIA) musicPlaying = true
                out(m.channel)
                Diag.log("Android Auto audio started on channel ${m.channel}")
            }
            Aa.MEDIA_DATA -> {
                if (m.body.size > 8) {
                    out(m.channel)?.write(m.body.copyOfRange(8, m.body.size))
                }
                ack(m.channel)
            }
            // Keep the track and let it play out: Android Auto stops and restarts a stream every time
            // Maps or a notification asks for focus, and recreating an AudioTrack each time adds a
            // click and a latency spike. Tracks are released with the session.
            Aa.MEDIA_STOP -> {
                if (m.channel == Aa.CH_AUDIO_MEDIA) musicPlaying = false
                Diag.log("Android Auto audio stopped on channel ${m.channel}")
                synchronized(audio) { audio[m.channel]?.end() }
            }
            else -> Unit
        }
    }

    private fun out(channel: Int): AudioOut? = synchronized(audio) {
        audio[channel] ?: Aa.AUDIO.firstOrNull { it.channel == channel }?.let { a ->
            runCatching { AudioOut(ctx, a) }.onFailure { Diag.log("audio could not open: ${it.message}") }.getOrNull()
                ?.also {
                    audio[channel] = it
                    if (channel == Aa.CH_AUDIO_MEDIA) it.duck(mediaLevel)
                }
        }
    }

    /** Real ducking for the focus protocol: the media track drops to [level] while navigation talks. */
    private fun duckMedia(level: Float) {
        synchronized(audio) {
            mediaLevel = level
            audio[Aa.CH_AUDIO_MEDIA]?.duck(level)
        }
    }

    /**
     * Plays one Android Auto audio stream on the phone, aimed at the car's Bluetooth speakers.
     *
     * While Android Auto projects, it reroutes the phone's media sound into itself so it can send it to the
     * head unit (us). A plain media AudioTrack from Kemudi is caught by that same reroute and sent back to
     * Android Auto instead of the speakers, so nothing is heard. Two guards: refuse capture of our track,
     * and pin it to the Bluetooth A2DP device when the car is connected over Bluetooth.
     */
    private class AudioOut(ctx: Context, private val a: Aa.Audio) {
        private val am = ctx.getSystemService(android.media.AudioManager::class.java)
        @Volatile private var lastNote = 0L
        @Volatile private var alive = true
        private val track: AudioTrack
        private val pump: AudioPump
        private val devices: android.media.AudioDeviceCallback
        /** 2 bytes per sample, so a chunk that is not a whole number of frames must be carried
         *  over. Writing a partial frame makes AudioTrack drop the tail and click at every chunk. */
        private val frameBytes = 2 * a.channels
        private var carry = ByteArray(0)

        init {
            val usage = when (a.streamType) {
                1 -> AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
                2 -> AudioAttributes.USAGE_ASSISTANCE_SONIFICATION
                else -> AudioAttributes.USAGE_MEDIA
            }
            val mask = if (a.channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
            val fmt = AudioFormat.Builder().setSampleRate(a.rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(mask).build()
            val min = AudioTrack.getMinBufferSize(a.rate, mask, AudioFormat.ENCODING_PCM_16BIT)
            // 250 ms of slack: the car delivers audio in bursts, and the video encoder shares the CPU.
            val want = a.rate * frameBytes / 4
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder().setUsage(usage)
                        .setContentType(if (usage == AudioAttributes.USAGE_MEDIA) AudioAttributes.CONTENT_TYPE_MUSIC else AudioAttributes.CONTENT_TYPE_SPEECH)
                        .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
                        .build(),
                )
                .setAudioFormat(fmt)
                .setBufferSizeInBytes(maxOf(min * 4, want))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            // By default a stopped track stays silent until its whole buffer is full again, and over
            // Bluetooth that buffer is large. Start on a small part of it, keep the rest as slack.
            if (android.os.Build.VERSION.SDK_INT >= 31) runCatching { track.setStartThresholdInFrames(a.rate * START_MS / 1000) }
            val bt = route(ctx)
            // The car's Bluetooth often connects after the cable, or drops and comes back.
            devices = object : android.media.AudioDeviceCallback() {
                override fun onAudioDevicesAdded(d: Array<out android.media.AudioDeviceInfo>) { change(d) }
                override fun onAudioDevicesRemoved(d: Array<out android.media.AudioDeviceInfo>) { change(d) }
                private fun change(d: Array<out android.media.AudioDeviceInfo>) {
                    if (alive && d.any { it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }) route(ctx)
                }
            }
            am.registerAudioDeviceCallback(devices, android.os.Handler(android.os.Looper.getMainLooper()))
            pump = AudioPump(object : PcmSink {
                override fun write(b: ByteArray, off: Int, len: Int) =
                    runCatching { track.write(b, off, len) }.getOrDefault(AudioTrack.ERROR)
                override fun play() { runCatching { track.play() } }
                override fun stop() { runCatching { track.stop() } }
            }) { Diag.log("audio ${name()}: $it") }
            Diag.log("audio ${name()}: ${a.rate} Hz ${a.channels}ch, buffer ${maxOf(min * 4, want)} bytes, car Bluetooth " +
                (if (bt != null) "found (${bt.productName})" else "NOT FOUND, sound plays on the phone"))
            thread(name = "kemudi-audio-${a.channel}") {
                // Audio must outrank the H.264 encoder, or a busy car screen starves the buffer.
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
                var lastUnder = 0
                pump.loop {
                    val now = System.currentTimeMillis()
                    if (now - lastNote > 10_000) {
                        lastNote = now
                        val under = track.underrunCount
                        val drop = if (under != lastUnder) " UNDERRUN +${under - lastUnder}" else ""
                        lastUnder = under
                        Diag.log("audio ${name()}: ${pump.bytes / 1024} KB played, underruns $under$drop, " +
                            "output ${track.routedDevice?.let { typeName(it.type) } ?: "unknown"}")
                    }
                }
            }
        }

        /** Aims the track at the car's Bluetooth when it is connected, and says so in the UI. */
        private fun route(ctx: Context): android.media.AudioDeviceInfo? {
            val bt = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
                .firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
            runCatching { track.setPreferredDevice(bt) }
            if (bt != null) my.kemudi.session.Prefs.markCarBluetooth(ctx)
            Diag.update { it.copy(audioOut = if (bt != null) "Car Bluetooth" else "Phone speaker") }
            return bt
        }

        private fun name() = when (a.channel) {
            Aa.CH_AUDIO_MEDIA -> "music"
            Aa.CH_AUDIO_GUIDANCE -> "navigation"
            else -> "system"
        }

        private fun typeName(t: Int) = when (t) {
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth"
            android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "phone speaker"
            android.media.AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> "Android Auto (loop, no sound)"
            android.media.AudioDeviceInfo.TYPE_USB_ACCESSORY, android.media.AudioDeviceInfo.TYPE_USB_DEVICE -> "USB"
            else -> "type $t"
        }

        /** Aligns to whole frames, then queues. */
        fun write(b: ByteArray) {
            if (!alive) return
            val all = if (carry.isEmpty()) b else carry + b
            val usable = all.size - all.size % frameBytes
            if (usable <= 0) {
                carry = all
                return
            }
            carry = all.copyOfRange(usable, all.size)
            val chunk = if (usable == all.size) all else all.copyOfRange(0, usable)
            pump.offer(chunk)
        }

        /** Android Auto stopped this stream. */
        fun end() = pump.end()

        /** Volume duck for the audio-focus protocol: [DUCKED] while guidance talks, 1f when it ends. */
        fun duck(level: Float) {
            runCatching { track.setVolume(level) }
        }

        fun release() {
            alive = false
            carry = ByteArray(0)
            pump.close()
            am.unregisterAudioDeviceCallback(devices)
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    // ---- microphone ----

    /** Android Auto's voice input: open on demand, stream PCM, close when it stops listening. */
    private val mic by lazy {
        AaMic(ctx, onChunk = { pcm -> sendMic(pcm) }, onLevel = { lv ->
            if (lv != Diag.snap.micLevel) Diag.update { it.copy(micLevel = lv) }
        })
    }

    private var micSession = 0
    private var micUnacked = java.util.concurrent.atomic.AtomicInteger(0)
    private var micFrames = 0L
    private var micDropped = 0L
    private val micBase = System.nanoTime()

    private fun micMessage(m: AaLink.Message) {
        when (m.id) {
            Aa.MIC_REQUEST -> {
                val open = ProtoReader(m.body).bool(1)
                if (open) {
                    micSession = 1
                    val ok = mic.start()
                    if (!ok && !AaMic.allowed(ctx)) {
                        Diag.log("mic: Android Auto asked, but RECORD_AUDIO is not allowed")
                        Diag.update { it.copy(micState = "permission denied") }
                    } else {
                        Diag.update { it.copy(micState = if (ok) "open" else "could not open") }
                    }
                    // status 0 only when we can really listen; otherwise AA falls back to the phone.
                    link.send(m.channel, Aa.MIC_RESPONSE, Aa.micResponse(if (ok) 0 else 1, micSession))
                    Diag.log("mic: Android Auto opened the microphone, answered ${if (ok) "ready" else "unavailable"}")
                } else {
                    mic.stop()
                    micUnacked.set(0)
                    Diag.update { it.copy(micState = "", micLevel = 0) }
                    link.send(m.channel, Aa.MIC_RESPONSE, Aa.micResponse(0, micSession))
                    Diag.log("mic: Android Auto closed the microphone, $micFrames frames sent, $micDropped dropped")
                }
            }
            Aa.MEDIA_ACK -> micUnacked.set(0)
        }
    }

    /** Realtime audio: when Android Auto falls behind, the newest chunk is useless late, so the
     *  oldest is dropped instead of queueing latency the driver would hear as a delay. */
    private fun sendMic(pcm: ByteArray) {
        if (!running) return
        if (micUnacked.get() > 8) {
            micDropped++
            return
        }
        val ts = (System.nanoTime() - micBase) / 1000
        runCatching {
            link.send(Aa.CH_MIC, Aa.MEDIA_DATA, Aa.micData(pcm, ts))
            micUnacked.incrementAndGet()
            micFrames++
        }
    }

    // ---- touch from the car ----

    fun touch(action: Int, x: Int, y: Int, pointer: Int) {
        if (!running) return
        runCatching { link.send(Aa.CH_INPUT, Aa.INPUT_REPORT, Aa.touch(action, x, y, pointer)) }
    }
}

/** Sound collected before a stopped track starts again. */
private const val START_MS = 120

/** Music volume while Maps talks. */
private const val DUCKED = 0.2f

const val STUCK_PREFIX = "Android Auto stopped answering"
