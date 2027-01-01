package org.h30ng.tool

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.h30ng.root.Mcu
import org.json.JSONObject

/** Base for pages that show h30ngd status: polls "status" every 2 s and hands it to update(). */
abstract class StatusPage(act: MainActivity) : Page(act) {
    private var inFlight = false
    private var tick = 0
    protected var last: JSONObject? = null
    override fun refresh() {
        if (tick++ % 2 != 0 || inFlight) return
        inFlight = true
        RootClient.call("status") { r -> inFlight = false; if (r.optBoolean("ok")) last = r; update(r) }
    }
    abstract fun update(r: JSONObject)
    fun forceRefresh() { tick = 0; refresh() }
    override fun changed() = forceRefresh()

    /** One switch row with Now and At boot toggles, backed by h30ngd "set"/"setboot". */
    inner class SwitchRow(val key: String, label: String, sub: String, val confirmOff: String? = null, last: Boolean = false) {
        val now = Toggle(ctx); val boot = Toggle(ctx)
        val subView: TextView = Ui.text(ctx, sub, 13f, 400, Theme.p.muted)
        val view: LinearLayout = Ui.hbox(ctx, 16).apply {
            val t = Ui.vbox(ctx, 2)
            t.addView(Ui.text(ctx, label, 15f, 500)); t.addView(subView)
            addView(t, Ui.lp(0, Ui.WRAP, 1f))
            addView(center(now)); addView(center(boot))
            Ui.pad(this, ctx, 0, 10)
            if (!last) background = Ui.bottomLine(ctx)
        }
        private fun center(t: Toggle) = android.widget.FrameLayout(ctx).apply {
            addView(t, android.widget.FrameLayout.LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.CENTER))
            layoutParams = LinearLayout.LayoutParams(Ui.dp(ctx, 80), Ui.WRAP)
        }
        init {
            now.isEnabled = false; boot.isEnabled = false
            now.onChange = { v ->
                if (!v && confirmOff != null) Confirm.ask(act, confirmOff, "Switch off", true) { send("set", v, now) }.also { now.set(true) }
                else send("set", v, now)
            }
            boot.onChange = { v -> send("setboot", v, boot) }
        }
        private fun send(cmd: String, v: Boolean, t: Toggle) {
            t.set(v, true)
            RootClient.call(cmd, mapOf("switch" to key, "on" to v)) { r ->
                if (!r.optBoolean("ok")) { Toast.makeText(ctx, r.optString("error"), Toast.LENGTH_LONG).show(); t.set(!v, true) }
                else if (key == "eth" && cmd == "set" && !v) Confirm.ask(act, "Ethernet is off. Keep it off? Without confirmation it is switched on again after 60 seconds.",
                    "Keep off", no = "Switch on", onNo = { send("set", true, now) }, seconds = 59) { Switches.keepEthOff() }
                forceRefresh()
            }
        }
        fun apply(o: JSONObject?) {
            val free = o?.optBoolean("free") == true
            now.isEnabled = free; boot.isEnabled = o?.optBoolean("boot_free") == true
            if (free) now.set(o!!.optBoolean("now"))
            if (o != null) boot.set(o.optBoolean("boot"))
            if (o != null && !free) subView.text = "H30NG boot patch required"
        }
    }

    fun switchHeader(title: String): View = Ui.hbox(ctx, 16).apply {
        addView(Ui.h2(ctx, title), Ui.lp(0, Ui.WRAP, 1f))
        for (s in listOf("Now", "At boot")) addView(Ui.text(ctx, s, 13f, 600, Theme.p.muted).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(Ui.dp(ctx, 80), Ui.WRAP))
    }

    fun offline(r: JSONObject): Boolean {
        if (r.optBoolean("ok")) return false
        setSub(if (r.optBoolean("offline")) "H30NG is not installed as a system app." else r.optString("error"))
        return true
    }
}

class LinkPage(act: MainActivity) : StatusPage(act) {
    override val title = "Link"
    override val subtitle = "Control link, internal radio, MAVLink and video sharing"
    private lateinit var radio: SwitchRow
    private lateinit var trainer: TextView
    private lateinit var radioCard: RadioCard
    override fun changed() { super.changed(); loadOutput(); radioCard.again() }

    override fun build(): View {
        val p = Theme.p
        val row = Ui.hbox(ctx, 20).apply { gravity = Gravity.TOP }
        radio = SwitchRow("radio", "Internal radio", "For Skydroid air units. Not required for ELRS/mLRS. Uses more than 1 W")
        radioCard = RadioCard(act, switchHeader("Internal Skydroid radio"), radio.view) { radioOn }; val c = radioCard.view
        val left = Ui.vbox(ctx, 20); left.addView(c, Ui.lp()); left.addView(VideoCard(act) { radioOn }.view, Ui.lp())
        val right = Ui.vbox(ctx, 20)
        row.addView(left, Ui.lp(0, Ui.WRAP, 1.2f))

        val t = Ui.card(ctx, gapDp = 8)
        t.addView(Ui.h2(ctx, "Stick output"))
        t.addView(Ui.text(ctx, "Destination for the stick channels", 14f, 400, p.muted))
        outBox = Ui.vbox(ctx, 8)
        t.addView(outBox, Ui.lp())
        outNote = Ui.text(ctx, "Reading…", 14f, 400, p.text2)
        t.addView(outNote)
        t.addView(Ui.text(ctx, "ELRS / mLRS module settings: Lua scripts page. Requires stick output Trainer jack: CRSF.", 14f, 400, p.muted))
        right.addView(t, Ui.lp()); right.addView(MavCard(act) { radioOn }.view, Ui.lp()); row.addView(right, Ui.lp(0, Ui.WRAP, 1f))
        loadOutput()
        return row
    }

