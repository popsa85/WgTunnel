package dev.awgproxy.app

import android.os.SystemClock.elapsedRealtime
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import dev.awgproxy.shared.Protocol
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp


private val mint = Color(0xff70efd1)
private val blue = Color(0xff87baff)

@Composable
fun Home(state: Library, running: Boolean, status: String, busy: Boolean,
         settings: () -> Unit, routing: () -> Unit, edit: (Saved?) -> Unit,
         importFile: () -> Unit, scan: () -> Unit, select: (Saved) -> Unit, delete: (Saved) -> Unit, toggle: () -> Unit) {
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<Saved?>(null) }
    var collapsed by remember { mutableStateOf(false) }
    var queue by remember { mutableStateOf(emptyList<Saved>()) }
    val results = remember(state.entries, running) { mutableStateMapOf<Saved, ProbeResult>() }
    val checking = queue.isNotEmpty()
    val enabled = !busy && !running && !checking
    LaunchedEffect(queue, running, state.entries) {
        if (running || queue.any { it !in state.entries }) {
            queue = emptyList()
            return@LaunchedEffect
        }
        val batch = queue
        try {
            for (item in batch) {
                results[item] = ProbeResult.Checking
                results[item] = probeTunnel(item.profile)
            }
        } finally {
            batch.forEach { if (results[it] == ProbeResult.Checking) results.remove(it) }
            if (queue === batch) queue = emptyList()
        }
    }
    val needsApps = state.mode == Mode.INCLUDE && state.included.isEmpty()
    val action = when {
        running -> "Отключить"
        state.current == null -> "Добавить туннель"
        needsApps -> "Выбрать приложения"
        else -> "Подключить"
    }
    val haptic = LocalHapticFeedback.current
    val activate: () -> Unit = {
        if (!busy) {
            queue = emptyList()
            if (state.haptics) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            when {
                running -> toggle()
                state.current == null -> adding = true
                needsApps -> routing()
                else -> toggle()
            }
        }
    }
    removing?.let { item ->
        AlertDialog(onDismissRequest = { removing = null }, containerColor = menuSurface,
            icon = { Icon(Icons.Default.Delete, null, tint = coral) }, title = { Text("Удалить «${item.name}»?") },
            text = { Text("Конфигурация будет удалена с устройства.") },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Отмена") } },
            confirmButton = { TextButton(onClick = { removing = null; delete(item) }) { Text("Удалить", color = coral) } })
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            val update by Updates.state.collectAsState()
            IconButton(onClick = settings, enabled = !busy) {
                BadgedBox(badge = { if (update.release != null) Badge(containerColor = mint) }) {
                    Icon(Icons.Default.Settings, "Настройки приложения")
                }
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Text(androidx.compose.ui.res.stringResource(R.string.app_name), fontSize = 21.sp, letterSpacing = (-.6).sp, fontWeight = FontWeight.Bold)
            }
            Box {
                IconButton(onClick = { adding = true }, enabled = enabled,
                    colors = IconButtonDefaults.iconButtonColors(containerColor = Color.White.copy(.07f))) {
                    Icon(Icons.Default.Add, "Добавить туннель", tint = mint)
                }
                TunnelMenu(adding, { adding = false }) {
                    MenuAction("Сканировать QR", mint, { QrIcon() }) { adding = false; scan() }
                    MenuDivider()
                    MenuAction("Из файла .conf", blue, { ConfigIcon() }) { adding = false; importFile() }
                    MenuDivider()
                    MenuAction("Создать вручную", Color(0xffb5a5ff),
                        { Icon(Icons.Default.Edit, null, Modifier.size(20.dp)) }) { adding = false; edit(null) }
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val wide = maxWidth >= 700.dp
            val compact = maxHeight < 715.dp
            val panel: LazyListScope.() -> Unit = {
                item {
                    Traffic(state.bits)
                }
                item {
                    Surface(onClick = routing, shape = RoundedCornerShape(20.dp), color = Color(0xff1a243e)) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            RouteIcon()
                            Label("Маршрутизация", state.mode.title + if (state.mode == Mode.ALL) "" else " · ${state.packages.size}")
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = muted)
                        }
                    }
                }
                item {
                    Row(Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = state.entries.isNotEmpty()) { collapsed = !collapsed }
                        .padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Туннели", fontWeight = FontWeight.SemiBold, fontSize = 19.sp)
                        Text("  ${state.entries.size}", color = muted)
                        Spacer(Modifier.weight(1f))
                        if (state.entries.isNotEmpty() && !running) {
                            TextButton(enabled = !busy, onClick = {
                                collapsed = false
                                results.clear()
                                queue = if (checking) emptyList() else state.entries
                            }) { Text(if (checking) "Остановить" else "Проверить все") }
                        }
                        if (state.entries.isNotEmpty()) Icon(if (collapsed) Icons.Default.KeyboardArrowDown
                            else Icons.Default.KeyboardArrowUp, if (collapsed) "Развернуть" else "Свернуть", tint = muted)
                    }
                }
                if (state.entries.isEmpty()) item {
                    Text(
                        "Нажмите «+» в правом верхнем углу, чтобы отсканировать QR-код, выбрать файл .conf или добавить туннель вручную.",
                        modifier = Modifier.padding(horizontal = 6.dp),
                        color = muted,
                        fontSize = 15.sp,
                        lineHeight = 22.sp
                    )
                }
                if (!collapsed) items(state.entries, key = { it.name }) { item ->
                    ProfileRow(item, item == state.current, enabled, { select(item) }, { edit(item) },
                        { removing = item }, results[item], { queue = listOf(item) })
                }
                if (running) item { Text("Для проверки или изменения туннелей отключите VPN", color = muted, fontSize = 13.sp) }
            }
            val hero: @Composable () -> Unit = {
                Connection(state.current?.name, running, status, action, compact && !wide, activate)
            }
            if (wide) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.Center) { hero() }
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(vertical = 16.dp), content = panel)
                }
            } else {
                LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 24.dp)) {
                    item { hero() }
                    panel()
                }
            }
        }
    }
}

