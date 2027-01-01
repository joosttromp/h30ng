package org.h30ng.tool

import android.net.Uri
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.widget.LinearLayout
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipInputStream

/**
 * Modem firmware of the controller's built-in radio and of the air unit's (the same module), written from the radio's own running system: the
 * controller's over the internal Ethernet, the air unit's over USB, never over the radio link that the update itself interrupts. Only the two
 * modem partitions; the radio's kernel, system, calibration, pairing key and settings stay. No firmware comes with the app: it is taken from the
 * user's own file (a full copy of a radio's storage) or from the controller's own radio, and only the newest version the app knows is written.
 */
object RadioFw {
    /** Two files with their place in the radio's storage. */
    private class Part(val name: String, val dev: String, val offset: Long, val size: Int, val packaged: String, val table: String)
    private val PARTS = listOf(
        Part("modemarm", "mmcblk0p9", 0xd000L * 512, 0xd800 * 512, "modemarm.bin", "modemarm:d000:d800:200"),
        Part("modemdsp", "mmcblk0p10", 0x1a800L * 512, 0xc800 * 512, "modemdsp0.bin", "modemdsp:1a800:c800:200"))
    /** Known versions: length and SHA-256 of the real content. Behind it a partition can hold left-over bytes of an earlier version. */
    private class Known(val id: String, val length: List<Int>, val sum: List<String>)
    private val KNOWN = listOf(
        Known("R08_20230315", listOf(8245288, 6735639), listOf("34f74ba51aad8726a865b2c8e7525cbb588eaa961a0473f3d4de018bb0032466", "66cb6814ca1b52bf29163df75483adfce472e6ea1108a0d6f21ca875c8ce32e5")),
        Known("R11_20230809", listOf(8246784, 6589952), listOf("ceb48fb46c43c5e0a23803a470d11dc88a671168be15065a686bdeb127095738", "10f930eacec6baf1f023348fc3fe2772ebc24d786ee6ee18ce3991a5bf8de4cb")))
    class Image(val id: String, val files: List<File>, val zipped: Boolean)

    /** [host] as in [Wire]. */
    enum class Side(val host: String, val thing: String, val radio: String) { OWN(SkyRadio.HOST, "the controller", "the controller's radio"), AIR(Wire.USB, "the air unit", "the air unit") }
    @Volatile var side = Side.OWN; private set
    enum class Phase { IDLE, RUNNING, DONE, FAILED }
    @Volatile var phase = Phase.IDLE; private set
    @Volatile var message = ""; private set
    @Volatile var fraction = 0f; private set
    /** Something was written that could not be verified: the radio must not restart before a write succeeds. */
    fun unsafe(s: Side) = prefs.getBoolean("modem_unverified_$s", false)                      // kept when the app stops half way
    private fun unsafe(s: Side, v: Boolean) { prefs.edit().putBoolean("modem_unverified_$s", v).commit() }
    private val prefs get() = Local.ctx.getSharedPreferences("skyradio", 0)
    @Volatile var last: Image? = null; private set
    val busy get() = phase == Phase.RUNNING
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    var listener: (() -> Unit)? = null                                                        // main thread
    private fun set(p: Phase, m: String, f: Float = fraction) { phase = p; message = m; fraction = f; main.post { listener?.invoke() } }

    /** "SONCBB_V2.00.00_R11_20230809_uav_uav" -> "R11_20230809". */
    fun id(cgmr: String) = Regex("_(R\\d+_\\d{8})").find(cgmr)?.groupValues?.get(1)
    fun label(id: String?) = id?.let { Regex("(R\\d+)_(\\d{4})(\\d{2}).*").matchEntire(it)?.destructured?.let { (r, y, m) -> "$r ($y-$m)" } ?: it }

    private const val B = "/system/xbin/busybox"; private const val T = "/data/local/tmp/h30modem"
    private val store get() = File(Local.ctx.filesDir, "radio_modem")
    private fun hex(d: MessageDigest) = d.digest().joinToString("") { "%02x".format(it) }
    private fun sha(b: ByteArray, n: Int = b.size) = hex(MessageDigest.getInstance("SHA-256").apply { update(b, 0, n) })
    private fun fill(i: InputStream, b: ByteArray): Int { var n = 0; while (n < b.size) { val k = i.read(b, n, b.size - n); if (k < 0) break; n += k }; return n }
    private fun skip(i: InputStream, n: Long) { val b = ByteArray(65536); var left = n; while (left > 0) { val k = i.read(b, 0, minOf(left, b.size.toLong()).toInt()); if (k < 0) throw IOException("the file is too short"); left -= k } }

