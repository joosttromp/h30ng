package org.h30ng.tool

import android.net.Uri
import android.os.PowerManager
import android.util.Log
import android.view.View
import android.widget.LinearLayout
import java.io.IOException

/** Firmware of the air unit's controller, sent over the radio link. H30NG's own comes with the app, the original one from the user's file. */
object AirFw {
    enum class Phase { IDLE, RUNNING, DONE, FAILED }
    class MaybeArmed : IOException("the flight controller does not report whether it is armed")
    @Volatile var phase = Phase.IDLE; private set
    @Volatile var message = ""; private set
    @Volatile var fraction = 0f; private set
    val busy get() = phase == Phase.RUNNING
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    var listener: (() -> Unit)? = null                       // main thread
    private fun set(p: Phase, m: String, f: Float = fraction) { phase = p; message = m; fraction = f; main.post { listener?.invoke() } }
    val bundled: AirUpdate.Image by lazy { AirUpdate.own(Local.ctx.assets.open("airunit/h30ng-air.bin").use { it.readBytes() }) }
    fun fromFile(uri: Uri): AirUpdate.Image { val b = ByteArray(300_000); var n = 0
        Local.ctx.contentResolver.openInputStream(uri)!!.use { i -> while (n < b.size) { val k = i.read(b, n, b.size - n); if (k < 0) break; n += k } }
        return try { AirUpdate.original(b.copyOf(n)) } catch (e: IllegalArgumentException) { throw IOException(e.message) } }

    /** Before the question on the screen: throws when it must not be, [MaybeArmed] when it can't be told. Background thread. */
    fun ready(now: String?) {
        if (now == AirUpdate.BOOTLOADER) return              // update mode: there is no flight controller output anyway
        val s = SkyRadio.signal(); if ((s.mapNotNull { it.snr }.maxOrNull() ?: -99) < 8) throw IOException("The signal is too weak for an update. Bring the air unit closer")
        when (SkyRadio.airArmed()) { true -> throw IOException("The aircraft is armed"); null -> throw MaybeArmed(); false -> { } }
    }
    fun start(img: AirUpdate.Image) {
        if (busy) return
        set(Phase.RUNNING, "Preparing…", 0f)
        Thread { val lock = Local.ctx.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "h30ng:airfw")
            try { lock.acquire(300_000)
                SkyRadio.exclusive { AirUpdate(SkyRadio.AIR).use { it.write(img) { t, f -> set(Phase.RUNNING, t, f) } } }
                Log.i(Local.TAG, "air unit firmware: ${img.label} runs"); set(Phase.DONE, "${img.label} is installed.")
            } catch (e: AirUpdate.NeedsPowerOff) { set(Phase.DONE, e.message!!)
            } catch (e: Exception) { Log.w(Local.TAG, "air unit firmware: $e"); set(Phase.FAILED, "${e.message ?: e}")
            } finally { if (lock.isHeld) lock.release() } }.start()
    }
}

