package org.h30ng.tool

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import org.h30ng.root.Mcu

/**
 * Lua scripts: pick a script (ExpressLRS, mLRS, imported) and run it. The script draws on an 800x480 screen (the
 * EdgeTX TX16S MK3 size the scripts have layouts for), scaled to fit; navigation keys sit next to it.
 * Frames go over the trainer jack (CRSF, both ways) through the H30NG controller firmware.
 */
class LuaPage(act: MainActivity) : Page(act) {
    override val title = "Lua scripts"
    override val subtitle = "ExpressLRS and mLRS module settings over the trainer jack (CRSF)"

    private var runner: LuaRunner? = null
    private lateinit var runCard: LinearLayout
    private lateinit var runTitle: TextView
    private lateinit var runState: TextView
    private lateinit var stopButton: TextView      // "Close" once the script has ended
    private lateinit var screen: LuaScreen
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private val handler = Handler(Looper.getMainLooper())
    private var busy = false
    /** Why scripts cannot run now (null = they can). Set by check() from the controller's live output setting. */
    private var blocked: String? = "Checking the stick controller…"
    private var toLink = false
    private lateinit var banner: LinearLayout
    private lateinit var bannerText: TextView
    private lateinit var bannerButton: View
    private var tick = 0
    private var checking = false

    // ---- for the API (main thread) ----
    override val occupied get() = runner != null
    override fun changed() = fill()
    fun start(s: LuaScripts.Script) = run(s)
    fun end() = stop("Stopped.")
    fun press(ev: String) = runner?.send(ev) ?: throw IllegalStateException("no script is running")
    fun state(): Triple<Boolean, String, List<String>> = Triple(runner != null, if (runCard.visibility == View.VISIBLE) "${runTitle.text}: ${runState.text}" else "", screen.ops)

