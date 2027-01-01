package org.h30ng.root

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.OutputStreamWriter

/**
 * SKY MCU link for h30ngd, through the native helper h30ng_mcu (native/h30ng_mcu.c): the helper owns /dev/ttyMSM1
 * (57600 8N1 raw) and accepts only the READ-ONLY allow-list: b1 channels, a9 stick mode, b4 serial no.,
 * a1 version (reply a0), a2 channel map (reply e2), b8 trainer-mode read; payload always 52 01.
 * One write: e3 channel map (validated in the helper and here; backed up + read back by writeMap).
 * (The JVM could not put the tty into raw mode reliably via toybox stty: XON/XOFF then swallowed 0x11/0x13.)
 * Every command except b1 makes the MCU beep, so only b1 is polled; the rest is read on request and cached.
 */
object Mcu {
    val INPUTS = mapOf(1 to "X1", 2 to "Y1", 3 to "X2", 4 to "Y2", 5 to "X3", 6 to "Y3", 7 to "Mode", 8 to "H",
        9 to "SW1", 10 to "SW2", 11 to "SW3", 12 to "SW4", 13 to "AUX1", 14 to "AUX2", 15 to "X4", 16 to "Y4",
        17 to "L1", 18 to "L2", 19 to "L3", 20 to "R1", 21 to "R2", 22 to "R3")

    private var proc: Process? = null
    private var toHelper: OutputStreamWriter? = null
    private var fromHelper: BufferedReader? = null
    @Volatile var info: JSONObject? = null; private set

    /** Where the helper may live; the first executable copy is used. The app (system uid) sets its own files dir first;
     *  h30ngd uses service.sh's synced copy, then the module's bin/ (Magisk may install it 0644). */
    @Volatile var helperCandidates = listOf("/data/adb/h30ng/h30ng_mcu", "/data/adb/modules/h30ng/bin/h30ng_mcu")
    /** Log sink: h30ngd's log file by default, logcat in the app. */
    @Volatile var logger: (String) -> Unit = { Main.log(it) }
    /** True while the gamepad bridge owns the port. h30ngd scans /proc; the app knows its own bridge (no scan per poll). */
    @Volatile var gamepadBusy: () -> Boolean = { pidof("h30_gamepadd") != null }

    private fun helperPath(): String? = helperCandidates.firstOrNull { File(it).canExecute() }

    /** pid of a running process with this executable name (reads /proc; works as root and as the system uid). */
    fun pidof(name: String): Int? = File("/proc").listFiles()?.firstNotNullOfOrNull { d ->
        val pid = d.name.toIntOrNull() ?: return@firstNotNullOfOrNull null
        val cmd = try { File(d, "cmdline").readBytes() } catch (e: Exception) { return@firstNotNullOfOrNull null }
        val exe = String(cmd.takeWhile { it != 0.toByte() }.toByteArray())
        if (exe.substringAfterLast('/') == name) pid else null
    }

    private fun start() {
        if (proc?.isAlive == true) return
        val path = helperPath() ?: throw IllegalStateException("h30ng_mcu helper missing or not executable (reinstall the H30NG module)")
        val p = ProcessBuilder(path, "serve").start()
        proc = p; toHelper = OutputStreamWriter(p.outputStream); fromHelper = p.inputStream.bufferedReader()
        logger("mcu helper started")
    }

    /** Stop the helper and free the port (e.g. before the gamepad bridge starts). */
    @Synchronized fun close() {
        try { toHelper?.close() } catch (e: Exception) { }
        proc?.let { if (!it.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) it.destroy() }
        proc = null; toHelper = null; fromHelper = null
    }

    /** While the firmware is written nobody else may use the port. */
    @Volatile private var flashing = false
    @Synchronized fun setFlashing(on: Boolean) { flashing = on; if (on) { close(); info = null } }

    /** Live settings of H30NG's firmware, null with Skydroid's. */
    @Synchronized fun settingsBody(): ByteArray? = ngReadRaw()?.second
    /** Before new firmware is written: the settings go to a backup file. Returns H30NG's settings, or null (Skydroid's firmware or no answer). */
    @Synchronized fun beforeFlash(): ByteArray? {
        val dir = backupDir ?: return null
        // firmware up to 0.13 could run on Skydroid's channels without ever saving them; newer firmware wouldn't find them again
        ngReadRaw()?.let { (inf, _) -> if (inf.getOrNull(2)?.toInt() != 0) logger("mcu settings saved before the update: ${request(0xd3, 1500)?.let { String(it, Charsets.US_ASCII) }}") }
        settingsBody()?.let { b ->
            dir.mkdirs(); File(dir, "cfg_%d.hex".format(System.currentTimeMillis())).writeText(hex(b) + "\n"); pruneCfgBackups(dir)
            return b
        }
        val m = readMapRaw() ?: return null
        val name = "Skydroid, before H30NG"
        if (backupFiles(dir).none { backupName(it) == name && it.readLines().first().trim() == hex(m) }) backupMap(dir, m).appendText("name=$name\n")
        return null
    }

