package org.h30ng.tool

import android.app.Dialog
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/**
 * Channels for the H30NG controller firmware (settings record): per output channel the control, min/max in 1 µs
 * (885–2115, linear), reverse, and the fixed value of an unassigned channel; multi-position buttons; key-click options.
 * Edits stay in the app until "Save to stick controller": backup of the current settings to a file, send (d2), save (d3),
 * read back and compare. Reading costs no beep on this firmware.
 */
class NgChannelCard(private val act: MainActivity) {
    private val ctx = act
    private val p = Theme.p
    val view: LinearLayout = Ui.card(ctx, gapDp = 10)
    private val status = Ui.text(ctx, "No data yet.", 14f, 400, p.muted)
    private val rows = Ui.vbox(ctx, 0)
    private val opts = Ui.vbox(ctx, 0)
    private val saveBtn: TextView
    private val undoBtn: TextView
    private var saved: JSONObject? = null
    private var edit: JSONObject? = null
    private val live = arrayOfNulls<TextView>(16)
    private val rangeRow = Ui.hbox(ctx, 10).apply { gravity = Gravity.CENTER_VERTICAL }
    private val modeRow = Ui.hbox(ctx, 10).apply { gravity = Gravity.CENTER_VERTICAL }
    private val orderRow = Ui.hbox(ctx, 10).apply { gravity = Gravity.CENTER_VERTICAL }
    /** Called with the settings as saved on the controller whenever they are (re)read or saved. */
    var onSaved: ((JSONObject) -> Unit)? = null

    companion object {
        const val MULTIPOS = 23
        val CONTROLS = ChannelMapCard.CONTROLS.filter { it.first !in setOf(7, 11, 12, 19, 22) } + (MULTIPOS to "Buttons (multi-position)")
        val NOT_DETECTABLE = ChannelMapCard.NOT_DETECTABLE + MULTIPOS
        fun controlName(id: Int) = CONTROLS.firstOrNull { it.first == id }?.second ?: ChannelMapCard.controlName(id)
        val PRESETS = listOf("885–2115" to (885 to 2115), "988–2012" to (988 to 2012), "1000–2000" to (1000 to 2000), "1050–1950" to (1050 to 1950))
        /** ArduPilot 6-position band centres used by the firmware for position 1..n */
        fun posUs(k: Int) = 1165 + 130 * k
    }

    init {
        val head = Ui.hbox(ctx, 12).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(Ui.h2(ctx, "Channels (H30NG firmware)").apply { setPadding(0, 0, 0, 0) }, Ui.lp(0, Ui.WRAP, 1f))
        head.addView(Ui.button(ctx, "Read from stick controller") { read() })
        view.addView(head, Ui.lp())
        view.addView(status)

        for (r in listOf(rangeRow, modeRow, orderRow)) view.addView(r, Ui.lp())

        val hdr = Ui.hbox(ctx, 10).apply { gravity = Gravity.CENTER_VERTICAL; Ui.pad(this, ctx, 0, 4) }
        for ((t, w) in listOf("CH" to 46, "Control" to 0, "Now" to 64, "Min" to 86, "Max" to 86, "Reverse" to 72))
            hdr.addView(Ui.text(ctx, t, 13f, 600, p.muted), if (w == 0) Ui.lp(0, Ui.WRAP, 1f) else LinearLayout.LayoutParams(Ui.dp(ctx, w), Ui.WRAP))
        view.addView(hdr, Ui.lp())
        view.addView(rows, Ui.lp())
        view.addView(opts, Ui.lp())

        val act2 = Ui.hbox(ctx, 12).apply { gravity = Gravity.CENTER_VERTICAL }
        saveBtn = Ui.button(ctx, "Save to stick controller", primary = true) { save() }
        undoBtn = Ui.button(ctx, "Undo changes") { edit = copy(saved); render() }
        act2.addView(saveBtn); act2.addView(undoBtn)
        act2.addView(View(ctx), Ui.lp(0, 1, 1f))
        act2.addView(Ui.button(ctx, "Backups…") { backups() })
        view.addView(act2, Ui.lp())
        render()
    }

    private val CHANGED = "Unsaved changes. Changed values are shown in blue."
    private fun copy(a: JSONObject?) = a?.let { JSONObject(it.toString()) }
    fun dirty() = edit != null && saved != null && edit.toString() != saved.toString()
    private fun ch(i: Int) = edit!!.getJSONArray("channels").getJSONObject(i)

