package vn.medipass.android

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import org.json.JSONArray
import org.json.JSONObject
import vn.medipass.android.api.Appointment
import vn.medipass.android.api.DoseLog
import vn.medipass.android.api.Reminder
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit

internal data class StoredAlarm(
    val groupId: String,
    val notificationId: Int,
    val triggerAt: Long,
    val type: String,
    val reminderId: String,
    val scheduledAt: String,
    val localTime: String,
    val zone: String,
    val startDate: String,
    val endDate: String,
    val days: List<Int>,
    val repeat: Boolean,
    val doseLogId: String
) {
    fun toJson(): JSONObject = JSONObject()
        .put("groupId", groupId)
        .put("notificationId", notificationId)
        .put("triggerAt", triggerAt)
        .put("type", type)
        .put("reminderId", reminderId)
        .put("scheduledAt", scheduledAt)
        .put("localTime", localTime)
        .put("zone", zone)
        .put("startDate", startDate)
        .put("endDate", endDate)
        .put("days", JSONArray(days))
        .put("repeat", repeat)
        .put("doseLogId", doseLogId)

    companion object {
        fun fromJson(json: JSONObject): StoredAlarm {
            val daysJson = json.optJSONArray("days") ?: JSONArray()
            val days = buildList {
                for (index in 0 until daysJson.length()) add(daysJson.optInt(index))
            }
            return StoredAlarm(
                groupId = json.optString("groupId"),
                notificationId = json.optInt("notificationId"),
                triggerAt = json.optLong("triggerAt"),
                type = json.optString("type"),
                reminderId = json.optString("reminderId"),
                scheduledAt = json.optString("scheduledAt"),
                localTime = json.optString("localTime"),
                zone = json.optString("zone"),
                startDate = json.optString("startDate"),
                endDate = json.optString("endDate"),
                days = days,
                repeat = json.optBoolean("repeat"),
                doseLogId = json.optString("doseLogId")
            )
        }
    }
}

object ReminderScheduler {
    fun schedule(context: Context, reminder: Reminder) {
        cancel(context, reminder.id)
        val due = try {
            Instant.parse(reminder.dueAt)
        } catch (error: Exception) {
            throw IllegalArgumentException("Invalid reminder time from server: ${reminder.id}", error)
        }
        val zone = runCatching { ZoneId.of(reminder.timeZone) }.getOrDefault(ZoneId.systemDefault())
        val dates = reminder.times.ifEmpty {
            listOf(LocalTime.ofInstant(due, zone).withSecond(0).withNano(0).toString())
        }
        val start = reminder.startDate.takeIf(String::isNotBlank)?.let(LocalDate::parse)
            ?: due.atZone(zone).toLocalDate()
        val end = reminder.endDate.takeIf(String::isNotBlank)?.let(LocalDate::parse)
        val specs = dates.mapIndexedNotNull { index, value ->
            val time = try {
                LocalTime.parse(value)
            } catch (error: Exception) {
                throw IllegalArgumentException("Invalid reminder time from server: ${reminder.id}", error)
            }
            val next = nextOccurrence(reminder.repeatDaily, time, zone, start, end, reminder.daysOfWeek)
            next?.let {
                StoredAlarm(
                    groupId = groupId(reminder.id),
                    notificationId = 31 * reminder.id.hashCode() + index,
                    triggerAt = it.toEpochMilli(),
                    type = reminder.type,
                    reminderId = reminder.id,
                    scheduledAt = it.truncatedTo(ChronoUnit.SECONDS).toString(),
                    localTime = time.withSecond(0).withNano(0).toString(),
                    zone = zone.id,
                    startDate = start.toString(),
                    endDate = end?.toString().orEmpty(),
                    days = reminder.daysOfWeek,
                    repeat = reminder.repeatDaily,
                    doseLogId = ""
                )
            }
        }
        replaceGroup(context, groupId(reminder.id), specs)
    }

