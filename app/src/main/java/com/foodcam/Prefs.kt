package com.foodcam

import android.content.Context
import android.graphics.Bitmap

/** 记住上次选的预设、强度和拍照比例，下次打开就是这个样子。 */
class Prefs(context: Context) {

    private val sp = context.getSharedPreferences("foodcam", Context.MODE_PRIVATE)

    var strength: Int
        get() = sp.getInt(KEY_STRENGTH, 70)
        set(value) = sp.edit().putInt(KEY_STRENGTH, value.coerceIn(0, 100)).apply()

    var presetId: String
        get() = sp.getString(KEY_PRESET, FoodPreset.ALL.first().id) ?: FoodPreset.ALL.first().id
        set(value) = sp.edit().putString(KEY_PRESET, value).apply()

    /** 拍照比例，默认 4:3。 */
    var aspectId: String
        get() = sp.getString(KEY_ASPECT, CaptureAspect.FOUR_THREE.id) ?: CaptureAspect.FOUR_THREE.id
        set(value) = sp.edit().putString(KEY_ASPECT, value).apply()

    /** 闪光灯策略：0 关闭 / 1 自动 / 2 常亮，默认关闭。 */
    var flashMode: Int
        get() = sp.getInt(KEY_FLASH, 0).coerceIn(0, 2)
        set(value) = sp.edit().putInt(KEY_FLASH, value.coerceIn(0, 2)).apply()

    /** 自拍定时：0 关 / 3 / 10 秒，默认关。只认这三档，别的一律当关。 */
    var timerSeconds: Int
        get() = sp.getInt(KEY_TIMER, 0).takeIf { it == 3 || it == 10 } ?: 0
        set(value) = sp.edit().putInt(KEY_TIMER, value).apply()

    /** HDR 扩展开关，默认关。设备没开放扩展时会在启动时被强制关掉（见 CameraActivity）。 */
    var hdrEnabled: Boolean
        get() = sp.getBoolean(KEY_HDR, false)
        set(value) = sp.edit().putBoolean(KEY_HDR, value).apply()

    /** 启动时自动查一次正式版，默认开。 */
    var autoCheckUpdate: Boolean
        get() = sp.getBoolean(KEY_AUTO_UPDATE, true)
        set(value) = sp.edit().putBoolean(KEY_AUTO_UPDATE, value).apply()

    /** 调色页默认锐化百分比 0～100，0 表示关闭；旧版布尔开关开启时迁移为旧的 18%。 */
    var sharpenPercent: Int
        get() {
            if (sp.contains(KEY_SHARPEN_PERCENT)) {
                return sp.getInt(KEY_SHARPEN_PERCENT, 0).coerceIn(0, 100)
            }
            return if (sp.getBoolean(KEY_SHARPEN, false)) 18 else 0
        }
        set(value) = sp.edit()
            .putInt(KEY_SHARPEN_PERCENT, value.coerceIn(0, 100))
            .remove(KEY_SHARPEN)
            .apply()

    /** 上次查到的张数，-1 表示还没有过。只用来让首页第一帧不至于空着。 */
    var lastPhotoCount: Int
        get() = sp.getInt(KEY_LAST_COUNT, -1)
        set(value) = sp.edit().putInt(KEY_LAST_COUNT, value).apply()

    /**
     * 上次自动检查更新的时间（毫秒）。0 表示没查过。
     *
     * GitHub 未登录接口是 60 次/小时/IP，以前每次冷启动都打一次，反复开关就会吃到 403
     * 然后静默失败，所以这里按 24 小时限一次。
     */
    var lastUpdateCheckAt: Long
        get() = sp.getLong(KEY_LAST_CHECK, 0L)
        set(value) = sp.edit().putLong(KEY_LAST_CHECK, value).apply()

