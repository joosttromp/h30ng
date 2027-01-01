package org.h30ng.tool

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/**
 * The script's 800x480 screen, drawn from h30ng_lua's display list at a scale that fits (vector drawing, so any scale
 * is sharp). [maxScale] caps it; the height follows the width (5:3).
 */
class LuaScreen(ctx: Context) : View(ctx) {
    var ops: List<String> = emptyList()
        set(v) { field = v; invalidate() }
    var maxHeightPx = Int.MAX_VALUE
    var maxScale = 2f
    /** Width kept free for the keys next to the screen. */
    var reservePx = 0
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaints = HashMap<Int, Paint>()
    private var paintScale = 0f
    private val clip = Path()
    private val rect = RectF()

    val scale get() = width / 800f

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        var w = MeasureSpec.getSize(wSpec) - reservePx
        w = minOf(w, (800 * maxScale).toInt(), maxHeightPx * 800 / 480)
        w = maxOf(w, 400)
        setMeasuredDimension(w, w * 480 / 800)
    }

    private fun col(s: String) = (0xFF000000.toInt()) or s.toInt(16)

    private fun textPaint(size: Int, bold: Boolean): Paint {
        if (paintScale != scale) { textPaints.clear(); paintScale = scale }
        return textPaints.getOrPut(size * 2 + (if (bold) 1 else 0)) { LuaRunner.paint(context, size, bold, scale) }
    }

    override fun onDraw(c: Canvas) {
        val s = scale
        val r = Ui.dp(context, 10).toFloat()
        clip.reset(); rect.set(0f, 0f, width.toFloat(), height.toFloat())
        clip.addRoundRect(rect, r, r, Path.Direction.CW)
        c.save(); c.clipPath(clip)
        fill.color = Theme.p.bg
        c.drawRect(rect, fill)
        for (o in ops) {
            val p = o.split(' ')
            try {
                when (p[0]) {
                    "C" -> { fill.color = col(p[1]); c.drawRect(rect, fill) }
                    "F" -> {
                        fill.color = col(p[5])
                        val x = p[1].toFloat(); val y = p[2].toFloat()
                        c.drawRect(x * s, y * s, (x + p[3].toFloat()) * s, (y + p[4].toFloat()) * s, fill)
                    }
                    "B" -> {
                        val t = p[5].toFloat() * s
                        stroke.color = col(p[6]); stroke.strokeWidth = t
                        val x = p[1].toFloat() * s; val y = p[2].toFloat() * s
                        c.drawRect(x + t / 2, y + t / 2, x + p[3].toFloat() * s - t / 2, y + p[4].toFloat() * s - t / 2, stroke)
                    }
                    "L" -> {
                        stroke.color = col(p[6]); stroke.strokeWidth = maxOf(1f, s)
                        stroke.pathEffect = if (p[5] == "1") android.graphics.DashPathEffect(floatArrayOf(2 * s, 2 * s), 0f) else null
                        c.drawLine((p[1].toFloat() + 0.5f) * s, (p[2].toFloat() + 0.5f) * s, (p[3].toFloat() + 0.5f) * s, (p[4].toFloat() + 0.5f) * s, stroke)
                        stroke.pathEffect = null
                    }
                    "P" -> {
                        fill.color = col(p[7])
                        val path = Path()
                        path.moveTo(p[1].toFloat() * s, p[2].toFloat() * s)
                        path.lineTo(p[3].toFloat() * s, p[4].toFloat() * s)
                        path.lineTo(p[5].toFloat() * s, p[6].toFloat() * s)
                        path.close()
                        c.drawPath(path, fill)
                    }
                    "T" -> {
                        val size = p[3].toInt(); val bold = p[4] == "1"
                        val tp = textPaint(size, bold)
                        tp.color = col(p[5])
                        val text = if (p.size > 6) o.split(' ', limit = 7)[6] else ""
                        val h = LuaRunner.lineHeight(size)
                        val top = (p[2].toFloat() + (h - LuaRunner.PX[size] * 1.2f) / 2f) * s
                        c.drawText(text, p[1].toFloat() * s, top - tp.ascent(), tp)
                    }
                }
            } catch (e: Exception) { }
        }
        c.restore()
    }
}
