package org.h30ng.tool

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Boot screen builder (Kotlin port of src/bootscreen/mkbootscreen.py; formats in docs/BOOT_SCREEN.md):
 * - logo partition, bottom-up BMP with a 54-byte header; the bootloader shows its built-in Android logo for any other format:
 *     MIPI    1200x1920, 32 bpp B G R ff, the landscape picture turned 90° CCW (Skydroid's own logo)
 *     LT9211  1919x1200, 24 bpp, the landscape picture upside down (1200x1920 is refused)
 * - bootanimation.zip: STORED, desc.txt "1920 1200 1" + "p 0 0 part0", one PNG frame.
 */
object BootScreen {
    const val W = 1920; const val H = 1200

    fun fit(src: Bitmap, cover: Boolean, bg: Int = Color.BLACK): Bitmap {
        val out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(out); c.drawColor(bg)
        val s = if (cover) maxOf(W.toFloat() / src.width, H.toFloat() / src.height) else minOf(W.toFloat() / src.width, H.toFloat() / src.height)
        val nw = src.width * s; val nh = src.height * s
        c.drawBitmap(src, null, RectF((W - nw) / 2, (H - nh) / 2, (W + nw) / 2, (H + nh) / 2), Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    /** Logo format of this controller's bootloader. */
    val landscape get() = Device.family == "LT9211"
    val LW get() = if (landscape) 1919 else H
    val LH get() = if (landscape) H else W
    val LBPP get() = if (landscape) 24 else 32

    /** A picture that needs no fitting: a logo saved with H30NG goes back exactly as it was. */
    fun exactLogo(b: Bitmap) = b.width == LW && b.height == LH
    fun turn(b: Bitmap, deg: Float): Bitmap = Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(deg) }, true)

    /** The picture as the logo partition wants it. */
    fun logoPicture(src: Bitmap, cover: Boolean): Bitmap = when {
        landscape -> turn(if (exactLogo(src)) src else Bitmap.createBitmap(fit(src, cover), 0, 0, LW, LH), 180f)
        exactLogo(src) -> src
        else -> turn(fit(src, cover), -90f)      // negative = counter-clockwise
    }
    /** A stored logo the way it looks on the screen (MIPI: portrait panel, stored 90° counter-clockwise; LT9211: upside down). */
    fun upright(b: Bitmap) = turn(b, if (landscape) 180f else 90f)
    fun logoBmp(p: Bitmap): ByteArray {
        val pw = p.width; val ph = p.height; val n = LBPP / 8; val stride = (pw * n + 3) / 4 * 4
        check(pw == LW && ph == LH) { "wrong logo size $pw × $ph" }
        val raw = ByteArray(stride * ph); val row = IntArray(pw)
        for (y in 0 until ph) {
            p.getPixels(row, 0, pw, 0, y, pw, 1)
            var o = (ph - 1 - y) * stride                     // bottom-up
            for (px in row) {
                raw[o] = px.toByte(); raw[o + 1] = (px shr 8).toByte(); raw[o + 2] = (px shr 16).toByte()
                if (n == 4) raw[o + 3] = 0xff.toByte()
                o += n
            }
        }
        val ppm = if (landscape) 3780 else 2835
        val h = ByteBuffer.allocate(54).order(ByteOrder.LITTLE_ENDIAN)
        h.put('B'.code.toByte()).put('M'.code.toByte()).putInt(54 + raw.size).putShort(0).putShort(0).putInt(54)
        h.putInt(40).putInt(pw).putInt(ph).putShort(1).putShort((n * 8).toShort()).putInt(0).putInt(0).putInt(ppm).putInt(ppm).putInt(0).putInt(0)
        return h.array() + raw
    }

    fun bootZip(frame: Bitmap): ByteArray {
        val png = ByteArrayOutputStream().also { frame.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val bo = ByteArrayOutputStream()
        ZipOutputStream(bo).use { z ->
            fun stored(name: String, data: ByteArray) {
                val e = ZipEntry(name); e.method = ZipEntry.STORED; e.size = data.size.toLong(); e.compressedSize = data.size.toLong()
                e.crc = CRC32().also { it.update(data) }.value
                z.putNextEntry(e); z.write(data); z.closeEntry()
            }
            stored("desc.txt", "$W $H 1\np 0 0 part0\n".toByteArray())
            stored("part0/0000.png", png)
        }
        return bo.toByteArray()
    }
}


/**
 * Boot screens without root (needs the H30NG boot patch: its boot service hands the logo partition to the system user,
 * and from mipi-2 on puts /data/system/h30ng/bootanimation.zip in front of the system animation at boot).
 */
object BootScreenLocal {
    const val LOGO = "/dev/block/bootdevice/by-name/logo"
    val DIR = File("/data/system/h30ng")
    val ANIM = File(DIR, "bootanimation.zip")
    /** The stored logo is in the format this controller's bootloader shows (BootScreen.LW/LH/LBPP), and its size. */
    var logoFormatOk = false; private set
    var logoSize = ""; private set

    fun logoAccess() = File(LOGO).canRead() && File(LOGO).canWrite()
    fun animSupported() = BootInstall.has("oemanim")

    /** The current power-on logo, decoded from the BMP at the start of the logo partition (24/32 bpp, either row order). */
    fun currentLogo(step: Int = 2): Bitmap? = try {           // half resolution is plenty for a preview
        java.io.RandomAccessFile(LOGO, "r").use { f ->
            val h = ByteArray(54); f.readFully(h)
            val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
            if (h[0] != 'B'.code.toByte() || h[1] != 'M'.code.toByte()) return null
            val off = b.getInt(10); val w = b.getInt(18); val hh = b.getInt(22); val bpp = b.getShort(28).toInt()
            val height = Math.abs(hh); val bottomUp = hh > 0; val bytes = bpp / 8
            logoFormatOk = w == BootScreen.LW && height == BootScreen.LH && bpp == BootScreen.LBPP; logoSize = "$w × $height"
            if (w <= 0 || height <= 0 || w > 4096 || height > 4096 || (bytes != 3 && bytes != 4)) return null
            val stride = (w * bytes + 3) / 4 * 4
            val out = Bitmap.createBitmap(w / step, height / step, Bitmap.Config.ARGB_8888)
            val row = ByteArray(stride); val px = IntArray(w / step)
            for (y in 0 until height / step) {
                val srcY = y * step; val fileRow = if (bottomUp) height - 1 - srcY else srcY
                f.seek(off.toLong() + fileRow.toLong() * stride); f.readFully(row)
                for (x in 0 until w / step) { val i = x * step * bytes
                    px[x] = Color.rgb(row[i + 2].toInt() and 255, row[i + 1].toInt() and 255, row[i].toInt() and 255) }
                out.setPixels(px, 0, w / step, 0, y, w / step, 1)
            }
            if (logoFormatOk) BootScreen.upright(out) else out      // as it looks on the screen
        }
    } catch (e: Exception) { null }

    /** The boot animation Android shows: the app's own when there is one, else the system/oem one. */
    fun animFile(): File = when {
        ANIM.exists() && animSupported() -> ANIM
        File("/oem/media/bootanimation.zip").exists() -> File("/oem/media/bootanimation.zip")
        else -> File("/system/media/bootanimation.zip")
    }
    private val FRAME = Regex("part\\d+/.*\\.(png|jpg)", RegexOption.IGNORE_CASE)
    private fun frameNames(z: java.util.zip.ZipFile) = z.entries().toList().map { it.name }.filter { FRAME.matches(it) }.sorted()
    class Anim(val frames: List<Bitmap>, val total: Int, val fps: Int, val w: Int, val h: Int)
    /** Frames for the preview (small, at most 40). */
    fun readAnim(f: File): Anim? = try {
        java.util.zip.ZipFile(f).use { z ->
            val d = z.getInputStream(z.getEntry("desc.txt")).bufferedReader().readLine().trim().split(Regex("\\s+")).map { it.toInt() }
            val names = frameNames(z); val o = BitmapFactory.Options().apply { inSampleSize = 4; inPreferredConfig = Bitmap.Config.RGB_565 }
            Anim(names.take(40).mapNotNull { n -> z.getInputStream(z.getEntry(n)).use { BitmapFactory.decodeStream(it, null, o) } }, names.size, d[2].coerceIn(1, 60), d[0], d[1])
        }
    } catch (e: Exception) { null }

    /** Saves to Pictures/H30NG: the logo as PNG; the animation as its frames plus the .zip that can be put back. */
    private fun outDir() = File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_PICTURES), "H30NG").apply { mkdirs() }
    private fun stamp() = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
    private fun scan(l: List<File>) = android.media.MediaScannerConnection.scanFile(Local.ctx, l.map { it.path }.toTypedArray(), null, null)
    fun saveLogo(): String {
        val b = currentLogo(1) ?: throw IllegalStateException("the logo partition contains no image")
        val f = File(outDir(), "power_on_logo_${stamp()}.png"); FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        scan(listOf(f)); return "Saved: Pictures/H30NG/${f.name} (${b.width} × ${b.height})"
    }
    fun saveAnim(): String {
        val d = File(outDir(), "boot_animation_${stamp()}").apply { mkdirs() }; val src = animFile()
        val l = arrayListOf(File(d, "bootanimation.zip")); src.copyTo(l[0])
        java.util.zip.ZipFile(src).use { z -> for (n in frameNames(z)) { val f = File(d, n.replace('/', '_')); z.getInputStream(z.getEntry(n)).use { i -> f.outputStream().use { i.copyTo(it) } }; l.add(f) } }
        scan(l); return "Saved: Pictures/H30NG/${d.name} (${l.size - 1} images and bootanimation.zip)"
    }
    /** Checks a bootanimation.zip and rewrites it uncompressed, as Android needs it. */
    fun checkedAnim(input: java.io.InputStream, out: File) {
        val raw = File(out.path + ".in")
        try {
            var n = 0L; input.use { i -> raw.outputStream().use { o -> val b = ByteArray(1 shl 16)
                while (true) { val r = i.read(b); if (r < 0) break; n += r; check(n < (80L shl 20)) { "larger than 80 MB" }; o.write(b, 0, r) } } }
            java.util.zip.ZipFile(raw).use { z ->
                val e = z.getEntry("desc.txt") ?: throw IllegalStateException("no desc.txt: not a boot animation")
                check(Regex("^\\d+ \\d+ \\d+\\s").containsMatchIn(z.getInputStream(e).bufferedReader().readText() + "\n") && frameNames(z).isNotEmpty()) { "not a boot animation" }
                ZipOutputStream(out.outputStream().buffered()).use { o ->
                    for (x in listOf(e) + z.entries().toList().filter { !it.isDirectory && it.name != "desc.txt" && !it.name.contains("..") }) {
                        val d = z.getInputStream(x).use { it.readBytes() }
                        o.putNextEntry(ZipEntry(x.name).apply { method = ZipEntry.STORED; size = d.size.toLong(); compressedSize = size; crc = CRC32().also { it.update(d) }.value }); o.write(d); o.closeEntry()
                    }
                }
            }
        } finally { raw.delete() }
    }
    fun useAnim(f: File) { f.setReadable(true, false); check(f.renameTo(ANIM)) { "could not be saved" }; applyAnim() }
    fun dropAnim() { check(ANIM.delete()) { "could not be removed" }; applyAnim() }
    /** The boot patch puts it where Android finds it early enough (/oem/media), or puts the original back there. */
    private fun applyAnim() {
        InitService.run("h30ng_anim", 15000); val oem = File("/oem/media/bootanimation.zip")
        check(if (ANIM.exists()) oem.length() == ANIM.length() else !File("/oem/media/.h30ng").exists()) { "the boot patch could not save the file (see diagnostics)" }
    }

    /** Writes the logo BMP at the start of the logo partition and verifies it by reading it back. */
    fun writeLogo(bmp: ByteArray): String {
        keepLogo()
        java.io.RandomAccessFile(LOGO, "rw").use { f -> f.seek(0); f.write(bmp); f.fd.sync() }
        val back = ByteArray(bmp.size); java.io.RandomAccessFile(LOGO, "r").use { it.readFully(back) }
        if (!back.contentEquals(bmp)) throw IllegalStateException("logo read-back differs")
        return "logo written + verified (${bmp.size / 1024} KB)"
    }

    /** The logo the unit came with, kept (compressed) before the app writes the first one. */
    private val LOGO_BACKUP = File(DIR, "backup/logo_original.bmp.gz")
    fun hasLogoBackup() = LOGO_BACKUP.length() > 0
    fun keepLogo() {
        if (hasLogoBackup()) return
        val h = ByteArray(6); java.io.RandomAccessFile(LOGO, "r").use { it.readFully(h) }
        val size = if (h[0] == 'B'.code.toByte() && h[1] == 'M'.code.toByte()) ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN).getInt(2) else 4096
        require(size in 54..(32 shl 20)) { "the current logo is not readable, nothing was written" }
        val d = ByteArray(size); java.io.RandomAccessFile(LOGO, "r").use { it.readFully(d) }
        LOGO_BACKUP.parentFile?.mkdirs(); val tmp = File(LOGO_BACKUP.path + ".tmp")
        java.util.zip.GZIPOutputStream(tmp.outputStream()).use { it.write(d) }
        check(tmp.renameTo(LOGO_BACKUP)) { "the original logo could not be backed up" }
    }
    fun restoreLogo(): String { check(hasLogoBackup()) { "the logo has not been changed by H30NG" }
        return writeLogo(java.util.zip.GZIPInputStream(LOGO_BACKUP.inputStream()).use { it.readBytes() }) }
}

