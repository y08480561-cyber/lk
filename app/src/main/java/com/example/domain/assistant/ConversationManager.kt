package com.example.domain.assistant

import com.example.data.local.entity.AssistantMessageEntity
import com.example.data.local.entity.ConversationSessionEntity
import com.example.data.preferences.AssistantPersonality
import com.example.data.repository.ConversationHistoryRepository
import com.example.data.repository.ConversationPageResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * Top-level ConversationManager orchestrating the complete Plan Melan v1.0.7-style pipeline:
 * 1. Conversation lifecycle (create, continue, rename, delete, pagination by PageNumber & PageSize)
 * 2. Explicit 6-state system status machine (IDLE, LOADING, FETCHING, SUCCESS, ERROR, UNAVAILABLE)
 * 3. Message persistence without duplicate sends on retry
 * 4. Isolated per-conversation context & memory retrieval
 * 5. Intent + Planner engines + PromptManager + AIEngine + ResponseGenerator + ErrorHandler
 */
class ConversationManager(
    val historyRepository: ConversationHistoryRepository,
    val messageManager: MessageManager,
    val conversationMemory: ConversationMemory,
    val contextManager: ContextManager,
    val conversationEngine: ConversationEngine,
    val availabilityManager: AIAvailabilityManager,
    val errorHandler: ErrorHandler,
    private val personalityProvider: (() -> AssistantPersonality)? = null,
    private val localLLMEngine: LocalLLMEngine? = null
) {
    private val _systemStatus = MutableStateFlow(
        if (availabilityManager.currentSnapshot().isAvailable) {
            AssistantSystemStatus.IDLE
        } else {
            AssistantSystemStatus.UNAVAILABLE
        }
    )
    val systemStatus: StateFlow<AssistantSystemStatus> = _systemStatus.asStateFlow()

    private val _streamingText = MutableStateFlow<String?>(null)
    val streamingText: StateFlow<String?> = _streamingText.asStateFlow()

    val availabilityState: StateFlow<AiAvailabilitySnapshot> = availabilityManager.availabilityState

    fun cancelGeneration() {
        localLLMEngine?.cancelActiveGeneration()
    }

    fun clearUiTransientState() {
        _streamingText.value = null
        if (_systemStatus.value == AssistantSystemStatus.LOADING ||
            _systemStatus.value == AssistantSystemStatus.FETCHING ||
            _systemStatus.value == AssistantSystemStatus.ERROR
        ) {
            _systemStatus.value = if (availabilityManager.currentSnapshot().isAvailable) {
                AssistantSystemStatus.IDLE
            } else {
                AssistantSystemStatus.UNAVAILABLE
            }
        }
    }

    fun observeConversations(): Flow<List<ConversationSessionEntity>> =
        historyRepository.observeConversations()

    fun observeMessagesWindow(conversationId: Long, limit: Int): Flow<List<AssistantMessageEntity>> =
        messageManager.observeMessagesWindow(conversationId, limit)

    fun observeMessageCount(conversationId: Long): Flow<Int> =
        messageManager.observeMessageCount(conversationId)

    suspend fun ensureDefaultConversation(): Long =
        historyRepository.ensureDefaultConversation()

    suspend fun createConversation(title: String = "گفتگوی جدید"): Long =
        historyRepository.createConversation(title)

    suspend fun continueConversation(conversationId: Long): ConversationSessionEntity? {
        val existing = historyRepository.getConversation(conversationId)
        if (existing != null) {
            historyRepository.touchConversation(conversationId, null)
        }
        return existing
    }

    suspend fun renameConversation(conversationId: Long, newTitle: String): Boolean =
        historyRepository.renameConversation(conversationId, newTitle)

    suspend fun deleteConversation(conversationId: Long) {
        conversationMemory.clearMemory(conversationId)
        historyRepository.deleteConversation(conversationId)
    }

    suspend fun listConversations(): List<ConversationSessionEntity> =
        historyRepository.getAllConversations()

    suspend fun loadHistoryPage(
        conversationId: Long,
        pageNumber: Int,
        pageSize: Int
    ): ConversationPageResult {
        val previous = _systemStatus.value
        _systemStatus.value = AssistantSystemStatus.FETCHING
        return try {
            val page = messageManager.getMessagesPage(conversationId, pageNumber, pageSize)
            _systemStatus.value = if (availabilityManager.currentSnapshot().isAvailable) {
                if (previous == AssistantSystemStatus.UNAVAILABLE) AssistantSystemStatus.IDLE else previous
            } else {
                AssistantSystemStatus.UNAVAILABLE
            }
            page
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _systemStatus.value = AssistantSystemStatus.ERROR
            throw e
        }
    }

    fun refreshAvailability(): AiAvailabilitySnapshot {
        val snap = availabilityManager.refreshAvailability()
        _systemStatus.value = if (snap.isAvailable) {
            AssistantSystemStatus.IDLE
        } else {
            AssistantSystemStatus.UNAVAILABLE
        }
        return snap
    }

    suspend fun sendMessage(
        conversationId: Long,
        userMessage: String,
        userName: String? = null,
        personality: AssistantPersonality = personalityProvider?.invoke() ?: AssistantPersonality.MOTIVATIONAL,
        clientMessageId: String = UUID.randomUUID().toString(),
        allowOfflineTools: Boolean = false
    ): AssistantMessageEntity {
        val cleanInput = userMessage.trim()
        require(cleanInput.isNotBlank()) { "Message text cannot be blank." }

        val availability = availabilityManager.currentSnapshot()
        if (!availability.isAvailable && !allowOfflineTools) {
            _systemStatus.value = AssistantSystemStatus.UNAVAILABLE
            val errorInfo = errorHandler.mapUnavailable(availability)
            return AssistantMessageEntity(
                sessionId = conversationId,
                text = errorInfo.persianMessage,
                isFromUser = false,
                isError = true,
                deliveryStatus = "FAILED"
            )
        }

        // Step 1: Persist user message idempotently (same clientMessageId will never duplicate)
        val savedUserMsg = messageManager.saveUserMessageOnce(
            conversationId = conversationId,
            text = cleanInput,
            clientMessageId = clientMessageId
        )

        // Step 2: Transition to LOADING, then FETCHING while pulling isolated memory + context
        _systemStatus.value = AssistantSystemStatus.LOADING
        _streamingText.value = null

        return try {
            _systemStatus.value = AssistantSystemStatus.FETCHING
            // Ensure context & memory retrieval warms up strictly for `conversationId` and reuse it
            val warmedContext = contextManager.buildContext(
                userMessage = cleanInput,
                userName = userName,
                sessionId = conversationId
            )
            _systemStatus.value = AssistantSystemStatus.LOADING

            // Step 3-6: Execute intent -> tools -> PromptManager -> AIEngine -> ResponseGenerator -> validate & save
            val reply = conversationEngine.processMessage(
                userMessage = cleanInput,
                userName = userName,
                sessionId = conversationId,
                personality = personality,
                idempotencyKey = clientMessageId,
                skipUserMessagePersist = true,
                onStreamingChunk = { partial -> _streamingText.value = partial },
                preloadedContext = warmedContext
            )

            // Sync isolated ConversationMemory with the assistant reply
            if (!reply.isError) {
                savedUserMsg?.let { messageManager.markUserMessageDelivered(it.id) }
                conversationMemory.ingestMessage(conversationId, reply.text, isFromUser = false)
                _systemStatus.value = AssistantSystemStatus.SUCCESS
            } else {
                savedUserMsg?.let { messageManager.markUserMessageFailed(it.id) }
                val currentAvail = availabilityManager.currentSnapshot()
                _systemStatus.value = if (!currentAvail.isAvailable && !allowOfflineTools) {
                    AssistantSystemStatus.UNAVAILABLE
                } else {
                    AssistantSystemStatus.ERROR
                }
            }
            reply
        } catch (e: CancellationException) {
            _systemStatus.value = AssistantSystemStatus.IDLE
            throw e
        } catch (e: Exception) {
            savedUserMsg?.let { messageManager.markUserMessageFailed(it.id) }
            val info = errorHandler.mapException(e)
            availabilityManager.reportInferenceFailure(info)
            _systemStatus.value = if (!availabilityManager.currentSnapshot().isAvailable) {
                AssistantSystemStatus.UNAVAILABLE
            } else {
                AssistantSystemStatus.ERROR
            }
            messageManager.saveAssistantResponse(
                conversationId = conversationId,
                answer = info.persianMessage,
                isError = true
            )
        } finally {
            _streamingText.value = null
        }
    }

    suspend fun resolvePendingConfirmation(
        conversationId: Long,
        messageId: Long,
        approved: Boolean,
        recordUserReply: Boolean = true
    ): AssistantMessageEntity {
        _systemStatus.value = AssistantSystemStatus.LOADING
        return try {
            val reply = conversationEngine.resolvePendingConfirmation(
                messageId = messageId,
                approved = approved,
                sessionId = conversationId,
                recordUserReply = recordUserReply
            )
            _systemStatus.value = if (reply.isError) {
                AssistantSystemStatus.ERROR
            } else {
                AssistantSystemStatus.SUCCESS
            }
            reply
        } catch (e: CancellationException) {
            _systemStatus.value = AssistantSystemStatus.IDLE
            throw e
        } catch (e: Exception) {
            _systemStatus.value = AssistantSystemStatus.ERROR
            throw e
        }
    }
}
