package org.h30ng.tool

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.SystemClock
import android.util.Log
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** A connection to a port of a radio: over the network, or over USB with [UsbAdb]. Reading throws SocketTimeoutException when nothing arrives in time. */
interface Wire : Closeable {
    val input: InputStream; val output: OutputStream
    /** No more data from here. */
    fun finish()
    companion object {
        /** Instead of an address: the air unit on the USB-A port. */
        const val USB = "usb"
        fun open(host: String, port: Int, ms: Int): Wire = if (host == USB) UsbAdb.open(port, ms) else object : Wire {
            private val s = Socket().apply { try { connect(InetSocketAddress(host, port), 1500); soTimeout = ms } catch (e: IOException) { close(); throw e } }
            override val input: InputStream = s.getInputStream(); override val output: OutputStream = s.getOutputStream()
            override fun finish() = s.shutdownOutput()
            override fun close() = s.close()
        }
    }
}

/**
 * The air unit's USB-C port offers no network, only ADB (18d1:1816, interface class ff/42/01) and serial ports. This is the small part of an ADB host that
 * is needed to reach the ports of its radio: connect, open "tcp:<port>", send and receive. The air unit asks for no key.
 */
object UsbAdb {
    private const val CNXN = 0x4e584e43; private const val OPEN = 0x4e45504f; private const val OKAY = 0x59414b4f; private const val CLSE = 0x45534c43; private const val WRTE = 0x45545257; private const val AUTH = 0x48545541
    private const val BLOCK = 16000                                                            // Android passes at most 16384 bytes per transfer
    private val um get() = Local.ctx.getSystemService(UsbManager::class.java)
    private fun find(): Triple<UsbDevice, UsbInterface, String>? = um.deviceList.values.firstNotNullOfOrNull { d -> if (d.vendorId != 0x18d1 || d.productId != 0x1816) null else
        (0 until d.interfaceCount).map { d.getInterface(it) }.firstOrNull { it.interfaceClass == 0xff && it.interfaceSubclass == 0x42 && it.interfaceProtocol == 1 }?.let { Triple(d, it, d.deviceName) } }
    /** An air unit's radio is on the USB port. */
    fun present() = try { find() != null } catch (e: Exception) { false }

    @Volatile private var link: Link? = null
    private fun link(): Link = synchronized(this) {
        val (d, i, name) = find() ?: throw IOException("the air unit is not connected to the USB-A port")
        link?.let { if (it.alive && it.name == name) return it; it.close() }
        if (!um.hasPermission(d)) UsbManager::class.java.getMethod("grantPermission", UsbDevice::class.java).invoke(um, d)
        val c = um.openDevice(d) ?: throw IOException("the USB connection cannot be opened")
        if (!c.claimInterface(i, true)) { c.close(); throw IOException("the USB connection is in use") }
        Link(name, c, i).also { try { it.start() } catch (e: IOException) { it.close(); throw e }; link = it }
    }
    fun open(port: Int, ms: Int): Wire = link().open("tcp:$port", ms)
    fun close() = synchronized(this) { link?.close(); link = null }

    private class Link(val name: String, val c: UsbDeviceConnection, val i: UsbInterface) {
        private val eps = (0 until i.endpointCount).map { i.getEndpoint(it) }.filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
        private val inp: UsbEndpoint = eps.first { it.direction == UsbConstants.USB_DIR_IN }; private val out: UsbEndpoint = eps.first { it.direction == UsbConstants.USB_DIR_OUT }
        @Volatile var alive = true; private var max = 4096
        private val streams = ConcurrentHashMap<Int, Stream>(); private var next = 1; private val hello = LinkedBlockingQueue<Int>()

        fun start() {
            Thread({ read() }, "usb-adb").start()
            for (n in 1..3) { send(CNXN, 0x01000000, BLOCK, "host::\u0000".toByteArray()); when (hello.poll(3, TimeUnit.SECONDS)) { CNXN -> return; AUTH -> throw IOException("the air unit asks for a key, which is not supported") } }
            throw IOException("the air unit does not answer over USB")
        }
        fun close() { alive = false; streams.values.forEach { it.gone() }; streams.clear(); try { c.releaseInterface(i) } catch (e: Exception) { }; c.close() }

