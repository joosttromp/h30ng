package org.h30ng.tool

import android.app.Activity
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.Toast
import java.io.File

/**
 * The game Velocidrone. By default it draws with Vulkan, which hangs the graphics chip of the H30 (Adreno 512, driver of 2020);
 * with Unity's own start option for OpenGL ES it works. The sticks (as gamepad) and the speaker are on while the game is in front.
 */
object Velocidrone {
    const val PKG = "com.velocidrone.velocidrone"
    private val UI = ComponentName(PKG, "com.unity3d.player.UnityPlayerActivity")
    private val prefs get() = Local.ctx.getSharedPreferences("h30ng", 0)
    private fun am() = Local.ctx.getSystemService(ActivityManager::class.java)

    fun version(): String? = try { Local.ctx.packageManager.getPackageInfo(PKG, 0).versionName ?: "" } catch (e: Exception) { null }
    var sticks: Boolean get() = prefs.getBoolean("velo_sticks", true); set(v) = prefs.edit().putBoolean("velo_sticks", v).apply()
    var speaker: Boolean get() = prefs.getBoolean("velo_speaker", true); set(v) = prefs.edit().putBoolean("velo_speaker", v).apply()
    fun speakerSupported() = Switches.writable("speaker")

    fun pid(): Int? = am().runningAppProcesses?.firstOrNull { it.processName == PKG }?.pid
    @Suppress("DEPRECATION") fun inFront() = am().getRunningTasks(1).firstOrNull()?.topActivity?.packageName == PKG

    /** Started by us (with OpenGL) in this start of the controller? */
    private fun ours(p: Int?) = p != null && prefs.getString("velo_run", "") == "$p ${Slots.bootId()}"
    fun started(p: Int) = prefs.edit().putString("velo_run", "$p ${Slots.bootId()}").apply()

    /** Not on the main thread. A game started with its own icon is closed first: it would stay on Vulkan. */
    @Synchronized fun start() {
        val c = Local.ctx; check(version() != null) { "Velocidrone is not installed" }
        val p = pid(); val running = ours(p)
        if (p != null && !running) { ActivityManager::class.java.getMethod("forceStopPackage", String::class.java).invoke(am(), PKG); Thread.sleep(700) }
        c.startForegroundService(Intent(c, GameService::class.java).putExtra("new", !running))
        c.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(UI).putExtra("unity", "-force-gles").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Log.i(Local.TAG, "velocidrone ${if (running) "to the front" else "started with OpenGL"}")
    }

    // ---- what we switched on, to switch off again. Kept with the boot id: a restart of the controller sets everything itself ----
    private fun mine() = prefs.getString("velo_on", "")!!.split(" ").let { if (it.first() == Slots.bootId()) it.drop(1) else emptyList() }
    private fun mine(l: List<String>) = prefs.edit().putString("velo_on", if (l.isEmpty()) "" else (listOf(Slots.bootId()) + l).joinToString(" ")).commit()
    /** Returns what went wrong, or null. The game starts anyway. */
    @Synchronized fun enter(): String? {
        var err: String? = null
        if (sticks && !Gamepad.running()) try {
            check(StickFw.phase != StickFw.Phase.RUNNING) { "the stick firmware is being updated" }
            Gamepad.set(true); mine(mine() + "gamepad")
        } catch (e: Exception) { err = "Sticks as gamepad: ${e.message}" }
        if (speaker && speakerSupported() && !Switches.isOn("speaker")) try { Switches.set("speaker", true); mine(mine() + "speaker") } catch (e: Exception) { err = "Speaker: ${e.message}" }
        err?.let { Log.w(Local.TAG, "velocidrone: $it") }
        return err
    }
    @Synchronized fun leave() {
        val m = mine()
        if ("gamepad" in m) try { if (Gamepad.running()) Gamepad.set(false) } catch (e: Exception) { Log.w(Local.TAG, "velocidrone: $e") }
        if ("speaker" in m) try { if (speakerSupported()) Switches.set("speaker", false) } catch (e: Exception) { Log.w(Local.TAG, "velocidrone: $e") }
        mine(emptyList())
    }

    fun pinned() = try { Local.ctx.getSystemService(ShortcutManager::class.java).pinnedShortcuts.any { it.id == "velocidrone" && it.isEnabled } } catch (e: Exception) { false }
    /** Android asks where to put it. */
    fun pin(act: Activity) {
        val sm = act.getSystemService(ShortcutManager::class.java)
        check(sm.isRequestPinShortcutSupported) { "This home screen does not support shortcuts" }
        val d = act.packageManager.getApplicationIcon(PKG); val b = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888); d.setBounds(0, 0, 192, 192); d.draw(Canvas(b))
        sm.requestPinShortcut(ShortcutInfo.Builder(act, "velocidrone").setShortLabel("Velocidrone").setIcon(Icon.createWithBitmap(b))
            .setIntent(Intent(Intent.ACTION_VIEW, null, act, GameStart::class.java)).build(), null)
    }
}

/** The shortcut on the home screen. */
class GameStart : Activity() {
    override fun onCreate(b: Bundle?) { super.onCreate(b); Local.init(applicationContext)
        Thread { try { Velocidrone.start() } catch (e: Exception) { toast(e.message ?: "$e") } }.start()
        finish() }
    companion object { fun toast(s: String) { Handler(Looper.getMainLooper()).post { Toast.makeText(Local.ctx, s, Toast.LENGTH_LONG).show() } } }
}

