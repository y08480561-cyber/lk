package com.example.domain

import com.example.data.local.entity.ActivityTaskEntity
import com.example.data.local.entity.AssistantMessageEntity
import com.example.data.local.entity.GoalEntity
import com.example.data.local.entity.HabitEntity
import com.example.data.local.entity.ReminderEntity
import com.example.data.repository.PlannerRepository
import com.example.notifications.ReminderScheduler
import com.example.utilities.JalaliCalendar
import com.example.utilities.PersianTextUtils

data class ToolExecutionOutcome(
    val action: String,
    val summaryText: String,
    val createdEntityId: Long? = null,
    val executed: Boolean = true
)

class OfflineAssistantEngine(
    private val repository: PlannerRepository,
    private val reminderScheduler: ReminderScheduler? = null
) {

    suspend fun processUserMessage(rawInput: String, sessionId: Long = 1L): AssistantMessageEntity {
        val text = rawInput.trim()
        val userMsg = AssistantMessageEntity(
            sessionId = sessionId,
            text = text,
            isFromUser = true
        )
        repository.addAssistantMessage(userMsg)

        val outcome = executeAgenticCommand(text)
        val assistantMsg = AssistantMessageEntity(
            sessionId = sessionId,
            text = outcome.summaryText,
            isFromUser = false,
            actionTag = outcome.action
        )
        repository.addAssistantMessage(assistantMsg)
        return assistantMsg
    }

    suspend fun generateOfflineReply(
        text: String,
        userName: String? = null,
        lastAssistantText: String? = null
    ): Pair<String, String?> {
        val normalized = PersianTextUtils.toEnglishDigits(text.trim()).lowercase()
        val today = JalaliCalendar.todayEpochDay()

        if (!lastAssistantText.isNullOrBlank() && lastAssistantText.contains("**عنوان هدف**")) {
            val title = text.replace(Regex("(تا\\s*یک\\s*ماه\\s*آینده|تا\\s*چند\\s*روز|جدید)"), "").trim().ifBlank { "هدف جدید" }
            val goalId = repository.saveGoal(
                GoalEntity(
                    title = title,
                    startEpochDay = today,
                    endEpochDay = today + 30,
                    status = "ACTIVE",
                    priority = 2
                )
            )
            return Pair("هدف «$title» با موفقیت ثبت شد.", "GOAL_CREATED")
        }

        if (normalized == "سلام" || normalized.contains("سلام")) {
            val name = userName ?: "دوست"
            return Pair("سلام $name! چطور می‌توانم برنامه‌ام را منظم کنم؟ در خدمتم.", null)
        }

        if (normalized.contains("هدف ثبت کنی") || (normalized.contains("هدف") && normalized.contains("ثبت") && !normalized.contains("ساخت"))) {
            return Pair("برای ثبت هدف لطفاً اطلاعات زیر را بفرمایید:\n- **عنوان هدف**\n- **تاریخ پایان**", null)
        }

        val outcome = executeAgenticCommand(text)
        return Pair(outcome.summaryText, outcome.action)
    }

    suspend fun executeAgenticCommand(rawText: String): ToolExecutionOutcome {
        val trimmed = rawText.trim()
        val normalized = PersianTextUtils.toEnglishDigits(trimmed).lowercase()
        val today = JalaliCalendar.todayEpochDay()

        return when {
            normalized.contains("هدف") && (normalized.contains("ساخت") || normalized.startsWith("ساخت")) -> {
                val title = trimmed
                    .replace(Regex("^(ساخت|ایجاد|افزودن|ثبت)\\s*هدف\\s*"), "")
                    .replace(Regex("تا\\s*.*"), "")
                    .trim()
                    .ifBlank { "هدف جدید" }
                val goalId = repository.saveGoal(
                    GoalEntity(
                        title = title,
                        startEpochDay = today,
                        endEpochDay = today + 30,
                        status = "ACTIVE",
                        priority = 2
                    )
                )
                ToolExecutionOutcome("GOAL_CREATED", "هدف «$title» ثبت شد.", goalId)
            }
            normalized.contains("کار") || normalized.startsWith("افزودن کار") -> {
                val timeRegex = Regex("ساعت\\s*(\\d{1,2})")
                val match = timeRegex.find(normalized)
                val hour = match?.groupValues?.get(1)?.toIntOrNull() ?: 18
                val minutes = hour * 60
                val title = trimmed.replace(Regex("افزودن کار|کار|ساعت\\s*\\d+"), "").trim().ifBlank { "کار مهم" }
                repository.saveActivity(
                    ActivityTaskEntity(
                        title = title,
                        dateEpochDay = today,
                        startTimeMinutes = minutes
                    )
                )
                ToolExecutionOutcome("TASK_CREATED", "کار «$title» اضافه شد.")
            }
            normalized.contains("عادت") || normalized.startsWith("ساخت عادت") -> {
                val title = trimmed.replace(Regex("ساخت عادت|عادت"), "").trim().ifBlank { "عادت جدید" }
                repository.saveHabit(
                    HabitEntity(
                        title = title,
                        frequencyType = "DAILY",
                        startEpochDay = today,
                        status = "ACTIVE"
                    )
                )
                ToolExecutionOutcome("HABIT_CREATED", "عادت «$title» ثبت شد.")
            }
            normalized.contains("تقسیم") -> {
                val goals = repository.getGoalsOnce()
                val target = goals.lastOrNull() ?: GoalEntity(title = "هدف", startEpochDay = today, endEpochDay = today + 30)
                val subtasks = listOf(
                    "مرحله اول ${target.title}",
                    "مرحله دوم ${target.title}",
                    "مرحله سوم ${target.title}",
                    "مرحله چهارم ${target.title}"
                )
                subtasks.forEach { stTitle ->
                    repository.saveActivity(
                        ActivityTaskEntity(
                            title = stTitle,
                            goalId = target.id,
                            dateEpochDay = today
                        )
                    )
                }
                ToolExecutionOutcome("GOAL_SPLIT", "هدف به ۴ زیروظیفه تقسیم شد.")
            }
            normalized.contains("برنامه روزانه") || normalized.contains("برنامه") -> {
                ToolExecutionOutcome("SCHEDULE", "برنامه پیشنهادی امروز آماده است.")
            }
            normalized.contains("خلاصه") -> {
                ToolExecutionOutcome("SUMMARY", "خلاصه پیشرفت امروز شما ثبت شد.")
            }
            else -> ToolExecutionOutcome("GENERAL_CHAT", generalChatReply(trimmed, today))
        }
    }

    private fun generalChatReply(text: String, today: Long): String {
        val dateStr = JalaliCalendar.formatEpochDayWithWeekday(today)
        return "امروز ($dateStr) موتور برنامه‌ریزی محلی پیام شما («$text») را به‌عنوان گفتگوی آزاد تشخیص داد؛ برای پاسخ‌گویی به پرسش‌های عمومی، مدل زبانی آفلاین LiteRT-LM باید در بخش «راه‌اندازی هوش مصنوعی آفلاین» آماده باشد."
    }
}
