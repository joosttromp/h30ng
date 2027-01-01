package org.h30ng.root

import android.net.LocalServerSocket
import android.net.LocalSocket
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * h30ngd: the H30NG root service. Started as root by the Magisk module (service.sh):
 *   CLASSPATH=<apk> app_process /system/bin org.h30ng.root.Main
 * Listens on the abstract unix socket "h30ngd"; one JSON request line -> one JSON reply line.
 * Only the H30NG app, root and adb shell may connect (peer uid check).
 * v0.1 drives the existing, tested prototype scripts (pwr.sh, gamepad.sh, the h30ng_pd9v service) instead of
 * re-implementing them. Every state-changing command is logged to /data/adb/h30ng/h30ngd.log.
 */
object Main {
    const val VERSION = "0.1.0"
    private val D = File("/data/adb/h30ng")
    private val LOG = File(D, "h30ngd.log")
    private const val APP = "org.h30ng.tool"

    /** name -> gpio, same table as pwr.sh. */
    val SWITCHES = linkedMapOf("radio" to 40, "mcu" to 72, "fan" to 55, "usba" to 56, "speaker" to 12, "eth" to 61)

    @Volatile private var appUid = -1

    @JvmStatic
    fun main(args: Array<String>) {
        if (args.size >= 2 && args[0] == "call") { client(args[1]); return }   // test client: ... Main call '{"cmd":"status"}'
        D.mkdirs()
        appUid = findAppUid()
        log("start v$VERSION pid ${android.os.Process.myPid()} app uid $appUid")
        val server = try { LocalServerSocket("h30ngd") } catch (e: Exception) {
            System.err.println("h30ngd: socket busy (already running?): $e"); return
        }
        while (true) {
            val s = server.accept()
            Thread { handle(s) }.start()
        }
    }

    private fun handle(s: LocalSocket) {
        s.use {
            try {
                val uid = s.peerCredentials.uid
                if (uid != 0 && uid != 2000 && uid != appUid) {
                    if (appUid < 0 || uid >= 10000) appUid = findAppUid()     // app may have been (re)installed
                    if (uid != appUid) { reply(s, err("uid $uid not allowed")); log("refused uid $uid"); return }
                }
                s.soTimeout = 10000
                val line = s.inputStream.bufferedReader().readLine() ?: return
                val req = JSONObject(line)
                reply(s, try { dispatch(req) } catch (e: Exception) { err(e.toString()) })
            } catch (e: Exception) {
                log("client error: $e")
            }
        }
    }

    private fun reply(s: LocalSocket, o: JSONObject) {
        s.outputStream.write((o.toString() + "\n").toByteArray()); s.outputStream.flush()
    }

    private fun ok() = JSONObject().put("ok", true)
    private fun err(m: String) = JSONObject().put("ok", false).put("error", m)

    private fun dispatch(r: JSONObject): JSONObject = when (r.optString("cmd")) {
        "ping" -> ok().put("version", VERSION)
        "status" -> status()
        "set" -> setNow(r.getString("switch"), r.getBoolean("on"))
        "setboot" -> setBoot(r.getString("switch"), r.getBoolean("on"))
        "power" -> power(r.getString("action"))
        "mcu_channels" -> Mcu.channels()
        "mcu_raw" -> Mcu.raw(r.getString("code").toInt(16), r.optLong("timeout", 500))
        "bootscreen_install" -> bootscreenInstall(r.optString("logo"), r.optString("anim"))
        "bootscreen_backups" -> ok().put("backups", JSONArray(
            (File("/data/h30ng").listFiles { f -> f.name.startsWith("bootscreen_backup_") }?.map { it.path } ?: emptyList()).sorted()))
        "bootscreen_restore" -> bootscreenRestore(r.getString("dir"))
        "diagnostics" -> diagnostics()
        "mcu_info" -> if (r.optBoolean("read")) { log("mcu read info (a1 b4 a9 a2)"); Mcu.readInfo() }
                      else Mcu.info ?: ok().put("cached", false)
        else -> err("unknown command")
    }

    // ---------- status ----------

