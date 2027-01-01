package dev.awgproxy.shared

sealed interface Protocol {
    data object WireGuard : Protocol
    class Amnezia(val config: String) : Protocol
}

interface TunnelEngine {
    fun open(privateKey: String, peerPublicKey: String, protocol: Protocol): AutoCloseable
}