    private lateinit var outBox: LinearLayout
    private lateinit var outNote: TextView
    private var radioOn: Boolean? = null

    private fun loadOutput() {
        RootClient.call("mcu_info") { r ->
            val ng = r.optJSONObject("ng")
            when {
                ng != null -> showOutput(ng, r.optJSONObject("ng_info")?.optInt("body_len") ?: 0)
                ctx.getSharedPreferences("h30ng", 0).getBoolean("mcu_ng", false) ->
                    RootClient.call("mcu_ng_read") { x ->
                        if (x.optBoolean("ok")) showOutput(x.getJSONObject("settings"), x.optJSONObject("info")?.optInt("body_len") ?: 0)
                        else outNote.text = x.optString("error")
                    }
                else -> {
                    outBox.removeAllViews()
                    outNote.text = "Skydroid stick firmware: output to the internal radio" +
                        (r.optString("trainer_mode").takeIf { it.isNotEmpty() }?.let { "; trainer jack mode $it" } ?: "") +
                        ". Selecting the output requires H30NG stick firmware."
                }
            }
        }
    }

    private fun showOutput(ng: JSONObject, bodyLen: Int) {
        val p = Theme.p
        val out = ng.optInt("output")
        outBox.removeAllViews()
        val canRadio = bodyLen >= 200
        for ((v, label, sub) in listOf(Triple(0, "Trainer jack: CRSF", "ELRS / mLRS module"),
                                         Triple(1, "Internal Skydroid radio", "For a Skydroid air unit; the internal radio must be on"))) {
            val r = Ui.hbox(ctx, 12).apply { gravity = Gravity.CENTER_VERTICAL }
            val txt = Ui.vbox(ctx, 2)
            txt.addView(Ui.text(ctx, label, 15f, 600)); txt.addView(Ui.text(ctx, sub, 13f, 400, p.muted))
            r.addView(txt, Ui.lp(0, Ui.WRAP, 1f))
            val b = Ui.button(ctx, if (v == out) "In use" else "Select", primary = v == out) { if (v != out) switchOutput(v) }
            if (v == 1 && !canRadio) { b.isEnabled = false; b.alpha = 0.4f }
            r.addView(b)
            outBox.addView(r, Ui.lp())
            if (v == 0 && out == 0 && Mcu.hasSpeed()) outBox.addView(speedRow(ng.optInt("speed")), Ui.lp())
        }
        outNote.text = if (!canRadio) "Output to the internal radio requires H30NG stick firmware 0.8 or newer." else
            if (out == 1 && radioOn == false) "The internal radio is off. The air unit receives no control signal until it is switched on." else ""
        outNote.setTextColor(if (out == 1 && radioOn == false) p.warnFg else p.text2)
    }

    private val speeds = listOf("400k", "921k", "1.87M")

    private fun speedRow(now: Int): View {
        val r = Ui.hbox(ctx, 8).apply { gravity = Gravity.CENTER_VERTICAL }
        r.addView(Ui.text(ctx, "Baud rate", 15f, 500, Theme.p.text2), Ui.lp(0, Ui.WRAP, 1f))
        speeds.forEachIndexed { i, s -> r.addView(Ui.button(ctx, s, primary = i == now) { if (i != now) switchSpeed(i) }) }
        return r
    }

    private fun switchSpeed(i: Int) {
        Confirm.ask(act, "Set the trainer jack baud rate to ${speeds[i]}?\n\nThe control link is interrupted and a connected module may enter failsafe. " +
            "ELRS modules detect the new baud rate automatically. mLRS modules must be restarted.\n\nThe current settings are backed up first.", "Set ${speeds[i]}") {
            outNote.text = "Saving…"
            RootClient.call("mcu_ng_speed", mapOf("speed" to i)) { r ->
                if (r.optBoolean("ok")) showOutput(r.getJSONObject("settings"), r.optJSONObject("info")?.optInt("body_len") ?: 0)
                else { outNote.text = "Baud rate not changed: " + r.optString("error"); outNote.setTextColor(Theme.p.warnFg) }
            }
        }
    }

    private fun switchOutput(v: Int) {
        val toRadio = v == 1
        // The radio module can be switched along with it: on for the built-in radio, off for the jack.
        val along = radioOn != null && radioOn != toRadio
        val msg = (if (toRadio) "Set the stick output to the internal Skydroid radio?\n\nCRSF output on the trainer jack stops immediately. " +
            "A connected module will enter failsafe." + (if (along) "\n\nThe internal radio is off. The air unit receives no control signal while it is off." else "")
            else "Set the stick output to the trainer jack (CRSF)?\n\nOutput to the internal radio stops immediately. A Skydroid air unit will enter failsafe." +
                (if (along) "\n\nThe internal radio is still on. It is not required without a Skydroid air unit." else "")) +
            (if (along) "\n\n${if (toRadio) "Enabling" else "Disabling"} the radio also applies after a restart." else "") + "\n\nThe current settings are backed up first."
        Confirm.ask(act, msg, if (along) "Switch output only" else "Switch",
            both = if (along) (if (toRadio) "Switch & Enable internal radio" else "Switch & Disable internal radio") to { doSwitch(v, toRadio) } else null) { doSwitch(v, null) }
    }

