package com.example.grouplauncher

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.BroadcastReceiver
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.content.SharedPreferences
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class AppInfo(val pkg: String, val label: String, val icon: ImageBitmap, val installed: Long = 0)

/** Apps instaladas en los últimos 7 días y aún no abiertas desde el launcher => "NUEVA". */
object NewTracker {
    private lateinit var prefs: SharedPreferences
    var seen by mutableStateOf(setOf<String>())
    fun init(ctx: Context) {
        prefs = ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE)
        seen = prefs.getStringSet("seen", emptySet())!!.toSet()
    }
    fun mark(p: String) { if (p in seen) return; seen = seen + p; prefs.edit().putStringSet("seen", seen).apply() }
    fun isNew(a: AppInfo) = a.installed > System.currentTimeMillis() - 7L * 24 * 3600 * 1000 && a.pkg !in seen
}

object WidgetBridge {
    private val views = HashMap<Int, android.appwidget.AppWidgetHostView>()
    fun clear() = views.clear()
    /** Reutiliza la vista del widget en lugar de volver a crearla. */
    fun view(c: Context, id: Int, info: AppWidgetProviderInfo): android.appwidget.AppWidgetHostView =
        views.getOrPut(id) { host.createView(c, id, info) }.also { (it.parent as? android.view.ViewGroup)?.removeView(it) }
    lateinit var host: AppWidgetHost
    var add: (AppWidgetProviderInfo, String, String?) -> Unit = { _, _, _ -> }
}

class WGroup(val pkg: String, val name: String, val icon: ImageBitmap?, val items: List<AppWidgetProviderInfo>)

sealed class Dlg {
    object NewGroup : Dlg()
    data class NewSub(val parent: String) : Dlg()
    data class Rename(val id: String, val name: String) : Dlg()
    data class Settings(val id: String) : Dlg()
    data class Pick(val id: String) : Dlg()
    data class AddTo(val pkgs: List<String>) : Dlg()
    data class Widgets(val pageId: String) : Dlg()
}

/** Estado de selección múltiple (tarjeta "Sin grupo"). */
class Sel(val on: Boolean, val set: Set<String>, val toggle: (String) -> Unit, val start: (String) -> Unit)

fun List<String>.moved(p: String, d: Int): List<String> {
    val i = indexOf(p); val j = i + d
    if (i < 0 || j !in indices) return this
    return toMutableList().also { val t = it[i]; it[i] = it[j]; it[j] = t }
}

/** Tipografías: se descargan de Google Fonts al compilar (assets/fonts). Solo se ofrecen las disponibles. */
object Fonts {
    private val all = listOf(
        "Normal" to null, "Pacifico" to "pacifico", "Lobster" to "lobster", "Bebas Neue" to "bebasneue", "Righteous" to "righteous",
        "Anton" to "anton", "Satisfy" to "satisfy", "Marker" to "permanentmarker", "Bungee" to "bungee",
        "Dancing" to "dancingscript", "Playfair" to "playfair", "Serif" to "#serif", "Mono" to "#mono", "Cursiva" to "#cursive",
        "Caveat" to "caveat", "Orbitron" to "orbitron", "Cinzel" to "cinzel", "Alfa Slab" to "alfaslabone", "Pixel" to "pressstart2p",
        "Bangers" to "bangers", "Creepster" to "creepster", "Audiowide" to "audiowide", "Russo" to "russoone",
        "Staatliches" to "staatliches", "Máquina" to "specialelite", "Cookie" to "cookie", "Chewy" to "chewy", "Black Ops" to "blackopsone",
    )
    val names = all.map { it.first }
    private val cache = HashMap<Int, FontFamily>()
    private var present: Set<String>? = null
    private fun has(ctx: Context, f: String): Boolean {
        val p = present ?: (ctx.assets.list("fonts")?.toSet() ?: emptySet()).also { present = it }
        return "$f.ttf" in p
    }
    fun available(ctx: Context) = all.indices.filter { val f = all[it].second; f == null || f.startsWith("#") || has(ctx, f) }
    fun get(ctx: Context, i: Int): FontFamily = cache.getOrPut(i) {
        when (val f = all.getOrNull(i)?.second) {
            null -> FontFamily.Default
            "#serif" -> FontFamily.Serif
            "#mono" -> FontFamily.Monospace
            "#cursive" -> FontFamily.Cursive
            else -> if (has(ctx, f)) FontFamily(Font("fonts/$f.ttf", ctx.assets)) else FontFamily.Default
        }
    }
}

val Palette = listOf<Long>(0x15171C, 0x1E1B4B, 0x4A1D6B, 0x831843, 0x7F1D1D, 0x78350F, 0x1B4332, 0x134E4A, 0x0C4A6E, 0x374151,
    0xFACC15, 0xFFFFFF, 0x6495ED, 0x38BDF8, 0x22C55E, 0xF97316, 0xEC4899, 0xDC2626, 0x9333EA, 0x000000)