    /** One allow-listed request (or the validated e3 map write with [payload]); returns the reply payload or null. */
    @Synchronized fun request(cmd: Int, timeoutMs: Int = 250, payload: ByteArray? = null): ByteArray? {
        if (flashing) throw IllegalStateException("the stick firmware is being updated")
        if (gamepadBusy()) throw IllegalStateException("the stick controller is in use by gamepad mode")
        start()
        toHelper!!.write(if (payload == null) "%02x %d\n".format(cmd, timeoutMs) else "%02x %d %s\n".format(cmd, timeoutMs, hex(payload)))
        toHelper!!.flush()
        val line = fromHelper!!.readLine() ?: run { close(); throw IllegalStateException("mcu helper stopped") }
        return when {
            line.startsWith("OK ") -> unhex(line.substring(3).trim())
            line == "NOREPLY" -> null
            line == "DENIED" -> throw IllegalStateException("the helper refused this request")
            else -> throw IllegalStateException("mcu helper: $line")
        }
    }

    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    // ---- two-way CRSF on the jack (H30NG firmware >= 0.9): frames for the Lua script host ----
    /** True when the cached info says H30NG firmware >= 0.9 (c0..c2 exist). Never send c0..c2 to other firmware. */
    fun crsfCapable(i: JSONObject? = info): Boolean =
        i?.optBoolean("h30ng_firmware") == true && (i.optInt("fw_major") > 0 || i.optInt("fw_minor") >= 9)

    /** c0: queue one CRSF frame for the module. False when the MCU queue is full or the output is not the jack. */
    fun crsfPush(frame: ByteArray): Boolean {
        val r = request(0xc0, 200, frame) ?: return false
        return r.size >= 2 && r[0] == 'O'.code.toByte() && r[1] == 'K'.code.toByte()
    }

    /** c1: frames from the module. Returns (frames, frames still queued) or null without a reply. */
    fun crsfPop(): Pair<List<ByteArray>, Int>? {
        val r = request(0xc1, 300) ?: return null
        if (r.size < 2) return null
        val out = ArrayList<ByteArray>()
        var i = 2
        while (i + 2 <= r.size) {
            val n = (r[i + 1].toInt() and 255) + 2
            if (n < 4 || i + n > r.size) break
            out.add(r.copyOfRange(i, i + n)); i += n
        }
        return out to (r[0].toInt() and 255)
    }

    /** c2: link status: output, link stats frame (null if none), age in 10 ms, counters. */
    fun crsfStatus(): JSONObject? {
        val r = request(0xc2, 300) ?: return null
        if (r.size < 13) return null
        fun u16(o: Int) = ((r[o].toInt() and 255) shl 8) or (r[o + 1].toInt() and 255)
        val o = JSONObject().put("output", r[1].toInt()).put("age", r[2].toInt() and 255)
            .put("rx_ok", u16(3)).put("rx_bad", u16(5)).put("rx_lost", u16(7)).put("lua_sent", u16(9)).put("tx_drops", r[11].toInt() and 255)
        val ln = r[12].toInt() and 255
        if (ln > 0 && 13 + ln <= r.size) o.put("link", hex(r.copyOfRange(13, 13 + ln)))
        val k = 13 + ln
        if (k < r.size) { val m = r[k].toInt() and 255; if (m > 0 && k + 1 + m <= r.size) o.put("mlrs_stats", hex(r.copyOfRange(k + 1, k + 1 + m))) }
        return o
    }

    // ---- telemetry store (H30NG firmware >= 0.11) ----
    fun telemCapable(i: JSONObject? = info): Boolean =
        i?.optBoolean("h30ng_firmware") == true && (i.optInt("fw_major") > 0 || i.optInt("fw_minor") >= 11)

    class TelemFrame(val ageMs: Int, val count: Int, val frame: ByteArray)
    class TelemReply(val output: Int, val seq: Long, val more: Boolean, val frames: List<TelemFrame>)

    /** c3: telemetry frames newer than [since] (null = everything stored). Pass the returned seq next time. */
    fun telemetry(since: Long?): TelemReply? {
        val r = request(0xc3, 300, since?.let { s -> ByteArray(4) { (s shr (8 * it)).toByte() } }) ?: return null
        if (r.size < 8) return null
        fun u8(o: Int) = r[o].toInt() and 255
        val out = ArrayList<TelemFrame>()
        var i = 8
        while (i + 4 <= r.size) {
            val n = u8(i + 3) + 2
            if (i + 2 + n > r.size) break
            out.add(TelemFrame(u8(i) * 20, u8(i + 1), r.copyOfRange(i + 2, i + 2 + n))); i += 2 + n
        }
        return TelemReply(u8(1), (0..3).sumOf { u8(2 + it).toLong() shl (8 * it) }, r[6].toInt() != 0, out)
    }

    /** b1: 16 channels in µs (no beep). */
    fun channels(): JSONObject {
        val p = request(0xb1) ?: return JSONObject().put("ok", false).put("error", "no reply from the stick controller")
        if (p.size < 32) return JSONObject().put("ok", false).put("error", "short reply")
        val a = JSONArray()
        for (i in 0 until 16) a.put(((p[2 * i].toInt() and 255) shl 8) or (p[2 * i + 1].toInt() and 255))
        return JSONObject().put("ok", true).put("ch", a)
    }

