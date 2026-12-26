package my.kemudi.ui

import android.app.Activity
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Bundle
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import my.kemudi.R
import my.kemudi.aa.Aa
import my.kemudi.aa.AaLink
import my.kemudi.aa.AaProfile
import my.kemudi.aa.AaScaler
import my.kemudi.aa.AaSession
import my.kemudi.aa.AaVideoFeed
import my.kemudi.session.Diag
import kotlin.concurrent.thread

/**
 * Shows Android Auto on the phone itself, without a car. Used to check that Android Auto
 * accepts Kemudi before going to the car, and when a customer reports a problem.
 */
class PreviewActivity : Activity(), SurfaceHolder.Callback {
    private var session: AaSession? = null
    private var decoder: MediaCodec? = null
    private var scaler: AaScaler? = null
    /** Preview simulates his Saga screen (1024x600, sent as 1024x592). */
    private val profile = AaProfile.forCar(1024, 592)
    @Volatile private var running = false
    private lateinit var status: TextView
    private lateinit var surface: SurfaceView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Diag.init(filesDir)
        val ui = Ui(this)
        surface = SurfaceView(this)
        status = ui.text("Connecting to Android Auto...", 14f, android.R.color.white).apply {
            setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12))
            setBackgroundColor(0x99000000.toInt())
        }
        val root = FrameLayout(this).apply { setBackgroundColor(android.graphics.Color.BLACK) }
        val box = object : FrameLayout(this) {
            override fun onMeasure(w: Int, h: Int) {
                val mw = MeasureSpec.getSize(w); val mh = MeasureSpec.getSize(h)
                var cw = mw; var ch = mw * profile.carH / profile.carW
                if (ch > mh) { ch = mh; cw = mh * profile.carW / profile.carH }
                super.onMeasure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ch, MeasureSpec.EXACTLY))
            }
        }
        box.addView(surface, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.CENTER))
        surface.holder.setFixedSize(profile.carW, profile.carH)
        root.addView(status, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(root)
        surface.holder.addCallback(this)
        surface.setOnTouchListener { v, e -> touch(v.width, v.height, e); true }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        running = true
        thread(name = "kemudi-preview") { connect(holder) }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) = finishSession()

    override fun onDestroy() {
        finishSession()
        super.onDestroy()
    }

    private fun finishSession() {
        running = false
        scaler?.release()
        scaler = null
        session?.stop()
        session = null
        runCatching { decoder?.stop() }
        runCatching { decoder?.release() }
        decoder = null
    }

    private fun say(s: String) = runOnUiThread { status.text = s }

    private fun connect(holder: SurfaceHolder) {
        val link = try {
            AaLink.connect()
        } catch (e: Exception) {
            say("Android Auto is not running. Open Android Auto, tap the three dots, then tap Start head unit server.")
            return
        }
        val feed = AaVideoFeed()
        val s = AaSession(this, link, feed, profile,
            onStateCb = { st -> say("Android Auto: $st") },
            onEnd = { why -> say("Disconnected: $why") })
        session = s
        s.start()
        // Same path as in the car: Android Auto at its nearest size, cropped and scaled to the car screen.
        scaler = AaScaler(feed, profile, holder.surface)
        say("Android Auto ${profile.describe()}")
        Diag.log("phone preview: ${profile.describe()}")
        my.kemudi.session.Prefs.markServerSeen(this)
        my.kemudi.session.Prefs.markDevMode(this)
        Thread.sleep(4000)
        runOnUiThread { status.animate().alpha(0f).setDuration(400).start() }
    }

    /** The preview shows the car screen at its own shape, so map through the same profile as the car. */
    private fun touch(w: Int, h: Int, e: MotionEvent) {
        val s = session ?: return
        val action = when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> 0
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> 1
            MotionEvent.ACTION_MOVE -> 2
            else -> return
        }
        val x = profile.touchX((e.x * profile.carW / w).toInt())
        val y = profile.touchY((e.y * profile.carH / h).toInt())
        thread { s.touch(action, x, y, 0) }
    }
}
