package com.foodcam.ui

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.Size
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.foodcam.PhotoRepository
import com.foodcam.Press
import com.foodcam.R
import com.foodcam.databinding.ItemPhotoBinding
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 胶卷网格。
 *
 * 两种状态：平常点开看图；长按进入多选，这时点一下是勾选/取消，右上角出现黄点，
 * 没选中的格子压一层暗罩（选中那张保持原色，眼睛能一直盯着它）。
 */
class PhotoAdapter(
    private val onClick: (PhotoRepository.Photo) -> Unit,
    private val onLongClick: (PhotoRepository.Photo) -> Unit
) : ListAdapter<PhotoRepository.Photo, PhotoAdapter.Holder>(DIFF) {

    private val io = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean(false)

    /** 是否处在多选状态。由主界面推过来，adapter 自己不判断。 */
    private var selecting = false

    /** 已选中的照片（按 uri 认）。 */
    private var selected: Set<String> = emptySet()

    /**
     * 按字节算，不按张数算。
     *
     * 按张数算的话，一张缩略图多大是解出来的结果说了算，屏一变、尺寸一变，
     * 48 张可能是 6MB 也可能是 40MB。上限取最大堆的 1/8，封顶 32MB，
     * 网格缩略图用不了更多。
     */
    private val cache: LruCache<String, Bitmap> = object : LruCache<String, Bitmap>(cacheSizeKb()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    class Holder(val binding: ItemPhotoBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemPhotoBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val photo = getItem(position)
        val key = photo.uri.toString()
        val thumb = holder.binding.thumb

        // 先认领位置，解码回来再对一次，防止快速滑动时贴到别的格子上
        thumb.tag = key

        val cached = cache.get(key)
        if (cached != null) {
            thumb.setImageBitmap(cached)
        } else {
            thumb.setImageResource(R.drawable.photo_placeholder)
            val resolver = holder.itemView.context.contentResolver
            val side = thumbSide(holder.itemView)
            io.execute {
                if (closed.get()) return@execute
                val bitmap = try {
                    resolver.loadThumbnail(photo.uri, Size(side, side), null)
                } catch (t: Throwable) {
                    // 照片被删了、或者系统不给读，留占位就行
                    null
                }
                if (bitmap == null) return@execute
                if (closed.get()) return@execute

                cache.put(key, bitmap)
                main.post {
                    if (!closed.get() && thumb.tag == key) {
                        thumb.setImageBitmap(bitmap)
                    }
                }
            }
        }

        bindSelection(holder, key)
        holder.binding.root.setOnClickListener { onClick(photo) }
        holder.binding.root.setOnLongClickListener {
            onLongClick(photo)
            true
        }
        // 复用的格子可能上次按到一半被回收，先归位再挂按压反馈
        holder.binding.root.animate().cancel()
        holder.binding.root.scaleX = 1f
        holder.binding.root.scaleY = 1f
        Press.attach(holder.binding.root, 0.97f)
    }

    /** 只刷选中态的时候走这条，不重新解码缩略图。 */
    override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) {
            super.onBindViewHolder(holder, position, payloads)
            return
        }
        bindSelection(holder, getItem(position).uri.toString())
    }

    private fun bindSelection(holder: Holder, key: String) {
        val checked = selecting && selected.contains(key)
        holder.binding.check.visibility = if (checked) View.VISIBLE else View.GONE
        // 选中那张不加暗罩：它是"我要删的"，必须看清
        holder.binding.scrim.visibility =
            if (selecting && !checked) View.VISIBLE else View.GONE
    }

    /**
     * 主界面把多选状态推过来。只刷可见区域的选中态，用 payload 跳过缩略图重解。
     */
    fun setSelection(selecting: Boolean, selected: Set<String>) {
        if (this.selecting == selecting && this.selected == selected) return
        this.selecting = selecting
        this.selected = selected
        notifyItemRangeChanged(0, itemCount, PAYLOAD_SELECTION)
    }

    /** 网格固定 3 列。按屏幕宽除以 3 取，宁可比实际格子大一点，也不要放大发虚。 */
    private fun thumbSide(view: View): Int {
        val width = view.resources.displayMetrics.widthPixels
        return (width / 3).coerceAtLeast(240)
    }

    /** 内存吃紧时只砍一半，全清掉会让可见的格子一起重新解码，反而更卡。 */
    fun trimCache() {
        cache.trimToSize(cache.maxSize() / 2)
    }

    /**
     * 这张图在磁盘上被原地改写了（导入的照片调完色覆盖回原条目）：
     * 缓存里的缩略图已经过期，作废并重解那一格。uri 不变，DiffUtil 看不出任何变化。
     */
    fun invalidate(uri: android.net.Uri) {
        val key = uri.toString()
        cache.remove(key)
        val index = currentList.indexOfFirst { it.uri == uri }
        if (index >= 0) notifyItemChanged(index)
    }

    fun shutdown() {
        closed.set(true)
        io.shutdownNow()
        cache.evictAll()
    }

    private companion object {
        /** 只刷选中态用的 payload，见 onBindViewHolder(holder, position, payloads)。 */
        const val PAYLOAD_SELECTION = "selection"

        fun cacheSizeKb(): Int {
            val maxKb = (Runtime.getRuntime().maxMemory() / 1024).toInt()
            return (maxKb / 8).coerceIn(4 * 1024, 32 * 1024)
        }

        val DIFF = object : DiffUtil.ItemCallback<PhotoRepository.Photo>() {
            override fun areItemsTheSame(
                oldItem: PhotoRepository.Photo,
                newItem: PhotoRepository.Photo
            ): Boolean = oldItem.uri == newItem.uri

            override fun areContentsTheSame(
                oldItem: PhotoRepository.Photo,
                newItem: PhotoRepository.Photo
            ): Boolean = oldItem == newItem
        }
    }
}