    /** Version, serial, stick mode, channel map, trainer mode (each beeps once). Cached until the next explicit read. */
    fun readInfo(): JSONObject {
        val o = JSONObject().put("ok", true)
        request(0xa1, 500)?.let { p ->
            if (p.size >= 2) {
                // stock: [major, minor, "H30B"]; H30NG firmware: [major, minor, "H30B", 0, "H30NG"]
                val parts = String(p, 2, p.size - 2, Charsets.US_ASCII).split('\u0000').map { it.trim() }
                val ng = parts.size > 1 && parts[1] == "H30NG"
                o.put("version", if (ng) "H30NG firmware %d.%d".format(p[0].toInt(), p[1].toInt())
                                 else "%s %d.%d".format(parts[0], p[0].toInt(), p[1].toInt()))
                o.put("h30ng_firmware", ng)
                if (ng) o.put("fw_major", p[0].toInt()).put("fw_minor", p[1].toInt())
            }
        }
        request(0xb4, 500)?.let { o.put("serial_raw", hex(it)); o.put("serial", serialText(it)) }
        if (o.optBoolean("h30ng_firmware")) {
            // H30NG firmware: no a2/a9; settings record (d0/d1), stick mode derived from CH1-4
            ngReadRaw()?.let { (inf, body) -> val j = ngJson(body); o.put("ng", j).put("ng_info", ngInfoJson(inf)).put("stick_mode", ngStickMode(j)) }
        } else {
            request(0xa9, 500)?.let { o.put("stick_mode_raw", hex(it)); o.put("stick_mode", stickMode(it)) }
            request(0xa2, 500)?.let { p -> if (p.size >= 80) o.put("map", mapJson(p)) }
        }
        request(0xb8, 500)?.let { p ->
            if (p.isNotEmpty()) o.put("trainer_mode", when (p[0].toInt().toChar()) { 'P' -> "PPM"; 'M' -> "Serial input (M)"; 'S' -> "Serial out (S)"; 'C' -> "CRSF out"; else -> "unknown" })
                .put("trainer_raw", hex(p))
        }
        if (!o.has("version") && !o.has("map") && !o.has("ng")) return JSONObject().put("ok", false).put("error", "no reply from the stick controller")
        o.put("read_at", System.currentTimeMillis())
        info = o
        return o
    }

    /** e2 payload (16 x [input, min/10, centre/10, max/10, flag 0 = reversed]) -> JSON rows. */
    fun mapJson(p: ByteArray): JSONArray {
        val m = JSONArray()
        for (i in 0 until 16) {
            val r = p.copyOfRange(i * 5, i * 5 + 5).map { it.toInt() and 255 }
            m.put(JSONObject().put("ch", i + 1).put("input", r[0]).put("name", if (r[0] == 0) "off" else INPUTS[r[0]] ?: "?${r[0]}")
                .put("min", r[1] * 10).put("centre", r[2] * 10).put("max", r[3] * 10).put("reversed", r[4] == 0))
        }
        return m
    }

    /** JSON rows -> e3 payload; null if a value is out of what the stock format can hold (900..2100 in 10 us steps). */
    fun mapBytes(m: JSONArray): ByteArray? {
        if (m.length() != 16) return null
        val out = ByteArray(80)
        for (i in 0 until 16) {
            val r = m.getJSONObject(i)
            val inp = r.getInt("input"); val mn = r.getInt("min"); val c = r.optInt("centre", 1500); val mx = r.getInt("max")
            if (inp !in 0..22 || mn % 10 != 0 || mx % 10 != 0 || c % 10 != 0) return null
            if (mn < 900 || mx > 2100 || !(mn < c && c < mx)) return null
            byteArrayOf(inp.toByte(), (mn / 10).toByte(), (c / 10).toByte(), (mx / 10).toByte(), if (r.optBoolean("reversed")) 0 else 1)
                .copyInto(out, i * 5)
        }
        return out
    }

    /** Where map backups go (one file per write, never overwritten). Set by the app. */
    @Volatile var backupDir: File? = null

    /** Channel map only (one beep). Raw bytes, retried a few times. */
    private fun readMapRaw(): ByteArray? {
        repeat(3) { request(0xa2, 600)?.let { if (it.size >= 80) return it.copyOf(80) } }
        return null
    }

    /** Read the channel map alone. */
    fun readMap(): JSONObject {
        val p = readMapRaw() ?: return JSONObject().put("ok", false).put("error", "no reply from the stick controller")
        info?.put("map", mapJson(p))
        return JSONObject().put("ok", true).put("map", mapJson(p))
    }

    /** Write the channel map: read the current map and back it up to a file, write (e3), read back and compare. */
    @Synchronized fun writeMap(m: JSONArray): JSONObject {
        val new = mapBytes(m) ?: return JSONObject().put("ok", false).put("error", "a value is outside 900–2100 µs / 10 µs steps")
        val cur = readMapRaw() ?: return JSONObject().put("ok", false).put("error", "could not read the current map (nothing written)")
        if (cur.contentEquals(new)) return JSONObject().put("ok", true).put("unchanged", true).put("map", mapJson(cur))
        val dir = backupDir ?: return JSONObject().put("ok", false).put("error", "no backup folder (nothing written)")
        val bf = try { backupMap(dir, cur) } catch (e: Exception) { return JSONObject().put("ok", false).put("error", "backup failed: ${e.message} (nothing written)") }
        val ack = request(0xe3, 1500, new)
        logger("mcu map write: ack=${ack?.let { String(it, Charsets.US_ASCII) }} backup=${bf.name}")
        Thread.sleep(300)
        val back = readMapRaw()
        val ok = back != null && back.contentEquals(new)
        pruneBackups(dir)
        back?.let { info?.put("map", mapJson(it)) }
        return JSONObject().put("ok", ok).put("backup", bf.path)
            .put("ack", ack?.let { String(it, Charsets.US_ASCII).trim { c -> c < ' ' } } ?: "none")
            .apply { if (!ok) put("error", if (back == null) "written, but verification failed" else "verification failed: data differs") }
            .apply { back?.let { put("map", mapJson(it)) } }
    }

