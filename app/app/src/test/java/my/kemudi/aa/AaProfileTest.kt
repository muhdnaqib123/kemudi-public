package my.kemudi.aa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AaProfileTest {
    @Test fun sagaGets720pWithSideMargins() {
        val p = AaProfile.forCar(1024, 600)
        assertEquals(2, p.tier)
        assertFalse(p.passthrough)
        assertEquals(0, p.marginH)
        assertEquals(1228, p.uiW) // 720 * 1024 / 600 = 1228.8, even
        assertEquals(52, p.marginW)
        assertEquals(210, p.density)
    }

    @Test fun exact800x480IsPassthrough() {
        val p = AaProfile.forCar(800, 480)
        assertTrue(p.passthrough)
        assertEquals(0, p.marginW + p.marginH)
        assertEquals(140, p.density)
    }

    @Test fun narrowCarScreenGetsSideMargins() {
        // 720p cannot cover 768 lines, so 1080p is used and cut to 4:3.
        val p = AaProfile.forCar(1024, 768)
        assertEquals(3, p.tier)
        assertEquals(1440, p.uiW)
        assertEquals(1080, p.uiH)
    }

    @Test fun ultraWideGetsTopBottomMargins() {
        val p = AaProfile.forCar(1920, 720)
        assertEquals(3, p.tier)
        assertEquals(1920, p.uiW)
        assertEquals(720, p.uiH)
        assertEquals(360, p.marginH)
    }

    @Test fun smallScreenStaysOn480() {
        val p = AaProfile.forCar(800, 400)
        assertEquals(1, p.tier)
        assertEquals(800, p.uiW)
        assertEquals(400, p.uiH)
    }

    @Test fun touchMapsIntoUiArea() {
        val p = AaProfile.forCar(1024, 600)
        assertEquals(26, p.touchX(0))
        assertEquals(26 + 1228 / 2, p.touchX(512))
        assertEquals(1279, p.touchX(5000))
        assertEquals(360, p.touchY(300))
    }
}