    /** 保存时是否去掉地点、机型和拍摄参数等隐私 EXIF。 */
    var stripPrivateExif: Boolean
        get() = sp.getBoolean(KEY_STRIP_PRIVATE, false)
        set(value) = sp.edit().putBoolean(KEY_STRIP_PRIVATE, value).apply()

    /** 定位权限说明弹窗是否已经问过一次（拒绝后不再每次进拍摄页都弹）。 */
    var locationAsked: Boolean
        get() = sp.getBoolean(KEY_LOCATION_ASKED, false)
        set(value) = sp.edit().putBoolean(KEY_LOCATION_ASKED, value).apply()

    /** 取景三分构图线开关，默认关闭；开启后始终显示，关闭时仅点右上角构图时显示。 */
    var gridLines: Boolean
        get() = sp.getBoolean(KEY_GRID, false)
        set(value) = sp.edit().putBoolean(KEY_GRID, value).apply()

    /** 水平仪那条横线，默认开：拍吃的摆不正是最常见的废片原因，先给上。 */
    var levelLine: Boolean
        get() = sp.getBoolean(KEY_LEVEL_LINE, true)
        set(value) = sp.edit().putBoolean(KEY_LEVEL_LINE, value).apply()

    /**
     * 实况照片开关，默认关。
     *
     * 开了以后每按一次快门，除了那张主图还会补录一段短视频，两张合成一封动态照片；
     * 代价是每张多等一秒多，所以不默认打开，让用户自己决定。
     */
    var livePhoto: Boolean
        get() = sp.getBoolean(KEY_LIVE_PHOTO, false)
        set(value) = sp.edit().putBoolean(KEY_LIVE_PHOTO, value).apply()

    /**
     * 调色板「影调」那一轴的手调偏移，-100～100，叠加在滤镜自带的高光/阴影上。
     *
     * 口径照 OPPO 的调色盘：往上推是提亮暗部、把画面压平，往下压是压暗阴影、
     * 反差变强——动的是阴影，不是对比系数。0 就是滤镜本色。
     */
    var toneOffset: Int
        get() = sp.getInt(KEY_TONE_OFFSET, 0).coerceIn(-100, 100)
        set(value) = sp.edit().putInt(KEY_TONE_OFFSET, value.coerceIn(-100, 100)).apply()

    /** 调色板「饱和度」那一轴的手调偏移，-100～100。0 = 滤镜本色，-100 = 去色，+100 = 浓一倍。 */
    var satOffset: Int
        get() = sp.getInt(KEY_SAT_OFFSET, 0).coerceIn(-100, 100)
        set(value) = sp.edit().putInt(KEY_SAT_OFFSET, value.coerceIn(-100, 100)).apply()

    /**
     * 柔光光量：0～100，和 OPPO 那条柔光档位条同一套口径（连续值，指哪打哪）。
     *
     * 真正落到画面的是三档（无/弱/中/强），由 [ColorPipeline.softGlowLevel] 把 0～100 折算过去；
     * 条上那根橙线和白字跟着原始值走，读数里只出档位名。
     *
     * 只把高光往外洇开一层，暗部和中灰基本不动，所以它和影调/饱和度都是各调各的。
     */
    var softGlow: Int
        get() = sp.getInt(KEY_SOFT_GLOW, 0).coerceIn(0, 100)
        set(value) = sp.edit().putInt(KEY_SOFT_GLOW, value.coerceIn(0, 100)).apply()

    /**
     * 把调色板那两轴手调的偏移叠进滤镜参数。
     *
     * 预览、复盘页、成片三处都走这一个函数，参数才可能完全一致：
     * - 影调：±100 对应阴影 ±[ColorPipeline.TONE_AXIS_RANGE]，正数提暗部、负数压暗部；
     * - 饱和：在滤镜本色上加减（±[ColorPipeline.SAT_AXIS_RANGE]），不是乘一个系数——
     *   乘系数会拖到最左就变成黑白，那是错的，OPPO/苹果的色板都不会掉成灰阶；
     * - 柔光：档位原样带过去，不受强度滑杆影响。
     */
    fun tuned(adjust: ColorPipeline.Adjust): ColorPipeline.Adjust = adjust.copy(
        shadows = ColorPipeline.tuneShadows(adjust.shadows, toneOffset),
        saturation = ColorPipeline.tuneSaturation(adjust.saturation, satOffset),
        softGlow = ColorPipeline.softGlowLevel(softGlow)
    )

