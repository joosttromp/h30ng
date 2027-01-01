package org.h30ng.tool

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer

/**
 * MAVLink sharing (experimental). Normally QGroundControl reads the mLRS module on the USB port itself; only one app can do that.
 * When this is on, [MavService] reads the module and QGroundControl gets the same data over local UDP (port 14550, which it listens
 * to by default). Another computer gets it over the network, usually WireGuard: it can only watch, unless control is allowed.
 * Second source: serial port 0 of a Skydroid air unit. That one sends to QGroundControl by itself (UDP 14550), so QGroundControl is
 * left alone, and [MavService] only has a connection of its own (TCP 14550) for the other computer. Only one: the air unit divides
 * its data between several TCP connections.
 * Both are off after every restart of the controller, so the normal situation always comes back.
 */
object MavShare {
    const val QGC = "org.mavlink.qgroundcontrol"
    private const val STATUS = 1; private const val CONTROL = 2
    private val prefs get() = Local.ctx.getSharedPreferences("h30ng", Context.MODE_PRIVATE)
    var host: String get() = prefs.getString("mav_host", "").orEmpty(); private set(v) = prefs.edit().putString("mav_host", v).apply()
    val air: Boolean get() = prefs.getBoolean("mav_air", false)              // source: the air unit instead of the mLRS module
    @Volatile var control = false; private set                               // last known, for the overview
    @Volatile private var binder: IBinder? = null
    private val conn = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName, b: IBinder) { binder = b }
        override fun onServiceDisconnected(n: ComponentName) { binder = null }
    }
    private val intent get() = Intent(Local.ctx, MavService::class.java).putExtra("host", host).putExtra("air", air)
    private var bound = false

    private fun am() = Local.ctx.getSystemService(ActivityManager::class.java)
    private fun qgcRuns() = am().runningAppProcesses.orEmpty().any { it.processName == QGC }
    private fun qgcStop() { ActivityManager::class.java.getMethod("forceStopPackage", String::class.java).invoke(am(), QGC); Thread.sleep(500) }
    private fun qgcStart() { Local.ctx.packageManager.getLaunchIntentForPackage(QGC)?.let { Local.ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }

    /** Status of the service, or null when sharing is off. Not on the main thread. */
    @Synchronized fun status(): JSONObject? {
        if (!bound) bound = Local.ctx.bindService(intent, conn, 0)          // 0: never starts the service
        val b = binder ?: run { control = false; return null }
        val d = Parcel.obtain(); val r = Parcel.obtain()
        return try { b.transact(STATUS, d, r, 0); JSONObject(r.readString()!!).takeIf { it.optBoolean("on") } } catch (e: Exception) { null } finally { d.recycle(); r.recycle() }
            .also { control = it?.optBoolean("control") == true }
    }
    /** For decisions: the first question after a start of the app comes before the connection to the service is there. */
    fun runs(): Boolean { if (status() != null) return true; Thread.sleep(400); return status() != null }
    @Synchronized fun setControl(on: Boolean) {
        status(); val b = binder ?: throw IllegalStateException("Sharing is off")
        val d = Parcel.obtain(); d.writeInt(if (on) 1 else 0)
        try { b.transact(CONTROL, d, null, 0) } finally { d.recycle() }
        status()
    }
    /** An IPv4 address or a name of another computer. */
    fun checkHost(t: String): String {
        val h = t.trim(); val a = try { InetAddress.getByName(h) } catch (e: Exception) { null }
        if (h.isEmpty() || a == null || a.isLoopbackAddress || a.isAnyLocalAddress || a.isMulticastAddress || java.net.NetworkInterface.getByInetAddress(a) != null || h.endsWith(".255"))
            throw IllegalArgumentException("\"$h\" is not the address of another computer")
        return h
    }
    /** Only while sharing is off. */
    fun forgetHost() { host = "" }
    fun useHost(t: String) {
        host = checkHost(t)
        if (status() != null) Local.ctx.startForegroundService(intent)       // used at once; control goes off
    }

    /** Selects the source. Sharing goes on with the new one; control goes off. */
    @Synchronized fun source(toAir: Boolean) {
        if (toAir == air) return
        val on = status() != null; if (on) set(false)
        prefs.edit().putBoolean("mav_air", toAir).commit()
        if (on) set(true)
    }

    /** The module goes from one app to the other: QGroundControl is closed first and opened again if it was running. */
    @Synchronized fun set(on: Boolean) {
        if (!Local.isSystem) throw IllegalStateException("Not available in this version of the app")
        val runs = !air && qgcRuns(); if (runs) qgcStop()
        if (on) { Local.ctx.startForegroundService(intent); Thread.sleep(2500)
            for (i in 1..20) { if (status() != null) break; Thread.sleep(100) } }        // binding takes a moment: until then status() says "off"
        else {
            if (bound) { try { Local.ctx.unbindService(conn) } catch (e: Exception) {}; bound = false }
            binder = null; control = false; Local.ctx.stopService(intent); Thread.sleep(1000)
        }
        if (runs) qgcStart()
        Log.i(Local.TAG, "mavlink sharing $on, source ${if (air) "air unit" else "mLRS module"}${if (runs) ", QGroundControl restarted" else ""}")
    }
}

