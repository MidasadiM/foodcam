package com.foodcam

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.TimeZone

/**
 * OPPO 相册会因为缺 `OffsetTimeOriginal` 把本地时间当 UTC 再加 8 小时，
 * 16:22 的照片显示成次日 00:22。这里把时间写法的几条规矩钉住。
 */
class ExifTimeTest {

    private val shanghai = TimeZone.getTimeZone("Asia/Shanghai")

    @Test
    fun localStampKeepsWallClockTime() {
        // 2026-12-17 16:22:34 +08:00
        assertEquals("2026:12:17 16:22:34", ExifTime.localStamp(1797495754000L, shanghai))
    }

    @Test
    fun offsetTextIsPlusEightForChina() {
        assertEquals("+08:00", ExifTime.offsetText(1797495754000L, shanghai))
    }

    @Test
    fun offsetTextHandlesHalfHourZones() {
        assertEquals("+05:30", ExifTime.offsetText(1797495754000L, TimeZone.getTimeZone("Asia/Kolkata")))
    }

    @Test
    fun offsetTextHandlesNegativeOffsets() {
        assertEquals("-05:00", ExifTime.offsetText(1797495754000L, TimeZone.getTimeZone("America/New_York")))
    }

    @Test
    fun gpsDateTimeIsUtcNotLocal() {
        // 本地 2026-12-17 03:00 拍的照片，UTC 还是前一天 19:00
        val time = 1797447600000L
        assertEquals("2026:12:16", ExifTime.utcDate(time))
        assertEquals("19:00:00", ExifTime.utcTime(time))
    }
}
