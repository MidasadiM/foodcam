package com.foodcam

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 实况照片的封装。
 *
 * 这一层最怕的是「写出来的东西自己认不回」，所以每个用例都按「写完再用自己的解析器读回来」验，
 * 顺便钉住两个不能丢的字段：GCamera:MicroVideoOffset（老实现）和 Item:Semantic="MotionPhoto"（新实现）。
 */
class MotionPhotoTest {

    /** 最小可用的 JPEG 头尾：SOI + 一小段 + EOI，够验插入位置。 */
    private val jpegBytes = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(),
        0xFF.toByte(), 0xDA.toByte(), 1, 2, 3, 4, 5,
        0xFF.toByte(), 0xD9.toByte()
    )

    private val videoBytes = ByteArray(4096) { (it % 251).toByte() }

    private lateinit var dir: File

    @org.junit.Before
    fun setUp() {
        dir = Files.createTempDirectory("motion").toFile()
    }

    @org.junit.After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun jpegFile(): File = File(dir, "shot.jpg").apply { writeBytes(jpegBytes) }

    private fun videoFile(): File = File(dir, "live.mp4").apply { writeBytes(videoBytes) }

    /** 合成完：还是 JPEG 头、视频整段在尾、两个关键字段都在。 */
    @Test
    fun attachWritesXmpAndVideo() {
        val jpeg = jpegFile()
        val video = videoFile()

        assertTrue(MotionPhoto.attach(jpeg, video))

        val merged = jpeg.readBytes()
        assertEquals(0xFF.toByte(), merged[0])
        assertEquals(0xD8.toByte(), merged[1])
        // 原来那张图的字节必须还在（除了被顶走的 SOI）
        val originalTail = jpegBytes.copyOfRange(2, jpegBytes.size)
        val tailWithoutVideo = merged.copyOfRange(merged.size - videoBytes.size - originalTail.size, merged.size - videoBytes.size)
        assertArrayEquals(originalTail, tailWithoutVideo)
        // 视频整段原样贴在最后
        assertArrayEquals(videoBytes, merged.copyOfRange(merged.size - videoBytes.size, merged.size))

        val text = String(merged, Charsets.ISO_8859_1)
        assertTrue(text.contains("GCamera:MicroVideoOffset=\"${videoBytes.size}\""))
        assertTrue(text.contains("Item:Semantic=\"MotionPhoto\""))
        assertTrue(text.contains("Item:Length=\"${videoBytes.size}\""))
        // 主图那条的 Length 固定 0，不能被误认成视频长度
        assertTrue(text.contains("Item:Semantic=\"Primary\" Item:Length=\"0\""))
    }

    /** 写出来的东西自己的解析器要认：长度对得上、isMotion 为真。 */
    @Test
    fun attachThenParseRoundTrip() {
        val jpeg = jpegFile()
        assertTrue(MotionPhoto.attach(jpeg, videoFile()))

        assertTrue(MotionPhoto.isMotion(jpeg))
        val size = jpeg.length()
        val tail = jpeg.inputStream().use { input ->
            input.channel.position(size - minOf(size, 128L * 1024))
            val bytes = ByteArray(minOf(size, 128L * 1024).toInt())
            var read = 0
            while (read < bytes.size) {
                val n = input.read(bytes, read, bytes.size - read)
                if (n <= 0) break
                read += n
            }
            bytes
        }
        assertEquals(videoBytes.size.toLong(), MotionPhoto.videoLength(tail, size))
    }

    /** 普通照片（没有 XMP）不能被当成实况。 */
    @Test
    fun plainJpegIsNotMotion() {
        val jpeg = jpegFile()
        assertFalse(MotionPhoto.isMotion(jpeg))
        assertNull(MotionPhoto.videoLength(jpeg.readBytes(), jpeg.length()))
    }

    /** 视频不在：返回 false，且原图一个字节都不能变。 */
    @Test
    fun missingVideoLeavesJpegUntouched() {
        val jpeg = jpegFile()
        val missing = File(dir, "nope.mp4")

        assertFalse(MotionPhoto.attach(jpeg, missing))
        assertArrayEquals(jpegBytes, jpeg.readBytes())
    }

    /** 长度比文件还大（也就是前面那段声明不可能是真的），不认。 */
    @Test
    fun bogusLengthIsRejected() {
        val text = "GCamera:MicroVideoOffset=\"" + Long.MAX_VALUE + "\""
        assertNull(MotionPhoto.videoLength(text.toByteArray(), 1024L))
    }
}