    fun showCached(s: JSONObject?) { if (s != null && edit == null) { saved = copy(s); edit = copy(s); status.text = "Read from the stick controller."; render(); onSaved?.invoke(s) } }

    private fun read() {
        if (dirty()) { Confirm.ask(act, "Discard unsaved changes?", "Discard") { doRead() }; return }
        doRead()
    }
    private fun doRead() {
        status.text = "Reading…"
        RootClient.call("mcu_ng_read") { r -> loaded(r) }
    }

    /** Show an mcu_ng_read result. */
    fun loaded(r: JSONObject) {
        if (!r.optBoolean("ok")) { status.text = r.optString("error"); return }
        saved = r.getJSONObject("settings"); edit = copy(saved)
        val inf = r.optJSONObject("info")
        status.text = "Read from the stick controller" + (inf?.let { " (${it.optString("source")})" } ?: "") + "."
        render(); onSaved?.invoke(saved!!)
    }

    private fun stickInputs(j: JSONObject) = j.getJSONArray("channels").let { c -> (0 until 4).map { c.getJSONObject(it).getInt("input") } }

    /** Put the sticks on CH1–4 for a mode and channel order. Range and reverse go with the function (roll stays reversed when it
     *  moves to another channel). From a custom layout: mode 2 and AETR for what wasn't chosen. */
    private fun setSticks(mode: Int?, order: String?) {
        if (edit == null) return toast("Read the settings from the stick controller first")
        val SM = org.h30ng.root.StickMode
        val cur = SM.detect(stickInputs(edit!!))
        val new = org.h30ng.root.StickMode.Result(mode ?: cur?.mode ?: 2, order ?: cur?.order ?: "AETR")
        val old = (0 until 4).map { JSONObject(ch(it).toString()) }; val ins = SM.inputs(new.mode, new.order)
        for (i in 0 until 4) {
            if (cur != null) {
                val f = new.order[i]; val o: JSONObject = old[cur.order.indexOf(f)]
                for (k in listOf("reversed", "min", "max", "unassigned")) ch(i).put(k, o.get(k))
            }
            ch(i).put("input", ins[i])
        }
        Local.chooseSticks(new); render()
    }

    /** The three rows of choices; what the channels are set to now is lit. */
    private fun renderChoices() {
        for (r in listOf(rangeRow, modeRow, orderRow)) r.removeAllViews()
        val e = edit; val SM = org.h30ng.root.StickMode
        fun label(row: LinearLayout, t: String) = row.addView(Ui.text(ctx, t, 14f, 500, p.text2), LinearLayout.LayoutParams(Ui.dp(ctx, 170), Ui.WRAP))
        label(rangeRow, "Range for all channels:")
        // lit: the range that more than half of the channels with a control have
        val ranged = if (e == null) emptyList() else (0 until 16).map { ch(it) }.filter { it.getInt("input").let { i -> i !in NOT_DETECTABLE } }.map { it.getInt("min") to it.getInt("max") }
        for ((t, r) in PRESETS) rangeRow.addView(Ui.button(ctx, t, primary = ranged.count { it == r } * 2 > ranged.size) { preset(r.first, r.second) })
        val cur = e?.let { SM.detect(stickInputs(it)) }
        label(modeRow, "Stick mode:")
        for (m in 1..4) modeRow.addView(Ui.button(ctx, "Mode $m", primary = cur?.mode == m) { setSticks(m, null) })
        label(orderRow, "Channel order CH1–4:")
        for (o in SM.ORDERS) orderRow.addView(Ui.button(ctx, o, primary = cur?.order == o) { setSticks(null, o) })
        if (e != null && cur == null) orderRow.addView(Ui.text(ctx, "Custom layout", 14f, 400, p.muted))
    }

    private fun preset(min: Int, max: Int) {
        if (edit == null) return toast("Read the settings from the stick controller first")
        for (i in 0 until 16) ch(i).put("min", min).put("max", max)
        render()
    }

    fun showLive(v: IntArray) {
        for (i in 0 until 16) live[i]?.let { val s = "${v[i]}"; if (it.text != s) it.text = s }
    }
    /** Set while "which control?" is open: gets the raw controls, which are read only then (instead of the channels). */
    private var picker: ((JSONObject) -> Unit)? = null
    val wantsControls get() = picker != null
    fun showControls(r: JSONObject) { picker?.invoke(r) }

