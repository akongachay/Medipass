package vn.medipass.android

import android.app.DatePickerDialog
import android.text.InputType
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import androidx.fragment.app.FragmentActivity
import androidx.core.view.setPadding
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import vn.medipass.android.api.ApiRecord
import vn.medipass.android.api.LabResultInput
import vn.medipass.android.api.MediPassApi
import vn.medipass.android.api.MedicationItemInput
import vn.medipass.android.api.PrescriptionInput
import vn.medipass.android.api.RecordInput
import vn.medipass.android.api.RecordUpdateInput
import java.time.LocalDate
import java.util.Calendar

internal class HealthRecordEditor(
    private val activity: FragmentActivity,
    private val api: MediPassApi,
    private val runApiAction: suspend (String, suspend () -> Unit) -> Unit,
    private val onSaved: () -> Unit,
    private val showMessage: (String) -> Unit
) {
    fun addGenericRecord() {
        val title = editText("Tên hồ sơ")
        val types = arrayOf("Lần khám", "Tài liệu", "Ghi chú")
        val type = Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, types)
        }
        val place = editText("Cơ sở khám")
        val diagnosis = editText("Chẩn đoán / ghi chú khám")
        val date = dateField(LocalDate.now().toString())
        val form = column(title, type, date, place, diagnosis)
        showForm("Thêm hồ sơ", form, "Lưu") {
            val name = title.text.toString().trim()
            val facility = place.text.toString().trim()
            if (name.isBlank() || facility.isBlank()) {
                showMessage("Nhập tên hồ sơ và cơ sở khám.")
                return@showForm
            }
            save("Đang lưu hồ sơ…") {
                api.createRecord(
                    api.csrf().token,
                    RecordInput(name, type.selectedItem.toString(), date.text.toString().trim(),
                        facility, diagnosis.text.toString().trim())
                )
            }
        }
    }

    fun editRecord(record: ApiRecord) {
        val title = editText("Tên hồ sơ", record.title)
        val typeValues = (listOf("Đơn thuốc", "Xét nghiệm", "Lần khám", "Tài liệu", "Ghi chú") + record.type).distinct()
        val type = Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, typeValues)
            setSelection(typeValues.indexOf(record.type))
        }
        val date = dateField(record.date.orEmpty())
        val place = editText("Cơ sở khám", record.place.orEmpty())
        val diagnosis = editText("Chẩn đoán / ghi chú", record.diagnosis.orEmpty())
        showForm("Sửa hồ sơ", column(title, type, date, place, diagnosis), "Lưu thay đổi") {
            val name = title.text.toString().trim()
            val facility = place.text.toString().trim()
            if (name.isBlank() || date.text.isBlank() || facility.isBlank()) {
                showMessage("Tên, ngày và cơ sở khám không được để trống.")
                return@showForm
            }
            save("Đang cập nhật hồ sơ…") {
                api.updateRecord(
                    api.csrf().token,
                    record.id,
                    RecordUpdateInput(
                        name, type.selectedItem.toString(), date.text.toString().trim(),
                        facility, diagnosis.text.toString().trim(), record.version
                    )
                )
            }
        }
    }

    fun addPrescription() {
        val title = editText("Tên đơn thuốc")
        val date = dateField(LocalDate.now().toString())
        val place = editText("Cơ sở khám")
        val diagnosis = editText("Chẩn đoán")
        val prescriber = editText("Người kê đơn")
        val medicationList = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val medications = mutableListOf<MedicationItemInput>()
        val addMedication = Button(activity).apply { text = "Thêm thuốc" }
        fun renderMedications() {
            medicationList.removeAllViews()
            if (medications.isEmpty()) {
                medicationList.addView(label("Chưa thêm thuốc.", 13))
            }
            medications.forEachIndexed { index, medication ->
                medicationList.addView(label(
                    "${medication.name} · ${medication.strength}\n" +
                        "${medication.doseAmount} ${medication.doseUnit} · " +
                        "${medication.timesPerDay} lần/ngày · ${medication.durationDays} ngày",
                    13
                ))
                medicationList.addView(Button(activity).apply {
                    text = "Xóa thuốc ${index + 1}"
                    setOnClickListener {
                        medications.removeAt(index)
                        renderMedications()
                    }
                })
            }
        }
        addMedication.setOnClickListener {
            medicationDialog { medications.add(it); renderMedications() }
        }
        renderMedications()
        val form = column(title, date, place, diagnosis, prescriber, addMedication, medicationList)
        showForm("Đơn thuốc có cấu trúc", form, "Lưu đơn thuốc") {
            val name = title.text.toString().trim()
            val facility = place.text.toString().trim()
            val doctor = prescriber.text.toString().trim()
            if (name.isBlank() || facility.isBlank() || doctor.isBlank() || medications.isEmpty()) {
                showMessage("Nhập tên đơn, cơ sở khám, người kê và ít nhất một thuốc.")
                return@showForm
            }
            save("Đang lưu đơn thuốc…") {
                api.createPrescription(
                    api.csrf().token,
                    PrescriptionInput(
                        name, date.text.toString().trim(), facility, diagnosis.text.toString().trim(),
                        doctor, medications.toList()
                    )
                )
            }
        }
    }

    fun addLabResult() {
        val title = editText("Tên phiếu xét nghiệm")
        val date = dateField(LocalDate.now().toString())
        val facility = editText("Nơi xét nghiệm")
        val testName = editText("Tên chỉ số / xét nghiệm")
        val value = editText("Kết quả số").apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        }
        val unit = editText("Đơn vị")
        val low = editText("Ngưỡng thấp (không bắt buộc)").apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        }
        val high = editText("Ngưỡng cao (không bắt buộc)").apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        }
        showForm("Kết quả xét nghiệm", column(title, date, facility, testName, value, unit, low, high), "Lưu kết quả") {
            val number = value.text.toString().trim().toDoubleOrNull()
            val lowValue = low.text.toString().trim().takeIf(String::isNotEmpty)?.toDoubleOrNull()
            val highValue = high.text.toString().trim().takeIf(String::isNotEmpty)?.toDoubleOrNull()
            if (title.text.isBlank() || facility.text.isBlank() || testName.text.isBlank() ||
                number == null || unit.text.isBlank() ||
                (low.text.isNotBlank() && lowValue == null) || (high.text.isNotBlank() && highValue == null)) {
                showMessage("Kiểm tra tên, nơi xét nghiệm, giá trị và ngưỡng tham chiếu.")
                return@showForm
            }
            save("Đang lưu kết quả xét nghiệm…") {
                api.createLabResult(
                    api.csrf().token,
                    LabResultInput(
                        title.text.toString().trim(), date.text.toString().trim(), facility.text.toString().trim(),
                        testName.text.toString().trim(), number, unit.text.toString().trim(), lowValue, highValue
                    )
                )
            }
        }
    }

    private fun medicationDialog(onAdded: (MedicationItemInput) -> Unit) {
        val name = editText("Tên thuốc")
        val ingredient = editText("Hoạt chất (không bắt buộc)")
        val strength = editText("Hàm lượng (vd. 500 mg)")
        val form = editText("Dạng thuốc (viên / siro / tiêm)")
        val dose = editText("Liều mỗi lần").apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        val doseUnit = editText("Đơn vị liều")
        val times = editText("Số lần mỗi ngày (1-6)").apply { inputType = InputType.TYPE_CLASS_NUMBER }
        val days = editText("Số ngày dùng (1-365)").apply { inputType = InputType.TYPE_CLASS_NUMBER }
        val instructions = editText("Cách dùng / trước-sau ăn")
        showForm(
            "Thêm thuốc",
            column(name, ingredient, strength, form, dose, doseUnit, times, days, instructions),
            "Thêm"
        ) {
            val amount = dose.text.toString().trim().toDoubleOrNull()
            val frequency = times.text.toString().toIntOrNull()
            val duration = days.text.toString().toIntOrNull()
            if (name.text.isBlank() || strength.text.isBlank() || form.text.isBlank() ||
                amount == null || amount <= 0 || doseUnit.text.isBlank() ||
                frequency == null || frequency !in 1..6 || duration == null || duration !in 1..365) {
                showMessage("Nhập đủ thông tin thuốc; liều phải dương, 1-6 lần/ngày và 1-365 ngày.")
                return@showForm
            }
            onAdded(
                MedicationItemInput(
                    name.text.toString().trim(), ingredient.text.toString().trim(),
                    strength.text.toString().trim(), form.text.toString().trim(), amount,
                    doseUnit.text.toString().trim(), frequency, duration, instructions.text.toString().trim()
                )
            )
        }
    }

    private fun save(loading: String, request: suspend () -> Any) {
        activity.lifecycleScope.launch {
            runApiAction(loading) {
                request()
                onSaved()
            }
        }
    }

    private fun showForm(title: String, content: View, positiveLabel: String, onPositive: () -> Unit) {
        android.app.AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(ScrollView(activity).apply { addView(content) })
            .setNegativeButton("Hủy", null)
            .setPositiveButton(positiveLabel) { _, _ -> onPositive() }
            .show()
    }

    private fun dateField(value: String) = editText("Ngày (YYYY-MM-DD)", value).apply {
        inputType = InputType.TYPE_CLASS_TEXT
        setOnClickListener {
            val current = runCatching { LocalDate.parse(text.toString()) }.getOrDefault(LocalDate.now())
            val calendar = Calendar.getInstance().apply {
                set(current.year, current.monthValue - 1, current.dayOfMonth)
            }
            DatePickerDialog(
                activity,
                { _, year, month, day -> setText(LocalDate.of(year, month + 1, day).toString()) },
                calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH), calendar.get(Calendar.DAY_OF_MONTH)
            ).show()
        }
    }

    private fun editText(hintText: String, value: String = "") = EditText(activity).apply {
        hint = hintText
        setText(value)
    }

    private fun column(vararg views: View) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(20)
        views.forEach { addView(it) }
    }

    private fun label(text: String, size: Int) = android.widget.TextView(activity).apply {
        this.text = text
        textSize = size.toFloat()
        setPadding(8)
    }
}
