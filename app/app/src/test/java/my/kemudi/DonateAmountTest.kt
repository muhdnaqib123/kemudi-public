package my.kemudi.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DonateAmountTest {
    @Test fun plainNumber() = assertEquals(5.0, Donate.parseAmount("5")!!, 0.0)

    @Test fun decimalsAndRinggitPrefix() {
        assertEquals(12.5, Donate.parseAmount("RM 12.50")!!, 0.0)
        assertEquals(12.5, Donate.parseAmount("12,5")!!, 0.0)
    }

    @Test fun roundsToCents() = assertEquals(10.35, Donate.parseAmount("10.345")!!, 0.0)

    @Test fun rejectsOutsideRange() {
        assertNull(Donate.parseAmount("0"))
        assertNull(Donate.parseAmount("0.99"))
        assertNull(Donate.parseAmount("501"))
    }

    @Test fun rejectsGarbage() {
        assertNull(Donate.parseAmount(""))
        assertNull(Donate.parseAmount("lima"))
        assertNull(Donate.parseAmount("1e3"))
    }
}