    private fun members(e: JSONObject) = e.getJSONArray("multipos").let { a -> (0 until 5).filter { a.getBoolean(it) } }

    private fun render() {
        rows.removeAllViews(); opts.removeAllViews()
        saveBtn.isEnabled = dirty(); saveBtn.alpha = if (dirty()) 1f else 0.4f
        undoBtn.isEnabled = dirty(); undoBtn.alpha = if (dirty()) 1f else 0.4f
        renderChoices()
        val e = edit
        if (e == null) { for (i in 0 until 16) live[i] = null; return }
        val s = saved!!
        val sc = s.getJSONArray("channels")
        val mem = members(e)
        for (i in 0 until 16) {
            val m = ch(i); val o = sc.getJSONObject(i)
            val row = Ui.hbox(ctx, 10).apply { gravity = Gravity.CENTER_VERTICAL; Ui.pad(this, ctx, 0, 3) }
            if (i < 15) row.background = Ui.bottomLine(ctx)
            fun changed(k: String) = m.opt(k).toString() != o.opt(k).toString()
            fun col(vararg k: String) = if (k.any { changed(it) }) p.accent else p.text
            row.addView(Ui.text(ctx, "CH${i + 1}", 15f, 600), LinearLayout.LayoutParams(Ui.dp(ctx, 46), Ui.WRAP))
            row.addView(chip(controlName(m.getInt("input")), col("input")) { pickControl(i) }, Ui.lp(0, Ui.WRAP, 1f))
            val lv = Ui.text(ctx, "–", 14f, 400, p.text2); live[i] = lv
            row.addView(lv, LinearLayout.LayoutParams(Ui.dp(ctx, 64), Ui.WRAP))
            val inp = m.getInt("input")
            val fixed = inp == 0 || inp in NOT_DETECTABLE && inp != MULTIPOS || inp == MULTIPOS && mem.isEmpty()
            if (fixed) {
                row.addView(chip("Fixed ${m.getInt("unassigned")}", col("unassigned")) { pickUs(i, "unassigned") },
                    LinearLayout.LayoutParams(Ui.dp(ctx, 182), Ui.WRAP))
                row.addView(View(ctx), LinearLayout.LayoutParams(Ui.dp(ctx, 72), 1))
            } else if (inp == MULTIPOS) {
                row.addView(Ui.text(ctx, "${posUs(0)}…${posUs(mem.size - 1)}", 14f, 400, p.muted).apply { gravity = Gravity.CENTER },
                    LinearLayout.LayoutParams(Ui.dp(ctx, 182), Ui.WRAP))
                row.addView(View(ctx), LinearLayout.LayoutParams(Ui.dp(ctx, 72), 1))
            } else {
                row.addView(chip("${m.getInt("min")}", col("min")) { pickUs(i, "min") }, LinearLayout.LayoutParams(Ui.dp(ctx, 86), Ui.WRAP))
                row.addView(chip("${m.getInt("max")}", col("max")) { pickUs(i, "max") }, LinearLayout.LayoutParams(Ui.dp(ctx, 86), Ui.WRAP))
                val t = Toggle(ctx); t.set(m.getBoolean("reversed")); t.onChange = { v -> m.put("reversed", v); render() }
                row.addView(LinearLayout(ctx).apply { addView(t) }, LinearLayout.LayoutParams(Ui.dp(ctx, 72), Ui.WRAP))
            }
            rows.addView(row, Ui.lp())
        }

        // multi-position buttons
        opts.addView(Ui.h2(ctx, "Multi-position buttons").apply { setPadding(0, Ui.dp(ctx, 14), 0, Ui.dp(ctx, 2)) })
        opts.addView(Ui.text(ctx, "The selected buttons act as one switch. The last button pressed is highlighted. A channel set to " +
            "\"Buttons (multi-position)\" gives position 1…n (${posUs(0)}, ${posUs(1)}, ${posUs(2)}… µs, ArduPilot flight-mode bands). " +
            "Order L1, L2, R1, R2, RTH. At power-up: position 1.", 14f, 400, p.muted))
        val mr = Ui.hbox(ctx, 8).apply { gravity = Gravity.CENTER_VERTICAL; Ui.pad(this, ctx, 0, 6) }
        val mp = e.getJSONArray("multipos"); val smp = s.getJSONArray("multipos")
        for (k in 0 until 5) {
            val on = mp.getBoolean(k)
            val b = Ui.button(ctx, org.h30ng.root.Mcu.BUTTONS[k], primary = on) { mp.put(k, !on); render() }
            if (on != smp.getBoolean(k)) b.setTextColor(if (on) p.text else p.accent)
            mr.addView(b)
        }
        if (mem.isNotEmpty() && (0 until 16).none { ch(it).getInt("input") == MULTIPOS })
            mr.addView(Ui.text(ctx, "Not assigned. Select \"Buttons (multi-position)\" as the control of a channel.", 14f, 400, p.warnFg))
        opts.addView(mr, Ui.lp())

        // key click
        opts.addView(Ui.h2(ctx, "Beeps").apply { setPadding(0, Ui.dp(ctx, 10), 0, Ui.dp(ctx, 2)) })
        for ((k, label) in listOf("beep_switches" to "Beep when a 3-position switch is moved", "beep_buttons" to "Beep when a button is pressed")) {
            val r = Ui.hbox(ctx, 12).apply { gravity = Gravity.CENTER_VERTICAL; Ui.pad(this, ctx, 0, 6); background = Ui.bottomLine(ctx) }
            r.addView(Ui.text(ctx, label, 15f, 500, if (e.optBoolean(k) != s.optBoolean(k)) p.accent else p.text), Ui.lp(0, Ui.WRAP, 1f))
            val t = Toggle(ctx); t.set(e.optBoolean(k)); t.onChange = { v -> e.put(k, v); render() }
            r.addView(t)
            opts.addView(r, Ui.lp())
        }
        val vr = Ui.hbox(ctx, 8).apply { gravity = Gravity.CENTER_VERTICAL; Ui.pad(this, ctx, 0, 6) }
        vr.addView(Ui.text(ctx, "Volume", 15f, 500, if (e.optInt("volume") != s.optInt("volume")) p.accent else p.text), Ui.lp(0, Ui.WRAP, 1f))
        for ((v, l) in listOf(1 to "Low", 2 to "Medium", 3 to "High")) vr.addView(Ui.button(ctx, l, primary = e.optInt("volume") == v) { e.put("volume", v); render() })
        opts.addView(vr, Ui.lp())

        if (dirty()) status.text = CHANGED
        else if (status.text == CHANGED) status.text = "No unsaved changes."
    }

