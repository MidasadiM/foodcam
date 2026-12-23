package com.foodcam.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import com.foodcam.R
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 二维调色板（OPPO LUMO 调色盘 / iPhone 摄影风格那颗触控板同款）。
 *
 * 一块方形的点阵板，横轴调饱和度（左淡右浓）、纵轴调影调（上提暗部、下压暗），
 * 板子里那颗点就是当前值，中心 = 滤镜本色、一点没动。
 *
 * 关键：板子是**跟着当前滤镜变色**的——暖调滤镜的板是暖的、冷调的是冷的、
 * 低饱和的滤镜板子就接近灰。配色由外面把滤镜的暖度/色调/饱和传进来算，
 * 这里不写死任何颜色。
 *
 * 坐标约定：valueX ∈ [-1, 1] 右为正（加饱和），valueY ∈ [-1, 1] 上为正（提影调）。
 */
class TonePadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    /** 拖动过程中持续回调，用于实时改预览。 */
    var onChanged: ((x: Float, y: Float) -> Unit)? = null

    /** 手指抬起，用于补最后一帧 + 触感。 */
    var onSettled: (() -> Unit)? = null

    private var valueX = 0f
    private var valueY = 0f

    /** 板子配色，由 [setStyle] 按当前滤镜算出来。 */
    private var plateShader: Shader? = null
    /** 板身中段的实色，标记方块中间那块要透出它的颜色。 */
    private var plateColor = 0xFF221A14.toInt()
    private var dotColor = 0x33F5F0E6
    private var axisDotColor = 0x77F5F0E6

    private val density = resources.displayMetrics.density
    // 尺寸照 OPPO 那张截图逐像素量：板 288px 见方（96dp @3x），点距 24px（8dp），
    // 首末点离板边 26px（≈9dp），普通点 10px（3.3dp）、轴上点 12px（4dp），
    // 那颗白框方块 18px（6dp）。
    private val padRadius = 9f * density
    private val dotSize = 3.3f * density
    private val axisDotSize = 4f * density
    private val markerRadius = 3f * density
    private val markerHalo = 5f * density

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val marker = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val markerRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
        color = ContextCompat.getColor(context, R.color.text_primary)
    }
    /** 正中间那颗原点的细环。 */
    private val originRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
        color = 0x66F5F0E6
    }
    private val card = RectF()
    private var cardW = 0f
    private var cardH = 0f

    private var latticeLeft = 0f
    private var latticeTop = 0f
    private var latticeWidth = 0f
    private var latticeHeight = 0f
    private var spacingX = 0f
    private var spacingY = 0f

    /** 和 [setStyle] 同步记一份，尺寸变化时按同样的滤镜把它重算一遍。 */
    private var lastWarmth = 0f
    private var lastTint = 0f
    private var lastSat = 1f

    init {
        // 没有滤镜信息时给一块中性板，避免首帧画成纯白
        setStyle(warmth = 0f, tint = 0f, saturation = 1f)
    }

    /**
     * 按当前滤镜重算板子的配色。
     * [warmth] -1 冷 … 1 暖，[tint] 正走品红 / 负走绿，[saturation] 1 = 原样（越低板子越灰）。
     */
    fun setStyle(warmth: Float, tint: Float, saturation: Float) {
        lastWarmth = warmth
        lastTint = tint
        lastSat = saturation

        // 暖度决定色相：冷端走蓝（210°），暖端走琥珀（34°）
        val cool = 210f
        val warm = 34f
        val baseHue = cool + (warm - cool) * ((warmth.coerceIn(-1f, 1f) + 1f) / 2f)
        val hue = when {
            tint > 0.02f -> mixHue(baseHue, 318f, min(tint, 1f) * 0.55f)
            tint < -0.02f -> mixHue(baseHue, 120f, min(-tint, 1f) * 0.55f)
            else -> baseHue
        }
        // 滤镜本身越素，板子越接近灰
        val chroma = ((saturation - 0.9f) / 0.6f).coerceIn(0f, 1f)
        // 板身颜色照 OPPO 那张量出来的值定：顶部 RGB(80,76,70) → 底部 (19,17,16)，
        // 也就是很淡的一点色偏 + 上浅下深，别把滤镜的色相放太满，不然 标准 这一档会泛绿。
        val plateSat = 0.10f + 0.28f * chroma
        val deep = Color.HSVToColor(floatArrayOf(hue, plateSat, 0.075f))
        val shallow = Color.HSVToColor(floatArrayOf(hue, plateSat, 0.315f))
        // 上浅下深：OPPO 那块板子越往下越沉，和「往下压暗部」的语义也顺
        plateShader = LinearGradient(
            0f, 0f, 0f, cardH.coerceAtLeast(1f),
            shallow, deep, Shader.TileMode.CLAMP
        )
        plateColor = Color.HSVToColor(floatArrayOf(hue, plateSat, 0.18f))
        dotColor = withAlpha(Color.HSVToColor(floatArrayOf(hue, plateSat * 0.7f, 0.42f)), 0x66)
        axisDotColor = withAlpha(Color.HSVToColor(floatArrayOf(hue, plateSat * 0.8f, 0.52f)), 0xB0)
        invalidate()
    }

    fun setValue(x: Float, y: Float) {
        valueX = x.coerceIn(-1f, 1f)
        valueY = y.coerceIn(-1f, 1f)
        invalidate()
    }

    fun valueX(): Float = valueX

    fun valueY(): Float = valueY

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cardW = w.toFloat()
        cardH = h.toFloat()
        layoutLattice(w.toFloat(), h.toFloat())
        // 渐变按卡的宽高定义方向，尺寸一变就得重算
        setStyle(lastWarmth, lastTint, lastSat)
    }

    private fun layoutLattice(w: Float, h: Float) {
        // 点阵 9 列 × 11 行（和 OPPO 那颗一样）。OPPO 那块板子横竖间距本来就不等
        // （实测横 23px、竖 19px），所以这里两个方向各铺满、不去取 min 硬凑正方格，
        // 板和点阵一起居中。
        val availableW = w - 2 * padRadius
        val availableH = h - 2 * padRadius
        spacingX = availableW / (COLS - 1)
        spacingY = availableH / (ROWS - 1)
        latticeWidth = spacingX * (COLS - 1)
        latticeHeight = spacingY * (ROWS - 1)
        latticeLeft = (w - latticeWidth) / 2f
        latticeTop = (h - latticeHeight) / 2f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (latticeWidth <= 0f) layoutLattice(width.toFloat(), height.toFloat())

        card.set(0.5f, 0.5f, width - 0.5f, height - 0.5f)
        fill.shader = plateShader
        fill.color = Color.WHITE
        canvas.drawRoundRect(card, padRadius, padRadius, fill)
        fill.shader = null

        // 十字轴跟着当前值走（OPPO 是那排亮点在动，不是一颗点跑）：
        // 先把值对到最近格的列/行，整列整行点亮，交点摆那颗白框方块。
        val colIdx = ((valueX + 1f) / 2f * (COLS - 1)).roundToInt().coerceIn(0, COLS - 1)
        val rowIdx = ((1f - valueY) / 2f * (ROWS - 1)).roundToInt().coerceIn(0, ROWS - 1)
        for (row in 0 until ROWS) {
            for (col in 0 until COLS) {
                val cx = latticeLeft + col * spacingX
                val cy = latticeTop + row * spacingY
                val onAxis = col == colIdx || row == rowIdx
                fill.color = if (onAxis) axisDotColor else dotColor
                val half = (if (onAxis) axisDotSize else dotSize) / 2f
                canvas.drawRoundRect(
                    cx - half, cy - half, cx + half, cy + half,
                    half * 0.35f, half * 0.35f, fill
                )
            }
        }

        // 正中间那颗定位点：板子的原点（00 / 00），一直不动，和 OPPO 一样
        val originX = latticeLeft + (latticeWidth / 2f)
        val originY = latticeTop + (latticeHeight / 2f)
        fill.color = 0xFF221A14.toInt()
        canvas.drawCircle(originX, originY, 2.6f * density, fill)
        canvas.drawCircle(originX, originY, 2.6f * density, originRing)

        // 白框方块压在十字交点上
        val px = latticeLeft + colIdx * spacingX
        val py = latticeTop + rowIdx * spacingY
        marker.color = 0x660B0907
        canvas.drawCircle(px, py, markerHalo, marker)
        fill.color = plateColor
        canvas.drawRoundRect(
            px - markerRadius, py - markerRadius, px + markerRadius, py + markerRadius,
            1.2f * density, 1.2f * density, fill
        )
        canvas.drawRoundRect(
            px - markerRadius, py - markerRadius, px + markerRadius, py + markerRadius,
            1.2f * density, 1.2f * density, markerRing
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                moveTo(event.x, event.y)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                moveTo(event.x, event.y)
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                onSettled?.invoke()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun moveTo(x: Float, y: Float) {
        if (latticeWidth <= 0f) return
        val halfW = latticeWidth / 2f
        val halfH = latticeHeight / 2f
        val nx = ((x - (latticeLeft + halfW)) / halfW).coerceIn(-1f, 1f)
        val ny = (((latticeTop + halfH) - y) / halfH).coerceIn(-1f, 1f)
        // 手指原地抖两下不值得重画，也没必要回调
        if (abs(nx - valueX) < 0.004f && abs(ny - valueY) < 0.004f) return
        valueX = nx
        valueY = ny
        invalidate()
        onChanged?.invoke(valueX, valueY)
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    /** 色相在环上走最短的那一边。 */
    private fun mixHue(from: Float, to: Float, t: Float): Float {
        var delta = to - from
        if (delta > 180f) delta -= 360f
        if (delta < -180f) delta += 360f
        val h = from + delta * t.coerceIn(0f, 1f)
        return if (h < 0f) h + 360f else if (h >= 360f) h - 360f else h
    }

    private companion object {
        // OPPO 那块板子是 11 列 × 11 行（截图里逐点数出来的，不是 9×11）
        const val COLS = 11
        const val ROWS = 11
    }
}
