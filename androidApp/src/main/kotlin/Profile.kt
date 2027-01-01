package dev.awgproxy.app

import android.system.Os
import android.system.OsConstants.*
import dev.awgproxy.shared.Protocol
import java.net.InetAddress
import java.nio.ByteBuffer

private fun numeric(value: String): InetAddress =
    requireNotNull(Os.inet_pton(if (':' in value) AF_INET6 else AF_INET, value))

class Prefix(value: String, route: Boolean) {
    val ip = numeric(value.substringBefore('/'))
    private val bytes = ip.address
    val bits = if ('/' in value) value.substringAfter('/').toInt() else bytes.size * 8

    init {
        require(bits in 0..bytes.size * 8)
        if (route) require((bits until bytes.size * 8).all {
            bytes[it / 8].toInt() and (128 shr (it % 8)) == 0
        })
    }

    fun permits(packet: ByteBuffer, outgoing: Boolean = false): Boolean {
        val offset = when (packet.get(0).toInt() ushr 4) {
            4 -> if (bytes.size == 4) (if (outgoing) 16 else 12) else return false
            6 -> if (bytes.size == 16) (if (outgoing) 24 else 8) else return false
            else -> return false
        }
        if (packet.limit() < offset + bytes.size) return false
        for (i in 0 until (bits + 7) / 8) {
            val mask = 255 shl (8 - minOf(8, bits - 8 * i))
            if ((packet.get(offset + i).toInt() xor bytes[i].toInt()) and mask != 0) return false
        }
        return true
    }
}

class Profile(text: String) {
    companion object {
        fun checked(text: String): Profile {
            require(text.toByteArray().size <= 65536)
            return Profile(text).also { it.open().close() }
        }
    }

    private val fields = mutableMapOf<String, String>()
    private val extensions = mutableMapOf<String, String>()
    private val awgKeys = ("jc jmin jmax s1 s2 s3 s4 h1 h2 h3 h4 i1 i2 i3 i4 i5 " +
        "header_protection_key content_padding_addition rekey_after_time rekey_timeout " +
        "reject_after_time keepalive_timeout max_handshake_attempts persistent_keepalive_interval")
        .split(' ').associateBy { it.replace("_", "") }

    init {
        var section = 0
        for (raw in text.removePrefix("\uFEFF").lines()) {
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty() || line.startsWith(';')) continue
            if (line.equals("[Interface]", true)) { require(section == 0); section = 1; continue }
            if (line.equals("[Peer]", true)) { require(section == 1); section = 2; continue }
            require(section != 0 && '=' in line && '\u0000' !in line)
            val key = line.substringBefore('=').trim().lowercase()
            val value = line.substringAfter('=').trim()
            require(value.isNotEmpty())
            val extension = awgKeys[key.replace("_", "")]
            if (extension != null) {
                if (extension == "jc") require(value.toInt() in 0..128)
                if (extension in listOf("jmin", "jmax")) require(value.toInt() in 0..65507)
                require(extensions.put(extension, value) == null)
                continue
            }
            require(if (section == 1) key in listOf("privatekey","address","mtu","dns","listenport")
                    else key in listOf("publickey","presharedkey","allowedips","endpoint","persistentkeepalive"))
            if (key in listOf("address","dns","allowedips")) {
                fields[key] = fields[key]?.let { "$it,$value" } ?: value
            } else require(fields.put(key, value) == null)
        }
    }

    private fun values(key: String) = fields.getValue(key).split(',').map { it.trim() }
    val addresses = values("address").map { Prefix(it, false) }
    val routes = values("allowedips").map { Prefix(it, true) }
    val dns = if ("dns" in fields) values("dns").map(::numeric) else emptyList()
    val mtu = (fields["mtu"] ?: "1280").toInt().also { require(it in 576..9000) }
    val port = fields.getValue("endpoint").substringAfterLast(':', "").toInt().also { require(it in 1..65535) }
    val host = fields.getValue("endpoint").substringBeforeLast(':').removeSurrounding("[", "]")
        .also { require(it.isNotBlank()) }
    val localPort = (fields["listenport"] ?: "0").toInt().also { require(it in 0..65535) }
    private val keepalive = fields["persistentkeepalive"]?.takeUnless { it.equals("off", true) }?.toInt() ?: 0
    val protocol = if (extensions.isEmpty()) Protocol.WireGuard else Protocol.Amnezia(
        (extensions + ("mtu" to mtu.toString())).entries.joinToString("\n") { (k,v) -> "$k=$v" }
    )

    fun open() = dev.awgproxy.shared.AwgTunnelEngine.open(
        fields.getValue("privatekey"), fields.getValue("publickey"), protocol, fields["presharedkey"], keepalive
    )
}
