package org.h30ng.tool

import android.content.Context
import org.h30ng.root.Main
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URLEncoder

/**
 * The built-in Skydroid radio (an LTE based modem, 192.168.144.66) and its air unit. Settings are AT commands, sent through the radio's
 * web page, so the Ethernet port must be on "Skydroid radio". Meaning of the commands: MODEM_SETTINGS.md in the radio project.
 * Don't send "AT^DSON...=?" this way: it blocks the radio's web page until the radio restarts.
 * Pairing keys are never logged or shown.
 */
object SkyRadio {
    const val HOST = "192.168.144.66"
    const val AIR = "192.168.144.101"; private const val AIR_PORT = 1901; private const val AIR_RADIO = "192.168.144.10"      // the air unit's own controller
    private const val PAIR_KEY = "8888888888888888"                                            // what an air unit listens to after SET (the same for all)
    private val prefs get() = Local.ctx.getSharedPreferences("skyradio", Context.MODE_PRIVATE)
    private val http = Any(); private val change = Any()
    /** One change at a time. Refused, not queued, while pairing runs: that holds the lock for as long as it takes. */
    private fun <T> changing(f: () -> T): T { check(!Pairing.running) { "pairing is in progress" }; check(!RadioFw.busy) { "the radio firmware is being updated" }; check(!AirFw.busy) { "the air unit is being updated" }; return synchronized(change) { f() } }

    /** For the firmware update: nothing else changes the radio meanwhile. */
    fun <T> exclusive(f: () -> T): T = synchronized(change) { f() }
    /** Version of the modem, such as "R11_20230809"; null when it does not answer. */
    fun modem(host: String = HOST): String? = RadioFw.id(at("AT+CGMR", host))

    /** Role "access node"; the controller's radio is the central node. */
    fun isAirUnit(host: String) = Regex("\\^DDTC: ?2,").containsMatchIn(at("AT^DDTC?", host))

    class State(val linked: Boolean, val key: String, val band: Int, val ownPower: Int?, val bandwidth: Int?, val hopping: Boolean?,
                val version: String, val profile: String, val split: Int?, val fixed: Double?, val up: Int?, val cipher: Int?)
    /** [transmit]: what the controller itself transmits with, in dBm (tested 2026-12-27: follows its own limit, not that of the air unit). */
    class Signal(val rsrp: Int, val snr: Int?, val metres: Int?, val antenna: Int, val mhz: Double?, val errors: Int?, val transmit: Int?)

    // ---- talking to the radio (background threads only) ----
    private fun post(path: String, body: String, ms: Int, host: String = HOST, done: (String) -> Boolean): String = synchronized(http) { request(path, body, ms, host, done) }
    private fun request(path: String, body: String, ms: Int, host: String, done: (String) -> Boolean): String =
        Wire.open(host, 80, ms).use { s ->
            s.output.write(("POST /boafrm/$path HTTP/1.0\r\nHost: $host\r\nContent-Type: application/x-www-form-urlencoded\r\n" +
                "Content-Length: ${body.length}\r\n\r\n$body").toByteArray())
            val b = java.io.ByteArrayOutputStream(); val k = ByteArray(4096); val end = SystemClock.elapsedRealtime() + ms
            try { while (SystemClock.elapsedRealtime() < end) { val n = s.input.read(k); if (n < 0) break; b.write(k, 0, n)
                if (done(b.toString("ISO-8859-1"))) break } } catch (e: SocketTimeoutException) { }
            b.toString("ISO-8859-1").substringAfter("\r\n\r\n", "").replace("\r", "")
        }
    private val END = Regex("(^|[\\n\"*])\\s*(OK|ERROR|\\+CME ERROR: ?\\d+)\\b")
    private fun at(c: String, host: String = HOST) = post("formAtcmdProcess", "FormAtcmd_Param_Atcmd=" + URLEncoder.encode(c, "UTF-8"), 6000, host) { END.containsMatchIn(it.substringAfter("\r\n\r\n", "")) }
    private fun query(name: String) = Regex("\\^$name: ?([^\\n]*)").find(at("AT^$name?"))?.groupValues?.get(1)?.trim().orEmpty()
    private fun send(c: String) { val r = at(c); if (!Regex("\\bOK\\b").containsMatchIn(r)) throw IOException("the radio refused ${c.substringBefore('=').removePrefix("AT")}") }
    private fun quoted(s: String) = Regex("\"([^\"]*)\"").find(s)?.groupValues?.get(1)

    fun linked() = Regex("\\^DIPAN: ?[1-9]").containsMatchIn(at("AT^DIPAN"))
    private fun key() = quoted(query("DAPI")) ?: throw IOException("the radio did not report its pairing key")