    // ---- where the firmware comes from ----
    /** A copy of mmcblk0 (also .gz) or Skydroid's update package (.zip). */
    fun fromFile(uri: Uri): Image {
        val found = arrayOfNulls<ByteArray>(2)
        BufferedInputStream(Local.ctx.contentResolver.openInputStream(uri) ?: throw IOException("the file cannot be opened"), 1 shl 16).use { s ->
            s.mark(4); val m = ByteArray(2); fill(s, m); s.reset()
            if (m[0] == 'P'.toByte() && m[1] == 'K'.toByte()) ZipInputStream(s).use { z ->
                while (true) { val e = z.nextEntry ?: break; val i = PARTS.indexOfFirst { it.packaged == e.name }; if (i < 0) continue
                    val b = ByteArray(PARTS[i].size + 1); val n = fill(z, b); if (n <= PARTS[i].size) found[i] = b.copyOf(n)
                    if (found.all { it != null }) break }
            } else {
                val r: InputStream = if (m[0] == 0x1f.toByte() && m[1] == 0x8b.toByte()) BufferedInputStream(GZIPInputStream(s, 1 shl 16), 1 shl 16) else s
                var at = 0L
                PARTS.forEachIndexed { i, p -> try { skip(r, p.offset - at); val b = ByteArray(KNOWN.maxOf { it.length[i] }); val n = fill(r, b); at = p.offset + n; if (n == b.size) found[i] = b } catch (e: IOException) { } }
            }
        }
        val a = found[0]; val d = found[1]
        if (a == null || d == null) throw IOException("This file contains no modem firmware. Select a full copy (mmcblk0) of the storage of a radio with ${label(LATEST)}.")
        val k = KNOWN.firstOrNull { k -> listOf(a, d).withIndex().all { (i, b) -> b.size >= k.length[i] && sha(b, k.length[i]) == k.sum[i] } }
            ?: throw IOException("The modem firmware in this file is not a version that H30NG knows, or it is damaged.")
        if (older(k.id)) throw IOException("This file contains ${label(k.id)}, an older version. Only ${label(LATEST)} is installed.")
        val dir = File(Local.ctx.cacheDir, "radio_modem").apply { deleteRecursively(); mkdirs() }
        return Image(k.id, listOf(a, d).mapIndexed { i, b -> File(dir, PARTS[i].name).apply { writeBytes(b.copyOf(k.length[i])) } }, false)
    }
    /** The version every radio gets. There is no way back to an older one : both sides must have the same, and the newest is the best. */
    val LATEST = KNOWN.last().id
    fun older(id: String?) = id != null && id.substringAfter('_') < LATEST.substringAfter('_')
    private fun saved(): Image? = store.listFiles()?.filter { File(it, "ok").exists() && it.name.substringBefore('-') == LATEST }?.maxByOrNull { File(it, "ok").lastModified() }
        ?.let { d -> Image(LATEST, PARTS.map { File(d, it.name + ".gz") }, true) }
    /** The newest version without a file: saved earlier, or (no files yet) still to be copied from the controller's own radio. [own] = the version there. */
    fun latest(own: String?): Image? = saved() ?: if (own == LATEST) Image(LATEST, emptyList(), true) else null

    // ---- writing ----
    fun start(img: Image, to: Side) {
        if (busy || SkyRadio.Pairing.running) return
        last = img; side = to; set(Phase.RUNNING, "Preparing…", 0f)
        Thread { SkyRadio.exclusive { work(img) } }.start()
    }
    private fun sh(c: String, ms: Int = 4000, host: String = side.host, done: (String) -> Boolean = { false }) = SkyRadio.shell(c, ms, host, done)
    private val SUM = Regex("(?m)^([0-9a-f]{64})\\b")
    /** SHA-256 of the first [n] bytes of a file or partition on the radio. */
    private fun sum(f: String, n: Long, host: String = side.host): String? { for (i in 1..3) { try { SUM.find(sh("$B head -c $n $f|$B sha256sum", 18_000, host) { SUM.containsMatchIn(it) })?.let { return it.groupValues[1] } } catch (e: IOException) { }; Thread.sleep(1000) }; return null }

