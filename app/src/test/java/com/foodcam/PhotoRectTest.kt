package com.foodcam

import com.foodcam.ui.PhotoRect
import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoRectTest {

    private fun assertRect(expected: FloatArray, actual: FloatArray) {
        for (i in expected.indices) {
            assertEquals("第 $i 个值", expected[i], actual[i], 0.5f)
        }
    }

    /** 红米 K20 Pro：1080×2340 的屏配 4:3 的成片，宽度撑满、上下各留 450。 */
    @Test
    fun fourThreeOnTallPortraitScreen() {
        assertRect(
            floatArrayOf(0f, 450f, 1080f, 1890f),
            PhotoRect.fit(1080f, 2340f, 3f / 4f)
        )
    }

    /** 16:9 更高，上下各留 210。 */
    @Test
    fun sixteenNineOnTallPortraitScreen() {
        assertRect(
            floatArrayOf(0f, 210f, 1080f, 2130f),
            PhotoRect.fit(1080f, 2340f, 9f / 16f)
        )
    }

    /** 全屏就是屏幕本身，一点黑边都没有。 */
    @Test
    fun screenRatioFillsTheView() {
        assertRect(
            floatArrayOf(0f, 0f, 1080f, 2340f),
            PhotoRect.fit(1080f, 2340f, 1080f / 2340f)
        )
    }

    /** 横过来拿：4:3 变成 1440×1080，左右留黑，不是上下。 */
    @Test
    fun landscapeLeavesSideBars() {
        assertRect(
            floatArrayOf(450f, 0f, 1890f, 1080f),
            PhotoRect.fit(2340f, 1080f, 3f / 4f)
        )
    }

    /** 尺寸还没量出来时不能崩。 */
    @Test
    fun degenerateViewIsSafe() {
        assertRect(
            floatArrayOf(0f, 0f, 0f, 0f),
            PhotoRect.fit(0f, 0f, 3f / 4f)
        )
    }
}