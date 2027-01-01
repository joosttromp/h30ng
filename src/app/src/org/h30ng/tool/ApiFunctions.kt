package org.h30ng.tool

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import org.h30ng.root.Main
import org.h30ng.root.Mcu
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Everything the API can read and change; GET /api/v1 lists it from here. A change goes through the same functions as the buttons of the app, with
 * the same limits. What needs a tap in every case asks for it with Job.ask(). A new function of the app: add it here, with the page and the title
 * of its card, so that the app can show it.
 * Not here on purpose: changing stick channels, calibration and stick firmware, and "Skip confirmations".
 * Never returned: pairing keys, passwords, the names of Wi-Fi networks, SIM data, the position, the API key.
 */
object ApiFunctions {
    enum class T(val text: String) { BOOL("true or false"), INT("whole number"), NUM("number"), TEXT("text"), FILE("file name (sent before) or path in /sdcard"), ONE("one of") }
    class P(val name: String, val type: T, val about: String = "", val needed: Boolean = false, val of: List<Any> = emptyList())
    /** [flight]: true when it interrupts the control link or a power supply, and must be confirmed in the request. [screen]: when a tap is needed, "" = never. */
    class Change(val path: String, val page: String?, val card: String?, val about: String, val params: List<P>, val screen: String, val free: Boolean,
                 val flight: ((JSONObject) -> Boolean)?, val flightText: String, val guard: ((JSONObject) -> Unit)?, val run: (JSONObject, Api.Job) -> JSONObject?) {
        fun check(a: JSONObject) {
            for (k in a.keys()) if (params.none { it.name == k }) throw Api.Fail(400, "Unknown value \"$k\"" + if (params.isEmpty()) "" else ". Possible: " + params.joinToString(", ") { it.name })
            for (p in params) { val v = a.opt(p.name)
                if (v == null || v == JSONObject.NULL) { if (p.needed) throw Api.Fail(400, "\"${p.name}\" is required: ${p.type.text}${choices(p)}"); a.remove(p.name); continue }
                val ok = when (p.type) { T.BOOL -> v is Boolean; T.INT -> v is Int; T.NUM -> v is Number; T.TEXT, T.FILE -> v is String; T.ONE -> p.of.any { same(it, v) } }
                if (!ok) throw Api.Fail(400, "\"${p.name}\" must be ${p.type.text}${choices(p)}") }
            if (params.isNotEmpty() && params.none { it.needed } && a.length() == 0) throw Api.Fail(400, "Nothing to change. Possible: " + params.joinToString(", ") { it.name })
        }
        private fun same(x: Any, v: Any) = if (x is Number && v is Number) x.toDouble() == v.toDouble() else x == v
        private fun choices(p: P) = if (p.of.isEmpty()) "" else " " + p.of.joinToString(", ")
    }
    val changes = LinkedHashMap<String, Change>()
    val reads = LinkedHashMap<String, Pair<String, (JSONObject) -> JSONObject>>()
    val streams = LinkedHashMap<String, Pair<String, (JSONObject) -> () -> JSONObject?>>()

    private fun change(path: String, page: String?, card: String?, about: String, vararg p: P, screen: String = "", free: Boolean = false, flight: String = "",
                       whenFlight: ((JSONObject) -> Boolean)? = null, guard: ((JSONObject) -> Unit)? = null, run: (JSONObject, Api.Job) -> JSONObject?) {
        changes[path] = Change(path, page, card, about, p.toList(), screen, free, if (flight.isEmpty()) null else whenFlight ?: { true }, flight, guard, run) }
    private fun read(path: String, about: String, f: (JSONObject) -> JSONObject) { reads[path] = about to f }

    fun list(): JSONObject {
        val o = JSONObject().put("ok", true).put("app", "H30NG").put("version", version()).put("api", 1).put("mode", Api.mode.name.toLowerCase()).put("confirmations", !Api.skip)
        o.put("read", JSONObject().apply { for ((k, v) in reads) put(k, v.first); put("/jobs/<id>", "One change: state and result"); put("/ui/screenshot", "The screen as PNG, while H30NG is in front") })
        o.put("stream", JSONObject().apply { for ((k, v) in streams) put(k, v.first) })
        o.put("change", JSONObject().apply { for (c in changes.values) put(c.path, JSONObject().put("about", c.about).apply {
            if (c.params.isNotEmpty()) put("values", JSONObject().apply { for (p in c.params) put(p.name, p.type.text + (if (p.of.isEmpty()) "" else " " + p.of.joinToString(", ")) + (if (p.about.isEmpty()) "" else ": ${p.about}") + if (p.needed) " (required)" else "") })
            if (c.screen.isNotEmpty()) put("tap_on_screen", c.screen); if (c.flightText.isNotEmpty()) put("confirm_not_in_flight", c.flightText) }) })
        return o.put("files", "PUT /files/<name> sends a file for a later request, DELETE removes it. Removed after a day")
    }

    // ---- small helpers ----
    private fun version() = Local.ctx.packageManager.getPackageInfo(Local.ctx.packageName, 0).versionName
    private fun prefs() = Local.ctx.getSharedPreferences("h30ng", 0)
    private fun obj(vararg p: Pair<String, Any?>) = JSONObject().apply { for ((k, v) in p) put(k, v ?: JSONObject.NULL) }
    private fun <X> arr(l: Iterable<X>, f: (X) -> Any?) = JSONArray().apply { for (x in l) put(f(x) ?: JSONObject.NULL) }
    private fun JSONObject.bool(k: String): Boolean? = if (has(k)) getBoolean(k) else null
    private fun JSONObject.text(k: String): String? = if (has(k)) getString(k) else null
    private fun uri(a: JSONObject, k: String = "file") = Uri.fromFile(ApiFiles.get(a.getString(k)))
    private fun status() = RootClient.callSync("status")
    private fun mcu(): JSONObject? { if (Mcu.info == null && prefs().getBoolean("mcu_ng", false)) RootClient.callSync("mcu_info", mapOf("read" to true)); return Mcu.info }
    private fun need(ok: Boolean, m: String) { if (!ok) throw Api.Fail(409, m) }
    private fun msg(s: String) = JSONObject().put("message", s)
    /** Results of functions that report an error as text. */
    private fun said(s: String, vararg bad: String): JSONObject { check(bad.none { s.startsWith(it) }) { s }; return msg(s) }

