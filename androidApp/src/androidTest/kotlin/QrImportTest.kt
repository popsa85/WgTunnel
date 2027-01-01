package dev.awgproxy.app

import android.util.Base64
import com.google.zxing.BarcodeFormat
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.qrcode.QRCodeWriter
import dev.awgproxy.shared.Protocol
import org.junit.Assert.*
import org.junit.Test
import java.security.SecureRandom

class QrImportTest {
    @Test fun scanProfiles() {
        val rng = SecureRandom()
        fun key() = Base64.encodeToString(ByteArray(32).also(rng::nextBytes), Base64.NO_WRAP)
        for (awg in listOf(false, true)) {
            val text = """
                [Interface]
                PrivateKey = ${key()}
                Address = 10.77.0.2/32
                ${if (awg) "Jc=2\nJmin=35\nJmax=48" else ""}
                [Peer]
                PublicKey = ${key()}
                AllowedIPs = 0.0.0.0/0
                Endpoint = 192.0.2.1:51820
            """.trimIndent()
            val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 600, 600)
            val pixels = IntArray(600*600) { if (matrix[it%600,it/600]) 0 else -1 }
            val decoded = checkNotNull(decodeQr(RGBLuminanceSource(600,600,pixels)))
            check(decoded == text)
            val profile = Profile.checked(decoded)
            assertEquals(awg, profile.protocol is Protocol.Amnezia)
        }
    }

    @Test fun blankImage() {
        assertNull(decodeQr(RGBLuminanceSource(128,128,IntArray(128*128))))
    }
}
