package com.foodcam

import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 「设置 → 关于 → 软件更新」背后的那一套：查 GitHub Releases、下安装包、校验、拉起安装器。
 *
 * 只认 `releases/latest`（正式版通道），不碰 draft / prerelease——
 * 发版走 tools/gh_upload_apk.py，页面上的「最新」就是那个 tag。
 *
 * 校验：GitHub 上传后的资产带 `digest: "sha256:…"`，有就比对，没有就只比大小。
 * 无论如何系统安装器还会校验签名，签名不一致的包它自己会拒。
 */
object UpdateChecker {

    private const val REPO = "MidasadiM/foodcam"

    const val SOURCE_PAGE = "https://github.com/$REPO"
    const val RELEASES_PAGE = "https://github.com/$REPO/releases"
    const val ISSUES_PAGE = "https://github.com/$REPO/issues"
    const val LICENSE_PAGE = "https://github.com/$REPO/blob/main/LICENSE"
    private const val API_LATEST = "https://api.github.com/repos/$REPO/releases/latest"

    data class Release(
        /** 形如 v0.1.25 */
        val tag: String,
        /** 去掉前缀 v 的版本号，用来和 BuildConfig.VERSION_NAME 比 */
        val version: String,
        val notes: String,
        val apkUrl: String,
        val apkSize: Long,
        /** GitHub 给的 sha256，老资产可能没有 */
        val sha256: String?
    )

    /** 查最新正式版。网络/解析失败直接抛，调用方转成界面上的错误文案。 */
    fun latest(): Release {
        val body = httpGet(API_LATEST)
        val json = JSONObject(body)
        val tag = json.optString("tag_name").ifEmpty { throw IllegalStateException("没有 tag") }
        val assets = json.optJSONArray("assets")
            ?: throw IllegalStateException("这个 release 没有资产")

        var apkUrl = ""
        var apkSize = 0L
        var digest: String? = null
        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            val name = asset.optString("name")
            if (!name.endsWith(".apk")) continue
            apkUrl = asset.optString("browser_download_url")
            apkSize = asset.optLong("size")
            digest = asset.optString("digest").takeIf { it.startsWith("sha256:") }
                ?.removePrefix("sha256:")
            break
        }
        if (apkUrl.isEmpty()) throw IllegalStateException("没有 apk 资产")

        return Release(
            tag = tag,
            version = tag.removePrefix("v"),
            notes = json.optString("body").trim(),
            apkUrl = apkUrl,
            apkSize = apkSize,
            sha256 = digest?.lowercase()
        )
    }

    /** latest 比 current 新吗。按 . 分段比数字，段数不同就补 0。 */
    fun isNewer(latest: String, current: String): Boolean {
        val a = latest.split('.').map { it.toIntOrNull() ?: 0 }
        val b = current.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /**
     * 下载到 [dest]，边下边回报百分比。
     * 返回 true 表示下完且（有 digest 时）校验通过；校验不过会把文件删掉。
     */
    fun download(release: Release, dest: File, onProgress: (Int) -> Unit): Boolean {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, dest.name + ".part")
        if (tmp.exists()) tmp.delete()

        val conn = (URL(release.apkUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "foodcam-update")
            setRequestProperty("Accept", "application/octet-stream")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: release.apkSize
            var read = 0L
            var lastPercent = -1
            conn.inputStream.use { input ->
                tmp.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        read += n
                        if (total > 0) {
                            val percent = (read * 100 / total).toInt().coerceIn(0, 100)
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(percent)
                            }
                        }
                    }
                }
            }
            if (release.apkSize > 0 && tmp.length() != release.apkSize) {
                tmp.delete()
                return false
            }
            if (release.sha256 != null && !release.sha256.equals(sha256(tmp), ignoreCase = true)) {
                tmp.delete()
                return false
            }
            if (dest.exists()) dest.delete()
            return tmp.renameTo(dest)
        } finally {
            conn.disconnect()
        }
    }

    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun httpGet(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 15_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "foodcam-update")
            setRequestProperty("Accept", "application/vnd.github+json")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}