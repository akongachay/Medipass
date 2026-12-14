package vn.medipass.android

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

internal object HealthNotifications {
    const val CHANNEL_ID = "medipass_health_reminders"

    fun show(
        context: Context,
        type: String,
        notificationId: Int,
        reminderId: String,
        scheduledAt: String,
        doseLogId: String
    ) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) {
            return
        }
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "MediPass reminders", NotificationManager.IMPORTANCE_HIGH)
            )
        }
        val heading = when (type) {
            "MEDICATION" -> "Đến giờ uống thuốc"
            "APPOINTMENT" -> "Sắp đến lịch tái khám"
            else -> "Đến lịch tái khám"
        }
        val open = PendingIntent.getActivity(
            context,
            notificationId,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(heading)
            .setContentText("Mở MediPass để xem chi tiết.")
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(open)
            .setPublicVersion(
                NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle("MediPass")
                    .setContentText("Bạn có một lời nhắc sức khỏe.")
                    .build()
            )
            .setAutoCancel(true)
        if (type == "MEDICATION") {
            builder.addAction(0, "Đã uống", actionIntent(context, DoseActionReceiver.ACTION_TAKEN, notificationId, reminderId, scheduledAt, doseLogId, 1))
            builder.addAction(0, "Hoãn 15 phút", actionIntent(context, DoseActionReceiver.ACTION_SNOOZE, notificationId, reminderId, scheduledAt, doseLogId, 2))
            builder.addAction(0, "Bỏ qua", actionIntent(context, DoseActionReceiver.ACTION_SKIP, notificationId, reminderId, scheduledAt, doseLogId, 3))
        }
        NotificationManagerCompat.from(context).notify(notificationId, builder.build())
    }

    private fun actionIntent(
        context: Context,
        action: String,
        notificationId: Int,
        reminderId: String,
        scheduledAt: String,
        doseLogId: String,
        slot: Int
    ): PendingIntent {
        val intent = Intent(context, DoseActionReceiver::class.java).apply {
            this.action = action
            putExtra(ReminderScheduler.KEY_NOTIFICATION_ID, notificationId)
            putExtra(ReminderScheduler.KEY_REMINDER_ID, reminderId)
            putExtra(ReminderScheduler.KEY_SCHEDULED_AT, scheduledAt)
            putExtra(ReminderScheduler.KEY_DOSE_LOG_ID, doseLogId)
        }
        return PendingIntent.getBroadcast(
            context,
            notificationId * 10 + slot,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
