package com.foodcam.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import androidx.core.content.ContextCompat
import com.foodcam.R
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 裁剪框叠层：画暗罩、边框、九宫格和四角把手，支持拖框移动与拖角自由缩放。
 * 坐标全部用归一化 [0,1]，相对当前显示的那张底图，和屏幕旋转、图片宽高比无关。
 */
class CropOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val minNorm = 0.06f
    private val touchSlop = 28f * density

    private var bitmapW = 1
    private var bitmapH = 1
    private val crop = RectF(0f, 0f, 1f, 1f)

    /** 像素宽高比（宽/高）；null = 自由比例。 */
    private var lockedRatio: Float? = null

    private var activeMode = MODE_NONE
    private var lastX = 0f
    private var lastY = 0f
    /** 双指缩放裁剪框：按每帧增量以两指中心为锚点缩放当前框。 */
    private val scaleDetector = ScaleGestureDetector(context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                activeMode = MODE_NONE
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val img = imageRect()
                if (img.width() <= 0f) return false
                val factor = detector.scaleFactor
                if (factor == 1f) return true
                val fx = ((detector.focusX - img.left) / img.width()).coerceIn(0f, 1f)
                val fy = ((detector.focusY - img.top) / img.height()).coerceIn(0f, 1f)
                val oldW = crop.width()
                val oldH = crop.height()
                var w = (oldW * factor).coerceIn(minNorm, 1f)
                var h = (oldH * factor).coerceIn(minNorm, 1f)
                val ratio = lockedRatio
                if (ratio != null) {
                    val pixelRatio = bitmapW.toFloat() / bitmapH
                    h = w * pixelRatio / ratio
                    if (h > 1f) { h = 1f; w = h * ratio / pixelRatio }
                    if (h < minNorm) { h = minNorm; w = h * ratio / pixelRatio }
                    w = w.coerceIn(minNorm, 1f)
                    h = h.coerceIn(minNorm, 1f)
                }
                val l = (fx - (fx - crop.left) * (w / oldW)).coerceIn(0f, 1f - w)
                val t = (fy - (fy - crop.top) * (h / oldH)).coerceIn(0f, 1f - h)
                crop.set(l, t, l + w, t + h)
                invalidate()
                return true
            }
        }).apply { isQuickScaleEnabled = false }
    private val dimPaint = Paint().apply { color = ContextCompat.getColor(context, R.color.scrim) }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.brand)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66F5F0E6
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.brand)
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * density
        strokeCap = Paint.Cap.ROUND
    }

    fun setBitmapSize(w: Int, h: Int) {
        bitmapW = max(1, w)
        bitmapH = max(1, h)
        invalidate()
    }

    fun setCrop(rect: RectF?) {
        crop.set(rect ?: RectF(0f, 0f, 1f, 1f))
        invalidate()
    }

    fun cropRect(): RectF = RectF(crop)

    fun setLockedRatio(ratio: Float?) {
        lockedRatio = ratio
    }

    /** 0：自由；ratio>0：居中取当前允许范围内最大的指定比例框。 */
    fun clearRatio() {
        lockedRatio = null
    }

    fun applyRatio(ratio: Float) {
        lockedRatio = ratio
        val imgRatio = bitmapW.toFloat() / bitmapH
        var w = 1f
        var h = w * imgRatio / ratio
        if (h > 1f) {
            h = 1f
            w = h * ratio / imgRatio
        }
        val cx = crop.centerX()
        val cy = crop.centerY()
        val l = (cx - w / 2f).coerceIn(0f, 1f - w)
        val t = (cy - h / 2f).coerceIn(0f, 1f - h)
        crop.set(l, t, l + w, t + h)
        invalidate()
    }

    fun resetFull() {
        crop.set(0f, 0f, 1f, 1f)
        invalidate()
    }

    private fun imageRect(): RectF {
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw <= 0f || vh <= 0f) return RectF()
        val imgRatio = bitmapW.toFloat() / bitmapH
        var iw = vw
        var ih = vw / imgRatio
        if (ih > vh) {
            ih = vh
            iw = vh * imgRatio
        }
        val left = (vw - iw) / 2f
        val top = (vh - ih) / 2f
        return RectF(left, top, left + iw, top + ih)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val img = imageRect()
        if (img.width() <= 0f) return
        val l = img.left + crop.left * img.width()
        val t = img.top + crop.top * img.height()
        val r = img.left + crop.right * img.width()
        val b = img.top + crop.bottom * img.height()

        // 暗罩：框外四块
        canvas.drawRect(img.left, img.top, img.right, t, dimPaint)
        canvas.drawRect(img.left, b, img.right, img.bottom, dimPaint)
        canvas.drawRect(img.left, t, l, b, dimPaint)
        canvas.drawRect(r, t, img.right, b, dimPaint)

        canvas.drawRect(l, t, r, b, borderPaint)

        // 九宫格
        for (i in 1..2) {
            val x = l + (r - l) * i / 3f
            val y = t + (b - t) * i / 3f
            canvas.drawLine(x, t, x, b, gridPaint)
            canvas.drawLine(l, y, r, y, gridPaint)
        }

        // 四角把手
        val arm = min(20f * density, min(r - l, b - t) / 3f)
        drawCorner(canvas, l, t, 1f, 1f, arm)
        drawCorner(canvas, r, t, -1f, 1f, arm)
        drawCorner(canvas, l, b, 1f, -1f, arm)
        drawCorner(canvas, r, b, -1f, -1f, arm)
    }

    private fun drawCorner(canvas: Canvas, x: Float, y: Float, dx: Float, dy: Float, arm: Float) {
        canvas.drawLine(x, y, x + dx * arm, y, handlePaint)
        canvas.drawLine(x, y, x, y + dy * arm, handlePaint)
    }

    private fun cornerAt(px: Float, py: Float, img: RectF): Int {
        val l = img.left + crop.left * img.width()
        val t = img.top + crop.top * img.height()
        val r = img.left + crop.right * img.width()
        val b = img.top + crop.bottom * img.height()
        val nearTL = abs(px - l) < touchSlop && abs(py - t) < touchSlop
        val nearTR = abs(px - r) < touchSlop && abs(py - t) < touchSlop
        val nearBL = abs(px - l) < touchSlop && abs(py - b) < touchSlop
        val nearBR = abs(px - r) < touchSlop && abs(py - b) < touchSlop
        return when {
            nearTL -> MODE_TL
            nearTR -> MODE_TR
            nearBL -> MODE_BL
            nearBR -> MODE_BR
            else -> MODE_NONE
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val img = imageRect()
        if (img.width() <= 0f) return false
        scaleDetector.onTouchEvent(event)
        if (scaleDetector.isInProgress) {
            if (event.actionMasked == MotionEvent.ACTION_UP ||
                event.actionMasked == MotionEvent.ACTION_CANCEL) {
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            return true
        }
        val px = event.x
        val py = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                activeMode = MODE_NONE
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_DOWN -> {
                val corner = cornerAt(px, py, img)
                if (corner != MODE_NONE) {
                    activeMode = corner
                    lastX = px
                    lastY = py
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                val l = img.left + crop.left * img.width()
                val t = img.top + crop.top * img.height()
                val r = img.left + crop.right * img.width()
                val b = img.top + crop.bottom * img.height()
                if (px in l..r && py in t..b) {
                    activeMode = MODE_MOVE
                    lastX = px
                    lastY = py
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (activeMode == MODE_NONE) return false
                val dx = (px - lastX) / img.width()
                val dy = (py - lastY) / img.height()
                lastX = px
                lastY = py
                if (activeMode == MODE_MOVE) {
                    moveBy(dx, dy)
                } else {
                    resizeBy(px, py, img)
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (activeMode != MODE_NONE) {
                    activeMode = MODE_NONE
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
                return false
            }
        }
        return super.onTouchEvent(event)
    }

    private fun moveBy(dx: Float, dy: Float) {
        val w = crop.width()
        val h = crop.height()
        val nl = (crop.left + dx).coerceIn(0f, 1f - w)
        val nt = (crop.top + dy).coerceIn(0f, 1f - h)
        crop.set(nl, nt, nl + w, nt + h)
    }

    private fun resizeBy(px: Float, py: Float, img: RectF) {
        val nx = ((px - img.left) / img.width()).coerceIn(0f, 1f)
        val ny = ((py - img.top) / img.height()).coerceIn(0f, 1f)
        // 对角锚点
        val ax = when (activeMode) {
            MODE_TL, MODE_BL -> crop.right
            else -> crop.left
        }
        val ay = when (activeMode) {
            MODE_TL, MODE_TR -> crop.bottom
            else -> crop.top
        }
        val signX = if (nx >= ax) 1f else -1f
        val signY = if (ny >= ay) 1f else -1f
        val availW = if (signX > 0) 1f - ax else ax
        val availH = if (signY > 0) 1f - ay else ay
        var w = abs(nx - ax).coerceAtLeast(minNorm)
        var h = abs(ny - ay).coerceAtLeast(minNorm)

        val ratio = lockedRatio
        if (ratio != null) {
            val pixelRatio = bitmapW.toFloat() / bitmapH
            // h = w * pixelRatio / ratio
            h = w * pixelRatio / ratio
            // 同时受可用宽高限制
            val maxWByH = availH * ratio / pixelRatio
            val maxW = min(availW, maxWByH)
            w = w.coerceAtMost(maxW).coerceAtLeast(minNorm)
            h = w * pixelRatio / ratio
            if (h > availH) {
                h = availH
                w = h * ratio / pixelRatio
            }
        } else {
            w = w.coerceAtMost(availW).coerceAtLeast(minNorm)
            h = h.coerceAtMost(availH).coerceAtLeast(minNorm)
        }
        // 宽度或高度可能因为 minNorm 超过可用范围，再夹一次
        w = w.coerceAtMost(availW)
        h = h.coerceAtMost(availH)

        val left = if (signX > 0) ax else ax - w
        val top = if (signY > 0) ay else ay - h
        crop.set(
            left.coerceIn(0f, 1f),
            top.coerceIn(0f, 1f),
            (left + w).coerceIn(0f, 1f),
            (top + h).coerceIn(0f, 1f)
        )
    }

    private companion object {
        const val MODE_NONE = 0
        const val MODE_TL = 1
        const val MODE_TR = 2
        const val MODE_BL = 3
        const val MODE_BR = 4
        const val MODE_MOVE = 5
    }
}