fun openHomeSettings(ctx: Context) {
    try { ctx.startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
    catch (e: Exception) { ctx.startActivity(Intent(Settings.ACTION_SETTINGS)) }
}

class MainActivity : ComponentActivity() {
    private lateinit var state: LauncherState
    private lateinit var host: AppWidgetHost
    private lateinit var awm: AppWidgetManager
    private var pendingId = -1
    private var pendingPage = ""
    private var pendingOld: String? = null

    @Suppress("DEPRECATION")
    private fun startAddWidget(info: AppWidgetProviderInfo, pageId: String, old: String?) {
        val id = host.allocateAppWidgetId()
        pendingId = id; pendingPage = pageId; pendingOld = old
        if (awm.bindAppWidgetIdIfAllowed(id, info.provider)) configureOrAdd(info, id)
        else startActivityForResult(
            Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider), 7001)
    }

    private fun configureOrAdd(info: AppWidgetProviderInfo, id: Int) {
        if (info.configure != null) host.startAppWidgetConfigureActivityForResult(this, id, 0, 7002, null)
        else finishAdd(info, id)
    }

    private fun finishAdd(info: AppWidgetProviderInfo, id: Int) {
        val dp = (info.minHeight / resources.displayMetrics.density).toInt().coerceIn(80, 420)
        val old = pendingOld
        if (old == null) state.addWidget(pendingPage, "$id:$dp")
        else old.split("|").let { x ->
            state.upd(pendingPage) { p -> p.copy(widgets = p.widgets.map { if (it == old) "$id:${x[2]}:${x[3]}" else it }) }
        }
    }

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 7001 && requestCode != 7002) return
        val info = awm.getAppWidgetInfo(pendingId)
        when {
            requestCode == 7001 && resultCode == RESULT_OK && info != null -> configureOrAdd(info, pendingId)
            requestCode == 7002 && resultCode == RESULT_OK && info != null -> finishAdd(info, pendingId)
            else -> host.deleteAppWidgetId(pendingId)
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        state = LauncherState.get(this)
        NewTracker.init(this)
        host = WHost(this)
        awm = AppWidgetManager.getInstance(this)
        WidgetBridge.host = host
        WidgetBridge.add = this::startAddWidget
        WidgetBridge.clear()
        AppRepo.start(this)
        runCatching { host.startListening() } // una sola vez: volver al launcher no recarga los widgets
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF8AB4F8))) {
                CompositionLocalProvider(LocalLabelFont provides Fonts.get(this@MainActivity, state.labelFont)) { App(state, AppRepo.apps) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); state.drawerOpen = false } // botón Home
    override fun onResume() { super.onResume(); AppRepo.refresh() }
    override fun onDestroy() { super.onDestroy(); runCatching { host.stopListening() } }
}

@Composable
fun App(s: LauncherState, apps: Map<String, AppInfo>) {
    val showDrawer = s.drawerOpen || !s.homeEnabled
    BackHandler(showDrawer && s.homeEnabled) { s.drawerOpen = false }
    Box(Modifier.fillMaxSize()) {
        // El Home sigue creado (solo invisible) para que volver sea instantáneo.
        if (s.homeEnabled) Box(Modifier.graphicsLayer { alpha = if (s.drawerOpen) 0f else 1f }) { HomeScreen(s, apps) }
        AnimatedVisibility(showDrawer, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) {}) { Drawer(s, apps) }
        }
    }
}

@Composable
fun WidgetPicker(pageId: String, close: () -> Unit) {
    val ctx = LocalContext.current
    var groups by remember { mutableStateOf<List<WGroup>?>(null) }
    var open by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        groups = withContext(Dispatchers.Default) {
            val pm = ctx.packageManager
            AppWidgetManager.getInstance(ctx).installedProviders.groupBy { it.provider.packageName }.map { (p, l) ->
                val name = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString() }.getOrDefault(p)
                val icon = runCatching { pm.getApplicationIcon(p).toBitmap(96, 96).asImageBitmap() }.getOrNull()
                WGroup(p, name, icon, l.sortedBy { it.loadLabel(pm).lowercase() })
            }.sortedBy { it.name.lowercase() }
        }
    }
    AlertDialog(onDismissRequest = close,
        modifier = Modifier.fillMaxWidth(0.94f),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = { Text("Añadir widget") },
        confirmButton = { TextButton(close) { Text("Cancelar") } },
        text = {
            val list = groups
            if (list == null) Text("Cargando…")
            else LazyColumn(Modifier.heightIn(max = 520.dp)) {
                list.forEach { g ->
                    item(key = g.pkg) {
                        Row(Modifier.fillMaxWidth().clickable { open = if (open == g.pkg) null else g.pkg }.padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            if (g.icon != null) Image(g.icon, null, Modifier.size(40.dp)) else Spacer(Modifier.size(40.dp))
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(g.name, fontSize = 16.sp)
                                Text("${g.items.size} widget(s)", fontSize = 12.sp, color = Color.Gray)
                            }
                            Icon(if (open == g.pkg) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, null)
                        }
                    }
                    if (open == g.pkg) items(g.items) { w -> WidgetRow(w, pageId, close) }
                }
            }
        })
}

