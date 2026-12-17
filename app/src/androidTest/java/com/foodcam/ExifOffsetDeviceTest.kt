package com.foodcam

import android.graphics.Bitmap
import android.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 真机上跑一遍成片 EXIF 写入：OPPO 相册会把缺 `OffsetTimeOriginal` 的本地时间当 UTC 再加 8 小时，
 * 所以这里必须真的把标签写进文件、再从文件读回来，而不是只测字符串拼接。
 */
@RunWith(AndroidJUnit4::class)
class ExifOffsetDeviceTest {

    @Test
    fun captureWritesOffsetTimeOriginalAndAsciiModel() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "exif_probe.jpg")
        if (file.exists()) file.delete()
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        file.outputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
        }
        bmp.recycle()

        PhotoExif.tagCapture(
            file.absolutePath,
            PhotoExif.Meta(iso = 200, exposureNanos = 10_000_000L, fNumber = 1.8f, focalLengthMm = 8.67f, focalLength35mm = 23),
            null
        )

        val exif = ExifInterface(file.absolutePath)
        val offset = exif.getAttribute("OffsetTimeOriginal")
        val stamp = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
        val model = exif.getAttribute(ExifInterface.TAG_MODEL)

        assertNotNull("OffsetTimeOriginal 没写进去", offset)
        assertEquals(ExifTime.offsetText(System.currentTimeMillis()), offset)
        assertNotNull(stamp)
        // 本地时间必须和此刻一致，不能再被当成 UTC 平移
        val expected = SimpleDateFormat("yyyy:MM:dd HH:mm", Locale.US).format(Date())
        assertTrue("DateTimeOriginal=$stamp 与本地时间 $expected 不一致", stamp!!.startsWith(expected))
        assertNotNull(model)
        assertTrue("机型里还有非 ASCII：$model", model!!.all { it.code in 0x20..0x7E })
        file.delete()
    }
}
