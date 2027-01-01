package org.h30ng.tool

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.h30ng.root.Main
import org.json.JSONObject

/**
 * System page, "Boot" card: running slot + build, both A/B slots with what they hold, the slot for the next boot, restart,
 * and the boot patch: first install through Android's updater into the other slot; once it runs, patch or restore any slot
 * directly (write + read-back), and keep / import / export the unit's own factory boot image.
 */
class BootCard(private val act: MainActivity) {
    private val ctx = act
    private val p = Theme.p
    val view: LinearLayout = Ui.card(ctx, gapDp = 10)
    private val running = Ui.text(ctx, "–", 15f, 500)
    private val slotRows = Ui.vbox(ctx, 6)
    private val seg = Ui.hbox(ctx, 8)
    private val note = Ui.text(ctx, "", 13f, 400, p.muted)
    private val imgStatus = Ui.text(ctx, "", 15f, 400, p.muted)
    private val imgNote = Ui.text(ctx, "", 13f, 400, p.muted)
    private val imgButton = Ui.button(ctx, "Install boot patch…", primary = true) { pickSlot(true) }
    private val restoreButton = Ui.button(ctx, "Restore original…") { pickSlot(false) }
    private val fileButton = Ui.button(ctx, "Boot image files…") { files() }
    private var content = arrayOfNulls<BootInstall.Content>(2)
    private val prog = InstallProgress(ctx)
    private var curSlot = -1
    private var lastPhase = BootInstall.phase
    private val listener: () -> Unit = { showImage() }

