package com.foodcam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 只测纯数学那部分：强度混合、高光曲线、参数范围。
 *
 * Bitmap 相关的东西要真机或 Robolectric 才能跑，这里不碰。这些测试的价值是
 * 挡住「压高光把亮点压得比暗部还暗」这类反转——那种错在离线预览里不一定看得出来，
 * 但照片会直接发灰。
 */
class ColorPipelineTest {

    private val braise = ColorPipeline.Adjust(
        warmth = 0.55f,
        saturation = 1.10f,
        contrast = 0.98f,
        vignette = 0.10f,
        tint = 0.05f,
        highlights = -0.30f,
        shadows = 0.12f,
        sharpen = 0.12f,
        neutralProtect = 1f
    )

    @Test
    fun strengthZeroIsNeutral() {
        val a = ColorPipeline.blend(braise, 0f)
        assertEquals(0f, a.warmth, 1e-6f)
        assertEquals(1f, a.saturation, 1e-6f)
        assertEquals(1f, a.contrast, 1e-6f)
        assertEquals(0f, a.vignette, 1e-6f)
        assertEquals(0f, a.tint, 1e-6f)
        assertEquals(0f, a.highlights, 1e-6f)
        assertEquals(0f, a.shadows, 1e-6f)
        assertEquals(0f, a.sharpen, 1e-6f)
        assertEquals(1f, a.neutralProtect, 1e-6f)
    }

    @Test
    fun strengthOneEqualsTarget() {
        val a = ColorPipeline.blend(braise, 1f)
        assertEquals(braise.warmth, a.warmth, 1e-6f)
        assertEquals(braise.saturation, a.saturation, 1e-6f)
        assertEquals(braise.contrast, a.contrast, 1e-6f)
        assertEquals(braise.vignette, a.vignette, 1e-6f)
        assertEquals(braise.tint, a.tint, 1e-6f)
        assertEquals(braise.highlights, a.highlights, 1e-6f)
        assertEquals(braise.shadows, a.shadows, 1e-6f)
        assertEquals(braise.sharpen, a.sharpen, 1e-6f)
        assertEquals(braise.neutralProtect, a.neutralProtect, 1e-6f)
    }

    @Test
    fun strengthIsLinear() {
        val half = ColorPipeline.blend(braise, 0.5f)
        assertEquals(braise.warmth * 0.5f, half.warmth, 1e-6f)
        // 1.0 是不变量，所以按「和 1 的距离」折半
        assertEquals(1f + (braise.saturation - 1f) * 0.5f, half.saturation, 1e-6f)
        assertEquals(1f + (braise.contrast - 1f) * 0.5f, half.contrast, 1e-6f)
        assertEquals(braise.highlights * 0.5f, half.highlights, 1e-6f)
        assertEquals(braise.shadows * 0.5f, half.shadows, 1e-6f)
        assertEquals(braise.sharpen * 0.5f, half.sharpen, 1e-6f)
        assertEquals(braise.neutralProtect, half.neutralProtect, 1e-6f)
    }

    @Test
    fun strengthIsClamped() {
        assertEquals(ColorPipeline.blend(braise, 0f), ColorPipeline.blend(braise, -1f))
        assertEquals(ColorPipeline.blend(braise, 1f), ColorPipeline.blend(braise, 2f))
    }

    @Test
    fun highlightCurveLeavesMidtonesAlone() {
        // 拐点是 0.78，往下一点都该一动不动
        assertEquals(0f, ColorPipeline.toneAt(0f, braise), 1e-6f)
        assertEquals(0f, ColorPipeline.toneAt(0.5f, braise), 1e-6f)
        assertEquals(0f, ColorPipeline.toneAt(0.77f, braise), 1e-6f)
        // 越过拐点开始压，且是负的
        assertTrue(ColorPipeline.toneAt(0.85f, braise) < 0f)
    }

    @Test
    fun highlightCurveOnlyDarkens() {
        var previous = 0f
        for (i in 0..100) {
            val level = i / 100f
            val tone = ColorPipeline.toneAt(level, braise)
            assertTrue("亮度 $level 处出现了提亮：$tone", tone <= 1e-6f)
            assertTrue("亮度 $level 处曲线回头了：$tone > $previous", tone <= previous + 1e-6f)
            previous = tone
        }
    }

    /** 这条最要紧：压高光不能把亮的压得比暗的更暗。 */
    @Test
    fun toneMappingNeverInverts() {
        var previous = -1f
        for (i in 0..1000) {
            val level = i / 1000f
            val mapped = level + ColorPipeline.toneAt(level, braise)
            assertTrue("亮度 $level 处反转：$mapped < $previous", mapped >= previous - 1e-6f)
            previous = mapped
        }
    }

    @Test
    fun shadowsLiftWithoutInverting() {
        val lifted = ColorPipeline.Adjust(
            warmth = 0f, saturation = 1f, contrast = 1f, vignette = 0f,
            shadows = 0.5f
        )
        var previous = -1f
        for (i in 0..1000) {
            val level = i / 1000f
            val mapped = level + ColorPipeline.toneAt(level, lifted)
            assertTrue("提阴影时亮度 $level 处反转", mapped >= previous - 1e-6f)
            previous = mapped
        }
        // 暗部被提上来，亮部不动
        assertTrue(ColorPipeline.toneAt(0.1f, lifted) > 0f)
        assertEquals(0f, ColorPipeline.toneAt(0.9f, lifted), 1e-6f)
    }

    @Test
    fun allPresetsStayInRange() {
        for (preset in FoodPreset.ALL) {
            val a = preset.adjust
            assertTrue("${preset.id} warmth 越界", a.warmth in -1f..1f)
            assertTrue("${preset.id} saturation 越界", a.saturation in 0.5f..2f)
            assertTrue("${preset.id} contrast 越界", a.contrast in 0.5f..1.5f)
            assertTrue("${preset.id} vignette 越界", a.vignette in 0f..1f)
            assertTrue("${preset.id} tint 越界", a.tint in -1f..1f)
            assertTrue("${preset.id} highlights 越界", a.highlights in -1f..1f)
            assertTrue("${preset.id} shadows 越界", a.shadows in -1f..1f)
            assertTrue("${preset.id} sharpen 越界", a.sharpen in 0f..0.3f)
            assertTrue("${preset.id} neutralProtect 越界", a.neutralProtect in 0f..1f)
        }
    }

    @Test
    fun neutralMaskProtectsLowChromaOnly() {
        assertEquals(1f, ColorPipeline.neutralMask(0f), 1e-6f)
        assertEquals(0f, ColorPipeline.neutralMask(0.08f), 1e-6f)
        assertTrue(ColorPipeline.neutralMask(0.04f) in 0.45f..0.55f)
    }

    /** 强度拉满时纯白不该被压成灰——上一版 0.18 的暗角加 0.55 的 knee 就踩过这个。 */
    @Test
    fun noPresetTurnsWhiteGrey() {
        for (preset in FoodPreset.ALL) {
            val a = ColorPipeline.blend(preset.adjust, 1f)
            val white = 1f + ColorPipeline.toneAt(1f, a)
            assertTrue("${preset.id} 把纯白压到了 $white", white > 0.90f)
        }
    }
}
