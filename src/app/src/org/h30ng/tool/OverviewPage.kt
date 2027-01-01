package org.h30ng.tool

import android.content.Intent
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import org.h30ng.root.Mcu
import org.json.JSONObject

/** Something the overview points at. [warn] is shown in orange and changes the title unless [title] is false, the others are only hints. [open]: where it is solved. */
class Attention(val warn: Boolean, val text: String, val title: Boolean = warn, val open: (MainActivity) -> Unit)

/** Is the controller ready? Battery, control link, temperature, connections, and a list only when something needs attention. */
class OverviewPage(act: MainActivity) : Page(act) {
    override val title = "Overview"
    override val subtitle = ""

    override fun headerAction(): View = Ui.hbox(ctx, 10).apply {
        val t = Toggle(ctx).apply { contentDescription = "Full screen"; set(act.fullScreen); onChange = { act.fullScreen = it } }
        addView(Ui.text(ctx, "Full screen", 15f, 500, Theme.p.text2, lines = 1).apply { setOnClickListener { t.performClick() } })
        addView(t)
    }

    private class Box(val big: TextView, val lines: List<TextView>)
    private lateinit var screen: ScreenCard
    private lateinit var battery: Box
    private lateinit var charge: TextView
    private lateinit var link: Box
    private val temp = HashMap<String, TextView>()
    private lateinit var radioCol: View
    @Volatile private var radioWanted = false    // the radio is on and the Ethernet port is linked to it
    private var radioBusy = false
    private lateinit var gps: Box
    private lateinit var gpsT: Toggle
    private lateinit var store: Box
    private var air: TelemData.Values? = null
    private var airKnown = false
    private var room: Storage.Room? = null
    private var card: Storage.Card? = null
    private val conn = HashMap<String, TextView>()
    private lateinit var attCard: LinearLayout
    private lateinit var attList: LinearLayout
    private var shownAtt = ""
    private var inFlight = false
    private var tick = 0
    private var amps = Double.NaN              // into the battery (+) or out of it (-), smoothed so that the time left doesn't jump

    private fun clickable(v: LinearLayout, page: String) = v.apply {
        isClickable = true; isFocusable = true; foreground = ctx.getDrawable(android.R.drawable.list_selector_background)
        setOnClickListener { act.show(page) }
    }
    private fun box(title: String, page: String): Pair<View, Box> {
        val c = clickable(Ui.card(ctx, gapDp = 6), page)
        c.addView(Ui.h2(ctx, title))
        return c to lines(c)
    }
    private fun lines(c: LinearLayout): Box {
        val big = Ui.text(ctx, "–", 30f, 700, display = true, lines = 1); c.addView(big)
        return Box(big, (0..1).map { Ui.text(ctx, "", 15f, 400, Theme.p.text2, lines = 1).also { t -> c.addView(t) } })
    }
    override fun onHide() { Gps.release("page") }

    private fun showGps() {
        val keep = Gps.kept(ctx); val m = Gps.metres
        when {
            !Gps.enabled() -> set(gps, "Off", "Location disabled in Android", "")
            !Gps.running -> set(gps, if (keep) "Starting…" else "Off", if (keep) "" else "Inactive", "")
            m == null -> set(gps, "Acquiring position…", "${Gps.seen} satellite${if (Gps.seen == 1) "" else "s"} received", "")
            else -> set(gps, "${Gps.used} satellites", "Accuracy: ±${if (m < 10) "%.1f".format(java.util.Locale.US, m) else "%.0f".format(java.util.Locale.US, m)} m", "${Gps.seen} received")
        }
    }
    private fun storageSettings(a: MainActivity) = try { a.startActivity(Intent(android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS)) } catch (e: Exception) { a.show("system") }
    private fun set(b: Box, big: String, l1: String = "", l2: String = "") {
        if (b.big.text.toString() != big) b.big.text = big
        listOf(l1, l2).forEachIndexed { i, s -> if (b.lines[i].text.toString() != s) b.lines[i].text = s }
    }

