package com.foodcam.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import com.foodcam.R
import kotlin.math.roundToInt

/**
 * 柔光档位条（照 OPPO 那张截图 1:1 量的，1080×2376 @3x）：
 *
 * - 一整块深色圆角横卡：左右各留 12dp、高 104dp、圆角 30dp、底色 #080808；
 * - 里面一排 10 根竖刻度：间距 17.33dp、宽 1.7dp、高 12dp，离卡顶 58dp；
 *   头尾和三个档位所在的第 0/3/6/9 根是白的（255），其余是暗灰（85）；
 * - 刻度上方 4 个字：无 / 弱 / 中 / 强，分别坐在这 4 根白刻度正中，12sp、灰 #8A8A8A，中线离卡顶 37dp；
 * - 一根 0.7dp 宽、23dp 高的橙色竖线（#F0883E）压在当前值上，整条比刻度上下各探出一截；
 * - 当前档位那个字另外用 16sp 纯白浮在这根橙线正中——所以「中」会出现两次：
 *   灰的那个钉在刻度上不动，白的那个跟着线走（截图里白「中」就偏在灰「中」左边一点）。
 */
class SoftGlowBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    /** 0..100，和 OPPO 一样是连续的，不是四档跳。 */
    var value: Int = 0
        set(v) {
            val nv = v.coerceIn(0, 100)
            if (nv == field) return
            field = nv
            invalidate()
        }

    var onChanged: ((Int) -> Unit)? = null
    var onSettled: ((Int) -> Unit)? = null

    private val levels: Array<String> =
        resources.getStringArray(R.array.camera_soft_glow_levels)

    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.surface_sunken)
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = sp(12f)
        color = ContextCompat.getColor(context, R.color.text_secondary)
    }
    private val nowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = sp(16f)
        color = ContextCompat.getColor(context, R.color.text_primary)
    }
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.brand)
    }

    private val card = RectF()
    private var trackLeft = 0f
    private var trackRight = 0f

    private val tickCount = 10
    private val anchorEvery = 3           // 第 0/3/6/9 根是档位刻度
    private val tickW = dp(1.7f)
    private val tickTop = dp(58f)
    private val tickBottom = dp(70f)
    private val labelCenterY = dp(37f)          // 字的竖直中线离卡顶 37dp
    private val labelBase = { labelCenterY + labelPaint.textSize * 0.36f }
    private val nowBase = { labelCenterY + nowPaint.textSize * 0.36f }
    private val markW = dp(0.7f)
    private val markTop = dp(53f)
    private val markBottom = dp(75.3f)
    private val trackSpan = dp(17.33f) * (tickCount - 1)

    /** 当前值落在哪一档（0..3），四个档位名字等分整条。 */
    private fun levelOf(v: Int): Int = ((v.coerceIn(0, 100) / 100f) * anchorEvery).roundToInt()

    private fun valueToDpLevelIndex(v: Int): Float =
        v.coerceIn(0, 100) / 100f * (tickCount - 1)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        card.set(0f, 0f, w.toFloat(), h.toFloat())
        // 刻度那一排在卡里横向居中
        trackLeft = (w - trackSpan) / 2f
        trackRight = trackLeft + trackSpan
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = dp(30f)
        canvas.drawRoundRect(card, r, r, cardPaint)

        for (i in 0 until tickCount) {
            val x = trackLeft + trackSpan * i / (tickCount - 1)
            val anchor = i % anchorEvery == 0
            tickPaint.color = if (anchor) {
                ContextCompat.getColor(context, R.color.text_primary)
            } else {
                ContextCompat.getColor(context, R.color.divider_strong)
            }
            tickPaint.strokeWidth = tickW
            canvas.drawLine(x, tickTop, x, tickBottom, tickPaint)
        }

        // 四个档位名字：钉在刻度上，不动
        for (i in levels.indices) {
            val x = trackLeft + trackSpan * (i * anchorEvery) / (tickCount - 1)
            canvas.drawText(levels[i], x, labelBase(), labelPaint)
        }

        // 橙色竖线 + 跟着它走的白色当前档位名
        val vx = trackLeft + trackSpan * (valueToDpLevelIndex(value) / (tickCount - 1))
        markPaint.strokeWidth = markW
        canvas.drawLine(vx, markTop, vx, markBottom, markPaint)
        canvas.drawText(levels[levelOf(value)], vx, nowBase(), nowPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                update(event.x)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                update(event.x)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                update(event.x)
                onSettled?.invoke(value)
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun update(x: Float) {
        val f = ((x - trackLeft) / trackSpan).coerceIn(0f, 1f)
        val v = (f * 100f).roundToInt()
        if (v == value) return
        value = v
        onChanged?.invoke(value)
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density

    private fun sp(v: Float): Float = v * resources.displayMetrics.scaledDensity
}
