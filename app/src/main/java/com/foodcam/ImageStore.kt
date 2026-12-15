package com.foodcam

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import java.io.File

/**
 * 把处理后的图写进系统相册。minSdk 29，所以不需要 WRITE_EXTERNAL_STORAGE。
 */
object ImageStore {

    private const val FOLDER = "Pictures/食光"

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
    fun overwrite(context: Context, uri: Uri, bitmap: Bitmap, sourcePath: String? = null): Boolean {
        val resolver = context.contentResolver
        return try {
            val out = resolver.openOutputStream(uri, "wt") ?: return false
            out.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            // 重压会把原图的 EXIF 抹掉，机型 / ISO / 快门 / 光圈 / 位置靠这里补回来
            PhotoExif.copyInto(context, uri, sourcePath, PhotoExif.lastLocation())
            true
        } catch (t: Throwable) {
            false
        }
    }

    fun saveJpeg(
        context: Context,
        bitmap: Bitmap,
        displayName: String,
        sourcePath: String? = null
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

        return try {
            val stream = resolver.openOutputStream(uri)
            if (stream == null) {
                resolver.delete(uri, null, null)
                return null
            }
            stream.use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
            }

            PhotoExif.copyInto(context, uri, sourcePath, PhotoExif.lastLocation())
            val done = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }
            resolver.update(uri, done, null, null)
            uri
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }
}
