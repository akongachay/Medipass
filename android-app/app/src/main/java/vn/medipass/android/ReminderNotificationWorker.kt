package vn.medipass.android

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class ReminderNotificationWorker(context: Context, parameters: WorkerParameters) : Worker(context, parameters) {
    override fun doWork(): Result {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "Notification permission is not granted; skipping reminder.")
            return Result.success()
        }

        val type = inputData.getString(ReminderScheduler.KEY_TYPE)
        if (type.isNullOrBlank()) {
            return Result.failure()
        }
        if (inputData.getBoolean(ReminderScheduler.KEY_REPEAT, false)) {
            val zone = runCatching {
                ZoneId.of(inputData.getString(ReminderScheduler.KEY_TIME_ZONE) ?: ZoneId.systemDefault().id)
            }.getOrElse {
                Log.e(TAG, "Invalid reminder time zone.", it)
                return Result.failure()
            }
            val today = Instant.now().atZone(zone).toLocalDate()
            val start = inputData.getString(ReminderScheduler.KEY_START_DATE)?.let {
                runCatching { LocalDate.parse(it) }.getOrNull()
            }
            val end = inputData.getString(ReminderScheduler.KEY_END_DATE)?.let {
                runCatching { LocalDate.parse(it) }.getOrNull()
            }
            if (start != null && today.isBefore(start)) return Result.success()
            if (end != null && today.isAfter(end)) return Result.failure()
            val selectedDays = inputData.getIntArray(ReminderScheduler.KEY_DAYS_OF_WEEK)?.toSet().orEmpty()
            if (selectedDays.isNotEmpty() && today.dayOfWeek.value !in selectedDays) return Result.success()
        }
        val channelManager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            channelManager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "MediPass reminders", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }

        val heading = when (type) {
            "MEDICATION" -> "Đến giờ uống thuốc"
            "APPOINTMENT" -> "Sắp đến lịch tái khám"
            else -> "Đến lịch tái khám"
        }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(heading)
            .setContentText("Mở MediPass để xem chi tiết.")
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle("MediPass")
                    .setContentText("Bạn có một lời nhắc sức khỏe.")
                    .build()
            )
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(applicationContext).notify(
            inputData.getInt(ReminderScheduler.KEY_NOTIFICATION_ID, type.hashCode()),
            notification
        )
        return Result.success()
    }

    companion object {
        private const val TAG = "MediPassReminder"
        private const val CHANNEL_ID = "medipass_health_reminders"
    }
}
