package org.h30ng.tool

import android.app.Dialog
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/**
 * Channel map of the SKY MCU (stock format): per output channel the control (input id), min/max in 10 µs steps
 * (900–2100, centre fixed at 1500 by the stock firmware) and reverse. Edits stay in the app until "Save to stick controller":
 * the app backs up the current map to a file, writes it (e3), reads it back and compares.
 */
class ChannelMapCard(private val act: MainActivity) {
    private val ctx = act
    private val p = Theme.p
    val view: LinearLayout = Ui.card(ctx, gapDp = 10)
    private val status = Ui.text(ctx, "No data yet. The stick controller beeps once when read.", 14f, 400, p.muted)
    private val rows = Ui.vbox(ctx, 0)
    private val rangeRow = Ui.hbox(ctx, 10).apply { gravity = Gravity.CENTER_VERTICAL }
    private val saveBtn: TextView
    private val undoBtn: TextView
    private var saved: JSONArray? = null      // as read from / written to the controller
    private var edit: JSONArray? = null       // being edited
    private val live = arrayOfNulls<TextView>(16)

    companion object {
        /** Physical controls, in the order shown in the picker. */
        val CONTROLS = listOf(
            0 to "Unassigned",
            2 to "Left stick ↕", 1 to "Left stick ↔", 4 to "Right stick ↕", 3 to "Right stick ↔",
            9 to "Left 3-position switch", 10 to "Right 3-position switch",
            13 to "Left knob", 14 to "Right knob",
            17 to "L1 button", 18 to "L2 button", 20 to "R1 button", 21 to "R2 button", 8 to "RTH button",
            5 to "Small stick 1 ↔", 6 to "Small stick 1 ↕", 15 to "Small stick 2 ↔", 16 to "Small stick 2 ↕",
            11 to "Left knob, mirrored", 7 to "R2 button, inverted",
            12 to "SW4 (Unassigned)", 19 to "L3 (Unassigned)", 22 to "R3 (Unassigned)")
        /** Inputs that are not a control of their own (mirrors, or nothing): never chosen by "move a control". */
        val NOT_DETECTABLE = setOf(0, 7, 11, 12, 19, 22)
        fun controlName(id: Int) = CONTROLS.firstOrNull { it.first == id }?.second ?: "Input $id"
        val PRESETS = listOf("1000–2000" to (1000 to 2000), "1050–1950" to (1050 to 1950), "900–2100" to (900 to 2100))
    }

    init {
        val head = Ui.hbox(ctx, 12).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(Ui.h2(ctx, "Channel map").apply { setPadding(0, 0, 0, 0) }, Ui.lp(0, Ui.WRAP, 1f))
        head.addView(Ui.button(ctx, "Read from stick controller") { read() })
        view.addView(head, Ui.lp())
        view.addView(status)

        view.addView(rangeRow, Ui.lp())

        val hdr = Ui.hbox(ctx, 10).apply { gravity = Gravity.CENTER_VERTICAL; Ui.pad(this, ctx, 0, 4) }
        for ((t, w) in listOf("CH" to 46, "Control" to 0, "Now" to 64, "Min" to 86, "Max" to 86, "Reverse" to 72))
            hdr.addView(Ui.text(ctx, t, 13f, 600, p.muted), if (w == 0) Ui.lp(0, Ui.WRAP, 1f) else LinearLayout.LayoutParams(Ui.dp(ctx, w), Ui.WRAP))
        view.addView(hdr, Ui.lp())
        view.addView(rows, Ui.lp())

        val act2 = Ui.hbox(ctx, 12).apply { gravity = Gravity.CENTER_VERTICAL }
        saveBtn = Ui.button(ctx, "Save to stick controller", primary = true) { save() }
        undoBtn = Ui.button(ctx, "Undo changes") { edit = copy(saved); render() }
        act2.addView(saveBtn); act2.addView(undoBtn)
        act2.addView(View(ctx), Ui.lp(0, 1, 1f))
        act2.addView(Ui.button(ctx, "Backups…") { backups() })
        view.addView(act2, Ui.lp())
        render()
    }

