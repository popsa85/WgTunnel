package dev.awgproxy.shared

import io.github.ayastrebov.awgtun.AwgTunJNI as JNI
import java.nio.ByteBuffer

object AwgTunnelEngine : TunnelEngine {
    fun publicKey(secret: ByteArray): ByteArray {
        require(secret.size == 32)
        return JNI.x25519_public_key(secret)
    }
    override fun open(privateKey: String, peerPublicKey: String, protocol: Protocol) =
        open(privateKey, peerPublicKey, protocol, null, 0)

    fun open(secret: String, peer: String, protocol: Protocol, psk: String?, keepalive: Int): PacketTunnel {
        require(keepalive in 0..65535)
        val interval = keepalive.toShort()
        val handle = when (protocol) {
            Protocol.WireGuard -> JNI.new_tunnel(secret, peer, psk, interval, 1)
            is Protocol.Amnezia -> JNI.new_tunnel_amnezia3(secret, peer, psk, interval, 1, protocol.config)
        }
        require(handle != 0L) { "awgtun rejected tunnel parameters" }
        return PacketTunnel(handle)
    }
}

interface PacketSink {
    // Buffers are borrowed until the callback returns.
    fun network(packet: ByteBuffer)
    fun plaintext(packet: ByteBuffer)
}

class PacketTunnel internal constructor(private var handle: Long) : AutoCloseable {
    private val dst = ByteBuffer.allocateDirect(65536)
    private val queued = ByteBuffer.allocateDirect(65536)
    private val op = ByteBuffer.allocateDirect(1)
    private val empty = ByteArray(0)

    fun encrypt(src: ByteArray, length: Int, sink: PacketSink) = process(src, length, true, sink)
    fun receive(src: ByteArray, length: Int, sink: PacketSink) = process(src, length, false, sink)
    fun tick(sink: PacketSink) = process(null, 0, false, sink)

    @Synchronized
    private fun process(src: ByteArray?, length: Int, encrypt: Boolean, sink: PacketSink) {
        check(handle != 0L)
        require(length in 0..(src?.size ?: 0))
        var flush = false
        do {
            dst.clear()
            op.put(0, -1)
            val size = when {
                flush -> JNI.wireguard_read(handle, empty, 0, dst, dst.capacity(), op)
                src == null -> JNI.wireguard_tick(handle, dst, dst.capacity(), op)
                encrypt -> JNI.wireguard_write(handle, src, length, dst, dst.capacity(), op)
                else -> JNI.wireguard_read(handle, src, length, dst, dst.capacity(), op)
            }
            when (op.get(0).toInt()) {
                0, 2 -> return // Done or rejected datagram. Error size is an error code.
                1 -> {
                    // AWG queues I-packets and junk ahead of the actual initiation.
                    while (true) {
                        queued.clear()
                        val n = JNI.wireguard_poll_outgoing_packet(handle, queued, queued.capacity())
                        if (n == 0) break
                        queued.limit(n)
                        sink.network(queued)
                        check(handle != 0L)
                    }
                    dst.limit(size)
                    sink.network(dst)
                }
                4, 6 -> {
                    dst.limit(size)
                    sink.plaintext(dst)
                }
                else -> error("JNI operation failed")
            }
            check(handle != 0L)
            flush = true
        } while (!encrypt && src != null)
    }

    @Synchronized
    override fun close() {
        if (handle == 0L) return
        JNI.tunnel_free(handle)
        handle = 0L
    }
}