    override fun build(): View {
        val p = Theme.p
        val col = Ui.vbox(ctx, 20)

        // ---- running script ----
        runCard = Ui.card(ctx, 20, 16, 12).apply { visibility = View.GONE }
        val head = Ui.hbox(ctx, 12).apply { gravity = Gravity.CENTER_VERTICAL }
        runTitle = Ui.text(ctx, "", 16f, 600)
        head.addView(runTitle)
        runState = Ui.text(ctx, "", 14f, 400, p.muted)
        head.addView(runState, Ui.lp(0, Ui.WRAP, 1f))
        stopButton = Ui.button(ctx, "Stop script") { if (runner != null) stop("Stopped.") else runCard.visibility = View.GONE }
        head.addView(stopButton)
        runCard.addView(head)
        val body = Ui.hbox(ctx, 16).apply { gravity = Gravity.TOP }
        screen = LuaScreen(ctx).apply {
            maxHeightPx = ctx.resources.displayMetrics.heightPixels - Ui.dp(ctx, 230)
            reservePx = Ui.dp(ctx, 104 + 16)
        }
        body.addView(screen, Ui.lp(Ui.WRAP, Ui.WRAP))
        body.addView(keys(), Ui.lp(0, Ui.WRAP, 1f))
        runCard.addView(body)
        col.addView(runCard)

        // ---- script list ----
        val c = Ui.card(ctx, 20, 20, 8)
        val h = Ui.hbox(ctx, 12).apply { gravity = Gravity.CENTER_VERTICAL }
        h.addView(Ui.h2(ctx, "Scripts").apply { setPadding(0, 0, 0, 0) }, Ui.lp(0, Ui.WRAP, 1f))
        h.addView(Ui.button(ctx, "Check for updates") { update() })
        h.addView(Ui.button(ctx, "Import…") { act.pickFile("*/*") { uri -> import(uri) } })
        c.addView(h)
        status = Ui.text(ctx, "", 14f, 400, p.text2).apply { visibility = View.GONE }
        c.addView(status)
        banner = Ui.hbox(ctx, 12).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.bg(p.warnBg, 10f, ctx); Ui.pad(this, ctx, 14, 10)
        }
        bannerText = Ui.text(ctx, "", 14f, 500, p.warnFg)
        banner.addView(bannerText, Ui.lp(0, Ui.WRAP, 1f))
        bannerButton = Ui.button(ctx, "Open Link page") { if (hint) Thread { try { JackModule.restart() } catch (e: Exception) { } }.start() else act.show("link") }
        banner.addView(bannerButton)
        c.addView(banner)
        list = Ui.vbox(ctx)
        c.addView(list)
        c.addView(Ui.text(ctx, "Release: script from the latest official release. Development: latest version from GitHub, for beta module firmware. " +
            "Import adds other .lua tool scripts.",
            13f, 400, p.muted).apply { setPadding(0, Ui.dp(ctx, 8), 0, 0) })
        col.addView(c)
        fill()
        return col
    }

    /** Every 5 s while no script runs: may scripts run? Reads the live output from the controller (no beep). */
    override fun refresh() {
        if (runner != null || checking || tick++ % 5 != 0) return
        checking = true
        Thread {
            var link = false; var answers = true
            val why: String? = try {
                val ng = ctx.getSharedPreferences("h30ng", 0).getBoolean("mcu_ng", false)
                if (Mcu.info == null && ng) Mcu.readInfo()
                val st = if (Mcu.crsfCapable()) Mcu.crsfStatus() else null
                when {
                    !Mcu.crsfCapable() -> "Lua scripts require H30NG stick firmware 0.9 or newer."
                    st == null -> "No reply from the stick controller."
                    st.optInt("output") != 0 -> { link = true
                        "Lua scripts require stick output set to Trainer jack: CRSF." }
                    else -> { answers = st.optString("link").isNotEmpty() && st.optInt("age") < 200; null }
                }
            } catch (e: Exception) { "Lua scripts unavailable: ${e.message}" }
            handler.post { checking = false; if (act.isCurrent(this) && runner == null) setBlocked(why, link, answers) }
        }.start()
    }

    private var silent = 0; private var hint = false
    private fun setBlocked(why: String?, link: Boolean, answers: Boolean = true) {
        silent = if (why == null && !answers) silent + 1 else 0
        val h = silent > 0 && JackModule.canRestart()
        if (why == blocked && link == toLink && h == hint) return
        blocked = why; toLink = link; hint = h
        fill()
    }

    private fun fill() {
        val p = Theme.p
        list.removeAllViews()
        banner.visibility = if (blocked == null && !hint) View.GONE else View.VISIBLE
        bannerText.text = blocked ?: if (hint) JackModule.HINT else ""
        bannerButton.visibility = if (toLink || hint) View.VISIBLE else View.GONE
        (bannerButton as android.widget.TextView).text = if (hint) "Restart USB-A port" else "Open Link page"
        val scripts = LuaScripts.list(ctx)
        scripts.forEachIndexed { i, s ->
            val row = Ui.hbox(ctx, 12).apply { gravity = Gravity.CENTER_VERTICAL }
            val t = Ui.vbox(ctx, 2)
            t.addView(Ui.text(ctx, s.name, 15f, 600))
            val sub = when {
                !s.installed && s.builtin -> "Not downloaded. Use Check for updates"
                !s.installed -> "File missing"
                s.builtin -> "${s.version} · script ${s.scriptVersion.ifEmpty { "?" }}" +
                    if (s.dev && LuaScripts.sameAsRelease(ctx, s.id)) " · identical to the release script" else ""
                else -> "Imported · ${s.meta?.optString("source") ?: s.file!!.name}"
            }
            t.addView(Ui.text(ctx, sub, 13f, 400, p.muted))
            row.addView(t, Ui.lp(0, Ui.WRAP, 1f))
            if (s.builtin) for ((dev, label) in listOf(false to "Release", true to "Development"))
                row.addView(choice(label, s.dev == dev) { if (s.dev != dev) { LuaScripts.setDev(ctx, s.id, dev); fill() } })
            if (!s.builtin) row.addView(Ui.button(ctx, "Remove", danger = true) {
                Confirm.ask(act, "Remove ${s.name}?", "Remove", true) {
                    if (runTitle.text == s.name) stop("Stopped.")
                    LuaScripts.remove(ctx, s.id); say("${s.name} removed"); fill()
                }
            })
            val can = s.installed && blocked == null
            row.addView(Ui.button(ctx, "Run", primary = can) { if (can) run(s) }.apply { isEnabled = can; alpha = if (can) 1f else 0.4f })
            Ui.pad(row, ctx, 0, 10)
            if (i < scripts.size - 1) row.background = Ui.bottomLine(ctx)
            list.addView(row)
        }
    }

    private fun choice(label: String, on: Boolean, onClick: () -> Unit): View {
        val p = Theme.p
        return Ui.button(ctx, label) { onClick() }.apply {
            setTextColor(if (on) p.navFg else p.muted)
            background = Ui.bg(if (on) p.navBg else p.surface, 10f, ctx, if (on) p.accent else p.off)
        }
    }

    private fun say(s: String) { status.text = s; status.visibility = if (s.isEmpty()) View.GONE else View.VISIBLE }

    private fun update() {
        if (busy) return
        busy = true; say("Checking GitHub…")
        Thread {
            val msgs = LuaScripts.update(ctx)
            handler.post { busy = false; say(msgs.joinToString("\n")); fill() }
        }.start()
    }

    private fun import(uri: android.net.Uri) {
        Thread {
            val m = try { LuaScripts.import(ctx, uri) } catch (e: Exception) { "Import failed: ${e.message}" }
            handler.post { say(m); fill() }
        }.start()
    }

    private fun run(s: LuaScripts.Script) {
        runner?.stop()
        runTitle.text = if (s.dev) "${s.name} (development)" else s.name
        runState.text = "Starting…"
        stopButton.text = "Stop script"
        screen.ops = emptyList()
        runCard.visibility = View.VISIBLE
        val r = LuaRunner(ctx, s.file!!, { ops -> if (runner != null) screen.ops = ops }) { st, ended ->
            runState.text = st
            if (ended) { runner = null; tick = 0; stopButton.text = "Close" }
        }
        runner = r
        r.start()
        (runCard.parent?.parent?.parent as? android.widget.ScrollView)?.smoothScrollTo(0, 0)
    }

    private fun stop(msg: String) {
        runner?.stop(); runner = null
        runState.text = msg
        stopButton.text = "Close"; tick = 0
    }

    override fun onHide() { runner?.stop(); runner = null }

    /** Navigation keys: Up/Down repeat while held, OK held = long press, Back. */
    private fun keys(): View {
        val v = Ui.vbox(ctx, 12)
        v.addView(key("▲", "PREV", repeat = true))
        v.addView(key("▼", "NEXT", repeat = true))
        v.addView(key("OK", "ENTER", long = "ENTER_LONG"))
        v.addView(key("Back", "EXIT"))
        v.addView(Ui.text(ctx, "Hold OK for a long press", 12f, 400, Theme.p.muted).apply { gravity = Gravity.CENTER })
        return v
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun key(label: String, ev: String, repeat: Boolean = false, long: String? = null): View {
        val p = Theme.p
        val b = Ui.text(ctx, label, 20f, 600, p.text).apply {
            gravity = Gravity.CENTER
            background = Ui.bg(p.surface2, 12f, ctx, p.off)
            minHeight = Ui.dp(ctx, 72)
        }
        var held: Runnable? = null
        var longFired = false
        b.setOnTouchListener { view, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    view.background = Ui.bg(p.navBg, 12f, ctx, p.accent)
                    longFired = false
                    if (long == null) runner?.send(ev)
                    if (repeat) {
                        held = object : Runnable { override fun run() { runner?.send(ev); handler.postDelayed(this, 120) } }
                        handler.postDelayed(held!!, 450)
                    } else if (long != null) {
                        held = Runnable { longFired = true; runner?.send(long) }
                        handler.postDelayed(held!!, 600)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.background = Ui.bg(p.surface2, 12f, ctx, p.off)
                    held?.let { handler.removeCallbacks(it) }; held = null
                    if (long != null && !longFired && e.action == MotionEvent.ACTION_UP) runner?.send(ev)
                    true
                }
                else -> true
            }
        }
        return b
    }
}
