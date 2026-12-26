package com.foodcam

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * 实况照片（Motion Photo）。
 *
 * CameraX 到 1.7 都还没有写动态照片的 API（官方的 MotionPhotoMode 排在 2027 Q1），
 * 所以这里按 Google 的 Motion Photo 规范自己封：一张普通 JPEG，把 MP4 整段追加在
 * 文件末尾，再往 JPEG 的 APP1 里插一段 XMP 说明「图在哪、视频多长、什么语义」。
 * 系统相册（小米 / OPPO / vivo / 华为 / Google 相册）都按这一套认。
 *
 * 两个字段一个都不能少：
 *  - `GCamera:MicroVideoOffset`：从文件末尾倒数的视频字节数。老实现只看这个。
 *  - `Container:Directory` 里 `Item:Semantic="MotionPhoto"` 那条：新实现看这个。
 * 只写其中一样，总有一半机器认不出来。
 */
object MotionPhoto {

    /** 视频就在文件尾，从末尾找回它的长度只需读最后一小段。 */
    private const val TAIL = 128 * 1024

    private const val XMP_HEADER = "http://ns.adobe.com/xap/1.0/"

    private val OFFSET_RE = Regex("GCamera:MicroVideoOffset=\"(\\d+)\"")
    private val LENGTH_RE = Regex("Item:Length=\"(\\d+)\"")
    private val MOTION_RE = Regex("Item:Semantic=\"MotionPhoto\"")

    /**
     * 把 [video] 合成到 [jpeg] 里（原地改写 jpeg）。
     *
     * 成功返回 true。失败时 jpeg 保持原样——先写临时文件再整段替换，不半途改坏原图。
     *
     * 全程流式：12MP 的图四五兆、再叠一兆视频，一起 readBytes 出来再拼会把内存顶到两三倍。
     * 相机刚拍完那一瞬间 bitmap 还占着，这里再抢十几兆很容易 OOM，所以只在开头读 2 字节认 SOI，
     * 剩下靠 64KB 缓冲一段段搬。
     */
    fun attach(jpeg: File, video: File): Boolean {
        if (!jpeg.isFile || !video.isFile) return false
        val videoLen = video.length()
        if (videoLen <= 0L || videoLen > Int.MAX_VALUE) return false
        val jpegSize = jpeg.length()
        if (jpegSize <= 4) return false

        val xmp = xmpPacket(videoLen).toByteArray(Charsets.UTF_8)
        val header = XMP_HEADER.toByteArray(Charsets.US_ASCII) + 0x00.toByte()
        // 段长含自身那 2 字节
        val segmentLen = 2 + header.size + xmp.size
        if (segmentLen > 0xFFFF) return false

        val tmp = File(jpeg.parentFile, jpeg.name + ".live")
        try {
            FileInputStream(jpeg).use { input ->
                // 只认真 JPEG：SOI 之后才有地方插 APP1
                val soi = ByteArray(2)
                if (input.read(soi) != 2 ||
                    soi[0] != 0xFF.toByte() || soi[1] != 0xD8.toByte()
                ) {
                    return false
                }
                FileOutputStream(tmp).use { out ->
                    out.write(0xFF)
                    out.write(0xD8)
                    out.write(0xFF)
                    out.write(0xE1)
                    out.write((segmentLen shr 8) and 0xFF)
                    out.write(segmentLen and 0xFF)
                    out.write(header)
                    out.write(xmp)
                    // SOI 之后紧接着是我们这段 XMP，再接原来的图，系统先读到它
                    copy(input, out)
                    FileInputStream(video).use { source -> copy(source, out) }
                }
            }
            // 期望总长 = 原图 + 新插的那一段（marker 2 字节 + 长度字段 2 字节 + identifier + XMP）+ 视频
            val want = jpegSize + segmentLen + 2 + videoLen
            if (tmp.length() != want) return false
            // 先落到临时文件再整段替换：中途失败原图还在，不会留半张坏图
            return runCatching {
                java.nio.file.Files.move(
                    tmp.toPath(),
                    jpeg.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING
                )
                true
            }.getOrDefault(false)
        } catch (t: Throwable) {
            return false
        } finally {
            runCatching { if (tmp.exists()) tmp.delete() }
        }
    }

