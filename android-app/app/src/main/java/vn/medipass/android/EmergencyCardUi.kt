package vn.medipass.android

import android.app.AlertDialog
import android.graphics.Bitmap
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.setPadding
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import vn.medipass.android.api.PatientProfile

internal class EmergencyCardUi(private val host: MainActivity) {
    fun show() {
        host.lifecycleScope.launch {
            host.runApiAction("Đang tải hồ sơ sức khỏe…") {
                chooseFields(host.api.profile())
            }
        }
    }

    private fun chooseFields(profile: PatientProfile) {
        val fields = listOf(
            Field("Họ và tên", host.currentUser?.fullName.orEmpty()),
            Field("Nhóm máu", profile.bloodType),
            Field("Dị ứng", profile.allergies),
            Field("Bệnh nền", profile.chronicConditions),
            Field("Thuốc đang dùng", profile.currentMedications),
            Field(
                "Người liên hệ khẩn cấp",
                listOf(profile.emergencyContactName, profile.emergencyContactPhone)
                    .filter(String::isNotBlank)
                    .joinToString(" · ")
            )
        )
        val checks = fields.map { field ->
            CheckBox(host).apply {
                text = "${field.label}: ${field.value.ifBlank { "Chưa cập nhật" }}"
                isEnabled = field.value.isNotBlank()
                isChecked = field.value.isNotBlank()
            }
        }
        val content = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20)
            addView(host.label(
                "Chọn thông tin sẽ được ghi vào QR. Ai quét được mã đều có thể đọc nội dung.",
                14,
                true
            ))
            addView(host.label(
                "QR chỉ hiển thị trên thiết bị, không gửi dữ liệu lên máy chủ. Hãy chia sẻ trực tiếp với người hỗ trợ y tế.",
                13
            ))
            checks.forEach(::addView)
        }
        val dialog = AlertDialog.Builder(host)
            .setTitle("Thẻ y tế khẩn cấp")
            .setView(ScrollView(host).apply { addView(content) })
            .setNegativeButton("Hủy", null)
            .setPositiveButton("Tạo mã QR", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val selected = fields.zip(checks).filter { (_, check) -> check.isChecked }.map { it.first }
                if (selected.isEmpty()) {
                    host.message("Chọn ít nhất một mục có thông tin.")
                    return@setOnClickListener
                }
                if (selected.any { it.value.length > MAX_FIELD_LENGTH }) {
                    host.message("Một mục quá dài cho mã QR. Hãy rút gọn thông tin trong hồ sơ sức khỏe.")
                    return@setOnClickListener
                }
                val payload = buildString {
                    append("MEDIPASS | THẺ Y TẾ KHẨN CẤP\n")
                    selected.forEach { append(it.label).append(": ").append(it.value).append('\n') }
                }.trim()
                val bitmap = try {
                    host.createQr(payload)
                } catch (_: Exception) {
                    host.message("Không thể tạo QR. Hãy rút gọn thông tin rồi thử lại.")
                    return@setOnClickListener
                }
                dialog.dismiss()
                showQr(payload, bitmap)
            }
        }
        dialog.show()
    }

    private fun showQr(payload: String, bitmap: Bitmap) {
        val image = ImageView(host).apply {
            setImageBitmap(bitmap)
            contentDescription = "Mã QR thẻ y tế khẩn cấp"
            adjustViewBounds = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (280 * host.resources.displayMetrics.density).toInt()
            )
        }
        val content = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20)
            addView(image)
            addView(host.label(
                "Nội dung QR là văn bản có thể đọc bằng camera. Đóng thẻ sau khi nhân viên y tế đã quét.",
                13,
                true
            ))
            addView(host.label(payload, 12))
        }
        AlertDialog.Builder(host)
            .setTitle("Thẻ y tế khẩn cấp")
            .setView(ScrollView(host).apply { addView(content) })
            .setPositiveButton("Đóng", null)
            .show()
    }

    private data class Field(val label: String, val value: String)

    private companion object {
        const val MAX_FIELD_LENGTH = 240
    }
}