    init {
        view.addView(Ui.h2(ctx, "Boot"))
        view.addView(running)
        view.addView(slotRows)
        val next = Ui.hbox(ctx, 12).apply { gravity = Gravity.CENTER_VERTICAL }
        next.addView(Ui.text(ctx, "Next boot", 15f, 500, p.text2), LinearLayout.LayoutParams(Ui.dp(ctx, 110), Ui.WRAP))
        next.addView(seg, Ui.lp(0, Ui.WRAP, 1f))
        next.addView(Ui.button(ctx, "Restart now") {
            Confirm.ask(act, "Restart the controller now?", "Restart") { RootClient.call("power", mapOf("action" to "reboot")) }
        })
        view.addView(next, Ui.lp())
        view.addView(note)
        view.addView(View(ctx).apply { setBackgroundColor(p.border) }, LinearLayout.LayoutParams(Ui.MATCH, Ui.dp(ctx, 1)))
        val img = Ui.hbox(ctx, 12).apply { gravity = Gravity.CENTER_VERTICAL }
        img.addView(Ui.text(ctx, "H30NG boot patch", 15f, 500, p.text2), Ui.lp(0, Ui.WRAP, 1f))
        img.addView(imgStatus)
        view.addView(img, Ui.lp())
        val act2 = Ui.hbox(ctx, 12).apply { gravity = Gravity.CENTER_VERTICAL }
        act2.addView(imgButton); act2.addView(restoreButton); act2.addView(fileButton); act2.addView(imgNote, Ui.lp(0, Ui.WRAP, 1f))
        view.addView(act2, Ui.lp())
        view.addView(prog, Ui.lp())
        BootInstall.attach()
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { BootInstall.listen(listener) }
            override fun onViewDetachedFromWindow(v: View) { BootInstall.unlisten(listener) }
        })
        load()
    }

    private fun load() = RootClient.call("slots") { r ->
        show(r); showImage()
        Thread {        // what each slot holds (reads ~55 MB per slot; needs the boot patch's access)
            val c = Array<BootInstall.Content?>(2) { BootInstall.content(it) }
            act.runOnUiThread { content = c; show(r); showImage() }
            BootInstall.ensureBackups()
        }.start()
    }

    private fun showImage() {
        val ph = BootInstall.phase
        if ((ph == BootInstall.Phase.DONE || ph == BootInstall.Phase.FAILED) && lastPhase != ph) { lastPhase = ph; load(); return }
        lastPhase = ph
        prog.visibility = View.GONE
        imgStatus.setTextColor(p.muted); imgNote.setTextColor(p.muted)
        for (b in listOf(imgButton, restoreButton, fileButton)) b.visibility = View.GONE
        when (ph) {
            BootInstall.Phase.PREPARING, BootInstall.Phase.RUNNING -> {
                imgStatus.text = "In progress. Do not switch off the controller."; imgNote.text = ""; prog.show(); return
            }
            BootInstall.Phase.DONE -> { imgStatus.text = "Done"; imgNote.text = ""; prog.show() }
            BootInstall.Phase.FAILED -> { imgNote.text = BootInstall.message; imgNote.setTextColor(p.warnFg) }
            else -> imgNote.text = ""
        }
        val running = BootInstall.runningVersion(); val access = BootInstall.bootAccess()
        val (img, why) = BootInstall.candidate()
        if (ph != BootInstall.Phase.DONE) when {
            running != null -> { imgStatus.text = "Version $running active in this slot"; imgStatus.setTextColor(p.okFg) }
            img != null -> imgStatus.text = "Not installed · version ${BootInstall.patchVersion} compatible with this controller"
            else -> imgStatus.text = "Not installed"
        }
        if (curSlot < 0) return
        if (access) {
            for (b in listOf(imgButton, restoreButton, fileButton)) b.visibility = View.VISIBLE
            imgButton.text = if (running != null && running != BootInstall.patchVersion) "Update boot patch…" else "Install boot patch…"
        } else if (ph != BootInstall.Phase.DONE) {
            if (img != null) imgButton.visibility = View.VISIBLE
            else if (BootInstall.rooted()) { imgButton.visibility = View.VISIBLE; imgStatus.text = if (BootInstall.overwritten()) "Boot patch must be reinstalled · Magisk detected" else "Not installed · Magisk detected"
                if (BootInstall.overwritten()) imgButton.text = "Reinstall boot patch…" }
            if (ph != BootInstall.Phase.FAILED) imgNote.text = when {
                img != null -> "Installed in the other slot. This takes a few minutes. The current slot remains unchanged."
                else -> why + if (why.startsWith("Not possible")) " Select the other slot for the next boot, restart and install from there." else ""
            }
        }
    }

    /** patched: install the boot patch; otherwise restore the factory boot image. Without access only the first install exists. */
    private fun pickSlot(patched: Boolean) {
        val v = BootInstall.patchVersion
        if (patched && BootInstall.rooted()) { withMagisk(); return }
        if (!BootInstall.bootAccess()) {
            val m = BootInstall.candidate().first ?: return
            if (!patched) return
            val cur = if (curSlot == 0) "A" else "B"; val other = if (curSlot == 0) "B" else "A"
            Confirm.ask(act, "Install the H30NG boot patch $v into slot $other?\n\nSlot $other's Android is replaced by a copy of this one " +
                "(${m.build}), with the boot patch. Slot $cur remains unchanged for recovery. This takes a few minutes. Do not switch off the controller.",
                "Install to slot $other") { BootInstall.install(m, 1 - curSlot) }
            return
        }
        dialog(if (patched) "Install the H30NG boot patch $v" else "Restore the original boot image") { d, col ->
            col.addView(Ui.text(act, "Select the slot. The data is verified after writing. The slot for the next boot does not change.", 15f, 400, p.muted))
            for (i in 0..1) {
                val n = if (i == 0) "A" else "B"; val c = content[i]; val m = BootInstall.fits(i, c)
                val want = if (patched) BootInstall.Kind.PATCHED else BootInstall.Kind.FACTORY
                val state = "Slot $n" + (if (i == curSlot) " (running)" else "") + ": "
                if (m == null && c != null && (if (patched) c.patchable else c.restorable)) { ownRow(d, col, i, c, patched, state); continue }
                if (m == null) { col.addView(Ui.text(act, state + if (patched) "not possible, ${c?.label ?: "not read yet"}" else "no saved original", 15f, 400, p.muted)); continue }
                if (c?.kind == want) { col.addView(Ui.text(act, state + "already installed", 15f, 400, p.muted)); continue }
                col.addView(Ui.button(act, state + (c?.label ?: "unknown")) {
                    d.dismiss()
                    val warn = when {
                        !patched && i == curSlot -> "\n\nThis is the active slot. Power switches, USB-PD, SSH and boot screens of H30NG are unavailable in this slot after the next restart."
                        patched && i != curSlot && c?.kind == BootInstall.Kind.FACTORY -> "\n\nSlot $n contains the original image and serves as recovery. Keeping one original slot is recommended."
                        else -> "" }
                    Confirm.ask(act, (if (patched) "Install the boot patch in" else "Restore the original boot image of") + " slot $n?$warn", "Write to slot $n") { BootInstall.writeSlot(m, patched, i) }
                }, Ui.lp())
            }
        }
    }

    /** A slot whose image isn't in H30NG's list: patched on this controller, original kept. */
    private fun ownRow(d: android.app.Dialog, col: LinearLayout, i: Int, c: BootInstall.Content, patched: Boolean, state: String) {
        val n = if (i == 0) "A" else "B"
        if (patched && c.kind == BootInstall.Kind.PATCHED) { col.addView(Ui.text(act, state + "already installed", 15f, 400, p.muted)); return }
        col.addView(Ui.button(act, state + c.label) {
            d.dismiss()
            val warn = when {
                !patched && i == curSlot -> "\n\nThis is the active slot. Power switches, USB-PD, SSH and boot screens of H30NG are unavailable in this slot after the next restart."
                !patched || c.own != null -> ""
                c.kind == BootInstall.Kind.MAGISK -> "\n\nMagisk is kept. The current image is backed up first and can be restored."
                else -> "\n\nThis version has not been tested with H30NG. The patch is compatible, but starting has not been verified. The original is backed up first. Keep the other slot unchanged for recovery." }
            Confirm.ask(act, (if (patched) "Install the boot patch in" else "Restore the original boot image of") + " slot $n?$warn", "Write to slot $n") { BootInstall.writeOwn(c, patched, i) }
        }, Ui.lp())
    }

    /** First install from a slot with Magisk: root is asked once, then this slot is copied to the other one and patched there. */
    private fun withMagisk() {
        val go = {
            imgNote.text = "Checking this slot's boot image…"
            Thread {
                val c = BootInstall.content(curSlot)
                act.runOnUiThread {
                    val cur = if (curSlot == 0) "A" else "B"; val other = if (curSlot == 0) "B" else "A"
                    if (c.kind != BootInstall.Kind.MAGISK && c.kind != BootInstall.Kind.FITS) { imgNote.text = "Not possible: ${c.label}"; imgNote.setTextColor(p.warnFg) }
                    else if (BootInstall.overwritten()) { showImage(); Confirm.ask(act, "Reinstall the H30NG boot patch ${BootInstall.patchVersion} in slot $cur?\n\nMagisk is kept. " +
                        "The current image is backed up first. Slot $other remains unchanged.", "Patch slot $cur") { BootInstall.writeOwn(c, true, curSlot) } }
                    else { showImage(); Confirm.ask(act, "Install the H30NG boot patch ${BootInstall.patchVersion} into slot $other?\n\nSlot $other's Android is replaced by a copy of this one, " +
                        "with Magisk and the boot patch. Slot $cur remains unchanged for recovery. This takes a few minutes. Do not switch off the controller.", "Install to slot $other") { BootInstall.writeOwn(c, true, 1 - curSlot, copy = true) } }
                }
            }.start()
        }
        if (BootInstall.bootAccess()) { go(); return }
        if (BootInstall.magiskAppIncomplete()) { imgNote.text = "The Magisk app is not fully installed and cannot grant root access. Connect to the internet and open Magisk to complete the installation, or install the full app, then try again."; imgNote.setTextColor(p.warnFg); return }
        Confirm.ask(act, "H30NG requires root access once to read and write the boot images.\n\nWhen prompted by Magisk, select \"Once\" instead of \"Forever\" and then Grant.", "Continue") {
            imgNote.text = "Waiting for Magisk…"
            Thread { val ok = BootInstall.askRoot(); act.runOnUiThread { if (ok) go() else { imgNote.text = "Root access not granted. If no prompt appeared, open Magisk > Superuser, revoke \"Android System\" and try again."; imgNote.setTextColor(p.warnFg) } } }.start()
        }
    }

    /** The unit's own factory boot images kept by H30NG: export, or import one that was exported before. */
    private fun files(): Unit = dialog("Original boot images on this controller") { d, col ->
        val l = BootInstall.backups()
        col.addView(Ui.text(act, "H30NG stores the original image as soon as it is readable. A factory reset erases this copy; save another copy elsewhere.", 15f, 400, p.muted))
        if (l.isEmpty()) col.addView(Ui.text(act, "None available.", 15f))
        for (m in l) col.addView(Ui.button(act, "Save ${m.build} to Downloads") { d.dismiss(); bg("Saving…") { BootInstall.exportBackup(m) } }, Ui.lp())
        col.addView(Ui.button(act, "Import a saved boot image…") { d.dismiss(); act.pickFile("*/*") { uri -> bg("Importing…") { BootInstall.importBackup(uri) } } }, Ui.lp())
    }
    private fun bg(msg: String, f: () -> String) { imgNote.text = msg; Thread { val r = f(); act.runOnUiThread { showImage(); imgNote.text = r } }.start() }

    private fun dialog(title: String, body: (android.app.Dialog, LinearLayout) -> Unit) {
        val d = android.app.Dialog(act); d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val col = Ui.vbox(act, 12).apply { background = Ui.bg(p.surface, 16f, act, p.border); Ui.pad(this, act, 24, 24) }
        col.addView(Ui.text(act, title, 20f, 700, display = true)); body(d, col)
        col.addView(Ui.button(act, "Cancel") { d.dismiss() }, Ui.lp())
        d.setContentView(col, android.view.ViewGroup.LayoutParams(Ui.dp(act, 560), Ui.WRAP))
        d.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0)); d.show()
    }

    private fun show(r: JSONObject) {
        slotRows.removeAllViews(); seg.removeAllViews()
        if (!r.optBoolean("ok")) {
            running.text = "Slot ${Device.slot} · ${Device.build}"
            note.text = "Slot control not available: ${r.optString("error")}"
            return
        }
        val cur = r.getInt("current"); val next = r.getInt("next"); curSlot = cur
        val slots = r.getJSONArray("slots")
        val curName = slots.getJSONObject(cur).getString("name")
        running.text = "Active slot $curName · ${r.optString("build")}"
        for (i in 0 until slots.length()) {
            val s = slots.getJSONObject(i)
            val row = Ui.hbox(ctx, 10).apply { gravity = Gravity.CENTER_VERTICAL }
            val good = s.getBoolean("bootable")
            row.addView(View(ctx).apply { background = Ui.bg(if (good) p.okFg else p.warnFg, 999f, ctx) },
                LinearLayout.LayoutParams(Ui.dp(ctx, 10), Ui.dp(ctx, 10)))
            val state = listOf(if (good) "bootable" else "not bootable", if (s.getBoolean("successful")) "successful" else "not marked successful")
            row.addView(Ui.text(ctx, "Slot ${s.getString("name")}", 15f, 600), LinearLayout.LayoutParams(Ui.dp(ctx, 80), Ui.WRAP))
            row.addView(Ui.text(ctx, (state + listOfNotNull(content.getOrNull(i)?.label?.ifEmpty { null })).joinToString(" · "), 15f, 400, p.text2), Ui.lp(0, Ui.WRAP, 1f))
            if (i == cur) row.addView(Ui.pill(ctx, "active", Ui.Kind.OK))
            slotRows.addView(row)

            val active = i == next
            val b: TextView = Ui.text(ctx, "Slot ${s.getString("name")}", 15f, 600, if (active) p.onAccent else p.text).apply {
                gravity = Gravity.CENTER; minHeight = Ui.dp(ctx, 48)
                background = if (active) Ui.bg(p.accent, 10f, ctx) else Ui.bg(p.surface2, 10f, ctx, p.border)
                isClickable = true
                setOnClickListener { if (!active) choose(i, s.getString("name"), curName, good) }
            }
            seg.addView(b, Ui.lp(0, Ui.WRAP, 1f))
        }
        note.text = if (next == cur) "The controller starts from the active slot."
                    else "At the next restart the controller starts from slot ${slots.getJSONObject(next).getString("name")}."
    }

    private fun choose(i: Int, name: String, curName: String, bootable: Boolean) {
        if (!bootable) { Toast.makeText(ctx, "Slot $name is not bootable", Toast.LENGTH_LONG).show(); return }
        val q = if (name == curName) "Start from slot $name (the active slot) at the next restart?"
                else "Start from slot $name at the next restart?\n\nSlot $name may contain a different Android build and different settings " +
                     "(apps and data are shared). To return, select slot $curName here, or use fastboot --set-active."
        Confirm.ask(act, q, "Use slot $name") {
            RootClient.call("set_slot", mapOf("slot" to i)) { r ->
                if (!r.optBoolean("ok")) Toast.makeText(ctx, r.optString("error"), Toast.LENGTH_LONG).show()
                load()
            }
        }
    }
}