/** Splits the byte stream into MAVLink frames, for the status only: the data itself is passed on unchanged. */
class MavParser(private val onFrame: (id: Int, sys: Int, comp: Int, seq: Int, data: ByteArray, payload: Int, len: Int) -> Unit) {
    private val b = ByteArray(280); private var n = 0; private var need = 0
    fun feed(d: ByteArray, len: Int) {
        for (i in 0 until len) {
            val c = d[i].toInt() and 255
            if (n == 0) { if (c == 0xFD || c == 0xFE) { b[0] = d[i]; n = 1; need = 0 }; continue }
            b[n++] = d[i]
            val v2 = b[0].toInt() and 255 == 0xFD
            if (n == 3) need = (b[1].toInt() and 255) + if (v2) 12 + (if (b[2].toInt() and 1 != 0) 13 else 0) else 8
            if (n >= 3 && n == need) {
                fun u(k: Int) = b[k].toInt() and 255
                if (v2) onFrame(u(7) or (u(8) shl 8) or (u(9) shl 16), u(5), u(6), u(4), b, 10, n) else onFrame(u(5), u(3), u(4), u(2), b, 6, n)
                n = 0
            }
        }
    }
}

/** Reads the source and passes the data on. A process of its own (":mavlink"), so that the app's screens can't disturb it. */
class MavService : Service() {
    private companion object { const val RETAKE = 50L; const val AIR = "192.168.144.101" }
    @Volatile private var run = false
    @Volatile private var port: Wire? = null; @Volatile private var air = false; @Volatile private var lastRx = 0L
    @Volatile private var usb = "not connected"
    @Volatile private var rx = 0L; @Volatile private var tx = 0L; @Volatile private var opened = 0; @Volatile private var frames = 0L; @Volatile private var lost = 0L
    @Volatile private var lastVehicle = 0L; @Volatile private var lastQgc = 0L; @Volatile private var vehicle = 0
    private var seq = -1
    private lateinit var sock: DatagramSocket
    // The other computer. Its own sockets, queue and threads: a slow or broken network never holds up QGroundControl
    private lateinit var net: DatagramSocket
    @Volatile private var pc: InetAddress? = null; @Volatile private var pcName = ""
    @Volatile private var control = false
    @Volatile private var lastPc = 0L; @Volatile private var pcTx = 0L; @Volatile private var pcRx = 0L; @Volatile private var pcCmd = 0L
    private val out = java.util.concurrent.ArrayBlockingQueue<ByteArray>(256)
    private fun toPc(d: ByteArray, len: Int) { if (pcName.isNotEmpty()) out.offer(d.copyOf(len)) }        // full: dropped
    private val qgc = InetAddress.getByName("127.0.0.1")
    private val um by lazy { getSystemService(UsbManager::class.java) }

