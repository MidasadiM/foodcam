package com.foodcam

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.media.ExifInterface
import kotlin.math.max

/**
 * 刚拍的那张 jpg：出预览位图 / 直接存进相册。
 *
 * 解码这一段是从 EditActivity.decode 原样搬过来的（EXIF 方向 → 按拍摄比例裁 → 缩到上限），
 * 只去掉「用户手转的角度」「用户手裁的比例」两件事——刚拍完还没进调色页，这两位本来就是 0 和 null。
 * 调色参数也取调色页一进来时的默认值（preset × 上次强度 + 上次的锐化开关），
 * 所以「拍摄页点保存」和「进调色页什么都不动点保存」得到的是同一张图，不会一处浓一处淡。
 */
object ShotExport {

    /** 保存时的最长边，和调色页保持一致，改一处要同步另一处。 */
    const val SAVE_MAX = 4096

    /** 锐化强度上限，和 ColorPipeline.SHARPEN_MAX 一致。 */
    private const val SHARPEN_MAX = ColorPipeline.SHARPEN_MAX

    fun load(context: Context, path: String, aspect: CaptureAspect?, maxSize: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        val longest = max(bounds.outWidth, bounds.outHeight)
        while (longest / (sample * 2) >= maxSize) {
            sample *= 2
        }

        val decoded = BitmapFactory.decodeFile(
            path,
            BitmapFactory.Options().apply { inSampleSize = sample }
        ) ?: return null

        val oriented = ImageTransforms.applyExif(decoded, path)
        if (oriented !== decoded) decoded.recycle()

        // 和取景器同一个尺寸来源，全屏成片的比例才不会和取景框差几个百分点
        val cropped = if (aspect != null) {
            oriented.cropToAspect(WindowSize.shortOverLong(context, aspect))
        } else {
            oriented
        }
        if (cropped !== oriented) oriented.recycle()

        val scale = maxSize.toFloat() / max(cropped.width, cropped.height)
        if (scale >= 1f) return cropped

        val scaled = Bitmap.createScaledBitmap(
            cropped,
            (cropped.width * scale).toInt().coerceAtLeast(1),
            (cropped.height * scale).toInt().coerceAtLeast(1),
            true
        )
        if (scaled !== cropped) cropped.recycle()
        return scaled
    }

    /**
     * 解码 + 调色 + 写相册。返回落地的 uri，失败返回 null。
     *
     * [baseAdjust] 是滤镜参数的替换值：调色板手调的对比/饱和要在「滤镜自己的参数」之上
     * 再叠一层（见 Prefs.tuned），由调用方算好传进来；不传就是滤镜原样。
     */
    fun save(
        context: Context,
        path: String,
        aspect: CaptureAspect?,
        preset: FoodPreset,
        strength: Float,
        sharpenPercent: Int,
        displayName: String,
        stripPrivate: Boolean = false,
        baseAdjust: ColorPipeline.Adjust? = null,
        liveVideo: java.io.File? = null
    ): Uri? {
        val full = load(context, path, aspect, SAVE_MAX) ?: return null
        val adjust = ColorPipeline.blend(baseAdjust ?: preset.adjust, strength)
            .copy(sharpen = SHARPEN_MAX * sharpenPercent.coerceIn(0, 100) / 100f)
        val out = ColorPipeline.apply(full, adjust)
        full.recycle()
        // sourcePath 交给它去把原图的 EXIF（机型 / ISO / 快门 / 光圈 / 位置）抄回来；
        // liveVideo 交给它把这段 mp4 合进 JPEG 尾部，合成一张动态照片
        val uri = ImageStore.saveJpeg(context, out, displayName, path, stripPrivate, liveVideo)
        out.recycle()
        return uri
    }
}