    private fun chip(s: String, color: Int, onClick: () -> Unit) = Ui.text(ctx, s, 15f, 500, color).apply {
        background = Ui.bg(p.surface2, 8f, ctx); Ui.pad(this, ctx, 10, 8)
        isClickable = true; isFocusable = true; setOnClickListener { onClick() }
    }

    private fun dialog(title: String, body: (Dialog, LinearLayout) -> Unit, widthDp: Int = 460) {
        val d = Dialog(act); d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val col = Ui.vbox(act, 10).apply { background = Ui.bg(p.surface, 16f, act, p.border); Ui.pad(this, act, 24, 20) }
        col.addView(Ui.text(act, title, 18f, 700))
        body(d, col)
        d.setContentView(col, ViewGroup.LayoutParams(Ui.dp(act, widthDp), Ui.WRAP))
        d.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
        d.show()
    }

    /** Control picker: list, or move/toggle the control (raw values, so also a control that isn't on any channel yet). */
    private fun pickControl(i: Int) {
        val m = ch(i)
        dialog("CH${i + 1}: which control?", { d, col ->
            col.addView(Ui.text(act, "Move the control or select it from the list", 15f, 400, p.text2))
            val hint = Ui.text(act, "Waiting for movement…", 14f, 500, p.muted)
            col.addView(hint)
            val list = Ui.vbox(act, 6)
            val btn = HashMap<Int, TextView>()
            for ((id, name) in CONTROLS) {
                val b = Ui.button(act, name, primary = id == m.getInt("input")) { m.put("input", id); d.dismiss(); render() }
                btn[id] = b; list.addView(b, Ui.lp())
            }
            val sv = ScrollView(act).apply { addView(list) }
            col.addView(sv, LinearLayout.LayoutParams(Ui.MATCH, Ui.dp(act, 420)))
            col.addView(Ui.button(act, "Cancel") { d.dismiss() }, Ui.lp())
            var base: Map<Int, Int>? = null
            var marked: Int? = null
            picker = fun(r: JSONObject) {
                if (!r.optBoolean("ok")) { hint.text = r.optString("error"); return }
                val o = r.getJSONObject("values"); val v = HashMap<Int, Int>(); for (k in o.keys()) v[k.toInt()] = o.getInt(k)
                val pr = r.getJSONArray("pressed"); val b0 = base
                if (b0 == null) { base = v; if (!r.optBoolean("all")) {
                    hint.text = "Only sticks and knobs are detected. To detect buttons and switches, first tap \"Update to ${StickFw.bundled.version}…\" in the Stick controller card."; hint.setTextColor(p.warnFg) }
                    return }
                // a button first; else the control that moved furthest: a switch by one step, a stick or knob by about a tenth of its travel
                val id = if (pr.length() > 0) pr.getInt(0)
                    else v.keys.filter { it in b0 }.map { it to Math.abs(v.getValue(it) - b0.getValue(it)) * (if (it == 9 || it == 10) 4000 else 1) }.maxBy { it.second }.takeIf { it.second > 350 }?.first
                if (id == null) return
                base = v
                if (id != marked) {
                    marked?.let { old -> btn[old]?.let { mark(it, false, old == m.getInt("input")) } }
                    btn[id]?.let { mark(it, true, id == m.getInt("input")); sv.post { sv.smoothScrollTo(0, it.top) } }
                    marked = id
                    hint.text = "Detected: ${controlName(id)}. Tap to assign to CH${i + 1}."
                    hint.setTextColor(p.accent)
                }
            }
            d.setOnDismissListener { picker = null }
        })
    }

