package com.foodcam

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RadialGradient
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.annotation.RequiresApi
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.min

/**
 * 调色的全部算法都在这里，纯 Bitmap 进出，不依赖 Context，方便单测和对拍。
 *
 * 处理链（顺序就是实现顺序，预览 shader 和成片 CPU 必须逐条一致）：
 *
 *   1. 色温   R/B 通道反向增益，正数偏暖
 *   2. 色调   G 通道增益，正数压绿往品红走。食物最怕偏绿：米饭发青、青菜发黄
 *   3. 对比   绕中灰 0.5 缩放
 *   4. 高光/阴影  在亮度域用 knee 曲线算曝光量，再乘回 RGB，色相不动
 *   5. 饱和   往亮度混合
 *   6. 暗角   径向渐变，边缘压暗
 *
 * 第 4 条是重点。食物照片最抢眼的是油光和酱汁反光，手机直出常把那块
 * 烧成死白，纹理没了就只剩"脏"。矩阵是线性的，做不出滚降，所以预览
 * 换成 AGSL（RuntimeShader，API 33+），成片走 CPU 逐像素，两边用同一套公式。
 *
 * knee 曲线的形状借自 PhotonCamera（Apache-2.0）的思路：用指数逼近拐点，
 * 平滑无断口。但那边是 Local Laplacian，要三层金字塔纹理，单 pass 的
 * CameraX 预览塞不进去，所以这里只取全局亮度那一层。
 */
object ColorPipeline {

    private const val LUMA_R = 0.2126f
    private const val LUMA_G = 0.7152f
    private const val LUMA_B = 0.0722f
    private const val INV255 = 1f / 255f

    /** 色温和 tint 的增益幅度。0.12 是眼睛能看出偏色、又不至于失真的位置。 */
    private const val WARM_GAIN = 0.12f
    private const val TINT_GAIN = 0.10f

    /**
     * 高光从 78% 亮度才开始压，阴影从 42% 往下提。
     *
     * 0.78 这个起点是实拍调出来的：白瓷盘、白米饭碗的受光面都在 0.82–0.90，
     * 起点放低了会把盘子一起压成灰，整张图看着发闷。食物真正烧掉的只有
     * 油光和酱汁那几块接近纯白的地方，从 0.78 起、宽度收窄到 0.20，
     * 盘子基本不动，亮点才收得住。
     */
    private const val HIGHLIGHT_KNEE = 0.78f
    private const val HIGHLIGHT_WIDTH = 0.20f
    private const val SHADOW_KNEE = 0.42f
    private const val SHADOW_WIDTH = 0.30f

    /** 亮度→曝光量 的查找表精度。1024 档够用，逐像素只做一次查表。 */
    private const val TONE_STEPS = 1024

    /** warmth/tint: -1..1；saturation/contrast: 1.0 = 不变；vignette: 0..1；highlights/shadows: -1..1 */
    data class Adjust(
        val warmth: Float,
        val saturation: Float,
        val contrast: Float,
        val vignette: Float,
        /** 正数压绿（品红），负数加绿 */
        val tint: Float = 0f,
        /** 负数压高光，0 不动 */
        val highlights: Float = 0f,
        /** 正数提暗部，0 不动 */
        val shadows: Float = 0f
    )

    /**
     * 按强度把目标参数往中性拉。
     * strength = 0 完全原图，1 完全目标。滑杆就是调这个。
     */
    fun blend(target: Adjust, strength: Float): Adjust {
        val t = strength.coerceIn(0f, 1f)
        return Adjust(
            warmth = target.warmth * t,
            saturation = 1f + (target.saturation - 1f) * t,
            contrast = 1f + (target.contrast - 1f) * t,
            vignette = target.vignette * t,
            tint = target.tint * t,
            highlights = target.highlights * t,
            shadows = target.shadows * t
        )
    }

    /**
     * 旧的 4x5 矩阵，只留给没有 RuntimeShader 的机器（API 31–32）兜底。
     * 它做不出高光压制，预览会比成片亮一点，这是硬件能力造成的不对称。
     *
     * 顺序必须跟 CPU / AGSL 一样：色温 → 对比 → 饱和。
     * 这里以前是饱和在前、对比在后，跟成片正好反着——饱和和对比不可交换，
     * 31–32 的机器上预览的浓淡和偏色都跟成片对不上。
     */
    fun matrixOf(adjust: Adjust): ColorMatrix {
        val result = ColorMatrix()
        val step = ColorMatrix()

        // 1. 色温 + 色调：三个通道各自增益
        val warm = adjust.warmth.coerceIn(-1f, 1f)
        val tint = adjust.tint.coerceIn(-1f, 1f)
        step.setScale(1f + warm * WARM_GAIN, 1f - tint * TINT_GAIN, 1f - warm * WARM_GAIN, 1f)
        result.postConcat(step)

        // 2. 对比度：绕中灰缩放。
        // ColorMatrix 没有 postTranslate，平移那一列要直接改数组：
        // 4x5 矩阵的第 5 列（下标 4 / 9 / 14 / 19）就是 RGB 的偏移量。
        val c = adjust.contrast.coerceIn(0.5f, 1.5f)
        val shift = (1f - c) * 127.5f
        step.setScale(c, c, c, 1f)
        val array = step.getArray()
        array[4] = shift
        array[9] = shift
        array[14] = shift
        step.set(array)
        result.postConcat(step)

        // 3. 饱和度：往亮度混合
        step.setSaturation(adjust.saturation.coerceIn(0f, 2f))
        result.postConcat(step)

        return result
    }

