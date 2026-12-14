package vn.medipass.android

import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.TimePickerDialog
import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.util.Base64
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.setPadding
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.HttpException
import vn.medipass.android.api.AccountSummary
import vn.medipass.android.api.AccessEvent
import vn.medipass.android.api.ApiRecord
import vn.medipass.android.api.ContributionInput
import vn.medipass.android.api.CurrentUser
import vn.medipass.android.api.DoctorContribution
import vn.medipass.android.api.ExtensionInput
import vn.medipass.android.api.HealthDocument
import vn.medipass.android.api.MediPassApi
import vn.medipass.android.api.OtpInput
import vn.medipass.android.api.PasswordResetInput
import vn.medipass.android.api.PatientProfile
import vn.medipass.android.api.ProfileInput
import vn.medipass.android.api.ReasonInput
import vn.medipass.android.api.ReviewInput
import vn.medipass.android.api.Reminder
import vn.medipass.android.api.ReminderInput
import vn.medipass.android.api.ShareInput
import vn.medipass.android.api.ShareResponse
import vn.medipass.android.api.ShareSession
import vn.medipass.android.api.SecurityAlert
import vn.medipass.android.data.HealthRecordEntity
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Calendar
import java.time.LocalDate
import java.time.ZoneId
import android.provider.OpenableColumns

