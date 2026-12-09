package com.foodcam

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel

/**
 * 调色页的跨配置状态。
 *
 * 转屏会重建 Activity，没有这个就得重新解码一遍 1200 长边的图，
 * 中间白闪一下很明显。原始图和当前渲染结果都放这里，重建后直接用。
 *
 * 只活到 Activity 真正结束（不是转屏），onDestroy 里自己清。
 */
class EditViewModel : ViewModel() {
    var original: Bitmap? = null
    var rendered: Bitmap? = null
    var presetId: String? = null
    var strength: Float = -1f

    /** 保存中。转屏重建后新页面要知道这件事，不然「保存」能再按一次。 */
    var saving: Boolean = false
}
