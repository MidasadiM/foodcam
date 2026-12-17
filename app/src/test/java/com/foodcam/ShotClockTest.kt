package com.foodcam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * 彩蛋「混乱时序」：开启后拍摄时间被随机丢到未来七天内。
 * 这个函数是唯一算时间的地方，钉住它就不会出现文件名和 EXIF 打架。
 */
class ShotClockTest {

    private val now = 1797495754000L // 2026-12-17 16:22:34 +08:00

    @Test
    fun chaosOffKeepsRealCaptureTime() {
        assertEquals(now, ShotClock.captureTime(now, chaos = false, Random(1)))
    }

    @Test
    fun chaosOnAlwaysLandsWithinNextSevenDays() {
        val random = Random(42)
        repeat(200) {
            val time = ShotClock.captureTime(now, chaos = true, random)
            assertTrue("$time 应该在未来七天内", time >= now && time <= now + ShotClock.WINDOW_MS)
        }
    }

    @Test
    fun chaosOnActuallyJumpsAround() {
        // 只往后挪 0 毫秒也算"落在窗口里"，但那样等于没开，得确认真的会跳
        val random = Random(7)
        val times = List(20) { ShotClock.captureTime(now, chaos = true, random) }
        assertEquals(20, times.toSet().size)
        assertTrue(times.any { it - now > 24L * 60 * 60 * 1000 })
    }

    @Test
    fun windowIsSevenDays() {
        assertEquals(7L * 24 * 60 * 60 * 1000, ShotClock.WINDOW_MS)
    }
}
