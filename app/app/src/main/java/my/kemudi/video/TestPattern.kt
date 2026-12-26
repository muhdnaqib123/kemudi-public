package my.kemudi.video

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import my.kemudi.wire.MirrorFrame
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What the car shows during stage 2: a clock that proves frames are live,
 * and a dot wherever the car screen is touched, which proves touch coordinates map correctly.
 */
class TestPattern {
    private class Dot(val x: Float, val y: Float, val at: Long, val down: Boolean)

    private val dots = ArrayDeque<Dot>()
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val bg = Color.parseColor("#FFFFFF")
    private val ink = Color.parseColor("#0B1220")
    private val muted = Color.parseColor("#5B6576")
    private val accent = Color.parseColor("#1D4ED8")
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Replaces the "touch this screen" line, e.g. to tell the driver that Android Auto stopped. */
    @Volatile var message: String? = null

    fun touch(t: MirrorFrame.Touch) {
        if (t.type == MirrorFrame.TOUCH_KEY) return
        synchronized(dots) {
            dots.addLast(Dot(t.x.toFloat(), t.y.toFloat(), System.currentTimeMillis(), t.type == MirrorFrame.TOUCH_DOWN))
            while (dots.size > 60) dots.removeFirst()
        }
    }

    fun draw(c: Canvas, w: Int, h: Int) {
        c.drawColor(bg)
        val u = h / 720f
        p.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        p.color = accent
        p.textSize = 40 * u
        c.drawText("Kemudi", 56 * u, 96 * u, p)
        p.color = ink
        p.textSize = 72 * u
        c.drawText(if (message == null) "Connected" else "Android Auto is not running", 56 * u, h * 0.45f, p)
        p.typeface = Typeface.DEFAULT
        p.color = muted
        p.textSize = 32 * u
        val msg = message
        if (msg == null) {
            c.drawText("Touch this screen. A blue dot appears where you touch.", 56 * u, h * 0.45f + 56 * u, p)
        } else {
            p.textSize = 26 * u
            var y = h * 0.45f + 52 * u
            for (line in wrap(msg, 52)) { c.drawText(line, 56 * u, y, p); y += 36 * u }
        }
        p.typeface = Typeface.MONOSPACE
        p.textSize = 28 * u
        c.drawText("${clock.format(Date())}   ${w}x$h", 56 * u, h - 56 * u, p)

        val now = System.currentTimeMillis()
        p.color = accent
        synchronized(dots) {
            for (d in dots) {
                val age = now - d.at
                if (age > 2000) continue
                p.alpha = (255 * (1 - age / 2000f)).toInt().coerceIn(0, 255)
                c.drawCircle(d.x, d.y, (if (d.down) 28 else 14) * u, p)
            }
        }
        p.alpha = 255
    }

    private fun wrap(s: String, width: Int): List<String> {
        val out = ArrayList<String>()
        var line = StringBuilder()
        for (w in s.split(" ")) {
            if (line.isNotEmpty() && line.length + w.length + 1 > width) { out += line.toString(); line = StringBuilder() }
            if (line.isNotEmpty()) line.append(' ')
            line.append(w)
        }
        if (line.isNotEmpty()) out += line.toString()
        return out
    }
}
