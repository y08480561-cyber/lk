package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "categories")
data class CategoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val colorHex: Long,
    val iconKey: String = "category",
    val isDefault: Boolean = false
)

@Entity(
    tableName = "goals",
    indices = [Index("categoryId"), Index("status")]
)
data class GoalEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val description: String = "",
    val categoryId: Long? = null,
    val startEpochDay: Long,
    val endEpochDay: Long? = null,
    val status: String = "ACTIVE", // ACTIVE, NOT_STARTED, COMPLETED, ARCHIVED
    val progress: Int = 0,          // 0..100
    val priority: Int = 2,          // 1..3
    val reminderEnabled: Boolean = false,
    val reminderHour: Int = 9,
    val reminderMinute: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null,
    val targetAmount: Double? = null,
    val currentAmount: Double = 0.0,
    val amountUnit: String = ""
)

@Entity(
    tableName = "habits",
    indices = [Index("categoryId"), Index("status")]
)
data class HabitEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val description: String = "",
    val categoryId: Long? = null,
    val frequencyType: String = "DAILY", // DAILY, WEEKLY, CUSTOM
    val targetDaysPerWeek: Int = 7,
    val startEpochDay: Long,
    val status: String = "ACTIVE",       // ACTIVE, NOT_STARTED, ARCHIVED
    val currentStreak: Int = 0,
    val bestStreak: Int = 0,
    val reminderEnabled: Boolean = false,
    val reminderHour: Int = 8,
    val reminderMinute: Int = 30,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "habit_logs",
    foreignKeys = [
        ForeignKey(
            entity = HabitEntity::class,
            parentColumns = ["id"],
            childColumns = ["habitId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("habitId"), Index("epochDay"), Index(value = ["habitId", "epochDay"], unique = true)]
)
data class HabitLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val habitId: Long,
    val epochDay: Long,
    val completed: Boolean = true,
    val completedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "activities",
    indices = [Index("dateEpochDay"), Index("categoryId"), Index("goalId")]
)
data class ActivityTaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val description: String = "",
    val categoryId: Long? = null,
    val goalId: Long? = null,
    val dateEpochDay: Long,
    val startTimeMinutes: Int? = null, // 0..1439
    val durationMinutes: Int = 30,
    val priority: Int = 2,             // 1=LOW, 2=MEDIUM, 3=HIGH
    val isCompleted: Boolean = false,
    val isArchived: Boolean = false,
    val reminderEnabled: Boolean = false,
    val reminderHour: Int = 9,
    val reminderMinute: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null
)

@Entity(tableName = "routines")
data class RoutineEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val description: String = "",
    val executionHour: Int = 7,
    val executionMinute: Int = 30,
    val isActive: Boolean = true,
    val reminderEnabled: Boolean = false,
    val lastCompletedEpochDay: Long? = null,
    val completionCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "routine_steps",
    foreignKeys = [
        ForeignKey(
            entity = RoutineEntity::class,
            parentColumns = ["id"],
            childColumns = ["routineId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("routineId")]
)
data class RoutineStepEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val routineId: Long,
    val title: String,
    val durationMinutes: Int = 10,
    val orderIndex: Int = 0,
    val completedEpochDay: Long? = null
)

@Entity(tableName = "reminders")
data class ReminderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val targetType: String, // GOAL, HABIT, ACTIVITY, ROUTINE
    val targetId: Long,
    val title: String,
    val message: String,
    val hour: Int,
    val minute: Int,
    val epochDay: Long,
    val isRepeatingDaily: Boolean = false,
    val isEnabled: Boolean = true,
    val workRequestUuid: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "conversation_sessions")
data class ConversationSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String = "گفتگوی جدید",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "assistant_messages",
    indices = [Index("sessionId"), Index("timestamp"), Index("clientMessageId")]
)
data class AssistantMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long = 1L,
    val text: String,
    val isFromUser: Boolean,
    val actionTag: String? = null,
    val isError: Boolean = false,
    val pendingActionType: String? = null,
    val pendingActionPayload: String? = null,
    val pendingActionStatus: String? = null, // PENDING, CONFIRMED, CANCELLED
    val deliveryStatus: String = "SENT", // PENDING, SENT, FAILED
    val clientMessageId: String? = null,
    val timestamp: Long = System.currentTimeMillis(),
    val actionModule: String? = null,
    val actionEntityId: Long? = null,
    val actionDataJson: String? = null
)

@Entity(
    tableName = "conversation_memories",
    foreignKeys = [
        ForeignKey(
            entity = ConversationSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversationId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["conversationId"], unique = true)]
)
data class ConversationMemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val conversationId: Long,
    val rollingSummary: String = "",
    val factsJson: String = "{}",
    val activeTopic: String = "",
    val summarizedMessageCount: Int = 0,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "user_memories",
    indices = [Index("level")]
)
data class UserMemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val level: String, // PROFILE, PREFERENCE, CONSTRAINT, GOAL_NOTE, PATTERN
    val content: String,
    val consentGranted: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "goal_milestones",
    foreignKeys = [
        ForeignKey(
            entity = GoalEntity::class,
            parentColumns = ["id"],
            childColumns = ["goalId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("goalId")]
)
data class GoalMilestoneEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val goalId: Long,
    val title: String,
    val isCompleted: Boolean = false,
    val orderIndex: Int = 0,
    val targetEpochDay: Long? = null,
    val linkedActivityId: Long? = null
)

@Entity(
    tableName = "daily_reviews",
    indices = [Index(value = ["epochDay", "reviewPhase"], unique = true)]
)
data class DailyReviewEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val epochDay: Long,
    val reviewPhase: String, // MORNING, EVENING
    val energyLevel: String, // LOW, MEDIUM, HIGH
    val mainObstacle: String? = null, // TIME, ENERGY, UNEXPECTED, UNCLEAR
    val availableMinutes: Int? = null,
    val userNote: String = "",
    val completedCount: Int = 0,
    val missedCount: Int = 0,
    val unreportedCount: Int = 0,
    val summaryText: String,
    val idempotencyKey: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "weekly_reviews",
    indices = [Index(value = ["weekStartEpochDay"], unique = true)]
)
data class WeeklyReviewEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val weekStartEpochDay: Long,
    val weekEndEpochDay: Long,
    val totalTasks: Int,
    val completedTasks: Int,
    val missedTasks: Int,
    val habitConsistencyPercent: Int,
    val topObstacle: String? = null,
    val trendSummary: String = "",
    val reportText: String,
    val idempotencyKey: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "idempotency_records")
data class IdempotencyRecordEntity(
    @PrimaryKey val idempotencyKey: String,
    val operationType: String,
    val resultTag: String? = null,
    val resultMessage: String,
    val createdEntityId: Long? = null,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "notes",
    indices = [Index("updatedAt"), Index("categoryTag")]
)
data class NoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val content: String,
    val categoryTag: String = "عمومی",
    val isPinned: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)
