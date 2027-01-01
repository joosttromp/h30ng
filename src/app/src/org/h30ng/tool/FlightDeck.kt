package org.h30ng.tool

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import java.util.Locale
import kotlin.math.*

/**
 * The instruments of the Telemetry page in one drawing: mode line, primary flight display, navigation display, and below them battery, radio link
 * and messages. Always dark, like real displays. Everything is drawn in design units, 1800 wide (docs/design/pfd/mock.py), and scaled to the view.
 * Values that are missing or old are never shown as if they were live: tapes and horizon are replaced by a flag.
 */
class FlightDeck(ctx: Context) : View(ctx) {
    /** One direction of the radio link: [value] of [max] on the gauge, [level] its colour. */
    class Way(val value: Int, val max: Int, val unit: String, val note: String, val level: FlightLog.Level)
    class Link(val up: Way?, val down: Way?)
    /** [flag] = why there are no live values, in a few words; empty = live. */
    class State(val v: TelemData.Values, val f: FlightLog.View, val link: Link, val flag: String, val controller: Int, val radioC: Int?, val now: Long)

    private var s: State? = null

    fun set(n: State) {
        s = n
        if (n.now - logAt >= 1000) { val gap = if (logAt == 0L) 0 else min(120L, (n.now - logAt) / 1000 - 1).toInt(); logAt = n.now
            repeat(gap) { upLog.addLast(null); downLog.addLast(null) }                    // the page was not shown
            for ((q, w) in listOf(upLog to n.link.up, downLog to n.link.down)) { q.addLast(w); while (q.size > 120) q.removeFirst() } }
        invalidate()
    }

    // ---- moving values: the telemetry comes a few times a second, the drawing follows smoothly ----
    private class Smooth(val turn: Boolean = false) { var x = Double.NaN
        fun to(t: Double?, k: Double): Double? { if (t == null) { x = Double.NaN; return null }
            if (x.isNaN()) x = t else { var d = t - x; if (turn) d = ((d + 540) % 360 + 360) % 360 - 180; x += d * k; if (turn) x = (x + 360) % 360 }; return x } }
    private val sRoll = Smooth(true); private val sPitch = Smooth(); private val sHdg = Smooth(true); private val sTrk = Smooth(true)
    private val sSpeed = Smooth(); private val sAlt = Smooth(); private val sVs = Smooth()
    private var frameAt = 0L; private val again = Runnable { invalidate() }

