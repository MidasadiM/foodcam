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

    /** 1:1 在 1080 宽的屏上是正中间一个 1080×1080 的方框，上下各留 630。 */
    @Test
    fun squareIsCenteredBox() {
        assertRect(
            floatArrayOf(0f, 630f, 1080f, 1710f),
            PhotoRect.fit(1080f, 2340f, 1f)
        )
    }

    /** 4:5 比 4:3 更高：宽 1080 时高 1350，上下各留 495。 */
    @Test
    fun fourFiveIsTallerThanFourThree() {
        assertRect(
            floatArrayOf(0f, 495f, 1080f, 1845f),
            PhotoRect.fit(1080f, 2340f, 4f / 5f)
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

    /** 4:3 黑区 900 够大：底部留 665 给操作区，剩下 235 归顶部，成片整体上移。 */
    @Test
    fun anchorPushesPhotoUpWhenBarsAreTall() {
        assertRect(
            floatArrayOf(0f, 235f, 1080f, 1675f),
            PhotoRect.anchor(1080f, 2340f, 3f / 4f, 665f)
        )
    }

    /** 16:9 只留 210 的黑区，装不下 665 的操作区，那就别动，仍然居中。 */
    @Test
    fun anchorKeepsCenteredWhenBarsAreSmall() {
        assertRect(
            floatArrayOf(0f, 210f, 1080f, 2130f),
            PhotoRect.anchor(1080f, 2340f, 9f / 16f, 665f)
        )
    }

    /** 全屏没有黑区，anchor 不该把画面推出屏幕。 */
    @Test
    fun anchorIgnoresFullscreen() {
        assertRect(
            floatArrayOf(0f, 0f, 1080f, 2340f),
            PhotoRect.anchor(1080f, 2340f, 1080f / 2340f, 665f)
        )
    }

    /** 横屏 4:3 是左右留黑，上下没有黑区可让，anchor 保持原样。 */
    @Test
    fun anchorLeavesLandscapeAlone() {
        assertRect(
            floatArrayOf(450f, 0f, 1890f, 1080f),
            PhotoRect.anchor(2340f, 1080f, 3f / 4f, 665f)
        )
    }
}