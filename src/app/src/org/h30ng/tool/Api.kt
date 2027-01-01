package org.h30ng.tool

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * The app's API: HTTP with JSON on port 8030, for a computer or a script (docs/API.md). Off by default. "USB" listens on 127.0.0.1 only and is
 * reached with adb forward; "network" also on Wi-Fi, an Ethernet port in Android mode and a VPN, never on the mobile network and never on the
 * radio link. Every request needs the key. What it can do is listed in ApiFunctions.kt; this file is the server, the jobs and the settings.
 */
object Api {
    const val PORT = 8030; const val ROOT = "/api/v1"
    enum class Mode(val label: String) { OFF("Off"), USB("USB only"), NETWORK("USB and network") }
    private val prefs get() = Local.ctx.getSharedPreferences("api", Context.MODE_PRIVATE)
    var mode: Mode
        get() = Mode.values().getOrElse(prefs.getInt("mode", 0)) { Mode.OFF }
        set(m) { prefs.edit().putInt("mode", m.ordinal).commit(); Log.i(Local.TAG, "api: ${m.label}"); sync() }
    /** Every change opens its page and card on the screen. */
    var showChanges: Boolean get() = prefs.getBoolean("show", true); set(v) = prefs.edit().putBoolean("show", v).apply()
    /** For the bench: nobody has to tap. Only until the controller restarts, and never switched on through the API itself. */
    var skip: Boolean
        get() = mode != Mode.OFF && prefs.getString("skip", "") == Slots.bootId()
        set(v) { prefs.edit().putString("skip", if (v) Slots.bootId() else "").commit(); Log.i(Local.TAG, "api: confirmations ${if (v) "skipped" else "required"}") }

    @Synchronized fun key(): String = prefs.getString("key", null) ?: newKey()
    @Synchronized fun newKey(): String {
        val abc = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"; val r = java.security.SecureRandom()     // without 0 O 1 l I
        val k = (1..32).map { abc[r.nextInt(abc.length)] }.joinToString("")
        prefs.edit().putString("key", k).commit(); closeAll(); return k
    }

    /** Starts or stops the service according to the setting. */
    fun sync() { val i = Intent(Local.ctx, ApiService::class.java)
        if (Local.isSystem && mode != Mode.OFF) Local.ctx.startForegroundService(i) else Local.ctx.stopService(i) }

    // ---- server ----
    private var srv: ServerSocket? = null; private var bound: Mode? = null
    private val open = CopyOnWriteArrayList<Socket>()
    /** Connections that have not shown the key yet, oldest first. They have their own places, so they can't keep out who has the key. */
    private val waiting = ArrayDeque<Socket>()
    private fun admit(c: Socket): Boolean = synchronized(waiting) { waiting.remove(c) }
    @Volatile var error = ""; private set
    /** For the card. */
    @Volatile var last = ""; private set
    val running get() = bound != null
    private fun closeAll() { for (s in open + synchronized(waiting) { waiting.toList() }) try { s.close() } catch (e: IOException) { } }

    @Synchronized fun listen() {
        val m = mode; if (m == bound) return
        close(); if (m == Mode.OFF) return
        try {
            val s = ServerSocket(); s.reuseAddress = true
            s.bind(InetSocketAddress(InetAddress.getByName(if (m == Mode.USB) "127.0.0.1" else "0.0.0.0"), PORT), 16)
            srv = s; bound = m; error = ""; ApiFiles.clean()
            Thread({ accept(s) }, "api").start(); Log.i(Local.TAG, "api: port $PORT, ${m.label}")
        } catch (e: IOException) { error = "Port $PORT is not available: ${e.message}"; Log.w(Local.TAG, "api: $e") }
    }
    @Synchronized fun close() { try { srv?.close() } catch (e: IOException) { }; srv = null; bound = null; closeAll() }