@Composable
fun WidgetRow(w: AppWidgetProviderInfo, pageId: String, close: () -> Unit) {
    val ctx = LocalContext.current
    val pv by produceState<ImageBitmap?>(null, w) {
        value = withContext(Dispatchers.Default) {
            runCatching {
                w.loadPreviewImage(ctx, 0)?.let { d ->
                    val iw = d.intrinsicWidth.coerceAtLeast(1); val ih = d.intrinsicHeight.coerceAtLeast(1)
                    val sc = 320f / maxOf(iw, ih)
                    d.toBitmap((iw * sc).toInt().coerceAtLeast(1), (ih * sc).toInt().coerceAtLeast(1)).asImageBitmap()
                }
            }.getOrNull()
        }
    }
    Row(Modifier.fillMaxWidth().clickable { WidgetBridge.add(w, pageId, null); close() }.padding(start = 20.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(84.dp), contentAlignment = Alignment.Center) { pv?.let { Image(it, null, Modifier.fillMaxSize()) } }
        Spacer(Modifier.width(12.dp))
        Text(w.loadLabel(ctx.packageManager), fontSize = 15.sp)
    }
}

// ───────────── CAJÓN DE APPS ─────────────
@Composable
fun Drawer(s: LauncherState, apps: Map<String, AppInfo>) {
    val ctx = LocalContext.current
    var confirmImport by remember { mutableStateOf(false) }
    var lost by remember { mutableStateOf(emptyList<String>()) }
    var opened by remember { mutableStateOf<String?>(null) }
    var titleFonts by remember { mutableStateOf(false) }
    var allFonts by remember { mutableStateOf(false) }
    var labelFonts by remember { mutableStateOf(false) }
    var colsDialog by remember { mutableStateOf(false) }
    val pull = remember(s) {
        object : NestedScrollConnection {
            var acc = 0f
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                acc = if (available.y > 0f && consumed.y == 0f) acc + available.y else 0f
                if (acc > 180f && s.homeEnabled) { acc = 0f; s.drawerOpen = false }
                return Offset.Zero
            }
        }
    }
    val exp = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            val ok = runCatching { ctx.contentResolver.openOutputStream(uri)!!.use { it.write(s.exportJson(apps.values.filter { a -> a.pkg.startsWith("sc:") }.associate { a -> a.pkg to a.label }).toByteArray()) } }.isSuccess
            Toast.makeText(ctx, if (ok) "Respaldo guardado" else "No se pudo guardar", Toast.LENGTH_SHORT).show()
        }
    }
    val imp = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val txt = runCatching { ctx.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() } }.getOrNull()
            val found = txt?.let { s.importJson(it) }
            if (found != null) { NewTracker.init(ctx); lost = found.filterKeys { it !in apps }.values.toList() }
            Toast.makeText(ctx, if (found != null) "Respaldo importado" else "Archivo no válido", Toast.LENGTH_SHORT).show()
        }
    }
    var dlg by remember { mutableStateOf<Dlg?>(null) }
    var query by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    var sel by remember { mutableStateOf(setOf<String>()) }
    val selObj = Sel(selecting, sel, { p -> sel = if (p in sel) sel - p else sel + p }, { p -> selecting = true; sel = setOf(p) })
    val shown = remember(s.groups, query) {
        if (query.isBlank()) s.groups else s.groups.filter { g -> g.name.contains(query, true) || g.subs.any { it.name.contains(query, true) } }
    }
    val ordered = remember(shown, s.alpha) { if (s.alpha) shown.sortedBy { it.name.lowercase() } else shown }
    BackHandler(opened != null && s.view != 0) { opened = null }
    val grouped = remember(s.groups) { s.groups.flatMap { it.apps + it.subs.flatMap { sg -> sg.apps } }.toSet() }
    val seen = NewTracker.seen
    val ungrouped = remember(apps, grouped, query, seen) {
        apps.values.filter { it.pkg !in grouped && !it.pkg.startsWith("sc:") && (query.isBlank() || it.label.contains(query, true)) }
            .sortedWith(compareBy({ !NewTracker.isNew(it) }, { it.label.lowercase() }))
    }
    Box(Modifier.fillMaxSize().background(Color(0x66000000))) {
        LazyColumn(
            Modifier.fillMaxSize().statusBarsPadding().nestedScroll(pull),
            contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (s.homeEnabled) IconButton({ s.drawerOpen = false }) { Icon(Icons.Default.KeyboardArrowDown, "Inicio", tint = Color.White) }
                    Text("Mis grupos", fontSize = 26.sp, color = Color.White, fontFamily = Fonts.get(ctx, s.titleFont),
                        modifier = Modifier.weight(1f).clickable { titleFonts = true })
                    if (s.edit) FilledTonalIconButton({ dlg = Dlg.NewGroup }) { Icon(Icons.Default.Add, "Nuevo grupo") }
                    IconButton({ s.edit = !s.edit }) { Icon(if (s.edit) Icons.Default.Check else Icons.Default.Edit, "Editar", tint = Color.White) }
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, "Menú", tint = Color.White) }
                        DropdownMenu(menu, { menu = false }) {
                            val notifOn = androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)
                            if (!notifOn) DropdownMenuItem({ Text("Activar insignias de notificaciones") }, {
                                menu = false; ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                            })
                            DropdownMenuItem({ Text(if (s.homeEnabled) "Desactivar pantalla Home" else "Activar pantalla Home") }, { menu = false; s.toggleHome() })
                            DropdownMenuItem({ Text("Vista: ${listOf("Tarjetas", "Portadas", "Lista", "Carpetas")[s.view]} ⇄") }, { menu = false; opened = null; s.pickView((s.view + 1) % 4) })
                            DropdownMenuItem({ Text(if (s.alpha) "Orden: Alfabético ⇄" else "Orden: Manual ⇄") }, { menu = false; s.toggleAlpha() })
                            DropdownMenuItem({ Text("Tipografía de todas las tarjetas…") }, { menu = false; allFonts = true })
                            DropdownMenuItem({ Text("Tipografía de nombres de apps…") }, { menu = false; labelFonts = true })
                            if (s.view == 1 || s.view == 3) DropdownMenuItem({ Text("Columnas…") }, { menu = false; colsDialog = true })
                            DropdownMenuItem({ Text("Exportar respaldo…") }, { menu = false; exp.launch("GroupLauncher-respaldo.json") })
                            DropdownMenuItem({ Text("Importar respaldo…") }, { menu = false; confirmImport = true })
                            DropdownMenuItem({ Text("Launcher predeterminado…") }, { menu = false; openHomeSettings(ctx) })
                        }
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth().height(50.dp).clip(CircleShape).background(Color(0x40FFFFFF)).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Search, null, tint = Color.White)
                    Spacer(Modifier.width(10.dp))
                    Box(Modifier.weight(1f)) {
                        if (query.isEmpty()) Text("Buscar grupos y apps…", color = Color.White.copy(.6f))
                        BasicTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontSize = 16.sp), cursorBrush = SolidColor(Color.White))
                    }
                    if (query.isNotEmpty()) Icon(Icons.Default.Close, "Borrar", tint = Color.White, modifier = Modifier.clickable { query = "" })
                }
            }
            if (s.groups.isEmpty()) item {
                Text("Pulsa ✎ y luego + para crear tu primer grupo.", color = Color.White.copy(.8f))
            } else if (shown.isEmpty() && ungrouped.isEmpty()) item {
                Text("Sin resultados para “$query”.", color = Color.White.copy(.8f))
            }
            val openG = ordered.find { it.id == opened }
            if (s.view == 1 && openG == null) items(ordered.chunked(s.coverCols), key = { it[0].id }) { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    pair.forEach { g -> Cover(g, true, Modifier.weight(1f), s.coverCols) { opened = g.id } }
                    repeat(s.coverCols - pair.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            else if (s.view == 1 && openG != null) item {
                Column {
                    FilledTonalButton({ opened = null }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Portadas")
                    }
                    GroupCard(openG, s.groups.indexOf(openG), s, apps, onDlg = { dlg = it })
                }
            }
            else if (s.view == 3) items(ordered.chunked(s.folderCols), key = { it[0].id }) { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { g -> Folder(g, apps, Modifier.weight(1f), s.folderCols) { opened = g.id } }
                    repeat(s.folderCols - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            else if (s.view == 2) items(ordered, key = { it.id }) { g ->
                Column {
                    Cover(g, false, Modifier.fillMaxWidth()) { opened = if (opened == g.id) null else g.id }
                    if (opened == g.id) GroupCard(g, s.groups.indexOf(g), s, apps, onDlg = { dlg = it })
                }
            }
            else items(ordered, key = { it.id }) { g -> GroupCard(g, s.groups.indexOf(g), s, apps, onDlg = { dlg = it }) }
            if (ungrouped.isNotEmpty()) item {
                val u = s.ung
                CompositionLocalProvider(LocalFg provides fg(u.color)) {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Color(0xCC000000L or u.color)).padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (selecting) {
                            Text("${sel.size} seleccionadas", color = LocalFg.current, modifier = Modifier.weight(1f))
                            TextButton({ sel = ungrouped.map { it.pkg }.toSet() }) { Text("Todas") }
                            TextButton({ if (sel.isNotEmpty()) dlg = Dlg.AddTo(sel.toList()) }) { Text("Añadir…") }
                            IconButton({ selecting = false; sel = emptySet() }) { Icon(Icons.Default.Close, "Cancelar", tint = LocalFg.current) }
                        } else {
                            Text("Sin grupo", fontSize = 20.sp, color = LocalFg.current, fontFamily = Fonts.get(ctx, u.font), modifier = Modifier.weight(1f))
                            MiniBtn(Icons.Default.Settings) { dlg = Dlg.Settings(u.id) }
                        }
                    }
                    Text("Mantén pulsada una app para añadirla o seleccionar varias", fontSize = 12.sp, color = LocalFg.current.copy(.6f))
                    Spacer(Modifier.height(8.dp))
                    AppGrid(ungrouped.map { it.pkg }, u, apps, sel = selObj, onAdd = { dlg = Dlg.AddTo(listOf(it)) })
                }
                }
            }
        }
    }
    if (lost.isNotEmpty()) AlertDialog(onDismissRequest = { lost = emptyList() },
        confirmButton = { TextButton({ lost = emptyList() }) { Text("Entendido") } },
        title = { Text("Atajos por recrear") },
        text = { Text("Android no permite restaurarlos. Créalos de nuevo desde el navegador:\n• " + lost.joinToString("\n• ")) })
    if (confirmImport) AlertDialog(onDismissRequest = { confirmImport = false },
        title = { Text("Importar respaldo") },
        text = { Text("Se reemplazarán tus grupos, subgrupos y páginas del Home actuales por los del archivo.") },
        confirmButton = { TextButton({ confirmImport = false; imp.launch(arrayOf("application/json", "*/*")) }) { Text("Elegir archivo") } },
        dismissButton = { TextButton({ confirmImport = false }) { Text("Cancelar") } })
    s.groups.find { s.view == 3 && it.id == opened }?.let { g ->
        Dialog(onDismissRequest = { opened = null }) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                GroupCard(g, s.groups.indexOf(g), s, apps, onDlg = { dlg = it })
            }
        }
    }
    if (labelFonts) FontDialog(s.labelFont, { labelFonts = false }) { s.pickLabelFont(it) }
    if (colsDialog) AlertDialog(onDismissRequest = { colsDialog = false },
        confirmButton = { TextButton({ colsDialog = false }) { Text("Listo") } },
        title = { Text("Columnas") },
        text = { Sl("Columnas", if (s.view == 1) s.coverCols else s.folderCols, 1..6) { s.pickCols(s.view, it) } })
    if (titleFonts) FontDialog(s.titleFont, { titleFonts = false }) { s.pickTitleFont(it) }
    if (allFonts) FontDialog(-1, { allFonts = false }) { f -> s.set(s.groups.map { it.copy(font = f) }); s.saveUng(s.ung.copy(font = f)) }
    DialogHost(dlg, { dlg = null }, s, apps) { selecting = false; sel = emptySet() }
}

