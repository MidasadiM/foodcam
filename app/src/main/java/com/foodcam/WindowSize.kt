package com.foodcam

import android.content.Context
import android.os.Build
import android.view.WindowManager

/**
 * 窗口尺寸，取景器和成片裁剪都按它算。
 *
 * 不能用 `resources.displayMetrics`：它给的是「屏幕」，不含/含导航栏的取舍和实际
 * 窗口能差 1~30px 甚至更多（20:9 的机器上全屏比例会差 4% 左右）。
 * API 30 起用 currentWindowMetrics 拿到的就是窗口真实边界；更低版本退回 displayMetrics。
 */
object WindowSize {

    fun of(context: Context): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = context.getSystemService(WindowManager::class.java)
                .currentWindowMetrics.bounds
            if (bounds.width() > 0 && bounds.height() > 0) {
                return bounds.width() to bounds.height()
            }
        }
        val dm = context.resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    /** 当前比例的「短边 / 长边」。 */
    fun shortOverLong(context: Context, aspect: CaptureAspect): Float {
        val (w, h) = of(context)
        return aspect.shortOverLong(w, h)
    }
}