package org.h30ng.tool

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Backend for the pages. Commands the app can do itself (system uid, see Local) are answered in-process; the rest go to
 * the root service h30ngd (abstract unix socket "h30ngd", one JSON object per line each way) when it runs.
 * Request: {"cmd": "...", ...args}. Reply: {"ok": true, ...} or {"ok": false, "error": "..."}.
 * All calls run on a single background thread; callbacks come back on the main thread.
 */
object RootClient {
    const val SOCKET = "h30ngd"
    private val exec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    @Volatile var available: Boolean? = null   // null = not checked yet
        private set

    /** Blocking call; use from a background thread only. */
    fun callSync(cmd: String, args: Map<String, Any?> = emptyMap(), timeoutMs: Int = 8000): JSONObject {
        if (Local.handles(cmd, args)) {
            val r = Local.call(cmd, args)
            if (cmd != "status") return r
            // Root-only parts (switch control, PD details) come from h30ngd when it runs; the gamepad is the app's.
            val root = rootSync("status", emptyMap(), timeoutMs)
            if (!root.optBoolean("ok")) return r.put("root", false)
            return root.put("gamepad", r.opt("gamepad")).put("mobile", r.opt("mobile")).put("root", true).put("source", "app+root")
        }
        return rootSync(cmd, args, timeoutMs)
    }

    private fun rootSync(cmd: String, args: Map<String, Any?>, timeoutMs: Int): JSONObject {
        val req = JSONObject().put("cmd", cmd)
        for ((k, v) in args) req.put(k, v)
        return try {
            LocalSocket().use { s ->
                s.connect(LocalSocketAddress(SOCKET, LocalSocketAddress.Namespace.ABSTRACT))
                s.soTimeout = timeoutMs
                s.outputStream.write((req.toString() + "\n").toByteArray())
                s.outputStream.flush()
                val line = s.inputStream.bufferedReader().readLine() ?: throw java.io.IOException("no reply")
                available = true
                JSONObject(line)
            }
        } catch (e: java.io.IOException) {
            available = false
            JSONObject().put("ok", false).put("error", "H30NG boot patch required").put("offline", true)
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.toString())
        }
    }

    fun call(cmd: String, args: Map<String, Any?> = emptyMap(), cb: (JSONObject) -> Unit = {}) {
        exec.execute {
            val r = callSync(cmd, args)
            main.post { cb(r) }
        }
    }
}
