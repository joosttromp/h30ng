package org.h30ng.tool

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket

/**
 * Video sharing (experimental): passes the RTSP stream of a camera on the aircraft on to one other computer (the one of the MAVLink
 * sharing), so that this computer doesn't need access to the radio's network. The video isn't converted. Off after every restart.
 */
object VideoShare {
    const val PORT = 8554
    private val prefs get() = Local.ctx.getSharedPreferences("h30ng", Context.MODE_PRIVATE)
    val camera: String get() = prefs.getString("video_camera", "").orEmpty()
    val mobile: Boolean get() = prefs.getBoolean("video_mobile", false)
    fun setMobile(on: Boolean) = prefs.edit().putBoolean("video_mobile", on).apply()
    @Volatile var service: VideoService? = null

    class Cam(val host: String, val port: Int, val path: String)
    fun cam(t: String = camera): Cam? = Regex("^rtsp://(?:[^/@]*@)?([^/:]+)(?::(\\d{1,5}))?(/.*)?$", RegexOption.IGNORE_CASE).find(t.trim())?.destructured
        ?.let { (h, p, path) -> Cam(h, p.toIntOrNull() ?: 554, path.ifEmpty { "/" }) }?.takeIf { it.port in 1..65535 }
    fun checkCamera(t: String): Cam = cam(t) ?: throw IllegalArgumentException("Enter the complete address, for example rtsp://192.168.144.108:554/stream=0")
    /** Only while sharing is off. */
    fun forgetCamera() { prefs.edit().remove("video_camera").commit() }
    fun setCamera(t: String) {
        val c = checkCamera(t)
        prefs.edit().putString("video_camera", "rtsp://${c.host}:${c.port}${c.path}").commit(); service?.closeAll("other camera")
    }
    fun set(on: Boolean) { val i = Intent(Local.ctx, VideoService::class.java); if (on) Local.ctx.startForegroundService(i) else Local.ctx.stopService(i); Thread.sleep(500) }

    /** What the other computer opens. */
    fun url(): String? { val a = Vpn.state()?.address?.takeIf { it.isNotEmpty() } ?: Device.ipv4("wlan0") ?: return null; return "rtsp://$a:$PORT${cam()?.path ?: return null}" }

    /** Android's internet connection is the mobile network now. A VPN always uses that connection. */
    fun onMobile(): Boolean {
        val cm = Local.ctx.getSystemService(ConnectivityManager::class.java)
        val n = cm.allNetworks.mapNotNull { cm.getNetworkCapabilities(it) }.filter { it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }
        return n.any { it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) } &&
            n.none { !it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) }
    }
    /** This connection runs over the mobile network, directly or inside the VPN. A computer on the same Wi-Fi never does. */
    fun overMobile(local: InetAddress): Boolean {
        val i = NetworkInterface.getByInetAddress(local)?.name ?: return true           // address gone: network just changed
        return if (i.startsWith("wlan") || i.startsWith("eth") || i.startsWith("rndis") || i.startsWith("usb")) false else i.contains("rmnet") || onMobile()
    }
}

class VideoService : Service() {
    @Volatile private var run = false
    private var srv: ServerSocket? = null
    private val links = java.util.concurrent.CopyOnWriteArrayList<Link>()
    @Volatile var error = ""; private set
    @Volatile var blocked = 0L; private set                                  // when a connection was refused or ended because of mobile data
    @Volatile private var total = 0L
    @Volatile var rate = 0L; private set                                      // bit/s
    val watching get() = links.any { it.bytes > 100_000 }
    val connected get() = links.isNotEmpty()
    fun closeAll(why: String) { for (l in links) l.close(why) }

    /** Even port for the video, the next one for the reports that go with it (RTP / RTCP). */
    private class Pair2 { val rtp: DatagramSocket; val ctl: DatagramSocket
        init { var a: DatagramSocket? = null; var b: DatagramSocket? = null; var p = 20000 + 2 * (SystemClock.uptimeMillis() % 10000).toInt()
            for (i in 0..200) { p += 2; try { a = DatagramSocket(p); b = DatagramSocket(p + 1); break } catch (e: IOException) { a?.close(); a = null } }
            rtp = a ?: throw IOException("no free port"); ctl = b!!; rtp.receiveBufferSize = 1 shl 20; rtp.soTimeout = 1000; ctl.soTimeout = 1000 }
        operator fun get(i: Int) = if (i == 0) rtp else ctl
        fun close() { rtp.close(); ctl.close() } }

