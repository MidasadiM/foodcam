package com.foodcam

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore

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

    fun saveJpeg(context: Context, bitmap: Bitmap, displayName: String): Uri? {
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
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }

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