    /** [radio]: also switch the radio module on or off, but only after the output really changed. */
    private fun doSwitch(v: Int, radio: Boolean?) {
        outNote.text = "Saving…"
        RootClient.call("mcu_ng_output", mapOf("output" to v)) { r ->
            if (!r.optBoolean("ok")) { outNote.text = "Output not changed: " + r.optString("error"); outNote.setTextColor(Theme.p.warnFg); return@call }
            fun done() = showOutput(r.getJSONObject("settings"), r.optJSONObject("info")?.optInt("body_len") ?: 0)
            if (radio == null) { done(); return@call }
            RootClient.call("set", mapOf("switch" to "radio", "on" to radio)) { a -> RootClient.call("setboot", mapOf("switch" to "radio", "on" to radio)) { b ->
                if (a.optBoolean("ok")) radioOn = radio
                done()
                val bad = listOf(a, b).firstOrNull { !it.optBoolean("ok") }
                if (bad != null) { outNote.text = "Stick output changed, but the internal radio could not be switched: " + bad.optString("error"); outNote.setTextColor(Theme.p.warnFg) }
                forceRefresh()
            } }
        }
    }

    override fun update(r: JSONObject) {
        if (offline(r)) return
        radio.apply(r.optJSONObject("switches")?.optJSONObject("radio"))
        r.optJSONObject("switches")?.optJSONObject("radio")?.let { radioOn = if (it.optBoolean("free")) it.optBoolean("now") else null }
        setSub(subtitle)
    }
}

class PowerPage(act: MainActivity) : StatusPage(act) {
    override val title = "Power & charging"
    override val subtitle = "Battery, chargers and power switches"
    private val gauge = HashMap<String, TextView>()
    private val chg = HashMap<String, TextView>()
    private lateinit var pdToggle: Toggle
    private val rows = ArrayList<SwitchRow>()
    override fun changed() = act.renew()

    override fun build(): View {
        val col = Ui.vbox(ctx, 20)
        val top = Ui.hbox(ctx, 20).apply { gravity = Gravity.TOP }
        val b = Ui.card(ctx)
        b.addView(Ui.h2(ctx, "Battery (gauge)"))
        val gk = listOf("Charge", "Voltage", "Current", "Temperature", "Cycles", "Health", "Status")
        gk.forEachIndexed { i, k -> val r = Ui.kvRow(ctx, k, "–", last = i == gk.size - 1); gauge[k] = r.findViewWithTag("value"); b.addView(r) }
        top.addView(b, Ui.lp(0, Ui.WRAP, 1f))

        val c = Ui.card(ctx)
        c.addView(Ui.h2(ctx, "Chargers & USB"))
        val pdRow = Ui.hbox(ctx, 12)
        val pdt = Ui.vbox(ctx, 2)
        pdt.addView(Ui.text(ctx, "USB-PD 9 V service", 15f, 500))
        val pdSub = Ui.text(ctx, "–", 13f, 400, Theme.p.muted); pdt.addView(pdSub); chg["pdsub"] = pdSub
        pdRow.addView(pdt, Ui.lp(0, Ui.WRAP, 1f))
        pdToggle = Toggle(ctx).apply { isEnabled = false }
        pdToggle.onChange = { v -> RootClient.call("set", mapOf("switch" to "pd", "on" to v)) { forceRefresh() } }
        pdRow.addView(pdToggle); Ui.pad(pdRow, ctx, 0, 10); pdRow.background = Ui.bottomLine(ctx)
        c.addView(pdRow)
        if (PdLevel.supported()) c.addView(pdLevelRow())
        val ck = listOf("USB port", "Type-C", "PD contract", "Main charger", "Second charger")
        ck.forEachIndexed { i, k -> val r = Ui.kvRow(ctx, k, "–", last = i == ck.size - 1); chg[k] = r.findViewWithTag("value"); c.addView(r) }
        top.addView(c, Ui.lp(0, Ui.WRAP, 1f))
        col.addView(top)

        val s = Ui.card(ctx)
        s.addView(switchHeader("Power switches"))
        rows += SwitchRow("radio", "Internal Skydroid radio", "Not required for ELRS/mLRS. Uses more than 1 W")
        rows += SwitchRow("mcu", "Stick controller", "Sticks, switches and trainer jack output",
            "Switch off the stick controller? Sticks and trainer jack output are disabled until it is switched on again.")
        rows += SwitchRow("fan", "Fan", "Present on MIPI units only")
        rows += SwitchRow("usba", "USB-A port", "5 V supply for USB-A devices")
        rows += SwitchRow("speaker", "Speaker amplifier", "Audio output")
        rows += SwitchRow("eth", "Ethernet chip", "RJ45 port and radio link. Switched on again after 60 s unless confirmed",
            "Switch off Ethernet? It is switched on again after 60 seconds unless confirmed.", last = true)
        for (r in rows) s.addView(r.view)
        col.addView(s)
        return col
    }