    // ---- map backups: /data/system/h30ng/mcu/map_<ms>.hex, line 1 = 80 bytes hex, optional line "name=<text>".
    // A backup with a name is kept; of the unnamed (automatic) ones only the newest KEEP_AUTO stay.
    // "Factory" is not a file: the built-in H30NG default map (FACTORY_MAP), offered on every unit.
    /** H30NG default: an original AETR map with 1000–2000 everywhere and CH2 (Y2, pitch) reversed:
     *  X2 Y2(rev) Y1 X1 SW1 SW2 L1 L2 R1 H AUX1 AUX2 X3 Y3 X4 Y4. */
    private const val FACTORY_MAP = "036496c801046496c800026496c801016496c801096496c8010a6496c801116496c801126496c801146496c801086496c8010d6496c8010e6496c801056496c801066496c8010f6496c801106496c801"
    /** Same map for the H30NG controller firmware (0.4+): it reads the right stick's up/down the right way round, so nothing is reversed. */
    private const val FACTORY_MAP_NG = "036496c801046496c801026496c801016496c801096496c8010a6496c801116496c801126496c801146496c801086496c8010d6496c8010e6496c801056496c801066496c8010f6496c801106496c801"
    const val KEEP_AUTO = 2
    private val BACKUP_RE = Regex("map_(\\d+)\\.hex")

    private fun backupFiles(dir: File) = (dir.listFiles { f -> f.name.matches(BACKUP_RE) } ?: emptyArray()).sortedByDescending { BACKUP_RE.matchEntire(it.name)!!.groupValues[1].toLong() }
    private fun backupName(f: File) = f.readLines().drop(1).firstOrNull { it.startsWith("name=") }?.removePrefix("name=")?.takeIf { it.isNotBlank() }

    /** 0.3.1–0.3.3 marked the unit's first backup ("Factory" / "Original (this unit)"); no longer used: remove it once. */
    private fun dropOriginal(dir: File) {
        val marker = File(dir, ".factory")
        if (!marker.exists()) return
        val o = File(dir, marker.readText().trim())
        if (o.isFile && backupName(o) in setOf("Factory", "Original (this unit)")) { logger("mcu map: removed ${o.name} (${backupName(o)})"); o.delete() }
        marker.delete()
    }

    /** The built-in Skydroid default map. */
    fun factoryMap(): JSONArray = mapJson(unhex(if (isNgFirmware()) FACTORY_MAP_NG else FACTORY_MAP))

    /** True when the stick controller runs H30NG firmware (a0 reply carries "H30B" 0 "H30NG"). */
    fun isNgFirmware(): Boolean {
        val p = request(0xa1, 500) ?: return false
        val parts = String(p, 2, p.size - 2, Charsets.US_ASCII).split('\u0000')
        return parts.size > 1 && parts[1].trim() == "H30NG"
    }

    private fun backupMap(dir: File, cur: ByteArray): File {
        dir.mkdirs()
        dropOriginal(dir)
        val bf = File(dir, "map_%d.hex".format(System.currentTimeMillis()))
        bf.writeText(hex(cur) + "\n")
        if (bf.readLines().first().trim() != hex(cur)) throw IllegalStateException("verification of the backup file failed")
        return bf
    }

    private fun pruneBackups(dir: File) {
        backupFiles(dir).filter { backupName(it) == null }.drop(KEEP_AUTO).forEach { logger("mcu map backup pruned: ${it.name}"); it.delete() }
    }

    /** Backups, newest first. */
    fun mapBackups(): JSONArray = JSONArray().apply {
        val dir = backupDir ?: return@apply
        if (dir.isDirectory) dropOriginal(dir)
        for (f in backupFiles(dir)) {
            val p = try { unhex(f.readLines().first().trim()) } catch (e: Exception) { ByteArray(0) }
            put(JSONObject().put("file", f.name).put("time", BACKUP_RE.matchEntire(f.name)!!.groupValues[1].toLong())
                .put("name", backupName(f) ?: "").put("map", if (p.size == 80) mapJson(p) else JSONArray()))
        }
    }

    private fun backupFile(name: String): File? {
        val dir = backupDir ?: return null
        val f = File(dir, name)
        return if ((name.matches(BACKUP_RE) || name.matches(CFG_RE)) && f.isFile) f else null
    }

    /** Give a backup a name (kept for good) or clear it (empty: becomes automatic again, may be pruned at the next save). */
    fun renameBackup(name: String, newName: String): JSONObject {
        val f = backupFile(name) ?: return JSONObject().put("ok", false).put("error", "no such backup")
        val clean = newName.replace(Regex("[\\r\\n]"), " ").trim().take(60)
        f.writeText(f.readLines().first().trim() + (if (clean.isNotEmpty()) "\nname=$clean" else "") + "\n")
        return JSONObject().put("ok", true)
    }

    fun deleteBackup(name: String): JSONObject {
        val f = backupFile(name) ?: return JSONObject().put("ok", false).put("error", "no such backup")
        return JSONObject().put("ok", f.delete())
    }

