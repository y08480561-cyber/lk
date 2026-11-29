package com.example.notifications

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.AlarmManagerCompat
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.utilities.JalaliCalendar
import java.util.concurrent.TimeUnit

class ReminderScheduler(private val context: Context) {
    private val appContext = context.applicationContext
    private val workManager: WorkManager? by lazy {
        runCatching { WorkManager.getInstance(appContext) }.getOrNull()
    }
    private val alarmManager: AlarmManager? by lazy {
        appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
    }

    fun canScheduleExactAlarms(): Boolean {
        val am = alarmManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { am.canScheduleExactAlarms() }.getOrDefault(false)
        } else {
            true
        }
    }

    fun scheduleOneTimeReminder(
        uniqueTag: String,
        notificationId: Int,
        title: String,
        message: String,
        epochDay: Long,
        hour: Int,
        minute: Int
    ): String {
        val triggerMillis = JalaliCalendar.millisAtDateAndTime(epochDay, hour, minute)
            .coerceAtLeast(System.currentTimeMillis() + 5_000L)

        scheduleAlarmInternal(
            uniqueTag = uniqueTag,
            notificationId = notificationId,
            title = title,
            message = message,
            triggerMillis = triggerMillis,
            isDaily = false,
            hour = hour,
            minute = minute
        )
        return "alarm:$uniqueTag"
    }

    fun scheduleDailyReminder(
        uniqueTag: String,
        notificationId: Int,
        title: String,
        message: String,
        hour: Int,
        minute: Int,
        forceNextDay: Boolean = false
    ): String {
        val today = JalaliCalendar.todayEpochDay()
        var triggerMillis = JalaliCalendar.millisAtDateAndTime(
            epochDay = if (forceNextDay) today + 1 else today,
            hour = hour,
            minute = minute
        )
        if (!forceNextDay && triggerMillis <= System.currentTimeMillis()) {
            triggerMillis = JalaliCalendar.millisAtDateAndTime(today + 1, hour, minute)
        }

        scheduleAlarmInternal(
            uniqueTag = uniqueTag,
            notificationId = notificationId,
            title = title,
            message = message,
            triggerMillis = triggerMillis,
            isDaily = true,
            hour = hour,
            minute = minute
        )
        return "alarm_daily:$uniqueTag"
    }

    fun cancelReminder(uniqueTag: String) {
        val am = alarmManager
        val intent = Intent(appContext, AlarmReceiver::class.java).apply {
            action = AlarmReceiver.ACTION_TRIGGER_REMINDER
        }
        val pi = PendingIntent.getBroadcast(
            appContext,
            requestCodeForTag(uniqueTag),
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pi != null) {
            am?.cancel(pi)
            pi.cancel()
        }
        workManager?.cancelUniqueWork(uniqueTag)
        workManager?.cancelAllWorkByTag(uniqueTag)
    }

    fun sendImmediateTestNotification() {
        NotificationHelper.showReminderNotification(
            context = appContext,
            notificationId = 9999,
            title = "یادآور آزمایشی همراه تک1",
            body = "سیستم اعلان‌های محلی و AlarmManager با موفقیت فعال است و سر ساعت یادآورها را نمایش می‌دهد."
        )
    }

    fun scheduleReviewReminder(delayMillis: Long) {
        val uniqueTag = "review_reminder_one_hour"
        val request = OneTimeWorkRequestBuilder<ReviewReminderWorker>()
            .setInitialDelay(delayMillis.coerceAtLeast(1_000L), TimeUnit.MILLISECONDS)
            .addTag(uniqueTag)
            .build()

        workManager?.enqueueUniqueWork(uniqueTag, ExistingWorkPolicy.KEEP, request)
    }

    private fun scheduleAlarmInternal(
        uniqueTag: String,
        notificationId: Int,
        title: String,
        message: String,
        triggerMillis: Long,
        isDaily: Boolean,
        hour: Int,
        minute: Int
    ) {
        val am = alarmManager ?: return
        val intent = Intent(appContext, AlarmReceiver::class.java).apply {
            action = AlarmReceiver.ACTION_TRIGGER_REMINDER
            putExtra(AlarmReceiver.EXTRA_TITLE, title)
            putExtra(AlarmReceiver.EXTRA_MESSAGE, message)
            putExtra(AlarmReceiver.EXTRA_NOTIFICATION_ID, notificationId)
            putExtra(AlarmReceiver.EXTRA_UNIQUE_TAG, uniqueTag)
            putExtra(AlarmReceiver.EXTRA_IS_DAILY, isDaily)
            putExtra(AlarmReceiver.EXTRA_HOUR, hour)
            putExtra(AlarmReceiver.EXTRA_MINUTE, minute)
        }
        val pendingIntent = PendingIntent.getBroadcast(
            appContext,
            requestCodeForTag(uniqueTag),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        try {
            if (canScheduleExactAlarms()) {
                AlarmManagerCompat.setExactAndAllowWhileIdle(
                    am,
                    AlarmManager.RTC_WAKEUP,
                    triggerMillis,
                    pendingIntent
                )
            } else {
                AlarmManagerCompat.setAndAllowWhileIdle(
                    am,
                    AlarmManager.RTC_WAKEUP,
                    triggerMillis,
                    pendingIntent
                )
            }
        } catch (_: SecurityException) {
            AlarmManagerCompat.setAndAllowWhileIdle(
                am,
                AlarmManager.RTC_WAKEUP,
                triggerMillis,
                pendingIntent
            )
        }
    }

    internal fun requestCodeForTag(uniqueTag: String): Int =
        (uniqueTag.hashCode() and 0x7FFFFFFF).coerceAtLeast(100)
}
