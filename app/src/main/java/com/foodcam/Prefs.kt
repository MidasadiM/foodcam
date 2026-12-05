package com.foodcam

import android.content.Context

/** 记住上次选的预设和强度，下次打开就是这个样子。 */
class Prefs(context: Context) {

    private val sp = context.getSharedPreferences("foodcam", Context.MODE_PRIVATE)

    var strength: Int
        get() = sp.getInt(KEY_STRENGTH, 70)
        set(value) = sp.edit().putInt(KEY_STRENGTH, value.coerceIn(0, 100)).apply()

    var presetId: String
        get() = sp.getString(KEY_PRESET, FoodPreset.ALL.first().id) ?: FoodPreset.ALL.first().id
        set(value) = sp.edit().putString(KEY_PRESET, value).apply()

    private companion object {
        const val KEY_STRENGTH = "strength"
        const val KEY_PRESET = "preset"
    }
}
