package com.example.glasslauncher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.LinearInterpolator
import kotlin.math.hypot
import kotlin.random.Random

class AppItem(val pkg: String, val cls: String, val label: String, val category: Int) {
    val key = "$pkg/$cls"
    var icon: Bitmap? = null
}

interface Host {
    val jiggling: Boolean
    fun launch(app: AppItem, v: View)
    fun showMenu(cell: IconCell)
    fun startDrag(cell: IconCell, rx: Float, ry: Float)
    fun dragMove(rx: Float, ry: Float)
    fun dragEnd(rx: Float, ry: Float)
    fun uninstall(app: AppItem)
    fun openCategory(title: String)
}

/** Vẽ icon (adaptive hoặc cũ) vào mặt nạ squircle kiểu iOS. */
object IconRender {
    private val path: Path by lazy { Shapes.squircle(Metrics.icon) }
    private val mask = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }

    fun render(d: Drawable): Bitmap {
        val s = Metrics.icon.toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        if (d is AdaptiveIconDrawable) {
            val q = (s * 0.25f).toInt()
            d.background?.let { it.setBounds(-q, -q, s + q, s + q); it.draw(c) }
            d.foreground?.let { it.setBounds(-q, -q, s + q, s + q); it.draw(c) }
        } else {
            c.drawColor(Color.WHITE)
            val inset = (s * 0.12f).toInt()
            d.setBounds(inset, inset, s - inset, s - inset)
            d.draw(c)
        }
        c.drawPath(path, mask)
        return bmp
    }
}

class IconCell(
    ctx: Context,
    private val host: Host?,
    val app: AppItem,
    val showLabel: Boolean,
    private val editable: Boolean = true
) : View(ctx) {

    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = Ui.dp(11f)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setShadowLayer(Ui.dp(2f), 0f, Ui.dp(1f), Color.argb(130, 0, 0, 0))
    }
    private val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(235, 110, 110, 118) }
    private val minus = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; strokeWidth = Ui.dp(2f); strokeCap = Paint.Cap.ROUND
    }
    private var text = app.label
    private var jig = false
    private var anim: ValueAnimator? = null
    private var pressedNow = false
    private var longFired = false
    private var dragging = false
    private var downRx = 0f
    private var downRy = 0f
    private var lastRx = 0f
    private var lastRy = 0f
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop

    private val longRun = Runnable {
        if (host != null && !host.jiggling && pressedNow) {
            longFired = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            setPressedState(false)
            host.showMenu(this)
        }
    }
    private val dragRun = Runnable {
        if (host != null && host.jiggling) {
            dragging = true
            parent?.requestDisallowInterceptTouchEvent(true)
            host.startDrag(this, lastRx, lastRy)
        }
    }

    private fun setPressedState(p: Boolean) { pressedNow = p; invalidate() }
    private fun cancelTimers() { removeCallbacks(longRun); removeCallbacks(dragRun) }

    private fun iconTop(): Float =
        if (showLabel) (height - (Metrics.icon + Metrics.gap + Metrics.label)) / 2f
        else (height - Metrics.icon) / 2f

    fun setJiggle(on: Boolean) {
        jig = on
        anim?.cancel(); anim = null
        rotation = 0f
        if (on) {
            anim = ValueAnimator.ofFloat(-1.6f, 1.6f).apply {
                duration = (110 + Random.nextInt(40)).toLong()
                startDelay = Random.nextInt(60).toLong()
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener { rotation = it.animatedValue as Float }
                start()
            }
        }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        text = TextUtils.ellipsize(app.label, textPaint, w - Ui.dp(8f), TextUtils.TruncateAt.END).toString()
    }

    override fun onDetachedFromWindow() {
        cancelTimers()
        anim?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        val left = (width - Metrics.icon) / 2f
        val top = iconTop()
        bmpPaint.alpha = if (pressedNow) 140 else 255
        app.icon?.let { c.drawBitmap(it, left, top, bmpPaint) }
        if (showLabel) {
            c.drawText(text, width / 2f, top + Metrics.icon + Metrics.gap + Metrics.label * 0.8f, textPaint)
        }
        if (jig && editable) {
            val bx = left + Ui.dp(2f)
            val by = top + Ui.dp(2f)
            c.drawCircle(bx, by, Ui.dp(10f), badge)
            c.drawLine(bx - Ui.dp(4.5f), by, bx + Ui.dp(4.5f), by, minus)
        }
    }

    private fun badgeHit(x: Float, y: Float): Boolean {
        val bx = (width - Metrics.icon) / 2f + Ui.dp(2f)
        val by = iconTop() + Ui.dp(2f)
        return hypot(x - bx, y - by) < Ui.dp(20f)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val h = host ?: return false
        lastRx = e.rawX; lastRy = e.rawY
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRx = e.rawX; downRy = e.rawY
                longFired = false; dragging = false
                setPressedState(true)
                if (h.jiggling) { if (editable) postDelayed(dragRun, 180) }
                else postDelayed(longRun, 450)
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging) h.dragMove(e.rawX, e.rawY)
                else if (!longFired && hypot(e.rawX - downRx, e.rawY - downRy) > slop) {
                    cancelTimers(); setPressedState(false)
                }
            }
            MotionEvent.ACTION_UP -> {
                cancelTimers(); setPressedState(false)
                if (dragging) { dragging = false; h.dragEnd(e.rawX, e.rawY) }
                else if (!longFired) {
                    if (h.jiggling) { if (editable && badgeHit(e.x, e.y)) h.uninstall(app) }
                    else if (hypot(e.rawX - downRx, e.rawY - downRy) <= slop) h.launch(app, this)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelTimers(); setPressedState(false)
                if (dragging) { dragging = false; h.dragEnd(e.rawX, e.rawY) }
            }
        }
        return true
    }
}
