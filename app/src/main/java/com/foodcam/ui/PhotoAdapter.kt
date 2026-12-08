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
import com.foodcam.R
import com.foodcam.databinding.ItemPhotoBinding
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class PhotoAdapter(
    private val onClick: (PhotoRepository.Photo) -> Unit
) : ListAdapter<PhotoRepository.Photo, PhotoAdapter.Holder>(DIFF) {

    private val io = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean(false)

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

        holder.binding.root.setOnClickListener { onClick(photo) }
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

    fun shutdown() {
        closed.set(true)
        io.shutdownNow()
        cache.evictAll()
    }

    private companion object {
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
