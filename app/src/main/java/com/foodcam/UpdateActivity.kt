package com.foodcam

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.foodcam.databinding.ActivityUpdateBinding
import java.io.File
import java.util.concurrent.Executors

/**
 * 软件更新页：查 GitHub Releases 的最新正式版，比版本号，有新版本就下安装包并拉起系统安装器。
 *
 * 下载到 cache/update，先比大小、再比 SHA-256（GitHub 资产带 digest 时才比），
 * 校验不过直接删掉、不往安装器递。签名不一致的包系统安装器自己会拒。
 */
class UpdateActivity : AppCompatActivity() {

    private lateinit var binding: ActivityUpdateBinding
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs

    /** 查到的、确实比当前新的那一版；没查到或不新就是 null。 */
    private var pending: UpdateChecker.Release? = null
    private var busy = false

    /**
     * 已经下好、并且校验通过的那只安装包。
     *
     * 留着它是为了「去系统设置开一下安装权限 → 回来接着装」这条路上不用重下一遍：
     * 包在 cache 里，回来只要文件还在就直接递给安装器。
     */
    private var readyApk: File? = null

    /** [readyApk] 对应的那一版。查到的新版本换了，旧包就作废，不能拿它去装别的版本。 */
    private var readyTag: String? = null

    /** [readyApk] 下载时校验通过的 GitHub digest；同 tag 覆盖发版时用来作废旧缓存。 */
    private var readySha: String? = null

    /** 当前版本号相同，但本机 APK 与 Release 资产指纹不一致，需要引导重装。 */
    private var artifactMismatch = false

    /** 刚跳去系统设置开权限，等着回来自动把安装接上。 */
    private var awaitingPermission = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityUpdateBinding.inflate(layoutInflater)
        setContentView(binding.root)
        prefs = Prefs(this)

        binding.back.setOnClickListener {
            Haptics.tick(binding.back)
            finish()
        }
        binding.currentVersion.text = getString(
            R.string.update_current,
            "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
        )
        // 打开就能看到当前版本的更新说明，不用先点「检查更新」
        showNotes(localChangelog())

        binding.autoSwitch.isChecked = prefs.autoCheckUpdate
        binding.autoSwitch.setOnCheckedChangeListener { _, checked ->
            Haptics.tick(binding.autoSwitch)
            prefs.autoCheckUpdate = checked
        }

        binding.checkButton.setOnClickListener {
            Haptics.click(binding.checkButton)
            check()
        }
        binding.downloadButton.setOnClickListener {
            Haptics.click(binding.downloadButton)
            downloadAndInstall()
        }
        Press.attach(binding.back, 0.9f)
        Press.attach(binding.checkButton, binding.downloadButton)

