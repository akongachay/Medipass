package vn.medipass.android

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.widget.ArrayAdapter
import vn.medipass.android.data.HealthRecordEntity
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

class DocumentCaptureActivity : FragmentActivity() {
    private lateinit var ownerEmail: String
    private lateinit var previewView: PreviewView
    private var imageCapture: ImageCapture? = null
    private lateinit var documentTitle: EditText
    private lateinit var documentType: Spinner
    private lateinit var visitDate: EditText
    private lateinit var facilityName: EditText
    private lateinit var diagnosis: EditText
    private lateinit var pageLabel: TextView
    private val pages = mutableListOf<File>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ownerEmail = intent.getStringExtra(EXTRA_OWNER)?.takeIf(String::isNotBlank) ?: run {
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        previewView = PreviewView(this)
        documentTitle = EditText(this).apply {
            hint = "Tên tài liệu"
            setText("Giấy tờ y tế")
        }
        documentType = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@DocumentCaptureActivity,
                android.R.layout.simple_spinner_dropdown_item,
                arrayOf("Đơn thuốc", "Xét nghiệm", "Lần khám", "Tài liệu")
            )
        }
        visitDate = EditText(this).apply {
            hint = "Ngày khám (YYYY-MM-DD)"
            setText(java.time.LocalDate.now().toString())
        }
        facilityName = EditText(this).apply { hint = "Cơ sở khám" }
        diagnosis = EditText(this).apply { hint = "Chẩn đoán / ghi chú" }
        pageLabel = TextView(this).apply { text = "Chưa có trang nào. Có thể chụp nhiều trang rồi lưu thành một PDF." }
        val addPage = Button(this).apply {
            text = "Chụp thêm trang"
            setOnClickListener { capturePage() }
        }
        val save = Button(this).apply {
            text = "Lưu tài liệu đã mã hóa"
            setOnClickListener { saveDocument() }
        }
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 16, 16, 16)
            setBackgroundColor(0xeeffffff.toInt())
            addView(documentTitle)
            addView(documentType)
            addView(visitDate)
            addView(facilityName)
            addView(diagnosis)
            addView(pageLabel)
            addView(addPage)
            addView(save)
        }
        val layout = FrameLayout(this).apply {
            addView(previewView, FrameLayout.LayoutParams(-1, -1))
            addView(controls, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }
        setContentView(layout)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), CAMERA_PERMISSION)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode == CAMERA_PERMISSION && results.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            Toast.makeText(this, "Cần quyền camera để chụp hồ sơ.", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()
            val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setJpegQuality(75)
                .build()
            try {
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture)
            } catch (error: Exception) {
                Toast.makeText(this, "Không mở được camera: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
                finish()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun capturePage() {
        val capture = imageCapture ?: run {
            Toast.makeText(this, "Camera chưa sẵn sàng.", Toast.LENGTH_SHORT).show()
            return
        }
        val temporary = File(cacheDir, "page-${UUID.randomUUID()}.jpg")
        val options = ImageCapture.OutputFileOptions.Builder(temporary).build()
        capture.takePicture(options, ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                pages.add(temporary)
                pageLabel.text = "Đã chụp ${pages.size} trang. Lưu một trang thành ảnh, nhiều trang thành PDF."
                recognizePage(temporary)
            }

            override fun onError(error: ImageCaptureException) {
                temporary.delete()
                Toast.makeText(this@DocumentCaptureActivity, "Chụp ảnh thất bại: ${error.message}", Toast.LENGTH_LONG).show()
            }
        })
    }

    private fun recognizePage(file: File) {
        lifecycleScope.launch(Dispatchers.IO) {
            val bitmap = BitmapFactory.decodeFile(file.absolutePath) ?: return@launch
            try {
                val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                val text = Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0))).text.trim()
                if (text.isNotBlank()) {
                    withContext(Dispatchers.Main) {
                        val current = diagnosis.text.toString().trim()
                        val next = if (current.isBlank()) text else "$current\n$text"
                        diagnosis.setText(next.take(500))
                    }
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@DocumentCaptureActivity, "Không đọc được chữ trên trang này.", Toast.LENGTH_SHORT).show()
                }
            } finally {
                bitmap.recycle()
            }
        }
    }

    private fun saveDocument() {
        val title = documentTitle.text.toString().trim()
        if (title.isBlank()) {
            Toast.makeText(this, "Nhập tên tài liệu.", Toast.LENGTH_SHORT).show()
            return
        }
        val date = visitDate.text.toString().trim()
        try {
            java.time.LocalDate.parse(date)
        } catch (_: java.time.format.DateTimeParseException) {
            Toast.makeText(this, "Ngày khám cần đúng định dạng YYYY-MM-DD.", Toast.LENGTH_SHORT).show()
            return
        }
        if (pages.isEmpty()) {
            Toast.makeText(this, "Hãy chụp ít nhất một trang.", Toast.LENGTH_SHORT).show()
            return
        }
        val type = documentType.selectedItem.toString()
        val id = UUID.randomUUID().toString()
        lifecycleScope.launch {
            try {
                val source = withContext(Dispatchers.IO) { materialize(id) }
                if (source.length() > 5 * 1024 * 1024) {
                    source.delete()
                    Toast.makeText(this@DocumentCaptureActivity, "Tài liệu vượt quá 5 MB.", Toast.LENGTH_LONG).show()
                    return@launch
                }
                withContext(Dispatchers.IO) {
                    val encryptedPath = (application as MediPassApplication).vault.encryptDocument(source, id)
                    (application as MediPassApplication).database.healthRecordDao().insert(
                        HealthRecordEntity(
                            id, title, type,
                            ownerEmail, System.currentTimeMillis(), encryptedPath, null,
                            date, facilityName.text.toString().trim(), diagnosis.text.toString().trim()
                        )
                    )
                }
                pages.forEach { it.delete() }
                pages.clear()
                DocumentSyncWorker.enqueue(this@DocumentCaptureActivity, id)
                setResult(RESULT_OK)
                Toast.makeText(
                    this@DocumentCaptureActivity,
                    "Đã lưu tài liệu mã hóa; ứng dụng sẽ đồng bộ lên server khi có kết nối.",
                    Toast.LENGTH_LONG
                ).show()
                finish()
            } catch (error: Exception) {
                Toast.makeText(this@DocumentCaptureActivity, "Không lưu được tài liệu: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun materialize(id: String): File {
        if (pages.size == 1) return pages.first()
        val document = PdfDocument()
        val destination = File(cacheDir, "capture-$id.pdf")
        try {
            pages.forEachIndexed { index, pageFile ->
                val bitmap = BitmapFactory.decodeFile(pageFile.absolutePath)
                    ?: throw IllegalStateException("Không đọc được trang ${index + 1}.")
                val scaled = scale(bitmap)
                val page = document.startPage(PdfDocument.PageInfo.Builder(scaled.width, scaled.height, index + 1).create())
                page.canvas.drawBitmap(scaled, 0f, 0f, null)
                document.finishPage(page)
                if (scaled !== bitmap) scaled.recycle()
                bitmap.recycle()
            }
            FileOutputStream(destination).use { document.writeTo(it) }
            return destination
        } finally {
            document.close()
        }
    }

    private fun scale(bitmap: Bitmap): Bitmap {
        val maxSide = 1240f
        val factor = minOf(1f, maxSide / bitmap.width, maxSide / bitmap.height)
        if (factor >= 1f) return bitmap
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * factor).toInt().coerceAtLeast(1),
            (bitmap.height * factor).toInt().coerceAtLeast(1),
            true
        )
    }

    companion object {
        const val EXTRA_OWNER = "owner_email"
        private const val CAMERA_PERMISSION = 2201
    }
}