    private var pdInfo: TextView? = null
    /** 70-100 % of what the charger says it can do. Saved when the finger leaves the bar; the service follows at once. */
    private fun pdLevelRow(): View {
        val p = Theme.p; val col = Ui.vbox(ctx, 6); Ui.pad(col, ctx, 0, 10); col.background = Ui.bottomLine(ctx)
        val head = Ui.hbox(ctx, 12); head.addView(Ui.text(ctx, "Charging power limit", 15f, 500), Ui.lp(0, Ui.WRAP, 1f))
        val now = Ui.text(ctx, "${PdLevel.percent()} %", 15f, 600); head.addView(now); col.addView(head)
        val bar = android.widget.SeekBar(ctx).apply {
            max = (PdLevel.MAX - PdLevel.MIN) / 5; progress = (PdLevel.percent() - PdLevel.MIN + 2) / 5; minimumHeight = Ui.dp(ctx, 48)
            contentDescription = "Charging power limit"
            progressTintList = android.content.res.ColorStateList.valueOf(p.accent); thumbTintList = progressTintList
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: android.widget.SeekBar, v: Int, user: Boolean) { now.text = "${PdLevel.MIN + 5 * v} %" }
                override fun onStartTrackingTouch(s: android.widget.SeekBar) { s.parent.requestDisallowInterceptTouchEvent(true) }
                override fun onStopTrackingTouch(s: android.widget.SeekBar) {
                    val v = PdLevel.MIN + 5 * s.progress
                    Thread { try { PdLevel.set(v) } catch (e: Exception) { act.runOnUiThread { Toast.makeText(ctx, "Not saved: ${e.message}", Toast.LENGTH_LONG).show() } } }.start()
                }
            })
        }
        col.addView(bar, Ui.lp())
        pdInfo = Ui.text(ctx, "", 13f, 400, p.muted); col.addView(pdInfo); showPdLevel(false)
        return col
    }
    private fun showPdLevel(active: Boolean) {
        val t = pdInfo ?: return; val s = PdLevel.state()
        val offer = s["offer"]?.toIntOrNull(); val target = s["target"]?.toIntOrNull(); val learned = s["learned"]?.toIntOrNull()
        fun a(m: Int) = "%.2f A".format(java.util.Locale.US, m / 1000.0)
        val txt = if (!active || offer == null || target == null) "Reduce this value if the charger disconnects repeatedly. Default: ${PdLevel.DEFAULT} %."
            else when (s["state"]) {
                "ramp" -> "Increasing current to ${a(target)}…"
                "9v" -> "9 V · limited to ${a(target)} of ${a(offer)} available" + if (learned != null) ". Reduced automatically after a charger disconnect. Adjust the limit to retry." else ""
                "no9v" -> "9 V not supported by this charger · 5 V, ${a(offer)} available, limited to ${a(target)}" + if (learned != null) ". Reduced automatically after a charger disconnect. Adjust the limit to retry." else ""
                "5v" -> if (learned != null) "Limited to 5 V after repeated charger disconnects at 9 V. Adjust the limit to retry." else "Charging at 5 V with this charger."
                else -> "Reduce this value if the charger disconnects repeatedly. Default: ${PdLevel.DEFAULT} %." }
        if (t.text != txt) t.text = txt
    }

    override fun update(r: JSONObject) {
        if (offline(r)) return
        setSub(subtitle)
        showPdLevel(r.optJSONObject("pd")?.optBoolean("active") == true)
        val g = r.optJSONObject("gauge") ?: JSONObject()
        fun set(m: HashMap<String, TextView>, k: String, v: String) { m[k]?.text = v }
        if (g.optBoolean("present")) {
            set(gauge, "Charge", g.optInt("percent", -1).let { if (it < 0) "–" else "$it %" } + (if (g.has("charge_mah")) " · ${g.optInt("charge_mah")} of ${g.optInt("full_mah")} mAh" else ""))
            set(gauge, "Voltage", if (g.has("voltage_v")) "%.2f V".format(java.util.Locale.US, g.getDouble("voltage_v")) else "–")
            set(gauge, "Current", if (g.has("current_a")) "%.2f A".format(java.util.Locale.US, g.getDouble("current_a")) else "–")
            set(gauge, "Temperature", if (g.has("temp_c")) "%.1f °C".format(java.util.Locale.US, g.getDouble("temp_c")) else "–")
            set(gauge, "Cycles", if (g.has("cycles")) "${g.getInt("cycles")}" else "–")
            set(gauge, "Health", if (g.has("health_pct")) "${g.getInt("health_pct")} %" else "–")
            set(gauge, "Status", g.optString("status", "–"))
        } else set(gauge, "Status", "Battery gauge not detected")
        val u = r.optJSONObject("usb"); val pd = r.optJSONObject("pd"); val c = r.optJSONObject("charge")
        set(chg, "USB port", u?.optString("type")?.removePrefix("USB_")?.ifEmpty { "–" } ?: "–")
        set(chg, "Type-C", u?.optString("typec")?.ifEmpty { "–" } ?: "–")
        set(chg, "PD contract", if (pd?.optBoolean("active") == true) pd.optString("contract") else "none")
        set(chg, "Main charger", c?.optString("sgm41510")?.ifEmpty { "–" } ?: "–")
        set(chg, "Second charger", c?.optString("sgm41511")?.ifEmpty { "–" } ?: "–")
        val installed = pd?.optBoolean("installed") == true
        pdToggle.isEnabled = installed
        if (installed) pdToggle.set(pd!!.optBoolean("enabled"))
        chg["pdsub"]?.text = when {
            !installed -> "H30NG boot patch required"
            pd!!.optBoolean("active") -> "Active · ${pd.optString("contract")}"
            pd.optBoolean("enabled") -> "Active, waiting for a USB-PD charger"
            else -> "Stopped until next restart"
        }
        val sw = r.optJSONObject("switches")
        for (row in rows) row.apply(sw?.optJSONObject(row.key))
    }
}

class NetworkPage(act: MainActivity) : StatusPage(act) {
    override val title = "Network"
    override val subtitle = "Ethernet, Wi-Fi, mobile network, VPN and remote access"
    private lateinit var mobile: MobileCard
    private val v = HashMap<String, TextView>()
    private val modes = Ui.hbox(ctx, 8)
    private val note = Ui.text(ctx, "", 13f, 400, Theme.p.muted)
    private val sshNote = Ui.text(ctx, "", 13f, 400, Theme.p.muted)
    private lateinit var macT: Toggle
    private lateinit var sshT: Toggle
    private var shownMode = -1
    private var busy = false

