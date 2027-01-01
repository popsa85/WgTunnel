package dev.awgproxy.app

import android.util.Base64
import dev.awgproxy.shared.AwgTunnelEngine
import dev.awgproxy.shared.PacketSink
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Test
import java.net.*
import java.nio.ByteBuffer
import java.security.SecureRandom

class TunnelProbeTest {
    @Test fun loopbackHandshake() {
        assumeFalse(Session.running.value)
        runBlocking {
            val random = SecureRandom()
            fun key() = ByteArray(32).also(random::nextBytes)
            fun encode(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
            for (options in listOf("", "Jc=2\nJmin=35\nJmax=48\nH1=101\nH2=102\nH3=103\nH4=104\nS1=9\nS2=14")) {
                val a = key()
                val b = key()
                DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { server ->
                    server.soTimeout = 4000
                    val profile = Profile("""
                        [Interface]
                        PrivateKey = ${encode(a)}
                        Address = 10.77.0.2/32
                        $options
                        [Peer]
                        PublicKey = ${encode(AwgTunnelEngine.publicKey(b))}
                        Endpoint = 127.0.0.1:${server.localPort}
                        AllowedIPs = 0.0.0.0/0
                    """.trimIndent())
                    val result = async(Dispatchers.IO) { probeTunnel(profile) }
                    AwgTunnelEngine.open(encode(b), encode(AwgTunnelEngine.publicKey(a)), profile.protocol, null, 0).use { peer ->
                        val packet = DatagramPacket(ByteArray(4096), 4096)
                        val sink = object : PacketSink {
                            override fun network(packetData: ByteBuffer) {
                                val data = ByteArray(packetData.remaining()).also { packetData.get(it) }
                                server.send(DatagramPacket(data, data.size, packet.socketAddress))
                            }
                            override fun plaintext(packet: ByteBuffer) = Unit
                        }
                        repeat(if (options.isEmpty()) 1 else 3) {
                            packet.length = packet.data.size
                            server.receive(packet)
                            peer.receive(packet.data, packet.length, sink)
                        }
                    }
                    assertTrue(result.await() is ProbeResult.Available)
                }
            }
        }
    }
}