    private fun work(wanted: Image) {
        val lock = Local.ctx.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "h30ng:radiofw")
        var wrote = false
        try {
            lock.acquire(900_000)
            val bat = Local.ctx.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            if (bat < 20) throw IOException("The battery is at $bat %. Charge it to at least 20 %")
            if (side == Side.AIR && !SkyRadio.isAirUnit(Wire.USB)) throw IOException("The device on the USB port is not an air unit")
            val table = sh("$B cat /proc/cmdline")
            if (PARTS.any { it.table !in table }) throw IOException("The storage of this radio has another layout. This type of radio is not supported")
            val from = SkyRadio.modem(side.host) ?: "unknown"
            if (!unsafe(side)) save(from, side)
            val img = if (wanted.files.isNotEmpty()) wanted else {
                if (SkyRadio.modem(SkyRadio.HOST) != LATEST) throw IOException("The controller's radio does not have ${label(LATEST)}")
                save(LATEST, Side.OWN); saved() ?: throw IOException("The firmware could not be copied from the controller's radio") }
            // copies with known content on the radio
            sh("$B rm -rf $T"); sh("$B mkdir -p $T")
            val want = PARTS.mapIndexed { i, p ->
                val data = img.files[i].let { f -> if (img.zipped) GZIPInputStream(f.inputStream(), 1 shl 16).use { it.readBytes() } else f.readBytes() }
                if (data.isEmpty() || data.size > p.size) throw IOException("The firmware file is damaged")
                val s = sha(data)
                send(data, "$T/${p.name}", 9411 + i, 0.35f + 0.1f * i, 0.1f)
                if (sum("$T/${p.name}", data.size.toLong()) != s) throw IOException("The firmware did not reach the radio intact")
                data.size.toLong() to s }
            // a script of its own: it goes on when the connection breaks, and the radio's web page stops other commands after 20 seconds
            val c = "$B cat $T/modemarm >/dev/block/${PARTS[0].dev}&&$B cat $T/modemdsp >/dev/block/${PARTS[1].dev};$B sync;echo 3 >/proc/sys/vm/drop_caches;echo written >$T/log"
            sh("echo '$c' >$T/w.sh"); if (sum("$T/w.sh", 4096) != sha((c + "\n").toByteArray())) throw IOException("The radio did not accept the update")
            var ok = false
            for (attempt in 1..2) {
                set(Phase.RUNNING, if (attempt == 1) "Writing…" else "Writing again…", 0.6f); Log.i(Local.TAG, "radio modem: $side: writing ${img.id}, before $from, attempt $attempt")
                sh("$B rm -f $T/log"); wrote = true; unsafe(side, true)
                sh("$B setsid sh -c '(sh $T/w.sh >$T/err 2>&1 &)' >/dev/null 2>&1")
                val end = SystemClock.elapsedRealtime() + 90_000
                while (SystemClock.elapsedRealtime() < end) { Thread.sleep(1500); if (try { "written" in sh("$B cat $T/log") } catch (e: IOException) { false }) break }
                set(Phase.RUNNING, "Verifying…", 0.75f)
                ok = PARTS.withIndex().all { (i, p) -> sum("/dev/block/${p.dev}", want[i].first) == want[i].second }
                if (ok) break
                Log.w(Local.TAG, "radio modem: not verified: ${try { sh("$B cat $T/err").take(200) } catch (e: IOException) { e.toString() }}")
            }
            if (!ok) throw IOException("The firmware could not be verified")
            unsafe(side, false); Log.i(Local.TAG, "radio modem: written and verified")
            set(Phase.RUNNING, "Restarting ${side.radio}…", 0.85f)
            try { sh("$B rm -rf $T"); sh("$B sync;$B reboot -f") } catch (e: IOException) { }
            if (side == Side.OWN) SkyRadio.guard(15_000) else UsbAdb.close(); Thread.sleep(20_000)
            val end = SystemClock.elapsedRealtime() + 150_000; var now: String? = null
            while (now == null && SystemClock.elapsedRealtime() < end) { Thread.sleep(2000); fraction = minOf(0.98f, fraction + 0.01f); set(Phase.RUNNING, message, fraction); now = try { SkyRadio.modem(side.host) } catch (e: Exception) { null } }
            if (now == null) throw IOException("The firmware was written and verified, but ${side.radio} does not answer yet. Switch " + (if (side == Side.OWN) "the internal radio" else "it") + " off and on")
            if (now != img.id) throw IOException("${side.radio.replaceFirstChar { it.uppercase() }} reports ${label(now)} instead of ${label(img.id)}")
            // frequency ranges and data channels: when this does not succeed, "Sync radio settings" on the Link page offers it
            try { SkyRadio.afterUpdate { set(Phase.RUNNING, it, 0.95f) } } catch (e: Exception) { Log.w(Local.TAG, "radio modem: settings: $e") }
            set(Phase.DONE, "${label(now)} is installed on ${side.radio}.", 1f); Log.i(Local.TAG, "radio modem: $now runs")
        } catch (e: Exception) {
            Log.e(Local.TAG, "radio modem", e)
            if (!wrote) try { sh("$B rm -rf $T") } catch (x: Exception) { }
            set(Phase.FAILED, (e.message ?: e.toString()).trimEnd('.') + if (!wrote) ". Nothing was changed." else ".")
        } finally { if (lock.isHeld) lock.release() }
    }

    private fun socket(port: Int, host: String = side.host): Wire { var n = 0
        while (true) try { return Wire.open(host, port, 15_000) } catch (e: IOException) { if (++n > 5) throw IOException("The radio does not accept the connection"); Thread.sleep(700) } }
    /** Both partitions as they are now, once per version. */
    private fun save(id: String, of: Side) { val host = of.host
        set(Phase.RUNNING, if (of == side) "Saving the current firmware…" else "Copying the firmware of the controller's radio…", 0.02f)
        val sums = PARTS.map { sum("/dev/block/${it.dev}", it.size.toLong(), host) ?: throw IOException("The current firmware could not be read") }
        val dir = File(store, "$id-${sums[0].take(8)}${sums[1].take(8)}"); if (File(dir, "ok").exists()) return
        dir.deleteRecursively(); dir.mkdirs()
        PARTS.forEachIndexed { i, p ->
            sh("$B setsid sh -c '$B cat /dev/block/${p.dev}|$B nc -l -p ${9401 + i}' >/dev/null 2>&1 &", host = host); Thread.sleep(700)
            val d = MessageDigest.getInstance("SHA-256"); var n = 0L; val f = File(dir, p.name + ".gz")
            socket(9401 + i, host).use { s -> GZIPOutputStream(f.outputStream(), 1 shl 16).use { o -> val b = ByteArray(65536); val inp = s.input
                while (n < p.size) { val k = inp.read(b); if (k < 0) break; o.write(b, 0, k); d.update(b, 0, k); n += k; if (n % (1 shl 20) < k) set(Phase.RUNNING, message, 0.05f + 0.15f * i + 0.15f * n / p.size) } } }
            if (n != p.size.toLong() || hex(d) != sums[i]) { dir.deleteRecursively(); throw IOException("The current firmware could not be saved") } }
        File(dir, "ok").writeText(sums.joinToString("\n")); Log.i(Local.TAG, "radio modem: $id saved")
    }
    private fun send(data: ByteArray, to: String, port: Int, from: Float, part: Float) {
        // its input stays open, otherwise nc on the radio stops early and the file is cut off
        sh("$B setsid sh -c '$B sleep 60|$B nc -l -p $port >$to' >/dev/null 2>&1 &"); Thread.sleep(700)
        socket(port).use { s -> val o = s.output; var n = 0
            while (n < data.size) { val k = minOf(65536, data.size - n); o.write(data, n, k); n += k; if (n % (1 shl 20) < k) set(Phase.RUNNING, "Copying to the radio…", from + part * n / data.size) }
            o.flush(); s.finish(); try { while (s.input.read() >= 0) { } } catch (e: IOException) { } }
    }
}

