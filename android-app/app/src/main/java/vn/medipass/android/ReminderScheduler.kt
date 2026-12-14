package vn.medipass.android

import android.content.Context
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import vn.medipass.android.api.Reminder
import vn.medipass.android.api.Appointment
import vn.medipass.android.api.DoseLog
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit

object ReminderScheduler {
    fun schedule(context: Context, reminder: Reminder) {
        val workManager = WorkManager.getInstance(context)
        workManager.cancelUniqueWork("medipass-reminder-${reminder.id}")
        workManager.cancelAllWorkByTag("$REMINDER_TAG${reminder.id}")
        val due = try {
            Instant.parse(reminder.dueAt)
        } catch (error: Exception) {
            throw IllegalArgumentException("Invalid reminder time from server: ${reminder.id}", error)
        }
        val zone = runCatching { ZoneId.of(reminder.timeZone) }.getOrDefault(ZoneId.systemDefault())
        val dates = reminder.times.ifEmpty {
            listOf(LocalTime.ofInstant(due, zone).withSecond(0).withNano(0).toString())
        }
        val days = reminder.daysOfWeek.toIntArray()
        val start = reminder.startDate.takeIf(String::isNotBlank)?.let(LocalDate::parse)
            ?: due.atZone(zone).toLocalDate()
        val end = reminder.endDate.takeIf(String::isNotBlank)?.let(LocalDate::parse)
        dates.forEachIndexed { index, value ->
            val time = try {
                LocalTime.parse(value)
            } catch (error: Exception) {
                throw IllegalArgumentException("Invalid reminder time from server: ${reminder.id}", error)
            }
            val next = nextOccurrence(reminder, time, zone, start, end)
            if (next != null) {
                val delayMillis = Duration.between(Instant.now(), next).toMillis().coerceAtLeast(0)
                val input = Data.Builder()
                    .putString(KEY_TYPE, reminder.type)
                    .putInt(KEY_NOTIFICATION_ID, 31 * reminder.id.hashCode() + index)
                    .putString(KEY_TIME_ZONE, zone.id)
                    .putString(KEY_START_DATE, start.toString())
                    .putString(KEY_END_DATE, end?.toString())
                    .putIntArray(KEY_DAYS_OF_WEEK, days)
                    .putBoolean(KEY_REPEAT, reminder.repeatDaily)
                    .build()
                val name = "$REMINDER_TAG${reminder.id}-$index"
                if (reminder.repeatDaily) {
                    val request = PeriodicWorkRequestBuilder<ReminderNotificationWorker>(24, TimeUnit.HOURS)
                        .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
                        .setInputData(input)
                        .addTag("$REMINDER_TAG${reminder.id}")
                        .build()
                    workManager.enqueueUniquePeriodicWork(name, ExistingPeriodicWorkPolicy.UPDATE, request)
                } else {
                    val request = OneTimeWorkRequestBuilder<ReminderNotificationWorker>()
                        .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
                        .setInputData(input)
                        .addTag("$REMINDER_TAG${reminder.id}")
                        .build()
                    workManager.enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, request)
                }
            }
        }
    }

    fun cancel(context: Context, reminderId: String) {
        val workManager = WorkManager.getInstance(context)
        workManager.cancelUniqueWork("medipass-reminder-$reminderId")
        workManager.cancelAllWorkByTag("$REMINDER_TAG$reminderId")
    }

    fun scheduleSnooze(context: Context, log: DoseLog) {
        val until = log.snoozedUntil?.let {
            runCatching { Instant.parse(it) }.getOrNull()
        } ?: return
        val delay = Duration.between(Instant.now(), until).toMillis().coerceAtLeast(0)
        val request = OneTimeWorkRequestBuilder<ReminderNotificationWorker>()
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setInputData(Data.Builder()
                .putString(KEY_TYPE, "MEDICATION")
                .putInt(KEY_NOTIFICATION_ID, log.id.hashCode())
                .build())
            .addTag("$REMINDER_TAG${log.reminderId}")
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "$SNOOZE_TAG${log.id}",
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    fun cancelSnooze(context: Context, doseLogId: String) {
        WorkManager.getInstance(context).cancelUniqueWork("$SNOOZE_TAG$doseLogId")
    }

    private fun nextOccurrence(
        reminder: Reminder,
        time: LocalTime,
        zone: ZoneId,
        startDate: LocalDate,
        endDate: LocalDate?
    ): Instant? {
        val now = Instant.now()
        if (!reminder.repeatDaily) {
            val occurrence = startDate.atTime(time).atZone(zone).toInstant()
            return occurrence.takeIf { it.isAfter(now) }
        }
        var date = maxOf(LocalDate.now(zone), startDate)
        repeat(8) {
            if (endDate != null && date.isAfter(endDate)) return null
            val selectedDay = reminder.daysOfWeek.isEmpty() || date.dayOfWeek.value in reminder.daysOfWeek
            val occurrence = date.atTime(time).atZone(zone).toInstant()
            if (selectedDay && occurrence.isAfter(now)) return occurrence
            date = date.plusDays(1)
        }
        return null
    }

    internal const val KEY_TYPE = "type"
    internal const val KEY_NOTIFICATION_ID = "notification_id"
    internal const val KEY_TIME_ZONE = "time_zone"
    internal const val KEY_START_DATE = "start_date"
    internal const val KEY_END_DATE = "end_date"
    internal const val KEY_DAYS_OF_WEEK = "days_of_week"
    internal const val KEY_REPEAT = "repeat"
    private const val REMINDER_TAG = "medipass-reminder-"
    private const val SNOOZE_TAG = "medipass-snooze-"
}

object AppointmentScheduler {
    private val offsets = listOf(24 * 60, 2 * 60, 0)

    fun schedule(context: Context, appointment: Appointment) {
        cancel(context, appointment.id)
        val startsAt = runCatching { Instant.parse(appointment.startsAt) }.getOrElse {
            throw IllegalArgumentException("Invalid appointment time from server: ${appointment.id}", it)
        }
        val workManager = WorkManager.getInstance(context)
        offsets.forEachIndexed { index, minutes ->
            val triggerAt = startsAt.minusSeconds(minutes * 60L)
            val delay = Duration.between(Instant.now(), triggerAt).toMillis()
            if (delay >= 0) {
                val request = OneTimeWorkRequestBuilder<ReminderNotificationWorker>()
                    .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                    .setInputData(Data.Builder()
                        .putString(ReminderScheduler.KEY_TYPE, "APPOINTMENT")
                        .putInt(ReminderScheduler.KEY_NOTIFICATION_ID, 37 * appointment.id.hashCode() + index)
                        .build())
                    .addTag("$APPOINTMENT_TAG${appointment.id}")
                    .build()
                workManager.enqueueUniqueWork(
                    "$APPOINTMENT_TAG${appointment.id}-$index",
                    ExistingWorkPolicy.REPLACE,
                    request
                )
            }
        }
    }

    fun cancel(context: Context, appointmentId: String) {
        WorkManager.getInstance(context).cancelAllWorkByTag("$APPOINTMENT_TAG$appointmentId")
    }

    private const val APPOINTMENT_TAG = "medipass-appointment-"
}
