package dev.awgproxy.app

import android.content.ClipboardManager
import android.net.VpnService
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.material.icons.automirrored.filled.ArrowBack

import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*

private enum class Operation { IDLE, IMPORT, SAVE, SELECT }
private enum class Page { HOME, SETTINGS, ROUTING, APPS, EDIT, QR }

class MainActivity : ComponentActivity() {
    private val vault by lazy { Vault(this) }
    private var library by mutableStateOf<Library?>(null)
    private var page by mutableStateOf(Page.HOME)
    private var original by mutableStateOf<Saved?>(null)
    private var initial by mutableStateOf("")
    private var error by mutableStateOf<String?>(null)
    private var operation by mutableStateOf(Operation.IDLE)
    private val busy get() = operation != Operation.IDLE

    private fun connect() {
        library?.let { startTunnel(it) }
    }

    private val consent = registerForActivityResult(StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) connect() else Session.status.value = "VPN не разрешён"
    }

    private fun edit(item: Saved?, config: String = "") {
        original = item
        initial = item?.config ?: config
        page = Page.EDIT
    }

    private val picker = registerForActivityResult(GetContent()) { uri ->
        if (uri == null) return@registerForActivityResult
        operation = Operation.IMPORT
        lifecycleScope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    require(uri.scheme == "content")
                    val bytes = ByteArray(65537)
                    try {
                        var n = 0
                        checkNotNull(contentResolver.openInputStream(uri)).use { input ->
                            while (n < bytes.size) {
                                val count = input.read(bytes, n, bytes.size - n)
                                if (count <= 0) break
                                n += count
                            }
                        }
                        require(n < bytes.size)
                        String(bytes, 0, n, Charsets.UTF_8)
                    } finally { bytes.fill(0) }
                }
                edit(null, text)
            } catch (_: Exception) {
                error = "Не удалось прочитать файл. Выберите .conf до 64 КиБ."
            } finally { operation = Operation.IDLE }
        }
    }

    private fun save(next: Library, target: Page = page) {
        if (busy) return
        val current = library
        if (next == current && target == page) return
        operation = if (current != null && current.selected != next.selected &&
            current.copy(selected = next.selected) == next) Operation.SELECT else Operation.SAVE
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { vault.write(next) }
                library = next
                Session.selectedName.value = next.current?.name.orEmpty()
                if (!Session.running.value) {
                    Session.profile.value = next.current?.profile
                    Session.routing = next
                    Session.status.value = "Отключено"
                }
                initial = ""
                original = null
                page = target
            } catch (_: Exception) {
                error = "Не удалось сохранить данные в защищённом хранилище."
            } finally { operation = Operation.IDLE }
        }
    }

    private fun back() {
        if (busy) return
        page = when (page) {
            Page.APPS -> Page.ROUTING
            Page.EDIT -> { initial = ""; original = null; Page.HOME }
            else -> Page.HOME
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Updates.start(this)
        lifecycleScope.launch {
            try {
                library = withContext(Dispatchers.IO) { vault.read() }
                Session.selectedName.value = library?.current?.name.orEmpty()
            }
            catch (_: Exception) { error = "Не удалось открыть хранилище. Сохранённые данные не изменены." }
        }
        setContent {
            val state = library
            val running by Session.running.collectAsState()
            val status by Session.status.collectAsState()
            val activeName by Session.activeName.collectAsState()

            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                }
            }
            val colors = darkColorScheme(primary = Color(0xff85e8e1), onPrimary = Color(0xff082331),
                background = Color(0xff090e1c), surface = Color(0xff171f34), primaryContainer = Color(0xff223e50),
                onPrimaryContainer = Color(0xffc7fff9), onSurfaceVariant = Color(0xffa4b1ce),
                onSurface = Color(0xfff1f5ff), onBackground = Color(0xfff1f5ff),
                surfaceContainerHigh = Color(0xff1a233c), secondaryContainer = Color(0xff283a5d))
            MaterialTheme(colorScheme = colors) {
                error?.let { message ->
                    val close = { error = null; if (library == null) finish() }
                    AlertDialog(onDismissRequest = close, text = { Text(message) },
                        confirmButton = { TextButton(onClick = close) { Text("Закрыть") } })
                }
                if (state == null) {
                    Box(Modifier.fillMaxSize().background(colors.background), contentAlignment = androidx.compose.ui.Alignment.Center) {
                        CircularProgressIndicator()
                    }
                    return@MaterialTheme
                }
                BackHandler(page != Page.HOME) { back() }
                Scaffold { padding ->
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
                        Color(0xff171d3a), Color(0xff10162a), colors.background
                    ))).padding(padding).imePadding(), contentAlignment = androidx.compose.ui.Alignment.TopCenter) {
                        if (page != Page.APPS) Contours()
                        Column(Modifier.widthIn(max = if (page == Page.HOME) 1050.dp else 620.dp)
                            .fillMaxHeight().padding(horizontal = 18.dp)) {
                            if (page == Page.SETTINGS || page == Page.ROUTING) {
                                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    IconButton(onClick = ::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
                                    Text(if (page == Page.SETTINGS) "Настройки приложения" else "Маршрутизация",
                                        style = MaterialTheme.typography.titleLarge)
                                }
                            }
                            when (page) {
                                Page.HOME -> Home(if (running && activeName != null) state.copy(selected = activeName) else state,
                                    running, status, busy,
                                    settings = { page = Page.SETTINGS }, routing = { page = Page.ROUTING },
                                    scan = { page = Page.QR }, edit = { edit(it) }, importFile = { picker.launch("*/*") },
                                    select = { save(state.copy(selected = it.name)) },
                                    delete = { item -> save(state.copy(entries = state.entries - item,
                                        selected = if (state.current == item) null else state.selected)) }) {
                                    if (running) stopTunnel()
                                    else VpnService.prepare(this@MainActivity)?.let(consent::launch) ?: connect()
                                }
                                Page.SETTINGS -> AppSettings(state, busy, { requestVpnTile() }) { save(it) }
                                Page.ROUTING -> Routing(state, running, busy, { save(it) }, { page = Page.APPS })
                                Page.APPS -> Applications(state, !running && !busy, ::back) {
                                    save(state.withPackages(it), Page.ROUTING)
                                }
                                Page.QR -> QrScanner(::back) { edit(null, it) }
                                Page.EDIT -> Editor(state)
                            }
                        }
                        if (operation == Operation.IMPORT || operation == Operation.SAVE) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun Editor(state: Library) {
        var name by remember { mutableStateOf(original?.name.orEmpty()) }
        var draft by remember { mutableStateOf(initial) }
        var problem by remember { mutableStateOf<String?>(null) }
        DisposableEffect(Unit) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        }
        Column(Modifier.fillMaxSize().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(if (original == null) "Новый туннель" else "Изменить туннель", style = MaterialTheme.typography.headlineSmall)
            OutlinedTextField(name, { if (it.length <= 60) name = it; problem = null },
                Modifier.fillMaxWidth(), singleLine = true, label = { Text("Название туннеля") })
            OutlinedTextField(draft, { draft = it; problem = null }, Modifier.fillMaxWidth().weight(1f),
                label = { Text("Конфигурация WG / AWG") },
                placeholder = { Text("Вставьте весь текст .conf с [Interface] и [Peer]") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            OutlinedButton(onClick = {
                val clip = getSystemService(ClipboardManager::class.java).primaryClip
                val value = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                if (value.isNullOrBlank()) problem = "В буфере обмена нет текста"
                else { draft = value; problem = null }
            }, modifier = Modifier.fillMaxWidth()) { Text("Вставить из буфера") }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = ::back) { Text("Отмена") }
                Button(enabled = !busy && draft.isNotBlank() && name.isNotBlank(), onClick = {
                    val title = name.trim()
                    if (state.entries.any { it != original && it.name.equals(title, true) }) {
                        problem = "Такое название уже есть"
                        return@Button
                    }
                    try { Profile.checked(draft) } catch (_: Exception) {
                        problem = "Проверьте ключи, Address, Endpoint, AllowedIPs и параметры AWG"
                        return@Button
                    }
                    val item = Saved(title, draft)
                    val entries = if (original == null) state.entries + item else state.entries.map {
                        if (it == original) item else it
                    }
                    val selected = if (original == null || original == state.current) title else state.selected
                    save(state.copy(entries = entries, selected = selected), Page.HOME)
                }) { Text("Сохранить") }
            }
        }
    }
}
