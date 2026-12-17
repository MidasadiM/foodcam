package com.foodcam

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.lifecycle.ViewModel

/**
 * 调色页的跨配置状态。
 *
 * 转屏会重建 Activity，没有这个就得重新解码一遍 1200 长边的图，
 * 中间白闪一下很明显。原始图和当前渲染结果都放这里，重建后直接用。
 *
 * 只活到 Activity 真正结束（不是转屏），onDestroy 里自己清。
 */

/** 归一化裁剪框（0～1，坐标基于已经转正、按拍摄比例裁过的底图）。 */
data class CropRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun toRectF(): RectF = RectF(left, top, right, bottom)
    fun isFull(): Boolean = left <= 0.001f && top <= 0.001f && right >= 0.999f && bottom >= 0.999f

    companion object {
        fun full(): CropRect = CropRect(0f, 0f, 1f, 1f)
        fun from(r: RectF): CropRect =
            CropRect(r.left.coerceIn(0f, 1f), r.top.coerceIn(0f, 1f), r.right.coerceIn(0f, 1f), r.bottom.coerceIn(0f, 1f))
    }
}

/** 滤镜之外的手动微调，全部是 -100..100 的整数，0 表示不动。 */
data class ManualAdjust(
    val warmth: Int = 0,
    val tint: Int = 0,
    val contrast: Int = 0,
    val saturation: Int = 0,
    val highlights: Int = 0,
    val shadows: Int = 0,
    val vignette: Int = 0
) {
    val changedCount: Int
        get() = listOf(warmth, tint, contrast, saturation, highlights, shadows, vignette).count { it != 0 }
}

/** 一次可撤销的编辑状态：滤镜 + 强度 + 锐化 + 手动微调 + 旋转 + 裁剪框。 */
data class EditSnapshot(
    val presetId: String,
    val strength: Float,
    val sharpenPercent: Int,
    val rotateSteps: Int,
    val cropRect: CropRect?,
    val manual: ManualAdjust = ManualAdjust()
)

class EditViewModel : ViewModel() {
    /** 撤销 / 重做栈。转屏重建也保留，不然历史一转身就没了。 */
    val undoStack = ArrayList<EditSnapshot>()
    val redoStack = ArrayList<EditSnapshot>()
    var original: Bitmap? = null
    var rendered: Bitmap? = null
    var presetId: String? = null
    var strength: Float = -1f
    var sharpenPercent: Int? = null
    var manual: ManualAdjust? = null

    /** 用户手动旋转了几个 90°（0–3）。转屏重建后要保留，不然转个屏照片就转回去了。 */
    var rotateSteps: Int = 0

    /** 用户自由裁的框（归一化）；null 表示不额外裁。 */
    var cropRect: CropRect? = null

    /** 当前是否停在裁剪模式（转屏重建后保持裁剪界面）。 */
    var cropMode: Boolean = false

    /** 当前是否停在微调面板（转屏重建后保持微调面板）。 */
    var adjustMode: Boolean = false

    /** 进入微调面板那一刻的快照；退出时和当前比较，有变化才记一条撤销。 */
    var adjustStart: EditSnapshot? = null

    /** 保存中。转屏重建后新页面要知道这件事，不然「保存」能再按一次。 */
    var saving: Boolean = false

    /**
     * 保存结束的回调，true = 已经写进相册。
     *
     * 保存跑在发起那次 Activity 的线程池上：保存途中转屏，旧实例已经销毁，
     * 结果必须交给当前活着的实例去弹提示、关页面，否则用户会停在一个
     * 永远灰着的「处理中…」上。
     */
    var onSaveFinished: ((Boolean) -> Unit)? = null
}