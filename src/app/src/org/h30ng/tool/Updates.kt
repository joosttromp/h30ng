package org.h30ng.tool

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.util.Log
import android.view.View
import android.widget.LinearLayout
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * New versions of H30NG from its GitHub releases. One release = one app, which carries the boot patch and the stick firmware that
 * belong to it, so there is only one thing to check and download; those two are then installed from their own cards.
 */
object Updates {
    /** "owner/name" on GitHub. Empty until H30NG is published. */
    const val REPO = "joosttromp/h30ng"
    /** For tests: another address that answers like GitHub's releases/latest (the file is only writable for the system). */
    private val OTHER = File("/data/system/h30ng/update_url")
    private fun url(): String? = try { OTHER.readText().trim().ifEmpty { null } } catch (e: Exception) { null }
        ?: if (REPO.isEmpty()) null else "https://api.github.com/repos/$REPO/releases/latest"

    class Release(val version: String, val url: String, val size: Long, val sha: String?, val notes: String)

    /** a newer than b? Compares number by number: 0.10 > 0.9. */
    fun newer(a: String, b: String): Boolean {
        fun n(s: String) = Regex("\\d+").findAll(s.substringBefore('-')).map { it.value.toInt() }.toList()
        val x = n(a); val y = n(b)
        for (i in 0 until maxOf(x.size, y.size)) { val d = (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 }); if (d != 0) return d > 0 }
        return false
    }
    val published get() = url() != null

    /** Latest release, or null when there is none yet. */
    fun latest(): Release? {
        val u = url() ?: return null
        val j = try { JSONObject(String(LuaScripts.get(u), Charsets.UTF_8)) } catch (e: java.io.IOException) { if ("HTTP 404" in e.message.orEmpty()) return null; throw e }
        val a = j.optJSONArray("assets")
        val apk = (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }.firstOrNull { it.optString("name").endsWith(".apk") }
            ?: throw java.io.IOException("The latest release contains no app")
        return Release(j.getString("tag_name").removePrefix("v"), apk.getString("browser_download_url"), apk.optLong("size"),
            apk.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:"), j.optString("body").trim())
    }

    fun download(r: Release, progress: (Float) -> Unit): File {
        val f = File(Local.ctx.cacheDir, "update.apk"); val md = java.security.MessageDigest.getInstance("SHA-256")
        val c = URL(r.url).openConnection() as HttpURLConnection
        c.connectTimeout = 10000; c.readTimeout = 30000; c.setRequestProperty("User-Agent", "H30NG")
        try {
            if (c.responseCode != 200) throw java.io.IOException("Download failed (HTTP ${c.responseCode})")
            var n = 0L; val b = ByteArray(1 shl 16)
            c.inputStream.use { i -> f.outputStream().use { o -> while (true) { val k = i.read(b); if (k < 0) break
                o.write(b, 0, k); md.update(b, 0, k); n += k; check(n < 300L shl 20) { "The file is too large" }; if (r.size > 0) progress(n.toFloat() / r.size) } } }
            check(r.size <= 0 || n == r.size) { "The download is incomplete" }
        } finally { c.disconnect() }
        val sha = md.digest().joinToString("") { "%02x".format(it) }
        check(r.sha == null || r.sha == sha) { "The download is corrupted (checksum mismatch)" }
        val pm = Local.ctx.packageManager; val pi = pm.getPackageArchiveInfo(f.path, 0)
        check(pi != null && pi.packageName == Local.ctx.packageName) { "The download is not the H30NG app" }
        check(newer(pi!!.versionName, pm.getPackageInfo(Local.ctx.packageName, 0).versionName)) { "The download (${pi.versionName}) is not newer than the installed version" }
        return f
    }

    /** Android closes the app when the new version is in; BootReceiver opens it again. [failed] is only called when it didn't work. */
    fun install(f: File, failed: (String) -> Unit) {
        val ctx = Local.ctx; val act = "org.h30ng.tool.UPDATE_RESULT"
        ctx.registerReceiver(object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) {
            ctx.unregisterReceiver(this)
            val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1); Log.i(Local.TAG, "update result $st ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
            if (st != PackageInstaller.STATUS_SUCCESS) failed("Android refused the new version: ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "code $st"}")
        } }, IntentFilter(act), "android.permission.INSTALL_PACKAGES", null)
        val inst = ctx.packageManager.packageInstaller
        val id = inst.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(ctx.packageName) })
        inst.openSession(id).use { s ->
            s.openWrite("h30ng.apk", 0, f.length()).use { o -> f.inputStream().use { it.copyTo(o, 1 shl 16) }; s.fsync(o) }
            ctx.getSharedPreferences("h30ng", 0).edit().putBoolean("reopen", true).commit()
            s.commit(PendingIntent.getBroadcast(ctx, id, Intent(act).setPackage(ctx.packageName), PendingIntent.FLAG_UPDATE_CURRENT).intentSender)
        }
    }
}