    private fun toggleRow(c: LinearLayout, label: String, sub: String, on: (Boolean) -> Unit): Toggle {
        val row = Ui.hbox(ctx, 12).apply { gravity = Gravity.CENTER_VERTICAL; Ui.pad(this, ctx, 0, 10) }
        val t = Ui.vbox(ctx, 2); t.addView(Ui.text(ctx, label, 15f, 500)); t.addView(Ui.text(ctx, sub, 13f, 400, Theme.p.muted))
        row.addView(t, Ui.lp(0, Ui.WRAP, 1f))
        val tg = Toggle(ctx).apply { isEnabled = false; contentDescription = label; onChange = on }
        row.addView(tg); c.addView(row); return tg
    }
    private fun bg(f: () -> Unit) {
        if (busy) return; busy = true
        Thread { val e = try { f(); null } catch (x: Exception) { x.message ?: x.toString() }
            act.runOnUiThread { busy = false; if (e != null) Toast.makeText(ctx, e, Toast.LENGTH_LONG).show(); forceRefresh() } }.start()
    }

    override fun build(): View {
        val p = Theme.p
        val row = Ui.hbox(ctx, 20).apply { gravity = Gravity.TOP }
        fun rows(c: LinearLayout, keys: List<String>) = keys.forEachIndexed { i, k -> val r = Ui.kvRow(ctx, k, "–", last = i == keys.size - 1); v[k] = r.findViewWithTag("value"); c.addView(r) }
        val e = Ui.card(ctx, gapDp = 8)
        e.addView(Ui.h2(ctx, "Ethernet port"))
        e.addView(modes, Ui.lp()); e.addView(note)
        rows(e, listOf("Address", "Link", "MAC address"))
        macT = toggleRow(e, "Fix MAC address", "Keeps the current address. When off, a random address is used after each restart") { on -> bg { Eth.fixMac(on) } }
        mobile = MobileCard(act)
        val left = Ui.vbox(ctx, 20); left.addView(e, Ui.lp()); left.addView(mobile.view, Ui.lp()); left.addView(ApiCard(act).view, Ui.lp())
        val right = Ui.vbox(ctx, 20)
        row.addView(left, Ui.lp(0, Ui.WRAP, 1.1f))

        val s = Ui.card(ctx, gapDp = 8)
        s.addView(Ui.h2(ctx, "Remote access"))
        rows(s, listOf("Wi-Fi", "SSH", "Password", "Keys"))
        sshT = toggleRow(s, "SSH server", "Also active after a restart. Provides full (root) access to this controller") { on ->
            if (on) { sshT.set(false); Confirm.ask(act, "Enable the SSH server?\n\nAnyone with the password or a key has full control of this controller from every connected network.", "Switch on") { bg { Ssh.set(true) } } }
            else bg { Ssh.set(false) }
        }
        val b = Ui.hbox(ctx, 10)
        b.addView(Ui.button(ctx, "Password…") { password() }); b.addView(Ui.button(ctx, "Keys…") { keys() })
        s.addView(b); s.addView(sshNote)
        right.addView(s, Ui.lp()); right.addView(ShareCard(act).view, Ui.lp()); right.addView(VpnCard(act).view, Ui.lp())
        row.addView(right, Ui.lp(0, Ui.WRAP, 1f))
        return row
    }

    /** android = null: the port is off, neither mode is selected. */
    private fun showMode(android: Boolean?) {
        val m = if (android == null) 0 else if (android) 2 else 1
        if (shownMode == m) return; shownMode = m; val p = Theme.p
        modes.removeAllViews()
        for ((label, a) in listOf("Skydroid radio" to false, "Android network" to true)) {
            val act_ = a == android
            modes.addView(Ui.text(ctx, label, 15f, 600, if (act_) p.onAccent else p.text).apply {
                gravity = Gravity.CENTER; minHeight = Ui.dp(ctx, 48); isClickable = true
                background = if (act_) Ui.bg(p.accent, 10f, ctx) else Ui.bg(p.surface2, 10f, ctx, p.border)
                setOnClickListener { if (!act_) ask(a) }
            }, Ui.lp(0, Ui.WRAP, 1f))
        }
        note.text = if (android == null) "The Ethernet port is off. Select a mode to switch it on."
            else if (android) "Address assigned by the router, with internet access. The internal radio shares this connection. Keep it off when not in use."
            else "Fixed 192.168.144.x address for the internal radio and Skydroid air units (factory setting)."
    }
    private fun ask(android: Boolean) {
        val radio = last?.optJSONObject("switches")?.optJSONObject("radio")
        val radioOn = android && radio?.optBoolean("free") == true && radio.optBoolean("now")
        val q = if (android) "Use the Ethernet port as a normal Android network?" + (if (radioOn) "\n\nThe internal radio is on and shares this connection. It will be switched off, also after a restart, and can be switched on again on the Link page." else "")
            else "Use the Ethernet port for the Skydroid radio link?" + (if (Eth.on()) " Existing cable connections to this controller will be interrupted." else "")
        Confirm.ask(act, q, if (android) "Android network" else "Skydroid radio") { shownMode = -1; bg {
            if (radioOn) { Switches.set("radio", false); Switches.setBoot("radio", false) }
            Eth.setAndroid(android) } }
    }

    private fun input(title: String, hint: String, password: Boolean, extra: Pair<String, () -> Unit>?, ok: (String) -> Unit) = inputDialog(act, title, hint, password, extra, ok = ok)
    private fun password() = input("SSH password", "At least 8 characters. Stored as a hash only.", true,
        if (Ssh.hasPassword()) "Remove" to { bg { Ssh.setPassword(null) } } else null) { bg { Ssh.setPassword(it) } }
    private fun keys() {
        val n = Ssh.keys().size
        input("SSH keys", (if (n > 0) "$n on this controller. " else "") + "Paste a public key, or leave the field empty and tap Save to select a file.", false,
            if (n > 0) "Remove all" to { bg { Ssh.clearKeys() } } else null) { t ->
            if (t.isNotBlank()) bg { Ssh.addKeys(t) }
            else act.pickFile("*/*") { uri -> bg { Ssh.addKeys(ctx.contentResolver.openInputStream(uri)!!.use { i -> val b = ByteArray(65536); val k = i.read(b); String(b, 0, maxOf(k, 0)) }) } }
        }
    }

