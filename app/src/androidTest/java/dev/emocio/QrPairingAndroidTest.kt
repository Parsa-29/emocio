package dev.emocio

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QrPairingAndroidTest {
    @Test fun decodesWholePairingUrlIncludingThePrivateFragment() {
        fun part(size: Int, offset: Int) = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(ByteArray(size) { (it + offset).toByte() })
        val address = "https://127.0.0.1:19444/d/${part(16, 1)}"
        val url = "$address#${part(32, 224)}.${part(32, 96)}"
        val image = QrPairing.bitmap(url)
        assertEquals(image.width, image.height)
        val pixels = IntArray(image.width * image.height)
        image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
        val source = RGBLuminanceSource(image.width, image.height, pixels)
        val decoded = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source)))
        // Do not include pairing data in assertion output.
        assertTrue(decoded.text == url)
    }
}
