package org.h30ng.tool

import android.content.Context
import android.graphics.Typeface

/** Colour tokens from the Studio mockup (dark = Studio.dc.html, light = its light variant). Dark is the default. */
class Palette(
    val bg: Int, val surface: Int, val surface2: Int, val border: Int, val divider: Int,
    val text: Int, val text2: Int, val muted: Int, val off: Int,
    val accent: Int, val onAccent: Int, val navBg: Int, val navFg: Int,
    val okBg: Int, val okFg: Int, val warnBg: Int, val warnFg: Int, val badBg: Int, val badFg: Int,
)

object Theme {
    private fun c(hex: Long) = hex.toInt()

    val DARK = Palette(
        bg = c(0xFF0F1115), surface = c(0xFF181B21), surface2 = c(0xFF1F232A), border = c(0xFF2A2F38), divider = c(0xFF262A31),
        text = c(0xFFE8EAED), text2 = c(0xFFC9CDD3), muted = c(0xFFA1A7B0), off = c(0xFF3A404A),
        accent = c(0xFF3B82F6), onAccent = c(0xFFFFFFFF), navBg = c(0xFF1E2A44), navFg = c(0xFF9DBBFF),
        okBg = c(0xFF133222), okFg = c(0xFF6EE7A0), warnBg = c(0xFF3A2A10), warnFg = c(0xFFFBBF5A),
        badBg = c(0xFF3A1618), badFg = c(0xFFFCA5A5),
    )
    val LIGHT = Palette(
        bg = c(0xFFF3F4F6), surface = c(0xFFFFFFFF), surface2 = c(0xFFF9FAFB), border = c(0xFFE5E7EB), divider = c(0xFFF3F4F6),
        text = c(0xFF111827), text2 = c(0xFF374151), muted = c(0xFF4B5563), off = c(0xFFD1D5DB),
        accent = c(0xFF2563EB), onAccent = c(0xFFFFFFFF), navBg = c(0xFFEFF6FF), navFg = c(0xFF1D4ED8),
        okBg = c(0xFFDCFCE7), okFg = c(0xFF166534), warnBg = c(0xFFFEF3C7), warnFg = c(0xFF92400E),
        badBg = c(0xFFFEE2E2), badFg = c(0xFF991B1B),
    )

    var dark = true
        private set
    val p: Palette get() = if (dark) DARK else LIGHT

    private const val PREFS = "h30ng"
    fun load(ctx: Context) { dark = ctx.getSharedPreferences(PREFS, 0).getString("theme", "dark") != "light" }
    fun set(ctx: Context, darkMode: Boolean) {
        dark = darkMode
        ctx.getSharedPreferences(PREFS, 0).edit().putString("theme", if (darkMode) "dark" else "light").apply()
    }

    // Variable fonts (OFL), bundled in assets/fonts. Body = Inter, display = Space Grotesk.
    private val cache = HashMap<String, Typeface>()
    fun font(ctx: Context, weight: Int, display: Boolean = false): Typeface {
        val file = if (display) "fonts/SpaceGrotesk.ttf" else "fonts/Inter.ttf"
        val key = "$file/$weight"
        return cache.getOrPut(key) {
            try {
                Typeface.Builder(ctx.assets, file).setFontVariationSettings("'wght' $weight").setWeight(weight).build()
            } catch (e: Exception) {
                Typeface.create(Typeface.SANS_SERIF, if (weight >= 600) Typeface.BOLD else Typeface.NORMAL)
            }
        }
    }
}
