package com.foodcam

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.foodcam.databinding.ActivityPhotoViewerBinding
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/**
 * 应用内看图页：点首页任意一张照片进来。
 *
 * 以前这里直接 ACTION_VIEW 把图丢给系统的看图应用，等于把用户送出去，也没法删、没法再调色。
 * 现在自己看：双指捏合放大、单指拖动看边角、双击在「适配」和「2 倍」之间切。
 *
 * 出口两个：
 *   · 再调色 —— 把这张图复制成 cache 里的临时文件，走和「选张照片」完全一样的调色链路；
 *   · 删除   —— 本 App 自己写进 Pictures/食光 的行，MediaStore 允许直接删。
 */
class PhotoViewerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_URI = "uri"
        /** 在相册里的位置（从 0 起）和总张数，只用来显示右上角的「3 / 12」。 */
        const val EXTRA_INDEX = "index"
        const val EXTRA_TOTAL = "total"

        /** 解码上限：再大也是拿来看的，2600 的长边足够放大到看细节。 */
        private const val MAX_PIXEL = 2600
        private const val DOUBLE_TAP_SCALE = 2f
    }

    private lateinit var binding: ActivityPhotoViewerBinding
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private var bitmap: Bitmap? = null
    private val matrix = Matrix()
    private val values = FloatArray(9)

    /** 适配尺寸时用的缩放比，双击要拿它判断「现在是不是原始适配状态」。 */
    private var fitScale = 1f
    private var lastX = 0f
    private var lastY = 0f

    private lateinit var uri: Uri

    /**
     * 「再调色」→ 调色页。回来时把结果（被覆盖的那条 uri）原样带回主界面，
     * 主界面据此作废缩略图缓存；和导入链路一样走 EXTRA_REPLACE_URI 原地覆盖。
     */
    private val editLauncher =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) setResult(RESULT_OK, result.data)
            finish()
        }

    private val scaleDetector by lazy {
        ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val factor = detector.scaleFactor.coerceIn(0.5f, 2f)
                matrix.postScale(factor, factor, detector.focusX, detector.focusY)
                binding.photo.imageMatrix = matrix
                return true
            }
        })
    }

    private val gestureDetector by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                Haptics.click(binding.photoBox)
                matrix.getValues(values)
                val current = values[Matrix.MSCALE_X]
                if (current <= fitScale * 1.05f) {
                    // 放大 2 倍是相对「适配尺寸」算的，不是绝对的 2.0——大图适配后可能只有 0.4
                    val target = fitScale * DOUBLE_TAP_SCALE
                    matrix.postScale(target / current, target / current, e.x, e.y)
                    binding.photo.imageMatrix = matrix
                } else {
                    applyFit()
                }
                return true
            }
        })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPhotoViewerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val raw = intent.getStringExtra(EXTRA_URI)
        if (raw.isNullOrBlank()) {
            finish()
            return
        }
        uri = Uri.parse(raw)

        // 状态栏/导航栏底下不留黑条：上下各让出系统栏那么高
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        val index = intent.getIntExtra(EXTRA_INDEX, -1)
        val total = intent.getIntExtra(EXTRA_TOTAL, -1)
        binding.counter.text =
            if (index >= 0 && total > 0) "${index + 1} / $total" else ""

        binding.back.setOnClickListener {
            Haptics.tick(binding.back)
            finish()
        }
        binding.reedit.setOnClickListener {
            Haptics.click(binding.reedit)
            reedit()
        }
        binding.delete.setOnClickListener {
            Haptics.tick(binding.delete)
            confirmDelete()
        }
        // 拍完最想干的一件事：发出去。以前这里没有出口，只能退回主屏再翻系统相册
        binding.share.setOnClickListener {
            Haptics.click(binding.share)
            Share.send(this, uri, getString(R.string.share_chooser))
        }
        // 返回手势跟手：这一页是"看一张图"，退回去没有哪颗按钮可以缩回去，
        // 所以只做跟手缩放，松手直接 finish
        Transitions.installBackGesture(this)
        Press.attach(binding.back, binding.reedit, binding.delete, binding.share)
        binding.photoBox.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            gestureDetector.onTouchEvent(event)
            if (!scaleDetector.isInProgress) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        lastX = event.x
                        lastY = event.y
                    }

                    MotionEvent.ACTION_MOVE -> {
                        matrix.postTranslate(event.x - lastX, event.y - lastY)
                        binding.photo.imageMatrix = matrix
                        lastX = event.x
                        lastY = event.y
                    }
                }
            }
            true
        }

        load()
    }

    private fun load() {
        binding.busy.visibility = View.VISIBLE
        io.execute {
            val decoded = runCatching { decode(uri) }.getOrNull()
            main.post {
                if (isFinishing || isDestroyed) {
                    decoded?.recycle()
                    return@post
                }
                binding.busy.visibility = View.GONE
                if (decoded == null) {
                    toast(getString(R.string.viewer_read_failed))
                    finish()
                    return@post
                }
                bitmap = decoded
                binding.photo.alpha = 0f
                binding.photo.setImageBitmap(decoded)
                binding.photo.animate().alpha(1f).setDuration(260L).start()
                // 等 ImageView 量完再算矩阵，不然拿到的是 0×0
                binding.photo.post { applyFit() }
            }
        }
    }

    /** 按「完整放进屏幕」重算矩阵；转屏、双击复位、首次加载都走这里。 */
    private fun applyFit() {
        val bmp = bitmap ?: return
        val vw = binding.photo.width.toFloat()
        val vh = binding.photo.height.toFloat()
        if (vw <= 0f || vh <= 0f) return
        val scale = min(vw / bmp.width, vh / bmp.height)
        fitScale = scale
        matrix.setScale(scale, scale)
        matrix.postTranslate((vw - bmp.width * scale) / 2f, (vh - bmp.height * scale) / 2f)
        binding.photo.imageMatrix = matrix
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // 转屏后屏幕宽高换了，适配矩阵要重算（图不重新解码）
        main.post { applyFit() }
    }

    /** 把当前这张图拷进 cache，交给调色页——和「选张照片」是同一条链路。 */
    private fun reedit() {
        binding.reedit.isEnabled = false
        io.execute {
            val file = TempFiles.newImport(this)
            val ok = runCatching {
                contentResolver.openInputStream(uri)?.use { input ->
                    file.outputStream().use { output -> input.copyTo(output) }
                }
                file.length() > 0
            }.getOrDefault(false)
            if (!ok) TempFiles.delete(file)

            main.post {
                if (isFinishing || isDestroyed) {
                    TempFiles.delete(file)
                    return@post
                }
                binding.reedit.isEnabled = true
                if (ok) {
                    // 看图页这张已经是相册里的一条：调色存盘原地覆盖它，不再新建一张
                    editLauncher.launch(
                        Intent(this, EditActivity::class.java)
                            .putExtra(EditActivity.EXTRA_PATH, file.absolutePath)
                            .putExtra(EditActivity.EXTRA_REPLACE_URI, uri.toString())
                    )
                } else {
                    toast(getString(R.string.main_import_failed))
                }
            }
        }
    }

    private fun confirmDelete() {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.viewer_delete_title))
            .setMessage(getString(R.string.viewer_delete_msg))
            .setNegativeButton(getString(R.string.edit_cancel), null)
            .setPositiveButton(getString(R.string.viewer_delete)) { _, _ -> delete() }
            .show()
    }

    private fun delete() {
        val removed = runCatching { contentResolver.delete(uri, null, null) }.getOrDefault(0)
        if (removed > 0) {
            // 删是收不回来的动作，给最实的一下确认"真的删了"
            Haptics.strong(binding.delete)
            setResult(RESULT_OK)
            toast(getString(R.string.viewer_deleted))
            finish()
        } else {
            toast(getString(R.string.viewer_delete_failed))
        }
    }

    /**
     * 按长边 [MAX_PIXEL] 采样解码。先走 ContentResolver；个别机型对自家 MediaStore
     * uri 的流解码会失败，失败就把字节拷到 cache 再按文件路径解，仍按采样缩小内存。
     */
    private fun decode(target: Uri): Bitmap? {
        val resolver = contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsOk = runCatching {
            resolver.openInputStream(target)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            } != null
        }.getOrDefault(false)

        if (boundsOk && bounds.outWidth > 0 && bounds.outHeight > 0) {
            var sample = 1
            val longest = max(bounds.outWidth, bounds.outHeight)
            while (longest / sample > MAX_PIXEL) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            val streamed = runCatching {
                resolver.openInputStream(target)?.use {
                    BitmapFactory.decodeStream(it, null, options)
                }
            }.getOrNull()
            if (streamed != null) return streamed
        }

        // 兜底：拷到本地文件，用 decodeFile 解（顺便按文件大小再定一次采样）
        val tmp = File(cacheDir, "view_${System.currentTimeMillis()}.jpg")
        return try {
            val copied = runCatching {
                resolver.openInputStream(target)?.use { input ->
                    tmp.outputStream().use { output -> input.copyTo(output) }
                }
                tmp.length() > 0
            }.getOrDefault(false)
            if (!copied) return null
            val fbBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(tmp.absolutePath, fbBounds)
            if (fbBounds.outWidth <= 0 || fbBounds.outHeight <= 0) return null
            var sample = 1
            val longest = max(fbBounds.outWidth, fbBounds.outHeight)
            while (longest / sample > MAX_PIXEL) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeFile(tmp.absolutePath, options)
        } catch (t: Throwable) {
            null
        } finally {
            runCatching { tmp.delete() }
        }
    }
    override fun onDestroy() {
        io.shutdownNow()
        bitmap?.recycle()
        bitmap = null
        super.onDestroy()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