    private interface Wire { fun write(b: ByteArray, len: Int): Boolean; fun close() }
    /** A standard USB serial port (CDC-ACM). */
    private class Port(val dev: UsbDevice, val c: UsbDeviceConnection, val ctl: UsbInterface?, val data: UsbInterface, val inp: UsbEndpoint, val out: UsbEndpoint) : Wire {
        @Volatile var closed = false
        @Synchronized override fun write(b: ByteArray, len: Int): Boolean = !closed && c.bulkTransfer(out, b, len, 200) == len
        override fun close() { closed = true; try { c.releaseInterface(data); ctl?.let { c.releaseInterface(it) } } catch (e: Exception) {}; c.close() }
    }

    private fun find() = um.deviceList.values.firstOrNull { it.vendorId == 0x0483 && it.productId == 0x5740 }        // mLRS on an STM32

    private fun open(d: UsbDevice): Port? {
        val ifs = (0 until d.interfaceCount).map { d.getInterface(it) }
        val data = ifs.firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA } ?: return null
        val ctl = ifs.firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_COMM }
        val ep = (0 until data.endpointCount).map { data.getEndpoint(it) }.filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
        val i = ep.firstOrNull { it.direction == UsbConstants.USB_DIR_IN } ?: return null
        val o = ep.firstOrNull { it.direction == UsbConstants.USB_DIR_OUT } ?: return null
        if (!um.hasPermission(d)) UsbManager::class.java.getMethod("grantPermission", UsbDevice::class.java).invoke(um, d)
        val c = um.openDevice(d) ?: return null
        if (!c.claimInterface(data, true) || ctl != null && !c.claimInterface(ctl, true)) { c.close(); return null }
        val coding = ByteBuffer.allocate(7).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(115200).put(0).put(0).put(8).array()
        val idx = ctl?.id ?: 0
        c.controlTransfer(0x21, 0x20, 0, idx, coding, 7, 500)                 // speed (no effect on a real USB port)
        c.controlTransfer(0x21, 0x22, 3, idx, null, 0, 500)                   // DTR + RTS
        return Port(d, c, ctl, data, i, o)
    }

    private val parser = MavParser { id, sys, comp, s, d, p, len ->
        frames++; toPc(d, len)
        if (id == 0 && comp == 1 && d[p + 4].toInt() != 6) { lastVehicle = SystemClock.elapsedRealtime(); vehicle = sys; Telemetry.mavlinkArmed(d[p + 6].toInt() and 0x80 != 0) }         // heartbeat of an autopilot, not of a ground station
        if (comp == 1 && sys == vehicle) { if (seq >= 0) lost += (s - seq - 1) and 255; seq = s }
    }

    private fun usbLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val buf = ByteArray(4096)
        while (run) {
            val d = find()
            val p = if (d == null) { usb = "not connected"; null } else try { open(d) } catch (e: Exception) { Log.w(Local.TAG, "mavlink usb: $e"); null }.also { if (it == null) usb = "in use by another app" }
            if (p == null) { Thread.sleep(500); continue }
            port = p; usb = "connected"; opened++; seq = -1
            Log.i(Local.TAG, "mavlink: module opened ($opened)")
            // Queued reads: a plain read with a time limit can throw away data that arrived just before the limit
            val reqs = List(4) { UsbRequest().apply { initialize(p.c, p.inp); clientData = ByteBuffer.allocateDirect(p.inp.maxPacketSize) } }
            var ok = reqs.all { it.queue(it.clientData as ByteBuffer) }; var empty = 0
            while (run && !p.closed && ok) {
                val r = try { p.c.requestWait(500) } catch (e: java.util.concurrent.TimeoutException) { continue } ?: break
                val bb = r.clientData as ByteBuffer; val n = bb.position(); bb.flip(); bb.get(buf, 0, n); bb.clear()
                if (n > 0) {
                    empty = 0; rx += n
                    try { sock.send(DatagramPacket(buf, n, qgc, 14550)) } catch (e: java.io.IOException) {}          // QGroundControl not running yet
                    parser.feed(buf, n)
                } else if (++empty > 3) break                                // disconnected, or taken by another app
                ok = r.queue(bb)
            }
            if (run) Log.w(Local.TAG, "mavlink: module ${if (um.deviceList.values.none { it.deviceName == p.dev.deviceName }) "disconnected" else "lost, opening again"}")
            reqs.forEach { try { it.cancel(); it.close() } catch (e: Exception) {} }
            port = null; p.close(); usb = "not connected"; Thread.sleep(RETAKE)       // QGroundControl takes the module once at its start
        }
    }

    /** Serial port 0 of the air unit. A new connection from the same address replaces the old one there. */
    private inner class Air(val s: java.net.Socket) : Wire {
        // Nothing for 3 s: the link is gone. TCP would keep commands and deliver them late, so they are dropped instead
        override fun write(b: ByteArray, len: Int): Boolean = SystemClock.elapsedRealtime() - lastRx < 3000 &&
            try { s.getOutputStream().write(b, 0, len); true } catch (e: java.io.IOException) { false }
        override fun close() { try { s.close() } catch (e: java.io.IOException) {} }
    }
    private fun airLoop() {
        val buf = ByteArray(4096)
        while (run) {
            if (!RadioTemp.reachable()) { usb = "no connection to the radio"; Thread.sleep(1000); continue }
            val s = java.net.Socket()
            try {
                s.connect(java.net.InetSocketAddress(AIR, 14550), 3000); s.tcpNoDelay = true; s.keepAlive = true; s.soTimeout = 500
                val fd = java.net.Socket::class.java.getMethod("getFileDescriptor$").invoke(s) as java.io.FileDescriptor      // ParcelFileDescriptor.fromSocket would close the socket on Android 9
                for ((k, v) in listOf(4 to 5, 5 to 2, 6 to 3, 18 to 5000)) android.system.Os.setsockoptInt(fd, android.system.OsConstants.IPPROTO_TCP, k, v)  // idle, interval, count, longest wait for an answer (ms)
                port = Air(s); usb = "connected"; opened++; seq = -1; lastRx = 0
                Log.i(Local.TAG, "mavlink: air unit connected ($opened)")
                while (run) {
                    val n = try { s.getInputStream().read(buf) } catch (e: java.net.SocketTimeoutException) { continue }
                    if (n < 0) break
                    rx += n; lastRx = SystemClock.elapsedRealtime(); parser.feed(buf, n)
                }
                if (run) Log.w(Local.TAG, "mavlink: air unit closed the connection")
            } catch (e: Exception) { if (run && usb == "connected") Log.w(Local.TAG, "mavlink: air unit lost, connecting again: ${e.message}") }
            if (run && port == null) try { SkyRadio.wake() } catch (e: Exception) {}
            port = null; usb = "not connected"; try { s.close() } catch (e: java.io.IOException) {}
            if (run) Thread.sleep(1000)
        }
    }

    private fun qgcLoop() {
        val b = ByteArray(2048); val pk = DatagramPacket(b, b.size)
        while (run) try {
            pk.length = b.size; sock.receive(pk)
            if (!pk.address.isLoopbackAddress) continue
            lastQgc = SystemClock.elapsedRealtime()
            if (port?.write(b, pk.length) == true) tx += pk.length
        } catch (e: java.io.IOException) { if (run) Thread.sleep(50) }
    }

    /** Whole messages, a few together: at most 50 ms late, and a lost packet never damages the next message. */
    private fun netSend() {
        val b = java.io.ByteArrayOutputStream(1400); var asked = 0L
        while (run) try {
            val first = out.poll(500, java.util.concurrent.TimeUnit.MILLISECONDS)
            val now = SystemClock.elapsedRealtime()
            if (pc == null && pcName.isNotEmpty() && now - asked > 5000) { asked = now; pc = try { InetAddress.getByName(pcName) } catch (e: java.io.IOException) { null } }
            val to = pc; if (first == null || to == null) continue
            b.reset(); b.write(first); val end = now + 50
            while (b.size() < 900) { val l = end - SystemClock.elapsedRealtime(); if (l <= 0) break; b.write(out.poll(l, java.util.concurrent.TimeUnit.MILLISECONDS) ?: break) }
            net.send(DatagramPacket(b.toByteArray(), b.size(), to, 14550)); pcTx += b.size()
        } catch (e: java.io.IOException) { if (run) Thread.sleep(200) }      // no network
    }
    /** The only way from the other computer to the drone: closed unless control is allowed. */
    private fun netReceive() {
        val b = ByteArray(2048); val pk = DatagramPacket(b, b.size)
        while (run) try {
            pk.length = b.size; net.receive(pk)
            if (pk.address != pc) continue
            lastPc = SystemClock.elapsedRealtime(); pcRx += pk.length
            if (control && port?.write(b, pk.length) == true) pcCmd += pk.length
        } catch (e: java.io.IOException) { if (run) Thread.sleep(50) }
    }
    private fun logLoop() { var t = 0; while (run) { Thread.sleep(1000); if (++t % 60 == 0) Log.i(Local.TAG, "mavlink: opened $opened, received $rx B, $frames messages, $lost lost; computer sent $pcTx B, received $pcRx B, passed on $pcCmd B") } }

    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (Binder.getCallingUid() != Process.myUid()) return false
            if (code == 2) { control = data.readInt() == 1 && pcName.isNotEmpty(); Log.i(Local.TAG, "mavlink: control by the other computer $control"); return true }
            if (code != 1) return super.onTransact(code, data, reply, flags)
            val now = SystemClock.elapsedRealtime(); fun age(t: Long) = if (t == 0L) -1 else now - t
            reply?.writeString(JSONObject().put("on", run).put("usb", usb).put("rx", rx).put("tx", tx).put("opened", opened).put("frames", frames).put("lost", lost)
                .put("vehicle", vehicle).put("vehicle_ms", age(lastVehicle)).put("qgc_ms", age(lastQgc))
                .put("host", pcName).put("control", control).put("pc_ms", age(lastPc)).put("pc_cmd", pcCmd).toString())
            return true
        }
    }
    override fun onBind(i: Intent?): IBinder = binder
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("mavlink", "MAVLink sharing", NotificationManager.IMPORTANCE_LOW))
    }
    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        startForeground(6, Notification.Builder(this, "mavlink").setSmallIcon(R.drawable.ic_network).setContentTitle("MAVLink sharing is on")
            .setContentText("Shared with another computer").setOngoing(true).build())
        val h = i?.getStringExtra("host").orEmpty()
        if (h != pcName) { control = false; pc = null; lastPc = 0; pcName = h }
        if (!run) {
            run = true; air = i?.getBooleanExtra("air", false) == true; sock = DatagramSocket(0, qgc); net = DatagramSocket()
            Thread({ netSend() }, "mav-send").start(); Thread({ netReceive() }, "mav-receive").start(); Thread({ logLoop() }, "mav-log").start()
            if (air) Thread({ airLoop() }, "mav-air").start()
            else { Thread({ usbLoop() }, "mav-usb").start(); Thread({ qgcLoop() }, "mav-qgc").start() }
        }
        return START_REDELIVER_INTENT                                                  // Android starts it again after a crash
    }
    override fun onDestroy() { run = false; port?.close(); if (this::sock.isInitialized) { sock.close(); net.close() }; super.onDestroy() }
}

