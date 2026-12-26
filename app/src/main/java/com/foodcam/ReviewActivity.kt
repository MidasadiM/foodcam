package com.foodcam

import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.foodcam.databinding.ActivityReviewBinding
import java.util.concurrent.Executors

/**
 * 拍完的复盘页：上面是刚拍的那张，下面是「编辑 / 保存」。
 *
 * 存在的理由：一拍完就跳调色页，等于逼每个人都走进「调色」这条重路径。
 * 实际用起来多数人只想看一眼、存了继续拍，所以这里给一条一步到位的出口。
 *
 * 两条分支：
 *   - 保存 → 直接按当前的滤镜/强度/锐化成像写进 Pictures/食光，然后回取景器继续拍；
 *   - 编辑 → 进调色页（和以前完全同一条路），保存完自动退回复景器，取消则回到这一页重新选。
 *
 * 「重拍」把这张临时文件删掉直接回取景器——它就是拍摄页 `Transitions.expand` 盖过来的那一页，
 * 所以退出动画也照调色页那套缩回去，两处手感一致。
 */
class ReviewActivity : AppCompatActivity() {

    companion object {
        /** 和 EditActivity 用同一组 key，编辑分支直接把 intent 内容原样转交。 */
        const val EXTRA_PATH = EditActivity.EXTRA_PATH
        const val EXTRA_PRESET = EditActivity.EXTRA_PRESET
        const val EXTRA_ASPECT = EditActivity.EXTRA_ASPECT

        /**
         * 实况照片补录的那段 mp4 的路径（cache 里的 `live_*.mp4`）。
         *
         * 有这个 extra 就说明这一张带实况：保存时是把 mp4 合进 JPEG 一起进相册的。
         * 走编辑分支会丢掉它（调色页只处理位图），所以进编辑前会把它删掉。
         */
        const val EXTRA_LIVE = "foodcam.live_path"

        /** 预览用的最长边：屏幕最大也就 2400px 级别，1400 足够清楚又不至于卡。 */
        private const val PREVIEW_MAX = 1400
    }

    private lateinit var binding: ActivityReviewBinding
    private val io = Executors.newSingleThreadExecutor()

    private var preset: FoodPreset = FoodPreset.ALL.first()
    private var aspect: CaptureAspect? = null

    /** 已在存/已在跳转：连点只认第一次。 */
    private var busy = false
    private var closing = false

    /** 这张临时 jpg 的路径；调色页退出时会把它删掉，所以每次用之前要验一下还在不在。 */
    private var shotPath: String? = null

    /** 实况那段 mp4 的路径，没有实况就是 null。 */
    private var livePath: String? = null

