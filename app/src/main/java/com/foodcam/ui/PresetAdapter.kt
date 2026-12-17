package com.foodcam.ui

import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.foodcam.FoodPreset
import com.foodcam.Press
import com.foodcam.R
import com.foodcam.databinding.ItemPresetBinding

/**
 * 调色页的预设卡片。
 *
 * 缩略图优先用「用户自己这张照片套上该档滤镜」的结果（见 EditActivity 的
 * makeThumbs）：八格同源，横向比的是滤镜而不是八盘不同的菜。
 * 还没算好、或者照片读失败时，退回 preset.imageRes / preset_<id> / 色块，
 * 少一张图不会崩，只是那格显示纯色。
 */
class PresetAdapter(
    private val onPick: (FoodPreset) -> Unit,
    private val onToggleFavorite: (FoodPreset) -> Unit = {}
) : RecyclerView.Adapter<PresetAdapter.Holder>() {

    private var items: List<FoodPreset> = emptyList()
    private var selectedId: String = ""
    private var favoriteIds: Set<String> = emptySet()
    private val resolved = HashMap<String, Int>()

    /** 同一张样张套上各档滤镜的结果，key 是 preset.id。 */
    private var thumbs: Map<String, android.graphics.Bitmap> = emptyMap()

    class Holder(val binding: ItemPresetBinding) : RecyclerView.ViewHolder(binding.root)

    fun submit(list: List<FoodPreset>, selected: String, favorites: Set<String> = favoriteIds) {
        items = list
        selectedId = selected
        favoriteIds = favorites
        notifyDataSetChanged()
    }

    fun submitThumbs(map: Map<String, android.graphics.Bitmap>) {
        thumbs = map
        notifyDataSetChanged()
    }

    fun select(id: String) {
        selectedId = id
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemPresetBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val preset = items[position]
        val b = holder.binding
        val context = holder.itemView.context
        // 横向滤镜条：竖屏紧凑，横屏给更大预览图
        val landscape = context.resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val density = context.resources.displayMetrics.density
        val lp = holder.itemView.layoutParams
        lp.width = ((if (landscape) 96 else 72) * density).toInt()
        holder.itemView.layoutParams = lp
        val thumbBox = b.swatch.parent as View
        val thumbLp = thumbBox.layoutParams
        thumbLp.height = ((if (landscape) 108 else 82) * density).toInt()
        thumbBox.layoutParams = thumbLp

        val thumb = thumbs[preset.id]
        val drawableId = resolve(context, preset)
        if (thumb != null) {
            b.swatch.setImageBitmap(thumb)
        } else if (drawableId != 0) {
            b.swatch.setImageResource(drawableId)
        } else {
            b.swatch.setImageDrawable(ColorDrawable(FoodPreset.swatch(preset)))
        }

        val selected = preset.id == selectedId
        b.ring.visibility = if (selected) View.VISIBLE else View.GONE
        b.name.text = if (preset.id in favoriteIds) "★ ${preset.label}" else preset.label
        b.name.setTextColor(
            ContextCompat.getColor(
                context,
                if (selected) R.color.brand else R.color.text_secondary
            )
        )
        b.root.setOnClickListener { onPick(preset) }
        b.root.setOnLongClickListener {
            onToggleFavorite(preset)
            true
        }
        // 复用的格子可能是上次按到一半被回收的，先归位再挂按压反馈，不然会带着缩小状态出现在别处
        b.root.animate().cancel()
        b.root.scaleX = 1f
        b.root.scaleY = 1f
        Press.attach(b.root, 0.92f)
    }

    /** 先看显式填的 imageRes，再按 preset_<id> 找，找不到返回 0。结果缓存，避免每帧反射。 */
    private fun resolve(context: Context, preset: FoodPreset): Int {
        if (preset.imageRes != 0) return preset.imageRes
        resolved[preset.id]?.let { return it }
        val id = context.resources.getIdentifier(
            "preset_${preset.id}",
            "drawable",
            context.packageName
        )
        resolved[preset.id] = id
        return id
    }
}
