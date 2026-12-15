package com.foodcam

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.View

/**
 * 全应用的触感反馈。
 *
 * 为什么走 Vibrator 而不是 `View.performHapticFeedback`：后者只能给系统那几种
 * 固定强度（KEYBOARD_TAP / CLOCK_TICK…），同一档在不同厂商的机器上手感差很多，
 * 多数时候轻到像没按。`VibrationEffect.createPredefined` 有 TICK / CLICK /
 * HEAVY_CLICK 三档原生触感，正好对上「轻点 / 切换 / 确认」这三种语义，
 * 不用自己去调振幅和时长，minSdk 29 全支持。
 *
 * 开关跟系统「触感反馈」总开关走：用户在系统里关掉就全静音，
 * 不必再做一个应用内开关跟他对着干。
 * 这个键在 SDK 里标了废弃（Google 想让大家别读系统设置），
 * 但 29~32 上没有替代品（API 33 也没有 `Vibrator.areHapticsEnabled`，
 * 查过 android-34 的 android.jar：只有 areEffectsSupported / arePrimitivesSupported），
 * 所以照读不误，只把这个警告压掉。
 *
 * 一律 runCatching 包住：部分机器在省电模式或勿扰下会抛异常，
 * 震不起来拉倒，绝不能因为一次震动把拍摄页震崩。
 */
object Haptics {

    /** 最轻的一档：滑杆刻度、选中的格子、开/关这类「有变化但不重大」。 */
    fun tick(view: View?) = play(view, VibrationEffect.EFFECT_TICK)

    /** 中档：切比例、切镜头、开面板、进下一层。 */
    fun click(view: View?) = play(view, VibrationEffect.EFFECT_CLICK)

    /** 最实的一档：快门、保存成功、删除确认——动作落地了才给。 */
    fun strong(view: View?) = play(view, VibrationEffect.EFFECT_HEAVY_CLICK)

    private fun play(view: View?, effect: Int) {
        val context = view?.context?.applicationContext ?: return
        val vibrator = vibrator(context) ?: return
        if (!vibrator.hasVibrator()) return
        if (!enabled(context)) return
        runCatching {
            // 有的机器没实现这几个预置效果（areEffectsSupported 明确回 NO），
            // 那种机器上退回一次极短的普通振动，至少还有一下
            if (supportsEffect(vibrator, effect)) {
                vibrator.vibrate(VibrationEffect.createPredefined(effect))
            } else {
                vibrator.vibrate(VibrationEffect.createOneShot(FALLBACK_MS, FALLBACK_AMPLITUDE))
            }
        }
    }

    /** areEffectsSupported 是 API 30 才有的，而且返回数组（一次问多个效果），这里只问一个。 */
    private fun supportsEffect(vibrator: Vibrator, effect: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return true
        val support = runCatching { vibrator.areEffectsSupported(effect) }.getOrNull()
            ?: return true
        return support.firstOrNull() != Vibrator.VIBRATION_EFFECT_SUPPORT_NO
    }

    @Suppress("DEPRECATION")
    private fun enabled(context: Context): Boolean = runCatching {
        Settings.System.getInt(
            context.contentResolver,
            Settings.System.HAPTIC_FEEDBACK_ENABLED,
            1
        ) == 1
    }.getOrDefault(true)

    private fun vibrator(context: Context): Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)
                ?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }.getOrNull()

    private const val FALLBACK_MS = 12L

    /** 必须是 DEFAULT_AMPLITUDE（-1）；振幅 0 是「不振动」，写 0 就白震了。 */
    private val FALLBACK_AMPLITUDE = VibrationEffect.DEFAULT_AMPLITUDE
}