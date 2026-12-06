package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.entity.AssistantMessageEntity
import com.example.data.preferences.AssistantPersonality
import com.example.data.repository.ConversationHistoryRepository
import com.example.data.repository.PlannerRepository
import com.example.data.repository.RoomConversationHistoryRepository
import com.example.domain.assistant.AIAvailabilityManager
import com.example.domain.assistant.AIEngine
import com.example.domain.assistant.AiAvailabilityStatus
import com.example.domain.assistant.AiInferenceResult
import com.example.domain.assistant.AiProvider
import com.example.domain.assistant.AssistantSystemStatus
import com.example.domain.assistant.ContextManager
import com.example.domain.assistant.ConversationEngine
import com.example.domain.assistant.ConversationManager
import com.example.domain.assistant.ConversationMemory
import com.example.domain.assistant.DailyReviewEngine
import com.example.domain.assistant.ErrorHandler
import com.example.domain.assistant.GoalManagementEngine
import com.example.domain.assistant.HabitEngine
import com.example.domain.assistant.IntentDetectionEngine
import com.example.domain.assistant.MemoryManager
import com.example.domain.assistant.MessageManager
import com.example.domain.assistant.PlanningEngine
import com.example.domain.assistant.PromptManager
import com.example.domain.assistant.RecommendationEngine
import com.example.domain.assistant.ResponseGenerator
import com.example.domain.assistant.TaskManagementEngine
import com.example.domain.assistant.UnconfiguredAiProvider
import com.example.domain.assistant.WeeklyReviewEngine
import com.example.components.PlanYarDrawerSheet
import com.example.features.assistant.AssistantScreen
import com.example.features.drawer.AppGuideScreen
import com.example.ui.theme.PlanYarTheme
import com.example.utilities.ServiceAvailabilityProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConversationSystemRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var plannerRepository: PlannerRepository
    private lateinit var historyRepository: ConversationHistoryRepository

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        plannerRepository = PlannerRepository(db)
        historyRepository = RoomConversationHistoryRepository(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun buildManager(
        isOnline: Boolean = true,
        aiProvider: AiProvider
    ): Pair<ConversationManager, MutableStateFlow<Boolean>> {
        val onlineFlow = MutableStateFlow(isOnline)
        val networkProvider = object : ServiceAvailabilityProvider {
            override val isAvailable: StateFlow<Boolean> = onlineFlow
            override fun refresh(): Boolean = onlineFlow.value
        }
        val errorHandler = ErrorHandler()
        val promptManager = PromptManager()
        val availabilityManager = AIAvailabilityManager(networkProvider, aiProvider)
        val aiEngine = AIEngine(aiProvider, availabilityManager, errorHandler)
        val conversationMemory = ConversationMemory(historyRepository)
        val messageManager = MessageManager(historyRepository, conversationMemory)
        val memoryManager = MemoryManager(plannerRepository)
        val contextManager = ContextManager(plannerRepository, memoryManager, conversationMemory)
        val responseGenerator = ResponseGenerator(
            aiProvider = aiProvider,
            promptManager = promptManager,
            errorHandler = errorHandler,
            aiEngine = aiEngine
        )
        val conversationEngine = ConversationEngine(
            memoryManager = memoryManager,
            contextManager = contextManager,
            intentEngine = IntentDetectionEngine(aiProvider),
            planningEngine = PlanningEngine(plannerRepository),
            taskEngine = TaskManagementEngine(plannerRepository, null),
            habitEngine = HabitEngine(plannerRepository),
            goalEngine = GoalManagementEngine(plannerRepository),
            dailyReviewEngine = DailyReviewEngine(plannerRepository),
            weeklyReviewEngine = WeeklyReviewEngine(plannerRepository),
            recommendationEngine = RecommendationEngine(plannerRepository),
            responseGenerator = responseGenerator,
            availabilityProvider = networkProvider
        )
        val manager = ConversationManager(
            historyRepository = historyRepository,
            messageManager = messageManager,
            conversationMemory = conversationMemory,
            contextManager = contextManager,
            conversationEngine = conversationEngine,
            availabilityManager = availabilityManager,
            errorHandler = errorHandler
        )
        return manager to onlineFlow
    }

    @Test
    fun conversationLifecycle_createRenameContinueDeleteAndIsolation() = runTest {
        val fakeAi = object : AiProvider {
            override val providerName: String = "FakeGemini"
            override val isConfigured: Boolean = true
            override suspend fun detectStructuredIntent(prompt: String): String? = null
            override suspend fun generateReply(prompt: String): String = "پاسخ دریافت شد."
        }
        val (manager, _) = buildManager(isOnline = true, aiProvider = fakeAi)

        val c1 = manager.createConversation("گفتگوی اول")
        val c2 = manager.createConversation("گفتگوی دوم")
        assertTrue(c1 > 0 && c2 > 0 && c1 != c2)

        assertTrue(manager.renameConversation(c1, "برنامه پروژه کاتلین"))
        val renamed = historyRepository.getConversation(c1)!!
        assertEquals("برنامه پروژه کاتلین", renamed.title)

        manager.sendMessage(c1, "سلام، درباره پروژه کاتلین حرف بزنیم", personality = AssistantPersonality.CONCISE)
        manager.sendMessage(c2, "یک نکته درباره تغذیه بگو", personality = AssistantPersonality.CONCISE)

        val c1Msgs = historyRepository.getAllMessages(c1)
        val c2Msgs = historyRepository.getAllMessages(c2)
        assertEquals(2, c1Msgs.size)
        assertEquals(2, c2Msgs.size)
        assertTrue(c1Msgs.none { it.text.contains("تغذیه") })
        assertTrue(c2Msgs.none { it.text.contains("کاتلین") })

        assertNotNull(manager.continueConversation(c1))
        manager.deleteConversation(c2)
        assertEquals(1, manager.listConversations().size)
    }

    @Test
    fun isolatedConversationMemory_remembersNameAndBuildsRollingSummaryWithoutCrossLeak() = runTest {
        val capturedPrompts = mutableListOf<String>()
        val memoryAwareFakeAi = object : AiProvider {
            override val providerName: String = "FakeGemini"
            override val isConfigured: Boolean = true
            override suspend fun detectStructuredIntent(prompt: String): String? = null
            override suspend fun generateReply(prompt: String): String {
                capturedPrompts.add(prompt)
                val currentLine = prompt.substringAfter("پیام فعلی کاربر:").trim()
                if (currentLine.contains("اسم من چی بود")) {
                    val hasAli = prompt.contains("نام کاربر در این گفتگو: علی")
                    return if (hasAli) "اسم شما علی است." else "در این گفتگو هنوز اسمتان را نگفته‌اید."
                }
                if (currentLine.contains("اسم من علی است")) {
                    return "خوشبختم علی!"
                }
                return "ادامه بحث: $currentLine"
            }
        }
        val (manager, _) = buildManager(isOnline = true, aiProvider = memoryAwareFakeAi)

        val aliChatId = manager.createConversation("گفتگوی علی")
        val otherChatId = manager.createConversation("گفتگوی مستقل")

        val intro = manager.sendMessage(aliChatId, "اسم من علی است")
        assertEquals("خوشبختم علی!", intro.text)

        // Simulate a long conversation (12+ messages) to trigger rolling summary persistence
        repeat(6) { idx ->
            manager.sendMessage(aliChatId, "سوال برنامه‌نویسی شماره $idx درباره معماری تمیز اندروید")
        }

        val aliMemorySnap = manager.conversationMemory.getSnapshot(aliChatId)
        assertEquals("علی", aliMemorySnap.facts["user_name"])
        assertTrue(aliMemorySnap.rollingSummary.contains("علی"))

        // Ask in Ali's long conversation -> recalls Ali accurately via isolated memory + summary + relevant retrieval
        val recallAli = manager.sendMessage(aliChatId, "اسم من چی بود؟")
        assertEquals("اسم شما علی است.", recallAli.text)
        assertEquals(AssistantSystemStatus.SUCCESS, manager.systemStatus.value)

        // Ask in completely separate conversation -> must NOT leak Ali from aliChatId!
        val recallOther = manager.sendMessage(otherChatId, "اسم من چی بود؟")
        assertEquals("در این گفتگو هنوز اسمتان را نگفته‌اید.", recallOther.text)
        assertFalse(capturedPrompts.last().contains("نام کاربر در این گفتگو: علی"))
    }

    @Test
    fun pagination_loadsMessagesSortedByTimestampWithPageNumberAndPageSize() = runTest {
        val (manager, _) = buildManager(isOnline = true, aiProvider = UnconfiguredAiProvider())
        val convId = manager.createConversation("آرشیو طولانی")

        val baseTime = 1_700_000_000_000L
        for (i in 0 until 25) {
            historyRepository.saveMessage(
                AssistantMessageEntity(
                    sessionId = convId,
                    text = "پیام شماره $i",
                    isFromUser = i % 2 == 0,
                    timestamp = baseTime + (i * 1000L)
                )
            )
        }

        val page0 = manager.loadHistoryPage(conversationId = convId, pageNumber = 0, pageSize = 10)
        assertEquals(10, page0.messages.size)
        assertEquals(25, page0.totalCount)
        assertTrue(page0.hasMore)
        assertEquals("پیام شماره 15", page0.messages.first().text)
        assertEquals("پیام شماره 24", page0.messages.last().text)

        val page1 = manager.loadHistoryPage(conversationId = convId, pageNumber = 1, pageSize = 10)
        assertEquals(10, page1.messages.size)
        assertTrue(page1.hasMore)
        assertEquals("پیام شماره 5", page1.messages.first().text)
        assertEquals("پیام شماره 14", page1.messages.last().text)

        val page2 = manager.loadHistoryPage(conversationId = convId, pageNumber = 2, pageSize = 10)
        assertEquals(5, page2.messages.size)
        assertFalse(page2.hasMore)
        assertEquals("پیام شماره 0", page2.messages.first().text)
        assertEquals("پیام شماره 4", page2.messages.last().text)
    }

    @Test
    fun errorHandlingAndRetry_preventsDuplicateUserMessagesAndRecoversCleanly() = runTest {
        var shouldFail = true
        val flakyAi = object : AiProvider {
            override val providerName: String = "FlakyGemini"
            override val isConfigured: Boolean = true
            override suspend fun detectStructuredIntent(prompt: String): String? = null
            override suspend fun generateReply(prompt: String): String? = null
            override suspend fun generateReplyDetailed(prompt: String): AiInferenceResult {
                return if (shouldFail) {
                    AiInferenceResult.Failure(IOException("network error"))
                } else {
                    AiInferenceResult.Success("پاسخ موفق پس از تلاش مجدد")
                }
            }
        }
        val (manager, _) = buildManager(isOnline = true, aiProvider = flakyAi)
        val convId = manager.createConversation("آزمون خطا و تلاش مجدد")
        val stableClientId = "client-msg-retry-001"

        // 1st attempt fails -> ERROR state, user message persisted once
        val errReply = manager.sendMessage(
            conversationId = convId,
            userMessage = "یک برنامه تمرینی پیشنهاد بده",
            clientMessageId = stableClientId
        )
        assertTrue(errReply.isError)
        assertEquals(AssistantSystemStatus.ERROR, manager.systemStatus.value)
        assertEquals(1, historyRepository.getAllMessages(convId).count { it.isFromUser })

        // Retry with same clientMessageId -> succeeds without creating a duplicate user message
        shouldFail = false
        val okReply = manager.sendMessage(
            conversationId = convId,
            userMessage = "یک برنامه تمرینی پیشنهاد بده",
            clientMessageId = stableClientId
        )
        assertFalse(okReply.isError)
        assertEquals("پاسخ موفق پس از تلاش مجدد", okReply.text)
        assertEquals(AssistantSystemStatus.SUCCESS, manager.systemStatus.value)

        val allMsgs = historyRepository.getAllMessages(convId)
        assertEquals(1, allMsgs.count { it.isFromUser })
        assertEquals("SENT", allMsgs.first { it.isFromUser }.deliveryStatus)
    }

    @Test
    fun unavailableService_updatesAvailabilityManagerAndDisablesUiSendingWhileKeepingHistory() = runTest {
        val (manager, onlineFlow) = buildManager(isOnline = false, aiProvider = UnconfiguredAiProvider())
        val convId = manager.createConversation("آزمون قطعی")
        val snap = manager.availabilityState.value
        assertFalse(snap.isAvailable)
        assertEquals(AiAvailabilityStatus.OFFLINE, snap.status)
        assertEquals(AssistantSystemStatus.UNAVAILABLE, manager.systemStatus.value)

        // Attempting to send while unavailable does not fake AI output
        val blocked = manager.sendMessage(convId, "سلام")
        assertTrue(blocked.isError)
        assertEquals(AssistantSystemStatus.UNAVAILABLE, manager.systemStatus.value)
        assertEquals(0, historyRepository.getAllMessages(convId).size)

        // Flip online but provider still unconfigured -> UNCONFIGURED
        onlineFlow.value = true
        val refreshed = manager.refreshAvailability()
        assertFalse(refreshed.isAvailable)
        assertEquals(AiAvailabilityStatus.UNCONFIGURED, refreshed.status)

        // UI checks: history stays visible, unavailable banner & retry shown, send disabled
        val existingHistory = listOf(
            AssistantMessageEntity(id = 1L, sessionId = convId, text = "پیام قبلی من", isFromUser = true),
            AssistantMessageEntity(id = 2L, sessionId = convId, text = "پاسخ قبلی دستیار", isFromUser = false)
        )
        composeTestRule.setContent {
            PlanYarTheme {
                AssistantScreen(
                    messages = existingHistory,
                    isThinking = false,
                    isServiceAvailable = false,
                    availabilityMessage = refreshed.reasonMessage,
                    onSendMessage = {},
                    onClearHistory = {},
                    onBack = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("assistant_unavailable_banner").assertIsDisplayed()
        composeTestRule.onNodeWithTag("assistant_refresh_availability_button").assertIsDisplayed()
        composeTestRule.onNodeWithText("پیام قبلی من").assertIsDisplayed()
        composeTestRule.onNodeWithText("پاسخ قبلی دستیار").assertIsDisplayed()
        composeTestRule.onNodeWithTag("assistant_input_field").assertIsNotEnabled()
    }

    @Test
    fun assistantHeader_removesRedMarkedToolbarControlsAndKeepsRemainingControls() {
        composeTestRule.setContent {
            PlanYarTheme {
                AssistantScreen(
                    messages = listOf(
                        AssistantMessageEntity(id = 1L, sessionId = 1L, text = "سلام", isFromUser = true)
                    ),
                    isThinking = false,
                    isSheetMode = true,
                    isExpanded = false,
                    onToggleExpand = {},
                    onSendMessage = {},
                    onClearHistory = {},
                    onBack = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("assistant_review_button").assertDoesNotExist()
        composeTestRule.onNodeWithTag("assistant_personality_button").assertDoesNotExist()
        composeTestRule.onNodeWithTag("assistant_memory_button").assertDoesNotExist()
        composeTestRule.onNodeWithTag("assistant_new_chat_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("assistant_sessions_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("subscreen_back_button").assertIsDisplayed()
    }

    @Test
    fun navigationDrawer_removesRedMarkedItemsAndKeepsGuideClickable() {
        var guideClicked = false
        composeTestRule.setContent {
            PlanYarTheme {
                PlanYarDrawerSheet(
                    userName = "مجتبی",
                    userBio = "کاربر فعال همراه تک1",
                    onClose = {},
                    onUpdateProfile = { _, _ -> },
                    onOpenRoutines = {},
                    onOpenAssistant = {},
                    onOpenOfflineAiSetup = {},
                    onOpenStats = {},
                    onOpenCategories = {},
                    onOpenThemeCustomization = {},
                    onOpenGuide = { guideClicked = true },
                    onOpenAbout = {},
                    onOpenSettings = {},
                    onExitApp = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("drawer_offline_ai_setup").assertDoesNotExist()
        composeTestRule.onNodeWithTag("drawer_about").assertDoesNotExist()
        composeTestRule.onNodeWithText("راه‌اندازی هوش مصنوعی آفلاین").assertDoesNotExist()
        composeTestRule.onNodeWithText("درباره همراه تک1 و حریم خصوصی").assertDoesNotExist()
        composeTestRule.onNodeWithTag("drawer_guide")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertTrue(guideClicked)
    }

    @Test
    fun appGuideScreen_displaysEmptyContentAndWorkingBackButton() {
        var backClicked = false
        composeTestRule.setContent {
            PlanYarTheme {
                AppGuideScreen(onBack = { backClicked = true })
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("app_guide_screen").assertIsDisplayed()
        composeTestRule.onNodeWithTag("app_guide_empty_content").assertIsDisplayed()
        composeTestRule.onNodeWithText("راهنمای برنامه").assertDoesNotExist()
        composeTestRule.onNodeWithTag("subscreen_back_button").assertIsDisplayed().performClick()
        assertTrue(backClicked)
    }
}