    private fun accept(s: ServerSocket) {
        while (!s.isClosed) try {
            val c = s.accept()
            if (!allowed(c)) { c.close(); continue }
            val old = synchronized(waiting) { waiting.addLast(c); if (waiting.size > 20) waiting.removeFirst() else null }
            try { old?.close() } catch (e: IOException) { }
            Thread({ try { c.soTimeout = 15_000; c.tcpNoDelay = true; Request(c).serve() } catch (e: Exception) { if (e !is IOException) Log.w(Local.TAG, "api", e) }
                finally { admit(c); open.remove(c); try { c.close() } catch (e: IOException) { } } }, "api-request").start()
        } catch (e: IOException) { if (!s.isClosed) Thread.sleep(200) }
    }

    private fun radioNet(a: InetAddress) = a.address.let { it.size == 4 && it[0] == 192.toByte() && it[1] == 168.toByte() && it[2] == 144.toByte() }
    /** Which way a connection came in decides, by the interface that has the address it was made to. */
    private fun allowed(c: Socket): Boolean {
        val l = c.localAddress; val r = c.inetAddress
        if (l.isLoopbackAddress) return r.isLoopbackAddress
        if (mode != Mode.NETWORK || radioNet(l) || radioNet(r)) return false
        val i = try { NetworkInterface.getByInetAddress(l)?.name } catch (e: IOException) { null } ?: return false
        return if (i.startsWith("eth")) Eth.android() else listOf("wlan", "softap", "ap", "tun", "wg", "ppp", "rndis", "usb").any { i.startsWith(it) }
    }
    /** Addresses a computer can use in network mode. */
    fun addresses(): List<String> = listOfNotNull(Device.ipv4("wlan0"), if (Eth.android()) Device.ipv4("eth0") else null, Vpn.state()?.address?.takeIf { it.isNotEmpty() && ':' !in it })

    // ---- wrong keys: from the sixth on, that address waits ----
    private val wrong = ConcurrentHashMap<String, Pair<Int, Long>>()
    private fun blocked(who: String) = wrong[who]?.let { (n, at) -> n >= 5 && SystemClock.elapsedRealtime() - at < 10_000 } == true
    private fun check(who: String, given: String): Boolean {
        val ok = java.security.MessageDigest.isEqual(given.toByteArray(), key().toByteArray())
        if (ok) wrong.remove(who) else { if (wrong.size > 200) wrong.clear(); wrong[who] = ((wrong[who]?.first ?: 0) + 1) to SystemClock.elapsedRealtime(); Log.w(Local.TAG, "api: wrong key from $who") }
        return ok
    }

    class Fail(val code: Int, message: String) : Exception(message)

    /** One request per connection. */
    private class Request(val c: Socket) {
        val inp = BufferedInputStream(c.getInputStream(), 8192); val out: OutputStream = c.getOutputStream()
        val from: String = c.inetAddress.hostAddress ?: "?"
        val head = HashMap<String, String>(); var method = ""; var path = ""; val query = JSONObject()

        private fun line(max: Int): String { val b = StringBuilder()
            while (true) { val k = inp.read(); if (k < 0) throw IOException("closed"); if (k == 10) return b.toString().trimEnd('\r'); b.append(k.toChar()); if (b.length > max) throw Fail(431, "request too large") } }
        private fun send(code: Int, type: String, d: ByteArray, extra: String = "") {
            out.write(("HTTP/1.1 $code ${TEXT[code] ?: "Status"}\r\nContent-Type: $type\r\nContent-Length: ${d.size}\r\nCache-Control: no-store\r\n${extra}Connection: close\r\n\r\n").toByteArray()); out.write(d); out.flush() }
        private fun json(code: Int, o: JSONObject) = send(code, "application/json; charset=utf-8", (o.toString().replace("\\/", "/") + "\n").toByteArray())
        private fun fail(code: Int, m: String) = json(code, JSONObject().put("ok", false).put("error", m))

