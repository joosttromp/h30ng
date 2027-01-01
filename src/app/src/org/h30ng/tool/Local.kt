package org.h30ng.tool

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import org.h30ng.root.Main
import org.h30ng.root.Mcu
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * What the app does itself, without root. The app is platform-signed (sharedUserId android.uid.system), so it can use
 * the stick-controller port (/dev/ttyMSM1, 0666), /dev/uinput (system:bluetooth), bootctl and PowerManager.
 * Same JSON request/reply shape as h30ngd, so the pages don't care who answers. Root-only commands go to h30ngd.
 */
object Local {
    const val TAG = "H30NG"
    lateinit var ctx: Context; private set
    val isSystem get() = android.os.Process.myUid() == 1000
    private val prefs get() = ctx.getSharedPreferences("h30ng", Context.MODE_PRIVATE)
    private fun ok() = JSONObject().put("ok", true)
    private fun err(m: String) = JSONObject().put("ok", false).put("error", m)

    fun init(c: Context) {
        if (this::ctx.isInitialized) return
        ctx = c.applicationContext
        installHelpers()
        Mcu.helperCandidates = listOf(bin("h30ng_mcu").path)
        Mcu.logger = { Log.i(TAG, it) }
        Mcu.gamepadBusy = { GamepadService.alive }
        Mcu.backupDir = File("/data/system/h30ng/mcu")
        prefs.getString("stick_choice", null)?.split(' ')?.let { (m, o) -> org.h30ng.root.StickMode.chosen = org.h30ng.root.StickMode.Result(m.toInt(), o) }
    }

    /** Remembers which of the names for the same wiring the user picked (StickMode.chosen). */
    fun chooseSticks(r: org.h30ng.root.StickMode.Result) { org.h30ng.root.StickMode.chosen = r; prefs.edit().putString("stick_choice", "${r.mode} ${r.order}").apply() }

    fun bin(name: String) = File(ctx.filesDir, "bin/$name")
    private val HELPERS = listOf("h30ng_mcu", "h30_gamepadd", "h30ng_lua", "h30patch", "h30mcuflash")

    /** Copy the bundled static helpers out of the APK when missing or changed (size + APK update time). */
    private fun installHelpers() {
        val stamp = ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime.toString()
        val sf = File(ctx.filesDir, "bin/.stamp")
        if (sf.exists() && sf.readText() == stamp && HELPERS.all { bin(it).canExecute() }) return
        File(ctx.filesDir, "bin").mkdirs()
        for (n in HELPERS) {
            val f = bin(n); val tmp = File(f.path + ".new")
            ctx.assets.open("bin/$n").use { i -> tmp.outputStream().use { i.copyTo(it) } }
            tmp.setExecutable(true, false); tmp.renameTo(f)
        }
        sf.writeText(stamp)
    }

    /** Commands answered here. "set"/"setboot" only for the gamepad; the GPIO switches stay with h30ngd. */
    fun handles(cmd: String, args: Map<String, Any?>): Boolean = when (cmd) {
        "status", "mcu_channels", "mcu_info", "mcu_raw", "mcu_map", "mcu_map_write", "mcu_map_backups",
        "mcu_map_restore", "mcu_map_backup_rename", "mcu_map_backup_delete",
        "mcu_ng_read", "mcu_ng_write", "mcu_ng_backups", "mcu_ng_restore",
        "mcu_raw_adc", "mcu_controls", "mcu_cal_factory", "mcu_ng_try", "mcu_ng_revert", "mcu_cal_restore_factory", "mcu_ng_output", "mcu_ng_speed", "power", "slots", "set_slot" -> isSystem
        "set" -> isSystem && (args["switch"] == "gamepad" || Switches.writable(args["switch"] as? String)
                              || args["switch"] == "pd" && Main.prop("init.svc.h30ng_pd9v").isNotEmpty())
        "setboot" -> isSystem && (args["switch"] == "gamepad" || Switches.bootConfWritable() && args["switch"] in Main.SWITCHES)
        else -> false
    }

