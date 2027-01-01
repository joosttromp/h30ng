package org.h30ng.tool

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** Last known state of the internal radio, read in the background for the Link page and the Advanced page. */
private class RadioPoll(val act: MainActivity, val show: (SkyRadio.State?, List<SkyRadio.Signal>, String) -> Unit) {
    @Volatile private var busy = false
    private var s: SkyRadio.State? = null; private var at = 0L
    fun again() { at = 0 }
    @Volatile var temp: Int? = null; var details = false
    fun tick(radioOn: Boolean?) {
        if (busy) return
        if (SkyRadio.Pairing.running) { at = 0; return }
        busy = true
        Thread {
            var sig = emptyList<SkyRadio.Signal>(); var why = ""
            try {
                if (radioOn == false) { s = null; why = "" }
                else if (!RadioTemp.reachable()) { s = null; why = "To manage the radio and air units, set Ethernet to Skydroid radio on the Network page." }
                else { val now = android.os.SystemClock.elapsedRealtime()
                    if (s == null || at == 0L || now - at > 10_000) { s = SkyRadio.read(); at = now }
                    if (s!!.linked) sig = SkyRadio.signal(); SkyRadio.watch(s!!.linked, sig)
                    if (details) temp = RadioTemp.read() }
            } catch (e: Exception) { s = null; why = "The radio does not respond. It needs up to a minute to start." }
            val st = s; act.runOnUiThread { busy = false; show(st, sig, why) }
        }.start()
    }
}
/** By signal to noise and errors. The received strength says little: the air unit lowers its power by itself when the link is good. */
private fun quality(l: List<SkyRadio.Signal>): String? { val snr = l.mapNotNull { it.snr }.maxOrNull() ?: return null; val e = l.mapNotNull { it.errors }.minOrNull() ?: 0
    return (when { snr >= 15 && e < 10 -> "good"; snr >= 7 && e < 30 -> "fair"; else -> "weak" }) + " · SNR $snr dB" }
private fun power(s: SkyRadio.State) = s.ownPower?.let { SkyRadio.mw(it) } ?: "unknown"

/** Link page: the radio's switches, and below them the air unit and the everyday settings. */
class RadioCard(act: MainActivity, head: View, switch: View, private val radioOn: () -> Boolean?) : WorkCard(act, null) {
    private val v = LinkedHashMap<String, TextView>(); private val rows = Ui.vbox(act)
    private val note = Ui.text(act, "", 13f, 400, Theme.p.muted)
    private val pair = Ui.button(act, "Pair") { PairDialog(act) { poll.again(); refresh() } }
    private val list = Ui.button(act, "Air units") { state?.let { AirUnitsDialog(act, it.key) { poll.again(); refresh() } } }
    private val adv = Ui.button(act, "Advanced") { act.show("radio") }
    private var state: SkyRadio.State? = null
    private val sync = Ui.button(act, "Sync radio settings", primary = true) { Confirm.ask(act, "Sync the settings of the controller's radio and the air unit?\n\nThe radios restart and the control link is interrupted, usually for about a minute. Not in flight.", "Sync") {
        RadioSync.start({ redraw() }) { r -> if (r.isNotEmpty()) Toast.makeText(act, r, Toast.LENGTH_LONG).show(); poll.again(); refresh() } } }
    private val syncText = Ui.text(act, "", 13f, 400, Theme.p.muted)
    private var why = ""
    private fun redraw() = show(state, last, why)
    private var last = emptyList<SkyRadio.Signal>()
    private val poll: RadioPoll = RadioPoll(act) { s, sig, why -> show(s, sig, why) }
    init {
        view.addView(head); view.addView(switch); view.addView(rows, Ui.lp())
        val k = listOf("Air unit", "Signal", "Band", "Maximum power")
        k.forEachIndexed { i, s -> val r = Ui.kvRow(act, s, "–", last = i == k.size - 1); v[s] = r.findViewWithTag("value"); rows.addView(r) }
        view.addView(note)
        val b = Ui.hbox(act, 10); for (x in listOf(pair, list, sync, adv)) b.addView(x); view.addView(b); view.addView(syncText); show(null, emptyList(), "")
    }
    override fun refresh() = poll.tick(radioOn())
    fun again() { poll.again(); refresh() }
    private fun show(s: SkyRadio.State?, sig: List<SkyRadio.Signal>, why: String) {
        state = s; last = sig; this.why = why; rows.visibility = if (s == null) View.GONE else View.VISIBLE
        for (b in listOf(pair, list, adv)) { b.isEnabled = s != null; b.alpha = if (s != null) 1f else 0.4f }
        val broken = s != null && SkyRadio.Pairing.interrupted()
        note.text = if (broken) "The last pairing was interrupted. Open Air units to restore the previous pairing, or pair again." else why
        note.setTextColor(if (broken) Theme.p.warnFg else Theme.p.muted); note.visibility = if (note.text.isEmpty()) View.GONE else View.VISIBLE
        RadioSync.update(s) { redrawSync() }; redrawSync()
        if (s == null) return
        v["Air unit"]?.text = (SkyRadio.name(s.key)?.let { "$it · " } ?: "") + if (s.linked) "connected" else "not connected"
        v["Signal"]?.text = quality(sig) ?: "–"
        v["Band"]?.text = SkyRadio.bandName(s.band); v["Maximum power"]?.text = power(s)
    }
    /** Always visible; the text below says why it is enabled. */
    private fun redrawSync() {
        val busy = RadioSync.working.isNotEmpty(); val r = RadioSync.reason(state); val on = r != null && !busy && !RadioFw.busy && !SkyRadio.Pairing.interrupted()
        sync.isEnabled = on; sync.alpha = if (on) 1f else 0.4f
        if (busy) for (b in listOf(pair, list)) { b.isEnabled = false; b.alpha = 0.4f }
        syncText.text = if (busy) RadioSync.working + " Do not switch off the controller or the air unit." else listOfNotNull(RadioSync.failed.ifEmpty { null }, r).joinToString("\n")
        syncText.setTextColor(if (busy) Theme.p.text2 else Theme.p.warnFg); syncText.visibility = if (syncText.text.isEmpty()) View.GONE else View.VISIBLE
    }
}

