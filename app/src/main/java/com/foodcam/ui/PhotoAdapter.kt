package com.foodcam.ui

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.Size
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.foodcam.PhotoRepository
import com.foodcam.R
import com.foodcam.databinding.ItemPhotoBinding
import java.util.concurrent.Executors

class PhotoAdapter(
    private val onClick: (PhotoRepository.Photo) -> Unit
) : ListAdapter<PhotoRepository.Photo, PhotoAdapter.Holder>(DIFF) {

    private val io = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private val cache = LruCache<String, Bitmap>(48)

    class Holder(val binding: ItemPhotoBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemPhotoBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val photo = getItem(position)
        val key = photo.uri.toString()
        val thumb = holder.binding.thumb

        val cached = cache.get(key)
        if (cached != null) {
            thumb.setImageBitmap(cached)
            thumb.tag = key
        } else {
            thumb.setImageResource(R.drawable.photo_placeholder)
            thumb.tag = key
            val resolver = holder.itemView.context.contentResolver
            io.execute {
                val bitmap = try {
                    resolver.loadThumbnail(photo.uri, Size(360, 360), null)
                } catch (t: Throwable) {
                    null
                }
                if (bitmap != null) {
                    cache.put(key, bitmap)
                    main.post {
                        // holder 可能已经被复用，对一下 tag 再贴
                        if (thumb.tag == key) {
                            thumb.setImageBitmap(bitmap)
                        }
                    }
                }
            }
        }

        holder.binding.root.setOnClickListener { onClick(photo) }
    }

    private companion object {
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
