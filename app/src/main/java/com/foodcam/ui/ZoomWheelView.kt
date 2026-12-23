package com.foodcam.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import com.foodcam.R
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * OPPO 那颗焦段轮盘（弧形变焦盘）。
 *
 * 几何全按参考截图（1080×2376 @3x）逐像素量的，不是估的：
 * - 圆心压在视图底边，外缘 200dp（600px）；
 * - 刻度环 182～192dp（546～576px），节点长刻度一直打到 175dp（524px）；
 * - 倍率标签环 164dp（492px），mm 副标 152dp；
 * - 角度是倍率的对数：θ = 27.6° × ln(v / 当前倍率)。也就是每翻一倍走 19.1°，
 *   当前倍率永远贴在正上方那颗橙色指针下面，整条刻度跟着倍率一起转；
 * - 细刻度每 0.1x 一格，所以角间距随倍率变大而变密（20x 那一侧挤成一片就是这原因）。
 *
 * 交互照 GSMArena 对 Find X2 Pro 的描述：拖轮盘是 0.1x 步进的连续变焦、松手不吸附，
 * 要跳档是点刻度上的节点（"you get a zoom wheel that offers 0.1x steps...
 * tap on the dots for direct access to the respective magnifications"）。
 */
class ZoomWheelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : View(context, attrs, defStyle) {

    /** 当前倍率（"看起来几倍"，已含镜头本身的等效焦距）。 */
    var zoom: Float = 1f
        set(value) {
            val next = value.coerceAtLeast(0.01f)
            if (abs(next - field) > 0.0001f) {
                field = next
                invalidate()
            }
        }

    var minZoom: Float = 1f
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var maxZoom: Float = 8f
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** 要画的档位节点：0.6 / 1 / 2 / 2.7 / 6 / 10 / 20 里这台设备真能到的那几档。 */
    var nodes: List<Float> = emptyList()
        set(value) {
            field = value
            invalidate()
        }

    /** 物理镜头所在的节点：键是倍率，值是这颗镜头的真实焦距（mm），画在标签下面。 */
    var nodeMm: Map<Float, Int> = emptyMap()
        set(value) {
            field = value
            invalidate()
        }

    /** 拖动/松手：(倍率, 是否松手)。松手那一刻 settled=true。 */
    var onZoomStep: ((Float, Boolean) -> Unit)? = null

