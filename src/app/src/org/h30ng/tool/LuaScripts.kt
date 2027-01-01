package org.h30ng.tool

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Lua tool scripts kept by the app: files/lua/<id>/<file>.lua + meta.json.
 * ExpressLRS and mLRS come from GitHub ("Check for updates"): the latest release and the development branch, the user
 * picks one per script; anything else is imported from a file.
 * Scripts are not bundled: they are GPL and versioned with the module firmware, so the user fetches the current ones.
 */
object LuaScripts {
    class Script(val id: String, val name: String, val file: File?, val meta: JSONObject?, val builtin: Boolean, val dev: Boolean = false) {
        val installed get() = file != null && file.exists()
        val version get() = meta?.optString("version") ?: ""
        /** The script's own version: mLRS a date, ExpressLRS "r18". */
        val scriptVersion: String get() = meta?.optString("script_version") ?: ""
    }

    /** A script with two sources: the latest release and the development branch. Both are kept, so switching is offline. */
    private class Source(val id: String, val name: String, val repo: String, val path: String, val branch: String, val ver: Regex)
    private val BUILTIN = listOf(
        Source("elrs", "ExpressLRS", "ExpressLRS/ExpressLRS", "src/lua/elrs.lua", "master", Regex("""Lua (r\d+)""")),
        Source("mlrs", "mLRS", "olliw42/mLRS", "lua/mLRS.lua", "main", Regex("""script\s*=\s*'([^']+)'""")),
    )
    private const val DEV = "_dev"

    fun isDev(ctx: Context, id: String) = ctx.getSharedPreferences("h30ng", 0).getBoolean("lua_dev_$id", false)
    fun setDev(ctx: Context, id: String, dev: Boolean) = ctx.getSharedPreferences("h30ng", 0).edit().putBoolean("lua_dev_$id", dev).apply()

    /** True when the installed development script is the same file as the release. */
    fun sameAsRelease(ctx: Context, id: String): Boolean {
        val a = load(ctx, id, id, true).meta?.optString("sha256"); val b = load(ctx, id + DEV, id, true).meta?.optString("sha256")
        return !a.isNullOrEmpty() && a == b
    }

    private fun root(ctx: Context) = File(ctx.filesDir, "lua").apply { mkdirs() }

    fun list(ctx: Context): List<Script> {
        val out = ArrayList<Script>()
        for (b in BUILTIN) {
            val dev = isDev(ctx, b.id)
            val x = load(ctx, if (dev) b.id + DEV else b.id, b.name, true)
            out.add(Script(b.id, b.name, x.file, x.meta, true, dev))
        }
        root(ctx).listFiles()?.filter { it.isDirectory && it.name.startsWith("import_") }?.sortedBy { it.name }?.forEach {
            out.add(load(ctx, it.name, it.name.removePrefix("import_"), false))
        }
        return out
    }

