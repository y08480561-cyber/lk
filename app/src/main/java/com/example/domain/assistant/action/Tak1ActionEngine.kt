package com.example.domain.assistant.action

import android.content.Context
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.repository.PlannerRepository
import com.example.domain.assistant.DailyReviewEngine
import com.example.domain.assistant.GoalManagementEngine
import com.example.domain.assistant.HabitEngine
import com.example.domain.assistant.MemoryContext
import com.example.domain.assistant.MemoryManager
import com.example.domain.assistant.PlanningEngine
import com.example.domain.assistant.RecommendationEngine
import com.example.domain.assistant.ReviewEnergyLevel
import com.example.domain.assistant.ReviewObstacle
import com.example.domain.assistant.TaskManagementEngine
import com.example.domain.assistant.ToolExecutionResult
import com.example.domain.assistant.ToolRouter
import com.example.domain.assistant.WeeklyReviewEngine
import com.example.notifications.NotificationHelper
import com.example.utilities.PersianTextUtils
import org.json.JSONObject

class Tak1ActionEngine(
    private val repository: PlannerRepository,
    private val goalEngine: GoalManagementEngine,
    private val taskEngine: TaskManagementEngine,
    private val habitEngine: HabitEngine,
    private val planningEngine: PlanningEngine,
    private val dailyReviewEngine: DailyReviewEngine,
    private val weeklyReviewEngine: WeeklyReviewEngine,
    private val recommendationEngine: RecommendationEngine,
    private val memoryManager: MemoryManager,
    private val toolRouter: ToolRouter? = null,
    preferencesRepository: UserPreferencesRepository? = null,
    private val appContext: Context? = null
) {
    val moduleHandlers = InternalModulesActionHandlers(repository, preferencesRepository)

    suspend fun dispatch(
        rawAction: String,
        params: JSONObject?,
        userMessage: String,
        context: MemoryContext,
        idempotencyKey: String,
        lastReferencedGoalId: Long? = null
    ): ToolExecutionResult? {
        val action = AssistantCapabilityRegistry.normalizeAlias(rawAction)
        if (!AssistantCapabilityRegistry.isSupported(action)) {
            return ToolExecutionResult(
                executed = false,
                actionTag = null,
                summaryText = "عملیات «$rawAction» در قابلیت‌های ثبت‌شده برنامه تعریف نشده است و قابل اجرا نیست."
            )
        }

        return when (action) {
            // Goals
            "CREATE_GOAL" -> goalEngine.createGoal(params, userMessage, idempotencyKey)
            "LIST_GOALS" -> goalEngine.listGoals(params)
            "GET_GOAL_DETAIL" -> goalEngine.getGoalDetail(params, userMessage, lastReferencedGoalId)
            "SEARCH_GOALS" -> goalEngine.searchGoals(params, userMessage)
            "UPDATE_GOAL" -> goalEngine.updateGoal(params, userMessage, lastReferencedGoalId)
            "UPDATE_GOAL_PROGRESS" -> goalEngine.updateGoalProgress(params, userMessage, lastReferencedGoalId)
            "COMPLETE_GOAL" -> goalEngine.completeGoal(params, userMessage, lastReferencedGoalId)
            "CHECK_DELAYED_GOALS" -> goalEngine.checkDelayedGoalsAndSuggest()
            "SUMMARIZE_GOALS" -> goalEngine.summarizeGoals()
            "SPLIT_GOAL" -> goalEngine.splitGoal(params, userMessage)
            "DELETE_GOAL" -> goalEngine.requestDeleteGoal(params, userMessage, lastReferencedGoalId)

            // Tasks
            "CREATE_TASK" -> taskEngine.createTask(params, userMessage, idempotencyKey)
                .copy(actionModule = AssistantModule.TASKS.key)
            "LIST_TASKS" -> toolRouter?.executeAction("LIST_TASKS", emptyMap())
                ?.copy(actionModule = AssistantModule.TASKS.key)
            "EDIT_TASK" -> taskEngine.editTask(params, userMessage)
                .copy(actionModule = AssistantModule.TASKS.key)
            "COMPLETE_TASK" -> taskEngine.completeTask(params, userMessage, idempotencyKey)
                .copy(actionModule = AssistantModule.TASKS.key)
            "DELETE_TASK" -> taskEngine.requestDeleteTask(params, userMessage)
                .copy(actionModule = AssistantModule.TASKS.key)
            "QUERY_HIGH_PRIORITY" -> taskEngine.queryHighPriorityTasks()
                .copy(actionModule = AssistantModule.TASKS.key)
            "QUERY_UNFINISHED" -> recommendationEngine.buildUnfinishedTasksReport()
                .copy(actionModule = AssistantModule.TASKS.key)

            // Planning & Reviews
            "DAILY_PLAN" -> {
                val isLight = userMessage.contains("سبک")
                val targetDayOffset = when {
                    params?.has("daysFromNow") == true -> params.optLong("daysFromNow", 0L).coerceIn(0L, 7L)
                    userMessage.contains("فردا") || userMessage.lowercase().contains("tomorrow") -> 1L
                    else -> 0L
                }
                val avail = extractAvailableMinutes(params, userMessage)
                planningEngine.buildDailyPlan(
                    memories = context.consentedMemories,
                    isLightPlan = isLight,
                    availableMinutesParam = avail,
                    targetDayOffset = targetDayOffset
                ).copy(actionModule = AssistantModule.PLANNING.key)
            }
            "WEEKLY_PLAN" -> planningEngine.buildWeeklyPlan(context.consentedMemories)
                .copy(actionModule = AssistantModule.PLANNING.key)
            "LONG_TERM_PLAN" -> planningEngine.buildLongTermPlan()
                .copy(actionModule = AssistantModule.PLANNING.key)
            "RESCHEDULE_PLAN" -> planningEngine.requestRescheduleOverdueOrToday(userMessage)
                .copy(actionModule = AssistantModule.PLANNING.key)
            "MORNING_REVIEW" -> dailyReviewEngine.runMorningCheckpoint(params, userMessage, idempotencyKey)
                .copy(actionModule = AssistantModule.PLANNING.key)
            "EVENING_REVIEW" -> {
                val energy = ReviewEnergyLevel.fromInput(
                    params?.optString("energyLevel")?.takeIf { it.isNotBlank() } ?: userMessage
                )
                val obstacle = ReviewObstacle.fromInput(
                    params?.optString("mainObstacle")?.takeIf { it.isNotBlank() } ?: userMessage
                )
                val note = params?.optString("note", "")?.trim().orEmpty()
                dailyReviewEngine.submitEveningReview(
                    energyLevel = energy,
                    mainObstacle = obstacle,
                    note = note,
                    idempotencyKey = idempotencyKey
                ).copy(actionModule = AssistantModule.PLANNING.key)
            }
            "WEEKLY_REVIEW" -> weeklyReviewEngine.generateWeeklyReview(idempotencyKey)
                .copy(actionModule = AssistantModule.PLANNING.key)
            "QUERY_SUMMARY" -> {
                val isWeekly = userMessage.contains("هفته")
                recommendationEngine.analyzeAndRecommend(isWeeklyReport = isWeekly)
                    .copy(actionModule = AssistantModule.PLANNING.key)
            }

            // Habits
            "CREATE_HABIT" -> habitEngine.createHabit(params, userMessage, idempotencyKey)
                .copy(actionModule = AssistantModule.HABITS.key)
            "LIST_HABITS" -> moduleHandlers.listHabits()
            "CHECK_HABIT" -> habitEngine.checkInHabit(params, userMessage)
                .copy(actionModule = AssistantModule.HABITS.key)
            "HABIT_REPORT" -> habitEngine.analyzeHabitsReport()
                .copy(actionModule = AssistantModule.HABITS.key)
            "DELETE_HABIT" -> habitEngine.requestDeleteHabit(params, userMessage)
                .copy(actionModule = AssistantModule.HABITS.key)

            // Routines
            "CREATE_ROUTINE" -> moduleHandlers.createRoutine(params, userMessage)
            "LIST_ROUTINES" -> moduleHandlers.listRoutines()
            "COMPLETE_ROUTINE_STEP" -> moduleHandlers.completeRoutineStep(params, userMessage)
            "DELETE_ROUTINE" -> moduleHandlers.requestDeleteRoutine(params, userMessage)

            // Reminders (Permission-aware)
            "CREATE_REMINDER" -> {
                val result = toolRouter?.executeAction(
                    "CREATE_REMINDER",
                    extractReminderArguments(params, userMessage, requireExplicitTime = true)
                )?.copy(actionModule = AssistantModule.REMINDERS.key)
                if (result != null && result.executed && appContext != null && !NotificationHelper.hasNotificationPermission(appContext)) {
                    result.copy(
                        summaryText = result.summaryText + "\n\nتوجه: مجوز اعلان‌ها (Notifications) در سیستم غیرفعال است؛ برای دریافت هشدار، مجوز اعلان را فعال کنید."
                    )
                } else result
            }
            "UPDATE_REMINDER" -> toolRouter?.executeAction(
                "UPDATE_REMINDER",
                extractReminderArguments(params, userMessage, requireExplicitTime = false)
            )?.copy(actionModule = AssistantModule.REMINDERS.key)
            "DELETE_REMINDER" -> toolRouter?.executeAction(
                "DELETE_REMINDER",
                extractDeleteReminderArguments(params, userMessage)
            )?.copy(actionModule = AssistantModule.REMINDERS.key)
            "LIST_REMINDERS" -> toolRouter?.executeAction("LIST_REMINDERS", emptyMap())
                ?.copy(actionModule = AssistantModule.REMINDERS.key)

            // Notes
            "CREATE_NOTE" -> moduleHandlers.createNote(params, userMessage)
            "LIST_NOTES" -> moduleHandlers.listNotes()
            "SEARCH_NOTES" -> moduleHandlers.searchNotes(params, userMessage)
            "EDIT_NOTE" -> moduleHandlers.editNote(params, userMessage)
            "DELETE_NOTE" -> moduleHandlers.requestDeleteNote(params, userMessage)

            // Stats & Categories
            "GET_DASHBOARD_STATS" -> moduleHandlers.getDashboardStats()
            "LIST_CATEGORIES" -> moduleHandlers.listCategories()

            // Profile & Safe Settings
            "GET_USER_PROFILE" -> moduleHandlers.getUserProfile()
            "UPDATE_USER_PROFILE" -> moduleHandlers.updateUserProfile(params, userMessage)
            "GET_APP_SETTINGS" -> moduleHandlers.getAppSettings()
            "UPDATE_APP_SETTINGS" -> moduleHandlers.updateAppSettings(params, userMessage)

            // Memory & History
            "SEARCH_MEMORY" -> {
                val q = params?.optString("searchQuery", "")?.takeIf { it.isNotBlank() } ?: userMessage
                memoryManager.searchMemoryTool(q, context.sessionId)
                    .copy(actionModule = AssistantModule.MEMORY_HISTORY.key)
            }
            "CLEAR_SESSION_HISTORY" -> moduleHandlers.requestClearSessionHistory(context.sessionId)
            else -> null
        }
    }

    private fun extractReminderArguments(
        params: JSONObject?,
        raw: String,
        requireExplicitTime: Boolean
    ): Map<String, Any?> {
        val norm = PersianNumberAndDateParser.normalizeForParsing(raw)
        var hour = params?.takeIf { it.has("hour") && !it.isNull("hour") }?.optInt("hour", -1)?.takeIf { it in 0..23 }
        var minute = params?.takeIf { it.has("minute") && !it.isNull("minute") }?.optInt("minute", 0)?.takeIf { it in 0..59 }
        val timeParam = params?.optString("time", "")?.trim().orEmpty()
        if (hour == null && timeParam.isNotBlank()) {
            val m = Regex("(\\d{1,2})(?::(\\d{1,2}))?").find(PersianNumberAndDateParser.normalizeForParsing(timeParam))
            if (m != null) {
                hour = m.groupValues[1].toIntOrNull()?.coerceIn(0, 23)
                minute = m.groupValues.getOrNull(2)?.toIntOrNull()?.coerceIn(0, 59) ?: 0
            }
        }
        if (hour == null) {
            val timeMatch = Regex("(?:ساعت|at)\\s*(\\d{1,2})(?:[:.](\\d{1,2}))?").find(norm)
                ?: Regex("(\\d{1,2}):(\\d{1,2})").find(norm)
            if (timeMatch != null) {
                var parsedH = timeMatch.groupValues[1].toIntOrNull()
                val parsedM = timeMatch.groupValues.getOrNull(2)?.toIntOrNull()?.coerceIn(0, 59) ?: 0
                if (parsedH != null) {
                    if ((norm.contains("عصر") || norm.contains("شب") || norm.lowercase().contains("pm")) && parsedH in 1..11) {
                        parsedH += 12
                    }
                    hour = parsedH.coerceIn(0, 23)
                    minute = parsedM
                }
            }
        }
        val daysOffset = when {
            params?.has("days_offset") == true -> params.optInt("days_offset", 0)
            params?.has("daysFromNow") == true -> params.optInt("daysFromNow", 0)
            norm.contains("پس فردا") || norm.contains("پس‌فردا") -> 2
            norm.contains("فردا") || norm.lowercase().contains("tomorrow") -> 1
            else -> 0
        }
        val isDaily = params?.optBoolean("is_daily", false) == true ||
            norm.contains("هر روز") || norm.contains("روزانه") || norm.lowercase().contains("daily")

        val titleFromParam = params?.optString("title", "")?.trim()?.takeIf { it.isNotBlank() }
        val cleanedTitle = titleFromParam ?: norm
            .replace(Regex("(?<![\\p{L}\\p{N}])برای\\s+(?=فردا|امروز|پس‌فردا|پس فردا|ساعت|at\\b|tomorrow|today)"), " ")
            .replace(Regex("(?:ساعت|at)\\s*\\d{1,2}(?:[:.]\\d{1,2})?"), " ")
            .replace(Regex("\\d{1,2}:\\d{1,2}"), " ")
            .replace(Regex("(?<![\\p{L}\\p{N}])(فردا|امروز|پس‌فردا|پس فردا|صبح|عصر|شب|هر روز|روزانه)(?![\\p{L}\\p{N}])"), " ")
            .replace(Regex("(?<![\\p{L}\\p{N}])(یادآور|یادآوری|یادم بنداز|بذار|بگذار|ثبت کن|تنظیم کن|برام|برای من|تغییر بده|ویرایش کن|لطفاً|لطفا|رو|را|کن|به)(?![\\p{L}\\p{N}])"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .takeIf { it.isNotBlank() }

        return mapOf(
            "title" to cleanedTitle,
            "hour" to hour,
            "minute" to (minute ?: 0),
            "days_offset" to daysOffset,
            "is_daily" to isDaily,
            "require_explicit_time" to requireExplicitTime
        )
    }

    private fun extractDeleteReminderArguments(params: JSONObject?, raw: String): Map<String, Any?> {
        val titleFromParam = params?.optString("title", "")?.trim()?.takeIf { it.isNotBlank() }
        val query = titleFromParam ?: raw
            .replace(Regex("(?<![\\p{L}\\p{N}])(یادآور|حذف کن|حذف|پاک کن|لطفاً|لطفا|رو|را|کن|برام|برای من)(?![\\p{L}\\p{N}])"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return mapOf("title" to query, "query" to query)
    }

    private fun extractAvailableMinutes(params: JSONObject?, raw: String): Int? {
        val fromParam = params?.takeIf { it.has("availableMinutes") && !it.isNull("availableMinutes") }
            ?.optInt("availableMinutes", -1)?.takeIf { it > 0 }
        if (fromParam != null) return fromParam
        val norm = PersianTextUtils.toEnglishDigits(raw)
        Regex("(\\d+)\\s*(ساعت|hour)").find(norm)?.let {
            return (it.groupValues[1].toIntOrNull() ?: return@let) * 60
        }
        Regex("(\\d+)\\s*(دقیقه|min)").find(norm)?.let {
            return it.groupValues[1].toIntOrNull()
        }
        return null
    }
}
