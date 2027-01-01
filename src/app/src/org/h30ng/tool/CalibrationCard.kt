package org.h30ng.tool

import android.app.Dialog
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.h30ng.root.Mcu
import org.json.JSONArray
import org.json.JSONObject

/**
 * Stick calibration for the H30NG controller firmware.
 * Before anything is changed the factory calibration is secured (cal_factory.hex on this unit, from the controller's
 * Skydroid calibration page, which itself is never written). Wizard: centre -> range -> try live (d2) -> save (d2+d3,
 * with the usual settings backup) or cancel (d4). Deadbands stay as the firmware has them (stock values).
 */
class CalibrationCard(private val act: MainActivity) {
    private val ctx = act
    private val p = Theme.p
    val view: LinearLayout = Ui.card(ctx, gapDp = 8)
    private val body = Ui.vbox(ctx, 8)
    private val handler = Handler(Looper.getMainLooper())

    companion object {
        val DB = intArrayOf(100, 100, 100, 100, 60, 60, 200, 200, 200, 200)   // firmware deadbands per axis
        /** Same formula as the firmware: raw -> 0..1000 with centre deadband. */
        fun scale(r: Int, hi: Int, mid: Int, lo: Int, db: Int): Int {
            val v = when {
                r > mid + db -> if (hi - mid - db <= 0) 1000 else 500 + (r - mid - db) * 500 / (hi - mid - db)
                r < mid - db -> if (mid - db - lo <= 0) 0 else 500 + (r - mid + db) * 500 / (mid - db - lo)
                else -> 500
            }
            return v.coerceIn(0, 1000)
        }
    }

    init {
        view.addView(Ui.h2(ctx, "Calibration"))
        view.addView(body, Ui.lp())
        setNg(false)
    }

