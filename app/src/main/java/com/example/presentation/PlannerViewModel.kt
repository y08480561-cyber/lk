package com.example.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.PlanYarApplication
import com.example.data.local.entity.ActivityTaskEntity
import com.example.data.local.entity.CategoryEntity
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
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.repository.PlannerRepository
import com.example.domain.assistant.AiAvailabilitySnapshot
import com.example.domain.assistant.AiInferenceResult
import com.example.domain.assistant.AssistantSystemStatus
import com.example.domain.assistant.ConversationEngine
import com.example.domain.assistant.ConversationManager
import com.example.domain.assistant.EngineBackendMode
import com.example.domain.assistant.LocalLLMEngine
import com.example.domain.assistant.MemorySearchHit
import com.example.domain.assistant.ModelDownloadManager
import com.example.domain.assistant.ModelDownloadSnapshot
import com.example.domain.assistant.OfflineAiSetupStatus
import com.example.domain.assistant.ReviewEnergyLevel
import com.example.domain.assistant.ReviewObstacle
import com.example.notifications.ReminderScheduler
import com.example.utilities.JalaliCalendar
import com.example.utilities.ServiceAvailabilityProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class PlannerViewModel(
    private val repository: PlannerRepository,
    private val preferencesRepository: UserPreferencesRepository,
    private val reminderScheduler: ReminderScheduler,
    private val conversationEngine: ConversationEngine,
    private val availabilityProvider: ServiceAvailabilityProvider,
    private val conversationManager: ConversationManager? = null,
    private val aiGatewayClient: com.example.domain.assistant.AiGatewayClient = com.example.domain.assistant.AiGatewayClient(),
    private val onSessionTokenChanged: ((String) -> Unit)? = null,
    initialSessionToken: String = "",
    private val defaultBackendUrl: String = com.example.BuildConfig.TAK1_BACKEND_URL,
    private val localLLMEngine: LocalLLMEngine? = null,
    private val modelDownloadManager: ModelDownloadManager? = null,
    private val networkMonitor: ServiceAvailabilityProvider? = null
) : ViewModel() {

    private val pageSize = 20
    private val selectedEpochDayFlow = MutableStateFlow(JalaliCalendar.todayEpochDay())
    private val _isAssistantThinking = MutableStateFlow(false)
    private val _isFetchingHistory = MutableStateFlow(false)
    private val _activeSessionId = MutableStateFlow(1L)
    private val _currentPageNumber = MutableStateFlow(0)
    private val _assistantError = MutableStateFlow<String?>(null)
    private val _lastFailedInput = MutableStateFlow<String?>(null)
    private val _lastFailedClientMessageId = MutableStateFlow<String?>(null)
    private val _memorySearchResults = MutableStateFlow<List<MemorySearchHit>>(emptyList())
    private val _apiTestResult = MutableStateFlow<com.example.domain.assistant.ConnectionTestResult?>(null)
    private val _isTestingApi = MutableStateFlow(false)
    private val _runtimeSessionToken = MutableStateFlow(initialSessionToken)
    private val _localModelTestResult = MutableStateFlow<LocalModelTestResult?>(null)
    private val _isTestingLocalModel = MutableStateFlow(false)
    private var assistantSendJob: Job? = null

    val modelDownloadState: StateFlow<ModelDownloadSnapshot> =
        modelDownloadManager?.state ?: MutableStateFlow(ModelDownloadSnapshot())
    val localModelTestResult: StateFlow<LocalModelTestResult?> = _localModelTestResult.asStateFlow()
    val isTestingLocalModel: StateFlow<Boolean> = _isTestingLocalModel.asStateFlow()

    private val _feedback = MutableSharedFlow<ActionFeedback>()
    val feedback: SharedFlow<ActionFeedback> = _feedback.asSharedFlow()

    private val _showReviewDialog = MutableStateFlow(false)
    val showReviewDialog: StateFlow<Boolean> = _showReviewDialog.asStateFlow()

    init {
        viewModelScope.launch {
            val firstLaunch = preferencesRepository.recordFirstLaunchIfNeeded()
            val prefs = preferencesRepository.preferencesFlow.first()
            val now = System.currentTimeMillis()
            val elapsed = now - firstLaunch
            val oneHour = 60 * 60 * 1000L

            if (!prefs.reviewReminderScheduled && !prefs.reviewDialogShown) {
                val remaining = (oneHour - elapsed).coerceAtLeast(1_000L)
                reminderScheduler.scheduleReviewReminder(remaining)
                preferencesRepository.setReviewReminderScheduled(true)
            }

            // Restore most recent active conversation session on app reopen
            val sessions = conversationManager?.listConversations() ?: repository.getConversationSessionsOnce()
            if (sessions.isNotEmpty()) {
                _activeSessionId.value = sessions.first().id
            } else {
                _activeSessionId.value = conversationManager?.ensureDefaultConversation()
                    ?: repository.ensureDefaultSession()
            }
            conversationManager?.refreshAvailability()
        }
        if (localLLMEngine != null) {
            viewModelScope.launch {
                localLLMEngine.statusState.collect {
                    availabilityProvider.refresh()
                    conversationManager?.refreshAvailability()
                }
            }
        }
    }

    private val activeSessionMessagesFlow = combine(_activeSessionId, _currentPageNumber) { sId, page ->
        sId to ((page + 1) * pageSize)
    }.flatMapLatest { (sId, limit) ->
        conversationManager?.observeMessagesWindow(sId, limit)
            ?: repository.observeSessionMessagesWindow(sId, limit)
    }

    private val activeSessionCountFlow = _activeSessionId.flatMapLatest { sId ->
        conversationManager?.observeMessageCount(sId)
            ?: repository.observeSessionMessageCount(sId)
    }

    private val managerStatusFlow: StateFlow<AssistantSystemStatus> =
        conversationManager?.systemStatus ?: MutableStateFlow(AssistantSystemStatus.IDLE)

    private val availabilitySnapshotFlow: StateFlow<AiAvailabilitySnapshot> =
        conversationManager?.availabilityState ?: MutableStateFlow(
            AiAvailabilitySnapshot(
                status = if (availabilityProvider.isAvailable.value) {
                    com.example.domain.assistant.AiAvailabilityStatus.AVAILABLE
                } else {
                    com.example.domain.assistant.AiAvailabilityStatus.OFFLINE
                },
                isAvailable = availabilityProvider.isAvailable.value
            )
        )

    private val sessionsFlow =
        conversationManager?.observeConversations() ?: repository.conversationSessions

    private val streamingTextFlow: StateFlow<String?> =
        conversationManager?.streamingText ?: MutableStateFlow(null)

    val assistantUiState: StateFlow<AssistantUiState> = combine(
        sessionsFlow,
        _activeSessionId,
        activeSessionMessagesFlow,
        activeSessionCountFlow,
        _currentPageNumber,
        _isAssistantThinking,
        _isFetchingHistory,
        managerStatusFlow,
        availabilitySnapshotFlow,
        availabilityProvider.isAvailable,
        _assistantError,
        _lastFailedInput,
        repository.userMemories,
        preferencesRepository.preferencesFlow,
        repository.dailyReviews,
        repository.weeklyReviews,
        _memorySearchResults,
        streamingTextFlow,
        modelDownloadState
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val sessions = values[0] as List<com.example.data.local.entity.ConversationSessionEntity>
        val activeId = values[1] as Long
        val msgs = values[2] as List<com.example.data.local.entity.AssistantMessageEntity>
        val totalCount = values[3] as Int
        val pageNum = values[4] as Int
        val thinking = values[5] as Boolean
        val fetching = values[6] as Boolean
        val mgrStatus = values[7] as AssistantSystemStatus
        val availSnap = values[8] as AiAvailabilitySnapshot
        val netAvailable = values[9] as Boolean
        val errorMsg = values[10] as String?
        val failedInput = values[11] as String?
        val memories = values[12] as List<UserMemoryEntity>
        val prefs = values[13] as com.example.data.preferences.UserPreferences
        val dailyReviews = values[14] as List<DailyReviewEntity>
        val weeklyReviews = values[15] as List<WeeklyReviewEntity>
        val searchHits = values[16] as List<MemorySearchHit>
        val streamText = values[17] as String?
        val downloadSnap = values[18] as ModelDownloadSnapshot

        val effectiveAvailable = if (conversationManager != null) availSnap.isAvailable else netAvailable
        val effectiveStatus = when {
            fetching -> AssistantSystemStatus.FETCHING
            thinking -> mgrStatus.takeIf { it == AssistantSystemStatus.FETCHING || it == AssistantSystemStatus.LOADING }
                ?: AssistantSystemStatus.LOADING
            !effectiveAvailable -> AssistantSystemStatus.UNAVAILABLE
            errorMsg != null -> AssistantSystemStatus.ERROR
            else -> mgrStatus
        }

        val today = JalaliCalendar.todayEpochDay()
        AssistantUiState(
            sessions = sessions,
            activeSessionId = activeId,
            messages = msgs,
            totalMessagesInSession = totalCount,
            currentPageNumber = pageNum,
            pageSize = pageSize,
            hasMoreMessages = totalCount > msgs.size,
            systemStatus = effectiveStatus,
            isThinking = thinking,
            isFetchingHistory = fetching,
            availabilityStatus = availSnap.status,
            isServiceAvailable = effectiveAvailable,
            availabilityMessage = availSnap.reasonMessage,
            canSendMessage = !thinking && effectiveAvailable,
            streamingText = streamText,
            errorMessage = errorMsg,
            lastFailedInput = failedInput,
            userMemories = memories,
            selectedPersonality = AssistantPersonality.fromKey(prefs.assistantPersonalityKey),
            todayMorningReview = dailyReviews.firstOrNull { it.epochDay == today && it.reviewPhase == "MORNING" },
            todayEveningReview = dailyReviews.firstOrNull { it.epochDay == today && it.reviewPhase == "EVENING" },
            latestWeeklyReview = weeklyReviews.firstOrNull(),
            memorySearchResults = searchHits,
            modelSetupStatus = downloadSnap.status,
            modelDownloadProgress = downloadSnap.progressPercent,
            modelDownloadedBytes = downloadSnap.downloadedBytes,
            modelTotalBytes = downloadSnap.totalBytes,
            activeBackendLabel = downloadSnap.activeBackendLabel
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AssistantUiState()
    )

    fun setShowReviewDialog(show: Boolean) {
        _showReviewDialog.value = show
        if (!show) {
            viewModelScope.launch {
                preferencesRepository.setReviewDialogShown(true)
            }
        }
    }

    val uiState: StateFlow<PlannerUiState> = combine(
        preferencesRepository.preferencesFlow,
        selectedEpochDayFlow,
        repository.categories,
        repository.goals,
        repository.habits,
        repository.habitLogs,
        repository.activities,
        repository.routines,
        repository.routineSteps,
        repository.reminders,
        repository.assistantMessages,
        _isAssistantThinking,
        _apiTestResult,
        _isTestingApi,
        _runtimeSessionToken
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        PlannerUiState(
            isLoading = false,
            isAssistantThinking = values[11] as Boolean,
            preferences = values[0] as com.example.data.preferences.UserPreferences,
            selectedEpochDay = values[1] as Long,
            categories = values[2] as List<CategoryEntity>,
            goals = values[3] as List<GoalEntity>,
            habits = values[4] as List<HabitEntity>,
            habitLogs = values[5] as List<HabitLogEntity>,
            activities = values[6] as List<ActivityTaskEntity>,
            routines = values[7] as List<RoutineEntity>,
            routineSteps = values[8] as List<RoutineStepEntity>,
            reminders = values[9] as List<ReminderEntity>,
            assistantMessages = values[10] as List<com.example.data.local.entity.AssistantMessageEntity>,
            apiTestResult = values[12] as com.example.domain.assistant.ConnectionTestResult?,
            isTestingApi = values[13] as Boolean,
            runtimeSessionToken = values[14] as String
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = PlannerUiState()
    )

    fun selectDay(epochDay: Long) {
        selectedEpochDayFlow.value = epochDay
    }

    // Onboarding & Coach Tour
    fun completeOnboarding() {
        viewModelScope.launch {
            preferencesRepository.setOnboardingCompleted(true)
        }
    }

    fun reopenOnboarding() {
        viewModelScope.launch {
            preferencesRepository.setOnboardingCompleted(false)
        }
    }

    fun advanceCoachStep(totalSteps: Int) {
        viewModelScope.launch {
            val current = uiState.value.preferences.coachStepIndex
            if (current + 1 >= totalSteps) {
                preferencesRepository.setCoachTourDismissed(true)
            } else {
                preferencesRepository.setCoachStepIndex(current + 1)
            }
        }
    }

    fun dismissCoachTour() {
        viewModelScope.launch {
            preferencesRepository.setCoachTourDismissed(true)
        }
    }

    fun resetCoachTour() {
        viewModelScope.launch {
            preferencesRepository.setCoachStepIndex(0)
            preferencesRepository.setCoachTourDismissed(false)
        }
    }

    // Profile & Theme & Personality & Settings
    fun updateProfile(name: String, bio: String) {
        viewModelScope.launch {
            preferencesRepository.updateProfile(name, bio)
            _feedback.emit(ActionFeedback.Success("پروفایل با موفقیت به‌روزرسانی شد."))
        }
    }

    fun selectAccentTheme(key: String) {
        viewModelScope.launch {
            preferencesRepository.setAccentTheme(key)
        }
    }

    fun setAssistantPersonality(personalityKey: String) {
        viewModelScope.launch {
            val p = AssistantPersonality.fromKey(personalityKey)
            preferencesRepository.setAssistantPersonality(p.key)
            _feedback.emit(ActionFeedback.Success("شخصیت دستیار به «${p.persianLabel}» تغییر کرد."))
        }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setNotificationsEnabled(enabled)
        }
    }

    fun setDailySummaryReminder(enabled: Boolean, hour: Int, minute: Int) {
        viewModelScope.launch {
            preferencesRepository.setDailySummaryReminder(enabled, hour, minute)
            if (enabled) {
                reminderScheduler.scheduleDailyReminder(
                    uniqueTag = "daily_summary_reminder",
                    notificationId = 8001,
                    title = "مرور روزانه همراه تک1",
                    message = "وقت بررسی پیشرفت امروز و برنامه‌ریزی فردا است!",
                    hour = hour,
                    minute = minute
                )
            } else {
                reminderScheduler.cancelReminder("daily_summary_reminder")
            }
        }
    }

    fun setUsePersianDigits(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setUsePersianDigits(enabled)
        }
    }

    fun sendTestNotification() {
        reminderScheduler.sendImmediateTestNotification()
    }

    // Categories
    fun saveCategory(name: String, colorHex: Long, editing: CategoryEntity? = null) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            viewModelScope.launch { _feedback.emit(ActionFeedback.Error("نام دسته‌بندی نمی‌تواند خالی باشد.")) }
            return
        }
        viewModelScope.launch {
            if (editing != null) {
                repository.updateCategory(editing.copy(name = trimmed, colorHex = colorHex))
                _feedback.emit(ActionFeedback.Success("دسته‌بندی ویرایش شد."))
            } else {
                repository.saveCategory(CategoryEntity(name = trimmed, colorHex = colorHex))
                _feedback.emit(ActionFeedback.Success("دسته‌بندی جدید اضافه شد."))
            }
        }
    }

    fun deleteCategory(category: CategoryEntity) {
        viewModelScope.launch {
            repository.deleteCategory(category)
            _feedback.emit(ActionFeedback.Success("دسته‌بندی حذف شد."))
        }
    }

    // Goals
    fun saveGoal(
        goalId: Long?,
        title: String,
        description: String,
        categoryId: Long?,
        startEpochDay: Long,
        endEpochDay: Long?,
        status: String,
        progress: Int,
        priority: Int,
        reminderEnabled: Boolean,
        reminderHour: Int,
        reminderMinute: Int,
        targetAmount: Double? = null,
        currentAmount: Double = 0.0,
        amountUnit: String = "",
        onSaved: () -> Unit
    ) {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) {
            viewModelScope.launch { _feedback.emit(ActionFeedback.Error("لطفاً عنوان هدف را وارد کنید.")) }
            return
        }
        if (endEpochDay != null && endEpochDay < startEpochDay) {
            viewModelScope.launch { _feedback.emit(ActionFeedback.Error("تاریخ پایان نمی‌تواند قبل از تاریخ شروع باشد.")) }
            return
        }
        viewModelScope.launch {
            try {
                val existing = goalId?.let { repository.getGoalById(it) }
                val effectiveTarget = targetAmount ?: existing?.targetAmount
                val effectiveCurrent = if (targetAmount != null || currentAmount > 0.0) currentAmount else (existing?.currentAmount ?: 0.0)
                val effectiveUnit = amountUnit.ifBlank { existing?.amountUnit ?: "" }
                val effectiveProgress = if (effectiveTarget != null && effectiveTarget > 0.0) {
                    ((effectiveCurrent / effectiveTarget) * 100.0).toInt().coerceIn(0, 100)
                } else {
                    progress.coerceIn(0, 100)
                }
                val entity = GoalEntity(
                    id = goalId ?: 0L,
                    title = trimmed,
                    description = description.trim(),
                    categoryId = categoryId,
                    startEpochDay = startEpochDay,
                    endEpochDay = endEpochDay,
                    status = if (effectiveProgress >= 100) "COMPLETED" else status,
                    progress = effectiveProgress,
                    priority = priority,
                    reminderEnabled = reminderEnabled,
                    reminderHour = reminderHour,
                    reminderMinute = reminderMinute,
                    createdAt = existing?.createdAt ?: System.currentTimeMillis(),
                    completedAt = if (effectiveProgress >= 100 || status == "COMPLETED") System.currentTimeMillis() else null,
                    targetAmount = effectiveTarget,
                    currentAmount = effectiveCurrent,
                    amountUnit = effectiveUnit
                )
                val savedId = repository.saveGoal(entity)
                val tag = "goal_$savedId"
                if (reminderEnabled) {
                    val reqId = reminderScheduler.scheduleDailyReminder(
                        uniqueTag = tag,
                        notificationId = 10000 + savedId.toInt(),
                        title = "یادآور هدف: $trimmed",
                        message = "امروز یک قدم به هدف «$trimmed» نزدیک‌تر شو!",
                        hour = reminderHour,
                        minute = reminderMinute
                    )
                    repository.replaceReminderForTarget(
                        ReminderEntity(
                            targetType = "GOAL",
                            targetId = savedId,
                            title = trimmed,
                            message = "یادآور هدف",
                            hour = reminderHour,
                            minute = reminderMinute,
                            epochDay = startEpochDay,
                            isRepeatingDaily = true,
                            workRequestUuid = reqId
                        )
                    )
                } else {
                    reminderScheduler.cancelReminder(tag)
                    repository.removeReminderForTarget("GOAL", savedId)
                }
                _feedback.emit(ActionFeedback.Success("هدف با موفقیت ذخیره شد."))
                onSaved()
            } catch (e: Exception) {
                _feedback.emit(ActionFeedback.Error("خطا در ذخیره هدف: ${e.localizedMessage ?: ""}"))
            }
        }
    }

    fun updateGoalStatus(goal: GoalEntity, newStatus: String) {
        viewModelScope.launch {
            val updated = goal.copy(
                status = newStatus,
                progress = if (newStatus == "COMPLETED") 100 else goal.progress,
                completedAt = if (newStatus == "COMPLETED") System.currentTimeMillis() else null
            )
            repository.updateGoal(updated)
            _feedback.emit(ActionFeedback.Success("وضعیت هدف به‌روزرسانی شد."))
        }
    }

    fun updateGoalProgress(goal: GoalEntity, newProgress: Int) {
        viewModelScope.launch {
            val clamped = newProgress.coerceIn(0, 100)
            val newStatus = when {
                clamped == 100 -> "COMPLETED"
                clamped > 0 && goal.status == "NOT_STARTED" -> "ACTIVE"
                else -> goal.status
            }
            repository.updateGoal(
                goal.copy(
                    progress = clamped,
                    status = newStatus,
                    completedAt = if (clamped == 100) System.currentTimeMillis() else null
                )
            )
        }
    }

    fun deleteGoal(goalId: Long) {
        viewModelScope.launch {
            reminderScheduler.cancelReminder("goal_$goalId")
            repository.deleteGoal(goalId)
            _feedback.emit(ActionFeedback.Success("هدف حذف شد."))
        }
    }

    // Habits
    fun saveHabit(
        habitId: Long?,
        title: String,
        description: String,
        categoryId: Long?,
        frequencyType: String,
        targetDaysPerWeek: Int,
        startEpochDay: Long,
        status: String,
        reminderEnabled: Boolean,
        reminderHour: Int,
        reminderMinute: Int,
        onSaved: () -> Unit
    ) {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) {
            viewModelScope.launch { _feedback.emit(ActionFeedback.Error("لطفاً عنوان عادت را وارد کنید.")) }
            return
        }
        viewModelScope.launch {
            try {
                val existing = habitId?.let { repository.getHabitById(it) }
                val entity = HabitEntity(
                    id = habitId ?: 0L,
                    title = trimmed,
                    description = description.trim(),
                    categoryId = categoryId,
                    frequencyType = frequencyType,
                    targetDaysPerWeek = targetDaysPerWeek.coerceIn(1, 7),
                    startEpochDay = startEpochDay,
                    status = status,
                    currentStreak = existing?.currentStreak ?: 0,
                    bestStreak = existing?.bestStreak ?: 0,
                    reminderEnabled = reminderEnabled,
                    reminderHour = reminderHour,
                    reminderMinute = reminderMinute,
                    createdAt = existing?.createdAt ?: System.currentTimeMillis()
                )
                val savedId = repository.saveHabit(entity)
                val tag = "habit_$savedId"
                if (reminderEnabled) {
                    val reqId = reminderScheduler.scheduleDailyReminder(
                        uniqueTag = tag,
                        notificationId = 20000 + savedId.toInt(),
                        title = "یادآور عادت: $trimmed",
                        message = "زمان انجام عادت «$trimmed» فرا رسیده است!",
                        hour = reminderHour,
                        minute = reminderMinute
                    )
                    repository.replaceReminderForTarget(
                        ReminderEntity(
                            targetType = "HABIT",
                            targetId = savedId,
                            title = trimmed,
                            message = "یادآور عادت",
                            hour = reminderHour,
                            minute = reminderMinute,
                            epochDay = startEpochDay,
                            isRepeatingDaily = true,
                            workRequestUuid = reqId
                        )
                    )
                } else {
                    reminderScheduler.cancelReminder(tag)
                    repository.removeReminderForTarget("HABIT", savedId)
                }
                _feedback.emit(ActionFeedback.Success("عادت با موفقیت ذخیره شد."))
                onSaved()
            } catch (e: Exception) {
                _feedback.emit(ActionFeedback.Error("خطا در ذخیره عادت."))
            }
        }
    }

    fun toggleHabitForDay(habitId: Long, epochDay: Long) {
        viewModelScope.launch {
            repository.toggleHabitCompletion(habitId, epochDay)
        }
    }

    fun updateHabitStatus(habit: HabitEntity, newStatus: String) {
        viewModelScope.launch {
            repository.updateHabit(habit.copy(status = newStatus))
            _feedback.emit(ActionFeedback.Success("وضعیت عادت تغییر کرد."))
        }
    }

    fun deleteHabit(habitId: Long) {
        viewModelScope.launch {
            reminderScheduler.cancelReminder("habit_$habitId")
            repository.deleteHabit(habitId)
            _feedback.emit(ActionFeedback.Success("عادت حذف شد."))
        }
    }

    // Activities
    fun saveActivity(
        activityId: Long?,
        title: String,
        description: String,
        categoryId: Long?,
        goalId: Long?,
        dateEpochDay: Long,
        startTimeMinutes: Int?,
        durationMinutes: Int,
        priority: Int,
        reminderEnabled: Boolean,
        reminderHour: Int,
        reminderMinute: Int,
        onSaved: () -> Unit
    ) {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) {
            viewModelScope.launch { _feedback.emit(ActionFeedback.Error("لطفاً عنوان فعالیت را وارد کنید.")) }
            return
        }
        viewModelScope.launch {
            try {
                val existing = activityId?.let { repository.getActivityById(it) }
                val entity = ActivityTaskEntity(
                    id = activityId ?: 0L,
                    title = trimmed,
                    description = description.trim(),
                    categoryId = categoryId,
                    goalId = goalId,
                    dateEpochDay = dateEpochDay,
                    startTimeMinutes = startTimeMinutes,
                    durationMinutes = durationMinutes.coerceAtLeast(5),
                    priority = priority,
                    isCompleted = existing?.isCompleted ?: false,
                    isArchived = existing?.isArchived ?: false,
                    reminderEnabled = reminderEnabled,
                    reminderHour = reminderHour,
                    reminderMinute = reminderMinute,
                    createdAt = existing?.createdAt ?: System.currentTimeMillis(),
                    completedAt = existing?.completedAt
                )
                val savedId = repository.saveActivity(entity)
                val tag = "activity_$savedId"
                if (reminderEnabled) {
                    val reqId = reminderScheduler.scheduleOneTimeReminder(
                        uniqueTag = tag,
                        notificationId = 30000 + savedId.toInt(),
                        title = "یادآور فعالیت: $trimmed",
                        message = "فعالیت «$trimmed» برای امروز برنامه‌ریزی شده است.",
                        epochDay = dateEpochDay,
                        hour = reminderHour,
                        minute = reminderMinute
                    )
                    repository.replaceReminderForTarget(
                        ReminderEntity(
                            targetType = "ACTIVITY",
                            targetId = savedId,
                            title = trimmed,
                            message = "یادآور فعالیت",
                            hour = reminderHour,
                            minute = reminderMinute,
                            epochDay = dateEpochDay,
                            isRepeatingDaily = false,
                            workRequestUuid = reqId
                        )
                    )
                } else {
                    reminderScheduler.cancelReminder(tag)
                    repository.removeReminderForTarget("ACTIVITY", savedId)
                }
                _feedback.emit(ActionFeedback.Success("فعالیت با موفقیت ثبت شد."))
                onSaved()
            } catch (e: Exception) {
                _feedback.emit(ActionFeedback.Error("خطا در ذخیره فعالیت."))
            }
        }
    }

    fun toggleActivityComplete(activity: ActivityTaskEntity) {
        viewModelScope.launch {
            repository.toggleActivityComplete(activity)
        }
    }

    fun toggleActivityArchive(activity: ActivityTaskEntity) {
        viewModelScope.launch {
            repository.updateActivity(activity.copy(isArchived = !activity.isArchived))
            _feedback.emit(
                ActionFeedback.Success(
                    if (!activity.isArchived) "فعالیت بایگانی شد." else "فعالیت از بایگانی خارج شد."
                )
            )
        }
    }

    fun deleteActivity(activity: ActivityTaskEntity) {
        viewModelScope.launch {
            reminderScheduler.cancelReminder("activity_${activity.id}")
            repository.deleteActivity(activity)
            _feedback.emit(ActionFeedback.Success("فعالیت حذف شد."))
        }
    }

    // Routines
    fun saveRoutine(
        routineId: Long?,
        title: String,
        description: String,
        executionHour: Int,
        executionMinute: Int,
        reminderEnabled: Boolean,
        steps: List<Pair<String, Int>>,
        onSaved: () -> Unit
    ) {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) {
            viewModelScope.launch { _feedback.emit(ActionFeedback.Error("نام روتین نمی‌تواند خالی باشد.")) }
            return
        }
        viewModelScope.launch {
            val savedId = repository.saveRoutine(
                RoutineEntity(
                    id = routineId ?: 0L,
                    title = trimmed,
                    description = description.trim(),
                    executionHour = executionHour,
                    executionMinute = executionMinute,
                    isActive = true,
                    reminderEnabled = reminderEnabled
                )
            )
            if (routineId == null) {
                steps.filter { it.first.isNotBlank() }.forEachIndexed { idx, (stepTitle, mins) ->
                    repository.addRoutineStep(
                        RoutineStepEntity(
                            routineId = savedId,
                            title = stepTitle.trim(),
                            durationMinutes = mins.coerceAtLeast(1),
                            orderIndex = idx
                        )
                    )
                }
            }
            val tag = "routine_$savedId"
            if (reminderEnabled) {
                val reqId = reminderScheduler.scheduleDailyReminder(
                    uniqueTag = tag,
                    notificationId = 40000 + savedId.toInt(),
                    title = "زمان روتین: $trimmed",
                    message = "وقت شروع روتین روزانه «$trimmed» است.",
                    hour = executionHour,
                    minute = executionMinute
                )
                repository.replaceReminderForTarget(
                    ReminderEntity(
                        targetType = "ROUTINE",
                        targetId = savedId,
                        title = trimmed,
                        message = "یادآور روتین",
                        hour = executionHour,
                        minute = executionMinute,
                        epochDay = JalaliCalendar.todayEpochDay(),
                        isRepeatingDaily = true,
                        workRequestUuid = reqId
                    )
                )
            } else {
                reminderScheduler.cancelReminder(tag)
                repository.removeReminderForTarget("ROUTINE", savedId)
            }
            _feedback.emit(ActionFeedback.Success("روتین ذخیره شد."))
            onSaved()
        }
    }

    fun addStepToRoutine(routineId: Long, stepTitle: String, durationMinutes: Int, orderIndex: Int) {
        if (stepTitle.isBlank()) return
        viewModelScope.launch {
            repository.addRoutineStep(
                RoutineStepEntity(
                    routineId = routineId,
                    title = stepTitle.trim(),
                    durationMinutes = durationMinutes.coerceAtLeast(1),
                    orderIndex = orderIndex
                )
            )
        }
    }

    fun deleteRoutineStep(stepId: Long) {
        viewModelScope.launch {
            repository.deleteRoutineStep(stepId)
        }
    }

    fun toggleRoutineStepToday(step: RoutineStepEntity) {
        viewModelScope.launch {
            repository.toggleRoutineStepToday(step, JalaliCalendar.todayEpochDay())
        }
    }

    fun deleteRoutine(routineId: Long) {
        viewModelScope.launch {
            reminderScheduler.cancelReminder("routine_$routineId")
            repository.deleteRoutine(routineId)
            _feedback.emit(ActionFeedback.Success("روتین حذف شد."))
        }
    }

    // Smart Assistant with 10-Component Plan Melan Architecture & Idempotency
    fun sendAssistantMessage(input: String, explicitClientMessageId: String? = null) {
        val trimmed = input.trim()
        if (trimmed.isBlank()) return
        if (_isAssistantThinking.value || assistantSendJob?.isActive == true) return
        val clientMessageId = explicitClientMessageId ?: UUID.randomUUID().toString()
        assistantSendJob = viewModelScope.launch {
            _isAssistantThinking.value = true
            _assistantError.value = null
            _lastFailedInput.value = null
            _lastFailedClientMessageId.value = null
            try {
                val prefs = uiState.value.preferences
                val userName = prefs.userName.takeIf { it.isNotBlank() }
                val personality = AssistantPersonality.fromKey(prefs.assistantPersonalityKey)
                val reply = if (conversationManager != null) {
                    conversationManager.sendMessage(
                        conversationId = _activeSessionId.value,
                        userMessage = trimmed,
                        userName = userName,
                        personality = personality,
                        clientMessageId = clientMessageId,
                        allowOfflineTools = false
                    )
                } else {
                    conversationEngine.processMessage(
                        userMessage = trimmed,
                        userName = userName,
                        sessionId = _activeSessionId.value,
                        personality = personality,
                        idempotencyKey = clientMessageId
                    )
                }
                if (reply.isError) {
                    _assistantError.value = reply.text
                    _lastFailedInput.value = trimmed
                    _lastFailedClientMessageId.value = clientMessageId
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _assistantError.value = "خطا در برقراری ارتباط با دستیار: ${e.localizedMessage ?: "نامشخص"}"
                _lastFailedInput.value = trimmed
                _lastFailedClientMessageId.value = clientMessageId
            } finally {
                _isAssistantThinking.value = false
            }
        }
    }

    fun retryLastAssistantMessage() {
        val last = _lastFailedInput.value ?: return
        val key = _lastFailedClientMessageId.value
        _assistantError.value = null
        conversationManager?.refreshAvailability()
        sendAssistantMessage(last, explicitClientMessageId = key)
    }

    fun dismissAssistantError() {
        _assistantError.value = null
    }

    fun refreshAiAvailability() {
        availabilityProvider.refresh()
        conversationManager?.refreshAvailability()
    }

    fun confirmAssistantAction(messageId: Long, approved: Boolean) {
        viewModelScope.launch {
            _isAssistantThinking.value = true
            try {
                if (conversationManager != null) {
                    conversationManager.resolvePendingConfirmation(
                        conversationId = _activeSessionId.value,
                        messageId = messageId,
                        approved = approved,
                        recordUserReply = true
                    )
                } else {
                    conversationEngine.resolvePendingConfirmation(
                        messageId = messageId,
                        approved = approved,
                        sessionId = _activeSessionId.value,
                        recordUserReply = true
                    )
                }
            } finally {
                _isAssistantThinking.value = false
            }
        }
    }

    // Interactive Morning, Evening & Weekly Reviews
    fun submitMorningCheckpoint(
        availableMinutes: Int,
        energy: ReviewEnergyLevel,
        obstacle: ReviewObstacle?,
        note: String
    ) {
        viewModelScope.launch {
            _isAssistantThinking.value = true
            try {
                val params = JSONObject().apply {
                    put("availableMinutes", availableMinutes.coerceIn(30, 720))
                    put("energyLevel", energy.key)
                    if (obstacle != null) put("mainObstacle", obstacle.key)
                    if (note.isNotBlank()) put("note", note.trim())
                }
                val res = conversationEngine.dailyReviewEngine.runMorningCheckpoint(
                    params = params,
                    userMessage = "مرور صبحگاهی",
                    idempotencyKey = "morning_${JalaliCalendar.todayEpochDay()}_${availableMinutes}_${energy.key}"
                )
                val styled = conversationEngine.responseGenerator.applyDeterministicPersonalityTone(
                    coreSummary = res.summaryText,
                    personality = assistantUiState.value.selectedPersonality,
                    hasPendingConfirmation = res.pendingConfirmationType != null
                )
                conversationEngine.memoryManager.saveAssistantTurn(
                    sessionId = _activeSessionId.value,
                    userMessage = "ثبت چک‌پوینت صبحگاهی (${energy.persianLabel})",
                    answer = styled,
                    actionTag = res.takeIf { it.executed }?.actionTag,
                    pendingActionType = res.pendingConfirmationType,
                    pendingActionPayload = res.pendingConfirmationPayload,
                    pendingActionStatus = if (res.pendingConfirmationType != null) "PENDING" else null
                )
                _feedback.emit(ActionFeedback.Success("چک‌پوینت صبحگاهی ذخیره شد."))
            } finally {
                _isAssistantThinking.value = false
            }
        }
    }

    fun submitEveningReview(
        energy: ReviewEnergyLevel,
        obstacle: ReviewObstacle,
        note: String
    ) {
        viewModelScope.launch {
            _isAssistantThinking.value = true
            try {
                val today = JalaliCalendar.todayEpochDay()
                val res = conversationEngine.dailyReviewEngine.submitEveningReview(
                    energyLevel = energy,
                    mainObstacle = obstacle,
                    note = note,
                    epochDay = today,
                    idempotencyKey = "evening_${today}_${energy.key}_${obstacle.key}_${note.hashCode()}"
                )
                val styled = conversationEngine.responseGenerator.applyDeterministicPersonalityTone(
                    coreSummary = res.summaryText,
                    personality = assistantUiState.value.selectedPersonality,
                    hasPendingConfirmation = res.pendingConfirmationType != null
                )
                conversationEngine.memoryManager.saveAssistantTurn(
                    sessionId = _activeSessionId.value,
                    userMessage = "ثبت مرور پایان روز (انرژی: ${energy.persianLabel}، مانع: ${obstacle.persianLabel})",
                    answer = styled,
                    actionTag = res.takeIf { it.executed }?.actionTag,
                    pendingActionType = res.pendingConfirmationType,
                    pendingActionPayload = res.pendingConfirmationPayload,
                    pendingActionStatus = if (res.pendingConfirmationType != null) "PENDING" else null
                )
                _feedback.emit(ActionFeedback.Success("مرور پایان روز ثبت شد."))
            } finally {
                _isAssistantThinking.value = false
            }
        }
    }

    fun generateWeeklyReview() {
        viewModelScope.launch {
            _isAssistantThinking.value = true
            try {
                val res = conversationEngine.weeklyReviewEngine.generateWeeklyReview(
                    idempotencyKey = "weekly_${JalaliCalendar.todayEpochDay()}_${System.currentTimeMillis() / 5000L}"
                )
                val styled = conversationEngine.responseGenerator.applyDeterministicPersonalityTone(
                    coreSummary = res.summaryText,
                    personality = assistantUiState.value.selectedPersonality,
                    hasPendingConfirmation = res.pendingConfirmationType != null
                )
                conversationEngine.memoryManager.saveAssistantTurn(
                    sessionId = _activeSessionId.value,
                    userMessage = "مرور جامع هفتگی و برنامه هفته آینده",
                    answer = styled,
                    actionTag = res.takeIf { it.executed }?.actionTag,
                    pendingActionType = res.pendingConfirmationType,
                    pendingActionPayload = res.pendingConfirmationPayload,
                    pendingActionStatus = if (res.pendingConfirmationType != null) "PENDING" else null
                )
                _feedback.emit(ActionFeedback.Success("گزارش هفتگی تحلیل و ثبت شد."))
            } finally {
                _isAssistantThinking.value = false
            }
        }
    }

    fun startNewAssistantSession() {
        cancelAssistantGeneration()
        viewModelScope.launch {
            val newId = conversationManager?.createConversation("گفتگوی جدید")
                ?: conversationEngine.memoryManager.createNewSession("گفتگوی جدید")
            _activeSessionId.value = newId
            _currentPageNumber.value = 0
            _assistantError.value = null
            _lastFailedInput.value = null
            _lastFailedClientMessageId.value = null
        }
    }

    fun selectAssistantSession(sessionId: Long) {
        cancelAssistantGeneration()
        viewModelScope.launch {
            conversationManager?.continueConversation(sessionId)
            _activeSessionId.value = sessionId
            _currentPageNumber.value = 0
            _assistantError.value = null
            _lastFailedInput.value = null
            _lastFailedClientMessageId.value = null
        }
    }

    fun renameAssistantSession(sessionId: Long, newTitle: String) {
        val clean = newTitle.trim()
        if (clean.isBlank()) return
        viewModelScope.launch {
            val renamed = conversationManager?.renameConversation(sessionId, clean)
                ?: conversationEngine.memoryManager.renameSession(sessionId, clean)
            if (renamed) {
                _feedback.emit(ActionFeedback.Success("عنوان گفتگو تغییر کرد."))
            }
        }
    }

    fun deleteAssistantSession(sessionId: Long) {
        viewModelScope.launch {
            if (conversationManager != null) {
                conversationManager.deleteConversation(sessionId)
            } else {
                conversationEngine.memoryManager.deleteSession(sessionId)
            }
            val remaining = conversationManager?.listConversations() ?: repository.getConversationSessionsOnce()
            if (remaining.isEmpty()) {
                _activeSessionId.value = conversationManager?.ensureDefaultConversation()
                    ?: repository.ensureDefaultSession()
            } else if (_activeSessionId.value == sessionId) {
                _activeSessionId.value = remaining.first().id
            }
            _currentPageNumber.value = 0
        }
    }

    fun loadOlderAssistantMessages() {
        val nextPage = _currentPageNumber.value + 1
        viewModelScope.launch {
            _isFetchingHistory.value = true
            try {
                if (conversationManager != null) {
                    conversationManager.loadHistoryPage(
                        conversationId = _activeSessionId.value,
                        pageNumber = nextPage,
                        pageSize = pageSize
                    )
                }
                _currentPageNumber.value = nextPage
            } finally {
                _isFetchingHistory.value = false
            }
        }
    }

    fun searchMemories(query: String) {
        viewModelScope.launch {
            if (query.isBlank()) {
                _memorySearchResults.value = emptyList()
            } else {
                _memorySearchResults.value = conversationEngine.memoryManager.searchAllMemoryLevels(
                    query = query,
                    sessionId = _activeSessionId.value
                )
            }
        }
    }

    fun saveUserMemory(level: String, content: String) {
        val trimmed = content.trim()
        if (trimmed.isBlank()) return
        viewModelScope.launch {
            if (conversationEngine.memoryManager.containsSensitivePersonalData(trimmed)) {
                _feedback.emit(ActionFeedback.Error("اطلاعات حساس بانکی یا رمز عبور قابل ذخیره در حافظه نیست."))
                return@launch
            }
            conversationEngine.memoryManager.saveMemoryWithConsent(level, trimmed, consentGranted = true)
            _feedback.emit(ActionFeedback.Success("مورد در حافظه دستیار ذخیره شد."))
        }
    }

    fun updateUserMemory(memory: UserMemoryEntity) {
        if (memory.content.isBlank()) return
        viewModelScope.launch {
            if (conversationEngine.memoryManager.containsSensitivePersonalData(memory.content)) {
                _feedback.emit(ActionFeedback.Error("اطلاعات حساس قابل ذخیره نیست."))
                return@launch
            }
            conversationEngine.memoryManager.updateMemory(memory)
            _feedback.emit(ActionFeedback.Success("حافظه ویرایش شد."))
        }
    }

    fun deleteUserMemory(id: Long) {
        viewModelScope.launch {
            conversationEngine.memoryManager.deleteMemory(id)
            _feedback.emit(ActionFeedback.Success("مورد از حافظه حذف شد."))
        }
    }

    fun clearAssistantHistory() {
        startNewAssistantSession()
    }

    fun clearAllLocalData() {
        viewModelScope.launch {
            repository.clearAllLocalData()
            _activeSessionId.value = conversationManager?.ensureDefaultConversation()
                ?: repository.ensureDefaultSession()
            _currentPageNumber.value = 0
            _memorySearchResults.value = emptyList()
            _feedback.emit(ActionFeedback.Success("تمامی داده‌های محلی پاکسازی شدند."))
        }
    }

    fun saveAiConfiguration(
        providerId: String,
        modelName: String,
        fallbackProviderId: String,
        fallbackModelName: String,
        backendProxyUrl: String,
        openAiCompatBaseUrl: String,
        runtimeSessionToken: String
    ) {
        viewModelScope.launch {
            val cleanToken = runtimeSessionToken.trim()
            _runtimeSessionToken.value = cleanToken
            onSessionTokenChanged?.invoke(cleanToken)
            preferencesRepository.setAiConfiguration(
                providerId = providerId,
                modelName = modelName,
                fallbackProviderId = fallbackProviderId,
                fallbackModelName = fallbackModelName,
                backendProxyUrl = backendProxyUrl,
                openAiCompatBaseUrl = openAiCompatBaseUrl
            )
            refreshAiAvailability()
            _feedback.emit(ActionFeedback.Success("تنظیمات ارائه‌دهنده و مدل هوش مصنوعی ذخیره شد (بدون ذخیره کلید محرمانه در دستگاه)."))
        }
    }

    fun testAiConnection(
        providerId: String,
        modelName: String,
        backendProxyUrl: String,
        openAiCompatBaseUrl: String,
        runtimeSessionToken: String
    ) {
        viewModelScope.launch {
            _isTestingApi.value = true
            _apiTestResult.value = null
            try {
                val effectiveBackend = backendProxyUrl.trim().ifBlank { defaultBackendUrl }
                val provider = com.example.domain.assistant.AiProviderFactory.buildProvider(
                    providerId = providerId,
                    modelNameOverride = modelName,
                    backendProxyUrl = effectiveBackend,
                    openAiCompatBaseUrl = openAiCompatBaseUrl,
                    sessionAuthToken = runtimeSessionToken.trim(),
                    gatewayClient = aiGatewayClient
                )
                val res = provider.testConnection()
                _apiTestResult.value = res
                if (res.isSuccess) {
                    _feedback.emit(ActionFeedback.Success("تست اتصال به ${provider.providerName} موفق بود!"))
                } else {
                    _feedback.emit(ActionFeedback.Error(res.message))
                }
            } catch (e: Exception) {
                val safeMsg = com.example.domain.assistant.SecretRedactor.redact(e.localizedMessage)
                val errResult = com.example.domain.assistant.ConnectionTestResult(
                    isSuccess = false,
                    statusCode = -1,
                    latencyMs = 0L,
                    message = "خطا در تست اتصال: $safeMsg",
                    modelUsed = modelName,
                    providerUsed = providerId
                )
                _apiTestResult.value = errResult
                _feedback.emit(ActionFeedback.Error(errResult.message))
            } finally {
                _isTestingApi.value = false
            }
        }
    }

    fun cancelAssistantGeneration() {
        assistantSendJob?.cancel()
        assistantSendJob = null
        conversationManager?.cancelGeneration()
        conversationManager?.clearUiTransientState()
        localLLMEngine?.cancelActiveGeneration()
        _isAssistantThinking.value = false
    }

    fun refreshOfflineModelState() {
        val mgr = modelDownloadManager ?: return
        val hasNet = networkMonitor?.refresh() ?: true
        val current = mgr.refreshStateSnapshot()
        if (current.status == OfflineAiSetupStatus.NOT_DOWNLOADED) {
            mgr.markReadyToDownload(hasNetwork = hasNet)
        }
        refreshAiAvailability()
    }

    fun startModelDownload(
        optionalToken: String? = null,
        backendMode: EngineBackendMode = EngineBackendMode.CPU_SAFE
    ) {
        val mgr = modelDownloadManager ?: return
        viewModelScope.launch {
            val snapshot = mgr.startOrResumeDownload(
                optionalBearerToken = optionalToken,
                backendMode = backendMode
            )
            refreshAiAvailability()
            when (snapshot.status) {
                OfflineAiSetupStatus.READY ->
                    _feedback.emit(ActionFeedback.Success("مدل آفلاین Gemma 4 E2B-it نصب و آماده اجرا شد."))
                OfflineAiSetupStatus.FAILED ->
                    _feedback.emit(ActionFeedback.Error(snapshot.statusMessage))
                else -> Unit
            }
        }
    }

    fun pauseModelDownload() {
        modelDownloadManager?.pauseDownload()
    }

    fun cancelModelDownload() {
        modelDownloadManager?.cancelDownload()
        refreshAiAvailability()
    }

    fun deleteDownloadedModel() {
        val mgr = modelDownloadManager ?: return
        viewModelScope.launch {
            mgr.deleteDownloadedModel()
            _localModelTestResult.value = null
            refreshAiAvailability()
            _feedback.emit(ActionFeedback.Success("فایل مدل آفلاین از حافظه برنامه حذف شد."))
        }
    }

    fun prepareLocalModel(backendMode: EngineBackendMode = EngineBackendMode.CPU_SAFE) {
        val mgr = modelDownloadManager ?: return
        viewModelScope.launch {
            val res = mgr.prepareLocalEngine(backendMode)
            refreshAiAvailability()
            if (res.status == OfflineAiSetupStatus.READY) {
                _feedback.emit(ActionFeedback.Success(res.statusMessage))
            } else {
                _feedback.emit(ActionFeedback.Error(res.statusMessage))
            }
        }
    }

    fun testLocalModelInference(prompt: String) {
        val engine = localLLMEngine ?: return
        val cleanPrompt = prompt.trim().ifBlank { "یک جمله کوتاه انگیزشی به فارسی بگو." }
        viewModelScope.launch {
            _isTestingLocalModel.value = true
            _localModelTestResult.value = null
            val startMs = System.currentTimeMillis()
            try {
                if (!engine.isReady()) {
                    modelDownloadManager?.prepareLocalEngine(EngineBackendMode.CPU_SAFE)
                }
                val res = engine.generateDetailed(cleanPrompt)
                val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                val diagSummary = engine.lastDiagnostic.value?.toCompactReport().orEmpty()
                when (res) {
                    is AiInferenceResult.Success -> {
                        _localModelTestResult.value = LocalModelTestResult(
                            isSuccess = true,
                            prompt = cleanPrompt,
                            responseText = res.text,
                            latencyMs = latency,
                            backendUsed = engine.activeBackendLabel,
                            diagnosticSummary = diagSummary
                        )
                    }
                    is AiInferenceResult.NotConfigured -> {
                        _localModelTestResult.value = LocalModelTestResult(
                            isSuccess = false,
                            prompt = cleanPrompt,
                            responseText = "مدل آفلاین هنوز دانلود یا بارگذاری نشده است.",
                            latencyMs = latency,
                            backendUsed = engine.activeBackendLabel,
                            diagnosticSummary = diagSummary
                        )
                    }
                    is AiInferenceResult.EmptyResponse -> {
                        _localModelTestResult.value = LocalModelTestResult(
                            isSuccess = false,
                            prompt = cleanPrompt,
                            responseText = "پاسخ خالی از موتور محلی دریافت شد.",
                            latencyMs = latency,
                            backendUsed = engine.activeBackendLabel,
                            diagnosticSummary = diagSummary
                        )
                    }
                    is AiInferenceResult.Failure -> {
                        _localModelTestResult.value = LocalModelTestResult(
                            isSuccess = false,
                            prompt = cleanPrompt,
                            responseText = res.message ?: "خطای استنتاج آفلاین",
                            latencyMs = latency,
                            backendUsed = engine.activeBackendLabel,
                            diagnosticSummary = diagSummary
                        )
                    }
                    else -> {
                        _localModelTestResult.value = LocalModelTestResult(
                            isSuccess = false,
                            prompt = cleanPrompt,
                            responseText = "خطای غیرمنتظره در اجرای آزمایشی مدل.",
                            latencyMs = latency,
                            backendUsed = engine.activeBackendLabel,
                            diagnosticSummary = diagSummary
                        )
                    }
                }
            } finally {
                _isTestingLocalModel.value = false
            }
        }
    }

    companion object {
        fun factory(app: PlanYarApplication): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return PlannerViewModel(
                        repository = app.repository,
                        preferencesRepository = app.preferencesRepository,
                        reminderScheduler = app.reminderScheduler,
                        conversationEngine = app.conversationEngine,
                        availabilityProvider = app.localModelAvailabilityProvider,
                        conversationManager = app.conversationManager,
                        aiGatewayClient = app.gatewayClient,
                        onSessionTokenChanged = { app.updateRuntimeSessionToken(it) },
                        initialSessionToken = app.sessionAuthToken,
                        localLLMEngine = app.localLLMEngine,
                        modelDownloadManager = app.modelDownloadManager,
                        networkMonitor = app.networkMonitor
                    ) as T
                }
            }
    }
}