    /** 编辑页存成功会回 RESULT_OK，那说明这张已经进相册了，这一页跟着退。 */
    private val editLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                setResult(RESULT_OK, result.data)
                closeWithTransition()
                return@registerForActivityResult
            }
            // 取消编辑：调色页退出时会把这张临时文件删掉（它就是这么设计的），
            // 那这里已经没法再「保存」了，直接退回取景器，别留一个按了会报错的按钮。
            val file = TempFiles.owned(this, shotPath)
            if (file == null || !file.exists()) {
                closeWithTransition()
            }
            // 文件还在：留在这一页，用户还能再选保存或者重拍
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityReviewBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val path = intent.getStringExtra(EXTRA_PATH)
        shotPath = path
        if (path.isNullOrBlank()) {
            finish()
            return
        }

        val prefs = Prefs(this)
        preset = FoodPreset.byId(intent.getStringExtra(EXTRA_PRESET) ?: prefs.presetId)
        aspect = intent.getStringExtra(EXTRA_ASPECT)?.let { CaptureAspect.byId(it) }
        binding.presetName.text = preset.label

        // 实况：文件还在才认（补录失败时拍摄页本来就不会传这个 extra）
        val live = TempFiles.ownedLive(this, intent.getStringExtra(EXTRA_LIVE))
        if (live != null && live.isFile && live.length() > 0) {
            livePath = live.absolutePath
            binding.liveBadge.visibility = View.VISIBLE
        }

        binding.retake.setOnClickListener {
            Haptics.tick(binding.retake)
            closeWithTransition()
        }
        binding.edit.setOnClickListener {
            Haptics.tick(binding.edit)
            // 调色页只吃位图，进来就是静态图了：这段视频留着也没人要，先删掉再进去
            TempFiles.delete(TempFiles.ownedLive(this, livePath))
            livePath = null
            binding.liveBadge.visibility = View.GONE
            val next = Intent(this, EditActivity::class.java)
                .putExtra(EditActivity.EXTRA_PATH, path)
                .putExtra(EditActivity.EXTRA_PRESET, preset.id)
                .putExtra(EditActivity.EXTRA_ASPECT, aspect?.id)
            editLauncher.launch(next)
        }
        binding.save.setOnClickListener {
            Haptics.click(binding.save)
            save(path, prefs)
        }
        Press.attach(binding.retake, binding.edit, binding.save)
        Transitions.enter(this)
        Transitions.installBackGesture(this)

        loadPreview(path, prefs)
    }

    /**
     * 预览：解码 → 套当前滤镜 → 淡入。
     *
     * 锐化不在预览里做：它是逐像素卷积，为了看一眼而在一张 1400px 上跑一遍不值当；
     * 存盘那一份会做（见 ShotExport.save），所以成片比预览更锐一点，方向是对的。
     */
    private fun loadPreview(path: String, prefs: Prefs) {
        val strength = prefs.strength / 100f
        io.execute {
            val raw = ShotExport.load(this, path, aspect, PREVIEW_MAX)
            val shown: Bitmap? = if (raw == null) {
                null
            } else {
                val adjust = ColorPipeline.blend(prefs.tuned(preset.adjust), strength).copy(sharpen = 0f)
                val out = ColorPipeline.apply(raw, adjust)
                raw.recycle()
                out
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    shown?.recycle()
                    return@runOnUiThread
                }
                binding.busy.visibility = View.GONE
                if (shown == null) {
                    toast(getString(R.string.review_load_failed))
                    return@runOnUiThread
                }
                binding.photo.setImageBitmap(shown)
                binding.photo.alpha = 0f
                binding.photo.animate().alpha(1f).setDuration(240).start()
            }
        }
    }

    /** 保存：整条成像链跑在后台，落地了才关页面。 */
    private fun save(path: String, prefs: Prefs) {
        if (busy) return
        busy = true
        binding.save.text = getString(R.string.edit_saving)
        binding.save.isEnabled = false
        binding.edit.isEnabled = false
        binding.busy.visibility = View.VISIBLE

        io.execute {
            val uri = ShotExport.save(
                applicationContext,
                path,
                aspect,
                preset,
                prefs.strength / 100f,
                prefs.sharpenPercent,
                ImageStore.newDisplayName(
                    applicationContext,
                    ShotClock.nameTime(prefs, path)
                ),
                prefs.stripPrivateExif,
                // 和拍摄页取景器、这一页的预览同一套参数（含调色板手调的对比/饱和）
                baseAdjust = prefs.tuned(preset.adjust),
                // 实况：这段 mp4 会在 ImageStore 里被合进 JPEG 尾部，成为一张动态照片
                liveVideo = TempFiles.ownedLive(this@ReviewActivity, livePath)
            )
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                binding.busy.visibility = View.GONE
                if (uri == null) {
                    busy = false
                    binding.save.text = getString(R.string.review_save)
                    binding.save.isEnabled = true
                    binding.edit.isEnabled = true
                    toast(getString(R.string.edit_save_failed))
                    return@runOnUiThread
                }
                Haptics.strong(binding.save)
                toast(getString(R.string.edit_saved))
                setResult(RESULT_OK, Intent().putExtra(EditActivity.EXTRA_RESULT_URI, uri.toString()))
                closeWithTransition()
            }
        }
    }

    /** 退出：往下退一点淡出（见 Transitions.exit），退出时把这张临时文件收掉。 */
    private fun closeWithTransition() {
        if (closing || isFinishing) return
        closing = true
        TempFiles.delete(TempFiles.owned(this, shotPath))
        TempFiles.delete(TempFiles.ownedLive(this, livePath))
        Transitions.exit(this)
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdown()
    }

    private fun toast(message: String) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
    }
}
