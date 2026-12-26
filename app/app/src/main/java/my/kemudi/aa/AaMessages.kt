package my.kemudi.aa

/** Message ids and bodies for the Android Auto projection protocol (head unit side). */
object Aa {
    // control channel message ids
    const val VERSION_REQUEST = 1
    const val VERSION_RESPONSE = 2
    const val SSL = 3
    const val AUTH_COMPLETE = 4
    const val DISCOVERY_REQUEST = 5
    const val DISCOVERY_RESPONSE = 6
    const val CHANNEL_OPEN_REQUEST = 7
    const val CHANNEL_OPEN_RESPONSE = 8
    const val CHANNEL_CLOSE = 9
    const val PING_REQUEST = 11
    const val PING_RESPONSE = 12
    const val NAV_FOCUS_REQUEST = 13
    const val NAV_FOCUS_NOTIFICATION = 14
    const val BYEBYE_REQUEST = 15
    const val BYEBYE_RESPONSE = 16
    const val VOICE_SESSION = 17
    const val AUDIO_FOCUS_REQUEST = 18
    const val AUDIO_FOCUS_NOTIFICATION = 19

    // media channel message ids
    const val MEDIA_DATA = 0
    const val MEDIA_CODEC_CONFIG = 1
    const val MEDIA_SETUP = 0x8000
    const val MEDIA_START = 0x8001
    const val MEDIA_STOP = 0x8002
    const val MEDIA_CONFIG = 0x8003
    const val MEDIA_ACK = 0x8004
    const val MIC_REQUEST = 0x8005
    const val MIC_RESPONSE = 0x8006
    const val VIDEO_FOCUS_REQUEST = 0x8007
    const val VIDEO_FOCUS_NOTIFICATION = 0x8008

    // sensor and input channels
    const val SENSOR_REQUEST = 0x8001
    const val SENSOR_RESPONSE = 0x8002
    const val SENSOR_BATCH = 0x8003
    const val INPUT_REPORT = 0x8001
    const val KEY_BINDING_REQUEST = 0x8002
    const val KEY_BINDING_RESPONSE = 0x8003

    // channel ids this head unit offers
    const val CH_CONTROL = 0
    const val CH_SENSOR = 1
    const val CH_VIDEO = 3
    const val CH_AUDIO_MEDIA = 4
    const val CH_AUDIO_GUIDANCE = 5
    const val CH_AUDIO_SYSTEM = 6
    const val CH_MIC = 7
    const val CH_INPUT = 8

    const val SENSOR_NIGHT_MODE = 10
    const val SENSOR_DRIVING_STATUS = 13

    const val VIDEO_W = 800
    const val VIDEO_H = 480

    class Audio(val channel: Int, val streamType: Int, val rate: Int, val channels: Int)

    val AUDIO = listOf(
        Audio(CH_AUDIO_MEDIA, 3, 48000, 2),
        Audio(CH_AUDIO_GUIDANCE, 1, 16000, 1),
        Audio(CH_AUDIO_SYSTEM, 2, 16000, 1),
    )

    fun version(major: Int, minor: Int): ByteArray = byteArrayOf(
        (major shr 8).toByte(), major.toByte(), (minor shr 8).toByte(), minor.toByte(),
    )

    fun authComplete(): ByteArray = ProtoWriter().int(1, 0).toByteArray()

