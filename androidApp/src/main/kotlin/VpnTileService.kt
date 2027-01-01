package dev.awgproxy.app

import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.activity.ComponentActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine

fun Context.startTunnel(state: Library) {
    if (Session.running.value || (state.mode == Mode.INCLUDE && state.included.isEmpty())) return
    Session.profile.value = state.current?.profile ?: return
    Session.routing = state
    startForegroundService(Intent(this, TunnelService::class.java).setAction("connect"))
}

fun Context.stopTunnel() {
    startService(Intent(this, TunnelService::class.java).setAction("stop"))
}

class VpnTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var listening: Job? = null
    private var switching: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listening?.cancel()
        listening = scope.launch {
            val stored = withContext(Dispatchers.IO) {
                runCatching { Vault(applicationContext).read().current?.name }.getOrNull()
            }
            combine(Session.running, Session.link, Session.selectedName, Session.activeName) { running, link, name, active ->
                Triple(running, link, if (running) active ?: Session.routing.selected else (name ?: stored)?.takeIf { it.isNotBlank() })
            }
                .collect { (running, link, name) ->
                    val tile = qsTile ?: return@collect
                    val status = when {
                        !running -> "Отключено"
                        link == Link.CONNECTING -> "Подключение…"
                        link == Link.UNAVAILABLE -> "Все туннели недоступны"
                        link == Link.NO_REPLY -> "Нет ответа"
                        link == Link.ESTABLISHED -> "Подключено"
                        else -> "Остановка…"
                    }
                    tile.state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                    if (Build.VERSION.SDK_INT >= 29) tile.subtitle = if (link == Link.UNAVAILABLE) status else name ?: "Туннель не выбран"
                    tile.contentDescription = "${getString(R.string.app_name)}, ${name.orEmpty()}, $status"
                    tile.updateTile()
                }
        }
    }

    override fun onStopListening() {
        listening?.cancel()
        super.onStopListening()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun { toggle() } else toggle()
    }

    private fun toggle() {
        if (switching?.isActive == true) return
        switching = scope.launch {
            try {
                if (Session.running.value) {
                    stopTunnel()
                    return@launch
                }
                val state = withContext(Dispatchers.IO) { Vault(applicationContext).read() }
                if (state.current == null || (state.mode == Mode.INCLUDE && state.included.isEmpty()) ||
                    VpnService.prepare(this@VpnTileService) != null) {
                    openApp()
                } else startTunnel(state)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                openApp()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 2, intent, PendingIntent.FLAG_IMMUTABLE))
        } else startActivityAndCollapse(intent)
    }
}

fun ComponentActivity.requestVpnTile() {
    val manual = "Откройте редактирование быстрых настроек и добавьте Wg Tunnel"
    fun message(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    if (Build.VERSION.SDK_INT < 33) return message(manual)
    getSystemService(StatusBarManager::class.java).requestAddTileService(
        ComponentName(this, VpnTileService::class.java), getString(R.string.app_name),
        Icon.createWithResource(this, R.drawable.ic_vpn), mainExecutor
    ) { result ->
        when (result) {
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> message("Плитка добавлена")
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> message("Плитка уже добавлена")
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> Unit
            else -> message(manual)
        }
    }
}
