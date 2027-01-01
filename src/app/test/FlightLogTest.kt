import org.h30ng.tool.*
import kotlin.math.*
/** A made-up flight: disarmed on the ground, 2 min away from home at 20 m/s, 60 s back. */
fun vals(live: Boolean = true, armed: Boolean? = true, lat: Double? = 47.0, lon: Double? = 8.0, gs: Double = 20.0, amp: Double = 10.0, mah: Int = 0, pct: Int = 100, mode: String = "AUTO",
         fix: Int? = null, sats: Int = 12, hd: Int? = null, hb: Double? = null, lq: Int? = 100, course: Double = 0.0) =
    TelemData.Values(if (live) TelemData.State.LIVE else TelemData.State.NO_FLIGHT_DATA, live, null, gs, 0.0, 50.0, 500, course, 0.0, 0.0, 0.0, 16.0, amp, mah, pct, lat, lon, sats, fix, hd, hb, mode, armed, -60, lq, 10, -60, 100, 10, 100)
fun near(a: Double?, b: Double, tol: Double) = a != null && abs(a - b) <= tol
fun flightTests() {
    val M = 180 / PI / 6371000.0                      // degrees latitude per metre
    val f = FlightLog(); var t = 1000L
    repeat(50) { f.update(vals(armed = false, gs = 0.0, mode = "STAB"), t); t += 200 }
    var w = f.view(vals(armed = false), t)
    check("disarmed: no home, no trail, no time", w.home == FlightLog.Home.NONE && w.trail.isEmpty() && w.flightMs == null && w.distance == null)
    val t0 = t; val cap = 5000.0; var v = vals()
    fun fly(sec: Int, from: Double, dir: Int) { for (i in 1..sec * 5) { t += 200; val used = (t - t0) / 1000.0 * 10 / 3.6
        v = vals(lat = 47.0 + (from + dir * i * 4) * M, mah = used.toInt(), pct = (100 - used / cap * 100).roundToInt()); f.update(v, t) } }
    f.update(vals(), t); fly(120, 0.0, 1); w = f.view(v, t)
    check("home at arming, 2400 m to the south", w.home == FlightLog.Home.ARMED && near(w.distance, 2400.0, 1.0) && near(w.bearing, 180.0, 0.1), "${w.distance} ${w.bearing}")
    check("flight time", w.flightMs == 120_000L, w.flightMs)
    check("trail", w.trail.size in 250..481 && near(w.trail.last().north, 2400.0, 10.0), w.trail.size)
    // 333 mAh used of 5000 = 93 %; to 20 %: 3650 mAh at 10 A = 1314 s. Percent has steps of 1, so a wide margin
    check("battery: time to the reserve", near(w.battery.secondsToReserve, 1314.0, 110.0), w.battery.secondsToReserve)
    check("battery: way home 120 s = 6.7 %", near(w.battery.homePercent, 6.7, 0.6), w.battery.homePercent)
    check("battery: turn back in half of what is spare", near(w.battery.turnBackS, (1314.0 - 120) / 2, 60.0), w.battery.turnBackS)
    fly(60, 2400.0, -1); w = f.view(v, t); check("on the way back", near(w.distance, 1200.0, 1.0))
    f.update(vals(live = false), t + 100); f.update(v, t + 200); w = f.view(v, t + 200)
    check("telemetry lost and back in the messages", w.messages[0].text == "Telemetry is back" && w.messages[1].text == "Telemetry lost", w.messages.map { it.text })
    f.update(vals(armed = false), t + 1000); w = f.view(vals(armed = false), t + 50_000)
    check("disarmed: time stops, home stays, no estimates", w.flightMs == 181_000L && w.home == FlightLog.Home.ARMED && w.battery.rangeM == null, w.flightMs)
    f.update(vals(lat = 47.0 + 300 * M), t + 60_000); w = f.view(vals(), t + 60_000)
    check("armed again: new home, trail and time", near(w.homeN, 300.0, 0.5) && w.trail.size == 1 && w.flightMs == 0L)

    val low = vals(mah = 3950, pct = 21, lat = 47.0 + 3000 * M); val g = FlightLog(); g.update(vals(armed = false), 0); g.update(vals(), 200)
    for (i in 1..200) g.update(low, 200L + i * 200); w = g.view(low, 40_200)
    check("far away with a low battery: turn back now", w.messages[0].text == "Battery: turn back to home now" && w.messages[0].level == FlightLog.Level.BAD, w.messages.map { it.text })

    w = g.view(vals(mah = 3950, pct = 21, lat = 47.0 + 3000 * M, course = 170.0), 40_200)
    check("... already flying home: says so", w.messages[0].text == "Battery: below 20 % before home", w.messages[0].text)

    val a = FlightLog(); a.update(vals(), 0); w = a.view(vals(), 0)
    check("telemetry begins in flight: only a start point", w.home == FlightLog.Home.FIRST && w.messages.none { it.text.startsWith("Home") })
    a.update(vals(hd = 1000, hb = 90.0), 200); w = a.view(vals(), 200)
    check("... until the flight controller tells home", w.home == FlightLog.Home.FC && near(w.distance, 1000.0, 0.1) && near(w.bearing, 90.0, 0.1))
    val u = FlightLog(); u.update(vals(armed = null), 0); w = u.view(vals(armed = null), 9000); check("armed unknown: start point, no flight time", w.home == FlightLog.Home.FIRST && w.flightMs == null)
    val z = FlightLog(); z.update(vals(armed = false), 0); z.update(vals(lat = 0.0, lon = 0.0), 200); z.update(vals(sats = 3), 400); z.update(vals(fix = 2), 600); w = z.view(vals(), 700)
    check("no position without a fix", w.home == FlightLog.Home.NONE && !w.fixed && w.messages.any { it.text == "No GPS position" })
    z.update(vals(), 800); check("position later than arming: only a start point", z.view(vals(), 800).home == FlightLog.Home.FIRST)
    val s = FlightLog(); s.update(vals(armed = false), 0); s.update(vals(), 200); s.update(vals(lat = 47.0 + 500 * M), 400); s.update(vals(lat = 0.0, lon = 0.0, sats = 0), 600); w = s.view(vals(sats = 0), 700)
    check("GPS lost in flight: last position, distance and trail stay, marked", !w.fixed && near(w.distance, 500.0, 0.5) && near(w.lat, 47.0 + 500 * M, 1e-9) && w.trail.size == 2 && w.messages.any { it.text == "No GPS position" })
    s.update(vals(live = false, lat = null, lon = null), 5000); w = s.view(vals(live = false, lat = null, lon = null), 5000)
    check("telemetry lost and values cleared: last position stays", near(w.lat, 47.0 + 500 * M, 1e-9) && near(w.distance, 500.0, 0.5))
    s.update(vals(armed = false, lat = 48.0), 9000); s.update(vals(lat = 48.0), 9200); w = s.view(vals(), 9200); check("next flight: new home", near(w.distance, 0.0, 0.1) && w.fixed)

    // disconnected: the track goes, but not for a dropout in flight, a short gap or a reopened page
    fun flown(last: TelemData.Values? = null): FlightLog { val q = FlightLog(); q.update(vals(armed = false), 0); q.update(vals(), 200)
        for (i in 1..10) q.update(vals(lat = 47.0 + i * 20 * M), 200L + i * 1000); if (last != null) q.update(last, 11_000); return q }
    val off = vals(live = false, armed = false, lat = null, lon = null); val landed = vals(armed = false, gs = 0.0, lat = 47.0 + 200 * M)
    var q = flown(landed); q.update(off, 12_000); q.update(off, 16_000); w = q.view(off, 16_000); check("short loss on the ground: track stays", w.trail.size > 5)
    q.update(landed, 16_200); q.update(off, 17_000); q.update(off, 21_000); check("... the time starts again with every loss", q.view(off, 21_000).trail.size > 5)
    q.update(off, 22_000); w = q.view(off, 22_000)
    check("disconnected on the ground: track and home gone, flight time and position stay", w.trail.isEmpty() && w.home == FlightLog.Home.NONE && w.flightMs == 10_800L && w.lat != null, "${w.trail.size} ${w.flightMs}")
    q = flown(); q.update(off, 12_000); q.update(off, 700_000); w = q.view(off, 700_000); check("lost in flight: track and home stay", w.trail.size > 5 && w.home == FlightLog.Home.ARMED)
    q.update(vals(armed = null, lat = 47.0 + 200 * M), 700_200); q.update(vals(lat = 47.0 + 220 * M), 700_400); w = q.view(vals(), 700_400); check("... back in flight: track goes on", w.trail.size > 6 && w.home == FlightLog.Home.ARMED, w.trail.size)
    q.update(off, 701_000); q.update(off, 720_000); q.update(vals(armed = null), 720_100); q.update(landed, 720_300); w = q.view(landed, 720_300); check("... back disarmed: track and home gone", w.trail.isEmpty() && w.home == FlightLog.Home.NONE)
    fun px4(gs: Double): FlightLog { val p = FlightLog(); for (i in 0..10) p.update(vals(armed = null, lat = 47.0 + i * 20 * M, gs = if (i == 10) gs else 20.0), i * 1000L); p.update(off, 11_000); p.update(off, 17_000); return p }
    check("armed state unknown: gone when it stood still, kept when it was moving", px4(0.0).view(off, 17_000).trail.isEmpty() && px4(20.0).view(off, 17_000).trail.size > 5)

    val l = FlightLog(); l.update(vals(armed = false), 0); l.update(vals(), 1); for (i in 1..40_000) l.update(vals(lat = 47.0 + i * 6 * M), i * 200L)
    check("long flight: trail stays small", l.view(vals(), 0).trail.size <= 1500, l.view(vals(), 0).trail.size)
    check("weak link is a message", l.view(vals(lq = 40), 0).messages[0].let { it.level == FlightLog.Level.BAD && it.text == "Link to the aircraft: 40 %" })
}
