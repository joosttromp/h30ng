package org.h30ng.tool

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject

/** Live channels (MCU b1 poll, no beep), controller info + channel map (read on request), calibration, gamepad. */
class SticksPage(act: MainActivity) : Page(act) {
    override val title = "Sticks & channels"
    override val subtitle = "Live channels, calibration and gamepad mode"

    private lateinit var left: StickView
    private lateinit var right: StickView
    private val bars = ArrayList<ChannelBar>()
    private lateinit var monitorNote: TextView
    private lateinit var infoBox: LinearLayout
    private lateinit var gpNow: Toggle
    private lateinit var gpBoot: Toggle
    private lateinit var mapCard: ChannelMapCard
    private lateinit var ngCard: NgChannelCard
    private lateinit var calCard: CalibrationCard
    private lateinit var fwRow: StickFwRow
    private var ngFirmware = false
    private val handler = Handler(Looper.getMainLooper())
    private var polling = false
    private var inFlight = false
    private var gamepadOn = false
    override val occupied get() = this::ngCard.isInitialized && (ngCard.dirty() || mapCard.dirty() || calCard.open)
    override fun changed() = refresh()
    private lateinit var sticksTitle: TextView

    /** Where each stick axis (input 1 left ↔, 2 left ↕, 3 right ↔, 4 right ↕) comes out: channel index, reverse, range. */
    private data class Axis(val ch: Int, val rev: Boolean, val min: Int, val max: Int)
    private var axes: Map<Int, Axis> = mapOf(1 to Axis(3, false, 1000, 2000), 2 to Axis(2, false, 1000, 2000),
        3 to Axis(0, false, 1000, 2000), 4 to Axis(1, false, 1000, 2000))
    private var stickMode: org.h30ng.root.StickMode.Result? = org.h30ng.root.StickMode.Result(2, "AETR")

    private val poll = object : Runnable {
        override fun run() {
            if (!polling) return
            if (!act.visible) { handler.postDelayed(this, 500); return }
            if (!inFlight && !gamepadOn) {
                inFlight = true
                if (ngFirmware && ngCard.wantsControls) RootClient.call("mcu_controls") { r -> inFlight = false; ngCard.showControls(r) }
                else RootClient.call("mcu_channels") { r -> inFlight = false; showChannels(r) }
            }
            handler.postDelayed(this, 66)   // ~15 Hz
        }
    }

    override fun build(): View {
        val p = Theme.p
        val col = Ui.vbox(ctx, 20)

        // Row 1: sticks + channel bars
        val top = Ui.hbox(ctx, 20).apply { gravity = Gravity.TOP }
        val sticks = Ui.card(ctx, gapDp = 12)
        sticksTitle = Ui.h2(ctx, "Sticks · Mode 2")
        sticks.addView(sticksTitle)
        val sr = Ui.hbox(ctx, 24).apply { gravity = Gravity.CENTER }
        left = StickView(ctx, "Throttle / Yaw"); right = StickView(ctx, "Pitch / Roll")
        sr.addView(left, LinearLayout.LayoutParams(Ui.dp(ctx, 170), Ui.dp(ctx, 196)))
        sr.addView(right, LinearLayout.LayoutParams(Ui.dp(ctx, 170), Ui.dp(ctx, 196)))
        sticks.addView(sr, Ui.lp())
        monitorNote = Ui.text(ctx, "Connecting to the stick controller…", 13f, 400, p.muted)
        sticks.addView(monitorNote)
        top.addView(sticks, Ui.lp(Ui.WRAP, Ui.WRAP))

        val chCard = Ui.card(ctx, gapDp = 10)
        chCard.addView(Ui.h2(ctx, "Channels (µs)"))
        val grid = Ui.hbox(ctx, 28).apply { gravity = Gravity.TOP }
        for (c in 0 until 2) {
            val colv = Ui.vbox(ctx, 10)
            for (i in 0 until 8) { val b = ChannelBar(ctx, "CH${c * 8 + i + 1}"); bars.add(b); colv.addView(b, Ui.lp()) }
            grid.addView(colv, Ui.lp(0, Ui.WRAP, 1f))
        }
        chCard.addView(grid, Ui.lp())
        top.addView(chCard, Ui.lp(0, Ui.WRAP, 1f))
        col.addView(top)

        // Row 2: controller info / calibration / gamepad
        val row2 = Ui.hbox(ctx, 20).apply { gravity = Gravity.TOP }
        val info = Ui.card(ctx, gapDp = 8)
        info.addView(Ui.h2(ctx, "Stick controller"))
        infoBox = Ui.vbox(ctx, 0)
        infoBox.addView(Ui.text(ctx, "No data yet. With Skydroid firmware, the stick controller beeps once for each item read.", 14f, 400, p.muted))
        info.addView(infoBox, Ui.lp())
        info.addView(Ui.button(ctx, "Read from stick controller") { readInfo() }, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP))
        fwRow = StickFwRow(act) { RootClient.call("mcu_info") { r -> if (r.has("read_at")) showInfo(r) } }
        info.addView(fwRow.view, Ui.lp())
        row2.addView(info, Ui.lp(0, Ui.WRAP, 1.3f))

