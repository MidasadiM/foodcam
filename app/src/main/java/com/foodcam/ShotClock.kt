package com.foodcam

import kotlin.random.Random

/**
 * 一张照片"算在哪一刻"。
 *
 * 正常情况就是拍摄那一刻；打开彩蛋「混乱时序」后，拍摄时间被随机丢到未来七天内
 * （照片 EXIF 的时间、文件名里的时间戳都跟着它走，相册里按时间排出来就会乱序）。
 *
 * 时间只在这一个地方算：EXIF 写在这里，落盘命名再从 EXIF 读回来（[nameTime]），
 * 这样调色页、编辑页、连拍各条路径都不会各自算一遍又算出不一样的数。
 */
object ShotClock {

    /** 混乱时序的时间窗口：未来七天。 */
    const val WINDOW_MS = 7L * 24 * 60 * 60 * 1000

    /** 拍摄时间：开启混乱时序时往后随机跳 0 ~ 7 天。 */
    fun captureTime(now: Long, chaos: Boolean, random: Random = Random.Default): Long =
        if (chaos) now + random.nextLong(WINDOW_MS + 1) else now

    /**
     * 落盘命名用的时间：开启混乱时序时取这张图 EXIF 里的拍摄时间，
     * 拍出来是"未来"的照片，文件名也就是那个未来时间。
     */
    fun nameTime(prefs: Prefs, sourcePath: String?): Long =
        if (prefs.chaosTime) {
            PhotoExif.sourceTime(sourcePath) ?: System.currentTimeMillis()
        } else {
            System.currentTimeMillis()
        }
}
