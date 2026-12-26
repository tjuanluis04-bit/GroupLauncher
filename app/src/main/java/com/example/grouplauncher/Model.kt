package com.example.grouplauncher

import android.appwidget.AppWidgetManager
import android.content.Context
import androidx.compose.runtime.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Un grupo. Los subgrupos reutilizan la misma clase y heredan columnas/filas/tamaño del padre. */
data class Group(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val cols: Int = 4,
    val rows: Int = 2,
    val size: Int = 52,
    val apps: List<String> = emptyList(),
    val subs: List<Group> = emptyList(),
    val color: Long = 0x15171C,
    val font: Int = 0,
    val widgets: List<String> = emptyList(), // "idWidget:alturaDp"
)

fun Group.toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("cols", cols)
    .put("rows", rows).put("size", size).put("apps", JSONArray(apps))
    .put("subs", JSONArray(subs.map { it.toJson() })).put("color", color).put("font", font).put("widgets", JSONArray(widgets))

fun JSONObject.toGroup(): Group = Group(
    getString("id"), getString("name"), getInt("cols"), getInt("rows"), getInt("size"),
    getJSONArray("apps").let { a -> List(a.length()) { a.getString(it) } },
    getJSONArray("subs").let { a -> List(a.length()) { a.getJSONObject(it).toGroup() } },
    optLong("color", 0x15171C),
    optInt("font", 0),
    optJSONArray("widgets")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList(),
)

fun List<String>.without(p: String) = map { if (it == p) "" else it }.dropLastWhile { it.isEmpty() }
fun List<String>.filled(p: String): List<String> {
    val i = indexOf("")
    return if (i < 0) this + p else toMutableList().also { it[i] = p }
}
/** Coloca p en la casilla; si estaba ocupada, intercambia. */
fun List<String>.placed(p: String, slot: Int): List<String> {
    val l = toMutableList()
    val from = l.indexOf(p)
    while (l.size <= slot) l.add("")
    val other = l[slot]
    l[slot] = p
    if (from >= 0 && from != slot) l[from] = other
    val r = if (from < 0 && other.isNotEmpty()) l.filled(other) else l
    return r.dropLastWhile { it.isEmpty() }
}

