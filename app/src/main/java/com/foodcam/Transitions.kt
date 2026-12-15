package com.foodcam

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback

/**
 * 页面之间的过渡。
 *
 * 以前五个 Activity 之间是硬切：点一下、画面直接换一页，返回也是瞬间跳回，
 * 整个应用显得生硬。这里补两件事：
 *
 * 1. 进入方向做「容器变换」：被点的那颗按钮（主界面的拍照键、拍摄页的快门）
 *    原地长成整屏，盖满之后再无动画地换页。不用系统转场，是因为拍摄页
 *    第一帧要等相机绑上（几百毫秒），系统转场早跑完了，露出来的是黑的。
 *    用一块自己的遮罩顶住这段时间，眼睛看到的是连续的。
 *
 * 2. 返回方向跟手：注册 OnBackPressedCallback 的 in-progress 回调
 *    （androidx.activity 1.8.2 的 BackEventCompat，API 29 起都能用；
 *    Android 13+ 由系统按手势进度回调，更早的机型直接走按下即返回）。
 *    划到哪儿缩到哪儿，松手才真的 finish——这就是「预测性返回」的手感。
 *
 * 遮罩是纯色圆角矩形，靠 scaleX/scaleY 做大小、靠 cornerRadius 做圆角，
 * 全程只动 GPU，不触发重新测量布局。
 */
object Transitions {

    /**
     * 复盘页 / 调色页这种「内容页」进出用窗口动画：往上推 4% + 淡入 200ms，退出 160ms。
     *
     * 之前这条路上是「从快门长出一整块黑圆、420ms 铺满再换页」，中途还要等解码，
     * 用户反馈就是「过渡动画好糟糕」——动作太长、看不出在干什么。快门那颗圆留给我们
     * 主界面 → 拍摄页那一次就够了，成片这条链改成正经的页面转场，眼睛能立刻认出"换页了"。
     */
    fun enter(activity: Activity) {
        @Suppress("DEPRECATION")
        activity.overridePendingTransition(R.anim.fc_in, R.anim.fc_hold)
    }

    /** 退出：往下退一点 + 淡出，对侧不动。 */
    fun exit(activity: Activity) {
        @Suppress("DEPRECATION")
        activity.overridePendingTransition(R.anim.fc_hold, R.anim.fc_out)
    }

    /** 展开时长。太快（300 以下）会像闪一下，太快是这一版之前被吐槽最多的点。 */
    private const val EXPAND_MS = 260L

    /** 收起比展开快一点：走开总比打开更干脆，但也不能快到看不清"缩回去"这个动作。 */
    private const val COLLAPSE_MS = 200L

    /** 跟手缩放幅度：只退 6%，再多就像把整页缩小，不像在退。 */
    private const val GESTURE_SCALE = 0.06f

    /** 跟手时的透明度下限：退到 0 会露出桌面，太脏。 */
    private const val GESTURE_MIN_ALPHA = 0.75f

    /**
     * 从 [from] 这颗控件的位置长出一块铺满屏幕的遮罩，盖满后回调 [onCovered]
     * （通常在里面 startActivity）。
     */
    fun expand(activity: Activity, from: View, color: Int, onCovered: () -> Unit) {
        val host = host(activity)
        if (host == null || host.width == 0 || host.height == 0) {
            onCovered()
            return
        }

        val drawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(color)
            cornerRadius = host.height / 2f
        }
        val overlay = View(activity).apply { background = drawable; tag = OVERLAY_TAG }

        // 起点：被点的那颗控件在 host 坐标系里的中心与尺寸
        val fromLoc = IntArray(2)
        from.getLocationInWindow(fromLoc)
        val hostLoc = IntArray(2)
        host.getLocationInWindow(hostLoc)
        val startCx = fromLoc[0] - hostLoc[0] + from.width / 2f
        val startCy = fromLoc[1] - hostLoc[1] + from.height / 2f
        val startScaleX = from.width / host.width.toFloat()
        val startScaleY = from.height / host.height.toFloat()

        overlay.pivotX = startCx
        overlay.pivotY = startCy
        overlay.scaleX = startScaleX
        overlay.scaleY = startScaleY
        host.addView(overlay, FrameLayout.LayoutParams(host.width, host.height))

