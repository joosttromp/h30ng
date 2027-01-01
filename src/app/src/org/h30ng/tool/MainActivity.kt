package org.h30ng.tool

import android.animation.ValueAnimator
import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** One screen of the app. Pages build their view on show and are refreshed every second while visible. */
abstract class Page(val act: MainActivity) {
    abstract val title: String
    open val subtitle: String get() = ""
    abstract fun build(): View
    open fun refresh() {}
    /** Optional control at the right of the page header. */
    open fun headerAction(): View? = null
    /** Uses the whole width and height: no page title. */
    open val wide: Boolean get() = false
    open fun onHide() {}
    /** Something was changed outside this page (API): show it now. Without its own way, the page is built again. */
    open fun changed() { act.renew() }
    /** Work on this page would be lost by leaving it. */
    open val occupied: Boolean get() = false
    val ctx get() = act
    /** Update the header subtitle, only while this page is the one shown (late callbacks of a left page are ignored). */
    fun setSub(s: String) { if (act.isCurrent(this)) act.setSubtitle(s) }
}

class MainActivity : Activity() {
    companion object { @Volatile var now: MainActivity? = null; private set }
    class NavItem(val key: String, val label: String, val icon: Int, val make: (MainActivity) -> Page)

    val nav = listOf(
        NavItem("overview", "Overview", R.drawable.ic_overview) { OverviewPage(it) },
        NavItem("sticks", "Sticks & channels", R.drawable.ic_sticks) { SticksPage(it) },
        NavItem("link", "Link", R.drawable.ic_link) { LinkPage(it) },
        NavItem("telemetry", "Telemetry", R.drawable.ic_telemetry) { TelemetryPage(it) },
        NavItem("lua", "Lua scripts", R.drawable.ic_lua) { LuaPage(it) },
        NavItem("power", "Power & charging", R.drawable.ic_power) { PowerPage(it) },
        NavItem("network", "Network", R.drawable.ic_network) { NetworkPage(it) },
        NavItem("system", "System", R.drawable.ic_system) { SystemPage(it) },
    )
    /** Pages without a menu item, opened from another page (second value: that page's key). */
    private val sub = listOf(NavItem("radio", "Internal radio", R.drawable.ic_link) { RadioPage(it) } to "link")
    private fun parent(key: String) = sub.firstOrNull { it.first.key == key }?.second
    override fun onBackPressed() { val up = parent(current); if (up != null) show(up) else super.onBackPressed() }

    private val handler = Handler(Looper.getMainLooper())
    private var current = "overview"
    private var page: Page? = null
    private var expanded = false
    private lateinit var rail: LinearLayout
    private lateinit var content: FrameLayout
    private val railLabels = ArrayList<View>()
    private val navRows = HashMap<String, LinearLayout>()

    private val ticker = object : Runnable {
        override fun run() {
            try { page?.refresh() } catch (e: Exception) { android.util.Log.w("H30NG", "refresh", e) }
            handler.postDelayed(this, 1000)
        }
    }

    private val railCollapsed get() = Ui.dp(this, 72)
    private val railExpanded get() = Ui.dp(this, 232)

    override fun onCreate(b: Bundle?) {
        super.onCreate(b); now = this
        Local.init(this); SkyRadio.appStart()
        // H30NG controller firmware: read it at start (no beep), so all pages know it. Not known yet: ask with d0, which only
        // that firmware answers and Skydroid's ignores silently (a freshly flashed controller is recognised by itself).
        val mp = getSharedPreferences("h30ng", 0)
        if (mp.getBoolean("mcu_ng", false)) RootClient.call("mcu_info", mapOf("read" to true)) { }
        else RootClient.call("mcu_ng_read") { r -> if (r.optBoolean("ok")) { mp.edit().putBoolean("mcu_ng", true).apply()
            RootClient.call("mcu_info", mapOf("read" to true)) { if (!isDestroyed) rebuild() } } }
        Telemetry.syncService(this)
        Gps.sync(this); Api.sync()
        Thread { Adb.defaults(); ChargeLabel.sync() }.start()
        Theme.load(this)
        val prefs = getSharedPreferences("h30ng", 0)
        expanded = prefs.getBoolean("rail_expanded", false)
        current = b?.getString("page") ?: prefs.getString("page", "overview") ?: "overview"
        rebuild()
        testBuild(intent)
    }

    // ---- image picker (boot screen) ----
    private var pickCb: ((android.net.Uri) -> Unit)? = null
    /** folder: where the picker starts, e.g. "Pictures/H30NG" (when it exists). */
    fun pickFile(mime: String, folder: String? = null, cb: (android.net.Uri) -> Unit) {
        pickCb = cb
        val i = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(android.content.Intent.CATEGORY_OPENABLE).setType(mime)
        if (folder != null && java.io.File(android.os.Environment.getExternalStorageDirectory(), folder).isDirectory)
            i.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$folder"))
        startActivityForResult(i, 42)
    }
    override fun onActivityResult(req: Int, res: Int, data: android.content.Intent?) {
        if (req == 42 && res == RESULT_OK) data?.data?.let { pickCb?.invoke(it) }
        pickCb = null
    }

