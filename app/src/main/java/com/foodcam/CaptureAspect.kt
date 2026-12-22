package com.foodcam

import androidx.annotation.StringRes

/**
 * 拍照比例。
 *
 * 用「短边 / 长边」记，不用宽高比：手机横着拿、竖着拿落下来是同一个数，
 * 成片按 EXIF 转正之后不管是横图还是竖图，这个值都一样。
 * 0.75 = 4:3，0.5625 = 16:9，0.8 = 4:5，1.0 = 1:1，屏幕比例在 20:9 的机器上约 0.45。
 */
enum class CaptureAspect(val id: String, @StringRes val labelRes: Int) {

    /** 传感器原生 4:3，一张都不裁。 */
    FOUR_THREE("4:3", R.string.aspect_4_3) {
        override fun shortOverLong(screenW: Int, screenH: Int): Float = 3f / 4f
    },

    /** 16:9，上下各裁一刀。 */
    SIXTEEN_NINE("16:9", R.string.aspect_16_9) {
        override fun shortOverLong(screenW: Int, screenH: Int): Float = 9f / 16f
    },

    /** 1:1，正方形。食物图最常去的地方是朋友圈和点评，那边按方图排。 */
    SQUARE("1:1", R.string.aspect_1_1) {
        override fun shortOverLong(screenW: Int, screenH: Int): Float = 1f
    },

    /** 4:5，竖图。小红书和 Instagram 的竖版默认就是这一档。 */
    FOUR_FIVE("4:5", R.string.aspect_4_5) {
        override fun shortOverLong(screenW: Int, screenH: Int): Float = 4f / 5f
    },

    /** 全屏：成片和取景器一样铺满屏幕，按屏幕比例裁。 */
    SCREEN("screen", R.string.aspect_screen) {
        override fun shortOverLong(screenW: Int, screenH: Int): Float {
            val short = minOf(screenW, screenH).toFloat()
            val long = maxOf(screenW, screenH).toFloat()
            // 取不到屏幕尺寸时退回 4:3，总比除零强
            return if (long > 0f && short > 0f) short / long else 3f / 4f
        }
    };

    /** 输出画面的「短边 / 长边」。 */
    abstract fun shortOverLong(screenW: Int, screenH: Int): Float

    companion object {
        fun byId(id: String?): CaptureAspect =
            values().firstOrNull { it.id == id } ?: FOUR_THREE
    }
}