    fun call(cmd: String, a: Map<String, Any?>): JSONObject = try {
        when (cmd) {
            "status" -> status()
            "mcu_channels" -> Mcu.channels()
            "mcu_info" -> if (a["read"] == true) Mcu.readInfo() else Mcu.info ?: ok().put("cached", false)
            "mcu_map" -> Mcu.readMap()
            "mcu_map_write" -> Mcu.writeMap(a["map"] as org.json.JSONArray)
            "mcu_map_backups" -> ok().put("backups", Mcu.mapBackups())
            "mcu_map_restore" -> Mcu.restoreMap(a["file"] as String)
            "mcu_map_backup_rename" -> Mcu.renameBackup(a["file"] as String, a["name"] as String)
            "mcu_map_backup_delete" -> Mcu.deleteBackup(a["file"] as String)
            "mcu_ng_read" -> Mcu.ngRead()
            "mcu_raw_adc" -> Mcu.rawAdc()
            "mcu_controls" -> Mcu.controls()
            "mcu_cal_factory" -> Mcu.factoryCal()
            "mcu_ng_try" -> Mcu.ngTry(a["settings"] as JSONObject)
            "mcu_ng_revert" -> Mcu.ngRevert()
            "mcu_ng_output" -> Mcu.ngSetOutput((a["output"] as Number).toInt())
            "mcu_ng_speed" -> Mcu.ngSetSpeed((a["speed"] as Number).toInt())
            "mcu_cal_restore_factory" -> Mcu.restoreFactoryCal()
            "mcu_ng_write" -> Mcu.ngWrite(a["settings"] as JSONObject)
            "mcu_ng_backups" -> ok().put("backups", Mcu.ngBackups())
            "mcu_ng_restore" -> Mcu.ngRestore(a["file"] as String)
            "mcu_raw" -> Mcu.raw((a["code"] as String).toInt(16), (a["timeout"] as? Number)?.toLong() ?: 500)
            "set" -> when (a["switch"]) {
                "gamepad" -> { Gamepad.set(a["on"] == true); ok() }
                "pd" -> pd(a["on"] == true)
                else -> Switches.set(a["switch"] as String, a["on"] == true)
            }
            "setboot" -> if (a["switch"] == "gamepad") { prefs.edit().putBoolean("gamepad_boot", a["on"] == true).apply(); ok() }
                         else Switches.setBoot(a["switch"] as String, a["on"] == true)
            "power" -> power(a["action"] as String)
            "slots" -> Slots.read()
            "set_slot" -> Slots.setNext((a["slot"] as Number).toInt())
            else -> err("unknown command")
        }
    } catch (e: Exception) { err(e.message ?: e.toString()) }

    /** Status the app can read itself (same keys as h30ngd); h30ngd's answer, when running, fills the root-only parts. */
    private fun status(): JSONObject {
        val o = Main.status(inApp = true).put("source", "app")
        Switches.overlay(o)
        o.put("mobile", Mobile.read())
        o.put("gamepad", JSONObject().put("installed", true).put("running", Gamepad.running())
            .put("boot", prefs.getBoolean("gamepad_boot", false)))
        return o
    }

    /** USB-PD 9 V service from the H30NG boot image (init service h30ng_pd9v): start/stop through init's control
     *  properties, allowed for the system app (SELinux permissive on these builds). */
    private fun pd(on: Boolean): JSONObject {
        Class.forName("android.os.SystemProperties").getMethod("set", String::class.java, String::class.java)
            .invoke(null, if (on) "ctl.start" else "ctl.stop", "h30ng_pd9v")
        Thread.sleep(500)
        val st = Main.prop("init.svc.h30ng_pd9v")
        Log.i(TAG, "pd ${if (on) "start" else "stop"} -> $st")
        return if ((st == "running") == on) ok() else err("USB-PD service: $st")
    }

