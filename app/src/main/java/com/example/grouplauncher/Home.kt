package com.example.grouplauncher

import android.app.WallpaperManager
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.GestureDetector
import android.view.MotionEvent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.*

/** Color del texto según el fondo (oscuro sobre fondos claros). */
val LocalFg = compositionLocalOf { Color.White }
fun fg(c: Long) = if (Color(0xFF000000L or c).luminance() > 0.4f) Color(0xFF15171C) else Color.White

/** Widget que detecta la pulsación larga y cancela el toque del contenido. */
class WView(c: Context) : AppWidgetHostView(c) {
    var onLong: () -> Unit = {}
    private var held = false
    private val detector = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onLongPress(e: MotionEvent) { held = true; onLong() }
    })
    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) held = false
        detector.onTouchEvent(e)
        return held
    }
    override fun onTouchEvent(e: MotionEvent): Boolean { detector.onTouchEvent(e); return true }
}

class WHost(c: Context) : AppWidgetHost(c, 1024) {
    override fun onCreateView(context: Context, appWidgetId: Int, appWidget: AppWidgetProviderInfo?): AppWidgetHostView = WView(context)
}

private fun newPage(n: Int) = Group(name = "Página $n", rows = 5, size = 56)

@Composable
fun HomeScreen(s: LauncherState, apps: Map<String, AppInfo>) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState { s.home.size }
    var dlg by remember { mutableStateOf<Dlg?>(null) }
    var opt by remember { mutableStateOf<String?>(null) }
    var appMenu by remember { mutableStateOf("") }
    var fonts by remember { mutableStateOf(false) }
    var drag by remember { mutableStateOf<Pair<String, String>?>(null) } // app y página de origen
    var pos by remember { mutableStateOf(Offset.Zero) }
    var moved by remember { mutableFloatStateOf(0f) }
    var width by remember { mutableIntStateOf(0) }
    val area = remember { HashMap<Int, Pair<Float, Float>>() } // posición y alto de cada cuadrícula
    val pad = with(LocalDensity.current) { 16.dp.toPx() }
    val edge = with(LocalDensity.current) { 40.dp.toPx() }

    fun slotAt(i: Int, o: Offset): Int? {
        val pg = s.home.getOrNull(i) ?: return null
        val (top, h) = area[i] ?: return null
        if (o.y < top || o.y >= top + h) return null
        val c = ((o.x - pad) / ((width - 2 * pad) / pg.cols)).toInt().coerceIn(0, pg.cols - 1)
        val r = ((o.y - top) / (h / pg.rows)).toInt().coerceIn(0, pg.rows - 1)
        return r * pg.cols + c
    }
    fun appAt(o: Offset): String? =
        slotAt(pager.currentPage, o)?.let { s.home[pager.currentPage].apps.getOrNull(it) }?.takeIf { it in apps }

    val wall = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch(Dispatchers.IO) {
            val ok = runCatching {
                ctx.contentResolver.openInputStream(uri)!!.use {
                    WallpaperManager.getInstance(ctx).setStream(it, null, true, WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK)
                }
            }.isSuccess
            withContext(Dispatchers.Main) {
                Toast.makeText(ctx, if (ok) "Fondo cambiado" else "No se pudo cambiar el fondo", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Al arrastrar hasta un borde se pasa a la página vecina.
    LaunchedEffect(drag != null) {
        while (drag != null) {
            delay(150)
            val t = when {
                pos.x > width - edge -> pager.currentPage + 1
                pos.x < edge -> pager.currentPage - 1
                else -> -1
            }
            if (t < 0) continue
            if (t >= s.home.size) {
                if (s.home.last().apps.none { it.isNotEmpty() && it != drag?.first }) continue
                s.saveHome(s.home + newPage(t + 1))
            }
            pager.animateScrollToPage(t)
            delay(700)
        }
    }

    Box(
        Modifier.fillMaxSize().background(Color(0x44000000)).onSizeChanged { width = it.width }
            .pointerInput(Unit) {
                var total = 0f
                detectVerticalDragGestures(
                    onDragStart = { total = 0f },
                    onDragEnd = { if (total < -100f) s.drawerOpen = true },
                    onVerticalDrag = { _, dy -> total += dy },
                )
            }
            .pointerInput(apps) { detectTapGestures(onTap = { o -> appAt(o)?.let { launch(ctx, it) } }) }
            .pointerInput(apps) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { o ->
                        pos = o
                        moved = 0f
                        val a = appAt(o)
                        if (a != null) drag = a to s.home[pager.currentPage].id
                        else if (slotAt(pager.currentPage, o) != null) opt = "empty"
                        Unit
                    },
                    onDrag = { c, d -> c.consume(); pos += d; moved += d.getDistance() },
                    onDragEnd = {
                        val d = drag
                        if (d != null) {
                            if (moved < 24f) {
                                appMenu = d.first
                                opt = "app"
                            } else {
                                val slot = slotAt(pager.currentPage, pos)
                                if (slot != null) s.dropApp(d.first, d.second, pager.currentPage, slot)
                            }
                        }
                        drag = null
                    },
                    onDragCancel = { drag = null },
                )
            },
    ) {
        HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = drag == null, beyondViewportPageCount = 1) { i ->
            val pg = s.home.getOrNull(i) ?: return@HorizontalPager
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.size(48.dp))
                    Text(pg.name, Modifier.weight(1f).clickable { opt = "title" }, color = Color.White, fontSize = 30.sp,
                        textAlign = TextAlign.Center, fontFamily = Fonts.get(ctx, pg.font), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconButton({ opt = "gear" }) { Icon(Icons.Default.Settings, "Ajustes de página", tint = Color.White) }
                }
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    pg.widgets.forEach { e -> key(e.substringBefore(":")) { WidgetItem(e, pg, s) } }
                }
                Column(Modifier.weight(1f).fillMaxWidth().onGloballyPositioned { area[i] = it.positionInRoot().y to it.size.height.toFloat() }) {
                    val target = if (drag != null && i == pager.currentPage) slotAt(i, pos) else null
                    repeat(pg.rows) { r ->
                        Row(Modifier.weight(1f).fillMaxWidth()) {
                            repeat(pg.cols) { c ->
                                val slot = r * pg.cols + c
                                val pkg = pg.apps.getOrNull(slot) ?: ""
                                Box(
                                    Modifier.weight(1f).fillMaxHeight().padding(2.dp).clip(RoundedCornerShape(12.dp))
                                        .background(if (target == slot) Color(0x55FFFFFF) else if (drag != null) Color(0x14FFFFFF) else Color.Transparent),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    val a = apps[pkg]
                                    if (a != null && drag?.first != pkg) HomeIcon(a, pg.size)
                                }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), Arrangement.Center) {
                    if (s.home.size > 1) repeat(s.home.size) {
                        Box(Modifier.padding(3.dp).size(6.dp).clip(CircleShape)
                            .background(if (it == pager.currentPage) Color.White else Color.White.copy(.3f)))
                    }
                }
            }
        }
        drag?.let { (a, _) ->
            apps[a]?.let { info ->
                val side = s.home.getOrNull(pager.currentPage)?.size ?: 56
                val half = with(LocalDensity.current) { side.dp.toPx() } / 2
                Image(info.icon, null, Modifier.offset { IntOffset((pos.x - half).toInt(), (pos.y - half).toInt()) }.size(side.dp))
            }
        }
    }

    val pg = s.home.getOrNull(pager.currentPage)
    if (pg != null) {
        val close = { opt = null }
        when (opt) {
            "title" -> Options("Título", close,
                "Cambiar nombre" to { dlg = Dlg.Rename(pg.id, pg.name) },
                "Cambiar tipografía" to { fonts = true })
            "gear" -> Options("Página", close,
                "Columnas, filas e iconos" to { dlg = Dlg.Settings(pg.id) },
                "Añadir página" to { s.saveHome(s.home + newPage(s.home.size + 1)) },
                "Borrar esta página" to { if (s.home.size > 1) s.saveHome(s.home - pg) })
            "empty" -> Options("Pantalla de inicio", close,
                "Agregar widgets" to { dlg = Dlg.Widgets(pg.id) },
                "Cambiar fondo de pantalla" to { wall.launch("image/*") },
                "Agregar apps" to { dlg = Dlg.Pick(pg.id) })
            "app" -> Options(apps[appMenu]?.label ?: "App", close,
                "Quitar de Home" to { s.upd(pg.id) { it.copy(apps = it.apps.without(appMenu)) } },
                "Desinstalar" to { if (!appMenu.startsWith("sc:")) uninstall(ctx, appMenu) },
                "Info de la app" to {
                    if (!appMenu.startsWith("sc:")) ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$appMenu")))
                })
        }
        if (fonts) FontDialog(pg.font, { fonts = false }) { f -> s.upd(pg.id) { it.copy(font = f) } }
    }
    DialogHost(dlg, { dlg = null }, s, apps)
}

