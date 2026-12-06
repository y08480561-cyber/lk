package com.example.data.repository

import com.example.data.local.AppDatabase
import com.example.data.local.entity.ActivityTaskEntity
import com.example.data.local.entity.AssistantMessageEntity
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.ConversationSessionEntity
import com.example.data.local.entity.DailyReviewEntity
import com.example.data.local.entity.GoalEntity
import com.example.data.local.entity.GoalMilestoneEntity
import com.example.data.local.entity.HabitEntity
import com.example.data.local.entity.HabitLogEntity
import com.example.data.local.entity.IdempotencyRecordEntity
import com.example.data.local.entity.NoteEntity
import com.example.data.local.entity.ReminderEntity
import com.example.data.local.entity.RoutineEntity
import com.example.data.local.entity.RoutineStepEntity
import com.example.data.local.entity.UserMemoryEntity
import com.example.data.local.entity.WeeklyReviewEntity
import com.example.utilities.JalaliCalendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

class PlannerRepository(private val db: AppDatabase) {
    private val categoryDao = db.categoryDao()
    private val goalDao = db.goalDao()
    private val goalMilestoneDao = db.goalMilestoneDao()
    private val habitDao = db.habitDao()
    private val habitLogDao = db.habitLogDao()
    private val activityDao = db.activityDao()
    private val routineDao = db.routineDao()
    private val routineStepDao = db.routineStepDao()
    private val reminderDao = db.reminderDao()
    private val sessionDao = db.conversationSessionDao()
    private val assistantDao = db.assistantMessageDao()
    private val memoryDao = db.userMemoryDao()
    private val dailyReviewDao = db.dailyReviewDao()
    private val weeklyReviewDao = db.weeklyReviewDao()
    private val idempotencyDao = db.idempotencyDao()
    private val noteDao = db.noteDao()

    val categories: Flow<List<CategoryEntity>> = categoryDao.observeAll()
    val goals: Flow<List<GoalEntity>> = goalDao.observeAll()
    val goalMilestones: Flow<List<GoalMilestoneEntity>> = goalMilestoneDao.observeAll()
    val habits: Flow<List<HabitEntity>> = habitDao.observeAll()
    val habitLogs: Flow<List<HabitLogEntity>> = habitLogDao.observeAll()
    val activities: Flow<List<ActivityTaskEntity>> = activityDao.observeAll()
    val routines: Flow<List<RoutineEntity>> = routineDao.observeAll()
    val routineSteps: Flow<List<RoutineStepEntity>> = routineStepDao.observeAll()
    val reminders: Flow<List<ReminderEntity>> = reminderDao.observeAll()
    val assistantMessages: Flow<List<AssistantMessageEntity>> = assistantDao.observeAll()
    val conversationSessions: Flow<List<ConversationSessionEntity>> = sessionDao.observeAll()
    val userMemories: Flow<List<UserMemoryEntity>> = memoryDao.observeAll()
    val dailyReviews: Flow<List<DailyReviewEntity>> = dailyReviewDao.observeAll()
    val weeklyReviews: Flow<List<WeeklyReviewEntity>> = weeklyReviewDao.observeAll()
    val notes: Flow<List<NoteEntity>> = noteDao.observeAll()

    suspend fun ensureDefaultCategories() {
        if (categoryDao.getAllOnce().isEmpty()) {
            categoryDao.insertAll(AppDatabase.defaultCategories)
        }
    }

    suspend fun ensureDefaultSession(): Long {
        val existing = sessionDao.getAllOnce()
        if (existing.isNotEmpty()) return existing.first().id
        return sessionDao.insert(ConversationSessionEntity(id = 1L, title = "گفتگوی اصلی"))
    }

    // Categories
    suspend fun saveCategory(category: CategoryEntity): Long = categoryDao.insert(category)
    suspend fun updateCategory(category: CategoryEntity) = categoryDao.update(category)
    suspend fun deleteCategory(category: CategoryEntity) = categoryDao.delete(category)
    suspend fun getCategoriesOnce(): List<CategoryEntity> = categoryDao.getAllOnce()