    private fun power(action: String): JSONObject {
        val pm = ctx.getSystemService(PowerManager::class.java)
        Log.i(TAG, "power $action")
        Thread {
            Thread.sleep(300)                                   // reply first, then act
            when (action) {
                "reboot" -> pm.reboot(null)
                "bootloader" -> pm.reboot("bootloader")
                "poweroff" -> PowerManager::class.java.getMethod("shutdown", Boolean::class.java, String::class.java, Boolean::class.java)
                    .invoke(pm, false, "h30ng", false)
                "screen_off" -> PowerManager::class.java.getMethod("goToSleep", Long::class.java).invoke(pm, SystemClock.uptimeMillis())
            }
        }.start()
        return if (action in listOf("reboot", "bootloader", "poweroff", "screen_off")) ok() else err("unknown action $action")
    }

    fun run(timeoutS: Long, vararg cmd: String): Pair<Int, String> {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = StringBuilder()
        val t = Thread { out.append(p.inputStream.bufferedReader().readText()) }; t.start()
        if (!p.waitFor(timeoutS, TimeUnit.SECONDS)) { p.destroyForcibly(); return -1 to "timeout" }
        t.join(1000)
        return p.exitValue() to out.toString().trim()
    }
}

/**
 * Power switch pins without root: the H30NG boot image's service (h30ng_boot.sh) exports them at boot, sets the "at boot"
 * state from /data/system/h30ng/boot.conf and hands value/direction to the system user. The app then writes the pins itself.
 */
object Switches {
    private fun value(name: String) = Main.SWITCHES[name]?.let { File("/sys/class/gpio/gpio$it/value") }

    fun writable(name: String?) = name != null && value(name)?.canWrite() == true
    fun isOn(name: String) = value(name)?.readText()?.trim() == "1"
    fun bootConfWritable() = BootConf.writable() && BootInstall.runningVersion() != null

    /** Same default as h30ng_boot.sh: everything on. */
    const val DEFAULT = true

    fun set(name: String, on: Boolean): JSONObject {
        val f = value(name) ?: return JSONObject().put("ok", false).put("error", "unknown switch $name")
        if (!on && name in setOf("radio", "eth") && (RadioFw.busy || AirFw.busy)) return JSONObject().put("ok", false).put("error", "Firmware is being updated over the radio.")
        f.writeText(if (on) "1" else "0"); if (name == "radio" && on) SkyRadio.guard(10_000)
        if (name == "eth") { timer.removeCallbacks(ethBack); if (!on) timer.postDelayed(ethBack, 60_000) }
        if (name == "eth" && on && BootInstall.has("mac")) InitService.start("h30ng_mac")      // the chip wakes up with a new random address
        Log.i(Local.TAG, "switch $name ${if (on) "on" else "off"}")
        return JSONObject().put("ok", true)
    }

    /** Ethernet comes back by itself after 60 s unless keepEthOff(): who works over that cable can't lock themselves out. */
    private val timer = android.os.Handler(android.os.Looper.getMainLooper())
    private val ethBack = Runnable { try { set("eth", true) } catch (e: Exception) { Log.e(Local.TAG, "ethernet back on", e) } }
    fun keepEthOff() = timer.removeCallbacks(ethBack)

    fun setBoot(name: String, on: Boolean): JSONObject { BootConf.set(name, if (on) "on" else "off"); return JSONObject().put("ok", true) }

    /** Status: pins the app can write count as free; "boot" from boot.conf (or the default) when the boot service is there. */
    fun overlay(o: JSONObject) {
        val sw = o.optJSONObject("switches") ?: return
        val haveConf = bootConfWritable()
        for (name in Main.SWITCHES.keys) {
            val j = sw.optJSONObject(name) ?: continue
            if (writable(name)) j.put("free", true).put("now", value(name)!!.readText().trim() == "1")
            j.put("boot", BootConf.on(name) ?: DEFAULT).put("boot_free", haveConf)
        }
        o.put("boot_service", haveConf)
    }
}

/**
 * Boot control HAL (android.hardware.boot@1.0::IBootControl) called directly over hwbinder. Works on every H30 build
 * (the user builds have no /system/bin/bootctl). HwBinder/HwParcel/HwBlob are hidden APIs: reflection (platform-signed
 * apps are exempt). Transaction codes = declaration order in IBootControl.hal, starting at 1.
 */