private val muted = Color(0xffa4b1ce)

@Composable
private fun RouteIcon() {
    Canvas(Modifier.size(24.dp)) {
        val u = size.width/24
        drawPath(Path().apply {
            moveTo(4*u,12*u); lineTo(9*u,12*u); lineTo(15*u,5*u); lineTo(20*u,5*u)
            moveTo(9*u,12*u); lineTo(15*u,19*u); lineTo(20*u,19*u)
        }, blue, style = Stroke(2.dp.toPx(), join = StrokeJoin.Round))
        listOf(Offset(4*u,12*u),Offset(20*u,5*u),Offset(20*u,19*u)).forEach { drawCircle(blue,2.7f*u,it) }
    }
}

@Composable
private fun ProfileRow(item: Saved, selected: Boolean, enabled: Boolean, select: () -> Unit,
                       edit: () -> Unit, delete: () -> Unit, result: ProbeResult?, probe: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val bg by animateColorAsState(if (selected) Color(0xff193440) else Color(0xff171f34), label = "profile")
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(bg)
        .border(1.dp, if (selected) mint.copy(.35f) else Color.Transparent, RoundedCornerShape(18.dp))
        .clickable(enabled = enabled, onClick = select).padding(start = 16.dp,end = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        val dark = MaterialTheme.colorScheme.surface.luminance() < .5f
        val ink = if (dark) Color.White else Color.Black
        val mark = when (item.profile.protocol) {
            Protocol.WireGuard -> R.drawable.ic_wireguard
            is Protocol.Amnezia -> R.drawable.ic_amneziawg
        }
        Box(Modifier.size(38.dp).background(if (dark) Color(0xff30384a) else Color(0xffedf0f4), CircleShape),
            contentAlignment = Alignment.Center) {
            Icon(painterResource(mark), null, Modifier.size(24.dp), tint = ink)
        }
        val connectedIp by Session.endpointIp.collectAsState()
        val host = item.profile.host
        val address = if (selected) connectedIp ?: host else host
        Label(item.name, "${item.kind}  ·  $address") {
            if (result != null) {
                val (text, color) = when (result) {
                    ProbeResult.Checking -> "Проверка…" to blue
                    is ProbeResult.Available -> "Доступен · ${result.millis} мс" to mint
                    ProbeResult.Timeout -> "Нет ответа" to coral
                    ProbeResult.UnknownHost -> "Не найден адрес сервера" to coral
                    ProbeResult.Failed -> "Ошибка подключения" to coral
                }
                Text(text, color = color, fontSize = 13.sp)
            }
        }
        if (selected) Icon(Icons.Default.Check, "Выбран", Modifier.size(20.dp), tint = mint)
        Box {
            IconButton(onClick = { menu = true }, enabled = enabled) { Icon(Icons.Default.MoreVert, "Действия") }
            TunnelMenu(menu, { menu = false }) {
                MenuAction("Проверить доступность", blue, { Icon(Icons.Default.Refresh, null, Modifier.size(20.dp)) }) {
                    menu = false; probe()
                }
                MenuDivider()
                MenuAction("Изменить", mint, { Icon(Icons.Default.Edit, null, Modifier.size(20.dp)) }) {
                    menu = false; edit()
                }
                MenuDivider()
                MenuAction("Удалить", coral, { Icon(Icons.Default.Delete, null, Modifier.size(21.dp)) },
                    destructive = true) { menu = false; delete() }
            }
        }
    }
}

