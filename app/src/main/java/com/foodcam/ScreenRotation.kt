package com.foodcam

import android.view.Surface
import kotlin.math.abs

/**
 * 姿态读数（OrientationEventListener 给的角度）→ 屏幕方向。
 *
 * 单独拎出来是为了能离线测：分界线附近的死区最容易写错，又不能靠真机一遍遍试。
 *
 * 分界线两侧各留 [HYSTERESIS_DEG] 度死区：手机举在 45° 附近时，
 * 读数在 44° 和 46° 之间左右晃，不去抖就会在竖屏/横屏之间来回跳——
 * 看着就像"反应迟钝"，其实是一直在判断。
 */
object ScreenRotation {

    /** 离分界线多近就维持上一次的判定。 */
    const val HYSTERESIS_DEG = 8

    private val BOUNDARIES = intArrayOf(45, 135, 225, 315)

    /**
     * @param orientationDeg 0 = 竖屏正立，90 = 逆时针转 90°，180 = 倒过来，270 = 顺时针转 90°
     * @param fallback 上一次判定的方向（Surface.ROTATION_*），落在死区里就维持它
     * @return Surface.ROTATION_0 / _90 / _180 / _270
     */
    fun rotationFor(orientationDeg: Int, fallback: Int): Int {
        val deg = ((orientationDeg % 360) + 360) % 360
        if (nearBoundary(deg)) return fallback
        return when (deg) {
            in 45..134 -> Surface.ROTATION_270
            in 135..224 -> Surface.ROTATION_180
            in 225..314 -> Surface.ROTATION_90
            else -> Surface.ROTATION_0
        }
    }

    /** 到最近一条分界线的圆弧距离是否落在死区里。 */
    private fun nearBoundary(deg: Int): Boolean = BOUNDARIES.any { boundary ->
        val d = abs(deg - boundary)
        minOf(d, 360 - d) <= HYSTERESIS_DEG
    }
}