object BootHal {
    private const val DESC = "android.hardware.boot@1.0::IBootControl"
    private const val GET_NUMBER_SLOTS = 1; private const val GET_CURRENT_SLOT = 2; private const val SET_ACTIVE = 4
    private const val IS_BOOTABLE = 6; private const val IS_SUCCESSFUL = 7; private const val GET_SUFFIX = 8
    private val P by lazy { Class.forName("android.os.HwParcel") }
    private val binder: Any by lazy {
        Class.forName("android.os.HwBinder").getMethod("getService", String::class.java, String::class.java).invoke(null, DESC, "default")
            ?: throw IllegalStateException("boot control service not found")
    }

    @Synchronized private fun call(code: Int, arg: Int? = null): Any {
        val req = P.getConstructor().newInstance(); val reply = P.getConstructor().newInstance()
        P.getMethod("writeInterfaceToken", String::class.java).invoke(req, DESC)
        if (arg != null) P.getMethod("writeInt32", Int::class.java).invoke(req, arg)
        Class.forName("android.os.IHwBinder").getMethod("transact", Int::class.java, P, P, Int::class.java).invoke(binder, code, req, reply, 0)
        P.getMethod("verifySuccess").invoke(reply)
        P.getMethod("releaseTemporaryStorage").invoke(req)
        return reply
    }
    private fun int32(r: Any) = P.getMethod("readInt32").invoke(r) as Int

    fun slots() = int32(call(GET_NUMBER_SLOTS))
    fun current() = int32(call(GET_CURRENT_SLOT))
    fun bootable(i: Int) = int32(call(IS_BOOTABLE, i)) == 1            // BoolResult: 0 false, 1 true, -1 invalid slot
    fun successful(i: Int) = int32(call(IS_SUCCESSFUL, i)) == 1
    fun suffix(i: Int) = P.getMethod("readString").invoke(call(GET_SUFFIX, i)) as String
    /** CommandResult { bool success; string errMsg } comes back as a 24-byte struct buffer. */
    fun setActive(i: Int): Boolean {
        val blob = P.getMethod("readBuffer", Long::class.java).invoke(call(SET_ACTIVE, i), 24L)
        return Class.forName("android.os.HwBlob").getMethod("getBool", Long::class.java).invoke(blob, 0L) as Boolean
    }
}

/** A/B slots for the Boot card. */
object Slots {
    fun read(): JSONObject {
        val cur = BootHal.current(); val n = BootHal.slots()
        val arr = org.json.JSONArray()
        for (i in 0 until n)
            arr.put(JSONObject().put("index", i).put("name", BootHal.suffix(i).removePrefix("_").uppercase())
                .put("bootable", BootHal.bootable(i)).put("successful", BootHal.successful(i)))
        // The slot the bootloader takes next can't be read through this HAL version; remembered when we set it.
        val next = Local.ctx.getSharedPreferences("h30ng", Context.MODE_PRIVATE).getInt("next_slot_" + bootId(), -1)
        return JSONObject().put("ok", true).put("current", cur).put("slots", arr).put("next", if (next >= 0) next else cur)
            .put("build", Main.prop("ro.build.display.id"))
    }

    fun setNext(i: Int): JSONObject {
        val ok = BootHal.setActive(i)
        Log.i(Local.TAG, "setActiveBootSlot $i -> $ok")
        if (!ok) return JSONObject().put("ok", false).put("error", "the boot control service refused slot $i")
        Local.ctx.getSharedPreferences("h30ng", Context.MODE_PRIVATE).edit().putInt("next_slot_" + bootId(), i).apply()
        return JSONObject().put("ok", true)
    }

    /** Changes every boot: keeps the remembered "next slot" from leaking into the following boot. */
    fun bootId() = try { File("/proc/sys/kernel/random/boot_id").readText().trim() } catch (e: Exception) { "?" }
}