    // ---------- 预览（AGSL） ----------

    /**
     * AGSL 版：和下面的 CPU 实现逐行对应。改任何一边都要同步改另一边。
     * 用 float 不用 half：高光那段的指数对精度敏感。
     */
    private val SHADER_SRC = """
        uniform shader colorInput;
        uniform float uWarmth;
        uniform float uTint;
        uniform float uContrast;
        uniform float uSaturation;
        uniform float uHighlights;
        uniform float uShadows;

        const float LUM_R = 0.2126;
        const float LUM_G = 0.7152;
        const float LUM_B = 0.0722;
        const float H_KNEE = 0.78;
        const float H_WIDTH = 0.20;
        const float S_KNEE = 0.42;
        const float S_WIDTH = 0.30;

        float knee(float d, float w) {
            return w * (1.0 - exp(-max(d, 0.0) / w));
        }

        half4 main(float2 fragCoord) {
            half4 src = colorInput.eval(fragCoord);
            float3 c = float3(src.rgb);

            c.r *= 1.0 + uWarmth * 0.12;
            c.g *= 1.0 - uTint * 0.10;
            c.b *= 1.0 - uWarmth * 0.12;

            c = (c - 0.5) * uContrast + 0.5;
            c = clamp(c, 0.0, 1.0);

            float l = dot(c, float3(LUM_R, LUM_G, LUM_B));
            if (l > 0.0001) {
                float tone = uHighlights * knee(l - H_KNEE, H_WIDTH)
                           + uShadows * knee(S_KNEE - l, S_WIDTH);
                c *= (l + tone) / l;
            }
            c = clamp(c, 0.0, 1.0);

            float l2 = dot(c, float3(LUM_R, LUM_G, LUM_B));
            c = mix(float3(l2), c, uSaturation);
            c = clamp(c, 0.0, 1.0);

            return half4(c, src.a);
        }
    """.trimIndent()

    /** 只有 API 33+ 有 RuntimeShader。调用方负责判版本。 */
    @RequiresApi(33)
    fun previewEffect(adjust: Adjust): RenderEffect {
        val shader = RuntimeShader(SHADER_SRC)
        shader.setFloatUniform("uWarmth", adjust.warmth.coerceIn(-1f, 1f))
        shader.setFloatUniform("uTint", adjust.tint.coerceIn(-1f, 1f))
        shader.setFloatUniform("uContrast", adjust.contrast.coerceIn(0.5f, 1.5f))
        shader.setFloatUniform("uSaturation", adjust.saturation.coerceIn(0f, 2f))
        shader.setFloatUniform("uHighlights", adjust.highlights.coerceIn(-1f, 1f))
        shader.setFloatUniform("uShadows", adjust.shadows.coerceIn(-1f, 1f))
        return RenderEffect.createRuntimeShaderEffect(shader, "colorInput")
    }

    // ---------- 成片（CPU） ----------

    /**
     * 应用到新 Bitmap，原图不动。
     *
     * [into] 给一块大小正好一样的空位的话就画进去，不用再分配。
     * 调色页拖强度滑杆每帧都要一张 5MB 的图，不复用的话 GC 会一直抖。
     * 传进来的位图不能是 source 自己。
     */
    fun apply(source: Bitmap, adjust: Adjust, into: Bitmap? = null): Bitmap {
        val reuse = into != null && into !== source && !into.isRecycled &&
            into.width == source.width && into.height == source.height

        val out = if (reuse) {
            // 复用的位图里还留着上一帧，先清干净，免得半透明的地方叠着两次
            Canvas(into!!).drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            into
        } else {
            Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        }

        if (!isActive(adjust)) {
            Canvas(out).drawBitmap(source, 0f, 0f, null)
        } else {
            toneBitmap(source, out, adjust)
        }

        if (adjust.vignette > 0.005f) {
            drawVignette(Canvas(out), out.width, out.height, adjust.vignette)
        }
        return out
    }