        // 去系统设置那一刻如果进程被回收，回来还得知道"包已经下好了"
        savedInstanceState?.let { state ->
            val path = state.getString(STATE_APK)
            state.getString(STATE_TAG)?.let { readyTag = it }
            state.getString(STATE_SHA)?.let { readySha = it }
            if (path != null) {
                val file = File(path)
                if (file.isFile && file.length() > 0) readyApk = file else readyTag = null
            }
        }
        updateDownloadButton()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        readyApk?.let { outState.putString(STATE_APK, it.absolutePath) }
        readyTag?.let { outState.putString(STATE_TAG, it) }
        readySha?.let { outState.putString(STATE_SHA, it) }
    }

    /**
     * 从「允许安装未知应用」的设置页回来。
     *
     * 以前这里什么都不做：包已经下好躺在 cache 里，页面却还写着「下载并安装」，
     * 再点一次就白下一遍。现在回来先看权限，开了就把同一只包直接递给安装器。
     */
    override fun onResume() {
        super.onResume()
        if (!awaitingPermission) return
        awaitingPermission = false

        val apk = readyApk
        if (apk == null || !apk.isFile || apk.length() == 0L) {
            // cache 被系统清了或者包没了：退回"重新下载"，至少状态是诚实的
            readyApk = null
            readyTag = null
            readySha = null
            updateDownloadButton()
            return
        }
        if (canInstallPackages()) {
            showStatus(getString(R.string.update_permission_ok), R.color.text_secondary)
            install(apk)
        } else {
            // 还是没开（可能只是退出来没点允许）：保持「安装」按钮，别再骗人重下
            showStatus(getString(R.string.update_install_permission_hint), R.color.warn)
        }
    }

    private fun check() {
        if (busy) return
        busy = true
        binding.checkButton.isEnabled = false
        binding.checkButton.alpha = 0.5f
        binding.downloadButton.visibility = View.GONE
        binding.progress.visibility = View.GONE
        showStatus(getString(R.string.update_checking), R.color.text_secondary)

        io.execute {
            val localSha256 = UpdateChecker.installedSha256(applicationContext)
            val result = runCatching { UpdateChecker.latest() }
            main.post {
                if (isFinishing || isDestroyed) return@post
                busy = false
                binding.checkButton.isEnabled = true
                binding.checkButton.alpha = 1f
                result
                    .onSuccess { release ->
                        val newer = UpdateChecker.isNewer(release.version, BuildConfig.VERSION_NAME)
                        artifactMismatch = !newer && UpdateChecker.shouldReinstallArtifact(
                            release.version,
                            BuildConfig.VERSION_NAME,
                            release.sha256,
                            localSha256
                        )
                        if (newer) {
                            pending = release
                            // 手上那只包如果是别的版本/旧指纹下的，作废：不能拿旧包去装覆盖后的 Release
                            if (readyTag != release.tag || !digestMatches(readySha, release.sha256)) {
                                dropReadyApk()
                            }
                            showStatus(
                                getString(R.string.update_found, release.tag),
                                R.color.brand
                            )
                            showNotes(release.notes.ifBlank { localChangelog() })
                            binding.downloadButton.visibility = View.VISIBLE
                            updateDownloadButton()
                        } else if (artifactMismatch) {
                            pending = release
                            if (readyTag != release.tag || !digestMatches(readySha, release.sha256)) {
                                dropReadyApk()
                            }
                            showStatus(getString(R.string.update_artifact_mismatch), R.color.warn)
                            showNotes(release.notes.ifBlank { localChangelog() })
                            binding.downloadButton.visibility = View.VISIBLE
                            updateDownloadButton()
                        } else {
                            pending = null
                            artifactMismatch = false
                            dropReadyApk()
                            updateDownloadButton()
                            showNotes(release.notes.ifBlank { localChangelog() })
                            showStatus(
                                getString(R.string.update_up_to_date, release.tag),
                                R.color.text_secondary
                            )
                        }
                    }
                    .onFailure { t ->
                        pending = null
                        artifactMismatch = false
                        showNotes(localChangelog())
                        showStatus(
                            getString(R.string.update_failed, friendlyError(t)),
                            R.color.warn
                        )
                    }
            }
        }
    }

    private fun downloadAndInstall() {
        val release = pending ?: return
        if (busy) return

        // 包已经下好、也校验过了（多半是刚才去开了一下安装权限）：直接递安装器，别重下
        readyApk?.takeIf { it.isFile && it.length() > 0 }?.let {
            if (readyTag == release.tag && digestMatches(readySha, release.sha256)) {
                install(it)
                return
            }
        }
        busy = true
        binding.checkButton.isEnabled = false
        binding.checkButton.alpha = 0.5f
        binding.downloadButton.isEnabled = false
        binding.downloadButton.alpha = 0.5f
        binding.progress.progress = 0
        binding.progress.visibility = View.VISIBLE
        showStatus(getString(R.string.update_downloading, 0), R.color.text_secondary)

        val dest = File(File(cacheDir, "update"), "app-debug.apk")
        io.execute {
            val ok = runCatching {
                UpdateChecker.download(release, dest) { percent ->
                    main.post {
                        if (isFinishing || isDestroyed) return@post
                        binding.progress.progress = percent
                        if (percent < 100) {
                            showStatus(getString(R.string.update_downloading, percent), R.color.text_secondary)
                        } else {
                            showStatus(getString(R.string.update_verifying), R.color.text_secondary)
                        }
                    }
                }
            }.getOrElse { t ->
                main.post {
                    if (isFinishing || isDestroyed) return@post
                    resetAfterDownload()
                    showStatus(getString(R.string.update_download_failed, friendlyError(t)), R.color.warn)
                }
                return@execute
            }

            main.post {
                if (isFinishing || isDestroyed) return@post
                resetAfterDownload()
                if (ok) {
                    binding.progress.visibility = View.GONE
                    // 记下来：装不下去（没权限）时这只包还能再用，不用重下
                    readyApk = dest
                    readyTag = release.tag
                    readySha = release.sha256
                    updateDownloadButton()
                    install(dest)
                } else {
                    showStatus(getString(R.string.update_hash_failed), R.color.warn)
                }
            }
        }
    }

    private fun localChangelog(): String {
        val id = resources.getIdentifier(
            "changelog_" + BuildConfig.VERSION_NAME.replace('.', '_').replace('-', '_'),
            "string",
            packageName
        )
        return if (id != 0) getString(id) else ""
    }

    /** 更新说明有内容才显示标签和正文，空的时候整块收起。 */
    private fun showNotes(text: String) {
        val clean = cleanNotes(text)
        if (clean.isBlank()) {
            binding.notes.visibility = View.GONE
            binding.notesLabel.visibility = View.GONE
        } else {
            binding.notes.text = clean
            binding.notes.visibility = View.VISIBLE
            binding.notesLabel.visibility = View.VISIBLE
        }
    }

    /** Release 正文是 Markdown：只留分隔线之前的更新内容，去掉标题井号、行内反引号。 */
    private fun cleanNotes(raw: String): String {
        return raw.lineSequence()
            .takeWhile { it.trim() != "---" }
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.matches(Regex("-{3,}")) }
            .map { line -> line.replace(Regex("^#{1,6}\\s*"), "").replace("`", "") }
            .joinToString("\n")
    }

    private fun resetAfterDownload() {
        busy = false
        binding.checkButton.isEnabled = true
        binding.checkButton.alpha = 1f
        binding.downloadButton.isEnabled = true
        binding.downloadButton.alpha = 1f
    }

    /** 按钮只在两种话之间切换：还没包 =「下载并安装」，包在手 =「安装」。 */
    private fun updateDownloadButton() {
        val ready = readyApk?.let { it.isFile && it.length() > 0 } == true
        binding.downloadButton.setText(
            when {
                ready -> R.string.update_install
                artifactMismatch -> R.string.update_reinstall
                else -> R.string.update_download
            }
        )
    }

    /** GitHub 没给 digest 时无法按指纹判缓存；两者都有时必须完全一致。 */
    private fun digestMatches(cachedSha: String?, remoteSha: String?): Boolean {
        if (cachedSha.isNullOrBlank() || remoteSha.isNullOrBlank()) return true
        return cachedSha.equals(remoteSha, ignoreCase = true)
    }

    /** 手上那只包不能用了（换版本、文件没了）：删掉、状态一起清。 */
    private fun dropReadyApk() {
        readyApk?.let { runCatching { it.delete() } }
        readyApk = null
        readyTag = null
        readySha = null
    }

    private fun install(apk: File) {
        if (!canInstallPackages()) {
            // 记住"回来要接着装"，别让用户回来面对重新下载
            awaitingPermission = true
            showStatus(getString(R.string.update_install_permission_hint), R.color.warn)
            openUnknownAppSettings()
            return
        }

        val uri = try {
            FileProvider.getUriForFile(this, "$packageName.fileprovider", apk)
        } catch (t: Exception) {
            showStatus(getString(R.string.update_install_failed_detail, friendlyError(t)), R.color.warn)
            return
        }
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(intent)
        } catch (t: Exception) {
            showStatus(getString(R.string.update_install_failed_detail, friendlyError(t)), R.color.warn)
            Toast.makeText(this, R.string.update_install_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun canInstallPackages(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()

    private fun openUnknownAppSettings() {
        val intent = Intent("android.settings.MANAGE_UNKNOWN_APP", Uri.parse("package:$packageName"))
        try {
            startActivity(intent)
        } catch (_: Exception) {
            try {
                startActivity(Intent("android.settings.SETTINGS"))
            } catch (_: Exception) {
            }
        }
    }

    private fun friendlyError(t: Throwable): String {
        val raw = t.message?.takeIf { it.isNotBlank() }
        return when (t) {
            is java.net.UnknownHostException -> "域名无法解析，GitHub 可能被拦截"
            is java.net.SocketTimeoutException -> "连接超时，请检查网络或 VPN"
            is javax.net.ssl.SSLException -> "连接被中断或证书校验失败，换网络/VPN 试试"
            else -> raw ?: "网络不通"
        }
    }

    private fun showStatus(text: String, colorRes: Int) {
        binding.status.visibility = View.VISIBLE
        binding.status.text = text
        binding.status.setTextColor(getColor(colorRes))
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    private companion object {
        const val STATE_APK = "foodcam:update:apk"
        const val STATE_TAG = "foodcam:update:tag"
        const val STATE_SHA = "foodcam:update:sha"
    }
}