    private fun copy(a: JSONArray?) = a?.let { JSONArray(it.toString()) }
    fun dirty() = edit != null && saved != null && edit.toString() != saved.toString()

    /** Map from the cached controller info (no beep), if it was read before. */
    fun showCached(map: JSONArray?) { if (map != null && edit == null) { saved = copy(map); edit = copy(map); status.text = "Read from the stick controller."; render() } }

    private fun read() {
        if (dirty()) { Confirm.ask(act, "Discard unsaved changes?", "Discard") { doRead() }; return }
        doRead()
    }
    private fun doRead() {
        status.text = "Reading… (the stick controller beeps)"
        RootClient.call("mcu_map") { r ->
            if (!r.optBoolean("ok")) { status.text = r.optString("error"); onNoReply?.invoke(); return@call }
            saved = r.getJSONArray("map"); edit = copy(saved)
            status.text = "Read from the stick controller."
            render()
        }
    }

    private fun preset(min: Int, max: Int) {
        val e = edit ?: return toast("Read the channel map from the stick controller first")
        for (i in 0 until 16) e.getJSONObject(i).put("min", min).put("max", max)
        render()
    }

    /** Live channel values from the page's poll. */
    fun showLive(v: IntArray) {
        for (i in 0 until 16) live[i]?.let { val s = "${v[i]}"; if (it.text != s) it.text = s }
        picker?.invoke(v)
    }

    /** Set while the control picker is open: gets every live channel frame. */
    private var picker: ((IntArray) -> Unit)? = null

    /** Called when reading the stock map gets no reply (the controller may run H30NG firmware). */
    var onNoReply: (() -> Unit)? = null

    private fun render() {
        rows.removeAllViews(); rangeRow.removeAllViews()
        val e = edit
        rangeRow.addView(Ui.text(ctx, "Range for all channels:", 14f, 500, p.text2))
        for ((label, r) in PRESETS) rangeRow.addView(Ui.button(ctx, label, primary = e != null && (0 until 16).count { e.getJSONObject(it).let { m -> m.getInt("min") == r.first && m.getInt("max") == r.second } } > 8) { preset(r.first, r.second) })
        rangeRow.addView(Ui.text(ctx, "or tap a channel's min / max", 14f, 400, p.muted))
        saveBtn.isEnabled = dirty(); saveBtn.alpha = if (dirty()) 1f else 0.4f
        undoBtn.isEnabled = dirty(); undoBtn.alpha = if (dirty()) 1f else 0.4f
        if (e == null) { for (i in 0 until 16) live[i] = null; return }
        val s = saved!!
        for (i in 0 until 16) {
            val m = e.getJSONObject(i); val o = s.getJSONObject(i)
            val row = Ui.hbox(ctx, 10).apply { gravity = Gravity.CENTER_VERTICAL; Ui.pad(this, ctx, 0, 3) }
            if (i < 15) row.background = Ui.bottomLine(ctx)
            fun changed(k: String) = m.get(k).toString() != o.get(k).toString()
            fun col(k: String) = if (changed(k)) p.accent else p.text
            row.addView(Ui.text(ctx, "CH${i + 1}", 15f, 600), LinearLayout.LayoutParams(Ui.dp(ctx, 46), Ui.WRAP))
            row.addView(chip(controlName(m.getInt("input")), col("input")) { pickControl(i) }, Ui.lp(0, Ui.WRAP, 1f))
            val lv = Ui.text(ctx, "–", 14f, 400, p.text2); live[i] = lv
            row.addView(lv, LinearLayout.LayoutParams(Ui.dp(ctx, 64), Ui.WRAP))
            row.addView(chip("${m.getInt("min")}", col("min")) { pickUs(i, "min") }, LinearLayout.LayoutParams(Ui.dp(ctx, 86), Ui.WRAP))
            row.addView(chip("${m.getInt("max")}", col("max")) { pickUs(i, "max") }, LinearLayout.LayoutParams(Ui.dp(ctx, 86), Ui.WRAP))
            val t = Toggle(ctx); t.set(m.getBoolean("reversed")); t.onChange = { v -> m.put("reversed", v); render() }
            val tw = LinearLayout(ctx).apply { addView(t) }
            row.addView(tw, LinearLayout.LayoutParams(Ui.dp(ctx, 72), Ui.WRAP))
            rows.addView(row, Ui.lp())
        }
        if (dirty()) status.text = "Unsaved changes. Changed values are shown in blue."
    }