@Composable
fun GroupCard(g: Group, idx: Int, s: LauncherState, apps: Map<String, AppInfo>, onDlg: (Dlg) -> Unit) {
    CompositionLocalProvider(LocalFg provides fg(g.color)) { GroupCardBody(g, idx, s, apps, onDlg) }
}

@Composable
fun GroupCardBody(g: Group, idx: Int, s: LauncherState, apps: Map<String, AppInfo>, onDlg: (Dlg) -> Unit) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Color(0xCC000000L or g.color)).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(g.name, fontSize = 20.sp, color = LocalFg.current, fontFamily = Fonts.get(ctx, g.font),
                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            NotifDot(g)
            if (s.edit) {
                if (!s.alpha) {
                    MiniBtn(Icons.Default.KeyboardArrowUp) { s.move(idx, -1) }
                    MiniBtn(Icons.Default.KeyboardArrowDown) { s.move(idx, 1) }
                }
                MiniBtn(Icons.Default.Settings) { onDlg(Dlg.Settings(g.id)) }
                MiniBtn(Icons.Default.Edit) { onDlg(Dlg.Rename(g.id, g.name)) }
                MiniBtn(Icons.Default.Delete) { s.remove(g.id) }
            }
        }
        Spacer(Modifier.height(8.dp))
        AppGrid(g.apps, g, apps, onMove = { p, d -> s.upd(g.id) { it.copy(apps = it.apps.moved(p, d)) } }) { p -> s.upd(g.id) { it.copy(apps = it.apps - p) } }
        g.subs.forEach { sub -> SubSection(sub, g, s, apps, onDlg) }
        if (s.edit) Row {
            TextButton({ onDlg(Dlg.Pick(g.id)) }) { Text("+ Apps") }
            TextButton({ onDlg(Dlg.NewSub(g.id)) }) { Text("+ Subgrupo") }
        }
    }
}