class LauncherState(private val ctx: Context) {
    companion object {
        private var inst: LauncherState? = null
        fun get(c: Context) = inst ?: LauncherState(c.applicationContext).also { inst = it }
    }
    private val prefs = ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE)
    var edit by mutableStateOf(false)
    var groups by mutableStateOf(
        runCatching {
            JSONArray(prefs.getString("groups", "[]")).let { a -> List(a.length()) { a.getJSONObject(it).toGroup() } }
        }.getOrDefault(emptyList())
    )
        private set

    var homeEnabled by mutableStateOf(prefs.getBoolean("homeOn", true))
        private set
    var drawerOpen by mutableStateOf(false)
    private fun load(key: String, def: List<Group>) = runCatching {
        JSONArray(prefs.getString(key, null)!!).let { a -> List(a.length()) { a.getJSONObject(it).toGroup() } }
    }.getOrDefault(def)
    /** Páginas de la pantalla Home (se conservan aunque el Home se desactive). */
    var home by mutableStateOf(load("home", listOf(Group(name = "Inicio", rows = 5, size = 56))))
        private set
    /** Configuración de la tarjeta "Sin grupo". */
    var ung by mutableStateOf(load("ung", listOf(Group(id = "ungrouped", name = "Sin grupo", rows = 4))).first())
        private set
    fun saveHome(l: List<Group>) { home = l; prefs.edit().putString("home", JSONArray(l.map { it.toJson() }).toString()).apply() }
    fun saveUng(g: Group) { ung = g; prefs.edit().putString("ung", JSONArray(listOf(g.toJson())).toString()).apply() }
    fun addWidget(pageId: String, entry: String) = saveHome(home.map { if (it.id == pageId) it.copy(widgets = it.widgets + entry) else it })
    /** Añade un atajo (o app) a la primera página del Home con espacio libre. */
    fun addToHome(key: String) {
        if (home.any { key in it.apps }) return
        val i = home.indexOfFirst { it.apps.count { a -> a.isNotEmpty() } < it.cols * it.rows }.coerceAtLeast(0)
        saveHome(home.mapIndexed { k, p -> if (k == i) p.copy(apps = p.apps.filled(key)) else p })
    }
    /** Migración completa (v2). Los widgets se guardan por proveedor y tamaño: "p|componente|alto|ancho". */
    fun exportJson(shortcuts: Map<String, String>): String {
        val awm = AppWidgetManager.getInstance(ctx)
        val pages = home.map { p ->
            p.copy(widgets = p.widgets.mapNotNull { e ->
                if (e.startsWith("p|")) e else e.split(":").let { x ->
                    awm.getAppWidgetInfo(x[0].toInt())?.let {
                        "p|${it.provider.flattenToString()}|${x.getOrElse(1) { "120" }}|${x.getOrElse(2) { "0" }}"
                    }
                }
            }).toJson()
        }
        return JSONObject().put("v", 2).put("groups", JSONArray(groups.map { it.toJson() })).put("home", JSONArray(pages))
            .put("ung", ung.toJson()).put("homeOn", homeEnabled).put("view", view).put("titleFont", titleFont).put("labelFont", labelFont).put("coverCols", coverCols).put("folderCols", folderCols).put("alpha", alpha)
            .put("collapsed", JSONArray(collapsed.toList()))
            .put("seen", JSONArray(prefs.getStringSet("seen", emptySet())!!.toList()))
            .put("shortcuts", JSONObject(shortcuts)).toString(2)
    }

    /** Lee todo antes de aplicar. Devuelve los atajos del respaldo (clave a nombre) o null si no es válido. */
    fun importJson(text: String): Map<String, String>? = runCatching {
        val o = JSONObject(text)
        fun JSONArray.toGroups() = List(length()) { getJSONObject(it).toGroup() }
        fun JSONArray.toSet2() = List(length()) { getString(it) }.toSet()
        val g = o.getJSONArray("groups").toGroups()
        val pages = o.optJSONArray("home")?.toGroups().orEmpty()
        val u = o.optJSONObject("ung")?.toGroup() ?: ung
        val sc = o.optJSONObject("shortcuts")?.let { j -> j.keys().asSequence().associateWith { j.getString(it) } }.orEmpty()
        val col = o.optJSONArray("collapsed")?.toSet2().orEmpty()
        val seen = o.optJSONArray("seen")?.toSet2().orEmpty()
        set(g); saveUng(u)
        if (pages.isNotEmpty()) saveHome(pages.map { p ->
            val live = home.find { it.id == p.id }?.widgets.orEmpty()
            if (live.isNotEmpty()) p.copy(widgets = live) else p
        })
        if (o.optBoolean("homeOn", homeEnabled) != homeEnabled) toggleHome()
        if (o.optBoolean("alpha", alpha) != alpha) toggleAlpha()
        pickView(o.optInt("view", view).coerceIn(0, 3))
        pickLabelFont(o.optInt("labelFont", labelFont))
        pickCols(1, o.optInt("coverCols", coverCols))
        pickCols(3, o.optInt("folderCols", folderCols))
        pickTitleFont(o.optInt("titleFont", titleFont))
        collapsed = col
        prefs.edit().putStringSet("collapsed", col).putStringSet("seen", seen).apply()
        sc
    }.getOrNull()

    fun toggleHome() { homeEnabled = !homeEnabled; prefs.edit().putBoolean("homeOn", homeEnabled).apply() }
    fun find(id: String): Group? = (groups + groups.flatMap { it.subs } + home + ung).find { it.id == id }

    /** Vista (0 tarjetas, 1 portadas, 2 lista), orden y subgrupos plegados. */
    var view by mutableIntStateOf(prefs.getInt("view", 0))
        private set
    var alpha by mutableStateOf(prefs.getBoolean("alpha", false))
        private set
    var collapsed by mutableStateOf(prefs.getStringSet("collapsed", emptySet())!!.toSet())
        private set
    fun pickView(v: Int) { view = v; prefs.edit().putInt("view", v).apply() }
    fun toggleAlpha() { alpha = !alpha; prefs.edit().putBoolean("alpha", alpha).apply() }
    fun toggleCollapsed(id: String) {
        collapsed = if (id in collapsed) collapsed - id else collapsed + id
        prefs.edit().putStringSet("collapsed", collapsed).apply()
    }
    var titleFont by mutableIntStateOf(prefs.getInt("titleFont", 0))
        private set
    var labelFont by mutableIntStateOf(prefs.getInt("labelFont", 0))
        private set
    var coverCols by mutableIntStateOf(prefs.getInt("coverCols", 2))
        private set
    var folderCols by mutableIntStateOf(prefs.getInt("folderCols", 4))
        private set
    fun pickLabelFont(i: Int) { labelFont = i; prefs.edit().putInt("labelFont", i).apply() }
    fun pickCols(view: Int, n: Int) {
        val v = n.coerceIn(1, 6)
        if (view == 1) { coverCols = v; prefs.edit().putInt("coverCols", v).apply() }
        else { folderCols = v; prefs.edit().putInt("folderCols", v).apply() }
    }
    fun pickTitleFont(i: Int) { titleFont = i; prefs.edit().putInt("titleFont", i).apply() }
    fun dropApp(pkg: String, fromId: String, to: Int, slot: Int) {
        val l = home.toMutableList()
        val f = l.indexOfFirst { it.id == fromId }
        if (f < 0 || to !in l.indices) return
        if (f != to) l[f] = l[f].copy(apps = l[f].apps.without(pkg))
        l[to] = l[to].copy(apps = l[to].apps.placed(pkg, slot))
        saveHome(l)
    }

    fun set(list: List<Group>) {
        groups = list
        prefs.edit().putString("groups", JSONArray(list.map { it.toJson() }).toString()).apply()
    }

    /** Actualiza un grupo o subgrupo por id. */
    fun upd(id: String, f: (Group) -> Group) {
        if (id == ung.id) return saveUng(f(ung))
        if (home.any { it.id == id }) return saveHome(home.map { if (it.id == id) f(it) else it })
        set(groups.map { g -> if (g.id == id) f(g) else g.copy(subs = g.subs.map { if (it.id == id) f(it) else it }) })
    }

    fun move(i: Int, d: Int) {
        val j = i + d
        if (j !in groups.indices) return
        set(groups.toMutableList().also { val t = it[i]; it[i] = it[j]; it[j] = t })
    }

    fun remove(id: String) = set(groups.filter { it.id != id }.map { g -> g.copy(subs = g.subs.filter { it.id != id }) })
}