        calCard = CalibrationCard(act)
        row2.addView(calCard.view, Ui.lp(0, Ui.WRAP, 1f))

        val gp = Ui.card(ctx, gapDp = 4)
        gp.addView(Ui.h2(ctx, "Sticks as gamepad"))
        gp.addView(Ui.text(ctx, "Makes the sticks available to Android apps as a joystick. The live monitor is paused while active.", 14f, 400, p.muted))
        gpNow = Toggle(ctx); gpBoot = Toggle(ctx)
        gp.addView(switchRow("Now", gpNow) { v -> set("set", v) })
        gp.addView(switchRow("At boot", gpBoot, last = true) { v -> set("setboot", v) })
        row2.addView(gp, Ui.lp(0, Ui.WRAP, 1f))
        col.addView(row2)

        // Row 3: channel map (assignment, range, reverse)
        mapCard = ChannelMapCard(act)
        col.addView(mapCard.view, Ui.lp())
        ngCard = NgChannelCard(act)
        ngCard.view.visibility = View.GONE
        col.addView(ngCard.view, Ui.lp())
        mapCard.onNoReply = { detectNg() }
        ngCard.onSaved = { s -> setLayout(s.getJSONArray("channels")); updateModeRow() }

        polling = true; handler.post(poll)
        // Cached info (the app reads an H30NG controller at start); else, when this unit is known to run H30NG
        // firmware, read it now (no beep on that firmware). Stock firmware is only read on request (it beeps).
        RootClient.call("mcu_info") { r ->
            if (r.optBoolean("ok") && r.has("read_at")) showInfo(r)
            else if (prefs().getBoolean("mcu_ng", false))
                RootClient.call("mcu_info", mapOf("read" to true)) { x -> if (x.optBoolean("ok")) showInfo(x) else detectNg() }
        }
        return col
    }

    private fun prefs() = ctx.getSharedPreferences("h30ng", 0)

    private fun setNg(ng: Boolean) {
        ngFirmware = ng
        prefs().edit().putBoolean("mcu_ng", ng).apply()
        mapCard.view.visibility = if (ng) View.GONE else View.VISIBLE
        ngCard.view.visibility = if (ng) View.VISIBLE else View.GONE
        calCard.setNg(ng)
    }

    /** Try the H30NG settings read; on success switch to the H30NG channel card. */
    private fun detectNg() {
        RootClient.call("mcu_ng_read") { r ->
            if (r.optBoolean("ok")) { setNg(true); ngCard.loaded(r) }
            else if (ngFirmware || prefs().getBoolean("mcu_ng", false)) setNg(false)
        }
    }

    private fun switchRow(label: String, t: Toggle, last: Boolean = false, onChange: (Boolean) -> Unit): View {
        val row = Ui.hbox(ctx, 12)
        row.addView(Ui.text(ctx, label, 15f, 500), Ui.lp(0, Ui.WRAP, 1f))
        t.isEnabled = false; t.onChange = onChange
        row.addView(t); Ui.pad(row, ctx, 0, 10)
        if (!last) row.background = Ui.bottomLine(ctx)
        return row
    }

    private fun set(cmd: String, on: Boolean) {
        RootClient.call(cmd, mapOf("switch" to "gamepad", "on" to on)) { r ->
            if (!r.optBoolean("ok")) Toast.makeText(ctx, r.optString("error"), Toast.LENGTH_LONG).show()
            refresh()
        }
    }

    override fun refresh() {
        RootClient.call("status") { r ->
            val g = r.optJSONObject("gamepad")
            val ok = r.optBoolean("ok") && g?.optBoolean("installed") == true
            gpNow.isEnabled = ok; gpBoot.isEnabled = ok
            gamepadOn = g?.optBoolean("running") == true
            if (ok) { gpNow.set(gamepadOn); gpBoot.set(g!!.optBoolean("boot")) }
            if (!r.optBoolean("ok")) monitorNote.text = "H30NG is not installed as a system app."
            else if (gamepadOn) monitorNote.text = "Monitor paused: gamepad mode is active."
        }
    }

    private fun showChannels(r: JSONObject) {
        if (!r.optBoolean("ok")) { if (monitorNote.text != r.optString("error")) monitorNote.text = r.optString("error"); return }
        val a = r.getJSONArray("ch")
        val v = IntArray(16) { a.getInt(it) }
        for (i in 0 until 16) bars[i].value = v[i]
        if (ngFirmware) ngCard.showLive(v) else mapCard.showLive(v)
        left.set(pos(v, 1), pos(v, 2), axisText(v, 2) + "  " + axisText(v, 1))
        right.set(pos(v, 3), pos(v, 4), axisText(v, 4) + "  " + axisText(v, 3))
        val live = "Live · about 15 updates per second"
        if (monitorNote.text != live) monitorNote.text = live
    }

    /** Follow the channel map: which channel carries each stick axis, and the stick mode it adds up to. */
    private fun setLayout(chs: org.json.JSONArray?) {
        if (chs == null || chs.length() < 4) return
        val a = HashMap<Int, Axis>()
        for (i in 0 until chs.length()) {
            val c = chs.getJSONObject(i); val inp = c.optInt("input")
            if (inp in 1..4 && inp !in a) a[inp] = Axis(i, c.optBoolean("reversed"), c.optInt("min", 1000), c.optInt("max", 2000))
        }
        axes = a
        stickMode = org.h30ng.root.StickMode.detect((0 until 4).map { chs.getJSONObject(it).optInt("input") })
        sticksTitle.text = "Sticks · " + (stickMode?.label ?: "custom channel map")
        left.setName(axisName(2) + " / " + axisName(1)); right.setName(axisName(4) + " / " + axisName(3))
    }

    private fun short(f: Char) = when (f) { 'A' -> "ROL"; 'E' -> "PIT"; 'T' -> "THR"; else -> "YAW" }
    private fun axisName(inp: Int): String {
        val m = stickMode; val ax = axes[inp] ?: return "–"
        return m?.let { org.h30ng.root.StickMode.functionOf(it, inp)?.let { f -> org.h30ng.root.StickMode.FUNCTION[f] } } ?: "CH${ax.ch + 1}"
    }
    private fun axisText(v: IntArray, inp: Int): String {
        val ax = axes[inp] ?: return "–"
        val m = stickMode
        val tag = m?.let { org.h30ng.root.StickMode.functionOf(it, inp)?.let(::short) } ?: "CH${ax.ch + 1}"
        return "$tag ${v[ax.ch]}"
    }
    /** Physical stick position as 1000–2000 (undoing range and reverse), 1500 when the axis is on no channel. */
    private fun pos(v: IntArray, inp: Int): Int {
        val ax = axes[inp] ?: return 1500
        val f = ((v[ax.ch] - ax.min).toFloat() / (ax.max - ax.min).coerceAtLeast(1)).coerceIn(0f, 1f)
        return 1000 + ((if (ax.rev) 1 - f else f) * 1000).toInt()
    }

    private var lastInfo: JSONObject? = null
    private fun updateModeRow() { lastInfo?.let { r -> r.optJSONObject("ng")?.let { _ -> renderInfo(r) } } }

    private fun readInfo() {
        Toast.makeText(ctx, if (ngFirmware) "Reading…" else "Reading… (the stick controller beeps)", Toast.LENGTH_SHORT).show()
        RootClient.call("mcu_info", mapOf("read" to true)) { r ->
            if (!r.optBoolean("ok")) Toast.makeText(ctx, r.optString("error"), Toast.LENGTH_LONG).show() else showInfo(r)
        }
    }

    private fun renderInfo(r: JSONObject) {
        infoBox.removeAllViews()
        infoBox.addView(Ui.kvRow(ctx, "Firmware", r.optString("version", "–")))
        infoBox.addView(Ui.kvRow(ctx, "Serial", r.optString("serial", "–")))
        val mode = if (r.has("ng")) stickMode?.label ?: "custom" else r.optString("stick_mode", "–")
        val ng = r.optJSONObject("ng")
        infoBox.addView(Ui.kvRow(ctx, "Stick mode", mode, last = ng == null))
        if (ng != null) infoBox.addView(Ui.kvRow(ctx, "Output", if (ng.optInt("output") == 1) "Internal Skydroid radio" else "Trainer jack: CRSF", last = true))
    }

    private fun showInfo(r: JSONObject) {
        lastInfo = r
        setNg(r.optBoolean("h30ng_firmware"))
        if (ngFirmware) r.optJSONObject("ng")?.let { setLayout(it.optJSONArray("channels")) } else setLayout(r.optJSONArray("map"))
        renderInfo(r)
        if (r.has("version")) fwRow.runs(if (ngFirmware) "${r.optInt("fw_major")}.${r.optInt("fw_minor")}" else null)
        if (ngFirmware) ngCard.showCached(r.optJSONObject("ng")) else mapCard.showCached(r.optJSONArray("map"))
    }

    override fun onHide() { polling = false; handler.removeCallbacks(poll) }
}