@Composable
fun SubSection(sub: Group, parent: Group, s: LauncherState, apps: Map<String, AppInfo>, onDlg: (Dlg) -> Unit) {
    val open = sub.id !in s.collapsed
    Column(Modifier.padding(top = 10.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0x22FFFFFF)).padding(10.dp)) {
        Row(Modifier.clickable { s.toggleCollapsed(sub.id) }, verticalAlignment = Alignment.CenterVertically) {
            Icon(if (open) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp, null, tint = LocalFg.current.copy(.7f))
            Text(sub.name, color = LocalFg.current.copy(.9f), fontSize = 15.sp, modifier = Modifier.weight(1f))
            if (s.edit) {
                MiniBtn(Icons.Default.Add) { onDlg(Dlg.Pick(sub.id)) }
                MiniBtn(Icons.Default.Edit) { onDlg(Dlg.Rename(sub.id, sub.name)) }
                MiniBtn(Icons.Default.Delete) { s.remove(sub.id) }
            }
        }
        if (open) {
            Spacer(Modifier.height(6.dp))
            AppGrid(sub.apps, parent, apps, onMove = { p, d -> s.upd(sub.id) { it.copy(apps = it.apps.moved(p, d)) } }) { p -> s.upd(sub.id) { it.copy(apps = it.apps - p) } }
        }
    }
}

@Composable
fun MiniBtn(icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) =
    IconButton(onClick, Modifier.size(36.dp)) { Icon(icon, null, tint = LocalFg.current.copy(.85f), modifier = Modifier.size(20.dp)) }

