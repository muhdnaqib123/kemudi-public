package my.kemudi.session

import android.os.Handler
import android.os.Looper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

enum class Phase { IDLE, CABLE, HANDSHAKE, CAR_INFO, VIDEO, ENDED, ERROR }

/** Android Auto states shared by the session, the UI and the report. */
object AaState {
    const val NONE = ""
    const val OFF = "off"
    const val CONNECTING = "connecting"
    const val HANDSHAKE = "handshake"
    const val OPENING = "opening channels"
    const val VIDEO = "video"
    const val LOST = "disconnected"
    /** The head unit server is listening but no longer answers. Only a force stop clears it. */
    const val STUCK = "stuck"
}

/** Everything the UI and the support log need to know about the current session. */
data class Snapshot(
    val phase: Phase = Phase.IDLE,
    val accessory: String = "",
    val hostId: String = "",
    val carName: String = "",
    val carBrand: String = "",
    val carModel: String = "",
    val channels: List<String> = emptyList(),
    val capture: String = "",
    val videoSize: String = "",
    val pullMode: Boolean = true,
    val startedAt: Long = 0,
    val framesSent: Long = 0,
    val frameRequests: Long = 0,
    val emptyReplies: Long = 0,
    val touches: Long = 0,
    val lastTouch: String = "",
    val encoderRestarts: Int = 0,
    /** Frames per second the head unit actually asks for, measured over 5 s. */
    val carFps: Int = 0,
    /** One of [AaState]. */
    val aaState: String = AaState.NONE,
    /** Where Android Auto's sound plays: "", "Car Bluetooth" or "Phone speaker". */
    val audioOut: String = "",
    /** Microphone: "", "open" or the reason it could not open. */
    val micState: String = "",
    /** Peak mic level 0-100 while Android Auto is listening. */
    val micLevel: Int = 0,
    val error: String = "",
)

object Diag {
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<(Snapshot) -> Unit>()
    private val lines = ArrayDeque<String>()
    private val clock = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    @Volatile var snap = Snapshot()
        private set

    fun update(f: (Snapshot) -> Snapshot) {
        synchronized(this) { snap = f(snap) }
        tellListeners()
    }

    /** Called for every frame sent to the car: with the app off screen, do not wake the main thread for nothing. */
    private fun tellListeners() {
        if (listeners.isEmpty()) return
        val s = snap
        main.post { listeners.forEach { it(s) } }
    }

    fun reset(accessory: String) = update {
        Snapshot(phase = Phase.CABLE, accessory = accessory, startedAt = System.currentTimeMillis())
    }

    /** Reports get pasted into chat, so a licence key in a log line must never leave the phone. */
    private val KEY_RE = Regex("KM-[A-Za-z0-9_-]{6,}")

    fun log(msg: String) {
        val safe = KEY_RE.replace(msg) { m ->
            val k = m.value.uppercase()
            if (k.length <= 8) k
            else k.take(3) + "•".repeat((k.length - 7).coerceAtLeast(4)) +
                k.filter { it != '-' }.takeLast(4)
        }
        // SimpleDateFormat is not thread safe, and every session thread logs. Queue the file write under
        // the same lock so the file keeps the same order.
        synchronized(lines) {
            val line = clock.format(Date()) + "  " + safe
            lines.addLast(line)
            while (lines.size > 800) lines.removeFirst()
            file?.let { f -> disk.execute { runCatching { f.appendText(line + "\n") } } }
        }
        android.util.Log.i("Kemudi", safe)
        tellListeners()
    }

    /** Log also goes to a file so a report can still be sent after the app was closed. */
    @Volatile private var file: java.io.File? = null
    /** Storage can stall for a long time, and sound and video threads log: never write on theirs. */
    private val disk = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "kemudi-log").apply { isDaemon = true } }

    fun init(dir: java.io.File) {
        val f = java.io.File(dir, "kemudi-log.txt")
        if (f.length() > 512 * 1024) f.renameTo(java.io.File(dir, "kemudi-log-old.txt"))
        file = f
        if (lines.isEmpty() && f.exists()) runCatching {
            f.readLines().takeLast(200).forEach { lines.addLast(it) }
        }
    }

    fun logText(): String = synchronized(lines) { lines.joinToString("\n") }

    fun recent(n: Int): List<String> = synchronized(lines) { lines.toList().takeLast(n) }

    fun listen(l: (Snapshot) -> Unit) {
        listeners += l
        l(snap)
    }

    fun unlisten(l: (Snapshot) -> Unit) {
        listeners -= l
    }
}