/**
 * System page "Boot screen" card: two independent screens, each with its own preview and buttons:
 *   1 power-on logo: one still image, shown by the bootloader from the logo partition
 *   2 boot animation: a series of pictures Android plays while it starts (bootanimation.zip)
 */
class BootScreenCard(private val act: MainActivity) {
    private val ctx = act
    private val p = Theme.p
    val view: LinearLayout = Ui.card(ctx, gapDp = 12)
    private inner class Pane(title: String, what: String) {
        val pic = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER; background = Ui.bg(Color.BLACK, 10f, ctx, p.border) }
        val now = Ui.text(ctx, "", 13f, 400, p.muted); val result = Ui.text(ctx, "", 13f, 500, p.text2)
        val buttons = Ui.hbox(ctx, 10)
        val col = Ui.vbox(ctx, 8).apply {
            addView(Ui.text(ctx, title, 16f, 600)); addView(Ui.text(ctx, what, 13f, 400, p.muted))
            addView(pic, LinearLayout.LayoutParams(Ui.MATCH, Ui.dp(ctx, 200))); addView(now); addView(buttons); addView(result)
        }
        fun work(msg: String, f: () -> String) { result.text = msg; Thread { val r = try { f() } catch (e: Exception) { "Failed: ${e.message ?: e}" }
            act.runOnUiThread { result.text = r; show() } }.start() }
    }
    private val logo = Pane("Power-on logo", "First image after switching on. Single still image.")
    private val anim = Pane("Boot animation", "Shown after the logo while Android starts. A sequence of images.")
    private var frames: List<Bitmap> = emptyList(); private var gap = 200L; private var at = 0
    private val player = object : Runnable { override fun run() {
        if (!anim.pic.isAttachedToWindow || frames.size < 2) return
        if (act.visible) anim.pic.setImageBitmap(frames[at++ % frames.size]); anim.pic.postDelayed(this, gap) } }

    init {
        view.addView(Ui.h2(ctx, "Boot screens"))
        val row = Ui.hbox(ctx, 24).apply { gravity = Gravity.TOP }
        row.addView(logo.col, Ui.lp(0, Ui.WRAP, 1f)); row.addView(anim.col, Ui.lp(0, Ui.WRAP, 1f)); view.addView(row, Ui.lp())
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { play() }
            override fun onViewDetachedFromWindow(v: View) { anim.pic.removeCallbacks(player) } })
        show()
    }
    private fun play() { anim.pic.removeCallbacks(player); anim.pic.post(player) }

    private fun show() { Thread {
        val access = BootScreenLocal.logoAccess(); val pic = if (access) BootScreenLocal.currentLogo() else null
        val file = BootScreenLocal.animFile(); val a = BootScreenLocal.readAnim(file); val own = file == BootScreenLocal.ANIM
        act.runOnUiThread {
            logo.pic.setImageBitmap(pic)
            logo.now.text = when { !access -> "H30NG boot patch required."; pic == null -> "Current: default Android logo (no image stored)."
                !BootScreenLocal.logoFormatOk -> "Stored: ${BootScreenLocal.logoSize}, format not supported by this controller; the default Android logo is shown."
                else -> "Current: ${BootScreenLocal.logoSize}" }
            logo.buttons.removeAllViews()
            if (pic != null) logo.buttons.addView(Ui.button(ctx, "Save to Pictures") { logo.work("Saving…") { BootScreenLocal.saveLogo() } })
            if (access) logo.buttons.addView(Ui.button(ctx, "Replace logo…", primary = true) { act.pickFile("image/*", "Pictures/H30NG") { u -> choose(u, true) } })
            if (access && BootScreenLocal.hasLogoBackup()) logo.buttons.addView(Ui.button(ctx, "Restore") {
                Confirm.ask(act, "Restore the original power-on logo?", "Restore") { logo.work("Writing…") { BootScreenLocal.restoreLogo(); "Original logo restored." } } })

            frames = a?.frames ?: emptyList(); gap = 1000L / (a?.fps ?: 5); at = 0; anim.pic.setImageBitmap(frames.firstOrNull()); play()
            anim.now.text = if (a == null) "Not readable." else (if (own) "Current: custom" else "Current: original") + ", ${a.w} × ${a.h}, " + if (a.total == 1) "one still image" else "${a.total} images at ${a.fps} per second"
            anim.buttons.removeAllViews()
            if (a != null) anim.buttons.addView(Ui.button(ctx, "Save to Pictures") { anim.work("Saving…") { BootScreenLocal.saveAnim() } })
            if (BootScreenLocal.animSupported()) anim.buttons.addView(Ui.button(ctx, "Replace animation…", primary = true) { act.pickFile("*/*", "Pictures/H30NG") { u -> choose(u, false) } })
            else anim.now.text = "${anim.now.text} · replacing requires H30NG boot patch 1.6 or newer"
            if (own) anim.buttons.addView(Ui.button(ctx, "Restore") {
                Confirm.ask(act, "Restore the original boot animation?", "Restore") { anim.work("…") { BootScreenLocal.dropAnim(); "The original animation is shown after the next restart." } } })
        } }.start() }

    /** Shows what was picked, exactly as it will look, before anything is written. */
    private fun choose(u: Uri, isLogo: Boolean) {
        val pane = if (isLogo) logo else anim; pane.result.text = "Opening…"
        Thread {
            val bm = try { ctx.contentResolver.openInputStream(u).use { BitmapFactory.decodeStream(it) } } catch (e: Exception) { null }
            var zip: File? = null; var why = "not an image file"
            if (bm == null && !isLogo) try { zip = File(BootScreenLocal.DIR, "bootanimation.new").also { BootScreenLocal.checkedAnim(ctx.contentResolver.openInputStream(u)!!, it) } }
                catch (e: Exception) { zip = null; File(BootScreenLocal.DIR, "bootanimation.new").delete(); why = "select an image or a bootanimation.zip" }
            val a = zip?.let { BootScreenLocal.readAnim(it) }
            act.runOnUiThread { when { bm != null -> { pane.result.text = ""; preview(bm, isLogo) }
                zip != null && a != null -> { pane.result.text = ""; ask("Use this boot animation?", a.frames.first(), "${a.total} images, ${a.w} × ${a.h}, ${a.fps} per second", null, "Use this animation") {
                    anim.work("Saving…") { BootScreenLocal.useAnim(zip); "The new animation is shown after the next restart." } } }
                else -> pane.result.text = "File not supported: $why." } }
        }.start()
    }
    private fun preview(bm: Bitmap, isLogo: Boolean, cover: Boolean = false) {
        val exact = isLogo && BootScreen.exactLogo(bm)
        val f = if (exact) bm else BootScreen.fit(bm, cover)
        ask(if (isLogo) "Use this power-on logo?" else "Use this as boot animation?", if (exact && !BootScreen.landscape) BootScreen.upright(f) else f,
            (if (exact) "${bm.width} × ${bm.height}: used without changes." else "${bm.width} × ${bm.height}, preview of the result.") + (if (isLogo) "" else " Single still image. For an animation, select a bootanimation.zip."),
            if (exact) null else (if (cover) "Fit entire image" else "Fill the screen") to { preview(bm, isLogo, !cover) }, if (isLogo) "Use this logo" else "Use this animation") {
            if (isLogo) logo.work("Writing the logo…") { BootScreenLocal.writeLogo(BootScreen.logoBmp(BootScreen.logoPicture(bm, cover))); "Logo saved and verified. It is shown at the next start." }
            else anim.work("Saving…") { val n = File(BootScreenLocal.DIR, "bootanimation.new"); n.writeBytes(BootScreen.bootZip(f)); BootScreenLocal.useAnim(n); "The new image is shown after the next restart." }
        }
    }
    private fun ask(title: String, pic: Bitmap, text: String, other: Pair<String, () -> Unit>?, yes: String, ok: () -> Unit) {
        val d = android.app.Dialog(act); d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val c = Ui.vbox(act, 14).apply { background = Ui.bg(p.surface, 16f, act, p.border); Ui.pad(this, act, 24, 24) }
        c.addView(Ui.text(act, title, 20f, 700, display = true))
        c.addView(ImageView(act).apply { setImageBitmap(pic); scaleType = ImageView.ScaleType.FIT_CENTER; background = Ui.bg(Color.BLACK, 10f, act, p.border) }, LinearLayout.LayoutParams(Ui.MATCH, Ui.dp(act, 300)))
        c.addView(Ui.text(act, text, 14f, 400, p.muted))
        val b = Ui.hbox(act, 12).apply { gravity = Gravity.END }
        if (other != null) b.addView(Ui.button(act, other.first) { d.dismiss(); other.second() })
        b.addView(Ui.button(act, "Cancel") { d.dismiss() }); b.addView(Ui.button(act, yes, primary = true) { d.dismiss(); ok() }); c.addView(b, Ui.lp())
        d.setContentView(c, android.view.ViewGroup.LayoutParams(Ui.dp(act, 620), Ui.WRAP)); d.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0)); d.show()
    }
}
