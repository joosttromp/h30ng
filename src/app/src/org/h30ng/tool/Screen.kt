package org.h30ng.tool

import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Android's own brightness and screen timeout settings (the same ones as in Android's Settings app). */
object Screen {
    /** Slider steps. The scale is Android's: a curve that looks even to the eye, so the percentage matches Android's Settings app. */
    const val STEPS = 1023
    private const val R = 0.5; private const val A = 0.17883277; private const val B = 0.28466892; private const val C = 0.55991073
    const val NEVER = Int.MAX_VALUE                       // about 25 days without a touch; Android has no real "never"
    private val DEFAULT_TIMES = listOf(15_000, 30_000, 60_000, 120_000, 300_000, 600_000, 1_800_000)

    private fun limit(ctx: Context, name: String, fallback: Int) = try {
        PowerManager::class.java.getMethod(name).invoke(ctx.getSystemService(PowerManager::class.java)) as Int } catch (e: Exception) { fallback }
    private fun min(ctx: Context) = limit(ctx, "getMinimumScreenBrightnessSetting", 10)
    private fun max(ctx: Context) = limit(ctx, "getMaximumScreenBrightnessSetting", 255)

    fun toStep(v: Int, lo: Int, hi: Int): Int {
        val n = ((v - lo).toDouble() / (hi - lo)).coerceIn(0.0, 1.0) * 12
        return ((if (n <= 1) sqrt(n) * R else A * ln(n - B) + C) * STEPS).roundToInt().coerceIn(0, STEPS)
    }
    fun fromStep(s: Int, lo: Int, hi: Int): Int {
        val n = s.toDouble() / STEPS
        val l = if (n <= R) (n / R) * (n / R) else exp((n - C) / A) + B
        return (lo + (hi - lo) * l / 12).roundToInt().coerceIn(lo, hi)
    }

    fun step(ctx: Context) = toStep(Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 102), min(ctx), max(ctx))
    fun setStep(ctx: Context, s: Int) {
        val cr = ctx.contentResolver
        if (Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, 0) != 0) Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, 0)
        Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, fromStep(s, min(ctx), max(ctx)))
    }
    fun percent(step: Int) = (step * 100.0 / STEPS).roundToInt()

    /** The choices of this Android version, and Never. */
    fun times(ctx: Context): List<Int> = (try {
        val r = ctx.packageManager.getResourcesForApplication("com.android.settings")
        r.getStringArray(r.getIdentifier("screen_timeout_values", "array", "com.android.settings")).map { it.toInt() }.filter { it in 5_000 until NEVER }
    } catch (e: Exception) { emptyList() }).ifEmpty { DEFAULT_TIMES }.sorted() + NEVER
    fun time(ctx: Context) = Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, 60_000)
    fun setTime(ctx: Context, ms: Int) = Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, ms)
    fun label(ms: Int) = when { ms >= 24 * 3_600_000 -> "Never"; ms % 3_600_000 == 0 -> "${ms / 3_600_000} h"; ms % 60_000 == 0 -> "${ms / 60_000} min"; else -> "${ms / 1000} s" }
}

/** Brightness and screen timeout in one full-width card at the top of the overview. [show] picks up changes made elsewhere (Android's quick settings). */
class ScreenCard(private val ctx: Context) {
    private val p = Theme.p
    private var dragging = false
    private var written = 0L
    private val pct = Ui.text(ctx, "", 17f, 600, lines = 1).apply { gravity = Gravity.END }
    private val bar = SeekBar(ctx).apply { max = Screen.STEPS; contentDescription = "Brightness"; minimumHeight = Ui.dp(ctx, 40)
        progressTintList = android.content.res.ColorStateList.valueOf(p.accent); thumbTintList = progressTintList }
    private val buttons = Ui.hbox(ctx, 8)
    private val times = Screen.times(ctx)
    private var shown = -1

    private fun row(title: String) = Ui.hbox(ctx).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(Ui.text(ctx, title, 16f, 600, lines = 1), LinearLayout.LayoutParams(Ui.dp(ctx, 140), Ui.WRAP))
    }
    val view: View = Ui.card(ctx, padV = 12, gapDp = 8).apply {
        val b = row("Brightness"); b.addView(bar, Ui.lp(0, Ui.dp(ctx, 44), 1f)); b.addView(pct, LinearLayout.LayoutParams(Ui.dp(ctx, 64), Ui.WRAP)); addView(b, Ui.lp())
        val t = row("Screen timeout"); buttons.gravity = Gravity.END; t.addView(buttons, Ui.lp(0, Ui.WRAP, 1f)); addView(t, Ui.lp())
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, v: Int, user: Boolean) {
                pct.text = "${Screen.percent(v)} %"
                val now = android.os.SystemClock.uptimeMillis()
                if (user && now - written > 60) { written = now; Screen.setStep(ctx, v) }
            }
            override fun onStartTrackingTouch(s: SeekBar) { dragging = true; s.parent.requestDisallowInterceptTouchEvent(true) }
            override fun onStopTrackingTouch(s: SeekBar) { Screen.setStep(ctx, s.progress); written = android.os.SystemClock.uptimeMillis(); dragging = false }
        })
    }

    init { show() }

    fun show() {
        if (!dragging && android.os.SystemClock.uptimeMillis() - written > 1000) Screen.step(ctx).let { if (Screen.percent(it) != Screen.percent(bar.progress) || pct.text.isEmpty()) { bar.progress = it; pct.text = "${Screen.percent(it)} %" } }
        val t = Screen.time(ctx)
        if (t == shown) return
        shown = t; buttons.removeAllViews()
        // a value that is not one of the choices (set by another app) is shown as an extra one
        val now = times.firstOrNull { Screen.label(it) == Screen.label(t) }
        for (ms in if (now == null) (times + t).sorted() else times)
            buttons.addView(Ui.button(ctx, Screen.label(ms), primary = ms == (now ?: t)) { Screen.setTime(ctx, ms); show() })
    }
}
