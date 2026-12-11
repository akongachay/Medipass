package vn.medipass.android

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.Toast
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
        val capture = Button(this).apply {
            text = "Chụp và lưu mã hóa"
            setOnClickListener { captureDocument() }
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
            addView(capture)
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

    private fun captureDocument() {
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
        val type = documentType.selectedItem.toString()
        val capture = imageCapture ?: run {
            Toast.makeText(this, "Camera chưa sẵn sàng.", Toast.LENGTH_SHORT).show()
            return
        }
        val id = UUID.randomUUID().toString()
        val temporary = File(cacheDir, "capture-$id.jpg")
        val options = ImageCapture.OutputFileOptions.Builder(temporary).build()
        capture.takePicture(options, ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            val encryptedPath = (application as MediPassApplication).vault.encryptDocument(temporary, id)
                            (application as MediPassApplication).database.healthRecordDao().insert(
                                HealthRecordEntity(
                                    id, title, type,
                                    ownerEmail, System.currentTimeMillis(), encryptedPath, null,
                                    date, facilityName.text.toString().trim(), diagnosis.text.toString().trim()
                                )
                            )
                        }
                        DocumentSyncWorker.enqueue(this@DocumentCaptureActivity, id)
                        setResult(RESULT_OK)
                        Toast.makeText(
                            this@DocumentCaptureActivity,
                            "Đã lưu ảnh mã hóa; ứng dụng sẽ đồng bộ lên server khi có kết nối.",
                            Toast.LENGTH_LONG
                        ).show()
                        finish()
                    } catch (error: Exception) {
                        val deleted = !temporary.exists() || temporary.delete()
                        val cleanupMessage = if (deleted) "" else " Không xóa được ảnh tạm chưa mã hóa."
                        Toast.makeText(this@DocumentCaptureActivity, "Không lưu được ảnh: ${error.localizedMessage}.$cleanupMessage", Toast.LENGTH_LONG).show()
                    }

                }
            }

            override fun onError(error: ImageCaptureException) {
                temporary.delete()
                Toast.makeText(this@DocumentCaptureActivity, "Chụp ảnh thất bại: ${error.message}", Toast.LENGTH_LONG).show()
            }
        })
    }

    companion object {
        const val EXTRA_OWNER = "owner_email"
        private const val CAMERA_PERMISSION = 2201
    }
}
