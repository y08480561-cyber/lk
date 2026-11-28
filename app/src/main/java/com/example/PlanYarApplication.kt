package com.example

import android.app.Application
import com.example.data.local.AppDatabase
import com.example.data.preferences.AssistantPersonality
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.repository.ConversationHistoryRepository
import com.example.data.repository.PlannerRepository
import com.example.data.repository.RoomConversationHistoryRepository
import com.example.domain.OfflineAssistantEngine
import com.example.domain.assistant.AIAvailabilityManager
import com.example.domain.assistant.AIEngine
import com.example.domain.assistant.AiProvider
import com.example.domain.assistant.ContextManager
import com.example.domain.assistant.ConversationEngine
import com.example.domain.assistant.ConversationManager
import com.example.domain.assistant.ConversationMemory
import com.example.domain.assistant.DailyReviewEngine
import com.example.domain.assistant.ErrorHandler
import com.example.domain.assistant.FirebaseAiProvider
import com.example.domain.assistant.HybridGeminiAiProvider
import com.example.domain.assistant.GPTResponseEngine
import com.example.domain.assistant.GeminiAssistantModel
import com.example.domain.assistant.GoalManagementEngine
import com.example.domain.assistant.HabitEngine
import com.example.domain.assistant.IntentDetectionEngine
import com.example.domain.assistant.MemoryManager
import com.example.domain.assistant.MessageManager
import com.example.domain.assistant.PlannerAssistantMemory
import com.example.domain.assistant.PlannerAssistantTools
import com.example.domain.assistant.PlanningEngine
import com.example.domain.assistant.PromptManager
import com.example.domain.assistant.RecommendationEngine
import com.example.domain.assistant.ResponseGenerator
import com.example.domain.assistant.TaskManagementEngine
import com.example.domain.assistant.WeeklyReviewEngine
import com.example.notifications.NotificationHelper
import com.example.notifications.ReminderScheduler
import com.example.utilities.NetworkAvailabilityMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class PlanYarApplication : Application() {
    val database: AppDatabase by lazy { AppDatabase.getInstance(this) }
    val repository: PlannerRepository by lazy { PlannerRepository(database) }
    val conversationHistoryRepository: ConversationHistoryRepository by lazy {
        RoomConversationHistoryRepository(database)
    }
    val preferencesRepository: UserPreferencesRepository by lazy { UserPreferencesRepository(this) }
    val reminderScheduler: ReminderScheduler by lazy { ReminderScheduler(this) }
    val networkMonitor: NetworkAvailabilityMonitor by lazy { NetworkAvailabilityMonitor(this) }
    val offlineAssistantEngine: OfflineAssistantEngine by lazy { OfflineAssistantEngine(repository) }

    @Volatile
    var cachedGeminiApiKey: String = ""
        private set

    val hybridAiProvider: HybridGeminiAiProvider by lazy {
        HybridGeminiAiProvider(this, customKeyProvider = { cachedGeminiApiKey })
    }

    val aiProvider: AiProvider get() = hybridAiProvider

    @Volatile
    private var cachedPersonality: AssistantPersonality = AssistantPersonality.MOTIVATIONAL

    // 10-Component Plan Melan Conversational Architecture + Domain Planning Engines
    val errorHandler: ErrorHandler by lazy { ErrorHandler() }
    val promptManager: PromptManager by lazy { PromptManager() }
    val aiAvailabilityManager: AIAvailabilityManager by lazy {
        AIAvailabilityManager(networkMonitor, aiProvider)
    }
    val aiEngine: AIEngine by lazy {
        AIEngine(aiProvider, aiAvailabilityManager, errorHandler)
    }
    val conversationMemory: ConversationMemory by lazy {
        ConversationMemory(conversationHistoryRepository)
    }
    val messageManager: MessageManager by lazy {
        MessageManager(conversationHistoryRepository, conversationMemory)
    }
    val memoryManager: MemoryManager by lazy { MemoryManager(repository) }
    val contextManager: ContextManager by lazy {
        ContextManager(repository, memoryManager, conversationMemory)
    }
    val intentDetectionEngine: IntentDetectionEngine by lazy { IntentDetectionEngine(aiProvider) }
    val planningEngine: PlanningEngine by lazy { PlanningEngine(repository) }
    val taskManagementEngine: TaskManagementEngine by lazy { TaskManagementEngine(repository, reminderScheduler) }
    val habitEngine: HabitEngine by lazy { HabitEngine(repository) }
    val goalManagementEngine: GoalManagementEngine by lazy { GoalManagementEngine(repository) }
    val dailyReviewEngine: DailyReviewEngine by lazy { DailyReviewEngine(repository) }
    val weeklyReviewEngine: WeeklyReviewEngine by lazy { WeeklyReviewEngine(repository) }
    val recommendationEngine: RecommendationEngine by lazy { RecommendationEngine(repository) }
    val responseGenerator: ResponseGenerator by lazy {
        ResponseGenerator(
            aiProvider = aiProvider,
            promptManager = promptManager,
            errorHandler = errorHandler,
            aiEngine = aiEngine
        )
    }

    val conversationEngine: ConversationEngine by lazy {
        ConversationEngine(
            memoryManager = memoryManager,
            contextManager = contextManager,
            intentEngine = intentDetectionEngine,
            planningEngine = planningEngine,
            taskEngine = taskManagementEngine,
            habitEngine = habitEngine,
            goalEngine = goalManagementEngine,
            dailyReviewEngine = dailyReviewEngine,
            weeklyReviewEngine = weeklyReviewEngine,
            recommendationEngine = recommendationEngine,
            responseGenerator = responseGenerator,
            availabilityProvider = networkMonitor,
            personalityProvider = { cachedPersonality }
        )
    }

    val conversationManager: ConversationManager by lazy {
        ConversationManager(
            historyRepository = conversationHistoryRepository,
            messageManager = messageManager,
            conversationMemory = conversationMemory,
            contextManager = contextManager,
            conversationEngine = conversationEngine,
            availabilityManager = aiAvailabilityManager,
            errorHandler = errorHandler,
            personalityProvider = { cachedPersonality }
        )
    }

    val assistantEngine: GPTResponseEngine by lazy {
        GPTResponseEngine(
            model = GeminiAssistantModel(
                offlineFallback = offlineAssistantEngine,
                recentAssistantMessageProvider = {
                    repository.getRecentAssistantMessagesOnce(4)
                        .lastOrNull { !it.isFromUser }
                        ?.text
                }
            ),
            memory = PlannerAssistantMemory(repository),
            tools = PlannerAssistantTools(
                repository = repository,
                taskEngine = taskManagementEngine,
                habitEngine = habitEngine,
                goalEngine = goalManagementEngine,
                planningEngine = planningEngine,
                dailyReviewEngine = dailyReviewEngine,
                weeklyReviewEngine = weeklyReviewEngine,
                recommendationEngine = recommendationEngine
            )
        )
    }

    override fun onCreate() {
        super.onCreate()
        NotificationHelper.createNotificationChannel(this)
        CoroutineScope(Dispatchers.IO).launch {
            repository.ensureDefaultCategories()
            conversationHistoryRepository.ensureDefaultConversation()
        }
        CoroutineScope(Dispatchers.IO).launch {
            preferencesRepository.preferencesFlow.collect { prefs ->
                cachedPersonality = AssistantPersonality.fromKey(prefs.assistantPersonalityKey)
                cachedGeminiApiKey = prefs.customGeminiApiKey
            }
        }
    }
}