    /** Bandwidth code and the controller's power limit. */
    private fun drps() = Regex("^\\d*, ?(\\d+), ?\"([+-]?\\d+)\"").find(query("DRPS"))?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }
    /** Everything the pages show. Takes about a second; throws when the radio doesn't answer (it needs some 10 seconds after switching on). */
    fun read(): State {
        val link = linked(); val drps = drps()
        return State(link, key(), band(query("DAOCNDI")), drps?.second,
            drps?.first, when (query("DFHC").take(1)) { "1" -> true; "0" -> false; else -> null }, quoted(at("AT^DGMR?").substringAfter("DGMR", "")) ?: "",
            profile(HOST),
            query("DSTC").take(1).toIntOrNull(), Regex("^1, ?(\\d{4,5})").find(query("DLF"))?.let { it.groupValues[1].toInt() / 10.0 },
            Regex("^\\d+, ?(\\d+)").find(query("DSONSSB"))?.groupValues?.get(1)?.toInt(),
            query("DCIAC").take(1).toIntOrNull()).also {
            if (it.ownPower != null && it.ownPower != wanted() && wanted() != 0 || !looked && !guarding) guard()
            if (!Pairing.running) freeAirPower() }
    }

    /** One entry per receiving antenna; empty = no air unit connected. Same fields as the radio's own web page uses. */
    fun signal(): List<Signal> = Regex("\\^DAPRI?: ?([^\\n^]*)").findAll(post("formDRPRMonitor", "DdtcType=1", 3000) { false }).mapNotNull { m ->
        val f = m.groupValues[1].replace("\"", "").split(",").map { it.trim() }
        val r = f.getOrNull(4)?.toIntOrNull()?.takeIf { it in -141..-10 } ?: return@mapNotNull null
        Signal(r, f.getOrNull(6)?.toIntOrNull()?.takeIf { it in -50..50 }, f.getOrNull(7)?.toIntOrNull()?.takeIf { it in 0..200_000 }, f.getOrNull(1)?.toIntOrNull() ?: 0,
            f.getOrNull(3)?.toIntOrNull()?.takeIf { it in 8060..24814 }?.let { it / 10.0 }, f.getOrNull(11)?.toIntOrNull()?.takeIf { it in 0..100 },
            f.getOrNull(8)?.toIntOrNull()?.takeIf { it in -60..40 }) }.toList()

    /** What the air unit itself receives, so the direction to the aircraft; asked over the radio link. Other field order than the controller's. */
    fun airSignal(): List<Signal> = Regex("\\^DRPR: ?([^\\n^]*)").findAll(post("formDRPRMonitor", "DdtcType=1", 1500, AIR_RADIO) { false }).mapNotNull { m ->
        val f = m.groupValues[1].replace("\"", "").split(",").map { it.trim() }
        val r = f.getOrNull(5)?.toIntOrNull()?.takeIf { it in -141..-10 } ?: return@mapNotNull null
        Signal(r, f.getOrNull(7)?.toIntOrNull()?.takeIf { it in -50..50 }, null, f.getOrNull(0)?.toIntOrNull() ?: 0, null, null, f.getOrNull(9)?.toIntOrNull()) }.toList()

    // ---- band: bit 0 = 800 MHz, bit 2 = 1.4 GHz, bit 3 = 2.4 GHz ----
    val BANDS = listOf(1 to "800 MHz", 4 to "1.4 GHz", 8 to "2.4 GHz")
    /** "08,,00" or "0D,,05": the allowed bands without the ones in the third value. */
    private fun band(s: String): Int { val f = s.split(",").map { it.trim(' ', '"').toIntOrNull(16) ?: 0 }; return (f.getOrElse(0) { 0 }) and (f.getOrElse(2) { 0 }).inv() and 13 }
    fun bandName(b: Int) = BANDS.filter { b and it.first != 0 }.joinToString(" + ") { it.second }.ifEmpty { "unknown" }
    /** The new uplink bandwidth when the link mode is Standard and Standard has another one in band [b]; otherwise null. */
    fun follows(s: State, b: Int): Int? { val now = modes(s.band)[0]; val new = modes(b)[0]
        return if (now.matches(s) && now.up != new.up) new.up else null }
    /** Active after a restart of the radio, which this does; a connected air unit follows by itself. Standard stays Standard. */
    fun setBand(b: Int) = changing {
        read().let { s -> follows(s, b)?.let { modes(b)[0].run { setChannel(width, split, up) } } }
        send("AT^DAOCNDI=%02X".format(b)); val now = band(query("DAOCNDI"))
        check(now == b) { "the radio kept ${bandName(now)}" }
        Log.i(Local.TAG, "internal radio: band ${bandName(b)}"); restart()
    }
    fun restart() { try { at("AT^POWERCTL=1") } catch (e: IOException) { }; guard(15_000) }   // often no answer: it is already restarting
    private fun shell(c: String) = shell(c, 3000) { false }
    /** Shell command on the radio, stopped there after 20 seconds. [done] sees the answer so far, without the headers. */
    fun shell(c: String, ms: Int, host: String = HOST, done: (String) -> Boolean) = post("formShellCmdProcess", "FormShellcmd_Param_Shellcmd=" + URLEncoder.encode(c, "UTF-8"), ms, host) { done(it.substringAfter("\r\n\r\n", "")) }.trim()

    // ---- transmit power of the controller's radio (DRPS) ----
    /**
     * The air unit regulates its own power. Its limit (DSSMTP) made no difference in a test (2026-12-27: up to 22 dBm reported with a limit of 14), so
     * it is not offered as a setting; it always stays at the highest value, so that it can never hold the link back. Used from the next start of the transmitter.
     */
    private const val AIR_LIMIT = 27
    private fun freeAirPower() { try { val v = quoted(query("DSSMTP"))?.toIntOrNull(); if (v != null && v != AIR_LIMIT) { send("AT^DSSMTP=\"$AIR_LIMIT\""); Log.i(Local.TAG, "internal radio: limit of the air unit $v -> $AIR_LIMIT dBm") } }
        catch (e: IOException) { Log.w(Local.TAG, "internal radio: limit of the air unit: $e") } }
    val POWERS = listOf(14, 17, 20, 23, 27)
    /** The radio works in dBm; shown in the usual round milliwatts. */
    fun mw(dbm: Int) = "${mapOf(14 to 25, 17 to 50, 20 to 100, 23 to 200, 27 to 500)[dbm] ?: Math.round(Math.pow(10.0, dbm / 10.0)).coerceAtLeast(1)} mW"
    /** Returns the limit the radio reports afterwards. */
    fun setPower(dbm: Int): Int? = changing {
        require(dbm in POWERS) { "unknown power" }
        val bw = drps()?.first ?: throw IOException("the radio did not report its settings")
        val split = Regex("^\\d+, ?\\d+").find(query("DSONSSB"))?.value.orEmpty(); if (!looked) disableAuto()
        offAir {
            send("AT^DRPS=,$bw,\"$dbm\""); send("AT^DSSMTP=\"$AIR_LIMIT\"")
            if (split.isNotEmpty() && !query("DSONSSB").startsWith(split)) send("AT^DSONSSB=${split.replace(" ", "")}")   // DRPS can change it along
        }
        prefs.edit().putInt("power", dbm).commit(); holdPower(dbm)
        val s = read(); Log.i(Local.TAG, "internal radio: power limit $dbm dBm, reported ${s.ownPower}")
        s.ownPower
    }

    /**
     * Radio firmware from August 2023 on has its own power control in the controller: a service that sets 27 dBm at every start of the radio and
     * then changes between 10 and 27 dBm. It is disabled once and for good ([disableAuto]), not stopped at every start.
     */
    private const val AUTO = "lc-oms-install"
    private fun wanted() = prefs.getInt("power", 0)
    /** False while nobody has chosen this limit in the app: then it is not set again after a start of the radio. */
    fun holds(dbm: Int) = wanted() == dbm
    private fun pid() = Regex("(?m)^\\s*(\\d+)").find(shell("busybox pidof $AUTO"))?.groupValues?.get(1)
    /** Live, the link stays up. */
    private fun holdPower(dbm: Int) { if (drps()?.second != dbm) send("AT^DRPC=,,\"$dbm\"") }
    /**
     * The same service also changes the bandwidths: with a good signal nearby to 10 MHz in both directions, whatever was selected (seen 2026-12-27).
     * The selected ones come back; Standard when nothing was selected in the app yet.
     */
    private fun holdChannel() {
        val now = query("DSONSSB").replace(" ", ""); if (!Regex("\\d,\\d").matches(now)) return
        val want = prefs.getString("channel", null) ?: modes(band(query("DAOCNDI")))[0].run { "$width,$up" }
        if (now == want) return
        if (now[0] == want[0]) send("AT^DSONSSB=$want") else offAir { send("AT^DRPS=,${want[0]},"); send("AT^DSONSSB=$want") }
        Log.i(Local.TAG, "internal radio: bandwidths $now -> $want restored, reported ${query("DSONSSB")}")
    }
    /**
     * Takes away the right to execute that program, the only change to the radio's system; nothing else uses it, and radios without it are left alone. The
     * radio can't start it any more. An update of the radio by Skydroid brings it back, so this looks at every start of the app and of the radio.
     * Undo: the same with 755. busybox mount does not work there (it reports success all the same).
     * The copy that is still running is ended this one time, and what it changed is set again.
     */
    private fun disableAuto() {
        val b = "/system/xbin/busybox"                                                         // at most 300 characters per command
        val r = shell("$b true;F=/system/bin/$AUTO;M=/system/bin/mount;[ -x \$F ]||{ echo GONE;exit;};\$M -o rw,remount /system;$b chmod 644 \$F;$b sync;\$M -o ro,remount /system;[ -x \$F ]&&echo FAILED||echo DISABLED", 8000) { Regex("GONE|FAILED|DISABLED").containsMatchIn(it) }
        check("GONE" in r || "DISABLED" in r) { "the radio's automatic power control could not be disabled" }
        val now = "DISABLED" in r
        if (now) { prefs.edit().putBoolean("restore", true).commit()                           // also when the app is closed before that is done
            shell("$b true;setprop ctl.stop lmc-oms-install"); Thread.sleep(1000); pid()?.let { shell("$b kill $it"); Thread.sleep(500) }
            check(pid() == null) { "the radio's automatic power control still runs. Restart the radio" }
            Log.i(Local.TAG, "internal radio: automatic power control disabled") }
        looked = true
    }
    @Volatile private var looked = false
    /** When the app starts: in the background, only with the radio on, once. */
    fun appStart() { if (!looked && !guarding) Thread { if (Main.read("/sys/class/gpio/gpio40/value") == "1") guard() }.start() }
    @Volatile private var guarding = false
    /** Once after a start of the app or the radio, as soon as the radio answers: Skydroid's service disabled, the chosen limit set. */
    fun guard(wait: Long = 0) {
        wakeSoon(wait)
        looked = false
        if (guarding) return
        guarding = true
        Thread { try { Thread.sleep(wait); var end = SystemClock.elapsedRealtime() + 150_000
            while (SystemClock.elapsedRealtime() < end) {
                if (Pairing.running || RadioFw.busy || AirFw.busy) end = SystemClock.elapsedRealtime() + 150_000
                else if (RadioTemp.reachable()) try {
                    synchronized(change) { if (!looked) disableAuto(); if (wanted() != 0) holdPower(wanted())
                        if (prefs.getBoolean("restore", false)) { holdChannel(); prefs.edit().remove("restore").commit() } }
                    break
                } catch (e: Exception) { Log.i(Local.TAG, "internal radio: limits not set yet: $e") }
                Thread.sleep(5000)
            } } finally { guarding = false } }.start()
    }

    /**
     * The modem of the controller passes data on only between devices it knows, and it learns them from ARP packets alone (read in its firmware and
     * tested, 2026-12-27). After a restart it knows none, also not Android itself, while Android keeps using the addresses it remembers: then
     * nothing arrived for up to 4 minutes. So the radio asks for the devices behind the air unit, and Android asks for an address that nobody has.
     * Also done when MAVLink or video sharing gets no connection.
     */
    fun wake(more: List<String> = emptyList()) {
        val known = try { java.io.File("/proc/net/arp").readLines().map { it.split(Regex(" +")) }.filter { it.size >= 6 && it[5] == "eth0" && it[3] != "00:00:00:00:00:00" }.map { it[0] } } catch (e: IOException) { emptyList() }
        val l = (listOf(AIR, AIR_RADIO) + more + known).filter { Regex("192\\.168\\.144\\.\\d{1,3}").matches(it) }.map { it.substringAfterLast('.') }.distinct() - listOf("66", "100", "1")
        // the radio runs "timeout 20 <command>": the first word must be a program
        for (x in l.take(12).chunked(4)) { val r = post("formShellCmdProcess", "FormShellcmd_Param_Shellcmd=" + URLEncoder.encode("/system/xbin/busybox true;for i in ${x.joinToString(" ")};do /system/xbin/busybox arping -f -c 2 -w 3 -I br0 192.168.144.\$i;done;echo END", "UTF-8"), 15_000) { "END" in it.substringAfter("\r\n\r\n", "") }
            Log.i(Local.TAG, "internal radio: asked for .${x.joinToString(" .")}, ${Regex("reply from").findAll(r).count()} answers") }
        introduceAndroid()
    }
    private var unused = 200
    /** Android sends an ARP request before it can send the packet. Each time another address: a failed one is not asked for again at once. */
    private fun introduceAndroid() { unused = if (unused >= 249) 200 else unused + 1
        try { DatagramSocket().use { it.send(DatagramPacket(ByteArray(1), 1, InetAddress.getByName("192.168.144.$unused"), 9)) } } catch (e: IOException) { } }
    @Volatile private var waking = false; @Volatile private var wakeFrom = 0L
    /** From [wait] ms on, until the air unit is connected and has answered three times. At most 5 minutes. */
    private fun wakeSoon(wait: Long) {
        wakeFrom = maxOf(wakeFrom, SystemClock.elapsedRealtime() + wait)
        if (waking) return
        waking = true
        Thread { try { var good = 0
            while (good < 3 && SystemClock.elapsedRealtime() < wakeFrom + 300_000) { Thread.sleep(1000)
                if (SystemClock.elapsedRealtime() < wakeFrom || Pairing.running || !RadioTemp.reachable()) { good = 0; continue }
                try { if (!linked()) good = 0 else if (prompt()) good++ else { good = 0; wake() } } catch (e: Exception) { good = 0 } }
            Log.i(Local.TAG, "internal radio: air unit ${if (good >= 3) "answers" else "did not answer"}") } finally { waking = false } }.start()
    }

    // ---- channel: bandwidth, time split between the directions, hopping ----
    val WIDTHS = listOf(1 to "3 MHz", 2 to "5 MHz", 3 to "10 MHz", 5 to "20 MHz")
    /** Split: 0 = 2 parts to the air unit and 3 back, 3 = 1 and 4. */
    class Mode(val name: String, val width: Int, val split: Int, val up: Int) { fun matches(s: State) = s.bandwidth == width && s.split == split && s.up == up }
    val MODES = listOf("Standard", "More video", "Long range")
    /**
     * Standard at 800 MHz has a 3 MHz uplink: the controller hears about 20 dB more noise there, and with 1.4 MHz at 60 / 40 the air unit does not
     * raise its power against it (measured 2026-12-27: 4 instead of 17 Mbit/s down).
     */
    fun modes(band: Int) = listOf(Mode(MODES[0], 3, 0, if (band == 1) 1 else 0), Mode(MODES[1], 5, 3, 2), Mode(MODES[2], 2, 0, 1))
    /** Split and its airtime in percent: downlink (from the aircraft) / uplink (to the aircraft). The radio allows only these two at its long distance setting. */
    val SHARES = listOf(0 to "60 / 40", 3 to "80 / 20")
    /** Bandwidth from the controller to the air unit. Narrow reaches further and is enough for sticks and telemetry. */
    val UPLINKS = listOf(0 to "1.4 MHz", 1 to "3 MHz", 2 to "5 MHz", 3 to "10 MHz", 5 to "20 MHz")
    /**
     * Never wider than the downlink (not tested). 5 / 1.4 MHz: with modem R11 on both sides the first packet of 200 bytes stops all data until the
     * transmitter is switched off and on (measured 2026-12-25); 5 / 3 MHz is fine.
     */
    fun allowed(width: Int, up: Int) = UPLINKS.any { it.first == up } && up <= width && !(width == 2 && up == 0)
    /**
     * The uplink that goes with a new bandwidth or airtime: the present one if possible, otherwise the nearest. With 80 / 20, 1.4 MHz leaves only
     * 0.2 Mbit/s, too little for the confirmations of video over TCP (measured: 5 instead of 24 Mbit/s).
     */
    fun uplink(width: Int, split: Int, now: Int, newSplit: Boolean = false): Int {
        val u = if (split == 3 && newSplit && now == 0) 2 else now
        return if (allowed(width, u)) u else UPLINKS.map { it.first }.filter { allowed(width, it) }.minByOrNull { Math.abs(it - u) } ?: width
    }
    fun widthName(code: Int?) = mapOf(0 to "1.4 MHz", 1 to "3 MHz", 2 to "5 MHz", 3 to "10 MHz", 5 to "20 MHz")[code]
    fun setChannel(width: Int, split: Int, up: Int) = changing {
        require(WIDTHS.any { it.first == width } && SHARES.any { it.first == split } && allowed(width, up)) { "unknown channel setting" }
        // the newer modem takes a new bandwidth only with the transmitter off
        offAir {
            try { send("AT^DSONSSF=9,0") } catch (e: IOException) { }                          // no automatic change of the bandwidth; unknown to old firmware
            send("AT^DRPS=,$width,"); send("AT^DSONSSB=$width,$up"); send("AT^DSTC=$split")
        }
        val s = read(); check(s.bandwidth == width && s.split == split && s.up == up) { "the radio reports other values than selected" }
        prefs.edit().putString("channel", "$width,$up").apply()
        Log.i(Local.TAG, "internal radio: bandwidth code $width / $up, split $split")
    }
    /** Encryption of the link: 0 none, 2 AES. The air unit takes over the controller's value when it connects (tested). */
    fun setEncryption(on: Boolean) = changing {
        val v = if (on) 2 else 0; send("AT^DCIAC=$v"); check(query("DCIAC").startsWith("$v")) { "the radio kept its setting" }
        Log.i(Local.TAG, "internal radio: encryption $v"); restart()
    }
    // ---- the frequencies a radio may use in each band: the same on both sides, because the controller chooses the channel ----
    /** As in Skydroid's radio software from August 2023 on. Older radios have 1427.9 to 1447.8 MHz; a modem update alone does not change it. */
    private val RANGES = linkedMapOf(1 to 8060..8259, 4 to 14280..14580, 8 to 24015..24814)
    private val SUBBANDS = mapOf(64 to 8, 65 to 1, 66 to 4)
    fun text(r: IntRange) = "${r.first / 10.0} to ${r.last / 10.0} MHz"
    fun range(band: Int) = RANGES[band]?.let { text(it) }
    /** Per band; empty = no answer. */
    fun ranges(host: String): Map<Int, IntRange> = Regex("\\^DSONSBR: ?([\\d, ]+)").find(at("AT^DSONSBR?", host))?.groupValues?.get(1).orEmpty().split(",").mapNotNull { it.trim().toIntOrNull() }
        .chunked(3).filter { it.size == 3 && it[0] in SUBBANDS }.associate { SUBBANDS.getValue(it[0]) to it[1]..it[2] }
    /** The bands in which these ranges are not the standard ones. */
    fun different(r: Map<Int, IntRange>) = RANGES.keys.filter { r[it] != RANGES[it] }
    /** Stored at once, used after a restart of the radio. */
    fun writeRanges(host: String) {
        val r = at("AT^DSONSBR=" + SUBBANDS.entries.joinToString(",") { (c, b) -> RANGES.getValue(b).let { "$c,${it.first},${it.last}" } }, host)
        val who = if (host == HOST) "the controller's radio" else "the air unit"
        if (!Regex("\\bOK\\b").containsMatchIn(r)) throw IOException("$who refused the frequency ranges")
        check(different(ranges(host)).isEmpty()) { "$who did not store the frequency ranges" }
        Log.i(Local.TAG, "$who: standard frequency ranges stored")
    }
    /** Requests to the air unit get lost while its settings differ from the controller's, which is just when they are needed (seen 2026-12-27). */
    private fun <T> again(on: Boolean = true, f: () -> T): T { var n = if (on) 0 else 9
        while (true) try { return f() } catch (e: Exception) { Log.i(Local.TAG, "air unit: attempt ${++n}: $e")
            if (n >= 10) throw if (e is java.net.SocketException || e is SocketTimeoutException) IOException("the air unit does not answer") else e
            if (n == 2) introduce(); try { wake() } catch (x: IOException) { }; Thread.sleep(1000) } }
    private fun newest(air: String) = modem(HOST) == RadioFw.LATEST && modem(air) == RadioFw.LATEST
    /** The data channels against what the newest modem firmware needs. */
    enum class Channels { OK, DIFFERENT, OUTDATED }
    /** null = a radio did not answer. Always OK when one of the modems is older. */
    fun channels(air: String): Channels? { val m = listOf(modem(HOST), modem(air)); val p = listOf(profile(HOST), profile(air))
        return if (null in m || "" in p) null else if (m.any { it != RadioFw.LATEST } || p.all { it == PROFILES.last() }) Channels.OK else if (p[0] != p[1]) Channels.DIFFERENT else Channels.OUTDATED }
    /** The same, but asks again when an answer is lost. */
    fun channelsWait(air: String): Channels = again { channels(air) ?: throw SocketTimeoutException() }
    /** Where the air unit's radio can be reached: over the link, otherwise over USB. */
    fun airHost(linked: Boolean): String? = if (linked) AIR_RADIO else if (UsbAdb.present()) Wire.USB else null
    /**
     * Everything that goes with the newest modem firmware, on both radios: the standard frequency ranges and, when both modems are [RadioFw.LATEST],
     * the data channels ([PROFILES]). The air unit first: when it refuses, the controller stays as it was. When no data gets through because the two
     * differ, the controller first takes over the air unit's setting. Returns the message for the user. [ranges]: the frequency ranges too.
     */
    fun updateSettings(ranges: Boolean = true, tell: (String) -> Unit): String = changing { sync(ranges, tell) }
    private fun sync(ranges: Boolean, tell: (String) -> Unit): String {
        val link = linked(); val usb = UsbAdb.present()
        val matched = link && !usb && !data(12_000)
        if (matched) check(match(tell)) { "no data from the air unit. The previous setting is active again" }
        val air = if (usb) Wire.USB else airHost(link); val new = PROFILES.last(); val before = profile(HOST)
        tell("Updating the air unit…")
        if (air != null) check(again { isAirUnit(air).also { if (!it && modem(air) == null) throw SocketTimeoutException() } }) { if (usb) "the device on the USB port is not an air unit" else "the air unit does not answer" }
        val both = air != null && again { if (modem(air) == null) throw SocketTimeoutException(); newest(air) }
        val airRanges = ranges && air != null && different(again { ranges(air).ifEmpty { throw SocketTimeoutException() } }).isNotEmpty(); val ownRanges = ranges && different(ranges(HOST)).isNotEmpty()
        val airOld = both && again { profile(air!!).ifEmpty { throw SocketTimeoutException() } } != new; val ownOld = both && before != new
        if (airOld) prepare(air!!, new); if (ownOld) prepare(HOST, new)                         // both are checked before anything is changed
        if (!airOld && !ownOld && !airRanges && !ownRanges) return if (matched) "Radio settings synchronized." else "The radio settings are correct."
        if (airRanges) again { writeRanges(air!!) }
        tell("Updating the controller…"); if (ownRanges) writeRanges(HOST)
        tell("Restarting…")
        if (airOld) { if (!link) apply(air!!, new) else {
            // over the link the air unit switches its transmitter off first: only then has it really started
            var n = 0; var gone = false
            while (!gone) { check(n++ < 4) { "the air unit did not accept the settings" }; apply(air!!, new)
                val end = SystemClock.elapsedRealtime() + 12_000; while (!gone && SystemClock.elapsedRealtime() < end) { Thread.sleep(700); gone = !linked() } } } }
        else if (link) { if (ask(0xF1, "VERSION".toByteArray()) != null) ask(0xD1, "1".toByteArray(), 1) else try { at("AT^POWERCTL=1", AIR_RADIO) } catch (e: IOException) { } }
        else if (air != null) try { shell("/system/xbin/busybox sync;/system/xbin/busybox reboot -f", 4000, air) { false } } catch (e: IOException) { }
        if (usb) UsbAdb.close()
        if (ownOld) { apply(HOST, new); stored(new) } else { restart(); Thread.sleep(15_000) }
        if (link && (airOld || ownOld)) { tell("Waiting for data from the air unit. This can take a few minutes…")
            // with different settings on the two sides some data does get through: so the air unit is asked for its own
            if (!data(240_000) || airOld && profile(AIR_RADIO) == PROFILES[0]) { if (ownOld) write(before); throw IOException("no data from the air unit" + if (ownOld) ". The controller has its previous settings again" else "") } }
        Log.i(Local.TAG, "internal radio: settings updated, data channels $both")
        return if (air != null) "Radio settings synchronized." else "The controller is updated. Connect the air unit to update it as well."
    }
    /** null = hopping. */
    fun setFixed(mhz: Double?) = changing {
        if (mhz == null) offAir { send("AT^DLF=0"); send("AT^DFHC=1") }
        else { val f = Math.round(mhz * 10).toInt(); val r = RANGES[band(query("DAOCNDI"))]
            require(r != null && f in r) { "the frequency is outside the selected band" }
            offAir { send("AT^DFHC=0"); send("AT^DLF=1,$f") } }
        val s = read(); check(s.hopping == (mhz == null) && (s.fixed != null) == (mhz != null)) { "the radio reports other values than selected" }
        Log.i(Local.TAG, "internal radio: ${if (mhz == null) "hopping" else "fixed frequency"}")
    }
    /** 2.4 GHz, 14 dBm, Standard, hopping. The pairing stays. */
    fun defaults() { setFixed(null); modes(8)[0].let { setChannel(it.width, it.split, it.up) }; setPower(14); setBand(8) }

    /** Settings that only take effect when the transmitter starts. It is always switched on again. */
    private fun offAir(f: () -> Unit) {
        send("AT+CFUN=0")
        try { f() } finally { var ok = false; var n = 0
            while (!ok && n++ < 5) { try { send("AT+CFUN=1"); ok = true } catch (e: IOException) { Thread.sleep(1000) } }
            if (!ok) throw IOException("the radio did not switch its transmitter on again. Restart the radio.") }
    }

    // ---- pairing keys: whoever has the same key is connected ----
    class AirUnit(val name: String, val key: String)
    fun units(): List<AirUnit> = try { val a = JSONArray(prefs.getString("units", "[]")); (0 until a.length()).map { a.getJSONObject(it).run { AirUnit(getString("name"), getString("key")) } } } catch (e: Exception) { emptyList() }
    private fun store(l: List<AirUnit>) = check(prefs.edit().putString("units", JSONArray(l.map { JSONObject().put("name", it.name).put("key", it.key) }).toString()).commit()) { "could not be saved" }
    @Synchronized fun save(name: String, key: String) { val n = name.trim(); require(n.isNotEmpty() && n.length <= 40) { "enter a name of up to 40 characters" }
        store(units().filter { it.key != key } + AirUnit(n, key)) }
    @Synchronized fun remove(key: String) = store(units().filter { it.key != key })
    fun name(key: String) = units().firstOrNull { it.key == key }?.name
    fun freeName(): String { val u = units().map { it.name }; var n = 1; while ("Air unit $n" in u) n++; return "Air unit $n" }
    private fun setKey(k: String) { require(Regex("[0-9A-Za-z]{4,64}").matches(k)) { "invalid pairing key" }
        offAir { send("AT^DAPI=\"$k\"") }; check(key() == k) { "the radio did not store the pairing key" } }
    /** Connect to another saved air unit. No SET button needed. */
    fun use(key: String) = changing { setKey(key) }

    /**
     * Pairing, as recorded from Skydroid's H30 tool and tested 2026-12-24: pairing key on this radio, SET on the air unit, wait for the link,
     * give the air unit a new key of its own, then the same key here. There is no time limit: it runs until the air unit is found or it is cancelled.
     * Once the air unit has confirmed the new key, the old one is never put back (the H30 tool does, and then the two no longer match).
     */
    // ---- compatibility ----
    val PROFILES = listOf("2023-04", "2023-10")
    /**
     * Skydroid moved the network data from data channel 2 to 3 in October 2023, together with a table that says on which channel lost data is sent
     * again. Both ends must be equal: another channel gives 8 to 15 seconds of delay, a wrong table no data at all (measured). The channel has a
     * command, the table hasn't, so both are changed in the radio's settings files: only these 4 bytes, and only when they have known values.
     * It belongs to modem R11: that puts packets from UDP or TCP port 14550 to 14553 on channel 2 and drops them when 30 packets wait there, so
     * with the video on channel 2 as well the telemetry is lost (solved 2026-12-27).
     */
    @Volatile private var late = 0; @Volatile private var checked = 0L; @Volatile private var goodSnr = false; @Volatile private var was = true
    /** The radios are connected and the signal is good, but for more than a minute the air unit has answered late or not at all. */
    val trouble get() = late >= 6
    /** Called with every status update; asks the air unit once in 10 seconds. */
    fun watch(linked: Boolean, sig: List<Signal>) {
        val now = SystemClock.elapsedRealtime()
        if (!linked) { late = 0; checked = now; was = false; return }
        if (!was) { was = true; wakeSoon(0) }
        if (now - checked < 10_000 || Pairing.running || AirFw.busy) return
        checked = now; goodSnr = (sig.mapNotNull { it.snr }.maxOrNull() ?: 0) >= 10 && (sig.mapNotNull { it.errors }.minOrNull() ?: 0) < 20
        if (prompt()) late = 0 else { if (goodSnr) late++; if (late < 4) try { wake() } catch (e: IOException) { } }
    }
    private fun prompt(): Boolean = ask(0xF1, "VERSION".toByteArray(), 1, 2500) != null
    /** Data gets through: three answers in a row. */
    private fun data(ms: Long): Boolean { val end = SystemClock.elapsedRealtime() + ms; var ok = 0
        while (SystemClock.elapsedRealtime() < end && ok < 3) { if (prompt()) ok++ else { ok = 0; try { wake() } catch (e: IOException) { } }; Thread.sleep(1000) }
        late = 0; checked = SystemClock.elapsedRealtime(); return ok >= 3 }
    /** The controller changes to the other profile, that of the air unit, until data gets through; otherwise the old one comes back. */
    private fun match(tell: (String) -> Unit): Boolean {
        val old = read().profile; if (old !in PROFILES) throw IOException("the settings of this radio are not known")
        tell("Changing the radio's settings. The radio restarts…"); write(PROFILES.first { it != old })
        tell("Waiting for data from the air unit. This can take a few minutes…")
        val ok = data(300_000); Log.i(Local.TAG, "internal radio: repair ${if (ok) "worked" else "did not help"}")
        if (!ok) { tell("No improvement. Restoring the previous settings…"); write(old) }
        return ok
    }
    fun profile(host: String) = when (Regex("(\\d), ?\"LMI40\"").find(at("AT^DPDBC?", host))?.groupValues?.get(1)) { "2" -> PROFILES[0]; "3" -> PROFILES[1]; else -> "" }
    /** `<04|10>` only checks; `<04|10> go` switches the transmitter off, writes and restarts the radio, whatever happens in between. */
    private const val PATCH = "B=/system/xbin/busybox;N=/data/leadcore/nvram;O=/data/local/h30ng;T=/data/local/tmp\n" +
        "case \$1 in 04)a='\\000\\001\\000';c='\\002';;10)a='\\000\\000\\001';c='\\003';;*)exit;;esac\n" +
        "work(){\n\$B mkdir -p \$O\nfor k in ma ba da;do F=\$N/nvram_sysconfig_\$k.bin\n[ -f \$O/\$k ]||\$B cp \$F \$O/\$k\n" +
        "x=\$(\$B head -c 50171 \$F|\$B tail -c 3|\$B od -An -tx1|\$B tr -d ' \\n')\ny=\$(\$B head -c 50296 \$F|\$B tail -c 1|\$B od -An -tx1|\$B tr -d ' \\n')\n" +
        "case \$x\$y in 00010002|00000103|00010003|00000102);;*)echo UNKNOWN \$x\$y;return;;esac\n" +
        "(\$B head -c 50168 \$F;\$B printf \$a;\$B head -c 50295 \$F|\$B tail -c 124;\$B printf \$c;\$B tail -c +50297 \$F)>\$T/n_\$k\n" +
        "[ \$(\$B wc -c <\$T/n_\$k) = 655360 ]&&[ \$(\$B wc -c <\$F) = 655360 ]&&[ \$(\$B cmp -l \$F \$T/n_\$k|\$B wc -l) -le 3 ]||{ echo SIZE;return;}\ndone\n" +
        "[ \"\$1\" = go ]||{ \$B rm \$T/n_??;echo READY;return;}\n" +
        "for k in ma ba da;do \$B cat \$T/n_\$k>\$N/nvram_sysconfig_\$k.bin;\$B cmp \$T/n_\$k \$N/nvram_sysconfig_\$k.bin||{ echo WRITE;return;};\$B rm \$T/n_\$k;done\necho DONE\n}\n" +
        "[ \"\$2\" = go ]||{ work;exit;}\n" +
        "\$B wget -q -T 6 -O - --post-data 'FormAtcmd_Param_Atcmd=AT%2BCFUN%3D0' http://127.0.0.1/boafrm/formAtcmdProcess >\$T/h30ng_log 2>&1\n" +
        "work go >>\$T/h30ng_log 2>&1\n\$B sync\n\$B reboot -f\n"
    private const val SCRIPT = "/data/local/tmp/h30ng_profile"
    /** The script on the radio at [host], checked there against the radio's own settings files. Changes nothing yet. */
    private fun prepare(host: String, p: String) {
        require(p in PROFILES) { "unknown profile" }; val who = if (host == HOST) "the controller's radio" else "the air unit"
        val z = java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write(PATCH.toByteArray()) } }.toByteArray()
        val b = java.util.Base64.getEncoder().encodeToString(z); val bb = "/system/xbin/busybox"; val f = SCRIPT
        val sum = java.security.MessageDigest.getInstance("SHA-256").digest(PATCH.toByteArray()).joinToString("") { "%02x".format(it) }
        // every step can be repeated when its request or answer is lost: each part has its own file
        fun sh(c: String, ms: Int = 6000, done: (String) -> Boolean = { "END" in it }) = again(host != HOST) { shell(c, ms, host, done).also { if (!done(it)) throw SocketTimeoutException() } }
        val l = b.chunked(230); l.forEachIndexed { i, x -> sh("echo -n $x>$f.$i;echo END") }
        sh("$bb cat ${l.indices.joinToString(" ") { "$f.$it" }}|$bb base64 -d|$bb gzip -dc>$f;echo END")
        check(sum in sh("$bb sha256sum $f;echo END")) { "$who did not accept the change" }
        val r = sh("/system/bin/sh $f ${p.takeLast(2)}", 15_000) { Regex("READY|UNKNOWN|SIZE").containsMatchIn(it) }
        Log.i(Local.TAG, "$who: profile $p: ${r.trim().take(60)}"); if ("READY" !in r) throw IOException("the settings of $who are not known")
    }
    /** After [prepare]. Runs on the radio by itself, because the connection ends on the way. */
    private fun apply(host: String, p: String) { try { shell("/system/xbin/busybox setsid sh -c '(sh $SCRIPT ${p.takeLast(2)} go >/dev/null 2>&1 &)' >/dev/null 2>&1", 3000, host) { false } } catch (e: IOException) { }
        if (host == HOST) guard(15_000) }
    /** Waits until the controller's radio has restarted with this profile. */
    private fun stored(p: String) { val end = SystemClock.elapsedRealtime() + 120_000; Thread.sleep(12_000)
        while (try { profile(HOST) } catch (e: IOException) { "" } != p) { if (SystemClock.elapsedRealtime() > end) throw IOException("the controller's radio did not store the settings"); Thread.sleep(2000) } }
    /** After a modem update, which holds the lock already: the normal sync, for the controller as well as for the air unit. */
    fun afterUpdate(tell: (String) -> Unit) { val end = SystemClock.elapsedRealtime() + 60_000
        while (!linked() && SystemClock.elapsedRealtime() < end) Thread.sleep(1500)
        if (linked()) data(45_000)                                                             // just restarted: late data does not mean wrong settings yet
        Log.i(Local.TAG, "internal radio: after the modem update: ${sync(true, tell)}") }
    private fun write(p: String) { prepare(HOST, p); apply(HOST, p); stored(p) }

    // ---- the air unit's own controller (UDP) and its radio ----
    class AirInfo(val controller: String, val radio: String, val serial: List<Int>, val modem: String?, val output: String?)
    /** Outputs to the flight controller, as the H30NG air unit firmware calls them. One at a time. */
    val OUTPUTS = listOf("SBUS" to "SBUS", "CRSF1" to "CRSF serial 1", "CRSFNC" to "CRSF NC plug")
    /** null = no answer: another firmware. */
    fun airOutput(): String? = ask(0xC1, "H30OUT?".toByteArray(), 2, 700)?.let { String(it, Charsets.US_ASCII).substringBefore(',') }?.takeIf { o -> OUTPUTS.any { it.first == o } }
    class MaybeArmed : IOException("the flight controller does not report whether it is armed")
    /** Active at once and kept by the air unit. [sure]: the user confirmed that the aircraft is not armed. */
    fun setAirOutput(o: String, sure: Boolean = false) = changing {
        require(OUTPUTS.any { it.first == o }) { "unknown output" }; val old = airOutput() ?: throw IOException("the air unit does not answer")
        when (airLink()?.armed ?: Telemetry.armed(old != "SBUS")) { true -> throw IOException("the aircraft is armed"); null -> if (!sure) throw MaybeArmed(); false -> { } }
        ask(0xC1, "H30OUT=$o".toByteArray()); check(airOutput() == o) { "the air unit did not confirm the output" }
        Log.i(Local.TAG, "air unit: output $old -> $o")
    }
    /** Speeds of the two serial ports, in the order of the air unit's numbers 0 to 9. */
    val SPEEDS = listOf(4800, 9600, 38400, 57600, 115200, 128000, 230400, 256000, 460800, 921600)
    /** Sends a command and returns the data of its answer; null = no answer. Asked again a few times, so only for commands that may arrive twice. */
    private fun ask(cmd: Int, data: ByteArray, tries: Int = 4, ms: Int = 1200): ByteArray? = DatagramSocket().use { s ->
        val head = "fengyingdianzi:".toByteArray(); fun sum(b: ByteArray, n: Int) = (0 until n).fold(0) { a, i -> a xor b[i].toInt() }.toByte()
        val f = head + byteArrayOf(cmd.toByte(), data.size.toByte()) + data
        s.connect(InetAddress.getByName(AIR), AIR_PORT); s.soTimeout = ms
        for (i in 1..tries) try {
            s.send(DatagramPacket(f + sum(f, f.size), f.size + 1)); val p = DatagramPacket(ByteArray(512), 512)
            while (true) { s.receive(p); val d = p.data; val n = d[16].toInt() and 255
                if (p.length >= n + 18 && head.indices.all { d[it] == head[it] } && d[15] == cmd.toByte() && d[17 + n] == sum(d, 17 + n)) return d.copyOfRange(17, 17 + n) }
        } catch (e: IOException) { }
        null
    }
    /** Control link as the air unit receives it, with the H30NG air unit firmware 0.8 or later; else null. */
    private fun report(s: String) = ask(0xC1, s.toByteArray(), 2, 700)?.let { String(it, Charsets.US_ASCII) }
    fun airLink(): AirLink? { return AirLink.of(report("H30LINK?") ?: return null, report("H30STAT?") ?: return null) }
    /** The H30NG firmware refuses changes while armed; say so before asking. */
    private fun notArmed() { if (airLink()?.armed == true) throw IOException("the aircraft is armed") }
    fun resetAirCounters() { check(ask(0xC1, "H30STAT=0".toByteArray())?.contentEquals("OK".toByteArray()) == true) { "the air unit does not answer" } }
    /** The air unit sees the heartbeat of the flight controller itself; otherwise what the telemetry tells. null = can't be told. */
    fun airArmed(): Boolean? { airLink()?.armed?.let { return it }; val o = airOutput(); return if (Telemetry.armed(o != null && o != "SBUS") == true) true else null }
    fun airTemp(): Int? = RadioTemp.read(AIR_RADIO)
    /** What the air unit transmits with now, in dBm: it regulates this by itself up to its limit. Without the lock: a late answer must not hold up the controller's radio. */
    fun airTransmit(): Int? = try { Regex("\\^DRPR: ?([^\\n]*)").find(request("formDRPRMonitor", "DdtcType=1", 2500, AIR_RADIO) { false })
        ?.groupValues?.get(1)?.replace("\"", "")?.split(",")?.getOrNull(9)?.trim()?.toIntOrNull()?.takeIf { it in -60..40 } } catch (e: IOException) { null }
    /** "0.05 mW (-13 dBm)": far below 1 mW the rounded values of [mw] say nothing. */
    fun mwExact(dbm: Int): String { val m = Math.pow(10.0, dbm / 10.0)
        return (if (m >= 10) mw(dbm) else java.math.BigDecimal(m).round(java.math.MathContext(if (m < 1) 1 else 2)).stripTrailingZeros().toPlainString() + " mW") + " ($dbm dBm)" }
    /**
     * All air units have the same IP address. After connecting another one, Android kept the hardware address of the first for more than 4 minutes
     * (seen 2026-12-27). A request from the new air unit's radio corrects it at once; the controller's radio passes the command on, because it can reach it.
     */
    private fun introduce() { try {
        shell("/system/xbin/busybox wget -q -T 5 -O - --post-data \"FormShellcmd_Param_Shellcmd=/system/xbin/busybox%20arping%20-c%202%20-w%203%20-I%20br0%20192.168.144.100\" http://$AIR_RADIO/boafrm/formShellCmdProcess;echo END", 9000) { "END" in it }
        Log.i(Local.TAG, "air unit: its radio did not answer, address renewed") } catch (e: IOException) { Log.w(Local.TAG, "air unit: $e") } }
    fun airUnit(): AirInfo? {
        val v = ask(0xF1, "VERSION".toByteArray())?.let { String(it, Charsets.ISO_8859_1).filter { c -> c.isLetterOrDigit() || c in ".-_ " }.trim() } ?: return null
        val b = ask(0xB1, "UART".toByteArray())?.takeIf { it.size >= 2 && it.take(2).all { x -> x in SPEEDS.indices } }?.take(2)?.map { it.toInt() }.orEmpty()
        // the controller answers but the radio doesn't: Android may still use the address of the air unit that was connected before
        if (try { modem(AIR_RADIO) } catch (e: IOException) { null } == null) introduce()
        return AirInfo(v, try { quoted(at("AT^DGMR?", AIR_RADIO).substringAfter("DGMR", "")).orEmpty() } catch (e: IOException) { "" }, b, try { modem(AIR_RADIO) } catch (e: IOException) { null }, airOutput())
    }
    /** Active at once and kept. Both speeds go together, so the other one is read first. */
    fun setSpeed(port: Int, index: Int) = changing { notArmed()
        require(port in 0..1 && index in SPEEDS.indices) { "unknown speed" }
        val b = ask(0xB1, "UART".toByteArray())?.takeIf { it.size >= 2 && it.take(2).all { x -> x in SPEEDS.indices } }?.copyOf(2) ?: throw IOException("the air unit does not answer")
        b[port] = index.toByte(); ask(0xB2, b)
        check(ask(0xB1, "UART".toByteArray())?.copyOf(2)?.contentEquals(b) == true) { "the air unit did not confirm the new speed" }
        Log.i(Local.TAG, "air unit: serial $port ${SPEEDS[index]} baud")
    }
    /** First its controller, then its radio. */
    fun restartAirUnit() = changing { notArmed()
        ask(0xF1, "VERSION".toByteArray()) ?: throw IOException("the air unit does not answer")
        if (ask(0xD1, "0".toByteArray(), 1)?.contentEquals("NO".toByteArray()) == true) throw IOException("the air unit refused the restart"); Thread.sleep(2000)
        ask(0xF1, "VERSION".toByteArray(), 12) ?: throw IOException("its controller did not come back")
        ask(0xD1, "1".toByteArray(), 1); Log.i(Local.TAG, "air unit restarted"); Unit
    }

    object Pairing {
        enum class Step { NONE, PREPARE, WAIT_SET, NEW_KEY, CONNECT, DONE, FAILED }
        @Volatile var step = Step.NONE; private set
        @Volatile var message = ""; private set
        @Volatile private var cancel = false
        val running get() = step in listOf(Step.PREPARE, Step.WAIT_SET, Step.NEW_KEY, Step.CONNECT)
        /** Pairing broke off half way (app or controller stopped): the key from before is still here. */
        fun interrupted() = !running && prefs.contains("old_key")
        fun restoreOld() = changing { prefs.getString("old_key", null)?.let { k -> setKey(k); prefs.edit().remove("old_key").remove("new_key").commit() }; Unit }
        fun cancel() { cancel = true }
        fun reset() { if (!running) { step = Step.NONE; message = "" } }

        @Synchronized fun start() {
            if (running) return
            cancel = false; message = ""; step = Step.PREPARE
            Thread { synchronized(change) {
                try { run() } catch (e: Exception) { Log.w(Local.TAG, "pairing: $e"); message = e.message ?: e.toString(); step = Step.FAILED }
            } }.start()
        }

        private fun run() {
            // after an interrupted attempt the radio may still have the pairing key: then the key from before is the one that was saved
            val old = key().let { k -> if (k != PAIR_KEY) k else prefs.getString("old_key", null) ?: k }
            val new = java.security.SecureRandom().let { r -> (1..16).joinToString("") { "${r.nextInt(10)}" } }
            check(prefs.edit().putString("old_key", old).putString("new_key", new).commit()) { "the current pairing could not be saved" }
            var given = false                                                           // the air unit may have the new key from the first attempt on
            try {
                setKey(PAIR_KEY); step = Step.WAIT_SET
                while (!up()) { if (cancel) { back(old); return }; Thread.sleep(1500) }
                step = Step.NEW_KEY
                val f = ("fengyingdianzi:".toByteArray() + byteArrayOf(0xC2.toByte(), 0x10) + new.toByteArray()).let { it + it.fold(0) { a, b -> a xor b.toInt() }.toByte() }
                var ok = false
                while (!ok) {
                    if (cancel && !given) { back(old); return }
                    if (cancel) break
                    given = true; ok = tell(f)
                    // no answer and the link is gone: the air unit probably has the new key already
                    if (!ok && !cancel && !up()) { setKey(new); ok = link(40_000); if (!ok) setKey(PAIR_KEY) }
                }
                // no confirmation but cancelled: the answer may have been lost, so the new key is tried before anything else
                if (key() != new) setKey(new); step = Step.CONNECT
                val link = link(if (ok) 240_000 else 60_000)
                if (!link && !ok) { back(old); return }
                if (old != PAIR_KEY && name(old) == null) { var i = 1; while (units().any { it.name == "Previous pairing $i" }) i++; save("Previous pairing $i", old) }
                val n = freeName(); save(n, new); prefs.edit().remove("old_key").remove("new_key").commit()
                message = if (link) "$n is paired and connected." else "$n is paired, but not connected yet. Switch the air unit off and on."
                step = Step.DONE; Log.i(Local.TAG, "pairing done, link=$link")
            } catch (e: Exception) { if (!given) try { back(old) } catch (x: Exception) { }; throw e }
        }
        private fun link(ms: Long): Boolean { val end = SystemClock.elapsedRealtime() + ms
            while (SystemClock.elapsedRealtime() < end) { if (up()) return true; Thread.sleep(1500) }; return false }
        private fun up() = try { linked() } catch (e: IOException) { false }
        private fun back(old: String) { setKey(old); prefs.edit().remove("old_key").remove("new_key").commit(); message = "Pairing cancelled. The previous pairing is active again."; step = Step.FAILED }

        /** Sends the new key for up to 20 seconds; true when the air unit's controller answers OK. */
        private fun tell(f: ByteArray): Boolean = DatagramSocket().use { s ->
            s.connect(InetAddress.getByName(AIR), AIR_PORT); s.soTimeout = 1500
            val yes = byteArrayOf(0xC2.toByte(), 2, 'O'.toByte(), 'K'.toByte()); val end = SystemClock.elapsedRealtime() + 20_000
            while (SystemClock.elapsedRealtime() < end && !cancel) try {
                s.send(DatagramPacket(f, f.size)); val p = DatagramPacket(ByteArray(512), 512); s.receive(p)
                val d = p.data.copyOf(p.length); if ((0..d.size - 4).any { i -> yes.indices.all { d[i + it] == yes[it] } }) return true
            } catch (e: IOException) { Thread.sleep(200) }
            false
        }
    }
}