    /** Everything this head unit offers. Android Auto refuses a head unit without audio sinks and a microphone. */
    fun discoveryResponse(p: AaProfile): ByteArray = ProtoWriter().apply {
        msg(1) {
            int(1, CH_SENSOR)
            msg(2) {
                msg(1) { int(1, SENSOR_DRIVING_STATUS) }
                msg(1) { int(1, SENSOR_NIGHT_MODE) }
            }
        }
        msg(1) {
            int(1, CH_VIDEO)
            msg(3) {
                int(1, 3) // H.264 baseline
                msg(4) {
                    int(1, p.tier) // 1 = 800x480, 2 = 1280x720, 3 = 1920x1080
                    int(2, 2) // 30 fps
                    int(3, p.marginW)
                    int(4, p.marginH)
                    int(5, p.density)
                }
                bool(5, true)
                int(7, 0)
            }
        }
        msg(1) {
            int(1, CH_INPUT)
            msg(4) {
                packed(1, listOf(3, 4, 84, 85, 87, 88))
                msg(2) { int(1, p.videoW); int(2, p.videoH); int(3, 1) }
            }
        }
        for (a in AUDIO) msg(1) {
            int(1, a.channel)
            msg(3) {
                int(1, 1) // PCM
                int(2, a.streamType)
                msg(3) { int(1, a.rate); int(2, 16); int(3, a.channels) }
            }
        }
        msg(1) {
            int(1, CH_MIC)
            msg(5) {
                int(1, 1)
                msg(2) { int(1, 16000); int(2, 16); int(3, 1) }
            }
        }
        int(6, 1) // right-hand drive
        string(14, "Kemudi")
        bool(15, false)
        msg(16) { msg(1) { int(1, 3000); int(2, 1000); int(3, 200); int(4, 5) } }
        msg(17) {
            string(1, "Proton"); string(2, "Saga"); string(3, "2024"); string(4, "kemudi")
            string(5, "Kemudi"); string(6, "Kemudi"); string(7, "1"); string(8, "0.2")
        }
    }.toByteArray()

    fun status(ok: Boolean = true): ByteArray = ProtoWriter().int(1, if (ok) 0 else -1).toByteArray()

    /** Media config: ready, up to [maxUnacked] frames in flight, configuration index 0. */
    fun mediaConfig(maxUnacked: Int): ByteArray = ProtoWriter().int(1, 2).int(2, maxUnacked).int(3, 0).toByteArray()

    fun ack(session: Int): ByteArray = ProtoWriter().int(1, session).int(2, 1).toByteArray()

    fun videoFocus(projected: Boolean, unsolicited: Boolean): ByteArray =
        ProtoWriter().int(1, if (projected) 1 else 2).bool(2, unsolicited).toByteArray()

    /** Tells the phone which focus it holds now, one of the states in [AudioFocus]. */
    fun audioFocus(state: Int): ByteArray = ProtoWriter().int(1, state).bool(2, false).toByteArray()

    fun navFocus(): ByteArray = ProtoWriter().int(1, 2).toByteArray()

    fun pingResponse(timestamp: Long): ByteArray = ProtoWriter().int(1, timestamp).toByteArray()

    fun drivingStatusUnrestricted(): ByteArray = ProtoWriter().msg(13) { int(1, 0) }.toByteArray()

    fun nightMode(night: Boolean): ByteArray = ProtoWriter().msg(10) { bool(1, night) }.toByteArray()

    /**
     * Microphone open answer. status 0 = ready, anything else = this head unit cannot listen.
     * Sent on the mic channel with MIC_RESPONSE, which is the id the reference head unit stack uses
     * for the answer (the request and the answer share the channel).
     */
    fun micResponse(status: Int, session: Int): ByteArray =
        ProtoWriter().int(1, status).int(2, session).toByteArray()

    /** Mic PCM with the 8-byte big-endian microsecond timestamp the protocol puts in front of data. */
    fun micData(pcm: ByteArray, timestampUs: Long): ByteArray {
        val head = ByteArray(8)
        var v = timestampUs
        for (i in 7 downTo 0) {
            head[i] = (v and 0xff).toByte()
            v = v ushr 8
        }
        return head + pcm
    }

    /** Touch: action 0 down, 1 up, 2 move. Coordinates in the full video space (see AaProfile.touchX). */
    fun touch(action: Int, x: Int, y: Int, pointer: Int): ByteArray = ProtoWriter()
        .int(1, System.nanoTime() / 1000)
        .msg(3) {
            msg(1) { int(1, x); int(2, y); int(3, pointer) }
            int(2, 0)
            int(3, action)
        }.toByteArray()

    fun key(code: Int, down: Boolean): ByteArray = ProtoWriter()
        .int(1, System.nanoTime() / 1000)
        .msg(4) { msg(1) { int(1, code); bool(2, down); int(3, 0) } }
        .toByteArray()
}
