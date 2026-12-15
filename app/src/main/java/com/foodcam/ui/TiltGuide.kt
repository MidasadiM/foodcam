package com.foodcam.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.foodcam.R
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * 拍摄角度引导图：一张侧视示意图，机身角度跟着手上的实测角度转。
 *
 * 以前是八张静态 webp（guide_*.webp），有几个毛病：
 *  - 视锥没罩住盘子，盘子落在两条锥线外面，看着像"镜头对着地板"；
 *  - 一条水平虚线从机身顶上穿过去，读不出"倾斜多少度"；
 *  - 机身是没有方向的灰板，看不出镜头在哪一侧；
 *  - 88dp 里塞四样东西，实际尺寸下糊成一块色；
 *  - 图是死的，旁边却有个实时在变的读数，两边对不上。
 *
 * 所以改成画出来的：地面线、盘子、一支带镜头的机身、一个从镜头张开、**始终罩住盘子**的视锥。
 * 机身绕着盘子转——盘子在圆心，镜头始终朝它，只有"从哪儿看"这个角度在变，
 * 正好就是俯角读数的物理含义（0° 正上方俯拍，90° 平视）。
 * 角度到了这档滤镜建议的位置，机身和视锥变品牌黄；没到就是灰白。
 */
class TiltGuide @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    /** 当前实测俯角：0 = 手机放平俯拍，90 = 机身立起来平视。 */
    var tilt: Double = 0.0
        set(value) {
            val v = value.coerceIn(0.0, 90.0)
            if (abs(field - v) < 0.5) return
            field = v
            invalidate()
        }

    /** 这一档建议的角度；-1 = 不挑角度（只显示当前朝向，全程灰白）。 */
    var targetTilt: Int = -1
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xF0141414.toInt()
    }

    private val groundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = 0x33FFFFFF
    }

    private val conePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val coneEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.2f)
    }

    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val bodyEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = 0x66000000
    }

    private val platePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFC4761F.toInt()
    }
    private val plateRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF8C4E12.toInt()
    }
    private val lensPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val accent = ContextCompat.getColor(context, R.color.brand)
    /** 没到位时的线色：偏白的灰，压在深色卡上还看得见（以前是 60% 灰，浅台面上直接消失）。 */
    private val muted = 0xB3D8D5CE.toInt()

    private val oval = RectF()
    private val body = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawRoundRect(0f, 0f, w, h, dp(14f), dp(14f), cardPaint)

        val hit = targetTilt >= 0 && abs(tilt - targetTilt.toDouble()) <= 5.0
        val line = if (hit) accent else muted

        val groundY = h - dp(13f)
        canvas.drawLine(dp(10f), groundY, w - dp(10f), groundY, groundPaint)

        // 盘子：桌面上那个主体，也是整张图的圆心
        val cx = w * 0.60f
        val cy = groundY - dp(2.6f)
        val rx = w * 0.17f
        val ry = dp(4.6f)
        oval.set(cx - rx, cy - ry, cx + rx, cy + ry)
        canvas.drawOval(oval, platePaint)
        oval.set(cx - rx * 0.62f, cy - ry * 0.62f, cx + rx * 0.62f, cy + ry * 0.62f)
        canvas.drawOval(oval, plateRimPaint)
        oval.set(cx - rx * 0.44f, cy - ry * 0.40f, cx + rx * 0.44f, cy + ry * 0.40f)
        canvas.drawOval(oval, platePaint)

        // 镜头在盘子斜上方：俯角 90° 时正在盘子正上方（俯拍），0° 时退到盘子左侧平视。
        // tilt 本身就是"镜头比盘子高多少度"，位置和视锥方向都用它，两者永远一致。
        val above = Math.toRadians(tilt)
        val dist = dp(34f)
        val lx = cx - (dist * cos(above)).toFloat()
        val ly = cy - (dist * sin(above)).toFloat()

        // 视锥：从镜头朝盘子张开，长度略过盘子，保证主体永远在锥里
        val spread = Math.toRadians(24.0)
        val reach = dist * 1.28f
        val x1 = lx + (reach * cos(above - spread)).toFloat()
        val y1 = ly + (reach * sin(above - spread)).toFloat()
        val x2 = lx + (reach * cos(above + spread)).toFloat()
        val y2 = ly + (reach * sin(above + spread)).toFloat()
        val path = android.graphics.Path().apply {
            moveTo(lx, ly)
            lineTo(x1, y1)
            lineTo(x2, y2)
            close()
        }
        conePaint.color = line
        conePaint.alpha = 40
        canvas.drawPath(path, conePaint)
        coneEdgePaint.color = line
        coneEdgePaint.alpha = 150
        canvas.drawLine(lx, ly, x1, y1, coneEdgePaint)
        canvas.drawLine(lx, ly, x2, y2, coneEdgePaint)

        // 机身：长边垂直于视锥中轴（侧视里看到的是机身厚度），退到镜头后面一点
        val back = dp(3.2f)
        val bx = lx - (back * cos(above)).toFloat()
        val by = ly - (back * sin(above)).toFloat()
        val len = dp(30f)
        val thick = dp(5f)
        canvas.save()
        canvas.rotate((Math.toDegrees(above) + 90.0).toFloat(), bx, by)
        body.set(bx - len / 2f, by - thick / 2f, bx + len / 2f, by + thick / 2f)
        bodyPaint.color = 0xFF5A5650.toInt()
        canvas.drawRoundRect(body, dp(2.4f), dp(2.4f), bodyPaint)
        canvas.drawRoundRect(body, dp(2.4f), dp(2.4f), bodyEdgePaint)
        // 屏幕那一面：偏亮的窄条，机身才有正反
        body.set(
            bx - len / 2f + dp(3f),
            by + thick / 2f - dp(1.8f),
            bx + len / 2f - dp(3f),
            by + thick / 2f - dp(0.4f)
        )
        bodyPaint.color = 0xFF8E8A82.toInt()
        canvas.drawRoundRect(body, dp(0.8f), dp(0.8f), bodyPaint)
        canvas.restore()

        lensPaint.color = line
        canvas.drawCircle(lx, ly, dp(1.6f), lensPaint)
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}