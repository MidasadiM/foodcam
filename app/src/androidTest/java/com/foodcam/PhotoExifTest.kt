package com.foodcam

import android.graphics.Bitmap
import android.graphics.Color
import android.location.Location
import android.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/** EXIF 写入 → 重新压缩 → copyToFile 往返测试，防止 GPS/机型在成片链路里再次丢失。 */
@RunWith(AndroidJUnit4::class)
class PhotoExifTest {

    private fun writeJpeg(file: File, color: Int) {
        val bmp = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        bmp.recycle()
    }

    @Test
    fun copyToFile_preservesGpsAndCameraFields() {
        val dir = File(System.getProperty("java.io.tmpdir") ?: "/data/local/tmp", "fc_exif_test")
        dir.mkdirs()
        val source = File(dir, "source.jpg")
        val dest = File(dir, "dest.jpg")
        writeJpeg(source, Color.RED)
        writeJpeg(dest, Color.BLUE)

        val loc = Location("test").apply {
            latitude = 22.5431
            longitude = 114.0579
            altitude = 12.5
            time = 1_797_392_139_448L
        }
        val meta = PhotoExif.Meta(
            iso = 200,
            exposureNanos = 10_000_000L,
            fNumber = 1.8f,
            focalLengthMm = 5.4f,
            focalLength35mm = 24
        )
        PhotoExif.tagCapture(source.absolutePath, meta, loc)
        PhotoExif.copyToFile(dest.absolutePath, source.absolutePath, null)

        val src = ExifInterface(source.absolutePath)
        val out = ExifInterface(dest.absolutePath)
        assertNotNull(src.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
        assertEquals(
            src.getAttribute(ExifInterface.TAG_GPS_LATITUDE),
            out.getAttribute(ExifInterface.TAG_GPS_LATITUDE)
        )
        assertEquals(
            src.getAttribute(ExifInterface.TAG_GPS_LONGITUDE),
            out.getAttribute(ExifInterface.TAG_GPS_LONGITUDE)
        )
        assertEquals("N", out.getAttribute(ExifInterface.TAG_GPS_LATITUDE_REF))
        assertEquals("E", out.getAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF))
        assertEquals("200", out.getAttribute(ExifInterface.TAG_ISO))
        assertEquals("24", out.getAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM))
        assertEquals("FoodCam", out.getAttribute(ExifInterface.TAG_SOFTWARE))
        assertEquals(
            ExifInterface.ORIENTATION_NORMAL.toString(),
            out.getAttribute(ExifInterface.TAG_ORIENTATION)
        )

        source.delete()
        dest.delete()
    }

    @Test
    fun copyToFile_stripPrivateRemovesGpsAndCameraFields() {
        val dir = File(System.getProperty("java.io.tmpdir") ?: "/data/local/tmp", "fc_exif_test")
        dir.mkdirs()
        val source = File(dir, "source_strip.jpg")
        val dest = File(dir, "dest_strip.jpg")
        writeJpeg(source, Color.RED)
        writeJpeg(dest, Color.BLUE)

        val loc = Location("test").apply {
            latitude = 22.5431
            longitude = 114.0579
            time = 1_797_392_139_448L
        }
        val meta = PhotoExif.Meta(200, 10_000_000L, 1.8f, 5.4f, 24)
        PhotoExif.tagCapture(source.absolutePath, meta, loc)
        PhotoExif.copyToFile(dest.absolutePath, source.absolutePath, loc, stripPrivate = true)

        val out = ExifInterface(dest.absolutePath)
        assertEquals(null, out.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
        assertEquals(null, out.getAttribute(ExifInterface.TAG_MODEL))
        assertEquals(null, out.getAttribute(ExifInterface.TAG_ISO))
        assertEquals(null, out.getAttribute(ExifInterface.TAG_SOFTWARE))
        assertEquals(
            ExifInterface.ORIENTATION_NORMAL.toString(),
            out.getAttribute(ExifInterface.TAG_ORIENTATION)
        )
        assertNotNull(out.getAttribute(ExifInterface.TAG_DATETIME))

        source.delete()
        dest.delete()
    }
}