    /** Tappable value: text with a light border. */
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

    /**
     * Control picker. Besides the list, the user can move or toggle the control: the stock MCU only reports channel
     * outputs, so a control is recognised through a channel that carries it in the controller's saved map.
     */
    private fun pickControl(i: Int) {
        val m = edit!!.getJSONObject(i)
        val onCh = saved?.let { s -> (0 until 16).map { s.getJSONObject(it).getInt("input") } } ?: emptyList()
        dialog("CH${i + 1}: which control?", { d, col ->
            col.addView(Ui.text(act, "Move the control or select it from the list", 15f, 400, p.text2))
            val hint = Ui.text(act, "Waiting for movement…", 14f, 500, p.muted)
            col.addView(hint)
            val list = Ui.vbox(act, 6)
            val btn = HashMap<Int, TextView>()
            fun choose(id: Int) { m.put("input", id); m.put("name", if (id == 0) "off" else Mcu_name(id)); d.dismiss(); render() }
            for ((id, name) in CONTROLS) {
                val b = Ui.button(act, name, primary = id == m.getInt("input")) { choose(id) }
                btn[id] = b; list.addView(b, Ui.lp())
            }
            val sv = ScrollView(act).apply { addView(list) }
            col.addView(sv, LinearLayout.LayoutParams(Ui.MATCH, Ui.dp(act, 420)))
            col.addView(Ui.button(act, "Cancel") { d.dismiss() }, Ui.lp())

            var base: IntArray? = null
            var marked: Int? = null
            picker = { v ->
                val b0 = base
                if (b0 == null) base = v.copyOf()
                else {
                    // biggest change on a channel that carries a real control
                    var best = -1; var bestD = 200
                    for (k in 0 until 16) {
                        val id = onCh.getOrNull(k) ?: continue
                        if (id in NOT_DETECTABLE) continue
                        val dlt = Math.abs(v[k] - b0[k]); if (dlt > bestD) { bestD = dlt; best = k }
                    }
                    if (best >= 0) {
                        val id = onCh[best]
                        base = v.copyOf()
                        if (id != marked) {
                            marked?.let { old -> btn[old]?.let { mark(it, false, old == m.getInt("input")) } }
                            btn[id]?.let { mark(it, true, id == m.getInt("input")); sv.post { sv.smoothScrollTo(0, it.top) } }
                            marked = id
                            hint.text = "Detected: ${controlName(id)}. Tap to assign to CH${i + 1}."
                            hint.setTextColor(p.accent)
                        }
                    }
                }
            }
            d.setOnDismissListener { picker = null }
        })
    }

    /** Outline a detected control's button in the accent colour. */
    private fun mark(b: TextView, on: Boolean, primary: Boolean = false) {
        b.background = when {
            on -> Ui.bg(if (primary) p.accent else p.surface, 10f, ctx, p.accent, 2f)
            primary -> Ui.bg(p.accent, 10f, ctx)
            else -> Ui.bg(p.surface, 10f, ctx, p.off)
        }
    }

    private fun Mcu_name(id: Int) = org.h30ng.root.Mcu.INPUTS[id] ?: "?$id"

