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
     * @param shortOverLong 成片的短边 / 长边（4:3 = 0.75、16:9 = 0.5625、4:5 = 0.8、1:1 = 1.0、全屏 = 屏幕比例）
     * @return [left, top, right, bottom]
     */
    fun fit(viewW: Float, viewH: Float, shortOverLong: Float): FloatArray {
        if (viewW <= 0f || viewH <= 0f) return floatArrayOf(0f, 0f, 0f, 0f)
        // 上限必须是 1.0：1:1 的短边/长边正好是 1，夹到 0.98 会悄悄变成 49:50
        val ratio = shortOverLong.coerceIn(0.2f, 1f)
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

    /**
     * 同 [fit]，但把上下留出的黑区优先让给底部。
     *
     * 4:3 成片在 20:9 的屏上上下各留 450，居中的话这 900 全在画面上下铺着，
     * 快门那一列控件只能压在画面上。这里把成片整体上移，底部留出一块 deck 高
     * 的完整操作区，顶部只剩薄薄一条给顶栏——黑区一像素没少，但不再是「两条空黑边」。
     * 黑区本来就比 deck 还小时（16:9 只留 210）不动，仍然居中，动了反而会把画面推出屏幕。
     *
     * @param deck 底部操作区想要的高度（px）
     */
    fun anchor(viewW: Float, viewH: Float, shortOverLong: Float, deck: Float): FloatArray {
        val r = fit(viewW, viewH, shortOverLong)
        val photoH = r[3] - r[1]
        if (photoH <= 0f || viewH <= 0f) return r
        val leftover = viewH - photoH
        if (leftover <= deck) return r
        val dy = leftover / 2f - deck
        return floatArrayOf(r[0], r[1] + dy, r[2], r[3] + dy)
    }
}