package dev.awgproxy.app

import android.app.*
import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.os.SystemClock.elapsedRealtime
import android.system.*
import android.system.OsConstants.*
import dev.awgproxy.shared.PacketSink
import java.net.*
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow

data class Sample(val time: Long, val sent: Long, val received: Long)

enum class Link { IDLE, CONNECTING, ESTABLISHED, NO_REPLY, UNAVAILABLE }

object Session {
    val remainingSeconds = MutableStateFlow<Int?>(null)
    val activeName = MutableStateFlow<String?>(null)
    val selectedName = MutableStateFlow<String?>(null)
    val link = MutableStateFlow(Link.IDLE)
    val endpointIp = MutableStateFlow<String?>(null)
    var routing = Library()
    val history = MutableStateFlow<List<Sample>>(emptyList())
    val attemptStart = MutableStateFlow(0L)
    val started get() = attemptStart.value
    val profile = MutableStateFlow<Profile?>(null)
    val status = MutableStateFlow("Отключено")
    val running = MutableStateFlow(false)
}

class TunnelService : VpnService() {
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var stopping = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") {
            stopping = true
            stopSelf()
            return START_NOT_STICKY
        }
        val profile = Session.profile.value
        if (profile == null || intent?.action != "connect") {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!Session.running.compareAndSet(false, true)) return START_NOT_STICKY
        stopping = false
        val rules = Session.routing
        Session.activeName.value = rules.selected
        Session.history.value = emptyList()
        Session.attemptStart.value = elapsedRealtime()
        Session.link.value = Link.CONNECTING
        val channel = "tunnel"
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, "VPN", NotificationManager.IMPORTANCE_LOW)
        )
        val stop = PendingIntent.getService(this, 1, Intent(this, TunnelService::class.java).setAction("stop"),
            PendingIntent.FLAG_IMMUTABLE)
        startForeground(1, Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_vpn)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("Служба VPN запущена")
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE))
            .addAction(Notification.Action.Builder(null, "Отключить", stop).build())
            .setOngoing(true).build())
        worker.execute {
            try {
                Session.status.value = "Подключение…"
                val auto = getSharedPreferences("vpn", MODE_PRIVATE).getBoolean("failover", false)
                if (auto && rules.current != null) runAutomatic(rules)
                else runVpn(profile, rules)
            } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
                Session.status.value = "Приложение удалено. Обновите список в настройках"
            } catch (_: UnknownHostException) {
                Session.status.value = "Не удалось найти сервер"
            } catch (_: IllegalArgumentException) {
                Session.status.value = "Проверьте параметры профиля"
            } catch (_: Exception) {
                Session.status.value = "Ошибка TUN или UDP. Проверьте сеть и разрешение VPN"
            } finally {
                clearAlert()
                Session.remainingSeconds.value = null
                Session.activeName.value = null
                if (stopping) Session.status.value = "Отключено"
                Session.endpointIp.value = null
                Session.link.value = Link.IDLE
                Session.running.value = false
                stopSelfResult(startId)
            }
        }
        return START_NOT_STICKY
    }

    override fun onRevoke() {
        stopping = true
        super.onRevoke()
    }

    override fun onDestroy() {
        stopping = true
        worker.shutdown()
        super.onDestroy()
    }

    private fun vpnBuilder(p: Profile, rules: Library): Builder {
        val builder = Builder().setSession(getString(R.string.app_name)).setMtu(p.mtu).setBlocking(false)
        require(rules.mode != Mode.INCLUDE || rules.packages.isNotEmpty())
        for (pkg in rules.packages) {
            when (rules.mode) {
                Mode.INCLUDE -> builder.addAllowedApplication(pkg)
                Mode.EXCLUDE -> builder.addDisallowedApplication(pkg)
                Mode.ALL -> Unit
            }
        }
        p.addresses.forEach { builder.addAddress(it.ip, it.bits) }
        p.routes.forEach { builder.addRoute(it.ip, it.bits) }
        p.dns.forEach { builder.addDnsServer(it) }
        return builder
    }

    private fun clearAlert() = getSystemService(NotificationManager::class.java).cancel(2)

    private fun alertUnavailable() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("outages", "Недоступность туннелей",
            NotificationManager.IMPORTANCE_HIGH))
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED) return
        manager.notify(2, Notification.Builder(this, "outages")
            .setSmallIcon(R.drawable.ic_vpn)
            .setContentTitle("Все туннели недоступны")
            .setContentText("Wg Tunnel продолжит попытки подключения")
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE))
            .setOnlyAlertOnce(true).build())
    }

    // Resolve backup hosts on the physical network even when the previous VPN DNS is down.
    private fun resolve(host: String, deadline: Failover.Attempt): InetAddress {
        Os.inet_pton(AF_INET, host)?.let { return it }
        Os.inet_pton(AF_INET6, host)?.let { return it }
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        fun usable(network: android.net.Network): Boolean {
            val caps = cm.getNetworkCapabilities(network) ?: return false
            return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
        val network = cm.activeNetwork?.takeIf(::usable) ?: cm.allNetworks.firstOrNull(::usable)
            ?: throw UnknownHostException()
        val lookup = java.util.concurrent.FutureTask { network.getByName(host) }
        Thread(lookup, "VPN DNS").start()
        try {
            while (!stopping && deadline.remainingMs(elapsedRealtime()) > 0) {
                try {
                    return lookup.get(100, java.util.concurrent.TimeUnit.MILLISECONDS)
                } catch (_: java.util.concurrent.TimeoutException) {
                    updateCountdown(deadline)
                }
            }
            throw UnknownHostException()
        } catch (_: java.util.concurrent.ExecutionException) {
            throw UnknownHostException()
        } finally {
            lookup.cancel(true)
        }
    }

    private fun updateCountdown(deadline: Failover.Attempt) {
        Session.remainingSeconds.value = deadline.secondsLeft(elapsedRealtime())
    }

    private fun runAutomatic(rules: Library) {
        val order = Failover(rules.entries.size, rules.entries.indexOf(rules.current))
        var tun: ParcelFileDescriptor? = null
        var installed = checkNotNull(rules.current).profile
        try {
            // Keep the existing interface until Android accepts its replacement.
            if (stopping) return
            tun = checkNotNull(vpnBuilder(installed, rules).establish())
            while (!stopping) {
                val entry = rules.entries[order.index]
                val p = entry.profile
                if (Session.activeName.value != entry.name) Session.endpointIp.value = null
                Session.activeName.value = entry.name
                var established = false
                try {
                    val deadline = Failover.Attempt(elapsedRealtime())
                    updateCountdown(deadline)
                    val endpoint = resolve(p.host, deadline)
                    if (deadline.remainingMs(elapsedRealtime()) == 0L) throw SocketTimeoutException()
                    if (stopping) return
                    DatagramSocket(p.localPort).use { socket ->
                        check(protect(socket))
                        socket.connect(endpoint, p.port)
                        Session.endpointIp.value = endpoint.hostAddress
                        ParcelFileDescriptor.fromDatagramSocket(socket).use { udp ->
                            p.open().use { tunnel ->
                                // A stalled UDP operation must not hold up the failover loop.
                                val fd = udp.fileDescriptor
                                Os.fcntlInt(fd, F_SETFL, Os.fcntlInt(fd, F_GETFL, 0) or O_NONBLOCK)
                                pump(p, checkNotNull(tun).fileDescriptor, fd, tunnel, deadline) {
                                    Session.remainingSeconds.value = null
                                    if (installed !== p) {
                                        val old = tun
                                        tun = checkNotNull(vpnBuilder(p, rules).establish())
                                        installed = p
                                        old?.close()
                                    }
                                    if (Session.link.value != Link.ESTABLISHED) {
                                        Session.history.value = emptyList()
                                        Session.attemptStart.value = elapsedRealtime()
                                    }
                                    if (order.unavailable) clearAlert()
                                    order.established()
                                    established = true
                                    checkNotNull(tun).fileDescriptor
                                }
                            }
                        }
                    }
                } catch (_: java.io.IOException) {
                    // DNS and socket failures count as a failed peer attempt.
                } catch (_: ErrnoException) {
                    // Network changes can invalidate the connected UDP socket.
                }
                if (stopping) return
                if (established) continue // Confirm a quiet or broken session with a fresh handshake.
                Session.endpointIp.value = null
                Session.history.value = emptyList()
                val wasDown = order.unavailable
                val pause = order.failed()
                Session.link.value = if (order.unavailable) Link.UNAVAILABLE else Link.CONNECTING
                if (!wasDown && order.unavailable) alertUnavailable()
                if (pause) {
                    val until = elapsedRealtime() + Failover.RETRY_MS
                    while (!stopping && elapsedRealtime() < until) Thread.sleep(150)
                }
            }
        } finally {
            tun?.close()
        }
    }

    private fun runVpn(p: Profile, rules: Library) {
        val endpoint = InetAddress.getByName(p.host)
        if (stopping) return
        DatagramSocket(p.localPort).use { socket ->
            check(protect(socket))
            socket.connect(endpoint, p.port)
            Session.endpointIp.value = endpoint.hostAddress
            val builder = vpnBuilder(p, rules)
            ParcelFileDescriptor.fromDatagramSocket(socket).use { udp ->
                p.open().use { tunnel ->
                    if (stopping) return
                    checkNotNull(builder.establish()).use { tun ->
                        pump(p, tun.fileDescriptor, udp.fileDescriptor, tunnel)
                    }
                }
            }
        }
    }

    private fun pump(p: Profile, tun: java.io.FileDescriptor, udp: java.io.FileDescriptor,
                     tunnel: dev.awgproxy.shared.PacketTunnel,
                     deadline: Failover.Attempt? = null,
                     onReady: (() -> java.io.FileDescriptor)? = null) {
        var ready = onReady == null
        val attempt = elapsedRealtime()
        var lastReply = attempt
        var currentTun = tun
        val fds = arrayOf(tun, udp).map { descriptor ->
            StructPollfd().apply { fd = descriptor; events = POLLIN.toShort() }
        }.toTypedArray()
        val udpOnly = arrayOf(fds[1])
        val ip = ByteArray(p.mtu + 64)
        val ipView = ByteBuffer.wrap(ip)
        val wire = ByteArray(65536)
        var sent = 0L
        var received = 0L
        var lastData = 0L
        val sink = object : PacketSink {
            override fun network(packet: ByteBuffer) {
                val n = packet.remaining()
                check(Os.write(udp, packet) == n)
                sent += n
            }
            override fun plaintext(packet: ByteBuffer) {
                if (p.routes.none { it.permits(packet) }) return
                val n = packet.remaining()
                check(Os.write(currentTun, packet) == n)
                received += n
                lastData = elapsedRealtime()
            }
        }
        // awgtun sends a transport keepalive after accepting the handshake response.
        // Count only output produced while processing a packet from the connected peer.
        fun acknowledge() {
            lastReply = elapsedRealtime()
            if (!ready) {
                currentTun = checkNotNull(onReady).invoke()
                // Preserve cumulative counters when refreshing a quiet peer.
                Session.history.value.lastOrNull()?.let { previous ->
                    sent += previous.sent
                    received += previous.received
                    lastData = previous.time
                }
                fds[0].fd = currentTun
                ready = true
            }
            Session.link.value = Link.ESTABLISHED
        }
        val incoming = object : PacketSink {
            override fun network(packet: ByteBuffer) {
                sink.network(packet)
                acknowledge()
            }
            override fun plaintext(packet: ByteBuffer) {
                acknowledge()
                sink.plaintext(packet)
            }
        }
        tunnel.encrypt(ByteArray(0), 0, sink)
        var nextTick = elapsedRealtime()
        var nextReport = 0L
        while (!stopping) {
            try {
                val now = elapsedRealtime()
                if (onReady != null) {
                    if (!ready && now - attempt >= 1500) {
                        Session.link.compareAndSet(Link.ESTABLISHED, Link.CONNECTING)
                    }
                    if (!ready) {
                        if (checkNotNull(deadline).remainingMs(now) == 0L) return
                        updateCountdown(deadline)
                    }
                    if (ready && now - lastReply >= Failover.QUIET_MS) return
                }
                if (now >= nextTick) {
                    tunnel.tick(sink)
                    nextTick = now + 100
                }
                if (ready && now >= nextReport) {
                    if (onReady == null && now - Session.started >= 15000) {
                        Session.link.compareAndSet(Link.CONNECTING, Link.NO_REPLY)
                    }
                    val state = when {
                        received == 0L -> "Ожидание входящего IP-трафика"
                        now - lastData > 30000 -> "Нет входящих данных более 30 с"
                        else -> "Получены данные от пира"
                    }
                    Session.history.value = Session.history.value.takeLast(60) + Sample(now, sent, received)
                    Session.status.value = state
                    nextReport = now + 500
                }
                // Do not feed queued IP packets to a candidate before its handshake.
                Os.poll(if (ready) fds else udpOnly, 100)
                for ((i, fd) in fds.withIndex()) {
                    if (!ready && i == 0) continue
                    val flags = fd.revents.toInt()
                    if (flags and (POLLERR or POLLHUP or POLLNVAL) != 0) {
                        if (i == 1 && onReady != null) return
                        error("VPN descriptor error")
                    }
                    if (flags and POLLIN == 0) continue
                    val buffer = if (i == 0) ip else wire
                    val n = Os.read(fd.fd, buffer, 0, buffer.size)
                    if (i == 0) {
                        check(n > 0)
                        ipView.limit(n)
                        if (p.routes.any { it.permits(ipView, outgoing = true) }) tunnel.encrypt(ip, n, sink)
                    } else if (n > 0) {
                        // JNI copies the entire Java array even when the datagram is short.
                        tunnel.receive(wire.copyOf(n), n, incoming)
                    }
                }
            } catch (e: ErrnoException) {
                if (e.errno != EINTR && e.errno != EAGAIN) throw e
            }
        }
    }
}