    // Goals
    suspend fun saveGoal(goal: GoalEntity): Long = goalDao.insert(goal)
    suspend fun updateGoal(goal: GoalEntity) = goalDao.update(goal)
    suspend fun deleteGoal(id: Long) {
        reminderDao.deleteForTarget("GOAL", id)
        goalDao.deleteById(id)
    }

    suspend fun getGoalById(id: Long): GoalEntity? = goalDao.getByIdOnce(id)
    suspend fun getGoalsOnce(): List<GoalEntity> = goalDao.getAllOnce()
    suspend fun searchGoalsOnce(query: String): List<GoalEntity> =
        if (query.isBlank()) goalDao.getAllOnce() else goalDao.search(query.trim())

    // Goal Milestones
    suspend fun getGoalMilestonesOnce(goalId: Long): List<GoalMilestoneEntity> =
        goalMilestoneDao.getByGoalOnce(goalId)

    suspend fun saveGoalMilestone(milestone: GoalMilestoneEntity): Long =
        goalMilestoneDao.insert(milestone)

    suspend fun saveGoalMilestones(milestones: List<GoalMilestoneEntity>) =
        goalMilestoneDao.insertAll(milestones)

    suspend fun toggleGoalMilestone(milestone: GoalMilestoneEntity) {
        goalMilestoneDao.update(milestone.copy(isCompleted = !milestone.isCompleted))
        recalculateGoalProgressFromTasks(milestone.goalId)
    }

    suspend fun recalculateGoalProgressFromTasks(goalId: Long) {
        val goal = goalDao.getByIdOnce(goalId) ?: return
        val linkedTasks = activityDao.getByGoalOnce(goalId)
        val milestones = goalMilestoneDao.getByGoalOnce(goalId)
        val totalItems = linkedTasks.size + milestones.size
        if (totalItems > 0) {
            val doneCount = linkedTasks.count { it.isCompleted } + milestones.count { it.isCompleted }
            val pct = (doneCount * 100) / totalItems
            val newStatus = when {
                pct == 100 -> "COMPLETED"
                goal.status == "COMPLETED" && pct < 100 -> "ACTIVE"
                else -> goal.status
            }
            goalDao.update(
                goal.copy(
                    progress = pct,
                    status = newStatus,
                    completedAt = if (newStatus == "COMPLETED") System.currentTimeMillis() else null
                )
            )
        }
    }

    // Habits & Streaks
    suspend fun saveHabit(habit: HabitEntity): Long = habitDao.insert(habit)
    suspend fun updateHabit(habit: HabitEntity) = habitDao.update(habit)
    suspend fun deleteHabit(id: Long) {
        reminderDao.deleteForTarget("HABIT", id)
        habitDao.deleteById(id)
    }

    suspend fun getHabitById(id: Long): HabitEntity? = habitDao.getByIdOnce(id)
    suspend fun getHabitsOnce(): List<HabitEntity> = habitDao.getAllOnce()
    suspend fun getHabitLogsForHabitOnce(habitId: Long): List<HabitLogEntity> =
        habitLogDao.getLogsForHabit(habitId)

    suspend fun getHabitLogsSinceOnce(sinceEpochDay: Long): List<HabitLogEntity> =
        habitLogDao.getLogsSince(sinceEpochDay)

    suspend fun toggleHabitCompletion(habitId: Long, epochDay: Long): Boolean {
        val existing = habitLogDao.getLogForDay(habitId, epochDay)
        val completedNow = if (existing == null) {
            habitLogDao.insert(HabitLogEntity(habitId = habitId, epochDay = epochDay, completed = true))
            true
        } else {
            habitLogDao.deleteForDay(habitId, epochDay)
            false
        }
        recomputeHabitStreak(habitId)
        return completedNow
    }