        fun serve() {
            try {
                val f = line(4096).split(' '); if (f.size != 3 || !f[2].startsWith("HTTP/1.")) throw Fail(400, "not an HTTP request")
                method = f[0]; path = java.net.URLDecoder.decode(f[1].substringBefore('?').replace("+", "%2B"), "UTF-8").trimEnd('/')
                for (q in f[1].substringAfter('?', "").split('&')) if ('=' in q) query.put(q.substringBefore('='), java.net.URLDecoder.decode(q.substringAfter('='), "UTF-8"))
                while (true) { val l = line(4096); if (l.isEmpty()) break; if (head.size > 60) throw Fail(431, "request too large"); head[l.substringBefore(':').trim().toLowerCase()] = l.substringAfter(':', "").trim() }
                if (blocked(from)) throw Fail(429, "Too many wrong keys. Wait 10 seconds")
                if (!check(from, head["authorization"].orEmpty().removePrefix("Bearer ").trim())) throw Fail(401, "The key is missing or wrong. It is shown on the Network page")
                if (!admit(c)) throw IOException("closed")
                if (open.size >= 20) throw Fail(503, "Too many connections at once (20)"); open.add(c)
                if (path != ROOT && !path.startsWith("$ROOT/")) throw Fail(404, "Unknown path. All paths start with $ROOT")
                last = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date()) + " · $method ${path.removePrefix(ROOT).ifEmpty { "/" }.take(40)} · $from"
                route(path.removePrefix(ROOT))
            } catch (e: Fail) { fail(e.code, e.message!!) }
            catch (e: IOException) { throw e }
            catch (e: Exception) { Log.w(Local.TAG, "api", e); fail(500, e.message ?: e.toString()) }
        }