    /** One stream (video, or sound). Each side is either UDP or "inside the connection" (a pair of channel numbers). */
    private class Track(val cseq: String, val request: List<String>) {
        var pcUdp: Pair2? = null; var pcPorts = 0 to 0; var pcCh = -1 to -1
        var camUdp: Pair2? = null; @Volatile var camPorts = 0 to 0; @Volatile var camCh = -1 to -1
        fun close() { pcUdp?.close(); camUdp?.close() } }

    /**
     * One player and its own connection to the camera. The camera is asked for UDP: over the radio link a lost packet is better skipped than
     * sent again. Only a camera that refuses gets TCP. The player has what it asks for, UDP or TCP.
     */
    private inner class Link(val pc: Socket, val c: VideoShare.Cam) {
        val cam = Socket(); @Volatile var bytes = 0L; @Volatile var writing = 0L; @Volatile var lastData = 0L; @Volatile var playing = false; private var closed = false
        private val tracks = java.util.concurrent.CopyOnWriteArrayList<Track>(); private val waiting = java.util.concurrent.ConcurrentHashMap<String, Track>()
        @Volatile private var channel = 0
        fun close(why: String) { synchronized(this) { if (closed) return; closed = true }
            links.remove(this); for (s in listOf(pc, cam)) try { s.close() } catch (e: IOException) {}; tracks.forEach { it.close() }
            Log.i(Local.TAG, "video: ended ($why), ${bytes / 1024} KB") }
        private fun go(name: String, f: () -> Unit) = Thread({ try { f() } catch (e: Exception) { close(e.message ?: "$e") } }, name).start()
        fun start() = go("video-up") {
            try { cam.receiveBufferSize = 262144; cam.connect(InetSocketAddress(c.host, c.port), 4000); cam.tcpNoDelay = true; error = "" } catch (e: IOException) { error = "camera does not answer"; try { SkyRadio.wake(listOf(c.host)) } catch (x: Exception) {}; throw e }
            go("video-down") { down() }; up() }
        private fun toPc(b: ByteArray, n: Int = b.size) = synchronized(pc) { writing = SystemClock.elapsedRealtime(); pc.getOutputStream().write(b, 0, n); writing = 0 }
        private fun toCam(b: ByteArray) = synchronized(cam) { cam.getOutputStream().write(b) }
        private fun frame(ch: Int, d: ByteArray, off: Int, n: Int): ByteArray { val f = ByteArray(n + 4); f[0] = '$'.code.toByte(); f[1] = ch.toByte(); f[2] = (n shr 8).toByte(); f[3] = n.toByte(); System.arraycopy(d, off, f, 4, n); return f }

        /** From the camera to the player; i: 0 = video, 1 = report. */
        private fun out(t: Track, i: Int, d: ByteArray, off: Int, n: Int) {
            bytes += n; total += n; lastData = SystemClock.elapsedRealtime(); val u = t.pcUdp
            if (u == null) toPc(frame(if (i == 0) t.pcCh.first else t.pcCh.second, d, off, n))
            else try { u[i].send(DatagramPacket(d, off, n, pc.inetAddress, if (i == 0) t.pcPorts.first else t.pcPorts.second)) } catch (e: IOException) { if (u[i].isClosed) throw e }
        }
        /** The player's own reports, to the camera. */
        private fun back(t: Track, d: ByteArray, off: Int, n: Int) { val u = t.camUdp
            if (u == null) { if (t.camCh.second >= 0) toCam(frame(t.camCh.second, d, off, n)) }
            else if (t.camPorts.second > 0) try { u.ctl.send(DatagramPacket(d, off, n, cam.inetAddress, t.camPorts.second)) } catch (e: IOException) { if (u.ctl.isClosed) throw e } }
        private fun listen(s: DatagramSocket, from: InetAddress, name: String, f: (ByteArray, Int) -> Unit) = go(name) { val b = ByteArray(65536); val p = DatagramPacket(b, b.size)
            while (!s.isClosed) { p.length = b.size; try { s.receive(p) } catch (e: java.net.SocketTimeoutException) { continue } catch (e: IOException) { break }
                if (p.address == from) f(b, p.length) } }

        private inner class Reader(i: InputStream) { val i = BufferedInputStream(i, 65536)
            fun full(b: ByteArray, from: Int = 0) { var n = from; while (n < b.size) { val k = i.read(b, n, b.size - n); if (k < 0) throw IOException("connection closed"); n += k } }
            /** Calls [data] for packets inside the connection and [text] for a request or answer; returns at the end of the stream. */
            fun run(data: (Int, ByteArray) -> Unit, text: (MutableList<String>, ByteArray) -> Unit) { while (true) {
                val f = i.read(); if (f < 0) return
                if (f == '$'.code) { val h = ByteArray(3); full(h); val b = ByteArray((h[1].toInt() and 255) shl 8 or (h[2].toInt() and 255)); full(b); data(h[0].toInt() and 255, b); continue }
                if (f == 13 || f == 10) continue
                val sb = StringBuilder().append(f.toChar())
                while (!sb.endsWith("\r\n\r\n")) { val k = i.read(); if (k < 0 || sb.length > 16000) throw IOException("not RTSP"); sb.append(k.toChar()) }
                val l = sb.removeSuffix("\r\n\r\n").split("\r\n").toMutableList(); val b = ByteArray((head(l, "Content-Length")?.toIntOrNull() ?: 0).coerceIn(0, 262144)); full(b); text(l, b) } } }
        private fun head(l: List<String>, k: String) = l.firstOrNull { it.startsWith("$k:", true) }?.substringAfter(':')?.trim()
        private fun put(l: MutableList<String>, k: String, v: String) { val i = l.indexOfFirst { it.startsWith("$k:", true) }; if (i >= 0) l[i] = "$k: $v" else l.add("$k: $v") }
        private fun text(l: List<String>, b: ByteArray) = (l.joinToString("\r\n") + "\r\n\r\n").toByteArray(Charsets.ISO_8859_1) + b
        private fun two(s: String, k: String) = Regex("(?:^|;)\\s*$k=(\\d+)(?:-(\\d+))?", RegexOption.IGNORE_CASE).find(s)?.let { val a = it.groupValues[1].toInt(); a to (it.groupValues[2].toIntOrNull() ?: a + 1) }

        private fun up() { Reader(pc.getInputStream()).run({ ch, d -> tracks.firstOrNull { it.pcUdp == null && it.pcCh.second == ch }?.let { back(it, d, 0, d.size) } }) { l, body ->
            val q = l[0].split(' ').toMutableList(); if (q.size != 3) throw IOException("not RTSP")
            Regex("^rtsps?://[^/]*(/.*)?$", RegexOption.IGNORE_CASE).find(q[1])?.let { m -> q[1] = "rtsp://${c.host}:${c.port}" + m.groupValues[1].let { p -> if (p.isEmpty() || p == "/") c.path else p } }
            l[0] = q.joinToString(" "); val cseq = head(l, "CSeq") ?: "0"
            if (q[0] == "PLAY") { lastData = SystemClock.elapsedRealtime(); playing = true }
            if (q[0] == "PAUSE" || q[0] == "TEARDOWN") playing = false
            val want = head(l, "Transport")
            if (q[0] == "SETUP" && want != null) {
                val t = Track(cseq, l.toList()); val o = want.split(',').map { it.trim() }.firstOrNull { "multicast" !in it.lowercase() && ("/TCP" in it.uppercase() || two(it, "client_port") != null) }
                if (o == null) { toPc("RTSP/1.0 461 Unsupported Transport\r\nCSeq: $cseq\r\n\r\n".toByteArray()); return@run }
                tracks.add(t)
                if ("/TCP" in o.uppercase()) t.pcCh = two(o, "interleaved") ?: ((tracks.size - 1) * 2).let { it to it + 1 }
                else { t.pcPorts = two(o, "client_port")!!; val u = Pair2(); t.pcUdp = u; listen(u.ctl, pc.inetAddress, "video-report") { b, n -> back(t, b, 0, n) } }
                val u = Pair2(); t.camUdp = u; put(l, "Transport", "RTP/AVP;unicast;client_port=${u.rtp.localPort}-${u.ctl.localPort}"); waiting[cseq] = t
            }
            toCam(text(l, body)) }
            close("player") }

        private fun down() { Reader(cam.getInputStream()).run({ ch, d -> for (t in tracks) if (t.camUdp == null) { if (ch == t.camCh.first) out(t, 0, d, 0, d.size) else if (ch == t.camCh.second) out(t, 1, d, 0, d.size) } }) { l, body ->
            val t = if (l[0].startsWith("RTSP/")) waiting.remove(head(l, "CSeq") ?: "") else null
            if (t != null) { val code = l[0].split(' ').getOrNull(1); val u = t.camUdp; val got = head(l, "Transport").orEmpty()
                if (code == "461" && u != null) {                                            // this camera only has TCP: ask again
                    t.camUdp = null; u.close(); val ch = channel; channel += 2; t.camCh = ch to ch + 1; waiting[t.cseq] = t
                    val r = t.request.toMutableList(); put(r, "Transport", "RTP/AVP/TCP;unicast;interleaved=$ch-${ch + 1}"); Log.i(Local.TAG, "video: the camera has no UDP"); toCam(text(r, ByteArray(0))); return@run }
                if (code == "200") {
                    if ("/TCP" in got.uppercase()) { u?.close(); t.camUdp = null; two(got, "interleaved")?.let { t.camCh = it } }
                    else if (u != null) { t.camPorts = two(got, "server_port") ?: (0 to 0)
                        for (i in 0..1) listen(u[i], cam.inetAddress, "video-in") { b, n -> out(t, i, b, 0, n) } }
                    val p = t.pcUdp; val id = Regex("ssrc=[0-9a-fA-F]+").find(got)?.let { ";" + it.value }.orEmpty()
                    put(l, "Transport", (if (p == null) "RTP/AVP/TCP;unicast;interleaved=${t.pcCh.first}-${t.pcCh.second}"
                        else "RTP/AVP;unicast;client_port=${t.pcPorts.first}-${t.pcPorts.second};server_port=${p.rtp.localPort}-${p.ctl.localPort}") + id)
                    Log.i(Local.TAG, "video: camera ${if (t.camUdp == null) "TCP" else "UDP"}, player ${if (p == null) "TCP" else "UDP"}")
                } else { tracks.remove(t); t.close() }
            }
            toPc(text(l, body)) }
            close("camera") }
    }

