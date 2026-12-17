package com.foodcam

import android.graphics.Bitmap
import android.graphics.BlendMode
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
import kotlin.math.roundToInt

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

    /** 锐化上限：100% 对应 0.3，超过 0.3 容易把食物纹理变成噪点。 */
    const val SHARPEN_MAX = 0.3f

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

    /**
     * 纯黑不许被阴影提亮。
     *
     * 0.1.27 接入 shadows 时是从拐点一路算到亮度 0 的，纯黑处也被抬了 2.7%，
     * 结果整片黑底发灰、暗部没黑位（ColorPipelineTest.highlightCurveOnlyDarkens
     * 就是在这一条上红的）。这里给一个很窄的过渡段：亮度 0 处提亮量严格为 0，
     * 到 [SHADOW_FLOOR] 以上完全按原曲线提，中间用 smoothstep 平滑过去，
     * 不会在暗部出现一条折线。
     */
    private const val SHADOW_FLOOR = 0.06f

    /** 中性色保护：通道差低于 0.02 全保护，高于 0.08 不保护。 */
    private const val NEUTRAL_LOW = 0.02f
    private const val NEUTRAL_HIGH = 0.08f

    /** 亮度→曝光量 的查找表精度。1024 档够用，逐像素只做一次查表。 */
    private const val TONE_STEPS = 1024

    /**
     * 柔光（OPPO 调色盘那条「柔光」）的权重：0 关，1/2/3 三档。
     *
     * 做法就是摄影里最常用的 bloom：把画面糊一层再 screen 叠回去，高光往外洇开，
     * 皮肤和油光就柔下来，暗部和中灰几乎不动——screen 的特性，
     * 所以三档都是「越亮的地方越受影响」，不会把整张图洗白。
     */
    private val GLOW_WEIGHT = floatArrayOf(0f, 0.22f, 0.36f, 0.50f)

    /** 柔光糊多大：按画面短边的比例算，成片多少像素都糊同样一片。 */
    private val GLOW_RADIUS = floatArrayOf(0f, 0.012f, 0.020f, 0.030f)

    /** 柔光在 CPU 上做模糊时的缩图目标短边：480px 足够，再大只是变慢。 */
    private const val SOFT_GLOW_BASE = 480f

    /**
     * 柔光条上 0～100 的连续值折算到「无 / 弱 / 中 / 强」三档里最近的一档。
     *
     * OPPO 那条是连续滑的，但真正落到画面是三档（官网口径「三档柔光」），
     * 所以条上橙线走连续值、效果按 1/3、2/3 两刀切三档（0 单独是「无」）。
     */
    fun softGlowLevel(percent: Int): Int =
        (percent.coerceIn(0, 100) * 3 + 50) / 100

    /**
     * 色板饱和度轴（横轴）的幅度：±100 对应在滤镜本色上 ±0.32。
     *
     * 不能写成「-100 = 乘 0」：那样手一拖到最左边就整张变黑白了，
     * OPPO 和 iPhone 的色板都不是这么走的——它们调的是当前风格浓一点/淡一点，
     * 再往左也只是把颜色收一收，绝不会掉成灰阶（用到过灰阶的只有黑白风格本身）。
     */
    const val SAT_AXIS_RANGE = 0.32f

    /** 饱和度轴收到底也不许低于这个值：任何滤镜手拖到最左都还是有颜色。 */
    const val SAT_FLOOR = 0.35f

    /** 色板影调轴（纵轴）的幅度：±100 对应阴影 ±0.5。 */
    const val TONE_AXIS_RANGE = 0.5f

    /**
     * 横轴：在滤镜本色的饱和度上加减，见 [SAT_AXIS_RANGE] / [SAT_FLOOR]。
     * offset 取 -100..100，0 就是滤镜原样。
     */
    fun tuneSaturation(base: Float, offset: Int): Float =
        (base + offset.coerceIn(-100, 100) / 100f * SAT_AXIS_RANGE)
            .coerceIn(SAT_FLOOR, 2.2f)

    /**
     * 纵轴：往上提暗部（阴影加）、往下压暗部，方向补到 [-1,1]。
     * offset 取 -100..100，0 就是滤镜原样。
     */
    fun tuneShadows(base: Float, offset: Int): Float =
        (base + offset.coerceIn(-100, 100) / 100f * TONE_AXIS_RANGE).coerceIn(-1f, 1f)

    /** warmth/tint: -1..1；saturation/contrast: 1.0 = 不变；vignette: 0..1；highlights/shadows: -1..1；sharpen: 0..0.3；softGlow: 0..3 */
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
        val shadows: Float = 0f,
        /** 0 不锐化；>0 做轻度 3×3 边缘锐化 */
        val sharpen: Float = 0f,
        /** 1 = 保护低饱和中性色不被色温/色调带偏；0 不保护 */
        val neutralProtect: Float = 1f,
        /** 柔光档位：0 关、1/2/3 由弱到强，只影响高光晕开，不跟着强度滑杆缩水 */
        val softGlow: Int = 0
    )

    /**
     * 按强度把目标参数往中性拉。
     * strength = 0 完全原图，1 完全目标。滑杆就是调这个。
     *
     * 柔光不参与这条：它是和影调/饱和度并列的另一根轴，滑强度不该把柔光一起调淡。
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
            shadows = target.shadows * t,
            sharpen = target.sharpen * t,
            neutralProtect = target.neutralProtect,
            softGlow = target.softGlow.coerceIn(0, 3)
        )
    }

    /**
     * 旧的 4x5 矩阵，只留给没有 RuntimeShader 的机器（API 31–32）兜底。
     * 矩阵保留 warmth、tint、contrast、saturation；高光/阴影滚降是非线性的，
     * 4x5 矩阵做不出来，预览会比成片亮一点，这是硬件能力造成的不对称。
     * 暗角不在矩阵内，由预览层的 VignetteOverlay 单独叠加。
     *
     * 顺序必须和 CPU / AGSL 一致：色温/tint → 对比 → 饱和。
     * 不用 ColorMatrix 的 postConcat，是因为它的合成方向依赖实现细节，
     * 这里自己乘 4x5 矩阵（隐式第 5 行是 0,0,0,1），顺序是确定的：
     * 右乘的那个矩阵先作用。
     */
    fun matrixOf(adjust: Adjust): ColorMatrix {
        val warm = adjust.warmth.coerceIn(-1f, 1f)
        val tint = adjust.tint.coerceIn(-1f, 1f)
        val c = adjust.contrast.coerceIn(0.5f, 1.5f)
        val saturation = adjust.saturation.coerceIn(0f, 2f)

        val warmMatrix = diag(
            1f + warm * WARM_GAIN,
            1f - tint * TINT_GAIN,
            1f - warm * WARM_GAIN
        )
        // 对比绕中灰：0..255 空间里偏移 (1-c)*127.5
        val contrastMatrix = diag(c, c, c).also {
            val shift = (1f - c) * 127.5f
            it[4] = shift
            it[9] = shift
            it[14] = shift
        }
        val saturationMatrix = saturationMatrix(saturation)

        // 先色温、再对比、最后饱和
        return ColorMatrix(concat(saturationMatrix, concat(contrastMatrix, warmMatrix)))
    }

    /** 4x5 对角矩阵；第 5 列留给 RGB 偏移。 */
    private fun diag(r: Float, g: Float, b: Float): FloatArray {
        val m = FloatArray(20)
        m[0] = r
        m[6] = g
        m[12] = b
        m[18] = 1f
        return m
    }

    /** 饱和度矩阵，系数和 ColorMatrix.setSaturation 同一套亮度权重。 */
    private fun saturationMatrix(s: Float): FloatArray {
        val lumR = 0.213f
        val lumG = 0.715f
        val lumB = 0.072f
        val inv = 1f - s
        val m = FloatArray(20)
        m[0] = lumR * inv + s
        m[1] = lumG * inv
        m[2] = lumB * inv
        m[5] = lumR * inv
        m[6] = lumG * inv + s
        m[7] = lumB * inv
        m[10] = lumR * inv
        m[11] = lumG * inv
        m[12] = lumB * inv + s
        m[18] = 1f
        return m
    }

    /**
     * 两个 4x5 矩阵相乘：a 作用在 b 之后（b 先作用于颜色）。
     * 隐式第 5 行恒为 0,0,0,1，所以第 5 列要带上 a 自己的偏移。
     */
    private fun concat(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(20)
        for (row in 0 until 4) {
            for (col in 0 until 4) {
                var sum = 0f
                for (k in 0 until 4) sum += a[row * 5 + k] * b[k * 5 + col]
                out[row * 5 + col] = sum
            }
            var offset = a[row * 5 + 4]
            for (k in 0 until 4) offset += a[row * 5 + k] * b[k * 5 + 4]
            out[row * 5 + 4] = offset
        }
        return out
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
        uniform float uNeutralProtect;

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

            float neutralChroma = max(max(c.r, c.g), c.b) - min(min(c.r, c.g), c.b);
            float neutralMask = 1.0 - smoothstep(0.02, 0.08, neutralChroma);
            float neutralKeep = 1.0 - uNeutralProtect * neutralMask;
            float warmEff = uWarmth * neutralKeep;
            float tintEff = uTint * neutralKeep;

            c.r *= 1.0 + warmEff * 0.12;
            c.g *= 1.0 - tintEff * 0.10;
            c.b *= 1.0 - warmEff * 0.12;

            c = (c - 0.5) * uContrast + 0.5;
            c = clamp(c, 0.0, 1.0);

            float l = dot(c, float3(LUM_R, LUM_G, LUM_B));
            if (l > 0.0001) {
                // 阴影提亮在接近纯黑处归零（对应 CPU 的 shadowFloor），不然黑底会发灰
                float shadowFloor = smoothstep(0.0, 0.06, l);
                float tone = uHighlights * knee(l - H_KNEE, H_WIDTH)
                           + uShadows * knee(S_KNEE - l, S_WIDTH) * shadowFloor;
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
        shader.setFloatUniform("uNeutralProtect", adjust.neutralProtect.coerceIn(0f, 1f))
        return RenderEffect.createRuntimeShaderEffect(shader, "colorInput")
    }

    /**
     * 预览侧的柔光：把已经调好色的那条链糊一层，按档位压暗后 screen 叠回原链。
     *
     * [radiusPx] 由调用方按屏幕密度换算，和成片那边「按短边比例」是同一个视觉半径。
     * 只影响预览，成片走 [apply] 里的 CPU 版，两边的权重表共用 [GLOW_WEIGHT]。
     */
    @RequiresApi(31)
    fun previewSoftGlow(base: RenderEffect, level: Int, radiusPx: Float): RenderEffect {
        val weight = GLOW_WEIGHT[level.coerceIn(0, 3)]
        if (weight <= 0f) return base
        val blurred = RenderEffect.createBlurEffect(
            radiusPx, radiusPx, base, Shader.TileMode.CLAMP
        )
        // screen 之前先把糊过的图按档位压暗，不然一档就已经过曝
        val dim = ColorMatrix().apply { setScale(weight, weight, weight, 1f) }
        val glow = RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(dim), blurred)
        return RenderEffect.createBlendModeEffect(base, glow, BlendMode.SCREEN)
    }

    // ---------- 成片（CPU） ----------

    /**
     * 应用到新 Bitmap，原图不动。
     *
     * [into] 给一块大小正好一样的空位就画进去，不再分配。调色页拖强度滑杆每帧都要
     * 一张 5MB 的图，不复用的话 GC 一直在抖。传进来的不能是 source 自己。
     */
    fun apply(source: Bitmap, adjust: Adjust, into: Bitmap? = null): Bitmap {
        val reuse = into != null && into !== source && !into.isRecycled &&
            into.width == source.width && into.height == source.height

        val out = if (reuse) {
            // 复用的位图里还压着上一帧，先清干净，免得半透明的边角叠两次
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

        // 柔光在校色之后、暗角之前：先让高光洇开，再压暗角，边缘才不会被糊光
        if (adjust.softGlow > 0) {
            applySoftGlow(out, adjust.softGlow)
        }
        if (adjust.vignette > 0.005f) {
            drawVignette(Canvas(out), out.width, out.height, adjust.vignette)
        }
        if (adjust.sharpen > 0.005f) {
            applySharpen(out, adjust.sharpen)
        }
        return out
    }

    private fun isActive(adjust: Adjust): Boolean =
        adjust.warmth != 0f || adjust.tint != 0f ||
            adjust.saturation != 1f || adjust.contrast != 1f ||
            adjust.highlights != 0f || adjust.shadows != 0f || adjust.sharpen != 0f ||
            adjust.softGlow > 0

    /**
     * 成片侧的柔光：缩到小图上做三遍 box blur（近似高斯），再放大回来 screen 叠回原图。
     *
     * 直接在原尺寸上糊，4000px 的图要跑好几秒；缩到短边 480px 再糊，
     * 放大时的双线性插值本身又是一次低通，观感和原尺寸高斯几乎一样，耗时差一个数量级。
     */
    private fun applySoftGlow(target: Bitmap, level: Int) {
        val weight = GLOW_WEIGHT[level.coerceIn(0, 3)]
        if (weight <= 0f) return
        val w = target.width
        val h = target.height
        if (w < 8 || h < 8) return

        val shortSide = min(w, h).toFloat()
        val radiusFull = shortSide * GLOW_RADIUS[level.coerceIn(0, 3)]
        val scale = (SOFT_GLOW_BASE / shortSide).coerceAtMost(1f)
        val sw = maxOf(4, (w * scale).roundToInt())
        val sh = maxOf(4, (h * scale).roundToInt())
        val small = Bitmap.createScaledBitmap(target, sw, sh, true)
        val pixels = IntArray(sw * sh)
        small.getPixels(pixels, 0, sw, 0, 0, sw, sh)
        small.recycle()

        // box blur 三遍 ≈ 高斯；半径按缩图后的比例换算，最小 1
        val radius = maxOf(1, (radiusFull * scale).roundToInt())
        boxBlur(pixels, sw, sh, radius)
        boxBlur(pixels, sw, sh, radius)
        boxBlur(pixels, sw, sh, radius)

        val glow = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        glow.setPixels(pixels, 0, sw, 0, 0, sw, sh)
        val scaled = Bitmap.createScaledBitmap(glow, w, h, true)
        glow.recycle()

        val row = IntArray(w)
        val glowRow = IntArray(w)
        val wFixed = (weight * 256f).roundToInt()
        var y = 0
        while (y < h) {
            target.getPixels(row, 0, w, 0, y, w, 1)
            scaled.getPixels(glowRow, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val a = row[x]
                val b = glowRow[x]
                val r = screenChannel((a shr 16) and 0xFF, (b shr 16) and 0xFF, wFixed)
                val g = screenChannel((a shr 8) and 0xFF, (b shr 8) and 0xFF, wFixed)
                val bl = screenChannel(a and 0xFF, b and 0xFF, wFixed)
                row[x] = (a and (0xFF shl 24)) or (r shl 16) or (g shl 8) or bl
            }
            target.setPixels(row, 0, w, 0, y, w, 1)
            y++
        }
        scaled.recycle()
    }

    /** screen 混合：1-(1-a)(1-b)。b 先按档位压暗，再乘 256 做整数运算。 */
    private fun screenChannel(a: Int, b: Int, weight256: Int): Int {
        val dimmed = (b * weight256) shr 8
        val inv = ((255 - a) * (255 - dimmed)) / 255
        return (255 - inv).coerceIn(0, 255)
    }

    /** 原地 box blur（横竖各一遍算一次），全整数、不额外分配大数组。 */
    private fun boxBlur(pixels: IntArray, w: Int, h: Int, radius: Int) {
        if (radius <= 0) return
        val tmp = IntArray(pixels.size)
        blurAxis(pixels, tmp, w, h, radius, horizontal = true)
        blurAxis(tmp, pixels, w, h, radius, horizontal = false)
    }

    private fun blurAxis(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int, horizontal: Boolean) {
        val len = if (horizontal) w else h
        val lines = if (horizontal) h else w
        val window = radius * 2 + 1
        for (line in 0 until lines) {
            var sumR = 0
            var sumG = 0
            var sumB = 0
            // 滑窗：先把 [0, radius] 铺进去，再一格一格往右挪
            for (i in -radius..radius) {
                val p = src[index(if (horizontal) i.coerceIn(0, len - 1) else line,
                    if (horizontal) line else i.coerceIn(0, len - 1), w)]
                sumR += (p shr 16) and 0xFF
                sumG += (p shr 8) and 0xFF
                sumB += p and 0xFF
            }
            for (i in 0 until len) {
                val outIndex = index(if (horizontal) i else line, if (horizontal) line else i, w)
                val a = src[outIndex] and (0xFF shl 24)
                dst[outIndex] = a or
                    ((sumR / window) shl 16) or
                    ((sumG / window) shl 8) or
                    (sumB / window)

                val outX = (i - radius).coerceIn(0, len - 1)
                val inX = (i + radius + 1).coerceIn(0, len - 1)
                val pOut = src[index(if (horizontal) outX else line, if (horizontal) line else outX, w)]
                val pIn = src[index(if (horizontal) inX else line, if (horizontal) line else inX, w)]
                sumR += ((pIn shr 16) and 0xFF) - ((pOut shr 16) and 0xFF)
                sumG += ((pIn shr 8) and 0xFF) - ((pOut shr 8) and 0xFF)
                sumB += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }
    }

    private fun index(x: Int, y: Int, w: Int): Int = y * w + x

    /** knee：从拐点往外平滑逼近上限，没有断口。internal 是为了单测能直接验曲线。 */
    internal fun knee(distance: Float, width: Float): Float =
        width * (1f - exp(-maxOf(distance, 0f) / width))

    /** 给定亮度，这个滤镜要给它多少曝光（正数提亮，负数压暗）。 */
    internal fun toneAt(level: Float, adjust: Adjust): Float {
        val highlight = adjust.highlights * knee(level - HIGHLIGHT_KNEE, HIGHLIGHT_WIDTH)
        if (adjust.shadows == 0f) return highlight
        // 乘一层「靠近纯黑就归零」的遮罩，见 SHADOW_FLOOR
        return highlight +
            adjust.shadows * knee(SHADOW_KNEE - level, SHADOW_WIDTH) * shadowFloor(level)
    }

    /** 亮度 0 处为 0、[SHADOW_FLOOR] 以上为 1 的平滑过渡（smoothstep，和 shader 里的一致）。 */
    private fun shadowFloor(level: Float): Float {
        val t = (level / SHADOW_FLOOR).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** 通道差越小越接近白/灰等中性色；0 全保护，1 不保护。 */
    internal fun neutralMask(chroma: Float): Float {
        val x = ((chroma - NEUTRAL_LOW) / (NEUTRAL_HIGH - NEUTRAL_LOW)).coerceIn(0f, 1f)
        return 1f - x * x * (3f - 2f * x)
    }

    /**
     * 轻度 3×3 锐化：只在 RGB 上做边缘增强，强度封顶 0.3，避免把噪点锐成颗粒。
     *
     * 按行滚动三行像素做整数运算，不分配整张 width*height 的数组，也不在逐像素循环里
     * 调 lambda——成片 4096px 级，之前那版在 Kotlin 里跑一次要等好几秒。
     */
    private fun applySharpen(bitmap: Bitmap, amount: Float) {
        val w = bitmap.width
        val h = bitmap.height
        val k = (amount.coerceIn(0f, 0.3f) * 256f).roundToInt()
        var prev = IntArray(w)
        var cur = IntArray(w)
        var next = IntArray(w)
        val out = IntArray(w)

        bitmap.getPixels(cur, 0, w, 0, 0, w, 1)
        System.arraycopy(cur, 0, prev, 0, w)

        for (y in 0 until h) {
            if (y + 1 < h) {
                bitmap.getPixels(next, 0, w, 0, y + 1, w, 1)
            } else {
                System.arraycopy(cur, 0, next, 0, w)
            }
            for (x in 0 until w) {
                val xl = if (x == 0) 0 else x - 1
                val xr = if (x == w - 1) w - 1 else x + 1
                val c = cur[x]
                val l = cur[xl]
                val r = cur[xr]
                val u = prev[x]
                val d = next[x]
                val ul = prev[xl]
                val ur = prev[xr]
                val dl = next[xl]
                val dr = next[xr]

                val cr = (c shr 16) and 0xFF
                val nr = ((l shr 16) and 0xFF) + ((r shr 16) and 0xFF) +
                    ((u shr 16) and 0xFF) + ((d shr 16) and 0xFF) +
                    ((ul shr 16) and 0xFF) + ((ur shr 16) and 0xFF) +
                    ((dl shr 16) and 0xFF) + ((dr shr 16) and 0xFF)
                val rr = ((((cr shl 8) + (8 * cr - nr) * k + 128) shr 8)).coerceIn(0, 255)

                val cg = (c shr 8) and 0xFF
                val ng = ((l shr 8) and 0xFF) + ((r shr 8) and 0xFF) +
                    ((u shr 8) and 0xFF) + ((d shr 8) and 0xFF) +
                    ((ul shr 8) and 0xFF) + ((ur shr 8) and 0xFF) +
                    ((dl shr 8) and 0xFF) + ((dr shr 8) and 0xFF)
                val rg = ((((cg shl 8) + (8 * cg - ng) * k + 128) shr 8)).coerceIn(0, 255)

                val cb = c and 0xFF
                val nb = (l and 0xFF) + (r and 0xFF) + (u and 0xFF) + (d and 0xFF) +
                    (ul and 0xFF) + (ur and 0xFF) + (dl and 0xFF) + (dr and 0xFF)
                val rb = ((((cb shl 8) + (8 * cb - nb) * k + 128) shr 8)).coerceIn(0, 255)

                out[x] = (c and 0xFF000000.toInt()) or (rr shl 16) or (rg shl 8) or rb
            }
            bitmap.setPixels(out, 0, w, 0, y, w, 1)
            val recycle = prev
            prev = cur
            cur = next
            next = recycle
        }
    }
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

        // 没有非线性项、也不做逐像素中性色保护时，退回矩阵，快一个数量级
        if (adjust.highlights == 0f && adjust.shadows == 0f && adjust.neutralProtect <= 0f) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            paint.colorFilter = ColorMatrixColorFilter(matrixOf(adjust))
            Canvas(out).drawBitmap(source, 0f, 0f, paint)
            return
        }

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

                val r0 = ((pixel shr 16) and 0xFF) * INV255
                val g0 = ((pixel shr 8) and 0xFF) * INV255
                val b0 = (pixel and 0xFF) * INV255

                val chroma0 = maxOf(r0, g0, b0) - minOf(r0, g0, b0)
                val neutralKeep = 1f - adjust.neutralProtect.coerceIn(0f, 1f) * neutralMask(chroma0)
                val warm = adjust.warmth * neutralKeep
                val tint = adjust.tint * neutralKeep

                var r = r0 * (1f + warm * WARM_GAIN)
                var g = g0 * (1f - tint * TINT_GAIN)
                var b = b0 * (1f - warm * WARM_GAIN)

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
