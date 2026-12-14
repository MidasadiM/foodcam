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
        /** photos 最多 limit 条，total 是真实张数，计数文案要用它 */
        data class Ok(val photos: List<Photo>, val total: Int) : Result()
        data class Denied(val reason: String) : Result()
    }

    private const val FOLDER = "Pictures/食光"

    /**
     * MediaStore 的 RELATIVE_PATH 通常带尾斜杠，但历史记录里两种写法都出现过，
     * 所以两个都认。
     *
     * 不能用 `LIKE 'Pictures/食光%'`：那会把 `Pictures/食光备份/` 这类同前缀目录
     * 的照片一并算进来，列表里就会混进不属于这个 App 的图。
     */
    private val FOLDER_PATHS = arrayOf("$FOLDER/", FOLDER)

    fun load(context: Context, limit: Int = 300): Result {
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_ADDED
        )
        // IS_PENDING=1 是"还没写完"的行，正常看不到，但进程被杀会留下半截记录，别列出来
        val selection = "(${MediaStore.Images.Media.RELATIVE_PATH} = ?" +
            " OR ${MediaStore.Images.Media.RELATIVE_PATH} = ?)" +
            " AND (${MediaStore.Images.Media.IS_PENDING} = 0" +
            " OR ${MediaStore.Images.Media.IS_PENDING} IS NULL)"
        val args = arrayOf(FOLDER_PATHS[0], FOLDER_PATHS[1])
        val sort = "${MediaStore.Images.Media.DATE_ADDED} DESC"

        val photos = ArrayList<Photo>()
        var total = 0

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
                    total++
                    if (photos.size >= limit) continue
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
            Result.Ok(photos, total)
        } catch (t: SecurityException) {
            Result.Denied("没有读取相册的权限")
        } catch (t: Throwable) {
            Result.Denied(t.message ?: "读相册失败")
        }
    }
}
