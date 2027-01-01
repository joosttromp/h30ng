package org.h30ng.tool

import android.net.Uri
import android.os.PowerManager
import android.util.Log
import android.view.View
import android.widget.LinearLayout
import org.h30ng.root.Main
import org.h30ng.root.Mcu
import java.io.File

/**
 * Firmware of the stick controller, written through Skydroid's own bootloader by the helper h30mcuflash. The H30NG firmware comes
 * with the app; another image for this controller (such as Skydroid's) can be taken from a file. An interrupted write is not
 * dangerous: the controller then waits in its bootloader, and is switched off and on and written again from the start.
 */
object StickFw {
    enum class Phase { IDLE, RUNNING, DONE, FAILED }
    class Image(val file: File, val version: String?) {      // version null = not H30NG's
        val label get() = if (version != null) "H30NG firmware $version" else "Skydroid firmware from the file"
    }
    @Volatile var phase = Phase.IDLE; private set
    @Volatile var message = ""; private set
    @Volatile var fraction = 0f; private set
    /** The last attempt got no answer at all: the page then explains the buttons. */
    @Volatile var noAnswer = false; private set
    @Volatile var last: Image? = null; private set
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    var listener: (() -> Unit)? = null                       // main thread
    private fun set(p: Phase, m: String, f: Float = fraction) { phase = p; message = m; fraction = f; main.post { listener?.invoke() } }

    private fun lines(s: String) = s.lines().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=').trim() }
    private fun check(f: File): Image {
        val r = lines(Local.run(10, Local.bin("h30mcuflash").path, "check", f.path).second)
        check(r["ok"] == "1") { r["text"] ?: "The file cannot be verified" }
        return Image(f, r["image_version"].takeIf { r["image_h30ng"] == "1" })
    }
    /** The firmware that comes with this app. */
    val bundled: Image by lazy {
        val f = File(Local.ctx.filesDir, "h30ng-mcu.bin")
        Local.ctx.assets.open("mcu/h30ng-mcu.bin").use { i -> f.outputStream().use { i.copyTo(it) } }
        check(f)
    }
    fun fromFile(uri: Uri): Image {
        val f = File(Local.ctx.cacheDir, "stick_fw.bin")
        val d = Local.ctx.contentResolver.openInputStream(uri)!!.use { i -> val b = ByteArray(65536); var n = 0; while (n < b.size) { val k = i.read(b, n, b.size - n); if (k < 0) break; n += k }; b.copyOf(n) }
        f.writeBytes(d)
        return check(f)
    }

    fun start(img: Image) {
        if (phase == Phase.RUNNING) return
        last = img; noAnswer = false; set(Phase.RUNNING, "Preparing…", 0f)
        Thread { work(img) }.start()
    }

    private fun work(img: Image) {
        val lock = Local.ctx.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "h30ng:stickfw")
        var gamepad = false; var before: ByteArray? = null
        try {
            lock.acquire(180_000)
            gamepad = Gamepad.running(); if (gamepad) Gamepad.set(false)
            stopOthers()
            if (Switches.writable("mcu") && !Switches.isOn("mcu")) { Switches.set("mcu", true); Thread.sleep(1500) }
            before = Mcu.beforeFlash()                       // settings to a file; null when nothing answers
            Mcu.setFlashing(true)
            var r = write(img, 0)
            if (r["error"] in setOf("noanswer", "broken", "noboot") && Switches.writable("mcu")) {
                Log.w(Local.TAG, "stick firmware: ${r["error"]}, controller off and on")
                set(Phase.RUNNING, "Restarting the stick controller…", 0f)
                Switches.set("mcu", false); Thread.sleep(1500); Switches.set("mcu", true)
                r = write(img, 6)
            }
            Mcu.setFlashing(false)
            if (r["ok"] != "1") {
                noAnswer = r["error"] == "noanswer" || r["error"] == "broken"
                set(Phase.FAILED, r["text"] ?: "Update incomplete"); return
            }
            set(Phase.RUNNING, "Checking…", 1f)
            val i = Mcu.readInfo()
            Local.ctx.getSharedPreferences("h30ng", 0).edit().putBoolean("mcu_ng", i.optBoolean("h30ng_firmware")).apply()
            val kept = if (before != null && img.version != null) Mcu.settingsBody()?.let { it.contentEquals(before) } else null
            set(Phase.DONE, img.label.replaceFirst(" from the file", "") + " runs" + when (kept) {
                true -> ". Settings unchanged."
                false -> ". The settings have changed. The previous settings are available under Backups."
                null -> if (img.version != null) " with Mode 2 and AETR. Verify all sticks and switches." else ". Verify the channel order." })
        } catch (e: Exception) {
            Log.e(Local.TAG, "stick firmware", e); set(Phase.FAILED, e.message ?: e.toString())
        } finally {
            Mcu.setFlashing(false)
            if (gamepad) try { Gamepad.set(true) } catch (e: Exception) { Log.w(Local.TAG, "gamepad back on: $e") }
            if (lock.isHeld) lock.release()
        }
    }

    private fun write(img: Image, wait: Int): Map<String, String> {
        val p = ProcessBuilder(Local.bin("h30mcuflash").path, "flash", "-w", "$wait", img.file.path).redirectErrorStream(true).start()
        val all = LinkedHashMap<String, String>()
        p.inputStream.bufferedReader().forEachLine { l ->
            Log.i(Local.TAG, "stick firmware: $l")
            val k = l.substringBefore('='); val v = l.substringAfter('=', ""); all[k] = v
            when (k) {
                "progress" -> { val (n, m) = v.split('/').map { it.toInt() }; set(Phase.RUNNING, "Writing ${img.label}…", n.toFloat() / m) }
                "stage" -> if (v == "starting") set(Phase.RUNNING, "Starting the new firmware…", 1f)
            }
        }
        p.waitFor()
        return all
    }

    /** Skydroid's own tool keeps asking the controller things, which would end up in the firmware data. */
    private fun stopOthers() = try {
        val am = Local.ctx.getSystemService(android.app.ActivityManager::class.java)
        android.app.ActivityManager::class.java.getMethod("forceStopPackage", String::class.java).invoke(am, "com.skydroid.h30tool")
        Thread.sleep(300)
    } catch (e: Exception) { Log.w(Local.TAG, "h30tool: $e") }
}

