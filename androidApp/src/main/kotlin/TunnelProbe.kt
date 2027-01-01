package dev.awgproxy.app

import android.os.SystemClock.elapsedRealtime
import dev.awgproxy.shared.PacketSink
import kotlinx.coroutines.*
import java.io.IOException
import java.net.*
import java.nio.ByteBuffer

internal sealed interface ProbeResult {
    data object Checking : ProbeResult
    data class Available(val millis: Long) : ProbeResult
    data object Timeout : ProbeResult
    data object UnknownHost : ProbeResult
    data object Failed : ProbeResult
}

internal suspend fun probeTunnel(profile: Profile): ProbeResult = withContext(Dispatchers.IO) {
    val context = currentCoroutineContext()
    fun checkActive() {
        context.ensureActive()
        if (Session.running.value) throw CancellationException("VPN started")
    }
    try {
        checkActive()
        val address = InetAddress.getByName(profile.host)
        DatagramSocket().use { socket ->
            socket.connect(address, profile.port)
            socket.soTimeout = 150
            profile.open().use { tunnel ->
                val outgoing = object : PacketSink {
                    override fun network(packet: ByteBuffer) {
                        checkActive()
                        val data = ByteArray(packet.remaining()).also { packet.get(it) }
                        socket.send(DatagramPacket(data, data.size, address, profile.port))
                    }
                    override fun plaintext(packet: ByteBuffer) = Unit
                }
                // As in TunnelService, only output from processing a peer packet counts.
                // Discard the post-handshake keepalive: this temporary socket is not a VPN route.
                var accepted = false
                val incoming = object : PacketSink {
                    override fun network(packet: ByteBuffer) { accepted = true }
                    override fun plaintext(packet: ByteBuffer) { accepted = true }
                }
                val buffer = ByteArray(65536)
                val response = DatagramPacket(buffer, buffer.size)
                val start = elapsedRealtime()
                tunnel.encrypt(ByteArray(0), 0, outgoing)
                while (elapsedRealtime() - start < 8000) {
                    checkActive()
                    response.length = buffer.size
                    try {
                        socket.receive(response)
                    } catch (_: SocketTimeoutException) {
                        tunnel.tick(outgoing)
                        continue
                    }
                    if (response.length == 0) continue
                    tunnel.receive(buffer.copyOf(response.length), response.length, incoming)
                    if (accepted) return@withContext ProbeResult.Available(elapsedRealtime() - start)
                }
                ProbeResult.Timeout
            }
        }
    } catch (_: UnknownHostException) {
        ProbeResult.UnknownHost
    } catch (_: IOException) {
        ProbeResult.Failed
    } catch (e: CancellationException) {
        throw e
    } catch (_: RuntimeException) {
        ProbeResult.Failed
    }
}
