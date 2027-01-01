package org.h30ng.tool

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** What the API does with the screen: show where something changed, ask, and tell what is shown. */
object ApiUi {
    private val main = Handler(Looper.getMainLooper())

    /** Runs on the main thread and waits for the result. */
    fun <T> onMain(f: () -> T): T {
        var r: T? = null; var e: Exception? = null; val l = CountDownLatch(1)
        main.post { try { r = f() } catch (x: Exception) { e = x } finally { l.countDown() } }
        check(l.await(10, TimeUnit.SECONDS)) { "the app does not respond" }
        e?.let { throw it }; @Suppress("UNCHECKED_CAST") return r as T
    }

    /** Before the change: its page and card, so that it can be followed. Does not take the screen from another app. */
    fun reveal(fn: ApiFunctions.Change) { val p = fn.page ?: return; onMain { MainActivity.now?.reveal(p, fn.card) } }
    /** After it: the values on the screen, whatever page is open. */
    fun changed(fn: ApiFunctions.Change, opened: Boolean) = main.post {
        val a = MainActivity.now ?: return@post
        try { a.pageChanged(null); if (opened && fn.page != null && a.pageKey == fn.page) a.reveal(fn.page, fn.card) } catch (e: Exception) { android.util.Log.w(Local.TAG, "api: screen", e) }
    }

    fun wake() { @Suppress("DEPRECATION")
        Local.ctx.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "h30ng:api").acquire(3000) }
    /** The app in front, started if necessary. */
    fun front(seconds: Int = 10): MainActivity {
        MainActivity.now?.let { if (it.visible) return it }
        wake(); val end = System.currentTimeMillis() + seconds * 1000
        Local.ctx.startActivity(Intent(Local.ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        while (System.currentTimeMillis() < end) { Thread.sleep(200); MainActivity.now?.let { if (it.visible) { Thread.sleep(300); return it } } }
        throw IllegalStateException("H30NG could not be opened on the screen. The controller is probably locked")
    }

    /** The question on the screen, for at most 60 seconds. */
    fun ask(question: String, yes: String, danger: Boolean): Boolean {
        val a = front(60); val answer = AtomicInteger(0); val l = CountDownLatch(1)
        fun set(v: Int) { answer.compareAndSet(0, v); l.countDown() }
        onMain { Confirm.ask(a, question, yes, danger, seconds = 60, onNo = { set(2) }, onClose = { set(2) }) { set(1) } }
        l.await(65, TimeUnit.SECONDS); set(2)                                    // a tap that comes later does nothing
        return answer.get() == 1
    }

    /** Everything the open page shows, card by card. The aircraft's position is left out. */
    fun view(): JSONObject = onMain {
        val a = MainActivity.now ?: throw Api.Fail(503, "H30NG is not open on the screen")
        val cards = JSONArray(); val loose = JSONArray()
        val hide = setOf("Latitude", "Longitude")
        fun walk(v: View, to: JSONArray) {
            if (v.visibility != View.VISIBLE) return
            if (v is Ui.CardBox) { val t = JSONArray(); for (i in 0 until v.childCount) walk(v.getChildAt(i), t); cards.put(card(a, v, t)); return }
            if (v is Toggle) { to.put(JSONObject().put("switch", v.contentDescription).put("on", v.checked).put("enabled", v.isEnabled)); return }
            if (v is android.widget.SeekBar) { to.put(JSONObject().put("slider", v.contentDescription).put("position", v.progress).put("of", v.max)); return }
            if (v is TextView) { val s = v.text.toString(); if (s.isNotEmpty()) {
                val prev = (0 until to.length()).lastOrNull()?.let { to.opt(it) as? String }
                to.put(if (prev in hide && s != "–") "(not available through the API)" else if (v.isClickable) JSONObject().put("button", s).put("enabled", v.isEnabled).apply { if (chosen(v)) put("selected", true) } else s) }; return }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), to)
        }
        walk(a.body, loose)
        JSONObject().put("page", a.pageKey).put("in_front", a.visible).put("text", loose).put("cards", cards)
    }
    private fun chosen(v: TextView) = v.currentTextColor == Theme.p.onAccent
    private fun card(a: MainActivity, v: View, t: JSONArray): JSONObject {
        val s = IntArray(2); val b = IntArray(2); v.getLocationOnScreen(s); a.body.getLocationOnScreen(b)
        return JSONObject().put("content", t).put("fully_visible", a.visible && s[1] >= b[1] && s[1] + v.height <= b[1] + a.body.height)
    }

    /** Only of this app: another app in front can show private data. */
    fun screenshot(): ByteArray {
        val a = MainActivity.now; if (a?.visible != true) throw Api.Fail(503, "H30NG is not in front on the screen. POST ${Api.ROOT}/ui/page opens it")
        if (a.pageKey == "telemetry" && Telemetry.now().let { t -> val v = Telemetry.data.values(t); v.lat != null || Telemetry.flight.view(v, t).lat != null }) throw Api.Fail(503, "Not available: the Telemetry page shows the position of the aircraft")
        val p = ProcessBuilder("screencap", "-p").start(); val d = p.inputStream.use { it.readBytes() }
        if (p.waitFor() != 0 || d.size < 100) throw IllegalStateException("the screen could not be read"); return d
    }
}

