package org.h30ng.tool

import android.os.Handler
import android.os.Looper
import android.os.UpdateEngine
import android.os.UpdateEngineCallback
import android.util.Log
import org.h30ng.root.Main
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * H30NG boot patch: the unit's own boot image is patched, no boot image is shipped with the app.
 * assets/boot/index.json lists every boot image we know by size + SHA-256; a clean one has three files next to it:
 *   restore.gz              copy/insert list patched -> factory (BootDelta); factory -> patched is done by bin/h30patch
 *   payload.bin             first install on a factory unit: Android's updater reads the running slot, writes the OTHER slot
 * Any other image goes through bin/h30patch (the same program the package is built with): it patches only when every edit fits
 * exactly once, and keeps Magisk when that is installed. Its original is kept as backup/orig_*.img, listed in backup/local.json.
 * The factory image is kept in /data/system/h30ng/backup as soon as it can be read.
 * State lives here (not in the page) so an install survives page rebuilds.
 */
object BootInstall {
    class Img(val j: JSONObject) {
        val id: String get() = j.getString("id"); val build: String get() = j.getString("build"); val clean get() = j.getBoolean("clean")
        val size get() = j.getLong("size"); val sha: String get() = j.getString("sha256"); val reason: String get() = j.optString("reason")
        val patchedSize get() = j.getLong("patched_size"); val patchedSha: String get() = j.getString("patched_sha256")
        val kernel: String get() = j.optString("kernel")
    }
    /** An image patched on this controller itself (not in the index): its saved original and the result. */
    class Own(val j: JSONObject) {
        val sha: String get() = j.getString("sha256"); val size get() = j.getLong("size"); val patchedSha: String get() = j.getString("patched_sha256")
        val version: String get() = j.getString("version"); val magisk get() = j.optBoolean("magisk"); val build: String get() = j.optString("build")
        val file get() = File(BACKUP, "orig_${sha.take(16)}.img")
    }
    /** FITS / MAGISK: not in the index, but every edit of the boot patch fits (MAGISK: and Magisk is installed in it). */
    enum class Kind { FACTORY, PATCHED, MODIFIED, FITS, MAGISK, OTHER, UNREADABLE }
    class Content(val kind: Kind, val img: Img?, val label: String, val own: Own? = null, val sha: String = "", val size: Long = 0) {
        val patchable get() = kind == Kind.FACTORY || kind == Kind.FITS || kind == Kind.MAGISK || kind == Kind.PATCHED || img?.clean == true || own != null
        /** The original can be put back: from the index (rebuilt or kept) or the copy made when it was patched here. */
        val restorable get() = img?.clean == true || own != null && own.file.length() == own.size
    }

    private val index by lazy { JSONObject(Local.ctx.assets.open("boot/index.json").bufferedReader().readText()) }
    /** Version of the boot patch inside this app. */
    val patchVersion: String get() = index.getString("version")
    val images by lazy { index.getJSONArray("images").let { a -> (0 until a.length()).map { Img(a.getJSONObject(it)) } } }

    /** The known clean image that belongs to the running Android (build id + exact kernel), or why there is none. */
    fun candidate(): Pair<Img?, String> {
        val build = Main.prop("ro.build.display.id")
        // A rooted boot image has the same kernel version, but doesn't match the updater package: that goes through rooted() / installCopy().
        if (overwritten()) return null to if (rooted()) "Magisk was installed or updated after H30NG, which removed the boot patch. Reinstall it in this slot; Magisk is kept."
            else "The boot image of this slot was changed after the H30NG boot patch. Installation from this slot is not possible."
        if (rooted()) return null to "Magisk is installed. H30NG requires root access once. Magisk is kept."
        val same = images.filter { it.build == build }
        if (same.isEmpty()) return null to "Unknown Android version ($build). Its boot image can only be verified with root access (Magisk)."
        val kernel = try { File("/proc/version").readText().trim() } catch (e: Exception) { "" }
        same.firstOrNull { it.clean && it.kernel == kernel }?.let { return it to "" }
        return null to (same.firstOrNull { !it.clean }?.reason?.let { "Not possible from this slot: $it." } ?: "Unknown boot image. It can only be verified with root access (Magisk).")
    }
    /** Our switch pins are in the running device tree, but our services don't run: something (Magisk's installer) rewrote the boot image after our patch. */
    fun overwritten() = runningVersion() == null && File("/proc/device-tree/soc/pinctrl@03000000/skydroid_gpio_default/radio_off").exists()
    /** Magisk runs, H30NG's boot patch doesn't. */
    fun rooted() = runningVersion() == null && suPath() != null
    private fun suPath() = (listOf("/sbin/su") + (System.getenv("PATH") ?: "").split(":").map { "$it/su" }).firstOrNull { File(it).exists() }

