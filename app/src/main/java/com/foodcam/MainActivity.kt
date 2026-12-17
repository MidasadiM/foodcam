package com.foodcam

import android.content.ComponentCallbacks2
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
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
 *
 * 列表是分页的（滚到底自动接下一页），长按照片进多选、可批量删除。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val adapter = PhotoAdapter(
        onClick = { photo ->
            if (selecting) toggleSelection(photo) else openPhoto(photo)
        },
        onLongClick = { photo -> enterSelection(photo) }
    )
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

    /** 手上这一份列表。分页时往里追加，提交给 adapter 的永远是它的副本。 */
    private val photos = ArrayList<PhotoRepository.Photo>()
    private var hasMore = false
    private var loading = false

    /** 每刷新一次 +1；回来时对不上说明用户已经刷新过，这一批结果丢掉。 */
    private var generation = 0

    private var selecting = false
    private var selected = LinkedHashSet<String>()
    private var batchBusy = false

    /**
     * 多选时的返回键。
     *
     * 以前没注册这个回调，多选状态下侧滑返回会一路把 MainActivity 关掉、直接回桌面，
     * 手上选中的东西全丢——而按所有人的习惯，这一下应该是「取消选中」。
     * 只在 selecting 时启用的好处：没多选时回调不拦截，退出 App 的行为完全不变。
     */
    private val backForSelection = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            Haptics.tick(binding.selectBar)
            exitSelection()
        }
    }

    private val pickImage =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) importAndEdit(uri)
        }

    /**
     * 调色页回来。导入的照片是原地覆盖存盘的，uri 不变、DiffUtil 看不出变化，
     * 所以要拿它带回来的 uri 把缩略图缓存作废，否则主界面还是导入时那张未经调色的缩略图。
     */
    private val editLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                result.data?.getStringExtra(EditActivity.EXTRA_RESULT_URI)?.let {
                    adapter.invalidate(Uri.parse(it))
                }
            }
        }

    /** 看图页里「再调色」覆盖了原图：回来拿 uri 作废那一格缓存并重读。 */
    private val viewerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                val raw = result.data?.getStringExtra(EditActivity.EXTRA_RESULT_URI)
                if (raw != null) {
                    adapter.invalidate(Uri.parse(raw))
                    refresh()
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 返回键/侧滑：多选时先退出多选（renderSelection 里按 selecting 开关）
        onBackPressedDispatcher.addCallback(this, backForSelection)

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
        Press.attach(binding.settingsButton, 0.9f)

        binding.settingsButton.setOnClickListener {
            Haptics.tick(binding.settingsButton)
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.selectCancel.setOnClickListener {
            Haptics.tick(binding.selectCancel)
            exitSelection()
        }
        binding.selectDelete.setOnClickListener {
            Haptics.tick(binding.selectDelete)
            confirmDeleteSelected()
        }
        Press.attach(binding.selectCancel, 0.94f)
        Press.attach(binding.selectDelete, 0.94f)
        Press.attach(binding.selectFilter, 0.94f)
        Press.attach(binding.selectShare, 0.94f)
        binding.selectFilter.setOnClickListener {
            Haptics.tick(binding.selectFilter)
            confirmBatchFilter()
        }
        binding.selectShare.setOnClickListener {
            Haptics.tick(binding.selectShare)
            if (selected.isEmpty()) {
                toast(getString(R.string.selection_none))
            } else {
                val uris = selected.map { Uri.parse(it) }
                Share.sendMultiple(
                    this,
                    uris,
                    getString(R.string.share_multi_chooser, uris.size)
                )
            }
        }

        // 滚到底自动接下一页：不再"只列最近 300 张"，老照片也能翻到
        binding.grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0) return
                val lm = recyclerView.layoutManager as? GridLayoutManager ?: return
                if (lm.findLastVisibleItemPosition() >= adapter.itemCount - 6) loadMore()
            }
        })

        // 长按「食光」进关于页（软件更新也在里面）——设置页之外的第二条路，留着不冲突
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
            val newer = UpdateChecker.isNewer(release.version, BuildConfig.VERSION_NAME)
            val mismatch = !newer && UpdateChecker.shouldReinstallArtifact(
                release.version,
                BuildConfig.VERSION_NAME,
                release.sha256,
                UpdateChecker.installedSha256(applicationContext)
            )
            if (!newer && !mismatch) return@execute
            main.post {
                if (isFinishing || isDestroyed) return@post
                val title = if (newer) {
                    getString(R.string.update_auto_found, release.tag)
                } else {
                    getString(R.string.update_auto_reinstall_title, release.tag)
                }
                val message = if (newer) {
                    release.notes.ifBlank { null }
                } else {
                    getString(R.string.update_auto_reinstall_message)
                }
                AlertDialog.Builder(this)
                    .setTitle(title)
                    .setMessage(message)
                    .setPositiveButton(R.string.update_auto_go) { _, _ ->
                        startActivity(Intent(this, UpdateActivity::class.java))
                    }
                    .setNegativeButton(R.string.update_auto_later, null)
                    .show()
            }
        }
    }

    /** 重新读第一页 + 总数。删完照片、从拍摄页回来都走这里。 */
    private fun refresh() {
        val gen = ++generation
        loading = true
        io.execute {
            val page = PhotoRepository.loadPage(this, 0, PAGE_SIZE)
            val total = PhotoRepository.count(this)
            main.post {
                if (gen != generation || isFinishing || isDestroyed) return@post
                loading = false
                if (page is PhotoRepository.Result.Denied) {
                    photos.clear()
                    hasMore = false
                    adapter.submitList(emptyList())
                    binding.empty.visibility = View.VISIBLE
                    binding.empty.text = getString(R.string.main_denied)
                    binding.count.text = getString(R.string.main_count, 0)
                    exitSelection()
                    return@post
                }
                val list = (page as PhotoRepository.Result.Ok)
                photos.clear()
                photos.addAll(list.photos)
                hasMore = list.hasMore
                adapter.submitList(photos.toList())

                // 删掉的、别处删掉的照片要从选中集合里剔掉，否则删完还会剩一个"幽灵选中"
                val alive = photos.map { it.uri.toString() }.toSet()
                if (selected.retainAll(alive) && selected.isEmpty()) {
                    exitSelection()
                } else {
                    renderSelection()
                }

                binding.empty.visibility = if (photos.isEmpty()) View.VISIBLE else View.GONE
                binding.empty.text = getString(R.string.main_empty)
                binding.count.text = getString(R.string.main_count, total)
                Prefs(applicationContext).lastPhotoCount = total
            }
        }
    }

    /** 接下一页。总数里已经有的，不重复读。 */
    private fun loadMore() {
        if (loading || !hasMore) return
        loading = true
        val gen = generation
        val offset = photos.size
        io.execute {
            val page = PhotoRepository.loadPage(this, offset, PAGE_SIZE)
            main.post {
                if (gen != generation || isFinishing || isDestroyed) return@post
                loading = false
                if (page !is PhotoRepository.Result.Ok) {
                    hasMore = false
                    return@post
                }
                if (page.photos.isEmpty()) {
                    hasMore = false
                    return@post
                }
                // 去重兜底：万一某台设备的 MediaStore 不理 OFFSET，下一页会把上一页又给一遍，
                // 不去重就会越滚越多重复格子
                val known = photos.mapTo(HashSet()) { it.uri }
                val fresh = page.photos.filter { it.uri !in known }
                photos.addAll(fresh)
                hasMore = page.hasMore && fresh.isNotEmpty()
                adapter.submitList(photos.toList())
            }
        }
    }

    // ---------- 多选 ----------

    private fun enterSelection(photo: PhotoRepository.Photo) {
        if (selecting) return
        Haptics.click(binding.grid)
        selecting = true
        selected.clear()
        selected.add(photo.uri.toString())
        renderSelection()
    }

    private fun toggleSelection(photo: PhotoRepository.Photo) {
        Haptics.tick(binding.grid)
        val key = photo.uri.toString()
        if (!selected.remove(key)) selected.add(key)
        // 全取消掉就等于退出多选，不用再点一次「取消」
        if (selected.isEmpty()) exitSelection() else renderSelection()
    }

    private fun exitSelection() {
        selecting = false
        selected.clear()
        renderSelection()
    }

    private fun renderSelection() {
        binding.selectBar.visibility = if (selecting) View.VISIBLE else View.GONE
        binding.selectCount.text = getString(R.string.selection_count, selected.size)
        adapter.setSelection(selecting, selected.toSet())
        // 只有多选时才把返回键接管掉；退出多选立刻交还，返回键恢复"退出 App"
        backForSelection.isEnabled = selecting
    }

    // ---------- 批量套滤镜 ----------

    /** 选中若干张后，挑一档滤镜一次性全部套上（原地覆盖，不新建）。 */
    private fun confirmBatchFilter() {
        if (batchBusy) {
            toast(getString(R.string.selection_filter_busy))
            return
        }
        if (selected.isEmpty()) {
            toast(getString(R.string.selection_none))
            return
        }
        val p = Prefs(this)
        val presets = FoodPreset.ordered(p.favoritePresets(), p.recentPresets())
        val favs = p.favoritePresets().toSet()
        val labels = presets.map { if (it.id in favs) "★ ${it.label}" else it.label }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.selection_filter_title, selected.size))
            .setItems(labels) { _, which ->
                applyBatchFilter(presets[which], selected.toList())
            }
            .setNegativeButton(R.string.selection_cancel, null)
            .show()
    }

    private fun applyBatchFilter(preset: FoodPreset, uris: List<String>) {
        if (batchBusy) return
        batchBusy = true
        val prefs = Prefs(this)
        val adjust = ColorPipeline.blend(preset.adjust, prefs.strength / 100f).copy(
            sharpen = ColorPipeline.SHARPEN_MAX * prefs.sharpenPercent / 100f
        )
        toast(getString(R.string.selection_filter_applying, uris.size))
        io.execute {
            var done = 0
            var failed = 0
            for (raw in uris) {
                val uri = Uri.parse(raw)
                val ok = runCatching { applyFilterToUri(uri, adjust) }.getOrDefault(false)
                if (ok) done++ else failed++
            }
            main.post {
                if (isFinishing || isDestroyed) return@post
                batchBusy = false
                if (done > 0) Haptics.strong(binding.selectFilter)
                if (done > 0) toast(getString(R.string.selection_filter_done, done))
                if (failed > 0) toast(getString(R.string.selection_filter_failed, failed))
                // 原地覆盖 uri 没变，缓存里的旧缩略图要逐张作废
                for (raw in uris) adapter.invalidate(Uri.parse(raw))
                exitSelection()
                refresh()
            }
        }
    }

    /** 单张：拷到临时文件 → 解码（含 EXIF 转正）→ 套滤镜 → 原条目覆盖 → 删临时文件。 */
    private fun applyFilterToUri(uri: Uri, adjust: ColorPipeline.Adjust): Boolean {
        val tmp = TempFiles.newImport(this)
        try {
            val copied = runCatching {
                contentResolver.openInputStream(uri)?.use { input ->
                    tmp.outputStream().use { output -> input.copyTo(output) }
                }
                tmp.length() > 0
            }.getOrDefault(false)
            if (!copied) return false

            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(tmp.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
            var sample = 1
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            while (longest / (sample * 2) >= 4096) sample *= 2
            val decoded = android.graphics.BitmapFactory.decodeFile(
                tmp.absolutePath,
                android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
            ) ?: return false

            // EXIF 方向转正统一走 ImageTransforms
            val oriented = ImageTransforms.applyExif(decoded, tmp.absolutePath)
            val source = if (oriented !== decoded) {
                decoded.recycle()
                oriented
            } else {
                decoded
            }
            val out = ColorPipeline.apply(source, adjust)
            source.recycle()
            val ok = ImageStore.overwrite(applicationContext, uri, out, tmp.absolutePath, Prefs(applicationContext).stripPrivateExif)
            out.recycle()
            return ok
        } finally {
            TempFiles.delete(tmp)
        }
    }

    private fun confirmDeleteSelected() {
        if (selected.isEmpty()) {
            toast(getString(R.string.selection_none))
            return
        }
        val count = selected.size
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.selection_delete_title, count))
            .setMessage(getString(R.string.selection_delete_msg))
            .setNegativeButton(getString(R.string.selection_cancel), null)
            .setPositiveButton(getString(R.string.selection_delete)) { _, _ ->
                deleteSelected(selected.toList())
            }
            .show()
    }

    private fun deleteSelected(uris: List<String>) {
        io.execute {
            var removed = 0
            var failed = 0
            for (raw in uris) {
                val ok = runCatching {
                    contentResolver.delete(Uri.parse(raw), null, null)
                }.getOrDefault(0)
                if (ok > 0) removed++ else failed++
            }
            main.post {
                if (isFinishing || isDestroyed) return@post
                if (removed > 0) {
                    Haptics.strong(binding.selectDelete)
                    toast(getString(R.string.selection_deleted, removed))
                }
                if (failed > 0) toast(getString(R.string.selection_delete_failed, failed))
                exitSelection()
                refresh()
            }
        }
    }

    /**
     * 系统选择器给的 URI 是临时授权，先复制一份到 cache 再进调色页。
     * 一是跨页面稳，二是 EditActivity 只认文件路径，不用改。
     */
    /**
     * 用户从系统选择器挑了一张：先原样收进 Pictures/食光（从此它就是"我的照片"，
     * 在调色页点取消也还在），再复制一份到 cache 交给调色页，存盘时覆盖相册那条。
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

            if (!ok) {
                TempFiles.delete(file)
                main.post {
                    Toast.makeText(this, R.string.main_import_failed, Toast.LENGTH_SHORT).show()
                }
                return@execute
            }

            // 原始字节直接入库，不重编码（像素和 EXIF 都不动）
            val inLibrary = ImageStore.importFromFile(
                this,
                file,
                ImageStore.newDisplayName(this)
            )

            main.post {
                if (isFinishing || isDestroyed) {
                    TempFiles.delete(file)
                    return@post
                }
                editLauncher.launch(
                    Intent(this, EditActivity::class.java)
                        .putExtra(EditActivity.EXTRA_PATH, file.absolutePath)
                        .putExtra(EditActivity.EXTRA_REPLACE_URI, inLibrary?.toString())
                )
            }
        }
    }

    private fun openPhoto(photo: PhotoRepository.Photo) {
        Haptics.tick(binding.grid)
        // 应用内看图：捏合放大、删除、再调色。以前这里是 ACTION_VIEW，把人送去系统看图应用
        val position = adapter.currentList.indexOf(photo)
        viewerLauncher.launch(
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

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        /** 自动检查更新的最小间隔：24 小时。 */
        const val CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000

        /** 每页多少张。3 列网格，一屏十来行，120 张够滚几屏。 */
        const val PAGE_SIZE = 120
    }
}