    // ---- radio ----
    private const val RADIO = "radio"; private const val R_LINK = "Internal Skydroid radio"
    private val WIDTH = linkedMapOf(0 to 1.4, 1 to 3.0, 2 to 5.0, 3 to 10.0, 5 to 20.0)
    private fun mhz(code: Int?): Any? = code?.let { WIDTH[it] }?.let { if (it == Math.floor(it)) it.toInt() else it }
    private fun code(v: Any) = WIDTH.entries.first { it.value == (v as Number).toDouble() }.key
    private fun share(split: Int?) = SkyRadio.SHARES.firstOrNull { it.first == split }?.second?.replace(" ", "")
    private fun mw(dbm: Int?) = dbm?.let { SkyRadio.mw(it).removeSuffix(" mW").toInt() }
    private fun radioReady() {
        need(!(Switches.writable("radio") && !Switches.isOn("radio")), "The internal radio is off")
        need(RadioTemp.reachable(), "Set Ethernet to Skydroid radio on the Network page")
    }
    /** After an update that could not be verified, only another write may follow: a restart could make the radio unusable. */
    private val radio: (JSONObject) -> Unit = { need(!RadioFw.unsafe(RadioFw.Side.OWN), "The last radio firmware update could not be verified. Repeat it first"); radioReady() }
    private val airRadio: (JSONObject) -> Unit = { a -> need(!RadioFw.unsafe(RadioFw.Side.AIR), "The last radio firmware update of the air unit could not be verified. Repeat it first"); radio(a) }
    private fun radioJson(): JSONObject {
        val on = if (Switches.writable("radio")) Switches.isOn("radio") else null
        if (on == false) return obj("on" to false)
        radioReady(); val s = SkyRadio.read()
        return obj("on" to on, "linked" to s.linked, "air_unit" to SkyRadio.name(s.key), "pairing_saved" to (SkyRadio.name(s.key) != null), "pairing_interrupted" to SkyRadio.Pairing.interrupted(),
            "band" to SkyRadio.bandName(s.band), "power_mw" to mw(s.ownPower), "down_mhz" to mhz(s.bandwidth), "up_mhz" to mhz(s.up), "airtime" to share(s.split),
            "link_mode" to SkyRadio.modes(s.band).firstOrNull { it.matches(s) }?.name, "hopping" to s.hopping, "fixed_mhz" to s.fixed,
            "encryption" to s.cipher?.let { it != 0 }, "firmware" to s.version, "modem" to SkyRadio.modem(), "transmit_dbm" to (if (s.linked) SkyRadio.signal().firstOrNull()?.transmit else null), "temperature_c" to RadioTemp.read(), "data_fault" to (s.linked && SkyRadio.trouble))
    }
    private fun signalJson() = obj("antennas" to arr(SkyRadio.signal()) { obj("antenna" to it.antenna, "rsrp_dbm" to it.rsrp, "snr_db" to it.snr, "distance_m" to it.metres, "mhz" to it.mhz, "errors_percent" to it.errors) })
    private fun unit(name: String) = SkyRadio.units().firstOrNull { it.name == name } ?: throw Api.Fail(400, "Unknown air unit. Saved: " + SkyRadio.units().joinToString(", ") { it.name })
    /** Frequencies the radio at [host] may use; null = not reachable. */
    private fun channels(host: String?): Any = try { if (host == null || RadioFw.busy) "" else SkyRadio.profile(host) } catch (e: Exception) { "" }.ifEmpty { null } ?: JSONObject.NULL
    private fun rangesJson(host: String?): JSONObject? { val r = try { if (host == null || RadioFw.busy) return null else SkyRadio.ranges(host) } catch (e: Exception) { return null }; if (r.isEmpty()) return null
        return JSONObject().also { o -> for ((b, name) in SkyRadio.BANDS) r[b]?.let { o.put(name, JSONArray(listOf(it.first / 10.0, it.last / 10.0))) } }.put("standard", SkyRadio.different(r).isEmpty()) }
    private fun fwJson(side: RadioFw.Side, modem: String?): JSONObject { val mine = RadioFw.side == side
        return obj("modem" to modem, "state" to (if (mine) RadioFw.phase.name.toLowerCase() else "idle"), "message" to (if (mine) RadioFw.message else ""), "progress" to (if (mine) RadioFw.fraction.toDouble() else 0.0),
            "unverified" to RadioFw.unsafe(side), "latest" to RadioFw.LATEST, "outdated" to modem?.let { RadioFw.older(it) }) }

    private fun telemetry(): JSONObject { val v = Telemetry.data.values(Telemetry.now())
        return obj("state" to (if (Telemetry.problem != null) "off" else v.state.name.toLowerCase()), "problem" to Telemetry.problem, "live" to (Telemetry.problem == null && v.live), "airspeed_ms" to v.airspeed, "groundspeed_ms" to v.groundspeed, "climb_ms" to v.climb,
            "altitude_m" to v.altitude, "altitude_gps_m" to v.altitudeGps, "heading_deg" to v.heading, "pitch_deg" to v.pitch, "roll_deg" to v.roll, "yaw_deg" to v.yaw, "voltage_v" to v.volt, "current_a" to v.amp, "used_mah" to v.mah,
            "remaining_percent" to v.percent, "satellites" to v.sats, "gps_fix" to v.fix, "home_distance_m" to v.homeDistance, "mode" to v.mode, "armed" to v.armed, "up_rssi_dbm" to v.upRssi, "up_lq_percent" to v.upLq, "up_snr_db" to v.upSnr,
            "down_rssi_dbm" to v.downRssi, "down_lq_percent" to v.downLq, "down_snr_db" to v.downSnr, "tx_power_mw" to v.txPower) }
    /** Telemetry is only read while somebody asks for it: held for 30 seconds after the last request. */
    @Volatile private var telemUntil = 0L
    private fun holdTelemetry() { val fresh = telemUntil == 0L; telemUntil = SystemClock.elapsedRealtime() + 30_000; if (!fresh) return
        Telemetry.hold("api"); Thread { while (SystemClock.elapsedRealtime() < telemUntil) Thread.sleep(1000); telemUntil = 0; Telemetry.release("api") }.start(); Thread.sleep(700) }
    private fun paced(q: JSONObject, std: Int, max: Int, f: () -> JSONObject?): () -> JSONObject? {
        val hz = (q.optString("hz").toIntOrNull() ?: std).coerceIn(1, max); var next = SystemClock.elapsedRealtime()
        return { next = maxOf(next + 1000 / hz, SystemClock.elapsedRealtime()); Thread.sleep(maxOf(0, next - SystemClock.elapsedRealtime())); f() } }
    private fun channels(): JSONObject { need(!Gamepad.running(), "Not available while the sticks are used as gamepad"); val r = RootClient.callSync("mcu_channels")
        if (!r.optBoolean("ok")) throw java.io.IOException(r.optString("error")); return obj("us" to r.getJSONArray("ch")) }
    private val FILE = P("file", T.FILE, needed = true)
    private fun on(needed: Boolean = true, about: String = "") = P("on", T.BOOL, about, needed)