/** Cuadrícula paginada: cols × rows por página, deslizable horizontalmente. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppGrid(
    pkgs: List<String>, cfg: Group, apps: Map<String, AppInfo>, sel: Sel? = null,
    onAdd: ((String) -> Unit)? = null, onMove: ((String, Int) -> Unit)? = null, onRemove: ((String) -> Unit)? = null,
) {
    val list = remember(pkgs, apps) { pkgs.mapNotNull { apps[it] } }
    if (list.isEmpty()) { Text("Vacío", color = LocalFg.current.copy(.5f), fontSize = 13.sp); return }
    val pages = list.chunked(cfg.cols * cfg.rows)
    val pager = rememberPagerState { pages.size }
    val cellH = (cfg.size + 30).dp
    HorizontalPager(pager, Modifier.fillMaxWidth().height(cellH * cfg.rows)) { p ->
        Column {
            pages[p].chunked(cfg.cols).forEach { row ->
                Row(Modifier.fillMaxWidth().height(cellH)) {
                    row.forEach { a -> Box(Modifier.weight(1f)) { Cell(a, cfg.size, onRemove, onAdd, onMove, sel) } }
                    repeat(cfg.cols - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
    if (pages.size > 1) Row(Modifier.fillMaxWidth().padding(top = 4.dp), Arrangement.Center) {
        repeat(pages.size) {
            Box(Modifier.padding(3.dp).size(6.dp).clip(CircleShape)
                .background(if (it == pager.currentPage) LocalFg.current else LocalFg.current.copy(.3f)))
        }
    }
}

fun launch(ctx: Context, pkg: String) {
    if (pkg.startsWith("sc:")) {
        val (p, id) = pkg.removePrefix("sc:").split("|")
        runCatching { ctx.getSystemService(LauncherApps::class.java).startShortcut(p, id, null, null, android.os.Process.myUserHandle()) }
    } else {
        NewTracker.mark(pkg)
        ctx.packageManager.getLaunchIntentForPackage(pkg)?.let(ctx::startActivity)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Cell(
    a: AppInfo, size: Int, onRemove: ((String) -> Unit)?, onAdd: ((String) -> Unit)?, onMove: ((String, Int) -> Unit)?, sel: Sel?,
    onDrop: ((String, Float, Float) -> Unit)? = null, // Home: mantener y arrastrar para reordenar
) {
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var off by remember { mutableStateOf(Offset.Zero) }
    var sz by remember { mutableStateOf(IntSize.Zero) }
    val drop by rememberUpdatedState(onDrop)
    val selecting = sel?.on == true
    val gesture = if (onDrop != null) Modifier.pointerInput(a.pkg) {
        detectDragGesturesAfterLongPress(
            onDragStart = { off = Offset.Zero },
            onDrag = { c, d -> c.consume(); off += d },
            onDragEnd = {
                if (off.getDistance() < 16f) menu = true
                else if (sz.width > 0 && sz.height > 0) drop?.invoke(a.pkg, off.x / sz.width, off.y / sz.height)
                off = Offset.Zero
            },
            onDragCancel = { off = Offset.Zero },
        )
    }.clickable { launch(ctx, a.pkg) }
    else Modifier.combinedClickable(
        onClick = { if (selecting) sel!!.toggle(a.pkg) else launch(ctx, a.pkg) },
        onLongClick = { if (selecting) sel!!.toggle(a.pkg) else menu = true },
    )
    Column(
        Modifier.fillMaxSize().onSizeChanged { sz = it }.graphicsLayer { translationX = off.x; translationY = off.y }
            .clip(RoundedCornerShape(12.dp)).then(gesture).padding(2.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Box {
            Image(a.icon, a.label, Modifier.size(size.dp))
            if (sel != null && NewTracker.isNew(a)) Image(painterResource(R.drawable.ribbon_new), "Nueva",
                Modifier.align(Alignment.TopStart).offset((-size * 0.1f).dp, (-size * 0.1f).dp).size((size * 0.85f).dp))
            val n by remember(a.pkg) { derivedStateOf { Badges.counts[a.pkg] ?: 0 } }
            Box(Modifier.align(Alignment.TopEnd).offset(6.dp, (-4).dp)) { Dot(n) }
            if (selecting && a.pkg in sel!!.set) Box(
                Modifier.align(Alignment.BottomEnd).size(22.dp).clip(CircleShape).background(Color(0xFF8AB4F8)),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Default.Check, null, tint = Color.Black, modifier = Modifier.size(16.dp)) }
        }
        Text(a.label, color = LocalFg.current, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, fontFamily = LocalLabelFont.current)
        DropdownMenu(menu, { menu = false }) {
            if (onMove != null) {
                DropdownMenuItem({ Text("◀ Mover atrás") }, { menu = false; onMove(a.pkg, -1) })
                DropdownMenuItem({ Text("Mover adelante ▶") }, { menu = false; onMove(a.pkg, 1) })
            }
            if (onRemove != null) DropdownMenuItem({ Text("Quitar") }, { menu = false; onRemove(a.pkg) })
            if (onAdd != null) DropdownMenuItem({ Text("Añadir a un grupo…") }, { menu = false; onAdd(a.pkg) })
            if (sel != null) DropdownMenuItem({ Text("Seleccionar varias") }, { menu = false; sel.start(a.pkg) })
            if (!a.pkg.startsWith("sc:")) DropdownMenuItem({ Text("Desinstalar") }, { menu = false; uninstall(ctx, a.pkg) })
            if (!a.pkg.startsWith("sc:")) DropdownMenuItem({ Text("Info de la app") }, {
                menu = false
                ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.pkg}")))
            })
        }
    }
}

// ───────────── DIÁLOGOS ─────────────
@Composable
fun DialogHost(d: Dlg?, close: () -> Unit, s: LauncherState, apps: Map<String, AppInfo>, onAdded: () -> Unit = {}) {
    when (d) {
        null -> {}
        Dlg.NewGroup -> NameDialog("Nuevo grupo", "", close) { n -> s.set(s.groups + Group(name = n)) }
        is Dlg.NewSub -> NameDialog("Nuevo subgrupo", "", close) { n -> s.upd(d.parent) { it.copy(subs = it.subs + Group(name = n)) } }
        is Dlg.Rename -> NameDialog("Renombrar", d.name, close) { n -> s.upd(d.id) { it.copy(name = n) } }
        is Dlg.Settings -> s.find(d.id)?.let { SettingsDialog(it, s, close) }
        is Dlg.Widgets -> WidgetPicker(d.pageId, close)
        is Dlg.Pick -> {
            val g = s.find(d.id) ?: return
            var sel by remember { mutableStateOf(g.apps) }
            var q by remember { mutableStateOf("") }
            val list = apps.values.filter { q.isBlank() || it.label.contains(q, true) }.sortedBy { it.label.lowercase() }
            AlertDialog(onDismissRequest = close,
                modifier = Modifier.fillMaxWidth(0.94f),
                properties = DialogProperties(usePlatformDefaultWidth = false),
                title = { Text("Apps en ${g.name}") },
                confirmButton = { TextButton({ s.upd(g.id) { p ->
                    if (s.home.none { it.id == p.id }) p.copy(apps = sel)
                    else p.copy(apps = sel.filter { it.isNotEmpty() && it !in p.apps }
                        .fold(p.apps.map { if (it in sel) it else "" }) { l, a -> l.filled(a) })
                }; close() }) { Text("Guardar") } },
                dismissButton = { TextButton(close) { Text("Cancelar") } },
                text = {
                    Column {
                        OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), singleLine = true,
                            placeholder = { Text("Buscar app…") },
                            leadingIcon = { Icon(Icons.Default.Search, null) },
                            trailingIcon = if (q.isNotEmpty()) ({ IconButton({ q = "" }) { Icon(Icons.Default.Close, null) } }) else null)
                        Spacer(Modifier.height(8.dp))
                        LazyColumn(Modifier.heightIn(max = 480.dp)) {
                            items(list, key = { it.pkg }) { a ->
                                val on = a.pkg in sel
                                Row(Modifier.fillMaxWidth().clickable { sel = if (on) sel - a.pkg else sel + a.pkg }.padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(on, null)
                                    Spacer(Modifier.width(8.dp))
                                    Image(a.icon, null, Modifier.size(48.dp))
                                    Spacer(Modifier.width(14.dp))
                                    Text(a.label, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                })
        }
        is Dlg.AddTo -> {
            var creating by remember { mutableStateOf(false) }
            if (creating) NameDialog("Nuevo grupo", "", close) { n -> s.set(s.groups + Group(name = n, apps = d.pkgs)); onAdded() }
            else AlertDialog(onDismissRequest = close,
                confirmButton = { TextButton(close) { Text("Cancelar") } },
                title = { Text(if (d.pkgs.size > 1) "Añadir ${d.pkgs.size} apps a…" else "Añadir a…") },
                text = {
                    LazyColumn(Modifier.heightIn(max = 420.dp)) {
                        item { AddRow("＋ Crear grupo nuevo", 0) { creating = true } }
                        s.groups.sortedBy { it.name.lowercase() }.forEach { g ->
                            item { AddRow(g.name, 0) { s.upd(g.id) { it.copy(apps = (it.apps + d.pkgs).distinct()) }; onAdded(); close() } }
                            g.subs.sortedBy { it.name.lowercase() }.forEach { sg ->
                                item { AddRow("↳ ${sg.name}", 20) { s.upd(sg.id) { it.copy(apps = (it.apps + d.pkgs).distinct()) }; onAdded(); close() } }
                            }
                        }
                    }
                })
        }
    }
}

@Composable
fun SettingsDialog(g: Group, s: LauncherState, close: () -> Unit) {
    val ctx = LocalContext.current
    val isHome = s.home.any { it.id == g.id }
    fun up(f: (Group) -> Group) = s.upd(g.id, f)
    AlertDialog(onDismissRequest = close, confirmButton = { TextButton(close) { Text("Listo") } },
        title = { Text("Ajustes: ${g.name}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Sl("Columnas", g.cols, 2..8) { v -> up { it.copy(cols = v) } }
                Sl("Filas", g.rows, 1..(if (isHome) 10 else 8)) { v -> up { it.copy(rows = v) } }
                Sl("Tamaño de icono", g.size, 32..96) { v -> up { it.copy(size = v) } }
                Text("Tipografía del título", fontSize = 14.sp)
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                    Fonts.available(ctx).forEach { i ->
                        val n = Fonts.names[i]
                        val on = g.font == i
                        Text(n, fontFamily = Fonts.get(ctx, i), fontSize = 18.sp, color = if (on) Color.Black else Color.White,
                            modifier = Modifier.clip(RoundedCornerShape(50)).background(if (on) Color(0xFF8AB4F8) else Color(0x33FFFFFF))
                                .clickable { up { it.copy(font = i) } }.padding(horizontal = 14.dp, vertical = 8.dp))
                    }
                }
                if (!isHome) {
                    Text("Color del fondo", fontSize = 14.sp)
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 8.dp), Arrangement.spacedBy(8.dp)) {
                        Palette.forEach { c ->
                            val on = g.color == c
                            Box(Modifier.size(34.dp).clip(CircleShape).background(Color(0xFF000000L or c))
                                .border(if (on) 3.dp else 1.dp, if (on) Color.White else Color.Gray, CircleShape)
                                .clickable { up { it.copy(color = c) } })
                        }
                    }
                }
            }
        })
}

@Composable
fun Sl(label: String, v: Int, r: IntRange, on: (Int) -> Unit) {
    Column {
        Text("$label: $v", fontSize = 14.sp)
        Slider(v.toFloat(), { on(it.toInt()) }, valueRange = r.first.toFloat()..r.last.toFloat(), steps = r.last - r.first - 1)
    }
}

@Composable
fun NameDialog(title: String, init: String, close: () -> Unit, ok: (String) -> Unit) {
    var t by remember { mutableStateOf(init) }
    AlertDialog(onDismissRequest = close, title = { Text(title) },
        text = { OutlinedTextField(t, { t = it }, singleLine = true, label = { Text("Nombre") }) },
        confirmButton = { TextButton({ if (t.isNotBlank()) { ok(t.trim()); close() } }) { Text("Aceptar") } },
        dismissButton = { TextButton(close) { Text("Cancelar") } })
}

@Composable
fun AddRow(label: String, indent: Int, onClick: () -> Unit) =
    Text(label, fontSize = 17.sp, modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
        .padding(start = indent.dp, top = 12.dp, bottom = 12.dp))

/** Portada grande (2 columnas) o fila compacta de un grupo. */
@Composable
fun Cover(g: Group, big: Boolean, m: Modifier, cols: Int = 2, onClick: () -> Unit) {
    val ctx = LocalContext.current
    Box(
        m.height(if (!big) 56.dp else if (cols >= 3) 100.dp else 130.dp).clip(RoundedCornerShape(if (big) 24.dp else 16.dp))
            .background(Color(0xCC000000L or g.color)).clickable(onClick = onClick).padding(horizontal = 16.dp),
        contentAlignment = if (big) Alignment.Center else Alignment.CenterStart,
    ) {
        Text(g.name, color = fg(g.color), fontSize = if (!big) 18.sp else if (cols == 1) 32.sp else if (cols == 2) 26.sp else if (cols == 3) 19.sp else 14.sp, maxLines = 2,
            textAlign = if (big) TextAlign.Center else TextAlign.Start, fontFamily = Fonts.get(ctx, g.font))
        Box(Modifier.align(Alignment.TopEnd).padding(top = 4.dp)) { NotifDot(g) }
    }
}

