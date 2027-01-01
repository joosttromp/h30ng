package org.h30ng.tool

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Small view-building helpers so screens stay readable without XML layouts. */
object Ui {
    fun dp(ctx: Context, v: Float): Int = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()
    fun dp(ctx: Context, v: Int): Int = dp(ctx, v.toFloat())

    fun bg(color: Int, radiusDp: Float = 0f, ctx: Context? = null, stroke: Int = 0, strokeDp: Float = 1f): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            if (ctx != null) cornerRadius = dp(ctx, radiusDp).toFloat()
            if (stroke != 0 && ctx != null) setStroke(dp(ctx, strokeDp), stroke)
        }

    /** The pages write their values every 2 seconds: the same text again costs no layout and drawing. */
    private class Label(c: Context) : TextView(c) {
        override fun setText(t: CharSequence?, type: BufferType?) { if (!ready || t !is String || (text as? String) != t) super.setText(t, type) }
        private val ready = true                                              // false while Android builds the view: that first call must go through
    }
    fun text(ctx: Context, s: CharSequence, sp: Float = 15f, weight: Int = 400, color: Int = Theme.p.text,
             display: Boolean = false, lines: Int = 0): TextView = Label(ctx).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        typeface = Theme.font(ctx, weight, display)
        setTextColor(color)
        includeFontPadding = false
        if (lines > 0) { maxLines = lines; ellipsize = TextUtils.TruncateAt.END }
    }

    fun vbox(ctx: Context, gapDp: Int = 0): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        if (gapDp > 0) { showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE; dividerDrawable = spacer(ctx, 0, gapDp) }
    }

    fun hbox(ctx: Context, gapDp: Int = 0): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        if (gapDp > 0) { showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE; dividerDrawable = spacer(ctx, gapDp, 0) }
    }

    private fun spacer(ctx: Context, wDp: Int, hDp: Int) = GradientDrawable().apply {
        setColor(0); setSize(dp(ctx, wDp), dp(ctx, hDp))
    }

    fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, weight: Float = 0f) =
        LinearLayout.LayoutParams(w, h, weight)

    const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    fun pad(v: View, ctx: Context, h: Int, vert: Int = h) { v.setPadding(dp(ctx, h), dp(ctx, vert), dp(ctx, h), dp(ctx, vert)) }

    /** Card as in the mockup: surface, 1 dp border, 16 dp radius. */
    class CardBox(ctx: Context) : LinearLayout(ctx)                       // a type of its own, so that the API can find the cards of a page
    fun card(ctx: Context, padH: Int = 20, padV: Int = 20, gapDp: Int = 4): LinearLayout = CardBox(ctx).apply {
        orientation = LinearLayout.VERTICAL
        if (gapDp > 0) { showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE; dividerDrawable = spacer(ctx, 0, gapDp) }
        background = bg(Theme.p.surface, 16f, ctx, Theme.p.border)
        pad(this, ctx, padH, padV)
    }

    fun h2(ctx: Context, s: String) = text(ctx, s, 16f, 600).apply { setPadding(0, 0, 0, dp(ctx, 8)) }

    fun icon(ctx: Context, res: Int, color: Int, sizeDp: Int = 20): ImageView = ImageView(ctx).apply {
        setImageDrawable(ctx.getDrawable(res)!!.mutate().apply { setTint(color) })
        layoutParams = LinearLayout.LayoutParams(dp(ctx, sizeDp), dp(ctx, sizeDp))
    }

    /** Status pill (ok / warn / bad / neutral). */
    fun pill(ctx: Context, s: String, kind: Kind): TextView {
        val (b, f) = kind.colors()
        return text(ctx, s, 13f, 600, f).apply {
            background = bg(b, 999f, ctx); pad(this, ctx, 10, 4)
        }
    }

    enum class Kind { OK, WARN, BAD, NEUTRAL;
        fun colors(): Pair<Int, Int> = when (this) {
            OK -> Theme.p.okBg to Theme.p.okFg
            WARN -> Theme.p.warnBg to Theme.p.warnFg
            BAD -> Theme.p.badBg to Theme.p.badFg
            NEUTRAL -> Theme.p.surface2 to Theme.p.muted
        }
    }

    /** A label/value row with a divider underneath, as in the mockup's lists. */
    fun kvRow(ctx: Context, key: String, value: String, valueColor: Int = Theme.p.text, last: Boolean = false): LinearLayout {
        val row = hbox(ctx)
        row.addView(text(ctx, key, 15f, 400, Theme.p.text), lp(0, WRAP, 1f))
        val v = text(ctx, value, 15f, 600, valueColor); v.tag = "value"
        row.addView(v, lp(WRAP, WRAP))
        pad(row, ctx, 0, 10)
        if (!last) row.background = bottomLine(ctx)
        return row
    }

    fun bottomLine(ctx: Context): android.graphics.drawable.Drawable {
        val line = GradientDrawable().apply { setColor(Theme.p.divider) }
        val fill = GradientDrawable().apply { setColor(0) }
        return android.graphics.drawable.LayerDrawable(arrayOf(fill, line)).apply {
            setLayerGravity(1, Gravity.BOTTOM); setLayerHeight(1, dp(ctx, 1))
        }
    }

    fun button(ctx: Context, s: String, primary: Boolean = false, danger: Boolean = false, onClick: () -> Unit): TextView {
        val p = Theme.p
        val fg = when { primary -> p.onAccent; danger -> p.badFg; else -> p.text }
        return text(ctx, s, 14f, 600, fg).apply {
            gravity = Gravity.CENTER
            minHeight = dp(ctx, 44)
            background = when {
                primary -> bg(p.accent, 10f, ctx)
                danger -> bg(p.badBg, 10f, ctx, p.badFg, 1f)
                else -> bg(p.surface, 10f, ctx, p.off)
            }
            pad(this, ctx, 18, 0)
            isClickable = true; isFocusable = true
            setOnClickListener { onClick() }
        }
    }
}

/** Switch drawn like the mockup's pill toggle (52 x 30 dp). */
class Toggle(ctx: Context) : View(ctx) {
    var checked = false
        private set
    var onChange: ((Boolean) -> Unit)? = null
    private var pos = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    init {
        isClickable = true; isFocusable = true
        setOnClickListener { if (isEnabled) { set(!checked, true); onChange?.invoke(checked) } }
        contentDescription = "switch"
    }

    fun set(v: Boolean, animate: Boolean = false) {
        checked = v
        val target = if (v) 1f else 0f
        if (!animate) { pos = target; invalidate(); return }
        ValueAnimator.ofFloat(pos, target).apply {
            duration = 150
            addUpdateListener { pos = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(Ui.dp(context, 52), Ui.dp(context, 30))

    override fun onDraw(c: Canvas) {
        val p = Theme.p
        val a = if (isEnabled) 255 else 90
        paint.color = blend(p.off, p.accent, pos); paint.alpha = a
        r.set(0f, 0f, width.toFloat(), height.toFloat())
        c.drawRoundRect(r, height / 2f, height / 2f, paint)
        val pad = Ui.dp(context, 3).toFloat()
        val d = height - 2 * pad
        val x = pad + pos * (width - 2 * pad - d)
        paint.color = 0xFFFFFFFF.toInt(); paint.alpha = a
        c.drawOval(x, pad, x + d, pad + d, paint)
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int) = (((a shr s) and 255) * (1 - t) + ((b shr s) and 255) * t).toInt() shl s
        return (0xFF shl 24) or ch(16) or ch(8) or ch(0)
    }
}
