package com.foodcam.ui

/**
 * 成片在取景器里占的那块矩形。
 *
 * 预览是 fitCenter：整张成片完整显示，比例和屏幕不一样时上下（或左右）留黑。
 * 所以成片在屏幕坐标里就是「按比例塞进 View 中间、尽量大」的那个矩形——
 * 构图框和暗角层都按它画，三层才对得上同一条边。
 */
object PhotoRect {

    /**
     * @param viewW 取景器宽
     * @param viewH 取景器高
     * @param shortOverLong 成片的短边 / 长边（4:3 = 0.75、16:9 = 0.5625、全屏 = 屏幕比例）
     * @return [left, top, right, bottom]
     */
    fun fit(viewW: Float, viewH: Float, shortOverLong: Float): FloatArray {
        if (viewW <= 0f || viewH <= 0f) return floatArrayOf(0f, 0f, 0f, 0f)
        val ratio = shortOverLong.coerceIn(0.2f, 0.98f)
        // 短边/长边是不认方向的，但 fit 得认：横屏时成片的宽高比是它的倒数
        val photoAspect = if (viewW > viewH) 1f / ratio else ratio

        // 先按「高填满」算宽度，宽了再反过来按宽度卡死，等价于等比缩放到恰好装进去
        var h = viewH
        var w = h * photoAspect
        if (w > viewW) {
            w = viewW
            h = w / photoAspect
        }
        val left = (viewW - w) / 2f
        val top = (viewH - h) / 2f
        return floatArrayOf(left, top, left + w, top + h)
    }
}