/** Buttons and progress in the "Stick controller" card. */
class StickFwRow(private val act: MainActivity, private val done: () -> Unit) {
    private val p = Theme.p
    val view: LinearLayout = Ui.vbox(act, 10)
    private val install: android.widget.TextView = Ui.button(act, "Firmware…", primary = true) { bundled() }
    private val file: android.widget.TextView = Ui.button(act, "From a file…") { act.pickFile("*/*") { u -> bg { val i = StickFw.fromFile(u); act.runOnUiThread { ask(i) } } } }
    private val retry: android.widget.TextView = Ui.button(act, "Try again") { StickFw.last?.let { StickFw.start(it) } }
    private val bar = InstallProgress.Bar(act)
    private val text = Ui.text(act, "", 14f, 400, p.muted)
    private var now: String? = null; private var known = false
    private var shown = StickFw.phase

    init {
        val r = Ui.hbox(act, 10); r.addView(install); r.addView(file); r.addView(retry)
        view.addView(r); view.addView(bar, LinearLayout.LayoutParams(Ui.MATCH, Ui.dp(act, 10))); view.addView(text)
        if (!Local.isSystem) view.visibility = View.GONE
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { StickFw.listener = { show() }; show() }
            override fun onViewDetachedFromWindow(v: View) { StickFw.listener = null }
        })
    }
    /** What runs on the controller: [version] of H30NG's firmware, or null for Skydroid's. */
    fun runs(version: String?) { now = version; known = true; show() }

    private fun show() {
        val ph = StickFw.phase; val busy = ph == StickFw.Phase.RUNNING
        if (ph == StickFw.Phase.DONE && shown == StickFw.Phase.RUNNING) done()
        shown = ph
        install.visibility = if (busy) View.GONE else View.VISIBLE; file.visibility = install.visibility
        retry.visibility = if (ph == StickFw.Phase.FAILED && StickFw.last != null) View.VISIBLE else View.GONE
        bar.visibility = if (busy) View.VISIBLE else View.GONE
        bar.fraction = StickFw.fraction; bar.invalidate()
        val v = try { StickFw.bundled.version } catch (e: Exception) { null }
        install.text = when {
            now == null -> "Install H30NG firmware $v…"
            now == v -> "Reinstall $v…"
            Updates.newer(v ?: "0", now!!) -> "Update to $v…"
            else -> "Downgrade to $v…"
        }
        text.setTextColor(if (ph == StickFw.Phase.FAILED) p.warnFg else p.muted)
        text.text = when (ph) {
            StickFw.Phase.IDLE -> if (known && now == v) "The firmware is up to date." else ""
            StickFw.Phase.RUNNING -> StickFw.message + " Do not switch off the controller."
            StickFw.Phase.DONE -> StickFw.message
            StickFw.Phase.FAILED -> StickFw.message + if (!StickFw.noAnswer) "." else if (Switches.writable("mcu"))
                ".\n\nHold L1, L2, R1, R2 and RTH, tap Try again and keep holding until the progress bar moves. This starts the update mode of the stick controller."
                else ".\n\nSwitch the entire controller off and on, then try again."
        }
    }
    private fun bg(f: () -> Unit) = Thread { try { f() } catch (e: Exception) { act.runOnUiThread { text.text = e.message ?: e.toString(); text.setTextColor(p.warnFg) } } }.start()
    private fun bundled() = bg { val i = StickFw.bundled; act.runOnUiThread { ask(i) } }
    private fun ask(i: StickFw.Image) {
        val q = "Write ${i.label} to the stick controller?\n\nThis takes about 15 seconds. The sticks are disabled during the update. Do not update while a vehicle is in operation. " +
            if (i.version != null) (if (now == null) "Channels are set to Mode 2 and AETR. The calibration is kept. The Skydroid channel layout remains stored for a possible return to its firmware. " else "Settings are kept. ") + "If the update is interrupted, start it again."
            else "The origin of this file cannot be verified. CRSF, telemetry, Lua and calibration require H30NG firmware."
        Confirm.ask(act, q, "Write firmware", danger = i.version == null) { StickFw.start(i) }
    }
}