    fun cancel(context: Context, reminderId: String) {
        val specs = readSpecs(context)
        val removed = specs.filter { it.groupId == groupId(reminderId) || it.reminderId == reminderId }
        removed.forEach { cancelPending(context, it) }
        writeSpecs(context, specs.filter { it.groupId != groupId(reminderId) && it.reminderId != reminderId })
        val workManager = WorkManager.getInstance(context)
        workManager.cancelUniqueWork("medipass-reminder-$reminderId")
        workManager.cancelAllWorkByTag("$REMINDER_TAG$reminderId")
    }

    fun scheduleSnooze(context: Context, log: DoseLog) {
        val until = log.snoozedUntil?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return
        val spec = StoredAlarm(
            groupId = "$SNOOZE_TAG${log.id}",
            notificationId = log.id.hashCode(),
            triggerAt = until.toEpochMilli(),
            type = "MEDICATION",
            reminderId = log.reminderId,
            scheduledAt = until.truncatedTo(ChronoUnit.SECONDS).toString(),
            localTime = "",
            zone = ZoneId.systemDefault().id,
            startDate = "",
            endDate = "",
            days = emptyList(),
            repeat = false,
            doseLogId = log.id
        )
        replaceGroup(context, spec.groupId, listOf(spec))
    }

    fun cancelSnooze(context: Context, doseLogId: String) {
        replaceGroup(context, "$SNOOZE_TAG$doseLogId", emptyList())
        WorkManager.getInstance(context).cancelUniqueWork("$SNOOZE_TAG$doseLogId")
    }

    fun restore(context: Context) {
        val now = System.currentTimeMillis()
        val restored = readSpecs(context).mapNotNull { spec ->
            if (!spec.repeat) {
                spec.takeIf { it.triggerAt > now }
            } else {
                val zone = runCatching { ZoneId.of(spec.zone) }.getOrDefault(ZoneId.systemDefault())
                val time = runCatching { LocalTime.parse(spec.localTime) }.getOrNull() ?: return@mapNotNull null
                val start = spec.startDate.takeIf(String::isNotBlank)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                    ?: LocalDate.now(zone)
                val end = spec.endDate.takeIf(String::isNotBlank)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                val next = nextOccurrence(true, time, zone, start, end, spec.days) ?: return@mapNotNull null
                spec.copy(
                    triggerAt = next.toEpochMilli(),
                    scheduledAt = next.truncatedTo(ChronoUnit.SECONDS).toString()
                )
            }
        }
        writeSpecs(context, restored)
        restored.forEach { arm(context, it) }
    }

    internal fun syncGroup(context: Context, groupId: String, specs: List<StoredAlarm>) {
        replaceGroup(context, groupId, specs)
    }

    internal fun rescheduleFromAlarm(context: Context, spec: StoredAlarm) {
        val remaining = readSpecs(context).filter {
            it.groupId != spec.groupId || it.notificationId != spec.notificationId
        }
        if (!spec.repeat || spec.localTime.isBlank()) {
            writeSpecs(context, remaining)
            return
        }
        val zone = runCatching { ZoneId.of(spec.zone) }.getOrDefault(ZoneId.systemDefault())
        val time = runCatching { LocalTime.parse(spec.localTime) }.getOrNull() ?: run {
            writeSpecs(context, remaining)
            return
        }
        val start = spec.startDate.takeIf(String::isNotBlank)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?: LocalDate.now(zone)
        val end = spec.endDate.takeIf(String::isNotBlank)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val next = nextOccurrence(true, time, zone, start, end, spec.days)
        if (next == null) {
            writeSpecs(context, remaining)
            return
        }
        val updated = spec.copy(
            triggerAt = next.toEpochMilli(),
            scheduledAt = next.truncatedTo(ChronoUnit.SECONDS).toString()
        )
        writeSpecs(context, remaining + updated)
        arm(context, updated)
    }

    fun canScheduleExact(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return false
        return alarmManager.canScheduleExactAlarms()
    }

    private fun replaceGroup(context: Context, groupId: String, specs: List<StoredAlarm>) {
        val existing = readSpecs(context)
        existing.filter { it.groupId == groupId }.forEach { cancelPending(context, it) }
        writeSpecs(context, existing.filter { it.groupId != groupId } + specs)
        val workManager = WorkManager.getInstance(context)
        workManager.cancelUniqueWork(groupId)
        workManager.cancelAllWorkByTag(groupId)
        specs.forEach { arm(context, it) }
    }

