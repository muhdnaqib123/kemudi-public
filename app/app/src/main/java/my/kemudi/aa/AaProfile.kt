package my.kemudi.aa

import kotlin.math.roundToInt

/**
 * How Android Auto is asked to draw for one particular car.
 *
 * Android Auto only renders 800x480, 1280x720 or 1920x1080. We pick the smallest one that covers the
 * car screen, and use Android Auto's margins so its UI is drawn in exactly the car screen's shape
 * (no black bars, nothing stretched). Kemudi then crops the margins off and scales the picture to the
 * car's own size. A car that is exactly 800x480 gets the stream untouched (no extra lag).
 */
data class AaProfile(
    /** Android Auto resolution code: 1 = 800x480, 2 = 1280x720, 3 = 1920x1080. */
    val tier: Int,
    val videoW: Int,
    val videoH: Int,
    val marginW: Int,
    val marginH: Int,
    val density: Int,
    /** Car screen as the car reported it. */
    val carW: Int,
    val carH: Int,
    /** True when the car takes Android Auto's stream as it is. */
    val passthrough: Boolean,
) {
    /** Area Android Auto actually draws its UI in. */
    val uiW: Int get() = videoW - marginW
    val uiH: Int get() = videoH - marginH

    /** Part of the decoded frame to keep, as a fraction cut from each side. */
    val cropX: Float get() = marginW / 2f / videoW
    val cropY: Float get() = marginH / 2f / videoH

    /** Car screen pixel to Android Auto touch coordinate (full video space, margins included). */
    fun touchX(x: Int): Int = (marginW / 2 + x.toLong() * uiW / maxOf(1, carW)).toInt().coerceIn(0, videoW - 1)
    fun touchY(y: Int): Int = (marginH / 2 + y.toLong() * uiH / maxOf(1, carH)).toInt().coerceIn(0, videoH - 1)

    fun describe(): String =
        "${videoW}x$videoH" + (if (marginW + marginH > 0) " (UI ${uiW}x$uiH)" else "") +
            ", density $density, " + if (passthrough) "sent to the car as is" else "scaled to ${carW}x$carH"

    companion object {
        private val TIERS = listOf(Triple(1, 800, 480), Triple(2, 1280, 720), Triple(3, 1920, 1080))

        /** Same look as the original 800x480 at density 140, just sharper on bigger tiers. */
        private const val BASE_DENSITY = 140.0
        private const val BASE_H = 480.0

        val DEFAULT = forCar(800, 480)

        fun forCar(carW: Int, carH: Int): AaProfile {
            val w = carW.coerceAtLeast(1)
            val h = carH.coerceAtLeast(1)
            val (tier, tw, th) = TIERS.firstOrNull { (_, tw, th) -> tw >= w && th >= h } ?: TIERS.last()
            if (w == tw && h == th) {
                return AaProfile(tier, tw, th, 0, 0, density(th, th), w, h, passthrough = true)
            }
            val car = w.toDouble() / h
            val video = tw.toDouble() / th
            var uiW = tw
            var uiH = th
            if (car < video) uiW = even(th * car) else uiH = even(tw / car)
            return AaProfile(tier, tw, th, tw - uiW, th - uiH, density(uiH, th), w, h, passthrough = false)
        }

        // Density follows the UI height, so a 720p UI keeps the same layout as 480p, only sharper.
        private fun density(uiH: Int, th: Int): Int = (BASE_DENSITY * minOf(uiH, th) / BASE_H).roundToInt()

        private fun even(v: Double): Int = (v / 2).roundToInt() * 2
    }
}
