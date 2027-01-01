package org.h30ng.tool

import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.zip.GZIPInputStream

/** Copy/insert list made by bootpatch/build.py: gzip of "H30D1\0", u32 size of the result, then
 *  0x01 u32 offset u32 length (copy from the source) | 0x02 u32 length + data | 0x00 end. Big endian. */
object BootDelta {
    fun apply(source: File, delta: InputStream, out: File) {
        val d = DataInputStream(GZIPInputStream(delta, 1 shl 16).buffered(1 shl 16))
        val magic = ByteArray(6); d.readFully(magic); require(String(magic, Charsets.US_ASCII) == "H30D1\u0000") { "not a boot patch file" }
        val size = d.readInt().toLong(); val buf = ByteArray(1 shl 20); var done = 0L
        out.parentFile?.mkdirs()
        RandomAccessFile(source, "r").use { s -> java.io.FileOutputStream(out).use { o ->
            while (true) {
                val op = d.readByte().toInt(); if (op == 0) break
                if (op == 1) s.seek(d.readInt().toLong() and 0xffffffffL) else require(op == 2) { "corrupted boot patch file" }
                var left = d.readInt(); require(left >= 0 && done + left <= size) { "corrupted boot patch file" }
                while (left > 0) { val n = minOf(left, buf.size)
                    if (op == 1) s.readFully(buf, 0, n) else d.readFully(buf, 0, n)
                    o.write(buf, 0, n); left -= n; done += n }
            }
            require(done == size) { "corrupted boot patch file" }
            o.fd.sync()
        } }
    }
}
