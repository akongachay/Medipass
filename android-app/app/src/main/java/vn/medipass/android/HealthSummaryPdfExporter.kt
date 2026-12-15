package vn.medipass.android

import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import vn.medipass.android.api.ApiRecord
import vn.medipass.android.api.PatientProfile
import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

internal object HealthSummaryPdfExporter {
    fun create(fullName: String, email: String, profile: PatientProfile, records: List<ApiRecord>): ByteArray {
        val document = PdfDocument()
        val writer = PageWriter(document)
        val titlePaint = paint(20f, bold = true)
        val headingPaint = paint(13f, bold = true)
        val bodyPaint = paint(10.5f)
        val notePaint = paint(9f)
        val timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"))

        writer.paragraph("Tóm tắt hồ sơ sức khỏe · MediPass", titlePaint, lineHeight = 27f)
        writer.paragraph(
            listOf(fullName.takeIf(String::isNotBlank), email.takeIf(String::isNotBlank))
                .filterNotNull()
                .joinToString(" · ").ifBlank { "Bệnh nhân" },
            bodyPaint
        )
        writer.paragraph("Ngày xuất: " + timestamp, notePaint, after = 12f)

        writer.heading("Thông tin y tế", headingPaint)
        writer.paragraph("Nhóm máu: " + profile.bloodType.ifBlank { "Chưa cập nhật" }, bodyPaint)
        writer.paragraph("Dị ứng: " + profile.allergies.ifBlank { "Chưa cập nhật" }, bodyPaint)
        writer.paragraph("Bệnh nền: " + profile.chronicConditions.ifBlank { "Chưa cập nhật" }, bodyPaint)
        writer.paragraph("Thuốc đang dùng: " + profile.currentMedications.ifBlank { "Chưa cập nhật" }, bodyPaint)
        writer.paragraph(
            "Liên hệ khẩn cấp: " +
                listOf(profile.emergencyContactName, profile.emergencyContactPhone)
                    .filter(String::isNotBlank).joinToString(" · ").ifBlank { "Chưa cập nhật" },
            bodyPaint,
            after = 12f
        )

        writer.heading("Hồ sơ gần đây", headingPaint)
        if (records.isEmpty()) {
            writer.paragraph("Chưa có hồ sơ trên máy chủ.", bodyPaint)
        } else {
            records.take(MAX_RECORDS).forEach { record ->
                writer.paragraph(record.title + " · " + record.type, headingPaint, lineHeight = 17f)
                val dateAndPlace = listOf(record.date, record.place)
                    .filterNotNull().filter(String::isNotBlank).joinToString(" · ")
                if (dateAndPlace.isNotBlank()) writer.paragraph(dateAndPlace, notePaint)
                record.diagnosis?.takeIf(String::isNotBlank)?.let {
                    writer.paragraph("Chẩn đoán / ghi chú: " + it, bodyPaint)
                }
                record.prescriber?.takeIf(String::isNotBlank)?.let {
                    writer.paragraph("Người kê đơn: " + it, bodyPaint)
                }
                record.medications.forEach { medication ->
                    val details = listOf(
                        medication.strength,
                        medication.form,
                        medication.doseAmount.takeIf { it > 0.0 }?.let { it.toString() + " " + medication.doseUnit },
                        medication.timesPerDay.takeIf { it > 0 }?.let { it.toString() + " lần/ngày" }
                    ).filterNotNull().filter(String::isNotBlank).joinToString(" · ")
                    writer.paragraph(
                        "• " + medication.name + if (details.isBlank()) "" else " · " + details,
                        bodyPaint
                    )
                }
                record.labResult?.let { lab ->
                    writer.paragraph(
                        "Xét nghiệm: " + lab.testName + " · " + lab.value + " " + lab.unit +
                            " · " + lab.flag,
                        bodyPaint
                    )
                }
                writer.paragraph("", bodyPaint, after = 5f)
            }
            if (records.size > MAX_RECORDS) {
                writer.paragraph("Chỉ hiển thị " + MAX_RECORDS + " hồ sơ mới nhất.", notePaint)
            }
        }
        writer.paragraph(
            "Bản tóm tắt này được tạo từ dữ liệu MediPass và không thay thế chẩn đoán của nhân viên y tế.",
            notePaint,
            before = 18f
        )
        writer.finish()
        return try {
            ByteArrayOutputStream().use { output ->
                document.writeTo(output)
                output.toByteArray()
            }
        } finally {
            document.close()
        }
    }

    private fun paint(size: Float, bold: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xff172b24.toInt()
        textSize = size
        typeface = Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

    private class PageWriter(private val document: PdfDocument) {
        private var pageNumber = 0
        private var page: PdfDocument.Page? = null
        private var y = 0f

        init {
            startPage()
        }

        fun heading(value: String, style: Paint) {
            paragraph(value, style, lineHeight = 19f, before = 5f, after = 3f)
        }

        fun paragraph(
            value: String,
            style: Paint,
            lineHeight: Float = 14f,
            before: Float = 0f,
            after: Float = 0f
        ) {
            y += before
            value.replace("\r", "").split("\n").forEach { sourceLine ->
                val wrapped = wrap(sourceLine, style)
                wrapped.forEach { line ->
                    ensureSpace(lineHeight)
                    page!!.canvas.drawText(line, LEFT, y, style)
                    y += lineHeight
                }
            }
            y += after
        }

        fun finish() {
            finishPage()
        }

        private fun wrap(value: String, style: Paint): List<String> {
            if (value.isEmpty()) return listOf("")
            val words = value.split(Regex("\\s+"))
            val result = mutableListOf<String>()
            var line = ""
            words.forEach { word ->
                val candidate = if (line.isEmpty()) word else "$line $word"
                if (style.measureText(candidate) <= CONTENT_WIDTH) {
                    line = candidate
                } else {
                    if (line.isNotEmpty()) result += line
                    line = word
                }
            }
            if (line.isNotEmpty()) result += line
            return result
        }

        private fun ensureSpace(lineHeight: Float) {
            if (y + lineHeight > PAGE_HEIGHT - BOTTOM_MARGIN) {
                finishPage()
                startPage()
            }
        }

        private fun startPage() {
            pageNumber += 1
            page = document.startPage(
                PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create()
            )
            y = TOP_MARGIN
        }

        private fun finishPage() {
            val current = page ?: return
            val footer = paint(8.5f)
            current.canvas.drawText("MediPass · Trang " + pageNumber, LEFT, PAGE_HEIGHT - 24f, footer)
            document.finishPage(current)
            page = null
        }

        private companion object {
            const val PAGE_WIDTH = 595
            const val PAGE_HEIGHT = 842
            const val LEFT = 42f
            const val CONTENT_WIDTH = 511f
            const val TOP_MARGIN = 52f
            const val BOTTOM_MARGIN = 60f
        }
    }

    private const val MAX_RECORDS = 30
}