    override fun build(): View {
        val p = Theme.p
        val col = Ui.vbox(ctx, 20)
        screen = ScreenCard(ctx); col.addView(screen.view, Ui.lp())
        val top = Ui.hbox(ctx, 20)
        val bc = clickable(Ui.card(ctx, gapDp = 6), "power"); bc.addView(Ui.h2(ctx, "Battery"))
        battery = lines(bc)
        // remaining / total charge next to the percentage, on the same baseline
        val at = bc.indexOfChild(battery.big); bc.removeView(battery.big)
        val br = Ui.hbox(ctx, 14).apply { gravity = Gravity.START; isBaselineAligned = true }
        charge = Ui.text(ctx, "", 17f, 500, p.text2, lines = 1)
        br.addView(battery.big, Ui.lp(Ui.WRAP)); br.addView(charge, Ui.lp(Ui.WRAP)); bc.addView(br, at)
        top.addView(bc, Ui.lp(0, Ui.MATCH, 1f))
        box("Control link", "link").let { (v, b) -> link = b; top.addView(v, Ui.lp(0, Ui.MATCH, 1f)) }
        val tc = clickable(Ui.card(ctx, gapDp = 6), "power"); tc.addView(Ui.h2(ctx, "Temperature"))
        val th = Ui.hbox(ctx, 12)
        for (k in listOf("Processor", "Battery", "Radio")) {
            val c = Ui.vbox(ctx, 6); val t = Ui.text(ctx, "–", 30f, 700, display = true, lines = 1)
            c.addView(t); c.addView(Ui.text(ctx, k, 15f, 400, p.text2)); temp[k] = t; th.addView(c, Ui.lp(0, Ui.WRAP, 1f)); if (k == "Radio") { radioCol = c; c.visibility = View.GONE }
        }
        tc.addView(th, Ui.lp()); top.addView(tc, Ui.lp(0, Ui.MATCH, 1f))
        col.addView(top, Ui.lp())

        val low = Ui.hbox(ctx, 20).apply { gravity = Gravity.TOP }
        val cn = clickable(Ui.card(ctx), "network")
        cn.addView(Ui.h2(ctx, "Connections"))
        val rows = listOf("Ethernet", "Wi-Fi", "Mobile (4G)", "VPN", "SSH", "HDMI out")
        rows.forEachIndexed { i, k -> val r = Ui.kvRow(ctx, k, "–", p.muted, last = i == rows.size - 1); conn[k] = r.findViewWithTag("value"); cn.addView(r) }
        low.addView(cn, Ui.lp(0, Ui.WRAP, 1f))

        val mid = Ui.vbox(ctx, 20)
        val gc = Ui.card(ctx, gapDp = 6)
        val gh = Ui.hbox(ctx, 12)
        gh.addView(Ui.text(ctx, "GPS", 16f, 600), Ui.lp(0, Ui.WRAP, 1f)); gh.addView(Ui.text(ctx, "Keep active", 13f, 400, p.muted))
        gpsT = Toggle(ctx).apply { contentDescription = "Keep GPS active"; set(Gps.kept(ctx)); onChange = { on -> Gps.setKept(ctx, on); postDelayed({ showGps() }, 300) } }
        gh.addView(gpsT); gc.addView(gh, Ui.lp())
        gps = lines(gc); mid.addView(gc, Ui.lp())
        val sc = Ui.card(ctx, gapDp = 6).apply { isClickable = true; isFocusable = true; foreground = ctx.getDrawable(android.R.drawable.list_selector_background)
            setOnClickListener { storageSettings(act) } }
        sc.addView(Ui.h2(ctx, "Storage")); store = lines(sc); mid.addView(sc, Ui.lp())
        low.addView(mid, Ui.lp(0, Ui.WRAP, 1f))

        attCard = Ui.card(ctx).apply { visibility = View.GONE }
        attCard.addView(Ui.h2(ctx, "Needs attention"))
        attList = Ui.vbox(ctx); attCard.addView(attList, Ui.lp())
        low.addView(attCard, Ui.lp(0, Ui.WRAP, 1f))
        col.addView(low, Ui.lp())
        Gps.hold("page")
        return col
    }

