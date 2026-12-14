package vn.medipass.android

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.InputType
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.core.view.setPadding
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import vn.medipass.android.api.AdherenceSummary
import vn.medipass.android.api.Appointment
import vn.medipass.android.api.AppointmentInput
import vn.medipass.android.api.AppointmentStatusInput
import vn.medipass.android.api.DoseLog
import vn.medipass.android.api.MediPassApi
import vn.medipass.android.api.Reminder
import vn.medipass.android.api.ReminderInput
import vn.medipass.android.api.ShareSession
import vn.medipass.android.api.SnoozeInput
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Calendar

internal class HealthScheduleUi(
    private val activity: FragmentActivity,
    private val api: MediPassApi,
    private val runApiAction: suspend (String, suspend () -> Unit) -> Unit,
    private val onRefresh: () -> Unit,
    private val showMessage: (String) -> Unit
) {
    fun addReminderDialog(prefillTitle: String = "", prefillDetails: String = "") {
        val types = arrayOf("Nhắc uống thuốc", "Nhắc tái khám")
        val type = Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, types)
            if (prefillTitle.isNotBlank()) setSelection(0)
        }
        val title = editText("Tên thuốc hoặc nội dung nhắc", prefillTitle)
        val details = editText("Liều dùng / ghi chú", prefillDetails)
        val times = editText("Giờ trong ngày, ví dụ 08:00,14:00,20:00", "09:00")
        val repeat = CheckBox(activity).apply { text = "Lặp theo các ngày đã chọn" }
        val selectedDays = BooleanArray(7)
        val dayLabels = arrayOf("Thứ Hai", "Thứ Ba", "Thứ Tư", "Thứ Năm", "Thứ Sáu", "Thứ Bảy", "Chủ nhật")
        val daysButton = Button(activity).apply { text = "Chọn ngày trong tuần" }
        daysButton.setOnClickListener {
            android.app.AlertDialog.Builder(activity)
                .setTitle("Ngày lặp")
                .setMultiChoiceItems(dayLabels, selectedDays) { _, index, checked ->
                    selectedDays[index] = checked
                    if (checked) repeat.isChecked = true
                }
                .setPositiveButton("Xong", null)
                .show()
        }
        val startDate = dateField("Ngày bắt đầu", LocalDate.now())
        val endDate = dateField("Ngày kết thúc (không bắt buộc)", null)
        val form = column(type, title, details, times, repeat, daysButton, startDate, endDate)
        showForm(if (prefillTitle.isBlank()) "Tạo lời nhắc" else "Tạo nhắc từ đơn thuốc", form, "Lưu") {
            val name = title.text.toString().trim()
            val scheduleTimes = times.text.toString().split(',')
                .map(String::trim)
                .filter(String::isNotEmpty)
            val start = runCatching { LocalDate.parse(startDate.text.toString().trim()) }.getOrNull()
            val finish = endDate.text.toString().trim().takeIf(String::isNotEmpty)
                ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            val parsedTimes = scheduleTimes.mapNotNull { runCatching { LocalTime.parse(it) }.getOrNull() }
            if (name.isBlank() || start == null || scheduleTimes.isEmpty() || parsedTimes.size != scheduleTimes.size ||
                parsedTimes.size > 6 || parsedTimes.distinct().size != parsedTimes.size ||
                (endDate.text.isNotBlank() && finish == null) || (finish != null && finish.isBefore(start))) {
                showMessage("Kiểm tra tên, ngày và giờ (HH:mm); nhập 1-6 giờ duy nhất.")
                return@showForm
            }
            val days = selectedDays.indices.filter { selectedDays[it] }.map { it + 1 }
            val shouldRepeat = repeat.isChecked || days.isNotEmpty()
            val zone = ZoneId.systemDefault()
            val dueAt = start.atTime(parsedTimes.first()).atZone(zone).toInstant()
            save("Đang lưu lời nhắc…") {
                val reminder = api.createReminder(
                    api.csrf().token,
                    ReminderInput(
                        if (type.selectedItemPosition == 0) "MEDICATION" else "FOLLOW_UP",
                        name,
                        details.text.toString().trim(),
                        dueAt.toString(),
                        shouldRepeat,
                        scheduleTimes,
                        days,
                        start.toString(),
                        finish?.toString().orEmpty(),
                        zone.id
                    )
                )
                ReminderScheduler.schedule(activity, reminder)
                onRefresh()
            }
        }
    }

    fun reminderCard(reminder: Reminder): View =
        LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12)
            setBackgroundColor(0xffffffff.toInt())
            addView(label("${reminder.title} · ${timeText(reminder.dueAt)}", 14, true))
            val schedule = reminder.times.joinToString(", ").ifBlank { timeText(reminder.dueAt) }
            val days = reminder.daysOfWeek.joinToString(", ") { dayLabel(it) }
            addView(label(
                "${if (reminder.type == "MEDICATION") "Uống thuốc" else "Tái khám"} · $schedule\n" +
                    (days.takeIf(String::isNotBlank)?.let { "Lặp: $it\n" } ?: "") +
                    reminder.details,
                12
            ))
            addView(action("Xóa lời nhắc") {
                launch("Đang xóa lời nhắc…") {
                    api.deleteReminder(api.csrf().token, reminder.id)
                    ReminderScheduler.cancel(activity, reminder.id)
                    onRefresh()
                }
            })
        }

    fun addAppointmentDialog() {
        val title = editText("Nội dung tái khám")
        val facility = editText("Cơ sở khám")
        val doctor = editText("Bác sĩ (không bắt buộc)")
        val department = editText("Khoa (không bắt buộc)")
        val purpose = editText("Mục đích khám")
        val preparation = editText("Cần chuẩn bị (vd. nhịn ăn 8 giờ)")
        val date = dateField("Ngày hẹn (YYYY-MM-DD)", LocalDate.now().plusDays(1))
        val time = editText("Giờ hẹn (HH:mm)", "09:00")
        time.inputType = InputType.TYPE_CLASS_DATETIME
        time.setOnClickListener {
            val parsed = runCatching { LocalTime.parse(time.text.toString()) }.getOrDefault(LocalTime.of(9, 0))
            TimePickerDialog(activity, { _, hour, minute ->
                time.setText(String.format("%02d:%02d", hour, minute))
            }, parsed.hour, parsed.minute, true).show()
        }
        showForm(
            "Tạo lịch tái khám",
            column(title, facility, doctor, department, purpose, preparation, date, time),
            "Lưu lịch"
        ) {
            val startsAt = runCatching {
                LocalDate.parse(date.text.toString().trim())
                    .atTime(LocalTime.parse(time.text.toString().trim()))
                    .atZone(ZoneId.systemDefault()).toInstant()
            }.getOrNull()
            if (title.text.isBlank() || facility.text.isBlank() || startsAt == null) {
                showMessage("Nhập nội dung, cơ sở khám, ngày và giờ hợp lệ.")
                return@showForm
            }
            save("Đang lưu lịch tái khám…") {
                val appointment = api.createAppointment(
                    api.csrf().token,
                    AppointmentInput(
                        title.text.toString().trim(),
                        startsAt.toString(),
                        facility.text.toString().trim(),
                        doctor.text.toString().trim(),
                        department.text.toString().trim(),
                        purpose.text.toString().trim(),
                        preparation.text.toString().trim()
                    )
                )
                AppointmentScheduler.schedule(activity, appointment)
                onRefresh()
            }
        }
    }

    fun loadToday(
        container: LinearLayout,
        pendingShares: List<ShareSession> = emptyList(),
        pendingCard: (ShareSession) -> View = { View(activity) }
    ) {
        container.removeAllViews()
        activity.lifecycleScope.launch {
            try {
                container.addView(label("Yêu cầu đang chờ", 16, true))
                if (pendingShares.isEmpty()) {
                    container.addView(label("Không có yêu cầu chia sẻ đang chờ duyệt.", 13))
                } else {
                    pendingShares.forEach { container.addView(pendingCard(it)) }
                }
                val adherence = runCatching {
                    api.doseAdherence(7, ZoneId.systemDefault().id)
                }.getOrNull()
                container.addView(adherenceCard(adherence))
                val today = LocalDate.now()
                val doseLogs = api.doseLogs(today.toString())
                if (doseLogs.isEmpty()) {
                    container.addView(label("Hôm nay chưa có liều thuốc đến lịch.", 13))
                }
                doseLogs.forEach { container.addView(doseLogCard(it)) }

                val now = Instant.now()
                val weekEnd = now.plusSeconds(7 * 24 * 60 * 60L)
                val upcoming = api.appointments()
                    .filter { it.status == "BOOKED" }
                    .filter {
                        val at = runCatching { Instant.parse(it.startsAt) }.getOrNull()
                        at != null && !at.isBefore(now) && at.isBefore(weekEnd)
                    }
                    .sortedBy { it.startsAt }
                container.addView(label("Lịch hẹn trong 7 ngày", 16, true))
                if (upcoming.isEmpty()) container.addView(label("Chưa có lịch hẹn sắp tới.", 13))
                upcoming.forEach {
                    AppointmentScheduler.schedule(activity, it)
                    container.addView(appointmentCard(it))
                }
            } catch (error: Exception) {
                container.addView(label("Không tải được lịch hôm nay: ${error.localizedMessage ?: "lỗi API"}", 13))
            }
        }
    }

    private fun adherenceCard(summary: AdherenceSummary?) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(12)
        setBackgroundColor(0xffffffff.toInt())
        if (summary == null) {
            addView(label("Chưa tải được thống kê tuân thủ.", 13))
            return@apply
        }
        val percent = summary.adherencePercent
        addView(label(
            if (percent == null) "Tuân thủ 7 ngày: chưa có liều đã chốt"
            else "Tuân thủ 7 ngày: $percent% đã uống (${summary.taken}/${summary.taken + summary.skipped + summary.missed})",
            14,
            true
        ))
        summary.byDay.forEach { day ->
            val total = (day.taken + day.skipped + day.missed + day.pending + day.snoozed).coerceAtLeast(1)
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(label(day.date.takeLast(5), 12), LinearLayout.LayoutParams(120, -2))
            val bar = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(0, 28, 1f)
            }
            fun segment(weight: Int, color: Int) {
                if (weight <= 0) return
                bar.addView(View(activity).apply {
                    setBackgroundColor(color)
                    layoutParams = LinearLayout.LayoutParams(0, -1, weight.toFloat() / total)
                })
            }
            segment(day.taken, 0xff1b7a5a.toInt())
            segment(day.pending + day.snoozed, 0xfff2c14e.toInt())
            segment(day.skipped, 0xff8aa0b2.toInt())
            segment(day.missed, 0xffc45050.toInt())
            if (bar.childCount == 0) {
                bar.addView(View(activity).apply {
                    setBackgroundColor(0xffe6eeea.toInt())
                    layoutParams = LinearLayout.LayoutParams(-1, -1)
                })
            }
            row.addView(bar)
            addView(row)
        }
        addView(label("Xanh: đã uống · vàng: đang chờ · xám: bỏ qua · đỏ: quên", 12))
    }

    private fun doseLogCard(log: DoseLog) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(12)
        setBackgroundColor(0xffffffff.toInt())
        addView(label("${timeText(log.scheduledAt)} · ${log.title}", 14, true))
        addView(label(statusLabel(log.status, log.snoozeCount), 12))
        if (log.status == "PENDING" || log.status == "SNOOZED" || log.status == "MISSED") {
            val actions = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            actions.addView(action("Đã uống") {
                launch("Đang ghi nhận liều…") {
                    api.markDoseTaken(api.csrf().token, log.id)
                    ReminderScheduler.cancelSnooze(activity, log.id)
                    onRefresh()
                }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            if (log.status != "MISSED" && log.snoozeCount < 3) {
                actions.addView(action("Hoãn") { snoozeDialog(log) }, LinearLayout.LayoutParams(0, -2, 1f))
            }
            actions.addView(action("Bỏ qua") {
                launch("Đang cập nhật liều…") {
                    api.skipDose(api.csrf().token, log.id)
                    ReminderScheduler.cancelSnooze(activity, log.id)
                    onRefresh()
                }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(actions)
        }
    }

    private fun snoozeDialog(log: DoseLog) {
        val options = arrayOf("5 phút", "10 phút", "15 phút", "30 phút")
        val values = intArrayOf(5, 10, 15, 30)
        android.app.AlertDialog.Builder(activity)
            .setTitle("Hoãn liều")
            .setItems(options) { _, index ->
                launch("Đang hoãn liều…") {
                    val updated = api.snoozeDose(api.csrf().token, log.id, SnoozeInput(values[index]))
                    ReminderScheduler.scheduleSnooze(activity, updated)
                    onRefresh()
                }
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun appointmentCard(appointment: Appointment) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(12)
        setBackgroundColor(0xffffffff.toInt())
        addView(label(
            "${appointment.title} · ${timeText(appointment.startsAt)}\n${appointment.facilityName}" +
                (appointment.doctorName.takeIf(String::isNotBlank)?.let { "\nBác sĩ: $it" } ?: "") +
                (appointment.preparation.takeIf(String::isNotBlank)?.let { "\nChuẩn bị: $it" } ?: ""),
            13,
            true
        ))
        val actions = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(action("Đã đi khám") {
            launch("Đang cập nhật lịch hẹn…") {
                api.updateAppointmentStatus(api.csrf().token, appointment.id, AppointmentStatusInput("ATTENDED"))
                AppointmentScheduler.cancel(activity, appointment.id)
                onRefresh()
            }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        actions.addView(action("Hủy lịch") {
            launch("Đang hủy lịch hẹn…") {
                api.updateAppointmentStatus(api.csrf().token, appointment.id, AppointmentStatusInput("CANCELLED"))
                AppointmentScheduler.cancel(activity, appointment.id)
                onRefresh()
            }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(actions)
    }

    private fun save(loading: String, action: suspend () -> Unit) {
        activity.lifecycleScope.launch { runApiAction(loading, action) }
    }

    private fun launch(loading: String, action: suspend () -> Unit) = save(loading, action)

    private fun showForm(title: String, content: View, positive: String, onSave: () -> Unit) {
        android.app.AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(ScrollView(activity).apply { addView(content) })
            .setNegativeButton("Hủy", null)
            .setPositiveButton(positive) { _, _ -> onSave() }
            .show()
    }

    private fun dateField(hint: String, initial: LocalDate?): EditText =
        editText(hint, initial?.toString().orEmpty()).apply {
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

    private fun editText(hint: String, initial: String = "") = EditText(activity).apply {
        this.hint = hint
        setText(initial)
    }

    private fun column(vararg views: View) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(20)
        views.forEach { addView(it) }
    }

    private fun action(text: String, onClick: () -> Unit) = Button(activity).apply {
        this.text = text
        setOnClickListener { onClick() }
    }

    private fun label(text: String, size: Int, bold: Boolean = false) = TextView(activity).apply {
        this.text = text
        textSize = size.toFloat()
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(8)
    }

    private fun timeText(value: String): String = runCatching {
        DateTimeFormatter.ofPattern("dd/MM HH:mm")
            .withZone(ZoneId.systemDefault()).format(Instant.parse(value))
    }.getOrDefault(value)

    private fun dayLabel(day: Int): String =
        arrayOf("Thứ Hai", "Thứ Ba", "Thứ Tư", "Thứ Năm", "Thứ Sáu", "Thứ Bảy", "Chủ nhật")
            .getOrElse(day - 1) { "?" }

    private fun statusLabel(status: String, snoozeCount: Int): String = when (status) {
        "PENDING" -> "Đang chờ"
        "TAKEN" -> "Đã uống"
        "SNOOZED" -> "Đã hoãn $snoozeCount/3 lần"
        "SKIPPED" -> "Đã bỏ qua"
        "MISSED" -> "Quên uống"
        else -> status
    }
}
