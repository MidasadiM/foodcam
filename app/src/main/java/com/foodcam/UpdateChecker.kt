package com.foodcam

import android.content.Context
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
    private const val RELEASE_LATEST_PAGE = "https://github.com/$REPO/releases/latest"
    private const val APK_LATEST_URL = "https://github.com/$REPO/releases/latest/download/app-debug.apk"

    /**
     * 国内直连 github.com 的 release 资产经常极慢或直接超时，api.github.com 反而还能通。
     * 这些中转站只是把 `https://github.com/...` 原样拼在自己域名后面，内容仍按 SHA-256 校验，
     * 校验不过就换下一个源，所以中转站本身改了包也装不上。
     *
     * 顺序：先直连，再按这里的顺序回退。
     */
    private val MIRRORS = listOf(
        "https://gh-proxy.com/",
        "https://ghfast.top/"
    )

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

    /**
     * 查最新正式版。GitHub API 被限流或被拦截时，依次换中转站重试 API；
     * 都拿不到再退到 releases/latest 的 302 跳转里读 tag，
     * 跳转路径拿不到说明和 SHA，就只按固定 APK 地址下载，签名仍由系统安装器校验。
     */
    fun latest(): Release {
        var apiError: Throwable? = null
        for (base in apiBaseUrls()) {
            val attempt = runCatching { latestFromApi(base + API_LATEST) }
            attempt.getOrNull()?.let { return it }
            if (apiError == null) apiError = attempt.exceptionOrNull()
        }
        return runCatching { latestFromReleasePage() }
            .getOrElse { throw apiError ?: it }
    }

    /** API 源：直连优先，然后各中转站。 */
    internal fun apiBaseUrls(): List<String> = listOf("") + MIRRORS

    /** 安装包源：直连优先，然后各中转站。 */
    internal fun apkUrls(release: Release): List<String> =
        (listOf(release.apkUrl) + MIRRORS.map { it + release.apkUrl }).distinct()

    private fun latestFromApi(url: String): Release {
        val body = httpGet(url)
        val json = JSONObject(body)
        val tag = json.optString("tag_name").ifEmpty { throw IllegalStateException("没有 tag") }
        val assets = json.optJSONArray("assets")
            ?: throw IllegalStateException("这个 release 没有资产")

        var apkSize = 0L
        var digest: String? = null
        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            val name = asset.optString("name")
            if (!name.endsWith(".apk")) continue
            apkSize = asset.optLong("size")
            digest = asset.optString("digest").takeIf { it.startsWith("sha256:") }
                ?.removePrefix("sha256:")
            break
        }

        return Release(
            tag = tag,
            version = tag.removePrefix("v"),
            notes = json.optString("body").trim(),
            apkUrl = APK_LATEST_URL,
            apkSize = apkSize,
            sha256 = digest?.lowercase()
        )
    }

    private fun latestFromReleasePage(): Release {
        val conn = (URL(RELEASE_LATEST_PAGE).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 15_000
            instanceFollowRedirects = false
            setRequestProperty("User-Agent", "foodcam-update")
            setRequestProperty("Accept", "text/html")
        }
        try {
            val code = conn.responseCode
            if (code !in 300..399) throw IllegalStateException("HTTP $code")
            val location = conn.getHeaderField("Location")
                ?: throw IllegalStateException("没有跳转地址")
            val tag = Regex("/releases/tag/([^?#/]+)").find(location)?.groupValues?.get(1)
                ?: throw IllegalStateException("无法解析最新版本")
            return Release(
                tag = tag,
                version = tag.removePrefix("v"),
                notes = "",
                apkUrl = APK_LATEST_URL,
                apkSize = 0L,
                sha256 = null
            )
        } finally {
            conn.disconnect()
        }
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
     * 同一个版本号也可能因为撤包/覆盖上传而对应另一只 APK。
     * GitHub asset digest 与本机已安装 APK 的 SHA-256 不一致时，需要提示重装。
     */
    fun shouldReinstallArtifact(
        releaseVersion: String,
        currentVersion: String,
        remoteSha256: String?,
        localSha256: String?
    ): Boolean {
        if (releaseVersion != currentVersion) return false
        val remote = remoteSha256?.trim()?.lowercase().orEmpty()
        val local = localSha256?.trim()?.lowercase().orEmpty()
        if (remote.isBlank() || local.isBlank()) return false
        return remote != local
    }

    /** 读取系统实际安装的 base.apk 并计算 SHA-256；读不到时返回 null，不能影响正常更新检查。 */
    fun installedSha256(context: Context): String? = runCatching {
        val sourceDir = context.applicationInfo.sourceDir ?: return@runCatching null
        sha256(File(sourceDir))
    }.getOrNull()

    /**
     * 依次尝试直连和各中转站，下到 [dest]，边下边回报百分比。
     * 返回 true 表示下完且（有 digest 时）校验通过；全部源都失败时删掉半成品并抛最后一个网络错误。
     */
    fun download(release: Release, dest: File, onProgress: (Int) -> Unit): Boolean {
        dest.parentFile?.mkdirs()
        var lastError: Throwable? = null
        for (url in apkUrls(release)) {
            val tmp = File(dest.parentFile, dest.name + ".part")
            if (tmp.exists()) tmp.delete()
            val ok = runCatching { downloadOnce(url, release, tmp, onProgress) }
                .onFailure { lastError = it }
                .getOrDefault(false)
            if (!ok) {
                tmp.delete()
                continue
            }
            if (dest.exists()) dest.delete()
            if (tmp.renameTo(dest)) return true
            tmp.delete()
        }
        lastError?.let { throw it }
        return false
    }

    private fun downloadOnce(
        url: String,
        release: Release,
        tmp: File,
        onProgress: (Int) -> Unit
    ): Boolean {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 20_000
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
            if (release.apkSize > 0 && tmp.length() != release.apkSize) return false
            if (release.sha256 != null && !release.sha256.equals(sha256(tmp), ignoreCase = true)) {
                return false
            }
            return true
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