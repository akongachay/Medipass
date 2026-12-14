package vn.medipass.android

import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.setPadding
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import vn.medipass.android.api.FamilyMember
import vn.medipass.android.api.FamilyMemberInput
import vn.medipass.android.api.MediPassApi

internal class FamilyRecordsUi(
    private val activity: FragmentActivity,
    private val api: MediPassApi,
    private val runApiAction: suspend (String, suspend () -> Unit) -> Unit,
    private val showMessage: (String) -> Unit
) {
    fun show() {
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20)
        }
        val dialog = android.app.AlertDialog.Builder(activity)
            .setTitle("Hồ sơ người thân")
            .setView(ScrollView(activity).apply { addView(container) })
            .setNegativeButton("Đóng", null)
            .setPositiveButton("Thêm người thân", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                addDialog { load(container) }
            }
        }
        dialog.show()
        load(container)
    }

    private fun load(container: LinearLayout) {
        container.removeAllViews()
        activity.lifecycleScope.launch {
            try {
                val members = api.familyMembers()
                if (members.isEmpty()) container.addView(label("Chưa có hồ sơ người thân.", 13))
                members.forEach { member -> container.addView(card(member) { load(container) }) }
            } catch (error: Exception) {
                container.addView(label(error.localizedMessage ?: "Không tải được hồ sơ người thân.", 13))
            }
        }
    }

    private fun card(member: FamilyMember, onChanged: () -> Unit) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(12)
        setBackgroundColor(0xffffffff.toInt())
        val allergy = member.allergies.takeIf(String::isNotBlank)?.let { "\nDị ứng: $it" }.orEmpty()
        addView(label("${member.displayName} · ${member.relationship}", 14, true))
        addView(label(
            listOf(member.dateOfBirth, member.bloodType).filter(String::isNotBlank).joinToString(" · ") +
                allergy + member.notes.takeIf(String::isNotBlank)?.let { "\n$it" }.orEmpty(),
            12
        ))
        if (member.allergies.isNotBlank()) {
            addView(label("Cảnh báo dị ứng: ${member.allergies}", 13, true).apply {
                setTextColor(0xff991b1b.toInt())
            })
        }
        addView(Button(activity).apply {
            text = "Xóa hồ sơ này"
            setOnClickListener {
                activity.lifecycleScope.launch {
                    runApiAction("Đang xóa hồ sơ người thân…") {
                        api.deleteFamilyMember(api.csrf().token, member.id)
                        onChanged()
                    }
                }
            }
        })
    }

    private fun addDialog(onSaved: () -> Unit) {
        val name = edit("Họ tên")
        val relationship = edit("Quan hệ (vd. con, bố, mẹ)")
        val birth = edit("Ngày sinh YYYY-MM-DD (không bắt buộc)")
        val blood = edit("Nhóm máu")
        val allergies = edit("Dị ứng")
        val notes = edit("Ghi chú sức khỏe")
        val form = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20)
            listOf(name, relationship, birth, blood, allergies, notes).forEach { addView(it) }
        }
        android.app.AlertDialog.Builder(activity)
            .setTitle("Thêm hồ sơ người thân")
            .setView(ScrollView(activity).apply { addView(form) })
            .setNegativeButton("Hủy", null)
            .setPositiveButton("Lưu") { _, _ ->
                if (name.text.isBlank() || relationship.text.isBlank()) {
                    showMessage("Nhập họ tên và quan hệ.")
                    return@setPositiveButton
                }
                val birthText = birth.text.toString().trim()
                if (birthText.isNotEmpty() && runCatching { java.time.LocalDate.parse(birthText) }.isFailure) {
                    showMessage("Ngày sinh cần đúng định dạng YYYY-MM-DD.")
                    return@setPositiveButton
                }
                activity.lifecycleScope.launch {
                    runApiAction("Đang lưu hồ sơ người thân…") {
                        api.createFamilyMember(
                            api.csrf().token,
                            FamilyMemberInput(
                                name.text.toString().trim(),
                                relationship.text.toString().trim(),
                                birthText,
                                blood.text.toString().trim(),
                                allergies.text.toString().trim(),
                                notes.text.toString().trim()
                            )
                        )
                        onSaved()
                    }
                }
            }
            .show()
    }

    private fun edit(hint: String) = EditText(activity).apply { this.hint = hint }

    private fun label(text: String, size: Int, bold: Boolean = false) = TextView(activity).apply {
        this.text = text
        textSize = size.toFloat()
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(8)
    }
}
