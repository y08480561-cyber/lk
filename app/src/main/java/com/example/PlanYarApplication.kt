package com.example

import android.app.Application
import com.example.data.local.AppDatabase
import com.example.data.preferences.AssistantPersonality
import com.example.data.preferences.UserPreferences
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.repository.ConversationHistoryRepository
import com.example.data.repository.PlannerRepository
import com.example.data.repository.RoomConversationHistoryRepository
import com.example.domain.OfflineAssistantEngine
import com.example.domain.assistant.AIAvailabilityManager
import com.example.domain.assistant.AIEngine
import com.example.domain.assistant.AIProvider
import com.example.domain.assistant.AiGatewayClient
import com.example.domain.assistant.AiProviderFactory
import com.example.domain.assistant.ContextManager
import com.example.domain.assistant.ConversationEngine
import com.example.domain.assistant.ConversationManager
import com.example.domain.assistant.ConversationMemory
import com.example.domain.assistant.DailyReviewEngine
import com.example.domain.assistant.ErrorHandler
import com.example.domain.assistant.FailoverAiProviderRouter
import com.example.domain.assistant.GPTResponseEngine
import com.example.domain.assistant.GoalManagementEngine
import com.example.domain.assistant.HabitEngine
import com.example.domain.assistant.IntentDetectionEngine
import com.example.domain.assistant.LocalLLMEngine
import com.example.domain.assistant.LocalLiteRtAiProvider
import com.example.domain.assistant.MemoryManager
import com.example.domain.assistant.MessageManager
import com.example.domain.assistant.ModelDownloadManager
import com.example.domain.assistant.ModelStatus
import com.example.domain.assistant.PlannerAssistantMemory
import com.example.domain.assistant.PlannerAssistantTools
import com.example.domain.assistant.PlanningEngine
import com.example.domain.assistant.PromptManager
import com.example.domain.assistant.ProviderBackedAssistantModel
import com.example.domain.assistant.RecommendationEngine
import com.example.domain.assistant.ResponseGenerator
import com.example.domain.assistant.TaskManagementEngine
import com.example.domain.assistant.ToolRouter
import com.example.domain.assistant.WeeklyReviewEngine
import com.example.notifications.NotificationHelper
import com.example.notifications.ReminderScheduler
import com.example.utilities.NetworkAvailabilityMonitor
import com.example.utilities.ServiceAvailabilityProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class PlanYarApplication : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val database: AppDatabase by lazy { AppDatabase.getInstance(this) }
    val repository: PlannerRepository by lazy { PlannerRepository(database) }
    val conversationHistoryRepository: ConversationHistoryRepository by lazy {
        RoomConversationHistoryRepository(database)
    }
    val preferencesRepository: UserPreferencesRepository by lazy { UserPreferencesRepository(this) }
    val reminderScheduler: ReminderScheduler by lazy { ReminderScheduler(this) }
    val networkMonitor: NetworkAvailabilityMonitor by lazy { NetworkAvailabilityMonitor(this) }
    val offlineAssistantEngine: OfflineAssistantEngine by lazy { OfflineAssistantEngine(repository, reminderScheduler) }

    @Volatile
    var cachedPreferences: UserPreferences = UserPreferences()
        private set

    @Volatile
    var sessionAuthToken: String = ""
        private set

    fun updateRuntimeSessionToken(token: String) {
        sessionAuthToken = token.trim()
        aiAvailabilityManager.refreshAvailability()
    }

    val gatewayClient: AiGatewayClient by lazy { AiGatewayClient() }

    val localLLMEngine: LocalLLMEngine by lazy {
        LocalLLMEngine(
            context = this,
            minValidSizeBytes = ModelDownloadManager.DEFAULT_MIN_VALID_SIZE_BYTES
        )
    }

    val modelDownloadManager: ModelDownloadManager by lazy {
        ModelDownloadManager(
            context = this,
            localLLMEngine = localLLMEngine
        )
    }

    val toolRouter: ToolRouter by lazy {
        ToolRouter(repository, reminderScheduler)
    }

    val localAiProvider: LocalLiteRtAiProvider by lazy {
        LocalLiteRtAiProvider(localLLMEngine)
    }

    // Strictly offline on-device LiteRT-LM provider (no cloud inference or cloud fallback)
    val aiProvider: AIProvider get() = localAiProvider

    val localModelAvailabilityProvider: ServiceAvailabilityProvider by lazy {
        object : ServiceAvailabilityProvider {
            private val _ready = MutableStateFlow(localLLMEngine.isReady())
            override val isAvailable: StateFlow<Boolean> = _ready.asStateFlow()
            override fun refresh(): Boolean {
                val ready = localLLMEngine.isReady()
                _ready.value = ready
                return ready
            }
        }
    }

    @Volatile
    private var cachedPersonality: AssistantPersonality = AssistantPersonality.MOTIVATIONAL

    val errorHandler: ErrorHandler by lazy { ErrorHandler() }
    val promptManager: PromptManager by lazy { PromptManager() }
    val aiAvailabilityManager: AIAvailabilityManager by lazy {
        AIAvailabilityManager(localModelAvailabilityProvider, aiProvider, localLLMEngine)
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
            availabilityProvider = localModelAvailabilityProvider,
            personalityProvider = { cachedPersonality },
            toolRouter = toolRouter,
            localLLMEngine = localLLMEngine,
            repository = repository,
            preferencesRepository = preferencesRepository,
            appContext = this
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
            personalityProvider = { cachedPersonality },
            localLLMEngine = localLLMEngine
        )
    }

    val assistantEngine: GPTResponseEngine by lazy {
        GPTResponseEngine(
            model = ProviderBackedAssistantModel(
                aiProvider = aiProvider,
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
        appScope.launch {
            repository.ensureDefaultCategories()
            conversationHistoryRepository.ensureDefaultConversation()
        }
        appScope.launch {
            preferencesRepository.preferencesFlow.collect { prefs ->
                cachedPreferences = prefs
                cachedPersonality = AssistantPersonality.fromKey(prefs.assistantPersonalityKey)
                aiAvailabilityManager.refreshAvailability()
            }
        }
        appScope.launch {
            localLLMEngine.statusState.collect { status ->
                localModelAvailabilityProvider.refresh()
                aiAvailabilityManager.refreshAvailability()
                if (status == ModelStatus.NOT_INSTALLED) {
                    modelDownloadManager.refreshStateSnapshot()
                }
            }
        }
        appScope.launch {
            modelDownloadManager.refreshStateAndAutoPrepareIfPresent()
            aiAvailabilityManager.refreshAvailability()
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_CRITICAL || level >= TRIM_MEMORY_COMPLETE) {
            localLLMEngine.unloadForMemoryPressure(
                reason = "فشار حافظه سیستم (TrimMemory=$level)؛ برای پایداری برنامه، موتور موقتاً آزاد شد."
            )
            localModelAvailabilityProvider.refresh()
            aiAvailabilityManager.refreshAvailability()
            modelDownloadManager.refreshStateSnapshot()
        }
    }
}
