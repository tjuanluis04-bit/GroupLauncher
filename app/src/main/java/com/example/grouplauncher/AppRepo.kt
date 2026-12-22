package com.example.grouplauncher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONArray
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Lista de apps única para todo el proceso, con copia en disco para que aparezcan al instante. */
object AppRepo {
    var apps by mutableStateOf<Map<String, AppInfo>>(emptyMap())
        private set
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val requests = Channel<Unit>(Channel.CONFLATED) // las peticiones se acumulan, no cancelan la carga
    private val dirty = mutableSetOf<String>()
    private val updated = ConcurrentHashMap<String, Long>()
    private var started = false

    fun start(context: Context) {
        if (started) return
        started = true
        val ctx = context.applicationContext
        ctx.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) { refresh(i?.data?.schemeSpecificPart) }
        }, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED); addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        })
        scope.launch {
            apps = readCache(ctx)
            var full = true
            for (r in requests) runCatching { load(ctx, full) }.onSuccess { apps = it; full = false }
        }
    }

    fun refresh(pkg: String? = null) {
        if (pkg != null) synchronized(dirty) { dirty.add(pkg) }
        requests.trySend(Unit)
    }

    private suspend fun load(ctx: Context, full: Boolean): Map<String, AppInfo> = coroutineScope {
        val pm = ctx.packageManager
        val changed = synchronized(dirty) { dirty.toSet().also { dirty.clear() } }
        val old = apps
        val out = LinkedHashMap<String, AppInfo>()
        if (!full && changed.isEmpty()) old.forEach { (k, v) -> if (!k.startsWith("sc:")) out[k] = v }
        else {
            val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(q, PackageManager.MATCH_ALL)
                .distinctBy { it.activityInfo.packageName }
                .filter { it.activityInfo.packageName != ctx.packageName }
                .map { r ->
                    async { // iconos en paralelo
                        val p = r.activityInfo.packageName
                        val info = runCatching { pm.getPackageInfo(p, 0) }.getOrNull()
                        val stamp = info?.lastUpdateTime ?: 0L
                        old[p]?.takeIf { p !in changed && updated[p] == stamp }
                            ?: AppInfo(p, r.loadLabel(pm).toString(), r.loadIcon(pm).toBitmap(128, 128).asImageBitmap(),
                                info?.firstInstallTime ?: 0L).also { updated[p] = stamp; save(ctx, it) }
                    }
                }.awaitAll().forEach { out[it.pkg] = it }
        }
        runCatching {
            val la = ctx.getSystemService(LauncherApps::class.java)
            val sq = LauncherApps.ShortcutQuery().setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
            la.getShortcuts(sq, android.os.Process.myUserHandle())?.forEach { si ->
                val key = "sc:${si.getPackage()}|${si.id}"
                val icon = old[key]?.icon ?: la.getShortcutIconDrawable(si, 0)?.toBitmap(128, 128)?.asImageBitmap()
                if (icon != null) {
                    val a = AppInfo(key, (si.shortLabel ?: si.longLabel ?: "").toString(), icon)
                    out[key] = a
                    if (old[key] == null) save(ctx, a)
                }
            }
        }
        if (out != old) writeIndex(ctx, out)
        out
    }

    private fun iconFile(ctx: Context, key: String) =
        File(File(ctx.filesDir, "icons").apply { mkdirs() }, Integer.toHexString(key.hashCode()) + ".png")

    private fun save(ctx: Context, a: AppInfo) {
        runCatching { iconFile(ctx, a.pkg).outputStream().use { a.icon.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    private fun writeIndex(ctx: Context, map: Map<String, AppInfo>) {
        runCatching {
            val arr = JSONArray()
            map.values.forEach { arr.put(JSONArray().put(it.pkg).put(it.label).put(it.installed).put(updated[it.pkg] ?: 0L)) }
            File(ctx.filesDir, "apps.json").writeText(arr.toString())
        }
    }

    private suspend fun readCache(ctx: Context): Map<String, AppInfo> = runCatching {
        val arr = JSONArray(File(ctx.filesDir, "apps.json").readText())
        coroutineScope {
            List(arr.length()) { i ->
                async {
                    val e = arr.getJSONArray(i)
                    val key = e.getString(0)
                    BitmapFactory.decodeFile(iconFile(ctx, key).path)?.let {
                        updated[key] = e.getLong(3)
                        AppInfo(key, e.getString(1), it.asImageBitmap(), e.getLong(2))
                    }
                }
            }.awaitAll().filterNotNull().associateBy { it.pkg }
        }
    }.getOrDefault(emptyMap())
}