/** Network page. */
class ApiCard(act: MainActivity) : WorkCard(act, "API") {
    private val seg = Ui.hbox(act, 8); private var shown: Api.Mode? = null
    private val note = Ui.text(act, "", 13f, 400, Theme.p.muted)
    private val show = ToggleRow(act, "Show changes on screen", "Opens the page and card of each change") { v -> Api.showChanges = v }
    private val skip: ToggleRow = ToggleRow(act, "Skip confirmations", "") { v -> if (!v) { Api.skip = false; refresh() } else { back()
        Confirm.ask(act, "Skip confirmations?\n\nFor tests on the bench. Everyone with the key can then pair, restart, update H30NG and give access to this controller without a tap on this screen. Not in flight.\n\nOff again after a restart.", "Skip confirmations", danger = true) { Api.skip = true; refresh() } } }
    private fun back() { skip.toggle.set(false) }
    private val last = Ui.kvRow(act, "Last request", "–", last = true)
    private val buttons = Ui.hbox(act, 10).apply { addView(Ui.button(act, "Show key…") { key() }); addView(Ui.button(act, "Renew key…") {
        Confirm.ask(act, "Renew the key?\n\nThe present key no longer works. Computers and scripts need the new one.", "Renew", danger = true) { Api.newKey(); key() } }) }
    init { view.addView(Ui.text(act, "Operate H30NG from a computer or script", 14f, 400, Theme.p.muted)); view.addView(seg, Ui.lp()); view.addView(note)
        view.addView(show.view); view.addView(skip.view); view.addView(last); view.addView(buttons); refresh() }

    private fun choose(m: Api.Mode) { if (m != Api.Mode.NETWORK) set(m) else
        Confirm.ask(act, "Allow the API over the network?\n\nEveryone with the key can operate this controller over Wi-Fi, Ethernet and VPN. The connection is not encrypted: use a VPN on networks you do not trust. The mobile network and the radio link are excluded.", "Allow") { set(m) } }
    private fun set(m: Api.Mode) = bg { Api.mode = m; Thread.sleep(400) }

    override fun refresh() {
        val m = Api.mode; val p = Theme.p
        if (m != shown) { shown = m; seg.removeAllViews()
            for (x in Api.Mode.values()) seg.addView(Ui.button(act, x.label, primary = x == m) { if (x != Api.mode) choose(x) }.apply { Ui.pad(this, act, 4, 0) }, Ui.lp(0, Ui.WRAP, 1f)) }
        val on = m != Api.Mode.OFF
        for (v in listOf(show.view, skip.view, last, buttons)) v.visibility = if (on) View.VISIBLE else View.GONE
        show.toggle.isEnabled = on; show.toggle.set(Api.showChanges); skip.toggle.isEnabled = on; skip.toggle.set(Api.skip)
        skip.sub.text = if (Api.skip) "On until a restart. Requests are carried out without a tap on this screen" else "Off. Pairing, access, updates and restart require a tap on this screen"
        skip.sub.setTextColor(if (Api.skip) p.warnFg else p.muted)
        last.findViewWithTag<TextView>("value").text = Api.last.ifEmpty { "none" }
        note.text = when { !on -> "Off"; Api.error.isNotEmpty() -> Api.error
            else -> "USB: adb forward tcp:${Api.PORT} tcp:${Api.PORT}, then http://127.0.0.1:${Api.PORT}${Api.ROOT}" + if (m != Api.Mode.NETWORK) "" else
                Api.addresses().let { l -> if (l.isEmpty()) "\nNetwork: not connected" else l.joinToString("") { "\nNetwork: http://$it:${Api.PORT}${Api.ROOT}" } } }
    }

    /** Not in screenshots and recordings. */
    private fun key() {
        val p = Theme.p; val d = android.app.Dialog(act); d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val col = Ui.vbox(act, 14).apply { background = Ui.bg(p.surface, 16f, act, p.border); Ui.pad(this, act, 24, 24) }
        col.addView(Ui.text(act, "API key", 20f, 700, display = true)); col.addView(Ui.text(act, "Send it with every request: Authorization: Bearer <key>", 14f, 400, p.muted))
        col.addView(Ui.text(act, Api.key(), 20f, 600).apply { typeface = android.graphics.Typeface.MONOSPACE; setTextIsSelectable(true); contentDescription = "API key" })
        col.addView(Ui.hbox(act, 12).apply { gravity = android.view.Gravity.END; addView(Ui.button(act, "Close", primary = true) { d.dismiss() }) }, Ui.lp())
        d.setContentView(col, ViewGroup.LayoutParams(Ui.dp(act, 620), Ui.WRAP)); d.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
        d.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE); d.show()
    }
}