        private fun size() = head["content-length"]?.toLongOrNull()?.takeIf { it >= 0 } ?: if (method == "PUT" || "transfer-encoding" in head) throw Fail(411, "Content-Length required") else 0L
        private fun go() { if (head["expect"].equals("100-continue", true)) { out.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray()); out.flush() } }

        private fun route(p: String) {
            if (p.startsWith("/files/")) { file(p.removePrefix("/files/")); return }
            when (method) {
                "GET", "HEAD" -> {
                    if (p.isEmpty()) { json(200, ApiFunctions.list()); return }
                    if (p.startsWith("/jobs/")) { json(200, (Job.find(p.removePrefix("/jobs/")) ?: throw Fail(404, "Unknown job")).json()); return }
                    ApiFunctions.streams[p]?.let { stream(it.second); return }
                    if (p == "/ui/screenshot") { send(200, "image/png", ApiUi.screenshot()); return }
                    val r = ApiFunctions.reads[p] ?: throw Fail(if (p in ApiFunctions.changes) 405 else 404, if (p in ApiFunctions.changes) "This is a change: use POST" else "Unknown path. GET $ROOT lists everything")
                    val o = try { r.second(query) } catch (e: IOException) { throw Fail(503, e.message ?: e.toString()) }
                    json(200, if (o.has("ok")) o else o.put("ok", true))
                }
                "POST" -> {
                    val fn = ApiFunctions.changes[p] ?: throw Fail(if (p in ApiFunctions.reads) 405 else 404, if (p in ApiFunctions.reads) "This can only be read: use GET" else "Unknown path. GET $ROOT lists everything")
                    val n = size(); if (n > 65536) throw Fail(413, "request too large"); go()
                    val b = ByteArray(n.toInt()); var k = 0; while (k < b.size) { val r = inp.read(b, k, b.size - k); if (r < 0) throw IOException("closed"); k += r }
                    val a = try { if (b.isEmpty()) JSONObject() else JSONObject(String(b, Charsets.UTF_8)) } catch (e: org.json.JSONException) { throw Fail(400, "The body is not a JSON object") }
                    val wait = (a.remove("wait") as? Number)?.toLong()?.coerceIn(0, 600)
                    val sure = a.remove("confirm_not_in_flight") == true
                    fn.check(a)
                    if (fn.flight?.invoke(a) == true && !sure) throw Fail(400, "This interrupts the control link or the power of a device. Add \"confirm_not_in_flight\": true")
                    val j = Job(fn, a, from); j.start()
                    j.await((wait ?: if (fn.screen.isNotEmpty()) 90 else 45) * 1000)
                    json(j.code, j.json())
                }
                else -> throw Fail(405, "Use GET, POST, PUT or DELETE")
            }
        }

        private fun file(name: String) {
            val f = ApiFiles.named(name)
            when (method) {
                "PUT" -> { val n = size(); if (n > 4L shl 30 || f.parentFile!!.usableSpace < n + (1L shl 29)) throw Fail(413, "Not enough free storage"); go(); ApiFiles.receive(inp, n, f)
                    Log.i(Local.TAG, "api: $from sent a file of ${n / 1024} KB"); json(200, JSONObject().put("ok", true).put("file", f.name).put("size", n)) }
                "DELETE" -> { if (!f.delete()) throw Fail(404, "Unknown file"); json(200, JSONObject().put("ok", true)) }
                else -> throw Fail(405, "Use PUT or DELETE")
            }
        }

        /** Server-sent events until the other side leaves. [next] gives the text of one event, and waits as long as it needs. */
        private fun stream(next: (JSONObject) -> () -> JSONObject?) {
            val f = next(query)
            out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray()); out.flush()
            while (!c.isClosed) { val o = f() ?: continue; out.write("data: $o\n\n".toByteArray()); out.flush() }
        }
    }
    private val TEXT = mapOf(200 to "OK", 202 to "Accepted", 400 to "Bad Request", 401 to "Unauthorized", 403 to "Forbidden", 404 to "Not Found", 405 to "Method Not Allowed",
        409 to "Conflict", 411 to "Length Required", 413 to "Payload Too Large", 429 to "Too Many Requests", 431 to "Request Header Fields Too Large", 500 to "Internal Server Error", 503 to "Service Unavailable")

    /** One change. Goes on when the client leaves; the result can be asked for later. Only one at a time, except those that end or steer another. */
    class Job(val fn: ApiFunctions.Change, private val args: JSONObject, private val from: String) {
        companion object {
            private val all = ArrayList<Job>(); private val count = AtomicInteger((System.currentTimeMillis() / 1000 % 100000).toInt() * 10)
            @Volatile private var active: Job? = null
            fun find(id: String) = synchronized(all) { all.firstOrNull { it.id == id } }
            fun list() = JSONArray(synchronized(all) { all.toList() }.map { it.json() })
            /** What stands in the way of another change, also when it was started on the screen. */
            fun obstacle(): String? = active?.let { "Another change is in progress: ${it.fn.path}" } ?: when {
                RadioFw.busy -> "The radio firmware is being updated"; AirFw.busy -> "The air unit firmware is being updated"; StickFw.phase == StickFw.Phase.RUNNING -> "The stick firmware is being updated"
                BootInstall.phase == BootInstall.Phase.PREPARING || BootInstall.phase == BootInstall.Phase.RUNNING -> "A boot image is being written"
                SkyRadio.Pairing.running -> "Pairing is in progress"; else -> null }
        }
        val id = "${count.incrementAndGet()}"
        @Volatile private var state = "running"; @Volatile private var message = ""; @Volatile private var part: Float? = null
        @Volatile private var result: JSONObject? = null; @Volatile private var err: Fail? = null
        private val end = java.util.concurrent.CountDownLatch(1)
        fun await(ms: Long) = end.await(ms, java.util.concurrent.TimeUnit.MILLISECONDS)
        val code get() = when { end.count > 0 -> 202; err != null -> err!!.code; else -> 200 }
        fun json(): JSONObject = JSONObject().put("ok", err == null).put("job", id).put("path", fn.path).put("state", state).apply {
            if (message.isNotEmpty() && end.count > 0) put("message", message); part?.let { if (end.count > 0) put("progress", Math.round(it * 100) / 100.0) }
            err?.let { put("error", it.message) }; result?.let { for (k in it.keys()) if (!has(k)) put(k, it.get(k)) } }

        fun start() {
            synchronized(Job) {
                if (!fn.free) { obstacle()?.let { throw Fail(409, it) }; active = this }
                synchronized(all) { all.add(this); while (all.size > 50) all.removeAt(0) }
            }
            Thread({ var opened = false
                try {
                    fn.guard?.invoke(args)
                    if (showChanges) { ApiUi.reveal(fn); opened = true }
                    result = fn.run(args, this) ?: JSONObject(); state = "done"
                } catch (e: Fail) { err = e; state = if (e.code == 403) "declined" else "failed" }
                catch (e: IllegalArgumentException) { err = Fail(400, text(e)); state = "failed" }
                catch (e: Exception) { err = Fail(500, text(e)); state = "failed"; Log.w(Local.TAG, "api: ${fn.path}: $e") }
                finally {
                    synchronized(Job) { if (active === this) active = null }
                    Log.i(Local.TAG, "api: ${fn.path} from $from: $state${err?.let { " (${it.message})" } ?: ""}")
                    ApiUi.changed(fn, opened); end.countDown()
                } }, "api-job").start()
        }
        private fun text(e: Exception) = ((e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e).let { it.message ?: it.toString() }

        fun tell(m: String, f: Float? = null) { message = m; part = f }
        /** Somebody at the controller has to tap the question; not needed while confirmations are switched off for the bench. */
        fun ask(question: String, yes: String, danger: Boolean = false) {
            if (skip) return
            state = "waiting"; message = "Waiting for confirmation on the controller's screen (unlock it if necessary)"
            if (!ApiUi.ask("Requested through the API (${if (from == "127.0.0.1") "USB" else from})\n\n$question", yes, danger)) throw Fail(403, "Not confirmed on the controller's screen")
            state = "running"; message = ""
        }
        /** Result of the app's own background commands. */
        fun local(cmd: String, vararg a: Pair<String, Any?>): JSONObject { val r = RootClient.callSync(cmd, mapOf(*a)); if (!r.optBoolean("ok")) throw IllegalStateException(r.optString("error", "failed")); return r }
    }
}