    override fun update(r: JSONObject) {
        v["Address"]?.text = Device.ipv4("eth0") ?: "none"
        v["Wi-Fi"]?.text = Device.ipv4("wlan0")?.let { "on · $it" } ?: "off"
        if (offline(r)) return
        setSub(subtitle)
        mobile.update(r.optJSONObject("mobile"))
        if (busy) return
        showMode(if (Eth.on()) Eth.android() else null)
        v["Link"]?.text = if (r.optJSONObject("eth")?.optBoolean("up") == true) "up" else "down"
        v["MAC address"]?.text = Eth.mac().ifEmpty { "–" }
        val mac = BootInstall.has("mac"); macT.isEnabled = mac; if (mac) macT.set(Eth.fixedMac() != null)
        val ssh = BootInstall.has("ssh"); sshT.isEnabled = ssh
        val on = ssh && Ssh.running(); if (ssh) sshT.set(on)
        v["SSH"]?.text = if (on) "on · port 22" else "off"
        v["Password"]?.text = if (Ssh.hasPassword()) "set" else "not set"; v["Keys"]?.text = Ssh.keys().size.let { if (it == 0) "none" else "$it" }
        val ip = Device.ipv4("wlan0") ?: Device.ipv4("eth0")
        sshNote.text = when { !ssh -> "Fix MAC address and SSH require the H30NG boot patch (System page)."
            on && ip != null -> "Connect with: ssh root@$ip\nFingerprint ${Ssh.fingerprint()}"
            else -> "" }
    }
}

/** System page: the three parts of H30NG with their versions. */
class ComponentsCard(act: MainActivity) {
    val view: LinearLayout = Ui.card(act)
    init {
        view.addView(Ui.h2(act, "H30NG components"))
        val run = BootInstall.runningVersion(); val inc = BootInstall.patchVersion
        view.addView(Ui.kvRow(act, "App", act.versionName()))
        view.addView(Ui.kvRow(act, "Boot patch", when (run) { null -> "not installed" + (if (BootInstall.candidate().first != null) " · $inc available below" else ""); inc -> inc; else -> "$run · $inc available below" }))
        val fw = Ui.kvRow(act, "Stick controller firmware", "–", last = true); view.addView(fw)
        val t = fw.findViewWithTag<TextView>("value")
        RootClient.call("mcu_info") { i -> t.text = when {
            i.optBoolean("h30ng_firmware") -> { val v = "${i.optInt("fw_major")}.${i.optInt("fw_minor")}"; val b = try { StickFw.bundled.version } catch (e: Exception) { null }
                "H30NG $v" + if (b != null && Updates.newer(b, v)) " · $b available in Sticks & channels" else "" }
            i.optBoolean("cached", true) -> "Skydroid"
            else -> "see Sticks & channels" } }
        view.addView(UpdateRow(act).view, Ui.lp())
    }
}

/** A toggle with a title and an explanation, for cards that do their own background work. */
/** Asks for one text. */
fun inputDialog(act: MainActivity, title: String, hint: String, password: Boolean, extra: Pair<String, () -> Unit>?, old: String = "", ok: (String) -> Unit) {
    val p = Theme.p; val d = android.app.Dialog(act); d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
    val col = Ui.vbox(act, 14).apply { background = Ui.bg(p.surface, 16f, act, p.border); Ui.pad(this, act, 24, 24) }
    col.addView(Ui.text(act, title, 20f, 700, display = true)); col.addView(Ui.text(act, hint, 14f, 400, p.muted))
    val e = android.widget.EditText(act).apply {
        setTextColor(p.text); textSize = 17f; background = Ui.bg(p.surface2, 10f, act, p.border); Ui.pad(this, act, 14, 12)
        inputType = android.text.InputType.TYPE_CLASS_TEXT or (if (password) android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            else android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        if (!password) maxLines = 4; setText(old); setSelection(old.length)
    }
    col.addView(e, Ui.lp())
    val b = Ui.hbox(act, 12).apply { gravity = Gravity.END }
    if (extra != null) b.addView(Ui.button(act, extra.first, danger = true) { d.dismiss(); extra.second() })
    b.addView(Ui.button(act, "Cancel") { d.dismiss() }); b.addView(Ui.button(act, "Save", primary = true) { val t = e.text.toString(); d.dismiss(); ok(t) })
    col.addView(b, Ui.lp()); d.setContentView(col, android.view.ViewGroup.LayoutParams(Ui.dp(act, 560), Ui.WRAP))
    d.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0)); d.show()
}

class ToggleRow(act: MainActivity, label: String, sub: String, onChange: (Boolean) -> Unit) {
    val toggle = Toggle(act).apply { isEnabled = false; contentDescription = label; this.onChange = onChange }
    val sub: TextView = Ui.text(act, sub, 13f, 400, Theme.p.muted)
    val view: LinearLayout = Ui.hbox(act, 12).apply {
        gravity = Gravity.CENTER_VERTICAL; Ui.pad(this, act, 0, 10)
        val t = Ui.vbox(act, 2); t.addView(Ui.text(act, label, 15f, 500)); t.addView(this@ToggleRow.sub)
        addView(t, Ui.lp(0, Ui.WRAP, 1f)); addView(toggle)
    }
}
abstract class WorkCard(protected val act: MainActivity, title: String?) {
    val view: LinearLayout = Ui.card(act, gapDp = 8).apply { if (title != null) addView(Ui.h2(act, title)) }
    private val poll = object : Runnable { override fun run() { if (view.isAttachedToWindow) { if (act.visible) refresh(); view.postDelayed(this, 2000) } } }
    init { view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { v.post(poll) }
        override fun onViewDetachedFromWindow(v: View) { v.removeCallbacks(poll) } }) }
    protected abstract fun refresh()
    protected fun bg(f: () -> Unit) { Thread { val e = try { f(); null } catch (x: Exception) { x.message ?: x.toString() }
        act.runOnUiThread { if (e != null) Toast.makeText(act, e, Toast.LENGTH_LONG).show(); refresh() } }.start() }
}