    /** 点了某个档位节点。 */
    var onNodeTap: ((Float) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val scaled = resources.displayMetrics.scaledDensity

    /**
     * 轮盘底下那块深色托盘。参考图实测：弧内亮度 36、弧外（同一张照片）75，
     * 推回纯黑的不透明度 = 1 - 36/75 ≈ 0.52。没有它，刻度就直接糊在画面上，脏。
     * 颜色走 @color/scrim_soft（暖黑半透明），压在食物上不发灰。
     */
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.scrim_soft)
    }

    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val mmPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }

    // 细刻度在参考图上只有底盘亮度的 1.4 倍（68 vs 36）→ 白 15%，细、短。
    // 现在统一成暖白 20%（0x33F5F0E6）：和机身同一支刻刀，冷白在这里扎眼。
    private val colorTick = 0x33F5F0E6
    private val colorNode = ContextCompat.getColor(context, R.color.text_primary)
    private val colorLabel = ContextCompat.getColor(context, R.color.text_primary)
    private val colorMm = ContextCompat.getColor(context, R.color.text_secondary)

    /** 当前倍率那枚针：焦糖（@color/brand），不再是 OPPO 截图里取的 #F08736。 */
    private val colorNow = ContextCompat.getColor(context, R.color.brand)

    private val rOuter = dp(CameraMetrics.WHEEL_R_OUTER_DP)
    private val rMinor = dp(CameraMetrics.WHEEL_R_MINOR_DP)
    private val rMajor = dp(CameraMetrics.WHEEL_R_MAJOR_DP)
    private val rLabel = dp(CameraMetrics.WHEEL_R_LABEL_DP)
    private val rMm = dp(CameraMetrics.WHEEL_R_MM_DP)

    /**
     * 底部要裁掉多少 px（视图会伸到画幅以外，压到快门那一排，画的时候必须裁掉）。
     * 参考图上圆心在画幅底下 119dp，弧只在画幅内露出 73dp 高。
     */
    var clipBottomPx: Float = 0f
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /**
     * 文字要不要跟着自己转正：0 = 不转，90 / 270 = 手机横过来时把字拧回来。
     *
     * 弧、刻度、托盘一律**不跟着转**——横屏时整块盘随手机侧过去（竖屏是弧口朝下，
     * 横屏看过去就是弧口朝右），只有字留在原来的位置、自己转正，横着也念得出来。
     * 和 RotatingLabel.glyphRotation 是同一套思路。
     */
    var glyphRotation: Float = 0f
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    /** 拖动时手指的上一帧角度；null 表示这一帧不在能算角度的位置。 */
    private var lastAngle: Float? = null
    private var downX = 0f
    private var downY = 0f
    private var dragged = false
    private var pendingNode: Float? = null

    private fun dp(v: Float) = v * density

    /** 倍率 → 相对正上方的角度（度，右正左负）。 */
    private fun angleOf(v: Float): Float = (CameraMetrics.WHEEL_DEG_PER_LN * ln(v / zoom))

    private fun pointX(r: Float, deg: Float) = width / 2f + r * sin(deg * DEG)
    private fun pointY(r: Float, deg: Float) = height.toFloat() - r * cos(deg * DEG)

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        if (cx <= 0f) return
        val cy = height.toFloat()

        val cut = if (clipBottomPx > 0f) height - clipBottomPx else height.toFloat()
        canvas.save()
        canvas.clipRect(0f, 0f, width.toFloat(), cut)

        // 先铺深色托盘：参考图上它是从圆心长出来的整块半圆，边界就是刻度外缘
        canvas.drawCircle(cx, cy, rOuter, scrimPaint)

        // 0.1x 一格，只画视野内那一段（视野 = 当前倍率 ±62°）
        val lo = zoom * exp(-SWEEP / CameraMetrics.WHEEL_DEG_PER_LN)
        val hi = zoom * exp(SWEEP / CameraMetrics.WHEEL_DEG_PER_LN)
        var i = (lo * 10f).toInt().coerceAtLeast(1)
        val end = (hi * 10f).toInt() + 1
        while (i <= end) {
            val v = i / 10f
            val deg = angleOf(v)
            if (abs(deg) <= SWEEP) {
                val node = nodes.any { abs(it - v) < 0.005f }
                tickPaint.color = if (node) colorNode else colorTick
                tickPaint.strokeWidth = if (node) dp(1.8f) else dp(0.8f)
                val inner = if (node) rMajor else rMinor
                canvas.drawLine(
                    pointX(rOuter, deg), pointY(rOuter, deg),
                    pointX(inner, deg), pointY(inner, deg),
                    tickPaint
                )
            }
            i++
        }

        // 顶部那枚焦糖指针：钉死在 0°，刻度从它底下转过去（2dp，比刻度的 0.8dp 重一档）
        tickPaint.color = colorNow
        tickPaint.strokeWidth = dp(2f)
        canvas.drawLine(cx, cy - rOuter, cx, cy - dp(176f), tickPaint)

        // 档位标签。当前倍率永远在 0° 处，用橙字把「现在是几倍」写在指针下面，
        // 和它离得太近的节点就不再重复画字（参考图里 2.7x 和旁边的 2 就是这么错开的）。
        // 字号按截图实测：数字字高 26px @3x → 约 12sp，当前值和节点一样大，只是橙色。
        labelPaint.textSize = scaled * 12f
        mmPaint.textSize = scaled * 9f

        // 竖屏：字是顺着弧躺的，数字在 164dp 环上、mm 在 151dp 环上，两环错开就是两行。
        // 横屏：字转正之后是**顺着半径**铺开的，两环那 13dp 的差根本不够一行字（实测
        // 「194 mm」会直接压到「2.7x」上），所以 mm 不再走下面那环，改成贴着数字右边、
        // 同一个基线上排——数字位置一点不动，mm 往右让出去。
        val upright = glyphRotation != 0f
        val mmR = if (upright) rLabel else rMm
        // 字转正后一行要装下「2.7x 194 mm」那么长，8°（≈65px）的档位间距必然互压，
        // 所以横屏把「离当前档太近就不画」的阈值放宽（原本 5° 只够避让光秃秃的数字）。
        val nearTop = if (upright) NEAR_TOP_UPRIGHT else NEAR_TOP

        for (n in nodes) {
            val deg = angleOf(n)
            if (abs(deg) > SWEEP) continue
            if (abs(deg) > nearTop) {
                val num = labelText(n, current = false)
                labelPaint.color = colorLabel
                drawText(canvas, num, rLabel, deg, labelPaint)
                nodeMm[n]?.let {
                    val mm = "$it mm"
                    mmPaint.color = colorMm
                    drawText(canvas, mm, mmR, deg, mmPaint, inlineDx(num, mm, upright))
                }
            }
        }

        val cur = labelText(zoom, current = true)
        val curMm = "${(zoom * mmPerZoom).roundToInt()} mm"
        labelPaint.color = colorNow
        drawText(canvas, cur, rLabel, 0f, labelPaint)
        mmPaint.color = colorMm
        drawText(canvas, curMm, mmR, 0f, mmPaint, inlineDx(cur, curMm, upright))

        canvas.restore()
    }

    /** 1× 对应多少 mm：由外部按本机主摄的等效焦距给进来（默认 26mm）。 */
    var mmPerZoom: Float = 26f
        set(value) {
            field = value
            invalidate()
        }

    /** 「0.6」「2」「2.7x」：只有当前值带 x，和参考图一致。 */
    private fun labelText(v: Float, current: Boolean): String {
        val num = if (abs(v - v.roundToInt()) < 0.01f) {
            v.roundToInt().toString()
        } else {
            String.format("%.1f", v)
        }
        return if (current) "${num}x" else num
    }

    /**
     * 把一行字画在 (r, deg) 对应的弧点上，字自己的竖直中心压在这个点上。
     *
     * @param dx 沿「字的自左向右」错开多少 px。竖屏传 0，位置和以前一模一样；
     *           横屏让 mm 贴着数字右边排（同一条基线），数字本身不动。
     */
    private fun drawText(
        canvas: Canvas,
        text: String,
        r: Float,
        deg: Float,
        paint: Paint,
        dx: Float = 0f
    ) {
        val x = pointX(r, deg)
        val y = pointY(r, deg)
        val fm = paint.fontMetrics
        // 字是顺着弧躺的：参考图里 0.6 逆时针斜 42°、20 顺时针斜 55°，正好等于它自己的角度
        // 再叠一层 glyphRotation：手机横过来时把字拧回来，锚点不动、位置不变
        canvas.save()
        canvas.rotate(deg + glyphRotation, x, y)
        canvas.drawText(text, x + dx, y - (fm.ascent + fm.descent) / 2f, paint)
        canvas.restore()
    }

    /**
     * 横屏时 mm 要往右让多少：数字半宽 + 中间留白 + mm 半宽。
     * 竖屏返回 0（mm 走下面那一环，不吃这个偏移）。
     */
    private fun inlineDx(number: String, mm: String, upright: Boolean): Float {
        if (!upright) return 0f
        return labelPaint.measureText(number) / 2f + dp(MM_GAP_DP) + mmPaint.measureText(mm) / 2f
    }

    /** 手指位置 → 弧上的角度；落在圆心水平线以下算不出角度，返回 null。 */
    private fun angleAt(x: Float, y: Float): Float? {
        val dx = x - width / 2f
        val dy = height - y
        if (dy < dp(24f)) return null
        val deg = (atan2(dx, dy) / DEG)
        return deg.coerceIn(-72f, 72f)
    }

    private fun nodeAt(x: Float, y: Float): Float? {
        var best: Float? = null
        var bestD = dp(26f)
        for (n in nodes) {
            val deg = angleOf(n)
            if (abs(deg) > SWEEP) continue
            val d = hypot(x - pointX(rLabel, deg), y - pointY(rLabel, deg))
            if (d < bestD) {
                bestD = d
                best = n
            }
        }
        return best
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                dragged = false
                pendingNode = nodeAt(event.x, event.y)
                lastAngle = angleAt(event.x, event.y)
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!dragged && hypot(event.x - downX, event.y - downY) > slop) {
                    dragged = true
                    pendingNode = null
                }
                if (dragged) {
                    val now = angleAt(event.x, event.y)
                    val prev = lastAngle
                    if (now != null && prev != null) {
                        val delta = now - prev
                        if (abs(delta) > 0.01f) {
                            // 和胶囊那条拖动保持同一方向：手指往左 → 盘逆时针跟手 → 倍率变大
                            val next = (zoom * exp(-delta / CameraMetrics.WHEEL_DEG_PER_LN))
                                .coerceIn(minZoom, maxZoom)
                            zoom = next
                            onZoomStep?.invoke(next, false)
                        }
                    }
                    lastAngle = now
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (!dragged) pendingNode?.let { onNodeTap?.invoke(it) }
                lastAngle = null
                pendingNode = null
                onZoomStep?.invoke(zoom, true)
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                lastAngle = null
                pendingNode = null
                onZoomStep?.invoke(zoom, true)
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private companion object {
        /** 每 ln 单位的度数：19.1°/倍频，即 27.6°/ln（由截图节点角度拟合）。 */
        val DEG = (Math.PI / 180.0).toFloat()

        /** 弧可见范围 ±58°（截图上刻度环左右两端量到的张角）。数值在 [CameraMetrics]。 */
        const val SWEEP = CameraMetrics.WHEEL_SWEEP

        /** 离 0° 多近就不画节点标签，免得和橙色当前值叠字。 */
        const val NEAR_TOP = 5f

        /** 横屏（字转正）时的同一阈值：一行要装「2.7x 194 mm」，5° 太近，放宽到 12°。 */
        const val NEAR_TOP_UPRIGHT = 12f

        /** 横屏时数字与 mm 之间的留白。 */
        const val MM_GAP_DP = 3f
    }
}
