package org.h30ng.tool

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Writes the controller of the air unit through Skydroid's bootloader (UDP 1901): E1 "UPGRADE" -> blocks of 128 bytes (E2) -> checksum (E3).
 * Without Android classes, so it can be tested on its own. An interrupted update is harmless: the bootloader keeps waiting for a new one.
 */
class AirUpdate(host: String, port: Int = 1901) : java.io.Closeable {
    class Image(val data: ByteArray, val version: String?) { val label get() = version ?: "Original $ORIGINAL" }      // version null = Skydroid's
    private val s = DatagramSocket().apply { connect(InetAddress.getByName(host), port) }
    override fun close() = s.close()

    /** One question; null = no answer. Answers to other questions are skipped. */
    private fun ask(cmd: Int, d: ByteArray, ms: Int, tries: Int, good: (ByteArray) -> Boolean = { true }): ByteArray? {
        val f = HEAD + byteArrayOf(cmd.toByte(), d.size.toByte()) + d; val out = f + sum(f, f.size)
        repeat(tries) {
            try { s.send(DatagramPacket(out, out.size)) } catch (e: IOException) { Thread.sleep(200) }
            val end = System.nanoTime() + ms * 1_000_000L
            while (true) { val left = ((end - System.nanoTime()) / 1_000_000).toInt(); if (left <= 0) break
                s.soTimeout = left; val p = DatagramPacket(ByteArray(512), 512)
                try { s.receive(p) } catch (e: java.net.SocketTimeoutException) { break } catch (e: IOException) { Thread.sleep(100); continue }
                val a = p.data; val n = a[16].toInt() and 255
                if (p.length >= n + 18 && HEAD.indices.all { a[it] == HEAD[it] } && a[15] == cmd.toByte() && a[17 + n] == sum(a, 17 + n)) { val r = a.copyOfRange(17, 17 + n); if (good(r)) return r } }
        }
        return null
    }
    fun version(ms: Int = 800, tries: Int = 4) = ask(0xF1, "VERSION".toByteArray(), ms, tries)?.let { String(it, Charsets.ISO_8859_1).trim() }

    /** Returns when the new firmware answers. [tell]: text, 0..1. */
    fun write(img: Image, tell: (String, Float) -> Unit) {
        check(img.data, img.version)
        version() ?: throw IOException("The air unit does not answer")
        tell("Starting the update mode…", 0f)
        var ok = false; val end = System.nanoTime() + 45_000_000_000L; var no = 0
        while (!ok) {                                         // the running firmware restarts without an answer, the "OK" comes from the bootloader
            if (System.nanoTime() > end) throw IOException("The update mode of the air unit did not start")
            val r = ask(0xE1, "UPGRADE".toByteArray(), 3000, 1) ?: continue
            ok = r.contentEquals(OK); if (!ok) { if (++no >= 4) throw IOException("The air unit refused the update. Is the aircraft armed?"); Thread.sleep(700) }
        }
        Thread.sleep(300); val n = (img.data.size + BLOCK - 1) / BLOCK
        for (i in 0 until n) {
            val at = byteArrayOf((i shr 24).toByte(), (i shr 16).toByte(), (i shr 8).toByte(), i.toByte()); val b = at + img.data.copyOfRange(i * BLOCK, minOf(img.data.size, (i + 1) * BLOCK)); var sent = false
            for (k in 0 until 8) { val r = ask(0xE2, b, 1500, 5) { it.contentEquals(at) || it.contentEquals(NO) || it.contentEquals(OK) } ?: throw IOException("The connection to the air unit was lost")
                if (!r.contentEquals(NO)) { sent = true; break }; Thread.sleep(300) }
            if (!sent) throw IOException("The air unit refused a part of the firmware")
            if (i % 8 == 0) tell("Writing ${img.label}…", i.toFloat() / n)
        }
        val c = crc(img.data); tell("Checking…", 1f)
        if (ask(0xE3, byteArrayOf((c shr 8).toByte(), c.toByte()), 5000, 3)?.contentEquals(OK) != true) throw IOException("The air unit did not confirm the checksum")
        tell("Starting the new firmware…", 1f); val until = System.nanoTime() + 25_000_000_000L
        while (System.nanoTime() < until) { Thread.sleep(500); val v = version(800, 1) ?: continue; if (v != BOOTLOADER) { if (v != (img.version ?: ORIGINAL)) throw IOException("The air unit reports another version: $v"); return } }
        throw NeedsPowerOff()                                 // started with the SET button: it stays in its update mode until the next power-on
    }
    class NeedsPowerOff : IOException("The firmware is written and verified. Switch the air unit off and on to start it.")

