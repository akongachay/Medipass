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
        val channelManager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            channelManager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "MediPass reminders", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }

        val heading = if (type == "MEDICATION") "Đến giờ uống thuốc" else "Đến lịch tái khám"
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