    override fun refresh() {
        showGps(); screen.show()
        // Every 3 s, only while this page is open: one question to the stick controller, and the storage.
        if (tick % 3 == 0) Thread {
            val v = try { Telemetry.glance() } catch (e: Exception) { null }
            val r = try { Storage.internal() } catch (e: Exception) { null }; val c = Storage.card()
            act.runOnUiThread { air = v; airKnown = true; room = r; card = c }
        }.start()
        if (radioWanted && !radioBusy && tick % 6 == 1) { radioBusy = true
            Thread { val t = RadioTemp.read(); act.runOnUiThread { radioBusy = false; temp["Radio"]?.text = t?.let { "$it °C" } ?: "–" } }.start() }
        if (tick++ % 2 != 0 || inFlight) return
        inFlight = true
        RootClient.call("status") { r -> inFlight = false; if (act.isCurrent(this)) show(r) }
    }

    private fun setConn(k: String, v: String, on: Boolean) { conn[k]?.apply { text = v; setTextColor(if (on) Theme.p.okFg else Theme.p.muted) } }

    private fun show(r: JSONObject) {
        val b = Device.battery(ctx); val g = r.optJSONObject("gauge"); val cpu = r.optJSONObject("temps")?.optDouble("cpu", Double.NaN) ?: Double.NaN
        val info = Mcu.info; val ng = info?.optJSONObject("ng")
        showBattery(b, g, r.optJSONObject("pd"))
        val radioSw = r.optJSONObject("switches")?.optJSONObject("radio")
        val radioOn = if (radioSw?.optBoolean("free") == true) radioSw.optBoolean("now") else null
        radioWanted = radioOn == true && RadioTemp.reachable()
        if (!radioWanted) temp["Radio"]?.text = "–"
        radioCol.visibility = if (radioWanted) View.VISIBLE else View.GONE
        val radioText = when (radioOn) { true -> "internal radio on"; false -> "internal radio off"; null -> "" }
        val out = ng?.optInt("output")
        val mode = info?.optString("stick_mode").orEmpty().replace("custom", "custom stick layout")
        fun both(a: String) = listOf(a, radioText).filter { it.isNotEmpty() }.joinToString(" · ").replaceFirstChar { it.uppercase() }
        val v = air
        when {
            info == null -> set(link, "–", "No stick controller data yet", both(""))
            out == null -> set(link, "Internal radio", "Skydroid stick firmware", both(""))
            out == 1 -> set(link, "Internal radio", both(""), mode)
            else -> set(link, "Trainer jack: CRSF", when {
                v == null -> if (airKnown) "Module state unknown" else "Detecting module…"
                v.state == TelemData.State.NO_MODULE -> "No module detected"
                v.state == TelemData.State.NO_RECEIVER -> "No receiver connected"
                else -> "Receiver connected" + (v.upLq?.let { " · link quality $it %" } ?: "") }, both(mode))
        }
        room?.let { r0 -> val c = card; set(store, r0.text, "Internal, of ${Storage.gb(r0.total)} GB", when {
            c == null -> "SD card: not inserted"
            c.room != null -> "SD card: ${c.room.text} of ${Storage.gb(c.room.total)} GB" + if (c.state == Storage.READ_ONLY) " (read only)" else ""
            c.state == Storage.UNMOUNTABLE -> "SD card: not readable"
            c.state == Storage.CHECKING -> "SD card: checking…"
            else -> "SD card: not in use" }) }
        temp["Processor"]?.text = if (cpu.isNaN()) "–" else "%.0f °C".format(java.util.Locale.US, cpu); temp["Battery"]?.text = if (b.present) "%.0f °C".format(java.util.Locale.US, b.tempC) else "–"

        val wifiOn = (ctx.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)).isWifiEnabled
        Device.ipv4("eth0").let { setConn("Ethernet", it ?: "not connected", it != null) }
        Device.ipv4("wlan0").let { setConn("Wi-Fi", it ?: if (wifiOn) "not connected" else "off", it != null) }
        Mobile.line(r.optJSONObject("mobile")).let { (s, on) -> setConn("Mobile (4G)", s, on) }
        Vpn.state().let { setConn("VPN", if (it == null) "off" else it.address.ifEmpty { "connected" }, it != null) }
        (r.optJSONObject("ssh")?.optBoolean("listening") == true).let { setConn("SSH", if (it) "on · port 22" else "off", it) }
        r.optBoolean("hdmi_connected").let { setConn("HDMI out", if (it) "display connected" else "no display", it) }

