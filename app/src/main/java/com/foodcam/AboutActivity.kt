package com.foodcam

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.foodcam.databinding.ActivityAboutBinding

/**
 * 关于页：长按主界面的「食光」进来。
 *
 * 这里只有一个能走进去的动作——「软件更新」；其余都是跳浏览器的项目链接或一个组件清单弹窗。
 * 所有版本/构建信息都取真值（BuildConfig + PackageManager），不写死。
 */
class AboutActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAboutBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAboutBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.back.setOnClickListener {
            Haptics.tick(binding.back)
            finish()
        }

        binding.versionChip.text =
            getString(R.string.about_version_chip, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
        binding.channelChip.text =
            getString(if (BuildConfig.DEBUG) R.string.about_channel_debug else R.string.about_channel_release)
        binding.abiChip.text = Build.SUPPORTED_ABIS.joinToString(" · ")

        binding.buildVersion.text =
            "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
        binding.buildUuid.text = getString(R.string.about_fingerprint_calculating)
        binding.buildTime.text = BuildConfig.BUILD_TIME
        binding.buildPackage.text = packageName

        Thread {
            val fingerprint = UpdateChecker.installedSha256(applicationContext)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                binding.buildUuid.text =
                    fingerprint ?: getString(R.string.about_fingerprint_unavailable)
            }
        }.start()

        // 更新日志按当前版本号拼资源名：changelog_0_2_1；新版本只需加一条字符串
        val changelogRes = resources.getIdentifier(
            "changelog_" + BuildConfig.VERSION_NAME.replace('.', '_').replace('-', '_'),
            "string",
            packageName
        ).takeIf { it != 0 } ?: R.string.changelog_fallback
        val showChangelog = android.view.View.OnLongClickListener {
            Haptics.tick(it)
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.changelog_title, BuildConfig.VERSION_NAME))
                .setMessage(changelogRes)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            true
        }
        binding.versionChip.setOnLongClickListener(showChangelog)
        binding.buildVersion.setOnLongClickListener(showChangelog)

        binding.updateRow.setOnClickListener {
            Haptics.tick(binding.updateRow)
            startActivity(Intent(this, UpdateActivity::class.java))
        }
        binding.rowSource.setOnClickListener {
            Haptics.tick(binding.rowSource)
            openLink(UpdateChecker.SOURCE_PAGE)
        }
        binding.rowReleases.setOnClickListener {
            Haptics.tick(binding.rowReleases)
            openLink(UpdateChecker.RELEASES_PAGE)
        }
        binding.rowIssues.setOnClickListener {
            Haptics.tick(binding.rowIssues)
            openLink(UpdateChecker.ISSUES_PAGE)
        }
        binding.rowLicense.setOnClickListener {
            Haptics.tick(binding.rowLicense)
            openLink(UpdateChecker.LICENSE_PAGE)
        }
        binding.rowThirdParty.setOnClickListener {
            Haptics.tick(binding.rowThirdParty)
            showThirdParty()
        }

        Press.attach(binding.back, 0.9f)
        // 整行的条目只轻轻压 2%：行宽占满屏，缩多了像整页在动
        for (row in listOf(
            binding.updateRow,
            binding.rowSource,
            binding.rowReleases,
            binding.rowIssues,
            binding.rowLicense,
            binding.rowThirdParty
        )) {
            Press.attach(row, 0.98f)
        }
    }

    private fun openLink(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (t: ActivityNotFoundException) {
            Toast.makeText(this, R.string.about_no_browser, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showThirdParty() {
        AlertDialog.Builder(this)
            .setTitle(R.string.about_third_party)
            .setMessage(R.string.about_third_party_body)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }
}