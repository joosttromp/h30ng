package org.h30ng.tool

import kotlin.math.*

/**
 * What the telemetry screen works out by itself from the values of [TelemData] (no Android classes, so it can be tested on its own): home, flown
 * track, flight time, battery estimates, messages. In memory only: nothing is stored or logged.
 */
class FlightLog {
    /** ARMED = position at arming, FC = told by the flight controller, FIRST = only the first position received (armed state unknown, or telemetry began in flight). */
    enum class Home { NONE, ARMED, FC, FIRST }
    enum class Level { GOOD, INFO, WARN, BAD }
    class Message(val text: String, val level: Level, val at: Long)
    class Point(val north: Double, val east: Double)

    /** Estimates; null = can't be told (yet). All with the average use and speed of the last minute, without wind. */
    class Battery(val secondsToReserve: Double?, val homePercent: Double?, val rangeM: Double?, val turnBackS: Double?)

    /** [north]/[east] of the aircraft and [trail] in metres from the reference point; home likewise. */
    class View(val home: Home, val homeN: Double, val homeE: Double, val north: Double?, val east: Double?, val trail: List<Point>,
        val distance: Double?, val bearing: Double?, val flightMs: Long?, val battery: Battery, val messages: List<Message>,
        /** The last good position, also after the values themselves are gone. */ val lat: Double?, val lon: Double?,
        /** false = no GPS position now: north, east and distance are the last known ones. */ val fixed: Boolean)

    private var refLat = Double.NaN; private var refLon = 0.0
    private var fixed = false; private var lastLat = Double.NaN; private var lastLon = 0.0
    private var home = Home.NONE; private var hn = 0.0; private var he = 0.0
    private var n: Double? = null; private var e: Double? = null
    private val trail = ArrayList<Point>(); private var step = 5.0
    private var armed: Boolean? = null; private var armedAt = -1L; private var flown = 0L; private var hasTime = false
    private var amps = 0.0; private var speed = 0.0; private var avgSince = -1L; private var last = -1L
    private var mode: String? = null; private var live = false; private var everLive = false
    private var lostAt = -1L; private var lostFlying = false; private var moving = false
    private val events = ArrayDeque<Message>()

    private fun say(s: String, l: Level, t: Long) { events.addFirst(Message(s, l, t)); while (events.size > 20) events.removeLast() }
    private fun newFlight() { trail.clear(); step = 5.0; home = Home.NONE; flown = 0; hasTime = false; avgSince = -1 }
    /** Disconnected: track and home belong to the old connection. Flight time and last position stay. */
    private fun forgetTrack() { trail.clear(); step = 5.0; home = Home.NONE; avgSince = -1 }
    private fun setHome(k: Home, north: Double, east: Double, t: Long) {
        if (home == Home.NONE && k != Home.FIRST) say("Home position set", Level.GOOD, t)
        home = k; hn = north; he = east
    }

    @Synchronized fun update(v: TelemData.Values, t: Long) {
        val dt = if (last < 0) 0.0 else ((t - last) / 1000.0).coerceIn(0.0, 5.0); last = t
        if (v.live != live) { live = v.live
            if (!live) say("Telemetry lost", Level.BAD, t) else if (everLive) say("Telemetry is back", Level.GOOD, t); if (live) everLive = true
            if (!live) { lostAt = t; lostFlying = armed == true || (armed == null && moving) } }
        // Silence can be a dropout in flight or a disconnected aircraft, receiver or module. In flight the track stays (it helps to find the aircraft)
        // until the aircraft is back disarmed; otherwise it goes after a few seconds, so that reopening the page or a short gap does not clear it.
        if (!live) { if (lostAt >= 0 && !lostFlying && t - lostAt >= GONE_MS) { forgetTrack(); lostAt = -1 }; return }
        if (lostAt >= 0) {
            if (!lostFlying || v.armed == true || (armed == null && v.armed == null)) lostAt = -1
            else if (v.armed == false) { if (t - lostAt >= GONE_MS) forgetTrack(); lostAt = -1 }      // not known yet: look again at the next values
        }
        moving = (v.groundspeed ?: 0.0) > 3
        val was = armed
        if (v.armed != null && v.armed != was) {
            if (v.armed == true) { if (was == false) newFlight(); armedAt = t; hasTime = true; if (was == false) say("Armed", Level.WARN, t) }
            else { if (was == true) { flown += t - armedAt; say("Disarmed", Level.GOOD, t) }; armedAt = -1 }
            armed = v.armed
        }
        if (v.mode != null && v.mode.isNotEmpty() && v.mode != mode) { val m = mode; mode = v.mode; if (m != null) say("Mode: $m → ${v.mode}", Level.INFO, t) }
        position(v, t, was)
        // averages over about a minute, only while flying
        val i = v.amp; val g = v.groundspeed
        if (armed != false && i != null && g != null && g > 3) {
            if (avgSince < 0) { avgSince = t; amps = i; speed = g }
            val k = 1 - exp(-dt / 60); amps += (i - amps) * k; speed += (g - speed) * k
        }
    }