private fun dialog(act: MainActivity, title: String, w: Int = 560): Pair<android.app.Dialog, LinearLayout> {
    val d = android.app.Dialog(act); d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
    val col = Ui.vbox(act, 14).apply { background = Ui.bg(Theme.p.surface, 16f, act, Theme.p.border); Ui.pad(this, act, 24, 24); addView(Ui.text(act, title, 20f, 700, display = true)) }
    val scroll = android.widget.ScrollView(act); scroll.addView(col)
    d.setContentView(scroll, android.view.ViewGroup.LayoutParams(Ui.dp(act, w), Ui.WRAP)); d.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
    return d to col
}

/** Shows how far the pairing is; it goes on when the screen is left, and stops only with Cancel. */
class PairDialog(private val act: MainActivity, private val closed: () -> Unit) {
    private val made = dialog(act, "Pair an air unit"); private val d = made.first
    private val text = Ui.text(act, "", 15f, 400, Theme.p.text2)
    private val row = Ui.hbox(act, 12).apply { gravity = Gravity.END }
    private var shown: Any? = null
    private val tick = object : Runnable { override fun run() { if (!d.isShowing) return; show(); text.postDelayed(this, 500) } }
    init {
        SkyRadio.Pairing.reset(); made.second.addView(text, Ui.lp()); made.second.addView(row, Ui.lp())
        d.setCanceledOnTouchOutside(false); d.setOnCancelListener { closed() }; d.setOnDismissListener { closed() }
        d.show(); show(); text.post(tick)
    }
    private fun show() {
        val p = SkyRadio.Pairing; val key = p.step to p.message
        if (key == shown) return
        shown = key
        text.text = when (p.step) {
            SkyRadio.Pairing.Step.NONE -> "Switch the air unit on, with its antennas connected, and keep it near the controller.\n\nThe current pairing is no longer active afterwards. A saved air unit can be selected again at any time."
            SkyRadio.Pairing.Step.PREPARE -> "Preparing the radio…"
            SkyRadio.Pairing.Step.WAIT_SET -> "Hold the SET button on the air unit for 2 to 3 seconds, until its light flashes red and blue.\n\nWaiting for the air unit… This can take several minutes."
            SkyRadio.Pairing.Step.NEW_KEY -> "Air unit found. Saving the pairing in the air unit…"
            SkyRadio.Pairing.Step.CONNECT -> "Connecting with the new pairing…"
            else -> p.message }
        row.removeAllViews()
        when {
            p.step == SkyRadio.Pairing.Step.NONE -> { row.addView(Ui.button(act, "Close") { d.dismiss() }); row.addView(Ui.button(act, "Start pairing", primary = true) { p.start(); show() }) }
            p.step == SkyRadio.Pairing.Step.CONNECT -> row.addView(Ui.button(act, "Close") { d.dismiss() })
            p.running -> row.addView(Ui.button(act, "Cancel pairing") { p.cancel(); text.text = "Cancelling…" })
            else -> row.addView(Ui.button(act, "Close", primary = true) { d.dismiss() })
        }
    }
}