    /** Write a backup file back (goes through writeMap, so it makes its own backup first). */
    fun restoreMap(name: String): JSONObject {
        if (name == "factory") return writeMap(factoryMap())
        val f = backupFile(name) ?: return JSONObject().put("ok", false).put("error", "no such backup")
        val p = unhex(f.readLines().first().trim())
        if (p.size != 80) return JSONObject().put("ok", false).put("error", "backup file corrupted")
        return writeMap(mapJson(p))
    }

    // ---- H30NG firmware settings record (d0 info, d1 read, d2 set live, d3 save, d4 back to saved) ----
    // Body (192 bytes, little-endian): 16 x [input, flags (bit0 reverse), min, max, unassigned (u16 us)],
    // latching mask, multi-position members mask, beep (1 switches, 2 buttons), volume 1..3, calibration hi[10] mid[10] lo[10].
    // Firmware 0.8 (record format 2, 200 bytes): + output (0 jack CRSF, 1 built-in Skydroid radio) + 7 reserved (0).
    // Firmware 0.15: byte 193 = jack baud rate (0 400k, 1 921k, 2 1.87M); older firmware refuses anything but 0.
    const val NG_BODY = 200
    const val NG_BODY_V1 = 192
    /** Body length the connected firmware uses (from d0); 192 on firmware 0.7. */
    @Volatile private var ngLen = NG_BODY
    const val US_MIN = 885
    const val US_MAX = 2115
    val BUTTONS = listOf("L1", "L2", "R1", "R2", "RTH")
    private val CFG_RE = Regex("cfg_(\\d+)\\.hex")
    private val NG_FACTORY_INPUTS = intArrayOf(3, 4, 2, 1, 9, 10, 17, 18, 20, 8, 13, 14, 5, 6, 15, 16)

    private fun u16(b: ByteArray, o: Int) = (b[o].toInt() and 255) or ((b[o + 1].toInt() and 255) shl 8)
    private fun put16(b: ByteArray, o: Int, v: Int) { b[o] = v.toByte(); b[o + 1] = (v shr 8).toByte() }
    private fun bits(m: Int) = JSONArray().apply { for (i in 0 until 5) put(m and (1 shl i) != 0) }
    private fun mask(a: JSONArray) = (0 until 5).sumOf { if (a.getBoolean(it)) 1 shl it else 0 }

    fun ngJson(b: ByteArray): JSONObject {
        val ch = JSONArray()
        for (i in 0 until 16) {
            val o = 8 * i
            ch.put(JSONObject().put("ch", i + 1).put("input", b[o].toInt() and 255).put("reversed", b[o + 1].toInt() and 1 != 0)
                .put("min", u16(b, o + 2)).put("max", u16(b, o + 4)).put("unassigned", u16(b, o + 6)))
        }
        val cal = JSONObject()
        for ((k, base) in listOf("hi" to 132, "mid" to 152, "lo" to 172)) cal.put(k, JSONArray().apply { for (j in 0 until 10) put(u16(b, base + 2 * j)) })
        return JSONObject().put("channels", ch).put("latching", bits(b[128].toInt())).put("multipos", bits(b[129].toInt()))
            .put("beep_switches", b[130].toInt() and 1 != 0).put("beep_buttons", b[130].toInt() and 2 != 0)
            .put("volume", b[131].toInt()).put("cal", cal).put("output", if (b.size > 192) b[192].toInt() and 255 else 0)
            .put("speed", if (b.size > 193) b[193].toInt() and 255 else 0)
    }

    /** JSON -> body; null if anything is outside what the firmware accepts (same checks as its cfg_valid). */
    fun ngBody(j: JSONObject, len: Int = ngLen): ByteArray? = try {
        val b = ByteArray(len)
        val ch = j.getJSONArray("channels")
        if (ch.length() != 16) null else {
            for (i in 0 until 16) {
                val r = ch.getJSONObject(i); val o = 8 * i
                val inp = r.getInt("input"); val mn = r.getInt("min"); val mx = r.getInt("max"); val un = r.optInt("unassigned", 1500)
                if (inp !in 0..23 || mn < US_MIN || mx > US_MAX || mn >= mx || un !in US_MIN..US_MAX) throw IllegalArgumentException()
                b[o] = inp.toByte(); b[o + 1] = if (r.optBoolean("reversed")) 1 else 0
                put16(b, o + 2, mn); put16(b, o + 4, mx); put16(b, o + 6, un)
            }
            b[128] = mask(j.getJSONArray("latching")).toByte(); b[129] = mask(j.getJSONArray("multipos")).toByte()
            b[130] = ((if (j.optBoolean("beep_switches")) 1 else 0) or (if (j.optBoolean("beep_buttons")) 2 else 0)).toByte()
            val vol = j.optInt("volume", 2); if (vol !in 1..3) throw IllegalArgumentException()
            b[131] = vol.toByte()
            val cal = j.getJSONObject("cal")
            for ((k, base) in listOf("hi" to 132, "mid" to 152, "lo" to 172)) {
                val a = cal.getJSONArray(k); for (x in 0 until 10) put16(b, base + 2 * x, a.getInt(x))
            }
            for (x in 0 until 10) { val hi = u16(b, 132 + 2 * x); val mid = u16(b, 152 + 2 * x); val lo = u16(b, 172 + 2 * x)
                if (!(lo < mid && mid < hi && hi <= 4095)) throw IllegalArgumentException() }
            val out = j.optInt("output", 0)
            if (out !in 0..1 || (len < NG_BODY && out != 0)) throw IllegalArgumentException()
            val speed = j.optInt("speed", 0)
            if (speed !in 0..2 || (len < NG_BODY && speed != 0)) throw IllegalArgumentException()
            if (len >= NG_BODY) { b[192] = out.toByte(); b[193] = speed.toByte() }
            b
        }
    } catch (e: Exception) { null }

