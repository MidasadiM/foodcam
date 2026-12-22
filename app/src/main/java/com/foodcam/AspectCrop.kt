package com.foodcam

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 按比例居中裁剪的纯数学部分，单独拎出来方便单测。
 *
 * 比例一律用「短边 / 长边」，这样调用方不用管图是横的还是竖的。
 */
object AspectCrop {

    /** 差得比这还小就当已经合格，免得为了 1px 再复制一张大图。 */
    private const val EPS = 0.004f

    /** 返回居中裁剪的矩形 [x, y, w, h]；本来就符合比例时原样返回整张。 */
    fun rect(width: Int, height: Int, shortOverLong: Float): IntArray {
        val full = intArrayOf(0, 0, width, height)
        if (width <= 0 || height <= 0) return full

        // 上限必须是 1.0：1:1 的短边/长边正好是 1，夹到 0.95 会把方图裁成 19:20
        val ratio = shortOverLong.coerceIn(0.2f, 1f)
        val short = minOf(width, height)
        val long = maxOf(width, height)
        if (abs(short.toFloat() / long - ratio) <= EPS) return full

        return if (short.toFloat() / long > ratio) {
            // 短边相对太长：裁短边，目标是 long * ratio
            val target = (long * ratio).roundToInt().coerceIn(1, short)
            val cut = (short - target) / 2
            if (width <= height) intArrayOf(cut, 0, width - cut * 2, height)
            else intArrayOf(0, cut, width, height - cut * 2)
        } else {
            // 短边相对太短：裁长边，目标是 short / ratio
            val target = (short / ratio).roundToInt().coerceIn(1, long)
            val cut = (long - target) / 2
            if (width <= height) intArrayOf(0, cut, width, height - cut * 2)
            else intArrayOf(cut, 0, width - cut * 2, height)
        }
    }
}