    /** Also called in-process by the app (system uid, inApp = true): no GPIO export attempts and no process scans
     *  (each one is an SELinux audit line in permissive mode, once a second); the app fills in the gamepad itself. */
    fun status(inApp: Boolean = false): JSONObject {
        val o = ok().put("version", VERSION)
        o.put("serial", prop("ro.serialno"))
        o.put("family", familyCached)
        val sw = JSONObject()
        for ((name, g) in SWITCHES) {
            val free = if (inApp) File("/sys/class/gpio/gpio$g").exists() else gpioFree(g)
            val j = JSONObject().put("gpio", g).put("free", free).put("boot", bootSetting(name))
            if (free) j.put("now", read("/sys/class/gpio/gpio$g/value") == "1")
            sw.put(name, j)
        }
        o.put("switches", sw)

        val pdState = prop("init.svc.h30ng_pd9v")
        val usb = "/sys/class/power_supply/usb"
        val pdActive = read("$usb/pd_active") == "1"
        val pd = JSONObject().put("installed", pdState.isNotEmpty()).put("enabled", pdState == "running")
            .put("active", pdActive)
        if (pdActive) {
            val v = (read("$usb/pd_voltage_max").toLongOrNull()?.takeIf { it > 0 } ?: read("$usb/voltage_max").toLongOrNull() ?: 0) / 1e6
            val a = (read("$usb/pd_current_max").toLongOrNull() ?: read("$usb/current_max").toLongOrNull() ?: 0) / 1e6
            pd.put("contract", "%.0f V · %.1f A".format(java.util.Locale.US, v, a))
        }
        o.put("pd", pd)
        o.put("usb", JSONObject().put("type", read("$usb/real_type")).put("typec", read("$usb/typec_mode")))

        val gp = File(D, "h30_gamepadd")
        o.put("gamepad", JSONObject().put("installed", gp.exists() && File(D, "gamepad.sh").exists())
            .put("running", !inApp && pidof("h30_gamepadd") != null).put("boot", read(File(D, "gamepad_boot").path) == "on"))

        o.put("eth", JSONObject().put("mac", read("/sys/class/net/eth0/address")).put("up", read("/sys/class/net/eth0/operstate") == "up")
            .put("fixed_mac", read(File(D, "eth0_mac").path)))
        o.put("ssh", JSONObject().put("listening", tcpListening(22)).put("port", 22))
        o.put("hdmi_connected", read("/sys/class/switch/hdmi/state") == "1")
        o.put("gauge", gauge())
        o.put("charge", charge())
        o.put("temps", temps())
        return o
    }

    private val familyCached by lazy { family() }    // fixed per boot; the device-tree walk is slow
    private fun family(): String {
        // The LT9211 bridge node is enabled only in the LT9211 family's device tree.
        val dt = File("/proc/device-tree")
        val hit = dt.walkTopDown().maxDepth(4).firstOrNull { it.name.startsWith("lt9211") && it.isDirectory }
        if (hit != null) return if (read(File(hit, "status").path).trimEnd('\u0000') in listOf("okay", "ok", "")) "LT9211" else "MIPI"
        return if (prop("ro.build.display.id").contains("MIPI", true)) "MIPI" else "LT9211"
    }

    private fun gauge(): JSONObject {
        val g = "/sys/class/power_supply/bq27541-0"
        val o = JSONObject()
        if (!File(g).exists()) return o.put("present", false)
        o.put("present", read("$g/present") != "0")
        read("$g/capacity").toIntOrNull()?.let { o.put("percent", it) }
        read("$g/voltage_now").toLongOrNull()?.let { o.put("voltage_v", it / 1e6) }
        read("$g/current_now").toLongOrNull()?.let { o.put("current_a", it / 1e6) }
        read("$g/cycle_count").toIntOrNull()?.let { o.put("cycles", it) }
        read("$g/temp").toIntOrNull()?.let { o.put("temp_c", it / 10.0) }
        val full = read("$g/charge_full").toLongOrNull(); val design = read("$g/charge_full_design").toLongOrNull()
        if (full != null && design != null && design > 0) o.put("health_pct", (full * 100 / design).toInt())
        // The gauge counts in half units: 10000 mAh for a pack of 20000 (2 x 1160100 cells side by side). Skydroid's driver doubles
        // the current (raw x 2000) but not the capacities. Check: 27 W from the charger = 5.6 A x 3.6 V + the unit itself, not 2.8 A.
        val pct = o.optInt("percent", -1)
        if (full != null) { val k = if (design == 10_000_000L) 2 else 1
            o.put("full_mah", full * k / 1000); if (pct >= 0) o.put("charge_mah", full * k * pct / 100_000) }
        o.put("status", read("$g/status"))
        return o
    }

