package com.foodcam.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.foodcam.R
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 拍摄角度引导图：一张俯视/平视的侧视示意图，机身角度跟着手上的实测角度转。
 *
 * 画的东西就四样，全在一张侧视图里：
 *  1. 一条桌面线；
 *  2. 盘子（被拍的主体）；
 *  3. 一支手机，带镜头点，镜头永远对着盘子，机身跟着实测角度转；
 *  4. 一个从桌面量到视线的角度弧——这就是读数在说的那个角。
 *
 * 另外，如果这一档有建议角度，会再画一根淡黄虚线指向那个角度：实线是你现在在哪，虚线是让你转到哪。
 * 到位（差 ≤5°）时机身、镜头、视线、弧全变品牌黄。
 */
class TiltGuide @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    /** 当前实测俯角：0 = 手机放平俯拍（镜头垂直朝下），90 = 机身立起来平视。 */
    var tilt: Double = 0.0
        set(value) {
            val v = value.coerceIn(0.0, 90.0)
            if (abs(field - v) < 0.4) return
            field = v
            invalidate()
        }

    /** 这一档建议的角度；-1 = 不挑角度。 */
    var targetTilt: Int = -1
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.guide_card)
    }

    private val groundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = ContextCompat.getColor(context, R.color.guide_ground)
    }

    private val sightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        strokeCap = Paint.Cap.ROUND
    }

    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }

    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.2f)
        color = ContextCompat.getColor(context, R.color.brand)
        alpha = 110
    }

    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val screenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val platePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.guide_plate)
    }
    private val foodPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.guide_food)
    }
    private val lensPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val accent = ContextCompat.getColor(context, R.color.brand)
    private val muted = ColorUtils.setAlphaComponent(
        ContextCompat.getColor(context, R.color.text_primary), 0xC7
    )
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = muted
        textAlign = Paint.Align.CENTER
        textSize = resources.getDimension(R.dimen.guide_text)
        typeface = android.graphics.Typeface.MONOSPACE
    }

    private val oval = RectF()
    private val body = RectF()
    private val cardPath = Path()
    private val ghostPath = Path()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val radius = resources.getDimension(R.dimen.guide_radius)
        // 所有笔触都裁在卡片里：之前机身转出卡片边界，截图上像多出一根棍子
        canvas.save()
        cardPath.reset()
        cardPath.addRoundRect(0f, 0f, w, h, radius, radius, Path.Direction.CW)
        canvas.clipPath(cardPath)
        canvas.drawRoundRect(0f, 0f, w, h, radius, radius, cardPaint)

        val hit = targetTilt >= 0 && abs(tilt - targetTilt.toDouble()) <= 5.0
        val line = if (hit) accent else muted

        // 桌面
        val groundY = h - dp(12f)
        canvas.drawLine(dp(8f), groundY, w - dp(8f), groundY, groundPaint)

        val cx = w * 0.5f
        val rx = w * 0.13f
        val ry = dp(4f)
        val cy = groundY - ry

        // 几何上用的是"视线离桌面多高"（仰角）= 90° − 俯角读数：
        // 放平俯拍（读数 0°）→ 镜头正在盘子正上方；立起来平视（读数 90°）→ 镜头退到左侧。
        // 平视那端压到 16° 起步，机身才不出卡片。
        val elev = (90.0 - tilt).coerceIn(16.0, 90.0)
        val a = Math.toRadians(elev)
        val dist = dp(32f)
        val lx = cx - (cos(a) * dist).toFloat()
        val ly = cy - (sin(a) * dist).toFloat()

        // 这一档建议的角度，用一根淡黄虚线标出来：实线是"你现在在哪"，虚线是"让你转到哪"
        if (targetTilt >= 0) {
            val td = Math.toRadians((90 - targetTilt).coerceIn(16, 90).toDouble())
            val r2 = dist * 1.06f
            ghostPath.reset()
            ghostPath.moveTo(cx, cy)
            ghostPath.lineTo(
                cx - (cos(td) * r2).toFloat(),
                cy - (sin(td) * r2).toFloat()
            )
            ghostPaint.pathEffect = DashPathEffect(floatArrayOf(dp(2.4f), dp(2.4f)), 0f)
            canvas.drawPath(ghostPath, ghostPaint)
        }

        // 角度弧：从桌面（左边）量到视线，一眼看出这是"跟桌面的夹角"
        val arcR = dp(17f)
        arcPaint.color = line
        arcPaint.alpha = 110
        oval.set(cx - arcR, cy - arcR, cx + arcR, cy + arcR)
        canvas.drawArc(oval, 180f, elev.toFloat(), false, arcPaint)

        // 视线：从镜头直指盘子
        sightPaint.color = line
        sightPaint.alpha = 185
        canvas.drawLine(lx, ly, cx, cy, sightPaint)

        // 盘子：扁椭圆 + 内圈食物，画在视线上面，线就不会穿盘而过
        oval.set(cx - rx, cy - ry, cx + rx, cy + ry)
        canvas.drawOval(oval, platePaint)
        oval.set(cx - rx * 0.58f, cy - ry * 0.58f, cx + rx * 0.58f, cy + ry * 0.58f)
        canvas.drawOval(oval, foodPaint)

        // 机身：长边垂直于视线（侧视看到的正是机身厚度），镜头在靠盘子那一头
        val back = dp(5.5f)
        val bcx = lx - (cos(a) * back).toFloat()
        val bcy = ly - (sin(a) * back).toFloat()
        val len = dp(15f)
        val thick = dp(8f)
        canvas.save()
        canvas.rotate((elev + 90.0).toFloat(), bcx, bcy)
        body.set(bcx - len / 2f, bcy - thick / 2f, bcx + len / 2f, bcy + thick / 2f)
        bodyPaint.color = ContextCompat.getColor(context, R.color.guide_body)
        canvas.drawRoundRect(body, dp(2.6f), dp(2.6f), bodyPaint)
        // 屏幕面：朝外那一条亮边，机身才有正反，不像一块无方向的灰砖
        body.set(
            bcx - len / 2f + dp(2.4f),
            bcy - thick / 2f + dp(1.2f),
            bcx + len / 2f - dp(2.4f),
            bcy - thick / 2f + dp(2.8f)
        )
        screenPaint.color = ContextCompat.getColor(context, R.color.guide_screen)
        canvas.drawRoundRect(body, dp(0.8f), dp(0.8f), screenPaint)
        canvas.restore()

        lensPaint.color = line
        canvas.drawCircle(lx, ly, dp(2.1f), lensPaint)

        // 顶部直接写出「当前 → 目标」读数：不再只靠实线/虚线猜含义
        val current = tilt.roundToInt()
        val readout = if (targetTilt >= 0) "$current° → $targetTilt°" else "$current°"
        labelPaint.color = line
        canvas.drawText(readout, w / 2f, dp(15f), labelPaint)

        canvas.restore()
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}