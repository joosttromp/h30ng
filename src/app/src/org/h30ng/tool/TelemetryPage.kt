package org.h30ng.tool

import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** CRSF telemetry from the module on the jack or through the air unit, as the instruments of an aircraft ([FlightDeck]); below them the callout switches. */
class TelemetryPage(act: MainActivity) : Page(act) {
    override val title = "Telemetry"
    override val wide get() = true
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var banner: LinearLayout
    private lateinit var bannerText: TextView
    private lateinit var bannerButton: View
    private lateinit var deck: FlightDeck
    @Volatile private var shown = false
    private var silentSince = 0L; private var restarting = false

    private val tick = object : Runnable {
        override fun run() {
            if (!shown) return
            if (act.visible) { Telemetry.hold("page"); update() } else Telemetry.release("page")
            handler.postDelayed(this, 200)
        }
    }

    override fun build(): View {
        val p = Theme.p
        val col = Ui.vbox(ctx, 16)
        banner = Ui.hbox(ctx, 12).apply {
            gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE
            background = Ui.bg(p.warnBg, 10f, ctx); Ui.pad(this, ctx, 14, 10)
        }
        bannerText = Ui.text(ctx, "", 14f, 500, p.warnFg)
        banner.addView(bannerText, Ui.lp(0, Ui.WRAP, 1f))
        bannerButton = Ui.button(ctx, "Open Link page") { if (silentSince == 0L) act.show("link") else if (!restarting) { restarting = true; Thread { try { JackModule.restart() } catch (e: Exception) { }; restarting = false }.start() } }
        banner.addView(bannerButton)
        col.addView(banner)

        deck = FlightDeck(ctx).apply { contentDescription = "Flight instruments" }
        col.addView(deck, Ui.lp(Ui.MATCH, Ui.MATCH))

        Telemetry.loadUnits(ctx)
        val uc = Ui.card(ctx); uc.addView(Ui.h2(ctx, "Units"))
        uc.addView(units("Speed", "Airspeed and ground speed", Units.Speed.values().map { it.label }, { Units.speed.label }, false) { Telemetry.setUnits(ctx, it, null) })
        uc.addView(units("Altitude", "Feet: vertical speed in ft/min. Distances remain in metres and kilometres", Units.Height.values().map { it.label }, { Units.height.label }, true) { Telemetry.setUnits(ctx, null, it) })
        col.addView(uc)

        val c = Ui.card(ctx)
        val h = Ui.hbox(ctx, 12).apply { gravity = Gravity.CENTER_VERTICAL }
        h.addView(Ui.h2(ctx, "Callouts").apply { setPadding(0, 0, 0, 0) })
        h.addView(Ui.pill(ctx, "Audio not available yet", Ui.Kind.WARN))
        c.addView(h)
        c.addView(callout("callout_airspeed", "Airspeed", "Announces the airspeed at regular intervals", false))
        c.addView(callout("callout_mode", "Flight mode", "Announces flight mode changes", true))
        c.addView(Ui.text(ctx, "These settings are saved and keep telemetry active in the background, also while QGroundControl is in use. " +
            "Audio output is planned for a later version.", 13f, 400, p.muted))
        col.addView(c)
        shown = true
        handler.post(tick)
        return col
    }

    override fun onHide() { shown = false; handler.removeCallbacks(tick); Telemetry.release("page") }

    private val unitRows = ArrayList<() -> Unit>(); private var unitsShown = ""
    private fun units(label: String, sub: String, all: List<String>, now: () -> String, last: Boolean, set: (String) -> Unit) = Ui.hbox(ctx, 8).apply {
        gravity = Gravity.CENTER_VERTICAL
        val t = Ui.vbox(ctx, 2); t.addView(Ui.text(ctx, label, 15f, 500)); t.addView(Ui.text(ctx, sub, 13f, 400, Theme.p.muted)); addView(t, Ui.lp(0, Ui.WRAP, 1f))
        val b = all.map { u -> Ui.button(ctx, u) { set(u); unitRows.forEach { it() } }.also { addView(it, Ui.lp(Ui.dp(ctx, 88), Ui.WRAP)) } }
        val show = { val p = Theme.p; b.forEachIndexed { i, v -> val on = all[i] == now(); (v as TextView).setTextColor(if (on) p.onAccent else p.text); v.background = if (on) Ui.bg(p.accent, 10f, ctx) else Ui.bg(p.surface2, 10f, ctx, p.border) } }
        show(); unitRows.add(show); Ui.pad(this, ctx, 0, 10); if (!last) background = Ui.bottomLine(ctx)
    }

