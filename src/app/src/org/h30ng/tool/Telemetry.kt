package org.h30ng.tool

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.SystemClock
import org.h30ng.root.Mcu

/**
 * The one source of telemetry in the app: reads new frames from the stick controller (c3, 10 times a second) while somebody
 * needs them, or from the air unit when the sticks go over the internal radio, and keeps the latest values in memory. Nothing is stored or logged. Users hold it by name: "page" while the
 * Telemetry page is on screen, "callouts" while TelemetryService runs.
 */
object Telemetry {
    val data = TelemData()
    /** Home, track, time and estimates; goes on while the aircraft is armed, also with another page or app in front. */
    @Volatile var flight = FlightLog(); private set
    /** Why there can be no telemetry now (controller firmware, output setting), null = reading. */
    @Volatile var problem: String? = null; private set
    private val users = HashSet<String>()
    private var thread: Thread? = null
    fun now() = SystemClock.elapsedRealtime()

    @Synchronized fun hold(who: String) {
        users.add(who)
        if (thread == null) { data.clear(); data.direct = false; problem = null; thread = Thread({ loop() }, "telemetry").apply { start() } }
    }
    @Synchronized fun release(who: String) { users.remove(who) }
    /** The loop asks this under the lock, so a hold() at the same moment always finds or starts a running loop. */
    @Synchronized private fun done(): Boolean { if (users.isNotEmpty()) return false; thread = null; return true }

    private fun loop() {
        var seq: Long? = null
        var next = now(); val air = AirCrsf()
        // bench: made-up frames on UDP port 14559, only after  adb shell setprop debug.h30ng.telemetry 1  (work/h30ng/src/bench/fakeflight.py)
        val test = try { Runtime.getRuntime().exec(arrayOf("getprop", "debug.h30ng.telemetry")).inputStream.bufferedReader().readText().trim() == "1" } catch (e: java.io.IOException) { false }
        while (!done()) {
            var wait = 100L
            try {
                if (test) { if (data.direct) { data.clear(); data.direct = false }; problem = air.read(data, true); wait = 50 }
                else if (!Mcu.telemCapable() && Mcu.info == null && Local.ctx.getSharedPreferences("h30ng", 0).getBoolean("mcu_ng", false)) Mcu.readInfo()
                if (test) { } else if (!Mcu.telemCapable()) { problem = "Telemetry requires H30NG stick firmware 0.11 or newer."; wait = 3000 }
                else for (k in 0 until 6) {
                    val r = Mcu.telemetry(seq)
                    if (r == null) { problem = "No reply from the stick controller."; wait = 500; break }
                    if (r.output != 0) { seq = null; if (!data.direct) { data.clear(); data.direct = true }
                        problem = air.read(data); wait = if (problem != null) 1000 else 50; break }
                    if (data.direct) { data.clear(); data.direct = false; air.close() }
                    problem = null
                    seq = r.seq
                    val t = now()
                    for (f in r.frames) data.feed(f.frame, f.count, t - f.ageMs)
                    if (!r.more) break
                }
                follow(now())
            } catch (e: Exception) { problem = e.message ?: e.toString(); wait = 1000 }
            next = maxOf(next + wait, now())
            try { Thread.sleep(maxOf(5, next - now())) } catch (e: InterruptedException) { }
        }
        air.close()
    }

    private var followed = 0L; private var liveAt = 0L
    private fun follow(t: Long) {
        if (t - followed < 200) return; followed = t
        val v = data.values(t); flight.update(v, t); if (v.live) liveAt = t
        if (v.live && v.armed == true) hold("flight") else if (v.armed != true || t - liveAt > 600_000) release("flight")
    }

    // ---- a single look, for the overview: the controller keeps the newest frames, so asking now and then is enough ----
    private val glance = TelemData(); private var glanceSeq: Long? = null
    /** Link state now; null = can't be told (old firmware, output to the radio, no reply). Background thread. */
    fun glance(): TelemData.Values? {
        if (synchronized(this) { thread != null }) return if (problem == null) data.values(now()) else null
        if (!Mcu.telemCapable()) return null
        for (k in 0 until 6) {
            val r = Mcu.telemetry(glanceSeq)
            if (r == null || r.output != 0) { glance.clear(); glanceSeq = null; return null }
            glanceSeq = r.seq; val t = now()
            for (f in r.frames) glance.feed(f.frame, f.count, t - f.ageMs)
            if (!r.more) break
        }
        return glance.values(now())
    }

    const val NO_AIR = "No answer from the air unit. It is off or out of reach, or it does not have the H30NG air unit firmware."
    const val OUTPUT = "Telemetry requires stick output set to Trainer jack: CRSF, or an air unit with its output set to CRSF."

    // ---- armed, as far as known: a change of the air unit's output is refused then ----
    @Volatile private var mavArmedAt = 0L
    /** Every heartbeat of the autopilot, while MAVLink sharing runs. */
    fun mavlinkArmed(on: Boolean) { mavArmedAt = if (on) now() else 0 }
    /** Since when the air unit's telemetry is being received, 0 = not. */
    @Volatile internal var airSince = 0L
    /** null = can't be told. [crsf]: ask the CRSF telemetry too: 2 s from the moment it is being received, 10 s at most. Background thread. */
    fun armed(crsf: Boolean): Boolean? {
        if (mavArmedAt != 0L && now() - mavArmedAt < 5000) return true
        if (!crsf) return false
        hold("armed")
        try { val end = now() + 10_000
            while (now() < end) { Thread.sleep(100); if (data.direct && airSince != 0L) { if (data.armedForSure(now()) == true) return true; if (now() - airSince > 2000) return data.armedForSure(now()) } }
            return null } finally { release("armed") }
    }

