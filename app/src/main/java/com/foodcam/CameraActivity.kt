package com.foodcam

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.foodcam.databinding.ActivityCameraBinding
import com.foodcam.ui.CompositionOverlay
import com.foodcam.ui.FilterMenuAdapter
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * 拍摄页。
 *
 * 顶部一行：滤镜入口 + 俯角 + 构图。滤镜默认收起，点入口才从底部升起一条横滑滤镜条，
 * 这样横屏顶部能省下整整一行，取景高度多出 40dp。
 * 底部是当前选项对应的拍摄提示、焦段、曝光和快门。
 * 选项不是"已经应用的滤镜"，而是在告诉 App 这盘菜的类型——拍完才自动套用。
 *
 * API 31 起，取景器会实时套上同一个 ColorMatrix，做到所见即所得。
 * 29–30 只能用 PreviewView 的默认渲染，预览不带滤镜，但成片一样会套。
 *
 * 曝光用底部滑条（0 在中间），变焦用双指捏合，倍数在右上角闪一下。
 */
class CameraActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCameraBinding
    private lateinit var prefs: Prefs
    private lateinit var scaleDetector: ScaleGestureDetector
    private lateinit var tapDetector: GestureDetector
    private lateinit var sensorManager: SensorManager

    private val main = Handler(Looper.getMainLooper())

    private var rotationSensor: Sensor? = null
    private var lastTilt = -1
    private var currentTilt = 0.0
    private var composeMode = CompositionOverlay.Mode.NONE
    private var bars: Insets = Insets.NONE

    /** 焦段档位。按设备能到的最大变焦往上加，超出就不显示。 */
    private val zoomSteps = listOf(1f, 2f, 3f)
    private val zoomChips = mutableListOf<TextView>()

    /** 后摄的物理镜头，按 35mm 等效焦距排好。切镜头要靠它。
     *  CameraX 的 zoomRatio 在多数国产机上只是裁切，不会真的换镜头。 */
    private data class PhysicalLens(val info: CameraInfo, val equiv: Float)

    private var cameraProvider: ProcessCameraProvider? = null
    private var previewUseCase: Preview? = null
    private var captureUseCase: ImageCapture? = null
    private var lenses: List<PhysicalLens> = emptyList()

    /** 当前这颗镜头的等效焦距，用来把 zoomRatio 折算成"看起来几倍"。 */
    private var currentLensEquiv = 26f

    /** 主摄的等效焦距，当 1× 的基准。各家不一定是 26mm。 */
    private var baseEquiv = 26f

    private var imageCapture: ImageCapture? = null
    private var camera: Camera? = null
    private var preset: FoodPreset = FoodPreset.ALL.first()

    /** 滤镜面板里的选项：竖屏 4 列网格、横屏单列竖排，同一份数据。 */
    private val filterAdapter = FilterMenuAdapter { selectPreset(it) }

    /**
     * 用户手调过的曝光档位。切镜头会重绑相机，不能把用户调的值弹回默认。
     * null 表示还没动过，按 -0.5EV 的默认。
     */
    private var exposureIndexOverride: Int? = null

    /** 滤镜面板展开了没有。收起态只留顶部那一个入口胶囊。 */
    private var filtersExpanded = false

    /** 横屏只转不挪的那四个角落控件：滤镜入口、俯角、构图、变焦倍数。 */
    private val cornerViews by lazy {
        listOf(binding.filterEntry, binding.levelBadge, binding.composeButton, binding.zoomBadge)
    }

    /** 已经挂过 pivot 跟随监听的控件，别重复挂。 */
    private val pivotHooked = mutableSetOf<View>()

    /** 竖屏时顶部那一行的 padding（left/top/right/bottom），横屏照抄这份坐标。 */
    private var portraitTopPadding: IntArray? = null

    /** 竖屏时 zoomBadge 的上边距，横屏照抄。-1 表示还没量过。 */
    private var portraitZoomTop = -1

    /** 展开时拦返回键，先收起再说。 */
    private val collapseOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            setFiltersExpanded(false)
        }
    }

    private val hideZoom = Runnable {
        binding.zoomBadge.animate()
            .alpha(0f)
            .setDuration(180)
            .withEndAction { binding.zoomBadge.visibility = View.GONE }
            .start()
    }

    private val hideFocus = Runnable {
        binding.focusRing.animate()
            .alpha(0f)
            .setDuration(250)
            .withEndAction { binding.focusRing.visibility = View.GONE }
            .start()
    }

    private val requestCamera =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startCamera()
            } else {
                toast(getString(R.string.camera_permission_denied))
                finish()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        // 让预览铺到状态栏和导航栏底下，不然四周会有一圈黑边
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        binding = ActivityCameraBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = Prefs(this)
        preset = FoodPreset.byId(prefs.presetId)

        // RenderEffect 只对 TextureView 生效，SurfaceView 不行
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            binding.cameraPreview.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }

        setupInsets()
        setupFilterPanel()
        binding.filterEntry.setOnClickListener { setFiltersExpanded(!filtersExpanded) }
        binding.filterClose.setOnClickListener { setFiltersExpanded(false) }
        binding.filterScrim.setOnClickListener { setFiltersExpanded(false) }
        onBackPressedDispatcher.addCallback(this, collapseOnBack)
        binding.shutter.setOnClickListener { shoot() }
        binding.exposureSeek.setOnSeekBarChangeListener(exposureListener)
        binding.composeButton.setOnClickListener { cycleCompose() }
        setupZoomGesture()

        sensorManager = getSystemService(SensorManager::class.java)
        rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            startCamera()
        } else {
            requestCamera.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onResume() {
        super.onResume()
        rotationSensor?.let {
            sensorManager.registerListener(levelListener, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    override fun onPause() {
        sensorManager.unregisterListener(levelListener)
        super.onPause()
    }

    override fun onDestroy() {
        main.removeCallbacks(hideZoom)
        main.removeCallbacks(hideFocus)
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyLayout()
        // 这页声明了 configChanges，转屏不重建 Activity，ImageCapture 也不会重绑；
        // 不手动同步的话 targetRotation 一直停在进页面时那个方向，转过去拍就横竖颠倒
        syncTargetRotation()
    }

    // ---------- 布局 ----------

    private fun setupInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            applyLayout()
            insets
        }
    }

    /**
     * 横竖屏共用一套 XML，位置在代码里调。
     *
     * 这么做是为了转屏时 Activity 不重建（清单里加了 configChanges），
     * PreviewView 的 surface 不销毁，相机就不用重新绑定，也就不会黑一下。
     */
    private fun applyLayout() {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

        // 转了 90° 的入口胶囊比原来高一截（宽高对调），而这一行的行高还是按没转的时候
        // 算的，默认 clipChildren 会把探出去的上半截切掉。只放开这一层的裁剪就够了：
        // 上面只剩 root，它是整屏，胶囊转完仍落在屏内，再往上没有别的容器。
        binding.topBar.clipChildren = false
        binding.topBar.clipToPadding = false

        val hintLp = binding.hint.layoutParams as FrameLayout.LayoutParams
        val expLp = binding.exposureRow.layoutParams as FrameLayout.LayoutParams
        val shutterLp = binding.shutter.layoutParams as FrameLayout.LayoutParams
        val zoomLp = binding.zoomBadge.layoutParams as FrameLayout.LayoutParams
        val levelLp = binding.levelBadge.layoutParams as LinearLayout.LayoutParams
        val stepsLp = binding.zoomRow.layoutParams as FrameLayout.LayoutParams
        val guideLp = binding.guide.layoutParams as FrameLayout.LayoutParams
        val panelLp = binding.filterPanel.layoutParams as FrameLayout.LayoutParams
        val listLp = binding.filterList.layoutParams as LinearLayout.LayoutParams

        if (landscape) {
            // 角落那四个不挪位置，只把自身转 90°：横屏拿在手里时字是正的，
            // 位置又跟竖屏一模一样，转来转去不跳
            applyTopBarMetrics(portrait = false, zoomLp)
            rotateCorners(90f)

            // 横屏：底部那排全部贴边，中间整块留给取景。
            // 底边从下往上：曝光(18) → 焦段(62) → 提示(102)，快门独占右下角。
            hintLp.gravity = Gravity.BOTTOM or Gravity.START
            hintLp.topMargin = 0
            hintLp.bottomMargin = bars.bottom + dp(102)
            hintLp.leftMargin = bars.left + dp(20)
            hintLp.rightMargin = 0
            binding.hint.maxWidth = dp(260)

            stepsLp.gravity = Gravity.BOTTOM or Gravity.START
            stepsLp.leftMargin = bars.left + dp(16)
            stepsLp.bottomMargin = bars.bottom + dp(62)

            expLp.gravity = Gravity.BOTTOM or Gravity.START
            expLp.leftMargin = bars.left + dp(20)
            expLp.bottomMargin = bars.bottom + dp(18)

            shutterLp.gravity = Gravity.BOTTOM or Gravity.END
            shutterLp.leftMargin = 0
            shutterLp.rightMargin = bars.right + dp(24)
            shutterLp.bottomMargin = bars.bottom + dp(16)

            // 引导图摞在快门上方，右边缘对齐。16 底距 + 78 快门 + 12 间隙
            guideLp.width = dp(96)
            guideLp.height = dp(96)
            guideLp.gravity = Gravity.BOTTOM or Gravity.END
            guideLp.leftMargin = 0
            guideLp.rightMargin = bars.right + dp(24)
            guideLp.bottomMargin = bars.bottom + dp(106)

            // 滤镜面板贴左侧整条：单列竖排，宽 240dp + 状态栏挤出的那一块
            panelLp.gravity = Gravity.START or Gravity.TOP
            panelLp.width = dp(240) + bars.left
            panelLp.height = FrameLayout.LayoutParams.MATCH_PARENT
            panelLp.leftMargin = 0
            panelLp.bottomMargin = 0
            binding.filterPanel.setPadding(
                bars.left + dp(12),
                bars.top + dp(12),
                dp(12),
                bars.bottom + dp(12)
            )
            listLp.height = 0
            listLp.weight = 1f
            if (binding.filterList.layoutManager !is LinearLayoutManager) {
                binding.filterList.layoutManager =
                    LinearLayoutManager(this, LinearLayoutManager.VERTICAL, false)
            }
        } else {
            applyTopBarMetrics(portrait = true, zoomLp)
            rotateCorners(0f)

            // 竖屏：提示、焦段、曝光、快门从下往上排
            hintLp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            hintLp.topMargin = 0
            hintLp.bottomMargin = bars.bottom + dp(206)
            hintLp.leftMargin = dp(24)
            hintLp.rightMargin = dp(24)
            binding.hint.maxWidth = dp(320)

            stepsLp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            stepsLp.leftMargin = 0
            stepsLp.bottomMargin = bars.bottom + dp(162)

            expLp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            expLp.leftMargin = 0
            expLp.bottomMargin = bars.bottom + dp(120)

            shutterLp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            shutterLp.leftMargin = 0
            shutterLp.rightMargin = 0
            shutterLp.bottomMargin = bars.bottom + dp(36)

            // 引导图靠快门左边、底边对齐。143 = 快门半宽 39 + 间隙 16 + 图宽 88
            guideLp.width = dp(88)
            guideLp.height = dp(88)
            guideLp.gravity = Gravity.BOTTOM or Gravity.START
            guideLp.rightMargin = 0
            guideLp.bottomMargin = bars.bottom + dp(36)
            val screenWidth = resources.displayMetrics.widthPixels
            guideLp.leftMargin = (screenWidth / 2 - dp(143)).coerceAtLeast(dp(8))

            // 滤镜面板贴底：4 列网格，两行就能放下八档，不挡取景也不挡快门
            panelLp.gravity = Gravity.BOTTOM
            panelLp.width = FrameLayout.LayoutParams.MATCH_PARENT
            panelLp.height = FrameLayout.LayoutParams.WRAP_CONTENT
            panelLp.leftMargin = 0
            panelLp.bottomMargin = 0
            binding.filterPanel.setPadding(
                dp(12),
                dp(12),
                dp(12),
                bars.bottom + dp(12)
            )
            listLp.height = LinearLayout.LayoutParams.WRAP_CONTENT
            listLp.weight = 0f
            if (binding.filterList.layoutManager !is GridLayoutManager) {
                binding.filterList.layoutManager = GridLayoutManager(this, 4)
            }
        }

        binding.hint.layoutParams = hintLp
        binding.zoomRow.layoutParams = stepsLp
        binding.exposureRow.layoutParams = expLp
        binding.shutter.layoutParams = shutterLp
        binding.zoomBadge.layoutParams = zoomLp
        binding.levelBadge.layoutParams = levelLp
        binding.guide.layoutParams = guideLp
        binding.filterList.layoutParams = listLp
        binding.filterPanel.layoutParams = panelLp
        applyPanelOffset()
    }

    /**
     * 顶部那一行的坐标。
     *
     * 横屏时这四个角落控件只转不改位置，所以横屏也必须沿用竖屏算出来的那套边距：
     * 直接拿横屏的 insets 算（左右可能是导航栏、上边可能变矮）坐标就跟着变了，
     * 转来转去会跳。所以竖屏时把算好的值记下来，横屏照抄。
     * 冷启动直接就是横屏时没有竖屏的值可抄，先用当前 insets 兜一次。
     */
    private fun applyTopBarMetrics(portrait: Boolean, zoomLp: FrameLayout.LayoutParams) {
        val fresh = intArrayOf(dp(16) + bars.left, bars.top + dp(6), dp(16) + bars.right, dp(4))
        val freshZoomTop = bars.top + dp(34)
        if (portrait) {
            portraitTopPadding = fresh
            portraitZoomTop = freshZoomTop
        }
        val pad = portraitTopPadding ?: fresh
        binding.topBar.setPadding(pad[0], pad[1], pad[2], pad[3])
        zoomLp.topMargin = if (portraitZoomTop >= 0) portraitZoomTop else freshZoomTop
    }

    /**
     * 四个角落控件原地转 [degrees]，位置和宽高都不动。
     *
     * rotation 是绘制期的变换，不参与测量和布局，所以 LayoutParams 一点不用碰，
     * 中心点也不会挪。pivot 显式钉在正中心（按约束，不用默认值）。
     */
    private fun rotateCorners(degrees: Float) {
        for (view in cornerViews) {
            view.rotation = degrees
            pinPivotToCenter(view)
        }
    }

    /**
     * 把 pivot 钉在这块 View 的正中心。
     *
     * 一旦显式设过 pivot，View 就不再自动跟着尺寸取中心了（默认行为是"没设过就用中心"）。
     * 这几个控件的宽高会变——比如切滤镜时入口胶囊上的名字长短不一样——所以挂一个
     * layout 监听，每次排完版重新钉一次，免得转轴跟着跑偏。
     */
    private fun pinPivotToCenter(view: View) {
        if (view.width > 0 && view.height > 0) {
            view.pivotX = view.width / 2f
            view.pivotY = view.height / 2f
        }
        if (!pivotHooked.add(view)) return
        view.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            if (v.width > 0 && v.height > 0) {
                v.pivotX = v.width / 2f
                v.pivotY = v.height / 2f
            }
        }
    }

    /** 面板收起时该停在哪：竖屏在屏幕下沿外面，横屏在左侧外面。转屏后要重新摆一次。 */
    private fun applyPanelOffset() {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        binding.filterPanel.animate().cancel()
        when {
            filtersExpanded -> {
                binding.filterPanel.translationX = 0f
                binding.filterPanel.translationY = 0f
            }

            landscape -> {
                binding.filterPanel.translationX = -dp(240).toFloat()
                binding.filterPanel.translationY = 0f
            }

            else -> {
                binding.filterPanel.translationX = 0f
                binding.filterPanel.translationY = dp(220).toFloat()
            }
        }
    }

    // ---------- 选项 ----------

    private fun setupFilterPanel() {
        binding.filterList.adapter = filterAdapter
        filterAdapter.submit(FoodPreset.ALL, preset.id)
        updateChipStates()
        updateHeader()
        applyPreviewEffect()
        updateGuide()
    }

    private fun updateChipStates() {
        filterAdapter.select(preset.id)
        binding.filterEntry.text = getString(R.string.camera_filter_entry, preset.label)
    }

    private fun selectPreset(picked: FoodPreset) {
        preset = picked
        prefs.presetId = picked.id
        updateChipStates()
        updateHeader()
        updateLevelBadge()
        applyPreviewEffect()
        updateGuide()
        // 选完立刻收起：面板盖着取景器的时候，用户看不到自己刚选的效果
        if (filtersExpanded) setFiltersExpanded(false)
    }

    /**
     * 底部文案跟着当前选项走。切换时做一次淡入，让变化看得出来，
     * 不然用户不会注意到"文案是随选项变的"。
     */
    private fun updateHeader() {
        val tip = getString(preset.shootTipRes)
        if (binding.hint.text?.toString() == tip) return

        binding.hint.animate().cancel()
        binding.hint.alpha = 0f
        binding.hint.text = tip
        binding.hint.animate().alpha(1f).setDuration(160).start()
    }

    /**
     * 实时预览：把调色交给 GPU，公式和 ColorPipeline.apply 的 CPU 版逐条对应，
     * 不然预览和成片会一浓一淡。
     *
     * API 33+ 走 AGSL（RuntimeShader），能做高光压制；
     * 31–32 没有 RuntimeShader，退回矩阵——压不了高光，预览会比成片亮一点。
     * 暗角 GPU 做不出来，另盖一层 VignetteOverlay，两个加起来才是成片的样子。
     */
    private fun applyPreviewEffect() {
        val strength = prefs.strength / 100f
        val adjust = ColorPipeline.blend(preset.adjust, strength)
        binding.vignetteOverlay.strength = adjust.vignette

        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                // AGSL 是运行时编译的，语法问题要到设 effect 时才炸。
                // 兜到矩阵去，至少还有色温和对比，不至于白屏。
                val effect = runCatching { ColorPipeline.previewEffect(adjust) }.getOrNull()
                binding.cameraPreview.setRenderEffect(
                    effect ?: ColorMatrixColorFilter(ColorPipeline.matrixOf(adjust)).let {
                        RenderEffect.createColorFilterEffect(it)
                    }
                )
            }

            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                val filter = ColorMatrixColorFilter(ColorPipeline.matrixOf(adjust))
                binding.cameraPreview.setRenderEffect(
                    RenderEffect.createColorFilterEffect(filter)
                )
            }
        }
    }

    /**
     * 拍摄角度引导图。八档都有，换滤镜就换图。
     * 图是侧视示意：手机倾斜角度 + 从镜头张开的两条视锥线，和底部那句提示对应。
     */
    private fun updateGuide() {
        if (preset.guideRes == 0) {
            binding.guide.visibility = View.GONE
            return
        }
        binding.guide.setImageResource(preset.guideRes)
        binding.guide.visibility = View.VISIBLE
    }

    /**
     * 滤镜面板收起 / 展开。
     *
     * 竖屏从底部升起、横屏从左侧滑出，方向跟着当前朝向走。
     * 展开时面板会盖住底部控件（横屏是左侧那一列），所以快门、曝光、焦段、提示一起淡下去并禁掉点击，
     * 不然按到的是被盖住的控件。收起来再恢复。
     */
    private fun setFiltersExpanded(expand: Boolean) {
        if (filtersExpanded == expand) return
        filtersExpanded = expand
        binding.filterEntry.isSelected = expand
        collapseOnBack.isEnabled = expand

        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

        if (expand) {
            binding.filterScrim.visibility = View.VISIBLE
            binding.filterScrim.alpha = 0f
            binding.filterScrim.animate().alpha(1f).setDuration(180).start()

            binding.filterPanel.visibility = View.VISIBLE
            binding.filterPanel.alpha = 0f
            binding.filterPanel.translationX = if (landscape) -dp(240).toFloat() else 0f
            binding.filterPanel.translationY = if (landscape) 0f else dp(220).toFloat()
            binding.filterPanel.animate()
                .alpha(1f)
                .translationX(0f)
                .translationY(0f)
                .setDuration(200)
                .start()
            fadeBackground(0.2f, false)
        } else {
            binding.filterScrim.animate()
                .alpha(0f)
                .setDuration(200)
                .withEndAction { binding.filterScrim.visibility = View.GONE }
                .start()

            binding.filterPanel.animate()
                .alpha(0f)
                .translationX(if (landscape) -dp(240).toFloat() else 0f)
                .translationY(if (landscape) 0f else dp(220).toFloat())
                .setDuration(200)
                .withEndAction {
                    binding.filterPanel.visibility = View.GONE
                    applyPanelOffset()
                }
                .start()
            fadeBackground(1f, true)
        }
    }

    private fun fadeBackground(alpha: Float, enabled: Boolean) {
        val views = listOf<View>(
            binding.hint,
            binding.shutter,
            binding.exposureRow,
            binding.zoomRow,
            binding.guide
        )
        for (view in views) {
            view.animate().alpha(alpha).setDuration(160).start()
            view.isEnabled = enabled
        }
    }

    // ---------- 构图 ----------

    /** 关 → 俯拍 → 斜拍 → 特写 → 关，点一下换一档。 */
    private fun cycleCompose() {
        composeMode = composeMode.next()
        binding.composeOverlay.mode = composeMode
        binding.composeButton.setText(composeMode.labelRes)
        // 和滤镜选项同一套卡片样式：开着是实心品牌色，关着是描边
        val on = composeMode != CompositionOverlay.Mode.NONE
        binding.composeButton.isSelected = on
        binding.composeButton.setTextColor(
            ContextCompat.getColor(
                this,
                if (on) android.R.color.white else R.color.text_primary
            )
        )
        updateLevelBadge()
    }

    // ---------- 曝光 / 变焦 ----------

    private val exposureListener = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
            if (!fromUser) return
            val cam = camera ?: return
            val range = cam.cameraInfo.exposureState.exposureCompensationRange
            val index = range.lower + progress
            exposureIndexOverride = index
            cam.cameraControl.setExposureCompensationIndex(index)
        }

        override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
        override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
    }

    /**
     * 俯角：手机竖直拿着是 0°，镜头朝下是 90°。
     * 45° 附近变绿，提醒"这就是那个斜拍角度"。
     */
    private val levelListener = object : SensorEventListener {
        private val matrix = FloatArray(9)
        private val orientation = FloatArray(3)

        override fun onSensorChanged(event: SensorEvent) {
            SensorManager.getRotationMatrixFromVector(matrix, event.values)
            SensorManager.getOrientation(matrix, orientation)

            // 传感器给的是俯角：立起来 0°，镜头朝下 90°。
            // 界面上换成更顺的读数：手机放平是 0°，立起来才是 90°，所以取补角。
            val pitch = (-Math.toDegrees(orientation[1].toDouble())).coerceIn(0.0, 90.0)
            val reading = 90.0 - pitch

            currentTilt = reading
            binding.composeOverlay.tilt = reading

            val rounded = reading.roundToInt()
            if (rounded == lastTilt) return
            lastTilt = rounded
            updateLevelBadge()
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    /** 当前该往哪个角度凑：开了构图听构图的，没开听滤镜的。-1 = 不挑。 */
    private fun levelTarget(): Int = when (composeMode) {
        CompositionOverlay.Mode.FLAT -> 0
        CompositionOverlay.Mode.ANGLE -> 45
        else -> preset.shootTilt
    }

    /**
     * 右侧那个角度条。到了建议角度就变橙，并加"正好"两个字——
     * 光一个数字看不出该用多少，得有个到位的反馈。
     */
    private fun updateLevelBadge() {
        if (lastTilt < 0) return
        val target = levelTarget()
        val hit = target >= 0 && abs(currentTilt - target) <= 5.0

        binding.levelBadge.visibility = View.VISIBLE
        binding.levelBadge.text =
            if (hit) getString(R.string.camera_level_hit, lastTilt)
            else getString(R.string.camera_level, lastTilt)
        binding.levelBadge.setTextColor(
            ContextCompat.getColor(
                this,
                if (hit) R.color.brand else R.color.text_secondary
            )
        )
    }

    /** 相机绑上来才知道曝光范围，所以每次重绑都同步一遍滑条。 */
    private fun bindExposure() {
        val cam = camera ?: return
        val state = cam.cameraInfo.exposureState
        if (!state.isExposureCompensationSupported) {
            binding.exposureSeek.isEnabled = false
            binding.exposureSeek.alpha = 0.4f
            return
        }
        val range = state.exposureCompensationRange
        val step = state.exposureCompensationStep.toFloat()
        binding.exposureSeek.isEnabled = true
        binding.exposureSeek.alpha = 1f
        binding.exposureSeek.max = range.upper - range.lower

        // 默认降半档：食物高光（油光、汤面）最容易一片死白，先压一点留着。
        // 用户自己调过就沿用他调的值——切镜头重绑相机不该把曝光弹回默认。
        val index = exposureIndexOverride
            ?.coerceIn(range.lower, range.upper)
            ?: run {
                val defaultIndex = if (step > 0f) (-0.5f / step).roundToInt() else 0
                defaultIndex.coerceIn(range.lower, range.upper)
            }
        binding.exposureSeek.progress = index - range.lower
        cam.cameraControl.setExposureCompensationIndex(index)
    }

    private fun setupZoomGesture() {
        scaleDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val cam = camera ?: return false
                    val zoomState = cam.cameraInfo.zoomState.value ?: return false
                    val next = (zoomState.zoomRatio * detector.scaleFactor)
                        .coerceIn(zoomState.minZoomRatio, zoomState.maxZoomRatio)
                    cam.cameraControl.setZoomRatio(next)
                    updateZoomChips()
                    // 角标显示的是"看起来几倍"，要含镜头本身的等效焦距，不能只报 zoomRatio
                    showZoom(next * (currentLensEquiv / baseEquiv))
                    return true
                }
            }
        )

        tapDetector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    // 滤镜条开着的时候，点画面是「收起来」，不是对焦
                    if (filtersExpanded) {
                        setFiltersExpanded(false)
                        return true
                    }
                    focusAt(e.x, e.y)
                    return true
                }
            }
        )

        // 单指点一下对焦，双指捏合变焦；两条都喂给各自的 detector
        binding.cameraPreview.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            tapDetector.onTouchEvent(event)
            true
        }
    }

    /** 点哪儿对哪儿，同时测光也跟着走，不然对焦准了亮度还是错的。 */
    private fun focusAt(x: Float, y: Float) {        val cam = camera ?: return
        val point = binding.cameraPreview.meteringPointFactory.createPoint(x, y)
        val action = FocusMeteringAction
            .Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        cam.cameraControl.startFocusAndMetering(action)
        showFocusRing(x, y)
    }

    /** 换镜头后焦点还停在旧的，朝画面正中重新对一次。 */
    private fun focusCenter() {
        val cam = camera ?: return
        val w = binding.cameraPreview.width.toFloat()
        val h = binding.cameraPreview.height.toFloat()
        if (w <= 0f || h <= 0f) return

        val point = binding.cameraPreview.meteringPointFactory.createPoint(w / 2f, h / 2f)
        cam.cameraControl.startFocusAndMetering(
            FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF).build()
        )
    }

    private fun showFocusRing(x: Float, y: Float) {
        val half = dp(76) / 2f
        binding.focusRing.x = x - half
        binding.focusRing.y = y - half
        binding.focusRing.visibility = View.VISIBLE
        binding.focusRing.alpha = 1f
        binding.focusRing.scaleX = 1.3f
        binding.focusRing.scaleY = 1.3f
        binding.focusRing.animate().scaleX(1f).scaleY(1f).setDuration(180).start()

        main.removeCallbacks(hideFocus)
        main.postDelayed(hideFocus, 900)
    }

    private fun showZoom(ratio: Float) {
        binding.zoomBadge.text = getString(R.string.camera_zoom, ratio)
        binding.zoomBadge.visibility = View.VISIBLE
        binding.zoomBadge.alpha = 1f
        main.removeCallbacks(hideZoom)
        main.postDelayed(hideZoom, 1200)
    }

    // ---------- 焦段 ----------

    /**
     * 1× / 2× / 3×，设备能到几倍就显示几档。
     *
     * 拍食物时 1× 凑太近，手机容易挡出影子；退一步用 2× 拍，透视更平、也不变形。
     * 设的是 zoomRatio，有长焦的机器由 HAL 决定切不切镜头。
     */
    private fun buildZoomChips() {
        val cam = camera ?: return
        val state = cam.cameraInfo.zoomState.value ?: return

        binding.zoomRow.removeAllViews()
        zoomChips.clear()

        for (step in zoomSteps) {
            // 设备到不了的档位不显示：点了只会被 clamp 回去，档位也不会亮
            if (step > state.maxZoomRatio * 1.05f) continue
            if (pickLensFor(step) == null) continue

            val chip = TextView(this).apply {
                text = getString(R.string.camera_zoom_step, step.toInt())
                textSize = 12f
                gravity = Gravity.CENTER
                background = ContextCompat.getDrawable(this@CameraActivity, R.drawable.chip_bg)
                tag = step
                setOnClickListener { setZoomStep(step) }
                setOnLongClickListener {
                    toast(
                        lenses.joinToString("  ") {
                            getString(R.string.camera_zoom, it.equiv / baseEquiv)
                        }
                    )
                    true
                }
            }
            val lp = LinearLayout.LayoutParams(dp(48), dp(30)).apply {
                marginStart = dp(4)
                marginEnd = dp(4)
            }
            binding.zoomRow.addView(chip, lp)
            zoomChips.add(chip)
        }

        updateZoomChips()
    }

    /** 点档位：切到能覆盖这个焦距的镜头，剩下的用数字变焦补。 */
    private fun setZoomStep(step: Float) {
        val lens = pickLensFor(step) ?: return
        val targetZoom = (baseEquiv * step / lens.equiv).coerceAtLeast(1f)
        val current = camera?.cameraInfo

        if (lens.info != current) {
            rebindTo(lens, targetZoom)
            return
        }

        val cam = camera ?: return
        val state = cam.cameraInfo.zoomState.value ?: return
        cam.cameraControl.setZoomRatio(
            targetZoom.coerceIn(state.minZoomRatio, state.maxZoomRatio)
        )
        updateZoomChips()
    }

    private fun updateZoomChips() {
        val current = effectiveZoom()
        zoomChips.forEach { chip ->
            val step = chip.tag as Float
            val on = abs(step - current) < 0.15f
            chip.isSelected = on
            chip.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (on) android.R.color.white else R.color.text_primary
                )
            )
        }
    }

    // ---------- 相机 ----------

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider

                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(binding.cameraPreview.surfaceProvider)
                }
                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .build()
                previewUseCase = preview
                captureUseCase = capture

                lenses = dedupeLenses(collectBackLenses(provider))
                baseEquiv = lenses.minByOrNull { abs(it.equiv - 26f) }?.equiv ?: 26f
                currentLensEquiv = baseEquiv

                provider.unbindAll()
                camera = provider.bindToLifecycle(
                    this, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture
                )
                imageCapture = capture
                binding.preparing.visibility = View.GONE
                syncTargetRotation()
                bindExposure()
                buildZoomChips()
            } catch (t: Throwable) {
                binding.preparing.visibility = View.GONE
                toast(getString(R.string.camera_failed, t.message ?: ""))
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /**
     * 当前的显示方向，写进 ImageCapture 的 targetRotation 用。
     * Activity.getDisplay() 是 API 30 才有的，29 只能在 windowManager 上拿。
     */
    @Suppress("DEPRECATION")
    private fun displayRotation(): Int {
        val rotation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.rotation
        } else {
            windowManager.defaultDisplay.rotation
        }
        return rotation ?: Surface.ROTATION_0
    }

    /** ImageCapture 的 targetRotation 决定成片 EXIF 的方向，转屏后要跟着改。 */
    private fun syncTargetRotation() {
        val capture = imageCapture ?: return
        val rotation = displayRotation()
        if (capture.targetRotation != rotation) capture.targetRotation = rotation
    }

    /**
     * 把所有后摄列出来，换算成 35mm 等效焦距（全画幅对角线 43.27mm）。
     *
     * 用的是 Camera2 互操作接口，它被标成实验性的；但读镜头焦距只此一条路，
     * CameraX 自己的 CameraInfo 不暴露传感器尺寸。枚举失败也只是少几个档位。
     */
    @SuppressLint("UnsafeOptInUsageError")
    private fun collectBackLenses(provider: ProcessCameraProvider): List<PhysicalLens> =
        provider.availableCameraInfos.mapNotNull { info ->
            val c2 = Camera2CameraInfo.from(info)
            val facing = c2.getCameraCharacteristic(CameraCharacteristics.LENS_FACING)
            if (facing != CameraCharacteristics.LENS_FACING_BACK) return@mapNotNull null

            val focal = c2.getCameraCharacteristic(
                CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS
            )?.firstOrNull() ?: return@mapNotNull null

            val size = c2.getCameraCharacteristic(
                CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE
            ) ?: return@mapNotNull null

            val diag = hypot(size.width.toDouble(), size.height.toDouble()).toFloat()
            if (diag <= 0f) return@mapNotNull null

            PhysicalLens(info, focal * (43.27f / diag))
        }.sortedBy { it.equiv }

    /** 同一颗镜头常被枚举两次（逻辑 + 物理），焦距差不到 5% 的只留一个。 */
    private fun dedupeLenses(list: List<PhysicalLens>): List<PhysicalLens> {
        val out = mutableListOf<PhysicalLens>()
        for (lens in list) {
            if (out.none { abs(it.equiv - lens.equiv) < lens.equiv * 0.05f }) out.add(lens)
        }
        return out
    }

    /**
     * 选一颗"不超过目标焦距"的最长镜头，剩下的用数字变焦补。
     *
     * 不能用"最接近"：3× 镜头是 73mm，想回 2× 得把 zoom 拉到 0.63，
     * 小于下限 1，会卡在 3× 出不来。按不超过来选，2× 会回到主摄再放大。
     */
    private fun pickLensFor(step: Float): PhysicalLens? {
        val target = baseEquiv * step
        return lenses.filter { it.equiv <= target * 1.05f }.maxByOrNull { it.equiv }
            ?: lenses.minByOrNull { it.equiv }
    }

    /** 当前看起来是多少倍：镜头本身的等效倍率 × 数字变焦。 */
    private fun effectiveZoom(): Float {
        val ratio = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f
        return ratio * (currentLensEquiv / baseEquiv)
    }

    /**
     * 切到指定的物理镜头。
     *
     * CameraX 没法只换摄像头不重绑，所以这里 unbind 再 bind，画面会黑一下。
     * 绑完 zoom 会归 1，得等 zoomState 可用再把倍数补回去。
     * 切换失败就把原来的镜头绑回来，不能留一个死画面。
     */
    private fun rebindTo(lens: PhysicalLens, zoomAfter: Float = 1f) {
        val provider = cameraProvider ?: return
        val preview = previewUseCase ?: return
        val capture = captureUseCase ?: return
        val previous = camera?.cameraInfo

        val selector = CameraSelector.Builder()
            .addCameraFilter { list -> list.filter { it == lens.info } }
            .build()

        try {
            provider.unbindAll()
            camera = provider.bindToLifecycle(this, selector, preview, capture)
            currentLensEquiv = lens.equiv
            bindExposure()

            main.postDelayed({
                try {
                    val state = camera?.cameraInfo?.zoomState?.value
                    if (state != null) {
                        camera?.cameraControl?.setZoomRatio(
                            zoomAfter.coerceIn(state.minZoomRatio, state.maxZoomRatio)
                        )
                    }
                    // 换镜头后焦点是旧的，强制对一次中央，不然会糊一会儿
                    focusCenter()
                    updateZoomChips()
                } catch (_: Throwable) {
                }
            }, 150)
        } catch (t: Throwable) {
            toast(getString(R.string.camera_failed, t.message ?: ""))
            if (previous != null) {
                try {
                    val back = CameraSelector.Builder()
                        .addCameraFilter { list -> list.filter { it == previous } }
                        .build()
                    camera = provider.bindToLifecycle(this, back, preview, capture)
                    bindExposure()
                    updateZoomChips()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun shoot() {
        val capture = imageCapture ?: run {
            // 相机还在绑，按了快门不能一点反应都没有
            toast(getString(R.string.camera_not_ready))
            return
        }
        val file = TempFiles.newShot(this)
        val options = ImageCapture.OutputFileOptions.Builder(file).build()

        binding.shutter.isEnabled = false
        capture.takePicture(
            options,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    binding.shutter.isEnabled = true
                    startActivity(
                        Intent(this@CameraActivity, EditActivity::class.java)
                            .putExtra(EditActivity.EXTRA_PATH, file.absolutePath)
                            .putExtra(EditActivity.EXTRA_PRESET, preset.id)
                    )
                    finish()
                }

                override fun onError(exception: ImageCaptureException) {
                    binding.shutter.isEnabled = true
                    // 没拍成的话 cache 里可能留了半个文件
                    TempFiles.delete(file)
                    toast(getString(R.string.camera_failed, exception.message ?: ""))
                }
            }
        )
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
