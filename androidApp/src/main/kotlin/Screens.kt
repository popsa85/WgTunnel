package dev.awgproxy.app

import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val round = RoundedCornerShape(22.dp)


@Composable
private fun Note(value: String) {
    Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun RowScope.Label(title: String, subtitle: String, detail: @Composable () -> Unit = {}) {
    Column(Modifier.weight(1f).padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Note(subtitle)
        detail()
    }
}

@Composable
internal fun Tile(onClick: (() -> Unit)? = null, selected: Boolean = false, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    Surface(shape = round, modifier = Modifier.fillMaxWidth(),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = .55f)) else null) {
        Row(Modifier.then(if (onClick == null) Modifier else Modifier.clickable(enabled = enabled, onClick = onClick))
            .padding(horizontal = 16.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
fun AppSettings(state: Library, busy: Boolean, addTile: () -> Unit, save: (Library) -> Unit) {
    val update by Updates.state.collectAsState()
    val context = LocalContext.current
    Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(shape = round, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Wg Tunnel  ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleLarge)
                var automatic by remember(context) { mutableStateOf(Updates.automatic(context)) }
                Row(
                    Modifier.fillMaxWidth().toggleable(automatic, role = Role.Switch) {
                        Updates.setAutomatic(context, it)
                        automatic = it
                    },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("Проверять обновления автоматически", Modifier.weight(1f))
                    Switch(checked = automatic, onCheckedChange = null)
                }
                if (update.message.isNotEmpty()) Text(update.message, color = MaterialTheme.colorScheme.primary)
                if (update.release != null) {
                    Button(onClick = {
                        if (update.file == null) Updates.download(context) else Updates.install(context)
                    }, enabled = !update.busy, modifier = Modifier.fillMaxWidth()) {
                        Text(if (update.file == null) "Скачать ${update.release?.version}" else "Установить")
                    }
                }
                OutlinedButton(onClick = Updates::checkNow, enabled = !update.busy,
                    modifier = Modifier.fillMaxWidth()) { Text("Проверить сейчас") }
            }
        }
        val prefs = remember(context) { context.getSharedPreferences("vpn", android.content.Context.MODE_PRIVATE) }
        var failover by remember { mutableStateOf(prefs.getBoolean("failover", false)) }
        val running by Session.running.collectAsState()
        val permission = androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
        ) { granted ->
            if (!granted) android.widget.Toast.makeText(context,
                "Без уведомлений предупреждение будет видно только в приложении", android.widget.Toast.LENGTH_LONG).show()
        }
        Tile {
            Label("Автопереключение туннелей", when {
                running -> "Чтобы изменить настройку, отключите VPN"
                else -> "Если сервер не отвечает, пробовать другие туннели по порядку"
            })
            Switch(failover, { enabled ->
                prefs.edit().putBoolean("failover", enabled).apply()
                failover = enabled
                if (enabled && android.os.Build.VERSION.SDK_INT >= 33) {
                    permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                }
            }, enabled = !running && !busy)
        }
        Tile(onClick = addTile) {
            Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_vpn), null, Modifier.size(26.dp),
                tint = MaterialTheme.colorScheme.primary)
            Label("Быстрые настройки", "Добавить плитку Wg Tunnel в шторку")
            Icon(Icons.Default.Add, "Добавить плитку")
        }
        Tile {
            Label("Виброотклик", "При нажатии кнопки подключения")
            Switch(state.haptics, { save(state.copy(haptics = it)) }, enabled = !busy)
        }
        Tile {
            Label("Скорость в битах", if (state.bits) "Кбит/с, Мбит/с" else "КБ/с, МБ/с")
            Switch(state.bits, { save(state.copy(bits = it)) }, enabled = !busy)
        }
    }
}

@Composable
fun Routing(state: Library, running: Boolean, busy: Boolean, save: (Library) -> Unit, apps: () -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Spacer(Modifier.height(6.dp))
        Text("Раздельное туннелирование", style = MaterialTheme.typography.titleLarge)
        Note(if (running) "Отключите VPN для изменения маршрутов." else "Один режим для всех туннелей.")
        Mode.entries.forEach { mode ->
            Tile(if (running || busy) null else ({ save(state.copy(mode = mode)) }), state.mode == mode) {
                RadioButton(state.mode == mode, null, enabled = !running)
                Label(mode.title, mode.hint)
            }
        }
        if (state.mode != Mode.ALL) {
            Tile(apps, enabled = !running && !busy) {
                Icon(if (running) Icons.Default.Lock else Icons.Default.Search, null,
                    tint = if (running) MaterialTheme.colorScheme.onSurfaceVariant else LocalContentColor.current)
                Label("Выбрать приложения", if (running) "Сначала остановите туннель"
                    else "Выбрано — ${state.packages.size}")
                if (!running) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
            }
            Note("Если Android блокирует подключения без VPN, приложения вне туннеля могут остаться без сети.")
        }
    }
}

private class App(val id: String, val name: String, val system: Boolean, val info: ApplicationInfo?)