/** Sticks as an Android joystick: runs the bundled h30_gamepadd (uinput + ttyMSM1) under a foreground service. */
object Gamepad {
    /** Our own bridge (started by GamepadService); a bridge started elsewhere (Magisk module) is found by a /proc scan
     *  only when asked to switch, not on every status poll. */
    fun running() = GamepadService.alive
    fun set(on: Boolean) {
        val i = Intent(Local.ctx, GamepadService::class.java)
        if (on) { Mcu.close(); Local.ctx.startForegroundService(i) } else Local.ctx.stopService(i)
        val end = SystemClock.uptimeMillis() + 3000
        while (running() != on && SystemClock.uptimeMillis() < end) Thread.sleep(100)
        if (running() != on) throw IllegalStateException(if (on) "gamepad bridge did not start (see logcat H30NG)" else "gamepad bridge did not stop")
    }
}

class GamepadService : Service() {
    companion object { @Volatile var proc: Process? = null; val alive get() = proc?.isAlive == true }
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Local.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("gamepad", "Sticks as gamepad", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, Notification.Builder(this, "gamepad").setSmallIcon(R.drawable.ic_sticks)
            .setContentTitle("Sticks as gamepad").setContentText("The sticks are available as an Android joystick").build())
        if (proc?.isAlive != true && Mcu.pidof("h30_gamepadd") == null) {
            val rate = getSharedPreferences("h30ng", Context.MODE_PRIVATE).getInt("gamepad_rate", 40)
            val log = File(filesDir, "h30_gamepadd.log")
            if (log.length() > 256 * 1024) log.renameTo(File(filesDir, "h30_gamepadd.log.1"))
            proc = ProcessBuilder(Local.bin("h30_gamepadd").path, "-r", "$rate", "-s", "600", "-l", File(filesDir, "h30_gamepadd.lock").path)
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(log)).start()
            Log.i(Local.TAG, "gamepad bridge started, rate $rate Hz")
            Thread { val rc = proc?.waitFor(); Log.i(Local.TAG, "gamepad bridge exited rc $rc"); stopSelf() }.start()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        proc?.destroy()            // SIGTERM: the bridge removes its uinput device and closes the port
        proc?.waitFor(2, TimeUnit.SECONDS)
        if (proc?.isAlive == true) proc?.destroyForcibly()
        proc = null
        Log.i(Local.TAG, "gamepad bridge stopped")
    }
}

/** At boot: start the gamepad bridge when "at boot" is on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        Local.init(c)
        if (i.action == Intent.ACTION_BOOT_COMPLETED || i.action == Intent.ACTION_MY_PACKAGE_REPLACED) { Gps.sync(c); Api.sync() }
        if (i.action == Intent.ACTION_MY_PACKAGE_REPLACED) Thread { if (Main.read("/sys/class/gpio/gpio40/value") == "1") SkyRadio.guard() }.start()
        if (i.action == "android.intent.action.SIM_STATE_CHANGED" || i.action == Intent.ACTION_BOOT_COMPLETED || i.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val p = goAsync()
            Thread { try { Share.apply() } catch (e: Exception) { Log.w(Local.TAG, "sharing: $e") } finally { p.finish() } }.start()
        }
        if (i.action == Intent.ACTION_MY_PACKAGE_REPLACED) {       // updated from inside the app: open it again
            val sp = c.getSharedPreferences("h30ng", Context.MODE_PRIVATE)
            if (sp.getBoolean("reopen", false)) { sp.edit().remove("reopen").apply()
                c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("page", "system")) }
            Thread { Adb.defaults() }.start()
            return
        }
        if (i.action != Intent.ACTION_BOOT_COMPLETED) return
        Thread { Adb.defaults(); if (Main.read("/sys/class/gpio/gpio40/value") == "1") SkyRadio.guard() }.start()
        if (Local.isSystem && c.getSharedPreferences("h30ng", Context.MODE_PRIVATE).getBoolean("gamepad_boot", false))
            c.startForegroundService(Intent(c, GamepadService::class.java))
    }
}
