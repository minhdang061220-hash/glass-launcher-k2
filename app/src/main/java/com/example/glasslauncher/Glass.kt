package com.example.glasslauncher

import android.content.Context
import android.graphics.*
import android.view.View
import android.view.ViewTreeObserver
import kotlin.math.max
import kotlin.math.min

object Ui {
    var density = 1f
    fun dp(v: Float): Float = v * density
}

object Metrics {
    const val cols = 4
    var rows = 4
    var icon = 0f
    var gap = 0f
    var label = 0f
    fun init() { icon = Ui.dp(56f); gap = Ui.dp(5f); label = Ui.dp(14f) }
    fun rowMin(): Float = icon + gap + label + Ui.dp(14f)
}

/** Hình "squircle" (superellipse) giống mặt nạ icon của iOS. */
object Shapes {
    fun squircle(size: Float, n: Double = 5.0): Path {
        val p = Path()
        val r = size / 2f
        val steps = 120
        for (i in 0..steps) {
            val t = 2.0 * Math.PI * i / steps
            val c = Math.cos(t)
            val s = Math.sin(t)
            val x = r + r * Math.signum(c) * Math.pow(Math.abs(c), 2.0 / n)
            val y = r + r * Math.signum(s) * Math.pow(Math.abs(s), 2.0 / n)
            if (i == 0) p.moveTo(x.toFloat(), y.toFloat()) else p.lineTo(x.toFloat(), y.toFloat())
        }
        p.close()
        return p
    }
}

