package vn.medipass.android

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.runBlocking
import retrofit2.HttpException
import vn.medipass.android.api.SnoozeInput
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

class DoseActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val appContext = context.applicationContext
        Thread {
            try {
                runBlocking { handle(appContext, intent) }
            } finally {
                pending.finish()
            }
        }.start()
    }

    private suspend fun handle(context: Context, intent: Intent) {
        val notificationId = intent.getIntExtra(ReminderScheduler.KEY_NOTIFICATION_ID, 0)
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancel(notificationId)
        val app = context as MediPassApplication
        try {
            val api = app.api
            val doseLogId = intent.getStringExtra(ReminderScheduler.KEY_DOSE_LOG_ID)?.takeIf { it.isNotBlank() }
                ?: resolveDoseLog(api, intent)
            if (doseLogId.isNullOrBlank()) {
                notify(context, "Mở MediPass để ghi nhận liều.")
                return
            }
            val csrf = api.csrf().token
            when (intent.action) {
                ACTION_TAKEN -> api.markDoseTaken(csrf, doseLogId)
                ACTION_SKIP -> {
                    api.skipDose(csrf, doseLogId)
                    ReminderScheduler.cancelSnooze(context, doseLogId)
                }
                ACTION_SNOOZE -> {
                    val updated = api.snoozeDose(csrf, doseLogId, SnoozeInput(15))
                    ReminderScheduler.scheduleSnooze(context, updated)
                }
                else -> return
            }
            if (intent.action == ACTION_TAKEN) ReminderScheduler.cancelSnooze(context, doseLogId)
            notify(context, "Đã ghi nhận liều.")
        } catch (error: HttpException) {
            val text = if (error.code() == 401) "Hãy đăng nhập MediPass để ghi nhận liều."
            else "Không ghi nhận được từ thông báo. Mở MediPass để thử lại."
            notify(context, text)
        } catch (_: Exception) {
            notify(context, "Không ghi nhận được từ thông báo. Mở MediPass để thử lại.")
        }
    }

    private suspend fun resolveDoseLog(api: vn.medipass.android.api.MediPassApi, intent: Intent): String? {
        val reminderId = intent.getStringExtra(ReminderScheduler.KEY_REMINDER_ID).orEmpty()
        val scheduledAt = intent.getStringExtra(ReminderScheduler.KEY_SCHEDULED_AT).orEmpty()
        val scheduled = runCatching { Instant.parse(scheduledAt).truncatedTo(ChronoUnit.SECONDS) }.getOrNull()
            ?: return null
        val date = scheduled.atZone(ZoneId.systemDefault()).toLocalDate()
        return api.doseLogs(date.toString()).firstOrNull { log ->
            log.reminderId == reminderId &&
                runCatching { Instant.parse(log.scheduledAt).truncatedTo(ChronoUnit.SECONDS) == scheduled }.getOrDefault(false)
        }?.id
    }

    private fun notify(context: Context, text: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                android.app.NotificationChannel(
                    HealthNotifications.CHANNEL_ID,
                    "MediPass reminders",
                    NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }
        val posted = androidx.core.app.NotificationCompat.Builder(context, HealthNotifications.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("MediPass")
            .setContentText(text)
            .setVisibility(androidx.core.app.NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .build()
        androidx.core.app.NotificationManagerCompat.from(context).notify(87002, posted)
    }

    companion object {
        const val ACTION_TAKEN = "vn.medipass.android.DOSE_TAKEN"
        const val ACTION_SKIP = "vn.medipass.android.DOSE_SKIP"
        const val ACTION_SNOOZE = "vn.medipass.android.DOSE_SNOOZE"
    }
}
