package dev.awgproxy.app

import android.util.Base64
import dev.awgproxy.shared.AwgTunnelEngine
import dev.awgproxy.shared.Protocol
import java.security.SecureRandom
import org.junit.Assert.assertThrows
import org.junit.Test

class TunnelLifecycleTest {
    private val random = SecureRandom()
    private fun testKey() = Base64.encodeToString(ByteArray(32).also(random::nextBytes), Base64.NO_WRAP)

    @Test fun switchProtocolsAndCloseTwice() {
        val wg = Protocol.WireGuard
        val awg = Protocol.Amnezia("jc=2\njmin=40\njmax=80\nh1=101\nh2=102\nh3=103\nh4=104")
        repeat(100) {
            for (protocol in listOf(wg, awg, wg)) {
                AwgTunnelEngine.open(testKey(), testKey(), protocol).use { it.close() }
            }
        }
    }

    @Test fun rejectInvalidParameters() {
        assertThrows(IllegalArgumentException::class.java) {
            AwgTunnelEngine.open("invalid", testKey(), Protocol.WireGuard).close()
        }
        assertThrows(IllegalArgumentException::class.java) {
            AwgTunnelEngine.open(testKey(), testKey(), Protocol.Amnezia("jc=invalid")).close()
        }
    }
}