    /** 彩蛋「混乱时序」：开启后每张照片的拍摄时间会被随机丢到未来七天内。默认关闭。 */
    var chaosTime: Boolean
        get() = sp.getBoolean(KEY_CHAOS_TIME, false)
        set(value) = sp.edit().putBoolean(KEY_CHAOS_TIME, value).apply()

    /** 收藏的滤镜 id 列表，按收藏先后存。 */
    fun favoritePresets(): List<String> =
        sp.getString(KEY_FAVORITES, "")?.split(',').orEmpty().filter { it.isNotBlank() }

    fun isFavoritePreset(id: String): Boolean = id in favoritePresets()

    fun toggleFavoritePreset(id: String): Boolean {
        val list = favoritePresets().toMutableList()
        val added = if (list.remove(id)) false else {
            list.add(id)
            true
        }
        sp.edit().putString(KEY_FAVORITES, list.joinToString(",")).apply()
        return added
    }

    /** 最近用过的滤镜 id，最新的在最前，最多 4 个。 */
    fun recentPresets(): List<String> =
        sp.getString(KEY_RECENT, "")?.split(',').orEmpty().filter { it.isNotBlank() }

    fun pushRecentPreset(id: String) {
        val list = recentPresets().toMutableList()
        list.remove(id)
        list.add(0, id)
        while (list.size > 4) list.removeAt(list.size - 1)
        sp.edit().putString(KEY_RECENT, list.joinToString(",")).apply()
    }

    private companion object {
        const val KEY_STRENGTH = "strength"
        const val KEY_PRESET = "preset"
        const val KEY_ASPECT = "aspect"
        const val KEY_FLASH = "flash"
        const val KEY_TIMER = "timer_seconds"
        const val KEY_HDR = "hdr"
        const val KEY_AUTO_UPDATE = "auto_update"
        const val KEY_SHARPEN = "sharpen"
        const val KEY_SHARPEN_PERCENT = "sharpen_percent"
        const val KEY_LAST_COUNT = "last_count"
        const val KEY_LAST_CHECK = "last_check"
        const val KEY_LOCATION_ASKED = "location_asked"
        const val KEY_STRIP_PRIVATE = "strip_private_exif"
        const val KEY_GRID = "grid_lines"
        const val KEY_LEVEL_LINE = "level_line"
        const val KEY_LIVE_PHOTO = "live_photo"
        const val KEY_CHAOS_TIME = "chaos_time"
        const val KEY_TONE_OFFSET = "tone_offset"
        const val KEY_SAT_OFFSET = "sat_offset"
        const val KEY_SOFT_GLOW = "soft_glow"
        const val KEY_FAVORITES = "favorite_presets"
        const val KEY_RECENT = "recent_presets"
    }
}

/**
 * 把一张已经转正的位图按比例居中裁掉多余的部分。
 *
 * 拍摄页选的比例、调色页的预览、最后存盘的成片都走这一个函数，
 * 三处的取景框才对得上——不然预览是 16:9、存下来还是 4:3。
 */
fun Bitmap.cropToAspect(shortOverLong: Float): Bitmap {
    val r = AspectCrop.rect(width, height, shortOverLong)
    if (r[0] == 0 && r[1] == 0 && r[2] == width && r[3] == height) return this
    val cropped = Bitmap.createBitmap(this, r[0], r[1], r[2], r[3])
    if (cropped !== this) recycle()
    return cropped
}