    // ---- tools, all in design units ----
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG); private val r = RectF(); private val path = Path(); private lateinit var c: Canvas
    private fun f(d: Double) = d.toFloat()
    private fun fill(col: Int) { paint.style = Paint.Style.FILL; paint.color = col }
    private fun pen(col: Int, w: Float) { paint.style = Paint.Style.STROKE; paint.color = col; paint.strokeWidth = w; paint.strokeCap = Paint.Cap.BUTT }
    /** [a] -1 left, 0 centre, 1 right; y = middle of the capitals. */
    private fun text(x: Float, y: Float, t: String, z: Float, col: Int = TX, a: Int = 0, w: Int = 600) {
        fill(col); paint.textSize = z; paint.typeface = Theme.font(context, w); paint.textAlign = if (a < 0) Paint.Align.LEFT else if (a > 0) Paint.Align.RIGHT else Paint.Align.CENTER
        c.drawText(t, x, y + z * 0.364f, paint) }
    private fun fit(x: Float, y: Float, t: String, z: Float, col: Int, a: Int, room: Float, w: Int = 600) { paint.textSize = z; paint.typeface = Theme.font(context, w); val m = paint.measureText(t); text(x, y, t, if (m > room) z * room / m else z, col, a, w) }
    private fun line(x0: Float, y0: Float, x1: Float, y1: Float, col: Int = WH, w: Float = 2f) { pen(col, w); c.drawLine(x0, y0, x1, y1, paint) }
    private fun box(x0: Float, y0: Float, x1: Float, y1: Float, back: Int, edge: Int = 0, w: Float = 1f, q: Float = 0f) { r.set(x0, y0, x1, y1); if (back != 0) { fill(back); c.drawRoundRect(r, q, q, paint) }; if (edge != 0) { pen(edge, w); c.drawRoundRect(r, q, q, paint) } }
    private fun poly(col: Int, vararg p: Float) { path.reset(); path.moveTo(p[0], p[1]); for (i in 2 until p.size step 2) path.lineTo(p[i], p[i + 1]); path.close(); fill(col); c.drawPath(path, paint) }
    private fun arc(x: Float, y: Float, q: Float, from: Float, sweep: Float, col: Int, w: Float) { pen(col, w); r.set(x - q, y - q, x + q, y + q); c.drawArc(r, from, sweep, false, paint) }
    // Lines instead of a Path with a dash effect: a path that changes in every picture is made into a new texture each time (200 MB in minutes)
    private var pts = FloatArray(1024)
    private fun points(n: Int): FloatArray { if (pts.size < n) pts = FloatArray(n * 2); return pts }
    private fun dashed(x: Float, y: Float, a: Float, b: Float, len: Float, col: Int, w: Float) {
        val n = (PI * (a + b) / (len + 7)).toInt().coerceIn(12, 400); val z = points(4 * n); val on = 2 * PI / n * len / (len + 7)
        for (i in 0 until n) { val t = 2 * PI * i / n; z[4 * i] = x + a * f(cos(t)); z[4 * i + 1] = y + b * f(sin(t)); z[4 * i + 2] = x + a * f(cos(t + on)); z[4 * i + 3] = y + b * f(sin(t + on)) }
        pen(col, w); c.drawLines(z, 0, 4 * n, paint) }
    private fun num(x: Double?, digits: Int) = if (x == null) "–" else String.format(Locale.US, "%.${digits}f", if (abs(x) < 0.5 * 10.0.pow(-digits)) 0.0 else x)
    private fun metres(m: Double) = if (m < 9999.5) "${m.roundToInt()} m" else num(m / 1000, 1) + " km"
    private fun clock(ms: Long) = (ms / 1000).let { if (it >= 3600) String.format(Locale.US, "%d:%02d:%02d", it / 3600, it / 60 % 60, it % 60) else String.format(Locale.US, "%d:%02d", it / 60, it % 60) }
    private fun compass(g: Int) = when (g) { 0 -> "N"; 90 -> "E"; 180 -> "S"; 270 -> "W"; else -> String.format(Locale.US, "%02d", g / 10) }
    private fun deg(x: Double) = String.format(Locale.US, "%03d°", x.roundToInt() % 360)
    private fun col(l: FlightLog.Level) = when (l) { FlightLog.Level.GOOD -> GR; FlightLog.Level.INFO -> TX; FlightLog.Level.WARN -> AM; FlightLog.Level.BAD -> RD }
    /** Like the flags of a real display: which value is missing. */
    private fun flag(x: Float, y: Float, t: String, col: Int = RD) { paint.textSize = 24f; paint.typeface = Theme.font(context, 600); val w = paint.measureText(t) / 2 + 16; box(x - w, y - 22, x + w, y + 22, 0xFF000000.toInt(), col, 2.5f, 4f); text(x, y, t, 24f, col) }

    /** As high as the page's window, so the cards below it start just outside the screen. */
    override fun onMeasure(ws: Int, hs: Int) { val w = MeasureSpec.getSize(ws); setMeasuredDimension(w, max(MeasureSpec.getSize(hs), w / 2)) }

    override fun onDraw(canvas: Canvas) {
        val s = s ?: return; c = canvas
        val t = SystemClock.uptimeMillis(); val dt = if (frameAt == 0L) 1.0 else min(1.0, (t - frameAt) / 1000.0); frameAt = t
        val k = 1 - exp(-dt / 0.13); val v = s.v; val on = s.flag.isEmpty()
        val roll = sRoll.to(if (on) v.roll else null, k); val pitch = sPitch.to(if (on) v.pitch else null, k); val hdg = sHdg.to(if (on) v.yaw else null, k)
        val moving = on && (v.groundspeed ?: 0.0) > 1.5 && s.f.fixed; val trk = sTrk.to(if (moving) v.heading else null, k)
        // vertical speed: calmed over 0.25 s (1 s was too slow); the flight controller itself reports +-1.5 m/s at rest (measured, no GPS)
        val speed = sSpeed.to(if (on) v.airspeed ?: v.groundspeed else null, k); val alt = sAlt.to(if (on) v.altitude ?: v.altitudeGps?.toDouble() else null, k); val vs = sVs.to(if (on) v.climb else null, 1 - exp(-dt / 0.25))
        val u = min(width / W, height / 1040f); val w = width / u; val h = height / u
        c.save(); c.scale(u, u)
        val y1 = h - 318 - 16
        modes(s, on, w)
        c.save(); c.translate(0f, 98f); pfd(s, on, y1 - 98, roll, pitch, hdg, trk, speed, alt, vs); c.restore()
        c.save(); c.translate(926f, 98f); nd(s, on, w - 926, y1 - 98, hdg ?: trk, trk); c.restore()
        c.translate(0f, h - 318); val cw = (w - 32) / 3
        battery(s, on, cw); c.translate(cw + 16, 0f); link(s, cw); c.translate(cw + 16, 0f); messages(s, on, cw)
        c.restore(); buttonsY = y1; scale = u
        removeCallbacks(again); if (on) postDelayed(again, 40)               // one chain only: about 25 pictures a second
    }

    // ---- mode line ----
    private fun modes(s: State, on: Boolean, w: Float) {
        val v = s.v; box(0f, 0f, w, 82f, CARD, LINE, 1f, 12f)
        val lv = listOfNotNull(s.link.up, s.link.down); val low = lv.minByOrNull { it.value.toDouble() / it.max }
        val gps = if (v.sats == null) "–" else (when (v.fix) { 0 -> "No GPS"; 1 -> "No fix"; 2 -> "2D"; 3 -> "3D"; else -> if (s.f.fixed) "OK" else "No fix" }) + if (v.sats > 0) " · ${v.sats}" else ""
        val cells = arrayOf(
            Triple("MODE", v.mode?.ifEmpty { null } ?: "–", GR), Triple("MOTORS", when (v.armed) { true -> "ARMED"; false -> "DISARMED"; else -> "–" }, if (v.armed == true) AM else GR),
            Triple("LINK", low?.let { "${it.value} ${it.unit}" } ?: "–", low?.let { col(it.level) } ?: MU), Triple("GPS", gps, if (s.f.fixed) GR else AM),
            Triple(if (s.f.home == FlightLog.Home.FIRST) "START POINT" else "HOME", s.f.distance?.let { metres(it) } ?: "–", if (s.f.fixed) MG else MU), Triple("FLIGHT TIME", s.f.flightMs?.let { clock(it) } ?: "–", WH))
        val cw = w / cells.size
        cells.forEachIndexed { i, (a, b, col) -> val x = cw * (i + .5f); text(x, 21f, a, 14f, MU, 0, 500)
            fit(x, 53f, b, 30f, if (b == "–" || (!on && i != 2 && i != 5)) MU else col, 0, cw - 20); if (i > 0) line(cw * i, 12f, cw * i, 70f, LINE, 1.5f) }
    }

    // ---- primary flight display, 910 wide ----
    private fun pfd(s: State, on: Boolean, h: Float, roll: Double?, pitch: Double?, hdg: Double?, trk: Double?, speed: Double?, alt: Double?, vs: Double?) {
        val v = s.v; box(0f, 0f, 910f, h, BK, LINE, 1f, 14f)
        val x0 = 158f; val x1 = 690f; val y0 = 58f; val y1 = h - 128; val cx = 424f; val cy = (y0 + y1) / 2; val ppd = 11f
        // horizon
        path.reset(); r.set(x0, y0, x1, y1); path.addRoundRect(r, 44f, 44f, Path.Direction.CW)
        c.save(); c.clipPath(path)
        if (roll != null && pitch != null) {
            c.save(); c.translate(cx, cy); c.rotate(f(-roll)); c.translate(0f, f(pitch) * ppd)
            fill(0xFF1F6FB8.toInt()); c.drawRect(-900f, -3000f, 900f, 0f, paint); fill(0xFF7A4E24.toInt()); c.drawRect(-900f, 0f, 900f, 3000f, paint)
            line(-900f, 0f, 900f, 0f, WH, 3f)
            val q0 = min(236f, (y1 - y0) / 2 - 36)                              // the ladder stays below the bank scale
            for (g in -85..85 step 5) { if (g == 0 || g - pitch > (q0 - 40) / ppd || pitch - g > (y1 - y0) / 2 / ppd + 6) continue
                val q = if (g % 10 == 0) 70f else 34f; val y = -g * ppd; line(-q, y, q, y, WH, 2f)
                if (g % 10 == 0) for (e in intArrayOf(-1, 1)) text(e * (q + 24), y, "${abs(g)}", 19f, WH) }
            c.restore()
            val q = q0
            for (g in ROLL) { val a = Math.toRadians(g - 90.0); val z = if (g % 30 == 0) 26 else 15; line(cx + q * f(cos(a)), cy + q * f(sin(a)), cx + (q + z) * f(cos(a)), cy + (q + z) * f(sin(a)), WH, 2.5f) }
            c.save(); c.rotate(f(-roll), cx, cy); poly(WH, cx, cy - q + 3, cx - 13, cy - q + 25, cx + 13, cy - q + 25); c.restore()
        } else { fill(0xFF15181D.toInt()); c.drawRect(x0, y0, x1, y1, paint) }
        c.restore()
        if (roll != null && pitch != null) {
            for (e in intArrayOf(-1, 1)) { poly(YE, cx + e * 160, cy - 7, cx + e * 54, cy - 7, cx + e * 54, cy + 26, cx + e * 68, cy + 26, cx + e * 68, cy + 7, cx + e * 160, cy + 7)
                poly(BK, cx + e * 157, cy - 4, cx + e * 57, cy - 4, cx + e * 57, cy + 23, cx + e * 65, cy + 23, cx + e * 65, cy + 4, cx + e * 157, cy + 4) }
            box(cx - 5, cy - 5, cx + 5, cy + 5, BK, YE, 2f)
            // where the aircraft really goes: track and climb angle, from GPS and vertical speed
            val g = v.groundspeed; if (trk != null && hdg != null && vs != null && g != null && g > 3) {
                val a = Math.toRadians(-roll); val dx = f(((trk - hdg + 540) % 360 - 180).coerceIn(-22.0, 22.0)) * ppd; val dy = f((pitch - Math.toDegrees(atan2(vs, g))).coerceIn(-22.0, 22.0)) * ppd
                val x = (cx + dx * f(cos(a)) - dy * f(sin(a))).coerceIn(x0 + 32, x1 - 32); val y = (cy + dx * f(sin(a)) + dy * f(cos(a))).coerceIn(y0 + 32, y1 - 32)
                pen(GR, 3f); c.drawCircle(x, y, 11f, paint); line(x - 30, y, x - 11, y, GR, 3f); line(x + 11, y, x + 30, y, GR, 3f); line(x, y - 24, x, y - 11, GR, 3f) }
        } else if (on) flag(cx, cy, "ATTITUDE")
        if (!on) { fit(cx, cy - 8, s.flag, 30f, RD, 0, x1 - x0 - 40); if (v.mode != null) text(cx, cy + 32, "Last values greyed out", 17f, MU, 0, 500) }

        // speed and altitude
        val air = v.airspeed != null
        val su = Units.speed; val hu = Units.height
        text(84f, 36f, (if (air || !on) "AIRSPEED " else "GND SPEED ") + su.label, 14f, MU, 0, 500); text(762f, 36f, (if (v.altitude != null || !on) "ALT " else "GPS ALT ") + hu.label, 14f, MU, 0, 500)
        tape(24f, 144f, y0, y1, speed?.times(su.per), su.step, f(26 / su.per), su.every, false, 0); tape(704f, 820f, y0, y1, alt?.times(hu.per), hu.step, f(3.4 / hu.per), hu.every, true, -99999)
        if (speed != null) { box(10f, cy - 31, 128f, cy + 31, BK, WH, 2f); poly(BK, 126f, cy - 11, 140f, cy, 126f, cy + 11); line(128f, cy - 11, 140f, cy); line(140f, cy, 128f, cy + 11); text(69f, cy, num(speed * su.per, su.digits), 34f) } else if (on) flag(84f, cy, "SPD")
        if (alt != null) { box(720f, cy - 31, 834f, cy + 31, BK, WH, 2f); poly(BK, 722f, cy - 11, 708f, cy, 722f, cy + 11); line(720f, cy - 11, 708f, cy); line(708f, cy, 720f, cy + 11); fit(777f, cy, num(alt * hu.per, if (hu == Units.Height.M && abs(alt) < 99.5) 1 else 0), 34f, TX, 0, 100f) } else if (on) flag(762f, cy, "ALT")
        text(84f, y1 + 22, "GS " + num(if (on) v.groundspeed?.times(su.per) else null, su.digits), 22f, if (on && v.groundspeed != null) MG else MU)
        if (v.altitude != null) text(762f, y1 + 22, "GPS " + if (on && s.f.fixed) num(v.altitudeGps?.times(hu.per), 0) else "–", 19f, MU)
        // vertical speed
        text(863f, 36f, "V/S", 14f, MU, 0, 500); text(863f, y0 + 18, hu.climbLabel, 14f, MU, 0, 500); box(836f, y0 + 70, 890f, y1 - 70, TAPE, 0, 1f, 8f)
        val kv = min(52f, ((y1 - y0) / 2 - 90) / 3.505f); fun vy(z: Double) = cy - f(sign(z) * min(abs(z), 6.0).pow(0.7)) * kv
        for (z in hu.marks) for (e in intArrayOf(-1, 1)) { val y = vy(e * z * hu.times / hu.climb); line(840f, y, 850f, y); text(865f, y, "$z", 15f, TX, 0, 500) }
        if (hu.times > 1) text(863f, y1 - 54, "× ${hu.times}", 14f, MU, 0, 500)
        if (vs != null) { pen(GR, 4f); paint.strokeCap = Paint.Cap.ROUND; c.drawLine(888f, cy, 844f, vy(vs), paint); text(863f, y0 + 46, (vs * hu.climb / hu.climbStep).let { if (hu.climbDigits == 0) round(it) * hu.climbStep else it }.let { (if (it >= 0.05) "+" else "") + num(it, hu.climbDigits) }, 19f, GR) }
        // heading
        val hy = h - 60; box(x0, hy - 34, x1, hy + 40, TAPE, 0, 1f, 8f)
        if (hdg != null) { c.save(); c.clipRect(x0, hy - 50, x1, hy + 40); val m = hdg.roundToInt()
            for (g in m - 30..m + 30) if (g % 5 == 0) { val x = cx + f(g - hdg) * 9; line(x, hy - 34, x, hy - 34 + if (g % 10 == 0) 16 else 9); if (g % 10 == 0 && abs(g - hdg) > 5.5) text(x, hy, compass((g + 360) % 360), 20f, TX, 0, 500) }
            if (trk != null) { val x = cx + f(((trk - hdg + 540) % 360 - 180).coerceIn(-29.0, 29.0)) * 9; poly(GR, x, hy - 34, x - 8, hy - 48, x + 8, hy - 48) }
            c.restore(); box(cx - 40, hy - 22, cx + 40, hy + 24, BK, WH, 2f, 4f); text(cx, hy + 1, deg(hdg), 25f) } else if (on) flag(cx, hy + 3, "HEADING")
    }

    private fun tape(x0: Float, x1: Float, y0: Float, y1: Float, at: Double?, step: Int, per: Float, lab: Int, right: Boolean, min: Int) {
        fill(TAPE); c.drawRect(x0, y0, x1, y1, paint); if (at == null) return
        val m = (y0 + y1) / 2; val span = (y1 - y0) / 2 / per; c.save(); c.clipRect(x0, y0, x1, y1)
        for (i in floor((at - span) / step).toInt()..ceil((at + span) / step).toInt()) { val g = i * step; if (g < min) continue
            val y = m - f(g - at) * per; val big = i % lab == 0; val q = if (big) 20 else 11
            if (right) line(x0, y, x0 + q, y) else line(x1 - q, y, x1, y)
            if (big && abs(y - m) > 40) text(if (right) x0 + q + 12 else x1 - q - 12, y, "$g", 23f, TX, if (right) -1 else 1, 500) }
        c.restore() }

    // ---- navigation display; buttons like a map: + comes closer ----
    private var manual = -1; private var auto = 2; private var shownRange = 0; private var buttonsY = 0f; private var scale = 1f
    private fun nd(s: State, on: Boolean, w: Float, h: Float, hdg: Double?, trk: Double?) {
        val v = s.v; val g = s.f; box(0f, 0f, w, h, BK, LINE, 1f, 14f)
        c.save(); c.clipRect(1f, 1f, w - 1, h - 1)
        val cx = w / 2; val cy = h * 0.61f; val q = min(cy - 96, w * 0.41f); val up = hdg ?: 0.0
        // automatic: home stays on the screen, also behind the aircraft, where there is less room; back to a closer range only with some margin
        val room = (h - cy - 34) / q; val far = g.distance ?: 0.0; val need = RANGES.indexOfFirst { it * room >= far }.let { if (it < 0) RANGES.size - 1 else max(it, 2) }
        if (need > auto || RANGES[need] * room * 0.8 >= far) auto = need else if (need < auto - 1) auto = need + 1
        shownRange = if (manual >= 0) manual else auto; val range = RANGES[shownRange]; val sc = q / range
        // rings and rose
        dashed(cx, cy, q / 2, q / 2, 5f, 0xFF3A404A.toInt(), 1.5f)
        text(cx + q / 2 + 6, cy + 16, if (range >= 2000) num(range / 2000.0, if (range % 2000 == 0) 0 else 1) + " km" else "${range / 2} m", 15f, MU, -1, 500)
        arc(cx, cy, q, if (hdg == null) 0f else -155f, if (hdg == null) 360f else 130f, if (hdg == null) 0xFF3A404A.toInt() else WH, 2.5f)
        if (hdg != null) for (a in 0 until 360 step 5) { val d = (a - hdg + 540) % 360 - 180; if (abs(d) > 65) continue
            val e = Math.toRadians(d - 90); val co = f(cos(e)); val si = f(sin(e)); val z = if (a % 10 == 0) 18 else 10
            line(cx + q * co, cy + q * si, cx + (q - z) * co, cy + (q - z) * si); if (a % 30 == 0) text(cx + (q - 38) * co, cy + (q - 38) * si, compass(a), 22f) }
        // north and east in metres to the screen
        val ca = f(cos(Math.toRadians(up))); val sa = f(sin(Math.toRadians(up)))
        fun sx(n: Double, e: Double) = cx + (f(e) * ca - f(n) * sa) * sc
        fun sy(n: Double, e: Double) = cy - (f(n) * ca + f(e) * sa) * sc
        val n = g.north; val e = g.east; val known = g.home != FlightLog.Home.NONE
        if (n != null && e != null) {
            // reach: every point from where the way home still leaves the reserve = an ellipse around the aircraft and home
            val d = g.distance; val total = g.battery.rangeM
            if (on && known && d != null && total != null && total > d && (total - d) / 2 * sc < q * 1.7) {
                val a = f(total / 2) * sc; val b = f(sqrt(total * total - d * d) / 2) * sc; val hx = sx(g.homeN - n, g.homeE - e); val hy = sy(g.homeN - n, g.homeE - e)
                c.save(); c.translate((cx + hx) / 2, (cy + hy) / 2); c.rotate(f(Math.toDegrees(atan2((hy - cy).toDouble(), (hx - cx).toDouble())))); dashed(0f, 0f, a, b, 9f, AM, 3f); c.restore() }
            if (g.trail.isNotEmpty()) { val k = g.trail.size; val z = points(4 * k)
                g.trail.forEachIndexed { i, p -> val x = sx(p.north - n, p.east - e); val y = sy(p.north - n, p.east - e); if (i > 0) { z[4 * i - 2] = x; z[4 * i - 1] = y }; z[4 * i] = x; z[4 * i + 1] = y }
                z[4 * k - 2] = cx; z[4 * k - 1] = cy; pen(0xFF3D85AA.toInt(), 4f); paint.strokeCap = Paint.Cap.ROUND; c.drawLines(z, 0, 4 * k, paint) }
            if (known) { val hx = sx(g.homeN - n, g.homeE - e); val hy = sy(g.homeN - n, g.homeE - e); line(cx, cy, hx, hy, MG, 2.5f)
                fill(BK); c.drawCircle(hx, hy, 17f, paint); pen(MG, 3f); c.drawCircle(hx, hy, 17f, paint); text(hx, hy, if (g.home == FlightLog.Home.FIRST) "S" else "H", 21f, MG) }
        }
        if (trk != null) { val a = Math.toRadians(trk - up - 90); line(cx, cy, cx + q * f(cos(a)), cy + q * f(sin(a)), GR, 2f) }
        poly(if (on && g.fixed) WH else MU, cx, cy - 26, cx + 7, cy - 6, cx + 30, cy + 6, cx + 30, cy + 12, cx + 7, cy + 7, cx + 5, cy + 20, cx + 13, cy + 27, cx - 13, cy + 27, cx - 5, cy + 20, cx - 7, cy + 7, cx - 30, cy + 12, cx - 30, cy + 6, cx - 7, cy - 6)
        if (hdg != null) { box(cx - 44, cy - q - 52, cx + 44, cy - q - 10, BK, WH, 2f, 4f); text(cx, cy - q - 31, deg(hdg), 25f) }
        // texts
        text(22f, 30f, "GS", 16f, MU, -1, 500); num(if (on) v.groundspeed?.times(Units.speed.per) else null, Units.speed.digits).let { text(66f, 30f, it, 24f, MG, -1); paint.textSize = 24f; paint.typeface = Theme.font(context, 600); text(74f + paint.measureText(it), 32f, Units.speed.label, 15f, MU, -1, 500) }; text(22f, 62f, "TRK", 16f, MU, -1, 500); text(66f, 62f, trk?.let { deg(it) } ?: "–", 24f, GR, -1)
        text(w - 22, 30f, if (g.home == FlightLog.Home.FIRST) "START POINT" else "HOME", 16f, MG, 1)
        val dist = g.distance; text(w - 22, 62f, if (dist == null) "–" else listOfNotNull(g.bearing?.let { deg(it) }, metres(dist)).joinToString("  "), 24f, if (on && g.fixed) MG else MU, 1)
        val gs = v.groundspeed; if (on && g.fixed && dist != null && gs != null && gs > 3 && dist > 50) text(w - 22, 92f, clock((dist / gs * 1000).toLong()) + " at this speed", 16f, MU, 1, 500)
        if (on && !g.fixed) flag(cx, cy + q * 0.45f, "NO GPS POSITION", AM)
        if (on && g.battery.rangeM != null) { val t = "Battery reach: ≈ " + metres(round(max(0.0, g.battery.rangeM - (g.distance ?: 0.0)) / 200) * 100) + " farther out"
            paint.textSize = 15f; paint.typeface = Theme.font(context, 500); box(14f, h - 80, 80f + paint.measureText(t), h - 52, BK); for (i in 0..2) line(22f + i * 16, h - 66, 31f + i * 16, h - 66, AM, 3f); text(72f, h - 66, t, 15f, AM, -1, 500) }
        val la = g.lat; val lo = g.lon; if (la != null && lo != null && (la != 0.0 || lo != 0.0)) { val t = (if (on && g.fixed) "" else "Last position  ") + String.format(Locale.US, "%.6f, %.6f", la, lo); val z = if (on && g.fixed) 16f else 19f
            paint.textSize = z; paint.typeface = Theme.font(context, 500); box(14f, h - 50, 30f + paint.measureText(t), h - 18, BK); text(22f, h - 34, t, z, if (on && g.fixed) MU else AM, -1, 500) }
        // range buttons
        for ((i, t) in listOf("−", if (range >= 1000) num(range / 1000.0, if (range % 1000 == 0) 0 else 1) + " km" else "$range m", "+").withIndex()) { val b = button(i, w, h); box(b[0], b[1], b[2], b[3], 0xFF1F232A.toInt(), LINE, 1.5f, 8f)
            text((b[0] + b[2]) / 2, (b[1] + b[3]) / 2 - if (i == 1) 9 else 0, t, if (i == 1) 19f else 28f); if (i == 1) text((b[0] + b[2]) / 2, b[3] - 15, if (manual < 0) "AUTO" else "tap: auto", 13f, if (manual < 0) GR else MU, 0, 500) }
        c.restore()
    }
    private fun button(i: Int, w: Float, h: Float): FloatArray { val x = w - 20 - 264 + intArrayOf(0, 80, 192)[i]; return floatArrayOf(x, h - 78, x + intArrayOf(72, 104, 72)[i], h - 14) }
    private fun hit(ev: MotionEvent): Int { val w = width / scale; val x = ev.x / scale - 926; val y = ev.y / scale - 98; return (0..2).firstOrNull { val b = button(it, w - 926, buttonsY - 98); x in b[0] - 4..b[2] + 4 && y in b[1] - 8..b[3] + 8 } ?: -1 }
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val i = hit(ev); if (i < 0) return false
        if (ev.action == MotionEvent.ACTION_UP) { manual = when (i) { 0 -> min(RANGES.size - 1, shownRange + 1); 2 -> max(0, shownRange - 1); else -> -1 }; performClick(); invalidate() }
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }

    // ---- lower row: h = 318 ----
    private fun card(w: Float, t: String) { box(0f, 0f, w, 318f, BK, LINE, 1f, 14f); text(22f, 26f, t, 16f, MU, -1, 500) }
    private fun gauge(x: Float, y: Float, q: Float, part: Float?, col: Int, big: String, unit: String, label: String, marks: List<Pair<Float, Int>> = emptyList()) {
        arc(x, y, q, 150f, 240f, LINE, 13f); if (part != null) arc(x, y, q, 150f, 240 * part.coerceIn(0f, 1f), col, 13f)
        for ((m, mc) in marks) { val a = Math.toRadians(150.0 + 240 * m.coerceIn(0f, 1f)); line(x + (q - 20) * f(cos(a)), y + (q - 20) * f(sin(a)), x + (q + 7) * f(cos(a)), y + (q + 7) * f(sin(a)), mc, 3.5f) }
        text(x, y - 4, big, 36f, if (part == null) MU else TX); if (part != null) text(x, y + 28, unit, 15f, MU, 0, 500); text(x, y + q - 4, label, 16f, TX, 0, 500) }

    private fun battery(s: State, on: Boolean, w: Float) {
        val v = s.v; card(w, "BATTERY"); val has = FlightLog.hasBattery(v); val p = if (has) v.percent else null; val b = s.f.battery
        val need = b.homePercent?.let { f((it + FlightLog.RESERVE) / 100) }
        val col = if (!on) MU else if (p == null) MU else if (p < FlightLog.RESERVE) RD else if (p < 30 || need != null && p / 100f < need) AM else GR
        gauge(116f, 156f, 88f, p?.let { it / 100f }, col, p?.toString() ?: "–", "%", "REMAINING", listOfNotNull(if (p != null) 0.2f to RD else null, need?.let { it to MG }))
        if (need != null) text(116f, 286f, "mark: enough to get home", 13f, MG, 0, 500)
        val time = b.secondsToReserve
        val rows = arrayOf(Triple("Voltage", if (has || (v.volt ?: 0.0) > 1) num(v.volt, 1) + " V" else "–", TX), Triple("Current", if (has) num(v.amp, 1) + " A" else "–", TX), Triple("Used", if (has) "${v.mah} mAh" else "–", TX),
            Triple("Time to ${FlightLog.RESERVE} %", time?.let { if (it < 5999) "≈ ${(it / 60).toInt()} min" else "> 99 min" } ?: "–", if (time != null && time < 120) AM else GR),
            Triple(if (s.f.home == FlightLog.Home.FIRST) "Back to the start point" else "Needed to get home", b.homePercent?.let { "≈ ${ceil(it).toInt()} %" } ?: "–", MG))
        rows.forEachIndexed { i, (a, t, cl) -> val y = 72f + i * 46; text(234f, y, a, 16f, MU, -1, 500); text(w - 18, y, t, 25f, if (!on || t == "–") MU else cl, 1) }
    }

    private fun link(s: State, w: Float) {
        card(w, "RADIO LINK"); val g = (w - 170) / 4
        for ((i, x) in listOf(s.link.up to "TO AIRCRAFT", s.link.down to "FROM AIRCRAFT").withIndex()) { val (a, label) = x; val cx = 10 + g * (1 + 2 * i)
            gauge(cx, 156f, 82f, a?.let { it.value.toFloat() / it.max }, a?.let { col(it.level) } ?: MU, a?.value?.toString() ?: "–", a?.unit ?: "", label); if (a != null) fit(cx, 272f, a.note, 16f, MU, 0, 2 * g - 8, 500) }
        // the last two minutes, both directions
        val x0 = w - 142; val x1 = w - 20; text((x0 + x1) / 2, 44f, "LAST 2 MIN", 14f, MU, 0, 500)
        for ((i, x) in listOf(upLog to "to aircraft", downLog to "from aircraft").withIndex()) { val (q, label) = x; val y0 = 66f + i * 106; val y1 = y0 + 78; box(x0, y0, x1, y1, TAPE, 0, 1f, 4f); text((x0 + x1) / 2, y1 + 13, label, 13f, MU, 0, 500)
            q.forEachIndexed { k, z -> val px = x1 - (q.size - k) * (x1 - x0) / 120; if (z != null) line(px, y1, px, y1 - (z.value.toFloat() / z.max).coerceIn(0.02f, 1f) * (y1 - y0), col(z.level), 1.3f) } }
    }

    private fun messages(s: State, on: Boolean, w: Float) {
        card(w, "MESSAGES"); val l = s.f.messages.take(5)
        l.forEachIndexed { i, m -> val y = 68f + i * 38; val a = if (m.at < 0) "" else ((s.now - m.at) / 1000).let { if (it < 60) "$it s" else "${it / 60} min" }
            fit(22f, y, m.text, 21f, col(m.level), -1, w - 130, 500); text(w - 22, y, a, 15f, MU, 1, 500) }
        line(22f, 254f, w - 22, 254f, LINE, 1.5f)
        text(22f, 286f, "Controller ${s.controller} %", 17f, if (s.controller < 15) AM else MU, -1, 500); s.radioC?.let { text(200f, 286f, "Radio $it °C", 17f, if (it >= 80) AM else MU, -1, 500) }
        text(w - 22, 286f, if (on) "Live" else s.flag, 17f, if (on) GR else RD, 1, 500)
    }

    companion object {
        private val upLog = ArrayDeque<Way?>(); private val downLog = ArrayDeque<Way?>(); private var logAt = 0L
        private const val W = 1800f
        private const val CARD = 0xFF14171C.toInt(); private const val LINE = 0xFF2A2F38.toInt(); private const val TAPE = 0xFF23272F.toInt(); private const val BK = 0xFF000000.toInt()
        private const val TX = 0xFFE8EAED.toInt(); private const val MU = 0xFF8B929C.toInt(); private const val WH = 0xFFFFFFFF.toInt(); private const val YE = 0xFFFFD34D.toInt()
        private const val GR = 0xFF4ADE80.toInt(); private const val AM = 0xFFFBBF24.toInt(); private const val RD = 0xFFF87171.toInt(); private const val CY = 0xFF5CC8FF.toInt(); private const val MG = 0xFFE879F9.toInt()
        private val ROLL = intArrayOf(-60, -45, -30, -20, -10, 0, 10, 20, 30, 45, 60)
        private val RANGES = intArrayOf(50, 100, 200, 500, 1000, 2000, 5000, 10_000, 20_000, 50_000, 100_000)
    }
}
