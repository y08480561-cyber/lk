package com.example

import android.app.AlarmManager
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.repository.PlannerRepository
import com.example.data.repository.RoomConversationHistoryRepository
import com.example.domain.assistant.AiInferenceResult
import com.example.domain.assistant.ContextManager
import com.example.domain.assistant.ConversationEngine
import com.example.domain.assistant.ConversationMemory
import com.example.domain.assistant.DailyReviewEngine
import com.example.domain.assistant.DeviceMemorySnapshot
import com.example.domain.assistant.ErrorHandler
import com.example.domain.assistant.GoalManagementEngine
import com.example.domain.assistant.HabitEngine
import com.example.domain.assistant.IntentDetectionEngine
import com.example.domain.assistant.LocalLLMEngine
import com.example.domain.assistant.LocalLiteRtAiProvider
import com.example.domain.assistant.LocalOutputQualityGuard
import com.example.domain.assistant.MemoryManager
import com.example.domain.assistant.ModelStatus
import com.example.domain.assistant.action.Tak1ActionEngine
import com.example.domain.assistant.action.Tak1LiteRtToolBridge
import com.example.domain.assistant.PlanningEngine
import com.example.domain.assistant.PromptManager
import com.example.domain.assistant.RecommendationEngine
import com.example.domain.assistant.ResponseGenerator
import com.example.domain.assistant.TaskManagementEngine
import com.example.domain.assistant.ToolRouter
import com.example.domain.assistant.WeeklyReviewEngine
import com.example.notifications.ReminderScheduler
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
class LiteRTLocalEngineTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repository: PlannerRepository
    private lateinit var reminderScheduler: ReminderScheduler
    private lateinit var localEngine: LocalLLMEngine
    private lateinit var toolRouter: ToolRouter

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, LocalLLMEngine.MODEL_FILE_NAME).delete()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = PlannerRepository(db)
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
    fun localEngine_handlesMissingModelGracefully_withoutFakeReplies() = runTest {
        assertEquals("gemma-4-E2B-it.litertlm", LocalLLMEngine.MODEL_FILE_NAME)
        assertEquals("gemma-4-E2B-it.litertlm", LocalLLMEngine.MODEL_ASSET_NAME)
        val result = localEngine.initializeModel()
        assertEquals(ModelStatus.NOT_INSTALLED, result.status)
        assertTrue(result.message.contains("فایل مدل") || result.message.contains("دانلود نشده"))

        val genResult = localEngine.generate("پایتخت ژاپن چیست؟")
        assertTrue(genResult.contains("آماده نیست") || genResult.contains("نصب نشده"))
        assertFalse(genResult.contains("توکیو"))
    }

    @Test
    fun localEngine_rejectsZeroByteAndTruncatedModelFile() = runTest {
        val target = localEngine.modelFile
        target.writeBytes(ByteArray(0))
        assertEquals(ModelStatus.NOT_INSTALLED, localEngine.initializeModel().status)

        target.writeBytes(ByteArray(128))
        val smallResult = localEngine.initializeModel()
        assertEquals(ModelStatus.ERROR, smallResult.status)
        assertTrue(smallResult.message.contains("ناقص") || smallResult.message.contains("خراب"))
    }

    @Test
    fun localLiteRtAiProvider_reportsUnconfiguredWhenEngineNotReady() = runTest {
        val provider = LocalLiteRtAiProvider(localEngine)
        assertFalse(provider.isConfigured)
        assertEquals("LITERT_LM_LOCAL", provider.providerId)
        assertNull(provider.detectStructuredIntent("سلام"))
        assertEquals(AiInferenceResult.NotConfigured, provider.generateReplyDetailed("سلام"))
    }

    @Test
    fun toolRouter_createsReminderSchedulesAlarmManagerAndPersistsInRoom() = runTest {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val shadowAlarmManager = Shadows.shadowOf(alarmManager)

        val res = toolRouter.executeAction(
            "CREATE_REMINDER",
            mapOf("title" to "جلسه مهم", "hour" to 10, "minute" to 30, "days_offset" to 1)
        )
        assertTrue(res.executed)
        assertEquals("CREATE_REMINDER", res.actionTag)

        val reminders = repository.getAllRemindersOnce()
        assertEquals(1, reminders.size)
        assertEquals("جلسه مهم", reminders.first().title)
        assertEquals(10, reminders.first().hour)
        assertEquals(30, reminders.first().minute)
        assertTrue(shadowAlarmManager.scheduledAlarms.isNotEmpty())
    }

    @Test
    fun toolRouter_requiresExplicitTimeWhenFlagged_andNeverFakesSuccess() = runTest {
        val res = toolRouter.executeAction(
            "CREATE_REMINDER",
            mapOf("title" to "خرید نان", "require_explicit_time" to true)
        )
        assertFalse(res.executed)
        assertNull(res.actionTag)
        assertTrue(res.summaryText.contains("ساعت دقیق"))
        assertEquals(0, repository.getAllRemindersOnce().size)
    }

    @Test
    fun toolRouter_updatesListsAndDeletesReminderWithConfirmation() = runTest {
        val create = toolRouter.executeAction(
            "CREATE_REMINDER",
            mapOf("title" to "تماس با دکتر", "hour" to 14, "minute" to 0, "days_offset" to 0)
        )
        assertTrue(create.executed)

        val listRes = toolRouter.executeAction("LIST_REMINDERS", emptyMap())
        assertTrue(listRes.executed)
        assertTrue(listRes.summaryText.contains("تماس با دکتر"))

        val updateRes = toolRouter.executeAction(
            "UPDATE_REMINDER",
            mapOf("title" to "تماس با دکتر", "hour" to 17, "minute" to 15)
        )
        assertTrue(updateRes.executed)
        assertEquals(17, repository.getAllRemindersOnce().first().hour)
        assertEquals(15, repository.getAllRemindersOnce().first().minute)

        val deleteRequest = toolRouter.executeAction(
            "DELETE_REMINDER",
            mapOf("title" to "تماس با دکتر")
        )
        assertFalse(deleteRequest.executed)
        assertEquals("DELETE_REMINDER", deleteRequest.pendingConfirmationType)
        assertEquals(1, repository.getAllRemindersOnce().size)

        val deleteConfirm = toolRouter.executeAction(
            "DELETE_REMINDER",
            mapOf("reminder_id" to repository.getAllRemindersOnce().first().id, "confirmed" to true)
        )
        assertTrue(deleteConfirm.executed)
        assertEquals(0, repository.getAllRemindersOnce().size)
    }

    @Test
    fun toolRouter_parsesJsonToolCallsAndExecutesGoals() = runTest {
        val parsed = toolRouter.parseToolCallFromJson(
            """```json
            {"tool":"CREATE_GOAL","arguments":{"title":"یادگیری هوش مصنوعی","days":45}}
            ```"""
        )
        assertNotNull(parsed)
        val res = toolRouter.executeAction(parsed!!.action, parsed.arguments)
        assertTrue(res.executed)
        assertEquals("CREATE_GOAL", res.actionTag)

        val goals = repository.getGoalsOnce()
        assertEquals(1, goals.size)
        assertEquals("یادگیری هوش مصنوعی", goals.first().title)
    }

    @Test
    fun conversationEngine_handlesReminderCrudEndToEndThroughToolRouter() = runTest {
        val historyRepo = RoomConversationHistoryRepository(db)
        val convMemory = ConversationMemory(historyRepo)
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
            responseGenerator = ResponseGenerator(aiProvider, PromptManager(), ErrorHandler()),
            availabilityProvider = availProvider,
            toolRouter = toolRouter,
            localLLMEngine = localEngine
        )
        val sessionId = memoryManager.getOrCreateDefaultSession()

        val createMsg = engine.processMessage("ساعت ۱۸:۳۰ یادآور مطالعه کتاب بذار", sessionId = sessionId)
        assertEquals("CREATE_REMINDER", createMsg.actionTag)
        assertEquals(1, repository.getAllRemindersOnce().size)

        val listMsg = engine.processMessage("یادآورهای من را نشان بده", sessionId = sessionId)
        assertEquals("LIST_REMINDERS", listMsg.actionTag)
        assertTrue(listMsg.text.contains("مطالعه کتاب"))

        val deleteAsk = engine.processMessage("یادآور مطالعه کتاب را حذف کن", sessionId = sessionId)
        assertEquals("DELETE_REMINDER", deleteAsk.pendingActionType)
        assertEquals(1, repository.getAllRemindersOnce().size)

        val deleteConfirm = engine.processMessage("بله", sessionId = sessionId)
        assertEquals("REMINDER_DELETED", deleteConfirm.actionTag)
        assertEquals(0, repository.getAllRemindersOnce().size)
    }

    @Test
    fun localEngine_rejectsLoadWhenAvailableRamLow_andUnloadsOnMemoryPressure() = runTest {
        val lowRamEngine = LocalLLMEngine(
            context = context,
            minValidSizeBytes = 256L,
            memoryInfoProvider = {
                DeviceMemorySnapshot(
                    availableRamBytes = 400L * 1024L * 1024L,
                    totalRamBytes = 8L * 1024L * 1024L * 1024L,
                    isLowMemory = true
                )
            }
        )
        try {
            lowRamEngine.modelFile.writeBytes(ByteArray(512) { 0x1A })
            val initResult = lowRamEngine.initializeModel()
            assertEquals(ModelStatus.ERROR, initResult.status)
            assertTrue(initResult.message.contains("رم") || initResult.message.contains("RAM"))

            lowRamEngine.unloadForMemoryPressure("آزادسازی حافظه آزمایشی")
            assertEquals(ModelStatus.NOT_INSTALLED, lowRamEngine.status)
            assertFalse(lowRamEngine.isReady())
        } finally {
            lowRamEngine.close()
        }
    }

    @Test
    fun localOutputQualityGuard_stripsGemma4ThoughtTagsAndChannels() {
        val cleaned1 = LocalOutputQualityGuard.sanitizeModelOutput(
            "<|thought|>checking persian phrasing<|thought|>سلام! چطور می‌تونم کمکت کنم؟"
        )
        assertEquals("سلام! چطور می‌تونم کمکت کنم؟", cleaned1)

        val cleaned2 = LocalOutputQualityGuard.sanitizeModelOutput(
            "<thought>step 1: plan</thought>\nپاسخ نهایی به فارسی"
        )
        assertEquals("پاسخ نهایی به فارسی", cleaned2)

        val cleaned3 = LocalOutputQualityGuard.sanitizeModelOutput(
            "<|channel>thought\ninternal reasoning\n<channel|>سلام دنیا"
        )
        assertEquals("سلام دنیا", cleaned3)
    }

    @Test
    fun tak1LiteRtToolBridge_validatesToolCallsAndEnforcesRoomAndConfirmations() = runTest {
        assertTrue(Tak1LiteRtToolBridge.buildLiteRtToolProviders().size >= 7)
        assertNull(Tak1LiteRtToolBridge.resolveActionAndParams("drop_database_table", emptyMap()))

        val actionEngine = Tak1ActionEngine(
            repository = repository,
            goalEngine = GoalManagementEngine(repository),
            taskEngine = TaskManagementEngine(repository, reminderScheduler),
            habitEngine = HabitEngine(repository),
            planningEngine = PlanningEngine(repository),
            dailyReviewEngine = DailyReviewEngine(repository),
            weeklyReviewEngine = WeeklyReviewEngine(repository),
            recommendationEngine = RecommendationEngine(repository),
            memoryManager = MemoryManager(repository),
            toolRouter = toolRouter,
            appContext = context
        )
        val memMgr = MemoryManager(repository)
        val sessionId = memMgr.getOrCreateDefaultSession()
        val ctx = ContextManager(
            repository,
            memMgr,
            ConversationMemory(RoomConversationHistoryRepository(db))
        ).buildContext("سلام", null, sessionId)

        // 1. Valid goal creation through bridge -> Tak1ActionEngine -> Room
        val goalCall = Tak1LiteRtToolBridge.resolveActionAndParams(
            "create_goal",
            mapOf("title" to "پس‌انداز ۱۰ میلیون", "daysFromNow" to 90)
        )
        assertNotNull(goalCall)
        val goalRes = actionEngine.dispatch(
            rawAction = goalCall!!.first,
            params = goalCall.second,
            userMessage = "هدف پس‌انداز ۱۰ میلیون تا ۹۰ روز دیگه بساز",
            context = ctx,
            idempotencyKey = "bridge_goal_1"
        )
        assertNotNull(goalRes)
        assertTrue(goalRes!!.executed)
        assertEquals(1, repository.getGoalsOnce().size)
        assertEquals("پس‌انداز ۱۰ میلیون", repository.getGoalsOnce().first().title)

        // 2. Destructive action through bridge MUST trigger confirmation gate without premature deletion
        val taskCall = Tak1LiteRtToolBridge.resolveActionAndParams(
            "create_task",
            mapOf("title" to "تمرین روزانه", "daysFromNow" to 0)
        )!!
        val taskRes = actionEngine.dispatch(
            rawAction = taskCall.first,
            params = taskCall.second,
            userMessage = "برای امروز کار تمرین روزانه ثبت کن",
            context = ctx,
            idempotencyKey = "bridge_task_1"
        )!!
        assertTrue(taskRes.executed)
        assertEquals(1, repository.getAllActivitiesOnce().size)

        val deleteCall = Tak1LiteRtToolBridge.resolveActionAndParams(
            "execute_planner_action",
            mapOf("action" to "DELETE_TASK", "title" to "تمرین روزانه")
        )!!
        val deleteRes = actionEngine.dispatch(
            rawAction = deleteCall.first,
            params = deleteCall.second,
            userMessage = "تمرین روزانه رو حذف کن",
            context = ctx,
            idempotencyKey = "bridge_delete_1"
        )!!
        assertFalse(deleteRes.executed)
        assertEquals("DELETE_TASK", deleteRes.pendingConfirmationType)
        assertEquals(1, repository.getAllActivitiesOnce().size)
    }
}
