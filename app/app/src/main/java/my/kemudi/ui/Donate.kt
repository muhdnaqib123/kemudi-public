package my.kemudi.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Base64
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import my.kemudi.session.Diag
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * In-app support: the app asks the Kemudi server for a fresh DuitNow QR (Bayarcash).
 * The QR is dynamic, so it is fetched each time and lives for five minutes.
 */
object Donate {
    const val HOST = "https://lic.binadigital.my"
    const val QR_TTL = 300
    private const val MIN = 1.0
    private const val MAX = 500.0

    enum class State { LOADING, SHOWING, PAID, EXPIRED, FAILED }

    class Qr(val order: String, val amount: Double, val bitmap: Bitmap, val expiresAt: Long)

    private val pool = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** Normalises what the supporter typed. Null when it is not a usable amount. */
    fun parseAmount(raw: String): Double? {
        val t = raw.trim().replace(",", ".").removePrefix("RM").removePrefix("rm").trim()
        val d = t.toDoubleOrNull() ?: return null
        if (d.isNaN() || d.isInfinite() || d < MIN || d > MAX) return null
        return Math.round(d * 100.0) / 100.0
    }

    /** A DuitNow QR is EMV text. It opens with field 00, two characters long: the version, 02 for DuitNow. */
    fun isPayload(qr: String): Boolean = qr.startsWith("0002")

    /** The server sends the DuitNow text itself; older versions sent a finished picture in base64. */
    private fun toBitmap(qr: String): Bitmap {
        if (isPayload(qr)) {
            val (size, px) = pixels(qr)
            return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
        }
        val bytes = Base64.decode(qr.substringAfter("base64,"), Base64.DEFAULT)
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: throw IllegalStateException("QR image could not be decoded")
    }

    /** Black on white with the 4-module quiet zone scanners need. Returns the side length and the pixels. */
    fun pixels(text: String, want: Int = 800): Pair<Int, IntArray> {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, want, want,
            mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 4))
        val w = m.width
        return w to IntArray(w * m.height) { if (m[it % w, it / w]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    }

    fun request(amount: Double, onDone: (Result<Qr>) -> Unit) {
        pool.execute {
            val r = runCatching {
                val body = JSONObject().put("amount", amount).put("name", "Kemudi supporter").toString()
                val o = JSONObject(post("/v1/donate/new", body))
                val bmp = toBitmap(o.getString("qr"))
                Diag.log("support: QR received for RM${"%.2f".format(amount)}")
                Qr(o.getString("order"), o.getDouble("amount"), bmp, System.currentTimeMillis() + QR_TTL * 1000L)
            }
            main.post {
                r.exceptionOrNull()?.let { Diag.log("support: QR request failed: ${it.message}") }
                onDone(r)
            }
        }
    }

    /** One status call. Returns "paid", "pending", "expired" or "unknown". */
    fun check(order: String, onDone: (String) -> Unit) {
        pool.execute {
            val st = runCatching { JSONObject(get("/v1/donate/status/$order")).optString("status", "unknown") }
                .getOrDefault("unknown")
            main.post { onDone(st) }
        }
    }

    private fun call(path: String, body: String?): String {
        val conn = URL(HOST + path).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            if (body != null) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                BufferedOutputStream(conn.outputStream).use { it.write(body.toByteArray()) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val msg = runCatching { JSONObject(text).optString("error", "") }.getOrDefault("")
                throw IllegalStateException(if (msg.isNotEmpty()) msg else "server error $code")
            }
            return text
        } finally {
            conn.disconnect()
        }
    }

    private fun post(path: String, body: String) = call(path, body)
    private fun get(path: String) = call(path, null)
}
