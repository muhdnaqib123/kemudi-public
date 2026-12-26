package my.kemudi.ui

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DonateQrTest {
    /** Same shape and length as a real server answer, with made-up merchant details. */
    private val payload = "00020201021226470014A0000006150001010656416202150000000000000005204737253034585404" +
        "1.005802MY5911TEST KEMUDI6012KUALA LUMPUR61055000062290525TEST00000000000000000000063041234"

    @Test fun drawnCodeScansBackToTheSameText() {
        val (size, px) = Donate.pixels(payload)
        val read = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(size, size, px))))
        assertEquals(payload, read.text)
    }

    @Test fun tellsDuitNowTextFromPicture() {
        assertTrue(Donate.isPayload(payload))
        assertFalse(Donate.isPayload("iVBORw0KGgoAAAANSUhEUg"))
        assertFalse(Donate.isPayload("data:image/png;base64,iVBORw0KGgo"))
    }
}
