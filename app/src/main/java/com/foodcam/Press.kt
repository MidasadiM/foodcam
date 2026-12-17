package com.foodcam

import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator

/**
 * 按钮按下去的手感。
 *
 * 之前只有涟漪（有几个还没有），按下去肉眼看几乎不变，尤其是快门这种"按一下拍照"的键，
 * 会觉得点了没反应。这里统一给一个「按下去缩一点、松手弹回来」的缩放：
 *
 * - 按下 110ms 收到 0.94（Decelerate）：要快，慢了跟手不上；
 * - 松手 260ms 弹回 1.0，带一点过冲（Overshoot 1.2）：回到原样时略略顶一下，
 *   这就是"有回弹"的感觉，纯线性回来会很塑料。
 *
 * 快门是另一套：它拆成了外环 + 内盘两层，按下只缩内盘（见 [attachInner]），
 * 外环纹丝不动——系统相机就是这个手感，整颗键一起缩会像在抖。
 *
 * onTouch 返回 false，只做视觉、不吞事件，原来的点击/涟漪照常工作。
 */
object Press {

    private const val DOWN_MS = 110L

    private const val UP_MS = 260L

    private const val SCALE = 0.94f

    /** 一次挂一串，null 直接跳过，省得每个调用点写判空。 */
    fun attach(vararg views: View?) {
        views.forEach { view -> view?.let { attach(it, SCALE) } }
    }

    /** 单独指定压缩比例。 */
    fun attach(view: View, pressedScale: Float) {
        attach(view, view, pressedScale)
    }

    /**
     * 摸的是 [host]，缩的是它里面的 [inner]。
     * 快门的子 View 不吃触摸事件（不可点击），事件都落在外层那颗 FrameLayout 上。
     *
     * [onRelease]：松手/被取消时回调一次。快门要靠它判断无限连拍什么时候停——
     * 一颗 View 只能挂一个 OnTouchListener，所以监听必须从这儿接出来，
     * 不能在外面再 setOnTouchListener（会把按压动效顶掉）。
     */
    fun attachInner(host: View, inner: View, pressedScale: Float, onRelease: (() -> Unit)? = null) {
        attach(host, inner, pressedScale, onRelease)
    }

    private fun attach(host: View, target: View, pressedScale: Float, onRelease: (() -> Unit)? = null) {
        host.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    target.animate().cancel()
                    target.animate()
                        .scaleX(pressedScale)
                        .scaleY(pressedScale)
                        .setDuration(DOWN_MS)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    target.animate().cancel()
                    target.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(UP_MS)
                        .setInterpolator(OvershootInterpolator(1.2f))
                        .start()
                    onRelease?.invoke()
                }
            }
            false
        }
    }
}