    /** 64KB 一段搬完，别把整份文件读进内存。 */
    private fun copy(input: java.io.InputStream, out: java.io.OutputStream) {
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            out.write(buf, 0, n)
        }
    }

    /** 这一段 XMP：主图 + 视频两条目录项，外加老实现要的 MicroVideoOffset。 */
    private fun xmpPacket(videoLen: Long): String = buildString {
        append("<?xpacket begin=\"\uFEFF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>\n")
        append("<x:xmpmeta xmlns:x=\"adobe:ns:meta/\" x:xmptk=\"FoodCam\">\n")
        append(" <rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">\n")
        append("  <rdf:Description rdf:about=\"\"\n")
        append("    xmlns:GCamera=\"http://ns.google.com/photos/1.0/camera/\"\n")
        append("    xmlns:Container=\"http://ns.google.com/photos/1.0/container/\"\n")
        append("    xmlns:Item=\"http://ns.google.com/photos/1.0/container/item/\"\n")
        append("    GCamera:MicroVideo=\"1\"\n")
        append("    GCamera:MicroVideoVersion=\"1\"\n")
        append("    GCamera:MicroVideoOffset=\"").append(videoLen).append("\"\n")
        append("    GCamera:MicroVideoPresentationTimestampUs=\"0\">\n")
        append("   <Container:Directory>\n")
        append("    <rdf:Seq>\n")
        append("     <rdf:li rdf:parseType=\"Resource\">\n")
        append("      <Container:Item Item:Mime=\"image/jpeg\" Item:Semantic=\"Primary\"")
        append(" Item:Length=\"0\" Item:Padding=\"0\"/>\n")
        append("     </rdf:li>\n")
        append("     <rdf:li rdf:parseType=\"Resource\">\n")
        append("      <Container:Item Item:Mime=\"video/mp4\" Item:Semantic=\"MotionPhoto\"")
        append(" Item:Length=\"").append(videoLen).append("\" Item:Padding=\"0\"/>\n")
        append("     </rdf:li>\n")
        append("    </rdf:Seq>\n")
        append("   </Container:Directory>\n")
        append("  </rdf:Description>\n")
        append(" </rdf:RDF>\n")
        append("</x:xmpmeta>\n")
        append("<?xpacket end=\"w\"?>")
    }

    /**
     * 从文件尾部那一段里认出视频长度；不是实况照片返回 null。
     *
     * [fileSize] 是整份文件的字节数，用来卡住「里面写的长度比文件还大」这种脏数据。
     */
    fun videoLength(tail: ByteArray, fileSize: Long): Long? {
        val text = runCatching { String(tail, Charsets.UTF_8) }.getOrNull() ?: return null
        val candidates = buildList {
            OFFSET_RE.find(text)?.groupValues?.get(1)?.toLongOrNull()?.let { add(it) }
            if (MOTION_RE.containsMatchIn(text)) {
                LENGTH_RE.findAll(text).mapNotNull { it.groupValues[1].toLongOrNull() }
                    .filter { it in 1..fileSize }   // 主图那条写的是 0，跳过
                    .forEach { add(it) }
            }
        }
        return candidates.firstOrNull { it > 8 && it < fileSize }
    }

    /** 这个文件是不是实况照片。只读末尾，不解码整张图。 */
    fun isMotion(file: File): Boolean {
        if (!file.isFile || file.length() <= 0) return false
        return runCatching {
            FileInputStream(file).use { input ->
                val size = file.length()
                val len = minOf(size, TAIL.toLong()).toInt()
                input.channel.position(size - len)
                val tail = ByteArray(len)
                readFully(input.channel, tail)
                videoLength(tail, size) != null
            }
        }.getOrDefault(false)
    }

    /**
     * 把 uri 里的实况视频抽到 [out]。
     *
     * 走 ParcelFileDescriptor 的 channel：相册里的 uri 也能随机定位，不用先把整张图拷出来。
     */
    fun extract(context: Context, uri: Uri, out: File): Boolean {
        val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }
            .getOrNull() ?: return false
        try {
            val size = pfd.statSize
            if (size <= 0) return false
            val stream = FileInputStream(pfd.fileDescriptor)
            val channel = stream.channel
            val tailLen = minOf(size, TAIL.toLong()).toInt()
            channel.position(size - tailLen)
            val tail = ByteArray(tailLen)
            readFully(channel, tail)
            val videoLen = videoLength(tail, size) ?: return false
            channel.position(size - videoLen)

            out.outputStream().use { target ->
                var left = videoLen
                val buf = ByteArray(64 * 1024)
                while (left > 0) {
                    val want = minOf(buf.size.toLong(), left).toInt()
                    val n = channel.read(ByteBuffer.wrap(buf, 0, want))
                    if (n <= 0) break
                    target.write(buf, 0, n)
                    left -= n
                }
            }
            return out.length() == videoLen
        } catch (t: Throwable) {
            return false
        } finally {
            // FileInputStream 关的时候已经把 fd 关了，pfd 再关一次会抛，吞掉
            runCatching { pfd.close() }
        }
    }

    /** 这个 uri 指向的是不是实况照片。只读末尾 128KB，不解码整张图。 */
    fun isMotion(context: Context, uri: Uri): Boolean {
        val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }
            .getOrNull() ?: return false
        return try {
            val size = pfd.statSize
            if (size <= 0) return false
            val stream = FileInputStream(pfd.fileDescriptor)
            val channel = stream.channel
            val tailLen = minOf(size, TAIL.toLong()).toInt()
            channel.position(size - tailLen)
            val tail = ByteArray(tailLen)
            readFully(channel, tail)
            videoLength(tail, size) != null
        } catch (t: Throwable) {
            false
        } finally {
            runCatching { pfd.close() }
        }
    }

    private fun readFully(channel: FileChannel, target: ByteArray) {
        var read = 0
        while (read < target.size) {
            val n = channel.read(ByteBuffer.wrap(target, read, target.size - read))
            if (n <= 0) break
            read += n
        }
    }
}