    private fun arm(context: Context, spec: StoredAlarm) {
        val delay = spec.triggerAt - System.currentTimeMillis()
        if (delay < 0) return
        if (canScheduleExact(context)) {
            val alarmManager = context.getSystemService(AlarmManager::class.java)
            val pending = pendingAlarm(context, spec)
            try {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, spec.triggerAt, pending)
                return
            } catch (error: SecurityException) {
                Log.w(TAG, "Exact alarm was denied; falling back to WorkManager.", error)
            }
        }
        enqueueWork(context, spec, delay)
    }

    private fun enqueueWork(context: Context, spec: StoredAlarm, delay: Long) {
        val input = Data.Builder()
            .putString(KEY_TYPE, spec.type)
            .putInt(KEY_NOTIFICATION_ID, spec.notificationId)
            .putString(KEY_REMINDER_ID, spec.reminderId)
            .putString(KEY_SCHEDULED_AT, spec.scheduledAt)
            .putString(KEY_DOSE_LOG_ID, spec.doseLogId)
            .putString(KEY_LOCAL_TIME, spec.localTime)
            .putString(KEY_TIME_ZONE, spec.zone)
            .putString(KEY_START_DATE, spec.startDate)
            .putString(KEY_END_DATE, spec.endDate)
            .putIntArray(KEY_DAYS_OF_WEEK, spec.days.toIntArray())
            .putBoolean(KEY_REPEAT, spec.repeat)
            .build()
        val name = "${spec.groupId}-${spec.notificationId}"
        val workManager = WorkManager.getInstance(context)
        if (spec.repeat) {
            val request = PeriodicWorkRequestBuilder<ReminderNotificationWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .setInputData(input)
                .addTag(spec.groupId)
                .build()
            workManager.enqueueUniquePeriodicWork(name, ExistingPeriodicWorkPolicy.UPDATE, request)
        } else {
            val request = OneTimeWorkRequestBuilder<ReminderNotificationWorker>()
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .setInputData(input)
                .addTag(spec.groupId)
                .build()
            workManager.enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, request)
        }
    }

    private fun pendingAlarm(context: Context, spec: StoredAlarm): PendingIntent {
        val intent = Intent(context, ReminderAlarmReceiver::class.java).apply {
            action = "vn.medipass.android.ALARM.${spec.groupId}.${spec.notificationId}"
            putExtra(KEY_TYPE, spec.type)
            putExtra(KEY_NOTIFICATION_ID, spec.notificationId)
            putExtra(KEY_REMINDER_ID, spec.reminderId)
            putExtra(KEY_SCHEDULED_AT, spec.scheduledAt)
            putExtra(KEY_DOSE_LOG_ID, spec.doseLogId)
            putExtra(KEY_LOCAL_TIME, spec.localTime)
            putExtra(KEY_TIME_ZONE, spec.zone)
            putExtra(KEY_START_DATE, spec.startDate)
            putExtra(KEY_END_DATE, spec.endDate)
            putExtra(KEY_REPEAT, spec.repeat)
            putExtra(KEY_GROUP_ID, spec.groupId)
            putExtra(KEY_DAYS_CSV, spec.days.joinToString(","))
        }
        return PendingIntent.getBroadcast(
            context,
            spec.notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun cancelPending(context: Context, spec: StoredAlarm) {
        val pending = pendingAlarm(context, spec)
        context.getSystemService(AlarmManager::class.java).cancel(pending)
        pending.cancel()
        WorkManager.getInstance(context).cancelUniqueWork("${spec.groupId}-${spec.notificationId}")
    }

    private fun readSpecs(context: Context): List<StoredAlarm> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_SPECS, "[]") ?: "[]"
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) add(StoredAlarm.fromJson(array.getJSONObject(index)))
            }
        }.getOrDefault(emptyList())
    }

    private fun writeSpecs(context: Context, specs: List<StoredAlarm>) {
        val array = JSONArray()
        specs.forEach { array.put(it.toJson()) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_SPECS, array.toString()).apply()
    }

    internal fun nextOccurrence(
        repeat: Boolean,
        time: LocalTime,
        zone: ZoneId,
        startDate: LocalDate,
        endDate: LocalDate?,
        daysOfWeek: List<Int>
    ): Instant? {
        val now = Instant.now()
        if (!repeat) {
            val occurrence = startDate.atTime(time).atZone(zone).toInstant()
            return occurrence.takeIf { it.isAfter(now) }
        }
        var date = maxOf(LocalDate.now(zone), startDate)
        repeat(8) {
            if (endDate != null && date.isAfter(endDate)) return null
            val selectedDay = daysOfWeek.isEmpty() || date.dayOfWeek.value in daysOfWeek
            val occurrence = date.atTime(time).atZone(zone).toInstant()
            if (selectedDay && occurrence.isAfter(now)) return occurrence
            date = date.plusDays(1)
        }
        return null
    }

    private fun groupId(reminderId: String) = "$REMINDER_TAG$reminderId"

    internal const val KEY_TYPE = "type"
    internal const val KEY_NOTIFICATION_ID = "notification_id"
    internal const val KEY_TIME_ZONE = "time_zone"
    internal const val KEY_START_DATE = "start_date"
    internal const val KEY_END_DATE = "end_date"
    internal const val KEY_DAYS_OF_WEEK = "days_of_week"
    internal const val KEY_REPEAT = "repeat"
    internal const val KEY_REMINDER_ID = "reminder_id"
    internal const val KEY_SCHEDULED_AT = "scheduled_at"
    internal const val KEY_DOSE_LOG_ID = "dose_log_id"
    internal const val KEY_LOCAL_TIME = "local_time"
    internal const val KEY_GROUP_ID = "group_id"
    internal const val KEY_DAYS_CSV = "days_csv"
    private const val REMINDER_TAG = "medipass-reminder-"
    private const val SNOOZE_TAG = "medipass-snooze-"
    private const val PREFS = "medipass_exact_alarms"
    private const val KEY_SPECS = "specs"
    private const val TAG = "MediPassReminder"
}