    private suspend fun recomputeHabitStreak(habitId: Long) {
        val habit = habitDao.getByIdOnce(habitId) ?: return
        val logs = habitLogDao.getLogsForHabit(habitId).filter { it.completed }
        val daySet = logs.map { it.epochDay }.toHashSet()
        val today = JalaliCalendar.todayEpochDay()

        var currentStreak = 0
        var cursor = if (daySet.contains(today)) today else today - 1
        while (daySet.contains(cursor)) {
            currentStreak++
            cursor--
        }

        val sorted = daySet.sorted()
        var best = 0
        var run = 0
        var prev: Long? = null
        for (d in sorted) {
            run = if (prev != null && d == prev + 1) run + 1 else 1
            if (run > best) best = run
            prev = d
        }
        val finalBest = maxOf(habit.bestStreak, best, currentStreak)
        val newStatus = if (habit.status == "NOT_STARTED" && daySet.isNotEmpty()) "ACTIVE" else habit.status
        habitDao.update(
            habit.copy(
                currentStreak = currentStreak,
                bestStreak = finalBest,
                status = newStatus
            )
        )
    }

    // Activities / Tasks
    suspend fun saveActivity(activity: ActivityTaskEntity): Long {
        val id = activityDao.insert(activity)
        activity.goalId?.let { recalculateGoalProgressFromTasks(it) }
        return id
    }

    suspend fun updateActivity(activity: ActivityTaskEntity) {
        activityDao.update(activity)
        activity.goalId?.let { recalculateGoalProgressFromTasks(it) }
    }

    suspend fun toggleActivityComplete(activity: ActivityTaskEntity) {
        val nowDone = !activity.isCompleted
        val updated = activity.copy(
            isCompleted = nowDone,
            completedAt = if (nowDone) System.currentTimeMillis() else null
        )
        activityDao.update(updated)
        updated.goalId?.let { recalculateGoalProgressFromTasks(it) }
    }

    suspend fun deleteActivity(activity: ActivityTaskEntity) {
        reminderDao.deleteForTarget("ACTIVITY", activity.id)
        activityDao.deleteById(activity.id)
        activity.goalId?.let { recalculateGoalProgressFromTasks(it) }
    }

    suspend fun getActivityById(id: Long): ActivityTaskEntity? = activityDao.getByIdOnce(id)
    suspend fun getActivitiesForDayOnce(epochDay: Long): List<ActivityTaskEntity> =
        activityDao.getForDayOnce(epochDay)
    suspend fun getAllActivitiesOnce(): List<ActivityTaskEntity> = activityDao.getAllOnce()
    suspend fun getActivitiesBetweenDaysOnce(startDay: Long, endDay: Long): List<ActivityTaskEntity> =
        activityDao.getBetweenDaysOnce(startDay, endDay)

    // Routines
    suspend fun saveRoutine(routine: RoutineEntity): Long = routineDao.insert(routine)
    suspend fun updateRoutine(routine: RoutineEntity) = routineDao.update(routine)
    suspend fun deleteRoutine(id: Long) {
        reminderDao.deleteForTarget("ROUTINE", id)
        routineDao.deleteById(id)
    }

    suspend fun addRoutineStep(step: RoutineStepEntity): Long = routineStepDao.insert(step)
    suspend fun deleteRoutineStep(stepId: Long) = routineStepDao.deleteById(stepId)

    suspend fun toggleRoutineStepToday(step: RoutineStepEntity, todayEpochDay: Long) {
        val isDoneToday = step.completedEpochDay == todayEpochDay
        routineStepDao.update(
            step.copy(completedEpochDay = if (isDoneToday) null else todayEpochDay)
        )
        val routine = routineDao.getByIdOnce(step.routineId) ?: return
        val allSteps = routineStepDao.getByRoutineOnce(step.routineId)
        val allDone = allSteps.isNotEmpty() && allSteps.all { it.completedEpochDay == todayEpochDay }
        if (allDone && routine.lastCompletedEpochDay != todayEpochDay) {
            routineDao.update(
                routine.copy(
                    lastCompletedEpochDay = todayEpochDay,
                    completionCount = routine.completionCount + 1
                )
            )
        } else if (!allDone && routine.lastCompletedEpochDay == todayEpochDay) {
            routineDao.update(
                routine.copy(
                    lastCompletedEpochDay = null,
                    completionCount = (routine.completionCount - 1).coerceAtLeast(0)
                )
            )
        }
    }