    /** Magisk's app is only the small placeholder (its full app is fetched from the internet when it's first opened): it can't show the root question. */
    fun magiskAppIncomplete() = try { File(Local.ctx.packageManager.getApplicationInfo("com.topjohnwu.magisk", 0).sourceDir).length() < 1_000_000 } catch (e: Exception) { false }

    /** Asks Magisk for root once, only to open the boot, system and vendor partitions for the app (until the next restart). */
    fun askRoot(): Boolean {
        val su = suPath() ?: return false
        val cmd = "for p in boot_a boot_b system_a system_b vendor_a vendor_b; do L=\$(readlink -f /dev/block/bootdevice/by-name/\$p) && chown 1000:1000 \$L && chmod 0660 \$L; done"
        return try {
            val p = ProcessBuilder(su, "-c", cmd).redirectErrorStream(true).start(); p.outputStream.close()
            val t = Thread { Log.i(Local.TAG, "root: " + p.inputStream.bufferedReader().readText().take(500)) }.apply { start() }
            if (!p.waitFor(90, java.util.concurrent.TimeUnit.SECONDS)) p.destroy(); t.join(1000); bootAccess()
        } catch (e: Exception) { Log.w(Local.TAG, "root: $e"); false }
    }

    // ---- images outside the index ----
    private val LOCAL get() = File(BACKUP, "local.json")
    private fun owns(): List<Own> = try { org.json.JSONArray(LOCAL.readText()).let { a -> (0 until a.length()).map { Own(a.getJSONObject(it)) } } } catch (e: Exception) { emptyList() }
    @Synchronized private fun addOwn(o: Own) {
        val a = org.json.JSONArray(); (owns().filter { it.patchedSha != o.patchedSha } + o).forEach { a.put(it.j) }
        val t = File(LOCAL.path + ".tmp"); java.io.FileOutputStream(t).use { it.write(a.toString(1).toByteArray()); it.fd.sync() }; check(t.renameTo(LOCAL)) { "could not store local.json" }
    }
    /** Runs the patcher; its key=value lines. "ok" = 1 when everything fits, else "error". */
    private fun patcher(vararg a: String): Map<String, String> = try {
        val p = ProcessBuilder(listOf(Local.bin("h30patch").path) + a).redirectErrorStream(true).start(); p.outputStream.close()
        val m = p.inputStream.bufferedReader().readLines().filter { '=' in it }.associate { it.substringBefore("=") to it.substringAfter("=") }
        p.waitFor(); if (m["ok"] == "1" || "error" in m) m else m + ("error" to "the patcher stopped (${p.exitValue()})")
    } catch (e: Exception) { mapOf("error" to "$e") }
    enum class Phase { IDLE, PREPARING, RUNNING, DONE, FAILED }

    @Volatile var phase = Phase.IDLE; private set
    @Volatile var message = ""; private set
    @Volatile var percent = 0f; private set
    /** 0 prepare, 1 write, 2 check, 3 finish, 4 done (the steps shown in the Boot card). */
    @Volatile var step = 0; private set
    /** 0..1 over all steps; weights from a real installation (write ~2.5 min, check ~70 s, the rest seconds). */
    @Volatile var overall = 0f; private set
    @Volatile var startedMs = 0L; private set
    @Volatile var targetSlot = -1; private set
    val STEPS = listOf("Prepare", "Write", "Check", "Finish")
    private var W = floatArrayOf(0.02f, 0.70f, 0.25f, 0.03f)   // updater; writeDirect() uses its own weights