    private fun pickUs(i: Int, key: String) {
        val m = edit!!.getJSONObject(i)
        var v = m.getInt(key)
        val lo = if (key == "min") 900 else 1510; val hi = if (key == "min") 1490 else 2100
        dialog("CH${i + 1} ${if (key == "min") "minimum" else "maximum"} (µs)", { d, col ->
            col.addView(Ui.text(act, "10 µs steps, ${lo}–$hi. The centre stays at 1500 (stock firmware).", 14f, 400, p.muted))
            val value = Ui.text(act, "$v", 34f, 700).apply { gravity = Gravity.CENTER }
            val r = Ui.hbox(act, 8).apply { gravity = Gravity.CENTER }
            for (step in listOf(-50, -10)) r.addView(Ui.button(act, "$step") { v = (v + step).coerceIn(lo, hi); value.text = "$v" })
            r.addView(value, LinearLayout.LayoutParams(Ui.dp(act, 120), Ui.WRAP))
            for (step in listOf(10, 50)) r.addView(Ui.button(act, "+$step") { v = (v + step).coerceIn(lo, hi); value.text = "$v" })
            col.addView(r, Ui.lp())
            val b = Ui.hbox(act, 12).apply { gravity = Gravity.END }
            b.addView(Ui.button(act, "Cancel") { d.dismiss() })
            b.addView(Ui.button(act, "Apply to all channels") { for (k in 0 until 16) edit!!.getJSONObject(k).put(key, v); d.dismiss(); render() })
            b.addView(Ui.button(act, "OK", primary = true) { m.put(key, v); d.dismiss(); render() })
            col.addView(b, Ui.lp())
        })
    }

    private fun summary(a: JSONArray, b: JSONArray): List<String> {
        val out = ArrayList<String>()
        for (i in 0 until 16) {
            val n = a.getJSONObject(i); val o = b.getJSONObject(i); val parts = ArrayList<String>()
            if (n.getInt("input") != o.getInt("input")) parts += "${controlName(o.getInt("input"))} → ${controlName(n.getInt("input"))}"
            if (n.getInt("min") != o.getInt("min") || n.getInt("max") != o.getInt("max"))
                parts += "${o.getInt("min")}–${o.getInt("max")} → ${n.getInt("min")}–${n.getInt("max")}"
            if (n.getBoolean("reversed") != o.getBoolean("reversed")) parts += if (n.getBoolean("reversed")) "reversed" else "normal"
            if (parts.isNotEmpty()) out += "CH${i + 1}: " + parts.joinToString(", ")
        }
        return out
    }

    private fun save() {
        val e = edit ?: return; val s = saved ?: return
        val ch = summary(e, s)
        Confirm.ask(act, "Write this channel map to the stick controller?\n\n" + ch.joinToString("\n") +
            "\n\nThe current channel map is backed up first. Output channels change immediately.", "Save to stick controller") {
            status.text = "Saving… (the stick controller beeps)"
            RootClient.call("mcu_map_write", mapOf("map" to copy(e))) { r -> afterWrite(r) }
        }
    }

    private fun afterWrite(r: JSONObject) {
        r.optJSONArray("map")?.let { saved = it; if (r.optBoolean("ok")) edit = copy(it) }
        status.text = when {
            r.optBoolean("unchanged") -> "Channel map already up to date. Nothing was written."
            r.optBoolean("ok") -> "Saved and verified. Backup of the previous map: ${r.optString("backup").substringAfterLast('/')}."
            else -> "Not saved: ${r.optString("error")}" + (if (r.has("backup")) " (backup ${r.optString("backup").substringAfterLast('/')})" else "")
        }
        render()
    }