fun uninstall(ctx: Context, pkg: String) {
    val flags = runCatching { ctx.packageManager.getApplicationInfo(pkg, 0).flags }.getOrDefault(0)
    if ((flags and ApplicationInfo.FLAG_SYSTEM) != 0 && (flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0)
        Toast.makeText(ctx, "Es una app del sistema: no se puede desinstalar", Toast.LENGTH_SHORT).show()
    else ctx.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")))
}

/** Vista "Carpetas": mini cuadrícula de iconos y el nombre, todo dentro de la tarjeta. */
@Composable
fun Folder(g: Group, apps: Map<String, AppInfo>, m: Modifier, cols: Int, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val icons = (g.apps + g.subs.flatMap { it.apps }).mapNotNull { apps[it] }.take(4)
    val side = if (cols >= 5) 15.dp else 24.dp
    Box(
        m.clip(RoundedCornerShape(20.dp)).background(Color(0xCC000000L or g.color))
            .clickable(onClick = onClick).padding(horizontal = 4.dp, vertical = 8.dp),
    ) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.clip(RoundedCornerShape(14.dp)).background(Color(0x33808080)).padding(4.dp)) {
                repeat(2) { r ->
                    Row {
                        repeat(2) { c ->
                            Box(Modifier.padding(2.dp).size(side)) {
                                icons.getOrNull(r * 2 + c)?.let { Image(it.icon, null, Modifier.fillMaxSize()) }
                            }
                        }
                    }
                }
            }
            Text(g.name, color = fg(g.color), fontSize = if (cols >= 5) 10.sp else 12.sp, textAlign = TextAlign.Center,
                maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis, fontFamily = Fonts.get(ctx, g.font),
                modifier = Modifier.padding(top = 4.dp))
        }
        Box(Modifier.align(Alignment.TopEnd)) { NotifDot(g) }
    }
}