    /** Test hook: am start -n org.h30ng.tool/.MainActivity --es bs_build /path/src.png [--ez bs_cover true]
     *  builds logo.bmp + bootanimation.zip into the app cache (no install) for comparison with mkbootscreen.py. */
    private fun testBuild(i: android.content.Intent?) {
        i?.getStringExtra("page")?.let { pg -> handler.post { show(pg) } }     // test hook: --es page sticks
        if (i?.getBooleanExtra("install_demo", false) == true) BootInstall.demo()  // test hook: fake install progress
        if (i?.getBooleanExtra("probe", false) == true)
            Thread { android.util.Log.i("H30NG-probe", Probe.run(this).toString()) }.start()
        val src = i?.getStringExtra("bs_build") ?: return
        Thread {
            try {
                val bm = android.graphics.BitmapFactory.decodeFile(src)
                val f = BootScreen.fit(bm, i.getBooleanExtra("bs_cover", false))
                val d = java.io.File(cacheDir, "bs_test").apply { mkdirs() }
                java.io.File(d, "logo.bmp").writeBytes(BootScreen.logoBmp(BootScreen.logoPicture(f, false)))
                java.io.File(d, "bootanimation.zip").writeBytes(BootScreen.bootZip(f))
                android.util.Log.i("H30NG", "bs_build done: $d")
            } catch (e: Exception) { android.util.Log.e("H30NG", "bs_build", e) }
        }.start()
    }
    override fun onNewIntent(i: android.content.Intent?) { super.onNewIntent(i); testBuild(i) }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putString("page", current) }
    /** True while the activity is in the foreground: pages poll only then (no work with the screen off). */
    @Volatile var visible = false; private set
    override fun onResume() { super.onResume(); visible = true; handler.post(ticker); wantCard?.let { focusCard(it) } }
    override fun onDestroy() { if (now === this) now = null; super.onDestroy() }
    override fun onPause() { super.onPause(); visible = false; handler.removeCallbacks(ticker) }

    /** Full screen: Android's status and navigation bars are hidden while this app is shown; a swipe from the edge shows them for a moment. */
    var fullScreen: Boolean
        get() = getSharedPreferences("h30ng", 0).getBoolean("full_screen", false)
        set(on) { getSharedPreferences("h30ng", 0).edit().putBoolean("full_screen", on).apply(); applyBars() }
    private fun applyBars() {
        window.decorView.systemUiVisibility =
            (if (Theme.dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR) or
            (if (!fullScreen) 0 else View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
    }
    /** Android can drop the flags while a dialog, the keyboard or another app has the focus. */
    override fun onWindowFocusChanged(has: Boolean) { super.onWindowFocusChanged(has); if (has) applyBars() }

    /** Rebuild everything (first start and after a theme change). */
    fun rebuild() {
        val p = Theme.p
        window.statusBarColor = p.bg
        window.navigationBarColor = p.bg
        applyBars()
        val root = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(p.bg) }
        rail = buildRail()
        root.addView(rail, LinearLayout.LayoutParams(if (expanded) railExpanded else railCollapsed, Ui.MATCH))
        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(0, Ui.MATCH, 1f))
        setContentView(root)
        show(current)
    }

    private fun buildRail(): LinearLayout {
        val p = Theme.p
        railLabels.clear(); navRows.clear()
        val r = Ui.vbox(this).apply {
            setBackgroundColor(p.surface)
            Ui.pad(this, this@MainActivity, 12, 16)
            clipChildren = true
        }
        // Hamburger + logo
        val top = Ui.hbox(this, 10)
        val burger = FrameLayout(this).apply {
            background = Ui.bg(0, 10f, this@MainActivity)
            isClickable = true; isFocusable = true
            contentDescription = "Menu"
            foreground = getDrawable(android.R.drawable.list_selector_background)
            setOnClickListener { toggleRail() }
            addView(Ui.icon(this@MainActivity, R.drawable.ic_menu, p.text, 24),
                FrameLayout.LayoutParams(Ui.dp(this@MainActivity, 24), Ui.dp(this@MainActivity, 24), Gravity.CENTER))
        }
        top.addView(burger, LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48)))
        val logo = Ui.text(this, "H30NG", 22f, 700, display = true, lines = 1)
        top.addView(logo); railLabels.add(logo)
        r.addView(top, Ui.lp(Ui.MATCH, Ui.WRAP).apply { bottomMargin = Ui.dp(this@MainActivity, 16) })

        for (item in nav) {
            val row = Ui.hbox(this, 12).apply {
                minimumHeight = Ui.dp(this@MainActivity, 48)
                Ui.pad(this, this@MainActivity, 12, 12)
                isClickable = true; isFocusable = true
                contentDescription = item.label
                setOnClickListener { show(item.key) }
            }
            row.addView(Ui.icon(this, item.icon, p.text2, 24).apply { tag = "icon" })
            val label = Ui.text(this, item.label, 15f, 500, p.text2, lines = 1).apply { tag = "label" }
            row.addView(label); railLabels.add(label)
            navRows[item.key] = row
            r.addView(row, Ui.lp(Ui.MATCH, Ui.WRAP).apply { bottomMargin = Ui.dp(this@MainActivity, 4) })
        }

        r.addView(View(this), Ui.lp(Ui.MATCH, 0, 1f))   // push the rest to the bottom

        // Unit badge (expanded: three lines; collapsed: unit number only)
        val badge = Ui.vbox(this, 4).apply {
            background = Ui.bg(p.surface2, 10f, this@MainActivity, p.border)
            Ui.pad(this, this@MainActivity, 12, 12)
        }
        val unitShort = Ui.text(this, Device.unit?.let { "U$it" } ?: "H30", 13f, 700, p.text, lines = 1)
        val unitLong = Ui.vbox(this, 4).apply {
            addView(Ui.text(this@MainActivity, Device.unitLabel, 13f, 600, p.text, lines = 1))
            addView(Ui.text(this@MainActivity, "${Device.serial} · ${Device.family}", 13f, 400, p.muted, lines = 1))
            addView(Ui.text(this@MainActivity, "slot ${Device.slot} · H30NG ${versionName()}", 13f, 400, p.muted, lines = 1))
        }
        badge.addView(unitShort); badge.addView(unitLong)
        badge.tag = arrayOf(unitShort, unitLong)
        r.addView(badge, Ui.lp(Ui.MATCH, Ui.WRAP).apply { bottomMargin = Ui.dp(this@MainActivity, 8) })

        // Power menu
        val pw = Ui.hbox(this, 12).apply {
            minimumHeight = Ui.dp(this@MainActivity, 48)
            Ui.pad(this, this@MainActivity, 12, 12)
            background = Ui.bg(p.badBg, 10f, this@MainActivity)
            isClickable = true; isFocusable = true
            contentDescription = "Power menu"
            setOnClickListener { PowerMenu.show(this@MainActivity) }
        }
        pw.addView(Ui.icon(this, R.drawable.ic_poweroff, p.badFg, 24))
        val pwl = Ui.text(this, "Power menu", 15f, 600, p.badFg, lines = 1)
        pw.addView(pwl); railLabels.add(pwl)
        r.addView(pw, Ui.lp(Ui.MATCH, Ui.WRAP))

        applyRailState(r)
        return r
    }

    private fun applyRailState(r: LinearLayout = rail) {
        for (v in railLabels) v.visibility = if (expanded) View.VISIBLE else View.GONE
        // badge
        for (i in 0 until r.childCount) {
            val t = r.getChildAt(i).tag
            if (t is Array<*>) {
                (t[0] as View).visibility = if (expanded) View.GONE else View.VISIBLE
                (t[1] as View).visibility = if (expanded) View.VISIBLE else View.GONE
                (t[0] as TextView).gravity = Gravity.CENTER
            }
        }
    }

    private fun toggleRail() {
        expanded = !expanded
        getSharedPreferences("h30ng", 0).edit().putBoolean("rail_expanded", expanded).apply()
        val from = rail.width
        val to = if (expanded) railExpanded else railCollapsed
        if (!expanded) applyRailState()          // hide labels first when collapsing
        ValueAnimator.ofInt(from, to).apply {
            duration = 180
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                rail.layoutParams = rail.layoutParams.apply { width = it.animatedValue as Int }
                rail.requestLayout()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { if (expanded) applyRailState() }
            })
            start()
        }
    }

    // ---- for the API: show where something was changed (main thread) ----
    val pageKey get() = current
    val pageOccupied get() = page?.occupied == true
    val luaPage get() = page as? LuaPage
    /** The same page again, at the same height. */
    fun renew() { val y = scroll?.scrollY ?: 0; show(current); scroll?.let { s -> s.post { s.scrollTo(0, y) } } }
    fun pageChanged(key: String?) { if (key == null || key == current) page?.changed() }
    /** Opens the page (unless work on the present one would be lost) and brings the card with this title fully into view. */
    fun reveal(key: String, card: String?): Boolean {
        if (key != current) { if (pageOccupied) return false; show(key) }
        if (card != null) focusCard(card)
        return true
    }
    private var scroll: ScrollView? = null; private var focusRun = 0; private var wantCard: String? = null
    /** Again whenever the page changes its height in the first 12 seconds, because cards grow when their values arrive. Stops when the user touches the page. */
    private fun focusCard(card: String) {
        val run = ++focusRun; val key = current; wantCard = if (visible) null else card
        val until = android.os.SystemClock.uptimeMillis() + 12_000; val col = scroll?.getChildAt(0) ?: return
        fun ok() = run == focusRun && key == current && android.os.SystemClock.uptimeMillis() < until
        for (ms in longArrayOf(60, 500, 1500)) handler.postDelayed({ if (ok()) toCard(card, ms == 60L) }, ms)
        col.addOnLayoutChangeListener(object : View.OnLayoutChangeListener { override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
            if (!ok()) v.removeOnLayoutChangeListener(this) else handler.post { if (ok()) toCard(card, false) } } })
    }
    fun findCard(card: String): View? {
        fun title(v: View): String? = if (v is TextView) v.text.toString().ifEmpty { null } else if (v is android.view.ViewGroup) (0 until v.childCount).asSequence().mapNotNull { title(v.getChildAt(it)) }.firstOrNull() else null
        fun find(v: View): View? { if (v !is android.view.ViewGroup || v.visibility != View.VISIBLE) return null
            for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
            return if (v is Ui.CardBox && title(v) == card) v else null }
        return find(content)
    }
    private fun toCard(card: String, mark: Boolean) {
        val s = scroll ?: return; val c = findCard(card) ?: return
        val r = android.graphics.Rect(0, 0, c.width, c.height); s.offsetDescendantRectToMyCoords(c, r)
        val m = Ui.dp(this, 16); val h = s.height
        val y = when { r.height() + 2 * m > h || r.top - m < s.scrollY -> r.top - m; r.bottom + m > s.scrollY + h -> r.bottom + m - h; else -> s.scrollY }
        if (y != s.scrollY) s.smoothScrollTo(0, y)
        if (mark && c.getTag(R.drawable.ic_menu) == null) { c.setTag(R.drawable.ic_menu, true); val old = c.foreground
            c.foreground = Ui.bg(0, 16f, this, Theme.p.accent, 2f); handler.postDelayed({ c.foreground = old; c.setTag(R.drawable.ic_menu, null) }, 2500) }
    }
    val body: View get() = content

    fun show(key: String) {
        val item = (nav + sub.map { it.first }).firstOrNull { it.key == key } ?: nav[0]
        page?.onHide()
        current = item.key
        getSharedPreferences("h30ng", 0).edit().putString("page", current).apply()
        val p = Theme.p
        for ((k, row) in navRows) {
            val active = k == (parent(current) ?: current)
            row.background = if (active) Ui.bg(p.navBg, 10f, this) else null
            val fg = if (active) p.navFg else p.text2
            (row.findViewWithTag<View>("icon") as android.widget.ImageView).drawable.setTint(fg)
            (row.findViewWithTag<View>("label") as TextView).apply {
                setTextColor(fg); typeface = Theme.font(this@MainActivity, if (active) 600 else 500)
            }
        }
        val pg = item.make(this)
        page = pg
        content.removeAllViews()
        val col = Ui.vbox(this, 20)
        if (pg.wide) Ui.pad(col, this, 11, 11) else Ui.pad(col, this, 32, 28)
        // Header: title + subtitle, optional action on the right
        val head = Ui.hbox(this, 16).apply { gravity = Gravity.BOTTOM }
        val titles = Ui.vbox(this, 4)
        titles.addView(Ui.text(this, pg.title, 30f, 700, display = true).apply { tag = "title" })
        titles.addView(Ui.text(this, pg.subtitle, 15f, 400, p.muted).apply { tag = "subtitle"; visibility = if (pg.subtitle.isEmpty()) View.GONE else View.VISIBLE })
        head.addView(titles, Ui.lp(0, Ui.WRAP, 1f))
        pg.headerAction()?.let { head.addView(it) }
        if (!pg.wide) col.addView(head)
        col.addView(pg.build())
        focusRun++; wantCard = null
        val sv = ScrollView(this).apply { isFillViewport = true; addView(col); setOnTouchListener { _, _ -> focusRun++; false } }
        scroll = sv; content.addView(sv)
        try { pg.refresh() } catch (e: Exception) { android.util.Log.w("H30NG", "refresh", e) }
    }

    /** Update the page subtitle (status sentence) without rebuilding. */
    fun isCurrent(p: Page) = page === p
    fun setTitleText(s: String) { content.findViewWithTag<TextView>("title")?.apply { if (text.toString() != s) text = s } }
    fun setSubtitle(s: String) { content.findViewWithTag<TextView>("subtitle")?.apply { text = s; visibility = if (s.isEmpty()) View.GONE else View.VISIBLE } }

    fun versionName(): String = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "?" }
}
