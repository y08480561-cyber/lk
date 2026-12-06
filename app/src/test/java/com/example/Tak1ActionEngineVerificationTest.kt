package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.entity.AssistantMessageEntity
import com.example.data.local.entity.GoalEntity
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.repository.PlannerRepository
import com.example.data.repository.RoomConversationHistoryRepository
import com.example.domain.assistant.AIAvailabilityManager
import com.example.domain.assistant.AIEngine
import com.example.domain.assistant.AIProvider
import com.example.domain.assistant.ContextManager
import com.example.domain.assistant.ConversationEngine
import com.example.domain.assistant.ConversationMemory
import com.example.domain.assistant.DailyReviewEngine
import com.example.domain.assistant.ErrorHandler
import com.example.domain.assistant.GoalManagementEngine
import com.example.domain.assistant.HabitEngine
import com.example.domain.assistant.IntentDetectionEngine
import com.example.domain.assistant.MemoryManager
import com.example.domain.assistant.PlanningEngine
import com.example.domain.assistant.PromptManager
import com.example.domain.assistant.RecommendationEngine
import com.example.domain.assistant.ResponseGenerator
import com.example.domain.assistant.TaskManagementEngine
import com.example.domain.assistant.ToolRouter
import com.example.domain.assistant.UnconfiguredAiProvider
import com.example.domain.assistant.WeeklyReviewEngine
import com.example.domain.assistant.action.ActionCardPayloadCodec
import com.example.domain.assistant.action.AssistantCapabilityRegistry
import com.example.domain.assistant.action.AssistantModule
import com.example.domain.assistant.action.Tak1ActionEngine
import com.example.features.assistant.AssistantScreen
import com.example.ui.theme.PlanYarTheme
import com.example.utilities.JalaliCalendar
import com.example.utilities.ServiceAvailabilityProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Tak1ActionEngineVerificationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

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

    private fun buildEngine(
        repo: PlannerRepository = repository,
        histRepo: RoomConversationHistoryRepository = historyRepository,
        preferencesRepo: UserPreferencesRepository? = null,
        aiProvider: AIProvider = UnconfiguredAiProvider(),
        useContextApp: Context? = context
    ): Triple<ConversationEngine, Tak1ActionEngine, IntentDetectionEngine> {
        val onlineFlow = MutableStateFlow(true)
        val availabilityProvider = object : ServiceAvailabilityProvider {
            override val isAvailable: StateFlow<Boolean> = onlineFlow
            override fun refresh(): Boolean = true
        }
        val errorHandler = ErrorHandler()
        val promptManager = PromptManager()
        val availabilityManager = AIAvailabilityManager(availabilityProvider, aiProvider)
        val aiEngine = AIEngine(aiProvider, availabilityManager, errorHandler)
        val conversationMemory = ConversationMemory(histRepo)
        val memoryManager = MemoryManager(repo)
        val contextManager = ContextManager(repo, memoryManager, conversationMemory)
        val intentEngine = IntentDetectionEngine(aiProvider)
        val planningEngine = PlanningEngine(repo)
        val taskEngine = TaskManagementEngine(repo, null)
        val habitEngine = HabitEngine(repo)
        val goalEngine = GoalManagementEngine(repo)
        val dailyReviewEngine = DailyReviewEngine(repo)
        val weeklyReviewEngine = WeeklyReviewEngine(repo)
        val recommendationEngine = RecommendationEngine(repo)
        val toolRouter = ToolRouter(
            repository = repo,
            reminderScheduler = null
        )
        val actionEngine = Tak1ActionEngine(
            repository = repo,
            goalEngine = goalEngine,
            taskEngine = taskEngine,
            habitEngine = habitEngine,
            planningEngine = planningEngine,
            dailyReviewEngine = dailyReviewEngine,
            weeklyReviewEngine = weeklyReviewEngine,
            recommendationEngine = recommendationEngine,
            memoryManager = memoryManager,
            toolRouter = toolRouter,
            preferencesRepository = preferencesRepo,
            appContext = useContextApp
        )
        val responseGenerator = ResponseGenerator(aiProvider, promptManager, errorHandler, aiEngine)
        val conversationEngine = ConversationEngine(
            memoryManager = memoryManager,
            contextManager = contextManager,
            intentEngine = intentEngine,
            planningEngine = planningEngine,
            taskEngine = taskEngine,
            habitEngine = habitEngine,
            goalEngine = goalEngine,
            dailyReviewEngine = dailyReviewEngine,
            weeklyReviewEngine = weeklyReviewEngine,
            recommendationEngine = recommendationEngine,
            responseGenerator = responseGenerator,
            availabilityProvider = availabilityProvider,
            toolRouter = toolRouter,
            repository = repo,
            preferencesRepository = preferencesRepo,
            appContext = useContextApp,
            tak1ActionEngine = actionEngine
        )
        return Triple(conversationEngine, actionEngine, intentEngine)
    }

    @Test
    fun endToEndGoalSaveListUpdateAndPersistenceAcrossDbReopen() = runTest {
        val dbFile = File(context.cacheDir, "tak1_e2e_goals_${System.nanoTime()}.db")
        if (dbFile.exists()) dbFile.delete()

        var fileDb = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .addMigrations(AppDatabase.MIGRATION_4_5)
            .build()
        var fileRepo = PlannerRepository(fileDb)
        var fileHist = RoomConversationHistoryRepository(fileDb)
        val (engine, _, _) = buildEngine(repo = fileRepo, histRepo = fileHist)
        val today = JalaliCalendar.todayEpochDay()

        try {
            // Turn 1: Save numeric goal with 3-month deadline
            val r1 = engine.processMessage(
                userMessage = "میخوام تا سه ماه دیگه ۱۰ میلیون تومان پسانداز کنم. این رو به عنوان هدف ذخیره کن.",
                sessionId = 1L
            )
            assertFalse(r1.isError)
            assertEquals("GOAL_CREATED", r1.actionTag)
            assertEquals("GOALS", r1.actionModule)
            assertNotNull(r1.actionEntityId)
            assertNotNull(r1.actionDataJson)

            val createdGoals = fileRepo.getGoalsOnce()
            assertEquals(1, createdGoals.size)
            val savedGoal = createdGoals.first()
            assertEquals(10_000_000.0, savedGoal.targetAmount ?: 0.0, 0.5)
            assertEquals("تومان", savedGoal.amountUnit)
            assertEquals(today + 90L, savedGoal.endEpochDay)
            assertTrue(savedGoal.title.contains("پس"))

            // Turn 2: List goals from Room
            val r2 = engine.processMessage(
                userMessage = "هدفهام رو نشون بده.",
                sessionId = 1L
            )
            assertFalse(r2.isError)
            assertEquals("LIST_GOALS", r2.actionTag)
            assertEquals("GOALS", r2.actionModule)
            assertTrue(r2.text.contains(savedGoal.title))
            assertTrue(r2.text.contains("۱۰,۰۰۰,۰۰۰ تومان"))

            // Turn 3: Update target amount to 15M
            val r3 = engine.processMessage(
                userMessage = "هدفم رو به ۱۵ میلیون تغییر بده.",
                sessionId = 1L
            )
            assertFalse(r3.isError)
            assertEquals("GOAL_UPDATED", r3.actionTag)
            assertEquals("GOALS", r3.actionModule)
            assertTrue(r3.text.contains("۱۵,۰۰۰,۰۰۰"))

            val updatedInMem = fileRepo.getGoalById(savedGoal.id)
            assertNotNull(updatedInMem)
            assertEquals(15_000_000.0, updatedInMem!!.targetAmount ?: 0.0, 0.5)

            // Close and reopen file-backed Room DB to prove genuine durability
            fileDb.close()
            fileDb = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
                .allowMainThreadQueries()
                .addMigrations(AppDatabase.MIGRATION_4_5)
                .build()
            fileRepo = PlannerRepository(fileDb)

            val persistedGoals = fileRepo.getGoalsOnce()
            assertEquals(1, persistedGoals.size)
            val reopenedGoal = persistedGoals.first()
            assertEquals(savedGoal.id, reopenedGoal.id)
            assertEquals(15_000_000.0, reopenedGoal.targetAmount ?: 0.0, 0.5)
            assertEquals("تومان", reopenedGoal.amountUnit)
            assertEquals(today + 90L, reopenedGoal.endEpochDay)
        } finally {
            fileDb.close()
            dbFile.delete()
        }
    }

    @Test
    fun migration4To5PreservesExistingDataAndEnablesNotesAndGoalColumns() = runTest {
        val dbName = "migration_4_5_test_${System.nanoTime()}.db"
        val dbFile = context.getDatabasePath(dbName)
        if (dbFile.exists()) dbFile.delete()

        // Step 1: Create genuine v4 SQLite DB before Room v5 opens it
        val helperFactory = FrameworkSQLiteOpenHelperFactory()
        val helper = helperFactory.create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(4) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS categories (
                                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                name TEXT NOT NULL,
                                colorHex INTEGER NOT NULL,
                                iconKey TEXT NOT NULL,
                                isDefault INTEGER NOT NULL
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS goals (
                                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                title TEXT NOT NULL,
                                description TEXT NOT NULL,
                                categoryId INTEGER,
                                startEpochDay INTEGER NOT NULL,
                                endEpochDay INTEGER,
                                status TEXT NOT NULL,
                                progress INTEGER NOT NULL,
                                priority INTEGER NOT NULL,
                                reminderEnabled INTEGER NOT NULL,
                                reminderHour INTEGER NOT NULL,
                                reminderMinute INTEGER NOT NULL,
                                createdAt INTEGER NOT NULL,
                                completedAt INTEGER
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS assistant_messages (
                                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                sessionId INTEGER NOT NULL,
                                text TEXT NOT NULL,
                                isFromUser INTEGER NOT NULL,
                                actionTag TEXT,
                                isError INTEGER NOT NULL,
                                pendingActionType TEXT,
                                pendingActionPayload TEXT,
                                pendingActionStatus TEXT,
                                deliveryStatus TEXT NOT NULL,
                                clientMessageId TEXT,
                                timestamp INTEGER NOT NULL
                            )
                            """.trimIndent()
                        )
                        db.execSQL("INSERT INTO goals (id, title, description, categoryId, startEpochDay, endEpochDay, status, progress, priority, reminderEnabled, reminderHour, reminderMinute, createdAt, completedAt) VALUES (1, 'هدف قدیمی', '', NULL, 20000, 20030, 'ACTIVE', 40, 2, 0, 9, 0, 1000, NULL)")
                        db.execSQL("INSERT INTO assistant_messages (id, sessionId, text, isFromUser, actionTag, isError, pendingActionType, pendingActionPayload, pendingActionStatus, deliveryStatus, clientMessageId, timestamp) VALUES (1, 1, 'سلام قبلی', 1, NULL, 0, NULL, NULL, NULL, 'SENT', 'c1', 1000)")
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )
        // Run MIGRATION_4_5 directly on v4 database, then verify queries via SQL + Room v5 schema
        val rawDb = helper.writableDatabase
        AppDatabase.MIGRATION_4_5.migrate(rawDb)

        rawDb.query("SELECT title, targetAmount, currentAmount, amountUnit FROM goals WHERE id = 1").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("هدف قدیمی", c.getString(0))
            assertTrue(c.isNull(1))
            assertEquals(0.0, c.getDouble(2), 0.001)
            assertEquals("", c.getString(3))
        }
        rawDb.query("SELECT text, actionModule, actionEntityId, actionDataJson FROM assistant_messages WHERE id = 1").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("سلام قبلی", c.getString(0))
            assertTrue(c.isNull(1))
            assertTrue(c.isNull(2))
            assertTrue(c.isNull(3))
        }
        rawDb.execSQL("INSERT INTO notes (title, content, categoryTag, isPinned, createdAt, updatedAt) VALUES ('تست', 'محتوای یادداشت', 'عمومی', 0, 123, 123)")
        rawDb.query("SELECT COUNT(*) FROM notes").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1, c.getInt(0))
        }
        helper.close()
        dbFile.delete()
    }

    @Test
    fun casualConversationDoesNotTriggerGoalSave() = runTest {
        val (engine, _, intentEngine) = buildEngine()
        val casual = "می‌خوام پول پس‌انداز کنم"
        val detected = intentEngine.detect(
            userMessage = casual,
            lastAssistantText = null,
            allowRemoteModel = false
        )
        assertEquals("GENERAL_CHAT", detected.intentType)
        assertFalse(detected.requiresTool)
        assertNull(detected.tool)

        val response = engine.processMessage(casual, sessionId = 1L)
        assertTrue(response.isError) // Unconfigured offline model doesn't fabricate fake AI text
        assertTrue(repository.getGoalsOnce().isEmpty())
    }

    @Test
    fun ambiguousGoalUpdateAsksDisambiguationInsteadOfMutatingWrongGoal() = runTest {
        val today = JalaliCalendar.todayEpochDay()
        repository.saveGoal(GoalEntity(title = "پس‌انداز سفر", startEpochDay = today, endEpochDay = today + 60, targetAmount = 10_000_000.0, amountUnit = "تومان"))
        repository.saveGoal(GoalEntity(title = "پس‌انداز لپ‌تاپ", startEpochDay = today, endEpochDay = today + 90, targetAmount = 30_000_000.0, amountUnit = "تومان"))

        val (engine, _, _) = buildEngine()
        val reply = engine.processMessage("هدفم رو به ۱۵ میلیون تغییر بده", sessionId = 1L)
        assertNull(reply.actionTag)
        assertTrue(reply.text.contains("پس‌انداز سفر"))
        assertTrue(reply.text.contains("پس‌انداز لپ‌تاپ"))

        val goals = repository.getGoalsOnce()
        assertEquals(10_000_000.0, goals.first { it.title == "پس‌انداز سفر" }.targetAmount ?: 0.0, 0.1)
        assertEquals(30_000_000.0, goals.first { it.title == "پس‌انداز لپ‌تاپ" }.targetAmount ?: 0.0, 0.1)
    }

    @Test
    fun unsupportedActionIsRejectedHonestyWithoutMutation() = runTest {
        val (_, actionEngine, _) = buildEngine()
        val result = actionEngine.dispatch(
            rawAction = "NON_EXISTENT_HACK_TOOL",
            params = null,
            userMessage = "تست ابزار نامعتبر",
            context = com.example.domain.assistant.MemoryContext(
                userName = "کاربر",
                todayJalali = "۱۴۰۵/۰۱/۰۱",
                recentConversation = emptyList(),
                appSnapshotSummary = ""
            ),
            idempotencyKey = "k1"
        )
        assertNotNull(result)
        assertFalse(result!!.executed)
        assertNull(result.actionTag)
        assertTrue(result.summaryText.contains("تعریف نشده"))
        assertFalse(AssistantCapabilityRegistry.isSupported("NON_EXISTENT_HACK_TOOL"))
    }

    @Test
    fun confirmationGatesProtectDeleteGoalRoutineNoteAndClearHistory() = runTest {
        val (engine, _, _) = buildEngine()
        val today = JalaliCalendar.todayEpochDay()
        val goalId = repository.saveGoal(GoalEntity(title = "هدف موقت", startEpochDay = today))

        // Delete Goal -> Cancel
        val reqCancel = engine.processMessage("هدف «هدف موقت» را حذف کن", sessionId = 1L)
        assertEquals("PENDING", reqCancel.pendingActionStatus)
        assertEquals("DELETE_GOAL", reqCancel.pendingActionType)
        engine.resolvePendingConfirmation(reqCancel.id, approved = false, sessionId = 1L)
        assertNotNull(repository.getGoalById(goalId))

        // Delete Goal -> Confirm
        val reqConfirm = engine.processMessage("هدف «هدف موقت» را حذف کن", sessionId = 1L)
        val confirmReply = engine.resolvePendingConfirmation(reqConfirm.id, approved = true, sessionId = 1L)
        assertEquals("GOAL_DELETED", confirmReply.actionTag)
        assertNull(repository.getGoalById(goalId))

        // Clear Session History -> Confirm
        engine.processMessage("این یادداشت رو ذخیره کن: تست تاریخچه", sessionId = 2L)
        assertTrue(repository.getRecentAssistantMessagesForSessionOnce(2L, 10).isNotEmpty())
        val clearReq = engine.processMessage("تاریخچه این گفتگو را پاک کن", sessionId = 2L)
        assertEquals("CLEAR_SESSION_HISTORY", clearReq.pendingActionType)
        val clearedReply = engine.resolvePendingConfirmation(clearReq.id, approved = true, sessionId = 2L)
        assertEquals("SESSION_HISTORY_CLEARED", clearedReply.actionTag)
        assertEquals(1, repository.getRecentAssistantMessagesForSessionOnce(2L, 10).size) // Only the confirmation reply remains
    }

    @Test
    fun internalModulesRoutinesNotesStatsCategoriesAndSettingsWorkEndToEnd() = runTest {
        val prefsDir = File(context.filesDir, "datastore")
        prefsDir.mkdirs()
        val prefsRepo = UserPreferencesRepository(context)
        val (engine, _, _) = buildEngine(preferencesRepo = prefsRepo)

        // Routines: Create, List, Complete step, Delete with confirmation
        val routineCreate = engine.processMessage("روتین صبحگاهی بساز: نوشیدن آب، ورزش", sessionId = 3L)
        assertEquals("ROUTINE_CREATED", routineCreate.actionTag)
        assertEquals(1, repository.getRoutinesOnce().size)

        val routineList = engine.processMessage("روتین‌هام رو نشون بده", sessionId = 3L)
        assertEquals("LIST_ROUTINES", routineList.actionTag)
        assertTrue(routineList.text.contains("صبحگاهی"))

        val routineStepDone = engine.processMessage("گام روتین صبحگاهی انجام شد", sessionId = 3L)
        assertEquals("ROUTINE_STEP_COMPLETED", routineStepDone.actionTag)

        val routineDelReq = engine.processMessage("روتین صبحگاهی را حذف کن", sessionId = 3L)
        assertEquals("DELETE_ROUTINE", routineDelReq.pendingActionType)
        engine.resolvePendingConfirmation(routineDelReq.id, approved = true, sessionId = 3L)
        assertTrue(repository.getRoutinesOnce().isEmpty())

        // Notes: Create, List, Search, Edit, Delete with confirmation
        val noteCreate = engine.processMessage("یادداشت کن: خرید کتاب عادت‌های اتمی", sessionId = 3L)
        assertEquals("NOTE_CREATED", noteCreate.actionTag)
        assertEquals(1, repository.getNotesOnce().size)

        val noteSearch = engine.processMessage("در یادداشت‌ها بگرد اتمی", sessionId = 3L)
        assertEquals("SEARCH_NOTES", noteSearch.actionTag)
        assertTrue(noteSearch.text.contains("اتمی"))

        val noteEdit = engine.processMessage("یادداشت را ویرایش کن: خرید کتاب کار عمیق", sessionId = 3L)
        assertEquals("NOTE_UPDATED", noteEdit.actionTag)
        assertTrue(repository.getNotesOnce().first().content.contains("کار عمیق"))

        val noteDelReq = engine.processMessage("یادداشت را حذف کن", sessionId = 3L)
        assertEquals("DELETE_NOTE", noteDelReq.pendingActionType)
        engine.resolvePendingConfirmation(noteDelReq.id, approved = true, sessionId = 3L)
        assertTrue(repository.getNotesOnce().isEmpty())

        // Stats & Categories
        val statsReply = engine.processMessage("آمار عملکرد من چطوره؟", sessionId = 3L)
        assertEquals("DASHBOARD_STATS", statsReply.actionTag)
        assertTrue(statsReply.text.contains("آمار واقعی"))

        val categoriesReply = engine.processMessage("لیست دسته‌بندی‌ها را نشان بده", sessionId = 3L)
        assertEquals("LIST_CATEGORIES", categoriesReply.actionTag)

        // Profile & Safe Settings via DataStore
        val profileUpdate = engine.processMessage("اسم من رو سارا بذار", sessionId = 3L)
        assertEquals("PROFILE_UPDATED", profileUpdate.actionTag)
        assertEquals("سارا", prefsRepo.preferencesFlow.first().userName)

        val settingsUpdate = engine.processMessage("اعداد فارسی رو غیرفعال کن", sessionId = 3L)
        assertEquals("SETTINGS_UPDATED", settingsUpdate.actionTag)
        assertFalse(prefsRepo.preferencesFlow.first().usePersianDigits)
        prefsRepo.setUsePersianDigits(true)
    }

    @Test
    fun assistantUiRendersGoalSmartActionCardTimestampsAndDeepLinkClick() {
        val today = JalaliCalendar.todayEpochDay()
        val goal = GoalEntity(
            id = 42L,
            title = "پس‌انداز ۱۵ میلیون تومان",
            startEpochDay = today,
            endEpochDay = today + 90L,
            status = "ACTIVE",
            progress = 20,
            targetAmount = 15_000_000.0,
            currentAmount = 3_000_000.0,
            amountUnit = "تومان"
        )
        val assistantMsg = AssistantMessageEntity(
            id = 100L,
            sessionId = 1L,
            text = "هدف **«پس‌انداز ۱۵ میلیون تومان»** با موفقیت به‌روزرسانی شد.",
            isFromUser = false,
            actionTag = "GOAL_UPDATED",
            actionModule = AssistantModule.GOALS.key,
            actionEntityId = 42L,
            actionDataJson = ActionCardPayloadCodec.encodeGoalCard(goal)
        )
        var openedGoalId: Long? = null

        composeTestRule.setContent {
            PlanYarTheme {
                AssistantScreen(
                    messages = listOf(
                        AssistantMessageEntity(
                            id = 99L,
                            sessionId = 1L,
                            text = "هدفم رو به ۱۵ میلیون تغییر بده.",
                            isFromUser = true
                        ),
                        assistantMsg
                    ),
                    goals = listOf(goal),
                    isThinking = false,
                    onSendMessage = {},
                    onClearHistory = {},
                    onBack = {},
                    onOpenGoalDetail = { openedGoalId = it }
                )
            }
        }

        composeTestRule.onNodeWithTag("smart_card_goal").assertIsDisplayed()
        composeTestRule.onNodeWithText("کارت هوشمند هدف").assertIsDisplayed()
        composeTestRule.onNodeWithText("۱۵,۰۰۰,۰۰۰ تومان").assertIsDisplayed()
        composeTestRule.onNodeWithText("۱۲,۰۰۰,۰۰۰ تومان").assertIsDisplayed()
        composeTestRule.onNodeWithTag("message_timestamp").assertIsDisplayed()
        composeTestRule.onNodeWithTag("smart_card_open_goal_42").performClick()

        assertEquals(42L, openedGoalId)
    }
}
