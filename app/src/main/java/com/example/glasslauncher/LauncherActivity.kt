package com.example.glasslauncher

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.app.ActivityOptions
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.DisplayMetrics
import android.util.SparseArray
import android.view.*
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.viewpager.widget.PagerAdapter
import androidx.viewpager.widget.ViewPager
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class LauncherActivity : Activity(), Host {

    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    private lateinit var root: Root
    private lateinit var wallpaperView: ImageView
    private lateinit var blurOverlay: ImageView
    private lateinit var pager: ViewPager
    private lateinit var dots: PageDots
    private lateinit var dock: FrameLayout
    private lateinit var dockGlass: GlassView
    private lateinit var doneBtn: FrameLayout
    private lateinit var searchLayer: LinearLayout
    private lateinit var searchHeader: LinearLayout
    private lateinit var searchEdit: EditText
    private lateinit var resultsScroll: ScrollView
    private lateinit var resultCard: FrameLayout
    private lateinit var resultList: LinearLayout

    private var apps: List<AppItem> = emptyList()
    private val byKey = HashMap<String, AppItem>()
    private val order = ArrayList<String>()
    private val dockKeys = ArrayList<String>()
    private var pageCount = 1
    private val pageViews = SparseArray<View>()

    override var jiggling = false
    private var topInset = 0
    private var botInset = 0
    private var menuLayer: FrameLayout? = null
    private var dragView: IconCell? = null
    private var dragSrc: IconCell? = null
    private var edgeDir = 0
    private var searchP = 0f
    private var searchOpen = false
    private var searchAnim: ValueAnimator? = null
    private var searchCategory: String? = null
    private var wallId = -1

    private val pageSize: Int get() = Metrics.cols * Metrics.rows
    private fun dpi(v: Float): Int = Ui.dp(v).toInt()

    // ───────────────────────── lifecycle ─────────────────────────

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Ui.density = resources.displayMetrics.density
        val dm = DisplayMetrics()
        windowManager.defaultDisplay.getRealMetrics(dm)
        GlassEngine.screenW = dm.widthPixels
        GlassEngine.screenH = dm.heightPixels
        Metrics.init()

        buildUi()
        setContentView(root)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        root.setOnApplyWindowInsetsListener { _, ins ->
            topInset = ins.stableInsetTop
            botInset = ins.stableInsetBottom
            applyLayout()
            ins
        }
        applyLayout()

        if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), 1)
        }
        loadAll()

        val f = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        registerReceiver(pkgReceiver, f)
    }

    override fun onDestroy() {
        unregisterReceiver(pkgReceiver)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        val id = try { WallpaperManager.getInstance(this).getWallpaperId(WallpaperManager.FLAG_SYSTEM) } catch (t: Throwable) { -1 }
        if (wallId != -1 && id != wallId) loadAll()
        wallId = id
    }

    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(rc, p, r)
        loadAll()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_HOME)) goHome()
    }

    override fun onBackPressed() { goHome() }

    private fun goHome() {
        when {
            menuLayer != null -> hideMenu(true)
            jiggling -> exitJiggle()
            searchOpen -> closeSearch()
            pager.currentItem != 0 -> pager.setCurrentItem(0, true)
        }
    }

    // Bàn phím vật lý của KEY2: gõ chữ ở màn hình chính => mở Spotlight search.
    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        if (!searchOpen && !jiggling && menuLayer == null && e.isPrintingKey &&
            !e.isCtrlPressed && !e.isAltPressed && e.unicodeChar > 32
        ) {
            prepareSearch()
            searchOpen = true
            animateSearch(1f)
            searchEdit.setText(String(Character.toChars(e.unicodeChar)))
            searchEdit.setSelection(searchEdit.text.length)
            return true
        }
        return super.onKeyDown(code, e)
    }

    private val reloadRun = Runnable { loadAll() }
    private val pkgReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            root.removeCallbacks(reloadRun)
            root.postDelayed(reloadRun, 800)
        }
    }

    // ───────────────────────── data ─────────────────────────

    private fun loadAll() {
        Thread {
            val wall = loadWallpaper()
            val list = queryApps()
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                GlassEngine.build(wall)
                wallpaperView.setImageBitmap(wall)
                blurOverlay.setImageBitmap(GlassEngine.blur)
                apps = list
                byKey.clear()
                list.forEach { byKey[it.key] = it }
                restoreLayout()
                rebuild()
            }
        }.start()
    }

    private fun queryApps(): List<AppItem> {
        val pm = packageManager
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(i, 0)
            .filter { it.activityInfo.packageName != packageName }
            .map { ri ->
                AppItem(
                    ri.activityInfo.packageName, ri.activityInfo.name,
                    ri.loadLabel(pm).toString(), ri.activityInfo.applicationInfo.category
                ).also { it.icon = IconRender.render(ri.loadIcon(pm)) }
            }
            .sortedBy { it.label.lowercase() }
    }

    private fun defaultDock(): List<String> {
        val intents = listOf(
            Intent(Intent.ACTION_DIAL),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER),
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        )
        val out = ArrayList<String>()
        for (it in intents) {
            val pkg = packageManager.resolveActivity(it, 0)?.activityInfo?.packageName ?: continue
            val app = apps.firstOrNull { a -> a.pkg == pkg } ?: continue
            if (app.key !in out) out.add(app.key)
        }
        return out
    }

    private fun restoreLayout() {
        val prefs = getSharedPreferences("layout", MODE_PRIVATE)
        val savedOrder = (prefs.getString("order", "") ?: "").split("\n").filter { it.isNotEmpty() }
        val savedDock = prefs.getString("dock", null)?.split("\n")?.filter { it.isNotEmpty() }
        dockKeys.clear()
        val dk = savedDock?.filter { byKey.containsKey(it) } ?: defaultDock()
        dockKeys.addAll(dk.distinct().take(4))
        order.clear()
        for (k in savedOrder) if (byKey.containsKey(k) && k !in dockKeys && k !in order) order.add(k)
        for (a in apps) if (a.key !in dockKeys && a.key !in order) order.add(a.key)
        saveLayout()
    }

    private fun saveLayout() {
        getSharedPreferences("layout", MODE_PRIVATE).edit()
            .putString("order", order.joinToString("\n"))
            .putString("dock", dockKeys.joinToString("\n"))
            .apply()
    }

    private fun loadWallpaper(): Bitmap {
        val w = GlassEngine.screenW
        val h = GlassEngine.screenH
        var src: Bitmap? = null
        try {
            val d = WallpaperManager.getInstance(this).drawable
            if (d != null) src = drawableToBitmap(d)
        } catch (t: Throwable) { /* chưa có quyền => dùng nền dự phòng */ }
        return if (src != null) fit(src, w, h) else fallbackWallpaper(w, h)
    }

    private fun drawableToBitmap(d: Drawable): Bitmap {
        if (d is BitmapDrawable && d.bitmap != null) return d.bitmap
        val bw = max(d.intrinsicWidth, 1)
        val bh = max(d.intrinsicHeight, 1)
        val b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        d.setBounds(0, 0, bw, bh)
        d.draw(c)
        return b
    }

    private fun fit(src: Bitmap, w: Int, h: Int): Bitmap {
        val s = max(w / src.width.toFloat(), h / src.height.toFloat())
        val sw = max(w, (src.width * s).toInt())
        val sh = max(h, (src.height * s).toInt())
        val scaled = Bitmap.createScaledBitmap(src, sw, sh, true)
        return Bitmap.createBitmap(scaled, (sw - w) / 2, (sh - h) / 2, w, h)
    }

    private fun fallbackWallpaper(w: Int, h: Int): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(
            0f, 0f, w.toFloat(), h.toFloat(),
            intArrayOf(Color.parseColor("#1B1464"), Color.parseColor("#6A2CD8"), Color.parseColor("#FF6FA8")),
            null, Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        fun blob(x: Float, y: Float, r: Float, col: Int) {
            p.shader = RadialGradient(x, y, r, col, Color.TRANSPARENT, Shader.TileMode.CLAMP)
            c.drawCircle(x, y, r, p)
        }
        blob(w * 0.2f, h * 0.25f, w * 0.7f, Color.argb(200, 0, 200, 255))
        blob(w * 0.85f, h * 0.55f, w * 0.6f, Color.argb(190, 255, 190, 60))
        blob(w * 0.3f, h * 0.9f, w * 0.7f, Color.argb(190, 255, 70, 140))
        return b
    }

    // ───────────────────────── UI ─────────────────────────

    private fun buildUi() {
        root = Root(this)
        root.setBackgroundColor(Color.BLACK)

        wallpaperView = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_XY }
        root.addView(wallpaperView, FrameLayout.LayoutParams(MATCH, MATCH))

        pager = ViewPager(this).apply { overScrollMode = View.OVER_SCROLL_NEVER; offscreenPageLimit = 1 }
        pager.addOnPageChangeListener(object : ViewPager.SimpleOnPageChangeListener() {
            override fun onPageScrolled(position: Int, off: Float, px: Int) { dots.pos = position + off }
        })
        root.addView(pager, FrameLayout.LayoutParams(MATCH, MATCH))

        dots = PageDots(this)
        root.addView(dots, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))

        dockGlass = GlassView(this).apply { radius = Ui.dp(32f) }
        dock = FrameLayout(this)
        dock.addView(dockGlass, FrameLayout.LayoutParams(MATCH, MATCH))
        root.addView(dock, FrameLayout.LayoutParams(MATCH, dpi(80f), Gravity.BOTTOM))

        // nút "Done" khi đang chỉnh sửa
        doneBtn = FrameLayout(this).apply { visibility = View.GONE; alpha = 0f }
        doneBtn.addView(GlassView(this).apply { radius = Ui.dp(17f) }, FrameLayout.LayoutParams(MATCH, MATCH))
        doneBtn.addView(TextView(this).apply {
            text = "Done"; setTextColor(Color.WHITE); textSize = 15f; gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }, FrameLayout.LayoutParams(MATCH, MATCH))
        doneBtn.setOnClickListener { exitJiggle() }
        root.addView(doneBtn, FrameLayout.LayoutParams(dpi(68f), dpi(34f), Gravity.TOP or Gravity.END))

        blurOverlay = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            visibility = View.GONE; alpha = 0f
            setColorFilter(Color.argb(110, 0, 0, 0), PorterDuff.Mode.SRC_ATOP)
        }
        root.addView(blurOverlay, FrameLayout.LayoutParams(MATCH, MATCH))

        buildSearch()
        root.addView(searchLayer, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    private fun applyLayout() {
        val dockH = dpi(80f)
        val dockBottom = botInset + dpi(8f)
        val dotsH = dpi(18f)
        val top = topInset + dpi(6f)
        val pagerBottom = dockBottom + dockH + dpi(4f) + dotsH + dpi(4f)

        pager.layoutParams = FrameLayout.LayoutParams(MATCH, MATCH).apply { topMargin = top; bottomMargin = pagerBottom }
        dots.layoutParams = FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM).apply { bottomMargin = dockBottom + dockH + dpi(4f) }
        dock.layoutParams = FrameLayout.LayoutParams(MATCH, dockH, Gravity.BOTTOM).apply {
            bottomMargin = dockBottom; leftMargin = dpi(12f); rightMargin = dpi(12f)
        }
        doneBtn.layoutParams = FrameLayout.LayoutParams(dpi(68f), dpi(34f), Gravity.TOP or Gravity.END).apply {
            topMargin = top; rightMargin = dpi(16f)
        }
        searchLayer.setPadding(0, top + dpi(4f), 0, 0)

        // số hàng thích nghi: KEY2 có màn hình tỉ lệ 3:2 nên thấp hơn iPhone
        val gridH = GlassEngine.screenH - top - pagerBottom
        val newRows = (gridH / Metrics.rowMin()).toInt().coerceIn(3, 6)
        val changed = newRows != Metrics.rows
        Metrics.rows = newRows
        root.requestLayout()
        if (changed) rebuild()
    }

    private fun rebuild() {
        if (apps.isEmpty()) return
        pageCount = max(1, (order.size + pageSize - 1) / pageSize)
        val cur = pager.currentItem
        pager.adapter = Pages()
        pager.setCurrentItem(min(cur, pageCount), false)
        dots.count = pageCount
        dots.pos = pager.currentItem.toFloat()
        rebuildDock()
    }

    private fun rebuildDock() {
        dock.removeAllViews()
        dock.addView(dockGlass, FrameLayout.LayoutParams(MATCH, MATCH))
        val dockW = GlassEngine.screenW - 2 * dpi(12f)
        val slot = dockW / 4
        val offset = (dockW - slot * dockKeys.size) / 2
        dockKeys.forEachIndexed { i, k ->
            val app = byKey[k] ?: return@forEachIndexed
            val cell = IconCell(this, this, app, false, false).also { it.setJiggle(jiggling) }
            dock.addView(cell, FrameLayout.LayoutParams(slot, MATCH).apply { leftMargin = offset + i * slot })
        }
    }

    private inner class Pages : PagerAdapter() {
        override fun getCount() = pageCount + 1
        override fun isViewFromObject(v: View, o: Any) = v === o
        override fun getItemPosition(o: Any) = POSITION_NONE
        override fun instantiateItem(c: ViewGroup, pos: Int): Any {
            val v: View = if (pos < pageCount) buildGrid(pos) else buildLibrary()
            c.addView(v)
            pageViews.put(pos, v)
            return v
        }
        override fun destroyItem(c: ViewGroup, pos: Int, o: Any) {
            c.removeView(o as View)
            pageViews.remove(pos)
        }
    }

    private fun buildGrid(pos: Int): View {
        val g = AppGrid(this)
        val start = pos * pageSize
        val end = min(order.size, start + pageSize)
        for (i in start until end) {
            val app = byKey[order[i]] ?: continue
            g.addView(IconCell(this, this, app, true, true).also { it.setJiggle(jiggling) })
        }
        return g
    }

    private fun categoryName(c: Int): String = when (c) {
        ApplicationInfo.CATEGORY_GAME -> "Games"
        ApplicationInfo.CATEGORY_AUDIO, ApplicationInfo.CATEGORY_VIDEO -> "Entertainment"
        ApplicationInfo.CATEGORY_IMAGE -> "Photo & Video"
        ApplicationInfo.CATEGORY_SOCIAL -> "Social"
        ApplicationInfo.CATEGORY_NEWS -> "Reading & News"
        ApplicationInfo.CATEGORY_MAPS -> "Travel"
        ApplicationInfo.CATEGORY_PRODUCTIVITY -> "Productivity"
        else -> "Utilities"
    }

    private fun buildLibrary(): View {
        val sv = ScrollView(this).apply { overScrollMode = View.OVER_SCROLL_NEVER; isVerticalScrollBarEnabled = false }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpi(16f), 0, dpi(16f), dpi(24f))
        }
        val bar = FrameLayout(this)
        bar.addView(GlassView(this).apply { radius = Ui.dp(22f) }, FrameLayout.LayoutParams(MATCH, MATCH))
        bar.addView(TextView(this).apply {
            text = "App Library"; setTextColor(Color.argb(200, 255, 255, 255)); textSize = 17f
            gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(16f), 0, 0, 0)
        }, FrameLayout.LayoutParams(MATCH, MATCH))
        bar.setOnClickListener { openSearchWith(null) }
        col.addView(bar, LinearLayout.LayoutParams(MATCH, dpi(44f)).apply { bottomMargin = dpi(16f) })

        val groups = apps.groupBy { categoryName(it.category) }
        val names = listOf("Productivity", "Social", "Entertainment", "Games", "Photo & Video", "Reading & News", "Travel", "Utilities")
            .filter { groups.containsKey(it) }
        var i = 0
        while (i < names.size) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (j in 0..1) {
                val n = names.getOrNull(i + j)
                val lp = LinearLayout.LayoutParams(0, WRAP, 1f).apply {
                    if (j == 0) rightMargin = dpi(8f) else leftMargin = dpi(8f)
                    bottomMargin = dpi(8f)
                }
                if (n != null) row.addView(LibraryCard(this, n, groups.getValue(n), this), lp)
                else row.addView(View(this), lp)
            }
            col.addView(row, LinearLayout.LayoutParams(MATCH, WRAP))
            i += 2
        }
        sv.addView(col, FrameLayout.LayoutParams(MATCH, WRAP))
        return sv
    }

    // ───────────────────────── Host ─────────────────────────

    override fun launch(app: AppItem, v: View) {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(ComponentName(app.pkg, app.cls))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        try {
            val opts = ActivityOptions.makeScaleUpAnimation(v, 0, 0, v.width, v.height)
            startActivity(i, opts.toBundle())
        } catch (t: Throwable) {
            Toast.makeText(this, "Can't open ${app.label}", Toast.LENGTH_SHORT).show()
        }
        if (searchOpen) root.postDelayed({
            searchOpen = false
            searchAnim?.cancel()
            setSearchP(0f)
            hideKeyboard()
        }, 400)
    }

    override fun uninstall(app: AppItem) {
        if (isSystemApp(app.pkg)) {
            Toast.makeText(this, "System apps can't be removed", Toast.LENGTH_SHORT).show()
            return
        }
        startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.pkg}")))
    }

    private fun isSystemApp(pkg: String): Boolean = try {
        (packageManager.getApplicationInfo(pkg, 0).flags and ApplicationInfo.FLAG_SYSTEM) != 0
    } catch (t: Throwable) { false }

    override fun openCategory(title: String) = openSearchWith(title)

    // ── edit mode (jiggle) ──

    private fun forEachCell(fn: (IconCell) -> Unit) {
        for (i in 0 until pager.childCount) {
            val v = pager.getChildAt(i)
            if (v is AppGrid) for (j in 0 until v.childCount) (v.getChildAt(j) as? IconCell)?.let(fn)
        }
        for (i in 0 until dock.childCount) (dock.getChildAt(i) as? IconCell)?.let(fn)
    }

    private fun enterJiggle() {
        hideMenu(true)
        jiggling = true
        forEachCell { it.setJiggle(true) }
        doneBtn.visibility = View.VISIBLE
        doneBtn.animate().alpha(1f).setDuration(180).start()
    }

    private fun exitJiggle() {
        jiggling = false
        forEachCell { it.setJiggle(false) }
        doneBtn.animate().alpha(0f).setDuration(150).withEndAction { doneBtn.visibility = View.GONE }.start()
    }

    // ── drag & drop sắp xếp icon ──

    private val edgeRun = object : Runnable {
        override fun run() {
            val t = pager.currentItem + edgeDir
            if (edgeDir != 0 && t in 0 until pageCount) {
                pager.setCurrentItem(t, true)
                root.postDelayed(this, 900)
            }
        }
    }

    override fun startDrag(cell: IconCell, rx: Float, ry: Float) {
        dragSrc = cell
        cell.visibility = View.INVISIBLE
        val v = IconCell(this, null, cell.app, cell.showLabel, true).also { it.setJiggle(true) }
        dragView = v
        root.addView(v, FrameLayout.LayoutParams(cell.width, cell.height))
        positionDrag(rx, ry)
        v.animate().scaleX(1.15f).scaleY(1.15f).setDuration(120).start()
        cell.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    private fun positionDrag(rx: Float, ry: Float) {
        val dv = dragView ?: return
        val l = IntArray(2)
        root.getLocationOnScreen(l)
        dv.x = rx - l[0] - dv.width / 2f
        dv.y = ry - l[1] - dv.height / 2f
    }

    override fun dragMove(rx: Float, ry: Float) {
        positionDrag(rx, ry)
        val edge = Ui.dp(36f)
        val dir = when {
            rx < edge -> -1
            rx > GlassEngine.screenW - edge -> 1
            else -> 0
        }
        if (dir != edgeDir) {
            edgeDir = dir
            root.removeCallbacks(edgeRun)
            if (dir != 0) root.postDelayed(edgeRun, 500)
        }
    }

    override fun dragEnd(rx: Float, ry: Float) {
        root.removeCallbacks(edgeRun)
        edgeDir = 0
        val dv = dragView
        val src = dragSrc
        if (dv != null && src != null) {
            val key = src.app.key
            val dl = IntArray(2)
            dockGlass.getLocationOnScreen(dl)
            if (ry > dl[1] && key !in dockKeys) {
                // thả vào dock
                val slot = ((rx - dl[0]) / (dockGlass.width / 4f)).toInt().coerceIn(0, 3)
                if (slot < dockKeys.size) {
                    val old = dockKeys[slot]
                    dockKeys[slot] = key
                    order.remove(key)
                    order.add(old)
                } else if (dockKeys.size < 4) {
                    dockKeys.add(key)
                    order.remove(key)
                }
            } else {
                val grid = pageViews[pager.currentItem] as? AppGrid
                if (grid != null) {
                    val gl = IntArray(2)
                    grid.getLocationOnScreen(gl)
                    val col = ((rx - gl[0]) / (grid.width / Metrics.cols.toFloat())).toInt().coerceIn(0, Metrics.cols - 1)
                    val row = ((ry - gl[1]) / (grid.height / Metrics.rows.toFloat())).toInt().coerceIn(0, Metrics.rows - 1)
                    val from = order.indexOf(key)
                    if (from >= 0) {
                        order.removeAt(from)
                        val idx = (pager.currentItem * pageSize + row * Metrics.cols + col).coerceIn(0, order.size)
                        order.add(idx, key)
                    }
                }
            }
            root.removeView(dv)
            saveLayout()
        }
        dragView = null
        dragSrc = null
        root.post { rebuild() }
    }

    // ── context menu (nhấn giữ icon) ──

    private fun pressedBg(): Drawable = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), ColorDrawable(Color.argb(51, 255, 255, 255)))
        addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
    }

    private fun buildMenu(app: AppItem): View {
        val f = FrameLayout(this)
        f.addView(GlassView(this).apply { radius = Ui.dp(22f); darken = 55 }, FrameLayout.LayoutParams(MATCH, MATCH))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun row(label: String, color: Int, act: () -> Unit) {
            if (col.childCount > 0) {
                col.addView(View(this).apply { setBackgroundColor(Color.argb(51, 255, 255, 255)) },
                    LinearLayout.LayoutParams(MATCH, 1))
            }
            col.addView(TextView(this).apply {
                text = label; setTextColor(color); textSize = 17f
                gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(18f), 0, dpi(18f), 0)
                background = pressedBg()
                setOnClickListener { hideMenu(true); act() }
            }, LinearLayout.LayoutParams(MATCH, dpi(48f)))
        }
        row("Edit Home Screen", Color.WHITE) { enterJiggle() }
        row("App Info", Color.WHITE) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.pkg}")))
        }
        if (!isSystemApp(app.pkg)) row("Remove App", Color.parseColor("#FF453A")) { uninstall(app) }
        f.addView(col, FrameLayout.LayoutParams(MATCH, WRAP))
        return f
    }

    override fun showMenu(cell: IconCell) {
        hideMenu(false)
        val layer = FrameLayout(this)
        layer.setBackgroundColor(Color.argb(90, 0, 0, 0))
        layer.setOnClickListener { hideMenu(true) }
        val rl = IntArray(2); root.getLocationOnScreen(rl)
        val cl = IntArray(2); cell.getLocationOnScreen(cl)
        val cx = (cl[0] - rl[0]).toFloat()
        val cy = (cl[1] - rl[1]).toFloat()

        val clone = IconCell(this, null, cell.app, cell.showLabel, false)
        layer.addView(clone, FrameLayout.LayoutParams(cell.width, cell.height))
        clone.x = cx; clone.y = cy
        clone.animate().scaleX(1.08f).scaleY(1.08f).setDuration(150).start()

        val menu = buildMenu(cell.app)
        val mw = dpi(230f)
        layer.addView(menu, FrameLayout.LayoutParams(mw, WRAP))
        menu.measure(
            View.MeasureSpec.makeMeasureSpec(mw, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val mh = menu.measuredHeight
        val margin = Ui.dp(16f)
        menu.x = (cx + cell.width / 2f - mw / 2f).coerceIn(margin, GlassEngine.screenW - mw - margin)
        val below = cy + cell.height + Ui.dp(6f)
        val fitsBelow = below + mh < GlassEngine.screenH - botInset - Ui.dp(8f)
        menu.y = if (fitsBelow) below else cy - mh - Ui.dp(6f)
        menu.pivotX = mw / 2f
        menu.pivotY = if (fitsBelow) 0f else mh.toFloat()
        menu.alpha = 0f; menu.scaleX = 0.6f; menu.scaleY = 0.6f
        menu.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220)
            .setInterpolator(OvershootInterpolator(1.1f)).start()

        root.addView(layer, FrameLayout.LayoutParams(MATCH, MATCH))
        menuLayer = layer
    }

    private fun hideMenu(animate: Boolean) {
        val l = menuLayer ?: return
        menuLayer = null
        if (animate) l.animate().alpha(0f).setDuration(120).withEndAction { root.removeView(l) }.start()
        else root.removeView(l)
    }

    // ───────────────────────── Spotlight search ─────────────────────────

    private fun buildSearch() {
        searchLayer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE; alpha = 0f; isClickable = true
        }
        searchHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpi(16f), 0, dpi(10f), 0)
        }
        val box = FrameLayout(this)
        box.addView(GlassView(this).apply { radius = Ui.dp(22f) }, FrameLayout.LayoutParams(MATCH, MATCH))
        searchEdit = EditText(this).apply {
            background = null
            hint = "Search"
            setHintTextColor(Color.argb(160, 255, 255, 255))
            setTextColor(Color.WHITE)
            textSize = 17f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setPadding(dpi(16f), 0, dpi(12f), 0)
        }
        searchEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { runSearch() }
        })
        box.addView(searchEdit, FrameLayout.LayoutParams(MATCH, MATCH))
        val cancel = TextView(this).apply {
            text = "Cancel"; setTextColor(Color.WHITE); textSize = 17f
            gravity = Gravity.CENTER; setPadding(dpi(14f), 0, dpi(2f), 0)
            setOnClickListener { closeSearch() }
        }
        searchHeader.addView(box, LinearLayout.LayoutParams(0, dpi(44f), 1f))
        searchHeader.addView(cancel, LinearLayout.LayoutParams(WRAP, dpi(44f)))
        searchLayer.addView(searchHeader, LinearLayout.LayoutParams(MATCH, dpi(56f)))

        resultList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        resultCard = FrameLayout(this).apply { visibility = View.GONE }
        resultCard.addView(GlassView(this).apply { radius = Ui.dp(24f); darken = 55 }, FrameLayout.LayoutParams(MATCH, MATCH))
        resultCard.addView(resultList, FrameLayout.LayoutParams(MATCH, WRAP))
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpi(16f), dpi(8f), dpi(16f), dpi(24f))
        }
        wrap.addView(resultCard, LinearLayout.LayoutParams(MATCH, WRAP))
        resultsScroll = ScrollView(this).apply { overScrollMode = View.OVER_SCROLL_NEVER }
        resultsScroll.addView(wrap, FrameLayout.LayoutParams(MATCH, WRAP))
        searchLayer.addView(resultsScroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
    }

    private fun runSearch() {
        val q = searchEdit.text.toString().trim().lowercase()
        val cat = searchCategory
        val list: List<AppItem> = when {
            cat != null -> apps.filter { categoryName(it.category) == cat && (q.isEmpty() || it.label.lowercase().contains(q)) }
            q.isEmpty() -> emptyList()
            else -> apps.filter { it.label.lowercase().contains(q) }
                .sortedBy { if (it.label.lowercase().startsWith(q)) 0 else 1 }
                .take(10)
        }
        resultList.removeAllViews()
        resultCard.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        for (app in list) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dpi(14f), dpi(8f), dpi(14f), dpi(8f))
                background = pressedBg()
            }
            row.addView(ImageView(this).apply { setImageBitmap(app.icon) }, LinearLayout.LayoutParams(dpi(40f), dpi(40f)))
            row.addView(TextView(this).apply {
                text = app.label; setTextColor(Color.WHITE); textSize = 17f
                setPadding(dpi(14f), 0, 0, 0); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, WRAP, 1f))
            row.setOnClickListener { launch(app, row) }
            resultList.addView(row, LinearLayout.LayoutParams(MATCH, WRAP))
        }
    }

    private fun prepareSearch() {
        searchCategory = null
        searchEdit.setText("")
        runSearch()
    }

    private fun openSearchWith(cat: String?) {
        searchCategory = cat
        searchEdit.setText("")
        runSearch()
        searchOpen = true
        animateSearch(1f)
    }

    private fun closeSearch() {
        searchOpen = false
        hideKeyboard()
        animateSearch(0f)
    }

    private fun hideKeyboard() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(searchEdit.windowToken, 0)
        searchEdit.clearFocus()
    }

    private fun setSearchP(p: Float) {
        searchP = p
        val vis = if (p > 0.01f) View.VISIBLE else View.GONE
        searchLayer.visibility = vis
        blurOverlay.visibility = vis
        searchLayer.alpha = p
        searchLayer.translationY = -(1f - p) * Ui.dp(40f)
        blurOverlay.alpha = p
        pager.alpha = 1f - p
        pager.scaleX = 1f - 0.06f * p
        pager.scaleY = 1f - 0.06f * p
        dock.alpha = 1f - p
        dots.alpha = 1f - p
    }

    private fun animateSearch(to: Float) {
        val old = searchAnim
        val a = ValueAnimator.ofFloat(searchP, to).apply {
            duration = 260
            interpolator = DecelerateInterpolator()
            addUpdateListener { setSearchP(it.animatedValue as Float) }
        }
        a.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(an: Animator) {
                if (an !== searchAnim) return
                if (to == 1f && searchOpen && searchCategory == null) {
                    searchEdit.requestFocus()
                    (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
                        .showSoftInput(searchEdit, InputMethodManager.SHOW_IMPLICIT)
                }
            }
        })
        searchAnim = a
        old?.cancel()
        a.start()
    }

    // ───────────────────────── gesture root ─────────────────────────

    /**
     * Cử chỉ giống iOS:
     *  - vuốt ngang: chuyển trang (ViewPager), trang cuối = App Library
     *  - vuốt xuống ở màn hình chính: kéo Spotlight Search theo ngón tay
     *  - vuốt lên khi đang search: đóng
     *  - nhấn giữ icon: menu; nhấn giữ nền: chế độ chỉnh sửa (icon rung)
     */
    private inner class Root(ctx: Context) : FrameLayout(ctx) {
        private var x0 = 0f
        private var y0 = 0f
        private var mode = 0     // 1 = đang kéo mở search, 2 = đang kéo đóng
        private var vt: VelocityTracker? = null
        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()

        private val gd = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
            override fun onLongPress(e: MotionEvent) {
                if (canDetect() && !searchOpen && mode == 0) {
                    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    enterJiggle()
                }
            }
        })

        private fun canDetect() = menuLayer == null && !jiggling && dragView == null

        private fun detect(e: MotionEvent): Boolean {
            if (!canDetect()) return false
            val dx = e.x - x0
            val dy = e.y - y0
            if (abs(dy) < slop * 1.5f || abs(dy) < abs(dx) * 1.6f) return false
            if (!searchOpen && dy > 0 && pager.currentItem < pageCount) {
                begin(1, e); prepareSearch(); return true
            }
            if (searchOpen && dy < 0 && (y0 < searchHeader.bottom + searchLayer.paddingTop || !resultsScroll.canScrollVertically(1))) {
                begin(2, e); return true
            }
            return false
        }

        private fun begin(m: Int, e: MotionEvent) {
            mode = m
            searchAnim?.cancel()
            vt = VelocityTracker.obtain().also { it.addMovement(e) }
        }

        private fun track(dy: Float) {
            val range = height * 0.30f
            setSearchP(
                if (mode == 1) (dy / range).coerceIn(0f, 1f)
                else (1f + dy / range).coerceIn(0f, 1f)
            )
        }

        private fun finish() {
            var vy = 0f
            vt?.let { it.computeCurrentVelocity(1000); vy = it.yVelocity; it.recycle() }
            vt = null
            if (mode == 1) {
                if (searchP > 0.4f || vy > 900f) { searchOpen = true; animateSearch(1f) } else animateSearch(0f)
            } else {
                if (searchP < 0.6f || vy < -900f) closeSearch() else animateSearch(1f)
            }
        }

        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            gd.onTouchEvent(e)
            return super.dispatchTouchEvent(e)
        }

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { x0 = e.x; y0 = e.y; mode = 0 }
                MotionEvent.ACTION_MOVE -> {
                    if (mode != 0) return true
                    if (detect(e)) return true
                }
            }
            return false
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { x0 = e.x; y0 = e.y; mode = 0; return true }
                MotionEvent.ACTION_MOVE -> {
                    if (mode == 0) detect(e)
                    if (mode != 0) { vt?.addMovement(e); track(e.y - y0) }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (mode != 0) { vt?.addMovement(e); finish() }
                    mode = 0
                }
            }
            return true
        }
    }
}