    suspend fun getRoutinesOnce(): List<RoutineEntity> = routineDao.getAllOnce()
    suspend fun getRoutineById(id: Long): RoutineEntity? = routineDao.getByIdOnce(id)
    suspend fun getRoutineStepsOnce(routineId: Long): List<RoutineStepEntity> =
        routineStepDao.getByRoutineOnce(routineId)

    // Notes
    suspend fun saveNote(note: NoteEntity): Long = noteDao.insert(note)
    suspend fun updateNote(note: NoteEntity) = noteDao.update(note.copy(updatedAt = System.currentTimeMillis()))
    suspend fun deleteNote(id: Long) = noteDao.deleteById(id)
    suspend fun getNoteById(id: Long): NoteEntity? = noteDao.getByIdOnce(id)
    suspend fun getNotesOnce(): List<NoteEntity> = noteDao.getAllOnce()
    suspend fun searchNotesOnce(query: String): List<NoteEntity> =
        if (query.isBlank()) noteDao.getAllOnce() else noteDao.search(query.trim())

    // Reminders
    suspend fun replaceReminderForTarget(reminder: ReminderEntity): Long {
        reminderDao.deleteForTarget(reminder.targetType, reminder.targetId)
        return reminderDao.insert(reminder)
    }

    suspend fun removeReminderForTarget(targetType: String, targetId: Long) {
        reminderDao.deleteForTarget(targetType, targetId)
    }

    suspend fun getRemindersForTarget(targetType: String, targetId: Long): List<ReminderEntity> =
        reminderDao.getForTarget(targetType, targetId)

    suspend fun getAllRemindersOnce(): List<ReminderEntity> = reminderDao.getAllOnce()

    suspend fun deleteReminderById(id: Long) = reminderDao.deleteById(id)

    // Conversation Sessions & Paginated Messages
    suspend fun createConversationSession(title: String = "گفتگوی جدید"): Long =
        sessionDao.insert(ConversationSessionEntity(title = title))

    suspend fun getConversationSessionsOnce(): List<ConversationSessionEntity> =
        sessionDao.getAllOnce()