@Composable
fun Applications(state: Library, enabled: Boolean, back: () -> Unit, save: (Set<String>) -> Unit) {
    val pm = LocalContext.current.packageManager
    var selected by remember { mutableStateOf(state.packages) }
    var query by remember { mutableStateOf("") }
    var onlySelected by remember { mutableStateOf(false) }
    var system by remember { mutableStateOf(false) }
    val apps by produceState<List<App>?>(null) {
        value = withContext(Dispatchers.IO) {
            val installed = pm.getInstalledApplications(0).filter {
                it.enabled && pm.checkPermission("android.permission.INTERNET", it.packageName) == 0
            }.map {
                App(it.packageName, it.loadLabel(pm).toString(), it.flags and ApplicationInfo.FLAG_SYSTEM != 0, it)
            }
            val missing = state.packages - installed.map { it.id }.toSet()
            (installed + missing.map { App(it, "Недоступно", false, null) })
                .sortedWith(compareBy<App> { it.id !in state.packages }.thenBy { it.name.lowercase() })
        }
    }
    val visible = remember(apps, system, query, selected, onlySelected) {
        apps?.filter { (!onlySelected || it.id in selected) && (system || onlySelected || !it.system || it.id in state.packages || query.isNotBlank()) &&
            (it.name.contains(query, true) || it.id.contains(query, true)) }
    }
    val list = rememberLazyListState()
    val focus = LocalFocusManager.current
    val keyboard = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val surface = Color(0xff171f35)
    val field = Color(0xff202c48)
    val accent = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    LaunchedEffect(query, system, onlySelected) { list.scrollToItem(0) }

    Column(Modifier.fillMaxSize().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilledTonalIconButton(onClick = back,
                colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = field)) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Назад")
            }
            Text(state.mode.title, Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            if (selected.isNotEmpty() && enabled && !keyboard) {
                TextButton(contentPadding = PaddingValues(horizontal = 4.dp), onClick = { selected = emptySet(); onlySelected = false }) { Text("Снять все") }
            }
        }
        Surface(shape = round, color = surface) {
            Column(Modifier.padding(10.dp)) {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                    shape = RoundedCornerShape(15.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = field, unfocusedContainerColor = field,
                        unfocusedBorderColor = field, focusedBorderColor = accent,
                        focusedLeadingIconColor = accent, unfocusedLeadingIconColor = secondary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                    trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) {
                        Icon(Icons.Default.Close, "Очистить")
                    } },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    placeholder = { Text("Название или пакет", color = secondary) })
                if (!keyboard) {
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(14.dp))
                        .toggleable(system, role = Role.Switch, onValueChange = { system = it })
                        .padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Системные приложения", Modifier.weight(1f), fontSize = 15.sp)
                        Switch(system, null, colors = SwitchDefaults.colors(
                            uncheckedTrackColor = Color(0xff35415d), uncheckedBorderColor = Color(0xff35415d),
                            uncheckedThumbColor = Color(0xffc4cfe7)))
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp).background(Color(0xff0e162a), RoundedCornerShape(14.dp))
                        .padding(4.dp)) {
                        listOf("Все", "Выбранные · ${selected.size}").forEachIndexed { index, text ->
                            val current = onlySelected == (index == 1)
                            Box(Modifier.weight(1f).clip(RoundedCornerShape(11.dp))
                                .background(if (current) Color(0xff25444f) else Color(0xff0e162a))
                                .clickable(role = Role.Tab) { onlySelected = index == 1 }
                                .heightIn(min = 40.dp).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                                Text(text, color = if (current) accent else secondary, fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
        Surface(Modifier.weight(1f).fillMaxWidth(), shape = round, color = surface) {
            LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
                if (visible == null) item {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else if (visible.isEmpty()) item {
                    Column(Modifier.padding(20.dp)) {
                        Note(when {
                            query.isNotBlank() -> "Ничего не найдено. Измените запрос."
                            onlySelected -> "Приложения пока не выбраны."
                            else -> "Нет приложений. Включите системные приложения."
                        })
                    }
                } else items(visible, key = { it.id }) { app ->
                    val checked = app.id in selected
                    val icon by produceState<Bitmap?>(null, app.id) {
                        value = withContext(Dispatchers.IO) {
                            runCatching { app.info?.loadIcon(pm)?.toBitmap(96, 96) }.getOrNull()
                        }
                    }
                    val canToggle = enabled && (app.info != null || checked)
                    Column(Modifier.fillMaxWidth().background(if (checked) Color(0xff193440) else surface)
                        .toggleable(checked, enabled = canToggle, role = Role.Checkbox) {
                            selected = if (it) selected + app.id else selected - app.id
                        }) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Box(Modifier.size(38.dp)) {
                                icon?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize()) }
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(app.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(app.id, color = secondary, fontSize = 12.sp, lineHeight = 16.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Box(Modifier.size(24.dp).background(if (checked) accent else field, RoundedCornerShape(8.dp))
                                .border(1.dp, if (checked) accent else Color(0xff68799b), RoundedCornerShape(8.dp)),
                                contentAlignment = Alignment.Center) {
                                if (checked) Icon(Icons.Default.Check, null, Modifier.size(18.dp), tint = Color(0xff082331))
                            }
                        }
                        if (app != visible.last()) HorizontalDivider(Modifier.padding(start = 65.dp), color = Color(0xff2b3851))
                    }
                }
            }
        }
        Button(onClick = { focus.clearFocus(); save(selected) }, enabled = enabled && apps != null &&
            (selected.isNotEmpty() || state.mode == Mode.EXCLUDE) && apps.orEmpty().none { it.info == null && it.id in selected },
            modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(18.dp),
            colors = ButtonDefaults.buttonColors(disabledContainerColor = field, disabledContentColor = secondary)) {
            Text("Сохранить выбор", fontWeight = FontWeight.SemiBold)
        }
    }
}
