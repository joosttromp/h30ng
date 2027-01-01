import org.h30ng.tool.TelemData
import org.h30ng.tool.Units
import org.h30ng.tool.TelemData.State
import java.io.File
/** args: capture.json (src/luahost/captures). Replays the recorded jack line, then lets the flight controller go silent. */
var fails = 0
fun check(n: String, ok: Boolean, i: Any? = "") { println((if (ok) "ok   " else "FAIL ") + n + "  " + i); if (!ok) fails++ }
fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
fun main(a: Array<String>) {
    val t = TelemData(); val cnt = IntArray(256); var now = 0L
    fun put(type: Int, pl: String, at: Long) { cnt[type]++; t.feed(byteArrayOf(0xEA.toByte(), 0, type.toByte()) + hex(pl) + byteArrayOf(0), cnt[type] and 255, at) }
    check("empty: no module", t.state(0) == State.NO_MODULE)
    val last = HashMap<Int, String>(); var liveAt = -1L; var drops = 0
    for (m in Regex("""\[([\d.]+), (\d+), (\d+), "([0-9a-f]*)", true]""").findAll(File(a[0]).readText())) {
        val (ts, ad, ty, h) = m.destructured
        if (ad != "234") continue
        now = 10000 + (ts.toDouble() * 1000).toLong(); put(ty.toInt(), h, now); last[ty.toInt()] = h
        if (t.state(now) == State.LIVE) { if (liveAt < 0) liveAt = now } else if (liveAt >= 0) drops++
    }
    val v = t.values(now)
    check("live within 0.5 s, never dropped", liveAt in 10000..10500 && drops == 0, "at ${liveAt - 10000} ms, drops $drops")
    check("battery", v.volt == 16.2 && v.amp == 1.2 && v.mah == 420 && v.percent == 87)
    check("position, altitude, satellites, fix", v.lat == 47.3977419 && v.lon == 8.5455938 && v.altitudeGps == 488 && v.sats == 14 && v.fix == 3)
    check("altitude above start, climb, home", v.altitude == 0.0 && v.climb == 0.0 && v.homeDistance == 0)
    check("airspeed, attitude", v.airspeed!! in 13.0..17.0 && Math.abs(v.pitch!!) < 11.6 && Math.abs(v.roll!!) < 17.3, "${v.airspeed} ${v.pitch} ${v.roll}")
    check("mode, disarmed", v.mode == "STAB" && v.armed == false, v.mode)
    check("link", v.upLq == 100 && v.downLq == 100 && v.upRssi!! in -20..-10 && v.downRssi!! in -20..-10 && v.txPower == 50, "${v.upRssi} ${v.downRssi} ${v.txPower}")
    check("mLRS: no signal-to-noise value towards the aircraft, one from it", v.upSnr == null && v.downSnr != null, "${v.upSnr} ${v.downSnr}")
    // flight controller silent: link stats go on, mLRS repeats every type each 2.5 s
    val t0 = now; var silent = -1L; var back = false
    while (now < t0 + 30000) { now += 20; put(0x14, last[0x14]!!, now)
        for ((i, k) in listOf(2, 7, 8, 9, 10, 0x1E, 0x21).withIndex()) if ((now - t0 - 20 * i) % 2520 == 0L && now > t0 + 1000) put(k, last[k]!!, now)
        if (t.state(now) == State.NO_FLIGHT_DATA) { if (silent < 0) silent = now - t0 } else if (silent >= 0) back = true }
    check("silent flight controller found in about 3 s, repeats do not revive it", silent in 2500..3200 && !back, "$silent ms")
    check("last values kept, marked not live", t.values(now).let { !it.live && it.volt == 16.2 })
    put(0x1E, "000100010001", now + 10); check("new data: live at once", t.state(now + 10) == State.LIVE)
    put(0x14, "f26400ff000108f3000b", now + 20); check("link quality 0: no receiver", t.state(now + 20) == State.NO_RECEIVER)
    check("module gone after 1.5 s", t.state(now + 1600) == State.NO_MODULE)
    // positive dBm (specification), high altitude, climb
    val u = TelemData(); u.feed(hex("ea0014" + "3c0064" + "05000103" + "46630700"), 1, 1); u.feed(hex("ea00098bb80000"), 1, 1); u.feed(hex("ea0007ff3800"), 1, 1)
    check("other encodings", u.values(2).let { it.upRssi == -60 && it.downRssi == -70 && it.altitude == 3000.0 && it.climb == -2.0 && it.txPower == 100 })
    u.feed(hex("ea0002"), 1, 1); u.feed(hex("ea000200000000"), 1, 1); u.values(3); check("short frames: ignored", true)
    fun snr(x: String, at: Long) = u.feed(hex("ea0014" + "3c0064" + x + "000103" + "46630700"), 1, at)
    check("signal-to-noise 5", u.values(3).upSnr == 5); snr("ff", 4); check("real -1 dB is shown once other values were seen", u.values(4).upSnr == -1)
    check("units", Math.round(100 * Units.Speed.KMH.per) == 360L && Math.round(1000 * Units.Speed.KT.per) == 1944L && Math.round(1000 * Units.Height.FT.per) == 3281L && Math.round(10 * Units.Height.FT.climb) == 1969L)
    // straight from an air unit: no link statistics; armed only when the flight controller can tell
    TelemData().let { d -> d.direct = true; fun mode(m: String, at: Long) = d.feed(byteArrayOf(0xC8.toByte(), 0, 0x21) + m.toByteArray() + byteArrayOf(0, 0), (at / 100).toInt() and 255, at)
        check("air unit: silent", d.state(0) == State.NO_FLIGHT_DATA && d.armedForSure(0) == false)
        mode("STAB", 100); mode("STAB", 200); check("air unit: live, armed unknown", d.state(200) == State.LIVE && d.armedForSure(200) == null)
        mode("STAB*", 300); check("disarmed", d.armedForSure(300) == false); mode("STAB", 400); check("armed", d.armedForSure(400) == true)
        d.clear(); mode("STAB", 500); mode("STAB", 600); check("still known after reconnecting", d.armedForSure(600) == true); check("silent again", d.state(5000) == State.NO_FLIGHT_DATA && d.armedForSure(5000) == false) }
    // ArduPilot passthrough 0x5005: speed 18.4 m/s, with and without the airspeed mark
    val q = TelemData()
    fun pt(v: Long, at: Long) = q.feed(byteArrayOf(0xEA.toByte(), 0, 0x80.toByte(), 0xF0.toByte(), 0x05, 0x50) + ByteArray(4) { (v shr (8 * it)).toByte() } + byteArrayOf(0), 1, at)
    val speed = (184L / 10 shl 10) or (1L shl 9)
    pt(speed, 1000); check("passthrough speed without the mark is not called airspeed", q.values(1000).airspeed == null)
    pt(speed or (1L shl 28), 1200); pt(speed, 1400); check("marked: airspeed, also after a ground speed", q.values(1400).airspeed == 18.0, q.values(1400).airspeed)
    TelemData().let { d -> d.feed(byteArrayOf(0xC8.toByte(), 0, 0x7F, 0xF0.toByte(), 0x05, 0x50) + ByteArray(4) { ((speed or (1L shl 28)) shr (8 * it)).toByte() } + byteArrayOf(0), 1, 1000); check("passthrough as type 7F, through an air unit", d.values(1000).airspeed == 18.0, d.values(1000).airspeed) }
    fun std(type: Int, pl: String) { q.feed(byteArrayOf(0xEA.toByte(), 0, type.toByte()) + hex(pl) + byteArrayOf(0), 1, 1500) }
    std(0x0A, "0000"); check("airspeed 0 on the ground is a value", q.values(1500).airspeed == 0.0)
    std(0x02, "00000001000000010" + "2d0" + "0000" + "03e8" + "0c"); check("airspeed 0 at 20 m/s is no measurement", q.values(1500).groundspeed == 20.0 && q.values(1500).airspeed == null, q.values(1500).groundspeed)
    flightTests()
    println("TelemDataTest: ${if (fails == 0) "ok" else "FAIL"} ($fails failures)"); if (fails > 0) System.exit(1)
}