    private fun load(ctx: Context, id: String, name: String, builtin: Boolean): Script {
        val d = File(root(ctx), id)
        val meta = try { JSONObject(File(d, "meta.json").readText()) } catch (e: Exception) { null }
        val f = meta?.optString("file")?.takeIf { it.isNotEmpty() }?.let { File(d, it) }
        return Script(id, meta?.optString("name")?.takeIf { it.isNotEmpty() } ?: name, f, meta, builtin)
    }

    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    internal fun get(url: String, max: Int = 1 shl 20): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10000; c.readTimeout = 20000
        c.setRequestProperty("User-Agent", "H30NG")
        c.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode} for $url")
            c.inputStream.use { i ->
                val b = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16384)
                while (true) {
                    val n = i.read(buf); if (n < 0) break
                    b.write(buf, 0, n)
                    if (b.size() > max) throw java.io.IOException("file too large")
                }
                return b.toByteArray()
            }
        } finally { c.disconnect() }
    }

    /** Plain Lua source (not bytecode), sane size, returns a table: what a tool script looks like. */
    private fun looksLikeScript(b: ByteArray): String? {
        if (b.size < 100) return "file too small"
        if (b.size > 512 * 1024) return "file too large"
        if (b[0] == 0x1b.toByte()) return "compiled Lua is not supported, use the .lua source"
        val t = String(b, Charsets.UTF_8)
        if (!t.contains("return")) return "not a Lua tool script"
        return null
    }

    private fun install(ctx: Context, id: String, name: String, fileName: String, data: ByteArray, extra: JSONObject) {
        val d = File(root(ctx), id).apply { mkdirs() }
        val tmp = File(d, "$fileName.new")
        tmp.writeBytes(data)
        d.listFiles()?.filter { it.name.endsWith(".lua") && it.name != fileName }?.forEach { it.delete() }
        tmp.renameTo(File(d, fileName))
        extra.put("name", name).put("file", fileName).put("sha256", sha256(data)).put("size", data.size)
            .put("installed_at", System.currentTimeMillis())
        File(d, "meta.json").writeText(extra.toString(2))
    }

    /** Fetch the latest release and the development version of each script; install what changed. Blocking. */
    fun update(ctx: Context): List<String> = BUILTIN.flatMap { b -> listOf(step(b, "release") { release(ctx, b) }, step(b, "development") { development(ctx, b) }) }

    private fun step(b: Source, what: String, f: () -> String) =
        "${b.name} $what: " + try { f() } catch (e: Exception) { e.message ?: e.toString() }

    private fun text(b: ByteArray) = String(b, Charsets.UTF_8)
    private fun raw(b: Source, ref: String, path: String = b.path) = "https://raw.githubusercontent.com/${b.repo}/$ref/$path"

    private fun release(ctx: Context, b: Source): String {
        val rel = JSONObject(text(get("https://api.github.com/repos/${b.repo}/releases/latest")))
        val tag = rel.getString("tag_name")
        val cur = load(ctx, b.id, b.name, true)
        if (cur.installed && cur.version == tag && cur.scriptVersion.isNotEmpty()) return "$tag is up to date"
        // a script attached to the release wins (ExpressLRS); otherwise the file in the repo at the release tag (mLRS)
        val a = rel.optJSONArray("assets")
        val url = (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }.firstOrNull { it.optString("name").endsWith(".lua") }
            ?.optString("browser_download_url") ?: raw(b, tag)
        return put(ctx, b, b.id, tag, url, get(url), cur)
    }

    private fun development(ctx: Context, b: Source): String {
        val url = raw(b, b.branch)
        val data = get(url)
        // mLRS: name the firmware version this branch builds; nice to have, never a reason to fail
        val fw = if (b.id != "mlrs") null else try {
            Regex("""VERSIONONLYSTR\s+"([^"]+)"""").find(text(get(raw(b, b.branch, "mLRS/Common/common_conf.h"))))?.groupValues?.get(1)
        } catch (e: Exception) { null }
        val cur = load(ctx, b.id + DEV, b.name, true)
        val label = fw ?: "development"
        if (cur.installed && cur.meta?.optString("sha256") == sha256(data) && cur.version == label) return "$label is up to date"
        return put(ctx, b, b.id + DEV, label, url, data, cur)
    }

    private fun put(ctx: Context, b: Source, id: String, version: String, url: String, data: ByteArray, cur: Script): String {
        looksLikeScript(data)?.let { throw java.io.IOException(it) }
        val sv = b.ver.find(text(data))?.groupValues?.get(1) ?: "?"
        val had = cur.installed
        install(ctx, id, b.name, b.path.substringAfterLast('/'), data,
            JSONObject().put("version", version).put("source", url).put("script_version", sv))
        return "$version (script $sv) " + if (had) "updated" else "downloaded"
    }

    /** Copy a picked file in as an imported script. Blocking. */
    fun import(ctx: Context, uri: android.net.Uri): String {
        var display = if (uri.scheme == "file") uri.lastPathSegment ?: "script.lua" else "script.lua"
        ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { display = it }
        }
        val data = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw java.io.IOException("cannot read the file")
        looksLikeScript(data)?.let { throw java.io.IOException(it) }
        val base = display.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9 _.-]"), "_").take(40).ifEmpty { "script" }
        val fileName = base.replace(' ', '_') + ".lua"
        install(ctx, "import_$base", base, fileName, data, JSONObject().put("version", "imported").put("source", display))
        return "$base imported"
    }

    fun remove(ctx: Context, id: String) {
        if (!id.startsWith("import_")) return
        File(root(ctx), id).deleteRecursively()
    }
}