        @Synchronized fun send(cmd: Int, a: Int, b: Int, d: ByteArray = ByteArray(0), n: Int = d.size) {
            var s = 0; for (x in 0 until n) s += d[x].toInt() and 255
            put(ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).putInt(cmd).putInt(a).putInt(b).putInt(n).putInt(s).putInt(cmd.inv()).array(), 24)
            if (n > 0) put(d, n)
        }
        private fun put(d: ByteArray, n: Int) { if (!alive || c.bulkTransfer(out, d, 0, n, 5000) != n) { alive = false; throw IOException("the USB connection to the air unit is lost") } }
        /** Exactly [n] bytes; false when the connection is gone. A time-out in between two messages is normal. */
        private fun get(b: ByteArray, n: Int, idle: Boolean): Boolean { var k = 0; var since = SystemClock.elapsedRealtime()
            while (k < n) { if (!alive) return false
                val r = c.bulkTransfer(inp, b, k, minOf(n - k, 16384), 1000)
                if (r > 0) { k += r; since = SystemClock.elapsedRealtime() } else if (r < 0 && (find()?.third != name || !(idle && k == 0) && SystemClock.elapsedRealtime() - since > 5000)) return false }
            return true }
        private fun read() {
            val h = ByteArray(24); val d = ByteArray(65536)
            try { while (get(h, 24, true)) {
                val m = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN); val cmd = m.int; val a = m.int; val b = m.int; val n = m.int; m.int
                if (m.int != cmd.inv() || n !in 0..d.size) throw IOException("unexpected data on USB")
                if (n > 0 && !get(d, n, false)) break
                when (cmd) {
                    CNXN -> { max = b.coerceIn(256, BLOCK); hello.offer(CNXN) }
                    AUTH -> hello.offer(AUTH)
                    OKAY -> streams[b]?.ok(a)
                    WRTE -> { val s = streams[b]; if (s != null) { s.data(d.copyOf(n)); send(OKAY, b, a) } else send(CLSE, b, a) }
                    CLSE -> streams.remove(b)?.gone()
                }
            } } catch (e: IOException) { Log.w(Local.TAG, "usb adb: $e") }
            alive = false; streams.values.forEach { it.gone() }; streams.clear()
        }
        fun open(service: String, ms: Int): Wire {
            val id = synchronized(this) { next++ }; val s = Stream(id, ms); streams[id] = s
            send(OPEN, id, 0, (service + "\u0000").toByteArray()); if (!s.ready(5000)) { streams.remove(id); throw IOException("the air unit does not accept the connection") }
            return s
        }

        private inner class Stream(val id: Int, val ms: Int) : Wire {
            @Volatile private var peer = 0; @Volatile private var over = false
            private val oks = LinkedBlockingQueue<Int>(); private val q = LinkedBlockingQueue<ByteArray>(); private var cur = ByteArray(0); private var at = 0
            fun ok(p: Int) { peer = p; oks.offer(1) }
            fun data(b: ByteArray) { if (b.isNotEmpty()) q.offer(b) }
            fun gone() { over = true; oks.offer(0); q.offer(ByteArray(0)) }                          // an empty block marks the end
            fun ready(t: Long) = oks.poll(t, TimeUnit.MILLISECONDS) == 1
            override val input = object : InputStream() {
                override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255 }
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (len == 0) return 0
                    if (at == cur.size) { val n = q.poll(ms.toLong(), TimeUnit.MILLISECONDS) ?: throw java.net.SocketTimeoutException("no data"); if (n.isEmpty()) { q.offer(n); return -1 }; cur = n; at = 0 }
                    val k = minOf(len, cur.size - at); System.arraycopy(cur, at, b, off, k); at += k; return k }
            }
            override val output = object : OutputStream() {
                override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                override fun write(b: ByteArray, off: Int, len: Int) { var p = off; val end = off + len
                    while (p < end) { if (over) throw IOException("the air unit closed the connection")
                        // never a multiple of the packet size: that would need an empty packet behind it
                        var n = minOf(max, end - p); if (n % 512 == 0) n--
                        send(WRTE, id, peer, b.copyOfRange(p, p + n)); if (!ready(15_000)) throw IOException("the air unit does not accept more data"); p += n } }
            }
            override fun finish() = close()
            override fun close() { if (streams.remove(id) != null) try { send(CLSE, id, peer) } catch (e: IOException) { }; if (!over) gone() }
        }
    }
}
