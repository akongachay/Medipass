package vn.medipass.android

import android.content.Context
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import vn.medipass.android.api.Reminder
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

object ReminderScheduler {
    fun schedule(context: Context, reminder: Reminder) {
        val workManager = WorkManager.getInstance(context)
        val name = "medipass-reminder-${reminder.id}"
        val due = try {
            Instant.parse(reminder.dueAt)
        } catch (error: Exception) {
            throw IllegalArgumentException("Invalid reminder time from server: ${reminder.id}", error)
        }
        val now = Instant.now()
        val next = if (reminder.repeatDaily) {
            var value = due
            while (!value.isAfter(now)) value = value.plus(Duration.ofDays(1))
            value
        } else {
            due
        }
        val delayMillis = Duration.between(now, next).toMillis().coerceAtLeast(0)
        val input = Data.Builder()
            .putString(KEY_TYPE, reminder.type)
            .putInt(KEY_NOTIFICATION_ID, reminder.id.hashCode())
            .build()

        if (reminder.repeatDaily) {
            val request = PeriodicWorkRequestBuilder<ReminderNotificationWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
                .setInputData(input)
                .build()
            workManager.enqueueUniquePeriodicWork(name, ExistingPeriodicWorkPolicy.UPDATE, request)
        } else if (due.isAfter(now)) {
            val request = OneTimeWorkRequestBuilder<ReminderNotificationWorker>()
                .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
                .setInputData(input)
                .build()
            workManager.enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, request)
        } else {
            workManager.cancelUniqueWork(name)
        }
    }

    fun cancel(context: Context, reminderId: String) {
        WorkManager.getInstance(context).cancelUniqueWork("medipass-reminder-$reminderId")
    }

    internal const val KEY_TYPE = "type"
    internal const val KEY_NOTIFICATION_ID = "notification_id"
}
