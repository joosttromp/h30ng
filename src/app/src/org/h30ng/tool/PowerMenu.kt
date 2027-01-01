package org.h30ng.tool

import android.app.Dialog
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.Toast

/** Restart / power off / bootloader / screen off. Each needs the root service; dangerous ones ask once more. */
object PowerMenu {
    fun show(act: MainActivity) {
        val p = Theme.p
        val d = Dialog(act)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val col = Ui.vbox(act, 12).apply {
            background = Ui.bg(p.surface, 16f, act, p.border)
            Ui.pad(this, act, 24, 24)
        }
        col.addView(Ui.text(act, "Power", 22f, 700, display = true))
        col.addView(Ui.text(act, "These options affect the entire controller.", 15f, 400, p.muted))
        fun action(label: String, cmd: String, danger: Boolean, confirm: String?) =
            Ui.button(act, label, danger = danger) {
                val run = {
                    d.dismiss()
                    RootClient.call("power", mapOf("action" to cmd)) { r ->
                        if (!r.optBoolean("ok")) Toast.makeText(act, r.optString("error"), Toast.LENGTH_LONG).show()
                    }
                }
                if (confirm == null) run() else Confirm.ask(act, confirm, label, danger, onYes = run)
            }
        col.addView(action("Screen off", "screen_off", false, null), Ui.lp())
        col.addView(action("Restart", "reboot", false, "Restart the controller now?"), Ui.lp())
        col.addView(action("Restart to bootloader (fastboot)", "bootloader", false,
            "Restart into fastboot? The screen remains black until a PC sends a fastboot command or the power button is held."), Ui.lp())
        col.addView(action("Power off", "poweroff", true, "Switch off the controller now?"), Ui.lp())
        col.addView(Ui.button(act, "Cancel") { d.dismiss() }, Ui.lp())
        d.setContentView(col, ViewGroup.LayoutParams(Ui.dp(act, 420), Ui.WRAP))
        d.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
        d.show()
    }
}

object Confirm {
    fun ask(act: MainActivity, question: String, yes: String, danger: Boolean = false, no: String = "Cancel", onNo: () -> Unit = {}, seconds: Int = 0,
            both: Pair<String, () -> Unit>? = null, onClose: (() -> Unit)? = null, onYes: () -> Unit) {
        val p = Theme.p
        val d = Dialog(act)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val col = Ui.vbox(act, 16).apply {
            background = Ui.bg(p.surface, 16f, act, p.border)
            Ui.pad(this, act, 24, 24)
        }
        col.addView(Ui.text(act, question, 17f, 500))
        // [both]: a longer first choice that does something extra; then the buttons stand below each other
        val row = if (both != null) Ui.vbox(act, 10) else Ui.hbox(act, 12).apply { gravity = Gravity.END }
        val yesB = Ui.button(act, yes, primary = !danger && both == null, danger = danger) { d.dismiss(); onYes() }
        val noB = Ui.button(act, no) { d.dismiss(); onNo() }
        if (both != null) {
            row.addView(Ui.button(act, both.first, primary = true) { d.dismiss(); both.second() }, Ui.lp()); row.addView(yesB, Ui.lp()); row.addView(noB, Ui.lp())
        } else { row.addView(noB); row.addView(yesB) }
        col.addView(row, LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
        d.setContentView(col, ViewGroup.LayoutParams(Ui.dp(act, 420), Ui.WRAP))
        d.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
        if (onClose != null) d.setOnDismissListener { onClose() }
        d.show()
        if (seconds > 0) col.postDelayed({ if (d.isShowing && !act.isDestroyed) d.dismiss() }, seconds * 1000L)
    }
    fun ask(act: MainActivity, question: String, yes: String, onYes: () -> Unit) = ask(act, question, yes, false, onYes = onYes)
}
