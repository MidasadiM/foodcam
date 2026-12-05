package com.foodcam

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import com.foodcam.databinding.ActivityMainBinding
import com.foodcam.ui.PhotoAdapter
import java.io.File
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
        binding.grid.adapter = adapter

        binding.cameraButton.setOnClickListener {
            startActivity(Intent(this, CameraActivity::class.java))
        }
        binding.importButton.setOnClickListener {
            pickImage.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        io.execute {
            when (val result = PhotoRepository.load(this)) {
                is PhotoRepository.Result.Ok -> main.post {
                    adapter.submitList(result.photos)
                    binding.empty.visibility =
                        if (result.photos.isEmpty()) View.VISIBLE else View.GONE
                    binding.empty.text = getString(R.string.main_empty)
                    binding.count.text = getString(R.string.main_count, result.photos.size)
                }

                is PhotoRepository.Result.Denied -> main.post {
                    adapter.submitList(emptyList())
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
            val file = File(cacheDir, "import_${System.currentTimeMillis()}.jpg")
            val ok = try {
                contentResolver.openInputStream(uri)?.use { input ->
                    file.outputStream().use { output -> input.copyTo(output) }
                }
                file.length() > 0
            } catch (t: Throwable) {
                false
            }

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
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(photo.uri, "image/*")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (t: Throwable) {
            Toast.makeText(this, R.string.main_no_viewer, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }
}
