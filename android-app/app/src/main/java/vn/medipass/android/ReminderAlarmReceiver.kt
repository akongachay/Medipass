package vn.medipass.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

class ReminderAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val type = intent.getStringExtra(ReminderScheduler.KEY_TYPE).orEmpty()
        if (type.isBlank()) return
        val notificationId = intent.getIntExtra(ReminderScheduler.KEY_NOTIFICATION_ID, type.hashCode())
        val zone = runCatching {
            ZoneId.of(intent.getStringExtra(ReminderScheduler.KEY_TIME_ZONE) ?: ZoneId.systemDefault().id)
        }.getOrDefault(ZoneId.systemDefault())
        val localTime = intent.getStringExtra(ReminderScheduler.KEY_LOCAL_TIME).orEmpty()
        val scheduledAt = if (intent.getBooleanExtra(ReminderScheduler.KEY_REPEAT, false) && localTime.isNotBlank()) {
            val time = runCatching { LocalTime.parse(localTime) }.getOrNull()
            if (time == null) {
                intent.getStringExtra(ReminderScheduler.KEY_SCHEDULED_AT).orEmpty()
            } else {
                LocalDate.now(zone).atTime(time).atZone(zone).toInstant().truncatedTo(ChronoUnit.SECONDS).toString()
            }
        } else {
            intent.getStringExtra(ReminderScheduler.KEY_SCHEDULED_AT).orEmpty()
        }
        HealthNotifications.show(
            context.applicationContext,
            type,
            notificationId,
            intent.getStringExtra(ReminderScheduler.KEY_REMINDER_ID).orEmpty(),
            scheduledAt,
            intent.getStringExtra(ReminderScheduler.KEY_DOSE_LOG_ID).orEmpty()
        )
        val days = intent.getStringExtra(ReminderScheduler.KEY_DAYS_CSV).orEmpty()
            .split(',')
            .mapNotNull { it.toIntOrNull() }
        ReminderScheduler.rescheduleFromAlarm(
            context.applicationContext,
            StoredAlarm(
                groupId = intent.getStringExtra(ReminderScheduler.KEY_GROUP_ID).orEmpty(),
                notificationId = notificationId,
                triggerAt = Instant.now().toEpochMilli(),
                type = type,
                reminderId = intent.getStringExtra(ReminderScheduler.KEY_REMINDER_ID).orEmpty(),
                scheduledAt = scheduledAt,
                localTime = localTime,
                zone = zone.id,
                startDate = intent.getStringExtra(ReminderScheduler.KEY_START_DATE).orEmpty(),
                endDate = intent.getStringExtra(ReminderScheduler.KEY_END_DATE).orEmpty(),
                days = days,
                repeat = intent.getBooleanExtra(ReminderScheduler.KEY_REPEAT, false),
                doseLogId = intent.getStringExtra(ReminderScheduler.KEY_DOSE_LOG_ID).orEmpty()
            )
        )
    }
}

class ReminderBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        ReminderScheduler.restore(context.applicationContext)
    }
}