        val a = attention(r, b, g, cpu, out, radioOn, info)
        showAttention(a)
        val w = a.firstOrNull { it.title }
        act.setTitleText(if (!r.optBoolean("ok")) "Not installed" else w?.text ?: "Ready")
        setSub(if (r.optBoolean("ok")) "" else "The system-signed version of H30NG is required.")
    }

    private fun showBattery(b: Device.Battery, g: JSONObject?, pd: JSONObject?) {
        val mah = if (b.present && g?.has("charge_mah") == true) "${g.optInt("charge_mah")} / ${g.optInt("full_mah")} mAh" else ""
        if (charge.text.toString() != mah) charge.text = mah
        if (!b.present || b.percent < 0) { set(battery, "No battery"); return }
        val i = g?.optDouble("current_a", 0.0) ?: 0.0; val v = g?.optDouble("voltage_v", 0.0) ?: 0.0
        val left = g?.optInt("charge_mah", 0) ?: 0; val full = g?.optInt("full_mah", 0) ?: 0
        if (amps.isNaN() || i * amps <= 0) amps = i else amps += (i - amps) * 0.1
        val a = Math.abs(amps)
        fun time(mah: Int): String { val m = (mah / 1000.0 / a * 60).toInt() / 5 * 5; return if (m < 60) "$m min" else "${m / 60} h %02d min".format(m % 60) }
        val w = "%.1f W".format(java.util.Locale.US, a * v); val source = if (pd?.optBoolean("active") == true) "USB-PD ${pd.optString("contract")}" else b.source
        val pct = "${b.percent} %"
        when {
            b.plugged == 0 -> set(battery, pct, if (a < 0.1 || left == 0) "On battery" else "${time(left)} remaining", "Consumption: $w")
            weak() -> set(battery, pct, "Discharging · insufficient charger", "Net discharge: $w")
            b.full -> set(battery, pct, "Full", source)
            b.charging -> set(battery, pct, when { a < 0.1 || full == 0 -> "Charging"; b.percent >= 90 -> "Charging, nearly full"; else -> "${time(full - left)} until full" }, "Charging at $w · $source")
            else -> set(battery, pct, "Connected, not charging", source)
        }
    }
    /** Measured, not from the reported status: near full the gauge keeps saying "Full" while the battery is emptying. */
    private fun weak() = amps < -0.3

    private fun attention(r: JSONObject, b: Device.Battery, g: JSONObject?, cpu: Double, out: Int?, radioOn: Boolean?, info: JSONObject?): List<Attention> {
        val a = ArrayList<Attention>()
        if (!r.optBoolean("ok")) return a
        fun warn(s: String, page: String) { a += Attention(true, s) { it.show(page) } }
        fun hint(s: String, page: String) { a += Attention(false, s) { it.show(page) } }
        if (b.present && b.percent in 0..20 && !b.charging) warn("Battery low", "power")
        if (b.present && (b.tempC >= 50 || b.tempC < 0)) warn(if (b.tempC < 0) "Battery temperature low" else "Battery temperature high", "power")
        if (!cpu.isNaN() && cpu >= 85) warn("Processor temperature high", "power")
        if (b.plugged != 0 && weak()) hint("Insufficient charger: battery discharging", "power")
        val mcu = r.optJSONObject("switches")?.optJSONObject("mcu")
        if (mcu?.optBoolean("free") == true && !mcu.optBoolean("now")) warn("Stick controller is off", "power")
        if (MavShare.control) warn("Another computer can control the drone", "link")
        if (Api.skip) a += Attention(true, "API requests are carried out without confirmation", title = false) { it.show("network") }
        if (out == 1 && radioOn == false) warn("Stick output set to internal radio, radio is off", "link")
        if (room?.low == true) a += Attention(false, "Storage nearly full: ${room!!.text}") { storageSettings(it) }
        card?.let { c -> if (c.room?.low == true) a += Attention(false, "SD card nearly full: ${c.room.text}") { storageSettings(it) }
            else if (c.state == Storage.UNMOUNTABLE) a += Attention(false, "SD card not readable: formatting required") { storageSettings(it) } }
        val run = BootInstall.runningVersion(); val inc = BootInstall.patchVersion
        when {
            BootInstall.phase == BootInstall.Phase.DONE -> hint("Restart required to apply the new boot image", "system")
            run == null -> if (BootInstall.overwritten()) hint("Boot patch must be reinstalled", "system") else hint("Boot patch not installed", "system")
            Updates.newer(inc, run) -> hint("Boot patch $inc available (installed: $run)", "system")
        }
        if (info?.optBoolean("h30ng_firmware") == true) {
            val v = "${info.optInt("fw_major")}.${info.optInt("fw_minor")}"
            try { StickFw.bundled.version } catch (e: Exception) { null }?.let { if (Updates.newer(it, v)) hint("Stick firmware $it available (installed: $v)", "sticks") }
        }
        // Skydroid's factory setting. Once opened it isn't mentioned again: it can also be right.
        val sp = ctx.getSharedPreferences("h30ng", 0)
        if (java.util.TimeZone.getDefault().id == "Asia/Shanghai" && !sp.getBoolean("tz_seen", false))
            a += Attention(false, "Time zone set to Shanghai") { sp.edit().putBoolean("tz_seen", true).apply(); it.startActivity(Intent(android.provider.Settings.ACTION_DATE_SETTINGS)) }
        return a.sortedByDescending { it.warn }
    }

    private fun showAttention(a: List<Attention>) {
        val key = a.joinToString("\n") { "${it.warn} ${it.text}" }
        if (key == shownAtt) return
        shownAtt = key; val p = Theme.p
        attCard.visibility = if (a.isEmpty()) View.GONE else View.VISIBLE
        attList.removeAllViews()
        a.forEachIndexed { i, x ->
            val row = Ui.hbox(ctx, 12).apply {
                minimumHeight = Ui.dp(ctx, 48); isClickable = true; isFocusable = true
                if (i < a.size - 1) background = Ui.bottomLine(ctx)
                foreground = ctx.getDrawable(android.R.drawable.list_selector_background)
                setOnClickListener { x.open(act) }
            }
            row.addView(View(ctx).apply { background = Ui.bg(if (x.warn) p.warnFg else p.accent, 999f, ctx) }, LinearLayout.LayoutParams(Ui.dp(ctx, 10), Ui.dp(ctx, 10)))
            row.addView(Ui.text(ctx, x.text, 15f, 500, if (x.warn) p.warnFg else p.text), Ui.lp(0, Ui.WRAP, 1f))
            row.addView(Ui.icon(ctx, R.drawable.ic_chevron, p.muted, 18))
            attList.addView(row, Ui.lp())
        }
    }
}