@Composable
private fun Connection(name: String?, running: Boolean, status: String, action: String, compact: Boolean,
                       activate: () -> Unit) {
    val history by Session.history.collectAsState()
    val link by Session.link.collectAsState()
    val remaining by Session.remainingSeconds.collectAsState()
    val active = running && link == Link.ESTABLISHED
    val accent = when {
        active -> mint
        running -> Color(0xffffce87)
        else -> Color(0xff9caeff)
    }
    val interaction = remember { MutableInteractionSource() }
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().height(if (compact) 166.dp else 228.dp), contentAlignment = Alignment.Center) {
            // The visual cycle belongs to the attempt, not to the handshake state.
            val start by Session.attemptStart.collectAsState()
            val progress = remember(start) { Animatable(1f) }
            LaunchedEffect(start) {
                val duration = 1800
                val elapsed = (elapsedRealtime() - start).coerceAtLeast(0)
                if (start != 0L && elapsed < duration) {
                    progress.snapTo(elapsed.toFloat() / duration)
                    progress.animateTo(1f, tween(duration - elapsed.toInt(), easing = LinearEasing))
                }
            }
            val glow by animateColorAsState(accent, tween(320), label = "glow")
            Canvas(Modifier.matchParentSize()) {
                val r = size.height / 2
                val t = progress.value
                val pulse = (4f * t * (1f - t)).coerceIn(0f, 1f)
                val intensity = (if (active) .52f else .32f) + .43f * pulse
                drawCircle(Brush.radialGradient(
                    0f to glow.copy(alpha = 0f),
                    .69f to glow.copy(alpha = intensity),
                    .75f to glow.copy(alpha = intensity * .9f),
                    .86f to glow.copy(alpha = intensity * .32f),
                    1f to glow.copy(alpha = 0f),
                    center = center, radius = r
                ), r)
                drawCircle(glow.copy(.32f), .805f*r, style = Stroke(1.dp.toPx()))
                if (t < 1f) {
                    for (delay in listOf(0f, .32f)) {
                        val wave = ((t - delay) / .68f).coerceIn(0f, 1f)
                        val alpha = 4f * wave * (1f - wave)
                        drawCircle(glow.copy(.6f * alpha), r * (.74f + .25f * wave),
                            style = Stroke(1.6.dp.toPx()))
                    }
                    val orbit = .805f*r
                    rotate(-90f + 360f * FastOutSlowInEasing.transform(t)) {
                        drawArc(Brush.sweepGradient(0f to glow.copy(0f), .58f to glow.copy(0f),
                            1f to glow.copy(pulse)), 210f, 150f, false,
                            center - Offset(orbit,orbit), Size(orbit*2,orbit*2),
                            style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
                        val tip = center + Offset(orbit,0f)
                        drawCircle(Brush.radialGradient(listOf(glow.copy(pulse), glow.copy(0f)),
                            tip, .16f*r), .16f*r, tip)
                        drawCircle(Color.White.copy(pulse), 2.5.dp.toPx(), tip)
                    }
                }
            }
            Column(Modifier.size(if (compact) 122.dp else 166.dp)
                .clip(CircleShape).background(Brush.linearGradient(listOf(accent.copy(.95f),if (active) Color(0xff228a90) else Color(0xff4954cf))))
                .border(1.dp,Color.White.copy(.42f),CircleShape)
                .clickable(interactionSource=interaction, indication=null, role=Role.Button, onClick=activate),
                horizontalAlignment=Alignment.CenterHorizontally, verticalArrangement=Arrangement.Center) {
                Canvas(Modifier.size(if (compact) 32.dp else 46.dp)) {
                    val u=size.width/24
                    drawArc(Color.White,-52f,284f,false,Offset(3*u,4*u),Size(18*u,18*u),style=Stroke(2*u,cap=StrokeCap.Round))
                    drawLine(Color.White,Offset(12*u,1*u),Offset(12*u,12*u),2*u,StrokeCap.Round)
                }
                Spacer(Modifier.height(9.dp))
                Text(if (name == null) "Добавить" else if (action == "Выбрать приложения") "Настроить" else action,
                    color=Color.White, fontWeight=FontWeight.SemiBold,
                    fontSize = (if (compact) 14f else 16f).div(LocalDensity.current.fontScale.coerceAtLeast(1f)).sp, maxLines=1)
                if (running) {
                    val seconds = ((history.lastOrNull()?.time ?: Session.started) - Session.started).coerceAtLeast(0) / 1000
                    Text("%02d:%02d:%02d".format(seconds/3600, seconds/60%60, seconds%60),
                        color=Color.White,fontFamily=FontFamily.Monospace,fontSize=13.sp)
                }
            }
        }
        Text(when {
            !running && status != "Отключено" -> status
            !running -> name?.let { "$it  ·  VPN отключён" } ?: "Добавьте первый туннель"
            link == Link.UNAVAILABLE -> "Все туннели недоступны · повторяем попытки"
            link == Link.NO_REPLY -> "Сервер не отвечает · повторяем попытки"
            !active -> "Подключение к «${name.orEmpty()}»…" + (remaining?.let { " · $it с" } ?: "")
            status.startsWith("Нет входящих") -> status
            else -> "${name.orEmpty()}  ·  VPN подключён"
        }, color=if (link == Link.UNAVAILABLE) coral else if (running) accent else muted, fontSize=15.sp, maxLines=2, overflow=TextOverflow.Ellipsis)
    }
}