    private fun ngInfoJson(i: ByteArray) = JSONObject().put("source", when (i.getOrNull(2)?.toInt()) { 0 -> "saved H30NG settings"; 1 -> "converted from the Skydroid settings"; 2 -> "built-in defaults"; else -> "?" })
        .put("unsaved", i.getOrNull(3)?.toInt() == 1).put("page", i.getOrNull(4)?.toInt() ?: 0)
        .put("seq", if (i.size >= 9) (u16(i, 5).toLong() or (u16(i, 7).toLong() shl 16)) else 0L)
        .put("body_len", (i.getOrNull(9)?.toInt() ?: 0) and 255)

    /** Stick mode from CH1-4 (any reverse/range; AETR or TAER order). */
    fun ngStickMode(j: JSONObject): String {
        val c = j.getJSONArray("channels")
        return StickMode.label((0 until 4).map { c.getJSONObject(it).getInt("input") })
    }

    private fun ngReadRaw(): Pair<ByteArray, ByteArray>? {
        val inf = request(0xd0, 500) ?: return null
        val len = (inf.getOrNull(9)?.toInt() ?: 0) and 255
        if (len != NG_BODY && len != NG_BODY_V1) return null
        ngLen = len
        repeat(3) { request(0xd1, 800)?.let { if (it.size == len) return inf to it } }
        return null
    }

    fun ngRead(): JSONObject {
        val (inf, body) = ngReadRaw() ?: return JSONObject().put("ok", false).put("error", "no reply from the stick controller (H30NG firmware?)")
        val j = ngJson(body)
        info?.put("ng", j)?.put("ng_info", ngInfoJson(inf))?.put("stick_mode", ngStickMode(j))
        return JSONObject().put("ok", true).put("settings", j).put("info", ngInfoJson(inf))
    }

    /** Factory settings with this unit's calibration (taken from [cur]). */
    fun ngFactory(cur: JSONObject): JSONObject {
        val ch = JSONArray()
        for (i in 0 until 16) ch.put(JSONObject().put("ch", i + 1).put("input", NG_FACTORY_INPUTS[i]).put("reversed", false)
            .put("min", 1000).put("max", 2000).put("unassigned", 1500))
        return JSONObject().put("channels", ch).put("latching", bits(0x1F)).put("multipos", bits(0))
            .put("beep_switches", false).put("beep_buttons", false).put("volume", 2).put("cal", JSONObject(cur.getJSONObject("cal").toString()))
            .put("output", cur.optInt("output", 0)).put("speed", cur.optInt("speed", 0))
    }

    /** Save settings: back up the current record to a file, d2 (live), d3 (flash), read back and compare.
     *  Output (jack CRSF / Skydroid radio) and jack baud rate are Link page settings: they stay as on the controller unless [output] or [speed] is given. */
    @Synchronized fun ngWrite(j0: JSONObject, output: Int? = null, speed: Int? = null): JSONObject {
        val (_, cur) = ngReadRaw() ?: return JSONObject().put("ok", false).put("error", "could not read the current settings (nothing written)")
        val now = ngJson(cur)
        val j = JSONObject(j0.toString()).put("output", output ?: now.optInt("output", 0)).put("speed", speed ?: now.optInt("speed", 0))
        val new = ngBody(j) ?: return JSONObject().put("ok", false).put("error",
            if (output == 1 && ngLen < NG_BODY) "H30NG stick firmware 0.8 or newer required" else "a value is outside the permitted range (885–2115 µs, min below max)")
        val dir = backupDir ?: return JSONObject().put("ok", false).put("error", "no backup folder (nothing written)")
        val bf = try {
            dir.mkdirs()
            File(dir, "cfg_%d.hex".format(System.currentTimeMillis())).also { f ->
                f.writeText(hex(cur) + "\n")
                if (f.readLines().first().trim() != hex(cur)) throw IllegalStateException("verification of the backup file failed")
            }
        } catch (e: Exception) { return JSONObject().put("ok", false).put("error", "backup failed: ${e.message} (nothing written)") }
        val a2 = request(0xd2, 800, new)?.let { String(it, Charsets.US_ASCII) }
        if (a2 != "OK") { pruneCfgBackups(dir); return JSONObject().put("ok", false).put("error", "the stick controller rejected the settings (${a2 ?: "no reply"}); nothing saved") }
        val a3 = request(0xd3, 1500)?.let { String(it, Charsets.US_ASCII) }
        logger("mcu settings save: d2=$a2 d3=$a3 backup=${bf.name}")
        if (a3 != "OK") request(0xd4, 500)          // flash save failed: back to what is stored
        val back = ngReadRaw()
        pruneCfgBackups(dir)
        val ok = a3 == "OK" && back != null && back.second.contentEquals(new) && back.first.getOrNull(3)?.toInt() == 0
        back?.let { (inf, b) -> val bj = ngJson(b); info?.put("ng", bj)?.put("ng_info", ngInfoJson(inf))?.put("stick_mode", ngStickMode(bj)) }
        return JSONObject().put("ok", ok).put("backup", bf.path)
            .apply { if (!ok) put("error", if (a3 != "OK") "the stick controller could not save the settings (${a3 ?: "no reply"}); the stored settings were restored" else "saved, but verification failed") }
            .apply { back?.let { put("settings", ngJson(it.second)).put("info", ngInfoJson(it.first)) } }
    }