    fun setNg(ng: Boolean) {
        body.removeAllViews()
        if (!ng) {
            body.addView(Ui.pill(ctx, "H30NG stick firmware required", Ui.Kind.WARN), LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP))
            body.addView(Ui.text(ctx, "The Skydroid firmware does not support calibration from the app.", 14f, 400, p.text2))
            return
        }
        body.addView(Ui.text(ctx, "Normally not required. Use after replacing a gimbal, or when a " +
            "stick no longer reaches its end or centre positions.", 14f, 400, p.text2))
        body.addView(Ui.text(ctx, "The factory calibration is stored on this controller and can be restored.", 14f, 400, p.muted))
        val r = Ui.vbox(ctx, 10)      // one under the other: the card is too narrow for both
        r.addView(Ui.button(ctx, "Start calibration") { start() })
        r.addView(Ui.button(ctx, "Restore factory…") { restoreFactory() })
        body.addView(r, Ui.lp())
    }

    private fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_LONG).show()

    private fun restoreFactory() {
        RootClient.call("mcu_cal_factory") { f ->
            if (!f.optBoolean("ok")) return@call toast(f.optString("error"))
            Confirm.ask(act, "Restore the factory calibration of the stick controller?\n\nSource: ${f.optString("source")}.\n" +
                "Channels and other settings remain unchanged. The current settings are backed up first.", "Restore") {
                RootClient.call("mcu_cal_restore_factory") { r ->
                    toast(if (r.optBoolean("ok")) "Factory calibration restored and verified." else "Not restored: ${r.optString("error")}")
                }
            }
        }
    }

    // ---- wizard ----
    private var dlg: Dialog? = null
    val open get() = dlg?.isShowing == true
    private var settings: JSONObject? = null      // controller settings at the start (saved state)
    private var oldCal: JSONObject? = null
    private var raw = IntArray(10)
    private var polling = false
    private var inFlight = false
    private var onRaw: (() -> Unit)? = null
    private var tried = false

    private val poll = object : Runnable {
        override fun run() {
            if (!polling) return
            if (!inFlight) {
                inFlight = true
                RootClient.call("mcu_raw_adc") { r ->
                    inFlight = false
                    r.optJSONArray("raw")?.let { a -> for (k in 0 until 10) raw[k] = a.getInt(k); onRaw?.invoke() }
                }
            }
            handler.postDelayed(this, 100)
        }
    }

    private fun start() {
        RootClient.call("mcu_cal_factory") { f ->
            if (!f.optBoolean("ok")) return@call toast("Calibration not started: the factory calibration could not be saved (${f.optString("error")}).")
            RootClient.call("mcu_ng_read") { r ->
                if (!r.optBoolean("ok")) return@call toast(r.optString("error"))
                if (r.optJSONObject("info")?.optBoolean("unsaved") == true)
                    return@call toast("The stick controller has unsaved channel changes. Save or undo them in the channel card first.")
                settings = r.getJSONObject("settings"); oldCal = settings!!.getJSONObject("cal")
                tried = false
                openDialog(if (f.optBoolean("created")) "Factory calibration saved on this controller (${f.optString("source")})." else null)
            }
        }
    }

    private fun openDialog(note: String?) {
        val d = Dialog(act); d.requestWindowFeature(Window.FEATURE_NO_TITLE); d.setCancelable(false)
        val col = Ui.vbox(act, 10).apply { background = Ui.bg(p.surface, 16f, act, p.border); Ui.pad(this, act, 24, 20) }
        d.setContentView(col, ViewGroup.LayoutParams(Ui.dp(act, 900), Ui.WRAP))
        d.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
        d.setOnDismissListener { polling = false; onRaw = null; handler.removeCallbacks(poll) }
        dlg = d
        polling = true; handler.post(poll)
        stepCentre(col, note)
        d.show()
    }

    private fun cancel() {
        if (tried) RootClient.call("mcu_ng_revert") { r -> if (!r.optBoolean("ok")) toast("Previous calibration not restored: ${r.optString("error")}") }
        dlg?.dismiss()
    }

    private fun header(col: LinearLayout, step: String, text: String) {
        col.removeAllViews()
        col.addView(Ui.text(act, "Calibration · $step", 18f, 700))
        col.addView(Ui.text(act, text, 14f, 400, p.text2))
    }

    private fun rowsBox(col: LinearLayout): Array<TextView> {
        val out = Array(10) { Ui.text(act, "", 14f, 400) }
        val box = Ui.vbox(act, 0)
        for (k in 0 until 10) {
            val r = Ui.hbox(act, 10).apply { gravity = Gravity.CENTER_VERTICAL; Ui.pad(this, act, 0, 3); if (k < 9) background = Ui.bottomLine(act) }
            r.addView(Ui.text(act, Mcu.CAL_AXES[k], 14f, 600), LinearLayout.LayoutParams(Ui.dp(act, 170), Ui.WRAP))
            r.addView(out[k], Ui.lp(0, Ui.WRAP, 1f))
            box.addView(r, Ui.lp())
        }
        col.addView(box, Ui.lp())
        return out
    }

    private fun buttons(col: LinearLayout, vararg b: TextView) {
        val r = Ui.hbox(act, 12).apply { gravity = Gravity.END }
        for (x in b) r.addView(x)
        col.addView(r, Ui.lp())
    }

    private val centre = IntArray(10)

    private fun stepCentre(col: LinearLayout, note: String?) {
        header(col, "1 of 3: centre", "Release all sticks so they return to centre. Knob positions are ignored. " +
            "Then tap \"Record centre\" (about one second).")
        note?.let { col.addView(Ui.text(act, it, 14f, 500, p.accent)) }
        val t = rowsBox(col)
        val oc = oldCal!!
        onRaw = { for (k in 0 until 10) t[k].text = if (k in Mcu.CAL_KNOBS) "${raw[k]} (knob: centre = middle of its range)"
                                                    else "${raw[k]}   (now stored: ${oc.getJSONArray("mid").getInt(k)})" }
        val rec = Ui.button(act, "Record centre", primary = true) {}
        rec.setOnClickListener {
            rec.isEnabled = false; rec.text = "Recording…"
            val sum = LongArray(10); var n = 0
            onRaw = { for (k in 0 until 10) sum[k] += raw[k].toLong(); n++
                if (n >= 10) { for (k in 0 until 10) centre[k] = (sum[k] / n).toInt(); stepRange(col) } }
        }
        buttons(col, Ui.button(act, "Cancel") { cancel() }, rec)
    }

    private val lo = IntArray(10); private val hi = IntArray(10)

    private fun moved(k: Int) = hi[k] - lo[k] >= 1200 && (k in Mcu.CAL_KNOBS || (lo[k] < centre[k] - 400 && hi[k] > centre[k] + 400))

    private fun stepRange(col: LinearLayout) {
        for (k in 0 until 10) { lo[k] = raw[k]; hi[k] = raw[k] }
        header(col, "2 of 3: range", "Move every stick, small stick and knob slowly through its full range several times, including the corners. " +
            "Controls that are not moved keep their current calibration.")
        val t = rowsBox(col)
        val next = Ui.button(act, "Next", primary = true) { stepTry(col) }
        next.isEnabled = false; next.alpha = 0.4f
        onRaw = {
            var any = false
            for (k in 0 until 10) {
                lo[k] = minOf(lo[k], raw[k]); hi[k] = maxOf(hi[k], raw[k])
                val m = moved(k); any = any || m
                t[k].text = "now ${raw[k]}   range ${lo[k]}–${hi[k]}   " + if (m) "✓" else "No movement detected, calibration unchanged"
                t[k].setTextColor(if (m) p.accent else p.text)
            }
            next.isEnabled = any; next.alpha = if (any) 1f else 0.4f
        }
        buttons(col, Ui.button(act, "Cancel") { cancel() }, next)
    }

    /** New calibration: measured ends pulled in by 2 % (so full deflection reliably reaches the end), unmoved axes unchanged. */
    private fun newCal(): JSONObject {
        val oc = oldCal!!
        val h = JSONArray(); val m = JSONArray(); val l = JSONArray()
        for (k in 0 until 10) {
            if (!moved(k)) { h.put(oc.getJSONArray("hi").getInt(k)); m.put(oc.getJSONArray("mid").getInt(k)); l.put(oc.getJSONArray("lo").getInt(k)); continue }
            val mid = if (k in Mcu.CAL_KNOBS) (lo[k] + hi[k]) / 2 else centre[k]
            h.put((hi[k] - (hi[k] - mid) * 2 / 100).coerceAtMost(4095)); m.put(mid); l.put(lo[k] + (mid - lo[k]) * 2 / 100)
        }
        return JSONObject().put("hi", h).put("mid", m).put("lo", l)
    }

    private fun stepTry(col: LinearLayout) {
        val nc = newCal()
        val bad = (0 until 10).filter { k -> !(nc.getJSONArray("lo").getInt(k) < nc.getJSONArray("mid").getInt(k) &&
                nc.getJSONArray("mid").getInt(k) < nc.getJSONArray("hi").getInt(k)) }
        header(col, "3 of 3: verify", "The new calibration is now active on the stick controller (not saved yet) and applies to the channels and the " +
            "trainer jack output. Move the controls and verify that they reach 0 and 100 % and return to 50 %.")
        if (bad.isNotEmpty()) {
            col.addView(Ui.text(act, "Invalid calibration for: ${bad.joinToString { Mcu.CAL_AXES[it] }} (centre outside the range). Repeat the measurement.", 14f, 600, p.warnFg))
            buttons(col, Ui.button(act, "Cancel") { cancel() }, Ui.button(act, "Back to centre") { stepCentre(col, null) })
            return
        }
        val s = JSONObject(settings!!.toString()).put("cal", nc)
        val t = rowsBox(col)
        val oc = oldCal!!
        fun arr(c: JSONObject, n: String, k: Int) = c.getJSONArray(n).getInt(k)
        onRaw = {
            for (k in 0 until 10) {
                val pct = scale(raw[k], arr(nc, "hi", k), arr(nc, "mid", k), arr(nc, "lo", k), DB[k]) / 10
                t[k].text = "$pct %   (lo/centre/hi ${arr(oc, "lo", k)}/${arr(oc, "mid", k)}/${arr(oc, "hi", k)} → " +
                    "${arr(nc, "lo", k)}/${arr(nc, "mid", k)}/${arr(nc, "hi", k)})"
                t[k].setTextColor(if (moved(k)) p.accent else p.text)
            }
        }
        RootClient.call("mcu_ng_try", mapOf("settings" to s)) { r ->
            if (r.optBoolean("ok")) tried = true else toast("Calibration not applied: ${r.optString("error")}")
        }
        val save = Ui.button(act, "Save to stick controller", primary = true) {
            Confirm.ask(act, "Save the new calibration to the stick controller?\n\nThe factory calibration remains stored and can be restored at any time.", "Save") {
                RootClient.call("mcu_ng_write", mapOf("settings" to s)) { r ->
                    if (r.optBoolean("ok")) { tried = false; dlg?.dismiss(); toast("Calibration saved and verified.") }
                    else toast("Not saved: ${r.optString("error")}")
                }
            }
        }
        buttons(col, Ui.button(act, "Cancel (restore previous calibration)") { cancel() }, Ui.button(act, "Redo") {
            if (tried) RootClient.call("mcu_ng_revert") { }
            tried = false; stepCentre(col, null)
        }, save)
    }
}