/** Runs as long as the game does. In front: sticks and speaker as set on the card; 10 seconds out of sight or closed: as before. */
class GameService : Service() {
    @Volatile private var thread: Thread? = null
    override fun onBind(i: Intent?) = null
    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        Local.init(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("game", "Velocidrone", NotificationManager.IMPORTANCE_LOW))
        startForeground(NOTE, Notification.Builder(this, "game").setSmallIcon(R.drawable.ic_sticks).setContentTitle("Velocidrone").setContentText("Started by H30NG").build())
        val fresh = i?.getBooleanExtra("new", false) == true
        if (thread?.isAlive != true) thread = Thread { watch(fresh) }.also { it.start() }
        return START_STICKY
    }
    private fun watch(fresh: Boolean) {
        val t0 = SystemClock.elapsedRealtime(); var seen = t0; var known = !fresh; var active = false
        try { while (true) {
            val now = SystemClock.elapsedRealtime(); val p = Velocidrone.pid()
            if (p != null && !known) { known = true; Velocidrone.started(p) }
            if (p == null && (known || now - t0 > 20_000)) break
            if (now - t0 < 5000 || Velocidrone.inFront()) { seen = now; if (!active) { active = true; Velocidrone.enter()?.let { GameStart.toast(it) } } }
            else if (active && now - seen > 10_000) { active = false; Velocidrone.leave() }
            Thread.sleep(2000)
        } } catch (e: InterruptedException) { return }
        Velocidrone.leave(); Log.i(Local.TAG, "velocidrone closed"); stopSelf()
    }
    override fun onDestroy() { thread?.interrupt(); super.onDestroy() }
    private companion object { const val NOTE = 47 }
}

/**
 * Low-latency sound. Skydroid's settings offer a "raw" output without a route to the speaker; games that use it are silent and keep a
 * processor core busy. The boot patch (1.15+, h30ng_sound.sh) takes that output out, so that games use the normal fast one.
 */
object GameSound {
    private val F = File("/vendor/etc/audio/audio_policy_configuration.xml")
    fun supported() = BootConf.writable() && BootInstall.has("gamesound")
    fun wanted() = BootConf.on("gamesound") == true
    /** What the file says now; the sound service read it at the start. */
    fun active() = try { "mixPort name=\"raw\"" !in F.readText() } catch (e: Exception) { false }
    /** The boot patch only changes the file it knows (all versions so far have the same one). */
    fun fits() = try { java.security.MessageDigest.getInstance("SHA-256").digest(F.readBytes()).joinToString("") { "%02x".format(it) } in FILES } catch (e: Exception) { false }
    private val FILES = setOf("7ea099c4a9efda81b8122eb60cbbdc75690239d077fc1e9a6169a80406c3a298", "624e200525a1ee916c354fd8b7d3637ecce80dfaf5cba0116d1a591416fe348e")   // original, changed
    fun set(on: Boolean) { BootConf.set("gamesound", if (on) "on" else null); check(InitService.run("h30ng_sound", 8000)) { "The boot service did not answer" } }
}

class VelocidroneCard(act: MainActivity) : WorkCard(act, null) {
    private val state = Ui.text(act, "", 14f, 400, Theme.p.text2)
    private val sticks = ToggleRow(act, "Sticks as gamepad when starting", "") { on -> Velocidrone.sticks = on }
    private val speaker = ToggleRow(act, "Speaker on when starting", "") { on -> Velocidrone.speaker = on }
    private val sound = ToggleRow(act, "Low-latency sound fix", "") { on -> bg { GameSound.set(on) } }
    private val start = Ui.button(act, "Start", primary = true) { bg { Velocidrone.start() } }
    private val pin = Ui.button(act, "Add to home screen") { try { Velocidrone.pin(act) } catch (e: Exception) { Toast.makeText(act, e.message ?: "$e", Toast.LENGTH_LONG).show() } }
    private val store = Ui.button(act, "Open Play Store") { try { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${Velocidrone.PKG}"))) }
        catch (e: Exception) { Toast.makeText(act, "The Play Store is not installed.", Toast.LENGTH_LONG).show() } }
    init {
        view.addView(Ui.hbox(act, 12).apply { gravity = Gravity.CENTER_VERTICAL; addView(Ui.h2(act, "Velocidrone"), Ui.lp(0, Ui.WRAP, 1f)); addView(state) })
        view.addView(Ui.text(act, "Starts the game with OpenGL.", 14f, 400, Theme.p.text2))
        sticks.sub.visibility = View.GONE
        for (r in listOf(sticks, speaker, sound)) view.addView(r.view)
        view.addView(Ui.hbox(act, 10).apply { addView(start); addView(pin); addView(store) })
        refresh()
    }
    override fun refresh() {
        val v = Velocidrone.version(); val there = v != null
        state.text = if (there) "Installed · $v" else "Not installed"
        sticks.toggle.isEnabled = Local.isSystem; sticks.toggle.set(Velocidrone.sticks)
        val sp = Velocidrone.speakerSupported(); speaker.toggle.isEnabled = sp; speaker.toggle.set(sp && Velocidrone.speaker)
        speaker.sub.text = "H30NG boot patch required"; speaker.sub.visibility = if (sp) View.GONE else View.VISIBLE
        val fits = GameSound.fits(); val ok = GameSound.supported() && fits; val want = ok && GameSound.wanted(); val now = GameSound.active()
        sound.toggle.isEnabled = ok; sound.toggle.set(want)
        sound.sub.text = when { !fits -> "Not available for this Android version"; !ok -> "H30NG boot patch 1.15 required"; want && !now -> "For all games. Active after a restart"; want -> "For all games. Active"
            now -> "Off after a restart"; else -> "For all games. Requires a restart" }
        for (r in listOf(sticks, speaker)) r.view.visibility = if (there) View.VISIBLE else View.GONE
        start.visibility = if (there) View.VISIBLE else View.GONE; store.visibility = if (there) View.GONE else View.VISIBLE
        pin.visibility = if (there && !Velocidrone.pinned()) View.VISIBLE else View.GONE
    }
}
