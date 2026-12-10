package com.foodcam

import android.view.Surface
import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenRotationTest {

    @Test
    fun portraitStaysPortrait() {
        assertEquals(Surface.ROTATION_0, ScreenRotation.rotationFor(0, Surface.ROTATION_0))
        assertEquals(Surface.ROTATION_0, ScreenRotation.rotationFor(12, Surface.ROTATION_0))
        assertEquals(Surface.ROTATION_0, ScreenRotation.rotationFor(350, Surface.ROTATION_0))
    }

    /** 四象限的映射跟以前 applyOrientation 里那套一模一样，换实现不能改行为。 */
    @Test
    fun quadrantsMapLikeBefore() {
        assertEquals(Surface.ROTATION_270, ScreenRotation.rotationFor(90, Surface.ROTATION_0))
        assertEquals(Surface.ROTATION_180, ScreenRotation.rotationFor(180, Surface.ROTATION_0))
        assertEquals(Surface.ROTATION_90, ScreenRotation.rotationFor(270, Surface.ROTATION_0))
    }

    /** 刚越过分界线几度时维持原判，这就是死区。 */
    @Test
    fun deadZoneKeepsLastDecision() {
        assertEquals(Surface.ROTATION_0, ScreenRotation.rotationFor(46, Surface.ROTATION_0))
        assertEquals(Surface.ROTATION_270, ScreenRotation.rotationFor(44, Surface.ROTATION_270))
        // 越过死区就改判
        assertEquals(Surface.ROTATION_270, ScreenRotation.rotationFor(55, Surface.ROTATION_0))
        assertEquals(Surface.ROTATION_0, ScreenRotation.rotationFor(35, Surface.ROTATION_270))
    }

    /** 315° 那条边界跨零度，圆弧距离要按短的算。 */
    @Test
    fun wrapAroundBoundary() {
        assertEquals(Surface.ROTATION_270, ScreenRotation.rotationFor(320, Surface.ROTATION_270))
        assertEquals(Surface.ROTATION_270, ScreenRotation.rotationFor(310, Surface.ROTATION_270))
        assertEquals(Surface.ROTATION_0, ScreenRotation.rotationFor(340, Surface.ROTATION_270))
    }

    /** 传感器偶尔给负值或超过 360，先归一化再判。 */
    @Test
    fun normalizesOutOfRange() {
        assertEquals(Surface.ROTATION_270, ScreenRotation.rotationFor(450, Surface.ROTATION_0))
        assertEquals(Surface.ROTATION_90, ScreenRotation.rotationFor(-90, Surface.ROTATION_0))
    }
}
