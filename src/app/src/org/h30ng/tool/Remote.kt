package org.h30ng.tool

import android.provider.Settings
import android.util.Log
import org.h30ng.root.Main
import java.io.File

/** USB debugging (adb): in Android through the normal system settings; while switched off through the boot patch, which reads
 *  the choice and the approved computers from the last 64 KB of the logo partition (/data is locked then). */
object Adb {
    private val KEYS = File("/data/misc/adb/adb_keys")
    private const val AT = 479L * 65536                         // 31457280-byte partition, last 64 KB
    private val cr get() = Local.ctx.contentResolver
    fun on() = Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, 0) == 1
    fun set(on: Boolean) {
        if (on) Settings.Global.putInt(cr, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1)
        check(Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, if (on) 1 else 0)) { "Android refused the setting" }
        Log.i(Local.TAG, "adb ${if (on) "on" else "off"}")
    }
    /** Over the network (port 5555, all networks). Skydroid's start-up opens it every time; the choice here wins from the moment the app runs.
     *  service.adb.tcp.port goes before Skydroid's persist.adb.tcp.port and is empty again after a restart. */
    fun net() = Local.ctx.getSharedPreferences("h30ng", 0).getBoolean("adb_net", false)
    private fun port() = Main.prop("service.adb.tcp.port").ifEmpty { Main.prop("persist.adb.tcp.port") }
    @Synchronized fun applyNet() {
        val want = if (net()) "5555" else "0"
        if (port() == want || (want == "0" && port().isEmpty())) return
        Class.forName("android.os.SystemProperties").getMethod("set", String::class.java, String::class.java).invoke(null, "service.adb.tcp.port", want)
        check(port() == want) { "Android refused the setting" }
        if (InitService.state("adbd") == "running") { InitService.stop("adbd"); InitService.wait("adbd", false, 5000); Thread.sleep(500); InitService.start("adbd") }
        Log.i(Local.TAG, "adb over the network: ${net()}")
    }
    fun setNet(on: Boolean) { Local.ctx.getSharedPreferences("h30ng", 0).edit().putBoolean("adb_net", on).apply(); applyNet() }
    fun addresses() = listOf("wlan0", "eth0").mapNotNull { Device.ipv4(it) }

    fun keys(): List<String> = try { KEYS.readLines().map { it.trim() }.filter { it.isNotEmpty() } } catch (e: Exception) { emptyList() }
    /** Names of the approved computers (the comment behind the key). */
    fun names() = keys().map { it.substringAfter(' ', "unnamed computer") }
    fun forget() { KEYS.delete(); syncOff(); if (on()) { set(false); Thread.sleep(800); set(true) } }

    /** Only the userdebug versions of Android have a setting to accept every computer; the others always ask. */
    val hasOpenSetting by lazy { Main.prop("ro.build.type") != "user" }
    fun openSupported() = hasOpenSetting && BootInstall.has("adbopen")
    /** Every computer accepted without a question? Without a choice: what this Android version does. */
    fun open(): Boolean = hasOpenSetting && when (BootConf.all()["adb_open"]) { "on" -> true; "off" -> false; else -> Main.prop("ro.adb.secure") != "1" }
    private val prefs get() = Local.ctx.getSharedPreferences("h30ng", 0)
    /** adbd changes at once, but Android's own question only exists when asking was on at the start. */
    fun needsRestart() = prefs.getString("adb_restart", "") == Slots.bootId()
    fun setOpen(on: Boolean) {
        val was = open()
        BootConf.set("adb_open", if (on) "on" else "off")
        InitService.run("h30ng_adb", 8000)
        prefs.edit().putString("adb_restart", if (!on && was) Slots.bootId() else "").apply()
        syncOff(); Log.i(Local.TAG, "adb every computer: $on")
    }

    fun offSupported() = BootInstall.has("chgadb") && BootScreenLocal.logoAccess()
    private fun read(): List<String>? = try {
        java.io.RandomAccessFile(BootScreenLocal.LOGO, "r").use { f ->
            if (f.length() in 1 until AT + 65536) return null
            val b = ByteArray(65536); f.seek(AT); f.readFully(b)
            String(b, 0, b.indexOf(0).let { if (it < 0) b.size else it }, Charsets.US_ASCII).lines().takeIf { it.firstOrNull() == "H30NGCFG1" }
        }
    } catch (e: Exception) { null }
    /** null = never set (factory behaviour). */
    fun whileOff(): Boolean? = read()?.let { "adb=on" in it }
    @Synchronized fun setWhileOff(on: Boolean) {
        java.io.RandomAccessFile(BootScreenLocal.LOGO, "rw").use { f ->
            val old = ByteArray(65536); f.seek(AT); f.readFully(old)
            check(old.all { it == 0.toByte() } || String(old, 0, 9, Charsets.US_ASCII) == "H30NGCFG1") { "the storage area for this setting is in use" }
            val k = if (on) keys().filter { l -> l.all { it.code in 32..126 } } else emptyList()
            val d = ("H30NGCFG1\nadb=${if (on) "on" else "off"}\nopen=${if (open()) "on" else "off"}\npd=${PdLevel.percent()}\n--keys\n" + k.joinToString("") { "$it\n" } + "--end\n").toByteArray(Charsets.US_ASCII)
            check(d.size < 65000) { "too many approved computers" }
            f.seek(AT); f.write(d.copyOf(65536)); f.fd.sync()
        }
        check(whileOff() == on) { "the setting could not be saved" }
        Log.i(Local.TAG, "adb while off: $on")
    }
    /** Default, applied once: allowed in Android and while switched off. Every computer still needs approval on the screen. */
    fun defaults() {
        val p = Local.ctx.getSharedPreferences("h30ng", 0)
        if (!Local.isSystem) return
        try { applyNet() } catch (e: Exception) { Log.w(Local.TAG, "adb network: $e") }
        if (!p.getBoolean("adb_default", false)) try { if (!on()) set(true); p.edit().putBoolean("adb_default", true).apply() } catch (e: Exception) { Log.w(Local.TAG, "adb default: $e") }
        syncOff()
    }
    /** Computers approved or forgotten since: keep the copy for the switched-off state the same. */
    fun syncOff() { try {
        if (!offSupported()) return
        val r = read() ?: run { setWhileOff(true); return }               // never chosen: allowed 
        if ("pd=${PdLevel.percent()}" !in r) { setWhileOff("adb=on" in r); return }
        if ("adb=on" in r && (("open=on" in r) != open() || r.dropWhile { it != "--keys" }.drop(1).takeWhile { it != "--end" } != keys())) setWhileOff(true)
    } catch (e: Exception) { Log.w(Local.TAG, "adb sync: $e") } }
}