    private fun position(v: TelemData.Values, t: Long, was: Boolean?) {
        val la = v.lat; val lo = v.lon
        if (la == null || lo == null || (la == 0.0 && lo == 0.0) || (v.fix != null && v.fix < 3) || (v.fix == null && (v.sats ?: 0) < 5)) { fixed = false; return }
        fixed = true
        lastLat = la; lastLon = lo
        if (refLat.isNaN()) { refLat = la; refLon = lo }
        val x = Math.toRadians(lo - refLon) * R * cos(Math.toRadians(refLat)); val y = Math.toRadians(la - refLat) * R
        n = y; e = x
        val justArmed = armed == true && was == false
        if (justArmed) setHome(Home.ARMED, y, x, t)
        else if (home == Home.NONE && armed != false) setHome(if (armed == true && was == false) Home.ARMED else Home.FIRST, y, x, t)
        // telemetry began in flight: the flight controller may tell where home is (3 degree steps, so only roughly when far away)
        val d = v.homeDistance; val b = v.homeBearing
        if ((home == Home.FIRST || home == Home.FC) && d != null && b != null && armed != false) setHome(Home.FC, y + d * cos(Math.toRadians(b)), x + d * sin(Math.toRadians(b)), t)
        if (armed != false) { val p = trail.lastOrNull()
            if (p == null || hypot(p.north - y, p.east - x) >= step) trail.add(Point(y, x))
            if (trail.size > 1500) { val keep = trail.filterIndexed { k, _ -> k % 2 == 0 }; trail.clear(); trail.addAll(keep); step *= 2 } }
    }

    /** Remaining charge from the share that is left and what was used: only useful once some of it is used. */
    private fun battery(v: TelemData.Values, dist: Double?, t: Long): Battery {
        val none = Battery(null, null, null, null)
        val pct = v.percent ?: return none; val used = v.mah ?: return none
        if (armed == false || avgSince < 0 || t - avgSince < 30_000 || amps < 0.5 || used < 50 || pct !in 1..98) return none
        val capacity = used / (1 - pct / 100.0)
        val seconds = max(0.0, (pct - RESERVE) / 100.0 * capacity * 3.6 / amps); val v0 = max(speed, 3.0)
        val home = dist?.let { it / v0 }
        return Battery(seconds, home?.let { it * amps / 3.6 / capacity * 100 }, seconds * v0, home?.let { (seconds - it) / 2 })
    }

    @Synchronized fun view(v: TelemData.Values, t: Long): View {
        val y = n; val x = e
        val known = home != Home.NONE && y != null && x != null
        val d = if (known) hypot(hn - y!!, he - x!!) else null
        val b = if (known && d!! > 3) (Math.toDegrees(atan2(he - x!!, hn - y!!)) + 360) % 360 else null
        val bat = battery(v, if (fixed) d else null, t)
        val m = ArrayList<Message>()
        fun warn(s: String, bad: Boolean) { m.add(Message(s, if (bad) Level.BAD else Level.WARN, -1)) }
        if (v.live) {
            val turn = bat.turnBackS; val what = if (home == Home.FIRST) "the start point" else "home"
            val back = b != null && (v.groundspeed ?: 0.0) > 3 && v.heading != null && abs((v.heading - b + 540) % 360 - 180) < 60      // on the way home already
            if (turn != null && d!! > 100) { if (turn <= 0) warn(if (back) "Battery: below $RESERVE % before $what" else "Battery: turn back to $what now", true)
                else if (turn < 180 && !back) warn("Battery: turn back within ${max(1, (turn / 60).toInt())} min", false) }
            val p = v.percent; if (p != null && hasBattery(v) && p < 30) warn("Battery at $p %", p < RESERVE)
            if (armed == true && !fixed) warn("No GPS position", false)
        }
        val radio = v.state != TelemData.State.NO_MODULE && v.state != TelemData.State.NO_RECEIVER
        if (radio) for ((lq, s) in listOf(v.upLq to "to the aircraft", v.downLq to "from the aircraft")) if (lq != null && lq < 70) warn("Link $s: $lq %", lq < 50)
        m.addAll(events)
        val ms = if (!hasTime) null else flown + if (armedAt >= 0) t - armedAt else 0
        return View(home, hn, he, y, x, trail.toList(), d, b, ms, bat, m, if (lastLat.isNaN()) null else lastLat, if (lastLat.isNaN()) null else lastLon, fixed)
    }

    companion object {
        /** Percent of the battery the estimates leave untouched. */
        const val RESERVE = 20
        /** Without telemetry for this long = disconnected. */
        const val GONE_MS = 5000L
        private const val R = 6371000.0
        /** A flight controller without battery measurement sends zeros. */
        fun hasBattery(v: TelemData.Values) = (v.volt ?: 0.0) > 1 && v.percent != null && !(v.percent == 0 && v.mah == 0)
    }
}