    private val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.ROOT)

    /** One-line description of a stored map: ranges used + reversed/unassigned count. */
    private fun mapLine(m: JSONArray): String {
        if (m.length() != 16) return "corrupted"
        val ranges = (0 until 16).map { m.getJSONObject(it).let { r -> "${r.getInt("min")}–${r.getInt("max")}" } }.distinct()
        val rev = (0 until 16).count { m.getJSONObject(it).getBoolean("reversed") }
        val off = (0 until 16).count { m.getJSONObject(it).getInt("input") == 0 }
        return listOfNotNull(if (ranges.size == 1) ranges[0] else "mixed ranges", if (rev > 0) "$rev reversed" else null,
            if (off > 0) "$off unassigned" else null).joinToString(" · ")
    }

    private var backupDialog: Dialog? = null

    private fun backups() {
        RootClient.call("mcu_map_backups") { r ->
            val list = r.optJSONArray("backups") ?: JSONArray()
            backupDialog?.dismiss()
            dialog("Channel map backups", { d, col ->
                backupDialog = d
                col.addView(Ui.text(act, "A backup is created before every save. The two most recent automatic backups are kept; " +
                    "name a backup to keep it permanently. \"Factory\" is the H30NG default: AETR, 1000–2000 on all channels, CH2 reversed.", 14f, 400, p.muted))
                val l = Ui.vbox(act, 0)
                val fr = Ui.hbox(act, 8).apply { gravity = Gravity.CENTER_VERTICAL; Ui.pad(this, act, 0, 8) }
                if (list.length() > 0) fr.background = Ui.bottomLine(act)
                fr.addView(Ui.text(act, "Factory", 15f, 600), Ui.lp(0, Ui.WRAP, 1f))
                fr.addView(Ui.button(act, "Restore") {
                    Confirm.ask(act, "Write the Factory map (AETR, 1000–2000, CH2 reversed) to the stick controller?", "Restore") {
                        d.dismiss(); status.text = "Restoring… (the stick controller beeps)"
                        RootClient.call("mcu_map_restore", mapOf("file" to "factory")) { x -> afterWrite(x) }
                    }
                })
                l.addView(fr, Ui.lp())
                for (k in 0 until list.length()) {
                    val b = list.getJSONObject(k)
                    val file = b.getString("file"); val name = b.optString("name"); val time = fmt.format(java.util.Date(b.getLong("time")))
                    val row = Ui.hbox(act, 8).apply { gravity = Gravity.CENTER_VERTICAL; Ui.pad(this, act, 0, 8) }
                    if (k < list.length() - 1) row.background = Ui.bottomLine(act)
                    val txt = Ui.vbox(act, 2)
                    txt.addView(Ui.text(act, if (name.isNotEmpty()) name else "Automatic", 15f, 600, if (name.isNotEmpty()) p.text else p.text2))
                    txt.addView(Ui.text(act, "$time · ${mapLine(b.getJSONArray("map"))}" + if (name.isEmpty()) " · may be removed automatically" else " · kept", 13f, 400, p.muted))
                    row.addView(txt, Ui.lp(0, Ui.WRAP, 1f))
                    row.addView(Ui.button(act, "Restore") {
                        Confirm.ask(act, "Write \"${if (name.isNotEmpty()) name else "Automatic"}\" ($time) to the stick controller?", "Restore") {
                            d.dismiss(); status.text = "Restoring… (the stick controller beeps)"
                            RootClient.call("mcu_map_restore", mapOf("file" to file)) { x -> afterWrite(x) }
                        }
                    })
                    row.addView(Ui.button(act, if (name.isNotEmpty()) "Rename" else "Keep…") { rename(file, name) })
                    row.addView(Ui.button(act, "Delete", danger = true) {
                        Confirm.ask(act, "Delete the backup \"${if (name.isNotEmpty()) name else "Automatic"}\" ($time)?" +
                            "", "Delete", danger = true) {
                            RootClient.call("mcu_map_backup_delete", mapOf("file" to file)) { backups() }
                        }
                    })
                    l.addView(row, Ui.lp())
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
            val et = android.widget.EditText(act).apply {
                setText(cur); setSelection(cur.length); setSingleLine(); textSize = 16f; setTextColor(p.text); setHintTextColor(p.muted)
                hint = "e.g. mLRS 1000–2000"; background = Ui.bg(p.surface2, 8f, act); Ui.pad(this, act, 12, 10)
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