    private fun charge(): JSONObject {
        val o = JSONObject()
        val g = gauge()
        if (g.has("voltage_v") && g.has("current_a")) {
            // Sign convention of current_now not verified yet: only report power while the gauge says "Charging".
            val w = g.getDouble("voltage_v") * g.getDouble("current_a")
            o.put("battery_w", if (g.optString("status") == "Charging") Math.abs(w) else 0.0)
        }
        for (c in listOf("sgm41510", "sgm41511")) o.put(c, read("/sys/class/power_supply/$c/status"))
        return o
    }

    private fun temps(): JSONObject {
        var cpu = Double.NaN
        File("/sys/class/thermal").listFiles()?.forEach { z ->
            if (read(File(z, "type").path).startsWith("tsens_tz_sensor")) {
                val t = read(File(z, "temp").path).toDoubleOrNull() ?: return@forEach
                val c = if (t > 1000) t / 1000 else t / 10       // this kernel reports tenths of a degree
                if (cpu.isNaN() || c > cpu) cpu = c
            }
        }
        return JSONObject().put("cpu", cpu)
    }

    // ---------- actions ----------

    private fun script(name: String): String {
        val mod = File("/data/adb/modules/h30ng/bin/$name")
        return if (mod.exists()) mod.path else File(D, name).path
    }

    private fun setNow(name: String, on: Boolean): JSONObject {
        log("set $name ${if (on) "on" else "off"}")
        return when (name) {
            in SWITCHES -> runScript("pwr.sh", name, if (on) "on" else "off")
            "gamepad" -> { Mcu.close(); runScript("gamepad.sh", if (on) "on" else "off") }
            "pd" -> { sh("setprop ctl.${if (on) "start" else "stop"} h30ng_pd9v", 5); ok() }
            else -> err("unknown switch $name")
        }
    }

    private fun setBoot(name: String, on: Boolean): JSONObject {
        log("setboot $name ${if (on) "on" else "off"}")
        return when (name) {
            in SWITCHES -> runScript("pwr.sh", name, if (on) "boot-on" else "boot-off")
            "gamepad" -> runScript("gamepad.sh", if (on) "boot-on" else "boot-off")
            else -> err("no boot setting for $name")
        }
    }

    private fun power(action: String): JSONObject {
        log("power $action")
        val cmd = when (action) {
            "screen_off" -> "input keyevent 26"
            "reboot" -> "svc power reboot"
            "bootloader" -> "reboot bootloader"
            "poweroff" -> "svc power shutdown"
            else -> return err("unknown action $action")
        }
        Thread { Thread.sleep(300); sh(cmd, 10) }.start()     // reply first, then act
        return ok()
    }

    /** Files come from the app's cache (generated in the app); copied first so the app can't change them mid-write. */
    private fun bootscreenInstall(logo: String, anim: String): JSONObject {
        val w = File(D, "bootscreen"); w.mkdirs()
        fun take(src: String, name: String): String {
            if (src.isEmpty()) return "-"
            val f = File(src); require(f.exists() && f.length() in 1..(30L shl 20)) { "bad file $src" }
            val dst = File(w, name); f.copyTo(dst, overwrite = true); return dst.path
        }
        val l = take(logo, "logo.bmp"); val a = take(anim, "bootanimation.zip")
        log("bootscreen install logo=$l anim=$a")
        return runScript("install_bootscreen.sh", l, a)
    }