    suspend fun touchConversationSession(sessionId: Long, possibleTitle: String? = null) {
        val session = sessionDao.getByIdOnce(sessionId) ?: run {
            sessionDao.insert(
                ConversationSessionEntity(
                    id = sessionId,
                    title = possibleTitle?.take(36)?.ifBlank { "گفتگوی جدید" } ?: "گفتگوی جدید"
                )
            )
            return
        }
        val updatedTitle = if (
            (session.title == "گفتگوی جدید" || session.title == "گفتگوی اصلی") &&
            !possibleTitle.isNullOrBlank()
        ) {
            possibleTitle.trim().take(36)
        } else {
            session.title
        }
        sessionDao.update(
            session.copy(
                title = updatedTitle,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun renameConversationSession(sessionId: Long, newTitle: String): Boolean {
        val clean = newTitle.trim().take(48)
        if (clean.isBlank()) return false
        sessionDao.updateTitle(sessionId, clean, System.currentTimeMillis())
        return true
    }

    suspend fun deleteConversationSession(sessionId: Long) {
        assistantDao.clearSession(sessionId)
        db.conversationMemoryDao().deleteByConversationId(sessionId)
        sessionDao.deleteById(sessionId)
    }

    fun observeSessionMessagesWindow(sessionId: Long, limit: Int): Flow<List<AssistantMessageEntity>> =
        assistantDao.observeWindowForSession(sessionId, limit)

    suspend fun getConversationMessagesPage(
        sessionId: Long,
        pageNumber: Int,
        pageSize: Int
    ): List<AssistantMessageEntity> =
        assistantDao.getMessagesPage(sessionId, pageNumber.coerceAtLeast(0), pageSize.coerceIn(1, 100))

    fun observeSessionMessageCount(sessionId: Long): Flow<Int> =
        assistantDao.observeCountForSession(sessionId)

    suspend fun addAssistantMessage(message: AssistantMessageEntity): Long {
        if (sessionDao.getByIdOnce(message.sessionId) == null) {
            sessionDao.insert(ConversationSessionEntity(id = message.sessionId, title = "گفتگوی اصلی"))
        }
        if (message.isFromUser) {
            touchConversationSession(message.sessionId, message.text)
        } else {
            touchConversationSession(message.sessionId, null)
        }
        return assistantDao.insert(message)
    }

    suspend fun updateAssistantMessage(message: AssistantMessageEntity) =
        assistantDao.update(message)

    suspend fun getAssistantMessageById(id: Long): AssistantMessageEntity? =
        assistantDao.getByIdOnce(id)

    suspend fun getPendingConfirmationForSession(sessionId: Long): AssistantMessageEntity? =
        assistantDao.getPendingConfirmationForSession(sessionId)

    suspend fun getRecentAssistantMessagesForSessionOnce(
        sessionId: Long,
        limit: Int = 10
    ): List<AssistantMessageEntity> =
        assistantDao.getRecentForSessionOnce(sessionId, limit).reversed()

    suspend fun getRecentAssistantMessagesOnce(limit: Int = 10): List<AssistantMessageEntity> =
        assistantDao.getRecentOnce(limit).reversed()

    suspend fun clearSessionMessages(sessionId: Long) = assistantDao.clearSession(sessionId)

    suspend fun clearAssistantMessages() = assistantDao.clearAll()

    // Multi-level User Memory
    suspend fun getConsentedUserMemoriesOnce(): List<UserMemoryEntity> =
        memoryDao.getConsentedOnce()

    suspend fun getAllUserMemoriesOnce(): List<UserMemoryEntity> =
        memoryDao.getAllOnce()

    suspend fun searchUserMemoriesOnce(query: String): List<UserMemoryEntity> =
        if (query.isBlank()) memoryDao.getAllOnce() else memoryDao.search(query.trim())

    suspend fun saveUserMemory(memory: UserMemoryEntity): Long =
        memoryDao.insert(memory)

    suspend fun updateUserMemory(memory: UserMemoryEntity) =
        memoryDao.update(memory.copy(updatedAt = System.currentTimeMillis()))

    suspend fun deleteUserMemory(id: Long) =
        memoryDao.deleteById(id)

    // Daily & Weekly Reviews
    suspend fun getDailyReviewOnce(epochDay: Long, phase: String): DailyReviewEntity? =
        dailyReviewDao.getForDayAndPhase(epochDay, phase)

    suspend fun getRecentDailyReviewsOnce(limit: Int = 14): List<DailyReviewEntity> =
        dailyReviewDao.getRecentOnce(limit)

    suspend fun saveDailyReview(review: DailyReviewEntity): Long =
        dailyReviewDao.insert(review)

    suspend fun getWeeklyReviewOnce(weekStartEpochDay: Long): WeeklyReviewEntity? =
        weeklyReviewDao.getForWeekOnce(weekStartEpochDay)

    suspend fun getRecentWeeklyReviewsOnce(limit: Int = 8): List<WeeklyReviewEntity> =
        weeklyReviewDao.getRecentOnce(limit)

    suspend fun saveWeeklyReview(review: WeeklyReviewEntity): Long =
        weeklyReviewDao.insert(review)

    // Idempotency Keys
    suspend fun getIdempotencyRecord(key: String): IdempotencyRecordEntity? =
        idempotencyDao.getByKey(key)

    suspend fun saveIdempotencyRecord(record: IdempotencyRecordEntity) =
        idempotencyDao.insert(record)

    // Reset all local data (user requested in settings)
    suspend fun clearAllLocalData() = withContext(Dispatchers.IO) {
        db.clearAllTables()
        categoryDao.insertAll(AppDatabase.defaultCategories)
        sessionDao.insert(ConversationSessionEntity(id = 1L, title = "گفتگوی اصلی"))
    }
}