/** Link page. */
class MavCard(act: MainActivity, private val radioOn: () -> Boolean?) : WorkCard(act, "MAVLink sharing (experimental)") {
    private val on = ToggleRow(act, "Share with another computer", "") { v -> if (v && MavShare.host.isEmpty()) { back(false); address { bg { MavShare.set(true) } } } else bg { MavShare.set(v) } }
    private val ctl = ToggleRow(act, "Allow control", "") { v ->
        if (v) { ctlBack(); Confirm.ask(act, "Allow control from ${MavShare.host}?\n\nThat computer can change flight modes, missions and parameters, also in flight. The last command counts, whoever sends it.", "Allow control", danger = true) { bg { MavShare.setControl(true) } } }
        else bg { MavShare.setControl(false) }
    }
    private val sources = Ui.hbox(act, 8); private var shown: Boolean? = null
    private fun sources() {
        val a = MavShare.air; if (a == shown) return
        shown = a; sources.removeAllViews()
        for ((air, t) in listOf(false to "mLRS module", true to "Skydroid air unit")) sources.addView(Ui.button(act, t, primary = a == air) { if (a != air) bg { MavShare.source(air) } })
    }
    private fun back(v: Boolean) { on.toggle.set(v) }
    private fun ctlBack() { ctl.toggle.set(false) }
    private fun address(then: () -> Unit = {}) = inputDialog(act, "Computer address", "The IP address of the other computer, for example its WireGuard address. Its ground station receives on UDP port 14550.", false, null, MavShare.host) { t ->
        bg { MavShare.useHost(t); act.runOnUiThread(then) } }
    private val v = HashMap<String, android.widget.TextView>()
    @Volatile private var busy = false
    init {
        view.addView(Ui.text(act, "Source", 15f, 600)); view.addView(sources); sources()
        view.addView(on.view); view.addView(ctl.view)
        val k = listOf("Connection", "Drone", "QGroundControl", "Computer")
        k.forEachIndexed { i, s -> val r = Ui.kvRow(act, s, "–", last = i == k.size - 1); v[s] = r.findViewWithTag("value"); view.addView(r) }
        val b = Ui.hbox(act, 10); b.addView(Ui.button(act, "Computer address…") { address() }); view.addView(b)
    }
    override fun refresh() {
        if (busy) return; busy = true; val radio = radioOn()
        Thread {
            val s = MavShare.status(); val h = MavShare.host; val air = MavShare.air; val eth = !air || RadioTemp.reachable()
            act.runOnUiThread { busy = false; sources(); val c = s?.optBoolean("control") == true
                on.toggle.isEnabled = Local.isSystem && (s != null || !air || (radio == true && eth)); on.toggle.set(s != null)
                on.sub.text = when { air && radio != true -> "Requires the internal radio to be on"; !eth -> "Set Ethernet to Skydroid radio on the Network page"
                    air -> (if (s != null) "On until a restart" else "Off") + ". QGroundControl receives serial port 0 of the air unit directly"
                    s != null -> "H30NG uses the mLRS module and passes the data on. Off after a restart"
                    else -> "Off. QGroundControl uses the mLRS module directly" }
                ctl.toggle.isEnabled = s != null; ctl.toggle.set(c)
                ctl.sub.text = if (c) "The computer can control the drone" else "The computer can only watch"
                fun live(k: String) = (s?.optLong(k, -1) ?: -1) in 0..5000
                v["Connection"]?.text = s?.optString("usb") ?: "–"
                v["Drone"]?.text = when { s == null -> "–"; live("vehicle_ms") -> "connected · ID ${s.optInt("vehicle")}"; else -> "no data" }
                v["QGroundControl"]?.text = when { s == null -> "–"; air -> "direct from the air unit"; live("qgc_ms") -> "connected"; else -> "not active" }
                v["Computer"]?.text = when { h.isEmpty() -> "no address"; s == null -> h; live("pc_ms") -> "$h · connected"; else -> "$h · no answer" }
            }
        }.start()
    }
}