/** One channel: label, bar 1000–2000 µs (centre line at 1500), value. */
class ChannelBar(ctx: Context, label: String) : LinearLayout(ctx) {
    private val bar = Bar(ctx)
    private val v = Ui.text(ctx, "–", 14f, 500)
    var value = 0
        set(x) { if (x == field && v.text.isNotEmpty() && v.text != "–") return; field = x; v.text = "$x"; bar.value = x; bar.invalidate() }   // setText re-lays out the page: only on change

    init {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        addView(Ui.text(ctx, label, 14f, 400, Theme.p.muted), LayoutParams(Ui.dp(ctx, 42), Ui.WRAP))
        addView(bar, LayoutParams(0, Ui.dp(ctx, 10), 1f))
        v.gravity = Gravity.END
        addView(v, LayoutParams(Ui.dp(ctx, 52), Ui.WRAP))
    }

    class Bar(ctx: Context) : View(ctx) {
        var value = 0
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val p = Theme.p; val r = height / 2f
            paint.color = p.surface2; c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
            if (value <= 0) return
            val f = ((value - 1000) / 1000f).coerceIn(0f, 1f)
            paint.color = if (value < 950 || value > 2050) p.warnFg else p.accent
            c.drawRoundRect(0f, 0f, width * f, height.toFloat(), r, r, paint)
            paint.color = p.muted; c.drawRect(width / 2f - 1, 0f, width / 2f + 1, height.toFloat(), paint)
        }
    }
}

