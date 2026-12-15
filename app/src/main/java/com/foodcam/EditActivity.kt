package com.foodcam

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Rect
import android.content.Intent
import android.content.res.Configuration
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.foodcam.databinding.ActivityEditBinding
import com.foodcam.ui.PresetAdapter
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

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

        /**
         * 存盘时覆盖这条相册条目（导入的照片走这条），而不是再新建一张。
         * 不传就是老行为：处理完写一张新的。
         */
        const val EXTRA_REPLACE_URI = "replace_uri"

        /** 保存成功后回给主界面的那条 uri，主界面拿它清掉旧缩略图缓存。 */
        const val EXTRA_RESULT_URI = "saved_uri"

        /** 拍摄时选的比例。相册导入的图不带这个 extra，就保持原样不裁。 */
        const val EXTRA_ASPECT = "aspect"
        private const val PREVIEW_MAX = 1200
        private const val SAVE_MAX = 4096
        const val SHARPEN_AMOUNT = 0.18f

        /** 卡片缩略图的尺寸：卡片图区约 1.5:1，八张都从这一块上出。 */
        private const val THUMB_W = 240
        private const val THUMB_H = 160

        /** 拖强度滑杆时每帧都会喊一次，等手停再算缩略图。 */
        private const val THUMB_DEBOUNCE = 180L

        /** 解码完成到完全显示用的淡入时长。再长会显得"加载中"。 */
        private const val FADE_IN_MS = 260L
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
    private var sharpen: Boolean = false

    /** 拍摄时选的成片比例；null 表示不裁（相册导入的图走这条）。 */
    private var aspect: CaptureAspect? = null

    /** 用户在调色页里手动转了几个 90°（0–3）。和解码时的 EXIF 方向是两个独立的东西。 */
    private var rotateSteps = 0

    /** 手动裁切比例（短边/长边）；null = 不额外裁。 */
    private var cropRatio: Float? = null

    /** 导入进来的那张在相册里的条目；非空就表示存盘要覆盖它，而不是新建。 */
    private var replaceUri: Uri? = null

    /** 这次保存最终落在哪条 uri 上，回给主界面清缩略图缓存用。 */
    @Volatile
    private var savedUri: Uri? = null

    @Volatile
    private var rendering = false

    @Volatile
    private var dirty = false

    /** 手指正按着看原图。渲染完成的那一刻不能把画面抢回去。 */
    @Volatile
    private var comparing = false

    /** 挂到 ViewModel 上的保存收尾回调；转屏时新实例会用自己那一份把旧的顶掉。 */
    private val saveFinished: (Boolean) -> Unit = { ok -> onSaveFinished(ok) }

    /** 缩略图用的样张：原图居中裁成 3:2 再缩到 THUMB_W×THUMB_H。 */
    private var thumbBase: Bitmap? = null

    /** 每算一轮 +1，回来时对不上就丢掉（用户还在拖滑杆）。 */
    private var thumbGeneration = 0

    /** 抖动窗口到了以后真要跑的那一轮。 */
    private val thumbTick = Runnable { generateThumbs() }

    /** 强度滑杆上一次给过触感的位置，见 onProgressChanged。 */
    private var lastStrengthTick = Int.MIN_VALUE

    /** 已经在播收起动画了：保存成功和返回连点两次也只关一次，别两个 collapse 叠着跑。 */
    private var closing = false

    /** 拖强度滑杆前的状态：松手时和现在不一样才记一条撤销。 */
    private var strengthEditStart: EditSnapshot? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityEditBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 横屏把系统栏收掉：这一版是「照片占满左手 + 面板占满右手」，
        // 顶上那条 40dp 的状态栏会把「返回」挤到照片外面去（vc43 横屏截图量过）。
        // 竖屏照旧让出状态栏，不动。
        setSystemBarsHidden(
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        )

        prefs = Prefs(this)
        preset = FoodPreset.byId(
            vm.presetId ?: intent.getStringExtra(EXTRA_PRESET) ?: prefs.presetId
        )
        strength = if (vm.strength >= 0f) vm.strength else prefs.strength / 100f
        sharpen = vm.sharpen ?: prefs.sharpenEnabled
        // 拍摄页带了比例就按它裁；相册导入没带，保持原图
        aspect = intent.getStringExtra(EXTRA_ASPECT)?.let { CaptureAspect.byId(it) }
        vm.presetId = preset.id
        vm.strength = strength
        vm.sharpen = sharpen
        // 转屏重建后拉回来：裁切和旋转是用户做的动作，不能一转身就还原
        rotateSteps = vm.rotateSteps
        cropRatio = vm.cropRatio
        replaceUri = intent.getStringExtra(EXTRA_REPLACE_URI)?.let { Uri.parse(it) }

        binding.presetList.layoutManager = GridLayoutManager(this, 4)
        // 列间距 8dp，首列左边与末列右边贴齐面板 16dp 内容线（色卡不再比下面文字多缩进 5dp）
        val colGap = (8 * resources.displayMetrics.density).toInt()
        binding.presetList.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
                val pos = parent.getChildAdapterPosition(view)
                if (pos == RecyclerView.NO_POSITION) return
                val col = pos % 4
                outRect.left = if (col == 0) 0 else colGap / 2
                outRect.right = if (col == 3) 0 else colGap / 2
            }
        })
        binding.presetList.adapter = presetAdapter
        presetAdapter.submit(FoodPreset.ALL, preset.id)
        updateTip()

        binding.back.setOnClickListener {
            Haptics.tick(binding.back)
            closeWithTransition()
        }
        binding.cancel.setOnClickListener {
            Haptics.tick(binding.cancel)
            closeWithTransition()
        }
        binding.save.setOnClickListener { save() }
        Press.attach(binding.back, binding.cancel, binding.save, binding.undoButton, binding.redoButton)
        binding.undoButton.setOnClickListener {
            Haptics.tick(binding.undoButton)
            undo()
        }
        binding.redoButton.setOnClickListener {
            Haptics.tick(binding.redoButton)
            redo()
        }
        updateUndoUi()

        // 返回手势跟手，松手往下退一点淡出（见 Transitions.installBackGesture / exit）
        Transitions.enter(this)
        Transitions.installBackGesture(this)

        binding.strengthSeek.progress = (strength * 100).toInt()
        binding.strengthValue.text = getString(R.string.edit_strength_value, (strength * 100).toInt())
        binding.sharpenToggle.setOnClickListener {
            Haptics.click(binding.sharpenToggle)
            pushHistory()
            sharpen = !sharpen
            vm.sharpen = sharpen
            prefs.sharpenEnabled = sharpen
            updateSharpenUi()
            requestRender()
        }
        updateSharpenUi()

        binding.cropButton.setOnClickListener {
            Haptics.tick(binding.cropButton)
            showCropMenu()
        }
        // 「裁剪 原始比例 ⌄」整段都可点，和右侧胶囊一样明确
        binding.cropValue.setOnClickListener {
            Haptics.tick(binding.cropButton)
            showCropMenu()
        }
        binding.rotateButton.setOnClickListener {
            Haptics.click(binding.rotateButton)
            pushHistory()
            rotateSteps = (rotateSteps + 1) % 4
            vm.rotateSteps = rotateSteps
            reloadPreview()
        }
        Press.attach(binding.cropButton, binding.cropValue, binding.rotateButton)
        updateCropUi()

        binding.strengthSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                // 每跨 5% 震一下：强度是 0~100，太密就成连续震动了
                if (kotlin.math.abs(progress - lastStrengthTick) >= 5) {
                    lastStrengthTick = progress
                    Haptics.tick(seekBar)
                }
                strength = progress / 100f
                vm.strength = strength
                binding.strengthValue.text =
                    getString(R.string.edit_strength_value, progress)
                // 卡片跟着滑杆走：显示的就是这一档在当前强度下的样子
                requestThumbs()
                requestRender()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                strengthEditStart = snapshot()
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val start = strengthEditStart ?: return
                strengthEditStart = null
                if (start != snapshot()) {
                    vm.undoStack.add(start)
                    vm.redoStack.clear()
                    updateUndoUi()
                }
            }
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
            prepareThumbs(cached)
            val out = vm.rendered
            if (out != null) {
                rendered = out
                binding.preview.setImageBitmap(out)
                fadeInPreview()
            } else {
                requestRender()
            }
        } else {
            loadPreview(path)
        }

        // 保存跨转屏：回调挂到当前实例，转屏重建后由新实例收尾；
        // 保存途中重建的一瞬间也不能让「保存」再按一次，按钮状态一律看 ViewModel
        vm.onSaveFinished = saveFinished
        syncSaveButton()
    }

    override fun onResume() {
        super.onResume()
        // 回到前台／转屏重建后，按 ViewModel 里的真实状态摆按钮，别让旧实例的禁用态粘住
        syncSaveButton()
    }

    /**
     * 横屏收掉系统栏（和拍摄页同一套做法，见 CameraActivity.setSystemBarsHidden）。
     * 用 BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE：想瞄一眼时间，从边上划一下还会临时出来。
     */
    private fun setSystemBarsHidden(hidden: Boolean) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (hidden) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    /** 保存键的两种样子都从这里出，避免同一个判断写在三个地方。 */
    private fun syncSaveButton() {
        val busy = vm.saving
        binding.save.isEnabled = !busy
        binding.save.text =
            getString(if (busy) R.string.edit_saving else R.string.edit_save)
    }

    override fun onStop() {
        super.onStop()
        prefs.presetId = preset.id
        prefs.strength = (strength * 100).toInt()
        prefs.sharpenEnabled = sharpen
    }

    override fun onDestroy() {
        // 抖动窗口还挂着的话，别让它在页面走后往已销毁的 adapter 上发图
        main.removeCallbacks(thumbTick)
        // 只摘自己挂上去的回调：转屏时新实例已经接了，旧实例不能把它抹掉
        if (vm.onSaveFinished === saveFinished) vm.onSaveFinished = null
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
        if (isFinishing && !vm.saving) {
            TempFiles.delete(TempFiles.owned(this, intent.getStringExtra(EXTRA_PATH)))
        }
        // 位图不在这里 recycle：线程池是 shutdown（不是 shutdownNow），
        // 已经排上的渲染任务还会跑完，这时回收会和它抢同一块像素，直接崩。
        // 交给 GC 收，代价只是几 MB 的延迟释放。
        super.onDestroy()
    }

    // ---------- 滤镜 ----------

    private fun pick(picked: FoodPreset) {
        Haptics.tick(binding.presetList)
        if (picked.id != preset.id) pushHistory()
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

    /** 锐化状态不靠开关图标猜：文字直接显示「已开启 / 已关闭」，形状跟拍摄页的胶囊对齐。 */
    private fun updateSharpenUi() {
        val toggle = binding.sharpenToggle
        val stateRes = if (sharpen) R.string.edit_sharpen_on else R.string.edit_sharpen_off
        toggle.text = getString(stateRes)
        toggle.contentDescription = getString(R.string.edit_sharpen_state, getString(stateRes))
        // 选中态交给 drawable 的 state_selected 管：黄线黄字 = 开着，发丝线灰字 = 关着
        toggle.isSelected = sharpen
        toggle.setTextColor(
            getColor(if (sharpen) R.color.brand else R.color.text_secondary)
        )
    }

    // ---------- 裁剪 / 旋转 ----------

    /**
     * 裁剪只提供「按比例居中裁」这一种。
     *
     * 不做拖框自由裁：那要一整块手势层、八向把手和实时预览，代价比这一屏其他东西加起来都大；
     * 而食物照真正需要的就两件事——歪了转正、构图松了裁紧。比例裁正好覆盖后者。
     * 注意 AspectCrop 只认「短边/长边」，所以 4:3 和 3:4 是同一个框，菜单里只列一个。
     */
    private fun showCropMenu() {
        val ratios = arrayOf(
            R.string.edit_crop_original to null,
            R.string.edit_crop_1_1 to 1f,
            R.string.edit_crop_4_3 to 0.75f,
            R.string.edit_crop_3_2 to 2f / 3f,
            R.string.edit_crop_16_9 to 9f / 16f
        )
        val labels = ratios.map { getString(it.first) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.edit_crop_title))
            .setItems(labels) { _, which ->
                pushHistory()
                cropRatio = ratios[which].second
                vm.cropRatio = cropRatio
                updateCropUi()
                reloadPreview()
            }
            .setNegativeButton(getString(R.string.edit_cancel), null)
            .show()
    }

    private fun updateCropUi() {
        val labelRes = when {
            cropRatio == null -> R.string.edit_crop_original
            abs(cropRatio!! - 1f) < 0.01f -> R.string.edit_crop_1_1
            abs(cropRatio!! - 0.75f) < 0.01f -> R.string.edit_crop_4_3
            abs(cropRatio!! - 2f / 3f) < 0.01f -> R.string.edit_crop_3_2
            else -> R.string.edit_crop_16_9
        }
        binding.cropValue.text = getString(labelRes)
    }

    /**
     * 旋转或换裁剪比例后重新解码一次。
     *
     * 不复用已解码的图：尺寸和像素都变了，缓存画布（buffers）的宽高也对不上，
     * 与其在旧图上补一刀，不如从源文件按新参数重来——1200 长边，几十毫秒的事。
     */
    private fun reloadPreview() {
        val path = intent.getStringExtra(EXTRA_PATH) ?: return
        binding.busy.visibility = View.VISIBLE
        // 尺寸变了，旧画布留着只会拖内存；不回收，可能还有渲染任务在往上画（同 onDestroy 的理由）
        buffers.clear()
        io.execute {
            val bitmap = decode(path, PREVIEW_MAX)
            main.post {
                if (isFinishing || isDestroyed) {
                    bitmap?.recycle()
                    return@post
                }
                binding.busy.visibility = View.GONE
                if (bitmap == null) {
                    toast(getString(R.string.edit_load_failed))
                    return@post
                }
                original = bitmap
                rendered = bitmap
                vm.original = bitmap
                vm.rendered = bitmap
                binding.preview.setImageBitmap(bitmap)
                fadeInPreview()
                prepareThumbs(bitmap)
                requestRender()
            }
        }
    }

    // ---------- 撤销 / 重做 ----------

    private fun snapshot(): EditSnapshot =
        EditSnapshot(preset.id, strength, sharpen, rotateSteps, cropRatio)

    /** 改动之前先把当前状态压进撤销栈；任何新动作都会清空重做栈。 */
    private fun pushHistory() {
        vm.undoStack.add(snapshot())
        vm.redoStack.clear()
        updateUndoUi()
    }

    private fun undo() {
        if (vm.undoStack.isEmpty()) return
        vm.redoStack.add(snapshot())
        restore(vm.undoStack.removeAt(vm.undoStack.size - 1))
    }

    private fun redo() {
        if (vm.redoStack.isEmpty()) return
        vm.undoStack.add(snapshot())
        restore(vm.redoStack.removeAt(vm.redoStack.size - 1))
    }

    private fun restore(s: EditSnapshot) {
        preset = FoodPreset.byId(s.presetId)
        strength = s.strength
        sharpen = s.sharpen
        rotateSteps = s.rotateSteps
        cropRatio = s.cropRatio
        vm.presetId = preset.id
        vm.strength = strength
        vm.sharpen = sharpen
        vm.rotateSteps = rotateSteps
        vm.cropRatio = cropRatio
        presetAdapter.select(preset.id)
        updateTip()
        updateSharpenUi()
        updateCropUi()
        val pct = (strength * 100).roundToInt()
        binding.strengthSeek.progress = pct
        binding.strengthValue.text = getString(R.string.edit_strength_value, pct)
        updateUndoUi()
        reloadPreview()
    }

    /** 撤销/重做按钮：栈空时压暗并禁点，不给假按钮。 */
    private fun updateUndoUi() {
        val canUndo = vm.undoStack.isNotEmpty()
        val canRedo = vm.redoStack.isNotEmpty()
        // 只用字色区分可用/不可用，不再用 alpha 压暗（压暗会让字看着比旁边的细一号）
        val primary = getColor(R.color.text_primary)
        val muted = getColor(R.color.text_secondary)
        binding.undoButton.isEnabled = canUndo
        binding.undoButton.alpha = 1f
        binding.undoButton.setTextColor(if (canUndo) primary else muted)
        binding.redoButton.isEnabled = canRedo
        binding.redoButton.alpha = 1f
        binding.redoButton.setTextColor(if (canRedo) primary else muted)
    }

    // ---------- 渲染 ----------

    private fun currentAdjust(): ColorPipeline.Adjust {
        val base = ColorPipeline.blend(preset.adjust, strength)
        return base.copy(sharpen = if (sharpen) SHARPEN_AMOUNT else 0f)
    }

    private fun requestRender() {
        dirty = true
        if (rendering) return
        renderLoop()
    }

    // ---------- 卡片缩略图 ----------

    /**
     * 八格卡片用同一张样张（就是用户正在调的这张），各套一档滤镜。
     *
     * 以前每档配的是一盘不同的菜：红烧肉、鸡翅、豆角……看着热闹，但八张不同图里
     * 眼睛比的是「哪盘菜好看」，分不清差别来自滤镜还是来自食材本身。同源以后
     * 变量只剩滤镜，一眼就能挑。强度跟着滑杆走，卡片和右边那张大图永远一致。
     */
    private fun prepareThumbs(source: Bitmap) {
        thumbBase = centerCropTo(source, THUMB_W, THUMB_H)
        requestThumbs()
    }

    /** 居中裁成目标比例再缩：卡片是 centerCrop，直接缩整图会把构图压扁。 */
    private fun centerCropTo(source: Bitmap, width: Int, height: Int): Bitmap {
        val targetAspect = width.toFloat() / height
        var cropW = source.width
        var cropH = source.height
        if (cropW.toFloat() / cropH > targetAspect) {
            cropW = (cropH * targetAspect).toInt()
        } else {
            cropH = (cropW / targetAspect).toInt()
        }
        cropW = cropW.coerceAtLeast(1)
        cropH = cropH.coerceAtLeast(1)
        val x = (source.width - cropW) / 2
        val y = (source.height - cropH) / 2
        val cropped = Bitmap.createBitmap(source, x, y, cropW, cropH)
        val scaled = Bitmap.createScaledBitmap(cropped, width, height, true)
        // createBitmap 在裁剪框正好等于整图时会把原图自己返回，别把它回收了
        if (cropped !== scaled && cropped !== source) cropped.recycle()
        return scaled
    }

    private fun requestThumbs() {
        // 拖滑杆时每帧都会调一次，等手停 180ms 再算，别跟主预览抢那个单线程池
        main.removeCallbacks(thumbTick)
        if (thumbBase == null) return
        main.postDelayed(thumbTick, THUMB_DEBOUNCE)
    }

    private fun generateThumbs() {
        val base = thumbBase ?: return
        if (io.isShutdown) return
        val generation = ++thumbGeneration
        val strength = this.strength
        try {
            io.execute {
                val out = HashMap<String, Bitmap>(FoodPreset.ALL.size)
                for (item in FoodPreset.ALL) {
                    // 卡片只有 240×160，锐化那点边缘看不见，省掉
                    out[item.id] = ColorPipeline.apply(
                        base,
                        ColorPipeline.blend(item.adjust, strength)
                    )
                }
                main.post {
                    if (generation != thumbGeneration) return@post
                    presetAdapter.submitThumbs(out)
                }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            // 页面已经在销毁，这一轮不用算了
        }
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

        val adjust = currentAdjust()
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
                    // 按下的这一下给个轻响：画面马上跳成原图，不给触感会以为是手抖
                    Haptics.tick(view)
                    comparing = true
                    imageView.setImageBitmap(original)
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    Haptics.tick(view)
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
                fadeInPreview()
                prepareThumbs(bitmap)
                requestRender()
            }
        }
    }

    private fun save() {
        val path = intent.getStringExtra(EXTRA_PATH) ?: return
        // 保存状态只认 ViewModel：转屏重建后新实例也得看到同一次保存
        if (vm.saving) return
        Haptics.click(binding.save)
        vm.saving = true
        syncSaveButton()

        prefs.presetId = preset.id
        prefs.strength = (strength * 100).toInt()
        prefs.sharpenEnabled = sharpen
        val adjust = currentAdjust()
        // 存盘要用的是"按下保存这一刻"的裁切/旋转；跑在后台那几百毫秒里用户再转一下不该影响这张
        val rotate = rotateSteps
        val crop = cropRatio

        io.execute {
            val full = decode(path, SAVE_MAX, rotate, crop)
            if (full == null) {
                finishSave(path, false)
                return@execute
            }

            val out = ColorPipeline.apply(full, adjust)
            full.recycle()
            // 导入来的照片覆盖它自己那条，不产生第二张；其它来源（拍摄、再调色）照旧新建
            val target = replaceUri
            val uri = if (target != null && ImageStore.overwrite(applicationContext, target, out, path)) {
                target
            } else {
                ImageStore.saveJpeg(
                    applicationContext,
                    out,
                    "shiguang_${System.currentTimeMillis()}.jpg"
                )
            }
            out.recycle()

            savedUri = uri
            finishSave(path, uri != null)
        }
    }

    /**
     * 保存收尾。跑在发起那次 Activity 的线程池上，压缩那 1–2 秒里可能已经转过屏：
     * 结果交给 ViewModel 里当前挂着的实例去弹提示、关页面；没人接说明页面真退了，
     * 那时成片已经进相册，源文件只是缓存，直接收掉。
     */
    private fun finishSave(path: String, ok: Boolean) {
        main.post {
            vm.saving = false
            val handler = vm.onSaveFinished
            if (handler != null) {
                handler(ok)
                return@post
            }
            TempFiles.delete(TempFiles.owned(this, path))
        }
    }

    /** 保存收尾的界面部分。可能由旧实例回调进来，所以先确认真身还在。 */
    private fun onSaveFinished(ok: Boolean) {
        if (isFinishing || isDestroyed) return
        if (ok) {
            // 落地了才给最实的一下：这一下是"存好了"的信号，比 toast 先被感知到
            Haptics.strong(binding.save)
            // 覆盖存盘时 uri 没变，主界面那格缩略图还是旧的，把 uri 带回去让它作废重解
            setResult(RESULT_OK, Intent().putExtra(EXTRA_RESULT_URI, savedUri?.toString()))
            toast(getString(R.string.edit_saved))
            closeWithTransition()
        } else {
            syncSaveButton()
            toast(getString(R.string.edit_save_failed))
        }
    }

    // ---------- 进出场 ----------

    /**
     * 缩回快门再关页。
     *
     * 保存成功、取消、左上角返回都走这里——三条路都是"回拍摄页"，
     * 动作一致才不会觉得返回有时有动画有时没有。
     */
    /** 往下退一点淡出再关页（见 Transitions.exit）。 */
    private fun closeWithTransition() {
        if (closing || isFinishing) return
        closing = true
        Transitions.exit(this)
        finish()
    }

    /** 图解码完淡入：遮罩盖过来的那一下是黑的，图直接蹦出来会闪。 */
    private fun fadeInPreview() {
        binding.preview.alpha = 0f
        binding.preview.animate().alpha(1f).setDuration(FADE_IN_MS).start()
    }

    // ---------- 图片解码 ----------

    private fun decode(
        path: String,
        maxSize: Int,
        rotate: Int = rotateSteps,
        crop: Float? = cropRatio
    ): Bitmap? {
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

        // 用户在调色页里手动转的角度（EXIF 之后，像素是真的转了）
        val rotated = rotateBy(oriented, rotate)
        if (rotated !== oriented) oriented.recycle()

        // 手动裁切优先于拍摄比例：用户明确切过，就别再按拍摄时那个框裁一次
        val cropped = when {
            crop != null -> rotated.cropToAspect(crop)
            // 和取景器同一个尺寸来源，否则「全屏」成片的比例和取景框会差几个百分点
            aspect != null -> rotated.cropToAspect(WindowSize.shortOverLong(this, aspect!!))
            else -> rotated
        }

        val scale = maxSize.toFloat() / max(cropped.width, cropped.height)
        if (scale >= 1f) return cropped

        val scaled = Bitmap.createScaledBitmap(
            cropped,
            (cropped.width * scale).toInt().coerceAtLeast(1),
            (cropped.height * scale).toInt().coerceAtLeast(1),
            true
        )
        if (scaled !== cropped) cropped.recycle()
        return scaled
    }

    /** 按 90° 的整数倍转像素。0 的时候原样返回，别白复制一张大图。 */
    private fun rotateBy(bitmap: Bitmap, steps: Int): Bitmap {
        val turns = ((steps % 4) + 4) % 4
        if (turns == 0) return bitmap
        val matrix = Matrix().apply { postRotate(90f * turns) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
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
