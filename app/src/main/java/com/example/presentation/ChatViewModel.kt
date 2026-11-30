package com.example.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.PlanYarApplication
import com.example.data.local.entity.AssistantMessageEntity
import com.example.data.preferences.AssistantPersonality
import com.example.data.repository.PlannerRepository
import com.example.domain.assistant.AiAvailabilitySnapshot
import com.example.domain.assistant.AssistantSystemStatus
import com.example.domain.assistant.ConversationEngine
import com.example.domain.assistant.ConversationManager
import com.example.utilities.ServiceAvailabilityProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ChatViewModel(
    private val repository: PlannerRepository,
    private val conversationEngine: ConversationEngine,
    private val availabilityProvider: ServiceAvailabilityProvider,
    private val conversationManager: ConversationManager? = null
) : ViewModel() {

    private val pageSize = 20
    private val activeSessionId = MutableStateFlow(1L)
    private val pageNumber = MutableStateFlow(0)
    private val _isThinking = MutableStateFlow(false)
    private val _isFetching = MutableStateFlow(false)
    private val _errorMessage = MutableStateFlow<String?>(null)
    private var sendJob: Job? = null

    val isThinking: StateFlow<Boolean> = _isThinking.asStateFlow()
    val isFetchingHistory: StateFlow<Boolean> = _isFetching.asStateFlow()
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()
    val isServiceAvailable: StateFlow<Boolean> = availabilityProvider.isAvailable
    val systemStatus: StateFlow<AssistantSystemStatus> =
        conversationManager?.systemStatus ?: MutableStateFlow(AssistantSystemStatus.IDLE)
    val availabilityState: StateFlow<AiAvailabilitySnapshot>? =
        conversationManager?.availabilityState
    val streamingText: StateFlow<String?> =
        conversationManager?.streamingText ?: MutableStateFlow(null)

    val messages: StateFlow<List<AssistantMessageEntity>> = combine(activeSessionId, pageNumber) { sId, page ->
        sId to ((page + 1) * pageSize)
    }.flatMapLatest { (sId, limit) ->
        conversationManager?.observeMessagesWindow(sId, limit)
            ?: repository.observeSessionMessagesWindow(sId, limit)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )

    fun cancelGeneration() {
        sendJob?.cancel()
        sendJob = null
        conversationManager?.cancelGeneration()
        conversationManager?.clearUiTransientState()
        _isThinking.value = false
    }

    fun sendMessage(
        userText: String,
        userName: String? = null,
        personality: AssistantPersonality = AssistantPersonality.MOTIVATIONAL
    ) {
        val trimmed = userText.trim()
        if (trimmed.isBlank()) return
        if (_isThinking.value || sendJob?.isActive == true) return
        availabilityProvider.refresh()
        conversationManager?.refreshAvailability()
        sendJob = viewModelScope.launch {
            _isThinking.value = true
            _errorMessage.value = null
            try {
                val clientId = UUID.randomUUID().toString()
                val reply = if (conversationManager != null) {
                    conversationManager.sendMessage(
                        conversationId = activeSessionId.value,
                        userMessage = trimmed,
                        userName = userName,
                        personality = personality,
                        clientMessageId = clientId,
                        allowOfflineTools = false
                    )
                } else {
                    conversationEngine.processMessage(
                        userMessage = trimmed,
                        userName = userName,
                        sessionId = activeSessionId.value,
                        personality = personality,
                        idempotencyKey = clientId
                    )
                }
                if (reply.isError) {
                    _errorMessage.value = reply.text
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                _isThinking.value = false
            }
        }
    }

    fun startNewSession() {
        cancelGeneration()
        viewModelScope.launch {
            val newId = conversationManager?.createConversation()
                ?: conversationEngine.memoryManager.createNewSession()
            activeSessionId.value = newId
            pageNumber.value = 0
            _errorMessage.value = null
        }
    }

    fun renameSession(sessionId: Long, newTitle: String) {
        viewModelScope.launch {
            conversationManager?.renameConversation(sessionId, newTitle)
                ?: conversationEngine.memoryManager.renameSession(sessionId, newTitle)
        }
    }

    fun loadMoreMessages() {
        val nextPage = pageNumber.value + 1
        viewModelScope.launch {
            _isFetching.value = true
            try {
                conversationManager?.loadHistoryPage(activeSessionId.value, nextPage, pageSize)
                pageNumber.value = nextPage
            } finally {
                _isFetching.value = false
            }
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            repository.clearSessionMessages(activeSessionId.value)
        }
    }

    companion object {
        fun factory(app: PlanYarApplication): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return ChatViewModel(
                        repository = app.repository,
                        conversationEngine = app.conversationEngine,
                        availabilityProvider = app.localModelAvailabilityProvider,
                        conversationManager = app.conversationManager
                    ) as T
                }
            }
    }
}