    private fun pruneCfgBackups(dir: File) {
        cfgFiles(dir).filter { backupName(it) == null }.drop(KEEP_AUTO).forEach { logger("mcu settings backup pruned: ${it.name}"); it.delete() }
    }
    private fun cfgFiles(dir: File) = (dir.listFiles { f -> f.name.matches(CFG_RE) } ?: emptyArray()).sortedByDescending { CFG_RE.matchEntire(it.name)!!.groupValues[1].toLong() }

    fun ngBackups(): JSONArray = JSONArray().apply {
        val dir = backupDir ?: return@apply
        for (f in cfgFiles(dir)) {
            val b = try { unhex(f.readLines().first().trim()) } catch (e: Exception) { ByteArray(0) }
            put(JSONObject().put("file", f.name).put("time", CFG_RE.matchEntire(f.name)!!.groupValues[1].toLong())
                .put("name", backupName(f) ?: "").put("settings", if (b.size == NG_BODY || b.size == NG_BODY_V1) ngJson(b) else JSONObject()))
        }
    }

    /** Restore Factory or a backup. Channels and options only: the unit's current calibration is kept. */
    fun ngRestore(name: String): JSONObject {
        val (_, curB) = ngReadRaw() ?: return JSONObject().put("ok", false).put("error", "could not read the current settings (nothing written)")
        val cur = ngJson(curB)
        val j = if (name == "factory") ngFactory(cur) else {
            val f = backupFile(name)?.takeIf { it.name.matches(CFG_RE) } ?: return JSONObject().put("ok", false).put("error", "no such backup")
            val b = unhex(f.readLines().first().trim())
            if (b.size != NG_BODY && b.size != NG_BODY_V1) return JSONObject().put("ok", false).put("error", "backup file corrupted")
            ngJson(b).put("cal", cur.getJSONObject("cal"))
        }
        return ngWrite(j)
    }

    // ---- calibration (H30NG firmware): d5 raw ADC, d6 stock calibration page ----
    /** Calibration axes in record order k (ADC channel order): names for the wizard. */
    val CAL_AXES = listOf("Right stick ↕", "Right stick ↔", "Left stick ↔", "Left stick ↕", "Left knob", "Right knob",
        "Small stick 2 ↕", "Small stick 2 ↔", "Small stick 1 ↕", "Small stick 1 ↔")
    /** Knobs have no spring centre: their centre is the middle of their range. */
    val CAL_KNOBS = setOf(4, 5)
    private const val CAL_FACTORY = "cal_factory.hex"

    /** d5: 10 raw ADC values (0..4095), calibration order. */
    fun rawAdc(): JSONObject {
        val p = request(0xd5, 300) ?: return JSONObject().put("ok", false).put("error", "no reply from the stick controller")
        if (p.size < 20) return JSONObject().put("ok", false).put("error", "short reply")
        return JSONObject().put("ok", true).put("raw", JSONArray().apply { for (k in 0 until 10) put(u16(p, 2 * k)) })
    }

    /** All physical controls, whatever the channels are set to; only read while "which control?" is open. Input id -> value (sticks and
     *  knobs: raw 0..4095, 3-position switches: 0..2) and "pressed": buttons held since the last read. Firmware before 0.13 only has the axes. */
    fun controls(): JSONObject {
        val all = info?.let { it.optBoolean("h30ng_firmware") && (it.optInt("fw_major") > 0 || it.optInt("fw_minor") >= 13) } == true
        val r = request(if (all) 0xd7 else 0xd5, 300)?.let { if (all) it.copyOfRange(1, it.size) else it }
        if (r == null || r.size < (if (all) 23 else 20)) return JSONObject().put("ok", false).put("error", "no reply from the stick controller")
        val axes = intArrayOf(4, 3, 1, 2, 13, 14, 16, 15, 6, 5)             // calibration order -> input id (inputs.c)
        val v = JSONObject(); for (k in 0 until 10) v.put("${axes[k]}", u16(r, 2 * k))
        val p = JSONArray()
        if (all) { v.put("9", r[20].toInt()).put("10", r[21].toInt()); intArrayOf(17, 18, 20, 21, 8).forEachIndexed { i, id -> if (r[22].toInt() shr i and 1 != 0) p.put(id) } }
        return JSONObject().put("ok", true).put("all", all).put("values", v).put("pressed", p)
    }

    private fun calJson(b: ByteArray, o: Int) = JSONObject().apply {
        for ((k, base) in listOf("hi" to 0, "mid" to 20, "lo" to 40)) put(k, JSONArray().apply { for (j in 0 until 10) put(u16(b, o + base + 2 * j)) })
    }
    private fun calBytes(c: JSONObject) = ByteArray(60).also { b ->
        for ((k, base) in listOf("hi" to 0, "mid" to 20, "lo" to 40)) { val a = c.getJSONArray(k); for (j in 0 until 10) put16(b, base + 2 * j, a.getInt(j)) }
    }