    private fun mark(b: TextView, on: Boolean, primary: Boolean = false) {
        b.background = when {
            on -> Ui.bg(if (primary) p.accent else p.surface, 10f, ctx, p.accent, 2f)
            primary -> Ui.bg(p.accent, 10f, ctx)
            else -> Ui.bg(p.surface, 10f, ctx, p.off)
        }
    }

    /** Typed value in µs (keyboard), checked against 885–2115 and min < max. */
    private fun pickUs(i: Int, key: String) {
        val m = ch(i)
        val what = when (key) { "min" -> "minimum"; "max" -> "maximum"; else -> "fixed value" }
        dialog("CH${i + 1} $what (µs)", { d, col ->
            col.addView(Ui.text(act, when (key) {
                "min" -> "${org.h30ng.root.Mcu.US_MIN} up to below the maximum (${m.getInt("max")})."
                "max" -> "Above the minimum (${m.getInt("min")}) up to ${org.h30ng.root.Mcu.US_MAX}."
                else -> "Output value while no control is assigned. ${org.h30ng.root.Mcu.US_MIN}–${org.h30ng.root.Mcu.US_MAX}."
            }, 14f, 400, p.muted))
            val et = EditText(act).apply {
                setText("${m.getInt(key)}"); selectAll(); setSingleLine(); textSize = 22f; setTextColor(p.text)
                inputType = InputType.TYPE_CLASS_NUMBER; gravity = Gravity.CENTER
                background = Ui.bg(p.surface2, 8f, act); Ui.pad(this, act, 12, 10)
                filters = arrayOf(android.text.InputFilter.LengthFilter(4))
            }
            col.addView(et, Ui.lp())
            val err = Ui.text(act, "", 14f, 500, p.warnFg); col.addView(err)
            fun value(): Int? {
                val v = et.text.toString().toIntOrNull()
                val ok = v != null && v in org.h30ng.root.Mcu.US_MIN..org.h30ng.root.Mcu.US_MAX && when (key) {
                    "min" -> v < m.getInt("max"); "max" -> v > m.getInt("min"); else -> true }
                if (!ok) err.text = "Value outside the permitted range."
                return if (ok) v else null
            }
            val b = Ui.hbox(act, 12).apply { gravity = Gravity.END }
            b.addView(Ui.button(act, "Cancel") { d.dismiss() })
            if (key != "unassigned") b.addView(Ui.button(act, "Apply to all channels") {
                val v = value() ?: return@button
                val bad = (0 until 16).filter { k -> val c = ch(k); if (key == "min") v >= c.getInt("max") else v <= c.getInt("min") }
                if (bad.isNotEmpty()) { err.text = "Not possible on CH${bad.joinToString(", CH") { "${it + 1}" }} (minimum must be below maximum)."; return@button }
                for (k in 0 until 16) ch(k).put(key, v); d.dismiss(); render()
            })
            b.addView(Ui.button(act, "OK", primary = true) { val v = value() ?: return@button; m.put(key, v); d.dismiss(); render() })
            col.addView(b, Ui.lp())
            et.requestFocus()
            d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        })
    }

