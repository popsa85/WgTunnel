package dev.awgproxy.app

/** Retry the current peer first after a live session goes quiet. */
internal class Failover(private val count: Int, initial: Int) {
    var index = initial
        private set
    private var failures = 0
    var unavailable = false
        private set

    init { require(initial in 0 until count) }

    fun established() {
        failures = 0
        unavailable = false
    }

    /** True at the end of each failed pass, when retries need backing off. */
    fun failed(): Boolean {
        index = (index + 1) % count
        if (++failures < count) return false
        failures = 0
        unavailable = true
        return true
    }

    class Attempt(private val start: Long) {
        fun remainingMs(now: Long) = (HANDSHAKE_MS - (now - start)).coerceAtLeast(0)
        fun secondsLeft(now: Long) = ((remainingMs(now) + 999) / 1000).toInt()
    }

    companion object {
        const val QUIET_MS = 60_000L
        const val HANDSHAKE_MS = 8_000L
        const val RETRY_MS = 30_000L
    }
}