    private fun accept(s: ServerSocket) {
        while (run) try {
            val c = s.accept(); val pc = try { InetAddress.getByName(MavShare.host) } catch (e: IOException) { null }; val cam = VideoShare.cam()
            if (MavShare.host.isEmpty() || c.inetAddress != pc || cam == null) { Log.w(Local.TAG, "video: refused, not the selected computer"); c.close(); continue }
            if (!VideoShare.mobile && VideoShare.overMobile(c.localAddress)) { blocked = SystemClock.elapsedRealtime(); c.close(); continue }
            c.tcpNoDelay = true; c.keepAlive = true; c.sendBufferSize = 262144          // little video waits here when the network is slow
            while (links.size >= 2) links[0].close("newer connection")
            Link(c, cam).also { links.add(it) }.start(); Log.i(Local.TAG, "video: player connected")
        } catch (e: IOException) { if (run) Thread.sleep(200) }
    }
    private fun watch() { var last = total; var at = SystemClock.elapsedRealtime()
        while (run) { Thread.sleep(500); val now = SystemClock.elapsedRealtime()
            for (l in links) try {
                if (!VideoShare.mobile && VideoShare.overMobile(l.pc.localAddress)) { blocked = now; l.close("mobile data") }
                else if (l.writing.let { it != 0L && now - it > 10_000 }) l.close("player does not read")
                else if (l.playing && now - l.lastData > 60_000) l.close("no data from the camera")
            } catch (e: Exception) { l.close("$e") }
            if (now - at >= 2000) { rate = (total - last) * 8000 / (now - at); last = total; at = now } } }

    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        Local.init(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("video", "Video sharing", NotificationManager.IMPORTANCE_LOW))
        startForeground(7, Notification.Builder(this, "video").setSmallIcon(R.drawable.ic_network).setContentTitle("Video sharing is on").setContentText("Available to another computer").setOngoing(true).build())
        if (!run) try {
            val s = ServerSocket(); s.reuseAddress = true; s.bind(InetSocketAddress(VideoShare.PORT)); srv = s; run = true; VideoShare.service = this
            Thread({ accept(s) }, "video-accept").start(); Thread({ watch() }, "video-watch").start(); Log.i(Local.TAG, "video sharing on")
        } catch (e: IOException) { Log.w(Local.TAG, "video: $e"); stopSelf() }
        return START_STICKY
    }
    override fun onDestroy() { run = false; VideoShare.service = null; try { srv?.close() } catch (e: IOException) {}; Thread { closeAll("sharing off") }.start(); Log.i(Local.TAG, "video sharing off"); super.onDestroy() }
}