/** "Air unit firmware" on the Internal radio page. */
class AirFwCard(private val act: MainActivity, private val done: () -> Unit) {
    private val p = Theme.p; val view = Ui.card(act)
    private val here: android.widget.TextView; private val comes: android.widget.TextView
    private val about = Ui.text(act, "The H30NG firmware adds CRSF, a faster failsafe and protection while armed. Settings and pairing are kept.", 14f, 400, p.muted)
    private val install: android.widget.TextView = Ui.button(act, "Install…", primary = true) { bg { val i = AirFw.bundled; ask(i) } }
    private val file: android.widget.TextView = Ui.button(act, "Original from file…") { act.pickFile("*/*") { u -> bg { ask(AirFw.fromFile(u)) } } }
    private val bar = InstallProgress.Bar(act); private val text = Ui.text(act, "", 14f, 400, p.muted); private val mix = Ui.text(act, "", 14f, 400, p.warnFg)
    private val how = Ui.text(act, "Sent over the radio link, about 25 seconds. Requires a good signal; the aircraft must not be armed.", 14f, 400, p.muted)
    private var now: String? = null; private var armed: Boolean? = null; private var local = ""; private var asking = false; private var was = AirFw.phase
    init {
        view.addView(Ui.h2(act, "Air unit firmware")); view.addView(Ui.kvRow(act, "Installed", "–").also { here = it.findViewWithTag("value") }); view.addView(Ui.kvRow(act, "Included in this app", "–", last = true).also { comes = it.findViewWithTag("value") })
        for (x in listOf(about, mix)) view.addView(x); view.addView(Ui.hbox(act, 10).apply { addView(install); addView(file) }); view.addView(bar, LinearLayout.LayoutParams(Ui.MATCH, Ui.dp(act, 10))); view.addView(text); view.addView(how)
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { AirFw.listener = { show() }; show() }
            override fun onViewDetachedFromWindow(v: View) { AirFw.listener = null } })
    }
    /** From the page: what the air unit answers, null = nothing. */
    fun update(version: String?, armed: Boolean?) { if (version != now || armed != this.armed) { now = version; this.armed = armed; show() } }
    private fun number(v: String?) = v?.takeIf { it.startsWith("H30NG ") }?.removePrefix("H30NG ")
    private fun show() {
        val busy = AirFw.busy; val ph = AirFw.phase; if (ph != was) { if (was == AirFw.Phase.RUNNING) done(); was = ph; if (busy) local = "" }
        val mine = try { AirFw.bundled.version } catch (e: Exception) { null }; val own = number(now)
        here.text = when { now == null -> "–"; now == AirUpdate.BOOTLOADER -> "Update mode"; own != null -> now; else -> "Original $now" }; comes.text = mine ?: "–"
        install.text = if (own == null) "Install $mine…" else if (now == mine) "Reinstall ${number(mine)}…" else if (Updates.newer(number(mine) ?: "0", own)) "Update to ${number(mine)}…" else "Downgrade to ${number(mine)}…"
        val can = now != null && !busy && !asking && armed != true; for (b in listOf(install, file)) { b.isEnabled = can; b.alpha = if (can) 1f else 0.4f; b.visibility = if (busy) View.GONE else View.VISIBLE }
        about.visibility = if (own == null && !busy) View.VISIBLE else View.GONE; how.visibility = if (busy) View.GONE else View.VISIBLE; bar.visibility = if (busy) View.VISIBLE else View.GONE; bar.fraction = AirFw.fraction; bar.invalidate()
        // released versions are tested in pairs with the same number; test versions (0.x) are not compared
        val st = try { StickFw.bundled.version } catch (e: Exception) { null }; val differ = own != null && st != null && !own.startsWith("0.") && !st.startsWith("0.") && own != st
        mix.text = if (differ) "The stick firmware of this app is version $st. The two were not tested together. Everything remains available." else ""; mix.visibility = if (differ && !busy) View.VISIBLE else View.GONE
        text.setTextColor(if (busy || local.isNotEmpty() || ph == AirFw.Phase.FAILED || armed == true || now == AirUpdate.BOOTLOADER) p.warnFg else p.muted)
        text.text = when { busy -> (if (AirFw.message.startsWith("Writing")) AirFw.message.removeSuffix("…") + ": ${(AirFw.fraction * 100).toInt()} %." else AirFw.message) + " Do not switch off the controller or the air unit. The flight controller receives no sticks during the update."
            local.isNotEmpty() -> local
            ph == AirFw.Phase.FAILED -> AirFw.message + ". If the update was interrupted, start it again: the air unit waits in its update mode."
            armed == true -> "The aircraft is armed. The firmware is locked until it is disarmed."
            now == AirUpdate.BOOTLOADER -> "The air unit waits for firmware. If one was just written, switch the air unit off and on."
            ph == AirFw.Phase.DONE -> AirFw.message; else -> "" }
        text.visibility = if (text.text.isEmpty()) View.GONE else View.VISIBLE
    }
    private fun bg(f: () -> Unit) { asking = true; local = ""; show(); Thread { val r = try { f(); "" } catch (e: Exception) { Log.w(Local.TAG, "air unit firmware: $e"); "${e.message ?: e}." }; act.runOnUiThread { asking = false; local = r; show() } }.start() }
    /** Background thread. */
    private fun ask(i: AirUpdate.Image) {
        val sure = try { AirFw.ready(now); true } catch (e: AirFw.MaybeArmed) { false }
        val q = "Write ${i.label} to the air unit?\n\n" + (if (sure) "" else "The flight controller does not report whether it is armed. Continue only if the motors are off.\n\n") +
            "This takes about 25 seconds. The flight controller receives no sticks and no telemetry connection meanwhile. Not in flight. Settings and pairing are kept." +
            (if (i.version == null) "\n\nThe original firmware only has the SBUS output and reports a lost link after 2 to 3 seconds." else "") + "\n\nIf the update is interrupted, start it again."
        act.runOnUiThread { Confirm.ask(act, q, if (sure) "Write firmware" else "Motors are off, write", danger = !sure || i.version == null) { AirFw.start(i) } }
    }
}