class MainActivity : FragmentActivity() {
    private val app: MediPassApplication get() = application as MediPassApplication
    private val api: MediPassApi get() = app.api
    private lateinit var page: LinearLayout
    private var currentUser: CurrentUser? = null
    private var selectedLicenseUri: Uri? = null
    private var licenseSelectionLabel: TextView? = null
    private var pendingExport: File? = null
    private var liveUpdates: Job? = null
    private val knownShareRequests = mutableSetOf<String>()
    private val knownDoctorActiveShares = mutableSetOf<String>()
    private val knownSecurityAlerts = mutableSetOf<Long>()
    private var activeSharedDialog: AlertDialog? = null
    private val pushUpdateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val kind = intent?.getStringExtra(MediPassMessagingService.EXTRA_KIND).orEmpty()
            val role = roleOf(currentUser)
            when {
                role == "PATIENT" && kind.startsWith("SHARE") -> showPatient()
                role == "DOCTOR" && kind.startsWith("SHARE") -> {
                    if (kind == "SHARE_REVOKED") {
                        activeSharedDialog?.dismiss()
                        activeSharedDialog = null
                        message("Quyền xem hồ sơ vừa bị bệnh nhân thu hồi.")
                    }
                    showDoctor()
                }
            }
        }
    }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val documentCapture = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) showPatient()
    }

    private val licensePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        selectedLicenseUri = uri
        licenseSelectionLabel?.text = if (uri == null) "Chưa chọn giấy phép" else "Đã chọn: ${displayName(uri)}"
    }

    private val exportPicker = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val file = pendingExport
        pendingExport = null
        if (uri == null) {
            file?.delete()
        } else if (file != null) {
            try {
                val output = contentResolver.openOutputStream(uri)
                    ?: throw IllegalStateException("Không thể tạo tệp xuất.")
                file.inputStream().use { input -> output.use { input.copyTo(it) } }
                message("Đã lưu bản xuất dữ liệu.")
            } catch (error: Exception) {
                message("Không lưu được bản xuất: ${errorText(error)}")
            } finally {
                if (file.exists() && !file.delete()) message("Không thể xóa bản xuất tạm khỏi thiết bị.")
            }
        }
    }

    private val scannerResult = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val raw = result.data?.getStringExtra(QrScannerActivity.EXTRA_TOKEN).orEmpty().trim()
        val token = if ('#' in raw) raw.substringAfter('#').trim() else raw
        if (result.resultCode == RESULT_OK && token.isNotBlank()) {
            lifecycleScope.launch {
                runApiAction("Đang kiểm tra mã QR…") {
                    val response = api.scanShare(api.csrf().token, mapOf("token" to token))
                    showDoctor()
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Đã gửi yêu cầu xem hồ sơ")
                        .setMessage(
                            "Bệnh nhân: ${response.patient}\n" +
                                "Bác sĩ: ${response.doctorName} · ${response.doctorFacility}\n\n" +
                                "Mã đối chiếu: ${response.verificationCode}\n" +
                                "Hãy đọc mã này để bệnh nhân xác nhận. Yêu cầu tự hết hạn sau 10 phút."
                        )
                        .setPositiveButton("Đã hiểu", null)
                        .show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        ContextCompat.registerReceiver(
            this,
            pushUpdateReceiver,
            IntentFilter(MediPassMessagingService.ACTION_MEDIPASS_PUSH),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        renderLogin()
    }

    override fun onDestroy() {
        unregisterReceiver(pushUpdateReceiver)
        activeSharedDialog?.dismiss()
        activeSharedDialog = null
        liveUpdates?.cancel()
        pendingExport?.delete()
        pendingExport = null
        super.onDestroy()
    }

    private fun renderLogin() {
        page = newPage()
        val email = EditText(this).apply {
            hint = "Email"
            inputType = InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        }
        val password = EditText(this).apply {
            hint = "Mật khẩu"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        page.addView(label("MediPass", 30, true))
        page.addView(label("Sổ sức khỏe cá nhân · Chia sẻ QR có kiểm soát", 14))
        page.addView(spacer(22))
        page.addView(email, fieldLayout())
        page.addView(password, fieldLayout())
        page.addView(actionButton("Đăng nhập", true) { login(email.text.toString(), password.text.toString()) })
        page.addView(actionButton("Tạo tài khoản mới", false) { registrationDialog() })
        page.addView(actionButton("Quên mật khẩu", false) { passwordResetDialog() })
        page.addView(label("Kết nối API: ${BuildConfig.API_BASE_URL}", 11))
    }

    private fun login(email: String, password: String) {
        lifecycleScope.launch {
            runApiAction("Đang đăng nhập…") {
                api.csrf()
                api.login(email, password, api.csrf().token)
                currentUser = api.currentUser()
                routeCurrentUser()
                if (currentUser?.consentWithdrawn == false) {
                    try {
                        val csrf = api.csrf().token
                        api.registerDevice(csrf, app.deviceIdentity.registration())
                        api.reportDeviceSignals(csrf, DeviceRiskSignals.current())
                        if (FirebaseApp.getApps(this@MainActivity).isEmpty()) {
                            message("FCM chưa được cấu hình; thông báo sẽ chỉ cập nhật khi ứng dụng đang mở.")
                        } else {
                            FirebaseMessaging.getInstance().token
                                .addOnSuccessListener { token -> PushTokenWorker.enqueue(this@MainActivity, token) }
                                .addOnFailureListener { error ->
                                    message("Không lấy được mã thông báo push: ${errorText(error)}")
                                }
                        }
                    } catch (error: Exception) {
                        message("Đăng nhập thành công nhưng chưa đăng ký được thiết bị tin cậy: ${errorText(error)}")
                    }
                }
            }
        }
    }

    private fun routeCurrentUser() {
            val user = currentUser ?: throw IllegalStateException("Không tìm thấy tài khoản hiện tại.")
            if (user.consentWithdrawn) {
                showConsentWithdrawn()
                return
            }
            when (roleOf(user)) {
                "PATIENT" -> showPatient()
                "DOCTOR" -> showDoctor()
                "ADMIN" -> showAdmin()
                else -> throw IllegalStateException("Tài khoản chưa có vai trò được hỗ trợ.")
            }
        }

    private fun showConsentWithdrawn() {
            liveUpdates?.cancel()
            page = newPage()
            page.addView(label("MediPass · Đồng ý đã được rút lại", 24, true))
            page.addView(label(
                "Các phiên chia sẻ đã bị thu hồi. Hồ sơ không còn được xử lý; bạn vẫn có thể tải bản sao, đồng ý lại hoặc xóa tài khoản và dữ liệu vĩnh viễn.",
                14
            ))
            page.addView(actionButton("Xuất dữ liệu tài khoản", true) { exportAccount() })
            page.addView(actionButton("Đồng ý lại và tiếp tục sử dụng", false) {
                DeviceSecurity.authenticate(this, "Xác thực để đồng ý xử lý dữ liệu") { authenticated, failure ->
                    if (authenticated) lifecycleScope.launch {
                        runApiAction("Đang cập nhật lựa chọn…") {
                            api.acceptConsent(api.csrf().token)
                            currentUser = currentUser?.copy(consentWithdrawn = false)
                            routeCurrentUser()
                        }
                    } else if (failure != null) {
                        message(failure)
                    }
                }
            })
            page.addView(actionButton("Xóa tài khoản và dữ liệu vĩnh viễn", false) { confirmPermanentDeletion() })
            page.addView(actionButton("Đăng xuất", false) {
                lifecycleScope.launch {
                    try {
                        api.logout(api.csrf().token)
                    } catch (_: Exception) {
                        message("Không thể kết thúc phiên phía máy chủ; đã xóa trạng thái trên ứng dụng.")
                    }
                    api.clearLocalSession()
                    currentUser = null
                    renderLogin()
                }
            })
        }

    private fun exportAccount() {
            lifecycleScope.launch {
                runApiAction("Đang chuẩn bị bản xuất…") {
                    val response = api.exportAccount()
                    if (!response.isSuccessful) throw IllegalStateException("Không xuất được dữ liệu (HTTP ${response.code()}).")
                    val exportFile = File(cacheDir, "medipass-export-${java.util.UUID.randomUUID()}.zip")
                    try {
                        withContext(Dispatchers.IO) {
                            val body = response.body() ?: throw IllegalStateException("Bản xuất dữ liệu rỗng.")
                            body.byteStream().use { input -> exportFile.outputStream().use { input.copyTo(it) } }
                        }
                    } catch (error: Exception) {
                        exportFile.delete()
                        throw error
                    }
                    pendingExport = exportFile
                    exportPicker.launch("medipass-export.zip")
                }
            }
        }

    private fun withdrawConsent() {
            AlertDialog.Builder(this)
                .setTitle("Rút lại đồng ý xử lý dữ liệu?")
                .setMessage("Quyền chia sẻ đang mở sẽ bị thu hồi. Sau đó bạn chỉ có thể xuất dữ liệu, đồng ý lại hoặc xóa tài khoản.")
                .setNegativeButton("Hủy", null)
                .setPositiveButton("Rút lại đồng ý") { _, _ ->
                    DeviceSecurity.authenticate(this, "Xác thực để rút lại đồng ý") { authenticated, failure ->
                        if (authenticated) lifecycleScope.launch {
                            runApiAction("Đang thu hồi quyền chia sẻ…") {
                                api.withdrawConsent(api.csrf().token)
                                currentUser = currentUser?.copy(consentWithdrawn = true)
                                showConsentWithdrawn()
                                try {
                                    withContext(Dispatchers.IO) { app.eraseLocalHealthData() }
                                } catch (error: Exception) {
                                    message("Đồng ý đã được rút trên máy chủ, nhưng chưa thể xóa dữ liệu mã hóa trên thiết bị: ${errorText(error)}")
                                }
                            }
                        } else if (failure != null) {
                            message(failure)
                        }
                    }
                }
                .show()
        }

    private fun confirmPermanentDeletion() {
            val confirmation = EditText(this).apply {
                hint = "Nhập XOA để xác nhận"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            }
            AlertDialog.Builder(this)
                .setTitle("Xóa vĩnh viễn tài khoản và dữ liệu?")
                .setMessage("Thao tác này không thể hoàn tác. Hồ sơ, ảnh, lời nhắc, phiên chia sẻ và thông tin tài khoản trên máy chủ sẽ bị xóa.")
                .setView(confirmation)
                .setNegativeButton("Hủy", null)
                .setPositiveButton("Xóa vĩnh viễn") { _, _ ->
                    if (confirmation.text.toString().trim() != "XOA") {
                        message("Nhập chính xác XOA để xác nhận.")
                        return@setPositiveButton
                    }
                    DeviceSecurity.authenticate(this, "Xác thực để xóa dữ liệu vĩnh viễn") { authenticated, failure ->
                        if (authenticated) lifecycleScope.launch {
                            runApiAction("Đang xóa dữ liệu…") {
                                api.permanentlyDeleteAccount(api.csrf().token)
                                api.clearLocalSession()
                                liveUpdates?.cancel()
                                knownShareRequests.clear()
                                knownSecurityAlerts.clear()
                                currentUser = null
                                renderLogin()
                                try {
                                    withContext(Dispatchers.IO) { app.eraseLocalHealthData() }
                                } catch (error: Exception) {
                                    message("Tài khoản đã bị xóa trên máy chủ, nhưng chưa thể xóa dữ liệu mã hóa trên thiết bị: ${errorText(error)}")
                                }
                            }
                        } else if (failure != null) {
                            message(failure)
                        }
                    }
                }
                .show()
        }

    private fun showPatient() {
        liveUpdates?.cancel()
        page = newPage()
        addHeader(page, "Bệnh nhân")
        page.addView(actionButton("Thêm hồ sơ hoặc đơn thuốc", true) { addRecordDialog() })
        page.addView(actionButton("Hồ sơ tóm tắt", false) { openProfileEditor() })
        page.addView(actionButton("Nhật ký truy cập", false) { showActivityDialog() })
        page.addView(actionButton("Thêm nhắc thuốc / tái khám", false) { addReminderDialog() })
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            page.addView(actionButton("Bật thông báo lời nhắc", false) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            })
        }
        page.addView(actionButton("Chụp giấy tờ bằng camera", false) {
            documentCapture.launch(android.content.Intent(this, DocumentCaptureActivity::class.java)
                .putExtra(DocumentCaptureActivity.EXTRA_OWNER, currentUser?.email))
        })
        page.addView(actionButton("Tạo phiên chia sẻ QR", false) { createShareDialog() })
        page.addView(actionButton("Làm mới dữ liệu và yêu cầu", false) { showPatient() })
        page.addView(label("Hồ sơ trên máy đã mã hóa", 18, true))
        val localContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(localContainer)
        page.addView(label("Hồ sơ đồng bộ từ máy chủ", 18, true))
        val filterRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val typeFilter = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("Tất cả loại"))
        }
        val timeFilter = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Mọi thời điểm", "30 ngày", "90 ngày", "12 tháng"))
        }
        filterRow.addView(typeFilter, LinearLayout.LayoutParams(0, -2, 1f))
        filterRow.addView(timeFilter, LinearLayout.LayoutParams(0, -2, 1f))
        page.addView(filterRow)
        val remoteContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(remoteContainer)
        val documentsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(documentsContainer)
        page.addView(label("Nhắc thuốc và tái khám", 18, true))
        val remindersContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(remindersContainer)
        page.addView(label("Ghi chú / đơn thuốc cần duyệt", 18, true))
        val contributionsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(contributionsContainer)
        page.addView(label("Phiên chia sẻ", 18, true))
        val revokeAllButton = actionButton("Thu hồi tất cả phiên đang mở", false) { revokeAllShares() }.apply {
            visibility = View.GONE
        }
        page.addView(revokeAllButton)
        val sharesContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sharesContainer.tag = "patient-shares"
        page.addView(sharesContainer)

        lifecycleScope.launch {
            requestNotificationPermissionIfNeeded()
            val owner = currentUser?.email.orEmpty()
            val unassignedCount = withContext(Dispatchers.IO) {
                app.database.healthRecordDao().countUnassigned()
            }
            val localRecords = withContext(Dispatchers.IO) { app.database.healthRecordDao().list(owner) }
            localContainer.removeAllViews()
            if (unassignedCount > 0) {
                localContainer.addView(label(
                    "$unassignedCount tài liệu từ phiên bản cũ chưa gắn tài khoản; chúng đang bị ẩn và chưa đồng bộ.",
                    13
                ))
                localContainer.addView(actionButton("Gắn tài liệu cũ với tài khoản này", false) {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Gắn tài liệu cũ?")
                        .setMessage(
                            "Chỉ tiếp tục nếu bạn chắc chắn các tài liệu cũ trên thiết bị thuộc tài khoản ${currentUser?.email}. " +
                                "Nếu không, hãy hủy; chúng sẽ tiếp tục bị ẩn."
                        )
                        .setNegativeButton("Hủy", null)
                        .setPositiveButton("Gắn tài liệu") { _, _ ->
                            lifecycleScope.launch {
                                try {
                                    withContext(Dispatchers.IO) {
                                        app.database.healthRecordDao().assignUnassignedToOwner(owner)
                                    }
                                    showPatient()
                                } catch (error: Exception) {
                                    message("Không thể gắn tài liệu cũ: ${errorText(error)}")
                                }
                            }
                        }
                        .show()
                })
            }
            if (localRecords.isEmpty()) localContainer.addView(label("Chưa có tài liệu trên thiết bị.", 13))
            localRecords.forEach {
                localContainer.addView(recordCard(it))
                if (it.serverDocumentId == null && !it.encryptedFilePath.isNullOrBlank()) {
                    DocumentSyncWorker.enqueue(this@MainActivity, it.id)
                }
            }

            try {
                val remoteRecords = api.records()
                val typeOptions = listOf("Tất cả loại") + remoteRecords.map { it.type }.distinct().sorted()
                typeFilter.adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, typeOptions)
                fun renderFilteredRecords() {
                    remoteContainer.removeAllViews()
                    val selectedType = typeFilter.selectedItem?.toString()
                    val days = when (timeFilter.selectedItemPosition) {
                        1 -> 30L
                        2 -> 90L
                        3 -> 365L
                        else -> null
                    }
                    val after = days?.let { Instant.now().minusSeconds(it * 86400L) }
                    val filtered = remoteRecords.filter { record ->
                        (selectedType == null || selectedType == "Tất cả loại" || record.type == selectedType) &&
                            (after == null || parseRecordDate(record.date)?.isAfter(after) == true)
                    }
                    filtered.forEach { remoteContainer.addView(recordCard(it)) }
                    if (filtered.isEmpty()) remoteContainer.addView(label("Không có hồ sơ phù hợp bộ lọc.", 13))
                }
                val recordFilterListener = object : android.widget.AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) =
                        renderFilteredRecords()
                    override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
                }
                typeFilter.onItemSelectedListener = recordFilterListener
                timeFilter.onItemSelectedListener = recordFilterListener
                renderFilteredRecords()
                val remoteDocuments = api.documents()
                remoteDocuments.forEach { documentsContainer.addView(documentCard(it)) }
                if (remoteRecords.isEmpty() && remoteDocuments.isEmpty()) {
                    remoteContainer.addView(label("Chưa có hồ sơ trên máy chủ.", 13))
                }
                val reminders = api.reminders()
                reminders.forEach { reminder ->
                    ReminderScheduler.schedule(this@MainActivity, reminder)
                    remindersContainer.addView(reminderCard(reminder))
                }
                if (reminders.isEmpty()) remindersContainer.addView(label("Chưa có lời nhắc.", 13))
                val contributions = api.contributions()
                contributions.forEach { contributionsContainer.addView(contributionCard(it)) }
                if (contributions.isEmpty()) contributionsContainer.addView(label("Chưa có nội dung bác sĩ gửi.", 13))
                val sessions = api.patientShares()
                if (sessions.isEmpty()) sharesContainer.addView(label("Chưa có phiên chia sẻ.", 13))
                sessions.forEach { sharesContainer.addView(patientShareCard(it)) }
                val hasRevocable = sessions.any { effectiveStatus(it) in setOf("AWAITING_SCAN", "PENDING_APPROVAL", "ACTIVE") }
                revokeAllButton.visibility = if (hasRevocable) View.VISIBLE else View.GONE
                knownShareRequests.clear()
                knownShareRequests.addAll(sessions.filter { effectiveStatus(it) == "PENDING_APPROVAL" }.map { it.id })
                startPatientSharePolling(revokeAllButton)
            } catch (error: Exception) {
                remoteContainer.addView(label("Không tải được dữ liệu API: ${errorText(error)}", 13))
                sharesContainer.addView(label("Không tải được phiên chia sẻ.", 13))
            }
        }
    }

    private fun showDoctor() {
        liveUpdates?.cancel()
        page = newPage()
        addHeader(page, "Bác sĩ")
        page.addView(actionButton("Quét mã QR bằng camera", true) {
            scannerResult.launch(android.content.Intent(this, QrScannerActivity::class.java))
        })
        page.addView(actionButton("Làm mới danh sách phiên", false) { showDoctor() })
        page.addView(label("Phiên chia sẻ của bạn", 18, true))
        val sessionsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(sessionsContainer)
        lifecycleScope.launch {
            try {
                val sessions = api.doctorShares(includeHistory = true)
                renderDoctorSessions(sessionsContainer, sessions)
                knownDoctorActiveShares.clear()
                knownDoctorActiveShares.addAll(sessions.filter { effectiveStatus(it) == "ACTIVE" }.map { it.id })
                startDoctorSharePolling(sessionsContainer)
            } catch (error: Exception) {
                sessionsContainer.addView(label("Không tải được phiên: ${errorText(error)}", 13))
            }
        }
        page.addView(label("Tài khoản bác sĩ cần được máy chủ cấp quyền. Quét QR chỉ gửi yêu cầu; bệnh nhân phải duyệt trước khi đọc hồ sơ.", 12))
    }

    private fun renderDoctorSessions(container: LinearLayout, sessions: List<ShareSession>) {
        container.removeAllViews()
        if (sessions.isEmpty()) {
            container.addView(label("Chưa có phiên chia sẻ nào.", 13))
            return
        }
        sessions.forEach { session ->
            val st = effectiveStatus(session)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(14)
                setBackgroundColor(Color.WHITE)
            }
            val statusLabel = when (st) {
                "ACTIVE" -> "Đang hiệu lực · ${remainingTimeText(session.expiresAt)}"
                "PENDING_APPROVAL" -> "Đang chờ bệnh nhân duyệt"
                "REVOKED" -> "Đã bị bệnh nhân thu hồi"
                "DENIED" -> "Bệnh nhân đã từ chối"
                "EXPIRED" -> "Đã hết hạn"
                else -> st
            }
            card.addView(label("${session.owner} · $statusLabel", 14, true))
            card.addView(label("Phạm vi: ${session.scopes.joinToString()}", 12))
            if (session.maxViews != null) {
                card.addView(label("Lượt xem: ${session.viewCount}/${session.maxViews}", 12))
            }
            if (st == "PENDING_APPROVAL") {
                if (!session.verificationCode.isNullOrBlank()) {
                    card.addView(label("Mã đối chiếu với bệnh nhân: ${session.verificationCode}", 14, true))
                }
                if (!session.approvalExpiresAt.isNullOrBlank()) {
                    card.addView(label("Hết hạn duyệt lúc ${shortTimeText(session.approvalExpiresAt)}", 12))
                }
            }
            if ((st == "REVOKED" || st == "DENIED") && !session.decisionReason.isNullOrBlank()) {
                card.addView(label("Lý do: ${session.decisionReason}", 12))
            }
            if (st == "ACTIVE") {
                card.addView(actionButton("Mở hồ sơ", true) {
                    lifecycleScope.launch {
                        runApiAction("Đang tải hồ sơ…") {
                            showSharedHealth(session)
                        }
                    }
                })
                if (session.allowDoctorNotes) {
                    card.addView(actionButton("Gửi ghi chú / đơn thuốc", false) {
                        contributeDialog(session)
                    })
                }
                if (session.extensionRequestedMinutes != null) {
                    card.addView(label("Đang chờ bệnh nhân duyệt gia hạn +${session.extensionRequestedMinutes} phút.", 12))
                } else {
                    val extRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                    extRow.addView(actionButton("Gia hạn +15p", false) {
                        requestExtension(session.id, 15, container)
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    extRow.addView(actionButton("Gia hạn +30p", false) {
                        requestExtension(session.id, 30, container)
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    card.addView(extRow)
                }
            }
            container.addView(card)
            container.addView(spacer(8))
        }
    }

    private fun requestExtension(shareId: String, minutes: Int, container: LinearLayout) {
        lifecycleScope.launch {
            runApiAction("Đang gửi yêu cầu gia hạn…") {
                api.requestShareExtension(api.csrf().token, shareId, ExtensionInput(minutes))
                message("Đã gửi yêu cầu gia hạn +$minutes phút đến bệnh nhân.")
                val sessions = api.doctorShares(includeHistory = true)
                renderDoctorSessions(container, sessions)
            }
        }
    }

    private fun startDoctorSharePolling(container: LinearLayout) {
        liveUpdates?.cancel()
        liveUpdates = lifecycleScope.launch {
            while (isActive) {
                delay(10_000)
                try {
                    val sessions = api.doctorShares(includeHistory = true)
                    val currentlyActive = sessions.filter { effectiveStatus(it) == "ACTIVE" }.map { it.id }.toSet()
                    val revokedNow = knownDoctorActiveShares.any { id ->
                        sessions.firstOrNull { it.id == id }?.let { effectiveStatus(it) == "REVOKED" } == true
                    }
                    if (revokedNow) {
                        postPrivateNotification(
                            4200,
                            "Quyền xem hồ sơ đã bị thu hồi",
                            "Bệnh nhân vừa thu hồi quyền truy cập hồ sơ của bạn."
                        )
                        message("Bệnh nhân đã thu hồi quyền xem hồ sơ.")
                    }
                    knownDoctorActiveShares.clear()
                    knownDoctorActiveShares.addAll(currentlyActive)
                    container.post { renderDoctorSessions(container, sessions) }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    // Ignore transient network failures during background doctor poll
                }
            }
        }
    }

    private fun showAdmin() {
        liveUpdates?.cancel()
        page = newPage()
        addHeader(page, "Quản trị")
        page.addView(label("Duyệt hồ sơ hành nghề, khóa/mở tài khoản và xử lý yêu cầu đóng tài khoản. Quản trị không được xem hồ sơ sức khỏe.", 14))
        page.addView(actionButton("Làm mới danh sách tài khoản", false) { showAdmin() })
        page.addView(label("Cảnh báo bảo mật", 18, true))
        val alertsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(alertsContainer)
        page.addView(label("Tài khoản cần xử lý", 18, true))
        val accountsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(accountsContainer)
        page.addView(actionButton("Kiểm tra toàn vẹn nhật ký HMAC", true) {
            lifecycleScope.launch {
                runApiAction("Đang kiểm tra nhật ký…") {
                    val result = api.verifyAudit()
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Kết quả kiểm tra")
                        .setMessage(if (result.valid) "Nhật ký hợp lệ (${result.events} sự kiện)." else "Phát hiện nhật ký không hợp lệ.")
                        .setPositiveButton("Đóng", null)
                        .show()
                }
            }
        })
        lifecycleScope.launch {
            runApiAction("Đang tải tài khoản…") {
                val accounts = api.adminAccounts()
                if (accounts.isEmpty()) accountsContainer.addView(label("Chưa có tài khoản.", 13))
                accounts.forEach { accountsContainer.addView(adminAccountCard(it)) }
            }
        }
        lifecycleScope.launch {
            runApiAction("Đang tải cảnh báo…") {
                requestNotificationPermissionIfNeeded()
                val alerts = api.securityAlerts()
                alertsContainer.removeAllViews()
                alerts.filterNot { it.acknowledged }.forEach { alertsContainer.addView(securityAlertCard(it)) }
                if (alertsContainer.childCount == 0) alertsContainer.addView(label("Không có cảnh báo đang chờ.", 13))
                knownSecurityAlerts.clear()
                knownSecurityAlerts.addAll(alerts.map { it.id })
                startAdminAlertPolling(alertsContainer)
            }
        }
    }

    private fun startPatientSharePolling(revokeAllButton: Button? = null) {
        liveUpdates?.cancel()
        val container = page.findViewWithTag<LinearLayout>("patient-shares")
        liveUpdates = lifecycleScope.launch {
            while (isActive) {
                delay(15_000)
                try {
                    val sessions = api.patientShares()
                    val pending = sessions.filter { effectiveStatus(it) == "PENDING_APPROVAL" }
                    val newRequests = pending.filter { knownShareRequests.add(it.id) }
                    if (newRequests.isNotEmpty()) {
                        postPrivateNotification(
                            4100,
                            "Yêu cầu chia sẻ hồ sơ",
                            "Có bác sĩ đang chờ bạn xác nhận trong MediPass."
                        )
                    }
                    container?.post {
                        container.removeAllViews()
                        if (sessions.isEmpty()) container.addView(label("Chưa có phiên chia sẻ.", 13))
                        sessions.forEach { container.addView(patientShareCard(it)) }
                        val hasRevocable = sessions.any { effectiveStatus(it) in setOf("AWAITING_SCAN", "PENDING_APPROVAL", "ACTIVE") }
                        revokeAllButton?.visibility = if (hasRevocable) View.VISIBLE else View.GONE
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    if (error is HttpException && error.code() == 401) {
                        message("Phiên đăng nhập hết hạn; hãy đăng nhập lại để nhận yêu cầu chia sẻ.")
                        return@launch
                    }
                    message("Chưa thể cập nhật yêu cầu chia sẻ: ${errorText(error)}")
                }
            }
        }
    }

    private fun startAdminAlertPolling(container: LinearLayout) {
        liveUpdates?.cancel()
        liveUpdates = lifecycleScope.launch {
            while (isActive) {
                delay(30_000)
                try {
                    val alerts = api.securityAlerts()
                    val newAlerts = alerts.filter { !it.acknowledged && knownSecurityAlerts.add(it.id) }
                    if (newAlerts.isNotEmpty()) {
                        newAlerts.forEach { alert ->
                            postPrivateNotification(
                                (5000L + alert.id).toInt(),
                                "Cảnh báo bảo mật MediPass",
                                "Có sự kiện bảo mật mới cần quản trị viên xem."
                            )
                        }
                        container.post {
                            container.removeAllViews()
                            alerts.filterNot { it.acknowledged }.forEach {
                                container.addView(securityAlertCard(it))
                            }
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    message("Chưa thể cập nhật cảnh báo: ${errorText(error)}")
                }
            }
        }
    }

    private fun securityAlertCard(alert: SecurityAlert): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12)
            setBackgroundColor(Color.WHITE)
            addView(label("${alert.severity} · ${alert.category} · ${alert.occurrences} lần", 14, true))
            addView(label("${alert.description}\nNguồn: ${alert.source}\nGần nhất: ${alert.lastSeenAt}", 12))
            addView(actionButton("Đã xử lý", false) {
                lifecycleScope.launch {
                    runApiAction("Đang cập nhật cảnh báo…") {
                        api.acknowledgeSecurityAlert(api.csrf().token, alert.id)
                        showAdmin()
                    }
                }
            })
        }

    private fun showActivityDialog() {
        lifecycleScope.launch {
            runApiAction("Đang tải nhật ký truy cập…") {
                val events = api.activity()
                val body = events.asReversed().joinToString("\n\n") { event ->
                    "${event.at}\n${auditActionName(event.action)} · ${event.actor}\n" +
                        "Đối tượng: ${event.resource}\nThiết bị: ${event.device}"
                }.ifBlank { "Chưa có hoạt động truy cập được ghi nhận." }
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Nhật ký truy cập")
                    .setMessage(body)
                    .setPositiveButton("Đóng", null)
                    .show()
            }
        }
    }

    private fun auditActionName(action: String): String = when (action) {
        "SHARED_RECORDS_READ" -> "Bác sĩ xem hồ sơ"
        "SHARED_PROFILE_READ" -> "Bác sĩ xem hồ sơ tóm tắt"
        "SHARED_DOCUMENTS_LIST" -> "Bác sĩ xem danh sách tài liệu"
        "SHARED_DOCUMENT_READ" -> "Bác sĩ xem tài liệu"
        "SHARE_SCAN_REQUEST" -> "Bác sĩ quét mã QR"
        "SHARE_APPROVE" -> "Bệnh nhân duyệt yêu cầu"
        "SHARE_DENY" -> "Bệnh nhân từ chối yêu cầu"
        "SHARE_REVOKE" -> "Bệnh nhân thu hồi quyền"
        "SHARE_REVOKE_ALL" -> "Bệnh nhân thu hồi tất cả phiên"
        "SHARE_QR_REGENERATED" -> "Tạo lại mã QR"
        "SHARE_EXTENSION_REQUESTED" -> "Bác sĩ xin gia hạn"
        "SHARE_EXTENSION_APPROVED" -> "Bệnh nhân duyệt gia hạn"
        "SHARE_EXTENSION_DENIED" -> "Bệnh nhân từ chối gia hạn"
        else -> action
    }

    private fun postPrivateNotification(id: Int, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel("medipass_security", "MediPass security", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val notification = NotificationCompat.Builder(this, "medipass_security")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .build()
        if (Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            NotificationManagerCompat.from(this).notify(id, notification)
        }
    }

    private fun addHeader(target: LinearLayout, role: String) {
        target.addView(label("MediPass", 27, true))
        target.addView(label("${currentUser?.email.orEmpty()} · $role", 13))
        if (role == "Bệnh nhân" || role == "Bác sĩ") {
            target.addView(actionButton("Yêu cầu đóng tài khoản", false) { requestAccountClosure() })
            target.addView(actionButton("Xuất dữ liệu tài khoản", false) { exportAccount() })
            target.addView(actionButton("Rút lại đồng ý xử lý dữ liệu", false) { withdrawConsent() })
            target.addView(actionButton("Xóa tài khoản và dữ liệu vĩnh viễn", false) { confirmPermanentDeletion() })
        }
        target.addView(actionButton("Đăng xuất", false) {
            lifecycleScope.launch {
                try {
                    unregisterCurrentPushToken()
                    api.logout(api.csrf().token)
                } catch (error: Exception) {
                    message("Không thể kết thúc phiên phía máy chủ; phiên cục bộ đã được xóa: ${errorText(error)}")
                }
                api.clearLocalSession()
                liveUpdates?.cancel()
                knownShareRequests.clear()
                knownSecurityAlerts.clear()
                currentUser = null
                renderLogin()
            }
        })
        target.addView(spacer(10))
    }

    private suspend fun unregisterCurrentPushToken() {
        try {
            api.removePushToken(
                api.csrf().token,
                mapOf("deviceId" to app.deviceIdentity.id)
            )
        } catch (error: Exception) {
            message("Không thể gỡ mã push của thiết bị khỏi máy chủ: ${errorText(error)}")
        }
    }

    private fun registrationDialog() {
                    selectedLicenseUri = null
                    val name = EditText(this).apply { hint = "Họ và tên"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS }
                    val email = EditText(this).apply { hint = "Email"; inputType = InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS }
                    val password = EditText(this).apply {
                        hint = "Mật khẩu (ít nhất 12 ký tự, có chữ hoa/thường và số)"
                        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    }
                    val accountType = Spinner(this).apply {
                        adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("Bệnh nhân", "Bác sĩ"))
                    }
                    val facilityName = EditText(this).apply { hint = "Tên cơ sở khám / bệnh viện" }
                    val licenseNumber = EditText(this).apply { hint = "Số chứng chỉ hành nghề" }
                    val privacyConsent = CheckBox(this).apply {
                        text = "Tôi đồng ý với chính sách quyền riêng tư 2026-12-11-v1: MediPass xử lý thông tin tài khoản và hồ sơ sức khỏe để cung cấp chức năng quản lý hồ sơ, nhắc thuốc/tái khám và chia sẻ dữ liệu với bác sĩ chỉ sau khi bạn duyệt. Bạn có thể xuất dữ liệu, rút lại đồng ý hoặc xóa tài khoản trong ứng dụng."
                    }
                    licenseSelectionLabel = label("Chưa chọn giấy phép", 12)
                    val selectDocument = actionButton("Chọn ảnh hoặc PDF giấy phép", false) {
                        licensePicker.launch("*/*")
                    }
                    val form = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(20)
                        addView(name)
                        addView(email)
                        addView(password)
                        addView(accountType)
                        addView(facilityName)
                        addView(licenseNumber)
                        addView(selectDocument)
                        addView(licenseSelectionLabel)
                        addView(privacyConsent)
                        addView(label("Bác sĩ cần xác minh email và chờ quản trị viên duyệt giấy phép trước khi đăng nhập.", 12))
                    }
                    fun updateDoctorFields() {
                        val isDoctor = accountType.selectedItemPosition == 1
                        facilityName.visibility = if (isDoctor) View.VISIBLE else View.GONE
                        licenseNumber.visibility = if (isDoctor) View.VISIBLE else View.GONE
                        selectDocument.visibility = if (isDoctor) View.VISIBLE else View.GONE
                        licenseSelectionLabel?.visibility = if (isDoctor) View.VISIBLE else View.GONE
                    }
                    accountType.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                        override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) =
                            updateDoctorFields()
                        override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
                    }
                    updateDoctorFields()

                    AlertDialog.Builder(this)
                        .setTitle("Đăng ký MediPass")
                        .setView(form)
                        .setNegativeButton("Hủy", null)
                        .setPositiveButton("Gửi mã xác minh") { _, _ ->
                            val address = email.text.toString().trim()
                            if (name.text.isBlank() || address.isBlank()) {
                                message("Nhập họ tên và email.")
                                return@setPositiveButton
                            }
                            if (!privacyConsent.isChecked) {
                                message("Cần xác nhận đồng ý xử lý dữ liệu để đăng ký.")
                                return@setPositiveButton
                            }
                            if (accountType.selectedItemPosition == 1 &&
                                (facilityName.text.isBlank() || licenseNumber.text.isBlank() || selectedLicenseUri == null)) {
                                message("Bác sĩ cần nhập cơ sở khám, số chứng chỉ và đính kèm giấy phép.")
                                return@setPositiveButton
                            }
                            lifecycleScope.launch {
                                runApiAction("Đang gửi mã OTP…") {
                                    val fields = mutableMapOf<String, okhttp3.RequestBody>()
                                    fields["email"] = fieldBody(address)
                                    fields["password"] = fieldBody(password.text.toString())
                                    fields["fullName"] = fieldBody(name.text.toString())
                                    fields["accountType"] = fieldBody(if (accountType.selectedItemPosition == 1) "DOCTOR" else "PATIENT")
                                    fields["privacyConsent"] = fieldBody("true")
                                    var documentPart: MultipartBody.Part? = null
                                    if (accountType.selectedItemPosition == 1) {
                                        fields["facilityName"] = fieldBody(facilityName.text.toString().trim())
                                        fields["licenseNumber"] = fieldBody(licenseNumber.text.toString())
                                        documentPart = licensePart(selectedLicenseUri!!)
                                    }
                                    api.register(api.csrf().token, fields, documentPart)
                                    otpVerificationDialog(address)
                                }
                            }
                        }
                        .show()
                }

    private fun otpVerificationDialog(email: String) {
                    val code = EditText(this).apply {
                        hint = "Mã OTP 6 chữ số"
                        inputType = InputType.TYPE_CLASS_NUMBER
                    }
                    AlertDialog.Builder(this)
                        .setTitle("Xác minh email")
                        .setMessage("Nhập mã vừa gửi đến $email. Mã hết hạn sau 10 phút.")
                        .setView(code)
                        .setNeutralButton("Gửi lại mã") { _, _ ->
                            lifecycleScope.launch {
                                runApiAction("Đang gửi lại mã…") {
                                    api.resendRegistration(api.csrf().token, mapOf("email" to email))
                                    otpVerificationDialog(email)
                                }
                            }
                        }
                        .setNegativeButton("Hủy", null)
                        .setPositiveButton("Xác minh") { _, _ ->
                            lifecycleScope.launch {
                                runApiAction("Đang xác minh…") {
                                    val response = api.verifyRegistration(api.csrf().token, OtpInput(email, code.text.toString().trim()))
                                    message(response.message)
                                    renderLogin()
                                }
                            }
                        }
                        .show()
                }

    private fun passwordResetDialog() {
                    val email = EditText(this).apply {
                        hint = "Email đã đăng ký"
                        inputType = InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                    }
                    AlertDialog.Builder(this)
                        .setTitle("Khôi phục mật khẩu")
                        .setView(email)
                        .setNegativeButton("Hủy", null)
                        .setPositiveButton("Gửi mã OTP") { _, _ ->
                            val address = email.text.toString().trim()
                            lifecycleScope.launch {
                                runApiAction("Đang yêu cầu khôi phục…") {
                                    api.startPasswordReset(api.csrf().token, mapOf("email" to address))
                                    passwordResetCodeDialog(address)
                                }
                            }
                        }
                        .show()
                }

    private fun passwordResetCodeDialog(email: String) {
                    val code = EditText(this).apply { hint = "Mã OTP 6 chữ số"; inputType = InputType.TYPE_CLASS_NUMBER }
                    val newPassword = EditText(this).apply {
                        hint = "Mật khẩu mới (12+ ký tự, chữ hoa/thường và số)"
                        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    }
                    val form = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(20)
                        addView(code)
                        addView(newPassword)
                    }
                    AlertDialog.Builder(this)
                        .setTitle("Đặt mật khẩu mới")
                        .setView(form)
                        .setNegativeButton("Hủy", null)
                        .setPositiveButton("Cập nhật") { _, _ ->
                            lifecycleScope.launch {
                                runApiAction("Đang cập nhật mật khẩu…") {
                                    val result = api.completePasswordReset(
                                        api.csrf().token,
                                        PasswordResetInput(email, code.text.toString().trim(), newPassword.text.toString())
                                    )
                                    message(result.message)
                                }
                            }
                        }
                        .show()
                }

    private fun requestAccountClosure() {
                    AlertDialog.Builder(this)
                        .setTitle("Yêu cầu đóng tài khoản?")
                        .setMessage("Tài khoản sẽ bị khóa đăng nhập ngay; quản trị viên cần xác nhận yêu cầu. Dữ liệu y tế không tự động bị xóa.")
                        .setNegativeButton("Hủy", null)
                        .setPositiveButton("Gửi yêu cầu") { _, _ ->
                            lifecycleScope.launch {
                                runApiAction("Đang gửi yêu cầu…") {
                                    unregisterCurrentPushToken()
                                    api.requestAccountClosure(api.csrf().token)
                                    api.clearLocalSession()
                                    currentUser = null
                                    renderLogin()
                                }
                            }
                        }
                        .show()
                }

    private fun adminAccountCard(account: AccountSummary): View {
                    val card = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(14)
                        setBackgroundColor(Color.WHITE)
                        addView(label("${account.fullName} · ${account.role}", 14, true))
                        addView(label("${account.email}\nTrạng thái: ${account.status}", 12))
                        if (!account.facilityName.isNullOrBlank()) {
                            addView(label("Cơ sở: ${account.facilityName}", 12))
                        }
                        if (!account.licenseNumber.isNullOrBlank()) {
                            addView(label("Chứng chỉ: ${account.licenseNumber}\nTệp: ${account.licenseDocumentName.orEmpty()}", 12))
                        }
                        if (!account.reviewNote.isNullOrBlank()) addView(label("Ghi chú: ${account.reviewNote}", 12))
                    }
                    when (account.status) {
                        "PENDING_DOCTOR_REVIEW" -> {
                            card.addView(actionButton("Xem giấy phép", false) { viewLicenseDocument(account) })
                            card.addView(actionButton("Duyệt bác sĩ", true) { reviewDoctor(account, approve = true) })
                            card.addView(actionButton("Từ chối hồ sơ", false) { reviewDoctor(account, approve = false) })
                        }
                        "CLOSURE_REQUESTED" -> {
                            card.addView(actionButton("Xác nhận đóng tài khoản", false) { closeAccount(account) })
                            card.addView(actionButton("Từ chối yêu cầu / mở lại", true) { reactivateAccount(account) })
                        }
                        "SUSPENDED", "DOCTOR_REJECTED" ->
                            card.addView(actionButton("Mở lại / yêu cầu duyệt lại", true) { reactivateAccount(account) })
                        "ACTIVE" -> if (account.role != "ADMIN") {
                            card.addView(actionButton("Khóa tài khoản", false) { suspendAccount(account) })
                        }
                    }
                    return card
                }

    private fun reviewDoctor(account: AccountSummary, approve: Boolean) {
                    if (approve) {
                        AlertDialog.Builder(this)
                            .setTitle("Duyệt bác sĩ?")
                            .setMessage("Xác nhận số chứng chỉ và giấy phép của ${account.fullName}.")
                            .setNegativeButton("Hủy", null)
                            .setPositiveButton("Duyệt") { _, _ ->
                                lifecycleScope.launch {
                                    runApiAction("Đang duyệt hồ sơ…") {
                                        api.approveDoctor(api.csrf().token, account.id)
                                        showAdmin()
                                    }
                                }
                            }
                            .show()
                    } else {
                        reasonDialog("Từ chối hồ sơ bác sĩ", "Lý do từ chối") { reason ->
                            lifecycleScope.launch {
                                runApiAction("Đang cập nhật hồ sơ…") {
                                    api.rejectDoctor(api.csrf().token, account.id, ReviewInput(reason))
                                    showAdmin()
                                }
                            }
                        }
                    }
                }

    private fun suspendAccount(account: AccountSummary) {
                    reasonDialog("Khóa ${account.email}", "Lý do khóa") { reason ->
                        lifecycleScope.launch {
                            runApiAction("Đang khóa tài khoản…") {
                                api.suspendAccount(api.csrf().token, account.id, ReviewInput(reason))
                                showAdmin()
                            }
                        }
                    }
                }

    private fun reactivateAccount(account: AccountSummary) {
                    lifecycleScope.launch {
                        runApiAction("Đang mở lại tài khoản…") {
                            api.reactivateAccount(api.csrf().token, account.id)
                            showAdmin()
                        }
                    }
                }

    private fun closeAccount(account: AccountSummary) {
                    AlertDialog.Builder(this)
                        .setTitle("Xác nhận đóng tài khoản?")
                        .setMessage("Tài khoản ${account.email} không thể đăng nhập sau khi đóng. Dữ liệu được giữ lại theo chính sách lưu trữ.")
                        .setNegativeButton("Hủy", null)
                        .setPositiveButton("Đóng tài khoản") { _, _ ->
                            lifecycleScope.launch {
                                runApiAction("Đang đóng tài khoản…") {
                                    api.closeAccount(api.csrf().token, account.id)
                                    showAdmin()
                                }
                            }
                        }
                        .show()
                }

    private fun reasonDialog(title: String, hint: String, onSubmit: (String) -> Unit) {
                    val reason = EditText(this).apply { this.hint = hint }
                    AlertDialog.Builder(this)
                        .setTitle(title)
                        .setView(reason)
                        .setNegativeButton("Hủy", null)
                        .setPositiveButton("Xác nhận") { _, _ ->
                            if (reason.text.isBlank()) message("Nhập lý do.")
                            else onSubmit(reason.text.toString().trim())
                        }
                        .show()
                }

    private fun viewLicenseDocument(account: AccountSummary) {
                    lifecycleScope.launch {
                        runApiAction("Đang tải giấy phép…") {
                            val response = api.licenseDocument(account.id)
                            if (!response.isSuccessful) throw IllegalStateException("Không tải được giấy phép (HTTP ${response.code()}).")
                            val body = response.body() ?: throw IllegalStateException("Tệp giấy phép rỗng.")
                            val bytes = withContext(Dispatchers.IO) { body.bytes() }
                            val mime = response.headers()["Content-Type"]?.substringBefore(';') ?: "application/octet-stream"
                            if (mime.startsWith("image/")) {
                                val bitmap = decodeLicenseImage(bytes)
                                    ?: throw IllegalStateException("Không đọc được ảnh giấy phép.")
                                AlertDialog.Builder(this@MainActivity)
                                    .setTitle(account.licenseDocumentName ?: "Giấy phép hành nghề")
                                    .setView(ImageView(this@MainActivity).apply { setImageBitmap(bitmap); adjustViewBounds = true })
                                    .setPositiveButton("Đóng", null)
                                    .show()
                            } else {
                                val file = withContext(Dispatchers.IO) {
                                    File(cacheDir, "license-${account.id}.pdf").apply { writeBytes(bytes) }
                                }
                                startActivity(android.content.Intent(this@MainActivity, LicensePdfActivity::class.java)
                                    .putExtra(LicensePdfActivity.EXTRA_PATH, file.absolutePath))
                            }
                        }
                    }
                }

    private fun licensePart(uri: Uri): MultipartBody.Part {
                    val mime = contentResolver.getType(uri) ?: "application/octet-stream"
                    val bytes = contentResolver.openInputStream(uri)?.use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > 5 * 1024 * 1024) throw IllegalArgumentException("Tệp giấy phép vượt quá 5 MB.")
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    } ?: throw IllegalStateException("Không đọc được tệp giấy phép.")
                    val body = bytes.toRequestBody(mime.toMediaTypeOrNull())
                    return MultipartBody.Part.createFormData("licenseDocument", displayName(uri), body)
                }

                private fun decodeLicenseImage(bytes: ByteArray): Bitmap? {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                    val options = BitmapFactory.Options()
                    while (bounds.outWidth / options.inSampleSize > 2200
                        || bounds.outHeight / options.inSampleSize > 2200
                        || (bounds.outWidth.toLong() / options.inSampleSize) *
                        (bounds.outHeight.toLong() / options.inSampleSize) > 4_000_000L) {
                        options.inSampleSize *= 2
                    }
                    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                }

    private fun fieldBody(value: String) = value.toRequestBody("text/plain".toMediaTypeOrNull())

    private fun displayName(uri: Uri): String {
                    contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (index >= 0) return cursor.getString(index)
                        }
                    }
                    return "license-document"
                }

    private fun createShareDialog() {
        val scopes = arrayOf("Hồ sơ tóm tắt", "Đơn thuốc", "Ghi chú", "Xét nghiệm", "Lần khám", "Tài liệu")
        val selected = BooleanArray(scopes.size)
        val scopeCheckboxes = mutableListOf<CheckBox>()
        val durations = arrayOf("15 phút", "30 phút", "2 giờ", "1 ngày")
        val durationValues = intArrayOf(15, 30, 120, 1440)
        var durationIndex = 1
        val qrTtls = arrayOf("2 phút", "5 phút", "10 phút")
        val qrTtlValues = intArrayOf(2, 5, 10)
        var qrTtlIndex = 1
        val maxViewLabels = arrayOf("Không giới hạn lượt xem", "Tối đa 1 lượt", "Tối đa 3 lượt", "Tối đa 5 lượt")
        val maxViewValues = arrayOf<Int?>(null, 1, 3, 5)
        var maxViewIndex = 0
        val lookbackLabels = arrayOf("Mọi thời điểm", "3 tháng gần nhất", "6 tháng gần nhất", "12 tháng gần nhất")
        val lookbackValues = arrayOf<Int?>(null, 3, 6, 12)
        var lookbackIndex = 0

        val selectedRecordIds = linkedSetOf<String>()
        val selectedDocumentIds = linkedSetOf<String>()

        val allowDoctorNotes = CheckBox(this).apply {
            text = "Cho phép bác sĩ gửi ghi chú / đơn thuốc để tôi duyệt"
        }
        val durationButton = Button(this).apply { text = "Thời hạn xem (từ lúc duyệt): ${durations[durationIndex]}" }
        val qrTtlButton = Button(this).apply { text = "Thời gian sống mã QR: ${qrTtls[qrTtlIndex]}" }
        val maxViewButton = Button(this).apply { text = "Giới hạn lượt xem: ${maxViewLabels[maxViewIndex]}" }
        val lookbackButton = Button(this).apply { text = "Khoảng thời gian: ${lookbackLabels[lookbackIndex]}" }
        val specificItemsButton = Button(this).apply { text = "Chọn từng bản ghi cụ thể (tất cả theo phạm vi)" }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24)
            addView(label("Chọn loại hồ sơ được chia sẻ", 16, true))
            scopes.forEachIndexed { index, scope ->
                val checkbox = CheckBox(this@MainActivity).apply {
                    text = scope
                    isChecked = index == 1
                    selected[index] = isChecked
                }
                scopeCheckboxes.add(checkbox)
                addView(checkbox)
            }
            addView(durationButton)
            addView(qrTtlButton)
            addView(maxViewButton)
            addView(lookbackButton)
            addView(specificItemsButton)
            addView(allowDoctorNotes)
            addView(label("Bác sĩ chỉ xem được mục đã chọn sau khi bạn duyệt phiên. Thời hạn xem tính từ lúc duyệt.", 12))
        }
        durationButton.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Thời hạn xem (tính từ lúc duyệt)")
                .setSingleChoiceItems(durations, durationIndex) { dialog, which ->
                    durationIndex = which
                    durationButton.text = "Thời hạn xem (từ lúc duyệt): ${durations[which]}"
                    dialog.dismiss()
                }
                .setNegativeButton("Hủy", null)
                .show()
        }
        qrTtlButton.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Thời gian sống của mã QR")
                .setSingleChoiceItems(qrTtls, qrTtlIndex) { dialog, which ->
                    qrTtlIndex = which
                    qrTtlButton.text = "Thời gian sống mã QR: ${qrTtls[which]}"
                    dialog.dismiss()
                }
                .setNegativeButton("Hủy", null)
                .show()
        }
        maxViewButton.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Giới hạn số lượt xem")
                .setSingleChoiceItems(maxViewLabels, maxViewIndex) { dialog, which ->
                    maxViewIndex = which
                    maxViewButton.text = "Giới hạn lượt xem: ${maxViewLabels[which]}"
                    dialog.dismiss()
                }
                .setNegativeButton("Hủy", null)
                .show()
        }
        lookbackButton.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Khoảng thời gian dữ liệu")
                .setSingleChoiceItems(lookbackLabels, lookbackIndex) { dialog, which ->
                    lookbackIndex = which
                    lookbackButton.text = "Khoảng thời gian: ${lookbackLabels[which]}"
                    selectedRecordIds.clear()
                    selectedDocumentIds.clear()
                    specificItemsButton.text = "Chọn từng bản ghi cụ thể (tất cả theo phạm vi)"
                    dialog.dismiss()
                }
                .setNegativeButton("Hủy", null)
                .show()
        }
        specificItemsButton.setOnClickListener {
            val chosenScopes = scopes.filterIndexed { index, _ -> selected[index] }
            if (chosenScopes.isEmpty()) {
                message("Chọn ít nhất một loại hồ sơ trước.")
                return@setOnClickListener
            }
            pickSpecificItemsDialog(chosenScopes, lookbackValues[lookbackIndex], selectedRecordIds, selectedDocumentIds) {
                val total = selectedRecordIds.size + selectedDocumentIds.size
                specificItemsButton.text = if (total == 0) {
                    "Chọn từng bản ghi cụ thể (tất cả theo phạm vi)"
                } else {
                    "Đã chọn $total bản ghi cụ thể (tối đa 50)"
                }
            }
        }
        scopeCheckboxes.forEachIndexed { index, checkbox ->
            checkbox.setOnCheckedChangeListener { _, checked ->
                selected[index] = checked
                selectedRecordIds.clear()
                selectedDocumentIds.clear()
                specificItemsButton.text = "Chọn từng bản ghi cụ thể (tất cả theo phạm vi)"
            }
        }

        AlertDialog.Builder(this)
            .setTitle("Tạo phiên chia sẻ")
            .setView(ScrollView(this).apply { addView(layout) })
            .setNegativeButton("Hủy", null)
            .setPositiveButton("Tiếp tục") { _, _ ->
                val chosenScopes = scopes.filterIndexed { index, _ -> selected[index] }
                if (chosenScopes.isEmpty()) {
                    message("Chọn ít nhất một mục.")
                    return@setPositiveButton
                }
                DeviceSecurity.authenticate(this, "Xác thực để tạo phiên chia sẻ") { authenticated, failure ->
                    if (!authenticated) {
                        if (failure != null) message(failure)
                    } else {
                        lifecycleScope.launch {
                            runApiAction("Đang tạo phiên chia sẻ…") {
                                val response = api.createShare(
                                    api.csrf().token,
                                    ShareInput(
                                        scopes = chosenScopes,
                                        durationMinutes = durationValues[durationIndex],
                                        allowDoctorNotes = allowDoctorNotes.isChecked,
                                        qrTtlMinutes = qrTtlValues[qrTtlIndex],
                                        maxViews = maxViewValues[maxViewIndex],
                                        lookbackMonths = lookbackValues[lookbackIndex],
                                        selectedRecordIds = selectedRecordIds.toList().takeIf { it.isNotEmpty() },
                                        selectedDocumentIds = selectedDocumentIds.toList().takeIf { it.isNotEmpty() }
                                    )
                                )
                                showShareQr(response)
                                showPatient()
                            }
                        }
                    }
                }
            }
            .show()
    }

    private fun pickSpecificItemsDialog(
        chosenScopes: List<String>,
        lookbackMonths: Int?,
        selectedRecordIds: MutableSet<String>,
        selectedDocumentIds: MutableSet<String>,
        onUpdated: () -> Unit
    ) {
        lifecycleScope.launch {
            runApiAction("Đang tải danh sách bản ghi…") {
                val cutoff = lookbackMonths?.let {
                    LocalDate.now().minusMonths(it.toLong()).atStartOfDay(ZoneId.systemDefault()).toInstant()
                }
                val recs = api.records().filter { rec ->
                    chosenScopes.contains(rec.type) &&
                        (cutoff == null || parseRecordDate(rec.date)?.isBefore(cutoff) != true)
                }
                val docs = api.documents().filter { doc ->
                    chosenScopes.contains(doc.type) &&
                        (cutoff == null || parseRecordDate(doc.visitDate ?: doc.createdAt)?.isBefore(cutoff) != true)
                }
                val container = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(20)
                    addView(label("Tích chọn tối đa 50 mục. Bỏ trống tất cả để chia sẻ toàn bộ phạm vi đã chọn.", 12))
                }
                val tempRecs = selectedRecordIds.toMutableSet()
                val tempDocs = selectedDocumentIds.toMutableSet()
                recs.forEach { rec ->
                    val box = CheckBox(this@MainActivity).apply {
                        text = "[Hồ sơ] ${rec.title} · ${rec.type} (${rec.date.orEmpty()})"
                        isChecked = tempRecs.contains(rec.id)
                        setOnCheckedChangeListener { button, checked ->
                            if (checked && tempRecs.size + tempDocs.size >= 50) {
                                button.isChecked = false
                                message("Chỉ được chọn tối đa 50 bản ghi.")
                            } else if (checked) tempRecs.add(rec.id) else tempRecs.remove(rec.id)
                        }
                    }
                    container.addView(box)
                }
                docs.forEach { doc ->
                    val box = CheckBox(this@MainActivity).apply {
                        text = "[Tài liệu] ${doc.title} · ${doc.type} (${doc.visitDate ?: doc.createdAt.take(10)})"
                        isChecked = tempDocs.contains(doc.id)
                        setOnCheckedChangeListener { button, checked ->
                            if (checked && tempRecs.size + tempDocs.size >= 50) {
                                button.isChecked = false
                                message("Chỉ được chọn tối đa 50 bản ghi.")
                            } else if (checked) tempDocs.add(doc.id) else tempDocs.remove(doc.id)
                        }
                    }
                    container.addView(box)
                }
                if (recs.isEmpty() && docs.isEmpty()) {
                    container.addView(label("Không có bản ghi hoặc tài liệu nào phù hợp phạm vi.", 13))
                }
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Chọn bản ghi cụ thể")
                    .setView(ScrollView(this@MainActivity).apply { addView(container) })
                    .setNegativeButton("Hủy", null)
                    .setNeutralButton("Bỏ chọn tất cả") { _, _ ->
                        selectedRecordIds.clear()
                        selectedDocumentIds.clear()
                        onUpdated()
                    }
                    .setPositiveButton("Xong") { _, _ ->
                        selectedRecordIds.clear()
                        selectedRecordIds.addAll(tempRecs)
                        selectedDocumentIds.clear()
                        selectedDocumentIds.addAll(tempDocs)
                        onUpdated()
                    }
                    .show()
            }
        }
    }

    private fun showShareQr(initialShare: ShareResponse) {
        var currentShare = initialShare
        val statusLabel = label("Đang tải đồng hồ…", 16, true).apply {
            gravity = android.view.Gravity.CENTER
        }
        val detailLabel = label(
            "Đưa mã cho bác sĩ quét. Bạn cần duyệt yêu cầu trên thiết bị trước khi hồ sơ được mở.",
            13
        )
        val image = ImageView(this).apply {
            setImageBitmap(decodeQr(currentShare.qrDataUrl) ?: createQr(currentShare.shareUrl.ifBlank { currentShare.token }))
            adjustViewBounds = true
            setPadding(12)
        }
        val regenButton = actionButton("Tạo lại mã QR", true) { }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20)
            addView(detailLabel)
            addView(statusLabel)
            addView(image)
            addView(regenButton)
        }
        var timerJob: Job? = null
        fun startCountdown() {
            timerJob?.cancel()
            image.visibility = View.VISIBLE
            regenButton.visibility = View.GONE
            val expiresAt = parseRecordDate(currentShare.qrExpiresAt)
                ?: Instant.now().plusSeconds((currentShare.qrTtlMinutes * 60L).coerceAtLeast(60L))
            timerJob = lifecycleScope.launch {
                while (isActive) {
                    val remaining = java.time.Duration.between(Instant.now(), expiresAt).seconds
                    if (remaining <= 0) {
                        statusLabel.text = "Mã QR đã hết hạn (00:00)"
                        detailLabel.text = "Mã QR đã tự ẩn để bảo mật. Nhấn Tạo lại mã QR nếu bác sĩ chưa kịp quét."
                        image.visibility = View.GONE
                        regenButton.visibility = View.VISIBLE
                        break
                    }
                    val mins = remaining / 60
                    val secs = remaining % 60
                    statusLabel.text = String.format("Mã QR hết hạn sau: %02d:%02d", mins, secs)
                    delay(1000)
                }
            }
        }
        regenButton.setOnClickListener {
            lifecycleScope.launch {
                runApiAction("Đang tạo lại mã QR…") {
                    currentShare = api.regenerateQr(api.csrf().token, currentShare.id)
                    image.setImageBitmap(
                        decodeQr(currentShare.qrDataUrl) ?: createQr(currentShare.shareUrl.ifBlank { currentShare.token })
                    )
                    detailLabel.text = "Đưa mã cho bác sĩ quét. Bạn cần duyệt yêu cầu trên thiết bị trước khi hồ sơ được mở."
                    startCountdown()
                    showPatient()
                }
            }
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Mã QR dùng một lần")
            .setView(container)
            .setPositiveButton("Đóng", null)
            .create()
        dialog.setOnDismissListener { timerJob?.cancel() }
        dialog.show()
        startCountdown()
    }

    private fun patientShareCard(session: ShareSession): View {
        val st = effectiveStatus(session)
        val statusText = when (st) {
            "REVOKED" -> "Đã thu hồi"
            "DENIED" -> "Đã từ chối"
            "ACTIVE" -> "Đang xem · ${remainingTimeText(session.expiresAt)}"
            "PENDING_APPROVAL" -> "Đang chờ bạn xác nhận"
            "EXPIRED" -> "Hết hạn"
            else -> "Đang chờ quét"
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(14)
            setBackgroundColor(Color.WHITE)
            val doctorIdentity = session.doctorName.ifBlank { session.doctor.ifBlank { "Chờ bác sĩ quét QR" } }
            addView(label("$doctorIdentity · $statusText", 14, true))
            if (session.doctorFacility.isNotBlank()) addView(label("Cơ sở: ${session.doctorFacility}", 12))
            val filterNote = buildList {
                session.lookbackMonths?.let { add("${it} tháng gần nhất") }
                if (session.selectedCount > 0) add("${session.selectedCount} bản ghi cụ thể")
                session.maxViews?.let { add("lượt xem ${session.viewCount}/$it") }
            }.joinToString(" · ")
            addView(label("Phạm vi: ${session.scopes.joinToString()}" + if (filterNote.isNotBlank()) "\n$filterNote" else "", 12))
            if (st == "PENDING_APPROVAL") {
                if (!session.verificationCode.isNullOrBlank()) {
                    addView(label("Mã đối chiếu với bác sĩ: ${session.verificationCode}", 15, true))
                }
                if (!session.approvalExpiresAt.isNullOrBlank()) {
                    addView(label("Yêu cầu tự hết hạn lúc ${shortTimeText(session.approvalExpiresAt)}", 12))
                }
            }
            if ((st == "REVOKED" || st == "DENIED") && !session.decisionReason.isNullOrBlank()) {
                addView(label("Lý do: ${session.decisionReason}", 12))
            }
            if (session.lastAccessedAt != null) {
                addView(label(
                    "$doctorIdentity đã xem (${session.accessedItemCount} mục) lúc ${shortTimeText(session.lastAccessedAt)}",
                    12
                ))
            }
        }
        if (session.extensionRequestedMinutes != null && st == "ACTIVE") {
            card.addView(label("Bác sĩ xin gia hạn thêm ${session.extensionRequestedMinutes} phút.", 13, true))
            val extActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            extActions.addView(actionButton("Đồng ý gia hạn", true) {
                decideExtension(session.id, approve = true)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            extActions.addView(actionButton("Từ chối gia hạn", false) {
                decideExtension(session.id, approve = false)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            card.addView(extActions)
        }
        if (st == "PENDING_APPROVAL") {
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            actions.addView(actionButton("Đồng ý", true) {
                updateShare(session.id, approve = true)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            actions.addView(actionButton("Từ chối", false) {
                updateShare(session.id, approve = false)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            card.addView(actions)
        } else if (st == "ACTIVE") {
            card.addView(actionButton("Thu hồi quyền", false) { revokeShare(session.id) })
        } else if ((st == "AWAITING_SCAN" || st == "EXPIRED") && !session.requested && !session.approved && !session.revoked) {
            card.addView(actionButton("Tạo lại mã QR", false) {
                lifecycleScope.launch {
                    runApiAction("Đang tạo lại mã QR…") {
                        val refreshed = api.regenerateQr(api.csrf().token, session.id)
                        showShareQr(refreshed)
                        showPatient()
                    }
                }
            })
        }
        return card
    }

    private fun updateShare(id: String, approve: Boolean) {
        if (!approve) {
            val reasonInput = EditText(this).apply { hint = "Lý do từ chối (không bắt buộc)" }
            AlertDialog.Builder(this)
                .setTitle("Từ chối yêu cầu xem?")
                .setView(reasonInput)
                .setNegativeButton("Hủy", null)
                .setPositiveButton("Từ chối") { _, _ ->
                    lifecycleScope.launch {
                        runApiAction("Đang từ chối…") {
                            api.denyShare(
                                api.csrf().token,
                                id,
                                ReasonInput(reasonInput.text.toString().trim().ifBlank { null })
                            )
                            showPatient()
                        }
                    }
                }
                .show()
            return
        }
        DeviceSecurity.authenticate(this, "Xác thực để duyệt quyền truy cập") { authenticated, failure ->
            if (authenticated) {
                lifecycleScope.launch {
                    runApiAction("Đang duyệt…") {
                        api.approveShare(api.csrf().token, id)
                        showPatient()
                    }
                }
            } else if (failure != null) {
                message(failure)
            }
        }
    }

    private fun revokeShare(id: String) {
        val reasonInput = EditText(this).apply { hint = "Lý do thu hồi (không bắt buộc)" }
        AlertDialog.Builder(this)
            .setTitle("Thu hồi phiên?")
            .setMessage("Bác sĩ sẽ mất quyền truy cập ngay và mọi ghi chú đang chờ của phiên này sẽ bị hủy.")
            .setView(reasonInput)
            .setNegativeButton("Hủy", null)
            .setPositiveButton("Thu hồi") { _, _ ->
                DeviceSecurity.authenticate(this, "Xác thực để thu hồi quyền truy cập") { authenticated, failure ->
                    if (authenticated) {
                        lifecycleScope.launch {
                            runApiAction("Đang thu hồi…") {
                                api.revokeShare(
                                    api.csrf().token,
                                    id,
                                    ReasonInput(reasonInput.text.toString().trim().ifBlank { null })
                                )
                                showPatient()
                            }
                        }
                    } else if (failure != null) {
                        message(failure)
                    }
                }
            }
            .show()
    }

    private fun revokeAllShares() {
        AlertDialog.Builder(this)
            .setTitle("Thu hồi tất cả phiên chia sẻ?")
            .setMessage("Toàn bộ phiên đang chờ quét, chờ duyệt hoặc đang xem sẽ bị thu hồi ngay.")
            .setNegativeButton("Hủy", null)
            .setPositiveButton("Thu hồi tất cả") { _, _ ->
                DeviceSecurity.authenticate(this, "Xác thực để thu hồi tất cả phiên") { authenticated, failure ->
                    if (authenticated) {
                        lifecycleScope.launch {
                            runApiAction("Đang thu hồi tất cả…") {
                                val result = api.revokeAllShares(api.csrf().token)
                                message("Đã thu hồi ${result.revokedCount} phiên chia sẻ.")
                                showPatient()
                            }
                        }
                    } else if (failure != null) {
                        message(failure)
                    }
                }
            }
            .show()
    }

    private fun decideExtension(id: String, approve: Boolean) {
        lifecycleScope.launch {
            runApiAction(if (approve) "Đang duyệt gia hạn…" else "Đang từ chối gia hạn…") {
                val csrf = api.csrf().token
                if (approve) api.approveShareExtension(csrf, id) else api.denyShareExtension(csrf, id)
                showPatient()
            }
        }
    }

    private fun effectiveStatus(session: ShareSession): String {
        if (session.status.isNotBlank()) return session.status
        return when {
            session.revoked -> "REVOKED"
            session.approved -> "ACTIVE"
            session.requested -> "PENDING_APPROVAL"
            session.qrExpired -> "EXPIRED"
            else -> "AWAITING_SCAN"
        }
    }

    private fun remainingTimeText(expiresAt: String): String {
        val instant = parseRecordDate(expiresAt) ?: return ""
        val seconds = java.time.Duration.between(Instant.now(), instant).seconds
        if (seconds <= 0) return "Đã hết hạn"
        val hours = seconds / 3600
        val mins = (seconds % 3600) / 60
        val secs = seconds % 60
        return if (hours > 0) String.format("còn %d giờ %02d phút", hours, mins)
        else String.format("còn %02d:%02d", mins, secs)
    }

    private fun shortTimeText(value: String): String = try {
        DateTimeFormatter.ofPattern("HH:mm dd/MM")
            .withZone(ZoneId.systemDefault()).format(Instant.parse(value))
    } catch (_: Exception) {
        value
    }

    private fun openProfileEditor() {
        lifecycleScope.launch {
            runApiAction("Đang tải hồ sơ tóm tắt…") {
                val profile = api.profile()
                val bloodType = EditText(this@MainActivity).apply { hint = "Nhóm máu"; setText(profile.bloodType) }
                val allergies = EditText(this@MainActivity).apply { hint = "Dị ứng"; setText(profile.allergies) }
                val conditions = EditText(this@MainActivity).apply {
                    hint = "Bệnh nền"
                    setText(profile.chronicConditions)
                }
                val medications = EditText(this@MainActivity).apply {
                    hint = "Thuốc đang dùng"
                    setText(profile.currentMedications)
                }
                val contactName = EditText(this@MainActivity).apply {
                    hint = "Tên người liên hệ khẩn cấp"
                    setText(profile.emergencyContactName)
                }
                val contactPhone = EditText(this@MainActivity).apply {
                    hint = "Số điện thoại liên hệ khẩn cấp"
                    inputType = InputType.TYPE_CLASS_PHONE
                    setText(profile.emergencyContactPhone)
                }
                val form = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(20)
                    listOf(bloodType, allergies, conditions, medications, contactName, contactPhone).forEach {
                        addView(it, fieldLayout())
                    }
                }
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Hồ sơ sức khỏe tóm tắt")
                    .setView(ScrollView(this@MainActivity).apply { addView(form) })
                    .setNegativeButton("Hủy", null)
                    .setPositiveButton("Lưu") { _, _ ->
                        lifecycleScope.launch {
                            runApiAction("Đang lưu hồ sơ…") {
                                api.saveProfile(
                                    api.csrf().token,
                                    ProfileInput(
                                        bloodType.text.toString().trim(),
                                        allergies.text.toString().trim(),
                                        conditions.text.toString().trim(),
                                        medications.text.toString().trim(),
                                        contactName.text.toString().trim(),
                                        contactPhone.text.toString().trim()
                                    )
                                )
                                message("Đã lưu hồ sơ tóm tắt mã hóa.")
                            }
                        }
                    }
                    .show()
            }
        }
    }

    private fun addReminderDialog() {
        val types = arrayOf("Nhắc uống thuốc", "Nhắc tái khám")
        val type = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, types)
        }
        val title = EditText(this).apply { hint = "Tên thuốc hoặc nội dung nhắc" }
        val details = EditText(this).apply { hint = "Liều dùng / ghi chú (không bắt buộc)" }
        val repeatDaily = CheckBox(this).apply { text = "Lặp lại hằng ngày" }
        val due = Calendar.getInstance().apply { add(Calendar.HOUR_OF_DAY, 1) }
        val dueButton = Button(this).apply { text = reminderTimeText(due.timeInMillis) }
        dueButton.setOnClickListener {
            DatePickerDialog(
                this,
                { _, year, month, day ->
                    due.set(year, month, day)
                    TimePickerDialog(
                        this,
                        { _, hour, minute ->
                            due.set(Calendar.HOUR_OF_DAY, hour)
                            due.set(Calendar.MINUTE, minute)
                            due.set(Calendar.SECOND, 0)
                            dueButton.text = reminderTimeText(due.timeInMillis)
                        },
                        due.get(Calendar.HOUR_OF_DAY),
                        due.get(Calendar.MINUTE),
                        true
                    ).show()
                },
                due.get(Calendar.YEAR),
                due.get(Calendar.MONTH),
                due.get(Calendar.DAY_OF_MONTH)
            ).show()
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20)
            addView(type)
            addView(title, fieldLayout())
            addView(details, fieldLayout())
            addView(dueButton)
            addView(repeatDaily)
        }
        AlertDialog.Builder(this)
            .setTitle("Tạo lời nhắc")
            .setView(form)
            .setNegativeButton("Hủy", null)
            .setPositiveButton("Lưu") { _, _ ->
                if (title.text.isBlank()) {
                    message("Nhập tên thuốc hoặc nội dung nhắc.")
                    return@setPositiveButton
                }
                val reminderType = if (type.selectedItemPosition == 0) "MEDICATION" else "FOLLOW_UP"
                lifecycleScope.launch {
                    runApiAction("Đang lưu lời nhắc…") {
                        val reminder = api.createReminder(
                            api.csrf().token,
                            ReminderInput(
                                reminderType,
                                title.text.toString().trim(),
                                details.text.toString().trim(),
                                Instant.ofEpochMilli(due.timeInMillis).toString(),
                                repeatDaily.isChecked
                            )
                        )
                        ReminderScheduler.schedule(this@MainActivity, reminder)
                        showPatient()
                    }
                }
            }
            .show()
    }

    private fun reminderCard(reminder: Reminder): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12)
            setBackgroundColor(Color.WHITE)
            addView(label("${reminder.title} · ${reminderTimeText(reminder.dueAt)}", 14, true))
            addView(label("${if (reminder.type == "MEDICATION") "Uống thuốc" else "Tái khám"} · " +
                "${if (reminder.repeatDaily) "hằng ngày" else "một lần"}\n${reminder.details}", 12))
            addView(actionButton("Xóa lời nhắc", false) {
                lifecycleScope.launch {
                    runApiAction("Đang xóa lời nhắc…") {
                        api.deleteReminder(api.csrf().token, reminder.id)
                        ReminderScheduler.cancel(this@MainActivity, reminder.id)
                        showPatient()
                    }
                }
            })
        }

    private fun contributionCard(contribution: DoctorContribution): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12)
            setBackgroundColor(Color.WHITE)
            val labelStatus = when (contribution.status) {
                "PENDING" -> "Chờ bạn duyệt"
                "APPROVED" -> "Đã duyệt"
                "CANCELLED" -> "Đã hủy"
                else -> "Đã từ chối"
            }
            addView(label("${contribution.title} · $labelStatus", 14, true))
            addView(label("${if (contribution.type == "PRESCRIPTION") "Đơn thuốc" else "Ghi chú"} · " +
                "${contribution.doctor}\n${contribution.content}", 12))
            if (contribution.status == "PENDING") {
                val actions = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
                actions.addView(actionButton("Duyệt", true) {
                    decideContribution(contribution.id, approve = true)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                actions.addView(actionButton("Từ chối", false) {
                    decideContribution(contribution.id, approve = false)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(actions)
            }
        }

    private fun decideContribution(id: String, approve: Boolean) {
        lifecycleScope.launch {
            runApiAction(if (approve) "Đang duyệt nội dung…" else "Đang từ chối nội dung…") {
                val csrf = api.csrf().token
                if (approve) api.approveContribution(csrf, id) else api.rejectContribution(csrf, id)
                showPatient()
            }
        }
    }

    private fun documentCard(document: HealthDocument): View =
        label("${document.title} · ${document.type} · đã đồng bộ", 13, true).apply {
            setPadding(12)
            setBackgroundColor(Color.WHITE)
        }

    private suspend fun showSharedHealth(session: ShareSession) {
        val bundle = api.sharedBundle(session.id)
        val liveSession = bundle.share
        val records = bundle.records
        val documents = bundle.documents
        val profile = bundle.profile
        val remainingBanner = label("Thời gian còn lại: ${remainingTimeText(liveSession.expiresAt)}", 14, true)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18)
            addView(remainingBanner)
            liveSession.maxViews?.let { max ->
                addView(label("Lượt xem: ${liveSession.viewCount}/$max", 12))
            }
            if (profile != null) {
                addView(label("Hồ sơ tóm tắt", 16, true))
                addView(label(
                    "Nhóm máu: ${profile.bloodType}\nDị ứng: ${profile.allergies}\n" +
                        "Bệnh nền: ${profile.chronicConditions}\nThuốc đang dùng: ${profile.currentMedications}\n" +
                        "Liên hệ khẩn cấp: ${profile.emergencyContactName} ${profile.emergencyContactPhone}",
                    13
                ))
            }
            addView(label("Hồ sơ", 16, true))
            records.forEach {
                addView(label(
                    "${it.title} · ${it.type} · ${it.date.orEmpty()} · ${it.place.orEmpty()}" +
                        (it.diagnosis?.takeIf(String::isNotBlank)?.let { diagnosis -> "\nChẩn đoán: $diagnosis" } ?: ""),
                    13
                ))
            }
            if (records.isEmpty()) addView(label("Không có hồ sơ dạng văn bản trong phạm vi.", 12))
            addView(label("Tài liệu đính kèm", 16, true))
            documents.forEach { document ->
                addView(actionButton("${document.title} · ${document.type}", false) {
                    lifecycleScope.launch {
                        runApiAction("Đang tải tài liệu…") { openSharedDocument(session.id, document) }
                    }
                })
            }
            if (documents.isEmpty()) addView(label("Không có ảnh tài liệu trong phạm vi.", 12))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Hồ sơ của ${session.owner}")
            .setView(ScrollView(this).apply { addView(content) })
            .setPositiveButton("Đóng", null)
            .create()
        activeSharedDialog = dialog
        var watchJob: Job? = null
        dialog.setOnDismissListener {
            watchJob?.cancel()
            if (activeSharedDialog === dialog) activeSharedDialog = null
        }
        dialog.show()
        watchJob = lifecycleScope.launch {
            var ticks = 0
            while (isActive && dialog.isShowing) {
                remainingBanner.text = "Thời gian còn lại: ${remainingTimeText(liveSession.expiresAt)}"
                val expiresInstant = parseRecordDate(liveSession.expiresAt)
                if (expiresInstant != null && !expiresInstant.isAfter(Instant.now())) {
                    dialog.dismiss()
                    message("Phiên chia sẻ đã hết hạn.")
                    showDoctor()
                    break
                }
                if (ticks % 5 == 0 && ticks > 0) {
                    try {
                        val latest = api.shareStatus(session.id)
                        if (effectiveStatus(latest) != "ACTIVE") {
                            dialog.dismiss()
                            val reason = latest.decisionReason?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""
                            message(
                                if (effectiveStatus(latest) == "REVOKED")
                                    "Bệnh nhân đã thu hồi quyền truy cập$reason."
                                else
                                    "Phiên chia sẻ không còn hiệu lực."
                            )
                            showDoctor()
                            break
                        }
                    } catch (_: Exception) {
                        // Keep watching on transient errors
                    }
                }
                ticks++
                delay(1000)
            }
        }
    }

    private suspend fun openSharedDocument(shareId: String, document: HealthDocument) {
        val response = api.sharedDocumentContent(shareId, document.id)
        if (!response.isSuccessful) throw IllegalStateException("Không tải được tài liệu (HTTP ${response.code()}).")
        val bytes = response.body()?.bytes() ?: throw IllegalStateException("Tài liệu rỗng.")
        try {
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: throw IllegalStateException("Không đọc được ảnh tài liệu.")
            AlertDialog.Builder(this)
                .setTitle(document.title)
                .setView(ImageView(this).apply { setImageBitmap(bitmap); adjustViewBounds = true })
                .setPositiveButton("Đóng", null)
                .show()
        } finally {
            bytes.fill(0)
        }
    }

    private fun contributeDialog(session: ShareSession) {
        val types = arrayOf("Ghi chú khám", "Đơn thuốc")
        val type = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, types)
        }
        val title = EditText(this).apply { hint = "Tiêu đề" }
        val content = EditText(this).apply {
            hint = "Nội dung gửi bệnh nhân"
            minLines = 4
            gravity = android.view.Gravity.TOP
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20)
            addView(type)
            addView(title, fieldLayout())
            addView(content, fieldLayout())
        }
        AlertDialog.Builder(this)
            .setTitle("Gửi nội dung để bệnh nhân duyệt")
            .setView(form)
            .setNegativeButton("Hủy", null)
            .setPositiveButton("Gửi") { _, _ ->
                if (title.text.isBlank() || content.text.isBlank()) {
                    message("Nhập tiêu đề và nội dung.")
                    return@setPositiveButton
                }
                lifecycleScope.launch {
                    runApiAction("Đang gửi cho bệnh nhân…") {
                        api.createContribution(
                            api.csrf().token,
                            session.id,
                            ContributionInput(
                                if (type.selectedItemPosition == 1) "PRESCRIPTION" else "NOTE",
                                title.text.toString().trim(),
                                content.text.toString().trim()
                            )
                        )
                        message("Đã gửi. Nội dung chỉ được ghi nhận sau khi bệnh nhân duyệt.")
                    }
                }
            }
            .show()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            val preferences = getSharedPreferences("runtime_permissions", MODE_PRIVATE)
            if (!preferences.getBoolean("notifications_asked", false)) {
                preferences.edit().putBoolean("notifications_asked", true).apply()
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun reminderTimeText(value: String): String = try {
        DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
            .withZone(java.time.ZoneId.systemDefault()).format(Instant.parse(value))
    } catch (_: Exception) {
        value
    }

    private fun reminderTimeText(value: Long): String =
        DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
            .withZone(java.time.ZoneId.systemDefault()).format(Instant.ofEpochMilli(value))

    private fun addRecordDialog() {
        val title = EditText(this).apply { hint = "Tên hồ sơ" }
        val types = arrayOf("Đơn thuốc", "Xét nghiệm", "Lần khám", "Tài liệu", "Ghi chú")
        val type = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, types)
        }
        val place = EditText(this).apply { hint = "Cơ sở khám" }
        val diagnosis = EditText(this).apply { hint = "Chẩn đoán / ghi chú khám" }
        val visitDate = Calendar.getInstance()
        val dateButton = Button(this).apply { text = "Ngày khám: ${visitDate.get(Calendar.DAY_OF_MONTH)}/${visitDate.get(Calendar.MONTH) + 1}/${visitDate.get(Calendar.YEAR)}" }
        dateButton.setOnClickListener {
            DatePickerDialog(
                this,
                { _, year, month, day ->
                    visitDate.set(year, month, day)
                    dateButton.text = "Ngày khám: $day/${month + 1}/$year"
                },
                visitDate.get(Calendar.YEAR),
                visitDate.get(Calendar.MONTH),
                visitDate.get(Calendar.DAY_OF_MONTH)
            ).show()
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20)
            addView(title)
            addView(type)
            addView(dateButton)
            addView(place)
            addView(diagnosis)
        }
        AlertDialog.Builder(this)
            .setTitle("Thêm hồ sơ")
            .setView(form)
            .setNegativeButton("Hủy", null)
            .setPositiveButton("Lưu") { _, _ ->
                val recordTitle = title.text.toString().trim()
                if (recordTitle.isBlank() || place.text.isBlank()) {
                    message("Nhập tên hồ sơ và cơ sở khám.")
                } else {
                    lifecycleScope.launch {
                        runApiAction("Đang lưu hồ sơ…") {
                            val date = LocalDate.of(
                                visitDate.get(Calendar.YEAR),
                                visitDate.get(Calendar.MONTH) + 1,
                                visitDate.get(Calendar.DAY_OF_MONTH)
                            )
                            api.createRecord(
                                api.csrf().token,
                                vn.medipass.android.api.RecordInput(
                                    recordTitle,
                                    type.selectedItem.toString(),
                                    date.toString(),
                                    place.text.toString().trim(),
                                    diagnosis.text.toString().trim()
                                )
                            )
                            showPatient()
                        }
                    }
                }
            }
            .show()
    }

    private fun recordCard(record: HealthRecordEntity): View =
        label(
            "${record.title} · ${record.type}" +
                "\n${record.visitDate.orEmpty()} · ${record.facilityName.orEmpty()}" +
                (record.diagnosis?.takeIf { it.isNotBlank() }?.let { "\nChẩn đoán: $it" } ?: "") +
                if (record.encryptedFilePath.isNullOrBlank()) "" else
                    if (record.serverDocumentId == null) "\nChờ đồng bộ lên server" else "\nĐã đồng bộ",
            13,
            true
        ).apply {
            setPadding(12)
            setBackgroundColor(Color.WHITE)
        }

    private fun recordCard(record: ApiRecord): View =
        label("${record.title} · ${record.type}\n${record.date.orEmpty()} · ${record.place.orEmpty()}" +
            (record.diagnosis?.takeIf { it.isNotBlank() }?.let { "\nChẩn đoán: $it" } ?: "") +
            (record.content?.let { "\n$it" } ?: ""), 13, true).apply {
            setPadding(12)
            setBackgroundColor(Color.WHITE)
        }

    private fun showRecordsDialog(title: String, records: List<ApiRecord>) {
        val text = records.joinToString("\n\n") {
            "${it.title} · ${it.type}\n${it.date.orEmpty()}" + (it.content?.let { content -> "\n$content" } ?: "")
        }
            .ifBlank { "Không có hồ sơ trong phạm vi được cấp." }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(text)
            .setPositiveButton("Đóng", null)
            .show()
    }

    private suspend fun runApiAction(loading: String, action: suspend () -> Unit) {
        message(loading)
        try {
            action()
        } catch (error: Exception) {
            message(errorText(error))
        }
    }

    private fun errorText(error: Exception): String = when (error) {
        is HttpException -> when (error.code()) {
            401 -> "Phiên đăng nhập hết hạn hoặc sai thông tin."
            403 -> "Máy chủ từ chối thao tác này."
            410 -> "Mã QR đã hết hạn hoặc đã được sử dụng."
            409 -> "Yêu cầu không còn chờ xử lý."
            else -> "Máy chủ trả lỗi ${error.code()}."
        }
        else -> error.localizedMessage ?: "Không thể kết nối máy chủ."
    }

    private fun parseRecordDate(value: String?): Instant? {
        if (value.isNullOrBlank()) return null
        return try {
            Instant.parse(value)
        } catch (_: Exception) {
            try {
                LocalDate.parse(value.take(10)).atStartOfDay(ZoneId.systemDefault()).toInstant()
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun roleOf(user: CurrentUser?): String? =
        user?.roles?.firstNotNullOfOrNull { role ->
            when {
                role.contains("PATIENT", ignoreCase = true) -> "PATIENT"
                role.contains("DOCTOR", ignoreCase = true) -> "DOCTOR"
                role.contains("ADMIN", ignoreCase = true) -> "ADMIN"
                else -> null
            }
        }

    private fun decodeQr(dataUrl: String): Bitmap? = try {
        val bytes = Base64.decode(dataUrl.substringAfter(','), Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun createQr(value: String): Bitmap {
        val matrix = MultiFormatWriter().encode(value, BarcodeFormat.QR_CODE, 640, 640)
        return Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888).also { bitmap ->
            for (x in 0 until 640) for (y in 0 until 640) {
                bitmap.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
            }
        }
    }

    private fun newPage(): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22)
            setBackgroundColor(Color.rgb(245, 248, 246))
        }
        val scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)
        return root
    }

    private fun label(text: String, size: Int, bold: Boolean = false) =
        TextView(this).apply {
            this.text = text
            textSize = size.toFloat()
            setTextColor(Color.rgb(31, 57, 51))
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, 8, 0, 8)
        }

    private fun actionButton(text: String, primary: Boolean, action: () -> Unit) =
        Button(this).apply {
            this.text = text
            setTextColor(if (primary) Color.WHITE else Color.rgb(27, 105, 91))
            if (android.os.Build.VERSION.SDK_INT >= 21) {
                backgroundTintList = android.content.res.ColorStateList.valueOf(
                    if (primary) Color.rgb(24, 125, 112) else Color.rgb(226, 241, 235)
                )
            }
            setOnClickListener { action() }
        }

    private fun fieldLayout() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = 10 }

    private fun spacer(height: Int) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(1, height)
    }

    private fun message(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }
}
