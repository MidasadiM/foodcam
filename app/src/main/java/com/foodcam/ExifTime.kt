package com.foodcam

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * EXIF 里的时间写法。
 *
 * 两条规矩，都是照着系统相机（OPPO 原生相机）的实拍样张抄的：
 * - `DateTimeOriginal` 写本地时间，并且必须带 `OffsetTimeOriginal`（形如 `+08:00`）。
 *   不带这个偏移量时，OPPO 相册会把本地时间当成 UTC 再加 8 小时，16:22 拍的照片会显示成次日 00:22。
 * - `GPSTimeStamp` / `GPSDateStamp` 按规范写 UTC，写本地时间同样会错。
 */
object ExifTime {

    private const val PATTERN_DATE = "yyyy:MM:dd"
    private const val PATTERN_TIME = "HH:mm:ss"

    /** 本地时间字符串，形如 "2026:12:17 16:22:34"。 */
    fun localStamp(time: Long, zone: TimeZone = TimeZone.getDefault()): String =
        formatter("$PATTERN_DATE $PATTERN_TIME", zone).format(Date(time))

    /** UTC 日期字符串，形如 "2026:12:17"，给 GPSDateStamp 用。 */
    fun utcDate(time: Long): String = formatter(PATTERN_DATE, TimeZone.getTimeZone("UTC")).format(Date(time))

    /** UTC 时分秒，给 GPSTimeStamp 用。 */
    fun utcTime(time: Long): String = formatter(PATTERN_TIME, TimeZone.getTimeZone("UTC")).format(Date(time))

    /** 时区偏移，形如 "+08:00" / "-05:00" / "+05:30"。 */
    fun offsetText(time: Long, zone: TimeZone = TimeZone.getDefault()): String {
        val totalMinutes = zone.getOffset(time) / 60_000
        val sign = if (totalMinutes < 0) "-" else "+"
        val abs = kotlin.math.abs(totalMinutes)
        return String.format(Locale.US, "%s%02d:%02d", sign, abs / 60, abs % 60)
    }

    private fun formatter(pattern: String, zone: TimeZone): SimpleDateFormat =
        SimpleDateFormat(pattern, Locale.US).apply { timeZone = zone }
}