/** Saved air units: select, name, remove. */
class AirUnitsDialog(private val act: MainActivity, private var active: String, private val changed: () -> Unit) {
    private val made = dialog(act, "Air units", 640); private val d = made.first
    private val box = Ui.vbox(act); private val note = Ui.text(act, "", 14f, 400, Theme.p.text2)
    private var busy = false
    init {
        made.second.addView(box, Ui.lp()); made.second.addView(note, Ui.lp())
        made.second.addView(Ui.hbox(act, 12).apply { gravity = Gravity.END; addView(Ui.button(act, "Close") { d.dismiss() }) }, Ui.lp())
        d.setOnDismissListener { changed() }; fill(); d.show()
    }
    private fun work(what: String, done: String, f: () -> Unit) {
        if (busy) return
        busy = true; note.text = what
        Thread { val e = try { f(); null } catch (x: Exception) { x.message ?: x.toString() }
            act.runOnUiThread { busy = false; note.text = e?.let { "Not completed: $it" } ?: done; fill() } }.start()
    }
    private fun fill() {
        box.removeAllViews(); val l = SkyRadio.units()
        if (SkyRadio.Pairing.interrupted()) box.addView(Ui.hbox(act, 10).apply { Ui.pad(this, act, 0, 8)
            addView(Ui.text(act, "The last pairing was interrupted.", 15f, 500, Theme.p.warnFg), Ui.lp(0, Ui.WRAP, 1f))
            addView(Ui.button(act, "Restore previous") { work("Restoring…", "The previous pairing is active again.") { SkyRadio.Pairing.restoreOld(); active = SkyRadio.read().key } }) }, Ui.lp())
        for (u in l) box.addView(Ui.hbox(act, 10).apply { Ui.pad(this, act, 0, 8); background = Ui.bottomLine(act)
            addView(Ui.text(act, u.name, 16f, 600, lines = 1), Ui.lp(0, Ui.WRAP, 1f))
            if (u.key == active) addView(Ui.pill(act, "In use", Ui.Kind.OK))
            else addView(Ui.button(act, "Use", primary = true) { work("Switching to ${u.name}…", "${u.name} is selected. It connects when it is switched on.") { SkyRadio.use(u.key); active = u.key } })
            addView(Ui.button(act, "Rename…") { rename(u.name) { n -> SkyRadio.save(n, u.key) } })
            addView(Ui.button(act, "Remove", danger = true) { Confirm.ask(act, "Remove ${u.name}?\n\nIts pairing key is deleted from this list. To use it again, it must be paired again with its SET button.", "Remove", danger = true) {
                work("Removing…", "${u.name} removed.") { SkyRadio.remove(u.key) } } }) }, Ui.lp())
        if (l.none { it.key == active }) box.addView(Ui.hbox(act, 10).apply { Ui.pad(this, act, 0, 8)
            addView(Ui.text(act, "The current pairing is not saved.", 15f, 500), Ui.lp(0, Ui.WRAP, 1f))
            addView(Ui.button(act, "Save…") { rename(SkyRadio.freeName()) { n -> SkyRadio.save(n, active) } }) }, Ui.lp())
        if (l.isEmpty() && note.text.isEmpty()) note.text = "Save the current pairing before you pair another air unit. You can then switch between them without the SET button."
    }
    private fun rename(old: String, f: (String) -> Unit) = inputDialog(act, "Air unit name", "For example the name of the aircraft.", false, null, old) { n -> work("Saving…", "Saved.") { f(n.replace('\n', ' ')) } }
}