/** Link page. The computer is the one of the MAVLink sharing. */
class VideoCard(act: MainActivity, private val radioOn: () -> Boolean?) : WorkCard(act, "Video sharing (experimental)") {
    private val on = ToggleRow(act, "Share video with another computer", "") { v -> if (v) { back(); start() } else bg { VideoShare.set(false) } }
    private val mob = ToggleRow(act, "Allow mobile data for video", "") { v -> bg { VideoShare.setMobile(v) } }
    private val v = HashMap<String, android.widget.TextView>()
    private val address = Ui.button(act, "Camera address…") { camera() }
    private fun back() { on.toggle.set(VideoShare.service != null) }
    private fun camera(then: () -> Unit = {}) = inputDialog(act, "Camera address", "The RTSP address of the camera on the air unit, for example rtsp://192.168.144.108:554/stream=0. A user name and password are entered on the other computer.", false, null, VideoShare.camera) { t ->
        bg { VideoShare.setCamera(t); act.runOnUiThread(then) } }
    private fun start() { when {
        MavShare.host.isEmpty() -> android.widget.Toast.makeText(act, "Set the computer address in MAVLink sharing first", android.widget.Toast.LENGTH_LONG).show()
        VideoShare.camera.isEmpty() -> camera { bg { VideoShare.set(true) } }
        else -> bg { VideoShare.set(true) } } }
    init {
        view.addView(on.view); view.addView(mob.view)
        val k = listOf("Camera", "Computer", "Data rate")
        k.forEachIndexed { i, s -> val r = Ui.kvRow(act, s, "–", last = i == k.size - 1); v[s] = r.findViewWithTag("value"); view.addView(r) }
        val b = Ui.hbox(act, 10); b.addView(address); view.addView(b)
    }
    override fun refresh() { val radio = radioOn(); Thread {
        val why = when { radio != true -> "Requires the internal radio to be on"; !RadioTemp.reachable() -> "Set Ethernet to Skydroid radio on the Network page"; else -> null }
        val s = VideoShare.service; val url = VideoShare.url(); val c = VideoShare.cam(); val h = MavShare.host; val m = VideoShare.mobile; val cell = VideoShare.onMobile()
        act.runOnUiThread {
            on.toggle.isEnabled = why == null || s != null; on.toggle.set(s != null); mob.toggle.isEnabled = why == null; mob.toggle.set(m)          // switching off always works
            address.isEnabled = why == null; address.alpha = if (why == null) 1f else 0.4f
            on.sub.text = why ?: if (s == null) "Off" else url?.let { "Open on the computer: $it" } ?: "No Wi-Fi or VPN address"
            mob.sub.text = if (m) "A stream of 4 Mbit/s uses about 1.8 GB per hour" else if (s != null && cell) "Only mobile data is available: the video is paused" else "Video stops when only mobile data is available"
            v["Camera"]?.text = when { c == null -> "no address"; s != null && s.error.isNotEmpty() -> s.error; else -> c.host }
            v["Computer"]?.text = when { h.isEmpty() -> "no address"; s == null -> h; s.watching -> "$h · watching"; s.connected -> "$h · connected"; else -> "$h · not connected" }
            v["Data rate"]?.text = if (s == null || !s.connected) "–" else "%.1f Mbit/s".format(java.util.Locale.US, s.rate / 1e6)
        } }.start() }
}
