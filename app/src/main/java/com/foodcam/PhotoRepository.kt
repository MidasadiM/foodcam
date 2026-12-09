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
        data class Ok(val photos: List<Photo>, val total: Int) : Result()
        data class Denied(val reason: String) : Result()
    }

    private const val FOLDER = "Pictures/食光"

    /**
     * IS_PENDING = 0 这一条是必须的：写到一半进程被杀，条目会一直是 pending。
     * 别家 App 看不到，但自己看得到——网格里会多一张打不开的空图。
     */
    private val selection = "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?" +
        " AND ${MediaStore.Images.Media.IS_PENDING} = 0"
    private val args = arrayOf("$FOLDER%")

    fun load(context: Context, limit: Int = 300): Result {
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_ADDED
        )
        val sort = "${MediaStore.Images.Media.DATE_ADDED} DESC"

        val photos = ArrayList<Photo>()
        var truncated = false

        return try {
            val cursor = context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                args,
                sort
            ) ?: return Result.Denied("查询相册返回空")

            cursor.use { c ->
                while (c.moveToNext()) {
                    // 网格只装前 limit 张，后面还有的话记一笔，好去查总数
                    if (photos.size >= limit) {
                        truncated = true
                        break
                    }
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

            // 没截断就是全部，不用再查一次；截断了才去数
            val total = if (truncated) count(context) ?: photos.size else photos.size
            Result.Ok(photos, total)
        } catch (t: SecurityException) {
            Result.Denied("没有读取相册的权限")
        } catch (t: Throwable) {
            Result.Denied(t.message ?: "读相册失败")
        }
    }

    /**
     * 总数。网格只加载前 [limit] 条，拿 photos.size 当总数的话
     * 拍到 300 张以后那个数字就不动了。读不到就返回 null，界面退回 photos.size。
     */
    fun count(context: Context): Int? = runCatching {
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Images.Media._ID),
            selection,
            args,
            null
        )?.use { it.count }
    }.getOrNull()
}
