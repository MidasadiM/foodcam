package com.foodcam

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 把处理后的图写进系统相册。minSdk 29，所以不需要 WRITE_EXTERNAL_STORAGE。
 */
object ImageStore {

    private const val FOLDER = "Pictures/食光"

    /**
     * 生成对用户直接明了的文件名主体：`FoodCam_YYYYMMDD_HHmmss`。
     * burst 场景 index > 1 时追加 `_2`、`_3`。
     */
    fun baseName(timestamp: Long = System.currentTimeMillis(), index: Int = 0): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(timestamp))
        return "FoodCam_$stamp" + if (index > 1) "_$index" else ""
    }

    /**
     * 在 [baseName] 基础上检查相册里是否已有同名文件，冲突时追加 `_2`、`_3`。
     */
    fun newDisplayName(context: Context, timestamp: Long = System.currentTimeMillis(), index: Int = 0): String {
        val base = baseName(timestamp, index)
        var candidate = "$base.jpg"
        var n = 2
        while (nameExists(context, candidate)) {
            candidate = "${base}_$n.jpg"
            n++
        }
        return candidate
    }

    private fun nameExists(context: Context, displayName: String): Boolean {
        val selection = "${MediaStore.Images.Media.DISPLAY_NAME} = ?" +
            " AND (${MediaStore.Images.Media.RELATIVE_PATH} = ? OR ${MediaStore.Images.Media.RELATIVE_PATH} = ?)"
        val args = arrayOf(displayName, "$FOLDER/", FOLDER)
        return runCatching {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Images.Media._ID),
                selection,
                args,
                null
            )?.use { it.moveToFirst() } ?: false
        }.getOrDefault(false)
    }

    /**
     * 删除上次进程被杀后残留的 pending 记录。
     *
     * 正常保存会把 IS_PENDING 改回 0；这里只清本目录、超过 [maxAgeMillis]
     * 还没完成的记录，避免误删正在保存的图片。
     */
    fun sweepStalePending(context: Context, maxAgeMillis: Long = 15_000L) {
        val cutoffSeconds = System.currentTimeMillis() / 1000 - maxAgeMillis / 1000
        // 只认本目录，而且用等值不用 LIKE：'Pictures/食光%' 会连带
        // 'Pictures/食光备份/' 一类同前缀目录，删到别人的半截记录。
        val selection = "(${MediaStore.Images.Media.RELATIVE_PATH} = ?" +
            " OR ${MediaStore.Images.Media.RELATIVE_PATH} = ?)" +
            " AND ${MediaStore.Images.Media.IS_PENDING} = 1" +
            " AND ${MediaStore.Images.Media.DATE_ADDED} < ?"
        val args = arrayOf("$FOLDER/", FOLDER, cutoffSeconds.toString())
        runCatching {
            context.contentResolver.delete(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                selection,
                args
            )
        }
    }

    /**
     * 把用户从系统相册挑的那张原样收进 Pictures/食光。
     *
     * 不重新编码：拷的是原始字节，像素和 EXIF 都不动。这么做的原因是导入链路的语义——
     * 「我选了这张图，它就是我的照片了」，哪怕后面在调色页点了取消，它也还在相册里，
     * 而不是像以前那样只在 cache 里留个临时文件、退出就没了。
     */
    fun importFromFile(context: Context, file: File, displayName: String): Uri? {
        if (!file.exists() || file.length() <= 0) return null
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, FOLDER)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return null
        return try {
            val out = resolver.openOutputStream(uri)
            if (out == null) {
                resolver.delete(uri, null, null)
                return null
            }
            out.use { target -> file.inputStream().use { it.copyTo(target) } }
            resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) },
                null,
                null
            )
            uri
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    /**
     * 覆盖已经写进相册的某一张（导入后调完色存回原条目，不产生第二张）。
     *
     * 用 "wt" 截断打开：默认 "w" 在某些实现上是接着写，图会变成"新图 + 旧图尾巴"。
     */
    fun overwrite(context: Context, uri: Uri, bitmap: Bitmap, sourcePath: String? = null, stripPrivate: Boolean = false): Boolean {
        val resolver = context.contentResolver
        val tmp = File(context.cacheDir, "save_${System.currentTimeMillis()}.jpg")
        return try {
            FileOutputStream(tmp).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)) return false
            }
            PhotoExif.copyToFile(tmp.absolutePath, sourcePath, PhotoExif.lastLocation(), stripPrivate)
            val out = resolver.openOutputStream(uri, "wt") ?: return false
            out.use { target ->
                tmp.inputStream().use { it.copyTo(target) }
            }
            true
        } catch (t: Throwable) {
            false
        } finally {
            runCatching { tmp.delete() }
        }
    }

    /**
     * 先在缓存里压成一张完整 JPEG 并把 EXIF 写到文件路径上，再整段拷进 MediaStore。
     *
     * 以前直接拿 MediaStore 的 FileDescriptor 交给 android.media.ExifInterface 改 EXIF，
     * 部分机型会把 APP1 段长度/内容写坏——系统相册缩略图还能靠容错显示，但点开原图时
     * BitmapFactory 直接解码失败（"这张图读不出来"）。走本地文件路径写 EXIF 就没这问题。
     */
    fun saveJpeg(
        context: Context,
        bitmap: Bitmap,
        displayName: String,
        sourcePath: String? = null,
        stripPrivate: Boolean = false,
        liveVideo: File? = null
    ): Uri? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, FOLDER)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return null

        val tmp = File(context.cacheDir, "save_${System.currentTimeMillis()}.jpg")
        return try {
            FileOutputStream(tmp).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)) {
                    resolver.delete(uri, null, null)
                    return null
                }
            }
            PhotoExif.copyToFile(tmp.absolutePath, sourcePath, PhotoExif.lastLocation(), stripPrivate)
            // 实况：在「已经把 EXIF 写完、还没进相册」这一步把 mp4 合进去。
            // 放在 copyToFile 之后是有原因的——EXIF 那一步会重写 APP1 段，
            // 先合视频再写 EXIF 有可能把刚插进去的 XMP 段挤掉或写坏。
            // 合失败（返回值 false）就按普通照片存：宁可少一段视频，不能把这张照片也弄丢。
            if (liveVideo != null && liveVideo.isFile && liveVideo.length() > 0) {
                MotionPhoto.attach(tmp, liveVideo)
            }
            val stream = resolver.openOutputStream(uri)
            if (stream == null) {
                resolver.delete(uri, null, null)
                return null
            }
            stream.use { out -> tmp.inputStream().use { it.copyTo(out) } }
            val done = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }
            resolver.update(uri, done, null, null)
            uri
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            null
        } finally {
            runCatching { tmp.delete() }
        }
    }
}
