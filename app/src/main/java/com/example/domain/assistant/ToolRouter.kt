package com.example.domain.assistant

import com.example.data.local.entity.ActivityTaskEntity
import com.example.data.local.entity.GoalEntity
import com.example.data.local.entity.HabitEntity
import com.example.data.local.entity.ReminderEntity
import com.example.data.repository.PlannerRepository
import com.example.domain.assistant.action.ActionCardPayloadCodec
import com.example.domain.assistant.action.AssistantModule
import com.example.domain.assistant.action.PersianNumberAndDateParser
import com.example.notifications.ReminderScheduler
import com.example.utilities.JalaliCalendar
import com.example.utilities.PersianTextUtils
import org.json.JSONObject

data class ParsedToolCall(
    val action: String,
    val arguments: Map<String, Any?>
)

class ToolRouter(
    private val repository: PlannerRepository,
    private val reminderScheduler: ReminderScheduler? = null
) {

    fun parseToolCallFromJson(raw: String): ParsedToolCall? {
        val cleaned = raw
            .replace("```json", "")
            .replace("```", "")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start == -1 || end <= start) return null
        val json = runCatching { JSONObject(cleaned.substring(start, end + 1)) }.getOrNull() ?: return null
        val action = json.optString("tool", json.optString("action", "")).trim()
        if (action.isBlank() || action.equals("NONE", ignoreCase = true)) return null

        val argsObj = json.optJSONObject("arguments") ?: json.optJSONObject("params") ?: json
        val map = mutableMapOf<String, Any?>()
        val keys = argsObj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k != "tool" && k != "action") {
                map[k] = argsObj.opt(k)
            }
        }
        return ParsedToolCall(action = action, arguments = map)
    }

    suspend fun executeAction(action: String, arguments: Map<String, Any?>): ToolExecutionResult {
        val today = JalaliCalendar.todayEpochDay()
        return try {
            when (action.uppercase()) {
                "CREATE_REMINDER" -> handleCreateReminder(arguments, today)
                "UPDATE_REMINDER", "EDIT_REMINDER" -> handleUpdateReminder(arguments, today)
                "DELETE_REMINDER" -> handleDeleteReminder(arguments)
                "LIST_REMINDERS" -> handleListReminders()
                "CREATE_GOAL" -> handleCreateGoal(arguments, today)
                "LIST_GOALS" -> GoalManagementEngine(repository).listGoals(JSONObject(arguments))
                "UPDATE_GOAL" -> GoalManagementEngine(repository).updateGoal(JSONObject(arguments), arguments["title"]?.toString().orEmpty())
                "UPDATE_GOAL_PROGRESS" -> GoalManagementEngine(repository).updateGoalProgress(JSONObject(arguments), arguments["title"]?.toString().orEmpty())
                "SPLIT_GOAL" -> handleSplitGoal(arguments, today)
                "CREATE_TASK", "CREATE_ACTIVITY" -> handleCreateTask(arguments, today)
                "COMPLETE_TASK" -> handleCompleteTask(arguments)
                "LIST_TASKS" -> handleListTasks(today)
                "CREATE_HABIT" -> handleCreateHabit(arguments, today)
                "CHECK_HABIT" -> handleCheckHabit(arguments, today)
                "CREATE_DAILY_PLAN", "DAILY_PLAN" -> handleListTasks(today)
                else -> ToolExecutionResult(
                    executed = false,
                    actionTag = action,
                    summaryText = "دستور نامعتبر یا پشتیبانی‌نشده: $action"
                )
            }
        } catch (e: Exception) {
            ToolExecutionResult(
                executed = false,
                actionTag = action,
                summaryText = "خطا در اجرای عملیات: ${e.localizedMessage ?: "نامشخص"}"
            )
        }
    }

    private suspend fun handleCreateReminder(
        arguments: Map<String, Any?>,
        today: Long
    ): ToolExecutionResult {
        val title = arguments["title"]?.toString()?.trim()?.takeIf { it.isNotBlank() }
        if (title == null) {
            return ToolExecutionResult(
                executed = false,
                actionTag = null,
                summaryText = "لطفاً عنوان یادآور و ساعت آن را مشخص کنید تا بتوانم ثبتش کنم."
            )
        }

        val (parsedHour, parsedMinute) = parseHourAndMinute(arguments)
        val requireExplicitTime = arguments["require_explicit_time"]?.toString()?.toBooleanStrictOrNull() == true
        if (requireExplicitTime && parsedHour == null) {
            return ToolExecutionResult(
                executed = false,
                actionTag = null,
                summaryText = "برای ثبت یادآور «$title»، لطفاً ساعت دقیق (مثلاً ساعت ۱۸:۳۰) را بفرمایید."
            )
        }

        val hour = (parsedHour ?: 9).coerceIn(0, 23)
        val minute = (parsedMinute ?: 0).coerceIn(0, 59)
        val daysOffset = arguments["days_offset"]?.toString()?.toIntOrNull()
            ?: arguments["daysFromNow"]?.toString()?.toIntOrNull()
            ?: 0
        val targetDay = today + daysOffset
        val isDaily = arguments["is_daily"]?.toString()?.toBooleanStrictOrNull() == true

        val reminderId = repository.replaceReminderForTarget(
            ReminderEntity(
                targetType = "CUSTOM",
                targetId = System.currentTimeMillis(),
                title = title,
                message = "یادآور: $title",
                hour = hour,
                minute = minute,
                epochDay = targetDay,
                isRepeatingDaily = isDaily,
                isEnabled = true
            )
        )
        val tag = "reminder_$reminderId"
        val notificationId = 50000 + reminderId.toInt()
        if (isDaily) {
            reminderScheduler?.scheduleDailyReminder(
                uniqueTag = tag,
                notificationId = notificationId,
                title = title,
                message = "زمان رسیدگی به «$title» فرا رسیده است.",
                hour = hour,
                minute = minute
            )
        } else {
            reminderScheduler?.scheduleOneTimeReminder(
                uniqueTag = tag,
                notificationId = notificationId,
                title = title,
                message = "زمان رسیدگی به «$title» فرا رسیده است.",
                epochDay = targetDay,
                hour = hour,
                minute = minute
            )
        }

        val dateLabel = JalaliCalendar.formatEpochDayLabel(targetDay, true)
        val timeLabel = PersianTextUtils.formatTime(hour, minute, true)
        return ToolExecutionResult(
            executed = true,
            actionTag = "CREATE_REMINDER",
            summaryText = "یادآور «$title» برای $dateLabel ساعت $timeLabel در Room ذخیره و در AlarmManager زمان‌بندی شد.",
            createdEntityId = reminderId,
            actionModule = AssistantModule.REMINDERS.key
        )
    }

    private suspend fun handleUpdateReminder(
        arguments: Map<String, Any?>,
        today: Long
    ): ToolExecutionResult {
        val all = repository.getAllRemindersOnce()
        val idArg = arguments["reminder_id"]?.toString()?.toLongOrNull()
        val query = (arguments["query"] ?: arguments["title"])?.toString()?.trim().orEmpty()
        val existing = when {
            idArg != null -> all.firstOrNull { it.id == idArg }
            query.isNotBlank() -> all.firstOrNull { it.title.contains(query, ignoreCase = true) }
            else -> all.lastOrNull()
        } ?: return ToolExecutionResult(
            executed = false,
            actionTag = null,
            summaryText = "یادآوری برای ویرایش یافت نشد."
        )

        val (parsedHour, parsedMinute) = parseHourAndMinute(arguments)
        val newHour = (parsedHour ?: existing.hour).coerceIn(0, 23)
        val newMinute = (parsedMinute ?: existing.minute).coerceIn(0, 59)
        val daysOffset = arguments["days_offset"]?.toString()?.toIntOrNull()
            ?: arguments["daysFromNow"]?.toString()?.toIntOrNull()
        val newDay = if (daysOffset != null) today + daysOffset else existing.epochDay
        val newTitle = arguments["new_title"]?.toString()?.trim()?.takeIf { it.isNotBlank() } ?: existing.title

        val tag = if (existing.targetType == "CUSTOM") {
            "reminder_${existing.id}"
        } else {
            "${existing.targetType}_${existing.targetId}"
        }
        reminderScheduler?.cancelReminder(tag)

        val savedId = repository.replaceReminderForTarget(
            existing.copy(
                title = newTitle,
                hour = newHour,
                minute = newMinute,
                epochDay = newDay,
                isEnabled = true
            )
        )
        val newTag = if (existing.targetType == "CUSTOM") "reminder_$savedId" else tag
        val notifId = 50000 + savedId.toInt()
        if (existing.isRepeatingDaily) {
            reminderScheduler?.scheduleDailyReminder(
                uniqueTag = newTag,
                notificationId = notifId,
                title = newTitle,
                message = existing.message,
                hour = newHour,
                minute = newMinute
            )
        } else {
            reminderScheduler?.scheduleOneTimeReminder(
                uniqueTag = newTag,
                notificationId = notifId,
                title = newTitle,
                message = existing.message,
                epochDay = newDay,
                hour = newHour,
                minute = newMinute
            )
        }
        val timeLabel = PersianTextUtils.formatTime(newHour, newMinute, true)
        return ToolExecutionResult(
            executed = true,
            actionTag = "REMINDER_UPDATED",
            summaryText = "یادآور «$newTitle» به ساعت $timeLabel به‌روزرسانی شد.",
            createdEntityId = savedId
        )
    }

    private suspend fun handleDeleteReminder(arguments: Map<String, Any?>): ToolExecutionResult {
        val all = repository.getAllRemindersOnce()
        val idArg = arguments["reminder_id"]?.toString()?.toLongOrNull()
        val query = (arguments["query"] ?: arguments["title"])?.toString()?.trim().orEmpty()
        val target = when {
            idArg != null -> all.firstOrNull { it.id == idArg }
            query.isNotBlank() -> all.firstOrNull { it.title.contains(query, ignoreCase = true) }
            else -> all.lastOrNull()
        } ?: return ToolExecutionResult(
            executed = false,
            actionTag = null,
            summaryText = "یادآوری برای حذف پیدا نشد."
        )

        val confirmed = arguments["confirmed"]?.toString()?.toBooleanStrictOrNull() == true
        if (!confirmed) {
            val payload = JSONObject().apply {
                put("reminderId", target.id)
                put("title", target.title)
                put("targetType", target.targetType)
                put("targetId", target.targetId)
            }.toString()
            return ToolExecutionResult(
                executed = false,
                actionTag = null,
                summaryText = "آیا مطمئن هستید یادآور «${target.title}» حذف شود؟",
                pendingConfirmationType = "DELETE_REMINDER",
                pendingConfirmationPayload = payload
            )
        }

        val tag = if (target.targetType == "CUSTOM") {
            "reminder_${target.id}"
        } else {
            "${target.targetType}_${target.targetId}"
        }
        reminderScheduler?.cancelReminder(tag)
        repository.deleteReminderById(target.id)
        return ToolExecutionResult(
            executed = true,
            actionTag = "REMINDER_DELETED",
            summaryText = "یادآور «${target.title}» با موفقیت حذف و زمان‌بندی آن لغو شد."
        )
    }

    private suspend fun handleListReminders(): ToolExecutionResult {
        val reminders = repository.getAllRemindersOnce().filter { it.isEnabled }
        val summary = if (reminders.isEmpty()) {
            "هیچ یادآور فعالی در سیستم ثبت نشده است."
        } else {
            "یادآورهای فعال شما:\n" + reminders.joinToString("\n") { rem ->
                val dateLabel = JalaliCalendar.formatEpochDayLabel(rem.epochDay, true)
                val timeLabel = PersianTextUtils.formatTime(rem.hour, rem.minute, true)
                "- ${rem.title} ($dateLabel، ساعت $timeLabel)"
            }
        }
        return ToolExecutionResult(
            executed = true,
            actionTag = "LIST_REMINDERS",
            summaryText = summary
        )
    }

    private suspend fun handleCreateGoal(arguments: Map<String, Any?>, today: Long): ToolExecutionResult {
        val rawTitle = arguments["title"]?.toString()?.trim()?.takeIf { it.isNotBlank() } ?: "هدف جدید"
        val parsedAmount = PersianNumberAndDateParser.parseNumericTarget(
            arguments["targetAmount"]?.toString() ?: rawTitle
        )
        val targetAmount = arguments["targetAmount"]?.toString()?.toDoubleOrNull()?.takeIf { it > 0.0 }
            ?: parsedAmount?.amount
        val amountUnit = arguments["amountUnit"]?.toString()?.trim()?.takeIf { it.isNotBlank() }
            ?: parsedAmount?.unit
            ?: ""
        val days = arguments["days"]?.toString()?.toIntOrNull()?.coerceAtLeast(1)
            ?: arguments["daysFromNow"]?.toString()?.toIntOrNull()?.coerceAtLeast(1)
            ?: 30
        val goalId = repository.saveGoal(
            GoalEntity(
                title = rawTitle,
                startEpochDay = today,
                endEpochDay = today + days,
                status = "ACTIVE",
                priority = arguments["priority"]?.toString()?.toIntOrNull()?.coerceIn(1, 3) ?: 2,
                targetAmount = targetAmount,
                amountUnit = amountUnit
            )
        )
        val verified = repository.getGoalById(goalId)
        return ToolExecutionResult(
            executed = true,
            actionTag = "CREATE_GOAL",
            summaryText = "هدف «$rawTitle» با موفقیت در پایگاه‌داده محلی Room ذخیره شد.",
            createdEntityId = goalId,
            actionModule = AssistantModule.GOALS.key,
            actionDataJson = verified?.let { ActionCardPayloadCodec.encodeGoalCard(it) }
        )
    }

    private suspend fun handleSplitGoal(arguments: Map<String, Any?>, today: Long): ToolExecutionResult {
        val goalId = arguments["goal_id"]?.toString()?.toLongOrNull()
        val goals = repository.getGoalsOnce()
        val target = if (goalId != null) goals.firstOrNull { it.id == goalId } else goals.firstOrNull()
        if (target == null) {
            return ToolExecutionResult(false, null, "هدفی برای تقسیم به مراحل کوچک‌تر یافت نشد.")
        }
        val stepTitles = listOf(
            "گام ۱: شروع و آماده‌سازی ${target.title}",
            "گام ۲: پیشبرد بخش اصلی ${target.title}",
            "گام ۳: بررسی و تکمیل ${target.title}"
        )
        stepTitles.forEachIndexed { idx, stepTitle ->
            repository.saveActivity(
                ActivityTaskEntity(
                    title = stepTitle,
                    goalId = target.id,
                    dateEpochDay = today + idx,
                    priority = target.priority
                )
            )
        }
        return ToolExecutionResult(
            executed = true,
            actionTag = "GOAL_SPLIT",
            summaryText = "هدف «${target.title}» به ${stepTitles.size} فعالیت اجرایی تقسیم شد.",
            createdEntityId = target.id
        )
    }

    private suspend fun handleCreateTask(arguments: Map<String, Any?>, today: Long): ToolExecutionResult {
        val title = arguments["title"]?.toString()?.trim()?.takeIf { it.isNotBlank() } ?: "کار جدید"
        val (hour, minute) = parseHourAndMinute(arguments)
        val minutes = hour?.let { it * 60 + (minute ?: 0) }
        val daysOffset = arguments["days_offset"]?.toString()?.toIntOrNull()
            ?: arguments["daysFromNow"]?.toString()?.toIntOrNull()
            ?: 0
        val targetDay = today + daysOffset
        val withReminder = arguments["reminder"]?.toString()?.toBooleanStrictOrNull() == true && hour != null

        val activityId = repository.saveActivity(
            ActivityTaskEntity(
                title = title,
                dateEpochDay = targetDay,
                startTimeMinutes = minutes,
                reminderEnabled = withReminder,
                reminderHour = hour ?: 9,
                reminderMinute = minute ?: 0
            )
        )
        if (withReminder && hour != null) {
            val tag = "activity_$activityId"
            val reqId = reminderScheduler?.scheduleOneTimeReminder(
                uniqueTag = tag,
                notificationId = 30000 + activityId.toInt(),
                title = "یادآور فعالیت: $title",
                message = "زمان انجام «$title» فرا رسیده است.",
                epochDay = targetDay,
                hour = hour,
                minute = minute ?: 0
            )
            repository.replaceReminderForTarget(
                ReminderEntity(
                    targetType = "ACTIVITY",
                    targetId = activityId,
                    title = title,
                    message = "یادآور فعالیت",
                    hour = hour,
                    minute = minute ?: 0,
                    epochDay = targetDay,
                    isRepeatingDaily = false,
                    workRequestUuid = reqId
                )
            )
        }
        return ToolExecutionResult(
            executed = true,
            actionTag = "CREATE_TASK",
            summaryText = "وظیفه «$title» به برنامه ${JalaliCalendar.formatEpochDayLabel(targetDay, true)} اضافه شد.",
            createdEntityId = activityId
        )
    }

    private suspend fun handleCompleteTask(arguments: Map<String, Any?>): ToolExecutionResult {
        val query = (arguments["title"] ?: arguments["query"])?.toString()?.trim().orEmpty()
        val tasks = repository.getAllActivitiesOnce().filter { !it.isCompleted }
        val target = if (query.isNotBlank()) {
            tasks.firstOrNull { it.title.contains(query, ignoreCase = true) }
        } else {
            tasks.firstOrNull()
        } ?: return ToolExecutionResult(false, null, "وظیفه ناتمامی با این عنوان یافت نشد.")

        repository.toggleActivityComplete(target)
        return ToolExecutionResult(
            executed = true,
            actionTag = "TASK_COMPLETED",
            summaryText = "وظیفه «${target.title}» با موفقیت به‌عنوان انجام‌شده علامت خورد.",
            createdEntityId = target.id
        )
    }

    private suspend fun handleListTasks(today: Long): ToolExecutionResult {
        val tasks = repository.getActivitiesForDayOnce(today)
        val summary = if (tasks.isEmpty()) {
            "برای امروز هیچ فعالیت ثبت‌شده‌ای ندارید."
        } else {
            "فعالیت‌های امروز:\n" + tasks.joinToString("\n") { t ->
                val doneMark = if (t.isCompleted) "✓" else "•"
                val timePart = t.startTimeMinutes?.let { " (ساعت ${PersianTextUtils.formatTime(it / 60, it % 60, true)})" }.orEmpty()
                "$doneMark ${t.title}$timePart"
            }
        }
        return ToolExecutionResult(
            executed = true,
            actionTag = "LIST_TASKS",
            summaryText = summary
        )
    }

    private suspend fun handleCreateHabit(arguments: Map<String, Any?>, today: Long): ToolExecutionResult {
        val title = arguments["title"]?.toString()?.trim()?.takeIf { it.isNotBlank() } ?: "عادت جدید"
        val habitId = repository.saveHabit(
            HabitEntity(
                title = title,
                frequencyType = "DAILY",
                startEpochDay = today,
                status = "ACTIVE"
            )
        )
        return ToolExecutionResult(
            executed = true,
            actionTag = "CREATE_HABIT",
            summaryText = "عادت «$title» با موفقیت ثبت شد.",
            createdEntityId = habitId
        )
    }

    private suspend fun handleCheckHabit(arguments: Map<String, Any?>, today: Long): ToolExecutionResult {
        val query = (arguments["title"] ?: arguments["query"])?.toString()?.trim().orEmpty()
        val habits = repository.getHabitsOnce().filter { it.status == "ACTIVE" }
        val target = if (query.isNotBlank()) {
            habits.firstOrNull { it.title.contains(query, ignoreCase = true) }
        } else {
            habits.firstOrNull()
        } ?: return ToolExecutionResult(false, null, "عادت فعالی با این نام یافت نشد.")

        val done = repository.toggleHabitCompletion(target.id, today)
        val msg = if (done) "تیک عادت «${target.title}» برای امروز ثبت شد." else "تیک امروز عادت «${target.title}» برداشته شد."
        return ToolExecutionResult(
            executed = true,
            actionTag = "HABIT_CHECKED",
            summaryText = msg,
            createdEntityId = target.id
        )
    }

    private fun parseHourAndMinute(arguments: Map<String, Any?>): Pair<Int?, Int?> {
        val explicitHour = arguments["hour"]?.toString()?.toIntOrNull()?.coerceIn(0, 23)
        val explicitMin = arguments["minute"]?.toString()?.toIntOrNull()?.coerceIn(0, 59)
        if (explicitHour != null) return explicitHour to (explicitMin ?: 0)

        val timeStr = arguments["time"]?.toString()?.let { PersianTextUtils.toEnglishDigits(it) }.orEmpty()
        val match = Regex("(\\d{1,2})(?::(\\d{1,2}))?").find(timeStr)
        if (match != null) {
            val h = match.groupValues[1].toIntOrNull()?.coerceIn(0, 23)
            val m = match.groupValues.getOrNull(2)?.toIntOrNull()?.coerceIn(0, 59) ?: 0
            if (h != null) return h to m
        }
        return null to null
    }
}
