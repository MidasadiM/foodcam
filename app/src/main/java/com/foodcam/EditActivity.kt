package com.foodcam

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import com.foodcam.databinding.ActivityEditBinding
import com.foodcam.ui.PresetAdapter
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * 调色页。
 *
 * 结构：顶栏（返回 + 当前滤镜）/ 预览（按住看原图）/ 底部（一行滤镜卡片 →
 * 适用菜 + 拍摄提示 → 强度 → 保存）。
 *
 * 预览用长边 1200 的缩小图跑，保存时用 2048 重跑一遍完整流程，参数一致。
 */
class EditActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PATH = "path"
        const val EXTRA_PRESET = "preset"
        private const val PREVIEW_MAX = 1200
        private const val SAVE_MAX = 2048
    }

    private lateinit var binding: ActivityEditBinding
    private lateinit var prefs: Prefs

    /** 转屏时不重新解码图，原始图和渲染结果留在这儿。 */
    private val vm: EditViewModel by viewModels()

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val presetAdapter = PresetAdapter { pick(it) }

    private var original: Bitmap? = null

    @Volatile
    private var rendered: Bitmap? = null

    /** 预览用的两块画布，轮着画。 */
    private val buffers = ArrayList<Bitmap>(2)

    private var preset: FoodPreset = FoodPreset.ALL.first()
    private var strength: Float = 0.7f

    @Volatile
    private var rendering = false

    @Volatile
    private var dirty = false

    /** 手指正按着看原图。渲染完成的那一刻不能把画面抢回去。 */
    @Volatile
    private var comparing = false

    /** 正在保存。保存途中退出不能删源文件，也不能把任务打断。 */
    @Volatile
    private var saving = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityEditBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = Prefs(this)
        preset = FoodPreset.byId(
            vm.presetId ?: intent.getStringExtra(EXTRA_PRESET) ?: prefs.presetId
        )
        strength = if (vm.strength >= 0f) vm.strength else prefs.strength / 100f
        vm.presetId = preset.id
        vm.strength = strength

        binding.presetList.layoutManager = GridLayoutManager(this, 4)
        binding.presetList.adapter = presetAdapter
        presetAdapter.submit(FoodPreset.ALL, preset.id)
        updateTip()

        binding.back.setOnClickListener { finish() }
        binding.cancel.setOnClickListener { finish() }
        binding.save.setOnClickListener { save() }

        binding.strengthSeek.progress = (strength * 100).toInt()
        binding.strengthValue.text = getString(R.string.edit_strength_value, (strength * 100).toInt())
        binding.strengthSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                strength = progress / 100f
                vm.strength = strength
                binding.strengthValue.text =
                    getString(R.string.edit_strength_value, progress)
                requestRender()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        bindHoldToCompare()

        val path = intent.getStringExtra(EXTRA_PATH)
        if (path.isNullOrBlank()) {
            finish()
            return
        }

        // 转屏重建：图还在 ViewModel 里，直接用，不重读
        val cached = vm.original
        if (cached != null) {
            original = cached
            val out = vm.rendered
            if (out != null) {
                rendered = out
                binding.preview.setImageBitmap(out)
            } else {
                requestRender()
            }
        } else {
            loadPreview(path)
        }

        // 保存被打断就白拍了：转屏重建的一瞬间也不能让「保存」再按一次
        if (vm.saving) {
            saving = true
            binding.save.isEnabled = false
            binding.save.text = getString(R.string.edit_saving)
        }
    }

    override fun onStop() {
        super.onStop()
        prefs.presetId = preset.id
        prefs.strength = (strength * 100).toInt()
    }

    override fun onDestroy() {
        // 真正退出才丢图；转屏重建留着，不然又要重新解码
        if (!isChangingConfigurations) {
            vm.original = null
            vm.rendered = null
        }
        // 用 shutdown 不用 shutdownNow：保存正在压缩一张 2048 的大图，
        // 这时候中断会留下半截文件或者干脆丢照片
        io.shutdown()
        // 源图只是拍摄/导入时的缓存，没用处了；保存途中先别删，免得读到一半，
        // 它跑完会自己收（见 save()）。only-owned：只删这个 App 自己生成的临时文件
        if (isFinishing && !saving) {
            TempFiles.delete(TempFiles.owned(this, intent.getStringExtra(EXTRA_PATH)))
        }
        super.onDestroy()
    }

    // ---------- 滤镜 ----------

    private fun pick(picked: FoodPreset) {
        preset = picked
        prefs.presetId = picked.id
        vm.presetId = picked.id
        binding.presetLabel.text = picked.label
        presetAdapter.select(picked.id)
        updateTip()
        requestRender()
    }

    /** 第一行是适用菜，第二行是这个滤镜会把照片变成什么样。 */
    private fun updateTip() {
        binding.presetLabel.text = preset.label
        binding.tipText.text =
            getString(R.string.edit_applies_to, preset.examplesLine) +
                "\n" + getString(preset.editTipRes)
    }

    // ---------- 渲染 ----------

    private fun requestRender() {
        dirty = true
        if (rendering) return
        renderLoop()
    }

    private fun renderLoop() {
        val source = original
        // 页面退出去以后线程池已经关了，这时候再 execute 会抛 RejectedExecutionException
        // 直接把 App 崩掉——拖完滑杆立刻按返回就能撞上
        if (source == null || !dirty || io.isShutdown) {
            rendering = false
            return
        }
        rendering = true
        dirty = false

        val adjust = ColorPipeline.blend(preset.adjust, strength)
        io.execute {
            val out = ColorPipeline.apply(source, adjust, nextBuffer(source.width, source.height))
            main.post {
                rendered = out
                vm.rendered = out
                // 手指还按着在比原图，就别把画面换成处理版
                if (!comparing) binding.preview.setImageBitmap(out)
                renderLoop()
            }
        }
    }

    /**
     * 找一块能复用的画布：两块轮着用，一块在屏幕上显示，另一块正好可以往里画。
     * 拖强度滑杆时每帧都要一张 5MB 的图，不复用的话 GC 一直抖。
     * 绝不能返回正在显示的、或者原图本身——前者会画花正在看的画，后者直接把原图毁了。
     */
    private fun nextBuffer(width: Int, height: Int): Bitmap {
        val shown = rendered
        val reusable = buffers.firstOrNull {
            it !== shown && it !== original && !it.isRecycled &&
                it.width == width && it.height == height
        }
        if (reusable != null) return reusable

        val created = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val victim = buffers.indexOfFirst { it !== shown && it !== original }
        if (victim >= 0) {
            buffers[victim].recycle()
            buffers[victim] = created
        } else {
            buffers.add(created)
        }
        return created
    }

    /** 按住看原图，松手回滤镜。 */
    private fun bindHoldToCompare() {
        binding.preview.setOnTouchListener { view, event ->
            val imageView = view as ImageView
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    comparing = true
                    imageView.setImageBitmap(original)
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    comparing = false
                    imageView.setImageBitmap(rendered ?: original)
                    true
                }

                else -> false
            }
        }
    }

    // ---------- 加载 / 保存 ----------

    private fun loadPreview(path: String) {
        binding.busy.visibility = View.VISIBLE
        io.execute {
            val bitmap = decode(path, PREVIEW_MAX)
            main.post {
                binding.busy.visibility = View.GONE
                if (bitmap == null) {
                    toast(getString(R.string.edit_load_failed))
                    finish()
                    return@post
                }
                original = bitmap
                rendered = bitmap
                vm.original = bitmap
                vm.rendered = bitmap
                binding.preview.setImageBitmap(bitmap)
                requestRender()
            }
        }
    }

    private fun save() {
        val path = intent.getStringExtra(EXTRA_PATH) ?: return
        if (saving) return
        binding.save.isEnabled = false
        binding.save.text = getString(R.string.edit_saving)

        prefs.presetId = preset.id
        prefs.strength = (strength * 100).toInt()
        val adjust = ColorPipeline.blend(preset.adjust, strength)
        saving = true
        vm.saving = true

        io.execute {
            val full = decode(path, SAVE_MAX)
            if (full == null) {
                saving = false
                vm.saving = false
                main.post {
                    binding.save.isEnabled = true
                    binding.save.text = getString(R.string.edit_save)
                    toast(getString(R.string.edit_save_failed))
                }
                return@execute
            }

            val out = ColorPipeline.apply(full, adjust)
            full.recycle()
            val uri = ImageStore.saveJpeg(
                applicationContext,
                out,
                "shiguang_${System.currentTimeMillis()}.jpg"
            )
            out.recycle()

            main.post {
                saving = false
                vm.saving = false
                // 压缩那 1–2 秒里用户可能已经退出去了：只把临时文件收掉，别再动控件
                if (isDestroyed) {
                    TempFiles.delete(TempFiles.owned(this, path))
                    return@post
                }
                if (uri != null) {
                    toast(getString(R.string.edit_saved))
                    finish()
                } else {
                    binding.save.isEnabled = true
                    binding.save.text = getString(R.string.edit_save)
                    toast(getString(R.string.edit_save_failed))
                }
            }
        }
    }

    // ---------- 图片解码 ----------

    private fun decode(path: String, maxSize: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        val longest = max(bounds.outWidth, bounds.outHeight)
        while (longest / (sample * 2) >= maxSize) {
            sample *= 2
        }

        val decoded = BitmapFactory.decodeFile(
            path,
            BitmapFactory.Options().apply { inSampleSize = sample }
        ) ?: return null

        // 中间那几张用完就放：导入的大图转个方向，峰值能多出一整张 4:3 的位图
        val oriented = applyExif(decoded, path)
        if (oriented !== decoded) decoded.recycle()

        val scale = maxSize.toFloat() / max(oriented.width, oriented.height)
        if (scale >= 1f) return oriented

        val scaled = Bitmap.createScaledBitmap(
            oriented,
            (oriented.width * scale).toInt().coerceAtLeast(1),
            (oriented.height * scale).toInt().coerceAtLeast(1),
            true
        )
        if (scaled !== oriented) oriented.recycle()
        return scaled
    }

    /** 相机的 JPEG 用 EXIF 记方向，像素本身没转，这里补上。 */
    private fun applyExif(bitmap: Bitmap, path: String): Bitmap {
        return try {
            val orientation = ExifInterface(path)
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                // 剩下四种 flip/transpose 是"旋转 + 镜像"的组合，导入的图里真的会出现
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    matrix.postRotate(90f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    matrix.postRotate(270f)
                    matrix.postScale(-1f, 1f)
                }
                else -> return bitmap
            }
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        } catch (t: Throwable) {
            bitmap
        }
    }

    // ---------- 小工具 ----------

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
