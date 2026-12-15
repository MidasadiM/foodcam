package com.foodcam.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.foodcam.FoodPreset
import com.foodcam.Press
import com.foodcam.R
import com.foodcam.databinding.ItemFilterChipBinding

/**
 * 拍摄页滤镜面板里的选项。
 *
 * 只有名字，不带色块和图：拍摄时眼睛在取景器上，面板是给"换哪一档"用的。
 * 竖屏走 4 列网格，横屏走单列竖排，同一份数据，布局由 CameraActivity 决定。
 */
class FilterMenuAdapter(
    private val onPick: (FoodPreset) -> Unit
) : RecyclerView.Adapter<FilterMenuAdapter.Holder>() {

    private var items: List<FoodPreset> = emptyList()
    private var selectedId: String = ""
    private var chipHeightDp: Int = 44

    class Holder(val binding: ItemFilterChipBinding) : RecyclerView.ViewHolder(binding.root)

    fun submit(list: List<FoodPreset>, selected: String) {
        items = list
        selectedId = selected
        notifyDataSetChanged()
    }

    fun select(id: String) {
        selectedId = id
        notifyDataSetChanged()
    }

    /**
     * 胶囊高度（dp）。竖屏底部面板两行够宽够高，用 44；横屏变成左侧一条竖面板，
     * 八档要一列塞进 [面板高] 里，得压到 32 才不滚。
     */
    fun setChipHeight(dp: Int) {
        if (chipHeightDp == dp) return
        chipHeightDp = dp
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemFilterChipBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val preset = items[position]
        val chip = holder.binding.chip
        val selected = preset.id == selectedId

        chip.text = preset.label
        chip.isSelected = selected
        val density = holder.itemView.resources.displayMetrics.density
        chip.layoutParams = chip.layoutParams.apply {
            height = (chipHeightDp * density).toInt()
        }
        chip.setTextColor(
            ContextCompat.getColor(
                holder.itemView.context,
                if (selected) R.color.brand else R.color.text_primary
            )
        )
        chip.setOnClickListener { onPick(preset) }
        // 复用的条目先归位，理由同 PresetAdapter
        chip.animate().cancel()
        chip.scaleX = 1f
        chip.scaleY = 1f
        Press.attach(chip, 0.92f)
        holder.itemView.contentDescription = preset.label
    }
}

