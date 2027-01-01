package org.h30ng.tool

import android.os.Environment
import android.os.storage.StorageManager
import android.util.Log
import java.io.File

/** Free room on the built-in storage and on an SD card. */
object Storage {
    class Room(val free: Long, val total: Long) {
        val low get() = total > 0 && (free < 2_000_000_000L || free < total / 20)
        val text get() = gb(free) + " GB free"
    }
    /** [room] null = there is a card, but Android can't use it as it is (state says why). */
    class Card(val state: Int, val room: Room?)

    fun gb(b: Long) = if (b < 10_000_000_000L) "%.1f".format(java.util.Locale.US, b / 1e9) else "${b / 1_000_000_000L}"
    private fun room(f: File) = Room(f.usableSpace, f.totalSpace)
    fun internal() = room(Environment.getDataDirectory())

    /** The SD card, or null when there is none. USB sticks don't count (hidden API: only that tells them apart). */
    fun card(): Card? = try {
        val sm = Local.ctx.getSystemService(StorageManager::class.java)
        val vols = StorageManager::class.java.getMethod("getVolumes").invoke(sm) as List<*>
        val sd = vols.filterNotNull().firstOrNull { v ->
            val d = v.javaClass.getMethod("getDisk").invoke(v)
            d != null && d.javaClass.getMethod("isSd").invoke(d) == true }
        if (sd != null) {
            val st = sd.javaClass.getMethod("getState").invoke(sd) as Int
            val path = sd.javaClass.getMethod("getPath").invoke(sd) as File?
            Card(st, if ((st == MOUNTED || st == READ_ONLY) && path != null) room(path).takeIf { it.total > 0 } else null)
        } else {
            // a card without a usable partition has a disk, but no volume
            val disks = StorageManager::class.java.getMethod("getDisks").invoke(sm) as List<*>
            if (disks.filterNotNull().any { it.javaClass.getMethod("isSd").invoke(it) == true }) Card(UNMOUNTABLE, null) else null
        }
    } catch (e: Exception) { Log.w(Local.TAG, "sd card: $e"); null }

    const val CHECKING = 1; const val MOUNTED = 2; const val READ_ONLY = 3; const val UNMOUNTABLE = 6      // VolumeInfo.STATE_…
}