/** Card "Radio firmware" on the page of the internal radio. */
class RadioFwCard(private val act: MainActivity) {
    private val p = Theme.p
    val view = Ui.card(act)
    private val warn = Ui.text(act, "Different modem versions reduce the uplink speed. Use the same version on both sides.", 14f, 400, p.warnFg)

    /** One radio: version, buttons, progress. */
    private inner class Row(val side: RadioFw.Side, name: String) {
        val value: android.widget.TextView; var now: String? = null; var ready = false; private var asked = 0L; private var asking = false; private var local = ""; private var bad = false
        private val file = Ui.button(act, "Update from file…") { act.pickFile("*/*") { u -> note("Reading the file…", false); bg { val i = RadioFw.fromFile(u); act.runOnUiThread { note("", false); ask(i) } } } }
        private val newest = Ui.button(act, "Update to ${RadioFw.label(RadioFw.LATEST)}…", primary = true) { bg { RadioFw.latest(controller)?.let { act.runOnUiThread { ask(it) } } } }
        private val retry = Ui.button(act, "Try again") { RadioFw.last?.let { RadioFw.start(it, side) } }
        private val bar = InstallProgress.Bar(act); private val text = Ui.text(act, "", 14f, 400, p.muted)
        init {
            view.addView(Ui.kvRow(act, name, "–", last = true).also { value = it.findViewWithTag("value") })
            if (side == RadioFw.Side.AIR) view.addView(text)
            view.addView(Ui.hbox(act, 10).apply { addView(newest); addView(file); addView(retry) }); view.addView(bar, LinearLayout.LayoutParams(Ui.MATCH, Ui.dp(act, 10)))
            if (side == RadioFw.Side.OWN) view.addView(text)
            else view.addView(Ui.text(act, "Updating the air unit requires a USB-A to USB-C cable between this controller (USB-A) and the air unit (USB-C). It is not updated over the radio link.", 14f, 400, p.muted))
        }
        /** Asks the radio itself for its version, once per connection. */
        fun update(on: Boolean) { ready = on; val t = SystemClock.elapsedRealtime()
            if (!on) { now = null; asked = 0 } else if (now == null && !asking && !RadioFw.busy && t - asked > 5000) { asking = true; asked = t
                Thread { val m = try { SkyRadio.modem(side.host) } catch (e: Exception) { Log.i(Local.TAG, "radio modem $side: $e"); null }; act.runOnUiThread { asking = false; now = m; show() } }.start() } }
        private fun note(s: String, b: Boolean) { local = s; bad = b; show() }
        private fun bg(f: () -> Unit) = Thread { try { f() } catch (e: Exception) { Log.w(Local.TAG, "radio modem: $e"); act.runOnUiThread { note(e.message ?: e.toString(), true) } } }.start()
        fun draw(version: String?, without: String) {
            val mine = RadioFw.side == side; val ph = if (mine) RadioFw.phase else RadioFw.Phase.IDLE; if (RadioFw.busy) { if (mine) { now = null; asked = 0 }; local = "" }
            value.text = RadioFw.label(version) ?: "–"; val can = ready && !RadioFw.busy
            for (b in listOf(file, newest, retry)) { b.isEnabled = can; b.alpha = if (can) 1f else 0.4f }
            file.visibility = if (mine && RadioFw.busy) View.GONE else View.VISIBLE; newest.visibility = if (can && RadioFw.older(now) && RadioFw.latest(controller) != null) View.VISIBLE else View.GONE
            retry.visibility = if (ph == RadioFw.Phase.FAILED && RadioFw.unsafe(side)) View.VISIBLE else View.GONE
            bar.visibility = if (mine && RadioFw.busy) View.VISIBLE else View.GONE; bar.fraction = RadioFw.fraction; bar.invalidate()
            text.setTextColor(if (bad && local.isNotEmpty() || local.isEmpty() && ph == RadioFw.Phase.FAILED) p.warnFg else p.muted)
            val keep = " Do not switch off ${side.thing}" + if (side == RadioFw.Side.AIR) " or disconnect the cable." else "."
            text.text = if (local.isNotEmpty()) local else when (ph) {
                RadioFw.Phase.IDLE -> if (!ready) without else if (side == RadioFw.Side.AIR) "Air unit connected over USB." else ""
                RadioFw.Phase.RUNNING -> RadioFw.message + keep
                RadioFw.Phase.DONE -> RadioFw.message
                RadioFw.Phase.FAILED -> RadioFw.message + if (RadioFw.unsafe(side)) "$keep Tap Try again." else "" }
            text.visibility = if (text.text.isEmpty()) View.GONE else View.VISIBLE
        }
        private fun ask(i: RadioFw.Image) = Confirm.ask(act, "Write modem firmware ${RadioFw.label(i.id)} to ${side.radio}?\n\n" + (if (i.id == now) "This version is already installed. " else "Installed now: ${RadioFw.label(now) ?: "unknown"}. ") +
            "The installed version is saved first. This takes about 2 minutes. The control link, video and telemetry are interrupted. Not in flight. Do not switch off ${side.thing}" + (if (side == RadioFw.Side.AIR) " or disconnect the cable" else "") +
            ".\n\nThe controller and the air unit should have the same version.", "Write firmware") { RadioFw.start(i, side) }
    }
    private val controller: String? get() = own.now
    private val own: Row; private val air: Row; private var linked: String? = null
    init {
        view.addView(Ui.h2(act, "Radio firmware")); own = Row(RadioFw.Side.OWN, "Controller modem"); air = Row(RadioFw.Side.AIR, "Air unit modem"); view.addView(warn)
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { RadioFw.listener = { show() }; show() }
            override fun onViewDetachedFromWindow(v: View) { RadioFw.listener = null } })
    }
    /** From the page: does the radio answer, and what the air unit reported over the link. */
    fun update(s: SkyRadio.State?, airModem: String?) { linked = airModem; own.update(s != null); air.update(UsbAdb.present()); show() }
    private fun show() {
        val a = air.now ?: linked
        own.draw(own.now, "The internal radio does not answer."); air.draw(a, "Air unit not connected over USB.")
        warn.visibility = if (own.now != null && a != null && own.now != a) View.VISIBLE else View.GONE
    }
}
