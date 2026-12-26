package com.foodcam

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Rect
import android.graphics.RenderEffect
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Spannable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.PopupWindow
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import java.util.concurrent.Executors
import androidx.camera.core.Preview
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.GridLayoutManager
import com.foodcam.databinding.ActivityCameraBinding
// 相机页的几何口径统一放在 CameraMetrics 里，这里按成员导入，引用处不用改写法。
import com.foodcam.ui.CameraMetrics.DECK_MIN_DP
import com.foodcam.ui.CameraMetrics.MENU_CARD_W_DP
import com.foodcam.ui.CameraMetrics.MENU_TILE_W_DP
import com.foodcam.ui.CameraMetrics.PHOTO_BOTTOM_DP
import com.foodcam.ui.CameraMetrics.TOP_BAR_DP
import com.foodcam.ui.CameraMetrics.WHEEL_BELOW_FRAME_DP
import com.foodcam.ui.CompositionOverlay

import com.foodcam.ui.PhotoRect
import com.foodcam.ui.RotatingLabel
import java.util.concurrent.TimeUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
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
    private val zoomChips = mutableListOf<RotatingLabel>()

    /** 轮盘上的档位：OPPO 那套 0.6 / 1 / 2 / 2.7 / 6 / 10 / 20，设备到不了的档不画。 */
    private val wheelNodes = listOf(0.6f, 1f, 2f, 2.7f, 6f, 10f, 20f)

    /** 手指正按在轮盘上：这期间别拿相机回报的倍率去改轮盘，会和手指打架。 */
    private var wheelTouching = false

    /** 手指此刻真的压在轮盘这块 View 上（按下到抬起之间）。收盘时必须先看它。 */
    private var wheelPointerDown = false

    /**
     * 松手后「驻留两秒」那个延时收盘任务。
     * 一定要留着句柄——用户经常在驻留的两秒里又按住盘接着拖，
     * 老任务到点就把正在拖的盘收走了（横屏拖到一半盘自己消失就是这么来的）。
     */
    private var wheelDwell: Runnable? = null

    /** 拖动时攒下的目标倍率，一帧只往相机发一次，不是每个 MOVE 都发。 */
    private var pendingWheelZoom = 1f

    /** 点圆点跳档的那段推拉动画。setZoomRatio 是瞬时的，直接下发会硬切一下。 */
    private var zoomJump: ValueAnimator? = null

    /** 刚点过圆点：紧跟着的那次 ACTION_UP 回调要把倍率让给动画，不能顺手硬切。 */
    private var zoomTapInProgress = false

    /** 胶囊条拖动用：按下点、起手时的倍率、是否已经进入拖动。 */
    private var zoomDownX = 0f
    private var zoomDownY = 0f
    private var zoomDragStart = 1f
    private var zoomDragging = false
    private var pressedChip: RotatingLabel? = null

    /**
     * 焦段这一排的触摸处理。
     *
     * 同一份要同时挂在 zoomRow 和每一颗胶囊上：胶囊自己是可点的子 View，按住时
     * DOWN 会被它消费掉，父容器的 OnTouchListener 根本收不到——只挂在行上的话，
     * 手指按在 1×/2×/3× 上滑是完全没反应的（只有胶囊之间的缝能滑）。
     */
    private var zoomTouch: View.OnTouchListener? = null
    /** 已经往主线程排了一次 zoom 下发，没执行完之前不再重复排。 */
    private var applyQueued = false
    /** 上次给过触感的 0.1x 刻度序号，用来判断「又滑过了一格」。 */
    private var lastWheelTick = 0

    /** 轮盘的半径（dp）：手指横移多少 = 盘转多少，两边用同一个半径才对得上。
     *  200 时 1cm 只涨 0.4×（vc96 实测 1.000→1.419/101px），手感"拖不动"；
     *  120 下同样 1cm 到约 2.3×，2cm 到约 5.2×。 */
    private val wheelRadiusDp = 120

    /** 后摄的物理镜头，按 35mm 等效焦距排好。切镜头要靠它。
     *  CameraX 的 zoomRatio 在多数国产机上只是裁切，不会真的换镜头。 */
    private data class PhysicalLens(val info: CameraInfo, val equiv: Float)

    private var cameraProvider: ProcessCameraProvider? = null
    private var previewUseCase: Preview? = null
    private var captureUseCase: ImageCapture? = null
    private var lenses: List<PhysicalLens> = emptyList()

    /** 当前这颗镜头的等效焦距，用来把 zoomRatio 折算成"看起来几倍"。 */
    private var currentLensEquiv = 26f

    /** 当前朝向：后摄 / 前置（CameraCharacteristics.LENS_FACING_*）。 */
    private var lensFacing = CameraCharacteristics.LENS_FACING_BACK

    /**
     * 连拍：无限连拍——按住快门就一直拍，松手才停。
     * [bursting] 是「这轮连拍还在跑」，[burstHeld] 是「手指还按着」；
     * 松手时正在拍的那一张还会落盘，落完看 [burstHeld] 决定收工还是接着拍。
     */
    private var burstDone = 0
    private var bursting = false
    private var burstHeld = false

    /** 连拍落盘用独立线程：不能占着拍照主线程等压缩。 */
    private val burstIo = Executors.newSingleThreadExecutor()

    /** 用户点过的那一档倍数（0 = 没点过，按相机状态反算）。胶囊高亮只认它。 */
    private var requestedStep = 0f

    /** 主摄的等效焦距，当 1× 的基准。各家不一定是 26mm。 */
    private var baseEquiv = 26f

    private var imageCapture: ImageCapture? = null
    private var camera: Camera? = null
    private var preset: FoodPreset = FoodPreset.ALL.first()

    /** 拍照比例：影响取景框形状、暗角范围，以及成片裁多少。 */
    private var aspect: CaptureAspect = CaptureAspect.FOUR_THREE


    /** 闪光灯策略：0 关闭 / 1 自动 / 2 常亮。默认关闭，存 Prefs。 */
    private var flashMode: Int = 0

    /**
     * 实况照片开关，存 Prefs。
     *
     * 开着的时候每按一次快门，除了那张主图还会补录一段短视频（见 [recordLiveVideo]），
     * 两张合成一封动态照片后交给复盘页。关着就完全走原来的单张链路，一点不多等。
     */
    private var livePhoto: Boolean = false

    /** 正在补录实况：这段时间快门与取景器都不该再吃新的拍摄请求。 */
    private var liveBusy = false


    /** 自拍定时：0 关 / 3 / 10 秒。存 Prefs，下次进来还是这档。 */
    private var timerSeconds: Int = 0

    /** 倒计时还剩几秒。>0 时再点快门是「取消」，不是再拍一张。 */
    private var countdownLeft: Int = 0

    /** 长按锁定对焦+曝光之后，焦点就不再自己跑。点一下画面解除。 */
    private var aeAfLocked = false

    /** 厂商通过 CameraX Extensions 提供的扩展管理器；机器没开放 HDR 时它照样在，只是问出来不可用。 */
    private var extensionsManager: ExtensionsManager? = null


    /** 厂商扩展（CameraX Extensions）有没有 HDR。很多机器这块是 false。 */
    private var extensionHdrAvailable = false

    /** Camera2 老接口 `SCENE_MODE_HDR` 有没有。扩展没开放时靠它兜底。 */
    private var hdrSceneAvailable = false

    /** 两条路任意一条可用即可点亮 HDR。 */
    private var hdrAvailable = false

    /**
     * HDR 走的是哪条路：true = 厂商扩展 selector，false = Camera2 场景模式用例。
     * 扩展优先（厂商调得更准），扩展没有才用场景模式。
     */
    private var hdrViaExtension = false

    /** HDR 开关。开着时用扩展版 selector 绑定后摄，所以这一档不能用物理镜头切换。 */
    private var hdrEnabled: Boolean = false

    /** 上一次摆好的取景窗口，尺寸没变就不重新摆（不然布局会自己循环）。 */
    private var previewBox: IntArray? = null

    /** 滤镜下拉、画幅菜单共用的那个弹窗。同一时刻只留一个，开新的先把旧的收掉。 */
    /** 当前开着的菜单层（遮罩 + 卡片），null = 没开。 */
    private var menuLayer: FrameLayout? = null
    /** 有菜单开着的时候，点画面只负责收菜单，不再对焦。 */
    private var menuOpen = false

    /** 滤镜选择态：画面被一圈框圈住、名字压在下方正中，左右滑动换滤镜，点画面确认收起。 */
    private var filterFrameShown = false

    /**
     * 调色面板里那条「风格强度」的当前值。
     *
     * 相机态照 OPPO 就没有强度这一轴（强度只在相册编辑页出现），所以整条滑条
     * 连同这个会话值一起删掉了；选滤镜时预览直接按 100% 上色。
     */

    /** 上一次给预览套新参数的时刻：拖滑条时按 ~30fps 节流，见 [sliderListener]。 */
    private var lastPaletteApply = 0L

    /** 黑区当前铺的是柔光档位条（true）还是调色板（false）。 */
    private var softSheetOpen = false

    /** 这次进入滤镜态时的顺序（收藏在前、最近用过的靠前），左右滑动按它走。 */
    private var filterSwipeList: List<FoodPreset> = emptyList()

    /** 滤镜名在画面里的相对位置：竖屏落在画面 66% 高度处，横屏同一比例换到横轴上。 */
    private val NAME_ALONG = 0.66f

    /**
     * 用户手调过的曝光档位。切镜头会重绑相机，不能把用户调的值弹回默认。
     * null 表示还没动过，按 -0.5EV 的默认。
     */
    private var exposureIndexOverride: Int? = null

    /** 亮度滑杆上一次给过触感的位置：每跨两格震一次，一路滑过去不会变成电钻声。 */
    private var lastExposureTick = Int.MIN_VALUE

    /** 滤镜面板展开了没有。收起态只留顶部那一个入口胶囊。 */


    private companion object {
        /** 焦段拖动排查用的日志标签：adb logcat -s FoodCamZoom:D */
        const val TAG_ZOOM = "FoodCamZoom"

        /**
         * 松手后轮盘在屏上驻留的时长：这段时间手指可以点弧上的倍率圆点直接跳档
         * （OPPO 的 "tap the dots for direct access"）。超时无人点就自己收起。
         */
        const val WHEEL_DWELL_MS = 2000L

        /** 点圆点跳档的推拉时长：太快看着还是硬切，太慢像镜头在爬。 */
        const val WHEEL_JUMP_MS = 200L

        /** 快门内盘按下缩到多少：0.86 是肉眼能看出「压下去」又不至于缩成小点。 */
        const val SHUTTER_PRESS_SCALE = 0.86f

        /**
         * 实况照片补录多长（毫秒）。
         *
         * 1.5 秒：够看清盘子还在冒热气这种小动作，文件也只有几百 KB 到 1MB。
         * 再长用户就得站那儿等，实况那点「活起来」的意思也不需要更久。
         */
        const val LIVE_MS = 1500L
    }

    /** 手机现在是横着拿的吗。窗口锁了竖屏，只能靠姿态传感器判断。 */
    @Volatile
    private var glyphRotation = 0f

    /** 上一次判定的屏幕方向（Surface.ROTATION_*），分界线死区靠它维持原判。 */
    private var lastRotation = Surface.ROTATION_0

    /** 快门失败自动补拍是不是已经在排着了。 */
    private var captureRetryPending = false

    /** 按快门时姿态刚变、正在等会话重配落定。 */
    private var captureDeferred = false

    /** 姿态监听开了没有：onCreate 先开一次，onResume 再调不重复注册。 */
    private var orientationOn = false

    /** 有菜单开着时拦返回键，先把菜单收掉（弹窗自己也吃返回，这层是双保险）。 */
    private val collapseOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            dismissMenu()
        }
    }

    private val hideZoom = Runnable {
        binding.zoomBadge.animate()
            .alpha(0f)
            .setDuration(220)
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

    /** 定位权限：只是决定成片要不要写 GPS，拒了继续拍。 */
    private val requestLocation =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            // Android 12+ 必须 FINE/COARSE 一起要，只请求 FINE 会被系统忽略
            if (result.values.any { it } || Geo.hasPermission(this)) {
                PhotoExif.startLocationTracking(applicationContext)
            }
        }

    /**
     * 麦克风权限：实况照片那一段必须有声音。
     *
     * 拒了不拦拍摄——只是这一段录成无声，chip 上照常显示开着，拍完提示一句。
     * 实况是「图 + 一小段录像」，无声的实况和静态图差别就只剩画面在动，
     * 别的相机（系统相机、iOS）都是有声的，这里不该少这一半。
     */
    private val requestAudio =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted && livePhoto) {
                toast(getString(R.string.camera_live_no_audio))
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        // 让预览铺到状态栏和导航栏底下，不然四周会有一圈黑边
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        // 挖孔：默认策略下窗口一律不许压到挖孔上，系统会把窗口整体往里让一条
        // （竖屏让在状态栏里看不出来，手机横过来那条正好落在屏幕一边，就是实机截图里
        //  顶上那条 120px 纯黑——「系统栏还是黑的」其实就是这段）。
        // 拍摄页要的是整块画面，让到挖孔下面无所谓，改成 shortEdges 就不会再被让开。
        // 控件位置仍然按 bars（含 displayCutout）摆，所以按钮不会压到孔上。
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        binding = ActivityCameraBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 读数胶囊宽度锁死在「两位数+°」这一档（如 88°）：monospace，一位数和两位数宽度不跳，
        // 横屏时它是绕自身中心转 90° 的，宽度一变中心就挪，整颗胶囊看着就偏了。
        // 到位只改颜色，不再往字里加「正好」——加了胶囊会长一截，转过来就顶到底部控件栏上了。
        run {
            val badge = binding.levelBadge
            badge.minWidth = kotlin.math.ceil(badge.paint.measureText(getString(R.string.camera_level, 88))).toInt() +
                badge.paddingLeft + badge.paddingRight
        }

        prefs = Prefs(this)
        preset = FoodPreset.byId(prefs.presetId)
        aspect = CaptureAspect.byId(prefs.aspectId)
        flashMode = prefs.flashMode
        timerSeconds = prefs.timerSeconds
        hdrEnabled = prefs.hdrEnabled
        livePhoto = prefs.livePhoto

        // RenderEffect 只对 TextureView 生效，SurfaceView 不行
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            binding.cameraPreview.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }

        // 取景窗口的尺寸就是成片尺寸（见 layoutPreviewBox），所以这里必须用 FILL：
        // 画面按「覆盖」缩放、居中裁掉多出来的部分，裁掉的正好就是成片也要裁掉的那部分。
        // 用 FIT 的话，摄像头出的是 4:3，窗口是 16:9 或屏幕比例，画面会在窗口里再上下留一条
        // 黑边——取景框按窗口画、画面按 4:3 画，两者对不上，还白白多出一圈黑。
        // 3 种比例都验证过：16:9 窗口裁掉两侧各 12.5%，正好等于 16:9 成片相对 4:3 的裁切量；
        // 全屏窗口裁掉两侧各 19.7%，也等于全屏成片的裁切量。
        binding.cameraPreview.scaleType = PreviewView.ScaleType.FILL_CENTER

        setupInsets()
        // 窗口尺寸要等量完才知道，量完再摆一次（onCreate 里 applyAspect 时还是 0×0）
        binding.root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layoutPreviewBox() }
        setupFilterPanel()
        // 滤镜入口：点一下进入滤镜选择态（画面被框圈住、名字在下方正中），再点一下确认收起
        binding.filterEntry.setOnClickListener {
            Haptics.tick(binding.filterEntry)
            toggleFilterFrame()
        }
        setupPalette()
        // 滤镜态的手势：左右滑换滤镜，点画面 = 选中了、把框收掉（滤镜留着）
        val filterGestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (!filterFrameShown) return false
                // 柔光档位条开着时，点画面只把它收起来（先退回调色板），不退出滤镜态
                if (softSheetOpen) {
                    Haptics.tick(binding.softSheet)
                    setSoftSheetOpen(false)
                    return true
                }
                Haptics.tick(binding.filterFrame)
                hideFilterFrame()
                return true
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (!filterFrameShown || e1 == null) return false
                // 画布不转，手机横过来以后用户的"右"在画布坐标里是纵轴，所以先换算成用户视角再判断
                val userX: Float
                val userY: Float
                when (glyphRotation) {
                    90f -> {
                        userX = e2.y - e1.y
                        userY = -(e2.x - e1.x)
                    }

                    180f -> {
                        userX = -(e2.x - e1.x)
                        userY = -(e2.y - e1.y)
                    }

                    270f -> {
                        userX = -(e2.y - e1.y)
                        userY = e2.x - e1.x
                    }

                    else -> {
                        userX = e2.x - e1.x
                        userY = e2.y - e1.y
                    }
                }
                // 只认横向的划动：另一个方向是用户想把画面上下拖，不该顺手换滤镜
                if (abs(userX) < dp(48) || abs(userX) < abs(userY)) return false
                // 往左滑 = 下一个，和相册里翻下一张照片一个方向；
                // 横屏时同一个"翻页"方向变成从上往下滑（画布没转，所以这里按用户视角换算过）
                stepFilterBy(if (userX < 0) 1 else -1)
                return true
            }
        })
        binding.filterFrame.setOnTouchListener { view, event ->
            if (!filterFrameShown) {
                false
            } else {
                filterGestures.onTouchEvent(event)
                view.performClick()
                true
            }
        }
        onBackPressedDispatcher.addCallback(this, collapseOnBack)
        binding.shutter.setOnClickListener { shoot() }
        // 相机没起来时的重试：重新走一遍绑定，成功就把错误页收掉
        binding.cameraRetry.setOnClickListener {
            Haptics.click(binding.cameraRetry)
            startCamera()
        }
        Press.attach(binding.cameraRetry)
        // 快门只缩内盘，外环不动：整颗键一起缩会像在抖，系统相机也是只压里面那个圆
        Press.attachInner(binding.shutter, binding.shutterInner, SHUTTER_PRESS_SCALE) {
            // 松手 = 这一轮连拍该收了；正在拍的那一张存完就停（见 burstStep 的 onImageSaved）
            burstHeld = false
        }
        binding.exposureSeek.setOnSeekBarChangeListener(exposureListener)
        binding.composeButton.setOnClickListener { cycleCompose() }
        binding.aspectEntry.setOnClickListener { showCaptureMenu() }
        binding.flashButton.setOnClickListener { showFlashMenu() }
        // 实况照片：点一下开、再点一下关，状态直接写 Prefs（下次打开还是这个样子）
        binding.liveButton.setOnClickListener {
            Haptics.click(binding.liveButton)
            setLivePhoto(!livePhoto)
        }
        binding.switchButton.setOnClickListener {
            Haptics.click(binding.switchButton)
            switchLens()
        }
        // 长按快门 = 连拍 5 张，拍完直接存相册、不打断取景
        binding.shutter.setOnLongClickListener {
            if (bursting || countdownLeft > 0 || timerSeconds > 0) return@setOnLongClickListener true
            Haptics.strong(binding.shutter)
            startBurst()
            true
        }
        Press.attach(
            binding.filterEntry,
            binding.composeButton,
            binding.aspectEntry,
            binding.flashButton,
            binding.liveButton,
            binding.switchButton
        )
        applyFlashMode()
        syncLiveButton()
        updateEntryState()
        applyAspect()
        setupZoomGesture()
        setupZoomWheel()

        sensorManager = getSystemService(SensorManager::class.java)
        rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

        // 姿态越早开越好：onResume 比 onCreate 晚一步，相机一启动主线程就忙，
        // 那会儿才注册的话，刚打开时头几次转屏要等半天才动。
        enableOrientation()
        // 横屏那套布局启动时从没量过，第一次转过去要现算文字/重新排版，会卡一下。
        // 趁第一帧还没画先跑一遍再摆回去，用户看不见，但 measure 和排版都热了。
        main.post { warmUpRotationLayout() }

        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            startCamera()
        } else {
            requestCamera.launch(Manifest.permission.CAMERA)
        }
        // 上次关相机时实况是开着的、麦克风权限还没给：进来就要一次。
        // 放在相机权限之后，两个授权框不会挤在一起打架。
        if (granted && livePhoto && !hasAudioPermission()) {
            requestAudio.launch(Manifest.permission.RECORD_AUDIO)
        }
        // 定位只为了给成片写 GPS（相册里那张信息卡要显示地点）。
        // 拒了也照常拍，只是不写坐标，所以单独问、不拦着相机。
        PhotoExif.appContext = applicationContext
        if (!Geo.hasPermission(this)) {
            requestLocation.launch(Geo.permissions)
        } else {
            PhotoExif.startLocationTracking(applicationContext)
        }
        // 厂商有没有开放 HDR 扩展，得问 ExtensionsManager；问完才决定那颗胶囊显不显示
        initExtensions()
    }

    override fun onResume() {
        super.onResume()
        // 从调色页回来时把「照片从快门里长出来」那块遮罩摘掉
        Transitions.clear(this)
        rotationSensor?.let {
            sensorManager.registerListener(levelListener, it, SensorManager.SENSOR_DELAY_UI)
        }
        enableOrientation()
        // onPause 里关过手电筒，CameraX 重新打开相机时灯也是灭的，而按钮还亮着。
        // 回来第一件事就是把「常亮」按当前状态重新点一次，不然用户看到的是「开了但没亮」。
        if (camera != null) applyFlashMode()
        applyGridVisibility()
    }

    override fun onPause() {
        // 页面走了就别再往相机推倍率，动画留着会继续下发
        zoomJump?.cancel()

        // 弹窗是独立窗口，页面走了要收掉，不然会飘在别的页面上
        dismissMenu()

        // 倒计时中途离开：不能让它在后台数完突然拍一张
        if (countdownLeft > 0) {
            main.removeCallbacks(countdownTick)
            countdownLeft = 0
            binding.countdown.visibility = View.GONE
        }
        // 锁着的对焦/曝光在页面走之前解掉，回来时相机会重新测光
        aeAfLocked = false
        binding.lockBadge.visibility = View.GONE
        binding.focusRing.setBackgroundResource(R.drawable.focus_ring)
        // 手电筒是全局资源，离开页面必须关掉，不然揣兜里还亮着
        camera?.cameraControl?.enableTorch(false)
        sensorManager.unregisterListener(levelListener)
        if (orientationOn) {
            orientationListener.disable()
            orientationOn = false
        }
        super.onPause()
    }

    override fun onDestroy() {
        main.removeCallbacks(hideZoom)
        main.removeCallbacks(hideFocus)
        burstIo.shutdownNow()
        super.onDestroy()
    }

    /** 姿态监听只开一次：onCreate 先开、onResume 兜底，重复调用不会重复注册。 */
    private fun enableOrientation() {
        if (orientationOn) return
        if (!orientationListener.canDetectOrientation()) return
        orientationListener.enable()
        orientationOn = true
    }

    /**
     * 先把横屏那套布局跑一遍，再立刻摆回现状。
     *
     * 两次调用在同一个消息里完成，中间不出帧，所以用户看不到任何变化；
     * 但文字测量、控件整体转 90°、胶囊换高这些冷路径都走过了。
     * 不做这一步的话，刚打开时第一次转屏要当场把整棵树量一遍，会明显卡一下，
     * 之后就快了——这正是"刚打开那会儿迟钝"的来源。
     */
    private fun warmUpRotationLayout() {
        if (isFinishing || isDestroyed) return
        val keep = glyphRotation
        applyOrientation(if (keep == 0f) 90f else 0f)
        applyOrientation(keep)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // 窗口锁了竖屏，这里只会在系统栏/字体这类变化时进来
        applyLayout()
    }

    // ---------- 布局 ----------

    private fun setupInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            // 相机页不吃系统栏的位移，也不藏系统栏：bars 永远按真实系统栏 + 挖孔算。
            // 以前横屏藏过一次系统栏，一藏 systemBars 归零，整页所有按 bars.top 摆的控件
            // 一起往上蹿 40dp——横屏就"动了"，这是明确禁止的。
            bars = Insets.max(
                insets.getInsets(WindowInsetsCompat.Type.systemBars()),
                insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            )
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
    /**
     * 位置只在竖屏这一套里算，横屏不重排。
     *
     * 拍摄页锁了竖屏（清单里 screenOrientation="portrait"）：手机横过去时窗口不转，
     * 只有取景画面跟着手机转，界面一个像素都不挪——系统相机就是这么做的。
     * 四个角落控件按手机朝向把"字"转 90°，见 setUiRotation。
     */
    /**
     * 顶栏上沿留多高（dp），不含系统栏。
     *
     * 只跟系统栏有关，**不跟朝向有关**：手机横过去时窗口不转、界面不重排，
     * 顶栏的位置一个像素都不许动，所以横屏也还是这一个值。
     * 胶囊转 90° 后比行高高出一截，那由 clipChildren=false 放开，不靠挪顶栏去迁就。
     */
    private fun topGapDp(): Int = 6

    /** 默认不显示三分线；点右上角「构图」进入任一构图模式时自动显示。 */
    private fun applyGridVisibility() {
        binding.gridOverlay.linesEnabled = prefs.gridLines || composeMode != CompositionOverlay.Mode.NONE
    }

    private fun applyTopBarPadding() {
        binding.topBar.setPadding(
            dp(16) + bars.left,
            bars.top + dp(topGapDp()),
            dp(16) + bars.right,
            dp(14)
        )
    }

    private fun applyLayout() {
        // 字躺下以后会比这一行高，默认 clipChildren 会把探出去的部分切掉
        binding.topBar.clipChildren = false
        binding.topBar.clipToPadding = false
        binding.topBarRow.clipChildren = false
        binding.topBarRow.clipToPadding = false
        // 但 clipChildren=false 只放开"被子控件盖住"这一层，子控件超出顶层容器自身边界照样会被切。
        // 实机量过：横屏三颗胶囊的边框一律停在 y=86dp —— 正好等于 bars.top+6 + 36 + 4
        // （顶栏旧高度）。所以真正要给的不是"别裁"，而是"给够地方"：
        // 胶囊转 90° 后长度是它竖屏时的宽度（提亮 2 字 ≈ 54dp），比 36dp 行高高 18dp，
        // 上下各探出 9dp，顶栏底边必须落到 46+36+9 以下。留到 14dp，底边 96dp 收住。
        // 上沿的那 9dp 在横屏会撞到状态栏下沿那条线（见 topGapDp）
        applyTopBarPadding()

        val hintLp = binding.hint.layoutParams as FrameLayout.LayoutParams
        val expLp = binding.exposureRow.layoutParams as FrameLayout.LayoutParams
        val shutterLp = binding.shutter.layoutParams as FrameLayout.LayoutParams
        val zoomLp = binding.zoomBadge.layoutParams as FrameLayout.LayoutParams
        val stepsLp = binding.zoomRow.layoutParams as FrameLayout.LayoutParams
        val guideLp = binding.guide.layoutParams as FrameLayout.LayoutParams

        zoomLp.topMargin = bars.top + dp(34)

        // 提示、焦段、曝光、快门从下往上排
        hintLp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        hintLp.topMargin = 0
        hintLp.bottomMargin = bars.bottom + dp(206)
        hintLp.leftMargin = dp(24)
        hintLp.rightMargin = dp(24)
        binding.hint.maxWidth = dp(320)

        stepsLp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        stepsLp.leftMargin = 0
        // 这一排现在是 56dp 高的整条触摸区（为了整段都能起手拖轮盘），
        // 比原来的胶囊高 24dp，底边相应减 12dp，胶囊的视觉高度保持不变
        stepsLp.bottomMargin = bars.bottom + dp(150)

        expLp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        expLp.leftMargin = 0
        expLp.bottomMargin = bars.bottom + dp(120)

        shutterLp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        shutterLp.leftMargin = 0
        shutterLp.rightMargin = 0
        shutterLp.bottomMargin = bars.bottom + dp(36)

        // 引导图：竖屏居中于「屏幕左边缘 ~ 快门左边缘」这段间距（见 guideLeftMargin）
        guideLp.width = resources.getDimensionPixelSize(R.dimen.guide_size)
        guideLp.height = resources.getDimensionPixelSize(R.dimen.guide_size)
        guideLp.gravity = Gravity.BOTTOM or Gravity.START
        guideLp.rightMargin = 0
        guideLp.bottomMargin = bars.bottom + dp(36)
        guideLp.leftMargin = guideLeftMargin()

        binding.hint.layoutParams = hintLp
        binding.zoomRow.layoutParams = stepsLp
        binding.exposureRow.layoutParams = expLp
        binding.shutter.layoutParams = shutterLp
        binding.zoomBadge.layoutParams = zoomLp
        binding.guide.layoutParams = guideLp
        // 状态栏高度到手之后取景窗口要重算一次：顶部那条黑区就是按它定高的
        layoutPreviewBox()
        // 竖屏这一套算完，横着拿的时候只把控件自己转正（见 applyOrientation），位置不再动
        applyOrientation(glyphRotation)
    }

    /**
     * 手机横着拿时唯一要做的事：把控件转正。
     *
     * 位置、尺寸、系统栏、取景框、提示语、引导图、快门、调色板，全部沿用上面 applyLayout
     * 按竖屏算好的那一套，一个控件都不许挪——横过来看到的就是这张图整体转 90°。
     * 只有「字」要转：字不转就是侧躺的，念不出来（见 setUiRotation）。
     * 转回竖屏时把角度归零即可，位置本来就一直是竖屏那套。
     */

    private fun applyOrientation(degrees: Float) {
        val landscape = degrees != 0f
        // 转屏时比例菜单的位置就废了，先收掉，让用户自己再点（菜单是临时浮层，不是布局）
        dismissMenu()

        // 提示语 + 引导图：竖屏各回原位（37/36、居中 206）；横屏组成一块「快门正下方」的说明块
        //
        //    手机横过去时窗口不转，用户眼里这整块界面是转过来的：
        //      · 控件的 y（上下）→ 屏幕上的左右
        //      · 控件的 x（左右）→ 屏幕上的上下
        //    快门在竖屏坐标里是 x 141–219、底边 36，所以「快门下面一行」在竖屏坐标里
        //    就是 x 再往下加：引导图 x 37–125（贴着快门左边），提示词条 x 再往外一条。
        //    手机反着转 180° 时整块镜像到另一侧，用户看到的还是"快门下面"。
        val hintLp = binding.hint.layoutParams as FrameLayout.LayoutParams
        val guideLp = binding.guide.layoutParams as FrameLayout.LayoutParams
        if (landscape) {
            val flipped = degrees == 270f
            val screenWidth = resources.displayMetrics.widthPixels
            val hintW = dp(200)
            val hintH = dp(30)

            // 引导图：贴底 36（跟快门同一条底线）、左边 37，正好落在快门那一条的下方
            guideLp.gravity = Gravity.BOTTOM or Gravity.START
            guideLp.topMargin = 0
            guideLp.rightMargin = 0
            guideLp.bottomMargin = bars.bottom + dp(36)
            guideLp.leftMargin = if (flipped) screenWidth - guideLp.width - dp(37) else dp(37)
            binding.guide.layoutParams = guideLp

            // 提示语的位置不在这里定：它要贴「取景框底边正中」，而取景框矩形只有
            // layoutPreviewBox 知道，所以横屏那套位置统一放在那里算（见 layoutPreviewBox）。
            hintLp.width = hintW
            hintLp.height = hintH
            binding.hint.maxWidth = hintW
            // 12sp + 左右 10dp：最长那句「手机放平，0°，背景干净才清爽」正好塞进 200dp 不省略
            binding.hint.textSize = 12f
            binding.hint.setPadding(dp(10), 0, dp(10), 0)
        } else {
            guideLp.bottomMargin = bars.bottom + dp(36)
            guideLp.leftMargin = guideLeftMargin()
            binding.guide.layoutParams = guideLp

            hintLp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            hintLp.leftMargin = dp(24)
            hintLp.rightMargin = dp(24)
            hintLp.bottomMargin = bars.bottom + dp(206)
            hintLp.width = FrameLayout.LayoutParams.WRAP_CONTENT
            hintLp.height = FrameLayout.LayoutParams.WRAP_CONTENT
            binding.hint.maxWidth = dp(320)
            binding.hint.textSize = 13f
            binding.hint.setPadding(dp(16), dp(9), dp(16), dp(9))
        }
        binding.hint.layoutParams = hintLp

        setUiRotation(degrees)
        // 焦段每个按钮各自转，行本身不转，行高只有 30dp，得放开裁剪
        binding.zoomRow.clipChildren = false
        binding.zoomRow.clipToPadding = false
        // 提示语贴框底那一条要按当前 box 重算
        layoutPreviewBox()
    }

    /** 引导图左边距，和 applyLayout 里那条公式保持一致。 */
    /** 引导图左边距：居中于「屏幕左边缘 ~ 快门左边缘」这段间距的正中点（与右侧切换键镜像）。 */
    private fun guideLeftMargin(): Int {
        val screenW = resources.displayMetrics.widthPixels.toFloat()
        val shutterLeft = screenW / 2f - dp(39)
        val centerX = shutterLeft / 2f
        return (centerX - resources.getDimensionPixelSize(R.dimen.guide_size) / 2f)
            .toInt().coerceAtLeast(dp(8))
    }

    /**
     * 界面上所有东西整体转 [degrees] 度：胶囊背景、文字、滑块一起转，位置一律不动。
     *
     * 只转文字的话，横的胶囊装不下竖的字，会露到背景外面去（上一版就是这样）。
     * 所以这里转整个 View，背景跟着一起走，文字永远在框里。
     * pivot 用默认的正中心，View 自己会跟着尺寸取中心，不用管。
     */
    private fun setUiRotation(degrees: Float) {
        // 亮度条按需求不转：它横屏下保持水平
        val targets = listOf(
            binding.filterEntry,
            // 滤镜名胶囊：横屏时整颗跟着躺下，位置不动（它是居中的，转了也不会偏）
            binding.filterNameBox,
            binding.aspectEntry,
            binding.levelBadge,
            binding.composeButton,
            binding.lockBadge,
            binding.zoomBadge,
            binding.hint,
            binding.burstBadge,
            binding.guide,
            // 闪光灯是正圆，转它不影响位置，只让里面的闪电在你眼里保持竖着
            binding.flashButton,
            binding.liveButton,
            binding.switchButton
        )
        for (view in targets) view.rotation = degrees
        // 焦段轮盘不转：它在屏幕上就是块固定的东西。竖屏看是半圆弧口朝下，
        // 横过来人跟着转，看到的就是半圆弧口朝右——位置、半径一律不动。
        // 只有盘上的数字要转正（见 ZoomWheelView.glyphRotation），横着也念得出来。
        binding.zoomWheel.rotation = 0f
        binding.zoomWheel.glyphRotation = degrees
        // 水平参考线不整块转 View（它铺满取景框，转 View 会连矩形一起转偏），
        // 而是把角度交给它自己：线在画的时候先跟着界面上躺下，才和真实地平线平行。
        // 竖屏 0°，行为与以前一模一样。
        binding.levelLine.uiRotation = degrees
        // 焦段那三个是正圆：外壳一律不转（转了也只是白转，还可能把字带歪），
        // 只让里面的「1×」自己转，横竖屏看过去才跟竖屏一模一样
        for (chip in zoomChips) {
            chip.rotation = 0f
            chip.glyphRotation = degrees
        }
        // 读数条（filterParams）：外框、数字、位置一律不转，横屏保持横的那条，数字本身不动
        binding.filterParams.rotation = 0f
        binding.filterParams.glyphRotation = 0f
        // 滤镜态的框和名字也跟着换朝向：框是同一个物理矩形，名字挪到横屏那条边的中段
        if (filterFrameShown) layoutFilterFrame()
    }

    // ---------- 选项 ----------

    private fun setupFilterPanel() {
        updateChipStates()
        updateHeader()
        applyPreviewEffect()
        updateGuide()
    }

    private fun updateChipStates() {
        applyChipLabel()
    }

    /** 入口胶囊只剩一枚滤镜图示，名字不再显示在按钮上，只留给读屏和长按无障碍。 */
    private fun applyChipLabel() {
        binding.filterEntry.contentDescription = getString(R.string.camera_filter_entry, preset.label)
    }

    private fun selectPreset(picked: FoodPreset, keepOpen: Boolean = false) {
        preset = picked
        prefs.presetId = picked.id
        prefs.pushRecentPreset(picked.id)
        updateChipStates()
        updateHeader()
        updateLevelBadge()
        applyPreviewEffect()
        updateGuide()
        // 换档以后顶部那行「影调 / 饱和度」要跟着变，色板的配色也换成本档的
        syncPadStyle()
        updateFilterReadout()
        if (keepOpen && filterFrameShown) {
            // 滤镜态里换档：框和名字都留着，只把名字换掉，滑到下一个继续滑
            updateFilterFrameName()
        } else {
            // 从别处选完立刻收起：菜单盖着取景器的时候，用户看不到自己刚选的效果
            dismissMenu()
        }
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
        binding.hint.animate().alpha(1f).setDuration(220).start()
    }

    /**
     * 实时预览：把调色交给 GPU，公式和 ColorPipeline.apply 的 CPU 版逐条对应，
     * 不然预览和成片会一浓一淡。
     *
     * API 33+ 走 AGSL（RuntimeShader），能做高光和阴影滚降；
     * 31–32 没有 RuntimeShader，退回矩阵：tint 仍生效，但压不了高光、提不了阴影。
     * 暗角 GPU 做不出来，另盖一层 VignetteOverlay，两个加起来才是成片的样子。
     */
    private fun applyPreviewEffect() {
        // 选滤镜的时候临时按 100% 上色：档与档之间差别在满强度下才看得清。
        // 点画面确认（收起选择态）就回到用户自己设的强度，成片也一直用那个值。
        // 强度滑条在 OPPO 这一态本来就没有，所以这里没有第三个来源。
        val strength = if (filterFrameShown) 1f else prefs.strength / 100f
        val adjust = ColorPipeline.blend(prefs.tuned(preset.adjust), strength)
        // 暗角只有真套了调色才有意义：29–30 的预览是原始画面，
        // 再叠一层暗角只会让取景器比成片暗一圈
        binding.vignetteOverlay.strength =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) adjust.vignette else 0f

        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                // AGSL 是运行时编译的，语法问题要到设 effect 时才炸。
                // 兜到矩阵去，至少还有色温和对比，不至于白屏。
                val effect = runCatching { ColorPipeline.previewEffect(adjust) }.getOrNull()
                binding.cameraPreview.setRenderEffect(
                    when {
                        effect == null -> RenderEffect.createColorFilterEffect(
                            ColorMatrixColorFilter(ColorPipeline.matrixOf(adjust))
                        )
                        // 柔光叠在调色链外面：糊的是已经调好色的画面，和成片的顺序一致
                        adjust.softGlow > 0 -> ColorPipeline.previewSoftGlow(
                            effect, adjust.softGlow, glowRadiusPx(adjust.softGlow)
                        )
                        else -> effect
                    }
                )
            }

            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                val base = RenderEffect.createColorFilterEffect(
                    ColorMatrixColorFilter(ColorPipeline.matrixOf(adjust))
                )
                // 31–32 没有 AGSL，柔光仍然能叠：blur + screen 都是 31 就有的
                binding.cameraPreview.setRenderEffect(
                    if (adjust.softGlow > 0) {
                        ColorPipeline.previewSoftGlow(
                            base, adjust.softGlow, glowRadiusPx(adjust.softGlow)
                        )
                    } else {
                        base
                    }
                )
            }
        }
    }

    /** 预览侧柔光的模糊半径（px）：和成片那边按短边比例算的是同一个视觉大小。 */
    private fun glowRadiusPx(level: Int): Float {
        val ratio = when (level.coerceIn(0, 3)) {
            1 -> 0.012f
            2 -> 0.020f
            else -> 0.030f
        }
        val shortSide = (previewBox?.let { minOf(it[2], it[3]) } ?: dp(360)).toFloat()
        return (shortSide * ratio).coerceAtLeast(dp(2).toFloat())
    }

    /**
     * 拍摄角度引导图。八档都有，换滤镜就换图。
     * 图是侧视示意：手机倾斜角度 + 从镜头张开的两条视锥线，和底部那句提示对应。
     */
    private fun updateGuide() {
        // 滤镜态黑区整块让给调色板，诱导图这一态不该出现（以前会和「重置」那颗圆钮叠在一起）
        if (preset.guideRes == 0 || filterFrameShown) {
            binding.guide.visibility = View.GONE
            return
        }
        // 图不用换了：站位/角度全由这两条数据决定（目标角度 + 实测角度）
        binding.guide.targetTilt = preset.shootTilt
        binding.guide.tilt = currentTilt
        binding.guide.visibility = View.VISIBLE
    }

    // ---------- 菜单 ----------

    /** 收掉当前开着的菜单（滤镜 / 设置 / 闪光灯共用这一个入口）。 */
    private fun dismissMenu() {
        // 柔光档位条开着时，返回先把它收起来换回调色板，再退才退出滤镜态
        if (filterFrameShown && softSheetOpen) {
            setSoftSheetOpen(false)
            return
        }
        // 滤镜态不是弹窗层，也要走这里一起收，不然点开画幅菜单时框会留在画面上
        if (filterFrameShown) {
            hideFilterFrame()
            return
        }
        val layer = menuLayer ?: return
        menuLayer = null
        menuOpen = false
        collapseOnBack.isEnabled = false
        binding.filterEntry.isSelected = false
        tileAspect = null
        tileTimer = null
        tileHdr = null
        layer.animate().alpha(0f).setDuration(120).withEndAction {
            (layer.parent as? ViewGroup)?.removeView(layer)
        }.start()
    }

    /**
     * 菜单在竖屏坐标系里最多能有多高。
     *
     * 竖着拿时它占用屏幕竖向空间，预算按屏幕高算；
     * 横着拿时「往下展开」落在屏幕上其实是往右铺，占用的是屏幕横向空间，所以按屏幕宽算。
     * 超了由卡片自己滚（见 showMenu 里的 ScrollView）。
     */
    private fun menuMaxHeight(): Int {
        val dm = resources.displayMetrics
        return if (glyphRotation == 0f) {
            (dm.heightPixels - dp(TOP_BAR_DP + 40)).coerceAtLeast(dp(200))
        } else {
            (dm.widthPixels - dp(TOP_BAR_DP + 40)).coerceAtLeast(dp(180))
        }
    }

    /**
     * 所有菜单的统一出口：整页盖一层半透明遮罩，中间一张卡片贴着锚点展开。
     *
     * 以前用的是 PopupWindow + 自己算旋转外接矩形，横屏时量出来的高度和实际差一截，
     * 于是「HDR 被裁」「三枚只显示一枚」「八档只露四档、还不能滑」。这里改成挂在页面自己
     * 的视图树上：坐标系和四个角落的胶囊完全一致，量出来多少就是多少；装不下就给 ScrollView 滚；
     * 顺便白拿一个「点空白处关掉」。
     *
     * @param anchor 从哪颗胶囊长出来（用它的中心和下沿定位）
     * @param content 卡片内容，宽度会被定成 [naturalWidth]
     * @param above true 时往上弹（闪光灯那颗在底部）
     */
    private fun showMenu(anchor: View, content: View, naturalWidth: Int, above: Boolean = false) {
        dismissMenu()

        val maxH = menuMaxHeight()
        content.measure(
            View.MeasureSpec.makeMeasureSpec(naturalWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val fullH = content.measuredHeight
        val shownH = fullH.coerceAtMost(maxH)

        val body: View = if (shownH < fullH) {
            android.widget.ScrollView(this).apply {
                isVerticalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                addView(
                    content,
                    ViewGroup.LayoutParams(naturalWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
                )
            }
        } else {
            content
        }

        val card = FrameLayout(this).apply {
            background = ContextCompat.getDrawable(this@CameraActivity, R.drawable.bg_aspect_menu)
            clipToOutline = true
            rotation = glyphRotation
            alpha = 0f
        }
        card.addView(body, FrameLayout.LayoutParams(naturalWidth, shownH))

        // 卡片绕自身中心转了 glyphRotation，视觉外接矩形要按宽高互换算，定位才对得上
        val quarter = glyphRotation == 90f || glyphRotation == 270f
        val boxW = if (quarter) shownH else naturalWidth
        val boxH = if (quarter) naturalWidth else shownH

        val rootLoc = IntArray(2)
        binding.root.getLocationOnScreen(rootLoc)
        val anchorLoc = IntArray(2)
        anchor.getLocationOnScreen(anchorLoc)
        val ax = anchorLoc[0] - rootLoc[0] + anchor.width / 2
        val ay = anchorLoc[1] - rootLoc[1]

        val margin = dp(12)
        val maxX = (binding.root.width - boxW - margin).coerceAtLeast(margin)
        val x = (ax - boxW / 2).coerceIn(margin, maxX)
        var y = if (above) ay - boxH - dp(8) else ay + anchor.height + dp(8)
        if (y + boxH > binding.root.height - margin) {
            y = (binding.root.height - boxH - margin).coerceAtLeast(margin)
        }
        if (y < margin) y = margin

        val layer = FrameLayout(this)
        layer.addView(
            View(this).apply {
                setBackgroundColor(0x400B0907)
                isClickable = true
                setOnClickListener { dismissMenu() }
            },
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        // 卡片中心对齐外接矩形中心，转多少都不会偏
        layer.addView(
            card,
            FrameLayout.LayoutParams(naturalWidth, shownH).apply {
                leftMargin = x + (boxW - naturalWidth) / 2
                topMargin = y + (boxH - shownH) / 2
            }
        )
        binding.root.addView(
            layer,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        card.animate().alpha(1f).setDuration(110).start()
        menuLayer = layer
        menuOpen = true
        collapseOnBack.isEnabled = true
    }

    /**
     * 滤镜选择态（学系统相机那套）：
     *
     * 点开滤镜后，取景画面被一圈细框圈住，框里下方正中显示当前滤镜名；
     * 左右滑动连续换下一个，取景实时变色；点一下画面 = 选中了，框和名字一起收起来，
     * 这个滤镜就一直留在后面每一张照片上，名字也不再显示。
     */
    private fun toggleFilterFrame() {
        if (filterFrameShown) hideFilterFrame() else showFilterFrame()
    }

    private fun showFilterFrame() {
        // 和画幅/闪光灯那些弹窗互斥：同一时刻只留一层
        dismissMenu()
        filterSwipeList = FoodPreset.ordered(prefs.favoritePresets(), prefs.recentPresets())
        filterFrameShown = true
        menuOpen = true
        collapseOnBack.isEnabled = true
        binding.filterEntry.isSelected = true
        // 进选择态这几颗先收起来：画面外面已经压黑，读数留在黑里没意义；
        // 滤镜入口本身也藏掉，退出靠点画面或返回键。
        // 底部那句拍摄提示（「斜45°，让红油有光泽」）也藏掉，位置让给滤镜名胶囊；
        // 用 INVISIBLE 不用 GONE——GONE 的 View 不参与布局，胶囊就没法对齐它的中线了。
        binding.filterEntry.visibility = View.GONE
        binding.levelBadge.visibility = View.GONE
        applyLevelLineVisibility()
        binding.hint.visibility = View.INVISIBLE
        // 下半区整块换成调色板：快门钻进画幅里，黑区让给色板和两头两颗圆钮；
        // 焦段条、曝光条、前后摄、角度引导图那一排全都让位（退出时逐个还原），
        // 顶栏那排 chip 换成一条参数读数。
        binding.topBar.visibility = View.GONE
        binding.zoomRow.visibility = View.GONE
        binding.zoomWheel.visibility = View.GONE
        binding.exposureRow.visibility = View.GONE
        binding.switchButton.visibility = View.GONE
        binding.guide.visibility = View.GONE
        binding.filterParams.visibility = View.VISIBLE
        syncPadStyle()
        updateFilterReadout()
        // 滤镜态里调色板直接铺在黑区，不再藏在一颗入口后面
        setPaletteOpen(true)
        // 画面缩进那块圆角框（帧尺寸在 layoutPreviewBox 里算），框和面板都跟着重排
        layoutPreviewBox()
        updateFilterFrameName(animated = false)
        binding.filterFrame.visibility = View.VISIBLE
        binding.filterFrame.alpha = 0f
        binding.filterFrame.animate().alpha(1f).setDuration(160).start()
        // 进选择态先把强度拉满，档与档的差别才直观
        applyPreviewEffect()
    }

    private fun hideFilterFrame() {
        if (!filterFrameShown) return
        filterFrameShown = false
        menuOpen = false
        collapseOnBack.isEnabled = false
        binding.filterEntry.isSelected = false
        binding.filterEntry.visibility = View.VISIBLE
        binding.hint.visibility = View.VISIBLE
        binding.hint.alpha = 1f
        // 调色板那一套只在选择态里存在：面板收掉、快门放回原位
        setPaletteOpen(false)
        binding.filterParams.visibility = View.GONE
        binding.topBar.visibility = View.VISIBLE
        // 焦段胶囊那排回来；轮盘只在按住拖动时才浮出来
        binding.zoomRow.visibility = View.VISIBLE
        binding.zoomWheel.visibility = View.GONE
        binding.exposureRow.visibility = View.VISIBLE
        binding.switchButton.visibility = View.VISIBLE
        updateGuide()
        // 退出这一态：画面从圆角框放大回铺满整屏，快门也回到画面外面
        layoutPreviewBox()
        updateLevelBadge()
        // 退出这一态：水平线按「开关 + 当前姿态」重新落位，不等下一次传感器回调
        applyLevelLineVisibility()
        binding.filterFrame.animate().cancel()
        binding.filterFrame.animate().alpha(0f).setDuration(140).withEndAction {
            if (!filterFrameShown) binding.filterFrame.visibility = View.GONE
        }.start()
        // 退出选择态：上色从 100% 回到用户自己设的强度
        applyPreviewEffect()
    }

    // ---------- 调色板（滤镜态专属）----------

    /**
     * 滤镜态下半区的位置，照 OPPO 那张调色盘：
     *
     * - 快门挪进画幅里，压在画面下沿往上 16dp 的位置（不再是画面外面那颗）；
     * - 画面外那条黑区整条让给调色板：色板 + 强度条 + 两头两颗圆钮，竖直居中摆；
     * - 正常态把快门放回原位（底边 36dp），面板本来就 GONE。
     *
     * 每帧都按 [previewBox] 和屏幕重算，转屏、换系统栏、换画幅都不用手工同步。
     */
    private fun layoutFilterDeck() {
        val rootH = binding.root.height
        val box = previewBox
        // 画幅下沿到屏幕底边的那条黑区有多高：滤镜态整块调色板就摆在这条里
        val bandPx = if (box != null && box[3] > 0 && rootH > 0) {
            (rootH - (box[1] + box[3])).coerceAtLeast(0)
        } else {
            dp(PHOTO_BOTTOM_DP - bars.bottom)
        }

        val shutterLp = binding.shutter.layoutParams as FrameLayout.LayoutParams
        val wantShutterBottom = if (filterFrameShown) {
            // 快门贴在画面里：下沿离画幅下沿 16dp，整颗压在画面最下面那截上
            (bandPx + dp(16)).coerceAtLeast(bars.bottom + dp(16))
        } else {
            bars.bottom + dp(36)
        }
        if (shutterLp.bottomMargin != wantShutterBottom ||
            shutterLp.gravity != (Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        ) {
            shutterLp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            shutterLp.leftMargin = 0
            shutterLp.rightMargin = 0
            shutterLp.topMargin = 0
            shutterLp.bottomMargin = wantShutterBottom
            binding.shutter.layoutParams = shutterLp
        }

        // 调色面板：挂在画幅下沿下面 22dp（OPPO 那张图量出来 1836-1769=67px @3x），
        // 不再在黑区里竖直居中——居中会让色板往下掉 160px 左右，和参考图对不上。
        // 柔光档位条展开时占同一块地方，所以两条共用同一个顶边。
        val panelTop = if (filterFrameShown) {
            ((box?.let { it[1] + it[3] } ?: (rootH - dp(PHOTO_BOTTOM_DP - bars.bottom))) + dp(22))
                .coerceAtLeast(bars.top + dp(70))
        } else {
            bars.top + dp(70)
        }
        run {
            val lp = binding.palettePanel.layoutParams as FrameLayout.LayoutParams
            val wantTop = panelTop
            if (lp.topMargin != wantTop || lp.gravity != (Gravity.TOP or Gravity.CENTER_HORIZONTAL)) {
                lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                lp.leftMargin = 0
                lp.rightMargin = 0
                lp.bottomMargin = 0
                lp.topMargin = wantTop
                binding.palettePanel.layoutParams = lp
            }
        }
        run {
            val lp = binding.softSheet.layoutParams as FrameLayout.LayoutParams
            val wantTop = panelTop
            if (lp.topMargin != wantTop || lp.gravity != (Gravity.TOP or Gravity.CENTER_HORIZONTAL)) {
                lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                lp.leftMargin = 0
                lp.rightMargin = 0
                lp.bottomMargin = 0
                lp.topMargin = wantTop
                binding.softSheet.layoutParams = lp
            }
        }

        // 顶部读数跟着顶栏那条基线放（顶栏那排 chip 在这一态是收起来的）
        // 贴到 6dp 而不是 14dp：往下是取景框，框顶按「读数条底 + 12dp」算（见 layoutPreviewBox），
        // 读数往上让一点，框就不用为了留缝往下挤掉调色板的地。
        run {
            val lp = binding.filterParams.layoutParams as FrameLayout.LayoutParams
            val wantTop = bars.top + dp(6)
            if (lp.topMargin != wantTop || lp.gravity != (Gravity.TOP or Gravity.CENTER_HORIZONTAL)) {
                lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                lp.leftMargin = 0
                lp.rightMargin = 0
                lp.bottomMargin = 0
                lp.topMargin = wantTop
                binding.filterParams.layoutParams = lp
            }
        }
    }

    /**
     * 调色板：一块二维色板，不是两条滑条。
     * 左右是色彩（饱和度），上下是影调（明暗对比），中心那颗点 = 不动。
     * 拖动时实时改预览（按 ~30fps 节流，每次都重编一遍 AGSL），松手补最后一帧。
     */
    private fun setupPalette() {
        binding.tonePad.onChanged = { x, y ->
            prefs.satOffset = (x * 100f).roundToInt()
            prefs.toneOffset = (y * 100f).roundToInt()
            updateFilterReadout()
            val now = SystemClock.uptimeMillis()
            if (now - lastPaletteApply >= 33) {
                lastPaletteApply = now
                applyPreviewEffect()
            }
        }
        binding.tonePad.onSettled = {
            lastPaletteApply = SystemClock.uptimeMillis()
            updateFilterReadout()
            applyPreviewEffect()
            Haptics.tick(binding.palettePanel)
        }
        // 柔光：点开下面那条独立的档位条（OPPO 是把整块调色板换成那一条），不再循环加档
        binding.paletteSoft.setOnClickListener {
            Haptics.click(binding.paletteSoft)
            setSoftSheetOpen(true)
        }
        // 档位条：橙线跟着手走、白字跟着橙线走，画面实时跟着变（同样按 ~30fps 节流）
        binding.softSheet.onChanged = { v ->
            prefs.softGlow = v
            updateFilterReadout()
            val now = SystemClock.uptimeMillis()
            if (now - lastPaletteApply >= 33) {
                lastPaletteApply = now
                applyPreviewEffect()
            }
        }
        binding.softSheet.onSettled = { v ->
            prefs.softGlow = v
            lastPaletteApply = SystemClock.uptimeMillis()
            updateFilterReadout()
            applyPreviewEffect()
            Haptics.tick(binding.softSheet)
        }
        binding.paletteReset.setOnClickListener {
            Haptics.click(binding.paletteReset)
            prefs.toneOffset = 0
            prefs.satOffset = 0
            prefs.softGlow = 0
            binding.softSheet.value = 0
            syncPad()
            syncSoftGlowLabel()
            updateFilterReadout()
            applyPreviewEffect()
        }
    }

    /**
     * 柔光那条档位条：展开时把调色板整块换掉（位置、宽度都占同一块黑区），
     * 收起时换回调色板。OPPO 那张截图里没有关闭按钮，所以关闭靠点画面或返回。
     */
    private fun setSoftSheetOpen(open: Boolean) {
        softSheetOpen = open
        if (open) binding.softSheet.value = prefs.softGlow
        binding.softSheet.visibility = if (open) View.VISIBLE else View.GONE
        binding.palettePanel.visibility = if (open) View.GONE else View.VISIBLE
        layoutFilterDeck()
    }

    /** 滤镜态里面板始终铺着；退出这一态就连同整块收掉。 */
    private fun setPaletteOpen(open: Boolean) {
        if (open) {
            syncPad()
            syncSoftGlowLabel()
        } else {
            softSheetOpen = false
            binding.softSheet.visibility = View.GONE
        }
        binding.palettePanel.visibility = if (open) View.VISIBLE else View.GONE
    }

    /** 把存下来的偏移回填到色板上：右 = 加饱和，上 = 提影调。 */
    private fun syncPad() {
        binding.tonePad.setValue(prefs.satOffset / 100f, prefs.toneOffset / 100f)
    }

    /** 柔光那颗圆钮底下就是一句「柔光」，档位只出现在顶上那条读数里（和 OPPO 一致）。 */
    private fun syncSoftGlowLabel() {
        binding.paletteSoftLabel.text = getString(R.string.camera_palette_soft)
    }

    /**
     * 色板的板身配色跟着当前滤镜走：暖调滤镜的板是暖的、冷调的是冷的、
     * 低饱和的滤镜接近灰。三个源参数直接取滤镜自己的暖度/色调/饱和度，
     * 所以换档时整块板子的颜色会跟着换。
     */
    private fun syncPadStyle() {
        binding.tonePad.setStyle(preset.warmth, preset.tint, preset.saturation)
    }

    /**
     * 顶部读数：影调 / 饱和度 / 柔光，照 OPPO 那条胶囊排——它这一态就没有强度。
     *
     * OPPO 那条的排版是「标签灰、数值白、三组之间留一大段空」，正数不带 + 号；
     * 所以这里用 Spannable 分段上色，而不是一整条同色文本挤在一起。
     */
    private fun updateFilterReadout() {
        val labelColor = ContextCompat.getColor(this, R.color.text_secondary)
        val valueColor = ContextCompat.getColor(this, R.color.text_primary)
        val levels = resources.getStringArray(R.array.camera_soft_glow_levels)
        val builder = SpannableStringBuilder()
        fun seg(text: String, color: Int) {
            val start = builder.length
            builder.append(text)
            builder.setSpan(
                ForegroundColorSpan(color), start, builder.length,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        seg(getString(R.string.camera_readout_tone), labelColor)
        seg(" ", labelColor)
        seg(String.format(Locale.US, "%d", prefs.toneOffset), valueColor)
        seg("　　", labelColor)
        seg(getString(R.string.camera_readout_sat), labelColor)
        seg(" ", labelColor)
        seg(String.format(Locale.US, "%d", prefs.satOffset), valueColor)
        seg("　　", labelColor)
        seg(getString(R.string.camera_palette_soft), labelColor)
        seg(" ", labelColor)
        seg(levels[ColorPipeline.softGlowLevel(prefs.softGlow)], valueColor)
        binding.filterParams.text = builder
    }

    /** 框就是画面本身：滤镜态里 [previewBox] 已经缩成那块圆角框了，不再往里收边。 */
    private fun layoutFilterFrame() {
        val box = previewBox ?: return
        if (box[2] <= 0 || box[3] <= 0) return
        val inset = 0

        val borderLp = binding.filterFrameBorder.layoutParams as FrameLayout.LayoutParams
        borderLp.gravity = Gravity.TOP or Gravity.START
        borderLp.leftMargin = box[0] + inset
        borderLp.topMargin = box[1] + inset
        borderLp.width = (box[2] - inset * 2).coerceAtLeast(0)
        borderLp.height = (box[3] - inset * 2).coerceAtLeast(0)
        binding.filterFrameBorder.layoutParams = borderLp

        // 框外压黑：挖的洞和上面那颗边框是同一个矩形、同一个 18dp 圆角，
        // 所以看上去就是画面缩小成了框里那一块，四周只剩纯黑。
        binding.filterFrameMask.setHole(
            (box[0] + inset).toFloat(),
            (box[1] + inset).toFloat(),
            (box[0] + box[2] - inset).toFloat(),
            (box[1] + box[3] - inset).toFloat(),
            dp(18).toFloat()
        )

        // 名字胶囊压在快门正上方，不能贴框底。
        //
        // 滤镜态里快门是钻进画幅的（框底往上 16dp、78dp 高），贴着框底摆的话
        // 胶囊正好落在快门和它那圈辉光底下，层级上又被快门盖住——切滤镜时就看不到名字了。
        // OPPO 那边名字也在快门上方，中间还隔着一排页面点；我们没有页面点，就直接退 12dp。
        val name = binding.filterNameBox
        name.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val nameW = name.measuredWidth
        val nameH = name.measuredHeight
        val cx = box[0] + box[2] / 2
        val shutterTop = box[1] + box[3] - inset - dp(16) - dp(78)
        val nameBottom = shutterTop - dp(12)
        val cy = nameBottom - nameH / 2
        val nameLp = name.layoutParams as FrameLayout.LayoutParams
        nameLp.gravity = Gravity.TOP or Gravity.START
        nameLp.leftMargin = cx - nameW / 2
        nameLp.topMargin = cy - nameH / 2
        name.layoutParams = nameLp
    }

    private fun updateFilterFrameName(animated: Boolean = true) {
        val label = preset.label
        binding.filterName.text = label
        // 名字长短会变，胶囊宽度跟着变，居中得重算一次
        if (filterFrameShown) layoutFilterFrame()
        if (!animated) {
            binding.filterName.alpha = 1f
            return
        }
        // 换名字时给一次轻推：从左上来一小段、淡进来，滑动的手感才有回应
        binding.filterName.animate().cancel()
        binding.filterName.alpha = 0f
        binding.filterName.translationY = dp(6).toFloat()
        binding.filterName.animate().alpha(1f).translationY(0f).setDuration(140).start()
    }

    /** 左右滑一格：[direction] 1 = 下一个，-1 = 上一个，到头绕回另一端。 */
    private fun stepFilterBy(direction: Int) {
        val list = filterSwipeList.ifEmpty {
            FoodPreset.ordered(prefs.favoritePresets(), prefs.recentPresets())
        }
        if (list.isEmpty()) return
        val current = list.indexOfFirst { it.id == preset.id }.takeIf { it >= 0 } ?: 0
        val next = ((current + direction) % list.size + list.size) % list.size
        Haptics.tick(binding.filterFrame)
        selectPreset(list[next], keepOpen = true)
    }

    // ---------- 设置菜单（画幅 / 定时 / HDR）----------

    /**
     * 菜单里的三枚按钮。
     *
     * 学系统相机那套：一枚按钮就是一个「模式开关」——点一下换下一档，底下小字告诉你现在是哪一档，
     * 不再是「三个选项排一排选一个」。这样顶栏那颗入口只负责开门，菜单里也是三个动作，
     * 而不是八个静态选项，横屏竖屏都只有一行。
     *
     * 点完菜单不关：换档立刻能看到小字变化和取景框收缩，要连按两下换到 10 秒也不用重开。
     */
    private var tileAspect: MenuTile? = null
    private var tileTimer: MenuTile? = null
    private var tileHdr: MenuTile? = null
    private var tileLevel: MenuTile? = null

    /** 一枚菜单按钮：一个圆盘 + 底下一行小字，圆盘里可能是图标也可能是字（HDR）。 */
    private class MenuTile(
        val root: LinearLayout,
        val circle: FrameLayout,
        val icon: ImageView,
        val glyph: TextView,
        val caption: TextView
    )

    private fun showCaptureMenu() {
        Haptics.click(binding.aspectEntry)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val tiles = listOf(
            buildMenuTile(R.string.setting_aspect) { cycleAspect() },
            buildMenuTile(R.string.setting_timer) { cycleTimer() },
            buildMenuTile(R.string.setting_hdr) { cycleHdr() },
            buildMenuTile(R.string.setting_level) { toggleLevelLine() }
        )
        tileAspect = tiles[0]
        tileTimer = tiles[1]
        tileHdr = tiles[2]
        tileLevel = tiles[3]
        for ((index, tile) in tiles.withIndex()) {
            row.addView(
                tile.root,
                LinearLayout.LayoutParams(dp(MENU_TILE_W_DP), LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { if (index > 0) marginStart = dp(4) }
            )
        }
        card.addView(row)

        renderCaptureMenu()

        // 四枚 76dp + 三处 4dp 间隔 + 左右各 12dp，宽度必须给够，不然最右边那枚会被裁一半
        showMenu(binding.aspectEntry, card, dp(MENU_CARD_W_DP))
    }

    /** 造一枚圆盘按钮：外壳、圆盘、图标、替代图标的字、底下的说明小字，全部先建好，状态由 render 刷。 */
    private fun buildMenuTile(@StringRes labelRes: Int, onClick: () -> Unit): MenuTile {
        val circle = FrameLayout(this).apply {
            background = ContextCompat.getDrawable(this@CameraActivity, R.drawable.bg_menu_tile)
        }
        val icon = ImageView(this)
        circle.addView(icon, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        val glyph = TextView(this).apply {
            textSize = 12f
            letterSpacing = 0.02f
            visibility = View.GONE
        }
        circle.addView(
            glyph,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )
        val caption = TextView(this).apply {
            textSize = 11f
            gravity = Gravity.CENTER
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(circle, LinearLayout.LayoutParams(dp(52), dp(52)))
            addView(
                caption,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(7) }
            )
            contentDescription = getString(labelRes)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                Haptics.tick(this)
                onClick()
            }
            Press.attach(this, 0.92f)
        }
        return MenuTile(root, circle, icon, glyph, caption)
    }

    /** 把三枚按钮按当前状态刷一遍：黄盘＝这一档正在起作用，灰字＝没开。 */
    private fun renderCaptureMenu() {
        tileAspect?.let { tile ->
            renderMenuTile(
                tile,
                on = false,
                iconRes = when (aspect) {
                    CaptureAspect.FOUR_THREE -> R.drawable.ic_ratio_43
                    CaptureAspect.SIXTEEN_NINE -> R.drawable.ic_ratio_169
                    CaptureAspect.SCREEN -> R.drawable.ic_ratio_full
                    CaptureAspect.SQUARE -> R.drawable.ic_ratio_11
                    CaptureAspect.FOUR_FIVE -> R.drawable.ic_ratio_45
                },
                glyphText = null,
                caption = getString(aspect.labelRes),
                enabled = true
            )
        }
        tileTimer?.let { tile ->
            renderMenuTile(
                tile,
                on = timerSeconds > 0,
                iconRes = R.drawable.ic_timer,
                glyphText = null,
                caption = getString(
                    when (timerSeconds) {
                        3 -> R.string.camera_timer_row_3
                        10 -> R.string.camera_timer_row_10
                        else -> R.string.camera_timer_row_off
                    }
                ),
                enabled = true
            )
        }
        tileHdr?.let { tile ->
            renderMenuTile(
                tile,
                on = hdrEnabled,
                iconRes = 0,
                glyphText = "HDR",
                caption = getString(R.string.setting_hdr),
                // 机器没开放 HDR 扩展：按钮留着（用户找得到），但压暗、点了只提示不支持
                enabled = hdrAvailable
            )
        }
        tileLevel?.let { tile ->
            renderMenuTile(
                tile,
                on = prefs.levelLine,
                iconRes = R.drawable.ic_level,
                glyphText = null,
                caption = getString(
                    if (prefs.levelLine) R.string.camera_switch_on else R.string.camera_switch_off
                ),
                enabled = true
            )
        }
    }

    private fun renderMenuTile(
        tile: MenuTile,
        on: Boolean,
        iconRes: Int,
        glyphText: String?,
        caption: String,
        enabled: Boolean
    ) {
        tile.circle.setBackgroundResource(if (on) R.drawable.bg_menu_tile_on else R.drawable.bg_menu_tile)
        // 黄底上的图案要是黑的，白字压在黄上会糊成一片
        val fg = ContextCompat.getColor(this, if (on) R.color.surface else R.color.text_primary)
        if (iconRes != 0) {
            tile.icon.visibility = View.VISIBLE
            tile.glyph.visibility = View.GONE
            tile.icon.setImageResource(iconRes)
            tile.icon.imageTintList = android.content.res.ColorStateList.valueOf(fg)
        } else {
            tile.icon.visibility = View.GONE
            tile.glyph.visibility = View.VISIBLE
            tile.glyph.text = glyphText
            tile.glyph.setTextColor(fg)
        }
        tile.caption.text = caption
        tile.caption.setTextColor(
            ContextCompat.getColor(
                this,
                when {
                    !enabled -> R.color.text_tertiary
                    on -> R.color.brand
                    else -> R.color.text_secondary
                }
            )
        )
        tile.root.alpha = if (enabled) 1f else 0.45f
    }

    /** 画幅：4:3 → 16:9 → 全屏 → 1:1 → 4:5 → 4:3，点一下换一档。 */
    private fun cycleAspect() {
        aspect = when (aspect) {
            CaptureAspect.FOUR_THREE -> CaptureAspect.SIXTEEN_NINE
            CaptureAspect.SIXTEEN_NINE -> CaptureAspect.SCREEN
            CaptureAspect.SCREEN -> CaptureAspect.SQUARE
            CaptureAspect.SQUARE -> CaptureAspect.FOUR_FIVE
            CaptureAspect.FOUR_FIVE -> CaptureAspect.FOUR_THREE
        }
        prefs.aspectId = aspect.id
        applyAspect()
        renderCaptureMenu()
    }

    /**
     * 水平线：开 ↔ 关。
     *
     * 关掉只是不画，传感器照旧在读（俯角读数、引导图都靠它），
     * 所以这里只管一条 visibility，不碰相机也不碰 listener。
     */
    private fun toggleLevelLine() {
        val next = !prefs.levelLine
        prefs.levelLine = next
        applyLevelLineVisibility()
        renderCaptureMenu()
    }

    /** 按「开关 + 当前姿态 + 是否在滤镜态」三件事，决定那条线此刻该不该出现。 */
    private fun applyLevelLineVisibility() {
        val visible = prefs.levelLine && !filterFrameShown && currentTilt <= 70.0
        binding.levelLine.visibility = if (visible) View.VISIBLE else View.GONE
    }

    /**
     * HDR：开 ↔ 关。
     *
     * 有厂商扩展就走扩展（厂商多帧合成调得最好），没有就退到 Camera2 场景模式；
     * 两条都绑不上才保持原状并报一声，不假装成功了。
     */
    private fun cycleHdr() {
        if (lensFacing == CameraCharacteristics.LENS_FACING_FRONT) {
            toast(getString(R.string.camera_hdr_unavailable))
            return
        }
        if (!hdrAvailable) {
            toast(getString(R.string.camera_hdr_unavailable))
            return
        }
        val next = !hdrEnabled
        var viaExtension = false
        val ok = if (extensionHdrAvailable) {
            viaExtension = true
            bindForHdr(next)
        } else {
            bindSceneHdr(next)
        }
        if (!ok) {
            // 扩展失败而场景模式可用：再试一条，别直接报错
            if (viaExtension && hdrSceneAvailable && bindSceneHdr(next)) {
                hdrEnabled = next
                prefs.hdrEnabled = next
                hdrViaExtension = false
                updateEntryState()
                renderCaptureMenu()
                return
            }
            toast(getString(R.string.camera_hdr_failed))
            return
        }
        hdrEnabled = next
        prefs.hdrEnabled = next
        hdrViaExtension = next && viaExtension
        updateEntryState()
        renderCaptureMenu()
    }

    // ---------- 构图 ----------

    /** 关 → 俯拍 → 斜拍 → 特写 → 关，点一下换一档。 */
    private fun cycleCompose() {
        Haptics.click(binding.composeButton)
        composeMode = composeMode.next()
        binding.composeOverlay.mode = composeMode
        applyGridVisibility()
        binding.composeButton.setText(composeMode.labelRes)
        // 和滤镜选项同一套卡片样式：开着是实心品牌色，关着是描边
        val on = composeMode != CompositionOverlay.Mode.NONE
        binding.composeButton.isSelected = on
        binding.composeButton.setTextColor(
            ContextCompat.getColor(
                this,
                if (on) R.color.brand else R.color.text_primary
            )
        )
        updateLevelBadge()
    }

    // ---------- 拍照比例 ----------

    /** 把当前比例同步给取景框和暗角层。这两层原来都写死 4:3，不跟着变的话换了比例看不出来。 */
    private fun applyAspect() {
        val shortOverLong = WindowSize.shortOverLong(this, aspect)

        binding.composeOverlay.aspect = shortOverLong
        binding.gridOverlay.aspect = shortOverLong
        binding.gridOverlay.linesEnabled = prefs.gridLines || composeMode != CompositionOverlay.Mode.NONE
        binding.vignetteOverlay.aspect = shortOverLong
        applyLevelLineVisibility()
        binding.aspectEntry.contentDescription = getString(
            R.string.camera_aspect_entry
        ) + " · " + getString(aspect.labelRes)
        // 窗口大小跟着比例变，量过尺寸之后要重新摆一次
        layoutPreviewBox()
    }

    /**
     * 取景窗口：预览、暗角、构图框三层共用一个矩形，只占成片那一块。
     *
     * 竖直方向这么排：顶栏（状态栏 + 胶囊行）→ 画面 → 提示条 → 机身面操作区。
     * 也就是说画面下沿对齐提示条下沿，那句「暗着拍，回头拉一把」正好压在画面最底下，
     * 面板（[bg_deck]，面 + 上沿发丝线）从它下面才开始。三层用同一个矩形，所以框永远
     * 贴着真实成片边界。
     *
     * 16:9、全屏画面更高，塞不进「顶栏下沿 ~ 提示条下沿」这段，就退回上下居中、不出面板。
     */
    private fun layoutPreviewBox() {
        val w = binding.root.width
        val h = binding.root.height
        if (w <= 0 || h <= 0) return

        // 取景画面三态，都是照着 OPPO 实机截图量的：
        //
        // - 滤镜态：画面缩进一块圆角框（996×1513 @3x = 332×504dp，左右各 14dp、顶边 85dp），
        //   框外压黑，黑区整条让给调色板。
        // - 全屏比例：就是字面意思，铺满整块画布，不做比例换算、不留 deck。
        //   以前这里也走 fit(短边/长边)，比例来自 WindowSize：竖屏时窗口正好等于屏幕，
        //   算出来刚好铺满；横过来以后窗口实际可用的那块和「屏幕短边/长边」差一点点，
        //   fit 就把画面缩进去、居中留了两条缝（实机截图量到左右各 27px、顶边 120px）。
        //   全屏比例本来就等于「这块画布的比例」，没有可裁的东西，直接给满矩形最稳。
        // - 4:3 / 16:9：按比例算框，画面不再是满屏，上下（或左右）留黑。
        //   vc85 一度改成「常态满屏、比例只管成片裁切」，结果点比例按钮取景框毫无反应，
        //   vc94 恢复成按比例算——这才是相机该有的样子。
        val box = if (filterFrameShown) {
            val side = dp(14)
            val frameW = (w - side * 2).coerceAtLeast(dp(120))
            // 框顶不许贴到顶栏读数（影调/饱和度/柔光）的脚边：
            // 读数条是贴顶栏下沿放的一条 30dp 胶囊，框顶至少要在它下面空出 12dp，
            // 否则窄状态栏的机型上两者会黏在一起（实机：胶囊底 235px、框顶 234px）。
            val readout = binding.filterParams
            readout.measure(
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val frameTop: Int = maxOf(
                dp(85),
                bars.top + dp(6) + readout.measuredHeight + dp(12)
            )
            val frameH = (frameW * 1513f / 996f).roundToInt()
                .coerceAtMost((h - frameTop - dp(60)).coerceAtLeast(dp(120)))
            intArrayOf(side, frameTop, frameW, frameH, (h - frameTop - frameH).coerceAtLeast(0))
        } else if (aspect == CaptureAspect.SCREEN) {
            intArrayOf(0, 0, w, h, 0)
        } else {
            val shortOverLong = WindowSize.shortOverLong(this, aspect)
            val fitted = PhotoRect.fit(w.toFloat(), h.toFloat(), shortOverLong)
            val photoH = fitted[3] - fitted[1]

            // 画面下沿离屏幕底边的距离，直接是一个常数，不再去量提示语和焦段行。
            //
            // 这个 199dp 就是竖屏那版的实测结果：提示语胶囊底边在 206dp、焦段行顶边在
            // 162+30=192dp，两者中点向下取整到这里，画面下沿正好卡在两条线中间。
            //
            // 为什么要改成常数：横屏时窗口不转、提示语变成侧躺的长条，它的 top+height
            // 几乎等于整屏高，拿它算出来的"下方留白"是个不可能满足的值，代码会退回居中兜底，
            // 于是同一个取景框在横屏就跳到屏幕正中（468..1908），和竖屏（339..1779）对不上。
            // 用常数以后，画布尺寸在两个朝向下本来就是同一个，取景框位置也就完全一致：
            // 竖屏什么样，横过来就是那张图整体转 90° 的样子。
            val pictureBottom = (h - dp(PHOTO_BOTTOM_DP)).coerceAtMost(h).toFloat()

            // 画面在「顶栏下沿 ~ 画面下沿」这一段里垂直居中：上边留白 = 下边留白。
            //
            // 以前是画面直接坐到底（下沿钉死在 h - PHOTO_BOTTOM_DP）：4:3 时上方只剩一条
            // 一百多像素的窄缝，看着还正常；换成 1:1 这种方图，屏幕顶上一下空出五百多像素，
            // 整块画面压在下面，构图时眼睛一直被往下拽。
            // 居中之后每个比例的画面都落在视觉中间；轮盘依旧按 box[4]（画面底）跟下来，
            // 相对关系还是「画面底下方 51dp」。
            //
            // 放不下（16:9、全屏这种长条）时照旧退回整屏居中兜底。
            val topLimit = (bars.top + dp(TOP_BAR_DP)).toFloat()
            val deck = if (pictureBottom - topLimit >= photoH) {
                h - (topLimit + pictureBottom) / 2f - photoH / 2f
            } else {
                (h - photoH) / 2f
            }
            val r = PhotoRect.anchor(w.toFloat(), h.toFloat(), shortOverLong, deck)
            val deckHeight = h - r[3].roundToInt()

            intArrayOf(
                r[0].roundToInt(),
                r[1].roundToInt(),
                (r[2] - r[0]).roundToInt(),
                (r[3] - r[1]).roundToInt(),
                if (deckHeight >= dp(DECK_MIN_DP)) deckHeight else 0
            )
        }
        if (box[2] <= 0 || box[3] <= 0) return

        // 焦段轮盘：圆心按参考图压到画幅底下方 51dp，画幅里露出 141dp 高的弧。
        // 位置直接取 box[4]（画幅底距根布局底的距离），不自己再算一遍——
        // 画幅怎么变（换比例、转屏、系统栏高度变），轮盘都跟着画幅底走，相对关系恒为 51dp。
        run {
            val lp = binding.zoomWheel.layoutParams as FrameLayout.LayoutParams
            val cutPx = dp(WHEEL_BELOW_FRAME_DP)
            val wantBottom = (box[4] - cutPx).coerceAtLeast(0)
            if (lp.gravity != (Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL) ||
                lp.leftMargin != 0 || lp.rightMargin != 0 ||
                lp.bottomMargin != wantBottom
            ) {
                lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                lp.leftMargin = 0
                lp.rightMargin = 0
                lp.topMargin = 0
                lp.bottomMargin = wantBottom
                binding.zoomWheel.layoutParams = lp
            }
            binding.zoomWheel.clipBottomPx = cutPx.toFloat()
        }

        // 下半区的落点（滤镜态：快门贴框、调色板在快门下面）每帧跟着重算一遍：
        // 换比例、转横屏、系统栏变了，快门的位移量都要按新的 bars 重算
        layoutFilterDeck()

        // 俯角读数：左下角（原来闪光灯那个角落），离屏幕左边 12dp、离画面下沿 12dp。
        // 换比例（画面下沿会变）或转横屏时它都不动：底边用的是常数 PHOTO_BOTTOM_DP + 12，
        // 右下角那颗滤镜胶囊跟它按同一条中线摆，两颗看起来就是一组仪表。
        run {
            val badgeLp = binding.levelBadge.layoutParams as FrameLayout.LayoutParams
            val wantLeft = dp(12)
            val wantBottom = dp(PHOTO_BOTTOM_DP) + dp(12)
            if (badgeLp.gravity != (Gravity.BOTTOM or Gravity.START) ||
                badgeLp.leftMargin != wantLeft ||
                badgeLp.bottomMargin != wantBottom ||
                badgeLp.rightMargin != 0 || badgeLp.topMargin != 0
            ) {
                badgeLp.gravity = Gravity.BOTTOM or Gravity.START
                badgeLp.leftMargin = wantLeft
                badgeLp.topMargin = 0
                badgeLp.rightMargin = 0
                badgeLp.bottomMargin = wantBottom
                binding.levelBadge.layoutParams = badgeLp
            }
        }

        // 滤镜入口：右下角，和左下角的俯角读数同尺寸（都是 28dp 高的胶囊）、共用一条中线。
        // 闪光灯已经搬到左上角那排 chip 里，不在这里摆了。
        run {
            val lp = binding.filterEntry.layoutParams as FrameLayout.LayoutParams
            val wantRight = dp(12)
            val wantBottom = dp(PHOTO_BOTTOM_DP) + dp(12)
            if (lp.gravity != (Gravity.BOTTOM or Gravity.END) ||
                lp.width != ViewGroup.LayoutParams.WRAP_CONTENT ||
                lp.height != dp(28) ||
                lp.rightMargin != wantRight || lp.bottomMargin != wantBottom
            ) {
                lp.gravity = Gravity.BOTTOM or Gravity.END
                lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
                lp.height = dp(28)
                lp.leftMargin = 0
                lp.topMargin = 0
                lp.rightMargin = wantRight
                lp.bottomMargin = wantBottom
                binding.filterEntry.layoutParams = lp
            }
        }

        // 连拍读数：贴在取景框上沿正中（框内、离顶 12dp）。框换比例会变高变矮，
        // 所以每帧都按 box[1] 重新钉；横屏画布不转，它跟着框整体转 90°，位置仍是那个点。
        run {
            val lp = binding.burstBadge.layoutParams as FrameLayout.LayoutParams
            val wantTop = box[1] + dp(12)
            if (lp.gravity != (Gravity.TOP or Gravity.CENTER_HORIZONTAL) ||
                lp.topMargin != wantTop || lp.bottomMargin != 0 ||
                lp.leftMargin != 0 || lp.rightMargin != 0
            ) {
                lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                lp.topMargin = wantTop
                lp.bottomMargin = 0
                lp.leftMargin = 0
                lp.rightMargin = 0
                binding.burstBadge.layoutParams = lp
            }
        }

        // 闪光灯已经搬到左上角顶栏那排 chip 里（和比例、构图同一行），
        // 由那一排自己的布局和 setUiRotation 负责，这里不再钉位置。


        // 前后摄切换：右下角（快门右侧、底部控件区里，和快门同一条水平中线）。
        // 和闪光灯/角度读数一样是固定屏幕坐标，横屏只整体旋转 90°、圆心不动，
        // 所以手机横过来时它在屏幕物理位置上还是同一个点。
        run {
            val size = dp(48)
            val pad = ((size - dp(24)) / 2).coerceAtLeast(0)
            if (binding.switchButton.paddingLeft != pad) {
                binding.switchButton.setPadding(pad, pad, pad, pad)
            }
            val lp = binding.switchButton.layoutParams as FrameLayout.LayoutParams
            // 位置跟朝向无关：永远在快门右侧那段间距的中点，横屏 270° 也不镜像
            //（位置一律不动；镜子一开就是「动了」）。
            val screenW = resources.displayMetrics.widthPixels
            val wantGravity = Gravity.BOTTOM or Gravity.END
            val shutterRight = screenW / 2 + dp(39)
            val centerX = (shutterRight + screenW) / 2f
            val wantMargin = (screenW - centerX - size / 2f).toInt()
            // 快门 78dp、底边距 36dp：圆心在离底 36+39=75dp，按钮按同一圆心摆
            val wantBottom = bars.bottom + dp(36) + (dp(78) - size) / 2
            if (lp.gravity != wantGravity ||
                lp.width != size || lp.height != size ||
                lp.leftMargin != 0 ||
                lp.rightMargin != wantMargin ||
                lp.bottomMargin != wantBottom
            ) {
                lp.gravity = wantGravity
                lp.width = size
                lp.height = size
                lp.leftMargin = 0
                lp.rightMargin = wantMargin
                lp.topMargin = 0
                lp.bottomMargin = wantBottom
                binding.switchButton.layoutParams = lp
            }
        }

        // 横屏：提示语是侧躺的长条，要压在「取景框底边（物理上的底部）的正中央」。
        // 画布不转，所以物理底部 = 画布的某一条竖边：正着转是左边，反着转（270°）是右边。
        // View 是绕自身中心转 90° 的，长轴在画布上会竖起来，所以摆的是它的中心点。
        if (glyphRotation != 0f) {
            val hintW = dp(200)   // 长轴
            val hintH = dp(30)    // 厚度
            val lp = binding.hint.layoutParams as FrameLayout.LayoutParams
            val flipped = glyphRotation == 270f
            val centerX = if (flipped) {
                box[0] + box[2] - hintH / 2 - dp(12)
            } else {
                box[0] + hintH / 2 + dp(12)
            }
            val centerY = box[1] + box[3] / 2
            val wantLeft = centerX - hintW / 2
            val wantTop = centerY - hintH / 2
            if (lp.gravity != (Gravity.TOP or Gravity.START) || lp.width != hintW ||
                lp.height != hintH || lp.leftMargin != wantLeft || lp.topMargin != wantTop
            ) {
                lp.gravity = Gravity.TOP or Gravity.START
                lp.width = hintW
                lp.height = hintH
                lp.leftMargin = wantLeft
                lp.topMargin = wantTop
                lp.rightMargin = 0
                lp.bottomMargin = 0
                binding.hint.layoutParams = lp
            }
        }

        if (previewBox?.contentEquals(box) == true) return
        previewBox = box

        for (view in listOf(
            binding.cameraPreview,
            binding.vignetteOverlay,
            binding.gridOverlay,
            binding.composeOverlay,
            // 水平线跟画面同一块矩形：这样它的正中就是成片中心，换画幅/换位置都不用再算
            binding.levelLine
        )) {
            val lp = view.layoutParams as FrameLayout.LayoutParams
            lp.gravity = Gravity.TOP or Gravity.START
            lp.leftMargin = box[0]
            lp.topMargin = box[1]
            lp.width = box[2]
            lp.height = box[3]
            view.layoutParams = lp
        }

        val deckLp = binding.deck.layoutParams as FrameLayout.LayoutParams
        deckLp.gravity = Gravity.BOTTOM
        deckLp.height = box[4]
        binding.deck.layoutParams = deckLp
        binding.deck.visibility = if (box[4] > 0) View.VISIBLE else View.GONE

        // 转屏、进出滤镜态之后，框贴上去、下半区（快门/面板）也跟着重算
        layoutFilterDeck()
        if (filterFrameShown) layoutFilterFrame()
    }

    private fun pickAspect(picked: CaptureAspect) {
        dismissMenu()
        if (picked == aspect) return
        aspect = picked
        prefs.aspectId = picked.id
        applyAspect()
    }

    // ---------- 闪光灯 ----------

    /** 左下角那枚闪电圆圈点开：关闭 / 自动 / 常亮，选中的那行变黄。 */
    private fun showFlashMenu() {
        Haptics.click(binding.flashButton)

        val menu = layoutInflater.inflate(R.layout.view_flash_menu, null)
        val rows = listOf(
            0 to menu.findViewById<RotatingLabel>(R.id.flashRowOff),
            1 to menu.findViewById<RotatingLabel>(R.id.flashRowAuto),
            2 to menu.findViewById<RotatingLabel>(R.id.flashRowOn)
        )
        for ((mode, row) in rows) {
            row.setText(
                when (mode) {
                    1 -> R.string.flash_auto
                    2 -> R.string.flash_on
                    else -> R.string.flash_off
                }
            )
            row.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (mode == flashMode) R.color.brand else R.color.text_primary
                )
            )
            row.setOnClickListener { pickFlash(mode) }
        }

        // 闪光灯已经在左上角那颗 chip 上，菜单改成往下弹
        showMenu(binding.flashButton, menu, dp(160), above = false)
    }

    private fun pickFlash(mode: Int) {
        Haptics.click(binding.flashButton)
        dismissMenu()
        if (mode == flashMode) return
        flashMode = mode
        prefs.flashMode = mode
        applyFlashMode()
    }

    /**
     * 把策略落到相机上，同时把按钮的圈和闪电换成对应状态。
     *
     * 「常亮」= 手电筒真常亮：ImageCapture.FLASH_MODE_ON 只在按快门那一瞬间闪，
     * 取景时灯是灭的，用户会说"用不了"。所以这里额外开 cameraControl.enableTorch，
     * 取景就一直亮着，按快门也会闪。
     * 「自动」交给 ImageCapture 判环境亮度，不点灯。
     */
    private fun applyFlashMode() {
        val front = lensFacing == CameraCharacteristics.LENS_FACING_FRONT
        imageCapture?.flashMode = when {
            front -> ImageCapture.FLASH_MODE_OFF
            flashMode == 1 -> ImageCapture.FLASH_MODE_AUTO
            flashMode == 2 -> ImageCapture.FLASH_MODE_ON
            else -> ImageCapture.FLASH_MODE_OFF
        }
        val cam = camera
        if (cam != null && cam.cameraInfo.hasFlashUnit()) {
            cam.cameraControl.enableTorch(flashMode == 2)
        }
        val tint = when (flashMode) {
            1 -> R.color.text_primary
            2 -> R.color.brand
            else -> R.color.text_secondary
        }
        binding.flashButton.imageTintList = ContextCompat.getColorStateList(this, tint)
        binding.flashButton.isSelected = flashMode == 2
        binding.flashButton.contentDescription = getString(
            R.string.camera_flash_state,
            getString(
                when (flashMode) {
                    1 -> R.string.flash_auto
                    2 -> R.string.flash_on
                    else -> R.string.flash_off
                }
            )
        )
    }

    // ---------- 曝光 / 变焦 ----------

    private val exposureListener = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
            if (!fromUser) return
            // 滑杆刻度感：每跨两格震一下（ExposureSeek 的 max 通常也就 10~20 格）
            if (kotlin.math.abs(progress - lastExposureTick) >= 2) {
                lastExposureTick = progress
                Haptics.tick(seekBar)
            }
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
     * 手机现在横着还是竖着。
     *
     * 拍摄页锁了竖屏，窗口不会转，所以 configuration.orientation 永远是竖的，
     * 只能听姿态。两个用处：
     *   1. 四个角落控件的字要不要躺下（跟屏幕反着转）；
     *   2. 成片的 EXIF 方向。窗口锁竖屏以后 ImageCapture 的 targetRotation
     *      不会再自己更新，不手动同步的话横着拍出来是躺倒的。
     *
     * 用 by lazy：OrientationEventListener 的构造里要 getSystemService，
     * 而字段初始化发生在 Activity 的构造阶段（onCreate 之前），那时候
     * Activity.getSystemService() 会抛 IllegalStateException，直接崩在启动。
     */
    private val orientationListener by lazy {
        object : OrientationEventListener(this, SensorManager.SENSOR_DELAY_GAME) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                // 分界线两侧留死区，举在 45° 附近不会来回跳（见 ScreenRotation）
                val rotation = ScreenRotation.rotationFor(orientation, lastRotation)
                if (rotation == lastRotation) return
                lastRotation = rotation
                imageCapture?.let { if (it.targetRotation != rotation) it.targetRotation = rotation }

                // 字跟屏幕反着倒：手机逆时针转 90°（ROTATION_90），字就顺时针躺 90°
                val glyph = when (rotation) {
                    Surface.ROTATION_90 -> 90f
                    Surface.ROTATION_270 -> 270f
                    else -> 0f
                }
                if (glyph == glyphRotation) return
                glyphRotation = glyph
                applyOrientation(glyph)
            }
        }
    }

    /**
     * 俯角读数：手机放平（镜头垂直朝下俯拍）是 0°，立起来平视是 90°。
     * 到手头的建议角度附近就变橙，提醒"这就是那个角度"。
     */
    private val levelListener = object : SensorEventListener {
        private val matrix = FloatArray(9)
        private val upright = FloatArray(9)
        private val orientation = FloatArray(3)

        override fun onSensorChanged(event: SensorEvent) {
            SensorManager.getRotationMatrixFromVector(matrix, event.values)

            // 传感器的坐标系是"手机自己的"：X 永远指向机身右侧、Y 指向机身顶部，
            // 不管人怎么拿。竖着拿时"往下压"正好是绕 X 转，pitch 就是俯角；
            // 横过来以后"往下压"变成绕 Y 转，pitch 几乎不动——读数就废了
            // （实机就是：横屏怎么压都还是竖屏那个角）。
            // 所以先按当前握持方向把坐标系转正，再取 pitch，这样两个朝向读的是同一个角。
            val ok = when (lastRotation) {
                Surface.ROTATION_90 -> SensorManager.remapCoordinateSystem(
                    matrix, SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X, upright
                )
                Surface.ROTATION_180 -> SensorManager.remapCoordinateSystem(
                    matrix, SensorManager.AXIS_MINUS_X, SensorManager.AXIS_MINUS_Y, upright
                )
                Surface.ROTATION_270 -> SensorManager.remapCoordinateSystem(
                    matrix, SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X, upright
                )
                else -> SensorManager.remapCoordinateSystem(
                    matrix, SensorManager.AXIS_X, SensorManager.AXIS_Y, upright
                )
            }
            SensorManager.getOrientation(if (ok) upright else matrix, orientation)

            // getOrientation 的 pitch：屏幕朝上放平时 = 0，立起来（屏幕竖着）时 = -90°。
            // 取负号正好是我们要的读数：手机放平（镜头垂直朝下俯拍）= 0°，立起来平视 = 90°，
            // 和 FoodPreset.shootTilt / levelTarget / CompositionOverlay 的约定一致。
            val reading = (-Math.toDegrees(orientation[1].toDouble())).coerceIn(0.0, 90.0)

            currentTilt = reading
            binding.composeOverlay.tilt = reading
            // 引导图要跟着实时角度转：这一句漏了的话，只有换滤镜时才会重画一次，图就是死的
            binding.guide.tilt = reading

            // 左右歪了多少：绕「人的左右」那根轴转了几度，和俯角互不干扰。
            // 手机快立起来（读数 > 70°）时这个量会陷进万向锁、数值乱跳，
            // 那种姿势本来也不是俯拍食物的场景，干脆整条线收掉。
            // 滤镜选择态也一样收着：那时画面缩进圆角框、外面压黑，线没有参考意义。
            // 菜单里关掉（prefs.levelLine = false）就彻底不画。
            // 传感器每帧都在回调，这里必须让位，否则下一帧就把别人收掉的线又点亮了。
            //
            // 「人的左右」在机身上是哪根轴，得看怎么拿：
            //   竖屏 = 机身 X（短边），横屏 = 机身 Y（长边，横过来以后长边才横在人眼前）。
            // 以前一律按 orientation[2]（绕机身 Y 的 roll）取，横屏时那根轴变成了人的上下，
            // 于是线横在屏幕上、人看着是竖的。这里改成直接在机身坐标系里取「人的右」方向的上分量，
            // 分母统一用屏幕法线的上分量 uz——手机快放平时它不会像 pitch 那样翻掉。
            val ux = matrix[6]
            val uy = matrix[7]
            val uz = matrix[8]
            val rightUp = when (glyphRotation) {
                90f -> -uy   // 横屏 90°：人的右 = 机身 -Y
                270f -> uy   // 横屏 270°：整块镜像过去，人的右 = 机身 +Y
                else -> ux   // 竖屏：人的右 = 机身 +X
            }
            val rollDeg = Math.toDegrees(Math.atan2(-rightUp.toDouble(), uz.toDouble())).toFloat()
            if (!prefs.levelLine || filterFrameShown || reading > 70.0) {
                if (binding.levelLine.visibility != View.GONE) {
                    binding.levelLine.visibility = View.GONE
                }
            } else {
                if (binding.levelLine.visibility != View.VISIBLE) {
                    binding.levelLine.visibility = View.VISIBLE
                }
                binding.levelLine.roll = rollDeg
            }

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
     * 右侧那个角度条。到了建议角度就变品牌黄——
     * 胶囊宽度保持和普通状态一样（只放数字），不再加字，不然横屏转 90° 后会变长顶到底部控件。
     */
    private fun updateLevelBadge() {
        if (lastTilt < 0) return
        // 滤镜选择态里读数先收起来（画面外面压黑了，读着也没用），退出时这里会再亮回来
        if (filterFrameShown) {
            if (binding.levelBadge.visibility != View.GONE) binding.levelBadge.visibility = View.GONE
            return
        }
        val target = levelTarget()
        val hit = target >= 0 && abs(currentTilt - target) <= 5.0

        binding.levelBadge.visibility = View.VISIBLE
        binding.levelBadge.text = getString(R.string.camera_level, lastTilt)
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
                    // 捏合不落在整档上：清掉"点过的档"，让高亮按实际倍率反算
                    requestedStep = 0f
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
                // 必须接住按下事件，否则长按永远不会触发（GestureDetector 靠 down 起计时）
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    focusAt(e.x, e.y)
                    return true
                }

                /** 长按＝锁定对焦和曝光，焦点框常驻，见 lockFocus。 */
                override fun onLongPress(e: MotionEvent) {
                    if (menuOpen) return
                    Haptics.strong(binding.root)
                    lockFocus(e.x, e.y)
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

    /**
     * 焦段轮盘：不是常驻控件。
     *
     * 照 OPPO 的用法：按住 1× / 2× 那排胶囊左右拖，轮盘才浮出来跟着转；
     * 松手轮盘收起、倍率停在手指松开的地方（不吸附档位）。
     * GSMArena 对 Find X2 Pro 的描述就是 "Tap and slide in either direction and you get a
     * zoom wheel that offers 0.1x steps"，国内实测那篇也写「在焦距切换按钮附近向右滑动，
     * 就会呼唤出轮盘」——都是「按住胶囊拖、唤出轮盘」，不是常驻在那儿的半圆。
     *
     * 拖动过程中的目标倍率先攒在 [pendingWheelZoom]，每帧只往相机下一次指令；
     * 松手后等相机把倍率真吃进去再放开 [wheelTouching]，
     * 否则回调里的旧倍率会把轮盘拽回去，看起来像抖一下。
     */
    private fun setupZoomWheel() {
        // 手指一压到盘上就先撤掉「驻留两秒自动收盘」，并记下「手在盘上」。
        // 返回 false 是故意的：让盘自己的 onTouchEvent 照常接着走，只是抢在它前面把计时器掐了。
        binding.zoomWheel.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelWheelDwell()
                    wheelPointerDown = true
                    wheelTouching = true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    cancelWheelDwell()
                    wheelPointerDown = false
                }
            }
            false
        }
        // 手指从胶囊挪到轮盘上也能接着拖（轮盘只在拖动期间可见）
        binding.zoomWheel.onZoomStep = { value, settled ->
            if (settled && zoomTapInProgress) {
                // 点完圆点紧接着来的这次 UP：倍率交给推拉动画，不能在这儿顺手硬切
                zoomTapInProgress = false
            } else {
                pushWheelZoom(value, settled)
            }
        }
        // 点弧上的倍率圆点 → 平滑推到那一档。GSMArena 对 Find X2 Pro 的描述：
        // "tap the dots for direct access"，圆点本身就是直达入口。
        binding.zoomWheel.onNodeTap = { node ->
            android.util.Log.d(TAG_ZOOM, "nodeTap -> $node")
            zoomTapInProgress = true
            Haptics.tick(binding.zoomWheel)
            startZoomJump(node)
        }
        setupChipZoomDrag()
    }

    /**
     * 点圆点后把倍率平滑推过去。
     *
     * `setZoomRatio` 是瞬时的：从 7.96× 直接下发 2.7×，画面是"啪"一下切过去，
     * 看着像闪了一下。这里用 [WHEEL_JUMP_MS] 做插值，每帧照旧走 [applyWheelZoom]
     * 的一帧一次调度，手感和拖动时完全一样。
     */
    private fun startZoomJump(target: Float) {
        zoomJump?.cancel()
        val from = if (pendingWheelZoom > 0.05f) pendingWheelZoom else effectiveZoom()
        val cam = camera
        if (cam == null || abs(target - from) < 0.02f) {
            requestedStep = target
            wheelTouching = false
            updateZoomChips()
            hideZoomWheel()
            return
        }

        // 动画期间算"手在盘上"：相机回报的旧倍率不许把指针拽回去
        wheelTouching = true
        var cancelled = false
        val anim = ValueAnimator.ofFloat(from, target)
        anim.duration = WHEEL_JUMP_MS
        anim.interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)
        anim.addUpdateListener { va ->
            val v = va.animatedValue as Float
            pendingWheelZoom = v
            binding.zoomWheel.zoom = v
            if (!applyQueued) {
                applyQueued = true
                main.post(applyWheelZoom)
            }
        }
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationCancel(animation: Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: Animator) {
                wheelTouching = false
                if (cancelled) return
                pendingWheelZoom = target
                binding.zoomWheel.zoom = target
                // 相机吃到之前先按目标档点亮胶囊，否则看上去像没跳
                requestedStep = target
                updateZoomChips()
                hideZoomWheel()
            }
        })
        zoomJump = anim
        anim.start()
    }

    /** 轮盘拖动/松手统一走这里。 */
    private fun pushWheelZoom(value: Float, settled: Boolean) {
        // 拖起来了就说明用户改主意了，跳档动画立刻让位
        zoomJump?.cancel()
        pendingWheelZoom = value
        requestedStep = 0f
        // 松手后轮盘还要在屏上驻留一会儿供点选，这段时间同样算"手在盘上"，
        // 否则相机回调会把刚定下的倍率拽回旧值。真正的释放放到驻留结束时。
        wheelTouching = true

        // 每滑过 0.1x 一格轻震一下，手指才知道盘在跟着走
        val step = (value * 10f).toInt()
        if (step != lastWheelTick) {
            lastWheelTick = step
            if (!settled) Haptics.tick(binding.zoomWheel)
        }

        // 关键：不能每次 MOVE 都 removeCallbacks + postDelayed(16)。
        // 120Hz 屏上手指 8ms 来一次，任务会在执行前被反复撤掉，预览永远不跟手，
        // 只在松手那一下跳到终值——用户看到的就是「拖了没反应」。
        // 改成：一帧只排一次，排上就不再动它，让它按最新值去执行。
        if (!applyQueued) {
            applyQueued = true
            main.post(applyWheelZoom)
        }

        if (settled) {
            // 松手后轮盘不立刻收：留一个窗口让手指能在弧上点圆点直接跳档
            // （点中节点会走 onNodeTap 立即隐藏，不点就等到超时自己收）。
            // 这期间 wheelTouching 仍为 true，相机回调不会把盘拽回旧值。
            // 驻留任务留着句柄：这期间用户再按住盘拖，得能把它撤掉（见 cancelWheelDwell）。
            val dwell = Runnable {
                wheelDwell = null
                wheelTouching = false
                updateZoomChips()
                hideZoomWheel()
            }
            cancelWheelDwell()
            wheelDwell = dwell
            main.postDelayed(dwell, WHEEL_DWELL_MS)
        }
    }

    /** 撤掉「驻留两秒自动收盘」：手又回到盘上了，盘不能自己走。 */
    private fun cancelWheelDwell() {
        wheelDwell?.let { main.removeCallbacks(it) }
        wheelDwell = null
    }

    private fun showZoomWheel() {
        binding.zoomWheel.animate().cancel()
        binding.zoomWheel.zoom = effectiveZoom()
        binding.zoomWheel.visibility = View.VISIBLE
        binding.zoomWheel.alpha = 0f
        binding.zoomWheel.animate().alpha(1f).setDuration(120).start()
    }

    private fun hideZoomWheel() {
        if (binding.zoomWheel.visibility != View.VISIBLE) return
        // 手指还压在盘上就不收：谁也别在用户正拖着的时候把盘抽走
        if (wheelPointerDown) return
        cancelWheelDwell()
        binding.zoomWheel.animate().cancel()
        binding.zoomWheel.animate().alpha(0f).setDuration(140).withEndAction {
            binding.zoomWheel.visibility = View.GONE
        }.start()
    }

    /**
     * 那排 1× / 2× 胶囊：按上去左右拖 = 唤出轮盘并连续变焦，点一下 = 还是原来跳档。
     *
     * 横向位移直接按轮盘的几何折算：手指在半径 [WHEEL_R_DP] 的弧上走过的角度，
     * 就是轮盘转过的角度（位移 → 角度 → ln 倍率），所以盘上看到什么、手上就是什么。
     */
    private fun setupChipZoomDrag() {
        // 用系统的触摸阈值（一般 8dp）判起手：过了就算"要滑"，立刻把盘亮出来，
        // 不再要求长按，也不再用 10dp 那个更大的门槛——那一排现在整条都能接手指。
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        val listener = View.OnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    zoomDownX = ev.rawX
                    zoomDownY = ev.rawY
                    zoomDragging = false
                    // 又摸回这一排了：驻留中的盘别在这会儿自己收
                    cancelWheelDwell()
                    // 落在胶囊上时 v 就是那颗胶囊，落在行上的空隙里才回头去找最近的胶囊。
                    // 胶囊被这一层接住以后收不到自己的按压事件，手动给一下按下的反馈。
                    pressedChip = if (v === binding.zoomRow) {
                        chipAt(ev.x, ev.y)
                    } else {
                        v as? RotatingLabel
                    }?.also {
                        it.animate().scaleX(0.88f).scaleY(0.88f).setDuration(80).start()
                    }
                    android.util.Log.d(
                        TAG_ZOOM,
                        "DOWN v=${v.javaClass.simpleName} x=${ev.x.toInt()} y=${ev.y.toInt()} " +
                            "chip=${pressedChip?.text}"
                    )
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - zoomDownX
                    val dy = ev.rawY - zoomDownY
                    if (!zoomDragging) {
                        // 起手前这段是最关键的：MOVE 到底有没有送进来、dx 够不够 slop
                        android.util.Log.d(TAG_ZOOM, "MOVE dx=${dx.toInt()} dy=${dy.toInt()} slop=$slop")
                    }
                    if (!zoomDragging && abs(dx) > slop && abs(dx) > abs(dy)) {
                        startWheelDrag()
                    }
                    if (zoomDragging) {
                        val span = dp(wheelRadiusDp).toFloat()
                        // 方向：手指往左滑 → 盘逆时针 → 跟手。
                        // 盘上 0.6 在左、20 在右；焦距变大时 θ(v)=K·ln(v/zoom) 变小、刻度整体左移
                        // 就是逆时针，所以「左滑 = 变大」才对得上手感，dx 要取负。
                        val next = (zoomDragStart * exp(-dx / span * (57.2958f / 27.6f)))
                            .coerceIn(
                                binding.zoomWheel.minZoom.coerceAtLeast(0.1f),
                                binding.zoomWheel.maxZoom.coerceAtLeast(0.1f)
                            )
                        binding.zoomWheel.zoom = next
                        pushWheelZoom(next, false)
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    val chip = pressedChip
                    chip?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(260)?.start()
                    android.util.Log.d(TAG_ZOOM, "UP dragging=$zoomDragging chip=${chip?.text}")
                    if (zoomDragging) {
                        android.util.Log.d(
                            TAG_ZOOM,
                            "UP commit wheel.zoom=${"%.3f".format(binding.zoomWheel.zoom)} " +
                                "min=${"%.2f".format(binding.zoomWheel.minZoom)} max=${"%.2f".format(binding.zoomWheel.maxZoom)}"
                        )
                        pushWheelZoom(binding.zoomWheel.zoom, true)
                    } else {
                        // 没拖，就是点了一下：走原来那颗胶囊自己的跳档
                        chip?.performClick()
                    }
                    pressedChip = null
                    zoomDragging = false
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    pressedChip?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(260)?.start()
                    pressedChip = null
                    if (zoomDragging) pushWheelZoom(binding.zoomWheel.zoom, true)
                    zoomDragging = false
                    true
                }

                else -> true
            }
        }
        zoomTouch = listener
        binding.zoomRow.setOnTouchListener(listener)
        // buildZoomChips 可能已经先跑过一遍（相机就绪早于这里），已有的胶囊也补挂上
        zoomChips.forEach { it.setOnTouchListener(listener) }
    }

    /** 进入变焦环模式：记下起手倍率、把盘亮出来、震一下告诉用户已经接上了。 */
    private fun startWheelDrag() {
        if (zoomDragging || !isWheelAvailable()) {
            android.util.Log.d(
                TAG_ZOOM,
                "SKIP start dragging=$zoomDragging avail=${isWheelAvailable()} " +
                    "filterFrame=$filterFrameShown rowVis=${binding.zoomRow.visibility}"
            )
            return
        }
        zoomDragging = true
        zoomDragStart = effectiveZoom()
        android.util.Log.d(TAG_ZOOM, "START wheel from=$zoomDragStart")
        cancelWheelDwell()
        showZoomWheel()
        Haptics.strong(binding.zoomWheel)
    }

    /** 滤镜态这类情形轮盘不该出现。 */
    private fun isWheelAvailable(): Boolean = !filterFrameShown && binding.zoomRow.visibility == View.VISIBLE

    private fun chipAt(x: Float, y: Float): RotatingLabel? {
        val hit = Rect()
        return zoomChips.firstOrNull { chip ->
            chip.getHitRect(hit)
            hit.contains(x.toInt(), y.toInt())
        }
    }

    /** 把轮盘上的倍率换算成当前这颗镜头的 zoomRatio 下发。 */
    private val applyWheelZoom = Runnable {
        applyQueued = false
        val cam = camera ?: return@Runnable
        val state = cam.cameraInfo.zoomState.value ?: return@Runnable
        val perRatio = currentLensEquiv / baseEquiv
        val target = pendingWheelZoom / perRatio
        val clamped = target.coerceIn(state.minZoomRatio, state.maxZoomRatio)
        android.util.Log.d(
            TAG_ZOOM,
            "apply eff=${"%.3f".format(pendingWheelZoom)} perRatio=${"%.3f".format(perRatio)} " +
                "target=${"%.3f".format(target)} -> ${"%.3f".format(clamped)} " +
                "range=${"%.2f".format(state.minZoomRatio)}..${"%.2f".format(state.maxZoomRatio)} " +
                "lens=${currentLensEquiv}/${baseEquiv}"
        )
        cam.cameraControl.setZoomRatio(clamped)
    }

    /** 把相机的真实倍率/可到范围/物理镜头焦距同步给轮盘。 */
    private fun syncZoomWheel() {
        val cam = camera ?: return
        val state = cam.cameraInfo.zoomState.value ?: return
        if (wheelTouching) return
        val perRatio = currentLensEquiv / baseEquiv
        val lo = state.minZoomRatio * perRatio
        val hi = state.maxZoomRatio * perRatio
        val wheel = binding.zoomWheel
        wheel.mmPerZoom = baseEquiv
        wheel.minZoom = lo
        wheel.maxZoom = hi
        wheel.nodes = wheelNodes.filter { it >= lo * 0.98f && it <= hi * 1.02f }
        wheel.nodeMm = wheelNodeMm(wheel.nodes)
        // 刚点过档位就先用那一档：setZoomRatio 是异步的，等它回报会把轮盘拽回旧值
        wheel.zoom = if (requestedStep > 0f) requestedStep else effectiveZoom()
        android.util.Log.d(
            TAG_ZOOM,
            "sync eff=${"%.3f".format(effectiveZoom())} set=${"%.3f".format(wheel.zoom)} " +
                "lo=${"%.2f".format(lo)} hi=${"%.2f".format(hi)} " +
                "perRatio=${"%.3f".format(perRatio)} lens=${currentLensEquiv}/${baseEquiv} " +
                "req=${requestedStep}"
        )
    }

    /**
     * 哪一档正好落在某颗物理镜头的焦距上，就在它标签下面写 mm。
     *
     * 参考图里 0.6 / 1 / 6 下面有 15 / 23 / 135mm，2 和 10、20 没有——mm 是镜头属性，
     * 不是每个档位都有的东西。所以这里按本机枚举到的镜头去对，对不上就不写。
     */
    private fun wheelNodeMm(nodes: List<Float>): Map<Float, Int> {
        val out = LinkedHashMap<Float, Int>()
        for (n in nodes) {
            val target = baseEquiv * n
            val lens = lenses.minByOrNull { abs(it.equiv - target) } ?: continue
            if (abs(lens.equiv - target) <= lens.equiv * 0.08f) out[n] = lens.equiv.roundToInt()
        }
        return out
    }

    /** 点哪儿对哪儿，同时测光也跟着走，不然对焦准了亮度还是错的。 */
    private fun focusAt(x: Float, y: Float) {        val cam = camera ?: return
        // 点一下＝重新对焦，所以之前锁住的对焦/曝光要先解除
        if (aeAfLocked) unlockFocus()
        val point = binding.cameraPreview.meteringPointFactory.createPoint(x, y)
        val action = FocusMeteringAction
            .Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        cam.cameraControl.startFocusAndMetering(action)
        showFocusRing(x, y)
    }

    /**
     * 长按锁定对焦 + 曝光（AE/AF lock）。
     *
     * 拍汤面、拍反光的瓷盘时，相机会自己重新测光，画面一直在一亮一暗地跳；
     * 锁住之后焦点和曝光都不再变，等构图稳了再按快门。焦点框改成常驻，并留一行提示。
     */
    private fun lockFocus(x: Float, y: Float) {
        val cam = camera ?: return
        val point = binding.cameraPreview.meteringPointFactory.createPoint(x, y)
        val action = FocusMeteringAction
            .Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            // 不自动取消：CameraX 默认两秒后自己解锁，那锁了等于没锁
            .disableAutoCancel()
            .build()
        runCatching { cam.cameraControl.startFocusAndMetering(action) }
        aeAfLocked = true

        binding.focusRing.setBackgroundResource(R.drawable.focus_ring_locked)
        showFocusRing(x, y)
        // showFocusRing 里挂了个 900ms 后淡出的任务，锁定时要撤掉，框得一直亮着
        main.removeCallbacks(hideFocus)

        binding.lockBadge.text = getString(R.string.camera_lock_badge)
        binding.lockBadge.visibility = View.VISIBLE
        Haptics.strong(binding.root)
    }

    /** 解除锁定：焦点框恢复原样并淡出，提示条收掉。 */
    private fun unlockFocus() {
        if (!aeAfLocked) return
        aeAfLocked = false
        runCatching { camera?.cameraControl?.cancelFocusAndMetering() }
        binding.focusRing.setBackgroundResource(R.drawable.focus_ring)
        binding.lockBadge.visibility = View.GONE
        main.removeCallbacks(hideFocus)
        hideFocus.run()
    }

    // ---------- 定时 / HDR ----------

    /** 定时：关 → 3 秒 → 10 秒 → 关，点一下换一档，菜单不关。 */
    private fun cycleTimer() {
        timerSeconds = when (timerSeconds) {
            0 -> 3
            3 -> 10
            else -> 0
        }
        prefs.timerSeconds = timerSeconds
        // 倒计时还没走完就改档：把旧的撤掉，免得数到一半又按新档重来
        if (countdownLeft > 0) cancelCountdown()
        updateEntryState()
        renderCaptureMenu()
    }

    /**
     * 顶栏中间那颗胶囊的状态。
     *
     * 入口本身只是一颗九点图标（见 activity_camera），说不清里面装了什么，
     * 所以「定时或 HDR 正开着」这件事靠描黄边表示——不看菜单也知道有额外开关在生效。
     */
    private fun updateEntryState() {
        binding.aspectEntry.isSelected = timerSeconds > 0 || hdrEnabled
    }

    private val countdownTick = object : Runnable {
        override fun run() {
            if (countdownLeft <= 0) {
                finishCountdown()
                return
            }
            val number = binding.countdown
            number.text = countdownLeft.toString()
            number.visibility = View.VISIBLE
            number.alpha = 1f
            // 每一下数字都从大缩到正常，比单纯换数字更像在倒数
            number.scaleX = 1.35f
            number.scaleY = 1.35f
            number.animate().scaleX(1f).scaleY(1f).setDuration(280).start()
            Haptics.tick(number)
            countdownLeft--
            main.postDelayed(this, 1000)
        }
    }

    private fun startCountdown(seconds: Int) {
        countdownLeft = seconds
        Haptics.click(binding.shutter)
        binding.countdown.visibility = View.VISIBLE
        main.post(countdownTick)
    }

    private fun cancelCountdown() {
        main.removeCallbacks(countdownTick)
        countdownLeft = 0
        binding.countdown.visibility = View.GONE
        Haptics.tick(binding.shutter)
        toast(getString(R.string.camera_timer_cancelled))
    }

    private fun finishCountdown() {
        main.removeCallbacks(countdownTick)
        countdownLeft = 0
        binding.countdown.visibility = View.GONE
        takePhotoNow()
    }

    // ---------- HDR ----------

    /**
     * 问一次 HDR 能力，两条路都问。
     *
     * 1. CameraX Extensions（厂商 camera-extensions HAL）：有就能用厂商那套多帧合成；
     * 2. Camera2 的老接口 `CONTROL_SCENE_MODE = SCENE_MODE_HDR`：很多机器没做扩展 HAL，
     *    但 Camera2 的 scene mode 是有的——之前只问第一条，所以「这台机器没开放 HDR」，
     *    实际上第二条常常可用。
     *
     * 两条都没有才真的算不支持，那时菜单里那枚压暗、点了给提示。
     */
    private fun initExtensions() {
        // Camera2 那条不用等异步，先问掉：扩展还没回来时菜单就已经能正确显示能不能用
        hdrSceneAvailable = detectSceneHdr()
        hdrAvailable = hdrSceneAvailable

        val providerFuture = ProcessCameraProvider.getInstance(this)
        // 用匿名函数而不是 lambda：两层 addListener 同名标签会让 return@addListener 归属不清
        providerFuture.addListener(fun() {
            val provider = runCatching { providerFuture.get() }.getOrNull() ?: return
            val managerFuture = ExtensionsManager.getInstanceAsync(this, provider)
            managerFuture.addListener(fun() {
                val manager = runCatching { managerFuture.get() }.getOrNull()
                val extensionHdr = manager != null && runCatching {
                    manager.isExtensionAvailable(
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        ExtensionMode.HDR
                    )
                }.getOrDefault(false)
                extensionHdrAvailable = extensionHdr
                extensionsManager = manager
                hdrAvailable = extensionHdr || hdrSceneAvailable
                if (!hdrAvailable && hdrEnabled) {
                    // 上次在这台机器上开过、这次不支持了（换了设备/系统降级）：强制关掉
                    hdrEnabled = false
                    prefs.hdrEnabled = false
                }
                updateEntryState()
                // 能力问回来的这一刻菜单可能正开着，把 HDR 那枚从一开始的「压暗」刷成可用
                renderCaptureMenu()
                // 上次开着 HDR：启动时还没问到能力，先用普通后摄绑的，这里补一次
                if (hdrEnabled && camera != null &&
                    lensFacing == CameraCharacteristics.LENS_FACING_BACK) {
                    if (extensionHdr && bindForHdr(true)) {
                        hdrViaExtension = true
                    } else if (hdrSceneAvailable && bindSceneHdr(true)) {
                        hdrViaExtension = false
                    } else {
                        hdrEnabled = false
                        prefs.hdrEnabled = false
                        updateEntryState()
                        renderCaptureMenu()
                    }
                }
            }, ContextCompat.getMainExecutor(this))
        }, ContextCompat.getMainExecutor(this))
    }

    /**
     * 这台机器后摄支不支持 Camera2 的 HDR 场景模式。
     *
     * 读 `CONTROL_AVAILABLE_SCENE_MODES` 里有没有 SCENE_MODE_HDR；厂商把 Camera2 接口做歪时
     * 这里可能抛异常，那就当没有——跟着走扩展那条路。
     */
    private fun detectSceneHdr(): Boolean = runCatching {
        val manager = getSystemService(android.hardware.camera2.CameraManager::class.java)
            ?: return@runCatching false
        manager.cameraIdList.any { id ->
            val ch = manager.getCameraCharacteristics(id)
            ch.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK &&
                (ch.get(CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES) ?: IntArray(0))
                    .contains(android.hardware.camera2.CameraMetadata.CONTROL_SCENE_MODE_HDR)
        }
    }.getOrDefault(false)

    /**
     * 用 Camera2 的 HDR 场景模式重绑一次后摄。
     *
     * 场景模式是构建用例时写进 capture request 的（Camera2Interop），改不了现成的用例，
     * 所以这里新建一对 Preview/ImageCapture 再绑；失败就把原来那对绑回去并返回 false。
     * 点亮这档以后，换焦段走 rebindTo，它复用的就是带这个 option 的用例，不会被冲掉。
     */
    @SuppressLint("UnsafeOptInUsageError")
    private fun bindSceneHdr(on: Boolean): Boolean {
        val provider = cameraProvider ?: return false
        val previousPreview = previewUseCase
        val previousCapture = captureUseCase

        val previewBuilder = Preview.Builder()
        // 和普通模式用同一个建法：最高分辨率 + 会话回调（EXIF 要用真实参数）
        val captureBuilder = newCaptureBuilder()
        if (on) {
            // 场景模式要求 CONTROL_MODE 切到 USE_SCENE_MODE，只设 SCENE_MODE 是不生效的
            Camera2Interop.Extender(previewBuilder)
                .setCaptureRequestOption(
                    CaptureRequest.CONTROL_MODE,
                    android.hardware.camera2.CameraMetadata.CONTROL_MODE_USE_SCENE_MODE
                )
            Camera2Interop.Extender(previewBuilder)
                .setCaptureRequestOption(
                    CaptureRequest.CONTROL_SCENE_MODE,
                    android.hardware.camera2.CameraMetadata.CONTROL_SCENE_MODE_HDR
                )
            Camera2Interop.Extender(captureBuilder)
                .setCaptureRequestOption(
                    CaptureRequest.CONTROL_MODE,
                    android.hardware.camera2.CameraMetadata.CONTROL_MODE_USE_SCENE_MODE
                )
            Camera2Interop.Extender(captureBuilder)
                .setCaptureRequestOption(
                    CaptureRequest.CONTROL_SCENE_MODE,
                    android.hardware.camera2.CameraMetadata.CONTROL_SCENE_MODE_HDR
                )
        }
        val preview = previewBuilder.build().also {
            it.setSurfaceProvider(binding.cameraPreview.surfaceProvider)
        }
        val capture = captureBuilder.build()

        return try {
            provider.unbindAll()
            camera = provider.bindToLifecycle(
                this,
                CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                capture
            )
            previewUseCase = preview
            captureUseCase = capture
            imageCapture = capture
            capture.targetRotation = lastRotation
            currentLensEquiv = baseEquiv
            applyFlashMode()
            bindExposure()
            buildZoomChips()
            true
        } catch (t: Throwable) {
            // 场景模式不被接受：把原来那对绑回去，别把取景器留在黑的
            runCatching {
                provider.unbindAll()
                if (previousPreview != null && previousCapture != null) {
                    camera = provider.bindToLifecycle(
                        this,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        previousPreview,
                        previousCapture
                    )
                    imageCapture = previousCapture
                    applyFlashMode()
                    bindExposure()
                }
            }
            false
        }
    }

    /** 厂商扩展版的 HDR selector；扩展不可用或管理器还没回来就返回 null。 */
    private fun extensionHdrSelector(): CameraSelector? {
        val manager = extensionsManager ?: return null
        return runCatching {
            manager.getExtensionEnabledCameraSelector(
                CameraSelector.DEFAULT_BACK_CAMERA,
                ExtensionMode.HDR
            )
        }.getOrNull()
    }

    /**
     * 按厂商扩展重绑一次后摄。绑不上就重绑回普通模式并返回 false。
     *
     * 注意这里不能看 hdrEnabled：cycleHdr 是「先绑成功、再写状态」，写了状态就永远绑不上扩展。
     * HDR 是扩展管线，和「换物理镜头」互斥（扩展 selector 只认一颗），所以开 HDR 时
     * 焦段只做数字变焦，见 rebindTo。
     */
    private fun bindForHdr(on: Boolean): Boolean {
        val provider = cameraProvider ?: return false
        val preview = previewUseCase ?: return false
        val capture = captureUseCase ?: return false
        val selector = if (on) extensionHdrSelector() else null
        if (on && selector == null) return false

        fun bind(sel: CameraSelector) {
            provider.unbindAll()
            camera = provider.bindToLifecycle(this, sel, preview, capture)
            imageCapture = capture
            capture.targetRotation = lastRotation
            applyFlashMode()
            bindExposure()
            buildZoomChips()
            aeAfLocked = false
            binding.lockBadge.visibility = View.GONE
            binding.focusRing.setBackgroundResource(R.drawable.focus_ring)
        }

        return try {
            bind(selector ?: CameraSelector.DEFAULT_BACK_CAMERA)
            true
        } catch (t: Throwable) {
            // 扩展管线起不来（有的机器厂商 HAL 直接抛）：退回普通后摄，别留黑屏
            runCatching { bind(CameraSelector.DEFAULT_BACK_CAMERA) }
            false
        }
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
        // x/y 是取景窗口里的坐标，窗口不在屏幕原点，得补上它自己的位置
        binding.focusRing.x = x + binding.cameraPreview.left - half
        binding.focusRing.y = y + binding.cameraPreview.top - half
        binding.focusRing.visibility = View.VISIBLE
        binding.focusRing.alpha = 1f
        binding.focusRing.scaleX = 1.3f
        binding.focusRing.scaleY = 1.3f
        binding.focusRing.animate().scaleX(1f).scaleY(1f).setDuration(220).start()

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
            // 有物理镜头清单时，还要确认这一档有镜头能覆盖；清单为空
            // （Camera2 互操作读不到传感器尺寸的机器）就退回纯数字变焦，别把整行都藏掉
            if (lenses.isNotEmpty() && pickLensFor(step) == null) continue

            val chip = RotatingLabel(this).apply {
                text = getString(R.string.camera_zoom_step, step.toInt())
                textSize = 12f
                typeface = android.graphics.Typeface.MONOSPACE
                letterSpacing = 0.06f
                gravity = Gravity.CENTER
                // 正圆：横竖屏形状不变，只有字跟着朝向转
                background = ContextCompat.getDrawable(this@CameraActivity, R.drawable.bg_round_chip)
                glyphRotation = this@CameraActivity.glyphRotation
                rotation = 0f
                tag = step
                setOnClickListener { setZoomStep(step) }
                // Press.attach 会往胶囊上装它自己的 OnTouchListener，一颗 View 只能有一个，
                // 那样 zoomTouch 就挂不上去、胶囊又会把 DOWN 自己吃掉。按压反馈统一由
                // zoomTouch 在 DOWN/UP 里做（0.88 + 260ms 回弹），这里不再挂 Press。
                zoomTouch?.let { setOnTouchListener(it) }
            }
            val lp = LinearLayout.LayoutParams(dp(30), dp(30)).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            }
            binding.zoomRow.addView(chip, lp)
            zoomChips.add(chip)
        }

        updateZoomChips()
        // 拖不动时靠这几行日志定位：每一颗胶囊都该挂上 zoomTouch
        android.util.Log.d(
            TAG_ZOOM,
            "chips built: n=${zoomChips.size} touchAttached=${zoomTouch != null} " +
                "rowSize=${binding.zoomRow.width}x${binding.zoomRow.height}"
        )
    }

    /** 点档位：切到能覆盖这个焦距的镜头，剩下的用数字变焦补。 */
    private fun setZoomStep(step: Float) {
        Haptics.click(binding.zoomWheel)
        val cam = camera ?: return
        val state = cam.cameraInfo.zoomState.value ?: return

        // 先记下"用户点了这一档"，再去操作相机。
        // 不能等 zoomState 回调再算高亮：setZoomRatio 是异步的，回调来之前
        // effectiveZoom() 还是旧值，胶囊就一个都不亮（以前 1×→2× 没变黄就是这个）。
        requestedStep = step
        updateZoomChips()

        // HDR 开着时是厂商扩展/场景模式管线，只认一颗镜头：换物理镜头会把 HDR 冲掉，
        // 所以这一档退化成纯数字变焦。以前这里直接 return 且没更新 currentLensEquiv，
        // 3× 的 targetZoom 是按长焦算的 1.07，显示出来就成了 1×。
        val lens = if (hdrEnabled) null else pickLensFor(step)

        // 没枚举到物理镜头 / HDR 中：倍数就是 zoomRatio 本身，直接数字变焦
        if (lens == null) {
            val digital = (baseEquiv * step / currentLensEquiv).coerceAtLeast(1f)
            cam.cameraControl.setZoomRatio(digital.coerceIn(state.minZoomRatio, state.maxZoomRatio))
            updateZoomChips()
            return
        }

        val targetZoom = (baseEquiv * step / lens.equiv).coerceAtLeast(1f)
        if (lens.info != cam.cameraInfo) {
            rebindTo(lens, targetZoom)
            return
        }

        cam.cameraControl.setZoomRatio(
            targetZoom.coerceIn(state.minZoomRatio, state.maxZoomRatio)
        )
        updateZoomChips()
    }

    /**
     * 高亮当前倍数。
     *
     * 优先用 [requestedStep]：那是用户刚点的那一档，不依赖 zoomState 何时回调。
     * 只有在双指捏合（没有"档"的概念）或者没点过的时候才回退到按相机状态反算。
     */
    private fun updateZoomChips() {
        val current = if (requestedStep > 0f) requestedStep else effectiveZoom()
        zoomChips.forEach { chip ->
            val step = chip.tag as Float
            val on = abs(step - current) < 0.15f
            chip.isSelected = on
            chip.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (on) R.color.brand else R.color.text_primary
                )
            )
        }
        syncZoomWheel()
    }

    // ---------- 相机 ----------

    /** 最近一次 CaptureResult：EXIF 里的 ISO / 快门 / 光圈 / 焦距都是从它读的。 */
    private var lastCaptureResult: android.hardware.camera2.TotalCaptureResult? = null

    /**
     * 建快门用例。
     *
     * 两件事这里定死：
     *  1. 分辨率要最高档。以前用默认值，出来的就是 1536×2048（3MP），系统相机同一台机器能拍 12MP，
     *     相册里那张信息卡一比就露怯。这里显式要 HIGHEST_AVAILABLE + 4:3，拍摄比例靠后面裁。
     *  2. 挂一个 Camera2 会话回调，把每帧的 CaptureResult 存下来——成片 EXIF 要用真实的
     *     ISO / 快门 / 光圈 / 焦距，这些只能从相机回包里拿，不能编。
     */
    @SuppressLint("UnsafeOptInUsageError")
    private fun newCapture(): ImageCapture = newCaptureBuilder().build()

    /** 同上，但把 builder 交出去，HDR 场景模式要往上面挂 capture request option。 */
    @SuppressLint("UnsafeOptInUsageError")
    private fun newCaptureBuilder(): ImageCapture.Builder {
        val builder = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setResolutionSelector(
                androidx.camera.core.resolutionselector.ResolutionSelector.Builder()
                    .setAspectRatioStrategy(
                        androidx.camera.core.resolutionselector.AspectRatioStrategy
                            .RATIO_4_3_FALLBACK_AUTO_STRATEGY
                    )
                    .setResolutionStrategy(
                        androidx.camera.core.resolutionselector.ResolutionStrategy
                            .HIGHEST_AVAILABLE_STRATEGY
                    )
                    .build()
            )
        Camera2Interop.Extender(builder).setSessionCaptureCallback(
            object : android.hardware.camera2.CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: android.hardware.camera2.CameraCaptureSession,
                    request: CaptureRequest,
                    result: android.hardware.camera2.TotalCaptureResult
                ) {
                    lastCaptureResult = result
                }
            }
        )
        return builder
    }

    private fun startCamera() {
        // 重试时先把上一次的错误页收起来，准备中的提示重新亮出来
        binding.cameraError.visibility = View.GONE
        binding.preparing.visibility = View.VISIBLE
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider

                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(binding.cameraPreview.surfaceProvider)
                }
                val capture = newCapture()
                previewUseCase = preview
                captureUseCase = capture

                val front = lensFacing == CameraCharacteristics.LENS_FACING_FRONT
                if (front) {
                    // 前置只有一颗，没有物理长焦清单；按 26mm 基准走纯数字变焦
                    lenses = emptyList()
                    baseEquiv = 26f
                    currentLensEquiv = baseEquiv
                } else {
                    lenses = dedupeLenses(collectBackLenses(provider))
                    baseEquiv = lenses.minByOrNull { abs(it.equiv - 26f) }?.equiv ?: 26f
                    currentLensEquiv = baseEquiv
                }
                requestedStep = 0f
                binding.flashButton.visibility = if (front) View.GONE else View.VISIBLE

                provider.unbindAll()
                val selector = if (front) {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    extensionHdrSelector() ?: CameraSelector.DEFAULT_BACK_CAMERA
                }
                camera = provider.bindToLifecycle(this, selector, preview, capture)
                imageCapture = capture
                // 绑定前就把姿态对齐：orientationListener 的第一次回调在 enable() 之后几十毫秒
                // 就到了，比 ProcessCameraProvider 回来早得多，那时 imageCapture 还是 null，
                // 回调里那次同步落空；可它已经把 lastRotation 更成了横，之后再不会有"变化"回调。
                // 结果 targetRotation 一直停在构造时的 ROTATION_0（窗口锁竖屏），
                // JPEG 按竖屏写 EXIF —— 横着拍的照片存成 3:4 竖图，编辑页里整张躺倒，
                // 滤镜卡片从竖图里横着切一块，看着就是"竖图硬拉成横的"。
                capture.targetRotation = lastRotation
                applyFlashMode()
                binding.preparing.visibility = View.GONE
                // 成片方向交给 orientationListener：窗口锁了竖屏，
                // 显示方向永远是 0°，拿它当基准横着拍就躺倒了
                bindExposure()
                buildZoomChips()
            } catch (t: Throwable) {
                showCameraError(t)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /**
     * 相机起不来：盖一张说明 + 重试，不再只是弹一句 toast 留人对着黑屏。
     *
     * 常见的几种都在这里：相机被别的应用占着（微信视频）、系统回收了相机权限、
     * 厂商把 Camera2 接口改了。文案给出原因，重试按钮再绑一次。
     */
    private fun showCameraError(t: Throwable) {
        binding.preparing.visibility = View.GONE
        binding.cameraErrorText.text = getString(
            R.string.camera_failed,
            t.message ?: t.javaClass.simpleName
        )
        binding.cameraError.visibility = View.VISIBLE
        // 出错了要让人立刻注意到，给最实的一下
        Haptics.strong(binding.cameraError)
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
        // HDR 是扩展管线，只认扩展 selector 那一颗镜头，换物理镜头会把它冲掉。
        // 开着 HDR 时焦段退化成纯数字变焦，至少倍数还能调。
        if (hdrEnabled) {
            val state = camera?.cameraInfo?.zoomState?.value ?: return
            camera?.cameraControl?.setZoomRatio(
                zoomAfter.coerceIn(state.minZoomRatio, state.maxZoomRatio)
            )
            updateZoomChips()
            return
        }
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
            // 换镜头要 unbindAll → 相机重开，手电筒跟着灭；状态是「常亮」的话得再点一次
            applyFlashMode()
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
                    // 换镜头后 maxZoomRatio 会变，档位要按新镜头的能到范围重建
                    buildZoomChips()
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
                    buildZoomChips()
                } catch (_: Throwable) {
                }
            }
        }
    }

    // ---------- 前后摄切换 ----------

    /** 前置拍出来的成片要镜像（和取景里看到的自己一致）；后摄不镜像。 */
    private fun mirrorMetadata(): ImageCapture.Metadata =
        ImageCapture.Metadata().apply { isReversedHorizontal = true }

    /**
     * 切前置 / 后摄：换 lensFacing 后重新走一遍 startCamera（unbindAll + bind）。
     * 前置走 DEFAULT_FRONT_CAMERA，不挂 HDR 扩展、不用物理镜头清单、闪光灯不可用。
     */
    private fun switchLens() {
        if (bursting || countdownLeft > 0) return
        val provider = cameraProvider ?: return
        val next = if (lensFacing == CameraCharacteristics.LENS_FACING_BACK) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        val selector = if (next == CameraCharacteristics.LENS_FACING_FRONT) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }
        if (!runCatching { provider.hasCamera(selector) }.getOrDefault(false)) {
            toast(getString(R.string.camera_failed, getString(R.string.camera_switch)))
            return
        }
        lensFacing = next
        if (lensFacing == CameraCharacteristics.LENS_FACING_FRONT && hdrEnabled) {
            // 前置没有 HDR 扩展/场景模式这条路：切过去顺手关掉，切回后摄需要再手动开
            hdrEnabled = false
            hdrViaExtension = false
            prefs.hdrEnabled = false
            updateEntryState()
            renderCaptureMenu()
        }
        try {
            camera?.cameraControl?.enableTorch(false)
            cameraProvider = provider
            startCamera()
        } catch (t: Throwable) {
            toast(getString(R.string.camera_failed, t.message ?: ""))
        }
    }

    // ---------- 连拍 ----------

    /** 长按快门：一直拍，逐张存进相册，不跳复盘页、不中断取景，松手才停。 */
    private fun startBurst() {
        if (bursting) return
        // 实况正在补录：拍照会话这时候是被拆掉的，连拍只会一张张报错
        if (liveBusy) return
        if (imageCapture == null) {
            toast(getString(R.string.camera_not_ready))
            return
        }
        bursting = true
        burstHeld = true
        burstDone = 0
        binding.burstBadge.text = getString(R.string.camera_burst_count, 0)
        binding.burstBadge.visibility = View.VISIBLE
        Haptics.click(binding.burstBadge)
        burstStep()
    }

    private fun burstStep() {
        if (!bursting) return
        val capture = imageCapture
        if (capture == null) {
            finishBurst()
            return
        }
        val file = TempFiles.newShot(this)
        // 连拍每一张各算一次：混乱时序下这组照片的时间本来就是乱的，不能共用一个时刻
        val shotAt = ShotClock.captureTime(System.currentTimeMillis(), prefs.chaosTime)
        val builder = ImageCapture.OutputFileOptions.Builder(file)
        if (lensFacing == CameraCharacteristics.LENS_FACING_FRONT) {
            builder.setMetadata(mirrorMetadata())
        }
        if (capture.targetRotation != lastRotation) capture.targetRotation = lastRotation
        val aspectNow = aspect
        val presetNow = preset
        // 成片和取景器用同一套参数：调色板手调的对比/饱和在这一刻定下来，这一轮连拍全用它
        val adjustNow = prefs.tuned(preset.adjust)
        val strengthNow = prefs.strength / 100f
        val sharpenNow = prefs.sharpenPercent
        capture.takePicture(
            builder.build(),
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    if (!bursting) {
                        TempFiles.delete(file)
                        return
                    }
                    tagExif(file, shotAt)
                    burstDone++
                    // 读完一张就把读数往上加一格，同时给一下实震：按住期间是「啾、啾、啾」地跟着涨
                    binding.burstBadge.text =
                        getString(R.string.camera_burst_count, burstDone)
                    Haptics.strong(binding.burstBadge)
                    val index = burstDone
                    val pathNow = file.absolutePath
                    burstIo.execute {
                        runCatching {
                            ShotExport.save(
                                applicationContext,
                                pathNow,
                                aspectNow,
                                presetNow,
                                strengthNow,
                                sharpenNow,
                                ImageStore.newDisplayName(
                                    applicationContext,
                                    ShotClock.nameTime(prefs, pathNow),
                                    index
                                ),
                                baseAdjust = adjustNow
                            )
                        }
                        TempFiles.delete(file)
                    }
                    // 手指还按着就接着拍下一张；松了就收工（这一张已经存好）
                    if (burstHeld && bursting) {
                        burstStep()
                    } else {
                        finishBurst()
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    TempFiles.delete(file)
                    toast(getString(R.string.camera_failed, exception.message ?: ""))
                    finishBurst()
                }
            }
        )
    }

    private fun finishBurst() {
        if (!bursting) return
        bursting = false
        burstHeld = false
        binding.burstBadge.visibility = View.GONE
        if (burstDone > 0) toast(getString(R.string.camera_burst_saved, burstDone))
    }

    private fun shoot() {
        // 倒计时进行中：再点一下快门是「取消」，不能莫名其妙又排一次
        if (countdownLeft > 0) {
            cancelCountdown()
            return
        }
        if (timerSeconds > 0) {
            startCountdown(timerSeconds)
            return
        }
        takePhotoNow()
    }

    /** 真正按快门：定时倒数到 0、或者没开定时时直接调它。 */
    private fun takePhotoNow() {
        // 实况正在补录：这会儿会话是录像会话，再发拍照请求只会报错，直接不理
        if (liveBusy) return
        val capture = imageCapture ?: run {
            // 相机还在绑，按了快门不能一点反应都没有
            toast(getString(R.string.camera_not_ready))
            return
        }
        // 姿态没对齐就先对齐，别在同一个瞬间拍：改 targetRotation 会让 CameraX 重配会话，
        // 紧跟着发出去的 capture request 是能直接被 HAL 打回 ERROR 的
        // （用户实机就见过「Capture request failed with reason ERROR」）。
        // 让重配先落定，下一轮再按；这期间再按也只排一次。
        if (capture.targetRotation != lastRotation) {
            if (captureDeferred) return
            captureDeferred = true
            capture.targetRotation = lastRotation
            binding.shutter.postDelayed({
                captureDeferred = false
                takePhotoNow()
            }, 120)
            return
        }
        // 快门手感要在按下的这一刻给，不能等存完——中间隔几百毫秒，人只会觉得按键没反应
        Haptics.strong(binding.shutter)
        val file = TempFiles.newShot(this)
        // 这一张算在哪一刻：混乱时序开着就往未来跳几天，只算一次，EXIF 与文件名都用它
        val shotAt = ShotClock.captureTime(System.currentTimeMillis(), prefs.chaosTime)
        val optionsBuilder = ImageCapture.OutputFileOptions.Builder(file)
        // 前置成片镜像：取景里看到的和存下来的方向一致
        if (lensFacing == CameraCharacteristics.LENS_FACING_FRONT) {
            optionsBuilder.setMetadata(mirrorMetadata())
        }
        val options = optionsBuilder.build()

        // 按快门这一下再对齐一次姿态：连着拍、或者刚把手机转过来还没等到监听器回调，
        // 都不会漏掉（真正的坑在绑定时那一次，见 startCamera）。
        // 对齐已经在函数开头做掉了（那次要等重配落定），走到这儿两者必然一致。

        binding.shutter.isEnabled = false
        capture.takePicture(
            options,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    // 趁这张 jpg 还是"原图"，把机型 / ISO / 快门 / 光圈 / 焦距 / 时间 / 位置
                    // 写进它的 EXIF。后面再解码重压时，ImageStore 会把这些抄到相册那张上去。
                    tagExif(file, shotAt)
                    if (livePhoto) {
                        // 实况：快门先别放开，等这一段补录完再放（不然能连点，会话会打架）
                        recordLiveVideo { video ->
                            binding.shutter.isEnabled = true
                            openReview(file, video)
                        }
                    } else {
                        binding.shutter.isEnabled = true
                        openReview(file, null)
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    binding.shutter.isEnabled = true
                    // 没拍成的话 cache 里可能留了半个文件
                    TempFiles.delete(file)
                    // 「Capture request failed with reason ERROR」这类偶发失败：
                    // 相机 HAL 在会话刚重配、或资源被别的 App 抢一下的瞬间会直接回 ERROR，
                    // 下一次请求往往就好了。这里隔 300ms 自动补拍一次，别让用户白按一下；
                    // 补拍还失败才真的报错。
                    if (!captureRetryPending) {
                        captureRetryPending = true
                        binding.shutter.postDelayed({
                            captureRetryPending = false
                            takePhotoNow()
                        }, 300)
                        return
                    }
                    captureRetryPending = false
                    toast(getString(R.string.camera_failed, exception.message ?: ""))
                }
            }
        )
    }

    /**
     * 进复盘页。
     *
     * 不进 finish()：拍摄页留在后面，复盘页关掉就直接回到这里继续拍，
     * 不用重新点相机、相机也不用重新冷启动（以前是 cancel 直接掉回首页）。
     * 复盘页要解码这张图，头一两百毫秒是空的：它自己往上推 + 淡入（见 Transitions.enter），
     * 进来就是黑底 + 转圈，不会闪白，也不需要再从快门里长一块黑圆（那个动作 420ms，太拖）。
     * 进的是复盘页而不是调色页：一拍完就逼人调色太重，多数人只要「看一眼、存了、继续拍」。
     *
     * [liveVideo] 不是 null 就说明这一张带实况：图 + 这段 mp4 一路带到保存那一步再合成，
     * 中间任何一环放弃，就按普通照片存。
     */
    private fun openReview(still: java.io.File, liveVideo: java.io.File?) {
        val next = Intent(this, ReviewActivity::class.java)
            .putExtra(ReviewActivity.EXTRA_PATH, still.absolutePath)
            .putExtra(ReviewActivity.EXTRA_PRESET, preset.id)
            .putExtra(ReviewActivity.EXTRA_ASPECT, aspect.id)
        if (liveVideo != null) {
            next.putExtra(ReviewActivity.EXTRA_LIVE, liveVideo.absolutePath)
        }
        startActivity(next)
    }

    /**
     * 补录实况照片的那一段视频。
     *
     * 为什么不常驻一个 VideoCapture 用例跟拍照捆在一起：CameraX 一旦把
     * Preview + ImageCapture + VideoCapture 三个用例同时绑上，ImageCapture 的分辨率会被压到
     * 视频那一档（本项目拍照用的是 HIGHEST_AVAILABLE + 4:3，12MP 会掉到 1080p 级），
     * 等于为了实况把每一张照片都拍糊。所以这里走「拍完再补录」：
     * 图已经按最高分辨率落盘了，再拆会话、临时绑一个录像会话录 [LIVE_MS] 毫秒，
     * 录完拆掉、把拍照会话接回来。补录这一秒多取景器会切到录像流（画面还在，只是换了一路）。
     *
     * 录的是有声的：实况本来就是「一张图 + 一小段带声音的录像」，
     * 别的相机（系统相机、iOS）拍出来也是这样，无声那种少了最关键的一半。
     * 麦克风权限被拒、或者正被通话占着，这一段就退化成无声的，照片照存不误。
     */
    private fun recordLiveVideo(onDone: (java.io.File?) -> Unit) {
        val provider = cameraProvider
        if (provider == null) {
            onDone(null)
            return
        }
        // 重绑会话会把变焦打回 1×：先记住现在这一档，录完还原，别让用户刚拉的倍数白拉
        val zoom = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f
        liveBusy = true
        showLiveRecording(true)
        val out = TempFiles.newLiveVideo(this)

        // 收尾只有这一条路：拆会话、放快门、把拍照会话接回来，再决定给不给 mp4
        fun finish(ok: Boolean) {
            runCatching { provider.unbindAll() }
            liveBusy = false
            if (isFinishing || isDestroyed) {
                if (!ok) TempFiles.delete(out)
                return
            }
            showLiveRecording(false)
            // 必须接回来：不恢复的话拍完这落实况，取景器就一直停在录像流上
            rebindStillAfterLive(zoom)
            if (ok && out.isFile && out.length() > 0) {
                onDone(out)
            } else {
                TempFiles.delete(out)
                onDone(null)
            }
        }

        val recorder = Recorder.Builder()
            .setQualitySelector(
                QualitySelector.fromOrderedList(listOf(Quality.FHD, Quality.HD, Quality.SD))
            )
            .build()
        val video = VideoCapture.withOutput(recorder)
        // 录像会话不吃 HDR 扩展 selector（两者互斥），就按当前朝向取普通那颗
        val selector = if (lensFacing == CameraCharacteristics.LENS_FACING_FRONT) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }
        try {
            provider.unbindAll()
            // 把同一个 Preview 一起绑进来：补录这一秒多取景器照样有画面，不会整块黑掉。
            // Preview + VideoCapture 是官方支持的组合，跟拍照分辨率没有关系。
            val preview = previewUseCase
            if (preview != null) {
                provider.bindToLifecycle(this, selector, preview, video)
            } else {
                provider.bindToLifecycle(this, selector, video)
            }
        } catch (t: Throwable) {
            // 这颗镜头绑不上录像（少数机型会），这张就当普通照片，别让用户白等
            toast(getString(R.string.camera_live_failed))
            finish(false)
            return
        }

        val pending = runCatching {
            recorder.prepareRecording(this, FileOutputOptions.Builder(out).build())
        }.getOrNull()
        if (pending == null) {
            toast(getString(R.string.camera_live_failed))
            finish(false)
            return
        }
        val recording = runCatching {
            // 有麦克风权限就带上声音：实况是「一张图 + 一小段带声音的录像」，
            // 哑的那一段在相册里播出来和系统相机拍的完全不一样。
            // 权限被拒、或者麦克风正被别的 App 占着，都不拦这一张——最多录成无声。
            //
            // camera-video 1.3.4 只有这个无参的 withAudioEnabled()（带 executor/回调的
            // 那个重载要 1.4 才有），所以拿不到音频轨状态：被通话占着时它会静音录，
            // 那张实况照样成片，只是没声。
            val ready = if (hasAudioPermission()) {
                runCatching { pending.withAudioEnabled() }.getOrDefault(pending)
            } else {
                pending
            }
            ready.start(
                ContextCompat.getMainExecutor(this),
                // CameraX 的 start() 要的是 androidx 那个 Consumer（不是 java.util.function）
                androidx.core.util.Consumer<VideoRecordEvent> { event ->
                    if (event is VideoRecordEvent.Finalize) finish(!event.hasError())
                }
            )
        }.getOrNull()
        if (recording == null) {
            toast(getString(R.string.camera_live_failed))
            finish(false)
            return
        }
        binding.shutter.postDelayed({ runCatching { recording.stop() } }, LIVE_MS)
    }

    /**
     * 实况录完，把拍照会话接回来。
     *
     * 不走 startCamera()：那个会重建整套用例，镜头清单、变焦档位全归零。
     * 用户刚拉到 2× 对着盘子，一拍实况就弹回 1×，还得再拉一次——这不该是拍实况的代价。
     * 这里只把原来那两个用例重新绑回去，变焦手动还原（重绑后是新的相机会话，默认 1×）。
     *
     * 绑不上（比如扩展 HDR 那一刻被占着）才退回整套重建，宁可让变焦归零，不能留一片黑。
     */
    private fun rebindStillAfterLive(zoom: Float) {
        val provider = cameraProvider
        val preview = previewUseCase
        val capture = imageCapture
        if (provider == null || preview == null || capture == null) {
            startCamera()
            return
        }
        val front = lensFacing == CameraCharacteristics.LENS_FACING_FRONT
        val selector = if (front) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            extensionHdrSelector() ?: CameraSelector.DEFAULT_BACK_CAMERA
        }
        val ok = runCatching {
            provider.unbindAll()
            camera = provider.bindToLifecycle(this, selector, preview, capture)
            capture.targetRotation = lastRotation
            applyFlashMode()
            bindExposure()
            if (zoom > 0f) camera?.cameraControl?.setZoomRatio(zoom)
        }.isSuccess
        if (!ok) startCamera()
    }

    /** 补录这一两秒给个明确状态：chip 换成「实况录制中」，不然画面停一下会以为卡了。 */
    private fun showLiveRecording(on: Boolean) {
        if (on) {
            binding.liveButton.setText(R.string.camera_live_recording)
            binding.liveButton.isSelected = true
            binding.liveButton.setTextColor(ContextCompat.getColor(this, R.color.brand))
        } else {
            binding.liveButton.setText(R.string.camera_live)
            syncLiveButton()
        }
    }

    /** 顶栏实况 chip 的样式跟着开关走：开着是品牌橙，关着是次要灰。 */
    private fun syncLiveButton() {
        binding.liveButton.isSelected = livePhoto
        binding.liveButton.setTextColor(
            ContextCompat.getColor(this, if (livePhoto) R.color.brand else R.color.text_secondary)
        )
    }

    /**
     * 开 / 关实况，顺手写进 Prefs —— 下次进相机还是这个样子，不用每次重新开。
     * 关的时候什么都不用拆：补录是按需临时绑的会话，本来就不常驻。
     */
    private fun setLivePhoto(on: Boolean) {
        livePhoto = on
        prefs.livePhoto = on
        syncLiveButton()
        // 开实况就把麦克风要下来：实况那段得有声音，等按快门时才要就来不及了
        if (on && !hasAudioPermission()) {
            requestAudio.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * 把这一张的拍摄参数写进刚出的临时 jpg。
     *
     * ISO / 快门 / 光圈 / 焦距全部取自 Camera2 真正回过的 CaptureResult（见 newCaptureBuilder），
     * 35mm 等效焦距用我们自己枚举到的镜头等效值——这两个数才是相册里那张信息卡要显示的。
     * 位置写的是最近一次定位；没有定位权限就不写，宁可显示"暂无地点信息"也不编坐标。
     */
    private fun tagExif(file: java.io.File, time: Long) {
        val result = lastCaptureResult
        val meta = PhotoExif.Meta(
            iso = result?.get(android.hardware.camera2.CaptureResult.SENSOR_SENSITIVITY),
            exposureNanos = result?.get(android.hardware.camera2.CaptureResult.SENSOR_EXPOSURE_TIME),
            fNumber = result?.get(android.hardware.camera2.CaptureResult.LENS_APERTURE),
            focalLengthMm = result?.get(android.hardware.camera2.CaptureResult.LENS_FOCAL_LENGTH),
            focalLength35mm = currentLensEquiv.roundToInt()
        )
        PhotoExif.tagCapture(file.absolutePath, meta, PhotoExif.lastLocation(), time)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}


