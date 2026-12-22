package com.foodcam.ui

/**
 * 相机页的全部几何口径，一处定义。
 *
 * 这里只放数值（dp 与角度），不带 px —— 谁用谁乘自己的 density。
 * 以前同样是「轮盘半径 192dp」，在 [ZoomWheelView] 的私有字段和 [com.foodcam.CameraActivity]
 * 的 companion object 里各写一份，改一处两边就对不上；vc86 → vc100 那串返工里，
 * 位置、裁切、命中半径、触摸区全是这么一处处对出来的。
 *
 * 改这里的任何一个数，画幅、轮盘、面板会一起跟着走，这是有意的：
 * 它们本来就该由同一套口径算出来，而不是各算各的。
 */
object CameraMetrics {

    // ---------- 画幅与底部面板 ----------

    /** 画面下沿离屏幕底边的距离：提示语底边 206dp 与焦段行顶边 192dp 的中点，≈199dp。 */
    const val PHOTO_BOTTOM_DP = 199

    /** 底部面板至少要有这么高才值得画（大概到焦段那行就够了），太矮就纯黑。 */
    const val DECK_MIN_DP = 170

    /** 顶部让给顶栏的高度：胶囊 36dp + 上下内边距 10dp，状态栏另算。 */
    const val TOP_BAR_DP = 46

    // ---------- 焦段轮盘 ----------

    /**
     * 轮盘圆心落在画幅底下面多远。参考图实测：圆心 y=2028、画幅底 y=1875，差 153px = 51dp，
     * 所以画幅里露出 192 - 51 = 141dp 高的弧。
     *
     * 注意这 51dp 同时也是 [ZoomWheelView.clipBottomPx]：绘制要裁到画幅底，
     * 但 View 的触摸区仍然是整个 [WHEEL_VIEW_H_DP] 高。所以这套常量决定的不只是长相，
     * 也决定了那块「看不见但吃触摸」的区域有多少 —— 它在 xml 里必须排在焦段行之前。
     */
    const val WHEEL_BELOW_FRAME_DP = 51

    /** 轮盘 View 的高度（xml 里也是 200dp，改这里要同步改布局）。 */
    const val WHEEL_VIEW_H_DP = 200

    /** 刻度外缘，也是那块半透明底盘的边界。 */
    const val WHEEL_R_OUTER_DP = 192f

    /** 细刻度线所在的半径。 */
    const val WHEEL_R_MINOR_DP = 182f

    /** 粗刻度线所在的半径。 */
    const val WHEEL_R_MAJOR_DP = 176f

    /** 倍数标签（0.6 / 1 / 2 …）所在的半径，也是点选命中圈的半径。 */
    const val WHEEL_R_LABEL_DP = 164f

    /** mm 副标所在的半径。 */
    const val WHEEL_R_MM_DP = 151f

    /** 每 ln 单位的度数：19.1°/倍频，即 27.6°/ln（由参考截图节点角度拟合）。 */
    const val WHEEL_DEG_PER_LN = 27.6f

    /** 弧可见范围 ±58°（截图上刻度环左右两端量到的张角）。 */
    const val WHEEL_SWEEP = 58f

    // ---------- 面板与菜单 ----------

    /** 横屏时滤镜下拉的宽度：横屏是 792×360，这块占左边一条，八档排成一列。 */
    const val PANEL_W_DP = 200

    /** 画幅菜单那张卡片的宽度：左右内边距 14×2 + 三枚 76dp 瓦片 + 两条 4dp 间隔。 */
    const val MENU_CARD_W_DP = 264

    /** 菜单里一枚瓦片的宽度：圆盘 52dp 居中，上下留白后约 76dp 才排得开小字。 */
    const val MENU_TILE_W_DP = 76
}