    private fun bootscreenRestore(dir: String): JSONObject {
        require(dir.startsWith("/data/h30ng/bootscreen_backup_") && !dir.contains("..")) { "not a boot screen backup" }
        log("bootscreen restore $dir")
        return runScript("install_bootscreen.sh", "--restore", dir)
    }

    private fun diagnostics(): JSONObject {
        val name = "h30ng_diag_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss").format(java.util.Date())
        val dir = "/data/local/tmp/$name"
        log("diagnostics -> $dir.tar.gz")
        val r = runScript("h30ng_diag.sh", dir)
        if (!r.optBoolean("ok")) return r
        sh("cd /data/local/tmp && tar czf $name.tar.gz $name && rm -rf $name && chmod 644 $name.tar.gz", 120)
        return ok().put("file", "$dir.tar.gz").put("size", File("$dir.tar.gz").length())
    }

    private fun runScript(name: String, vararg args: String): JSONObject {
        val path = script(name)
        if (!File(path).exists()) return err("$name not installed")
        val out = sh("sh $path ${args.joinToString(" ")}", 90)
        log("  $name ${args.joinToString(" ")} -> ${out.trim().replace('\n', ' ').take(200)}")
        return if (out.contains("not free")) err("this boot image does not free that pin (H30NG boot patch required)")
        else ok().put("output", out.trim())
    }

    private fun client(json: String) {
        LocalSocket().use { s ->
            s.connect(android.net.LocalSocketAddress("h30ngd", android.net.LocalSocketAddress.Namespace.ABSTRACT))
            s.outputStream.write((json + "\n").toByteArray())
            println(JSONObject(s.inputStream.bufferedReader().readLine()).toString(2))
        }
    }

    // ---------- helpers ----------

    private fun gpioFree(g: Int): Boolean {
        val dir = File("/sys/class/gpio/gpio$g")
        if (dir.exists()) return true
        try { File("/sys/class/gpio/export").writeText("$g") } catch (e: Exception) { }
        return dir.exists()
    }

    private fun bootSetting(name: String): Boolean {
        val f = if (name == "radio") File(D, "radio_boot") else File(D, "boot_$name")
        val v = read(f.path)
        return if (v.isEmpty()) name != "radio" else v == "on"
    }

    private fun tcpListening(port: Int): Boolean {
        val hex = ":%04X".format(port)
        for (f in listOf("/proc/net/tcp", "/proc/net/tcp6")) {
            try {
                File(f).readLines().drop(1).forEach { l ->
                    val c = l.trim().split(Regex("\\s+"))
                    if (c.size > 3 && c[1].endsWith(hex) && c[3] == "0A") return true
                }
            } catch (e: Exception) { }
        }
        return false
    }

    private fun pidof(name: String): String? = sh("pidof $name", 3).trim().ifEmpty { null }

    private fun findAppUid(): Int = try {
        File("/data/system/packages.list").readLines().firstOrNull { it.startsWith("$APP ") }
            ?.split(" ")?.get(1)?.toInt() ?: -1
    } catch (e: Exception) { -1 }

    fun read(path: String): String = try { File(path).readText().trim() } catch (e: Exception) { "" }

    /** System property without forking getprop (hidden API; fine for app_process and the platform-signed app). */
    fun prop(key: String): String = try {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, key) as String
    } catch (e: Exception) { sh("getprop $key", 3).trim() }

    fun sh(cmd: String, timeoutS: Long): String = try {
        val p = ProcessBuilder("/system/bin/sh", "-c", cmd).redirectErrorStream(true).start()
        val out = StringBuilder()
        val t = Thread { out.append(p.inputStream.bufferedReader().readText()) }; t.start()
        if (!p.waitFor(timeoutS, TimeUnit.SECONDS)) { p.destroyForcibly(); out.append("\n(timeout)") }
        t.join(1000)
        out.toString()
    } catch (e: Exception) { "error: $e" }

    @Synchronized fun log(s: String) {
        try {
            if (LOG.length() > 512 * 1024) LOG.renameTo(File(D, "h30ngd.log.1"))
            LOG.appendText("${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(java.util.Date())} $s\n")
        } catch (e: Exception) { }
    }
}
