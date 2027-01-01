package org.h30ng.tool

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import java.net.Inet4Address
import java.net.NetworkInterface

/** Unit identity and unprivileged readings (no root needed). */
object Device {
    @Suppress("PrivateApi")
    fun prop(key: String, def: String = ""): String = try {
        val c = Class.forName("android.os.SystemProperties")
        (c.getMethod("get", String::class.java, String::class.java).invoke(null, key, def) as String)
    } catch (e: Exception) { def }

    val serial: String get() = prop("ro.serialno", "?")
    val unit: Int? get() = OwnUnits.NUMBERS[serial]
    val unitLabel: String get() = unit?.let { "Unit $it" } ?: "H30"
    val slot: String get() = prop("ro.boot.slot_suffix", "").removePrefix("_").ifEmpty { "?" }
    val build: String get() = prop("ro.build.display.id", "?")

    /** Hardware type, from the running device tree: the LT9211 display bridge is switched off on units with a direct (MIPI) panel. */
    val family: String by lazy {
        val n = java.io.File("/proc/device-tree/soc/i2c@c178000/lt9211@2d")
        when { !n.exists() -> if (build.contains("MIPI", ignoreCase = true)) "MIPI" else "LT9211"
            try { java.io.File(n, "status").readText().startsWith("disabled") } catch (e: Exception) { false } -> "MIPI"
            else -> "LT9211" }
    }

    class Battery(
        val present: Boolean, val percent: Int, val status: Int, val plugged: Int,
        val voltageMv: Int, val tempC: Float, val currentUa: Int, val chargeUah: Int,
    ) {
        val charging get() = status == BatteryManager.BATTERY_STATUS_CHARGING
        val full get() = status == BatteryManager.BATTERY_STATUS_FULL
        val source get() = when (plugged) {
            BatteryManager.BATTERY_PLUGGED_AC -> "Charger"
            BatteryManager.BATTERY_PLUGGED_USB -> "USB"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "Wireless"
            0 -> "Not plugged in"
            else -> "Plugged in"
        }
    }

    fun battery(ctx: Context): Battery {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val bm = ctx.getSystemService(BatteryManager::class.java)
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        return Battery(
            present = i?.getBooleanExtra(BatteryManager.EXTRA_PRESENT, false) ?: false,
            percent = if (level >= 0) level * 100 / scale.coerceAtLeast(1) else -1,
            status = i?.getIntExtra(BatteryManager.EXTRA_STATUS, 0) ?: 0,
            plugged = i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0,
            voltageMv = i?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0,
            tempC = (i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f,
            currentUa = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW),
            chargeUah = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER),
        )
    }

    /** IPv4 address of an interface, or null when it is down / has none. */
    fun ipv4(name: String): String? = try {
        NetworkInterface.getByName(name)?.takeIf { it.isUp }?.inetAddresses?.toList()
            ?.firstOrNull { it is Inet4Address }?.hostAddress
    } catch (e: Exception) { null }
}