    private fun isActive(adjust: Adjust): Boolean =
        adjust.warmth != 0f || adjust.tint != 0f ||
            adjust.saturation != 1f || adjust.contrast != 1f ||
            adjust.highlights != 0f || adjust.shadows != 0f

    /** knee：从拐点往外平滑逼近上限，没有断口。internal 是为了单测能直接验曲线。 */
    internal fun knee(distance: Float, width: Float): Float =
        width * (1f - exp(-maxOf(distance, 0f) / width))

    /** 给定亮度，这个滤镜要给它多少曝光（正数提亮，负数压暗）。 */
    internal fun toneAt(level: Float, adjust: Adjust): Float =
        adjust.highlights * knee(level - HIGHLIGHT_KNEE, HIGHLIGHT_WIDTH) +
            adjust.shadows * knee(SHADOW_KNEE - level, SHADOW_WIDTH)

    /**
     * 逐像素处理。按行分块，避免大图一次性铺开三份全图数组。
     * 公式顺序必须和上面的 SHADER_SRC 一模一样。
     *
     * 两个纯提速的处理，不改变结果：
     *   1. 亮度→增益 预计算成表。逐像素做除法太贵，表里存的就是 (level+tone)/level。
     *   2. 没有高光/阴影时走 ColorMatrix，整张图交给 Canvas 硬件加速。
     */
    private fun toneBitmap(source: Bitmap, out: Bitmap, adjust: Adjust) {
        val width = source.width
        val height = source.height

        // 没有非线性项就退回矩阵，快一个数量级
        if (adjust.highlights == 0f && adjust.shadows == 0f) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            paint.colorFilter = ColorMatrixColorFilter(matrixOf(adjust))
            Canvas(out).drawBitmap(source, 0f, 0f, paint)
            return
        }

        val redGain = 1f + adjust.warmth * WARM_GAIN
        val greenGain = 1f - adjust.tint * TINT_GAIN
        val blueGain = 1f - adjust.warmth * WARM_GAIN
        val contrast = adjust.contrast.coerceIn(0.5f, 1.5f)
        val saturation = adjust.saturation.coerceIn(0f, 2f)

        // level 很小时 tone 接近 0、增益接近 1，不会因为除数太小炸掉
        val gainLut = FloatArray(TONE_STEPS + 1) { i ->
            val level = i.toFloat() / TONE_STEPS
            if (level > 1e-4f) (level + toneAt(level, adjust)) / level else 1f
        }

        val chunk = min(height, 256)
        val buffer = IntArray(width * chunk)
        var y = 0
        while (y < height) {
            val rows = min(chunk, height - y)
            source.getPixels(buffer, 0, width, 0, y, width, rows)

            for (i in 0 until width * rows) {
                val pixel = buffer[i]
                val alpha = pixel and (0xFF shl 24)

                var r = ((pixel shr 16) and 0xFF) * INV255 * redGain
                var g = ((pixel shr 8) and 0xFF) * INV255 * greenGain
                var b = (pixel and 0xFF) * INV255 * blueGain

                r = (r - 0.5f) * contrast + 0.5f
                g = (g - 0.5f) * contrast + 0.5f
                b = (b - 0.5f) * contrast + 0.5f
                r = r.coerceIn(0f, 1f)
                g = g.coerceIn(0f, 1f)
                b = b.coerceIn(0f, 1f)

                val level = r * LUMA_R + g * LUMA_G + b * LUMA_B
                val gain = gainLut[(level * TONE_STEPS).toInt().coerceIn(0, TONE_STEPS)]
                r = (r * gain).coerceIn(0f, 1f)
                g = (g * gain).coerceIn(0f, 1f)
                b = (b * gain).coerceIn(0f, 1f)

                val level2 = r * LUMA_R + g * LUMA_G + b * LUMA_B
                r = level2 + (r - level2) * saturation
                g = level2 + (g - level2) * saturation
                b = level2 + (b - level2) * saturation

                buffer[i] = alpha or
                    (toByte(r) shl 16) or
                    (toByte(g) shl 8) or
                    toByte(b)
            }

            out.setPixels(buffer, 0, width, 0, y, width, rows)
            y += rows
        }
    }

    private fun toByte(value: Float): Int =
        (value * 255f + 0.5f).toInt().coerceIn(0, 255)

    private fun drawVignette(canvas: Canvas, width: Int, height: Int, strength: Float) {
        val alpha = (255f * strength.coerceIn(0f, 1f) * 0.8f).toInt().coerceIn(0, 255)
        val cx = width / 2f
        val cy = height / 2f
        val radius = hypot(width.toFloat(), height.toFloat()) * 0.55f

        val gradient = RadialGradient(
            cx,
            cy,
            radius,
            intArrayOf(
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                Color.argb(alpha, 0, 0, 0)
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = gradient
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    }
}