/** Internet for the computer on the USB port. */
class ShareCard(act: MainActivity) : WorkCard(act, "Internet sharing over USB") {
    private val on = ToggleRow(act, "Share with the connected computer", "") { v -> bg { Share.set(v) } }
    private val mob = ToggleRow(act, "Allow mobile data", "") { v -> bg { Share.setMobile(v) } }
    private val row = Ui.kvRow(act, "In use now", "–", last = true)
    @Volatile private var busy = false
    init { view.addView(on.view); view.addView(mob.view); view.addView(row) }
    override fun refresh() {
        if (busy) return; busy = true
        Thread {
            val s = try { Share.state() } catch (e: Exception) { null }
            act.runOnUiThread { busy = false; val sys = Local.isSystem
                on.toggle.isEnabled = sys; on.toggle.set(Share.on()); mob.toggle.isEnabled = sys && Share.on(); mob.toggle.set(Share.mobile())
                on.sub.text = if (Share.on()) "Starts when a computer is connected" else "The computer has no internet access through this controller"
                mob.sub.text = if (Share.mobile()) "The computer can use the data plan of the SIM card" else "Shares Wi-Fi only"
                row.findViewWithTag<TextView>("value").text = when { s == null -> "–"; !Share.on() -> "none"; !s.computer -> "no computer connected"
                    s.blocked -> "none, mobile data is not allowed"; else -> s.source.ifEmpty { "none" } }
            }
        }.start()
    }
}

/** USB debugging in Android and while switched off, and which computers may use it. */
class AdbCard(act: MainActivity) : WorkCard(act, "ADB access") {
    private val net: ToggleRow = ToggleRow(act, "Over the network", "") { on ->
        if (on) { netBack(); Confirm.ask(act, "Allow ADB over the network?\n\nPort 5555 is opened on every connected network. " +
            (if (Adb.open()) "\"Allow all computers\" is on: any computer on these networks receives full access to this controller without approval." else "Each new computer must be approved on this screen."),
            "Allow") { bg { Adb.setNet(true) } } }
        else bg { Adb.setNet(false) }
    }
    private fun netBack() { net.toggle.set(false) }
    private val now = ToggleRow(act, "In Android", "Same setting as in the Android developer options") { on -> bg { Adb.set(on) } }
    private val off = ToggleRow(act, "While switched off and charging", "") { on -> bg { Adb.setWhileOff(on) } }
    private val open = ToggleRow(act, "Allow all computers", "") { on ->
        if (on) { setBack(); Confirm.ask(act, "Allow all computers?\n\nAny computer connected by USB" + (if (Adb.net()) " or over the network" else "") + " receives full access to this controller without approval.", "Allow all computers") { bg { Adb.setOpen(true) } } }
        else bg { Adb.setOpen(false) }
    }
    private fun setBack() { open.toggle.set(false) }
    private val who = Ui.text(act, "", 14f, 400, Theme.p.text2)
    private val forget = Ui.button(act, "Revoke all computers") {
        Confirm.ask(act, "Revoke all approved computers?\n\nEach computer must be approved again on this screen.", "Forget", true) { bg { Adb.forget() } } }
    init {
        view.addView(now.view); view.addView(net.view); view.addView(off.view); view.addView(open.view); view.addView(who)
        view.addView(forget, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP))
    }
    override fun refresh() {
        val every = Adb.open()
        open.toggle.isEnabled = Adb.openSupported(); open.toggle.set(every)
        open.sub.text = when { !Adb.openSupported() -> "H30NG boot patch 1.5 required"; Adb.needsRestart() -> "Off. New computers can be approved after the next restart"; every -> "No approval required"; else -> "Off. Each new computer must be approved once on this screen" }
        open.view.visibility = if (Adb.hasOpenSetting) View.VISIBLE else View.GONE
        now.toggle.isEnabled = Local.isSystem; now.toggle.set(Adb.on())
        val n5 = Adb.net(); val ips = Adb.addresses()
        net.toggle.isEnabled = Local.isSystem && Adb.on(); net.toggle.set(n5)
        net.sub.text = when { !n5 -> "Off. USB only"; !Adb.on() -> "ADB is off"; ips.isEmpty() -> "On. No network connected"; else -> "On. " + ips.joinToString(" or ") { "adb connect $it" } }
        val can = Adb.offSupported(); val w = if (can) Adb.whileOff() else null
        off.toggle.isEnabled = can; off.toggle.set(w == true)
        off.sub.text = when { !can -> "H30NG boot patch 1.2 required"; w == true -> if (every) "All computers" else "Approved computers"
            w == false -> "No access while switched off"; else -> "Applying…" }
        val n = Adb.names(); who.text = if (n.isEmpty()) "No approved computers. When connecting a new computer, select \"Always allow\" and tap OK."
            else "Approved: " + n.joinToString(", ")
        forget.visibility = if (n.isEmpty()) View.GONE else View.VISIBLE
        Thread { Adb.syncOff() }.start()
    }
}