/** Debian in a folder on the data partition, run by the boot patch (h30ng_debian.sh). */
object Debian {
    private val S = File("/data/system/h30ng"); private val REQ = File(S, "debian.req"); private val TGZ = File(S, "debian.tgz")
    @Volatile var busy: String? = null; private set
    fun supported() = BootInstall.has("debian")
    /** Debian's official image for containers (arm64), made by its Docker maintainers; the boot patch (1.16+) adapts it to Android. */
    /** Direct link: GitHub's own page is unusable in the H30's old browser. */
    const val FILE = "https://raw.githubusercontent.com/debuerreotype/docker-debian-artifacts/dist-arm64v8/trixie/oci/blobs/rootfs.tar.gz"
    fun adapts() = BootInstall.has("debsetup")
    /** state (absent, stopped, running, error, "") to text. */
    fun state(): Pair<String, String> = try {
        val t = File(S, "debian.state").readText().trim(); t.substringAfter("state=").substringBefore(' ') to t.substringAfter("msg=", "")
    } catch (e: Exception) { "" to "" }
    private fun ask(what: String, ms: Long): Pair<String, String> {
        InitService.wait("h30ng_debian", false, 20000)
        REQ.writeText("$what\n")
        check(InitService.run("h30ng_debian", ms)) { "Debian is still in use" }
        return state()
    }
    fun query() = ask("status", 15000)
    private fun <T> work(label: String, f: () -> T): T { check(busy == null) { "still in use: $busy" }; busy = label; try { return f() } finally { busy = null } }
    fun install(uri: android.net.Uri) = work("Copying the file…") {
        val free = S.usableSpace; check(free > 1500L shl 20) { "1.5 GB of free space required" }
        try {
            Local.ctx.contentResolver.openInputStream(uri)!!.use { i -> TGZ.outputStream().use { i.copyTo(it, 1 shl 20) } }
            busy = "Extracting, about one minute…"
            val r = ask("install ${TGZ.path}", 600000); check(r.first == "running") { r.second.ifEmpty { "the installation failed" } }
        } finally { TGZ.delete() }
    }
    fun start() = work("Starting…") { val r = ask("start", 30000); check(r.first == "running") { r.second } }
    fun stop() = work("Stopping…") { val r = ask("stop", 40000); check(r.first == "stopped") { r.second } }
    fun remove() = work("Removing…") { BootConf.set("debian", "off"); val r = ask("remove", 120000); check(r.first == "absent") { r.second } }
}

/** The module on the jack looks for our signal only right after its own start. When it is powered from the USB-A port, the app can
 *  restart it by switching that port off for a moment. */
object JackModule {
    const val HINT = "No module detected on the trainer jack. Modules detect the stick signal only at startup. If the module is powered by the USB-A port, restart it here; other USB devices will restart as well."
    fun canRestart() = Switches.writable("usba")
    fun restart() { Switches.set("usba", false); Thread.sleep(1500); Switches.set("usba", true) }
}
