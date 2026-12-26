package my.kemudi.aa

import my.kemudi.aa.AudioFocus.Companion.GAIN
import my.kemudi.aa.AudioFocus.Companion.MAY_DUCK
import my.kemudi.aa.AudioFocus.Companion.RELEASE
import my.kemudi.aa.AudioFocus.Companion.STATE_GAIN
import my.kemudi.aa.AudioFocus.Companion.STATE_GUIDANCE_ONLY
import my.kemudi.aa.AudioFocus.Companion.STATE_LOSS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioFocusTest {
    private val f = AudioFocus()

    @Test fun musicKeepsTheFocusWhenMapsStopsTalking() {
        assertEquals(STATE_GAIN, f.request(GAIN, false))
        repeat(3) {
            assertEquals(STATE_GUIDANCE_ONLY, f.request(MAY_DUCK, true))
            assertTrue(f.ducked)
            assertEquals(STATE_GAIN, f.request(RELEASE, true))
            assertFalse(f.ducked)
        }
        assertEquals(STATE_LOSS, f.request(RELEASE, true))
    }

    @Test fun mapsAloneLosesTheFocusWhenDone() {
        f.request(MAY_DUCK, false)
        assertEquals(STATE_LOSS, f.request(RELEASE, false))
    }

    @Test fun repeatedReleaseIsNeverAnsweredWithGainTwice() {
        f.request(MAY_DUCK, true)
        assertEquals(STATE_GAIN, f.request(RELEASE, true))
        assertEquals(STATE_LOSS, f.request(RELEASE, true))
        assertEquals(STATE_LOSS, f.request(RELEASE, true))
    }
}