/** Box blur 3 lần ≈ Gaussian, chạy trên bitmap nhỏ nên rất nhẹ (không cần RenderScript). */
object Blur {
    fun box(src: Bitmap, r: Int, passes: Int): Bitmap {
        val w = src.width
        val h = src.height
        val a = IntArray(w * h)
        val b = IntArray(w * h)
        src.getPixels(a, 0, w, 0, 0, w, h)
        repeat(passes) {
            pass(a, b, w, h, r, true)
            pass(b, a, w, h, r, false)
        }
        return Bitmap.createBitmap(a, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun pass(s: IntArray, d: IntArray, w: Int, h: Int, r: Int, hor: Boolean) {
        val len = if (hor) w else h
        val lines = if (hor) h else w
        val step = if (hor) 1 else w
        val div = 2 * r + 1
        for (l in 0 until lines) {
            val base = if (hor) l * w else l
            var sa = 0; var sr = 0; var sg = 0; var sb = 0
            for (k in -r..r) {
                val p = s[base + min(max(k, 0), len - 1) * step]
                sa += p ushr 24; sr += (p shr 16) and 255; sg += (p shr 8) and 255; sb += p and 255
            }
            for (i in 0 until len) {
                d[base + i * step] = ((sa / div) shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                val add = s[base + min(i + r + 1, len - 1) * step]
                val sub = s[base + max(i - r, 0) * step]
                sa += (add ushr 24) - (sub ushr 24)
                sr += ((add shr 16) and 255) - ((sub shr 16) and 255)
                sg += ((add shr 8) and 255) - ((sub shr 8) and 255)
                sb += (add and 255) - (sub and 255)
            }
        }
    }
}

object GlassEngine {
    var blur: Bitmap? = null      // hình nền đã làm mờ (nhỏ, cùng tỉ lệ màn hình)
    var screenW = 1
    var screenH = 1
    var version = 0

    fun build(wall: Bitmap) {
        val sw = max(1, screenW / 8)
        val sh = max(1, screenH / 8)
        val small = Bitmap.createScaledBitmap(wall, sw, sh, true)
        val blurred = Blur.box(small, 4, 3)
        val out = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        val p = Paint().apply {
            colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(1.5f) })
        }
        Canvas(out).drawBitmap(blurred, 0f, 0f, p)
        blur = out
        version++
    }
}

/**
 * "Liquid glass" xấp xỉ cho Android 8.1:
 *  - lớp nền = hình nền mờ, căn đúng vị trí trên màn hình (nhìn xuyên thấu)
 *  - phóng đại nhẹ ở giữa + dải viền phóng đại mạnh hơn => giả lập khúc xạ ở mép kính
 *  - viền sáng (specular rim) + ánh sáng bên trong + lớp phủ trắng nhẹ
 * Khúc xạ thật cần shader (AGSL, Android 13+) nên không thể có trên 8.1.
 */
open class GlassView(ctx: Context) : View(ctx) {
    var radius = Ui.dp(28f)
    var insetBottom = 0f
    var darken = 0

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fallback = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(90, 120, 120, 140) }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = Ui.dp(9f) }
    private val dk = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = Ui.dp(3f); color = Color.argb(34, 255, 255, 255)
    }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = Ui.dp(1.2f) }
    private val rect = RectF()
    private val m = Matrix()
    private val loc = IntArray(2)
    private var lastX = Int.MIN_VALUE
    private var lastY = Int.MIN_VALUE
    private var lastVer = -1
    private var shaderBmp: Bitmap? = null
    private var s1: BitmapShader? = null
    private var s2: BitmapShader? = null

    private fun wh(a: Int) = Color.argb(a, 255, 255, 255)

    // Mỗi frame kiểm tra view có bị dịch chuyển không (animation/scroll) để vẽ lại cho khớp nền.
    private val pre = ViewTreeObserver.OnPreDrawListener {
        getLocationOnScreen(loc)
        if (loc[0] != lastX || loc[1] != lastY || lastVer != GlassEngine.version) {
            lastX = loc[0]; lastY = loc[1]; lastVer = GlassEngine.version
            invalidate()
        }
        true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(pre)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(pre)
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val gh = max(1f, h - insetBottom)
        tint.shader = LinearGradient(
            0f, 0f, 0f, gh,
            intArrayOf(wh(56), wh(18), wh(26)), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
        )
        rim.shader = LinearGradient(
            0f, 0f, w.toFloat(), gh,
            intArrayOf(wh(176), wh(16), wh(0), wh(102)), floatArrayOf(0f, 0.35f, 0.65f, 1f), Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height - insetBottom
        if (w <= 0f || h <= 0f) return
        val rr = min(radius, min(w, h) / 2f)
        rect.set(0f, 0f, w, h)

        val bmp = GlassEngine.blur
        if (bmp == null) {
            c.drawRoundRect(rect, rr, rr, fallback)
        } else {
            if (bmp !== shaderBmp) {
                shaderBmp = bmp
                s1 = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                s2 = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                fill.shader = s1
                edge.shader = s2
            }
            getLocationOnScreen(loc)
            m.reset()
            m.postScale(GlassEngine.screenW / bmp.width.toFloat(), GlassEngine.screenH / bmp.height.toFloat())
            m.postTranslate(-loc[0].toFloat(), -loc[1].toFloat())
            m.postScale(1.04f, 1.04f, w / 2f, h / 2f)
            s1!!.setLocalMatrix(m)
            c.drawRoundRect(rect, rr, rr, fill)

            // dải viền: phóng đại mạnh hơn => cảm giác khúc xạ ở mép
            m.postScale(1.2f, 1.2f, w / 2f, h / 2f)
            s2!!.setLocalMatrix(m)
            val e = edge.strokeWidth / 2f
            rect.inset(e, e)
            val er = max(rr - e, 0f)
            c.drawRoundRect(rect, er, er, edge)
            rect.set(0f, 0f, w, h)
        }

        if (darken > 0) {
            dk.color = Color.argb(darken, 0, 0, 0)
            c.drawRoundRect(rect, rr, rr, dk)
        }
        c.drawRoundRect(rect, rr, rr, tint)

        val g = Ui.dp(2.5f)
        rect.inset(g, g)
        val gr = max(rr - g, 0f)
        c.drawRoundRect(rect, gr, gr, glow)

        rect.set(0f, 0f, w, h)
        val q = rim.strokeWidth / 2f
        rect.inset(q, q)
        val qr = max(rr - q, 0f)
        c.drawRoundRect(rect, qr, qr, rim)
    }
}
