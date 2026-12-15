package com.foodcam

import android.content.Context
import java.io.File

/**
 * 拍完和导入的照片，在真正存进相册前都先落成 cache 里的临时 jpg。
 *
 * 这些文件以前没人删：一张 3–8MB，拍一百张就是几百兆，只有系统自己清缓存才会掉。
 * 现在两头都堵上——调色页退出（保存或取消）就删，启动时再扫一遍捞进程被杀留下的。
 */
object TempFiles {

    private const val SHOT_PREFIX = "shot_"
    private const val IMPORT_PREFIX = "import_"
    private const val SUFFIX = ".jpg"

    /** 只扫一小时以前的。万一有个页面正等着用，它的文件一定是新的。 */
    private const val STALE_MS = 60L * 60 * 1000

    fun newShot(context: Context): File = newFile(context, SHOT_PREFIX)

    fun newImport(context: Context): File = newFile(context, IMPORT_PREFIX)

    private fun newFile(context: Context, prefix: String): File =
        File(context.cacheDir, "$prefix${System.currentTimeMillis()}$SUFFIX")

    /**
     * 路径是不是我们自己的临时文件。是就返回 File，不是（比如系统相册里的图）返回 null。
     * 删除前必须过这一道，免得把用户的原图删了。
     */
    fun owned(context: Context, path: String?): File? = runCatching {
        if (path.isNullOrBlank()) return null
        val file = File(path)
        if (!isTempName(file.name)) return null
        val parent = file.parentFile ?: return null
        if (parent.canonicalFile == context.cacheDir.canonicalFile) file else null
    }.getOrNull()

    fun delete(file: File?) {
        if (file == null) return
        runCatching { if (file.isFile) file.delete() }
    }

    /** 启动时扫一遍，清掉上次崩溃留下的孤儿文件。 */
    fun sweep(context: Context) {
        val now = System.currentTimeMillis()
        runCatching {
            context.cacheDir.listFiles()?.forEach { file ->
                if (!isTempName(file.name)) return@forEach
                val modified = file.lastModified()
                if (modified > 0 && now - modified > STALE_MS) file.delete()
            }
        }
        sweepUpdates(context, now)
    }

    /**
     * 更新包也归这里收。
     *
     * 以前 cache/update 只进不出：每装一版留一个 10MB 的 apk，下载中途退出还会多一个
     * .part 半截文件。安装器只在拉起那一刻读这个文件，装完就没用了，所以统一按
     * 一小时以上的旧文件清掉。
     */
    private fun sweepUpdates(context: Context, now: Long) {
        runCatching {
            File(context.cacheDir, "update").listFiles()?.forEach { file ->
                val modified = file.lastModified()
                if (modified > 0 && now - modified > STALE_MS) file.delete()
            }
        }
    }

    private fun isTempName(name: String): Boolean =
        name.endsWith(SUFFIX) &&
            (name.startsWith(SHOT_PREFIX) || name.startsWith(IMPORT_PREFIX))
}
