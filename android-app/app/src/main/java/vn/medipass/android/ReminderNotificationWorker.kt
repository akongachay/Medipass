package vn.medipass.android

import android.content.Context
import android.util.Log
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

class ReminderNotificationWorker(context: Context, parameters: WorkerParameters) : Worker(context, parameters) {
    override fun doWork(): Result {
        val type = inputData.getString(ReminderScheduler.KEY_TYPE)
        if (type.isNullOrBlank()) return Result.failure()
        val zone = runCatching {
            ZoneId.of(inputData.getString(ReminderScheduler.KEY_TIME_ZONE) ?: ZoneId.systemDefault().id)
        }.getOrElse {
            Log.e(TAG, "Invalid reminder time zone.", it)
            return Result.failure()
        }
        if (inputData.getBoolean(ReminderScheduler.KEY_REPEAT, false)) {
            val today = LocalDate.now(zone)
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
        val localTime = inputData.getString(ReminderScheduler.KEY_LOCAL_TIME).orEmpty()
        val scheduledAt = localTime.takeIf(String::isNotBlank)?.let { value ->
            runCatching {
                LocalDate.now(zone).atTime(LocalTime.parse(value)).atZone(zone).toInstant()
                    .truncatedTo(ChronoUnit.SECONDS).toString()
            }.getOrNull()
        } ?: inputData.getString(ReminderScheduler.KEY_SCHEDULED_AT).orEmpty()
        HealthNotifications.show(
            applicationContext,
            type,
            inputData.getInt(ReminderScheduler.KEY_NOTIFICATION_ID, type.hashCode()),
            inputData.getString(ReminderScheduler.KEY_REMINDER_ID).orEmpty(),
            scheduledAt,
            inputData.getString(ReminderScheduler.KEY_DOSE_LOG_ID).orEmpty()
        )
        return Result.success()
    }

    companion object {
        private const val TAG = "MediPassReminder"
    }
}