@Composable
fun Options(title: String, close: () -> Unit, vararg items: Pair<String, () -> Unit>) {
    AlertDialog(onDismissRequest = close, title = { Text(title) },
        confirmButton = { TextButton(close) { Text("Cerrar") } },
        text = { Column { items.forEach { (t, f) -> AddRow(t, 0) { close(); f() } } } })
}

@Composable
fun FontDialog(current: Int, close: () -> Unit, pick: (Int) -> Unit) {
    val ctx = LocalContext.current
    AlertDialog(onDismissRequest = close, title = { Text("Tipografía") },
        confirmButton = { TextButton(close) { Text("Cerrar") } },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
                Fonts.available(ctx).forEach { i ->
                    Text(Fonts.names[i], fontFamily = Fonts.get(ctx, i), fontSize = 22.sp,
                        color = if (i == current) Color(0xFF8AB4F8) else Color.Unspecified,
                        modifier = Modifier.fillMaxWidth().clickable { pick(i); close() }.padding(10.dp))
                }
            }
        })
}

@Composable
fun Dot(n: Int) {
    if (n > 0) Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
        Image(painterResource(R.drawable.badge_notif), null, Modifier.fillMaxSize())
        Text(if (n > 99) "99+" else "$n", color = Color.White, fontWeight = FontWeight.Black,
            fontSize = if (n > 99) 8.sp else if (n > 9) 10.sp else 12.sp, lineHeight = 12.sp, maxLines = 1)
    }
}

