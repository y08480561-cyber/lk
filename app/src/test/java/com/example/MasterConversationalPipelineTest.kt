package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.repository.PlannerRepository
import com.example.data.repository.RoomConversationHistoryRepository
import com.example.domain.assistant.AIAvailabilityManager
import com.example.domain.assistant.AIEngine
import com.example.domain.assistant.AIProvider
import com.example.domain.assistant.AiAvailabilityStatus
import com.example.domain.assistant.AiInferenceResult
import com.example.domain.assistant.AssistantPromptInput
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
import com.example.domain.assistant.LiteRtPromptRequest
import com.example.domain.assistant.LiveModelEvaluationSuite
import com.example.domain.assistant.LocalLLMEngine
import com.example.domain.assistant.LocalOutputQualityGuard
import com.example.domain.assistant.MemoryContext
import com.example.domain.assistant.MemoryManager
import com.example.domain.assistant.MessageManager
import com.example.domain.assistant.PlanningEngine
import com.example.domain.assistant.PromptManager
import com.example.domain.assistant.RecommendationEngine
import com.example.domain.assistant.ResponseGenerator
import com.example.domain.assistant.TaskManagementEngine
import com.example.domain.assistant.UnconfiguredAiProvider
import com.example.domain.assistant.WeeklyReviewEngine
import com.example.notifications.ReminderScheduler
import com.example.presentation.PlannerViewModel
import com.example.utilities.JalaliCalendar
import com.example.utilities.ServiceAvailabilityProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Automated JVM / Robolectric verification suite using an explicit deterministic FakeAiProvider
 * and in-memory Room DB to test the entire conversational pipeline end-to-end.
 *
 * Note: Real on-device Gemma 4 E2B-it LiteRT-LM weights cannot execute in this headless JVM environment;
 * live on-device checks live in LiveModelEvaluationSuite.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MasterConversationalPipelineTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repository: PlannerRepository
    private lateinit var historyRepository: RoomConversationHistoryRepository

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = PlannerRepository(db)
        historyRepository = RoomConversationHistoryRepository(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private class DeterministicFakeAiProvider(
        private val responder: suspend (String) -> AiInferenceResult = { prompt ->
            AiInferenceResult.Success("پاسخ آزمایشی برای: ${prompt.take(30)}")
        }
    ) : AIProvider {
        val capturedPrompts = mutableListOf<String>()
        override val providerName: String = "FakeAiProvider"
        override val isConfigured: Boolean = true
        override suspend fun detectStructuredIntent(prompt: String): String? = null
        override suspend fun generateReply(prompt: String): String {
            return when (val res = generateReplyDetailed(prompt)) {
                is AiInferenceResult.Success -> res.text
                else -> ""
            }
        }

        override suspend fun generateReplyDetailed(prompt: String): AiInferenceResult {
            capturedPrompts.add(prompt)
            return responder(prompt)
        }
    }

    private fun buildPipeline(
        aiProvider: AIProvider,
        online: MutableStateFlow<Boolean> = MutableStateFlow(true)
    ): Triple<ConversationManager, ConversationEngine, ContextManager> {
        val availProvider = object : ServiceAvailabilityProvider {
            override val isAvailable: StateFlow<Boolean> = online
            override fun refresh(): Boolean = online.value
        }
        val errorHandler = ErrorHandler()
        val promptManager = PromptManager()
        val availabilityManager = AIAvailabilityManager(availProvider, aiProvider)
        val aiEngine = AIEngine(aiProvider, availabilityManager, errorHandler)
        val convMemory = ConversationMemory(historyRepository)
        val messageManager = MessageManager(historyRepository, convMemory)
        val memoryManager = MemoryManager(repository)
        val contextManager = ContextManager(repository, memoryManager, convMemory)
        val responseGenerator = ResponseGenerator(aiProvider, promptManager, errorHandler, aiEngine)
        val engine = ConversationEngine(
            memoryManager = memoryManager,
            contextManager = contextManager,
            intentEngine = IntentDetectionEngine(aiProvider),
            planningEngine = PlanningEngine(repository),
            taskEngine = TaskManagementEngine(repository, null),
            habitEngine = HabitEngine(repository),
            goalEngine = GoalManagementEngine(repository),
            dailyReviewEngine = DailyReviewEngine(repository),
            weeklyReviewEngine = WeeklyReviewEngine(repository),
            recommendationEngine = RecommendationEngine(repository),
            responseGenerator = responseGenerator,
            availabilityProvider = availProvider
        )
        val manager = ConversationManager(
            historyRepository = historyRepository,
            messageManager = messageManager,
            conversationMemory = convMemory,
            contextManager = contextManager,
            conversationEngine = engine,
            availabilityManager = availabilityManager,
            errorHandler = errorHandler
        )
        return Triple(manager, engine, contextManager)
    }

    @Test
    fun intentDetection_preventsAllFalsePositivePlannerRouting_andHandlesGreetingsAndTraps() = runTest {
        val intentEngine = IntentDetectionEngine(UnconfiguredAiProvider())

        // Casual greetings & cultural expressions (Tests A, F)
        listOf("سلام", "چخبر؟", "چه خبر؟", "خوبی؟", "یا حیدر", "مرسی", "ممنون").forEach { msg ->
            val res = intentEngine.detect(msg, null, false)
            assertEquals("Expected GREETING for '$msg'", "GREETING", res.intentType)
            assertFalse("Unexpected tool for '$msg'", res.requiresTool)
            assertNull(res.tool)
        }

        // General / Tech / Math / Ambiguous / False-positive planner traps (Tests B, D, E, F)
        val nonToolInputs = listOf(
            "چی؟",
            "من",
            "80",
            "ساعت چنده؟",
            "حالم خوب نیست",
            "۵ تا سیب داشتم، ۲ تاش رو خوردم. چند تا مونده؟",
            "پایتخت ایران کجاست؟",
            "چرا آسمان آبی است؟",
            "Kotlin چیست؟",
            "پیشرفت هوش مصنوعی چیست؟",
            "حذف فایل در ویندوز چطوره؟",
            "امروز حوصله ندارم و وقت ندارم",
            "حافظه رم چیست؟",
            "تست انجام شد",
            "کد من کار نمی‌کند",
            "ویرایش عکس با فتوشاپ"
        )
        nonToolInputs.forEach { msg ->
            val res = intentEngine.detect(msg, null, false)
            assertFalse("False-positive tool ${res.tool} for '$msg'", res.requiresTool)
            assertNull("Expected null tool for '$msg'", res.tool)
        }

        // Genuine planner CRUD MUST still route accurately
        assertEquals("DELETE_TASK", intentEngine.detect("وظیفه ورزش را حذف کن", null, false).tool)
        assertEquals("CREATE_REMINDER", intentEngine.detect("ساعت ۱۸:۳۰ یادآور مطالعه کتاب بذار", null, false).tool)
        assertEquals("DELETE_REMINDER", intentEngine.detect("یادآور مطالعه کتاب را حذف کن", null, false).tool)
        assertEquals("HABIT_REPORT", intentEngine.detect("تحلیل عادت‌های من را بده", null, false).tool)
        assertEquals("QUERY_SUMMARY", intentEngine.detect("خلاصه عملکرد و پیشنهاد بده", null, false).tool)
        assertEquals("QUERY_HIGH_PRIORITY", intentEngine.detect("اولویت بالا", null, false).tool)
        assertEquals("SAVE_MEMORY", intentEngine.detect("من معمولاً ساعت ۱۱ می‌خوابم", null, false).tool)
    }

    @Test
    fun contextAndTopicResolution_handlesMultiTurnFollowUp_andResetsOnStandaloneQuestions() = runTest {
        val fakeProvider = DeterministicFakeAiProvider { prompt ->
            when {
                prompt.contains("از کجا شروع کنم؟") ->
                    AiInferenceResult.Success("برای شروع برنامه‌نویسی اندروید با کاتلین و جتپک کامپوز پیش برو.")
                prompt.contains("پایتخت ایران کجاست؟") ->
                    AiInferenceResult.Success("پایتخت ایران تهران است.")
                else -> AiInferenceResult.Success("لطفاً توضیح بیشتری بده تا دقیق‌تر راهنمایی کنم.")
            }
        }
        val (manager, _, _) = buildPipeline(fakeProvider)
        val sessionId = manager.createConversation("مسیر یادگیری")

        // Turn 1 -> Turn 2 -> Turn 3 (Test C: "برنامه‌نویسی" -> "اندروید." -> "از کجا شروع کنم؟")
        manager.sendMessage(sessionId, "برنامه‌نویسی")
        manager.sendMessage(sessionId, "اندروید.")
        val reply3 = manager.sendMessage(sessionId, "از کجا شروع کنم؟")
        assertFalse(reply3.isError)
        assertTrue(reply3.text.contains("اندروید"))

        val thirdPrompt = fakeProvider.capturedPrompts[2]
        assertTrue(thirdPrompt.contains("برنامه‌نویسی"))
        assertTrue(thirdPrompt.contains("اندروید."))

        // Turn 4: Standalone unrelated question MUST replace stale activeTopic rather than stay stuck on اندروید
        val reply4 = manager.sendMessage(sessionId, "پایتخت ایران کجاست؟")
        assertFalse(reply4.isError)
        assertEquals("پایتخت ایران تهران است.", reply4.text)
        val snapAfterStandalone = manager.conversationMemory.getSnapshot(sessionId)
        assertEquals("پایتخت ایران کجاست؟", snapAfterStandalone.activeTopic)
    }

    @Test
    fun contextManager_doesNotDeleteEarlierRepeatedUserTurns() = runTest {
        val fakeProvider = DeterministicFakeAiProvider()
        val (manager, _, contextManager) = buildPipeline(fakeProvider)
        val sessionId = manager.createConversation("تست پیام تکراری")

        // User asks "چرا؟" on Turn 1, bot replies, then user asks "چرا؟" again on Turn 2
        manager.sendMessage(sessionId, "آسمان آبی است")
        manager.sendMessage(sessionId, "چرا؟")

        // Persist a second identical "چرا؟" as current turn and build context
        manager.messageManager.saveUserMessageOnce(sessionId, "چرا؟", "repeat-key-2")
        val ctx = contextManager.buildContext("چرا؟", userName = null, sessionId = sessionId)

        // Earlier "چرا؟" turn MUST remain in recentConversation; only trailing current turn is dropped
        assertTrue(ctx.recentConversation.any { it.isFromUser && it.text == "چرا؟" })
        assertTrue(ctx.recentConversation.any { it.isFromUser && it.text == "آسمان آبی است" })
    }

    @Test
    fun responseGenerator_doesNotOverwriteValidShortQueryOutputs_orAppendCannedTemplates() {
        val fakeProvider = DeterministicFakeAiProvider()
        val promptManager = PromptManager()
        val generator = ResponseGenerator(fakeProvider, promptManager, ErrorHandler())
        val baseContext = MemoryContext(
            userName = null,
            todayJalali = JalaliCalendar.formatEpochDayWithWeekday(JalaliCalendar.todayEpochDay()),
            recentConversation = listOf(
                com.example.data.local.entity.AssistantMessageEntity(
                    sessionId = 1L,
                    text = "بله، بگو چطور کمکت کنم؟",
                    isFromUser = false
                )
            ),
            appSnapshotSummary = ""
        )

        // Valid short-query reply mentioning درصد/احتمال must NOT be overwritten
        val shortPrompt = AssistantPromptInput(
            question = "80",
            context = baseContext,
            toolResult = null,
            instructions = ""
        )
        val modelReply = "عدد ۸۰ یعنی ۸۰ درصد از مسیر را رفته‌ای یا نمره‌ات ۸۰ است؟"
        assertEquals(modelReply, generator.validate(modelReply, shortPrompt))

        // Verbatim reply must NOT get appended canned suffix
        val sameReplyPrompt = AssistantPromptInput(
            question = "تکرار",
            context = baseContext,
            toolResult = null,
            instructions = ""
        )
        assertEquals("بله، بگو چطور کمکت کنم؟", generator.validate("بله، بگو چطور کمکت کنم؟", sameReplyPrompt))
    }

    @Test
    fun streamingSanitizer_preservesSpacesAndNewlines_whileStrippingControlTags() {
        // Chunk boundaries with leading/trailing spaces and newlines MUST stay intact
        val c1 = LocalOutputQualityGuard.sanitizeStreamChunk("<start_of_turn>model\nدستیار: سلام", isStartOfStream = true)
        val c2 = LocalOutputQualityGuard.sanitizeStreamChunk(" دنیا", isStartOfStream = false)
        val c3 = LocalOutputQualityGuard.sanitizeStreamChunk("\nخط دوم<end_of_turn>", isStartOfStream = false)

        assertEquals("سلام", c1)
        assertEquals(" دنیا", c2)
        assertEquals("\nخط دوم", c3)
        assertEquals("سلام دنیا\nخط دوم", c1 + c2 + c3)
    }

    @Test
    fun sessionIsolation_andSwitchClearsTransientStreamingAndErrorStates() = runTest {
        val fakeProvider = DeterministicFakeAiProvider { prompt ->
            if (prompt.contains("اسم من")) AiInferenceResult.Success("اسم شما مریم است.")
            else AiInferenceResult.Success("نام شما ثبت نشده است.")
        }
        val (manager, _, _) = buildPipeline(fakeProvider)

        val sessionA = manager.createConversation("گفتگو الف")
        val sessionB = manager.createConversation("گفتگو ب")

        manager.sendMessage(sessionA, "نام من مریم است")
        val ctxA = manager.contextManager.buildContext("تست", null, sessionA)
        val ctxB = manager.contextManager.buildContext("تست", null, sessionB)

        assertEquals("مریم", ctxA.conversationFacts["user_name"])
        assertNull(ctxB.conversationFacts["user_name"])

        // Clear UI transient state resets error/loading status cleanly
        manager.clearUiTransientState()
        assertNull(manager.streamingText.value)
        assertEquals(AssistantSystemStatus.IDLE, manager.systemStatus.value)
    }

    @Test
    fun explicitErrors_returnHonestErrorStates_withoutFakeSuccess() = runTest {
        val scenarios = listOf(
            AiInferenceResult.HttpError(401, "Unauthorized"),
            AiInferenceResult.HttpError(403, "Forbidden"),
            AiInferenceResult.HttpError(429, "Rate limit"),
            AiInferenceResult.HttpError(500, "Server error"),
            AiInferenceResult.EmptyResponse,
            AiInferenceResult.Timeout
        )

        scenarios.forEach { failure ->
            val provider = DeterministicFakeAiProvider { failure }
            val (manager, _, _) = buildPipeline(provider)
            val sId = manager.createConversation("خطا")
            val reply = manager.sendMessage(sId, "سلام")
            assertTrue("Expected error reply for $failure", reply.isError)
            assertEquals("FAILED", reply.deliveryStatus)
            assertEquals(AssistantSystemStatus.ERROR, manager.systemStatus.value)
        }

        // Offline state
        val onlineFlow = MutableStateFlow(false)
        val (offlineMgr, _, _) = buildPipeline(DeterministicFakeAiProvider(), online = onlineFlow)
        val sOffline = offlineMgr.createConversation("آفلاین")
        val offlineReply = offlineMgr.sendMessage(sOffline, "چرا آسمان آبی است؟")
        assertTrue(offlineReply.isError)
        assertEquals(AiAvailabilityStatus.OFFLINE, offlineMgr.availabilityState.value.status)
        assertEquals(AssistantSystemStatus.UNAVAILABLE, offlineMgr.systemStatus.value)
    }

    @Test
    fun plannerViewModel_blocksConcurrentSends_andCancelsCleanly() = runTest {
        val gate = CompletableDeferred<Unit>()
        val slowProvider = DeterministicFakeAiProvider {
            gate.await()
            AiInferenceResult.Success("پاسخ نهایی")
        }
        val (manager, engine, _) = buildPipeline(slowProvider)
        val availProvider = object : ServiceAvailabilityProvider {
            override val isAvailable: StateFlow<Boolean> = MutableStateFlow(true)
            override fun refresh(): Boolean = true
        }
        val vm = PlannerViewModel(
            repository = repository,
            preferencesRepository = UserPreferencesRepository(context),
            reminderScheduler = ReminderScheduler(context),
            conversationEngine = engine,
            availabilityProvider = availProvider,
            conversationManager = manager
        )
        val convId = manager.ensureDefaultConversation()

        vm.sendAssistantMessage("پیام اول")
        delay(50)
        assertTrue(vm.assistantUiState.value.isThinking)

        // Second rapid tap while thinking must be ignored (no concurrent duplicate send)
        vm.sendAssistantMessage("پیام دوم تکراری")
        delay(30)
        assertEquals(1, slowProvider.capturedPrompts.size)

        // Cancel stops thinking and clears transient state
        vm.cancelAssistantGeneration()
        delay(30)
        assertFalse(vm.assistantUiState.value.isThinking)
        assertNull(manager.streamingText.value)
        assertNotEquals(AssistantSystemStatus.LOADING, manager.systemStatus.value)
        assertTrue(convId > 0L)
        gate.complete(Unit)
    }

    @Test
    fun liveModelEvaluationSuite_reportsNotReadyHonestlyWithoutFakeOutputWhenWeightsAbsent() = runTest {
        val engine = LocalLLMEngine(context)
        try {
            assertTrue(LiveModelEvaluationSuite.standardPersianCases.size >= 12)
            val results = LiveModelEvaluationSuite.evaluateAgainstRealLocalEngine(engine)
            assertEquals(LiveModelEvaluationSuite.standardPersianCases.size, results.size)
            results.forEach { r ->
                assertFalse(r.passedStructuralChecks)
                assertNull(r.actualOutput)
                assertTrue(r.failureReasons.contains("ENGINE_NOT_READY"))
            }
        } finally {
            engine.close()
        }
    }
}