    private fun summary(a: JSONObject, b: JSONObject): List<String> {
        val out = ArrayList<String>()
        val ac = a.getJSONArray("channels"); val bc = b.getJSONArray("channels")
        for (i in 0 until 16) {
            val n = ac.getJSONObject(i); val o = bc.getJSONObject(i); val parts = ArrayList<String>()
            if (n.getInt("input") != o.getInt("input")) parts += "${controlName(o.getInt("input"))} → ${controlName(n.getInt("input"))}"
            if (n.getInt("min") != o.getInt("min") || n.getInt("max") != o.getInt("max"))
                parts += "${o.getInt("min")}–${o.getInt("max")} → ${n.getInt("min")}–${n.getInt("max")}"
            if (n.getBoolean("reversed") != o.getBoolean("reversed")) parts += if (n.getBoolean("reversed")) "reversed" else "normal"
            if (n.getInt("unassigned") != o.getInt("unassigned")) parts += "fixed ${o.getInt("unassigned")} → ${n.getInt("unassigned")}"
            if (parts.isNotEmpty()) out += "CH${i + 1}: " + parts.joinToString(", ")
        }
        val ma = org.h30ng.root.StickMode.label(stickInputs(a)); val mb = org.h30ng.root.StickMode.label(stickInputs(b))
        if (ma != mb) out.add(0, "Stick mode: $mb → $ma")
        fun names(j: JSONObject) = members(j).joinToString(", ") { org.h30ng.root.Mcu.BUTTONS[it] }.ifEmpty { "none" }
        if (names(a) != names(b)) out += "Multi-position buttons: ${names(b)} → ${names(a)}"
        if (a.optBoolean("beep_switches") != b.optBoolean("beep_switches")) out += "Beep on switches: " + if (a.optBoolean("beep_switches")) "on" else "off"
        if (a.optBoolean("beep_buttons") != b.optBoolean("beep_buttons")) out += "Beep on buttons: " + if (a.optBoolean("beep_buttons")) "on" else "off"
        if (a.optInt("volume") != b.optInt("volume")) out += "Volume: ${b.optInt("volume")} → ${a.optInt("volume")}"
        return out
    }

    private fun save() {
        val e = edit ?: return; val s = saved ?: return
        Confirm.ask(act, "Save these settings to the stick controller?\n\n" + summary(e, s).joinToString("\n") +
            "\n\nThe current settings are backed up first. Output channels change immediately.", "Save to stick controller") {
            status.text = "Saving…"
            RootClient.call("mcu_ng_write", mapOf("settings" to copy(e))) { r -> afterWrite(r) }
        }
    }

    private fun afterWrite(r: JSONObject) {
        r.optJSONObject("settings")?.let { saved = it; if (r.optBoolean("ok")) edit = copy(it); onSaved?.invoke(it) }
        status.text = if (r.optBoolean("ok")) "Saved and verified. Backup of the previous settings: ${r.optString("backup").substringAfterLast('/')}."
                      else "Not saved: ${r.optString("error")}" + (if (r.has("backup")) " (backup ${r.optString("backup").substringAfterLast('/')})" else "")
        render()
    }