    // ---- callouts: only the switches for now, nothing is spoken yet ----
    val CALLOUTS = listOf("callout_airspeed", "callout_mode")
    private fun prefs(c: Context) = c.getSharedPreferences("h30ng", 0)
    fun callout(c: Context, key: String) = prefs(c).getBoolean(key, false)
    fun setCallout(c: Context, key: String, on: Boolean) { prefs(c).edit().putBoolean(key, on).apply(); syncService(c) }
    // ---- units of the page ----
    fun loadUnits(c: Context) { val p = prefs(c); Units.speed = Units.Speed.values().firstOrNull { it.label == p.getString("unit_speed", "") } ?: Units.Speed.KMH
        Units.height = Units.Height.values().firstOrNull { it.label == p.getString("unit_height", "") } ?: Units.Height.M }
    fun setUnits(c: Context, speed: String?, height: String?) { prefs(c).edit().apply { speed?.let { putString("unit_speed", it) }; height?.let { putString("unit_height", it) } }.apply(); loadUnits(c) }
    fun syncService(c: Context) {
        val i = Intent(c, TelemetryService::class.java)
        if (CALLOUTS.any { callout(c, it) }) c.startForegroundService(i) else c.stopService(i)
    }
}

/**
 * CRSF telemetry of the flight controller through the air unit, which sends it here by UDP: port 14551 with the output "CRSF serial 1", 14552 with
 * "CRSF NC plug". Not TCP: that would hold back new values until a lost piece has been sent again.
 */
private class AirCrsf {
    private var udp: java.net.DatagramSocket? = null; private var from = ""
    private val buf = ByteArray(4096); private var n = 0
    private val counts = IntArray(256); private var good = 0L; private var asked = 0L
    fun close() { udp?.close(); udp = null; from = ""; n = 0; Telemetry.airSince = 0 }
    /** Reads all that has arrived, waiting 100 ms at most. Returns why there can be no telemetry, null = receiving. */
    fun read(data: TelemData, test: Boolean = false): String? {
        val t = Telemetry.now()
        if (test) from = "TEST" else if (from.isEmpty() || t - maxOf(good, asked) > 5000) { asked = t
            val o = if (RadioTemp.reachable()) SkyRadio.airOutput() else null
            // no answer: the last values stay, above all the position. They are not live, the page says so
            if (o == null) { close(); return Telemetry.NO_AIR }
            if (o != from) close()
            if (o == "SBUS") { data.clear(); return Telemetry.OUTPUT }
            from = o }
        try {
            val u = udp ?: java.net.DatagramSocket(when (from) { "CRSF1" -> 14551; "TEST" -> 14559; else -> 14552 }).also { udp = it; Telemetry.airSince = Telemetry.now() }
            u.soTimeout = 100
            // many small packets (up to 100 a second): take all that wait, or the values fall behind
            while (n <= buf.size - 256) { val p = java.net.DatagramPacket(buf, n, buf.size - n); u.receive(p); if (test || p.address.hostAddress == SkyRadio.AIR) n += p.length; u.soTimeout = 1 }
        } catch (e: java.net.SocketTimeoutException) {
        } catch (e: java.io.IOException) { close(); return "No telemetry connection to the air unit." }
        parse(data); return null
    }
    private fun parse(data: TelemData) {
        var i = 0
        while (n - i >= 4) {
            val len = buf[i + 1].toInt() and 255; val a = buf[i].toInt() and 255
            if (a != 0xC8 && a != 0xEA && a != 0xEE || len !in 2..62) { i++; continue }
            if (n - i < len + 2) break
            var c = 0; for (j in i + 2 until i + len + 1) { c = c xor (buf[j].toInt() and 255); repeat(8) { c = if (c and 0x80 != 0) (c shl 1) xor 0xD5 and 255 else c shl 1 and 255 } }
            if (c != buf[i + len + 1].toInt() and 255) { i++; continue }
            val type = buf[i + 2].toInt() and 255; counts[type] = counts[type] + 1 and 255; good = Telemetry.now()
            data.feed(buf.copyOfRange(i, i + len + 2), counts[type], good); i += len + 2
        }
        System.arraycopy(buf, i, buf, 0, n - i); n -= i
    }
}

/** Keeps telemetry running with another app (QGC) in front, while a callout is switched on. */
class TelemetryService : Service() {
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Local.init(this)
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("telemetry", "Telemetry", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).putExtra("page", "telemetry"), PendingIntent.FLAG_UPDATE_CURRENT)
        startForeground(2, Notification.Builder(this, "telemetry").setSmallIcon(R.drawable.ic_telemetry).setContentIntent(open)
            .setContentTitle("Telemetry").setContentText("Receiving telemetry for callouts (audio not available yet)").build())
        Telemetry.hold("callouts")
        return START_STICKY
    }
    override fun onDestroy() { Telemetry.release("callouts") }
}