    init {
        // ================= reading =================
        read("/status", "Controller, versions, battery, temperatures, uptime, storage") {
            val s = status(); val i = mcu(); val b = Device.battery(Local.ctx); val r = Storage.internal(); val c = Storage.card()
            obj("unit" to Device.unitLabel, "serial" to Device.serial, "display" to Device.family, "android" to Device.build, "slot" to Device.slot, "uptime_s" to SystemClock.elapsedRealtime() / 1000, "app" to version(),
                "boot_patch" to BootInstall.runningVersion(), "boot_patch_in_app" to BootInstall.patchVersion, "stick_firmware" to i?.optString("version"), "stick_firmware_in_app" to try { StickFw.bundled.version } catch (e: Exception) { null },
                "battery" to obj("present" to b.present, "percent" to b.percent, "charging" to b.charging, "source" to b.source, "gauge" to s.optJSONObject("gauge")), "processor_c" to s.optJSONObject("temps")?.opt("cpu")?.takeIf { it is Double && !it.isNaN() },
                "hdmi" to s.optBoolean("hdmi_connected"), "storage" to obj("free_bytes" to r.free, "total_bytes" to r.total), "sd_card" to c?.let { obj("usable" to (it.room != null), "free_bytes" to it.room?.free, "total_bytes" to it.room?.total) })
        }
        read("/switches", "Power switches: now and at boot") { val s = status().optJSONObject("switches") ?: JSONObject()
            JSONObject().apply { for (k in s.keys()) s.getJSONObject(k).let { put(k, obj("on" to it.opt("now"), "boot" to it.optBoolean("boot"), "available" to it.optBoolean("free"))) } } }
        read("/power", "Battery gauge, chargers, USB-PD") { val s = status(); val p = PdLevel.state()
            obj("gauge" to s.optJSONObject("gauge"), "charge" to s.optJSONObject("charge"), "usb" to s.optJSONObject("usb"), "pd" to s.optJSONObject("pd"), "charge_limit_percent" to (if (PdLevel.supported()) PdLevel.percent() else null),
                "pd_state" to p["state"], "pd_offer_ma" to p["offer"]?.toIntOrNull(), "pd_target_ma" to p["target"]?.toIntOrNull(), "pd_reduced_ma" to p["learned"]?.toIntOrNull()) }
        read("/screen", "Brightness, timeout, full screen, colours") { val t = Screen.time(Local.ctx)
            obj("brightness_percent" to Screen.percent(Screen.step(Local.ctx)), "timeout" to Screen.label(t), "timeouts" to arr(Screen.times(Local.ctx)) { Screen.label(it) }, "full_screen" to prefs().getBoolean("full_screen", false), "theme" to (if (Theme.dark) "dark" else "light")) }
        read("/gps", "The controller's own GPS, without the position") { obj("allowed" to Gps.enabled(), "active" to Gps.running, "keep_active" to Gps.kept(Local.ctx), "satellites_used" to Gps.used, "satellites_received" to Gps.seen, "accuracy_m" to Gps.metres?.toDouble()) }
        read("/sticks", "Stick controller: firmware, output, all settings, backups") { val i = mcu() ?: throw java.io.IOException("Not read yet. Open Sticks & channels and tap Read from stick controller")
            obj("info" to i, "output" to i.optJSONObject("ng")?.optInt("output")?.let { if (it == 1) "radio" else "jack" }, "baud" to i.optJSONObject("ng")?.takeIf { Mcu.hasSpeed() }?.optInt("speed")?.let { listOf("400k", "921k", "1.87M").getOrNull(it) },
                "gamepad" to obj("on" to Gamepad.running(), "boot" to prefs().getBoolean("gamepad_boot", false)), "backups" to if (i.optBoolean("h30ng_firmware")) Mcu.ngBackups() else Mcu.mapBackups()) }
        read("/channels", "The 16 channels in µs") { channels() }
        read("/controls", "All sticks, switches, knobs and buttons, whatever the channels are set to") { need(!Gamepad.running(), "Not available while the sticks are used as gamepad"); mcu(); RootClient.callSync("mcu_controls") }
        read("/radio", "Internal radio: state and settings") { radioJson() }
        read("/radio/signal", "Signal per antenna, empty without an air unit") { radioReady(); signalJson() }
        read("/radio/units", "Saved air units") { val k = try { if (RadioTemp.reachable()) SkyRadio.read().key else null } catch (e: Exception) { null }
            obj("units" to arr(SkyRadio.units()) { obj("name" to it.name, "in_use" to (it.key == k)) }) }
        read("/radio/pair", "Progress of pairing") { obj("state" to SkyRadio.Pairing.step.name.toLowerCase(), "message" to SkyRadio.Pairing.message, "interrupted" to SkyRadio.Pairing.interrupted()) }
        read("/radio/firmware", "Modem versions, frequency ranges (MHz) and data channel settings (modem R11 needs 2023-10 on both sides) of the controller and the air unit, and the progress of an update") { val busy = RadioFw.busy; val usb = UsbAdb.present()
            val link = try { !busy && RadioTemp.reachable() && SkyRadio.linked() } catch (e: Exception) { false }
            obj("controller" to fwJson(RadioFw.Side.OWN, if (busy) null else try { radioReady(); SkyRadio.modem() } catch (e: Exception) { null }).put("ranges_mhz", rangesJson(SkyRadio.HOST) ?: JSONObject.NULL).put("data_channels", channels(SkyRadio.HOST)),
                "air_unit" to fwJson(RadioFw.Side.AIR, if (busy || !usb) null else try { SkyRadio.modem(Wire.USB) } catch (e: Exception) { null }).put("ranges_mhz", rangesJson(SkyRadio.airHost(link)) ?: JSONObject.NULL).put("data_channels", channels(SkyRadio.airHost(link))).put("usb_connected", usb)) }
        read("/airunit", "The connected air unit: versions, radio temperature, transmit power, serial ports, and with the H30NG air unit firmware the control link as it receives it") { radioReady(); val a = SkyRadio.airUnit() ?: throw java.io.IOException("The air unit does not answer")
            obj("controller_firmware" to a.controller, "radio_firmware" to a.radio, "modem" to a.modem, "temperature_c" to SkyRadio.airTemp(), "transmit_dbm" to SkyRadio.airTransmit(), "serial_baud" to arr(a.serial) { SkyRadio.SPEEDS[it] }, "speeds" to arr(SkyRadio.SPEEDS) { it }, "link" to SkyRadio.airLink()?.let { l -> obj("quality_percent" to l.quality, "rssi_dbm" to arr(l.rssi) { it }, "snr_db" to l.snr, "armed" to l.armed, "longest_gap_ms" to l.gap, "gaps_over_100_ms" to l.gaps, "stick_frames" to l.frames, "counted_s" to (l.up - l.from) / 1000) }) }
        read("/telemetry", "Values from the module on the trainer jack, or from the air unit with its output on CRSF, without the position") { holdTelemetry(); telemetry().put("callouts", obj("airspeed" to Telemetry.callout(Local.ctx, "callout_airspeed"), "mode" to Telemetry.callout(Local.ctx, "callout_mode"))).put("units", Telemetry.loadUnits(Local.ctx).let { obj("speed" to Units.speed.label, "altitude" to Units.height.label) }) }
        read("/mavlink", "MAVLink sharing") { val s = MavShare.status(); obj("on" to (s != null), "source" to (if (MavShare.air) "airunit" else "mlrs"), "computer" to MavShare.host, "control" to MavShare.control, "status" to s) }
        read("/video", "Video sharing") { val s = VideoShare.service; obj("on" to (s != null), "camera" to VideoShare.camera, "mobile" to VideoShare.mobile, "url" to VideoShare.url(), "connected" to (s?.connected == true), "watching" to (s?.watching == true), "bit_s" to (s?.rate ?: 0), "error" to s?.error) }
        read("/network", "Ethernet, Wi-Fi, mobile network, VPN, USB sharing") { val s = status(); val v = Vpn.state(); val u = Share.state(); val m = s.optJSONObject("mobile")
            obj("ethernet" to obj("mode" to (if (!Eth.on()) "off" else if (Eth.android()) "android" else "radio"), "address" to Device.ipv4("eth0"), "link" to s.optJSONObject("eth")?.optBoolean("up"), "mac" to Eth.mac(), "mac_fixed" to (Eth.fixedMac() != null)),
                "wifi" to obj("address" to Device.ipv4("wlan0")), "mobile" to m, "vpn" to v?.let { obj("app" to it.app, "address" to it.address) },
                "usb_sharing" to obj("on" to Share.on(), "mobile" to Share.mobile(), "computer" to u.computer, "shared" to u.shared, "source" to u.source)) }
        read("/access", "SSH and ADB") { val ssh = BootInstall.has("ssh")
            obj("ssh" to obj("available" to ssh, "on" to (ssh && Ssh.running()), "password_set" to Ssh.hasPassword(), "keys" to Ssh.keys().size, "fingerprint" to Ssh.fingerprint()),
                "adb" to obj("on" to Adb.on(), "network" to Adb.net(), "while_off" to (if (Adb.offSupported()) Adb.whileOff() else null), "all_computers" to Adb.open(), "approved" to arr(Adb.names()) { it })) }
        read("/boot", "Boot slots and what they contain (takes some seconds)") { val r = Slots.read(); val a = r.getJSONArray("slots")
            for (i in 0 until a.length()) BootInstall.content(i).let { a.getJSONObject(i).put("content", it.kind.name.toLowerCase()).put("description", it.label) }
            r.put("slot", if (r.getInt("current") == 0) "A" else "B").put("next_slot", if (r.getInt("next") == 0) "A" else "B").put("patch_running", BootInstall.runningVersion() ?: JSONObject.NULL).put("patch_in_app", BootInstall.patchVersion)
                .put("originals", arr(BootInstall.backups()) { it.build }).put("state", BootInstall.phase.name.toLowerCase()).put("message", BootInstall.message).put("progress", BootInstall.overall.toDouble()) }
        read("/bootscreen", "Power-on logo and boot animation") { val access = BootScreenLocal.logoAccess(); val logo = if (access) BootScreenLocal.currentLogo() else null; val f = BootScreenLocal.animFile(); val an = BootScreenLocal.readAnim(f)
            obj("logo" to obj("available" to access, "present" to (logo != null), "size" to BootScreenLocal.logoSize, "changed" to BootScreenLocal.hasLogoBackup()),
                "animation" to obj("available" to BootScreenLocal.animSupported(), "custom" to (f == BootScreenLocal.ANIM), "images" to an?.total, "fps" to an?.fps, "width" to an?.w, "height" to an?.h)) }
        read("/debian", "Debian Linux") { val (s, m) = Debian.state(); obj("available" to Debian.supported(), "state" to s, "message" to m, "busy" to Debian.busy, "boot" to (BootConf.on("debian") == true)) }
        read("/velocidrone", "The game Velocidrone and the low-latency sound fix") { obj("version" to Velocidrone.version(), "running" to (Velocidrone.pid() != null), "sticks" to Velocidrone.sticks, "speaker" to Velocidrone.speaker,
            "sound_fix" to obj("available" to (GameSound.supported() && GameSound.fits()), "on" to GameSound.wanted(), "active" to GameSound.active())) }
        read("/lua", "Lua scripts") { obj("scripts" to arr(LuaScripts.list(Local.ctx)) { obj("id" to it.id, "name" to it.name, "installed" to it.installed, "version" to it.version, "script_version" to it.scriptVersion, "development" to it.dev, "imported" to !it.builtin) }) }
        read("/log", "Last lines of the app's own log; ?lines=200") { q -> val n = (q.optString("lines").toIntOrNull() ?: 200).coerceIn(1, 2000)
            val t = Local.run(10, "logcat", "-d", "-v", "time", "--pid=${android.os.Process.myPid()}", "-s", "${Local.TAG}:*").second; obj("lines" to arr(t.lines().filter { !it.startsWith("-----") }.takeLast(n)) { it }) }
        read("/files", "Files sent for later requests") { obj("files" to arr(ApiFiles.list()) { obj("name" to it.name, "size" to it.length()) }) }
        read("/jobs", "The last 50 changes") { obj("jobs" to Api.Job.list()) }
        read("/settings", "Settings of the API") { obj("mode" to Api.mode.name.toLowerCase(), "show_changes" to Api.showChanges, "skip_confirmations" to Api.skip) }
        read("/ui", "What the open page shows, card by card") { ApiUi.view() }

        streams["/channels/stream"] = "The channels as server-sent events; ?hz=1..15" to { q -> paced(q, 15, 15) { channels() } }
        streams["/telemetry/stream"] = "The telemetry as server-sent events; ?hz=1..10" to { q -> holdTelemetry(); paced(q, 5, 10) { holdTelemetry(); telemetry() } }
        streams["/radio/signal/stream"] = "The signal as server-sent events, once a second" to { _ -> radioReady(); paced(JSONObject(), 1, 1) { signalJson() } }

        // ================= overview =================
        change("/screen", "overview", "Brightness", "Brightness, timeout, full screen", P("brightness_percent", T.INT, "0 to 100"), P("timeout", T.TEXT, "as listed by GET /screen, such as 5 min"), P("full_screen", T.BOOL)) { a, _ ->
            val ms = a.text("timeout")?.let { t -> Screen.times(Local.ctx).firstOrNull { Screen.label(it) == t } ?: throw Api.Fail(400, "Possible: " + Screen.times(Local.ctx).joinToString(", ") { Screen.label(it) }) }
            if (a.has("brightness_percent")) { val p = a.getInt("brightness_percent"); require(p in 0..100) { "brightness_percent must be 0 to 100" }; Screen.setStep(Local.ctx, p * Screen.STEPS / 100) }
            ms?.let { Screen.setTime(Local.ctx, it) }
            a.bool("full_screen")?.let { v -> ApiUi.onMain { MainActivity.now?.let { it.fullScreen = v } ?: prefs().edit().putBoolean("full_screen", v).apply() } }; null }
        change("/gps", "overview", "GPS", "Keep the controller's GPS active", P("keep_active", T.BOOL, needed = true)) { a, _ -> ApiUi.onMain { Gps.setKept(Local.ctx, a.getBoolean("keep_active")) }; null }

        // ================= link =================
        change("/sticks/output", "link", "Stick output", "Destination of the stick channels", P("to", T.ONE, needed = true, of = listOf("jack", "radio")), P("switch_radio", T.BOOL, "also switch the internal radio on or off, now and at boot"), flight = "always") { a, j ->
            val radio = a.getString("to") == "radio"; val i = mcu(); need(i?.optJSONObject("ng") != null, "Selecting the output requires H30NG stick firmware")
            need(!radio || (i!!.optJSONObject("ng_info")?.optInt("body_len") ?: 0) >= 200, "Output to the internal radio requires H30NG stick firmware 0.8 or newer")
            j.local("mcu_ng_output", "output" to if (radio) 1 else 0)
            if (a.bool("switch_radio") == true) { j.local("set", "switch" to "radio", "on" to radio); j.local("setboot", "switch" to "radio", "on" to radio) }; null }
        change("/sticks/baud", "link", "Stick output", "Baud rate of the trainer jack", P("baud", T.ONE, needed = true, of = listOf("400k", "921k", "1.87M")), flight = "always") { a, j -> mcu(); need(Mcu.hasSpeed(), "Requires H30NG stick firmware 0.15 or newer")
            j.local("mcu_ng_speed", "speed" to listOf("400k", "921k", "1.87M").indexOf(a.getString("baud"))); null }
        change("/radio/pair", "link", R_LINK, "Pair an air unit: hold its SET button for a second after the tap. Runs until it is found or cancelled", screen = "always", flight = "always", guard = radio) { _, j ->
            j.ask("Pair an air unit?\n\nThe current pairing is no longer active afterwards. Hold the SET button on the air unit for 2 to 3 seconds, until its light flashes red and blue.", "Start pairing")
            val p = SkyRadio.Pairing; p.reset(); p.start()
            do { j.tell(p.step.name.toLowerCase().replace('_', ' ')); Thread.sleep(500) } while (p.running)
            check(p.step == SkyRadio.Pairing.Step.DONE) { p.message.ifEmpty { "pairing did not finish" } }; msg(p.message) }
        change("/radio/pair/cancel", null, null, "Cancel pairing", free = true) { _, _ -> need(SkyRadio.Pairing.running, "Pairing is not in progress"); SkyRadio.Pairing.cancel(); null }
        change("/radio/pair/restore", "link", R_LINK, "Restore the pairing from before an interrupted attempt", flight = "always", guard = radio) { _, _ -> need(SkyRadio.Pairing.interrupted(), "No pairing was interrupted"); SkyRadio.Pairing.restoreOld(); null }
        change("/radio/units/use", "link", R_LINK, "Connect to a saved air unit", P("name", T.TEXT, needed = true), flight = "always", guard = radio) { a, _ -> SkyRadio.use(unit(a.getString("name")).key); null }
        change("/radio/units/save", "link", R_LINK, "Save the current pairing", P("name", T.TEXT, needed = true), guard = radio) { a, _ -> need(SkyRadio.units().none { it.name == a.getString("name").trim() }, "This name exists already"); SkyRadio.save(a.getString("name").replace('\n', ' '), SkyRadio.read().key); null }
        change("/radio/units/rename", "link", R_LINK, "Rename a saved air unit", P("name", T.TEXT, needed = true), P("to", T.TEXT, needed = true)) { a, _ -> need(SkyRadio.units().none { it.name == a.getString("to").trim() }, "This name exists already"); SkyRadio.save(a.getString("to").replace('\n', ' '), unit(a.getString("name")).key); null }
        change("/radio/units/remove", "link", R_LINK, "Remove a saved air unit and its pairing key", P("name", T.TEXT, needed = true), screen = "always") { a, j -> val u = unit(a.getString("name"))
            j.ask("Remove ${u.name}?\n\nIts pairing key is deleted from this list. To use it again, it must be paired again with its SET button.", "Remove", true); SkyRadio.remove(u.key); null }
        change("/radio/repair", "link", R_LINK, "Sync the data channel settings of both radios (part of \"Sync radio settings\"): when data arrives late or not at all, or when they do not match modem R11. Not the frequency ranges. Takes minutes", flight = "always", guard = radio) { _, j ->
            need(SkyRadio.trouble || SkyRadio.airHost(SkyRadio.linked())?.let { SkyRadio.channelsWait(it) != SkyRadio.Channels.OK } == true, "The settings are correct"); msg(SkyRadio.updateSettings(ranges = false) { j.tell(it) }) }

        val mav = "MAVLink sharing (experimental)"; val vid = "Video sharing (experimental)"
        change("/mavlink", "link", mav, "Share MAVLink with another computer", on(false), P("source", T.ONE, of = listOf("mlrs", "airunit")), P("computer", T.TEXT, "IP address, empty = remove"), P("control", T.BOOL, "that computer may control the drone"),
            screen = "to allow control", flight = "to switch it or change the source: QGroundControl restarts", whenFlight = { it.has("on") || it.has("source") }) { a, j ->
            // first check everything, then change: a refused request changes nothing
            val h = a.text("computer"); val v0 = a.bool("on"); val runs = MavShare.runs(); val then = v0 ?: runs
            if (!h.isNullOrBlank()) MavShare.checkHost(h) else if (h != null) need(!then, "The address can only be removed while sharing is off")
            if (then) need((h ?: MavShare.host).isNotEmpty(), "Set \"computer\" first")
            if (v0 == true && (a.text("source")?.let { it == "airunit" } ?: MavShare.air)) radioReady()
            if (a.bool("control") == true) need(then, "Sharing is off")
            if (v0 == false && runs) MavShare.set(false)
            if (h != null) { if (h.isBlank()) MavShare.forgetHost() else MavShare.useHost(h) }
            a.text("source")?.let { MavShare.source(it == "airunit") }
            if (v0 == true && MavShare.status() == null) MavShare.set(true)
            a.bool("control")?.let { v -> if (v) { need(MavShare.status() != null, "Sharing is off"); j.ask("Allow control from ${MavShare.host}?\n\nThat computer can change flight modes, missions and parameters, also in flight. The last command counts, whoever sends it.", "Allow control", true) }; MavShare.setControl(v) }; null }
        change("/video", "link", vid, "Share the video of a camera on the air unit", on(false), P("camera", T.TEXT, "RTSP address, empty = remove"), P("mobile", T.BOOL, "also over the mobile network")) { a, _ ->
            val c = a.text("camera"); val v0 = a.bool("on"); val then = v0 ?: (VideoShare.service != null)
            if (!c.isNullOrBlank()) VideoShare.checkCamera(c) else if (c != null) need(!then, "The address can only be removed while sharing is off")
            if (v0 == true) { need(MavShare.host.isNotEmpty(), "Set the computer address with POST /mavlink first"); need((c ?: VideoShare.camera).isNotEmpty(), "Set \"camera\" first"); radioReady() }
            if (v0 == false) VideoShare.set(false)
            if (c != null) { if (c.isBlank()) VideoShare.forgetCamera() else VideoShare.setCamera(c) }
            a.bool("mobile")?.let { VideoShare.setMobile(it) }; if (v0 == true) VideoShare.set(true); null }

        // ================= internal radio =================
        change("/radio/band", RADIO, "Radio", "Band; the radio restarts", P("band", T.ONE, needed = true, of = SkyRadio.BANDS.map { it.second }), flight = "always", guard = airRadio) { a, j -> j.tell("Setting the band. The radio restarts")
            SkyRadio.setBand(SkyRadio.BANDS.first { it.second == a.getString("band") }.first); Thread.sleep(15_000); null }
        change("/radio/power", RADIO, "Radio", "Maximum power of the controller; the air unit sets its own", P("mw", T.ONE, needed = true, of = SkyRadio.POWERS.map { mw(it)!! }), flight = "always", guard = radio) { a, _ ->
            val dbm = SkyRadio.POWERS.first { mw(it) == a.getInt("mw") }; val own = SkyRadio.setPower(dbm)
            check(own == dbm) { "The radio reports ${mw(own) ?: "unknown"} mW" }; obj("power_mw" to mw(own)) }
        val widths = SkyRadio.WIDTHS.map { mhz(it.first)!! }; val ups = SkyRadio.UPLINKS.map { mhz(it.first)!! }
        change("/radio/channel", RADIO, "Channel", "A link mode, or bandwidths and airtime; what is left out stays, or follows as on the page", P("mode", T.ONE, of = SkyRadio.MODES), P("down_mhz", T.ONE, of = widths), P("up_mhz", T.ONE, of = ups),
            P("airtime", T.ONE, "downlink/uplink", of = SkyRadio.SHARES.map { it.second.replace(" ", "") }), flight = "always", guard = radio) { a, _ ->
            val m = a.text("mode")?.let { n -> SkyRadio.modes(SkyRadio.read().band).first { it.name == n } }
            if (m != null) { require(a.length() == 1) { "Use either \"mode\" or the separate values" }; SkyRadio.setChannel(m.width, m.split, m.up) }
            else { val s = SkyRadio.read(); val w = a.opt("down_mhz")?.let { code(it) } ?: s.bandwidth ?: 3; val t = a.text("airtime")?.let { x -> SkyRadio.SHARES.first { it.second.replace(" ", "") == x }.first } ?: s.split ?: 0
                val u = a.opt("up_mhz")?.let { code(it) } ?: SkyRadio.uplink(w, t, s.up ?: 0, a.has("airtime"))
                require(SkyRadio.allowed(w, u)) { "This uplink bandwidth is not possible with a downlink of ${SkyRadio.widthName(w)}. Possible: " + SkyRadio.UPLINKS.filter { SkyRadio.allowed(w, it.first) }.joinToString(", ") { it.second } }
                SkyRadio.setChannel(w, t, u) }
            SkyRadio.read().let { obj("down_mhz" to mhz(it.bandwidth), "up_mhz" to mhz(it.up), "airtime" to share(it.split)) } }
        change("/radio/hopping", RADIO, "Channel", "Frequency hopping, or a fixed frequency", on(), P("mhz", T.NUM, "the fixed frequency, with \"on\": false"), flight = "always", guard = radio) { a, _ ->
            if (a.getBoolean("on")) SkyRadio.setFixed(null) else { require(a.has("mhz")) { "\"mhz\" is required to switch hopping off" }; SkyRadio.setFixed(a.getDouble("mhz")) }; null }
        change("/radio/encryption", RADIO, "Channel", "Encryption of the link (AES); the radio restarts", on(), screen = "to switch it off", flight = "always", guard = airRadio) { a, j -> val v = a.getBoolean("on")
            if (!v) j.ask("Switch encryption off?\n\nOthers with the same type of radio could then receive video and telemetry. The radio restarts and the control link is interrupted for about a minute.", "Switch off", true)
            SkyRadio.setEncryption(v); Thread.sleep(15_000); null }
        change("/radio/restart", RADIO, "Service", "Restart the internal radio", flight = "always", guard = airRadio) { _, _ -> SkyRadio.restart(); Thread.sleep(15_000); null }
        change("/radio/defaults", RADIO, "Service", "2.4 GHz, 25 mW, Standard, hopping on; the pairing is kept", flight = "always", guard = airRadio) { _, _ -> SkyRadio.defaults(); Thread.sleep(15_000); null }
        change("/airunit/serial", RADIO, "Air unit", "Baud rate of a serial port of the air unit", P("port", T.ONE, needed = true, of = listOf(0, 1)), P("baud", T.ONE, needed = true, of = SkyRadio.SPEEDS), flight = "always", guard = radio) { a, _ ->
            SkyRadio.setSpeed(a.getInt("port"), SkyRadio.SPEEDS.indexOf(a.getInt("baud"))); null }
        change("/airunit/counters/reset", RADIO, "Air unit", "Set the counters of the control link in the air unit to zero", guard = airRadio) { _, _ -> SkyRadio.resetAirCounters(); null }
        change("/airunit/restart", RADIO, "Air unit", "Restart the air unit", flight = "always", guard = airRadio) { _, _ -> SkyRadio.restartAirUnit(); null }

        // ================= sticks page, telemetry, Lua =================
        change("/gamepad", "sticks", "Sticks as gamepad", "The sticks as an Android joystick", on(false), P("boot", T.BOOL)) { a, j -> a.bool("on")?.let { j.local("set", "switch" to "gamepad", "on" to it) }; a.bool("boot")?.let { j.local("setboot", "switch" to "gamepad", "on" to it) }; null }
        change("/telemetry/units", "telemetry", "Units", "Units of the Telemetry page (the API itself always uses m/s and metres)", P("speed", T.ONE, of = Units.Speed.values().map { it.label }), P("altitude", T.ONE, of = Units.Height.values().map { it.label })) { a, _ -> Telemetry.setUnits(Local.ctx, a.text("speed"), a.text("altitude")); null }
        change("/telemetry/callouts", "telemetry", "Callouts", "Callouts (audio is not available yet)", P("airspeed", T.BOOL), P("mode", T.BOOL)) { a, _ -> ApiUi.onMain { for (k in listOf("airspeed", "mode")) a.bool(k)?.let { Telemetry.setCallout(Local.ctx, "callout_$k", it) } }; null }
        change("/module/restart", "power", "Power switches", "Restart a module that is powered by the USB-A port", flight = "always") { _, _ -> need(JackModule.canRestart(), "H30NG boot patch required"); JackModule.restart(); null }
        val sc = "Scripts"; val script = P("id", T.TEXT, "as listed by GET /lua", true)
        fun find(a: JSONObject) = LuaScripts.list(Local.ctx).firstOrNull { it.id == a.getString("id") } ?: throw Api.Fail(400, "Unknown script. Possible: " + LuaScripts.list(Local.ctx).joinToString(", ") { it.id })
        change("/lua/update", "lua", sc, "Fetch the latest scripts from GitHub") { _, _ -> obj("results" to arr(LuaScripts.update(Local.ctx)) { it }) }
        change("/lua/version", "lua", sc, "Release or development version of a script", script, P("development", T.BOOL, needed = true)) { a, _ -> need(find(a).builtin, "Imported scripts have one version"); LuaScripts.setDev(Local.ctx, a.getString("id"), a.getBoolean("development")); null }
        change("/lua/import", "lua", sc, "Import a script", FILE) { a, _ -> msg(LuaScripts.import(Local.ctx, uri(a))) }
        change("/lua/remove", "lua", sc, "Remove an imported script", script, screen = "always") { a, j -> val s = find(a); need(!s.builtin, "Only imported scripts can be removed"); j.ask("Remove ${s.name}?", "Remove", true); LuaScripts.remove(Local.ctx, s.id); null }

        // ================= power =================
        for ((name, text) in listOf("radio" to "Internal Skydroid radio", "mcu" to "Stick controller", "fan" to "Fan", "usba" to "USB-A port", "speaker" to "Speaker amplifier", "eth" to "Ethernet; comes back after 60 seconds without \"keep\"")) {
            val p = listOfNotNull(on(false), P("boot", T.BOOL), if (name == "eth") P("keep", T.BOOL, "stay off") else null)
            change("/switches/$name", if (name == "radio") "link" else "power", if (name == "radio") R_LINK else "Power switches", text, *p.toTypedArray(), flight = if (name in setOf("fan", "speaker")) "" else "to switch it off", whenFlight = { it.bool("on") == false },
                guard = if (name == "radio" || name == "eth") { a -> need(a.bool("on") != false || !RadioFw.unsafe(RadioFw.Side.OWN), "The last radio firmware update could not be verified. Repeat it first") } else null) { a, j ->
                a.bool("on")?.let { j.local("set", "switch" to name, "on" to it) }; if (a.bool("keep") == true) Switches.keepEthOff()
                a.bool("boot")?.let { j.local("setboot", "switch" to name, "on" to it) }; null }
        }
        change("/power/pd", "power", "Chargers & USB", "USB-PD 9 V service, until the next restart", on()) { a, j -> j.local("set", "switch" to "pd", "on" to a.getBoolean("on")); null }
        change("/power/limit", "power", "Chargers & USB", "Charging power limit", P("percent", T.INT, "70 to 100, in steps of 5", true)) { a, _ -> need(PdLevel.supported(), "H30NG boot patch 1.11 required"); val p = a.getInt("percent")
            require(p in PdLevel.MIN..PdLevel.MAX && p % 5 == 0) { "percent must be 70 to 100, in steps of 5" }; PdLevel.set(p); null }
        change("/power/screen", null, null, "Screen on or off", on()) { a, j -> if (a.getBoolean("on")) ApiUi.wake() else j.local("power", "action" to "screen_off"); null }
        for ((path, action, q, yes) in listOf(listOf("/power/restart", "reboot", "Restart the controller now?", "Restart"), listOf("/power/off", "poweroff", "Switch off the controller now?", "Power off")))
            change(path, null, null, q.substringBefore(" now").substringBefore('?'), screen = "always", flight = "always") { _, j -> j.ask(q, yes, true); need(!RadioFw.unsafe(RadioFw.Side.OWN), "The last radio firmware update could not be verified. Repeat it first"); j.local("power", "action" to action); null }

        // ================= network =================
        val eth = "Ethernet port"; val remote = "Remote access"; val adb = "ADB access"
        change("/network/ethernet", "network", eth, "Use of the Ethernet port, fixed MAC address", P("mode", T.ONE, "android also switches the internal radio off", of = listOf("radio", "android")), P("fix_mac", T.BOOL), flight = "to change the mode", whenFlight = { it.has("mode") }) { a, _ ->
            a.bool("fix_mac")?.let { need(BootInstall.has("mac"), "H30NG boot patch required"); Eth.fixMac(it) }
            a.text("mode")?.let { m -> val android = m == "android"; if (android && Switches.writable("radio") && Switches.isOn("radio")) { Switches.set("radio", false); Switches.setBoot("radio", false) }; Eth.setAndroid(android) }; null }
        change("/network/mobile", "network", "Mobile network (4G)", "Mobile data", P("data", T.BOOL), P("roaming", T.BOOL)) { a, _ -> a.bool("data")?.let { Mobile.setData(it) }; a.bool("roaming")?.let { Mobile.setRoaming(it) }; null }
        change("/network/usb", "network", "Internet sharing over USB", "Internet for the computer on the USB port", on(false), P("mobile", T.BOOL, "also mobile data")) { a, _ -> a.bool("on")?.let { Share.set(it) }; a.bool("mobile")?.let { Share.setMobile(it) }; null }
        change("/access/ssh", "network", remote, "SSH server, password and keys", on(false), P("password", T.TEXT, "at least 8 characters, empty = remove"), P("add_keys", T.TEXT, "public keys"), P("remove_keys", T.BOOL, "all"), screen = "always, except to switch it off") { a, j ->
            need(BootInstall.has("ssh"), "H30NG boot patch required")
            val what = listOfNotNull(if (a.bool("on") == true) "Enable the SSH server" else null, a.text("password")?.let { if (it.isEmpty()) "Remove the SSH password" else "Set a new SSH password" }, if (a.has("add_keys")) "Add SSH keys" else null, if (a.bool("remove_keys") == true) "Remove all SSH keys" else null)
            if (what.isNotEmpty()) j.ask(what.joinToString("\n") + "?\n\nAnyone with the password or a key has full control of this controller from every connected network.", "Allow", true)
            if (a.bool("remove_keys") == true) Ssh.clearKeys(); a.text("add_keys")?.let { Ssh.addKeys(it) }; a.text("password")?.let { Ssh.setPassword(it.ifEmpty { null }) }; a.bool("on")?.let { Ssh.set(it) }; null }
        change("/access/adb", "system", adb, "ADB", on(false, "off also ends the API over USB"), P("network", T.BOOL, "port 5555"), P("while_off", T.BOOL), P("all_computers", T.BOOL, "without approval"), P("revoke", T.BOOL, "all approved computers"),
            screen = "to switch ADB off, to allow the network or all computers, to revoke") { a, j ->
            val what = listOfNotNull(if (a.bool("on") == false) "Switch ADB off" else null, if (a.bool("network") == true) "Allow ADB over the network (port 5555)" else null, if (a.bool("all_computers") == true) "Allow all computers without approval" else null, if (a.bool("revoke") == true) "Revoke all approved computers" else null)
            if (a.has("while_off")) need(Adb.offSupported(), "H30NG boot patch 1.2 required"); if (a.has("all_computers")) need(Adb.openSupported(), "H30NG boot patch 1.5 and a userdebug version of Android required")
            if (what.isNotEmpty()) j.ask(what.joinToString("\n") + "?\n\nA computer with ADB access has full access to this controller.", "Allow", true)
            a.bool("while_off")?.let { Adb.setWhileOff(it) }; a.bool("all_computers")?.let { Adb.setOpen(it) }; a.bool("network")?.let { Adb.setNet(it) }; if (a.bool("revoke") == true) Adb.forget(); a.bool("on")?.let { Adb.set(it) }; null }
        change("/settings", "network", "API", "Settings of the API. \"Skip confirmations\" exists on the screen only", P("show_changes", T.BOOL), P("mode", T.ONE, of = Api.Mode.values().map { it.name.toLowerCase() }), screen = "to change the mode") { a, j ->
            a.bool("show_changes")?.let { Api.showChanges = it }
            a.text("mode")?.let { t -> val m = Api.Mode.valueOf(t.toUpperCase()); j.ask("Set the API to \"${m.label}\"?" + if (m == Api.Mode.NETWORK) "\n\nEveryone with the key can operate this controller over Wi-Fi, Ethernet and VPN. The connection is not encrypted." else "", "Set"); Thread { Thread.sleep(1500); Api.mode = m }.start() }; null }
        change("/settings/renew_key", "network", "API", "Renew the key; the new one is only shown on the screen", screen = "always") { _, j -> j.ask("Renew the API key?\n\nThe present key no longer works. The new one is on the Network page.", "Renew", true); Thread { Thread.sleep(1500); Api.newKey() }.start(); null }

        // ================= system =================
        change("/theme", "system", "Appearance", "Colours of the app", P("theme", T.ONE, needed = true, of = listOf("dark", "light"))) { a, _ -> ApiUi.onMain { val d = a.getString("theme") == "dark"; if (Theme.dark != d) { Theme.set(Local.ctx, d); MainActivity.now?.rebuild() } }; null }
        change("/diagnostics", "system", "Diagnostics", "Save diagnostics to Downloads; takes up to a minute") { _, _ -> msg(Diagnostics.save()) }
        val deb = "Debian Linux"; val dGuard: (JSONObject) -> Unit = { need(Debian.supported(), "H30NG boot patch required") }
        change("/debian", "system", deb, "Start or stop Debian", on(false), P("boot", T.BOOL), guard = dGuard) { a, _ -> a.bool("on")?.let { if (it) Debian.start() else Debian.stop() }; a.bool("boot")?.let { BootConf.set("debian", if (it) "on" else "off") }; null }
        val velo = "Velocidrone"
        change("/velocidrone", "system", velo, "What is switched on while the game runs; the sound fix is for all games and needs a restart", P("sticks", T.BOOL), P("speaker", T.BOOL), P("sound_fix", T.BOOL)) { a, _ ->
            a.bool("sticks")?.let { Velocidrone.sticks = it }; a.bool("speaker")?.let { Velocidrone.speaker = it }
            a.bool("sound_fix")?.let { need(GameSound.supported(), "H30NG boot patch 1.15 required"); need(GameSound.fits(), "Not available for this Android version"); GameSound.set(it) }; null }
        change("/velocidrone/start", "system", velo, "Start the game with OpenGL") { _, _ -> need(Velocidrone.version() != null, "Velocidrone is not installed"); Velocidrone.start(); null }
        change("/boot/originals/save", "system", "Boot", "Save an original boot image to Downloads", P("build", T.TEXT, "as listed by GET /boot", true)) { a, _ -> said(BootInstall.exportBackup(BootInstall.backups().firstOrNull { it.build == a.getString("build") } ?: throw Api.Fail(400, "Unknown original")), "Export failed", "The copy") }
        // Only on the screen, never here: installing or removing Debian or any other subsystem, writing radio firmware, stick firmware, the boot patch, original boot images and the
        // power-on logo, choosing the start slot, and fastboot. Also not: running Lua scripts (the texts do not tell which line is selected).
        val bs = "Boot screens"
        change("/bootscreen/logo/save", "system", bs, "Save the logo to Pictures") { _, _ -> msg(BootScreenLocal.saveLogo()) }
        change("/bootscreen/animation", "system", bs, "Replace the boot animation with a picture or a bootanimation.zip", FILE, P("fill", T.BOOL)) { a, _ -> need(BootScreenLocal.animSupported(), "H30NG boot patch 1.6 required")
            val f = File(uri(a).path); val n = File(BootScreenLocal.DIR, "bootanimation.new"); val bm = BitmapFactory.decodeFile(f.path)
            try { if (bm != null) n.writeBytes(BootScreen.bootZip(BootScreen.fit(bm, a.optBoolean("fill")))) else BootScreenLocal.checkedAnim(f.inputStream(), n); BootScreenLocal.useAnim(n) } finally { n.delete() }
            msg("The new animation is shown after the next restart.") }
        change("/bootscreen/animation/restore", "system", bs, "Restore the original boot animation") { _, _ -> need(BootScreenLocal.animFile() == BootScreenLocal.ANIM, "The original animation is in use"); BootScreenLocal.dropAnim(); null }
        change("/bootscreen/animation/save", "system", bs, "Save the boot animation to Pictures") { _, _ -> msg(BootScreenLocal.saveAnim()) }
        change("/update", "system", "H30NG components", "Check for a new version of H30NG, and install it", P("install", T.BOOL, needed = true), screen = "to install") { a, j -> need(Updates.published, "No public release available"); val r = Updates.latest()!!
            val newer = Updates.newer(r.version, version()); val o = obj("latest" to r.version, "newer" to newer); if (!a.getBoolean("install") || !newer) return@change o
            j.ask("Update H30NG to ${r.version}?\n\nThe app restarts after the update.", "Update"); val f = Updates.download(r) { j.tell("Downloading", it) }; var e: String? = null; j.tell("Installing. H30NG restarts"); Updates.install(f) { e = it }
            val end = SystemClock.elapsedRealtime() + 120_000; while (e == null && SystemClock.elapsedRealtime() < end) Thread.sleep(500); throw IllegalStateException(e ?: "Android did not answer") }

        // ================= screen =================
        change("/ui/page", null, null, "Open a page of the app, and bring H30NG to the front", P("page", T.ONE, needed = true, of = PAGES), P("card", T.TEXT, "title of a card to show"), free = true) { a, _ -> val m = ApiUi.front()
            ApiUi.onMain { if (!m.reveal(a.getString("page"), a.text("card"))) throw Api.Fail(409, "Work on the open page would be lost. Finish it first") }; Thread.sleep(700)
            a.text("card")?.let { c -> ApiUi.onMain { m.findCard(c) } ?: throw Api.Fail(400, "This page has no card \"$c\"") }; null }
        val screens = linkedMapOf("apn" to Settings.ACTION_APN_SETTINGS, "vpn" to "android.net.vpn.SETTINGS", "storage" to Settings.ACTION_INTERNAL_STORAGE_SETTINGS, "date" to Settings.ACTION_DATE_SETTINGS)
        change("/ui/android", null, null, "Open one of Android's own screens, or an installed VPN app", P("screen", T.ONE, of = screens.keys.toList()), P("vpn_app", T.TEXT, "its name")) { a, _ ->
            val i = a.text("screen")?.let { Intent(screens[it]) } ?: Vpn.apps().firstOrNull { it.second == a.getString("vpn_app") }?.let { Local.ctx.packageManager.getLaunchIntentForPackage(it.first) } ?: throw Api.Fail(400, "Installed: " + Vpn.apps().joinToString(", ") { it.second })
            Local.ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); null }
    }
    private val PAGES: List<String> get() = listOf("overview", "sticks", "link", "radio", "telemetry", "lua", "power", "network", "system")
}
