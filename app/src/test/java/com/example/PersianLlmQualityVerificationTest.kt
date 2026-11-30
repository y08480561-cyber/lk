package com.example

import android.app.AlarmManager
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.entity.AssistantMessageEntity
import com.example.data.preferences.AssistantPersonality
import com.example.data.repository.PlannerRepository
import com.example.data.repository.RoomConversationHistoryRepository
import com.example.domain.assistant.AssistantPromptInput
import com.example.domain.assistant.ContextManager
import com.example.domain.assistant.ConversationEngine
import com.example.domain.assistant.ConversationMemory
import com.example.domain.assistant.DailyReviewEngine
import com.example.domain.assistant.ErrorHandler
import com.example.domain.assistant.GenerationDiagnosticSnapshot
import com.example.domain.assistant.GenerationSettings
import com.example.domain.assistant.GenerationStopReason
import com.example.domain.assistant.GoalManagementEngine
import com.example.domain.assistant.HabitEngine
import com.example.domain.assistant.IntentDetectionEngine
import com.example.domain.assistant.LiteRtTurn
import com.example.domain.assistant.LocalLLMEngine
import com.example.domain.assistant.LocalLiteRtAiProvider
import com.example.domain.assistant.LocalOutputQualityGuard
import com.example.domain.assistant.MemoryContext
import com.example.domain.assistant.MemoryManager
import com.example.domain.assistant.PlanningEngine
import com.example.domain.assistant.PromptManager
import com.example.domain.assistant.RecommendationEngine
import com.example.domain.assistant.ResponseGenerator
import com.example.domain.assistant.SecretRedactor
import com.example.domain.assistant.TaskManagementEngine
import com.example.domain.assistant.ToolExecutionResult
import com.example.domain.assistant.ToolRouter
import com.example.domain.assistant.WeeklyReviewEngine
import com.example.notifications.ReminderScheduler
import com.example.utilities.JalaliCalendar
import com.example.utilities.ServiceAvailabilityProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PersianLlmQualityVerificationTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repository: PlannerRepository
    private lateinit var historyRepository: RoomConversationHistoryRepository
    private lateinit var reminderScheduler: ReminderScheduler
    private lateinit var localEngine: LocalLLMEngine
    private lateinit var toolRouter: ToolRouter
    private val promptManager = PromptManager()

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, LocalLLMEngine.MODEL_FILE_NAME).delete()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = PlannerRepository(db)
        historyRepository = RoomConversationHistoryRepository(db)
        reminderScheduler = ReminderScheduler(context)
        localEngine = LocalLLMEngine(context)
        toolRouter = ToolRouter(repository, reminderScheduler)
    }

    @After
    fun tearDown() {
        localEngine.close()
        File(context.filesDir, LocalLLMEngine.MODEL_FILE_NAME).delete()
        db.close()
    }

    @Test
    fun promptManager_buildLiteRtRequest_forGeneralQuestions_isConciseAndTagFree() = runTest {
        val memoryManager = MemoryManager(repository)
        val convMemory = ConversationMemory(historyRepository)
        val contextManager = ContextManager(repository, memoryManager, convMemory)
        val sessionId = memoryManager.getOrCreateDefaultSession()

        val questions = listOf(
            "سلام",
            "تو چه کارهایی می‌توانی انجام دهی؟",
            "پایتخت ایران کجاست؟",
            "چرا آسمان آبی است؟",
            "تفاوت هوش مصنوعی و یادگیری ماشین چیست؟"
        )

        questions.forEach { q ->
            val memCtx = contextManager.buildContext(q, userName = null, sessionId = sessionId)
            val request = promptManager.buildLiteRtRequest(
                prompt = AssistantPromptInput(
                    question = q,
                    context = memCtx,
                    toolResult = null,
                    instructions = "",
                    detectedLanguage = "fa",
                    personality = AssistantPersonality.MOTIVATIONAL
                ),
                displayName = null
            )

            assertTrue(
                "System instruction too long (${request.systemInstruction.length}) for '$q'",
                request.systemInstruction.length < 550
            )
            assertFalse(request.systemInstruction.contains("<start_of_turn>"))
            assertFalse(request.systemInstruction.contains("<end_of_turn>"))
            assertFalse(request.systemInstruction.contains("<bos>"))
            assertFalse(request.systemInstruction.contains("<eos>"))
            assertFalse(request.systemInstruction.contains("هیچ هدفی ثبت نشده"))
            assertFalse(request.currentUserMessage.contains("عملیات پایگاه‌داده‌ای"))
            assertEquals(q, request.currentUserMessage)
            assertEquals("single-turn", request.sessionType)
        }
    }

    @Test
    fun promptManager_buildLiteRtRequest_forEmptyCalendar8AmSchedule_framesScheduleClearly() = runTest {
        val memoryManager = MemoryManager(repository)
        val convMemory = ConversationMemory(historyRepository)
        val contextManager = ContextManager(repository, memoryManager, convMemory)
        val planningEngine = PlanningEngine(repository)
        val sessionId = memoryManager.getOrCreateDefaultSession()

        val question = "برای فردا یک برنامه روزانه از ساعت ۸ صبح تنظیم کن."
        val toolResult = planningEngine.buildDailyPlan(
            memories = emptyList(),
            isLightPlan = false,
            availableMinutesParam = null,
            targetDayOffset = 1L
        )
        assertEquals("SCHEDULE", toolResult.actionTag)
        assertNull(toolResult.pendingConfirmationType)

        val memCtx = contextManager.buildContext(question, userName = null, sessionId = sessionId)
        val request = promptManager.buildLiteRtRequest(
            prompt = AssistantPromptInput(
                question = question,
                context = memCtx,
                toolResult = toolResult,
                instructions = "",
                detectedLanguage = "fa",
                personality = AssistantPersonality.CONCISE
            ),
            displayName = null
        )

        assertTrue(request.currentUserMessage.contains(question))
        assertTrue(request.currentUserMessage.contains("برنامه پیشنهادی"))
        assertFalse(request.systemInstruction.contains("هیچ هدفی ثبت نشده"))
        assertFalse(request.systemInstruction.contains("روتینی ثبت نشده"))
    }

    @Test
    fun threeTurnConversation_preservesNameFactAndValidAlternatingHistory() = runTest {
        val memoryManager = MemoryManager(repository)
        val convMemory = ConversationMemory(historyRepository)
        val contextManager = ContextManager(repository, memoryManager, convMemory)
        val sessionId = memoryManager.createNewSession("تست سه‌نوبتی")

        // Turn 1: User introduces name
        val turn1User = "نام من علی است"
        memoryManager.recordUserMessageIfPending(turn1User, sessionId)
        convMemory.ingestMessage(sessionId, turn1User, isFromUser = true)
        val turn1Bot = "خوشوقتم علی جان! چطور می‌توانم امروز کمکت کنم؟"
        memoryManager.saveAssistantTurn(sessionId, "", turn1Bot)
        convMemory.ingestMessage(sessionId, turn1Bot, isFromUser = false)

        // Turn 2: Name recall question builds clean multi-turn request with fact + history
        val turn2User = "اسم من چیست؟"
        memoryManager.recordUserMessageIfPending(turn2User, sessionId)
        convMemory.ingestMessage(sessionId, turn2User, isFromUser = true)
        val ctx2 = contextManager.buildContext(turn2User, userName = null, sessionId = sessionId)
        val req2 = promptManager.buildLiteRtRequest(
            prompt = AssistantPromptInput(
                question = turn2User,
                context = ctx2,
                toolResult = null,
                instructions = "",
                detectedLanguage = "fa"
            ),
            displayName = null
        )

        assertEquals("علی", ctx2.conversationFacts["user_name"])
        assertTrue(req2.systemInstruction.contains("نام کاربر: علی"))
        assertEquals(2, req2.historyTurns.size)
        assertTrue(req2.historyTurns[0].isFromUser)
        assertEquals(turn1User, req2.historyTurns[0].text)
        assertFalse(req2.historyTurns[1].isFromUser)
        assertEquals(turn1Bot, req2.historyTurns[1].text)
        assertEquals(turn2User, req2.currentUserMessage)

        val turn2Bot = "اسم شما علی است."
        memoryManager.saveAssistantTurn(sessionId, "", turn2Bot)
        convMemory.ingestMessage(sessionId, turn2Bot, isFromUser = false)

        // Turn 3: Today's plan request carries budgeted alternating history & preserves name
        val turn3User = "یک برنامه برای امروز پیشنهاد بده."
        val ctx3 = contextManager.buildContext(turn3User, userName = null, sessionId = sessionId)
        val req3 = promptManager.buildLiteRtRequest(
            prompt = AssistantPromptInput(
                question = turn3User,
                context = ctx3,
                toolResult = ToolExecutionResult(
                    executed = true,
                    actionTag = "SCHEDULE",
                    summaryText = "برای این روز هنوز کاری ثبت نشده است."
                ),
                instructions = "",
                detectedLanguage = "fa"
            ),
            displayName = null
        )

        assertTrue(req3.systemInstruction.contains("نام کاربر: علی"))
        assertEquals(4, req3.historyTurns.size)
        for (i in req3.historyTurns.indices) {
            assertEquals(i % 2 == 0, req3.historyTurns[i].isFromUser)
        }
        assertTrue(req3.estimatedTotalChars < 1600)
    }

    @Test
    fun outputQualityGuard_catchesBrokenPersianRepetition_andPreservesNaturalResponses() {
        // Real broken output reported on device
        val brokenOutput =
            "من بپرسم که این‌گونه به این‌گونه برنامه‌ریزی از این‌گونه عملیات است " +
                "و این‌گونه عملیات به این‌گونه عملیات است و این‌گونه عملیات به این‌گونه عملیات است."
        val brokenAnalysis = LocalOutputQualityGuard.detectAbnormalRepetition(brokenOutput)
        assertTrue(brokenAnalysis.isAbnormal)
        assertNull(
            LocalOutputQualityGuard.extractCoherentPrefixOrNull(
                brokenOutput,
                brokenAnalysis.loopStartCharIndex
            )
        )

        // ResponseGenerator.validate must reject pure repetition instead of leaking or faking output
        val responseGen = ResponseGenerator(LocalLiteRtAiProvider(localEngine), promptManager, ErrorHandler())
        val validatedBroken = responseGen.validate(
            brokenOutput,
            AssistantPromptInput(
                question = "چرا آسمان آبی است؟",
                context = MemoryContext(
                    userName = null,
                    todayJalali = JalaliCalendar.formatEpochDayWithWeekday(JalaliCalendar.todayEpochDay()),
                    recentConversation = emptyList(),
                    appSnapshotSummary = ""
                ),
                toolResult = null,
                instructions = ""
            )
        )
        assertEquals("", validatedBroken)

        // Coherent prefix + trailing loop trims only trailing loop
        val partialLoop =
            "پایتخت ایران شهر تهران است و مرکز اداری کشور محسوب می‌شود. " +
                "و این‌گونه عملیات است و این‌گونه عملیات است و این‌گونه عملیات است."
        val partialAnalysis = LocalOutputQualityGuard.detectAbnormalRepetition(partialLoop)
        assertTrue(partialAnalysis.isAbnormal)
        val recoveredPrefix = LocalOutputQualityGuard.extractCoherentPrefixOrNull(
            partialLoop,
            partialAnalysis.loopStartCharIndex
        )
        assertEquals("پایتخت ایران شهر تهران است و مرکز اداری کشور محسوب می‌شود.", recoveredPrefix)

        // Control tag stripping
        assertEquals(
            "سلام! چطور می‌توانم کمکتان کنم؟",
            LocalOutputQualityGuard.sanitizeModelOutput(
                "<start_of_turn>model\nدستیار: سلام! چطور می‌توانم کمکتان کنم؟<end_of_turn><eos>"
            )
        )

        // Valid multi-sentence Persian answers must NEVER trigger false positives
        val validSkyAnswer =
            "آسمان در روز آبی به نظر می‌رسد چون نور سفید خورشید هنگام ورود به جو زمین با مولکول‌های هوا برخورد می‌کند. " +
                "طول‌موج‌های کوتاه‌تر مانند آبی خیلی بیشتر از رنگ‌های قرمز پراکنده می‌شوند و به همین دلیل کل آسمان آبی دیده می‌شود."
        assertFalse(LocalOutputQualityGuard.detectAbnormalRepetition(validSkyAnswer).isAbnormal)

        // Turn normalization collapses consecutive same-role turns and drops leading model turn
        val normalizedTurns = LocalOutputQualityGuard.normalizeAlternatingTurns(
            listOf(
                LiteRtTurn(isFromUser = false, text = "leading model"),
                LiteRtTurn(isFromUser = true, text = "سلام"),
                LiteRtTurn(isFromUser = true, text = "خوبی؟"),
                LiteRtTurn(isFromUser = false, text = "سلام، خوبم!")
            )
        )
        assertEquals(2, normalizedTurns.size)
        assertTrue(normalizedTurns[0].isFromUser)
        assertEquals("سلام\nخوبی؟", normalizedTurns[0].text)
        assertFalse(normalizedTurns[1].isFromUser)
    }

    @Test
    fun conversationEngine_tomorrow9AmExerciseReminder_createsRoomReminderAndSchedulesAlarm() = runTest {
        val convMemory = ConversationMemory(historyRepository)
        val memoryManager = MemoryManager(repository)
        val contextManager = ContextManager(repository, memoryManager, convMemory)
        val aiProvider = LocalLiteRtAiProvider(localEngine)
        val availProvider = object : ServiceAvailabilityProvider {
            override val isAvailable: StateFlow<Boolean> = MutableStateFlow(false)
            override fun refresh(): Boolean = false
        }
        val engine = ConversationEngine(
            memoryManager = memoryManager,
            contextManager = contextManager,
            intentEngine = IntentDetectionEngine(aiProvider),
            planningEngine = PlanningEngine(repository),
            taskEngine = TaskManagementEngine(repository, reminderScheduler),
            habitEngine = HabitEngine(repository),
            goalEngine = GoalManagementEngine(repository),
            dailyReviewEngine = DailyReviewEngine(repository),
            weeklyReviewEngine = WeeklyReviewEngine(repository),
            recommendationEngine = RecommendationEngine(repository),
            responseGenerator = ResponseGenerator(aiProvider, promptManager, ErrorHandler()),
            availabilityProvider = availProvider,
            toolRouter = toolRouter,
            localLLMEngine = localEngine
        )

        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val shadowAlarmManager = Shadows.shadowOf(alarmManager)

        val sessionId = memoryManager.getOrCreateDefaultSession()
        val reply = engine.processMessage(
            userMessage = "برای فردا ساعت ۹ صبح یادآوری کن ورزش کنم",
            sessionId = sessionId
        )

        assertFalse(reply.isError)
        assertEquals("CREATE_REMINDER", reply.actionTag)
        val reminders = repository.getAllRemindersOnce()
        assertEquals(1, reminders.size)
        val saved = reminders.first()
        assertEquals("ورزش کنم", saved.title)
        assertEquals(9, saved.hour)
        assertEquals(0, saved.minute)
        assertEquals(JalaliCalendar.todayEpochDay() + 1L, saved.epochDay)
        assertTrue(shadowAlarmManager.scheduledAlarms.isNotEmpty())
    }

    @Test
    fun intentDetectionEngine_routesGeneralQuestionsWithoutToolAndReminderWithTool() = runTest {
        val intentEngine = IntentDetectionEngine(LocalLiteRtAiProvider(localEngine))

        val greeting = intentEngine.detect("سلام", null, allowRemoteModel = false)
        assertFalse(greeting.requiresTool)

        val cap = intentEngine.detect("تو چه کارهایی می‌توانی انجام دهی؟", null, allowRemoteModel = false)
        assertFalse(cap.requiresTool)

        val iranCapital = intentEngine.detect("پایتخت ایران کجاست؟", null, allowRemoteModel = false)
        assertFalse(iranCapital.requiresTool)
        assertEquals("GENERAL_CHAT", iranCapital.intentType)

        val sky = intentEngine.detect("چرا آسمان آبی است؟", null, allowRemoteModel = false)
        assertFalse(sky.requiresTool)

        val aiVsMl = intentEngine.detect("تفاوت هوش مصنوعی و یادگیری ماشین چیست؟", null, allowRemoteModel = false)
        assertFalse(aiVsMl.requiresTool)

        val exerciseReminder = intentEngine.detect(
            "برای فردا ساعت ۹ صبح یادآوری کن ورزش کنم",
            null,
            allowRemoteModel = false
        )
        assertTrue(exerciseReminder.requiresTool)
        assertEquals("CREATE_REMINDER", exerciseReminder.tool)
    }

    @Test
    fun decodingSettingsAndDiagnostics_haveAntiRepetitionDefaults_andRedactSecrets() {
        val defaults = GenerationSettings()
        assertEquals(0.65, defaults.temperature, 0.001)
        assertEquals(40, defaults.topK)
        assertEquals(0.90, defaults.topP, 0.001)
        assertEquals(1.12f, defaults.repetitionPenalty, 0.001f)
        assertEquals(4, defaults.noRepeatNgramSize)
        assertEquals(320, defaults.maxOutputTokens)

        val redacted = SecretRedactor.redact("Authorization: Bearer hf_secretToken1234567890")
        assertFalse(redacted.contains("hf_secretToken1234567890"))

        val snapshot = GenerationDiagnosticSnapshot(
            timestampMs = 1L,
            inputPreviewSafe = redacted,
            inputLengthChars = 120,
            sessionMode = "multi-turn (2 turns)",
            backendUsed = "CPU (4 threads)",
            modelMaxContextTokens = 2048,
            temperature = defaults.temperature,
            topK = defaults.topK,
            topP = defaults.topP,
            maxOutputTokens = defaults.maxOutputTokens,
            repetitionPenalty = defaults.repetitionPenalty,
            noRepeatNgramSize = defaults.noRepeatNgramSize,
            promptTokenCount = 48,
            outputTokenCount = 64,
            outputCharCount = 190,
            stopReason = GenerationStopReason.COMPLETED,
            latencyMs = 820L,
            abnormalRepetitionDetected = false
        )
        val report = snapshot.toCompactReport()
        assertTrue(report.contains("session=multi-turn (2 turns)"))
        assertTrue(report.contains("repPen=1.12"))
        assertTrue(report.contains("ngram=4"))
        assertTrue(report.contains("stop=COMPLETED"))
        assertFalse(report.contains("hf_secretToken1234567890"))
    }

    @Test
    fun masterConversationalIntelligence_promptsAreCleanAndRoleAware() = runTest {
        val memoryManager = MemoryManager(repository)
        val convMemory = ConversationMemory(historyRepository)
        val contextManager = ContextManager(repository, memoryManager, convMemory)
        val sessionId = memoryManager.getOrCreateDefaultSession()

        val testPrompts = listOf("سلام", "یا حیدر", "تو کی هستی؟", "چرا آسمان آبی است؟", "حس خوبی ندارم.")
        testPrompts.forEach { q ->
            val memCtx = contextManager.buildContext(q, userName = null, sessionId = sessionId)
            val request = promptManager.buildLiteRtRequest(
                prompt = AssistantPromptInput(
                    question = q,
                    context = memCtx,
                    toolResult = null,
                    instructions = "",
                    detectedLanguage = "fa",
                    personality = AssistantPersonality.MOTIVATIONAL
                ),
                displayName = null
            )
            assertNotNull(request.systemInstruction)
            assertTrue(request.systemInstruction.contains("TAK1 AI"))
            assertFalse(request.systemInstruction.contains("میخواهم از شما بپرسم تا مطمئن باشم"))
            assertEquals(q, request.currentUserMessage)
        }
    }
}