/** Technical settings of the internal radio. Opened from the Link page, not in the menu: only useful while this radio is on. */
class RadioPage(act: MainActivity) : Page(act) {
    override val title = "Internal radio"
    override val subtitle = "Advanced settings of the Skydroid radio"
    override fun headerAction(): View = Ui.button(act, "Back to Link") { act.show("link") }
    private val bands = Ui.hbox(act, 8); private val powers = Ui.hbox(act, 8); private val modes = Ui.hbox(act, 8); private val widths = Ui.hbox(act, 8); private val uplinks = Ui.hbox(act, 8); private val shares = Ui.hbox(act, 8)
    private val hop = ToggleRow(act, "Frequency hopping", "") { on -> if (on) work("Switching hopping on…") { SkyRadio.setFixed(null); "" } else { hopBack(); askFixed() } }
    private val aes: ToggleRow = ToggleRow(act, "Encryption (AES)", "") { on -> aesBack()
        ask((if (on) "Switch encryption on?" else "Switch encryption off?\n\nOthers with the same type of radio could then receive video and telemetry.") + "\n\nThe air unit follows by itself. The radio restarts and the control link is interrupted for about a minute.", if (on) "Switch on" else "Switch off", "Setting the encryption. The radio restarts…") { SkyRadio.setEncryption(on); Thread.sleep(15_000); "" } }
    private fun aesBack() { aes.toggle.set((state?.cipher ?: 0) != 0) }
    private fun hopBack() { hop.toggle.set(state?.hopping == true) }
    private val service = Ui.hbox(act, 10); private val fw = RadioFwCard(act); private val airFw = AirFwCard(act) { airAt = 0; link = null }
    private val serial = List(2) { Ui.hbox(act, 8) }; private var air: SkyRadio.AirInfo? = null; private var airShown = ""; private var airAt = 0L; private var airBusy = false
    private val outputs = Ui.hbox(act, 8); private val outNote = Ui.text(act, "", 13f, 400, Theme.p.muted)
    private val airNote = Ui.text(act, "", 14f, 400, Theme.p.text2)
    private val restartAir = Ui.button(act, "Restart air unit") { ask("Restart the air unit?\n\nThe control link, video and telemetry are interrupted for about a minute. Not in flight.", "Restart", "Restarting the air unit…") { SkyRadio.restartAirUnit(); airAt = 0; "" } }
    /** Read once per connection, and again after a change. */
    private fun air(linked: Boolean) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (AirFw.busy) return; if (!linked) { air = null; link = null; airAt = 0 } else if (!airBusy && !busy && !SkyRadio.Pairing.running && (airAt == 0L || air == null && now - airAt > 15_000)) { airBusy = true; airAt = now
            Thread { val a = try { SkyRadio.airUnit() } catch (e: Exception) { null }; act.runOnUiThread { airBusy = false; air = a; airShow(linked) } }.start() }
        airShow(linked)
    }
    private var heatAt = 0L; private var heatBusy = false
    /** In its own thread: an air unit that answers late must not hold up the signal values. */
    private fun airHeat(linked: Boolean) {
        val now = android.os.SystemClock.elapsedRealtime(); val t = v["Radio temperature "] ?: return; val tx = v["Transmit power"] ?: return
        if (!linked) { t.text = "–"; tx.text = "–"; heatAt = 0; linkShow(); return }
        if (heatBusy || busy || SkyRadio.Pairing.running || RadioFw.busy || AirFw.busy || heatAt != 0L && now - heatAt < 5_000) return
        heatBusy = true; heatAt = now; val mine = air?.controller?.startsWith("H30NG") == true
        Thread { val l = if (mine) SkyRadio.airLink() else null; act.runOnUiThread { link = l; linkAt = System.currentTimeMillis(); linkShow(); airShow(state?.linked == true) }
            val c = SkyRadio.airTemp(); val w = SkyRadio.airTransmit(); act.runOnUiThread { heatBusy = false; val on = state?.linked == true
            t.text = if (c != null && on) "$c °C" else "–"; tx.text = if (w != null && on) SkyRadio.mwExact(w) else "–" } }.start()
    }
    private var link: AirLink? = null; private var linkAt = 0L
    private val linkCard: LinearLayout by lazy { table("Received by the air unit", listOf("Link quality", "Antenna 1 ", "Antenna 2 ", "SNR", "Longest gap between stick frames", "Gaps over 100 ms", "Counted since")).apply {
        addView(Ui.button(ctx, "Reset counters") { work("Resetting the counters…") { SkyRadio.resetAirCounters(); heatAt = 0; "" } }, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP)); visibility = View.GONE } }
    private fun linkShow() {
        val l = link?.takeIf { state?.linked == true }; linkCard.visibility = if (l == null) View.GONE else View.VISIBLE; if (l == null) return
        fun set(k: String, t: String, warn: Boolean = false) { v[k]?.text = t; v[k]?.setTextColor(if (warn) Theme.p.warnFg else Theme.p.text) }
        fun clock(ms: Long) = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date(linkAt - l.up + ms))
        set("Link quality", "${l.quality} %", l.quality < 95); for (i in 0..1) set("Antenna ${i + 1} ", l.rssi.getOrNull(i)?.let { "$it dBm" } ?: "–"); set("SNR", l.snr?.let { "$it dB" } ?: "–")
        set("Longest gap between stick frames", if (l.frames == 0L) "–" else "${l.gap} ms" + if (l.gap > 100) " at ${clock(l.gapAt)}" else "", l.gap > 100); set("Gaps over 100 ms", "${l.gaps}", l.gaps > 0); set("Counted since", clock(l.from))
    }
    private fun airShow(linked: Boolean) {
        val a = air; val locked = link?.armed == true; airFw.update(a?.controller, link?.armed); val key = "$locked $linked $airBusy $busy ${a?.controller} ${a?.radio} ${a?.serial} ${a?.output}"; if (key == airShown) return
        airShown = key; v["Controller firmware"]?.text = a?.controller ?: "–"; v["Radio firmware "]?.text = a?.radio?.ifEmpty { null } ?: "–"
        airNote.text = if (!linked) "Not connected" else if (a == null) (if (airBusy) "Reading…" else "The air unit does not answer yet") else if (locked) "The aircraft is armed. Output, serial ports and restart are locked until it is disarmed." else ""; airNote.setTextColor(if (locked) Theme.p.warnFg else Theme.p.text2); airNote.visibility = if (airNote.text.isEmpty()) View.GONE else View.VISIBLE
        (a != null && !locked).let { restartAir.isEnabled = it; restartAir.alpha = if (it) 1f else 0.4f }
        val o = a?.output; outputs.removeAllViews()
        for ((k, name) in SkyRadio.OUTPUTS) outputs.addView(button(name, o != null && !locked, o == k) { ask("Switch the output to $name?\n\nThe flight controller immediately loses its stick input on the present output. Not in flight." + (if (k == "CRSFNC") "\n\nThe NC plug requires wires inside the air unit." else ""), "Switch", "Switching the output…") { try { SkyRadio.setAirOutput(k) } catch (e: SkyRadio.MaybeArmed) { act.runOnUiThread { sureOutput(k, name) } }; airAt = 0; "" } }
            .apply { Ui.pad(this, ctx, 4, 0) }, Ui.lp(0, Ui.WRAP, 1f))
        outNote.text = if (a != null && o == null) "Requires the H30NG air unit firmware" else "Only the selected output works"
        for (p in 0..1) { val free = p == 0 || o != "CRSF1"; serial[p].removeAllViews(); val cur = a?.serial?.getOrNull(p); val l = listOf(3, 4, 6, 8, 9).let { if (cur != null && cur !in it) (it + cur).sorted() else it }
            for (i in l) serial[p].addView(button("${SkyRadio.SPEEDS[i]}", cur != null && free && !locked, cur == i && free) { ask("Set serial port $p to ${SkyRadio.SPEEDS[i]} baud?\n\nThe flight controller must use the same speed. The connection on this port is interrupted.", "Set", "Setting the serial port…") { SkyRadio.setSpeed(p, i); airAt = 0; "" } }
                .apply { Ui.pad(this, ctx, 4, 0) }, Ui.lp(0, Ui.WRAP, 1f)) }
    }
    private val note = Ui.text(act, "Reading…", 14f, 400, Theme.p.text2)
    private val v = HashMap<String, TextView>()
    private var state: SkyRadio.State? = null; private var busy = false; private var shown = ""; private var n = 0
    private val poll: RadioPoll = RadioPoll(act) { s, sig, why -> show(s, sig, why) }.apply { details = true }

    private fun choice(t: String, sub: String, b: LinearLayout) = Ui.vbox(ctx, 8).apply { Ui.pad(this, ctx, 0, 10)
        addView(Ui.text(ctx, t, 15f, 600)); addView(Ui.text(ctx, sub, 13f, 400, Theme.p.muted)); addView(b) }
    private fun table(t: String, k: List<String>) = Ui.card(ctx).apply { addView(Ui.h2(ctx, t))
        k.forEachIndexed { i, s -> val r = Ui.kvRow(ctx, s, "–", last = i == k.size - 1); v[s] = r.findViewWithTag("value"); addView(r) } }
    private fun row(a: String, b: String, c: String, head: Boolean = false) = Ui.hbox(ctx, 8).apply { Ui.pad(this, ctx, 0, 4); background = Ui.bottomLine(ctx)
        for ((t, w) in listOf(a to 1f, b to 0.9f, c to 1.4f)) addView(Ui.text(ctx, t, 13f, if (head) 600 else 400, if (head) Theme.p.muted else Theme.p.text), Ui.lp(0, Ui.WRAP, w)) }
    override fun build(): View {
        val c = Ui.card(ctx); c.addView(Ui.h2(ctx, "Radio"))
        c.addView(choice("Band", "The antennas of the controller and the air unit must support it. The radio restarts; the air unit follows by itself", bands))
        c.addView(choice("Maximum power", "Of the controller", powers))
        c.addView(Ui.text(ctx, "The controller always transmits at this power. The air unit sets its own power to what the link needs, up to 500 mW.", 13f, 400, Theme.p.muted)); c.addView(note)
        val ch = Ui.card(ctx); ch.addView(Ui.h2(ctx, "Channel"))
        ch.addView(choice("Link mode", "Presets for the bandwidth and the airtime", modes))
        ch.addView(choice("Downlink bandwidth", "Video and telemetry from the air unit. Narrower reaches further and carries less data", widths))
        ch.addView(choice("Uplink bandwidth", "Sticks and commands to the air unit. Narrower reaches further and carries less data", uplinks))
        ch.addView(choice("Airtime", "Downlink (video, telemetry) / uplink (sticks, commands)", shares)); ch.addView(hop.view); ch.addView(aes.view)
        val sv = Ui.card(ctx); sv.addView(Ui.h2(ctx, "Service")); sv.addView(service)
        service.addView(Ui.button(ctx, "Restart radio") { ask("Restart the internal radio?\n\nThe control link is interrupted for about a minute.", "Restart", "Restarting the radio…") { SkyRadio.restart(); Thread.sleep(15_000); "" } })
        service.addView(Ui.button(ctx, "Restore defaults") { ask("Restore the default settings?\n\n2.4 GHz, 25 mW, link mode Standard, frequency hopping on. The pairing is kept. The control link is interrupted for about a minute.", "Restore", "Restoring the default settings…") { SkyRadio.defaults(); Thread.sleep(15_000); "" } })
        val left = Ui.vbox(ctx, 20); for (x in listOf(c, ch, fw.view, airFw.view)) left.addView(x, Ui.lp())
        val au = table("Air unit", listOf("Controller firmware", "Radio firmware ", "Transmit power", "Radio temperature ")); for (i in 0..1) au.addView(choice("Serial port $i", if (i == 0) "Baud rate. For MAVLink, the same as on the flight controller" else "Baud rate", serial[i]))
        au.addView(Ui.vbox(ctx, 8).apply { Ui.pad(this, ctx, 0, 10); addView(Ui.text(ctx, "Flight controller output", 15f, 600)); addView(outNote); addView(outputs)
            addView(row("Output", "Connect to", "Modification", true)); addView(row("SBUS", "SBUS plug", "None")); addView(row("SBUS, not inverted", "NC plug, TX", "Wires inside the air unit")); addView(row("CRSF serial 1", "TX1 / RX1", "None")); addView(row("CRSF NC plug", "NC plug", "Wires inside the air unit"))
            addView(Ui.text(ctx, "CRSF also receives telemetry from the flight controller. With CRSF on serial 1, MAVLink can use serial port 0. SBUS selected: both SBUS signals are active. Without the inverter (B13H), only the one on the NC plug works.", 13f, 400, Theme.p.muted))
            addView(Ui.text(ctx, "SBUS, not inverted: do not connect it to ArduPilot. It reads wrong stick values from it. Use CRSF there.", 13f, 400, Theme.p.warnFg)) }, Ui.lp())
        au.addView(airNote); au.addView(restartAir, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP))
        val right = Ui.vbox(ctx, 20)
        right.addView(table("Signal details", listOf("Antenna 1", "Antenna 2", "Frequency", "Errors", "Distance")), Ui.lp()); right.addView(linkCard, Ui.lp())
        right.addView(table("Status", listOf("Air unit", "Maximum power", "Downlink bandwidth", "Uplink bandwidth", "Frequency hopping", "Radio firmware", "Transmit power ", "Radio temperature")), Ui.lp()); right.addView(au, Ui.lp()); right.addView(sv, Ui.lp())
        return Ui.hbox(ctx, 20).apply { gravity = Gravity.TOP; addView(left, Ui.lp(0, Ui.WRAP, 1f)); addView(right, Ui.lp(0, Ui.WRAP, 1f)) }
    }
    override fun refresh() { if (!busy && n++ % 2 == 0) poll.tick(null) }
    override fun changed() { shown = ""; airAt = 0; poll.again(); if (!busy) poll.tick(null) }

    private fun show(s: SkyRadio.State?, sig: List<SkyRadio.Signal>, why: String) {
        if (busy) return
        state = s; fw.update(s, air?.modem)
        note.text = if (s == null) why else ""; note.setTextColor(Theme.p.text2)
        val key = "${s?.band} ${s?.ownPower} ${s?.bandwidth} ${s?.split} ${s?.up}"
        if (key != shown) { shown = key; bands.removeAllViews(); powers.removeAllViews(); modes.removeAllViews(); widths.removeAllViews(); uplinks.removeAllViews(); shares.removeAllViews();
            for ((b, name) in SkyRadio.BANDS) bands.addView(button(name, s != null, s?.band == b) { askBand(b, name) })
            for (p in SkyRadio.POWERS) powers.addView(button(SkyRadio.mw(p), s != null, s?.ownPower == p, again = !SkyRadio.holds(p)) { askPower(p) }.apply { Ui.pad(this, ctx, 4, 0) }, Ui.lp(0, Ui.WRAP, 1f))   // equal widths: "500 mW" must stay on one line
            val w0 = s?.bandwidth?.takeIf { w -> SkyRadio.WIDTHS.any { it.first == w } } ?: 3; val t0 = s?.split.takeIf { it == 3 } ?: 0; val u0 = s?.up ?: 0
            for (m in SkyRadio.modes(s?.band ?: 8)) modes.addView(button(m.name, s != null, s != null && m.matches(s)) { askChannel("link mode to ${m.name}", m.width, m.split, m.up) })
            for ((w, name) in SkyRadio.WIDTHS) { val u = SkyRadio.uplink(w, t0, u0); widths.addView(button(name, s != null, s?.bandwidth == w) { askChannel("downlink bandwidth to $name" + also(u, u0), w, t0, u) }) }
            for ((u, name) in SkyRadio.UPLINKS) uplinks.addView(button(name, s != null && SkyRadio.allowed(w0, u), s?.up == u) { askChannel("uplink bandwidth to $name", w0, t0, u) }.apply { Ui.pad(this, ctx, 4, 0) }, Ui.lp(0, Ui.WRAP, 1f))
            for ((t, name) in SkyRadio.SHARES) { val u = SkyRadio.uplink(w0, t, u0, newSplit = true); shares.addView(button(name, s != null, s?.split == t) { askChannel("airtime to $name" + also(u, u0), w0, t, u) }) } }
        aes.toggle.isEnabled = s?.cipher != null; aesBack(); aes.sub.text = when (s?.cipher) { null -> "–"; 0 -> "Off. Video and telemetry are sent unencrypted"; 2 -> "On. The air unit follows by itself"; else -> "On, with another method than AES" }
        hop.toggle.isEnabled = s?.hopping != null; hop.toggle.set(s?.hopping == true)
        hop.sub.text = if (s?.hopping == false) "Off · fixed at ${s.fixed?.let { "%.1f MHz".format(java.util.Locale.US, it) } ?: "one frequency"}" else "Changes the frequency to avoid interference"
        for (i in 0 until service.childCount) service.getChildAt(i).let { it.isEnabled = s != null; it.alpha = if (s != null) 1f else 0.4f }
        fun set(k: String, t: String?) { v[k]?.text = if (t.isNullOrEmpty()) "–" else t }
        for (a in 1..2) set("Antenna $a", (sig.firstOrNull { it.antenna == a } ?: sig.getOrNull(a - 1))?.let { "${it.rsrp} dBm" + (it.snr?.let { x -> " · SNR $x dB" } ?: "") })
        set("Frequency", sig.firstOrNull()?.mhz?.let { "%.1f MHz".format(java.util.Locale.US, it) })
        set("Errors", sig.firstOrNull()?.errors?.let { "$it %" }); set("Transmit power ", sig.firstOrNull()?.transmit?.let { SkyRadio.mwExact(it) }); set("Radio temperature", if (s != null) poll.temp?.let { "$it °C" } else null)
        set("Distance", sig.firstOrNull()?.metres?.let { if (it < 100) "less than 100 m" else "$it m" })
        air(s?.linked == true); airHeat(s?.linked == true); set("Air unit", s?.let { (SkyRadio.name(it.key)?.let { x -> "$x · " } ?: "") + if (it.linked) "connected" else "not connected" })
        set("Maximum power", s?.ownPower?.let { SkyRadio.mw(it) })
        set("Downlink bandwidth", SkyRadio.widthName(s?.bandwidth)); set("Uplink bandwidth", SkyRadio.widthName(s?.up))
        set("Frequency hopping", s?.hopping?.let { if (it) "on" else "off" }); set("Radio firmware", s?.version)
    }
    /** What changes along, for the question. */
    private fun also(u: Int, now: Int) = if (u == now) "" else " and the uplink bandwidth to ${SkyRadio.widthName(u)}"
    private fun button(t: String, on: Boolean, sel: Boolean, again: Boolean = false, f: () -> Unit) = Ui.button(ctx, t, primary = sel) { if ((!sel || again) && !busy) f() }.apply { isEnabled = on; if (!on) alpha = 0.4f }
    private fun ask(q: String, yes: String, what: String, f: () -> String) = Confirm.ask(act, q, yes) { work(what, f) }
    private fun sureOutput(k: String, name: String) = Confirm.ask(act, "The flight controller does not report whether it is armed.\n\nSwitch the output to $name only if the motors are off.", "Motors are off, switch", danger = true) { work("Switching the output…") { SkyRadio.setAirOutput(k, true); airAt = 0; "" } }
    private fun askChannel(what: String, w: Int, t: Int, u: Int) = ask("Set the $what?\n\nThe control link is interrupted for a few seconds.", "Set", "Setting the channel…") { SkyRadio.setChannel(w, t, u); "" }
    private fun askFixed() { val r = state?.let { SkyRadio.range(it.band) } ?: return
        inputDialog(act, "Fixed frequency", "In MHz, $r. Without hopping, the link cannot avoid interference on this frequency.", false, null, state?.fixed?.toString().orEmpty()) { t ->
            val f = t.trim().replace(',', '.').toDoubleOrNull()
            if (f == null) Toast.makeText(act, "Enter a frequency in MHz.", Toast.LENGTH_LONG).show() else work("Setting the frequency…") { SkyRadio.setFixed(f); "" } } }
    private fun askBand(b: Int, name: String) = Confirm.ask(act, "Set the band to $name?\n\n" + (state?.let { SkyRadio.follows(it, b) }?.let { "The uplink bandwidth changes to ${SkyRadio.widthName(it)}, which is Standard in this band. " } ?: "") + "The radio restarts and the control link is interrupted for about a minute.", "Set $name") {
        work("Setting the band. The radio restarts…") { SkyRadio.setBand(b); Thread.sleep(15_000); "" } }
    private fun askPower(p: Int) = Confirm.ask(act, "Set the maximum power of the controller to ${SkyRadio.mw(p)}?\n\nThe control link is interrupted for a few seconds.", "Set ${SkyRadio.mw(p)}") {
        work("Setting the power…") { val own = SkyRadio.setPower(p); if (own == p) "" else "The radio reports ${own?.let { SkyRadio.mw(it) } ?: "unknown"}." } }
    private fun work(what: String, f: () -> String) {
        busy = true; note.text = what; note.setTextColor(Theme.p.text2)
        Thread { val r = try { f() } catch (e: Exception) { "Not completed: ${e.message ?: e}" }
            act.runOnUiThread { busy = false; shown = ""; poll.again(); if (r.isNotEmpty()) Toast.makeText(act, r, Toast.LENGTH_LONG).show(); if (act.isCurrent(this)) poll.tick(null) } }.start()
    }
}
