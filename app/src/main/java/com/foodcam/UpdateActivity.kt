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
    }

    private fun check() {
        if (busy) return
        busy = true
        binding.checkButton.isEnabled = false
        binding.checkButton.alpha = 0.5f
        binding.downloadButton.visibility = View.GONE
        binding.progress.visibility = View.GONE
        binding.notes.visibility = View.GONE
        binding.notesLabel.visibility = View.GONE
        showStatus(getString(R.string.update_checking), R.color.text_secondary)

        io.execute {
            val result = runCatching { UpdateChecker.latest() }
            main.post {
                if (isFinishing || isDestroyed) return@post
                busy = false
                binding.checkButton.isEnabled = true
                binding.checkButton.alpha = 1f
                result
                    .onSuccess { release ->
                        if (UpdateChecker.isNewer(release.version, BuildConfig.VERSION_NAME)) {
                            pending = release
                            showStatus(
                                getString(R.string.update_found, release.tag),
                                R.color.brand
                            )
                            binding.notes.text = release.notes.ifBlank { "—" }
                            binding.notes.visibility = View.VISIBLE
                            binding.notesLabel.visibility = View.VISIBLE
                            binding.downloadButton.visibility = View.VISIBLE
                        } else {
                            pending = null
                            showStatus(
                                getString(R.string.update_up_to_date, release.tag),
                                R.color.text_secondary
                            )
                        }
                    }
                    .onFailure { t ->
                        pending = null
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
                    install(dest)
                } else {
                    showStatus(getString(R.string.update_hash_failed), R.color.warn)
                }
            }
        }
    }

    private fun resetAfterDownload() {
        busy = false
        binding.checkButton.isEnabled = true
        binding.checkButton.alpha = 1f
        binding.downloadButton.isEnabled = true
        binding.downloadButton.alpha = 1f
    }

    private fun install(apk: File) {
        if (!canInstallPackages()) {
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
}