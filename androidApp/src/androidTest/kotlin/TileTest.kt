package dev.awgproxy.app

import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.DatagramSocket
import java.net.InetAddress
import java.security.SecureRandom

class TileTest {
    @Test fun toggleFromQuickSettings() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("tileTest") == "true")
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        check(!Session.running.value && VpnService.prepare(ctx) == null)
        val vault = Vault(ctx)
        val before = vault.read()
        val component = "${ctx.packageName}/.VpnTileService"
        fun shell(cmd: String) = ParcelFileDescriptor.AutoCloseInputStream(
            inst.uiAutomation.executeShellCommand(cmd)
        ).bufferedReader().use { it.readText() }
        val added = !shell("settings get secure sysui_qs_tiles").contains("VpnTileService")
        fun key() = Base64.encodeToString(ByteArray(32).also(SecureRandom()::nextBytes), Base64.NO_WRAP)
        fun waitFor(condition: () -> Boolean) {
            repeat(80) {
                if (condition()) return
                Thread.sleep(100)
            }
            error("Timed out waiting for VPN tile")
        }
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { socket ->
            val item = Saved("Tile test", """
                [Interface]
                PrivateKey = ${key()}
                Address = 10.77.0.2/32
                [Peer]
                PublicKey = ${key()}
                AllowedIPs = 10.77.0.1/32
                Endpoint = 127.0.0.1:${socket.localPort}
            """.trimIndent())
            try {
                vault.write(Library(listOf(item), item.name))
                Session.profile.value = null
                if (added) shell("cmd statusbar add-tile $component")
                shell("cmd statusbar expand-settings")
                Thread.sleep(1800)
                shell("cmd statusbar click-tile $component")
                waitFor { Session.running.value && (Session.history.value.lastOrNull()?.sent ?: 0L) > 0L }
                check(Session.profile.value?.port == socket.localPort)
                shell("cmd statusbar click-tile $component")
                waitFor { !Session.running.value }
            } finally {
                if (Session.running.value) ctx.stopTunnel()
                shell("cmd statusbar collapse")
                if (added) shell("cmd statusbar remove-tile $component")
                vault.write(before)
                Session.routing = before
                Session.profile.value = before.current?.profile
            }
        }
    }
}
