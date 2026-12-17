package com.foodcam

import android.graphics.Color
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes

/**
 * 一个滤镜 = 四条参数 + 一句拍摄提示 + 几个适用菜。
 *
 * 命名按"照片最后长什么样"来，不按菜谱。八个词都是食物的质感，
 * 看一眼就知道该点哪个，但又不锁定某一道具体的菜。
 *
 * examples 只用于界面提示"这滤镜适合拍什么"，不参与调色。
 *
 * 两处文案分工不同：拍摄页的 shootTip 讲怎么拍（带建议俯角），
 * 调色页的 editTip 讲这个滤镜把照片变成什么样。
 *
 * 参数范围：warmth -0.15..0.60，saturation 1.00..1.14，contrast 0.92..1.06，vignette 0..0.10，
 * highlights/shadows 走 ColorPipeline 的亮度滚降。引导图 guideRes 先留 0，以后放 drawable-nodpi/guide_<id>.webp。
 */
data class FoodPreset(
    val id: String,
    val label: String,
    val examples: List<String>,
    /** 拍摄页：怎么拍，带建议俯角 */
    @StringRes val shootTipRes: Int,
    /** 调色页：这个滤镜把照片变成什么样 */
    @StringRes val editTipRes: Int,
    /**
     * 建议的倾斜读数（0 = 手机放平俯拍，90 = 立起来平视）。
     * -1 表示不挑角度。注意和"俯拍角度"互为补角：读数 = 90° − 俯拍角度。
     */
    val shootTilt: Int,
    val warmth: Float,
    val saturation: Float,
    val contrast: Float,
    val vignette: Float,
    /** 正数压绿往品红走。白饭、白瓷、青菜最容易偏绿，靠这条拉回来 */
    val tint: Float = 0f,
    /** 负数压高光。油光、酱汁反光、白瓷盘最容易烧成死白 */
    val highlights: Float = 0f,
    /** 正数提暗部，保留酱汁、炭烤和锅底的层次 */
    val shadows: Float = 0f,
    @DrawableRes val guideRes: Int = 0,
    @DrawableRes val imageRes: Int = 0
) {
    val adjust: ColorPipeline.Adjust
        get() = ColorPipeline.Adjust(
            warmth = warmth,
            saturation = saturation,
            contrast = contrast,
            vignette = vignette,
            tint = tint,
            highlights = highlights,
            shadows = shadows
        )

    /** 红烧肉 · 卤味 · 酱鸭 */
    val examplesLine: String
        get() = examples.joinToString(" · ")

    companion object {

        val ALL: List<FoodPreset> = listOf(

            FoodPreset(
                id = "braise", label = "酱色",
                examples = listOf("红烧肉", "卤味", "酱鸭"),
                shootTipRes = R.string.preset_tip_braise,
                editTipRes = R.string.preset_edit_braise,
                shootTilt = 0,
                warmth = 0.55f, saturation = 1.10f, contrast = 0.98f, vignette = 0.10f,
                tint = 0.05f, highlights = -0.30f, shadows = 0.12f,
                guideRes = R.drawable.guide_braise,
                imageRes = R.drawable.preset_braise
            ),
            FoodPreset(
                id = "caramel", label = "焦香",
                examples = listOf("烤鸡翅", "蛋挞", "可颂"),
                shootTipRes = R.string.preset_tip_caramel,
                editTipRes = R.string.preset_edit_caramel,
                shootTilt = 45,
                warmth = 0.60f, saturation = 1.08f, contrast = 1.06f, vignette = 0.10f,
                tint = 0.03f, highlights = -0.35f, shadows = 0.15f,
                guideRes = R.drawable.guide_caramel,
                imageRes = R.drawable.preset_caramel
            ),
            FoodPreset(
                id = "wok", label = "锅香",
                examples = listOf("青椒肉丝", "干炒牛河"),
                shootTipRes = R.string.preset_tip_wok,
                editTipRes = R.string.preset_edit_wok,
                shootTilt = 45,
                warmth = 0.52f, saturation = 1.14f, contrast = 1.04f, vignette = 0.06f,
                tint = 0.06f, highlights = -0.32f, shadows = 0.10f,
                guideRes = R.drawable.guide_wok,
                imageRes = R.drawable.preset_wok
            ),
            FoodPreset(
                id = "rice", label = "奶白",
                examples = listOf("白米饭", "蒸蛋", "白切鸡"),
                shootTipRes = R.string.preset_tip_rice,
                editTipRes = R.string.preset_edit_rice,
                shootTilt = 0,
                warmth = 0.10f, saturation = 1.00f, contrast = 1.01f, vignette = 0.02f,
                tint = 0.08f, highlights = -0.40f,
                guideRes = R.drawable.guide_rice,
                imageRes = R.drawable.preset_rice
            ),
            FoodPreset(
                id = "clear", label = "清爽",
                examples = listOf("白灼虾", "刺身", "凉拌"),
                shootTipRes = R.string.preset_tip_clear,
                editTipRes = R.string.preset_edit_clear,
                shootTilt = 0,
                warmth = 0.02f, saturation = 1.02f, contrast = 1.00f, vignette = 0.02f,
                tint = 0.02f, highlights = -0.20f,
                guideRes = R.drawable.guide_clear,
                imageRes = R.drawable.preset_clear
            ),
            FoodPreset(
                id = "icy", label = "冰镇",
                examples = listOf("冰淇淋", "冷饮", "凉菜"),
                shootTipRes = R.string.preset_tip_icy,
                editTipRes = R.string.preset_edit_icy,
                shootTilt = 45,
                warmth = -0.15f, saturation = 1.12f, contrast = 0.98f, vignette = 0.02f,
                highlights = -0.28f,
                guideRes = R.drawable.guide_icy,
                imageRes = R.drawable.preset_icy
            ),
            FoodPreset(
                id = "spicy", label = "鲜辣",
                examples = listOf("火锅", "麻辣香锅", "水煮鱼"),
                shootTipRes = R.string.preset_tip_spicy,
                editTipRes = R.string.preset_edit_spicy,
                shootTilt = 45,
                warmth = 0.38f, saturation = 1.14f, contrast = 1.05f, vignette = 0.05f,
                tint = 0.04f, highlights = -0.28f, shadows = 0.08f,
                guideRes = R.drawable.guide_wok,
                imageRes = R.drawable.preset_wok
            ),
            FoodPreset(
                id = "crisp", label = "酥脆",
                examples = listOf("炸鸡", "薯条", "天妇罗"),
                shootTipRes = R.string.preset_tip_crisp,
                editTipRes = R.string.preset_edit_crisp,
                shootTilt = 45,
                warmth = 0.48f, saturation = 1.06f, contrast = 1.06f, vignette = 0.04f,
                tint = 0.02f, highlights = -0.36f, shadows = 0.06f,
                guideRes = R.drawable.guide_caramel,
                imageRes = R.drawable.preset_caramel
            ),
            FoodPreset(
                id = "creamy", label = "奶香",
                examples = listOf("蛋糕", "奶茶", "冰淇淋"),
                shootTipRes = R.string.preset_tip_creamy,
                editTipRes = R.string.preset_edit_creamy,
                shootTilt = 0,
                warmth = 0.16f, saturation = 1.04f, contrast = 0.98f, vignette = 0.03f,
                tint = 0.09f, highlights = -0.30f, shadows = 0.12f,
                guideRes = R.drawable.guide_clear,
                imageRes = R.drawable.preset_clear
            ),
            FoodPreset(
                id = "none", label = "原图",
                examples = listOf("不调"),
                shootTipRes = R.string.preset_tip_none,
                editTipRes = R.string.preset_edit_none,
                shootTilt = -1,
                warmth = 0f, saturation = 1.00f, contrast = 1.00f, vignette = 0f,
                guideRes = R.drawable.guide_none,
                imageRes = R.drawable.preset_none
            ),
            FoodPreset(
                id = "bright", label = "提亮",
                examples = listOf("拍暗了的图"),
                shootTipRes = R.string.preset_tip_bright,
                editTipRes = R.string.preset_edit_bright,
                shootTilt = -1,
                warmth = 0.05f, saturation = 1.00f, contrast = 0.92f, vignette = 0f,
                highlights = -0.15f, shadows = 0.18f,
                guideRes = R.drawable.guide_bright,
                imageRes = R.drawable.preset_bright
            )
        )

        fun byId(id: String?): FoodPreset =
            ALL.firstOrNull { it.id == id } ?: ALL.first()

        /** 调色页/拍摄页的排序：收藏最前、最近用过其次，其余按默认顺序。 */
        fun ordered(favorites: List<String>, recent: List<String>): List<FoodPreset> {
            val favSet = favorites.toSet()
            val recSet = recent.toSet()
            val fav = favorites.mapNotNull { id -> ALL.firstOrNull { it.id == id } }
            val rec = recent.filter { it !in favSet }.mapNotNull { id -> ALL.firstOrNull { it.id == id } }
            val rest = ALL.filter { it.id !in favSet && it.id !in recSet }
            return fav + rec + rest
        }

        /** 卡片上那个色块：用 warmth 推一个接近成片的底色，没有图时兜底。 */
        fun swatch(preset: FoodPreset): Int {
            val w = preset.warmth.coerceIn(-1f, 1f)
            val r = (196 + w * 40).toInt().coerceIn(0, 255)
            val g = (150 - w * 34).toInt().coerceIn(0, 255)
            val b = (112 - w * 52).toInt().coerceIn(0, 255)
            return Color.rgb(r, g, b)
        }
    }
}
