package com.foodcam

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.foodcam.databinding.ActivitySettingsBinding

/**
 * 设置页。
 *
 * 这些开关以前分散在「长按主界面标题 → 关于 → 软件更新」里，用户根本走不到。
 * 现在主界面右上角有齿轮，一进来就是这几项：默认锐化、自动检查更新、以及关于/更新的入口。
 *
 * 开关直接写 Prefs（页面一关就生效），不做「保存」按钮——这类二元选项多一步确认只会烦人。
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var prefs: Prefs

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = Prefs(this)

        binding.back.setOnClickListener {
            Haptics.tick(binding.back)
            finish()
        }

        // 先摆值再挂监听：反过来的话初始化那一下会被当成用户操作写一次 Prefs
        val sharpenPct = prefs.sharpenPercent
        binding.sharpenSeek.progress = sharpenPct
        binding.sharpenValue.text = getString(R.string.settings_sharpen_value, sharpenPct)
        binding.sharpenSeek.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                binding.sharpenValue.text = getString(R.string.settings_sharpen_value, progress)
                prefs.sharpenPercent = progress
            }

            override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) {
                Haptics.tick(seekBar)
            }

            override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) {
                Haptics.tick(seekBar)
            }
        })

        binding.stripExifSwitch.isChecked = prefs.stripPrivateExif
        binding.stripExifSwitch.setOnCheckedChangeListener { _, checked ->
            Haptics.click(binding.stripExifSwitch)
            prefs.stripPrivateExif = checked
        }

        binding.gridLinesSwitch.isChecked = prefs.gridLines
        binding.gridLinesSwitch.setOnCheckedChangeListener { _, checked ->
            Haptics.click(binding.gridLinesSwitch)
            prefs.gridLines = checked
        }

        binding.chaosTimeSwitch.isChecked = prefs.chaosTime
        binding.chaosTimeSwitch.setOnCheckedChangeListener { _, checked ->
            Haptics.click(binding.chaosTimeSwitch)
            prefs.chaosTime = checked
        }

        binding.autoUpdateSwitch.isChecked = prefs.autoCheckUpdate
        binding.autoUpdateSwitch.setOnCheckedChangeListener { _, checked ->
            Haptics.click(binding.autoUpdateSwitch)
            prefs.autoCheckUpdate = checked
        }

        binding.updateRow.setOnClickListener {
            Haptics.tick(binding.updateRow)
            startActivity(Intent(this, UpdateActivity::class.java))
        }
        binding.aboutRow.setOnClickListener {
            Haptics.tick(binding.aboutRow)
            startActivity(Intent(this, AboutActivity::class.java))
        }

        Press.attach(binding.back, 0.9f)
        Press.attach(binding.updateRow, 0.98f)
        Press.attach(binding.aboutRow, 0.98f)
    }
}