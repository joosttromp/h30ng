package org.h30ng.tool

import android.content.Context
import android.content.pm.PackageManager
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile

/** Read-only capability probe: what this app process can do with its current identity (normal app vs platform-signed
 *  system uid). Nothing is written to hardware: device nodes are only opened, never written; GPIO export is only
 *  checked for write permission. Test hook: am start -n org.h30ng.tool/.MainActivity --ez probe true -> logcat tag H30NG-probe. */
object Probe {
    fun run(ctx: Context): JSONObject {
        val o = JSONObject().put("uid", android.os.Process.myUid()).put("pid", android.os.Process.myPid())
        o.put("selinux_context", try { File("/proc/self/attr/current").readText().trim('\u0000', '\n') } catch (e: Exception) { "?" })
        fun open(path: String, rw: Boolean): String = try {
            if (rw) RandomAccessFile(path, "rw").close() else FileInputStream(path).close(); "ok"
        } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
        o.put("ttyMSM1_rw", open("/dev/ttyMSM1", true))
        o.put("uinput_rw", open("/dev/uinput", true))
        o.put("i2c7_rw", open("/dev/i2c-7", true))
        o.put("i2c1_rw", open("/dev/i2c-1", true))
        o.put("splash_r", open("/dev/block/bootdevice/by-name/splash", false))
        o.put("gauge_read", try { File("/sys/class/power_supply/bq27541-0/voltage_now").readText().trim() } catch (e: Exception) { e.message })
        o.put("gpio_export_writable", File("/sys/class/gpio/export").canWrite())
        o.put("debugfs_gpio_read", open("/sys/kernel/debug/gpio", false))
        o.put("dmesg_read", open("/dev/kmsg", false))
        for (perm in listOf("android.permission.REBOOT", "android.permission.DEVICE_POWER", "android.permission.WRITE_SECURE_SETTINGS",
                "android.permission.CHANGE_COMPONENT_ENABLED_STATE", "android.permission.READ_LOGS", "android.permission.MANAGE_USB"))
            o.put(perm.removePrefix("android.permission."), ctx.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED)
        o.put("serialno", try { val c = Class.forName("android.os.SystemProperties"); c.getMethod("get", String::class.java).invoke(null, "ro.serialno") } catch (e: Exception) { e.message })
        o.put("ctl_start_test", "not tried")
        return o
    }
}
