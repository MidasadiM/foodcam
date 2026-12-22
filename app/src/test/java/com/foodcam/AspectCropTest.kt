package com.foodcam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AspectCropTest {

    private fun assertRatio(rect: IntArray, expected: Float) {
        val short = minOf(rect[2], rect[3]).toFloat()
        val long = maxOf(rect[2], rect[3]).toFloat()
        assertTrue(
            "比例 $short/$long 应该接近 $expected",
            abs(short / long - expected) < 0.005f
        )
    }

    /** 4000×3000 本来就是 4:3，一像素都不该裁。 */
    @Test
    fun alreadyMatchingReturnsFull() {
        val r = AspectCrop.rect(4000, 3000, 3f / 4f)
        assertEquals(0, r[0])
        assertEquals(0, r[1])
        assertEquals(4000, r[2])
        assertEquals(3000, r[3])
    }

    /** 4:3 的图选 16:9：上下各裁一刀，宽高都保留居中。 */
    @Test
    fun fourThreeToSixteenNineCropsHeight() {
        val r = AspectCrop.rect(4000, 3000, 9f / 16f)
        assertEquals(0, r[0])
        assertEquals(4000, r[2])
        assertEquals(0, r[1] * 2 + r[3] - 3000) // 裁掉的对称
        assertRatio(r, 9f / 16f)
    }

    /** 横图同样处理，靠短边/长边判断，不认方向。 */
    @Test
    fun landscapeUsesShortOverLong() {
        val r = AspectCrop.rect(3000, 4000, 9f / 16f)
        assertEquals(0, r[1])
        assertRatio(r, 9f / 16f)
    }

    /** 21:9 的宽图选 4:3：得裁长边（宽），高度一点不动。 */
    @Test
    fun ultrawideToFourThreeCropsWidth() {
        val r = AspectCrop.rect(2520, 1080, 3f / 4f)
        assertEquals(0, r[1])
        assertEquals(1080, r[3])
        assertRatio(r, 3f / 4f)
    }

    /** 全屏（屏幕比 4:3 更竖）比 4:3 更窄，得裁宽，高度保住。 */
    @Test
    fun screenRatioCropsWidth() {
        val r = AspectCrop.rect(1080, 1440, 1080f / 2340f)
        assertEquals(0, r[1])
        assertEquals(1440, r[3])
        assertRatio(r, 1080f / 2340f)
    }

    /** 尺寸异常时不能崩，返回整张。 */
    @Test
    fun degenerateSizeIsSafe() {
        val r = AspectCrop.rect(0, 0, 0.75f)
        assertEquals(0, r[2])
        assertEquals(0, r[3])
    }

    /** 4:3 的图选 1:1：左右各裁 500，裁成 3000×3000 的正方形。 */
    @Test
    fun squareCropsToExactSquare() {
        val r = AspectCrop.rect(4000, 3000, 1f)
        assertEquals(500, r[0])
        assertEquals(0, r[1])
        assertEquals(3000, r[2])
        assertEquals(3000, r[3])
        assertRatio(r, 1f)
    }

    /** 4:3 的图选 4:5：短边/长边 0.8 比 0.75 宽，得裁长边到 3750。 */
    @Test
    fun fourFiveCropsToFourFive() {
        val r = AspectCrop.rect(4000, 3000, 4f / 5f)
        assertEquals(125, r[0])
        assertEquals(0, r[1])
        assertEquals(3750, r[2])
        assertEquals(3000, r[3])
        assertRatio(r, 4f / 5f)
    }
}