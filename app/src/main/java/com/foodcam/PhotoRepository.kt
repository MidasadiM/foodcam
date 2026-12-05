package com.foodcam

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore

/**
 * 从 MediaStore 里读本 App 自己存进 Pictures/食光 的照片。
 *
 * 不申请 READ_MEDIA_IMAGES：minSdk 29 下，App 对自己创建的媒体文件本来就有访问权。
 * 万一读不到（系统限制、重装后归属变了、厂商魔改），返回 Denied，UI 显示空状态，不崩。
 */
object PhotoRepository {

    data class Photo(val uri: Uri, val name: String, val dateAdded: Long)

    sealed class Result {
        data class Ok(val photos: List<Photo>) : Result()
        data class Denied(val reason: String) : Result()
    }

    private const val FOLDER = "Pictures/食光"

    fun load(context: Context, limit: Int = 300): Result {
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_ADDED
        )
        val selection = "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
        val args = arrayOf("$FOLDER%")
        val sort = "${MediaStore.Images.Media.DATE_ADDED} DESC"

        val photos = ArrayList<Photo>()

        return try {
            val cursor = context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                args,
                sort
            ) ?: return Result.Denied("查询相册返回空")

            cursor.use { c ->
                while (c.moveToNext() && photos.size < limit) {
                    val id = c.getLong(0)
                    photos += Photo(
                        uri = ContentUris.withAppendedId(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            id
                        ),
                        name = c.getString(1).orEmpty(),
                        dateAdded = c.getLong(2)
                    )
                }
            }
            Result.Ok(photos)
        } catch (t: SecurityException) {
            Result.Denied("没有读取相册的权限")
        } catch (t: Throwable) {
            Result.Denied(t.message ?: "读相册失败")
        }
    }
}
