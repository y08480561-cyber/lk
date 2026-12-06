package com.example.domain.assistant

import com.example.data.local.entity.AssistantMessageEntity
import com.example.data.local.entity.UserMemoryEntity
import com.example.data.preferences.AssistantPersonality

enum class AssistantSystemStatus {
    IDLE,
    LOADING,
    FETCHING,
    SUCCESS,
    ERROR,
    UNAVAILABLE
}

data class DetectedIntent(
    val intentType: String,
    val requiresTool: Boolean,
    val tool: String? = null,
    val parametersJson: String? = null,
    val isSensitive: Boolean = false,
    val detectedLanguage: String = "fa",
    val memoryCandidateLevel: String? = null,
    val memoryCandidateContent: String? = null
)

data class MemoryContext(
    val userName: String?,
    val todayJalali: String,
    val recentConversation: List<AssistantMessageEntity>,
    val appSnapshotSummary: String,
    val consentedMemories: List<UserMemoryEntity> = emptyList(),
    val sessionId: Long = 1L,
    val conversationSummary: String = "",
    val conversationFacts: Map<String, String> = emptyMap(),
    val activeTopic: String = "",
    val relevantPastMessages: List<AssistantMessageEntity> = emptyList()
)

data class ToolExecutionResult(
    val executed: Boolean,
    val actionTag: String?,
    val summaryText: String,
    val pendingConfirmationType: String? = null,
    val pendingConfirmationPayload: String? = null,
    val createdEntityId: Long? = null,
    val actionModule: String? = null,
    val actionDataJson: String? = null
)

data class AssistantPromptInput(
    val question: String,
    val context: MemoryContext,
    val toolResult: ToolExecutionResult?,
    val instructions: String,
    val detectedLanguage: String = "fa",
    val personality: AssistantPersonality = AssistantPersonality.MOTIVATIONAL
)

data class ResponseGenerationOutcome(
    val text: String,
    val isRemoteSuccess: Boolean,
    val isError: Boolean = false,
    val errorReason: String? = null,
    val executedToolResult: ToolExecutionResult? = null
)

data class PlannedTaskSlot(
    val existingTaskId: Long? = null,
    val title: String,
    val epochDay: Long,
    val startTimeMinutes: Int,
    val durationMinutes: Int,
    val priority: Int,
    val goalId: Long? = null
)

data class MemorySearchHit(
    val levelLabel: String, // "SHORT_TERM", "LONG_TERM", "OPERATIONAL"
    val title: String,
    val content: String,
    val memoryId: Long? = null
)

interface AssistantModel {
    suspend fun detectIntent(userMessage: String): DetectedIntent
    suspend fun generate(prompt: String, input: AssistantPromptInput): String = ""
    suspend fun generate(prompt: AssistantPromptInput): String
    suspend fun validate(answer: String, prompt: AssistantPromptInput): String
}

interface AssistantMemory {
    suspend fun recordUserMessageIfPending(userMessage: String)
    suspend fun retrieve(userMessage: String, userName: String? = null): MemoryContext
    suspend fun save(userMessage: String, answer: String, actionTag: String? = null): AssistantMessageEntity
}

interface AssistantTools {
    suspend fun execute(tool: String?, userMessage: String, parametersJson: String? = null): ToolExecutionResult?
}
