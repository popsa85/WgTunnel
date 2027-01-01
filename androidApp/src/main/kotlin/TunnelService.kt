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

enum class Link { IDLE, CONNECTING, ESTABLISHED, NO_REPLY }

object Session {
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
                runVpn(profile, rules)
            } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
                Session.status.value = "Приложение удалено. Обновите список в настройках"
            } catch (_: UnknownHostException) {
                Session.status.value = "Не удалось найти сервер"
            } catch (_: IllegalArgumentException) {
                Session.status.value = "Проверьте параметры профиля"
            } catch (_: Exception) {
                Session.status.value = "Ошибка TUN или UDP. Проверьте сеть и разрешение VPN"
            } finally {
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

    private fun runVpn(p: Profile, rules: Library) {
        val endpoint = InetAddress.getByName(p.host)
        if (stopping) return
        DatagramSocket(p.localPort).use { socket ->
            check(protect(socket))
            socket.connect(endpoint, p.port)
            Session.endpointIp.value = endpoint.hostAddress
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
                     tunnel: dev.awgproxy.shared.PacketTunnel) {
        val fds = arrayOf(tun, udp).map { descriptor ->
            StructPollfd().apply { fd = descriptor; events = POLLIN.toShort() }
        }.toTypedArray()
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
                check(Os.write(tun, packet) == n)
                received += n
                lastData = elapsedRealtime()
            }
        }
        // awgtun sends a transport keepalive after accepting the handshake response.
        // Count only output produced while processing a packet from the connected peer.
        val incoming = object : PacketSink {
            override fun network(packet: ByteBuffer) {
                sink.network(packet)
                Session.link.value = Link.ESTABLISHED
            }
            override fun plaintext(packet: ByteBuffer) {
                sink.plaintext(packet)
                Session.link.value = Link.ESTABLISHED
            }
        }
        tunnel.encrypt(ByteArray(0), 0, sink)
        var nextTick = elapsedRealtime()
        var nextReport = 0L
        while (!stopping) {
            try {
                val now = elapsedRealtime()
                if (now >= nextTick) {
                    tunnel.tick(sink)
                    nextTick = now + 100
                }
                if (now >= nextReport) {
                    if (now - Session.started >= 15000) {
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
                Os.poll(fds, 100)
                for ((i, fd) in fds.withIndex()) {
                    val flags = fd.revents.toInt()
                    check(flags and (POLLERR or POLLHUP or POLLNVAL) == 0)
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
