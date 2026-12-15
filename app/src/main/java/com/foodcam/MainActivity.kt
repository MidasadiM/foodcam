package com.foodcam

import android.content.ComponentCallbacks2
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import com.foodcam.databinding.ActivityMainBinding
import com.foodcam.ui.PhotoAdapter
import java.util.concurrent.Executors

/**
 * 主界面：先看自己拍过的，再决定拍不拍。
 *
 * 读不到相册时只显示空状态，不申请 READ_MEDIA_IMAGES，也不崩。
 *
 * "选张照片"走系统照片选择器（Photo Picker）：用户点哪张就只给那一张的读权限，
 * 不需要声明任何存储权限，跟这个 App 的权限模型一致。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val adapter = PhotoAdapter { photo -> openPhoto(photo) }
    private val io = Executors.newSingleThreadExecutor()

    /**
     * 启动清扫（临时文件 + MediaStore 里的半截记录）单独一个线程。
     *
     * 以前它和相册查询共用一个单线程池，而 MediaStore 的 delete 挺慢，
     * 结果每次冷启动都要先等清扫跑完才轮到查相册——表现就是「先空一片，过一会儿才出来」。
     * 清扫不着急，扔到另一条线程去，相册查询立刻能开始。
     */
    private val upkeep = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private val pickImage =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) importAndEdit(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.grid.layoutManager = GridLayoutManager(this, 3)
        // 格子是固定正方形，高度不随内容变，告诉 RecyclerView 省掉一次重排
        binding.grid.setHasFixedSize(true)
        binding.grid.adapter = adapter

        // 冷启动先不显示空状态：查询是异步的，默认可见的话会先闪一下
        // 「还没有照片」，有照片的时候尤其难看
        binding.empty.visibility = View.GONE

        // 上次拍完记下的张数先顶上：查询回来之前读数条不至于是空的，
        // 真查到了再用新数字覆盖（绝大多数时候两者一样，看不出替换）
        val cachedCount = Prefs(this).lastPhotoCount
        if (cachedCount >= 0) {
            binding.count.text = getString(R.string.main_count, cachedCount)
        }

        binding.cameraButton.setOnClickListener {
            Haptics.click(binding.cameraButton)
            // 相机从这颗圆按钮里"长"出来（见 Transitions.expand）：
            // 拍摄页要等相机绑上才有画面，用遮罩顶住这段空窗，看起来是连续的
            Transitions.expand(
                this,
                binding.cameraButton,
                ContextCompat.getColor(this, R.color.surface)
            ) {
                startActivity(Intent(this, CameraActivity::class.java))
            }
        }
        binding.importButton.setOnClickListener {
            Haptics.click(binding.importButton)
            pickImage.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        }
        Press.attach(binding.cameraButton, 0.9f)
        Press.attach(binding.importButton)

        // 长按「食光」进关于页（软件更新也在里面）
        binding.appTitle.setOnLongClickListener {
            Haptics.strong(binding.appTitle)
            startActivity(Intent(this, AboutActivity::class.java))
            true
        }

        if (Prefs(this).autoCheckUpdate) maybePromptUpdate()

        // 上次要是拍到一半进程被杀，cache 和 MediaStore pending 记录都可能残留
        upkeep.execute {
            TempFiles.sweep(applicationContext)
            ImageStore.sweepStalePending(applicationContext)
        }
    }

    override fun onResume() {
        super.onResume()
        // 从拍摄页回来时把展开时那块遮罩摘掉，不然整页还被它盖着
        Transitions.clear(this)
        refresh()
    }

    /**
     * 启动时静默查一次正式版，有新版本才弹一句「去更新」。
     * 查不到（没网、被限流）就当没这回事，不打扰人——相机 App 一进门就报错最烦。
     */
    private fun maybePromptUpdate() {
        // 一天最多查一次：每次冷启动都打 GitHub API 会撞上未登录的 60 次/小时限流，
        // 撞上以后就是静默失败，反而永远查不到。手动检查不受这个限制（在更新页里）。
        val prefs = Prefs(this)
        val now = System.currentTimeMillis()
        if (now - prefs.lastUpdateCheckAt < CHECK_INTERVAL_MS) return
        prefs.lastUpdateCheckAt = now

        // 走 upkeep 而不是 io：这是网络请求，和相册查询共用线程会把首页拖慢
        upkeep.execute {
            val release = runCatching { UpdateChecker.latest() }.getOrNull() ?: return@execute
            if (!UpdateChecker.isNewer(release.version, BuildConfig.VERSION_NAME)) return@execute
            main.post {
                if (isFinishing || isDestroyed) return@post
                AlertDialog.Builder(this)
                    .setTitle(getString(R.string.update_auto_found, release.tag))
                    .setMessage(release.notes.ifBlank { null })
                    .setPositiveButton(R.string.update_auto_go) { _, _ ->
                        startActivity(Intent(this, UpdateActivity::class.java))
                    }
                    .setNegativeButton(R.string.update_auto_later, null)
                    .show()
            }
        }
    }

    private fun refresh() {
        io.execute {
            when (val result = PhotoRepository.load(this)) {
                is PhotoRepository.Result.Ok -> {
                    val photos = result.photos
                    val total = result.total
                    // 张数记下来，下次冷启动第一帧就有数，不用等查询
                    Prefs(applicationContext).lastPhotoCount = total
                    main.post {
                        // 是否相同交给 DiffUtil：它按 URI 认同一张图，再比较照片内容；
                        // List 引用每次都是新的，不能用来跳过提交。
                        adapter.submitList(photos)
                        binding.empty.visibility =
                            if (photos.isEmpty()) View.VISIBLE else View.GONE
                        binding.empty.text = getString(R.string.main_empty)
                        // 网格只列最近 limit 张，数字却按真实张数报，看着像丢图——
                        // 超了就明说只列了最近多少张
                        binding.count.text =
                            if (total > photos.size) {
                                getString(R.string.main_count_partial, total, photos.size)
                            } else {
                                getString(R.string.main_count, total)
                            }
                    }
                }

                is PhotoRepository.Result.Denied -> main.post {
                    if (adapter.currentList.isNotEmpty()) {
                        adapter.submitList(emptyList())
                    }
                    binding.empty.visibility = View.VISIBLE
                    binding.empty.text = getString(R.string.main_denied)
                    binding.count.text = getString(R.string.main_count, 0)
                }
            }
        }
    }

    /**
     * 系统选择器给的 URI 是临时授权，先复制一份到 cache 再进调色页。
     * 一是跨页面稳，二是 EditActivity 只认文件路径，不用改。
     */
    private fun importAndEdit(uri: Uri) {
        io.execute {
            val file = TempFiles.newImport(this)
            val ok = try {
                contentResolver.openInputStream(uri)?.use { input ->
                    file.outputStream().use { output -> input.copyTo(output) }
                }
                file.length() > 0
            } catch (t: Throwable) {
                false
            }
            if (!ok) TempFiles.delete(file)

            main.post {
                if (ok) {
                    startActivity(
                        Intent(this, EditActivity::class.java)
                            .putExtra(EditActivity.EXTRA_PATH, file.absolutePath)
                    )
                } else {
                    Toast.makeText(this, R.string.main_import_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun openPhoto(photo: PhotoRepository.Photo) {
        Haptics.tick(binding.grid)
        // 应用内看图：捏合放大、删除、再调色。以前这里是 ACTION_VIEW，把人送去系统看图应用
        val position = adapter.currentList.indexOf(photo)
        startActivity(
            Intent(this, PhotoViewerActivity::class.java)
                .putExtra(PhotoViewerActivity.EXTRA_URI, photo.uri.toString())
                .putExtra(PhotoViewerActivity.EXTRA_INDEX, position)
                .putExtra(PhotoViewerActivity.EXTRA_TOTAL, adapter.itemCount)
        )
    }

    override fun onDestroy() {
        io.shutdownNow()
        upkeep.shutdownNow()
        // 缩略图线程池和缓存都挂在 adapter 上，Activity 走了要一起收
        adapter.shutdown()
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            adapter.trimCache()
        }
    }

    private companion object {
        /** 自动检查更新的最小间隔：24 小时。 */
        const val CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000
    }
}
