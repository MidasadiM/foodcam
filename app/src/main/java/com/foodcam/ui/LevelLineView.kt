package com.foodcam.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.foodcam.R
import kotlin.math.abs

/**
 * 水平参考线：只管一个自由度——手机左右歪没歪。
 *
 * 俯仰（该放平还是抬到 45°）由 levelBadge 的读数和 CompositionOverlay 的引导框负责，
 * 这条线不掺和那件事。俯拍食物最常见的失误不是角度不到位，而是桌子明明该是平的，
 * 画面里却斜了两三度——那种歪靠眼睛看不出来，只能靠这个。
 *
 * 这个 View 的矩形就是取景框本身（layoutPreviewBox 会把它铺成画面那一块，和预览层同源），
 * 所以线只要放在自己正中，就正好落在成片中心，不用再算一遍比例。
 *
 * 歪着的时候是半透明白色长线，摆正（±1.5° 内）就变短、变亮、转成品牌橙，
 * 形成"咔一下对上了"的反馈。
 *
 * 姿态数据来自 CameraActivity 的旋转传感器（同 levelListener），这里只负责画。
 */
class LevelLineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    /** 左右歪了几度，0 = 摆正。正负方向跟设备绕机身长轴的旋转一致。 */
    var roll: Float = 0f
        set(value) {
            if (abs(field - value) < 0.05f) return
            field = value
            invalidate()
        }

    /**
     * 界面整体转的角度（竖屏 0、横屏 90 / 270），由 CameraActivity.setUiRotation 传进来。
     *
     * 窗口锁竖屏、不重排，所以这个 View 的坐标永远是竖屏骨架那套：它的 x 是手机的短边。
     * 手机横过来以后，人的"左右"变成了屏幕的上下——线还画在 x 上，就是用户看到的"竖着"。
     * 跟其他控件一样整块转 [uiRotation] 就对了：转完这条线才和真实的地平线平行。
     */
    var uiRotation: Float = 0f
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val onColor = ContextCompat.getColor(context, R.color.brand)
    private val offColor = 0x99F5F0E6.toInt()

    /** 差这么点就算对上了：再严就永远对不上，再松就看不出歪。 */
    private val hitDeg = 1.5f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (visibility != VISIBLE) return

        val cx = w / 2f
        val cy = h / 2f

        val hit = abs(roll) <= hitDeg
        // 摆正后线缩短，长度差本身就是"对上了"的信号。
        // 这里给的是半个长度（画的时候往两边各伸一半），总长 = 取景框宽 × 0.44 / 0.62。
        // 横屏时线是沿着屏幕的上下方向躺下的，那个方向的长度是 h，所以按 h 算，
        // 否则横过来一条线会按窄的那边量，短得只剩个点。
        val quarter = uiRotation == 90f || uiRotation == 270f
        val span = if (quarter) h else w
        val half = span * if (hit) 0.22f else 0.31f

        paint.color = if (hit) onColor else offColor
        paint.strokeWidth = dp(if (hit) 2.2f else 1.5f)

        canvas.save()
        // 先跟界面一起躺下（横屏时人的"左右"是屏幕的上下），
        // 再让画面跟着手机的滚动反向转回来，才看得出真实世界的水平在哪
        canvas.rotate(uiRotation, cx, cy)
        canvas.rotate(-roll, cx, cy)
        canvas.drawLine(cx - half, cy, cx + half, cy, paint)
        canvas.restore()
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}