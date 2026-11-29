package com.example

import android.content.Context
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.entity.ActivityTaskEntity
import com.example.data.local.entity.GoalEntity
import com.example.data.local.entity.HabitEntity
import com.example.data.local.entity.RoutineEntity
import com.example.data.local.entity.RoutineStepEntity
import com.example.data.preferences.AssistantPersonality
import com.example.data.repository.PlannerRepository
import com.example.domain.OfflineAssistantEngine
import com.example.domain.assistant.AiProvider
import com.example.domain.assistant.AssistantModel
import com.example.domain.assistant.AssistantPromptInput
import com.example.domain.assistant.ContextManager
import com.example.domain.assistant.ConversationEngine
import com.example.domain.assistant.DailyReviewEngine
import com.example.domain.assistant.DetectedIntent
import com.example.domain.assistant.GPTResponseEngine
import com.example.domain.assistant.GoalManagementEngine
import com.example.domain.assistant.HabitEngine
import com.example.domain.assistant.IntentDetectionEngine
import com.example.domain.assistant.MemoryManager
import com.example.domain.assistant.PlannerAssistantMemory
import com.example.domain.assistant.PlannerAssistantTools
import com.example.domain.assistant.PlanningEngine
import com.example.domain.assistant.RecommendationEngine
import com.example.domain.assistant.ResponseGenerator
import com.example.domain.assistant.ReviewEnergyLevel
import com.example.domain.assistant.ReviewObstacle
import com.example.domain.assistant.TaskManagementEngine
import com.example.domain.assistant.UnconfiguredAiProvider
import com.example.domain.assistant.WeeklyReviewEngine
import com.example.features.onboarding.OnboardingScreen
import com.example.ui.theme.PlanYarTheme
import com.example.utilities.JalaliCalendar
import com.example.utilities.PersianTextUtils
import com.example.utilities.ServiceAvailabilityProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExampleRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repository: PlannerRepository
    private lateinit var assistantEngine: OfflineAssistantEngine

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = PlannerRepository(db)
        assistantEngine = OfflineAssistantEngine(repository)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun buildConversationEngine(
        isOnline: Boolean = false,
        aiProvider: AiProvider = UnconfiguredAiProvider()
    ): ConversationEngine {
        val availability = object : ServiceAvailabilityProvider {
            private val state = MutableStateFlow(isOnline)
            override val isAvailable: StateFlow<Boolean> = state
            override fun refresh(): Boolean = state.value
        }
        val memoryManager = MemoryManager(repository)
        val contextManager = ContextManager(repository, memoryManager)
        val intentEngine = IntentDetectionEngine(aiProvider)
        val planningEngine = PlanningEngine(repository)
        val taskEngine = TaskManagementEngine(repository, null)
        val habitEngine = HabitEngine(repository)
        val goalEngine = GoalManagementEngine(repository)
        val dailyReviewEngine = DailyReviewEngine(repository)
        val weeklyReviewEngine = WeeklyReviewEngine(repository)
        val recommendationEngine = RecommendationEngine(repository)
        val responseGenerator = ResponseGenerator(aiProvider)
        return ConversationEngine(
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
            availabilityProvider = availability
        )
    }

    @Test
    fun appName_matchesLocalizedPersianTitle() {
        val appName = context.getString(R.string.app_name)
        assertEquals("همراه تک1", appName)
    }

    @Test
    fun goalCrud_andLinkedActivityProgressSync() = runTest {
        repository.ensureDefaultCategories()
        val today = JalaliCalendar.todayEpochDay()

        val goalId = repository.saveGoal(
            GoalEntity(
                title = "یادگیری جت‌پک کامپوز",
                startEpochDay = today,
                endEpochDay = today + 30,
                status = "ACTIVE",
                priority = 3
            )
        )
        assertTrue(goalId > 0)

        val t1Id = repository.saveActivity(
            ActivityTaskEntity(title = "مطالعه مستندات", goalId = goalId, dateEpochDay = today)
        )
        val t2Id = repository.saveActivity(
            ActivityTaskEntity(title = "ساخت نمونه اولیه", goalId = goalId, dateEpochDay = today)
        )

        val t1 = repository.getActivityById(t1Id)!!
        repository.toggleActivityComplete(t1)

        var goal = repository.getGoalById(goalId)!!
        assertEquals(50, goal.progress)
        assertEquals("ACTIVE", goal.status)

        val t2 = repository.getActivityById(t2Id)!!
        repository.toggleActivityComplete(t2)

        goal = repository.getGoalById(goalId)!!
        assertEquals(100, goal.progress)
        assertEquals("COMPLETED", goal.status)

        repository.deleteGoal(goalId)
        assertNull(repository.getGoalById(goalId))
    }

    @Test
    fun habitCompletion_calculatesStreakAndPersists() = runTest {
        val today = JalaliCalendar.todayEpochDay()
        val habitId = repository.saveHabit(
            HabitEntity(
                title = "نوشیدن آب",
                frequencyType = "DAILY",
                startEpochDay = today - 2,
                status = "ACTIVE"
            )
        )

        assertTrue(repository.toggleHabitCompletion(habitId, today - 2))
        assertTrue(repository.toggleHabitCompletion(habitId, today - 1))
        assertTrue(repository.toggleHabitCompletion(habitId, today))

        val habit = repository.getHabitById(habitId)!!
        assertEquals(3, habit.currentStreak)
        assertEquals(3, habit.bestStreak)

        val stillDone = repository.toggleHabitCompletion(habitId, today)
        assertEquals(false, stillDone)
        assertEquals(2, repository.getHabitById(habitId)!!.currentStreak)
    }

    @Test
    fun routineSteps_trackDailyCompletion() = runTest {
        val today = JalaliCalendar.todayEpochDay()
        val routineId = repository.saveRoutine(
            RoutineEntity(title = "روتین صبحگاهی", executionHour = 7, executionMinute = 0)
        )
        val step1Id = repository.addRoutineStep(
            RoutineStepEntity(routineId = routineId, title = "نرمش", orderIndex = 0)
        )
        val step2Id = repository.addRoutineStep(
            RoutineStepEntity(routineId = routineId, title = "صبحانه سالم", orderIndex = 1)
        )

        val steps = db.routineStepDao().getByRoutineOnce(routineId)
        assertEquals(2, steps.size)

        repository.toggleRoutineStepToday(steps[0].copy(id = step1Id), today)
        assertEquals(0, repository.getRoutinesOnce().first().completionCount)

        repository.toggleRoutineStepToday(steps[1].copy(id = step2Id), today)
        val updatedRoutine = repository.getRoutinesOnce().first()
        assertEquals(today, updatedRoutine.lastCompletedEpochDay)
        assertEquals(1, updatedRoutine.completionCount)
    }

    @Test
    fun offlineAssistantEngine_executesLocalDatabaseCommands() = runTest {
        val goalReply = assistantEngine.processUserMessage("ساخت هدف یادگیری زبان تا یک ماه آینده")
        assertEquals("GOAL_CREATED", goalReply.actionTag)
        assertEquals(1, repository.getGoalsOnce().size)

        val taskReply = assistantEngine.processUserMessage("افزودن کار مرور لغات ساعت ۱۸")
        assertEquals("TASK_CREATED", taskReply.actionTag)
        val todayActivities = repository.getActivitiesForDayOnce(JalaliCalendar.todayEpochDay())
        assertEquals(1, todayActivities.size)
        assertEquals(18 * 60, todayActivities.first().startTimeMinutes)

        val habitReply = assistantEngine.processUserMessage("ساخت عادت مطالعه شبانه")
        assertEquals("HABIT_CREATED", habitReply.actionTag)
        assertEquals(1, repository.getHabitsOnce().size)

        val splitReply = assistantEngine.processUserMessage("تقسیم آخرین هدف")
        assertEquals("GOAL_SPLIT", splitReply.actionTag)
        val allActivities = db.activityDao().getByGoalOnce(repository.getGoalsOnce().first().id)
        assertEquals(4, allActivities.size)

        val scheduleReply = assistantEngine.processUserMessage("پیشنهاد برنامه روزانه")
        assertEquals("SCHEDULE", scheduleReply.actionTag)
        assertNotNull(scheduleReply.text)

        val summaryReply = assistantEngine.processUserMessage("خلاصه پیشرفت")
        assertEquals("SUMMARY", summaryReply.actionTag)
    }

    @Test
    fun onboardingScreen_enforcesRtlLayoutDirection() {
        var detectedDirection: LayoutDirection? = null

        composeTestRule.setContent {
            PlanYarTheme {
                detectedDirection = LocalLayoutDirection.current
                OnboardingScreen(onFinishWithProfile = {})
            }
        }

        composeTestRule.waitForIdle()
        assertEquals(LayoutDirection.Rtl, detectedDirection)
    }

    @Test
    fun gptResponseEngine_executesFullSevenStepPipeline() = runTest {
        var capturedPrompt: AssistantPromptInput? = null
        val fakeModel = object : AssistantModel {
            override suspend fun detectIntent(userMessage: String): DetectedIntent {
                return if (userMessage.contains("بساز")) {
                    DetectedIntent(
                        intentType = "DATABASE_ACTION",
                        requiresTool = true,
                        tool = "CREATE_GOAL",
                        parametersJson = """{"title":"یادگیری کاتلین","daysFromNow":14,"priority":3}"""
                    )
                } else {
                    DetectedIntent(intentType = "CHAT", requiresTool = false, tool = null)
                }
            }

            override suspend fun generate(prompt: AssistantPromptInput): String {
                capturedPrompt = prompt
                val toolSummary = prompt.toolResult?.summaryText
                return if (toolSummary != null) {
                    "  $toolSummary  "
                } else {
                    "پاسخ دقیق به: ${prompt.question}"
                }
            }

            override suspend fun validate(answer: String, prompt: AssistantPromptInput): String {
                return answer.trim()
            }
        }

        val engine = GPTResponseEngine(
            model = fakeModel,
            memory = PlannerAssistantMemory(repository),
            tools = PlannerAssistantTools(repository)
        )

        val goalMsg = engine.process("یک هدف یادگیری کاتلین بساز", userName = "علی")
        assertEquals("GOAL_CREATED", goalMsg.actionTag)
        assertEquals(1, repository.getGoalsOnce().size)
        assertEquals("یادگیری کاتلین", repository.getGoalsOnce().first().title)
        assertNotNull(capturedPrompt)
        assertEquals(
            "پاسخ دقیق، مرتبط، شفاف و به زبان کاربر بده. اطلاعات نامطمئن را قطعی اعلام نکن.",
            capturedPrompt?.instructions
        )

        val chatMsg = engine.process("الان چه هدف‌هایی دارم؟", userName = "علی")
        assertNull(chatMsg.actionTag)
        assertTrue(capturedPrompt?.context?.appSnapshotSummary?.contains("یادگیری کاتلین") == true)
        assertTrue(capturedPrompt?.context?.recentConversation?.isNotEmpty() == true)
        assertEquals("پاسخ دقیق به: الان چه هدف‌هایی دارم؟", chatMsg.text)
    }

    @Test
    fun offlineAssistantEngine_handlesGreetingCapabilityAndMultiTurnGoal() = runTest {
        val greet = assistantEngine.generateOfflineReply("سلام", userName = "مجتبی")
        assertNull(greet.second)
        assertTrue(greet.first.contains("سلام مجتبی!"))
        assertTrue(greet.first.contains("در خدمتم"))

        val askGoal = assistantEngine.generateOfflineReply(
            text = "میتونی برام هدف ثبت کنی",
            userName = "مجتبی"
        )
        assertNull(askGoal.second)
        assertTrue(askGoal.first.contains("**عنوان هدف**"))
        assertTrue(askGoal.first.contains("**تاریخ پایان**"))
        assertEquals(0, repository.getGoalsOnce().size)

        val followUp = assistantEngine.generateOfflineReply(
            text = "یادگیری انگلیسی تا یک ماه آینده",
            userName = "مجتبی",
            lastAssistantText = askGoal.first
        )
        assertEquals("GOAL_CREATED", followUp.second)
        assertEquals(1, repository.getGoalsOnce().size)
        assertEquals("یادگیری انگلیسی", repository.getGoalsOnce().first().title)
    }

    @Test
    fun conversationEngine_createsTomorrowMorningTaskAndReminderInRoom() = runTest {
        val engine = buildConversationEngine(isOnline = false)
        val sessionId = engine.memoryManager.getOrCreateDefaultSession()
        val today = JalaliCalendar.todayEpochDay()

        val reply = engine.processMessage(
            userMessage = "برای فردا ساعت ۸ صبح ورزش را در برنامه‌ام قرار بده یادآور هم بذار",
            userName = "مجتبی",
            sessionId = sessionId
        )

        assertEquals("TASK_CREATED", reply.actionTag)
        assertFalse(reply.isError)
        val tomorrowTasks = repository.getActivitiesForDayOnce(today + 1)
        assertEquals(1, tomorrowTasks.size)
        val task = tomorrowTasks.first()
        assertEquals("ورزش", task.title)
        assertEquals(8 * 60, task.startTimeMinutes)
        assertTrue(task.reminderEnabled)
        assertEquals(1, repository.reminders.first().size)
    }

    @Test
    fun conversationEngine_requiresConfirmationBeforeSensitiveDelete() = runTest {
        val engine = buildConversationEngine(isOnline = false)
        val sessionId = engine.memoryManager.getOrCreateDefaultSession()
        val today = JalaliCalendar.todayEpochDay()
        repository.saveActivity(ActivityTaskEntity(title = "ورزش", dateEpochDay = today))
        assertEquals(1, repository.getAllActivitiesOnce().size)

        val confirmPrompt = engine.processMessage(
            userMessage = "وظیفه ورزش را حذف کن",
            sessionId = sessionId
        )
        assertEquals("DELETE_TASK", confirmPrompt.pendingActionType)
        assertEquals("PENDING", confirmPrompt.pendingActionStatus)
        assertEquals(1, repository.getAllActivitiesOnce().size)

        val confirmedReply = engine.resolvePendingConfirmation(
            messageId = confirmPrompt.id,
            approved = true,
            sessionId = sessionId
        )
        assertEquals("TASK_DELETED", confirmedReply.actionTag)
        assertEquals(0, repository.getAllActivitiesOnce().size)
    }

    @Test
    fun conversationEngine_overdueReschedulingAndHabitAnalyticsUseRealData() = runTest {
        val engine = buildConversationEngine(isOnline = false)
        val sessionId = engine.memoryManager.getOrCreateDefaultSession()
        val today = JalaliCalendar.todayEpochDay()

        repository.saveActivity(ActivityTaskEntity(title = "پروژه عقب افتاده", dateEpochDay = today - 2))
        val habitId = repository.saveHabit(
            HabitEntity(title = "مطالعه عمیق", frequencyType = "DAILY", startEpochDay = today - 6, status = "ACTIVE")
        )
        repository.toggleHabitCompletion(habitId, today - 1)
        repository.toggleHabitCompletion(habitId, today)

        val habitReport = engine.processMessage("تحلیل عادت‌های من را بده", sessionId = sessionId)
        assertEquals("HABIT_REPORT", habitReport.actionTag)
        assertTrue(habitReport.text.contains("مطالعه عمیق"))

        val recommendation = engine.processMessage("خلاصه عملکرد و پیشنهاد بده", sessionId = sessionId)
        assertEquals("SUMMARY", recommendation.actionTag)
        assertTrue(recommendation.text.contains("عقب"))

        val rescheduleAsk = engine.processMessage("کارهای عقب‌افتاده را دوباره تنظیم کن", sessionId = sessionId)
        assertEquals("RESCHEDULE_PLAN", rescheduleAsk.pendingActionType)
        assertEquals("PENDING", rescheduleAsk.pendingActionStatus)

        val naturalConfirm = engine.processMessage("بله", sessionId = sessionId)
        assertEquals("PLAN_RESCHEDULED", naturalConfirm.actionTag)
        val movedTask = repository.getAllActivitiesOnce().first()
        assertTrue(movedTask.dateEpochDay >= today)
    }

    @Test
    fun conversationEngine_multiLevelMemoryConsentSearchAndPiiGuard() = runTest {
        val engine = buildConversationEngine(isOnline = false)
        val session1 = engine.memoryManager.getOrCreateDefaultSession()

        // Memory preference detection triggers SAVE_MEMORY consent prompt
        val memoryAsk = engine.processMessage("من معمولاً ساعت ۱۱ می‌خوابم", sessionId = session1)
        assertEquals("SAVE_MEMORY", memoryAsk.pendingActionType)
        assertEquals(0, engine.memoryManager.getAllMemories().size)

        val savedReply = engine.resolvePendingConfirmation(memoryAsk.id, approved = true, sessionId = session1)
        assertEquals("MEMORY_SAVED", savedReply.actionTag)
        val memories = engine.memoryManager.getAllMemories()
        assertEquals(1, memories.size)
        assertEquals("CONSTRAINT", memories.first().level)
        assertTrue(memories.first().consentGranted)

        // PII guard blocks passwords / card numbers
        assertTrue(engine.memoryManager.containsSensitivePersonalData("رمز عبور من 1234567890 است"))

        // Multi-level search finds short-term conversation + long-term memory
        val searchHits = engine.memoryManager.searchAllMemoryLevels("می‌خوابم", session1)
        assertTrue(searchHits.any { it.levelLabel.contains("بلندمدت") })
        assertTrue(searchHits.any { it.levelLabel.contains("کوتاه‌مدت") })

        // Session pagination
        val session2 = engine.memoryManager.createNewSession("برنامه هفته")
        repeat(6) { idx ->
            engine.memoryManager.saveAssistantTurn(session2, "سوال $idx", "پاسخ $idx")
        }
        val totalInSession2 = repository.observeSessionMessageCount(session2).first()
        assertEquals(12, totalInSession2)
        val window5 = repository.observeSessionMessagesWindow(session2, 5).first()
        assertEquals(5, window5.size)
        assertTrue(window5.any { it.text == "پاسخ 5" })
    }

    @Test
    fun conversationEngine_bilingualEnglishCommandsAndHighPriorityQuery() = runTest {
        val engine = buildConversationEngine(isOnline = false)
        val sessionId = engine.memoryManager.getOrCreateDefaultSession()
        val today = JalaliCalendar.todayEpochDay()

        // 1. "Add exercise tomorrow at 8 AM."
        val addReply = engine.processMessage("Add exercise tomorrow at 8 AM.", sessionId = sessionId)
        assertEquals("TASK_CREATED", addReply.actionTag)
        val tomorrowTasks = repository.getActivitiesForDayOnce(today + 1)
        assertEquals(1, tomorrowTasks.size)
        assertTrue(tomorrowTasks.first().title.equals("exercise", ignoreCase = true))
        assertEquals(8 * 60, tomorrowTasks.first().startTimeMinutes)

        // 2. Seed today's reading task with high priority & low priority task
        repository.saveActivity(ActivityTaskEntity(title = "Reading clean code", dateEpochDay = today, priority = 3))
        repository.saveActivity(ActivityTaskEntity(title = "Buy groceries", dateEpochDay = today, priority = 1))

        // 3. "Show my highest priority tasks."
        val prioReply = engine.processMessage("Show my highest priority tasks.", sessionId = sessionId)
        assertEquals("HIGH_PRIORITY_TASKS", prioReply.actionTag)
        assertTrue(prioReply.text.contains("Reading clean code"))
        assertFalse(prioReply.text.contains("Buy groceries"))

        // 4. "Mark today's reading task as completed."
        val completeReply = engine.processMessage("Mark today's reading task as completed.", sessionId = sessionId)
        assertEquals("TASK_COMPLETED", completeReply.actionTag)
        val readingTask = repository.getActivitiesForDayOnce(today).first { it.title == "Reading clean code" }
        assertTrue(readingTask.isCompleted)

        // 5. "Move my unfinished tasks to tomorrow." -> confirms -> executes
        val moveAsk = engine.processMessage("Move my unfinished tasks to tomorrow.", sessionId = sessionId)
        assertEquals("RESCHEDULE_PLAN", moveAsk.pendingActionType)
        val moveDone = engine.resolvePendingConfirmation(moveAsk.id, approved = true, sessionId = sessionId)
        assertEquals("PLAN_RESCHEDULED", moveDone.actionTag)
        val groceriesMoved = repository.getAllActivitiesOnce().first { it.title == "Buy groceries" }
        assertEquals(today + 1, groceriesMoved.dateEpochDay)
    }

    @Test
    fun conversationEngine_personalitiesChangeToneWithoutAlteringFacts_andUnconfiguredProviderReportsHonestly() = runTest {
        val engine = buildConversationEngine(isOnline = true, aiProvider = UnconfiguredAiProvider())
        val sessionId = engine.memoryManager.getOrCreateDefaultSession()
        val today = JalaliCalendar.todayEpochDay()
        repository.saveActivity(ActivityTaskEntity(title = "گزارش پروژه", dateEpochDay = today, priority = 3))

        val boldReply = engine.processMessage(
            userMessage = "اولویت بالا",
            sessionId = sessionId,
            personality = AssistantPersonality.BOLD,
            idempotencyKey = "prio_bold"
        )
        val poeticReply = engine.processMessage(
            userMessage = "اولویت بالا",
            sessionId = sessionId,
            personality = AssistantPersonality.POETIC,
            idempotencyKey = "prio_poetic"
        )
        val conciseReply = engine.processMessage(
            userMessage = "اولویت بالا",
            sessionId = sessionId,
            personality = AssistantPersonality.CONCISE,
            idempotencyKey = "prio_concise"
        )

        assertNotEquals(boldReply.text, poeticReply.text)
        assertNotEquals(boldReply.text, conciseReply.text)
        assertTrue(boldReply.text.contains("گزارش پروژه"))
        assertTrue(poeticReply.text.contains("گزارش پروژه"))
        assertTrue(conciseReply.text.contains("گزارش پروژه"))

        // General chat with unconfigured AI provider reports limitation honestly
        val generalReply = engine.processMessage(
            userMessage = "نظریه نسبیت اینشتین را توضیح بده",
            sessionId = sessionId
        )
        assertTrue(generalReply.isError)
        assertTrue(generalReply.text.contains("پیکربندی نشده") || generalReply.text.contains("not configured") || generalReply.text.contains("کلید API"))
    }

    @Test
    fun conversationEngine_idempotencyAndDuplicatePreventionWorkAcrossRetries() = runTest {
        val engine = buildConversationEngine(isOnline = false)
        val sessionId = engine.memoryManager.getOrCreateDefaultSession()
        val key = "retry_key_exercise_001"

        engine.processMessage("برای فردا ساعت ۹ صبح مطالعه زبان اضافه کن", sessionId = sessionId, idempotencyKey = key)
        engine.processMessage("برای فردا ساعت ۹ صبح مطالعه زبان اضافه کن", sessionId = sessionId, idempotencyKey = key)

        // Same command with different key also prevented by Duplicate Task Prevention guard
        val dupReply = engine.processMessage("برای فردا ساعت ۹ صبح مطالعه زبان اضافه کن", sessionId = sessionId, idempotencyKey = "different_key")
        assertEquals("TASK_DUPLICATE_PREVENTED", dupReply.actionTag)

        val tomorrowTasks = repository.getActivitiesForDayOnce(JalaliCalendar.todayEpochDay() + 1)
        assertEquals(1, tomorrowTasks.size)
    }

    @Test
    fun dailyAndWeeklyReviews_auditRealDataPreventDuplicatesAndBuildStructuredPlans() = runTest {
        val engine = buildConversationEngine(isOnline = false)
        val sessionId = engine.memoryManager.getOrCreateDefaultSession()
        val today = JalaliCalendar.todayEpochDay()

        // Seed 2 completed tasks and 1 missed (past start time today) task
        val tDone1 = repository.saveActivity(ActivityTaskEntity(title = "نوشتن گزارش", dateEpochDay = today, priority = 3))
        val tDone2 = repository.saveActivity(ActivityTaskEntity(title = "مرتب‌سازی ایمیل‌ها", dateEpochDay = today, priority = 2))
        repository.toggleActivityComplete(repository.getActivityById(tDone1)!!)
        repository.toggleActivityComplete(repository.getActivityById(tDone2)!!)
        repository.saveActivity(
            ActivityTaskEntity(
                title = "تمرین الگوریتم",
                dateEpochDay = today,
                startTimeMinutes = 60, // 01:00 AM -> missed if current minute > 90 (or test via audit helper)
                durationMinutes = 30,
                priority = 3
            )
        )

        // Audit directly at 18:00 (1080 min) verifies Completed=2, Missed=1
        val audit = engine.dailyReviewEngine.auditDayActivities(today, currentMinuteOfDay = 18 * 60)
        assertEquals(2, audit.completed.size)
        assertEquals(1, audit.missed.size)

        // Morning review checkpoint with available time + energy saves once per day
        val morning = engine.dailyReviewEngine.runMorningCheckpoint(
            params = org.json.JSONObject("""{"availableMinutes":180,"energyLevel":"HIGH"}"""),
            userMessage = "مرور صبحگاهی",
            idempotencyKey = "morning_test"
        )
        assertEquals("MORNING_REVIEW", morning.actionTag)
        assertNotNull(repository.getDailyReviewOnce(today, "MORNING"))

        // Evening review records energy=LOW, obstacle=TIME, note, offers tomorrow plan -> confirm creates task!
        val evening = engine.dailyReviewEngine.submitEveningReview(
            energyLevel = ReviewEnergyLevel.LOW,
            mainObstacle = ReviewObstacle.TIME,
            note = "جلسات طولانی بود",
            epochDay = today,
            idempotencyKey = "evening_test"
        )
        assertEquals("EVENING_REVIEW", evening.actionTag)
        assertEquals("APPLY_STRUCTURED_PLAN", evening.pendingConfirmationType)
        val savedEvening = repository.getDailyReviewOnce(today, "EVENING")!!
        assertEquals("LOW", savedEvening.energyLevel)
        assertEquals("TIME", savedEvening.mainObstacle)
        assertEquals("جلسات طولانی بود", savedEvening.userNote)

        // Calling evening review without new inputs returns existing review instead of duplicating
        val duplicateCheck = engine.dailyReviewEngine.submitEveningReview(null, null, "", today)
        assertTrue(duplicateCheck.summaryText.contains("قبلاً ثبت شده"))

        // Weekly review persists analytics and offers structured next-week plan
        val weekly = engine.weeklyReviewEngine.generateWeeklyReview("weekly_test")
        assertEquals("WEEKLY_REVIEW", weekly.actionTag)
        val storedWeekly = repository.getWeeklyReviewOnce(today - 6)
        assertNotNull(storedWeekly)
        assertEquals(3, storedWeekly!!.totalTasks)
        assertEquals(2, storedWeekly.completedTasks)
        assertEquals("TIME", storedWeekly.topObstacle)

        // Confirm structured plan from weekly review creates structured future tasks
        if (weekly.pendingConfirmationPayload != null) {
            val applied = engine.planningEngine.applyStructuredPlan(weekly.pendingConfirmationPayload, "apply_weekly_plan")
            assertEquals("STRUCTURED_PLAN_APPLIED", applied.actionTag)
            assertTrue(repository.getActivitiesForDayOnce(today + 1).isNotEmpty())
        }
    }

    @Test
    fun planningConflicts_delayedGoalsAndCustomHabitRecurrence() = runTest {
        val engine = buildConversationEngine(isOnline = false)
        val today = JalaliCalendar.todayEpochDay()

        // Scheduling conflict detection
        val t1 = ActivityTaskEntity(title = "جلسه تیم", dateEpochDay = today, startTimeMinutes = 10 * 60, durationMinutes = 60)
        val t2 = ActivityTaskEntity(title = "کدریویو", dateEpochDay = today, startTimeMinutes = 10 * 60 + 30, durationMinutes = 30)
        val conflicts = engine.planningEngine.detectSchedulingConflicts(listOf(t1, t2))
        assertEquals(1, conflicts.size)

        // Delayed goal + milestones + timeline extension confirmation
        val overdueGoalId = repository.saveGoal(
            GoalEntity(
                title = "اتمام دوره معماری اندروید",
                startEpochDay = today - 20,
                endEpochDay = today - 2,
                status = "ACTIVE",
                progress = 20,
                priority = 3
            )
        )
        val splitRes = engine.goalEngine.splitGoal(org.json.JSONObject("""{"goalId":$overdueGoalId}"""), "تقسیم هدف")
        assertEquals("GOAL_SPLIT", splitRes.actionTag)
        assertEquals(4, repository.getGoalMilestonesOnce(overdueGoalId).size)

        val delayedCheck = engine.goalEngine.checkDelayedGoalsAndSuggest()
        assertEquals("DELAYED_GOALS", delayedCheck.actionTag)
        assertEquals("ADJUST_GOAL_TIMELINE", delayedCheck.pendingConfirmationType)
        val adjusted = engine.goalEngine.confirmAdjustGoalTimeline(delayedCheck.pendingConfirmationPayload)
        assertEquals("GOAL_UPDATED", adjusted.actionTag)
        assertTrue((repository.getGoalById(overdueGoalId)!!.endEpochDay ?: 0L) > today)

        // Custom habit recurrence (4 days per week)
        val customHabit = engine.habitEngine.createHabit(null, "عادت مطالعه زبان ۴ روز در هفته", "custom_habit_key")
        assertEquals("HABIT_CREATED", customHabit.actionTag)
        val savedHabit = repository.getHabitById(customHabit.createdEntityId!!)!!
        assertEquals("CUSTOM", savedHabit.frequencyType)
        assertEquals(4, savedHabit.targetDaysPerWeek)
    }

    @Test
    fun conversationEngine_unavailableService_returnsHonestErrorForGeneralChat() = runTest {
        val engine = buildConversationEngine(isOnline = false)
        val sessionId = engine.memoryManager.getOrCreateDefaultSession()

        val reply = engine.processMessage("تفاوت کاتلین و جاوا در اندروید چیست؟", sessionId = sessionId)
        assertTrue(reply.isError)
        assertTrue(reply.text.contains("در دسترس نیست") || reply.text.contains("پیکربندی نشده") || reply.text.contains("اتصال اینترنت") || reply.text.contains("تنظیم نشده است"))
    }
}