    companion object {
        const val BOOTLOADER = "1.0"; const val ORIGINAL = "1.19"; private const val BLOCK = 128
        private const val ORIGINAL_SUM = "48c2936e8bbcd412acd857c7797338746471256497d25eb2250299c2d66bffd2"
        private val HEAD = "fengyingdianzi:".toByteArray(); private val OK = "OK".toByteArray(); private val NO = "NO".toByteArray(); private const val MARK = "H30NG AIR UNIT|"
        private fun sum(b: ByteArray, n: Int): Byte { var x = 0; for (i in 0 until n) x = x xor b[i].toInt(); return x.toByte() }
        fun crc(d: ByteArray): Int { var c = 0; for (b in d) { c = c xor ((b.toInt() and 255) shl 8); repeat(8) { c = (if (c and 0x8000 != 0) (c shl 1) xor 0x1021 else c shl 1) and 0xFFFF } }; return c }
        private fun word(d: ByteArray, o: Int) = (0..3).fold(0L) { a, i -> a or ((d[o + i].toLong() and 255) shl (8 * i)) }
        /** H30NG's own image: marked at 0x40, starts in its place in the flash. */
        fun own(d: ByteArray): Image { require(d.size in 1024..186 * 1024 && String(d, 64, 32, Charsets.ISO_8859_1).startsWith(MARK)) { "This is not air unit firmware of H30NG" }
            val v = String(d, 64, 32, Charsets.ISO_8859_1).removePrefix(MARK).substringBefore('\u0000'); return Image(d, v).also { check(d, v) } }
        fun original(d: ByteArray): Image { require(java.security.MessageDigest.getInstance("SHA-256").digest(d).joinToString("") { "%02x".format(it) } == ORIGINAL_SUM) { "This file is not the original air unit firmware $ORIGINAL" }; return Image(d, null) }
        private fun check(d: ByteArray, v: String?) { require(word(d, 0) in 0x20000000L..0x20038000L && word(d, 4) in 0x08010000L until 0x08010000L + d.size) { "The firmware file is damaged${if (v != null) " ($v)" else ""}" } }
    }
}

/** What our air unit firmware reports about the control link; times in ms since it started. */
class AirLink(val quality: Int, val rssi: List<Int>, val snr: Int?, val armed: Boolean?, val gap: Int, val gapAt: Long, val gaps: Int, val frames: Long, val up: Long, val from: Long) {
    companion object {
        /** From the answers to H30LINK? and H30STAT?; null when they are not complete. */
        fun of(link: String, stat: String): AirLink? { fun f(s: String) = s.split(' ').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
            val l = f(link); val s = f(stat); val known = l["known"] == "1"; val g = s["gap"]?.split('@') ?: return null
            return AirLink(l["lq"]?.toIntOrNull() ?: return null, if (known) l["rssi"].orEmpty().split(',').mapNotNull { it.toIntOrNull() } else emptyList(), if (known) l["snr"]?.toIntOrNull() else null,
                when (l["armed"]) { "yes" -> true; "no" -> false; else -> null }, g[0].toIntOrNull() ?: return null, g.getOrNull(1)?.toLongOrNull() ?: 0, s["gaps"]?.toIntOrNull() ?: 0, s["good"]?.toLongOrNull() ?: 0, s["up"]?.toLongOrNull() ?: return null, s["from"]?.toLongOrNull() ?: 0) }
    }
}