private fun amount(n: Long, bits: Boolean = false): String {
    val unit = if (bits) 1000.0 else 1024.0
    val value = if (bits) n * 8 else n
    val suffix = if (bits) "бит" else "Б"
    return when {
        value >= unit*unit*unit -> "%.2f Г%s".format(value / (unit*unit*unit), suffix)
        value >= unit*unit -> "%.1f М%s".format(value / (unit*unit), suffix)
        value >= unit -> "%.1f К%s".format(value / unit, suffix)
        else -> "$value $suffix"
    }
}

@Composable
private fun Traffic(bits: Boolean) {
    val history by Session.history.collectAsState()
    val running by Session.running.collectAsState()
    var expanded by remember { mutableStateOf(false) }
    val rates = remember(history) {
        history.zipWithNext { a,b ->
            val t = (b.time-a.time).coerceAtLeast(1)
            (b.received-a.received)*1000/t to (b.sent-a.sent)*1000/t
        }
    }
    Surface(onClick = { expanded = !expanded }, shape = RoundedCornerShape(22.dp), color=Color(0xff1a243e)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp).animateContentSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                listOf("↓ Приём" to mint, "↑ Отправка" to blue).forEachIndexed { index, (label, color) ->
                    Column(Modifier.weight(1f)) {
                        Text(label, color=color, fontSize = 13.sp)
                        val rate = if (index == 0) rates.lastOrNull()?.first else rates.lastOrNull()?.second
                        Text(amount(if (running) rate ?: 0 else 0,bits) + "/с", fontWeight = FontWeight.SemiBold,fontSize=18.sp)
                    }
                }
                Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, "График трафика", tint=muted)
            }
            Canvas(Modifier.padding(top = 12.dp).fillMaxWidth().height(if(expanded) 100.dp else 32.dp)) {
                val peak = rates.maxOfOrNull { maxOf(it.first,it.second) }?.coerceAtLeast(1) ?: 1L
                repeat(4) { val y = size.height*it/3
                    drawLine(blue.copy(alpha=.14f),Offset(0f,y),Offset(size.width,y)) }
                repeat(11) { val x=size.width*it/10
                    drawLine(blue.copy(.10f),Offset(x,0f),Offset(x,size.height)) }
                listOf(blue,mint).forEachIndexed { i,color ->
                    val path = Path().apply { moveTo(0f,size.height) }
                    val start = size.width*(60-rates.size).coerceAtMost(59)/59f
                    path.lineTo(start,size.height)
                    rates.forEachIndexed { j, pair ->
                        val x = size.width * (60 - rates.size + j) / 59f
                        val y = size.height * (1f - (if (i==0) pair.second else pair.first).toFloat()/peak)
                        path.lineTo(x,y)
                    }
                    drawPath(path,color,style=Stroke(1.6.dp.toPx(),join=StrokeJoin.Round))
                    path.lineTo(size.width,size.height)
                    path.close()
                    drawPath(path,Brush.verticalGradient(listOf(color.copy(.28f),Color.Transparent)))
                }
            }
            if (expanded) {
                val last = history.lastOrNull()
                Text(if (running) "Текущий сеанс" else if (last == null) "Нет данных" else "Последний сеанс",
                    Modifier.padding(top = 10.dp), color = muted, fontSize = 13.sp)
                Text("↓ ${amount(last?.received ?: 0)}     ↑ ${amount(last?.sent ?: 0)}",fontSize=15.sp)
            }
        }
    }
}