    /** Seconds left, estimated from the progress so far (null until there is enough to go on). */
    fun secondsLeft(): Int? {
        if (startedMs == 0L || overall < 0.04f || overall >= 1f) return null
        val el = (System.currentTimeMillis() - startedMs) / 1000f
        return (el * (1 - overall) / overall).toInt()
    }
    private fun progress(st: Int, pct: Float) {
        step = st; var o = 0f
        for (i in 0 until minOf(st, 4)) o += W[i]
        if (st < 4) o += W[st] * pct.coerceIn(0f, 1f)
        overall = maxOf(overall, minOf(o, 1f))       // never jumps back
    }
    private val listeners = mutableListOf<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private var engine: UpdateEngine? = null
    @Volatile private var bound = false

    fun listen(l: () -> Unit) { synchronized(listeners) { listeners.add(l) } }
    fun unlisten(l: () -> Unit) { synchronized(listeners) { listeners.remove(l) } }
    private fun changed(p: Phase, msg: String, pct: Float = percent) {
        phase = p; message = msg; percent = pct
        Log.i(Local.TAG, "boot install: $p $msg ${(pct * 100).toInt()}%")
        main.post { synchronized(listeners) { listeners.toList() }.forEach { it() } }
    }

    private fun dev(slot: Int) = File("/dev/block/bootdevice/by-name/boot_" + if (slot == 0) "a" else "b")
    /** The app can read and write both boot partitions: only while the H30NG boot patch runs. */
    fun bootAccess() = (0..1).all { dev(it).canRead() && dev(it).canWrite() }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun shaOf(f: File, size: Long, onProgress: (Float) -> Unit = {}): String {
        val md = MessageDigest.getInstance("SHA-256"); val buf = ByteArray(1 shl 20); var pos = 0L
        f.inputStream().use { inp -> while (pos < size) { val n = inp.read(buf, 0, minOf(buf.size.toLong(), size - pos).toInt()); if (n < 0) break
            md.update(buf, 0, n); pos += n; onProgress(pos.toFloat() / size) } }
        return hex(md.digest())
    }
    /** Size of the boot image at the start of f (header version 0: page + kernel + ramdisk + second), 0 if there is none. */
    private fun imageSize(f: File): Long {
        val h = ByteArray(48); f.inputStream().use { i -> var n = 0; while (n < 48) { val r = i.read(h, n, 48 - n); if (r < 0) return 0; n += r } }
        if (String(h, 0, 8, Charsets.US_ASCII) != "ANDROID!") return 0
        val b = java.nio.ByteBuffer.wrap(h).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val pg = b.getInt(36).toLong(); if (pg != 4096L) return 0
        fun up(v: Int) = (v.toLong() + pg - 1) / pg * pg
        val n = pg + up(b.getInt(8)) + up(b.getInt(16)) + up(b.getInt(24))
        return if (n in pg..(64L shl 20)) n else 0
    }
    private fun identify(f: File): Content {
        val size = imageSize(f); if (size == 0L) return Content(Kind.OTHER, null, "no boot image")
        val sha = shaOf(f, size)
        for (m in images) {
            if (m.sha == sha && m.clean) return Content(Kind.FACTORY, m, "factory boot image")
            if (m.clean && m.patchedSha == sha) return Content(Kind.PATCHED, m, "H30NG boot patch $patchVersion")
            m.j.optJSONArray("older")?.let { a -> for (i in 0 until a.length()) if (a.getJSONObject(i).getString("sha256") == sha)
                return Content(Kind.OTHER, m, "H30NG boot patch ${a.getJSONObject(i).getString("version")}") }
        }
        owns().lastOrNull { it.patchedSha == sha }?.let { o ->
            return Content(if (o.version == patchVersion) Kind.PATCHED else Kind.OTHER, null, "H30NG boot patch ${o.version}" + if (o.magisk) " with Magisk" else "", o, sha, size) }
        val c = patcher("check", f.path, Device.family)
        return when {
            c["ok"] != "1" -> Content(Kind.OTHER, null, "other boot image: ${c["error"]}", sha = sha, size = size)
            c["layout"] == "magisk" -> Content(Kind.MAGISK, null, "boot image with Magisk", sha = sha, size = size)
            else -> Content(Kind.FITS, null, "unknown boot image, patch compatible", sha = sha, size = size)
        }
    }
    /** What a slot's boot partition holds (reads ~55 MB). */
    fun content(slot: Int): Content = try {
        if (!dev(slot).canRead()) Content(Kind.UNREADABLE, null, "") else identify(dev(slot)).let { c ->
            if (c.kind == Kind.OTHER && slot == BootHal.current()) runningVersion()?.let { Content(Kind.OTHER, c.img, "H30NG boot patch $it", c.own, c.sha, c.size) } ?: c else c }
    } catch (e: Exception) { Log.w(Local.TAG, "slot content: $e"); Content(Kind.UNREADABLE, null, "") }