        val animator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = EXPAND_MS
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { anim ->
                val t = anim.animatedFraction
                overlay.scaleX = startScaleX + (1f - startScaleX) * t
                overlay.scaleY = startScaleY + (1f - startScaleY) * t
                // 圆角一路收到 0：开头是那颗圆按钮，结尾是整屏
                drawable.cornerRadius = host.height / 2f * (1f - t)
            }
        }
        animator.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) {
                onCovered()
            }
        })
        animator.start()
    }

    /**
     * 反向：整屏遮罩缩回屏幕底部中间那颗圆（拍摄页的快门、主界面的拍照键
     * 都在这个位置），缩完回调 [onDone]。
     */
    fun collapse(activity: Activity, color: Int, onDone: () -> Unit) {
        val host = host(activity)
        if (host == null || host.width == 0 || host.height == 0) {
            onDone()
            return
        }

        // 横屏不做「缩回快门」：调色页横过来时窗口是真的转了，
        // 而拍摄页是锁竖屏、只把界面画成转过来的样子——两边的"快门下边"不是同一个位置，
        // 硬缩过去会缩到屏幕中间去。横屏改淡出，至少不难看。
        if (activity.resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        ) {
            val content = host.getChildAt(0) ?: run { onDone(); return }
            content.animate()
                .alpha(0f)
                .setDuration(COLLAPSE_MS)
                .withEndAction { onDone() }
                .start()
            return
        }

        val drawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(color)
        }
        val overlay = View(activity).apply { background = drawable; tag = OVERLAY_TAG }

        val endSize = dp(activity, 72).toFloat().coerceAtMost(host.width.toFloat())
        val endCx = host.width / 2f
        val endCy = (host.height - dp(activity, 112)).toFloat()
        val endScaleX = endSize / host.width
        val endScaleY = endSize / host.height

        overlay.pivotX = endCx
        overlay.pivotY = endCy
        overlay.scaleX = 1f
        overlay.scaleY = 1f
        drawable.cornerRadius = 0f
        host.addView(overlay, FrameLayout.LayoutParams(host.width, host.height))

        val animator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = COLLAPSE_MS
            interpolator = AccelerateInterpolator(1.4f)
            addUpdateListener { anim ->
                val t = anim.animatedFraction
                overlay.scaleX = 1f - (1f - endScaleX) * t
                overlay.scaleY = 1f - (1f - endScaleY) * t
                drawable.cornerRadius = host.height / 2f * t
            }
        }
        animator.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) {
                overlay.visibility = View.GONE
                onDone()
            }
        })
        animator.start()
    }

    /**
     * 给当前页装一个跟手的返回。
     *
     * 有 [collapseColor] 时，松手后先播一段「缩回快门」，缩完再 finish；
     * 传 null 就缩完跟手那一下后直接 finish（看图页这种没有明显归属地的页面）。
     */
    fun installBackGesture(activity: ComponentActivity, collapseColor: Int? = null) {
        val host = host(activity) ?: return
        val content = host.getChildAt(0) ?: return

        activity.onBackPressedDispatcher.addCallback(
            activity,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackStarted(backEvent: BackEventCompat) {
                    // 手势压过前面的动画，别让两套动画打架
                    content.animate().cancel()
                }

                override fun handleOnBackProgressed(backEvent: BackEventCompat) {
                    val p = backEvent.progress.coerceIn(0f, 1f)
                    val s = 1f - GESTURE_SCALE * p
                    content.scaleX = s
                    content.scaleY = s
                    content.alpha = 1f - (1f - GESTURE_MIN_ALPHA) * p
                    // 跟手平移：往哪边划就往哪边偏，最多 24dp
                    val drift = if (backEvent.swipeEdge == BackEventCompat.EDGE_RIGHT) 1f else -1f
                    content.translationX = drift * dp(activity, 24) * p
                }

                override fun handleOnBackCancelled() {
                    content.animate()
                        .scaleX(1f).scaleY(1f).alpha(1f).translationX(0f)
                        .setDuration(240L)
                        .start()
                }

                override fun handleOnBackPressed() {
                    if (collapseColor == null) {
                        exit(activity)
                        activity.finish()
                        return
                    }
                    collapse(activity, collapseColor) { activity.finish() }
                }
            }
        )
    }

    /** 遮罩挂在 content 上，和页面自己的布局平级，这样能盖住整页。 */
    private fun host(activity: Activity): FrameLayout? =
        activity.findViewById<FrameLayout?>(android.R.id.content)

    /**
     * 把上一步留下的遮罩摘掉。
     *
     * expand 的遮罩是盖在"发起页"上的，而发起页并没有销毁——用户从拍摄页回来时
     * 它还在，整页会被挡住。所以每个可能发起 expand 的页面在 onResume 里清一次。
     */
    fun clear(activity: Activity) {
        val host = host(activity) ?: return
        for (i in host.childCount - 1 downTo 0) {
            if (host.getChildAt(i).tag == OVERLAY_TAG) host.removeViewAt(i)
        }
    }

    private const val OVERLAY_TAG = "foodcam:transition-overlay"

    private fun dp(activity: Activity, value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()
}