/** Tipografía de los nombres bajo los iconos. */
val LocalLabelFont = compositionLocalOf<FontFamily> { FontFamily.Default }

/** Notificaciones de todas las apps de un grupo y sus subgrupos. */
@Composable
fun NotifDot(g: Group) = Dot((g.apps + g.subs.flatMap { it.apps }).sumOf { Badges.counts[it] ?: 0 })

@Composable
fun HomeIcon(a: AppInfo, size: Int) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box {
            Image(a.icon, a.label, Modifier.size(size.dp))
            Box(Modifier.align(Alignment.TopEnd)) { Dot(Badges.counts[a.pkg] ?: 0) }
        }
        Text(a.label, color = Color.White, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, fontFamily = LocalLabelFont.current)
    }
}

@Composable
fun WidgetItem(entry: String, pg: Group, s: LauncherState) {
    if (entry.startsWith("p|")) { PendingWidget(entry, pg, s); return }
    val ctx = LocalContext.current
    val parts = entry.split(":")
    val id = parts[0].toIntOrNull() ?: return
    val h = parts.getOrNull(1)?.toIntOrNull() ?: 120
    val maxW = LocalConfiguration.current.screenWidthDp - 32
    val w = (parts.getOrNull(2)?.toIntOrNull() ?: 0).let { if (it <= 0) maxW else it.coerceAtMost(maxW) }
    val info = remember(id) { AppWidgetManager.getInstance(ctx).getAppWidgetInfo(id) }
    var menu by remember { mutableStateOf(false) }
    var sizing by remember { mutableStateOf(false) }

    if (info == null) TextButton({ menu = true }) { Text("Widget no disponible") }
    else AndroidView(
        factory = { c -> WidgetBridge.view(c, id, info) },
        update = { v -> (v as? WView)?.onLong = { menu = true }; v.updateAppWidgetSize(null, w, h, w, h) },
        modifier = Modifier.padding(vertical = 4.dp).width(w.dp).height(h.dp),
    )

    fun edit(f: (List<String>) -> List<String>) = s.upd(pg.id) { it.copy(widgets = f(it.widgets)) }
    fun resize(nh: Int, nw: Int) = edit { l -> l.map { if (it == entry) "$id:$nh:${if (nw >= maxW) 0 else nw}" else it } }
    fun toPage(d: Int) {
        val i = s.home.indexOfFirst { it.id == pg.id }
        val j = i + d
        if (j in s.home.indices) s.saveHome(s.home.mapIndexed { k, p ->
            if (k == i) p.copy(widgets = p.widgets - entry) else if (k == j) p.copy(widgets = p.widgets + entry) else p
        })
    }
    if (menu) Options("Widget", { menu = false },
        "Editar tamaño" to { sizing = true },
        "Mover arriba" to { edit { it.moved(entry, -1) } },
        "Mover abajo" to { edit { it.moved(entry, 1) } },
        "Mover a la página anterior" to { toPage(-1) },
        "Mover a la página siguiente" to { toPage(1) },
        "Quitar" to {
            runCatching { WidgetBridge.host.deleteAppWidgetId(id) }
            edit { it - entry }
        })
    if (sizing) AlertDialog(onDismissRequest = { sizing = false }, title = { Text("Tamaño del widget") },
        confirmButton = { TextButton({ sizing = false }) { Text("Listo") } },
        text = {
            Column {
                Sl("Alto (x10 dp)", h / 10, 6..60) { resize(it * 10, w) }
                Sl("Ancho (x10 dp)", w / 10, 10..maxW / 10) { resize(h, if (it >= maxW / 10) maxW else it * 10) }
            }
        })
}

@Composable
fun PendingWidget(entry: String, pg: Group, s: LauncherState) {
    val ctx = LocalContext.current
    val info = remember(entry) {
        val cn = ComponentName.unflattenFromString(entry.split("|")[1])
        AppWidgetManager.getInstance(ctx).installedProviders.find { it.provider == cn }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton({ if (info != null) WidgetBridge.add(info, pg.id, entry) }, Modifier.weight(1f)) {
            Text(if (info != null) "↻ Restaurar widget: ${info.loadLabel(ctx.packageManager)}" else "Instala la app del widget para restaurarlo")
        }
        MiniBtn(Icons.Default.Close) { s.upd(pg.id) { it.copy(widgets = it.widgets - entry) } }
    }
}