// Static contour lines leave the central control and text unobstructed.
@Composable
fun Contours() {
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val ink = Brush.horizontalGradient(listOf(
            Color(0xff889aff).copy(.32f), Color.Transparent, Color(0xff62e1e3).copy(.27f)))
        repeat(24) { i ->
            val t = i / 23f
            val line = Path().apply {
                moveTo(-w*.1f, h*(.04f+t*.33f))
                cubicTo(w*.22f,h*(.04f+t*.08f),w*.1f,h*(.47f+t*.18f),w*.48f,h*(.32f+t*.08f))
                cubicTo(w*.85f,h*(.19f+t*.12f),w*.8f,h*(.02f+t*.52f),w*1.1f,h*(.15f+t*.28f))
            }
            drawPath(line,ink,style=Stroke(if (i%6==0) 1.dp.toPx() else .5.dp.toPx()))
        }
        val step = 18.dp.toPx()
        for (x in 0..(w/step).toInt()) for (y in 0..(h/step).toInt()) {
            drawCircle(Color(0xff98c8ff).copy(.13f),.8.dp.toPx(),Offset(x*step,y*step))
        }
    }
}

private val menuSurface = Color(0xff1a243e)
private val coral = Color(0xffff909e)

@Composable
private fun TunnelMenu(expanded: Boolean, dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = dismiss,
        shape = RoundedCornerShape(22.dp),
        containerColor = menuSurface,
        border = BorderStroke(1.dp, blue.copy(alpha = .22f)),
        tonalElevation = 0.dp,
        shadowElevation = 14.dp,
        content = content
    )
}

@Composable
private fun MenuAction(label: String, accent: Color, icon: @Composable () -> Unit,
                       destructive: Boolean = false, onClick: () -> Unit) {
    DropdownMenuItem(
        modifier = Modifier.padding(horizontal = 8.dp).clip(RoundedCornerShape(15.dp)).heightIn(min = 60.dp),
        contentPadding = PaddingValues(start = 8.dp, end = 16.dp),
        text = {
            Text(label, Modifier.padding(vertical = 9.dp), fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium,
                color = if (destructive) accent else MaterialTheme.colorScheme.onSurface)
        },
        leadingIcon = {
            Box(Modifier.size(36.dp).background(accent.copy(alpha = .13f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center) {
                CompositionLocalProvider(LocalContentColor provides accent) { icon() }
            }
        },
        onClick = onClick
    )
}

@Composable
private fun MenuDivider() {
    HorizontalDivider(Modifier.padding(start = 64.dp, end = 18.dp), color = blue.copy(alpha = .12f))
}

@Composable
private fun ConfigIcon() {
    val color = LocalContentColor.current
    Canvas(Modifier.size(22.dp)) {
        val u = size.width / 24
        val path = Path().apply {
            moveTo(5*u,2*u); lineTo(14*u,2*u); lineTo(19*u,7*u); lineTo(19*u,22*u); lineTo(5*u,22*u); close()
            moveTo(14*u,2*u); lineTo(14*u,7*u); lineTo(19*u,7*u)
            moveTo(8*u,12*u); lineTo(16*u,12*u)
            moveTo(8*u,16*u); lineTo(13*u,16*u)
        }
        drawPath(path, color, style = Stroke(1.8f*u, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
