package com.example.domain.assistant

import com.example.data.local.entity.AssistantMessageEntity
import com.example.data.local.entity.ConversationMemoryEntity
import com.example.data.repository.ConversationHistoryRepository
import org.json.JSONArray
import org.json.JSONObject

data class ConversationMemorySnapshot(
    val conversationId: Long,
    val facts: Map<String, String>,
    val rollingSummary: String,
    val activeTopic: String,
    val notes: List<String>
)

/**
 * Isolated per-conversation memory engine.
 * Guarantees that facts, topics, rolling summaries, and retrieved turns
 * for one conversationId never leak into another conversationId.
 */
class ConversationMemory(
    private val historyRepository: ConversationHistoryRepository
) {
    companion object {
        private const val SUMMARIZE_THRESHOLD = 10
        private const val RECENT_WINDOW_KEEP = 6
        private val PERSIAN_STOPWORDS = setOf(
            "من", "تو", "شما", "او", "ما", "این", "آن", "را", "به", "از", "در", "با", "برای",
            "که", "و", "یا", "است", "هست", "بود", "شد", "می", "چی", "چیه", "چیست", "کدام",
            "چطور", "چگونه", "آیا", "یک", "هم", "روی", "تا", "کن", "بده", "بگو", "دارم"
        )
        private val ENGLISH_STOPWORDS = setOf(
            "the", "is", "are", "was", "were", "what", "who", "how", "my", "your", "i", "you",
            "a", "an", "to", "for", "of", "in", "on", "with", "and", "or", "do", "did", "can"
        )
    }

    suspend fun getSnapshot(conversationId: Long): ConversationMemorySnapshot {
        val entity = historyRepository.getConversationMemory(conversationId)
            ?: return ConversationMemorySnapshot(
                conversationId = conversationId,
                facts = emptyMap(),
                rollingSummary = "",
                activeTopic = "",
                notes = emptyList()
            )
        val parsed = parseFactsPayload(entity.factsJson)
        return ConversationMemorySnapshot(
            conversationId = conversationId,
            facts = parsed.first,
            rollingSummary = entity.rollingSummary,
            activeTopic = entity.activeTopic,
            notes = parsed.second
        )
    }

    suspend fun ingestMessage(
        conversationId: Long,
        messageText: String,
        isFromUser: Boolean
    ) {
        val clean = messageText.trim()
        if (clean.isBlank()) return

        val existing = historyRepository.getConversationMemory(conversationId)
        val (factsMap, notesList) = parseFactsPayload(existing?.factsJson ?: "{}")
        val updatedFacts = factsMap.toMutableMap()
        val updatedNotes = notesList.toMutableList()
        var activeTopic = existing?.activeTopic.orEmpty()

        if (isFromUser) {
            extractUserName(clean)?.let { extractedName ->
                updatedFacts["user_name"] = extractedName
            }
            extractUserRoleOrProfession(clean)?.let { role ->
                updatedFacts["user_role"] = role
            }
            extractPreferenceOrGoalStatement(clean)?.let { statement ->
                if (updatedNotes.none { it.equals(statement, ignoreCase = true) }) {
                    updatedNotes.add(statement)
                    if (updatedNotes.size > 8) {
                        updatedNotes.removeAt(0)
                    }
                }
            }
            activeTopic = resolveNextActiveTopic(activeTopic, clean)
        }

        val allMessages = historyRepository.getAllMessages(conversationId)
        var rollingSummary = existing?.rollingSummary.orEmpty()
        var summarizedCount = existing?.summarizedMessageCount ?: 0

        if (allMessages.size >= SUMMARIZE_THRESHOLD &&
            (allMessages.size - summarizedCount) >= 4
        ) {
            val olderMessages = allMessages.dropLast(RECENT_WINDOW_KEEP)
            rollingSummary = buildRollingSummary(
                facts = updatedFacts,
                notes = updatedNotes,
                olderMessages = olderMessages,
                activeTopic = activeTopic
            )
            summarizedCount = olderMessages.size
        }

        val encodedPayload = encodeFactsPayload(updatedFacts, updatedNotes)
        val record = ConversationMemoryEntity(
            id = existing?.id ?: 0L,
            conversationId = conversationId,
            rollingSummary = rollingSummary,
            factsJson = encodedPayload,
            activeTopic = activeTopic,
            summarizedMessageCount = summarizedCount,
            updatedAt = System.currentTimeMillis()
        )
        historyRepository.upsertConversationMemory(record)
    }

    suspend fun retrieveRelevantPastMessages(
        conversationId: Long,
        query: String,
        excludeIds: Set<Long> = emptySet(),
        limit: Int = 4
    ): List<AssistantMessageEntity> {
        val allInConversation = historyRepository.getAllMessages(conversationId)
            .filter { it.id !in excludeIds && !it.isError }
        if (allInConversation.isEmpty()) return emptyList()

        val tokens = tokenizeMeaningful(query)
        val isNameRecallQuery = isNameQuestion(query)

        val scored = allInConversation.mapNotNull { msg ->
            var score = 0
            val lowerMsg = msg.text.lowercase()
            tokens.forEach { token ->
                if (lowerMsg.contains(token)) score += 2
            }
            if (isNameRecallQuery && extractUserName(msg.text) != null) {
                score += 6
            }
            if (score > 0) msg to score else null
        }

        return scored
            .sortedWith(compareByDescending<Pair<AssistantMessageEntity, Int>> { it.second }.thenByDescending { it.first.timestamp })
            .take(limit)
            .map { it.first }
            .sortedWith(compareBy<AssistantMessageEntity> { it.timestamp }.thenBy { it.id })
    }

    fun tryAnswerConversationFactRecall(
        query: String,
        snapshot: ConversationMemorySnapshot,
        language: String = "fa"
    ): String? {
        val savedName = snapshot.facts["user_name"]
        if (isNameQuestion(query) && !savedName.isNullOrBlank()) {
            return if (language == "en") {
                "Your name is $savedName."
            } else {
                "اسم شما $savedName است."
            }
        }
        return null
    }

    suspend fun clearMemory(conversationId: Long) {
        historyRepository.deleteConversationMemory(conversationId)
    }

    private fun buildRollingSummary(
        facts: Map<String, String>,
        notes: List<String>,
        olderMessages: List<AssistantMessageEntity>,
        activeTopic: String
    ): String {
        val parts = mutableListOf<String>()
        facts["user_name"]?.let { parts.add("نام کاربر در این گفتگو: $it") }
        facts["user_role"]?.let { parts.add("نقش/حرفه کاربر: $it") }
        if (activeTopic.isNotBlank()) {
            parts.add("موضوع فعال گفتگو: $activeTopic")
        }
        if (notes.isNotEmpty()) {
            parts.add("نکات کلیدی مطرح‌شده: ${notes.joinToString(" | ")}")
        }
        val keyUserQuestions = olderMessages
            .filter { it.isFromUser && it.text.length >= 6 }
            .takeLast(6)
            .map { it.text.replace("\n", " ").take(90) }
        if (keyUserQuestions.isNotEmpty()) {
            parts.add("خلاصه پیام‌های قبلی کاربر: ${keyUserQuestions.joinToString(" ← ")}")
        }
        return parts.joinToString("\n")
    }

    private fun extractUserName(text: String): String? {
        val patterns = listOf(
            Regex("""(?:اسم|نام)\s*(?:من|ام)?\s+([^\s،.!؟?\n]{2,24})\s+(?:است|هست|می‌باشد|میباشد)"""),
            Regex("""(?:اسمم|نامم)\s+([^\s،.!؟?\n]{2,24})(?:\s+(?:است|هست))?"""),
            Regex("""(?:من\s+را|مرا)\s+([^\s،.!؟?\n]{2,24})\s+صدا\s+(?:کن|بزن)"""),
            Regex("""(?:my name is|call me)\s+([A-Za-z][A-Za-z\-']{1,24})""", RegexOption.IGNORE_CASE)
        )
        for (regex in patterns) {
            val match = regex.find(text) ?: continue
            val candidate = match.groupValues[1].trim('،', '.', '!', '؟', '?', '"', '«', '»')
            val invalid = setOf("چی", "چیه", "چیست", "کی", "کیست", "کجا", "چه", "what", "who")
            if (candidate.isNotBlank() && candidate.lowercase() !in invalid) {
                return candidate
            }
        }
        return null
    }

    private fun extractUserRoleOrProfession(text: String): String? {
        val patterns = listOf(
            Regex("""(?:من\s+یک|من)\s+([^\s،.!؟?\n]{3,28})\s+هستم"""),
            Regex("""(?:شغل من|حرفه من)\s+([^\s،.!؟?\n]{3,28})\s+(?:است|هست)"""),
            Regex("""(?:i am a|i work as a?)\s+([A-Za-z ]{3,32})""", RegexOption.IGNORE_CASE)
        )
        val excludedRoles = setOf("خوبم", "عالی", "ممنون", "خوشحال", "ناراحت", "خسته", "آماده")
        for (regex in patterns) {
            val match = regex.find(text) ?: continue
            val candidate = match.groupValues[1].trim()
            if (candidate.isNotBlank() && candidate.lowercase() !in excludedRoles) {
                return candidate
            }
        }
        return null
    }

    private fun extractPreferenceOrGoalStatement(text: String): String? {
        val markers = listOf(
            "دوست دارم", "ترجیح می‌دهم", "ترجیح میدم", "هدفم", "امتحان دارم",
            "قراره", "می‌خوام", "میخوام", "می‌خواهم", "میخواهم",
            "قصد دارم", "تصمیم دارم", "علاقه دارم", "کار می‌کنم", "کار میکنم",
            "i prefer", "my goal", "i want to", "i'm working on", "i am studying"
        )
        val lower = text.lowercase()
        if (text.length in 10..160 && markers.any { lower.contains(it) }) {
            return text.replace("\n", " ").trim()
        }
        return null
    }

    internal fun resolveNextActiveTopic(currentActiveTopic: String, userMessage: String): String {
        val cleaned = userMessage.replace("\n", " ").trim()
        if (cleaned.isBlank()) return currentActiveTopic

        val lower = cleaned.lowercase().trimEnd('؟', '?', '!', '.')
        val isGreetingOrAmbiguous = lower in setOf(
            "سلام", "سلام خوبی", "درود", "چخبر", "چه خبر", "خوبی", "مرسی", "ممنون",
            "متشکرم", "تشکر", "یا حیدر", "یا علی", "باشه", "اوکی", "بله", "خیر", "نه", "لغو",
            "چی", "من", "بپرس", "80", "hi", "hello", "hey"
        )
        if (isGreetingOrAmbiguous) return currentActiveTopic

        val isMetaMemoryQuestion = cleaned.length < 28 &&
            (cleaned.contains("چی بود") || cleaned.contains("یادت"))
        if (isMetaMemoryQuestion) return currentActiveTopic

        if (currentActiveTopic.isBlank()) {
            return if (cleaned.length >= 6) cleaned.take(80) else currentActiveTopic
        }

        val explicitTopicShift = listOf(
            "موضوع جدید", "بحث جدید", "یک سوال دیگه", "یک سؤال دیگه", "سوال دیگر", "سؤال دیگر",
            "بگذریم", "بریم سراغ", "تغییر موضوع", "change topic", "new topic"
        ).any { lower.contains(it) }
        if (explicitTopicShift) {
            return cleaned.take(80)
        }

        // Anaphoric / contextual follow-up cues must preserve current activeTopic
        val hasAnaphoraOrFollowUpCue = listOf(
            " آن ", " آن؟", " این ", " همین ", " اون ", "اون یکی",
            "درباره‌اش", "دربارش", "موردش", "هزینه‌اش", "هزینه اش", "امکاناتش",
            "مراحلش", "ادامه", "بیشتر توضیح", "توضیح بده", "چند تا", "چیکار کنم",
            "نیاز دارم", "لازمه", "لازم دارم", "چه امکاناتی", "چقدر زمان", "چقدر طول",
            "از کجا شروع", "چطور شروع",
            "how much", "what about it", "more details", "for that", "for this"
        ).any { lower.contains(it) } ||
            lower.startsWith("حالا ") ||
            lower.startsWith("خب ") ||
            lower.startsWith("پس ") ||
            lower.contains("هزینه آن") ||
            lower.contains("ساخت آن")

        if (hasAnaphoraOrFollowUpCue) {
            return currentActiveTopic
        }

        val currentTokens = tokenizeMeaningful(currentActiveTopic).toSet()
        val newTokens = tokenizeMeaningful(cleaned).toSet()
        val hasOverlap = currentTokens.any { it in newTokens }
        if (hasOverlap) {
            return currentActiveTopic
        }

        // Standalone questions (facts, definitions, math, explanations) must update topic rather than cling to old topic
        val looksLikeStandaloneQuestion = cleaned.contains("چیست") || cleaned.contains("چیه") ||
            cleaned.contains("کیست") || cleaned.contains("کجاست") || cleaned.contains("چرا ") ||
            cleaned.contains("چند ") || cleaned.contains("تفاوت ") ||
            Regex("""\d+\s*[+\-*/×÷]\s*\d+""").containsMatchIn(cleaned) ||
            lower.startsWith("what is") || lower.startsWith("who is") || lower.startsWith("why ") ||
            lower.startsWith("how many")

        if (looksLikeStandaloneQuestion) {
            return cleaned.take(80)
        }

        // Single-word topic clarification (e.g. "برنامه‌نویسی" -> "اندروید.") refines/updates topic
        if (newTokens.size == 1 && !cleaned.endsWith("؟") && !cleaned.endsWith("?") && cleaned.length >= 4) {
            return cleaned.take(80)
        }

        if (cleaned.length < 18 && newTokens.size <= 1) {
            return currentActiveTopic
        }

        // Distinct standalone topic with zero overlap
        return if (newTokens.size >= 2) cleaned.take(80) else currentActiveTopic
    }

    private fun isNameQuestion(query: String): Boolean {
        val lower = query.lowercase()
        return listOf(
            "اسم من چی", "اسمم چی", "نام من چی", "اسم من چیه", "نام من چیست",
            "من کی هستم", "یادت هست اسم من", "what is my name", "what's my name", "who am i"
        ).any { lower.contains(it) }
    }

    private fun tokenizeMeaningful(text: String): List<String> =
        text.lowercase()
            .split(Regex("[\\s،.!؟?,:;()«»\"']+"))
            .map { it.trim() }
            .filter { it.length >= 2 && it !in PERSIAN_STOPWORDS && it !in ENGLISH_STOPWORDS }
            .distinct()

    private fun parseFactsPayload(rawJson: String): Pair<Map<String, String>, List<String>> {
        return runCatching {
            val obj = JSONObject(rawJson.ifBlank { "{}" })
            val factsObj = obj.optJSONObject("facts") ?: obj
            val map = mutableMapOf<String, String>()
            val keys = factsObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k != "_notes") {
                    val v = factsObj.optString(k, "")
                    if (v.isNotBlank()) map[k] = v
                }
            }
            val notesArray = obj.optJSONArray("_notes")
            val notes = mutableListOf<String>()
            if (notesArray != null) {
                for (i in 0 until notesArray.length()) {
                    val item = notesArray.optString(i, "").trim()
                    if (item.isNotBlank()) notes.add(item)
                }
            }
            map to notes
        }.getOrElse { emptyMap<String, String>() to emptyList() }
    }

    private fun encodeFactsPayload(facts: Map<String, String>, notes: List<String>): String {
        val root = JSONObject()
        val factsObj = JSONObject()
        facts.forEach { (k, v) -> factsObj.put(k, v) }
        root.put("facts", factsObj)
        val notesArr = JSONArray()
        notes.forEach { notesArr.put(it) }
        root.put("_notes", notesArr)
        return root.toString()
    }
}
