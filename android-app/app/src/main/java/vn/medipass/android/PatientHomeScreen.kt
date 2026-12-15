package vn.medipass.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.ArrayAdapter
import androidx.core.view.setPadding
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vn.medipass.android.api.ApiRecord
import vn.medipass.android.data.HealthRecordEntity
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

internal class PatientHomeScreen(private val host: MainActivity) {
    private val familyUi by lazy {
        FamilyRecordsUi(host, host.api, host::runApiAction, host::message)
    }
    private val emergencyCardUi by lazy { EmergencyCardUi(host) }

    fun show() {
        host.liveUpdates?.cancel()
        val page = host.newPage()
        host.page = page
        host.addHeader(page, "Bệnh nhân")
        val allergyBanner = host.label("", 15, true).apply { visibility = View.GONE }
        page.addView(allergyBanner)
        page.addView(host.actionButton("Thêm hồ sơ", true) { host.addRecordDialog() })
        page.addView(host.actionButton("Thêm đơn thuốc có cấu trúc", false) { host.recordEditor.addPrescription() })
        page.addView(host.actionButton("Thêm kết quả xét nghiệm", false) { host.recordEditor.addLabResult() })
        page.addView(host.actionButton("Hồ sơ tóm tắt", false) { host.openProfileEditor() })
        page.addView(host.actionButton("Thẻ y tế khẩn cấp (QR)", false) { emergencyCardUi.show() })
        page.addView(host.actionButton("Hồ sơ người thân", false) { familyUi.show() })
        page.addView(host.actionButton("Nhật ký truy cập", false) { host.showActivityDialog() })
        page.addView(host.actionButton("Thêm nhắc thuốc / tái khám", false) { host.addReminderDialog() })
        page.addView(host.actionButton("Thêm lịch hẹn tái khám", false) { host.scheduleUi.addAppointmentDialog() })
        page.addView(host.actionButton("Xuất hồ sơ FHIR", false) { host.exportFhir() })
        page.addView(host.actionButton("Xuất PDF hồ sơ sức khỏe", false) { host.exportHealthSummaryPdf() })
        page.addView(host.actionButton("Nhập PDF hoặc nhiều ảnh", false) {
            host.healthFilePicker.launch("*/*")
        })
        if (Build.VERSION.SDK_INT >= 33 &&
            host.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) {
            page.addView(host.actionButton("Bật thông báo lời nhắc", false) {
                host.notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            })
        }
        if (!ReminderScheduler.canScheduleExact(host)) {
            page.addView(host.actionButton("Cho phép nhắc đúng giờ", false) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    host.startActivity(android.content.Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                        data = android.net.Uri.parse("package:${host.packageName}")
                    })
                }
            })
        }
        page.addView(host.actionButton("Chụp giấy tờ nhiều trang", false) {
            host.documentCapture.launch(android.content.Intent(host, DocumentCaptureActivity::class.java)
                .putExtra(DocumentCaptureActivity.EXTRA_OWNER, host.currentUser?.email))
        })
        page.addView(host.actionButton("Tạo phiên chia sẻ QR", false) { host.createShareDialog() })
        page.addView(host.actionButton("Làm mới dữ liệu và yêu cầu", false) { host.showPatient() })
        page.addView(host.label("Hồ sơ trên máy đã mã hóa", 18, true))
        val localContainer = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        page.addView(localContainer)
        page.addView(host.label("Dòng thời gian hồ sơ", 18, true))
        val search = EditText(host).apply { hint = "Tìm theo tên, loại, nơi khám hoặc chẩn đoán" }
        page.addView(search)
        val filterRow = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL }
        val typeFilter = Spinner(host).apply {
            adapter = ArrayAdapter(host, android.R.layout.simple_spinner_dropdown_item, listOf("Tất cả loại"))
        }
        val timeFilter = Spinner(host).apply {
            adapter = ArrayAdapter(host, android.R.layout.simple_spinner_dropdown_item,
                listOf("Mọi thời điểm", "30 ngày", "90 ngày", "12 tháng"))
        }
        filterRow.addView(typeFilter, LinearLayout.LayoutParams(0, -2, 1f))
        filterRow.addView(timeFilter, LinearLayout.LayoutParams(0, -2, 1f))
        page.addView(filterRow)
        val remoteContainer = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        page.addView(remoteContainer)
        val documentsContainer = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        page.addView(documentsContainer)
        page.addView(host.label("Hôm nay", 18, true))
        val todayContainer = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        page.addView(todayContainer)
        page.addView(host.label("Nhắc thuốc và tái khám", 18, true))
        val remindersContainer = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        page.addView(remindersContainer)
        page.addView(host.label("Ghi chú / đơn thuốc cần duyệt", 18, true))
        val contributionsContainer = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        page.addView(contributionsContainer)
        page.addView(host.label("Phiên chia sẻ", 18, true))
        val revokeAllButton = host.actionButton("Thu hồi tất cả phiên đang mở", false) { host.revokeAllShares() }.apply {
            visibility = View.GONE
        }
        page.addView(revokeAllButton)
        val sharesContainer = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        sharesContainer.tag = "patient-shares"
        page.addView(sharesContainer)

        host.lifecycleScope.launch {
            host.requestNotificationPermissionIfNeeded()
            ReminderScheduler.restore(host)
            val owner = host.currentUser?.email.orEmpty()
            try {
                val profile = host.api.profile()
                if (profile.allergies.isNotBlank()) {
                    allergyBanner.visibility = View.VISIBLE
                    allergyBanner.text = "Cảnh báo dị ứng: ${profile.allergies}"
                    allergyBanner.setTextColor(0xff991b1b.toInt())
                    allergyBanner.setBackgroundColor(0xfffee2e2.toInt())
                }
            } catch (_: Exception) {
                allergyBanner.visibility = View.GONE
            }
            val unassignedCount = withContext(Dispatchers.IO) {
                host.app.database.healthRecordDao().countUnassigned()
            }
            val localRecords = withContext(Dispatchers.IO) { host.app.database.healthRecordDao().list(owner) }
            localContainer.removeAllViews()
            if (unassignedCount > 0) {
                localContainer.addView(host.label(
                    "$unassignedCount tài liệu từ phiên bản cũ chưa gắn tài khoản; chúng đang bị ẩn và chưa đồng bộ.",
                    13
                ))
                localContainer.addView(host.actionButton("Gắn tài liệu cũ với tài khoản này", false) {
                    android.app.AlertDialog.Builder(host)
                        .setTitle("Gắn tài liệu cũ?")
                        .setMessage(
                            "Chỉ tiếp tục nếu bạn chắc chắn các tài liệu cũ trên thiết bị thuộc tài khoản ${host.currentUser?.email}. " +
                                "Nếu không, hãy hủy; chúng sẽ tiếp tục bị ẩn."
                        )
                        .setNegativeButton("Hủy", null)
                        .setPositiveButton("Gắn tài liệu") { _, _ ->
                            host.lifecycleScope.launch {
                                try {
                                    withContext(Dispatchers.IO) {
                                        host.app.database.healthRecordDao().assignUnassignedToOwner(owner)
                                    }
                                    host.showPatient()
                                } catch (error: Exception) {
                                    host.message("Không thể gắn tài liệu cũ: ${host.errorText(error)}")
                                }
                            }
                        }
                        .show()
                })
            }
            if (localRecords.isEmpty()) localContainer.addView(host.label("Chưa có tài liệu trên thiết bị.", 13))
            localRecords.forEach {
                localContainer.addView(host.recordCard(it))
                if (it.serverDocumentId == null && !it.encryptedFilePath.isNullOrBlank()) {
                    DocumentSyncWorker.enqueue(host, it.id)
                }
            }

            try {
                val remoteRecords = host.api.records()
                val typeOptions = listOf("Tất cả loại") + remoteRecords.map { it.type }.distinct().sorted()
                typeFilter.adapter = ArrayAdapter(host, android.R.layout.simple_spinner_dropdown_item, typeOptions)
                fun renderFilteredRecords() {
                    remoteContainer.removeAllViews()
                    val selectedType = typeFilter.selectedItem?.toString()
                    val query = search.text.toString().trim().lowercase()
                    val days = when (timeFilter.selectedItemPosition) {
                        1 -> 30L
                        2 -> 90L
                        3 -> 365L
                        else -> null
                    }
                    val after = days?.let { Instant.now().minusSeconds(it * 86400L) }
                    val filtered = remoteRecords.filter { record ->
                        (selectedType == null || selectedType == "Tất cả loại" || record.type == selectedType) &&
                            (after == null || host.parseRecordDate(record.date)?.isAfter(after) == true) &&
                            (query.isBlank() || searchable(record).contains(query))
                    }.sortedByDescending { host.parseRecordDate(it.date) ?: Instant.EPOCH }
                    if (filtered.isEmpty()) {
                        remoteContainer.addView(host.label("Không có hồ sơ phù hợp bộ lọc.", 13))
                    } else {
                        filtered.groupBy { timelineLabel(it) }.forEach { (month, records) ->
                            remoteContainer.addView(host.label(month, 16, true))
                            records.forEach { remoteContainer.addView(host.recordCard(it)) }
                        }
                    }
                }
                val recordFilterListener = object : android.widget.AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) =
                        renderFilteredRecords()
                    override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
                }
                typeFilter.onItemSelectedListener = recordFilterListener
                timeFilter.onItemSelectedListener = recordFilterListener
                search.addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                    override fun afterTextChanged(s: Editable?) = renderFilteredRecords()
                })
                renderFilteredRecords()
                val remoteDocuments = host.api.documents()
                remoteDocuments.forEach { documentsContainer.addView(host.documentCard(it)) }
                if (remoteRecords.isEmpty() && remoteDocuments.isEmpty()) {
                    remoteContainer.addView(host.label("Chưa có hồ sơ trên máy chủ.", 13))
                }
                val reminders = host.api.reminders()
                reminders.forEach { reminder ->
                    ReminderScheduler.schedule(host, reminder)
                    remindersContainer.addView(host.scheduleUi.reminderCard(reminder))
                }
                if (reminders.isEmpty()) remindersContainer.addView(host.label("Chưa có lời nhắc.", 13))
                val contributions = host.api.contributions()
                contributions.forEach { contributionsContainer.addView(host.contributionCard(it)) }
                if (contributions.isEmpty()) contributionsContainer.addView(host.label("Chưa có nội dung bác sĩ gửi.", 13))
                val sessions = host.api.patientShares()
                val pending = sessions.filter { host.effectiveStatus(it) == "PENDING_APPROVAL" }
                host.scheduleUi.loadToday(todayContainer, pending, host::patientShareCard)
                if (sessions.isEmpty()) sharesContainer.addView(host.label("Chưa có phiên chia sẻ.", 13))
                sessions.forEach { sharesContainer.addView(host.patientShareCard(it)) }
                val hasRevocable = sessions.any {
                    host.effectiveStatus(it) in setOf("AWAITING_SCAN", "PENDING_APPROVAL", "ACTIVE")
                }
                revokeAllButton.visibility = if (hasRevocable) View.VISIBLE else View.GONE
                host.knownShareRequests.clear()
                host.knownShareRequests.addAll(pending.map { it.id })
                host.startPatientSharePolling(revokeAllButton)
            } catch (error: Exception) {
                remoteContainer.addView(host.label("Không tải được dữ liệu API: ${host.errorText(error)}", 13))
                sharesContainer.addView(host.label("Không tải được phiên chia sẻ.", 13))
            }
        }
    }

    fun importDocuments(uris: List<Uri>) {
        val title = EditText(host).apply { hint = "Tên tài liệu"; setText("Tài liệu nhiều trang") }
        val type = Spinner(host).apply {
            adapter = ArrayAdapter(host, android.R.layout.simple_spinner_dropdown_item,
                arrayOf("Đơn thuốc", "Xét nghiệm", "Lần khám", "Tài liệu"))
        }
        val visitDate = EditText(host).apply {
            hint = "Ngày khám YYYY-MM-DD"
            setText(LocalDate.now().toString())
        }
        val facility = EditText(host).apply { hint = "Cơ sở khám" }
        val diagnosis = EditText(host).apply { hint = "Chẩn đoán / ghi chú" }
        val form = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20)
            listOf(title, type, visitDate, facility, diagnosis).forEach { addView(it) }
        }
        android.app.AlertDialog.Builder(host)
            .setTitle("Nhập ${uris.size} tệp")
            .setView(android.widget.ScrollView(host).apply { addView(form) })
            .setNegativeButton("Hủy", null)
            .setPositiveButton("Lưu mã hóa") { _, _ ->
                host.lifecycleScope.launch {
                    host.runApiAction("Đang lưu tài liệu…") {
                        val bytes = withContext(Dispatchers.IO) { readUris(uris) }
                        val date = visitDate.text.toString().trim()
                        if (runCatching { LocalDate.parse(date) }.isFailure) {
                            host.message("Ngày khám cần đúng định dạng YYYY-MM-DD.")
                            return@runApiAction
                        }
                        val stored = withContext(Dispatchers.IO) { combine(bytes) }
                        if (stored.size > 5 * 1024 * 1024) {
                            host.message("Tài liệu vượt quá 5 MB.")
                            return@runApiAction
                        }
                        val id = UUID.randomUUID().toString()
                        val extension = if (isPdf(stored)) "pdf" else if (isPng(stored)) "png" else "jpg"
                        val temporary = File(host.cacheDir, "import-$id.$extension")
                        try {
                            temporary.writeBytes(stored)
                            val encryptedPath = withContext(Dispatchers.IO) {
                                host.app.vault.encryptDocument(temporary, id)
                            }
                            withContext(Dispatchers.IO) {
                                host.app.database.healthRecordDao().insert(
                                    HealthRecordEntity(
                                        id,
                                        title.text.toString().trim().ifBlank { "Tài liệu" },
                                        type.selectedItem.toString(),
                                        host.currentUser?.email.orEmpty(),
                                        System.currentTimeMillis(),
                                        encryptedPath,
                                        null,
                                        date,
                                        facility.text.toString().trim(),
                                        diagnosis.text.toString().trim()
                                    )
                                )
                            }
                            DocumentSyncWorker.enqueue(host, id)
                            host.showPatient()
                        } finally {
                            stored.fill(0)
                            if (temporary.exists()) temporary.delete()
                        }
                    }
                }
            }
            .show()
    }

    private fun searchable(record: ApiRecord): String = listOf(
        record.title, record.type, record.date, record.place, record.diagnosis, record.content, record.prescriber
    ).joinToString(" ").lowercase()

    private fun timelineLabel(record: ApiRecord): String {
        val date = record.date?.take(7)
        return if (date.isNullOrBlank()) "Chưa có ngày" else date
    }

    private fun readUris(uris: List<Uri>): List<ByteArray> = uris.map { uri ->
        host.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("Không đọc được tệp đã chọn.")
    }

    private fun combine(parts: List<ByteArray>): ByteArray {
        if (parts.size == 1) return parts.first()
        if (parts.any { isPdf(it) }) {
            throw IllegalStateException("Chỉ ghép được nhiều ảnh. Hãy chọn một PDF hoặc nhiều ảnh JPEG/PNG.")
        }
        val document = PdfDocument()
        try {
            parts.forEachIndexed { index, bytes ->
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    ?: throw IllegalStateException("Một tệp không phải ảnh hợp lệ.")
                val scaled = scale(bitmap)
                val page = document.startPage(PdfDocument.PageInfo.Builder(scaled.width, scaled.height, index + 1).create())
                page.canvas.drawBitmap(scaled, 0f, 0f, null)
                document.finishPage(page)
                if (scaled !== bitmap) scaled.recycle()
                bitmap.recycle()
            }
            val output = java.io.ByteArrayOutputStream()
            document.writeTo(output)
            return output.toByteArray()
        } finally {
            document.close()
        }
    }

    private fun scale(bitmap: Bitmap): Bitmap {
        val maxSide = 1240f
        val factor = minOf(1f, maxSide / bitmap.width, maxSide / bitmap.height)
        if (factor >= 1f) return bitmap
        return Bitmap.createScaledBitmap(bitmap, (bitmap.width * factor).toInt().coerceAtLeast(1),
            (bitmap.height * factor).toInt().coerceAtLeast(1), true)
    }

    private fun isPdf(bytes: ByteArray) = bytes.size >= 5 && bytes[0] == '%'.code.toByte() &&
        bytes[1] == 'P'.code.toByte() && bytes[2] == 'D'.code.toByte() && bytes[3] == 'F'.code.toByte()

    private fun isPng(bytes: ByteArray) = bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte()
}