    // ---- factory images kept on the unit ----
    private val BACKUP = File("/data/system/h30ng/backup")
    private fun backupFile(m: Img) = File(BACKUP, "boot_${m.id}.img")
    fun hasBackup(m: Img) = backupFile(m).length() == m.size
    fun backups() = images.filter { it.clean && hasBackup(it) }

    /** Factory image of m into out: from a slot that holds it (or its patched form), else from the backup. Verified. */
    private fun factoryTo(m: Img, out: File) {
        val tmp = File(out.path + ".tmp"); tmp.parentFile?.mkdirs()
        val from = (0..1).map { it to content(it) }.firstOrNull { it.second.img?.id == m.id && it.second.kind in listOf(Kind.FACTORY, Kind.PATCHED) }
        when {
            from != null && from.second.kind == Kind.PATCHED -> asset(m, "restore").use { BootDelta.apply(dev(from.first), it, tmp) }
            from != null -> copy(dev(from.first), tmp, m.size)
            hasBackup(m) -> copy(backupFile(m), tmp, m.size)
            else -> throw IllegalStateException("the original boot image is not stored on this controller (import it first)")
        }
        if (tmp.length() != m.size || shaOf(tmp, m.size) != m.sha) { tmp.delete(); throw IllegalStateException("the original boot image could not be verified") }
        if (!tmp.renameTo(out)) throw IllegalStateException("could not store ${out.name}")
    }
    private fun asset(m: Img, which: String) = Local.ctx.assets.open("boot/${m.id}/$which.gz")
    private fun copy(src: File, dst: File, size: Long) {
        val buf = ByteArray(1 shl 20); var pos = 0L
        src.inputStream().use { i -> java.io.FileOutputStream(dst).use { o ->
            while (pos < size) { val n = i.read(buf, 0, minOf(buf.size.toLong(), size - pos).toInt()); if (n < 0) break; o.write(buf, 0, n); pos += n }
            o.fd.sync() } }
    }
    /** Keep the factory image of whatever the slots hold (once; ~55 MB per Android version). */
    @Synchronized fun ensureBackups() {
        if (!bootAccess() || phase == Phase.PREPARING || phase == Phase.RUNNING) return
        for (s in 0..1) { val c = content(s); val m = c.img ?: continue
            if (c.kind in listOf(Kind.FACTORY, Kind.PATCHED) && !hasBackup(m)) try { factoryTo(m, backupFile(m)); Log.i(Local.TAG, "boot backup ${m.id}") } catch (e: Exception) { Log.w(Local.TAG, "boot backup: $e") } }
    }
    /** A boot image file chosen by the user: only a known factory image is accepted. */
    fun importBackup(uri: android.net.Uri): String {
        BACKUP.mkdirs(); val tmp = File(BACKUP, "import.tmp")
        try {
            var n = 0L
            Local.ctx.contentResolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { o -> val b = ByteArray(1 shl 16)
                while (true) { val r = i.read(b); if (r < 0) break; n += r; if (n > (64L shl 20)) throw IllegalStateException("file too large for a boot image"); o.write(b, 0, r) } } }
            val c = identify(tmp)
            if (c.kind != Kind.FACTORY) return "Not imported: unknown factory boot image."
            java.io.RandomAccessFile(tmp, "rw").use { it.setLength(c.img!!.size) }
            tmp.renameTo(backupFile(c.img!!)); return "Imported: factory boot image of ${c.img.build}"
        } catch (e: Exception) { return "Import failed: ${e.message}" } finally { tmp.delete() }
    }
    fun exportBackup(m: Img): String = try {
        val d = File("/data/media/0/Download"); val f = File(d, "H30_boot_${m.build}.img")
        val v = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS).let { File(it, f.name) }
        copy(backupFile(m), v, m.size); if (shaOf(v, m.size) == m.sha) "Saved in Downloads: ${v.name}" else "The copy could not be verified"
    } catch (e: Exception) { "Export failed: ${e.message}" }

    /** Images that may go into a slot: only those of the Android version that slot holds. */
    fun fits(slot: Int, c: Content?): Img? {
        if (c?.img?.clean == true) return c.img
        return if (slot == BootHal.current()) candidate().first else null
    }

    /** Patch (or restore the factory image of) a slot. Needs bootAccess(). Doesn't change which slot boots next. */
    fun writeSlot(m: Img, patched: Boolean, slot: Int) {
        if (phase == Phase.PREPARING || phase == Phase.RUNNING) return
        W = floatArrayOf(0.30f, 0.35f, 0.32f, 0.03f)
        val label = if (patched) "H30NG boot patch $patchVersion" else "original boot image"
        overall = 0f; startedMs = System.currentTimeMillis(); targetSlot = slot; progress(0, 0f)
        changed(Phase.PREPARING, "Preparing: checking the original boot image", 0f)
        Thread {
            val t = slotName(slot); var writing = false; val work = File(BACKUP, "write.img")
            try {
                if (!hasBackup(m) || shaOf(backupFile(m), m.size) != m.sha) factoryTo(m, backupFile(m))
                progress(0, 0.5f)
                val src = if (patched) { patch(backupFile(m), work); work } else backupFile(m)
                val size = if (patched) m.patchedSize else m.size; val sha = if (patched) m.patchedSha else m.sha
                if (src.length() != size || shaOf(src, size) != sha) throw IllegalStateException("the $label could not be verified, nothing was written")
                progress(0, 1f); writing = true
                java.io.RandomAccessFile(dev(slot), "rw").use { f -> src.inputStream().use { inp ->
                    val buf = ByteArray(1 shl 20); var done = 0L
                    while (true) { val n = inp.read(buf); if (n < 0) break; f.write(buf, 0, n); done += n
                        progress(1, done.toFloat() / size); if (done % (4 shl 20) == 0L) changed(Phase.RUNNING, "Writing the $label to slot $t", done.toFloat() / size) }
                    f.fd.sync() } }
                evict(dev(slot)); val back = shaOf(dev(slot), size) { p -> progress(2, p); if ((p * 50).toInt() % 5 == 0) changed(Phase.RUNNING, "Verifying slot $t", p) }
                if (back != sha) { changed(Phase.FAILED, "Verification of slot $t failed. Write it again before use"); return@Thread }
                progress(4, 1f)
                val how = if (slot == BootHal.current()) "It becomes active after the next restart." else "To activate it, select slot $t for the next boot and restart."
                changed(Phase.DONE, "Slot $t now has the $label (verified). $how", 1f)
            } catch (x: Exception) {
                changed(Phase.FAILED, (if (writing) "Writing slot $t failed, write it again before using it: " else "Nothing was written: ") + (x.message ?: x))
            } finally { work.delete() }
        }.start()
    }

    /** Patches a boot image file with the parts in this app. */
    private fun patch(src: File, out: File): Map<String, String> {
        val kit = listOf("own", "magisk").map { n -> File(BACKUP, "$n.gz").also { f ->
            Local.ctx.assets.open("boot/kit/$n.gz").use { i -> f.outputStream().use { i.copyTo(it) } }
            check(shaOf(f, f.length()) == index.getJSONObject("kit").getString(n)) { "the boot patch in this app is corrupted" } } }
        val r = patcher("patch", src.path, Device.family, kit[0].path, kit[1].path, out.path); kit.forEach { it.delete() }
        check(r["ok"] == "1") { "the boot patch is not compatible: ${r["error"]}" }; return r
    }
    /** An image that isn't in the index: save it, patch it here and write it; or put its saved original back. Same steps as writeSlot().
     *  copy = also copy the running Android (system + vendor) into that slot and start from it next: the first install with Magisk. */
    fun writeOwn(c: Content, patched: Boolean, slot: Int, copy: Boolean = false) {
        if (phase == Phase.PREPARING || phase == Phase.RUNNING) return
        W = if (copy) floatArrayOf(0.06f, 0.62f, 0.31f, 0.01f) else floatArrayOf(0.50f, 0.25f, 0.23f, 0.02f)
        val label = if (patched) "H30NG boot patch $patchVersion" else "original boot image"
        overall = 0f; startedMs = System.currentTimeMillis(); targetSlot = slot; progress(0, 0f)
        changed(Phase.PREPARING, "Preparing: saving and checking the original boot image", 0f)
        Thread {
            val t = slotName(slot); val cur = BootHal.current(); var writing = false; val work = File(BACKUP, "write.img")
            try {
                BACKUP.mkdirs()
                val from = if (copy) cur else slot; val o = c.own; val osha = o?.sha ?: c.sha; val osize = o?.size ?: c.size
                val orig = File(BACKUP, "orig_${osha.take(16)}.img")
                if (orig.length() != osize) {
                    check(o == null) { "the original boot image of slot $t is no longer stored on this controller" }
                    val tmp = File(orig.path + ".tmp"); copy(dev(from), tmp, osize); check(tmp.renameTo(orig)) { "could not save the original boot image" }
                }
                check(shaOf(orig, osize) == osha) { "the saved original boot image is corrupted" }
                progress(0, 0.3f)
                var src = orig
                if (patched) {
                    changed(Phase.PREPARING, "Preparing: patching the boot image", 0f)
                    val r = patch(orig, work)
                    src = work
                    addOwn(Own(JSONObject().put("sha256", osha).put("size", osize).put("patched_sha256", shaOf(work, work.length())).put("version", patchVersion)
                        .put("magisk", r["layout"] == "magisk").put("kernel", r["kernel"]).put("build", if (from == cur) Main.prop("ro.build.display.id") else "")))
                }
                val size = src.length(); val sha = shaOf(src, size)
                progress(0, 1f)
                class Part(val name: String, val from: File, val to: File, val size: Long)
                val parts = if (!copy) emptyList() else listOf("system", "vendor").map { n ->
                    val a = File("/dev/block/bootdevice/by-name/${n}_" + slotName(cur).lowercase()); val b = File("/dev/block/bootdevice/by-name/${n}_" + slotName(slot).lowercase())
                    val sa = blockSize(a); check(sa > 0 && blockSize(b) == sa) { "the $n partitions differ in size" }; Part(n, a, b, sa) }
                val total = parts.map { it.size }.sum() + size; var before = 0L; val shas = HashMap<String, String>()
                check(slot != cur || !copy)
                for (p in parts + Part("boot image", src, dev(slot), size)) {
                    writing = true
                    shas[p.name] = write(p.from, p.to, p.size) { d -> progress(1, (before + d).toFloat() / total)
                        changed(Phase.RUNNING, "Writing slot $t: " + if (p.name == "boot image") "the $label" else "a copy of the Android system (${p.name})", (before + d).toFloat() / total) }
                    before += p.size
                }
                check(shas["boot image"] == sha) { "the boot image changed while writing" }
                before = 0
                for (p in parts + Part("boot image", src, dev(slot), size)) {
                    var last = 0
                    evict(p.to); val back = shaOf(p.to, p.size) { x -> progress(2, (before + x * p.size) / total); val n = (x * 20).toInt(); if (n != last) { last = n; changed(Phase.RUNNING, "Verifying slot $t (${p.name})", x) } }
                    if (back != shas[p.name]) { changed(Phase.FAILED, "Verification of slot $t (${p.name}) failed. Install again before use"); return@Thread }
                    before += p.size
                }
                progress(3, 0.5f)
                if (copy) { val r = Slots.setNext(slot); check(r.optBoolean("ok")) { "slot $t was written and verified, but could not be selected for the next boot: ${r.optString("error")}" }; done(); return@Thread }
                progress(4, 1f)
                changed(Phase.DONE, "Slot $t now has the $label (verified). " + if (slot == cur) "It becomes active after the next restart." else "To activate it, select slot $t for the next boot and restart.", 1f)
            } catch (x: Exception) {
                changed(Phase.FAILED, (if (writing) "Slot $t is not ready, install again before using it: " else "Nothing was written: ") + (x.message ?: x))
            } finally { work.delete() }
        }.start()
    }
    /** Read back from the storage itself, not from memory. */
    private fun evict(f: File) = patcher("evict", f.path).let { check(it["ok"] == "1") { "verification failed: ${it["error"]}" } }
    private fun blockSize(f: File) = java.io.RandomAccessFile(f, "r").use { android.system.Os.lseek(it.fd, 0, android.system.OsConstants.SEEK_END) }
    /** Copies size bytes over a partition, synced; SHA-256 of what was read. */
    private fun write(src: File, dst: File, size: Long, onProgress: (Long) -> Unit): String {
        val md = MessageDigest.getInstance("SHA-256"); val buf = ByteArray(4 shl 20); var pos = 0L; var said = 0L
        java.io.RandomAccessFile(dst, "rw").use { o -> src.inputStream().use { i ->
            while (pos < size) { val n = i.read(buf, 0, minOf(buf.size.toLong(), size - pos).toInt()); if (n < 0) throw IllegalStateException("${src.name} is shorter than expected")
                md.update(buf, 0, n); o.write(buf, 0, n); pos += n
                if (pos - said >= (64L shl 20)) { o.fd.sync(); said = pos; onProgress(pos) } }
            o.fd.sync() } }
        return hex(md.digest())
    }

    private fun marker(): Map<String, String> = try {
        val m = File("/data/system/h30ng/running_boot").readText().trim().split(" ").associate { it.substringBefore("=") to it.substringAfter("=") }
        if (m["boot_id"] == File("/proc/sys/kernel/random/boot_id").readText().trim()) m else emptyMap()
    } catch (e: Exception) { emptyMap() }
    /** Version of the boot patch this boot runs, or null (marker written by h30ng_boot.sh, tied to this boot). */
    fun runningVersion(): String? = marker()["version"]
    /** What the running boot patch supports; the app asks for features, not versions. */
    fun has(feature: String): Boolean {
        val m = marker(); val v = m["version"] ?: return false
        return feature in (m["features"]?.split(",") ?: if (v.startsWith("mipi-")) listOf("pins", "pd", "logo", "bootanim", "bootpart") else emptyList())
    }

    /** First install on a factory unit (no boot partition access yet): updater, into the other slot. */
    fun install(m: Img, targetSlot: Int) {
        if (phase == Phase.PREPARING || phase == Phase.RUNNING) return
        W = floatArrayOf(0.02f, 0.70f, 0.25f, 0.03f)
        overall = 0f; startedMs = System.currentTimeMillis(); this.targetSlot = targetSlot; progress(0, 0f)
        changed(Phase.PREPARING, "Preparing the package…", 0f)
        Thread {
            try {
                val dir = File(Local.ctx.filesDir, "ota").apply { mkdirs(); setExecutable(true, false) }
                val f = File(dir, "payload.bin")
                Local.ctx.assets.open("boot/${m.id}/payload.bin").use { i -> f.outputStream().use { i.copyTo(it) } }
                f.setReadable(true, false)
                val sha = MessageDigest.getInstance("SHA-256").let { md -> f.inputStream().use { s -> val b = ByteArray(1 shl 16)
                    while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } }; md.digest().joinToString("") { "%02x".format(it) } }
                if (sha != m.j.getJSONObject("payload").getString("sha256")) { changed(Phase.FAILED, "Package corrupted (checksum mismatch)"); return@Thread }
                progress(0, 1f)
                val e = engine ?: UpdateEngine().also { engine = it }
                if (!bound) { e.bind(callback); bound = true }
                try { e.resetStatus() } catch (x: Exception) { }
                val headers = m.j.getJSONObject("payload").getJSONArray("headers").let { a -> Array(a.length()) { a.getString(it) } }
                e.applyPayload("file://${f.path}", 0, f.length(), headers)
                changed(Phase.RUNNING, "Starting the updater…", 0f)
            } catch (x: Exception) {
                changed(Phase.FAILED, "Could not start: ${x.message ?: x}")
            }
        }.start()
    }

    /** update_engine status codes (UpdateEngine.UpdateStatusConstants): 3 downloading (= writing the target slot),
     *  4 verifying (reads back the whole slot), 5 finalizing (selects the slot), 6 updated, needs reboot. */
    private val callback = object : UpdateEngineCallback() {
        override fun onStatusUpdate(status: Int, pct: Float) {
            if (targetSlot < 0) targetSlot = 1 - BootHal.current()
            if (startedMs == 0L && status in 3..5) startedMs = System.currentTimeMillis()   // picked up a running install
            val t = slotName(targetSlot)
            when (status) {
                3 -> { progress(1, pct); changed(Phase.RUNNING, "Writing slot $t: boot image, then a copy of the Android system", pct) }
                4 -> { progress(2, pct); changed(Phase.RUNNING, "Verifying slot $t", pct) }
                5 -> { progress(3, pct); changed(Phase.RUNNING, "Finishing: selecting slot $t for the next boot", pct) }
                6 -> { progress(4, 1f); if (phase != Phase.DONE) done() }
            }
        }
        override fun onPayloadApplicationComplete(errorCode: Int) {
            if (errorCode == 0) done() else changed(Phase.FAILED, "The updater stopped with error $errorCode${errorHint(errorCode)}")
        }
    }
    private fun done() {
        progress(4, 1f)
        Local.ctx.getSharedPreferences("h30ng", 0).edit().putInt("next_slot_" + Slots.bootId(), targetSlot).apply()
        changed(Phase.DONE, "Installed in slot ${slotName(targetSlot)}. Restart to activate it. Slot ${slotName(1 - targetSlot)} remains unchanged.", 1f)
    }

    /** Connect to the updater when the Boot card opens: it reports its current state, so an install that is still
     *  running (app restarted meanwhile) shows up again. */
    fun attach() {
        if (phase != Phase.IDLE || engine != null) return
        Thread { try { engine = UpdateEngine().also { it.bind(callback); bound = true } } catch (e: Exception) { Log.w(Local.TAG, "updater: $e") } }.start()
    }

    /** Test hook only (am start … --ez install_demo true): plays a fake install through the display, writes nothing. */
    fun demo() {
        if (phase == Phase.PREPARING || phase == Phase.RUNNING) return
        Thread {
            targetSlot = 1 - BootHal.current(); overall = 0f; startedMs = System.currentTimeMillis()
            progress(0, 0f); changed(Phase.PREPARING, "Preparing the package… (demo)", 0f); Thread.sleep(1500); progress(0, 1f)
            for (i in 0..20) { callback.onStatusUpdate(3, i / 20f); Thread.sleep(700) }
            for (i in 0..10) { callback.onStatusUpdate(4, i / 10f); Thread.sleep(700) }
            callback.onStatusUpdate(5, 0.5f); Thread.sleep(800)
            phase = Phase.IDLE; changed(Phase.IDLE, "")              // demo: back to the normal card, no "installed" claim
        }.start()
    }

    private fun slotName(i: Int) = if (i == 0) "A" else "B"
    private fun errorHint(code: Int) = when (code) {
        15, 20, 28, 47 -> ": the boot image or Android system of this slot was modified and does not match. The active slot was not changed; the other slot requires a new installation."
        else -> " (details: logcat update_engine)"
    }
}