/** Files a client sends for a later request (firmware, scripts, pictures). Removed after a day. */
object ApiFiles {
    private val dir get() = File(Local.ctx.cacheDir, "api").apply { mkdirs() }
    fun named(n: String): File { if (!Regex("[A-Za-z0-9_-][A-Za-z0-9._ -]{0,79}").matches(n)) throw Api.Fail(400, "Use a file name of letters, digits, - _ and ."); return File(dir, n) }
    fun clean() { dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000 }?.forEach { it.delete() } }
    fun list() = dir.listFiles().orEmpty().filter { !it.name.endsWith(".part") }.sortedBy { it.name }
    fun receive(i: InputStream, n: Long, f: File) {
        val t = File(f.path + ".part"); var ok = false
        try { t.outputStream().use { o -> val b = ByteArray(65536); var left = n
            while (left > 0) { val k = i.read(b, 0, minOf(left, b.size.toLong()).toInt()); if (k < 0) throw IOException("closed"); o.write(b, 0, k); left -= k } }
            ok = t.renameTo(f); check(ok) { "the file could not be saved" } } finally { if (!ok) t.delete() }
    }
    /** A name sent before, or a full path in the controller's shared storage. */
    fun get(s: String): File {
        val f = if ('/' in s) File(s).canonicalFile.also { x -> val root = android.os.Environment.getExternalStorageDirectory().canonicalPath
            if (!x.path.startsWith("$root/")) throw Api.Fail(400, "Only files in $root, or files sent with PUT ${Api.ROOT}/files/<name>") } else named(s)
        if (!f.isFile || !f.canRead()) throw Api.Fail(400, "The file does not exist: $s"); return f
    }
}

/** Keeps the API reachable with another app in front. */
class ApiService : Service() {
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        Local.init(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("api", "API", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 9, Intent(this, MainActivity::class.java).putExtra("page", "network"), PendingIntent.FLAG_UPDATE_CURRENT)
        startForeground(9, Notification.Builder(this, "api").setSmallIcon(R.drawable.ic_network).setContentIntent(open)
            .setContentTitle("API is on").setContentText(if (Api.mode == Api.Mode.NETWORK) "Available over USB and the network" else "Available over USB").build())
        Thread { Api.listen() }.start()
        return START_STICKY
    }
    override fun onDestroy() { Thread { Api.close() }.start(); super.onDestroy() }
}