internal class AdminHomeScreen(private val host: MainActivity) {
    fun show() {
        host.liveUpdates?.cancel()
        val page = host.newPage()
        host.page = page
        host.addHeader(page, "Quản trị")
        page.addView(host.label("Duyệt hồ sơ hành nghề, khóa/mở tài khoản và xử lý yêu cầu đóng tài khoản. Quản trị không được xem hồ sơ sức khỏe.", 14))
        page.addView(host.actionButton("Làm mới danh sách tài khoản", false) { host.showAdmin() })
        page.addView(host.label("Cảnh báo bảo mật", 18, true))
        val alertsContainer = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        page.addView(alertsContainer)
        page.addView(host.label("Tài khoản cần xử lý", 18, true))
        val accountsContainer = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        page.addView(accountsContainer)
        page.addView(host.actionButton("Kiểm tra toàn vẹn nhật ký HMAC", true) {
            host.lifecycleScope.launch {
                host.runApiAction("Đang kiểm tra nhật ký…") {
                    val result = host.api.verifyAudit()
                    android.app.AlertDialog.Builder(host)
                        .setTitle("Kết quả kiểm tra")
                        .setMessage(if (result.valid) "Nhật ký hợp lệ (${result.events} sự kiện)." else "Phát hiện nhật ký không hợp lệ.")
                        .setPositiveButton("Đóng", null)
                        .show()
                }
            }
        })
        host.lifecycleScope.launch {
            host.runApiAction("Đang tải tài khoản…") {
                val accounts = host.api.adminAccounts()
                if (accounts.isEmpty()) accountsContainer.addView(host.label("Chưa có tài khoản.", 13))
                accounts.forEach { accountsContainer.addView(host.adminAccountCard(it)) }
            }
        }
        host.lifecycleScope.launch {
            host.runApiAction("Đang tải cảnh báo…") {
                host.requestNotificationPermissionIfNeeded()
                val alerts = host.api.securityAlerts()
                alertsContainer.removeAllViews()
                alerts.filterNot { it.acknowledged }.forEach { alertsContainer.addView(host.securityAlertCard(it)) }
                if (alertsContainer.childCount == 0) alertsContainer.addView(host.label("Không có cảnh báo đang chờ.", 13))
                host.knownSecurityAlerts.clear()
                host.knownSecurityAlerts.addAll(alerts.map { it.id })
                host.startAdminAlertPolling(alertsContainer)
            }
        }
    }
}
