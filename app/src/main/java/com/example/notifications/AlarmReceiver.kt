package com.example.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.data.preferences.UserPreferencesRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        val title = intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: "یادآور همراه تک1"
        val message = intent.getStringExtra(EXTRA_MESSAGE)?.takeIf { it.isNotBlank() }
            ?: "زمان رسیدگی به برنامه شما فرا رسیده است."
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, 50000)
        val uniqueTag = intent.getStringExtra(EXTRA_UNIQUE_TAG) ?: "alarm_$notificationId"
        val isDaily = intent.getBooleanExtra(EXTRA_IS_DAILY, false)
        val hour = intent.getIntExtra(EXTRA_HOUR, 9)
        val minute = intent.getIntExtra(EXTRA_MINUTE, 0)

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val prefs = UserPreferencesRepository(appContext).preferencesFlow.first()
                if (prefs.notificationsEnabled) {
                    NotificationHelper.showReminderNotification(
                        context = appContext,
                        notificationId = notificationId,
                        title = title,
                        body = message
                    )
                }
                if (isDaily) {
                    ReminderScheduler(appContext).scheduleDailyReminder(
                        uniqueTag = uniqueTag,
                        notificationId = notificationId,
                        title = title,
                        message = message,
                        hour = hour,
                        minute = minute,
                        forceNextDay = true
                    )
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_TRIGGER_REMINDER = "com.example.notifications.ACTION_TRIGGER_REMINDER"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_MESSAGE = "extra_message"
        const val EXTRA_NOTIFICATION_ID = "extra_notification_id"
        const val EXTRA_UNIQUE_TAG = "extra_unique_tag"
        const val EXTRA_IS_DAILY = "extra_is_daily"
        const val EXTRA_HOUR = "extra_hour"
        const val EXTRA_MINUTE = "extra_minute"
    }
}
