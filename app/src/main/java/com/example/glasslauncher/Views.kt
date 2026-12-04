package com.example.glasslauncher

import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/** Một trang icon: lưới cols x rows, tự chia đều ô. */
class AppGrid(ctx: Context) : ViewGroup(ctx) {
    override fun onMeasure(wm: Int, hm: Int) {
        val w = MeasureSpec.getSize(wm)
        val h = MeasureSpec.getSize(hm)
        setMeasuredDimension(w, h)
        val cw = w / Metrics.cols
        val ch = h / Metrics.rows
        for (i in 0 until childCount) {
            getChildAt(i).measure(
                MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(ch, MeasureSpec.EXACTLY)
            )
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val cw = (r - l) / Metrics.cols
        val ch = (b - t) / Metrics.rows
        for (i in 0 until childCount) {
            val col = i % Metrics.cols
            val row = i / Metrics.cols
            getChildAt(i).layout(col * cw, row * ch, (col + 1) * cw, (row + 1) * ch)
        }
    }
}

class PageDots(ctx: Context) : View(ctx) {
    var count = 1
        set(v) { field = v; requestLayout(); invalidate() }
    var pos = 0f
        set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = Ui.dp(3.2f)
    private val gap = Ui.dp(14f)

    override fun onMeasure(wm: Int, hm: Int) {
        setMeasuredDimension(MeasureSpec.getSize(wm), Ui.dp(18f).toInt())
    }

    override fun onDraw(c: Canvas) {
        val total = (count - 1) * gap
        val x0 = (width - total) / 2f
        for (i in 0 until count) {
            val d = min(abs(pos - i), 1f)
            p.color = Color.argb((255 * (0.35f + 0.65f * (1f - d))).toInt(), 255, 255, 255)
            c.drawCircle(x0 + i * gap, height / 2f, r + (1f - d) * Ui.dp(0.6f), p)
        }
    }
}

/** Thẻ danh mục của App Library: lưới 2x2 icon, ô thứ 4 là cụm mini nếu có > 4 app. */
class LibraryCard(
    ctx: Context,
    private val title: String,
    private val items: List<AppItem>,
    private val host: Host
) : GlassView(ctx) {

    private val labelH = Ui.dp(22f)
    private val ip = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = Ui.dp(12f)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setShadowLayer(Ui.dp(2f), 0f, Ui.dp(1f), Color.argb(130, 0, 0, 0))
    }
    private val dst = RectF()
    private val mini = RectF()
    private var dx = 0f
    private var dy = 0f
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop

    init {
        radius = Ui.dp(26f)
        insetBottom = labelH
    }

    override fun onMeasure(wm: Int, hm: Int) {
        val w = MeasureSpec.getSize(wm)
        setMeasuredDimension(w, (w + labelH).toInt())
    }

    private fun slotRect(i: Int, out: RectF) {
        val pad = Ui.dp(12f)
        val gap = Ui.dp(10f)
        val s = (width - 2 * pad - gap) / 2f
        val col = i % 2
        val row = i / 2
        val l = pad + col * (s + gap)
        val t = pad + row * (s + gap)
        out.set(l, t, l + s, t + s)
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val big = items.size > 4
        val n = if (big) 3 else min(items.size, 4)
        for (i in 0 until n) {
            slotRect(i, dst)
            items[i].icon?.let { c.drawBitmap(it, null, dst, ip) }
        }
        if (big) {
            slotRect(3, dst)
            val g = Ui.dp(3f)
            val s = (dst.width() - g) / 2f
            for (j in 0 until 4) {
                val idx = 3 + j
                if (idx >= items.size) break
                val l = dst.left + (j % 2) * (s + g)
                val t = dst.top + (j / 2) * (s + g)
                mini.set(l, t, l + s, t + s)
                items[idx].icon?.let { c.drawBitmap(it, null, mini, ip) }
            }
        }
        c.drawText(title, width / 2f, height - labelH * 0.28f, tp)
    }

    private fun tap(x: Float, y: Float) {
        if (y > height - labelH) { host.openCategory(title); return }
        for (i in 0 until 4) {
            slotRect(i, dst)
            if (dst.contains(x, y)) {
                if (i == 3 && items.size > 4) host.openCategory(title)
                else items.getOrNull(i)?.let { host.launch(it, this) }
                return
            }
        }
        host.openCategory(title)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { dx = e.x; dy = e.y; alpha = 0.85f }
            MotionEvent.ACTION_UP -> { alpha = 1f; if (hypot(e.x - dx, e.y - dy) < slop) tap(e.x, e.y) }
            MotionEvent.ACTION_CANCEL -> alpha = 1f
        }
        return true
    }
}
