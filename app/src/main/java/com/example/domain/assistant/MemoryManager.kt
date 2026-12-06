package com.example.domain.assistant

import com.example.data.local.entity.AssistantMessageEntity
import com.example.data.local.entity.ConversationSessionEntity
import com.example.data.local.entity.UserMemoryEntity
import com.example.data.repository.PlannerRepository
import com.example.utilities.JalaliCalendar
import com.example.utilities.PersianTextUtils

class MemoryManager(
    private val repository: PlannerRepository
) {

    suspend fun getOrCreateDefaultSession(): Long = repository.ensureDefaultSession()

    suspend fun createNewSession(title: String = "گفتگوی جدید"): Long =
        repository.createConversationSession(title)

    suspend fun getAllSessions(): List<ConversationSessionEntity> =
        repository.getConversationSessionsOnce()

    suspend fun renameSession(sessionId: Long, newTitle: String): Boolean =
        repository.renameConversationSession(sessionId, newTitle)

    suspend fun deleteSession(sessionId: Long) =
        repository.deleteConversationSession(sessionId)

    suspend fun getMessagesPage(sessionId: Long, pageNumber: Int, pageSize: Int): List<AssistantMessageEntity> =
        repository.getConversationMessagesPage(sessionId, pageNumber, pageSize)

    suspend fun recordUserMessageIfPending(
        userMessage: String,
        sessionId: Long = 1L
    ) {
        val trimmed = userMessage.trim()
        if (trimmed.isBlank()) return
        val recent = repository.getRecentAssistantMessagesForSessionOnce(sessionId, 1)
        val latest = recent.lastOrNull()
        if (latest == null || !latest.isFromUser || latest.text != trimmed) {
            repository.addAssistantMessage(
                AssistantMessageEntity(
                    sessionId = sessionId,
                    text = trimmed,
                    isFromUser = true
                )
            )
        }
    }

    suspend fun getRecentMessages(sessionId: Long, limit: Int = 10): List<AssistantMessageEntity> =
        repository.getRecentAssistantMessagesForSessionOnce(sessionId, limit)

    suspend fun getPendingConfirmation(sessionId: Long): AssistantMessageEntity? =
        repository.getPendingConfirmationForSession(sessionId)

    suspend fun updateConfirmationStatus(messageId: Long, newStatus: String) {
        val msg = repository.getAssistantMessageById(messageId) ?: return
        repository.updateAssistantMessage(msg.copy(pendingActionStatus = newStatus))
    }

    suspend fun saveAssistantTurn(
        sessionId: Long,
        userMessage: String,
        answer: String,
        actionTag: String? = null,
        isError: Boolean = false,
        pendingActionType: String? = null,
        pendingActionPayload: String? = null,
        pendingActionStatus: String? = null,
        actionModule: String? = null,
        actionEntityId: Long? = null,
        actionDataJson: String? = null
    ): AssistantMessageEntity {
        recordUserMessageIfPending(userMessage, sessionId)
        val msg = AssistantMessageEntity(
            sessionId = sessionId,
            text = answer,
            isFromUser = false,
            actionTag = actionTag,
            isError = isError,
            pendingActionType = pendingActionType,
            pendingActionPayload = pendingActionPayload,
            pendingActionStatus = pendingActionStatus,
            actionModule = actionModule,
            actionEntityId = actionEntityId,
            actionDataJson = actionDataJson
        )
        val insertedId = repository.addAssistantMessage(msg)
        return msg.copy(id = insertedId)
    }

    suspend fun getConsentedMemories(): List<UserMemoryEntity> =
        repository.getConsentedUserMemoriesOnce()

    suspend fun getAllMemories(): List<UserMemoryEntity> =
        repository.getAllUserMemoriesOnce()

    suspend fun saveMemoryWithConsent(
        level: String,
        content: String,
        consentGranted: Boolean = true
    ): Long {
        val clean = content.trim()
        val existing = repository.getAllUserMemoriesOnce()
            .firstOrNull { it.level == level && it.content.equals(clean, ignoreCase = true) }
        if (existing != null) {
            val updated = existing.copy(
                consentGranted = consentGranted,
                updatedAt = System.currentTimeMillis()
            )
            repository.updateUserMemory(updated)
            return existing.id
        }
        return repository.saveUserMemory(
            UserMemoryEntity(
                level = level,
                content = clean,
                consentGranted = consentGranted
            )
        )
    }

    suspend fun updateMemory(memory: UserMemoryEntity) =
        repository.updateUserMemory(memory)

    suspend fun deleteMemory(id: Long) =
        repository.deleteUserMemory(id)

    suspend fun searchAllMemoryLevels(query: String, sessionId: Long = 1L): List<MemorySearchHit> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()
        val hits = mutableListOf<MemorySearchHit>()

        // A. Short-term memory: current conversation session messages
        repository.getRecentAssistantMessagesForSessionOnce(sessionId, 40)
            .filter { it.text.contains(q, ignoreCase = true) }
            .takeLast(5)
            .forEach { msg ->
                hits.add(
                    MemorySearchHit(
                        levelLabel = "حافظه کوتاه‌مدت (مکالمه)",
                        title = if (msg.isFromUser) "پیام شما" else "پاسخ دستیار",
                        content = msg.text.take(120)
                    )
                )
            }

        // B. Long-term memory: consented user memories (preferences, patterns, goals notes)
        repository.searchUserMemoriesOnce(q)
            .forEach { mem ->
                hits.add(
                    MemorySearchHit(
                        levelLabel = "حافظه بلندمدت (${mem.level})",
                        title = if (mem.consentGranted) "فعال" else "غیرفعال",
                        content = mem.content,
                        memoryId = mem.id
                    )
                )
            }

        // C. Operational memory: tasks, goals, habits, and daily/weekly reviews
        repository.getGoalsOnce()
            .filter { it.title.contains(q, ignoreCase = true) || it.description.contains(q, ignoreCase = true) }
            .take(5)
            .forEach { g ->
                hits.add(
                    MemorySearchHit(
                        levelLabel = "حافظه عملیاتی (هدف)",
                        title = g.title,
                        content = "پیشرفت: ${PersianTextUtils.formatInt(g.progress)}٪ | وضعیت: ${g.status}"
                    )
                )
            }

        repository.getAllActivitiesOnce()
            .filter { it.title.contains(q, ignoreCase = true) || it.description.contains(q, ignoreCase = true) }
            .take(5)
            .forEach { t ->
                val day = JalaliCalendar.epochDayToJalali(t.dateEpochDay).formatShort(true)
                hits.add(
                    MemorySearchHit(
                        levelLabel = "حافظه عملیاتی (وظیفه)",
                        title = t.title,
                        content = "تاریخ: $day | ${if (t.isCompleted) "انجام‌شده" else "در انتظار"}"
                    )
                )
            }

        repository.getHabitsOnce()
            .filter { it.title.contains(q, ignoreCase = true) }
            .take(4)
            .forEach { h ->
                hits.add(
                    MemorySearchHit(
                        levelLabel = "حافظه عملیاتی (عادت)",
                        title = h.title,
                        content = "زنجیره فعلی: ${PersianTextUtils.formatInt(h.currentStreak)} روز"
                    )
                )
            }

        return hits
    }

    suspend fun searchMemoryTool(query: String, sessionId: Long): ToolExecutionResult {
        val cleanQuery = query
            .replace(Regex("^(جستجو|بگرد|پیدا کن|در حافظه بگرد|search memory)\\s*(درباره|برای|برایِ)?\\s*"), "")
            .trim()
        if (cleanQuery.isBlank()) {
            val memories = getConsentedMemories()
            return ToolExecutionResult(
                executed = true,
                actionTag = "MEMORY_SEARCH",
                summaryText = if (memories.isEmpty()) {
                    "حافظه بلندمدت فعلاً خالی است. هر ترجیح یا نکته مهمی داشتی بگو تا با رضایتت ذخیره کنم."
                } else {
                    "موارد ثبت‌شده در حافظه بلندمدت شما:\n" +
                        memories.joinToString("\n") { "• [${it.level}] ${it.content}" }
                }
            )
        }
        val hits = searchAllMemoryLevels(cleanQuery, sessionId)
        return ToolExecutionResult(
            executed = true,
            actionTag = "MEMORY_SEARCH",
            summaryText = if (hits.isEmpty()) {
                "موردی برای «$cleanQuery» در حافظه کوتاه‌مدت، بلندمدت یا عملیاتی پیدا نشد."
            } else {
                "نتایج جستجو در سه‌سطح حافظه برای «$cleanQuery»:\n" +
                    hits.take(8).joinToString("\n") { "• **${it.levelLabel}** (${it.title}): ${it.content}" }
            }
        )
    }

    fun containsSensitivePersonalData(text: String): Boolean {
        val digits = PersianTextUtils.toEnglishDigits(text)
        val hasLongNumber = Regex("\\d{10,16}").containsMatchIn(digits) // Card / National ID / Phone
        val lower = text.lowercase()
        val sensitiveWords = listOf("رمز", "پسورد", "شماره کارت", "کد ملی", "شبا", "حساب بانکی", "بیماری", "password", "pin", "ssn", "bank")
        return hasLongNumber || sensitiveWords.any { lower.contains(it) }
    }

    fun extractPreferredFreeWindowsSummary(memories: List<UserMemoryEntity>): String {
        val constraints = memories.filter { it.consentGranted && (it.level == "CONSTRAINT" || it.level == "PREFERENCE") }
        return if (constraints.isEmpty()) {
            "محدودیت زمانی خاصی ثبت نشده است."
        } else {
            constraints.joinToString("\n") { "- [${it.level}] ${it.content}" }
        }
    }

    fun todayDateLabel(): String =
        JalaliCalendar.formatEpochDayWithWeekday(JalaliCalendar.todayEpochDay())
}

typealias MemoryEngine = MemoryManager
