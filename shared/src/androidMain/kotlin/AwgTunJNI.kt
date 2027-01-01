package io.github.ayastrebov.awgtun
import java.nio.ByteBuffer

// Names and descriptors match awgtun-ffi/src/jni.rs in v0.12.0.
internal object AwgTunJNI {
    init { System.loadLibrary("awgtun_ffi") }
    @JvmStatic external fun x25519_public_key(secret: ByteArray): ByteArray

    @JvmStatic external fun new_tunnel(
        secret: String, peer: String, psk: String?, keepAlive: Short, index: Int
    ): Long

    @JvmStatic external fun new_tunnel_amnezia3(
        secret: String, peer: String, psk: String?, keepAlive: Short, index: Int, config: String
    ): Long

    @JvmStatic external fun tunnel_free(handle: Long)
    @JvmStatic external fun wireguard_write(h: Long, src: ByteArray, n: Int, dst: ByteBuffer, size: Int, op: ByteBuffer): Int
    @JvmStatic external fun wireguard_read(h: Long, src: ByteArray, n: Int, dst: ByteBuffer, size: Int, op: ByteBuffer): Int
    @JvmStatic external fun wireguard_tick(h: Long, dst: ByteBuffer, size: Int, op: ByteBuffer): Int
    @JvmStatic external fun wireguard_poll_outgoing_packet(h: Long, dst: ByteBuffer, size: Int): Int
}