    private fun callout(key: String, label: String, sub: String, last: Boolean) = Ui.hbox(ctx, 16).apply {
        gravity = Gravity.CENTER_VERTICAL
        val t = Ui.vbox(ctx, 2)
        t.addView(Ui.text(ctx, label, 15f, 500)); t.addView(Ui.text(ctx, sub, 13f, 400, Theme.p.muted))
        addView(t, Ui.lp(0, Ui.WRAP, 1f))
        val g = Toggle(ctx)
        g.set(Telemetry.callout(ctx, key))
        g.onChange = { v -> g.set(v, true); Telemetry.setCallout(ctx, key, v) }
        addView(g)
        Ui.pad(this, ctx, 0, 10)
        if (!last) background = Ui.bottomLine(ctx)
    }

    // ---- the internal radio's own signal values: the air unit has no CRSF link statistics ----
    @Volatile private var air = FlightDeck.Link(null, null); @Volatile private var radioC: Int? = null; @Volatile private var asking = false; private var askedAt = 0L; private var tempAt = 0L
    private fun askRadio(now: Long) {
        if (asking || now - askedAt < 2000 || SkyRadio.Pairing.running) return
        asking = true; askedAt = now
        Thread { try {
            fun way(l: List<SkyRadio.Signal>): FlightDeck.Way? { val snr = l.mapNotNull { it.snr }.maxOrNull() ?: return null
                return FlightDeck.Way(snr, 30, "dB SNR", l.joinToString(" / ") { "${it.rsrp}" } + " dBm", if (snr >= 15) FlightLog.Level.GOOD else if (snr >= 7) FlightLog.Level.WARN else FlightLog.Level.BAD) }
            fun ask(f: () -> List<SkyRadio.Signal>) = try { way(f()) } catch (e: java.io.IOException) { null }
            val down = ask { SkyRadio.signal() }; air = FlightDeck.Link(if (down == null) null else ask { SkyRadio.airSignal() }, down)
            if (now - tempAt > 15_000) { tempAt = now; radioC = RadioTemp.read() }
        } finally { asking = false } }.start()
    }
    private fun way(lq: Int?, rssi: Int?, snr: Int?) = lq?.let { FlightDeck.Way(it, 100, "%", "$rssi dBm" + if (snr != null) " · SNR $snr" else "", if (it >= 70) FlightLog.Level.GOOD else if (it >= 50) FlightLog.Level.WARN else FlightLog.Level.BAD) }

    private var battery = 0; private var batteryAt = 0L
    private fun update() {
        val now = Telemetry.now(); val v = Telemetry.data.values(now)
        if (Telemetry.problem != null || v.state != TelemData.State.NO_MODULE) silentSince = 0 else if (silentSince == 0L) silentSince = now
        val silent = silentSince != 0L && now - silentSince > 4000 && JackModule.canRestart()
        val problem = Telemetry.problem ?: if (silent) JackModule.HINT else null
        banner.visibility = if (problem == null) View.GONE else View.VISIBLE
        if (problem != null && bannerText.text != problem) {
            bannerText.text = problem
            bannerButton.visibility = if (problem == Telemetry.OUTPUT || silent) View.VISIBLE else View.GONE
            (bannerButton as TextView).text = if (silent) "Restart USB-A port" else "Open Link page"
        }
        val flag = when {
            Telemetry.problem != null -> "NO TELEMETRY"
            v.state == TelemData.State.LIVE -> ""
            v.state == TelemData.State.NO_FLIGHT_DATA -> "NO DATA FROM THE FLIGHT CONTROLLER"
            v.state == TelemData.State.NO_RECEIVER -> "NO RECEIVER"
            else -> "NO MODULE DETECTED"
        }
        if (Telemetry.data.direct) askRadio(now) else { radioC = null; air = FlightDeck.Link(null, null) }
        val radio = Telemetry.problem == null && v.state != TelemData.State.NO_MODULE
        val link = if (Telemetry.data.direct) air else if (radio) FlightDeck.Link(way(v.upLq, v.upRssi, v.upSnr), way(v.downLq, v.downRssi, v.downSnr)) else FlightDeck.Link(null, null)
        "${Units.speed} ${Units.height}".let { if (it != unitsShown) { unitsShown = it; unitRows.forEach { f -> f() } } }          // also changed through the API
        if (now - batteryAt > 10_000) { batteryAt = now; battery = Device.battery(ctx).percent }
        deck.set(FlightDeck.State(v, Telemetry.flight.view(v, now), link, flag, battery, radioC, now))
    }
}
