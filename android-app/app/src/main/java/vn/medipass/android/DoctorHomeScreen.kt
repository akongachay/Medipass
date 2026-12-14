package vn.medipass.android

import android.graphics.Color
import android.view.View
import androidx.core.view.setPadding
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import retrofit2.HttpException
import vn.medipass.android.api.ContributionInput
import vn.medipass.android.api.DoctorContribution
import vn.medipass.android.api.ExtensionInput
import vn.medipass.android.api.HealthDocument
import vn.medipass.android.api.ShareSession
import java.time.Instant

internal class DoctorHomeScreen(private val host: MainActivity) {
    private val contributionStatus = mutableMapOf<String, String>()

    fun show() {
        host.liveUpdates?.cancel()
        val page = host.newPage()
        host.page = page
        host.addHeader(page, "Bác sĩ")
        page.addView(host.actionButton("Quét mã QR bằng camera", true) {
            host.scannerResult.launch(android.content.Intent(host, QrScannerActivity::class.java))
        })
        page.addView(host.actionButton("Làm mới danh sách phiên", false) { host.showDoctor() })
        page.addView(host.label("Phiên chia sẻ của bạn", 18, true))
        val sessionsContainer = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        page.addView(sessionsContainer)
        page.addView(host.label("Kết quả bệnh nhân duyệt nội dung bạn gửi", 18, true))
        val contributionsContainer = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            tag = "doctor-contributions"
        }
        page.addView(contributionsContainer)
        host.lifecycleScope.launch {
            try {
                val sessions = host.api.doctorShares(includeHistory = true)
                renderSessions(sessionsContainer, sessions)
                host.knownDoctorActiveShares.clear()
                host.knownDoctorActiveShares.addAll(sessions.filter { host.effectiveStatus(it) == "ACTIVE" }.map { it.id })
                val contributions = host.api.doctorContributions()
                renderContributions(contributionsContainer, contributions, announce = false)
                startPolling(sessionsContainer, contributionsContainer)
            } catch (error: Exception) {
                sessionsContainer.addView(host.label("Không tải được phiên: ${host.errorText(error)}", 13))
            }
        }
        page.addView(host.label("Tài khoản bác sĩ cần được máy chủ cấp quyền. Quét QR chỉ gửi yêu cầu; bệnh nhân phải duyệt trước khi đọc hồ sơ.", 12))
    }

    private fun renderContributions(container: LinearLayout, items: List<DoctorContribution>, announce: Boolean) {
        container.removeAllViews()
        if (items.isEmpty()) {
            container.addView(host.label("Chưa gửi ghi chú hoặc đơn thuốc nào.", 13))
            return
        }
        items.forEach { item ->
            val previous = contributionStatus.put(item.id, item.status)
            if (announce && previous != null && previous != item.status &&
                (item.status == "APPROVED" || item.status == "REJECTED" || item.status == "CANCELLED")) {
                host.postPrivateNotification(
                    6200 + (item.id.hashCode() and 0xfff),
                    "Bệnh nhân đã phản hồi",
                    "Bệnh nhân đã xử lý nội dung bạn gửi trong MediPass."
                )
            }
            container.addView(contributionCard(item))
        }
    }

    private fun contributionCard(item: DoctorContribution) = LinearLayout(host).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(14)
        setBackgroundColor(Color.WHITE)
        val status = when (item.status) {
            "PENDING" -> "Đang chờ bệnh nhân duyệt"
            "APPROVED" -> "Bệnh nhân đã duyệt"
            "REJECTED" -> "Bệnh nhân đã từ chối"
            "CANCELLED" -> "Đã hủy vì phiên bị thu hồi"
            else -> item.status
        }
        addView(host.label("${item.title} · $status", 14, true))
        addView(host.label("${if (item.type == "PRESCRIPTION") "Đơn thuốc" else "Ghi chú"}\n${item.content}", 12))
    }

    private fun renderSessions(container: LinearLayout, sessions: List<ShareSession>) {
        container.removeAllViews()
        if (sessions.isEmpty()) {
            container.addView(host.label("Chưa có phiên chia sẻ nào.", 13))
            return
        }
        sessions.forEach { session ->
            val st = host.effectiveStatus(session)
            val card = LinearLayout(host).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(14)
                setBackgroundColor(Color.WHITE)
            }
            val statusLabel = when (st) {
                "ACTIVE" -> "Đang hiệu lực · ${host.remainingTimeText(session.expiresAt)}"
                "PENDING_APPROVAL" -> "Đang chờ bệnh nhân duyệt"
                "REVOKED" -> "Đã bị bệnh nhân thu hồi"
                "DENIED" -> "Bệnh nhân đã từ chối"
                "EXPIRED" -> "Đã hết hạn"
                else -> st
            }
            card.addView(host.label("${session.owner} · $statusLabel", 14, true))
            card.addView(host.label("Phạm vi: ${session.scopes.joinToString()}", 12))
            if (session.maxViews != null) {
                card.addView(host.label("Lượt xem: ${session.viewCount}/${session.maxViews}", 12))
            }
            if (st == "PENDING_APPROVAL") {
                if (!session.verificationCode.isNullOrBlank()) {
                    card.addView(host.label("Mã đối chiếu với bệnh nhân: ${session.verificationCode}", 14, true))
                }
                if (!session.approvalExpiresAt.isNullOrBlank()) {
                    card.addView(host.label("Hết hạn duyệt lúc ${host.shortTimeText(session.approvalExpiresAt)}", 12))
                }
            }
            if ((st == "REVOKED" || st == "DENIED") && !session.decisionReason.isNullOrBlank()) {
                card.addView(host.label("Lý do: ${session.decisionReason}", 12))
            }
            if (st == "ACTIVE") {
                card.addView(host.actionButton("Mở hồ sơ", true) {
                    host.lifecycleScope.launch {
                        host.runApiAction("Đang tải hồ sơ…") { showSharedHealth(session) }
                    }
                })
                if (session.allowDoctorNotes) {
                    card.addView(host.actionButton("Gửi ghi chú / đơn thuốc", false) { contributeDialog(session) })
                }
                if (session.extensionRequestedMinutes != null) {
                    card.addView(host.label("Đang chờ bệnh nhân duyệt gia hạn +${session.extensionRequestedMinutes} phút.", 12))
                } else {
                    val extRow = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL }
                    extRow.addView(host.actionButton("Gia hạn +15p", false) {
                        requestExtension(session.id, 15, container)
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    extRow.addView(host.actionButton("Gia hạn +30p", false) {
                        requestExtension(session.id, 30, container)
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    card.addView(extRow)
                }
            }
            container.addView(card)
            container.addView(host.spacer(8))
        }
    }

    private fun requestExtension(shareId: String, minutes: Int, container: LinearLayout) {
        host.lifecycleScope.launch {
            host.runApiAction("Đang gửi yêu cầu gia hạn…") {
                host.api.requestShareExtension(host.api.csrf().token, shareId, ExtensionInput(minutes))
                host.message("Đã gửi yêu cầu gia hạn +$minutes phút đến bệnh nhân.")
                val sessions = host.api.doctorShares(includeHistory = true)
                renderSessions(container, sessions)
            }
        }
    }

    private fun startPolling(sessionsContainer: LinearLayout, contributionsContainer: LinearLayout) {
        host.liveUpdates?.cancel()
        host.liveUpdates = host.lifecycleScope.launch {
            while (isActive) {
                delay(10_000)
                try {
                    val sessions = host.api.doctorShares(includeHistory = true)
                    val currentlyActive = sessions.filter { host.effectiveStatus(it) == "ACTIVE" }.map { it.id }.toSet()
                    val revokedNow = host.knownDoctorActiveShares.any { id ->
                        sessions.firstOrNull { it.id == id }?.let { host.effectiveStatus(it) == "REVOKED" } == true
                    }
                    if (revokedNow) {
                        host.activeSharedDialog?.dismiss()
                        host.activeSharedDialog = null
                        host.postPrivateNotification(
                            4200,
                            "Quyền xem hồ sơ đã bị thu hồi",
                            "Bệnh nhân vừa thu hồi quyền truy cập hồ sơ của bạn."
                        )
                        host.message("Bệnh nhân đã thu hồi quyền xem hồ sơ.")
                    }
                    host.knownDoctorActiveShares.clear()
                    host.knownDoctorActiveShares.addAll(currentlyActive)
                    renderSessions(sessionsContainer, sessions)
                    val contributions = host.api.doctorContributions()
                    renderContributions(contributionsContainer, contributions, announce = true)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    if (error is HttpException && error.code() == 401) {
                        host.message("Phiên đăng nhập hết hạn.")
                        return@launch
                    }
                }
            }
        }
    }

    private suspend fun showSharedHealth(session: ShareSession) {
        val bundle = host.api.sharedBundle(session.id)
        val liveSession = bundle.share
        val records = bundle.records
        val documents = bundle.documents
        val profile = bundle.profile
        val remainingBanner = host.label("Thời gian còn lại: ${host.remainingTimeText(liveSession.expiresAt)}", 14, true)
        val content = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18)
            addView(remainingBanner)
            liveSession.maxViews?.let { max -> addView(host.label("Lượt xem: ${liveSession.viewCount}/$max", 12)) }
            if (profile != null && profile.allergies.isNotBlank()) {
                addView(host.label("Cảnh báo dị ứng: ${profile.allergies}", 16, true).apply {
                    setTextColor(0xff991b1b.toInt())
                    setBackgroundColor(0xfffee2e2.toInt())
                })
            }
            if (profile != null) {
                addView(host.label("Hồ sơ tóm tắt", 16, true))
                addView(host.label(
                    "Nhóm máu: ${profile.bloodType}\nDị ứng: ${profile.allergies}\n" +
                        "Bệnh nền: ${profile.chronicConditions}\nThuốc đang dùng: ${profile.currentMedications}\n" +
                        "Liên hệ khẩn cấp: ${profile.emergencyContactName} ${profile.emergencyContactPhone}",
                    13
                ))
            }
            addView(host.label("Hồ sơ", 16, true))
            records.forEach {
                addView(host.label(
                    "${it.title} · ${it.type} · ${it.date.orEmpty()} · ${it.place.orEmpty()}" +
                        (it.diagnosis?.takeIf(String::isNotBlank)?.let { diagnosis -> "\nChẩn đoán: $diagnosis" } ?: ""),
                    13
                ))
            }
            if (records.isEmpty()) addView(host.label("Không có hồ sơ dạng văn bản trong phạm vi.", 12))
            addView(host.label("Tài liệu đính kèm", 16, true))
            documents.forEach { document ->
                addView(host.actionButton("${document.title} · ${document.type}", false) {
                    host.lifecycleScope.launch {
                        host.runApiAction("Đang tải tài liệu…") { openSharedDocument(session.id, document) }
                    }
                })
            }
            if (documents.isEmpty()) addView(host.label("Không có tài liệu trong phạm vi.", 12))
        }
        val dialog = android.app.AlertDialog.Builder(host)
            .setTitle("Hồ sơ của ${session.owner}")
            .setView(ScrollView(host).apply { addView(content) })
            .setPositiveButton("Đóng", null)
            .create()
        host.activeSharedDialog = dialog
        var watchJob: Job? = null
        dialog.setOnDismissListener {
            watchJob?.cancel()
            if (host.activeSharedDialog === dialog) host.activeSharedDialog = null
        }
        dialog.show()
        watchJob = host.lifecycleScope.launch {
            var ticks = 0
            while (isActive && dialog.isShowing) {
                remainingBanner.text = "Thời gian còn lại: ${host.remainingTimeText(liveSession.expiresAt)}"
                val expiresInstant = host.parseRecordDate(liveSession.expiresAt)
                if (expiresInstant != null && !expiresInstant.isAfter(Instant.now())) {
                    dialog.dismiss()
                    host.message("Phiên chia sẻ đã hết hạn.")
                    host.showDoctor()
                    break
                }
                if (ticks % 5 == 0 && ticks > 0) {
                    try {
                        val latest = host.api.shareStatus(session.id)
                        if (host.effectiveStatus(latest) != "ACTIVE") {
                            dialog.dismiss()
                            val reason = latest.decisionReason?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""
                            host.message(
                                if (host.effectiveStatus(latest) == "REVOKED")
                                    "Bệnh nhân đã thu hồi quyền truy cập$reason."
                                else "Phiên chia sẻ không còn hiệu lực."
                            )
                            host.showDoctor()
                            break
                        }
                    } catch (_: Exception) {
                    }
                }
                ticks++
                delay(1000)
            }
        }
    }

    private suspend fun openSharedDocument(shareId: String, document: HealthDocument) {
        val response = host.api.sharedDocumentContent(shareId, document.id)
        if (!response.isSuccessful) throw IllegalStateException("Không tải được tài liệu (HTTP ${response.code()}).")
        val bytes = response.body()?.bytes() ?: throw IllegalStateException("Tài liệu rỗng.")
        try {
            host.showDocumentImage(document.title, bytes)
        } finally {
            bytes.fill(0)
        }
    }

    private fun contributeDialog(session: ShareSession) {
        val types = arrayOf("Ghi chú khám", "Đơn thuốc")
        val type = Spinner(host).apply {
            adapter = ArrayAdapter(host, android.R.layout.simple_spinner_dropdown_item, types)
        }
        val title = EditText(host).apply { hint = "Tiêu đề" }
        val content = EditText(host).apply {
            hint = "Nội dung gửi bệnh nhân"
            minLines = 4
            gravity = android.view.Gravity.TOP
        }
        val form = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20)
            addView(type)
            addView(title, host.fieldLayout())
            addView(content, host.fieldLayout())
        }
        android.app.AlertDialog.Builder(host)
            .setTitle("Gửi nội dung để bệnh nhân duyệt")
            .setView(form)
            .setNegativeButton("Hủy", null)
            .setPositiveButton("Gửi") { _, _ ->
                if (title.text.isBlank() || content.text.isBlank()) {
                    host.message("Nhập tiêu đề và nội dung.")
                    return@setPositiveButton
                }
                host.lifecycleScope.launch {
                    host.runApiAction("Đang gửi cho bệnh nhân…") {
                        host.api.createContribution(
                            host.api.csrf().token,
                            session.id,
                            ContributionInput(
                                if (type.selectedItemPosition == 1) "PRESCRIPTION" else "NOTE",
                                title.text.toString().trim(),
                                content.text.toString().trim()
                            )
                        )
                        host.message("Đã gửi. Nội dung chỉ được ghi nhận sau khi bệnh nhân duyệt.")
                        host.showDoctor()
                    }
                }
            }
            .show()
    }
}
