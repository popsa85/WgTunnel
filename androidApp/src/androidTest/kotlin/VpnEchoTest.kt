package dev.awgproxy.app

import android.content.Intent
import android.net.VpnService
import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import dev.awgproxy.shared.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.*
import java.nio.ByteBuffer
import java.security.SecureRandom

class VpnEchoTest {
    @Test fun awgUdpEchoThroughTun() {
        // Opt in only on a disposable emulator. This replaces any active VPN.
        assumeTrue(InstrumentationRegistry.getArguments().getString("vpnEcho") == "true")
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val activity = InstrumentationRegistry.getInstrumentation().startActivitySync(
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        VpnService.prepare(ctx)?.let {
            activity.runOnUiThread { activity.startActivityForResult(it, 99) }
            for (i in 1..120) {
                Thread.sleep(500)
                if (VpnService.prepare(ctx) == null) break
            }
        }
        check(VpnService.prepare(ctx) == null) { "VPN consent required" }
        for (rules in listOf(
            Library(),
            Library(mode = Mode.INCLUDE, included = setOf(ctx.packageName)),
            Library(mode = Mode.EXCLUDE, excluded = setOf("com.android.settings"))
        )) {
            Session.routing = rules
            echo(ctx)
        }
        val prefs = ctx.getSharedPreferences("vpn", 0)
        val old = prefs.getBoolean("failover", false)
        try {
            prefs.edit().putBoolean("failover", true).apply()
            DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { silent ->
                Session.routing = Library(mode = Mode.INCLUDE, included = setOf(ctx.packageName))
                echo(ctx, silent)
            }
        } finally {
            prefs.edit().putBoolean("failover", old).apply()
        }
    }

    private fun echo(ctx: android.content.Context, silent: DatagramSocket? = null) {
        val rng = SecureRandom()
        fun key() = ByteArray(32).also(rng::nextBytes)
        fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
        val a = key()
        val b = key()
        val psk = b64(key())
        val options = "Jc=2\nJmin=35\nJmax=48\nH1=101\nH2=102\nH3=103\nH4=104\nS1=9\nS2=14"
        val service = Intent(ctx, TunnelService::class.java).setAction("connect")
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5000
            val config = """
                [Interface]
                PrivateKey = ${b64(a)}
                Address = 10.77.0.2/32
                $options
                [Peer]
                PublicKey = ${b64(AwgTunnelEngine.publicKey(b))}
                PresharedKey = $psk
                Endpoint = 127.0.0.1:${server.localPort}
                AllowedIPs = 10.77.0.1/32
                PersistentKeepalive = 25
            """.trimIndent()
            val profile = Profile(config)
            if (silent != null) {
                val first = Saved("WG", config.replace(options, "").replace(":${server.localPort}", ":${silent.localPort}"))
                Session.routing = Session.routing.copy(entries = listOf(first, Saved("AWG", config)), selected = first.name)
                server.soTimeout = Failover.HANDSHAKE_MS.toInt() + 4000
            }
            Session.profile.value = Session.routing.current?.profile ?: profile
            try {
                ctx.startForegroundService(service)
                var firstPacketAt = 0L
                if (silent != null) {
                    silent.soTimeout = 4000
                    silent.receive(DatagramPacket(ByteArray(4096), 4096))
                    firstPacketAt = android.os.SystemClock.elapsedRealtime()
                    assertEquals("WG", Session.activeName.value)
                }
                AwgTunnelEngine.open(b64(b), b64(AwgTunnelEngine.publicKey(a)), profile.protocol, psk, 0).use { peer ->
                    val datagram = DatagramPacket(ByteArray(4096), 4096)
                    val sink = object : PacketSink {
                        var response: ByteArray? = null
                        override fun network(packet: ByteBuffer) {
                            val data = ByteArray(packet.remaining()).also { packet.get(it) }
                            server.send(DatagramPacket(data, data.size, datagram.socketAddress))
                        }
                        override fun plaintext(packet: ByteBuffer) {
                            val ip = ByteArray(packet.remaining()).also { packet.get(it) }
                            if (ip.size < 28 || ip[0].toInt() != 69 || ip[9].toInt() != 17 ||
                                ip[22].toInt() != 35 || ip[23].toInt() != 121) return
                            // Swap IPv4 addresses and UDP ports. Both checksum sums stay unchanged.
                            for (i in 12..15) ip[i] = ip[i + 4].also { ip[i + 4] = ip[i] }
                            for (i in 20..21) ip[i] = ip[i + 2].also { ip[i + 2] = ip[i] }
                            response = ip
                        }
                    }
                    fun readPacket() {
                        datagram.length = datagram.data.size
                        server.receive(datagram)
                        peer.receive(datagram.data, datagram.length, sink)
                    }
                    repeat(2) { index ->
                        readPacket()
                        if (silent != null && index == 0) {
                            val elapsed = android.os.SystemClock.elapsedRealtime() - firstPacketAt
                            android.util.Log.i("VpnEchoTest", "Silent WG to first AWG packet in $elapsed ms")
                            assertTrue("Unexpected switch after $elapsed ms", elapsed in
                                (Failover.HANDSHAKE_MS - 1000)..(Failover.HANDSHAKE_MS + 2000))
                        }
                        assertTrue(datagram.length in 35..48)
                    }
                    readPacket()
                    assertEquals(157, datagram.length)
                    // Allow Android to publish the VPN route before the client selects a network.
                    Thread.sleep(1000)
                    if (silent != null) assertEquals("AWG", Session.activeName.value)
                    assertEquals(Link.ESTABLISHED, Session.link.value)
                    assertEquals("127.0.0.1", Session.endpointIp.value)
                    DatagramSocket().use { client ->
                        client.soTimeout = 5000
                        client.connect(InetAddress.getByName("10.77.0.1"), 9081)
                        val payload = key()
                        client.send(DatagramPacket(payload, payload.size))
                        for (i in 1..64) { if (sink.response != null) break; readPacket() }
                        val reply = checkNotNull(sink.response)
                        peer.encrypt(reply, reply.size, sink)
                        val result = DatagramPacket(ByteArray(128), 128)
                        client.receive(result)
                        assertArrayEquals(payload, result.data.copyOf(result.length))
                    }
                }
            } finally {
                ctx.startService(Intent(ctx, TunnelService::class.java).setAction("stop"))
                for (i in 1..50) {
                    if (!Session.running.value) break
                    Thread.sleep(100)
                }
                check(!Session.running.value)
                Session.routing = Library()
                Session.profile.value = null
            }
        }
    }
}
