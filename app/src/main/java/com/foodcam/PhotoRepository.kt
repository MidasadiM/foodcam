package com.foodcam

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore

/**
 * 从 MediaStore 里读本 App 自己存进 Pictures/食光 的照片。
 *
 * 不申请 READ_MEDIA_IMAGES：minSdk 29 下，App 对自己创建的媒体文件本来就有访问权。
 * 万一读不到（系统限制、重装后归属变了、厂商魔改），返回 Denied，UI 显示空状态，不崩。
 *
 * 分页用 ContentResolver.query 的 QUERY_ARG_OFFSET / QUERY_ARG_LIMIT（API 26 起有），
 * 不再"一次读 300 条然后截断"——那样第 301 张以后的照片在 App 里等于不存在。
 */
object PhotoRepository {

    data class Photo(val uri: Uri, val name: String, val dateAdded: Long)

    sealed class Result {
        /** photos 是这一页，hasMore 表示后面还有 */
        data class Ok(val photos: List<Photo>, val hasMore: Boolean) : Result()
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

    // IS_PENDING=1 是"还没写完"的行，正常看不到，但进程被杀会留下半截记录，别列出来
    private const val SELECTION = "(${MediaStore.Images.Media.RELATIVE_PATH} = ?" +
        " OR ${MediaStore.Images.Media.RELATIVE_PATH} = ?)" +
        " AND (${MediaStore.Images.Media.IS_PENDING} = 0" +
        " OR ${MediaStore.Images.Media.IS_PENDING} IS NULL)"

    private val SORT = "${MediaStore.Images.Media.DATE_ADDED} DESC"

    private fun args() = arrayOf(FOLDER_PATHS[0], FOLDER_PATHS[1])

    /** 总共多少张。只取 _ID 一列，用于读数条，不参与列表内容。 */
    fun count(context: Context): Int {
        return try {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Images.Media._ID),
                SELECTION,
                args(),
                SORT
            )?.use { c -> c.count } ?: 0
        } catch (t: Throwable) {
            0
        }
    }

    /** 读第 [offset] 起的 [pageSize] 张。 */
    fun loadPage(context: Context, offset: Int, pageSize: Int): Result {
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_ADDED
        )
        // 多要一条用来判断"后面还有没有"，不然只能靠总数猜，删了照片以后会多出一次空请求
        val query = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, SELECTION)
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args())
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, SORT)
            putInt(ContentResolver.QUERY_ARG_LIMIT, pageSize + 1)
            putInt(ContentResolver.QUERY_ARG_OFFSET, offset.coerceAtLeast(0))
        }

        val photos = ArrayList<Photo>(pageSize)
        var hasMore = false

        return try {
            val cursor: Cursor? = context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                query,
                null
            )
            cursor?.use { c ->
                while (c.moveToNext()) {
                    if (photos.size >= pageSize) {
                        hasMore = true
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
            } ?: return Result.Denied("查询相册返回空")
            Result.Ok(photos, hasMore)
        } catch (t: SecurityException) {
            Result.Denied("没有读取相册的权限")
        } catch (t: Throwable) {
            Result.Denied(t.message ?: "读相册失败")
        }
    }

    /**
     * 一次性读 [limit] 张（旧的入口，单元测试和"只想要一页"的场景还在用）。
     */
    fun load(context: Context, limit: Int = 300): Result {
        return loadPage(context, 0, limit)
    }
}