class DebianCard(act: MainActivity) : WorkCard(act, "Debian Linux") {
    private val text = Ui.text(act, "", 14f, 400, Theme.p.text2)
    private val boot = ToggleRow(act, "Start automatically", "") { on -> bg { BootConf.set("debian", if (on) "on" else "off") } }
    private val page = Ui.button(act, "Download Debian 13", primary = true) { try { act.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(Debian.FILE))) }
        catch (e: Exception) { Toast.makeText(act, "No browser is installed.", Toast.LENGTH_LONG).show() } }
    private val install = Ui.button(act, "Install from a file…") { act.pickFile("*/*") { uri -> bg { Debian.install(uri) } } }
    private val run = Ui.button(act, "Start") { val on = Debian.state().first == "running"; bg { if (on) Debian.stop() else Debian.start() } }
    private val remove = Ui.button(act, "Remove", danger = true) {
        Confirm.ask(act, "Remove Debian and all its data?", "Remove", true) { bg { Debian.remove() } } }
    init {
        boot.sub.visibility = View.GONE; view.addView(text); view.addView(boot.view)
        view.addView(Ui.hbox(act, 10).apply { addView(page); addView(install); addView(run); addView(remove) })
        if (Debian.supported()) bg { Debian.query() }
    }
    override fun refresh() {
        val (s, msg) = Debian.state(); val b = Debian.busy; val ok = Debian.supported(); val there = s == "running" || s == "stopped"
        text.text = when { !ok -> "H30NG boot patch required."; b != null -> b
            s == "running" -> "Debian $msg is running. SSH command: debian"
            s == "stopped" -> "Installed, not running."
            s == "error" -> "Error: $msg"
            else -> "Complete Linux environment alongside Android for tools and scripts.\n" + if (Debian.adapts()) "Download the official Debian image (rootfs.tar.gz, 48 MB), then install the file."
                else "H30NG boot patch 1.18 required for the download." }
        boot.view.visibility = if (ok && there) View.VISIBLE else View.GONE
        boot.toggle.isEnabled = b == null; boot.toggle.set(BootConf.on("debian") == true)
        page.visibility = if (ok && !there && b == null && Debian.adapts()) View.VISIBLE else View.GONE
        install.visibility = if (ok && !there && b == null) View.VISIBLE else View.GONE
        run.visibility = if (there && b == null) View.VISIBLE else View.GONE; run.text = if (s == "running") "Stop" else "Start"
        remove.visibility = if ((there || s == "error") && b == null) View.VISIBLE else View.GONE
    }
}

class SystemPage(act: MainActivity) : Page(act) {
    override val title = "System"
    override val subtitle = "Device information, appearance and maintenance"

    override fun build(): View {
        val p = Theme.p
        val col = Ui.vbox(ctx, 20)
        col.addView(ComponentsCard(act).view)
        col.addView(BootCard(act).view)
        val row = Ui.hbox(ctx, 20).apply { gravity = Gravity.TOP }

        val left = Ui.vbox(ctx, 20)
        val look = Ui.card(ctx, gapDp = 12)
        look.addView(Ui.h2(ctx, "Appearance"))
        val seg = Ui.hbox(ctx, 8)
        fun choice(label: String, dark: Boolean) {
            val active = Theme.dark == dark
            val b = Ui.text(ctx, label, 15f, 600, if (active) p.onAccent else p.text).apply {
                gravity = Gravity.CENTER; minHeight = Ui.dp(ctx, 48)
                background = if (active) Ui.bg(p.accent, 10f, ctx) else Ui.bg(p.surface2, 10f, ctx, p.border)
                isClickable = true
                setOnClickListener { if (Theme.dark != dark) { Theme.set(ctx, dark); act.rebuild() } }
            }
            seg.addView(b, Ui.lp(0, Ui.WRAP, 1f))
        }
        choice("Dark", true); choice("Light", false)
        look.addView(seg, Ui.lp())
        look.addView(Ui.text(ctx, "Default: dark.", 13f, 400, p.muted))
        left.addView(look)

        val diag = Ui.card(ctx, gapDp = 10)
        diag.addView(Ui.h2(ctx, "Diagnostics"))
        diag.addView(Ui.text(ctx, "Saves system information (power, USB, pins, logs) to one file for troubleshooting.", 14f, 400, p.muted))
        val diagOut = Ui.text(ctx, "", 13f, 400, p.text2)
        diag.addView(Ui.button(ctx, "Save diagnostics") {
            diagOut.text = "Collecting data… (up to one minute)"
            Thread { val r = try { Diagnostics.save() } catch (e: Exception) { "Failed: ${e.message}" }; act.runOnUiThread { diagOut.text = r } }.start()
        }, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP))
        diag.addView(diagOut)
        left.addView(diag)
        left.addView(AdbCard(act).view)
        row.addView(left, Ui.lp(0, Ui.WRAP, 1f))

        val info = Ui.card(ctx)
        info.addView(Ui.h2(ctx, "This unit"))
        val items = listOf(
            "Unit" to Device.unitLabel, "Serial" to Device.serial, "Family" to Device.family,
            "Boot slot" to Device.slot, "Android build" to Device.build, "H30NG" to act.versionName(),
        )
        items.forEachIndexed { i, (k, v) -> info.addView(Ui.kvRow(ctx, k, v, last = i == items.size - 1)) }
        val right = Ui.vbox(ctx, 20); right.addView(info); right.addView(DebianCard(act).view); right.addView(VelocidroneCard(act).view)
        row.addView(right, Ui.lp(0, Ui.WRAP, 1.1f))
        col.addView(row)
        col.addView(BootScreenCard(act).view)
        return col
    }
}