/** "Check for updates" under the list of H30NG components. */
class UpdateRow(private val act: MainActivity) {
    private val p = Theme.p
    val view: LinearLayout = Ui.vbox(act, 10)
    private val text = Ui.text(act, "", 14f, 400, p.muted)
    private val check: android.widget.TextView = Ui.button(act, "Check for updates") { look() }
    private val get: android.widget.TextView = Ui.button(act, "Update…", primary = true) { found?.let { ask(it) } }
    private var found: Updates.Release? = null
    init {
        val r = Ui.hbox(act, 12); r.addView(check); r.addView(Ui.button(act, "Licences") { licences() }); r.addView(get); r.addView(text, Ui.lp(0, Ui.WRAP, 1f))
        get.visibility = View.GONE; view.addView(r, Ui.lp()); view.setPadding(0, Ui.dp(act, 12), 0, 0)
    }
    /** Licences of H30NG and of everything in it. */
    private fun licences() {
        val d = android.app.Dialog(act); d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val col = Ui.vbox(act, 14).apply { background = Ui.bg(p.surface, 16f, act, p.border); Ui.pad(this, act, 24, 24); addView(Ui.text(act, "Licences", 20f, 700, display = true)) }
        val s = android.widget.ScrollView(act); s.addView(Ui.text(act, act.assets.open("licences.txt").use { String(it.readBytes()) }, 13f, 400, p.text2)); col.addView(s, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))
        col.addView(Ui.hbox(act, 12).apply { gravity = android.view.Gravity.END; addView(Ui.button(act, "Close", primary = true) { d.dismiss() }) }, Ui.lp())
        d.setContentView(col, android.view.ViewGroup.LayoutParams(Ui.dp(act, 760), Ui.dp(act, 620))); d.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0)); d.show()
    }
    private fun say(s: String, bad: Boolean = false) = act.runOnUiThread { text.text = s; text.setTextColor(if (bad) p.warnFg else p.muted) }
    private fun look() {
        if (!Updates.published) { say("No public release available."); return }
        say("Checking…"); get.visibility = View.GONE
        Thread { try {
            val r = Updates.latest() ?: run { say("No public release available."); return@Thread }
            if (Updates.newer(r.version, act.versionName())) { found = r; act.runOnUiThread { get.text = "Update to ${r.version}…"; get.visibility = View.VISIBLE }; say("Version ${r.version} is available.") }
            else say("Version ${act.versionName()} is up to date.")
        } catch (e: java.net.UnknownHostException) { say("No internet connection.", true) }
        catch (e: Exception) { Log.w(Local.TAG, "update check", e); say("Update check failed: ${e.message}", true) } }.start()
    }
    private fun ask(r: Updates.Release) = Confirm.ask(act, "Update H30NG to ${r.version}?" + (if (r.size > 0) " (${(r.size + 524288) / 1048576} MB)" else "") +
        (if (r.notes.isNotEmpty()) "\n\n" + r.notes.take(600) else "") + "\n\nThe app restarts after the update. The boot patch and stick firmware are not updated automatically; newer versions are offered here and under Sticks & channels.", "Update") {
        get.visibility = View.GONE; check.visibility = View.GONE; say("Downloading…")
        Thread { try {
            val f = Updates.download(r) { say("Downloading… ${(it * 100).toInt()} %") }
            say("Installing… H30NG will restart."); Updates.install(f) { say(it, true); act.runOnUiThread { check.visibility = View.VISIBLE } }
        } catch (e: Exception) { Log.w(Local.TAG, "update", e); say(e.message ?: e.toString(), true); act.runOnUiThread { check.visibility = View.VISIBLE } } }.start()
    }
}
