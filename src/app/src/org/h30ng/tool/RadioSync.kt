package org.h30ng.tool

import android.os.SystemClock
import android.util.Log

/**
 * "Sync radio settings" on the Link page: does something in the radios keep the controller and the air unit from working together, and the one
 * action that solves it ([SkyRadio.updateSettings]). Survives leaving the page: the action goes on.
 */
object RadioSync {
    /** What it is doing now; empty = nothing. */
    @Volatile var working = ""; private set
    /** Why the last attempt did not succeed. */
    @Volatile var failed = ""; private set
    private var own = emptyMap<Int, IntRange>(); private var air = emptyMap<Int, IntRange>(); private var channels: SkyRadio.Channels? = null
    private var of: String? = null; private var at = 0L; private var complete = false; private var reading = false

    /** Asks both radios, once per connection. Main thread; [done] too. */
    fun update(s: SkyRadio.State?, done: () -> Unit) {
        val h = s?.let { SkyRadio.airHost(it.linked) }; val key = s?.let { "$h ${it.key.hashCode()} ${it.profile}" }
        if (key != of) { of = key; own = emptyMap(); air = emptyMap(); channels = null; complete = false; at = 0 }
        val now = SystemClock.elapsedRealtime()
        if (s == null || reading || complete || working.isNotEmpty() || RadioFw.busy || AirFw.busy || SkyRadio.Pairing.running || at != 0L && now - at < 8000) return
        reading = true; at = now
        Thread {
            var o = emptyMap<Int, IntRange>(); var a = emptyMap<Int, IntRange>(); var c: SkyRadio.Channels? = null; var ok = false
            try { o = SkyRadio.ranges(SkyRadio.HOST); if (h != null) { a = SkyRadio.ranges(h); c = SkyRadio.channels(h) }; ok = o.isNotEmpty() && (h == null || a.isNotEmpty() && c != null) }
            catch (e: Exception) { Log.i(Local.TAG, "radio settings: $e") }
            RadioPageMain.post { reading = false; if (key == of && ok) { own = o; air = a; channels = c; complete = true; if (working.isEmpty() && reason(s) == null) failed = "" }; done() }
        }.start()
    }
    /** Why the settings have to be synchronized; null = not needed. */
    fun reason(s: SkyRadio.State?): String? = when {
        s == null -> null
        s.linked && SkyRadio.trouble -> "Data link fault: data from the air unit is delayed or missing although the signal is good."
        channels == SkyRadio.Channels.DIFFERENT -> "Radio settings mismatch: the data channel allocation of the controller and the air unit differs."
        channels == SkyRadio.Channels.OUTDATED -> "Data channel allocation outdated: the modem firmware of the controller and the air unit requires a newer one."
        else -> listOf("controller" to own, "air unit" to air).filter { it.second.isNotEmpty() && SkyRadio.different(it.second).isNotEmpty() }.map { it.first }.let { l ->
            if (l.isEmpty()) null else "Frequency ranges outdated: ${l.joinToString(" and ")}." }
    }
    /** [done] on the main thread, with the message to show. */
    fun start(show: () -> Unit, done: (String) -> Unit) {
        if (working.isNotEmpty()) return
        working = "Preparing…"; failed = ""; show()
        Thread {
            val r = try { SkyRadio.updateSettings { t -> working = t; RadioPageMain.post(show) } } catch (e: Exception) { Log.w(Local.TAG, "radio settings: $e"); failed = "Not completed: ${e.message ?: e}."; "" }
            RadioPageMain.post { working = ""; at = 0; complete = false; done(r) }
        }.start()
    }
}
private val RadioPageMain = android.os.Handler(android.os.Looper.getMainLooper())
