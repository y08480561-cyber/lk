package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.example.data.local.entity.ActivityTaskEntity
import com.example.data.local.entity.AssistantMessageEntity
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.ConversationMemoryEntity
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
import kotlinx.coroutines.flow.Flow

@Dao
interface CategoryDao {
    @Query("SELECT * FROM categories ORDER BY isDefault DESC, id ASC")
    fun observeAll(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories ORDER BY isDefault DESC, id ASC")
    suspend fun getAllOnce(): List<CategoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(category: CategoryEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(categories: List<CategoryEntity>)

    @Update
    suspend fun update(category: CategoryEntity)

    @Delete
    suspend fun delete(category: CategoryEntity)
}

@Dao
interface GoalDao {
    @Query("SELECT * FROM goals ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<GoalEntity>>

    @Query("SELECT * FROM goals WHERE id = :id")
    fun observeById(id: Long): Flow<GoalEntity?>

    @Query("SELECT * FROM goals ORDER BY createdAt DESC")
    suspend fun getAllOnce(): List<GoalEntity>

    @Query("SELECT * FROM goals WHERE id = :id")
    suspend fun getByIdOnce(id: Long): GoalEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(goal: GoalEntity): Long

    @Update
    suspend fun update(goal: GoalEntity)

    @Query("SELECT * FROM goals WHERE title LIKE '%' || :query || '%' OR description LIKE '%' || :query || '%' ORDER BY createdAt DESC")
    suspend fun search(query: String): List<GoalEntity>

    @Query("DELETE FROM goals WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface HabitDao {
    @Query("SELECT * FROM habits ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<HabitEntity>>

    @Query("SELECT * FROM habits ORDER BY createdAt DESC")
    suspend fun getAllOnce(): List<HabitEntity>

    @Query("SELECT * FROM habits WHERE id = :id")
    suspend fun getByIdOnce(id: Long): HabitEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(habit: HabitEntity): Long

    @Update
    suspend fun update(habit: HabitEntity)

    @Query("DELETE FROM habits WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface HabitLogDao {
    @Query("SELECT * FROM habit_logs ORDER BY epochDay DESC")
    fun observeAll(): Flow<List<HabitLogEntity>>

    @Query("SELECT * FROM habit_logs WHERE habitId = :habitId ORDER BY epochDay DESC")
    suspend fun getLogsForHabit(habitId: Long): List<HabitLogEntity>

    @Query("SELECT * FROM habit_logs WHERE epochDay >= :sinceEpochDay ORDER BY epochDay DESC")
    suspend fun getLogsSince(sinceEpochDay: Long): List<HabitLogEntity>

    @Query("SELECT * FROM habit_logs WHERE habitId = :habitId AND epochDay = :epochDay LIMIT 1")
    suspend fun getLogForDay(habitId: Long, epochDay: Long): HabitLogEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(log: HabitLogEntity): Long

    @Query("DELETE FROM habit_logs WHERE habitId = :habitId AND epochDay = :epochDay")
    suspend fun deleteForDay(habitId: Long, epochDay: Long)
}

@Dao
interface ActivityDao {
    @Query("SELECT * FROM activities ORDER BY dateEpochDay ASC, startTimeMinutes ASC, priority DESC, createdAt DESC")
    fun observeAll(): Flow<List<ActivityTaskEntity>>

    @Query("SELECT * FROM activities WHERE goalId = :goalId ORDER BY isCompleted ASC, dateEpochDay ASC")
    fun observeByGoal(goalId: Long): Flow<List<ActivityTaskEntity>>

    @Query("SELECT * FROM activities WHERE dateEpochDay = :epochDay AND isArchived = 0")
    suspend fun getForDayOnce(epochDay: Long): List<ActivityTaskEntity>

    @Query("SELECT * FROM activities WHERE goalId = :goalId")
    suspend fun getByGoalOnce(goalId: Long): List<ActivityTaskEntity>

    @Query("SELECT * FROM activities WHERE id = :id")
    suspend fun getByIdOnce(id: Long): ActivityTaskEntity?

    @Query("SELECT * FROM activities WHERE isArchived = 0 ORDER BY dateEpochDay ASC, startTimeMinutes ASC")
    suspend fun getAllOnce(): List<ActivityTaskEntity>

    @Query("SELECT * FROM activities WHERE isArchived = 0 AND dateEpochDay BETWEEN :startDay AND :endDay ORDER BY dateEpochDay ASC, startTimeMinutes ASC")
    suspend fun getBetweenDaysOnce(startDay: Long, endDay: Long): List<ActivityTaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(activity: ActivityTaskEntity): Long

    @Update
    suspend fun update(activity: ActivityTaskEntity)

    @Query("DELETE FROM activities WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface RoutineDao {
    @Query("SELECT * FROM routines ORDER BY executionHour ASC, executionMinute ASC, createdAt DESC")
    fun observeAll(): Flow<List<RoutineEntity>>

    @Query("SELECT * FROM routines ORDER BY executionHour ASC, executionMinute ASC")
    suspend fun getAllOnce(): List<RoutineEntity>

    @Query("SELECT * FROM routines WHERE id = :id")
    suspend fun getByIdOnce(id: Long): RoutineEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(routine: RoutineEntity): Long

    @Update
    suspend fun update(routine: RoutineEntity)

    @Query("DELETE FROM routines WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface RoutineStepDao {
    @Query("SELECT * FROM routine_steps ORDER BY orderIndex ASC, id ASC")
    fun observeAll(): Flow<List<RoutineStepEntity>>

    @Query("SELECT * FROM routine_steps WHERE routineId = :routineId ORDER BY orderIndex ASC, id ASC")
    suspend fun getByRoutineOnce(routineId: Long): List<RoutineStepEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(step: RoutineStepEntity): Long

    @Update
    suspend fun update(step: RoutineStepEntity)

    @Query("DELETE FROM routine_steps WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface ReminderDao {
    @Query("SELECT * FROM reminders ORDER BY epochDay ASC, hour ASC, minute ASC")
    fun observeAll(): Flow<List<ReminderEntity>>

    @Query("SELECT * FROM reminders")
    suspend fun getAllOnce(): List<ReminderEntity>

    @Query("SELECT * FROM reminders WHERE targetType = :type AND targetId = :targetId")
    suspend fun getForTarget(type: String, targetId: Long): List<ReminderEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(reminder: ReminderEntity): Long

    @Query("DELETE FROM reminders WHERE targetType = :type AND targetId = :targetId")
    suspend fun deleteForTarget(type: String, targetId: Long)

    @Query("DELETE FROM reminders WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface ConversationSessionDao {
    @Query("SELECT * FROM conversation_sessions ORDER BY updatedAt DESC, id DESC")
    fun observeAll(): Flow<List<ConversationSessionEntity>>

    @Query("SELECT * FROM conversation_sessions ORDER BY updatedAt DESC, id DESC")
    suspend fun getAllOnce(): List<ConversationSessionEntity>

    @Query("SELECT * FROM conversation_sessions WHERE id = :id")
    suspend fun getByIdOnce(id: Long): ConversationSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(session: ConversationSessionEntity): Long

    @Update
    suspend fun update(session: ConversationSessionEntity)

    @Query("UPDATE conversation_sessions SET title = :newTitle, updatedAt = :updatedAt WHERE id = :conversationId")
    suspend fun updateTitle(conversationId: Long, newTitle: String, updatedAt: Long)

    @Query("DELETE FROM conversation_sessions WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface AssistantMessageDao {
    @Query("SELECT * FROM assistant_messages ORDER BY timestamp ASC, id ASC")
    fun observeAll(): Flow<List<AssistantMessageEntity>>

    @Query(
        """
        SELECT * FROM (
            SELECT * FROM assistant_messages
            WHERE sessionId = :sessionId
            ORDER BY timestamp DESC, id DESC
            LIMIT :limit
        ) ORDER BY timestamp ASC, id ASC
        """
    )
    fun observeWindowForSession(sessionId: Long, limit: Int): Flow<List<AssistantMessageEntity>>

    @Query(
        """
        SELECT * FROM (
            SELECT * FROM assistant_messages
            WHERE sessionId = :conversationId
            ORDER BY timestamp DESC, id DESC
            LIMIT :pageSize OFFSET (:pageNumber * :pageSize)
        ) ORDER BY timestamp ASC, id ASC
        """
    )
    suspend fun getMessagesPage(
        conversationId: Long,
        pageNumber: Int,
        pageSize: Int
    ): List<AssistantMessageEntity>

    @Query("SELECT * FROM assistant_messages WHERE sessionId = :conversationId ORDER BY timestamp ASC, id ASC")
    suspend fun getAllForSessionOnce(conversationId: Long): List<AssistantMessageEntity>

    @Query("SELECT COUNT(*) FROM assistant_messages WHERE sessionId = :sessionId")
    fun observeCountForSession(sessionId: Long): Flow<Int>

    @Query("SELECT COUNT(*) FROM assistant_messages WHERE sessionId = :conversationId")
    suspend fun getCountForSessionOnce(conversationId: Long): Int

    @Query("SELECT * FROM assistant_messages WHERE sessionId = :sessionId ORDER BY timestamp DESC, id DESC LIMIT :limit")
    suspend fun getRecentForSessionOnce(sessionId: Long, limit: Int): List<AssistantMessageEntity>

    @Query("SELECT * FROM assistant_messages ORDER BY timestamp DESC, id DESC LIMIT :limit")
    suspend fun getRecentOnce(limit: Int): List<AssistantMessageEntity>

    @Query("SELECT * FROM assistant_messages WHERE sessionId = :conversationId AND clientMessageId = :clientMessageId LIMIT 1")
    suspend fun getByClientMessageId(conversationId: Long, clientMessageId: String): AssistantMessageEntity?

    @Query("SELECT * FROM assistant_messages WHERE sessionId = :sessionId AND pendingActionStatus = 'PENDING' ORDER BY timestamp DESC, id DESC LIMIT 1")
    suspend fun getPendingConfirmationForSession(sessionId: Long): AssistantMessageEntity?

    @Query("SELECT * FROM assistant_messages WHERE id = :id")
    suspend fun getByIdOnce(id: Long): AssistantMessageEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(message: AssistantMessageEntity): Long

    @Update
    suspend fun update(message: AssistantMessageEntity)

    @Query("UPDATE assistant_messages SET deliveryStatus = :status WHERE id = :messageId")
    suspend fun updateDeliveryStatus(messageId: Long, status: String)

    @Query("DELETE FROM assistant_messages WHERE sessionId = :sessionId")
    suspend fun clearSession(sessionId: Long)

    @Query("DELETE FROM assistant_messages")
    suspend fun clearAll()
}

@Dao
interface ConversationMemoryDao {
    @Query("SELECT * FROM conversation_memories WHERE conversationId = :conversationId LIMIT 1")
    suspend fun getByConversationIdOnce(conversationId: Long): ConversationMemoryEntity?

    @Query("SELECT * FROM conversation_memories WHERE conversationId = :conversationId LIMIT 1")
    fun observeByConversationId(conversationId: Long): Flow<ConversationMemoryEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(memory: ConversationMemoryEntity): Long

    @Query("DELETE FROM conversation_memories WHERE conversationId = :conversationId")
    suspend fun deleteByConversationId(conversationId: Long)
}

@Dao
interface UserMemoryDao {
    @Query("SELECT * FROM user_memories ORDER BY updatedAt DESC, id DESC")
    fun observeAll(): Flow<List<UserMemoryEntity>>

    @Query("SELECT * FROM user_memories WHERE consentGranted = 1 ORDER BY updatedAt DESC, id DESC")
    suspend fun getConsentedOnce(): List<UserMemoryEntity>

    @Query("SELECT * FROM user_memories ORDER BY updatedAt DESC, id DESC")
    suspend fun getAllOnce(): List<UserMemoryEntity>

    @Query("SELECT * FROM user_memories WHERE content LIKE '%' || :query || '%' OR level LIKE '%' || :query || '%' ORDER BY updatedAt DESC")
    suspend fun search(query: String): List<UserMemoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(memory: UserMemoryEntity): Long

    @Update
    suspend fun update(memory: UserMemoryEntity)

    @Query("DELETE FROM user_memories WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface GoalMilestoneDao {
    @Query("SELECT * FROM goal_milestones ORDER BY orderIndex ASC, id ASC")
    fun observeAll(): Flow<List<GoalMilestoneEntity>>

    @Query("SELECT * FROM goal_milestones WHERE goalId = :goalId ORDER BY orderIndex ASC, id ASC")
    suspend fun getByGoalOnce(goalId: Long): List<GoalMilestoneEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(milestone: GoalMilestoneEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(milestones: List<GoalMilestoneEntity>)

    @Update
    suspend fun update(milestone: GoalMilestoneEntity)

    @Query("DELETE FROM goal_milestones WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface DailyReviewDao {
    @Query("SELECT * FROM daily_reviews ORDER BY epochDay DESC, createdAt DESC")
    fun observeAll(): Flow<List<DailyReviewEntity>>

    @Query("SELECT * FROM daily_reviews WHERE epochDay = :epochDay AND reviewPhase = :phase LIMIT 1")
    suspend fun getForDayAndPhase(epochDay: Long, phase: String): DailyReviewEntity?

    @Query("SELECT * FROM daily_reviews ORDER BY epochDay DESC LIMIT :limit")
    suspend fun getRecentOnce(limit: Int = 14): List<DailyReviewEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(review: DailyReviewEntity): Long

    @Update
    suspend fun update(review: DailyReviewEntity)
}

@Dao
interface WeeklyReviewDao {
    @Query("SELECT * FROM weekly_reviews ORDER BY weekStartEpochDay DESC")
    fun observeAll(): Flow<List<WeeklyReviewEntity>>

    @Query("SELECT * FROM weekly_reviews WHERE weekStartEpochDay = :weekStartEpochDay LIMIT 1")
    suspend fun getForWeekOnce(weekStartEpochDay: Long): WeeklyReviewEntity?

    @Query("SELECT * FROM weekly_reviews ORDER BY weekStartEpochDay DESC LIMIT :limit")
    suspend fun getRecentOnce(limit: Int = 8): List<WeeklyReviewEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(review: WeeklyReviewEntity): Long
}

@Dao
interface IdempotencyDao {
    @Query("SELECT * FROM idempotency_records WHERE idempotencyKey = :key LIMIT 1")
    suspend fun getByKey(key: String): IdempotencyRecordEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(record: IdempotencyRecordEntity): Long

    @Query("DELETE FROM idempotency_records WHERE createdAt < :cutoffMs")
    suspend fun pruneOlderThan(cutoffMs: Long)
}

@Dao
interface NoteDao {
    @Query("SELECT * FROM notes ORDER BY isPinned DESC, updatedAt DESC, id DESC")
    fun observeAll(): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes ORDER BY isPinned DESC, updatedAt DESC, id DESC")
    suspend fun getAllOnce(): List<NoteEntity>

    @Query("SELECT * FROM notes WHERE id = :id LIMIT 1")
    suspend fun getByIdOnce(id: Long): NoteEntity?

    @Query("SELECT * FROM notes WHERE title LIKE '%' || :query || '%' OR content LIKE '%' || :query || '%' OR categoryTag LIKE '%' || :query || '%' ORDER BY isPinned DESC, updatedAt DESC")
    suspend fun search(query: String): List<NoteEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(note: NoteEntity): Long

    @Update
    suspend fun update(note: NoteEntity)

    @Query("DELETE FROM notes WHERE id = :id")
    suspend fun deleteById(id: Long)
}
