package com.example.presentation

import com.example.data.local.entity.ActivityTaskEntity
import com.example.data.local.entity.AssistantMessageEntity
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.ConversationSessionEntity
import com.example.data.local.entity.DailyReviewEntity
import com.example.data.local.entity.GoalEntity
import com.example.data.local.entity.HabitEntity
import com.example.data.local.entity.HabitLogEntity
import com.example.data.local.entity.ReminderEntity
import com.example.data.local.entity.RoutineEntity
import com.example.data.local.entity.RoutineStepEntity
import com.example.data.local.entity.UserMemoryEntity
import com.example.data.local.entity.WeeklyReviewEntity
import com.example.data.preferences.AssistantPersonality
import com.example.data.preferences.UserPreferences
import com.example.domain.assistant.AiAvailabilityStatus
import com.example.domain.assistant.AssistantSystemStatus
import com.example.domain.assistant.MemorySearchHit
import com.example.domain.assistant.ConnectionTestResult
import com.example.utilities.JalaliCalendar

data class PlannerUiState(
    val isLoading: Boolean = true,
    val isAssistantThinking: Boolean = false,
    val preferences: UserPreferences = UserPreferences(),
    val selectedEpochDay: Long = JalaliCalendar.todayEpochDay(),
    val categories: List<CategoryEntity> = emptyList(),
    val goals: List<GoalEntity> = emptyList(),
    val habits: List<HabitEntity> = emptyList(),
    val habitLogs: List<HabitLogEntity> = emptyList(),
    val activities: List<ActivityTaskEntity> = emptyList(),
    val routines: List<RoutineEntity> = emptyList(),
    val routineSteps: List<RoutineStepEntity> = emptyList(),
    val reminders: List<ReminderEntity> = emptyList(),
    val assistantMessages: List<AssistantMessageEntity> = emptyList(),
    val apiTestResult: ConnectionTestResult? = null,
    val isTestingApi: Boolean = false,
    val runtimeSessionToken: String = ""
)

data class AssistantUiState(
    val sessions: List<ConversationSessionEntity> = emptyList(),
    val activeSessionId: Long = 1L,
    val messages: List<AssistantMessageEntity> = emptyList(),
    val totalMessagesInSession: Int = 0,
    val currentPageNumber: Int = 0,
    val pageSize: Int = 20,
    val hasMoreMessages: Boolean = false,
    val systemStatus: AssistantSystemStatus = AssistantSystemStatus.IDLE,
    val isThinking: Boolean = false,
    val isFetchingHistory: Boolean = false,
    val availabilityStatus: AiAvailabilityStatus = AiAvailabilityStatus.AVAILABLE,
    val isServiceAvailable: Boolean = true,
    val availabilityMessage: String? = null,
    val canSendMessage: Boolean = true,
    val streamingText: String? = null,
    val errorMessage: String? = null,
    val lastFailedInput: String? = null,
    val userMemories: List<UserMemoryEntity> = emptyList(),
    val selectedPersonality: AssistantPersonality = AssistantPersonality.MOTIVATIONAL,
    val todayMorningReview: DailyReviewEntity? = null,
    val todayEveningReview: DailyReviewEntity? = null,
    val latestWeeklyReview: WeeklyReviewEntity? = null,
    val memorySearchResults: List<MemorySearchHit> = emptyList(),
    val modelSetupStatus: com.example.domain.assistant.OfflineAiSetupStatus = com.example.domain.assistant.OfflineAiSetupStatus.NOT_DOWNLOADED,
    val modelDownloadProgress: Int = 0,
    val modelDownloadedBytes: Long = 0L,
    val modelTotalBytes: Long = 0L,
    val activeBackendLabel: String = ""
)

data class LocalModelTestResult(
    val isSuccess: Boolean,
    val prompt: String,
    val responseText: String,
    val latencyMs: Long,
    val backendUsed: String,
    val diagnosticSummary: String = ""
)

sealed interface ActionFeedback {
    data class Success(val message: String) : ActionFeedback
    data class Error(val message: String) : ActionFeedback
}
