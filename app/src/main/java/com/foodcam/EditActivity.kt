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
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.foodcam.databinding.ActivityEditBinding
import com.foodcam.ui.CropOverlayView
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

        /** 轮播卡占屏宽的比例，左右各露一条邻卡——和参考里那样一眼看得出能滑。 */
        private const val CAROUSEL_CARD_RATIO = 0.82f

        /** 卡与卡之间的缝。 */
        private const val CAROUSEL_CARD_GAP_DP = 6f

        /** 轮播底图长边：整块屏看够清楚，八档全算也不会吃掉几百兆。 */
        private const val CAROUSEL_MAX = 900
    }

    private lateinit var binding: ActivityEditBinding
    private lateinit var prefs: Prefs

    /** 转屏时不重新解码图，原始图和渲染结果留在这儿。 */
    private val vm: EditViewModel by viewModels()

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val presetAdapter = PresetAdapter({ pick(it) }, { toggleFavorite(it) })

    private var original: Bitmap? = null

    @Volatile
    private var rendered: Bitmap? = null

    /** 预览用的两块画布，轮着画。 */
    private val buffers = ArrayList<Bitmap>(2)

    private var preset: FoodPreset = FoodPreset.ALL.first()
    private var strength: Float = 0.7f
    private var sharpenPercent: Int = 0
    private var manual = ManualAdjust()
    /** 微调面板是否正替换着下方的常规面板。 */
    private var adjustMode = false

    /** 拍摄时选的成片比例；null 表示不裁（相册导入的图走这条）。 */
    private var aspect: CaptureAspect? = null

    /** 用户在调色页里手动转了几个 90°（0–3）。和解码时的 EXIF 方向是两个独立的东西。 */
    private var rotateSteps = 0

    /** 自由裁剪框（归一化）；null = 不额外裁。 */
    private var cropRect: CropRect? = null

    /** 裁剪模式：预览上叠裁剪框，面板收起，底栏出比例和取消/完成。 */
    private var cropMode = false

    /** 进入裁剪模式那一刻的快照，确认裁剪且有变化时才压进撤销栈。 */
    private var cropSessionStart: EditSnapshot? = null

    private var lastSharpenTick = Int.MIN_VALUE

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

    // ---------- 整块滤镜轮播（点顶栏滤镜名进入） ----------

    /** 铺满整屏的轮播层，挂在 Activity 的 content 里，不挤占页面自己的布局。 */
    private lateinit var carouselRoot: FrameLayout
    private lateinit var carouselList: RecyclerView
    private lateinit var carouselName: TextView

    private var carouselAdapter: CarouselAdapter? = null

    /** 轮播里这一轮的滤镜顺序：进来的那一刻定下来，滑动过程中不重排。 */
    private var carouselPresets: List<FoodPreset> = emptyList()

    /** 轮播用的底图（原图缩到长边 900）：每张卡都从它套各自的滤镜。 */
    private var carouselBase: Bitmap? = null

    /** 每档滤镜算好的整块预览，按 preset.id 存；关掉时统一回收。 */
    private val carouselCache = HashMap<String, Bitmap>()

    /** 正在算的滤镜 id，防止来回滑时同一档排队算好几次。 */
    private val carouselRendering = HashSet<String>()

    /** 进轮播那一刻的状态：真换了滤镜才在收尾时压一条撤销。 */
    private var carouselStart: EditSnapshot? = null

    /** 轮播当前停在哪一档，用来判断名字要不要改。 */
    private var carouselPresetId: String? = null

    private var carouselOpen = false

    /** 轮播卡片宽度，[layoutCarouselPadding] 量出来以后 adapter 才建卡。 */
    private var carouselCardWidth = 0

    private val carouselSnap = PagerSnapHelper()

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
        sharpenPercent = vm.sharpenPercent ?: prefs.sharpenPercent
        manual = vm.manual ?: ManualAdjust()
        vm.manual = manual
        adjustMode = vm.adjustMode
        // 拍摄页带了比例就按它裁；相册导入没带，保持原图
        aspect = intent.getStringExtra(EXTRA_ASPECT)?.let { CaptureAspect.byId(it) }
        vm.presetId = preset.id
        vm.strength = strength
        vm.sharpenPercent = sharpenPercent
        // 转屏重建后拉回来：裁剪和旋转是用户做的动作，不能一转身就还原
        rotateSteps = vm.rotateSteps
        cropRect = vm.cropRect
        replaceUri = intent.getStringExtra(EXTRA_REPLACE_URI)?.let { Uri.parse(it) }

        binding.presetList.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        // 列间距 8dp，首列左边与末列右边贴齐面板 16dp 内容线（色卡不再比下面文字多缩进 5dp）
        val colGap = (8 * resources.displayMetrics.density).toInt()
        binding.presetList.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
                val pos = parent.getChildAdapterPosition(view)
                if (pos == RecyclerView.NO_POSITION) return
                outRect.right = if (pos == parent.adapter!!.itemCount - 1) 0 else colGap
            }
        })
        binding.presetList.adapter = presetAdapter
        submitOrdered()
        updateTip()

        // 整块滤镜轮播挂在 content 上：它要盖住整页（连底部面板一起），
        // 不能塞进这根竖排根布局里——那样只会把页面再往下撑高。
        carouselRoot = layoutInflater.inflate(R.layout.view_filter_carousel, null) as FrameLayout
        findViewById<FrameLayout>(android.R.id.content).addView(
            carouselRoot,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        carouselList = carouselRoot.findViewById(R.id.carouselList)
        carouselName = carouselRoot.findViewById(R.id.carouselName)
        setupCarousel()
        // 顶栏那个滤镜名就是入口：点它进整块轮播（等于系统相机里点「滤镜」）
        binding.presetLabel.setOnClickListener {
            Haptics.click(binding.presetLabel)
            openFilterCarousel()
        }

        binding.back.setOnClickListener {
            Haptics.tick(binding.back)
            when {
                cropMode -> exitCropMode(confirm = false)
                adjustMode -> exitAdjustMode()
                else -> closeWithTransition()
            }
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
        // 裁剪模式下系统返回先退出裁剪，而不是整页关掉
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    carouselOpen -> closeFilterCarousel(confirm = true)
                    cropMode -> exitCropMode(confirm = false)
                    adjustMode -> exitAdjustMode()
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })

        binding.strengthSeek.progress = (strength * 100).toInt()
        binding.strengthValue.text = getString(R.string.edit_strength_value, (strength * 100).toInt())
        updateAdjustUi()

        binding.cropButton.setOnClickListener {
            Haptics.tick(binding.cropButton)
            enterCropMode()
        }
        // 「裁剪 原始比例 ›」整段都可点，进入同一个裁剪模式
        binding.cropValue.setOnClickListener {
            Haptics.tick(binding.cropButton)
            enterCropMode()
        }
        binding.adjustButton.setOnClickListener {
            Haptics.tick(binding.adjustButton)
            enterAdjustMode()
        }
        binding.adjustValue.setOnClickListener {
            Haptics.tick(binding.adjustButton)
            enterAdjustMode()
        }
        Press.attach(binding.adjustButton, binding.adjustValue)
        bindAdjustPanel()
        binding.rotateButton.setOnClickListener {
            Haptics.click(binding.rotateButton)
            if (cropMode) return@setOnClickListener
            pushHistory()
            rotateSteps = (rotateSteps + 1) % 4
            vm.rotateSteps = rotateSteps
            // 90° 顺时针旋转：裁剪框坐标一起转，裁的始终是同一块内容
            cropRect = cropRect?.let {
                CropRect(1f - it.bottom, it.left, 1f - it.top, it.right)
            }
            vm.cropRect = cropRect
            reloadPreview()
            updateCropUi()
        }
        Press.attach(binding.cropButton, binding.cropValue, binding.rotateButton)
        updateCropUi()

        bindCropBar()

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
                // 微调面板里的强度滑杆也同步，两边始终是同一个值
                if (binding.adjustStrength.progress != progress) {
                    binding.adjustStrength.progress = progress
                }
                binding.adjustStrengthValue.text =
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

        // 裁剪模式下转屏重建：把裁剪界面和框原样接回来（底图在 ViewModel 里是未套框的）
        if (vm.cropMode && cached != null) {
            cropMode = true
            findViewById<View>(R.id.topBar)?.visibility = View.GONE
            binding.cropBackdrop.visibility = View.GONE
            binding.cropTopBar.visibility = View.VISIBLE
            applyCropCanvas(true)
            hideFloatingTopControls()
            binding.panel.visibility = View.GONE
            binding.panelDivider.visibility = View.GONE
            binding.compareHint.visibility = View.GONE
            binding.rotateButton.visibility = View.GONE
            binding.cropBar.visibility = View.VISIBLE
            binding.cropOverlay.visibility = View.VISIBLE
            binding.cropOverlay.setBitmapSize(cached.width, cached.height)
            binding.cropOverlay.setCrop(cropRect?.toRectF())
            markRatio(binding.ratioFree)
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
        prefs.sharpenPercent = sharpenPercent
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
        // 轮播开着就被系统收走的极端情况：算出来的整块预览一并放掉
        carouselOpen = false
        carouselCache.values.forEach { if (it !== original && !it.isRecycled) it.recycle() }
        carouselCache.clear()
        val carouselBaseNow = carouselBase
        if (carouselBaseNow != null && carouselBaseNow !== original && !carouselBaseNow.isRecycled) {
            carouselBaseNow.recycle()
        }
        carouselBase = null
        // 用 shutdown 不用 shutdownNow：保存正在压缩一张 2048 的大图，
        // 这时候中断会留下半截文件或者干脆丢照片
        io.shutdown()        // 源图（拍摄/导入缓存）不在这里删：ReviewActivity 取消了编辑还要用它再保存，
// 由创建它的父页面在自己退出时统一清理（ReviewActivity.closeWithTransition）。
        // 调色页保存成功时，ReviewActivity 会收到 RESULT_OK 自己退出并清理。
        super.onDestroy()
    }

    // ---------- 滤镜 ----------

    private fun submitOrdered() {
        val list = FoodPreset.ordered(prefs.favoritePresets(), prefs.recentPresets())
        presetAdapter.submit(list, preset.id, prefs.favoritePresets().toSet())
    }

    private fun toggleFavorite(picked: FoodPreset) {
        Haptics.tick(binding.presetList)
        val added = prefs.toggleFavoritePreset(picked.id)
        toast(getString(if (added) R.string.preset_favorite_added else R.string.preset_favorite_removed, picked.label))
        submitOrdered()
    }

    private fun pick(picked: FoodPreset) {
        Haptics.tick(binding.presetList)
        if (picked.id != preset.id) pushHistory()
        preset = picked
        prefs.presetId = picked.id
        prefs.pushRecentPreset(picked.id)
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

    // ---------- 整块滤镜轮播 ----------

    private fun setupCarousel() {
        carouselList.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        carouselSnap.attachToRecyclerView(carouselList)
        carouselList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                syncCarouselCenter()
            }

            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) syncCarouselCenter()
            }
        })
    }

    /**
     * 左右各留出「半张卡」的空白，第一张和最后一张才能像中间那样停在正中。
     * 卡片宽度也从这里定，adapter 建卡时读 [carouselCardWidth]。
     */
    private fun layoutCarouselPadding() {
        // 还没量到宽度时按屏宽算：卡片宽度必须在建卡之前定下来，
        // 否则第一帧会拿 0 宽建卡，之后改不动
        val w = carouselList.width.takeIf { it > 0 }
            ?: resources.displayMetrics.widthPixels
        if (w <= 0) return
        val density = resources.displayMetrics.density
        carouselCardWidth = (w * CAROUSEL_CARD_RATIO).toInt()
        val margin = (CAROUSEL_CARD_GAP_DP * density).toInt()
        val pad = ((w - carouselCardWidth) / 2 - margin).coerceAtLeast(0)
        carouselList.setPadding(pad, (12 * density).toInt(), pad, (12 * density).toInt())
    }

    /** 停在哪张卡就把名字换成那一档，同时把照片换成那一档的样子。 */
    private fun syncCarouselCenter() {
        if (!carouselOpen) return
        val snapped = carouselSnap.findSnapView(carouselList.layoutManager) ?: return
        val pos = carouselList.getChildAdapterPosition(snapped)
        val picked = carouselPresets.getOrNull(pos) ?: return
        if (picked.id == carouselPresetId) return
        carouselPresetId = picked.id
        carouselName.text = picked.label
        carouselPick(picked)
    }

    private fun onCarouselCardTap(position: Int) {
        if (!carouselOpen) return
        val picked = carouselPresets.getOrNull(position) ?: return
        // 点当前这张 = 选中并收起；点旁边那张 = 先滑到它，不算确认
        if (picked.id == preset.id && picked.id == carouselPresetId) {
            Haptics.strong(binding.preview)
            closeFilterCarousel(confirm = true)
        } else {
            Haptics.tick(carouselList)
            carouselList.smoothScrollToPosition(position)
        }
    }

    private fun openFilterCarousel() {
        if (carouselOpen) return
        // 裁剪/微调面板开着时不抢层：这两层各自有自己的一套确认动作
        if (cropMode || adjustMode) return
        val source = original ?: return
        carouselOpen = true
        carouselStart = snapshot()
        carouselPresetId = preset.id
        carouselBase = scaleForCarousel(source)
        carouselCache.clear()
        carouselRendering.clear()
        carouselPresets = FoodPreset.ordered(prefs.favoritePresets(), prefs.recentPresets())
        // 先定宽和两侧留白，再让 adapter 建卡
        layoutCarouselPadding()
        val adapter = CarouselAdapter()
        carouselAdapter = adapter
        carouselList.adapter = adapter
        carouselName.text = preset.label
        carouselRoot.alpha = 0f
        carouselRoot.visibility = View.VISIBLE
        carouselRoot.animate().alpha(1f).setDuration(160L).start()
        val startIndex = carouselPresets.indexOfFirst { it.id == preset.id }.coerceAtLeast(0)
        carouselList.post {
            if (!carouselOpen) return@post
            layoutCarouselPadding()
            (carouselList.layoutManager as LinearLayoutManager)
                .scrollToPositionWithOffset(startIndex, 0)
            syncCarouselCenter()
        }    }

    /**
     * [confirm]=true 表示点画面/返回确认：滤镜留下，名字和卡片边框一起收起。
     * 中途一档档滑过去不记账，收尾时只在真换了滤镜的情况下压一条撤销。
     */
    private fun closeFilterCarousel(confirm: Boolean) {
        if (!carouselOpen) return
        carouselOpen = false
        val start = carouselStart
        carouselStart = null
        carouselPresetId = null
        if (confirm && start != null && start.presetId != preset.id) {
            vm.undoStack.add(start)
            vm.redoStack.clear()
            updateUndoUi()
            // 选过的档才进「最近用过」，一路滑过去的不算
            prefs.pushRecentPreset(preset.id)
            submitOrdered()
        }
        carouselRoot.animate().alpha(0f).setDuration(140L).withEndAction {
            carouselRoot.visibility = View.GONE
            // 先把卡上的图摘掉再回收，免得已回收的图还被画到
            carouselAdapter?.releaseImages()
            carouselList.adapter = null
            carouselAdapter = null
            // 卡上的图都还挂着，等这一层收掉了再回收
            carouselCache.values.forEach { if (it !== original && !it.isRecycled) it.recycle() }
            carouselCache.clear()
            carouselRendering.clear()
            val base = carouselBase
            if (base != null && base !== original && !base.isRecycled) base.recycle()
            carouselBase = null
        }.start()
        carouselList.scrollToPosition(0)
    }

    /** 轮播底图：长边缩到 900 就够一块整屏看了，八档全算也不至于撑爆内存。 */
    private fun scaleForCarousel(source: Bitmap): Bitmap {
        val longEdge = max(source.width, source.height)
        if (longEdge <= CAROUSEL_MAX) return source
        val scale = CAROUSEL_MAX.toFloat() / longEdge
        return Bitmap.createScaledBitmap(
            source,
            (source.width * scale).roundToInt().coerceAtLeast(1),
            (source.height * scale).roundToInt().coerceAtLeast(1),
            true
        )
    }

    private fun carouselBitmapFor(picked: FoodPreset): Bitmap? {
        carouselCache[picked.id]?.let { return it }
        val base = carouselBase ?: return null
        if (!carouselRendering.add(picked.id)) return base
        val adjust = adjustFor(picked)
        io.execute {
            val out = runCatching { ColorPipeline.apply(base, adjust) }.getOrNull()
            main.post {
                carouselRendering.remove(picked.id)
                if (out == null) return@post
                if (!carouselOpen) {
                    out.recycle()
                    return@post
                }
                carouselCache[picked.id] = out
                val index = carouselPresets.indexOfFirst { it.id == picked.id }
                // 刚 bind 过的卡才刷；排队到下一帧，别在布局中请求重绘
                if (index >= 0) carouselList.post { carouselAdapter?.notifyItemChanged(index) }
            }
        }
        return base
    }

    private inner class CarouselAdapter : RecyclerView.Adapter<CarouselAdapter.Holder>() {

        inner class Holder(val frame: FrameLayout, val image: ImageView, val border: View) :
            RecyclerView.ViewHolder(frame)

        override fun getItemCount(): Int = carouselPresets.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val density = resources.displayMetrics.density
            val card = FrameLayout(parent.context)
            card.layoutParams = RecyclerView.LayoutParams(
                carouselCardWidth,
                ViewGroup.LayoutParams.MATCH_PARENT
            ).apply {
                marginStart = (CAROUSEL_CARD_GAP_DP * density).toInt()
                marginEnd = (CAROUSEL_CARD_GAP_DP * density).toInt()
            }
            val image = ImageView(parent.context)
            image.scaleType = ImageView.ScaleType.FIT_CENTER
            image.setBackgroundResource(R.drawable.bg_carousel_card)
            image.clipToOutline = true
            card.addView(
                image,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            // 边框只给当前这一张，和相机页取景框那圈描边同一份资源
            val border = View(parent.context)
            border.setBackgroundResource(R.drawable.bg_filter_frame)
            card.addView(
                border,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            return Holder(card, image, border)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val picked = carouselPresets.getOrNull(position) ?: return
            holder.image.setImageBitmap(carouselBitmapFor(picked))
            holder.border.visibility = if (picked.id == preset.id) View.VISIBLE else View.GONE
            holder.frame.setOnClickListener { onCarouselCardTap(holder.bindingAdapterPosition) }
        }

        /** 收起前把卡上的图摘掉，之后调用方才能安心回收那些位图。 */
        fun releaseImages() {
            for (i in 0 until carouselList.childCount) {
                val item = carouselList.getChildAt(i) ?: continue
                val holder = carouselList.getChildViewHolder(item)
                if (holder is Holder) holder.image.setImageDrawable(null)
            }
        }
    }

    /** 轮播里换档：只换照片和状态，不往撤销栈里记。 */
    private fun carouselPick(picked: FoodPreset) {
        preset = picked
        prefs.presetId = picked.id
        vm.presetId = picked.id
        binding.presetLabel.text = picked.label
        presetAdapter.select(picked.id)
        updateTip()
        requestRender()
        // 边框要跟着换到新的那张上
        carouselList.post { carouselAdapter?.notifyDataSetChanged() }
    }

    /** 微调入口右侧读数：没动过显示「默认」，动过显示改了几项。 */
    private fun updateAdjustUi() {
        val n = manual.changedCount + if (sharpenPercent != 0) 1 else 0
        binding.adjustValue.text = if (n == 0) {
            getString(R.string.edit_adjust_default)
        } else {
            getString(R.string.edit_adjust_count, n)
        }
    }

    private fun adjustValueText(v: Int): String = if (v > 0) "+$v" else v.toString()

    private fun adjustValueOf(index: Int): Int = when (index) {
        0 -> manual.warmth
        1 -> manual.tint
        2 -> manual.contrast
        3 -> manual.saturation
        4 -> manual.highlights
        5 -> manual.shadows
        else -> manual.vignette
    }

    private fun setAdjustValue(index: Int, v: Int) {
        manual = when (index) {
            0 -> manual.copy(warmth = v)
            1 -> manual.copy(tint = v)
            2 -> manual.copy(contrast = v)
            3 -> manual.copy(saturation = v)
            4 -> manual.copy(highlights = v)
            5 -> manual.copy(shadows = v)
            else -> manual.copy(vignette = v)
        }
        vm.manual = manual
        updateAdjustUi()
    }

    /** 微调面板里的七条滑杆：和常规面板同构，直接嵌在下方/右侧，不遮照片。 */
    private fun bindAdjustPanel() {
        val rows = listOf(
            Triple(binding.adjustWarmth, binding.adjustWarmthValue, 0),
            Triple(binding.adjustTint, binding.adjustTintValue, 1),
            Triple(binding.adjustContrast, binding.adjustContrastValue, 2),
            Triple(binding.adjustSaturation, binding.adjustSaturationValue, 3),
            Triple(binding.adjustHighlights, binding.adjustHighlightsValue, 4),
            Triple(binding.adjustShadows, binding.adjustShadowsValue, 5),
            Triple(binding.adjustVignette, binding.adjustVignetteValue, 6)
        )
        for ((seek, valueView, index) in rows) {
            seek.setMin(-100)
            seek.setMax(100)
            seek.setProgress(adjustValueOf(index))
            valueView.setText(adjustValueText(adjustValueOf(index)))
            seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    setAdjustValue(index, progress)
                    valueView.setText(adjustValueText(progress))
                    requestRender()
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    Haptics.tick(seekBar)
                }

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    Haptics.tick(seekBar)
                }
            })
        }
        binding.adjustStrength.max = 100
        binding.adjustStrength.progress = (strength * 100).roundToInt()
        binding.adjustStrengthValue.text =
            getString(R.string.edit_strength_value, (strength * 100).roundToInt())
        binding.adjustStrength.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                if (abs(progress - lastStrengthTick) >= 5) {
                    lastStrengthTick = progress
                    Haptics.tick(seekBar)
                }
                strength = progress / 100f
                vm.strength = strength
                binding.adjustStrengthValue.text =
                    getString(R.string.edit_strength_value, progress)
                if (binding.strengthSeek.progress != progress) {
                    binding.strengthSeek.progress = progress
                }
                binding.strengthValue.text = getString(R.string.edit_strength_value, progress)
                requestThumbs()
                requestRender()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                Haptics.tick(seekBar)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                Haptics.tick(seekBar)
            }
        })
        binding.adjustSharpen.min = 0
        binding.adjustSharpen.max = 100
        binding.adjustSharpen.progress = sharpenPercent
        binding.adjustSharpenValue.text = getString(R.string.edit_sharpen_value, sharpenPercent)
        binding.adjustSharpen.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                if (abs(progress - lastSharpenTick) >= 5) {
                    lastSharpenTick = progress
                    Haptics.tick(seekBar)
                }
                sharpenPercent = progress
                vm.sharpenPercent = sharpenPercent
                binding.adjustSharpenValue.text = getString(R.string.edit_sharpen_value, progress)
                updateAdjustUi()
                requestRender()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                Haptics.tick(seekBar)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                Haptics.tick(seekBar)
            }
        })
        binding.adjustReset.setOnClickListener {
            Haptics.tick(it)
            manual = ManualAdjust()
            vm.manual = manual
            sharpenPercent = 0
            vm.sharpenPercent = 0
            syncAdjustRows()
            updateAdjustUi()
            requestRender()
        }
        binding.adjustDone.setOnClickListener {
            Haptics.click(it)
            exitAdjustMode()
        }
        Press.attach(binding.adjustReset, binding.adjustDone)
        syncAdjustRows()
        if (adjustMode) applyAdjustVisibility()
    }

    private fun syncAdjustRows() {
        val rows = listOf(
            Triple(binding.adjustWarmth, binding.adjustWarmthValue, 0),
            Triple(binding.adjustTint, binding.adjustTintValue, 1),
            Triple(binding.adjustContrast, binding.adjustContrastValue, 2),
            Triple(binding.adjustSaturation, binding.adjustSaturationValue, 3),
            Triple(binding.adjustHighlights, binding.adjustHighlightsValue, 4),
            Triple(binding.adjustShadows, binding.adjustShadowsValue, 5),
            Triple(binding.adjustVignette, binding.adjustVignetteValue, 6)
        )
        for ((seek, valueView, index) in rows) {
            val v = adjustValueOf(index)
            if (seek.progress != v) seek.progress = v
            valueView.setText(adjustValueText(v))
        }
        if (binding.adjustSharpen.progress != sharpenPercent) {
            binding.adjustSharpen.progress = sharpenPercent
        }
        binding.adjustSharpenValue.text = getString(R.string.edit_sharpen_value, sharpenPercent)
        val pct = (strength * 100).roundToInt()
        if (binding.adjustStrength.progress != pct) binding.adjustStrength.progress = pct
        binding.adjustStrengthValue.text = getString(R.string.edit_strength_value, pct)
    }

    private fun applyAdjustVisibility() {
        binding.panel.visibility = View.GONE
        binding.adjustPanel.visibility = View.VISIBLE
        binding.panelDivider.visibility = View.VISIBLE
        binding.rotateButton.visibility = View.GONE
        binding.adjustScroll.post { binding.adjustScroll.scrollTo(0, 0) }
    }

    /** 点「微调」：下方（横屏是右侧）整个面板换成微调面板，照片区保持完整可见。 */
    private fun enterAdjustMode() {
        if (cropMode || adjustMode) return
        adjustMode = true
        vm.adjustMode = true
        vm.adjustStart = snapshot()
        applyAdjustVisibility()
        syncAdjustRows()
        updateAdjustUi()
    }

    /** 微调面板里的「完成」或返回：回到常规面板，有改动才记一条撤销。 */
    private fun exitAdjustMode() {
        if (!adjustMode) return
        val start = vm.adjustStart
        adjustMode = false
        vm.adjustMode = false
        vm.adjustStart = null
        syncAdjustRows()
        binding.adjustPanel.visibility = View.GONE
        binding.panel.visibility = View.VISIBLE
        binding.panelDivider.visibility = View.VISIBLE
        binding.rotateButton.visibility = View.VISIBLE
        if (start != null && snapshot() != start) {
            vm.undoStack.add(start)
            vm.redoStack.clear()
            updateUndoUi()
        }
        updateAdjustUi()
    }

    // ---------- 裁剪模式 ----------

    private fun bindCropBar() {
        binding.cropCancel.setOnClickListener {
            Haptics.tick(binding.cropCancel)
            exitCropMode(confirm = false)
        }
        binding.cropDone.setOnClickListener {
            Haptics.click(binding.cropDone)
            exitCropMode(confirm = true)
        }
        binding.ratioFree.setOnClickListener {
            Haptics.tick(binding.ratioFree)
            binding.cropOverlay.clearRatio()
            markRatio(binding.ratioFree)
        }
        binding.ratioOriginal.setOnClickListener {
            Haptics.tick(binding.ratioOriginal)
            binding.cropOverlay.clearRatio()
            binding.cropOverlay.resetFull()
            markRatio(binding.ratioOriginal)
        }
        val chips = listOf(
            binding.ratio1x1 to 1f,
            binding.ratio4x3 to 4f / 3f,
            binding.ratio3x2 to 3f / 2f,
            binding.ratio16x9 to 16f / 9f
        )
        for ((chip, ratio) in chips) {
            chip.setOnClickListener {
                Haptics.tick(chip)
                binding.cropOverlay.applyRatio(ratio)
                markRatio(chip)
            }
        }
    }

    private fun markRatio(selected: android.widget.TextView) {
        val chips = listOf(
            binding.ratioFree, binding.ratioOriginal, binding.ratio1x1,
            binding.ratio4x3, binding.ratio3x2, binding.ratio16x9
        )
        val brand = getColor(R.color.brand)
        val secondary = getColor(R.color.text_secondary)
        for (chip in chips) chip.setTextColor(if (chip === selected) brand else secondary)
    }

    /** 裁剪模式只需要取消/完成：横屏压在照片上的返回/滤镜名/撤销/重做全部收起。 */
    private fun hideFloatingTopControls() {
        binding.back.visibility = View.GONE
        binding.presetLabel.visibility = View.GONE
        binding.undoButton.visibility = View.GONE
        binding.redoButton.visibility = View.GONE
    }

    private fun showFloatingTopControls() {
        binding.back.visibility = View.VISIBLE
        binding.presetLabel.visibility = View.VISIBLE
        binding.undoButton.visibility = View.VISIBLE
        binding.redoButton.visibility = View.VISIBLE
    }

    /** 裁剪模式下给画布上下各让出 48dp 工具条，图片与裁剪框永远不被按钮遮住。 */
    private fun applyCropCanvas(on: Boolean) {
        val margin = if (on) (48 * resources.displayMetrics.density).toInt() else 0
        listOf(binding.preview, binding.cropOverlay).forEach { v ->
            val lp = v.layoutParams as android.view.ViewGroup.MarginLayoutParams
            lp.topMargin = margin
            lp.bottomMargin = margin
            v.layoutParams = lp
        }
    }

    private fun enterCropMode() {
        if (cropMode) return
        cropMode = true
        vm.cropMode = true
        cropSessionStart = snapshot()
        findViewById<View>(R.id.topBar)?.visibility = View.GONE
        binding.cropBackdrop.visibility = View.GONE
        binding.cropTopBar.visibility = View.VISIBLE
        applyCropCanvas(true)
        hideFloatingTopControls()
        binding.panel.visibility = View.GONE
        binding.panelDivider.visibility = View.GONE
        binding.compareHint.visibility = View.GONE
        binding.rotateButton.visibility = View.GONE
        binding.cropBar.visibility = View.VISIBLE
        binding.cropOverlay.visibility = View.VISIBLE
        binding.cropOverlay.clearRatio()
        binding.cropOverlay.setCrop(cropRect?.toRectF())
        markRatio(binding.ratioFree)
        // 裁剪模式下预览显示没套自定义裁剪的底图，方便把框重新拉大
        reloadPreview(forCrop = true)
    }

    /** 退出裁剪模式：[confirm]=true 保存框，false 丢弃本次拖动。 */
    private fun exitCropMode(confirm: Boolean) {
        if (!cropMode) return
        cropMode = false
        vm.cropMode = false
        findViewById<View>(R.id.topBar)?.visibility = View.VISIBLE
        showFloatingTopControls()
        binding.cropBackdrop.visibility = View.GONE
        binding.cropTopBar.visibility = View.GONE
        applyCropCanvas(false)
        binding.panel.visibility = View.VISIBLE
        binding.panelDivider.visibility = View.VISIBLE
        binding.compareHint.visibility = View.VISIBLE
        binding.rotateButton.visibility = View.VISIBLE
        binding.cropBar.visibility = View.GONE
        binding.cropOverlay.visibility = View.GONE

        if (confirm) {
            val r = binding.cropOverlay.cropRect()
            val next = if (r.width() < 0.002f || r.height() < 0.002f ||
                (r.left <= 0.002f && r.top <= 0.002f && r.right >= 0.998f && r.bottom >= 0.998f)
            ) null else CropRect.from(r)
            val start = cropSessionStart
            val changed = start != null && start.cropRect != next
            if (changed) {
                vm.undoStack.add(start!!)
                vm.redoStack.clear()
                updateUndoUi()
            }
            cropRect = next
            vm.cropRect = next
        }
        cropSessionStart = null
        updateCropUi()
        reloadPreview()
    }

    private fun updateCropUi() {
        binding.cropValue.text = getString(
            if (cropRect == null) R.string.edit_crop_original else R.string.edit_crop_custom
        )
    }

    /**
     * 按当前旋转 / 拍摄比例 / 自定义裁剪框重新解码一次。
     *
     * [forCrop]=true 时故意不套自定义裁剪框，留给裁剪模式在完整底图上拖框。
     */
    private fun reloadPreview(forCrop: Boolean = false) {
        val path = intent.getStringExtra(EXTRA_PATH) ?: return
        binding.busy.visibility = View.VISIBLE
        // 尺寸变了，旧画布留着只会拖内存；不回收，可能还有渲染任务在往上画
        buffers.clear()
        val rotateNow = rotateSteps
        val rectNow = if (forCrop) null else cropRect
        io.execute {
            val bitmap = decode(path, PREVIEW_MAX, rotateNow, rectNow)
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
                binding.cropBackdrop.setImageBitmap(bitmap)
                fadeInPreview()
                prepareThumbs(bitmap)
                if (forCrop) {
                    binding.cropOverlay.setBitmapSize(bitmap.width, bitmap.height)
                    binding.cropOverlay.setCrop(cropRect?.toRectF())
                }
                requestRender()
            }
        }
    }

    // ---------- 撤销 / 重做 ----------

    private fun snapshot(): EditSnapshot =
        EditSnapshot(preset.id, strength, sharpenPercent, rotateSteps, cropRect, manual)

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
        sharpenPercent = s.sharpenPercent
        rotateSteps = s.rotateSteps
        cropRect = s.cropRect
        manual = s.manual
        vm.presetId = preset.id
        vm.strength = strength
        vm.sharpenPercent = sharpenPercent
        vm.manual = manual
        vm.rotateSteps = rotateSteps
        vm.cropRect = cropRect
        if (cropMode) {
            cropMode = false
            vm.cropMode = false
            findViewById<View>(R.id.topBar)?.visibility = View.VISIBLE
            showFloatingTopControls()
            binding.cropBackdrop.visibility = View.GONE
            binding.cropTopBar.visibility = View.GONE
            applyCropCanvas(false)
            binding.panel.visibility = View.VISIBLE
            binding.panelDivider.visibility = View.VISIBLE
            binding.compareHint.visibility = View.VISIBLE
            binding.rotateButton.visibility = View.VISIBLE
            binding.cropBar.visibility = View.GONE
            binding.cropOverlay.visibility = View.GONE
        }
        presetAdapter.select(preset.id)
        updateTip()
        updateAdjustUi()
        syncAdjustRows()
        updateCropUi()
        val pct = (strength * 100).roundToInt()
        binding.strengthSeek.progress = pct
        binding.strengthValue.text = getString(R.string.edit_strength_value, pct)
        updateUndoUi()
        reloadPreview()
    }

    /** 撤销/重做按钮：栈空时禁用并用灰色 tint，不给假按钮。 */
    private fun updateUndoUi() {
        val canUndo = vm.undoStack.isNotEmpty()
        val canRedo = vm.redoStack.isNotEmpty()
        binding.undoButton.isEnabled = canUndo
        binding.undoButton.alpha = 1f
        binding.redoButton.isEnabled = canRedo
        binding.redoButton.alpha = 1f
    }

    // ---------- 渲染 ----------

    private fun currentAdjust(): ColorPipeline.Adjust = adjustFor(preset)

    /** 某一档滤镜套上当前强度、再叠手动微调后的最终参数；轮播里每张卡也走这一条。 */
    private fun adjustFor(source: FoodPreset): ColorPipeline.Adjust {
        val base = ColorPipeline.blend(source.adjust, strength)
        return base.copy(
            warmth = (base.warmth + manual.warmth / 100f).coerceIn(-1f, 1f),
            tint = (base.tint + manual.tint / 100f).coerceIn(-1f, 1f),
            contrast = (base.contrast + manual.contrast / 200f).coerceIn(0.5f, 1.5f),
            saturation = (base.saturation + manual.saturation / 100f).coerceIn(0f, 2f),
            highlights = (base.highlights + manual.highlights / 100f).coerceIn(-1f, 1f),
            shadows = (base.shadows + manual.shadows / 100f).coerceIn(-1f, 1f),
            vignette = (base.vignette + manual.vignette / 100f).coerceIn(0f, 1f),
            sharpen = ColorPipeline.SHARPEN_MAX * sharpenPercent / 100f
        )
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
            if (cropMode) return@setOnTouchListener true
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
                binding.cropBackdrop.setImageBitmap(bitmap)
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
        prefs.sharpenPercent = sharpenPercent
        val adjust = currentAdjust()
        // 存盘要用的是"按下保存这一刻"的裁切/旋转；跑在后台那几百毫秒里用户再转一下不该影响这张
        val rotate = rotateSteps
        val crop = cropRect
        val stripPrivate = prefs.stripPrivateExif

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
            val uri = if (target != null && ImageStore.overwrite(applicationContext, target, out, path, stripPrivate)) {
                target
            } else {
                ImageStore.saveJpeg(
                    applicationContext,
                    out,
                    ImageStore.newDisplayName(
                        applicationContext,
                        ShotClock.nameTime(prefs, path)
                    ),
                    path,
                    stripPrivate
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
        rect: CropRect? = cropRect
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
        val oriented = ImageTransforms.applyExif(decoded, path)
        if (oriented !== decoded) decoded.recycle()

        // 用户在调色页里手动转的角度（EXIF 之后，像素是真的转了）
        val rotated = rotateBy(oriented, rotate)
        if (rotated !== oriented) oriented.recycle()

        // 先按拍摄时选的比例居中裁（和取景器同一个尺寸来源），再套用户在裁剪模式里拖的框
        val base = if (aspect != null) {
            rotated.cropToAspect(WindowSize.shortOverLong(this, aspect!!))
        } else {
            rotated
        }
        if (base !== rotated) rotated.recycle()
        val cropped = if (rect != null && !rect.isFull()) cropToRect(base, rect) else base
        if (cropped !== base) base.recycle()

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

    /** 按归一化裁剪框从位图上切一块；框退化或满幅时原样返回。 */
    private fun cropToRect(source: Bitmap, r: CropRect): Bitmap {
        val w = source.width
        val h = source.height
        val x = (r.left * w).roundToInt().coerceIn(0, w - 1)
        val y = (r.top * h).roundToInt().coerceIn(0, h - 1)
        val x2 = (r.right * w).roundToInt().coerceIn(x + 1, w)
        val y2 = (r.bottom * h).roundToInt().coerceIn(y + 1, h)
        return Bitmap.createBitmap(source, x, y, x2 - x, y2 - y)
    }

    /** 按 90° 的整数倍转像素。0 的时候原样返回，别白复制一张大图。 */
    private fun rotateBy(bitmap: Bitmap, steps: Int): Bitmap {
        val turns = ((steps % 4) + 4) % 4
        if (turns == 0) return bitmap
        val matrix = Matrix().apply { postRotate(90f * turns) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