/** Install progress for the Boot card: the four steps (done / current / to do), one bar over all steps, and a line with
 *  what is happening, the overall percentage and the estimated time left. Data from BootInstall. */
class InstallProgress(ctx: android.content.Context) : LinearLayout(ctx) {
    private val p = Theme.p
    private val steps = Ui.hbox(ctx, 8)
    private val bar = Bar(ctx)
    private val line = Ui.text(ctx, "", 14f, 400, p.text2)
    private val ticker = object : Runnable { override fun run() { if (isAttachedToWindow && visibility == View.VISIBLE) { show(); if (BootInstall.phase != BootInstall.Phase.DONE) postDelayed(this, 1000) } } }

    init {
        orientation = VERTICAL; visibility = View.GONE
        setPadding(0, Ui.dp(ctx, 6), 0, 0)
        addView(steps, Ui.lp()); addView(bar, LayoutParams(Ui.MATCH, Ui.dp(ctx, 10)).apply { topMargin = Ui.dp(ctx, 10) })
        addView(line, Ui.lp().apply { topMargin = Ui.dp(ctx, 8) })
    }

    fun show() {
        val wasHidden = visibility != View.VISIBLE
        visibility = View.VISIBLE
        val cur = BootInstall.step; val failed = BootInstall.phase == BootInstall.Phase.FAILED
        steps.removeAllViews()
        BootInstall.STEPS.forEachIndexed { i, name ->
            val done = i < cur; val now = i == cur && !failed
            val chip = Ui.text(context, (if (done) "✓ " else "${i + 1}  ") + name, 14f, if (now) 600 else 500,
                when { done -> p.okFg; now -> p.onAccent; else -> p.muted }).apply {
                gravity = Gravity.CENTER; setPadding(Ui.dp(context, 12), Ui.dp(context, 6), Ui.dp(context, 12), Ui.dp(context, 6))
                background = when { now -> Ui.bg(p.accent, 999f, context); done -> Ui.bg(p.okBg, 999f, context); else -> Ui.bg(p.surface2, 999f, context, p.border) }
            }
            steps.addView(chip)
        }
        val fin = BootInstall.phase == BootInstall.Phase.DONE
        bar.fraction = if (fin) 1f else BootInstall.overall; bar.invalidate()
        val pct = (BootInstall.overall * 100).toInt()
        val left = BootInstall.secondsLeft()?.let { s -> if (s >= 90) " · about ${(s + 30) / 60} min remaining" else if (s > 10) " · less than 2 min remaining" else " · nearly complete" } ?: ""
        line.text = if (BootInstall.phase == BootInstall.Phase.DONE) BootInstall.message else "${BootInstall.message} · $pct %$left"
        if (wasHidden) { removeCallbacks(ticker); postDelayed(ticker, 1000) }
    }

    class Bar(ctx: android.content.Context) : View(ctx) {
        var fraction = 0f
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: android.graphics.Canvas) {
            val r = height / 2f
            paint.color = Theme.p.surface2; c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
            paint.color = if (fraction >= 1f) Theme.p.okFg else Theme.p.accent
            c.drawRoundRect(0f, 0f, maxOf(height.toFloat(), width * fraction.coerceIn(0f, 1f)), height.toFloat(), r, r, paint)
        }
    }
}