    /**
     * Factory calibration: kept for good in /data/system/h30ng/mcu/cal_factory.hex (never pruned, not renamable or deletable).
     * Made once: from the stock calibration page (d6) when valid, else from the settings as they were before the first calibration.
     */
    @Synchronized fun factoryCal(): JSONObject {
        val dir = backupDir ?: return JSONObject().put("ok", false).put("error", "no backup folder")
        val f = File(dir, CAL_FACTORY)
        if (f.isFile) {
            val l = f.readLines()
            val b = unhex(l.first().trim())
            if (b.size == 60) return JSONObject().put("ok", true).put("cal", calJson(b, 0)).put("file", f.path)
                .put("source", l.drop(1).firstOrNull { it.startsWith("source=") }?.removePrefix("source=") ?: "?")
            return JSONObject().put("ok", false).put("error", "factory calibration file corrupted: ${f.path} (not changed)")
        }
        val st = request(0xd6, 500)
        val (cal, src) = if (st != null && st.size >= 61 && st[0].toInt() == 1) calJson(st, 1) to "Skydroid calibration data"
            else {
                val (_, body) = ngReadRaw() ?: return JSONObject().put("ok", false).put("error", "no reply from the stick controller")
                ngJson(body).getJSONObject("cal") to "settings before the first H30NG calibration"
            }
        dir.mkdirs()
        val txt = hex(calBytes(cal)) + "\nsource=$src\nmade=${System.currentTimeMillis()}\n"
        f.writeText(txt)
        if (f.readText() != txt) return JSONObject().put("ok", false).put("error", "writing the factory calibration backup failed")
        logger("factory calibration saved: $src")
        return JSONObject().put("ok", true).put("cal", cal).put("file", f.path).put("source", src).put("created", true)
    }

    /** Try settings live (d2 only, not saved). */
    fun ngTry(j: JSONObject): JSONObject {
        val b = ngBody(j) ?: return JSONObject().put("ok", false).put("error", "a value is outside the permitted range")
        val a = request(0xd2, 800, b)?.let { String(it, Charsets.US_ASCII) }
        return JSONObject().put("ok", a == "OK").apply { if (a != "OK") put("error", "the stick controller rejected the command (${a ?: "no reply"})") }
    }

    /** Link page: where the channels go (0 jack CRSF, 1 built-in Skydroid radio). Saved like any setting (backup first). */
    fun ngSetOutput(out: Int): JSONObject {
        if (out !in 0..1) return JSONObject().put("ok", false).put("error", "unknown output")
        val (inf, body) = ngReadRaw() ?: return JSONObject().put("ok", false).put("error", "no reply from the stick controller (H30NG firmware?)")
        if (inf.getOrNull(3)?.toInt() == 1) return JSONObject().put("ok", false).put("error", "the stick controller has unsaved settings (calibration or channel changes); nothing written")
        return ngWrite(ngJson(body), out)
    }

    /** True when the stick firmware knows the jack baud rate setting (0.15). */
    fun hasSpeed(): Boolean = info.let { i -> i?.optBoolean("h30ng_firmware") == true && (i.optInt("fw_major") > 0 || i.optInt("fw_minor") >= 15) }

    /** Link page: CRSF baud rate on the trainer jack (0 400k, 1 921k, 2 1.87M). Saved like any setting (backup first). */
    fun ngSetSpeed(speed: Int): JSONObject {
        if (speed !in 0..2) return JSONObject().put("ok", false).put("error", "unknown baud rate")
        if (!hasSpeed()) return JSONObject().put("ok", false).put("error", "H30NG stick firmware 0.15 or newer required")
        val (inf, body) = ngReadRaw() ?: return JSONObject().put("ok", false).put("error", "no reply from the stick controller (H30NG firmware?)")
        if (inf.getOrNull(3)?.toInt() == 1) return JSONObject().put("ok", false).put("error", "the stick controller has unsaved settings (calibration or channel changes); nothing written")
        return ngWrite(ngJson(body), speed = speed)
    }

    /** Back to the saved settings (d4). */
    fun ngRevert(): JSONObject {
        val a = request(0xd4, 500)?.let { String(it, Charsets.US_ASCII) }
        return JSONObject().put("ok", a == "OK").apply { if (a != "OK") put("error", "no reply from the stick controller") }
    }

    /** Write the factory calibration back (channels and options stay as they are). */
    fun restoreFactoryCal(): JSONObject {
        val fc = factoryCal(); if (!fc.optBoolean("ok")) return fc
        val (_, body) = ngReadRaw() ?: return JSONObject().put("ok", false).put("error", "could not read the current settings (nothing written)")
        return ngWrite(ngJson(body).put("cal", fc.getJSONObject("cal")))
    }

    /** Debug: one allow-listed request, payload as hex. */
    fun raw(cmd: Int, timeoutMs: Long): JSONObject {
        val p = request(cmd, timeoutMs.toInt()) ?: return JSONObject().put("ok", false).put("error", "no reply")
        return JSONObject().put("ok", true).put("len", p.size).put("hex", hex(p))
    }

    /** b4 reply as seen: 3247af18 02 "221314R" -> the printable tail after the last binary byte. */
    private fun serialText(b: ByteArray): String {
        val i = b.indexOfLast { it !in 0x20..0x7e }
        return String(b, i + 1, b.size - i - 1, Charsets.US_ASCII).trim()
    }
    /** a9: derived by the MCU from the sticks on CH1-4 (stock logic): 0100 Mode 2, 0001 Mode 1, 0000 Mode 3, 0101 Mode 4. */
    private fun stickMode(b: ByteArray): String =
        when (hex(b)) { "0100" -> "Mode 2"; "0001" -> "Mode 1"; "0000" -> "Mode 3"; "0101" -> "Mode 4"; else -> "custom (${hex(b)})" }
}
