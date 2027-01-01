package org.h30ng.tool

import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import org.h30ng.root.Mcu
import java.io.BufferedReader
import java.io.File
import java.io.OutputStreamWriter
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Runs one Lua tool script: the h30ng_lua process (app uid, no root) does the Lua, this class moves CRSF frames
 * between it and the stick controller (H30NG firmware >= 0.9: c0 push, c1 pop, c2 link status) at 20 Hz and hands
 * finished screens (display lists) to the UI. One runner at a time; stop() when the page goes away.
 */
class LuaRunner(private val ctx: android.content.Context, private val script: File,
                private val onFrame: (List<String>) -> Unit, private val onState: (String, Boolean) -> Unit) {
    companion object {
        val PX = intArrayOf(17, 11, 14, 24, 34, 50)          // STD TIN SML MID DBL XXL, in virtual-screen pixels
        fun lineHeight(size: Int) = Math.round(PX[size] * 1.3f)
        fun paint(ctx: android.content.Context, size: Int, bold: Boolean, scale: Float = 1f) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Theme.font(ctx, if (bold) 600 else 400)
            textSize = PX[size] * scale
        }
    }

    private val events = ConcurrentLinkedQueue<String>()
    private val debug = android.util.Log.isLoggable("H30NG-lua", android.util.Log.DEBUG)
    @Volatile private var running = false
    private var thread: Thread? = null
    private var proc: Process? = null
    private val main = Handler(Looper.getMainLooper())

    fun send(event: String) { events.add(event) }

    fun start() {
        running = true
        thread = Thread({ loop() }, "lua-runner").apply { start() }
    }

    fun stop() {
        running = false
        thread?.interrupt()
        try { proc?.destroy() } catch (e: Exception) { }
    }

    private fun state(s: String, ended: Boolean = false) = main.post { onState(s, ended) }

    /** EdgeTX theme roles from the app theme (see h30ng_lua.c COL_*). */
    private fun palette(): List<String> {
        val p = Theme.p
        fun h(c: Int) = "%06x".format(c and 0xFFFFFF)
        val disabled = if (Theme.dark) 0xFF6B7280.toInt() else 0xFF9CA3AF.toInt()
        val roles = listOf(p.text, p.onAccent, p.text, p.onAccent, p.muted, p.accent, p.border, p.bg, p.accent, 0xFF15803D.toInt(),
            p.warnFg, p.badFg, disabled)
        return roles.mapIndexed { i, c -> "pal $i ${h(c)}" }
    }

    private fun fonts(): List<String> = (0 until 6).flatMap { s -> listOf(false, true).map { b ->
        val pt = paint(ctx, s, b)
        val w = (32 until 127).joinToString(" ") { "%.2f".format(java.util.Locale.US, pt.measureText(it.toChar().toString())) }
        "font $s ${if (b) 1 else 0} ${lineHeight(s)} ${Math.round(-pt.ascent())} $w"
    } }

    private fun loop() {
        val exe = Local.bin("h30ng_lua")
        try {
            // read only on H30NG firmware (the stock firmware beeps for each read)
            if (!Mcu.crsfCapable() && ctx.getSharedPreferences("h30ng", 0).getBoolean("mcu_ng", false)) Mcu.readInfo()
            if (!Mcu.crsfCapable()) { state("H30NG stick firmware 0.9 or newer required.", true); return }
            val st = Mcu.crsfStatus() ?: run { state("No reply from the stick controller.", true); return }
            if (st.optInt("output") != 0) { state("Scripts require stick output set to Trainer jack: CRSF on the Link page.", true); return }
            // Drop replies meant for an earlier run: mLRS.lua aborts its download when a parameter arrives out of order.
            // Twice, because the last request of a script that was just stopped may still be answered.
            repeat(2) {
                for (k in 0 until 20) { val (_, left) = Mcu.crsfPop() ?: break; if (left == 0) break }
                Thread.sleep(150)
            }
            val p = ProcessBuilder(exe.path).redirectErrorStream(true).start()
            proc = p
            val w = OutputStreamWriter(p.outputStream)
            val r: BufferedReader = p.inputStream.bufferedReader()
            fun send(s: String) { w.write(s); w.write("\n") }
            for (l in fonts()) send(l)
            for (l in palette()) send(l)
            send("load ${script.path}"); w.flush()
            val first = r.readLine() ?: run { state("The Lua host did not start.", true); return }
            if (first != "ok") { state("Script error: ${first.removePrefix("err ")}", true); return }
            state("Running")
            val pending = ArrayList<String>()
            var nextStatus = 0L
            var lastLink = ""
            var next = System.nanoTime()
            var nRx = 0; var nTx = 0; var nNo = 0; var nRun = 0; var nextLog = System.currentTimeMillis() + 2000
            while (running) {
                // frames from the module
                for (k in 0 until 4) {
                    val (frames, left) = Mcu.crsfPop() ?: break
                    for (f in frames) { send("rx " + f.joinToString("") { "%02x".format(it) }); nRx++
                        if (debug) android.util.Log.d("H30NG-lua", "rx " + f.joinToString("") { "%02x".format(it) }) }
                    if (left == 0) break
                }
                val now = System.currentTimeMillis()
                if (now >= nextStatus) {
                    nextStatus = now + 500
                    Mcu.crsfStatus()?.let { s ->
                        if (s.optInt("output") != 0) { state("Script stopped: stick output changed to the internal radio.", true); return }
                        val link = s.optString("link")
                        if (link.isNotEmpty() && s.optInt("age") < 100) send("rx $link")
                        val up = link.isNotEmpty() && s.optInt("age") < 100
                        val txt = if (up) "Running · module connected" else "Running · no module detected"
                        if (txt != lastLink) { lastLink = txt; state(txt) }
                    }
                }
                send("run " + (events.poll() ?: "0")); w.flush(); nRun++
                var ops: List<String>? = null
                while (true) {
                    val s = r.readLine() ?: run { state("The Lua host stopped.", true); return }
                    when {
                        s.startsWith("tx ") -> pending.add(s.substring(3))
                        s.startsWith("frame") -> {
                            val l = ArrayList<String>(256)
                            while (true) { val t = r.readLine() ?: break; if (t == "end") break; l.add(t) }
                            ops = l
                        }
                        s.startsWith("log ") -> android.util.Log.i("H30NG-lua", s.substring(4))
                        s.startsWith("ret ") -> { if (s != "ret 0") { state("Script ended.", true); ops?.let { o -> main.post { onFrame(o) } }; return }; break }
                        s.startsWith("err ") -> { state("Script error: " + s.substring(4).substringBefore("|stack traceback"), true); return }
                    }
                }
                ops?.let { o -> main.post { onFrame(o) } }
                while (pending.isNotEmpty()) {
                    val hex = pending[0]
                    val b = ByteArray(hex.length / 2) { hex.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
                    if (Mcu.crsfPush(b)) { pending.removeAt(0); nTx++; if (debug) android.util.Log.d("H30NG-lua", "tx $hex") } else { nNo++; break }
                }
                if (pending.size > 32) pending.subList(0, pending.size - 32).clear()
                if (System.currentTimeMillis() >= nextLog) {
                    nextLog += 2000
                    android.util.Log.i("H30NG-lua", "2 s: runs $nRun, rx $nRx, tx $nTx, push refused $nNo, pending ${pending.size}")
                    nRx = 0; nTx = 0; nNo = 0; nRun = 0
                }
                next += 50_000_000L
                val sleep = (next - System.nanoTime()) / 1_000_000L
                if (sleep > 0) Thread.sleep(sleep) else next = System.nanoTime()
            }
        } catch (e: InterruptedException) {
        } catch (e: Exception) {
            if (running) state("Stopped: ${e.message ?: e}", true)
        } finally {
            try { proc?.outputStream?.close() } catch (e: Exception) { }
            try { proc?.destroy() } catch (e: Exception) { }
            running = false
        }
    }
}