object AppointmentScheduler {
    private val offsets = listOf(24 * 60, 2 * 60, 0)

    fun schedule(context: Context, appointment: Appointment) {
        cancel(context, appointment.id)
        val startsAt = runCatching { Instant.parse(appointment.startsAt) }.getOrElse {
            throw IllegalArgumentException("Invalid appointment time from server: ${appointment.id}", it)
        }
        val zone = ZoneId.systemDefault()
        val specs = offsets.mapIndexedNotNull { index, minutes ->
            val triggerAt = startsAt.minusSeconds(minutes * 60L)
            if (triggerAt.isAfter(Instant.now())) {
                StoredAlarm(
                    groupId = "$APPOINTMENT_TAG${appointment.id}",
                    notificationId = 37 * appointment.id.hashCode() + index,
                    triggerAt = triggerAt.toEpochMilli(),
                    type = "APPOINTMENT",
                    reminderId = appointment.id,
                    scheduledAt = triggerAt.truncatedTo(ChronoUnit.SECONDS).toString(),
                    localTime = triggerAt.atZone(zone).toLocalTime().withSecond(0).withNano(0).toString(),
                    zone = zone.id,
                    startDate = triggerAt.atZone(zone).toLocalDate().toString(),
                    endDate = "",
                    days = emptyList(),
                    repeat = false,
                    doseLogId = ""
                )
            } else {
                null
            }
        }
        ReminderScheduler.syncGroup(context, "$APPOINTMENT_TAG${appointment.id}", specs)
    }

    fun cancel(context: Context, appointmentId: String) {
        ReminderScheduler.syncGroup(context, "$APPOINTMENT_TAG$appointmentId", emptyList())
        WorkManager.getInstance(context).cancelAllWorkByTag("$APPOINTMENT_TAG$appointmentId")
    }

    private const val APPOINTMENT_TAG = "medipass-appointment-"
}