/** Square gimbal view with crosshair and a dot; values 1000–2000 µs, up = higher µs. */
class StickView(ctx: Context, private var name: String) : View(ctx) {
    fun setName(n: String) { if (n != name) { name = n; if (!live) label = n; invalidate() } }
    private var x = 1500; private var y = 1500; private var label = name; private var live = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun set(xUs: Int, yUs: Int, text: String) { if (live && x == xUs && y == yUs) return; x = xUs; y = yUs; label = text; live = true; invalidate() }

    override fun onDraw(c: Canvas) {
        val p = Theme.p
        val s = width.toFloat(); val r = Ui.dp(context, 12).toFloat()
        paint.style = Paint.Style.FILL; paint.color = p.surface2
        c.drawRoundRect(0f, 0f, s, s, r, r, paint)
        paint.color = p.border
        c.drawRect(s / 2 - 1, r, s / 2 + 1, s - r, paint); c.drawRect(r, s / 2 - 1, s - r, s / 2 + 1, paint)
        if (live) {
            val fx = ((x - 1000) / 1000f).coerceIn(0f, 1f); val fy = 1 - ((y - 1000) / 1000f).coerceIn(0f, 1f)
            val pad = Ui.dp(context, 14).toFloat()
            paint.color = p.accent
            c.drawCircle(pad + fx * (s - 2 * pad), pad + fy * (s - 2 * pad), Ui.dp(context, 9).toFloat(), paint)
        }
        paint.color = p.muted; paint.textSize = Ui.dp(context, 12).toFloat(); paint.typeface = Theme.font(context, 500)
        paint.textAlign = Paint.Align.CENTER
        c.drawText(if (live) label else name, s / 2, height - Ui.dp(context, 4).toFloat(), paint)
    }
}