    private val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.ROOT)

    private fun line(j: JSONObject): String {
        val c = j.optJSONArray("channels") ?: return "corrupted"
        val ranges = (0 until 16).map { c.getJSONObject(it).let { r -> "${r.getInt("min")}–${r.getInt("max")}" } }.distinct()
        val rev = (0 until 16).count { c.getJSONObject(it).getBoolean("reversed") }
        val off = (0 until 16).count { c.getJSONObject(it).getInt("input") == 0 }
        val mp = members(j).size
        return listOfNotNull(if (ranges.size == 1) ranges[0] else "mixed ranges", if (rev > 0) "$rev reversed" else null,
            if (off > 0) "$off unassigned" else null, if (mp > 0) "$mp-position buttons" else null).joinToString(" · ")
    }

    private fun backups() {
        RootClient.call("mcu_ng_backups") { r ->
            val list = r.optJSONArray("backups") ?: JSONArray()
            dialog("Settings backups", { d, col ->
                col.addView(Ui.text(act, "A backup is created before every save. The two most recent automatic backups are kept; " +
                    "name a backup to keep it permanently. Restoring does not change the stick calibration. " +
                    "\"Factory\": AETR, 1000–2000 on all channels, nothing reversed, no multi-position buttons, no beeps.", 14f, 400, p.muted))
                val l = Ui.vbox(act, 0)
                fun restoreRow(title: String, sub: String?, file: String, last: Boolean, named: Boolean) {
                    val row = Ui.hbox(act, 8).apply { gravity = Gravity.CENTER_VERTICAL; Ui.pad(this, act, 0, 8) }
                    if (!last) row.background = Ui.bottomLine(act)
                    val txt = Ui.vbox(act, 2)
                    txt.addView(Ui.text(act, title, 15f, 600))
                    sub?.let { txt.addView(Ui.text(act, it, 13f, 400, p.muted)) }
                    row.addView(txt, Ui.lp(0, Ui.WRAP, 1f))
                    row.addView(Ui.button(act, "Restore") {
                        Confirm.ask(act, "Write \"$title\" to the stick controller?", "Restore") {
                            d.dismiss(); status.text = "Restoring…"
                            RootClient.call("mcu_ng_restore", mapOf("file" to file)) { x -> afterWrite(x) }
                        }
                    })
                    if (file != "factory") {
                        row.addView(Ui.button(act, if (named) "Rename" else "Keep…") { d.dismiss(); rename(file, if (named) title else "") })
                        row.addView(Ui.button(act, "Delete", danger = true) {
                            Confirm.ask(act, "Delete the backup \"$title\"?", "Delete", danger = true) {
                                d.dismiss(); RootClient.call("mcu_map_backup_delete", mapOf("file" to file)) { backups() }
                            }
                        })
                    }
                    l.addView(row, Ui.lp())
                }
                restoreRow("Factory", null, "factory", list.length() == 0, false)
                for (k in 0 until list.length()) {
                    val b = list.getJSONObject(k); val name = b.optString("name")
                    restoreRow(name.ifEmpty { "Automatic" }, "${fmt.format(java.util.Date(b.getLong("time")))} · ${line(b.getJSONObject("settings"))}" +
                        if (name.isEmpty()) " · may be removed automatically" else " · kept", b.getString("file"), k == list.length() - 1, name.isNotEmpty())
                }
                col.addView(ScrollView(act).apply { addView(l) },
                    LinearLayout.LayoutParams(Ui.MATCH, Ui.dp(act, minOf(420, 70 * (list.length() + 1)))))
                col.addView(Ui.button(act, "Close") { d.dismiss() }, Ui.lp())
            }, 760)
        }
    }

    private fun rename(file: String, cur: String) {
        dialog(if (cur.isEmpty()) "Name this backup" else "Rename backup", { d, col ->
            col.addView(Ui.text(act, "Named backups are never removed automatically. Clear the name to allow automatic removal.", 14f, 400, p.muted))
            val et = EditText(act).apply {
                setText(cur); setSelection(cur.length); setSingleLine(); textSize = 16f; setTextColor(p.text); setHintTextColor(p.muted)
                hint = "e.g. mLRS 988–2012"; background = Ui.bg(p.surface2, 8f, act); Ui.pad(this, act, 12, 10)
                filters = arrayOf(android.text.InputFilter.LengthFilter(60))
            }
            col.addView(et, Ui.lp())
            val b = Ui.hbox(act, 12).apply { gravity = Gravity.END }
            b.addView(Ui.button(act, "Cancel") { d.dismiss() })
            b.addView(Ui.button(act, "Save name", primary = true) {
                d.dismiss()
                RootClient.call("mcu_map_backup_rename", mapOf("file" to file, "name" to et.text.toString())) { backups() }
            })
            col.addView(b, Ui.lp())
            et.requestFocus()
            d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        })
    }

    private fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show()
}
