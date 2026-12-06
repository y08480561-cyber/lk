package com.example.domain.assistant

import com.example.data.preferences.AssistantPersonality

data class LiteRtTurn(
    val isFromUser: Boolean,
    val text: String
)

data class LiteRtPromptRequest(
    val systemInstruction: String,
    val historyTurns: List<LiteRtTurn>,
    val currentUserMessage: String,
    val sessionType: String,
    val estimatedTotalChars: Int,
    val enableNativeTools: Boolean = false
)

/**
 * Dedicated PromptManager responsible for assembling structured, role-anchored,
 * memory-aware prompts for both local LiteRT-LM (Gemma 4 E2B-it) and HTTP providers.
 */
class PromptManager {

    companion object {
        const val DEFAULT_MAX_HISTORY_TURNS = 8
        const val DEFAULT_MAX_HISTORY_CHARS = 1200
        private const val MAX_TURN_SNIPPET_CHARS = 360
    }

    /**
     * Builds a lean, role-separated conversation payload tuned for Gemma 4 E2B-it
     * running on LiteRT-LM (uses native systemInstruction + Message roles + optional native tools
     * without manual control tags, empty DB noise, or duplicate history injection).
     */
    fun buildLiteRtRequest(
        prompt: AssistantPromptInput,
        displayName: String?,
        maxHistoryTurns: Int = DEFAULT_MAX_HISTORY_TURNS,
        maxHistoryChars: Int = DEFAULT_MAX_HISTORY_CHARS,
        enableNativeTools: Boolean = false
    ): LiteRtPromptRequest {
        val context = prompt.context
        val effectiveUserName = context.conversationFacts["user_name"] ?: displayName
        val userRole = context.conversationFacts["user_role"]
        val cleanQuestion = prompt.question.trim()
        val isEnglish = prompt.detectedLanguage == "en"

        val personalityGuidance = when {
            isEnglish -> prompt.personality.toneInstruction
            else -> when (prompt.personality) {
                AssistantPersonality.MOTIVATIONAL -> "لحن تو گرم، امیدوارکننده و انگیزشی اما واقعی و مختصر است."
                AssistantPersonality.POETIC -> "لحن تو لطیف و الهام‌بخش اما کاملاً روشن، دقیق و قابل‌فهم است."
                AssistantPersonality.HUMOROUS -> "لحن تو صمیمی و با طنز بسیار ملایم و به‌جا است؛ از شلوغ‌کاری بپرهیز."
                AssistantPersonality.CONCISE -> "لحن تو کاملاً کوتاه، مستقیم، دقیق و بدون حاشیه است."
                AssistantPersonality.BOLD -> "لحن تو قاطع، صریح و متمرکز بر عمل است."
            }
        }

        val systemLines = mutableListOf<String>()
        if (isEnglish) {
            systemLines += "You are TAK1 AI (همراه تک1), an offline on-device smart assistant running locally on the user's phone."
            systemLines += "Reply in natural, clear, non-repetitive English matching the user's intent directly. $personalityGuidance"
            systemLines += "Rules: Be concise and accurate; use step-by-step lists only when helpful; ask at most one brief clarifying question when truly needed; never invent facts or tool actions."
        } else {
            systemLines += "You are TAK1 AI (همراه تک1), an intelligent, calm, respectful offline Persian assistant running locally on the user's phone."
            systemLines += "Reply directly to the user's latest message in natural, fluent standard Persian without rigid chatbot phrasing or invented facts."
            systemLines += "Respond warmly to greetings and cultural expressions, answer questions directly, and ask one brief question only if needed. $personalityGuidance"
        }

        if (!effectiveUserName.isNullOrBlank()) {
            systemLines += if (isEnglish) "User name: $effectiveUserName" else "نام کاربر: $effectiveUserName"
        }
        if (!userRole.isNullOrBlank()) {
            systemLines += if (isEnglish) "User role: $userRole" else "حرفه کاربر: $userRole"
        }
        if (context.activeTopic.isNotBlank() && isLikelyContextualFollowUp(cleanQuestion, context.activeTopic)) {
            systemLines += if (isEnglish) {
                "Active conversation topic: ${context.activeTopic}"
            } else {
                "موضوع فعال این گفتگو: ${context.activeTopic}"
            }
        }
        if (context.consentedMemories.isNotEmpty()) {
            val topMemories = context.consentedMemories.takeLast(4).joinToString("؛ ") { it.content.take(80) }
            systemLines += if (isEnglish) {
                "Saved user preferences: $topMemories"
            } else {
                "ترجیحات ثبت‌شده کاربر: $topMemories"
            }
        }

        val includePlannerSnapshot = prompt.toolResult != null || isPlannerRelatedQuestion(cleanQuestion)
        if (includePlannerSnapshot) {
            val compactDb = buildCompactPlannerContext(context.appSnapshotSummary)
            if (compactDb.isNotBlank()) {
                systemLines += if (isEnglish) {
                    "Today: ${context.todayJalali}\n$compactDb"
                } else {
                    "تاریخ امروز: ${context.todayJalali}\n$compactDb"
                }
            } else if (!isEnglish) {
                systemLines += "تاریخ امروز: ${context.todayJalali}"
            }
        }

        val historyTurns = selectBudgetedHistoryTurns(
            recentMessages = context.recentConversation,
            currentQuestion = cleanQuestion,
            maxTurns = maxHistoryTurns,
            maxTotalChars = maxHistoryChars
        )

        if (context.conversationSummary.isNotBlank() && context.recentConversation.size >= 6) {
            val conciseSummary = context.conversationSummary
                .lineSequence()
                .filter { it.isNotBlank() }
                .take(2)
                .joinToString(" | ")
                .take(220)
            if (conciseSummary.isNotBlank()) {
                systemLines += if (isEnglish) {
                    "Earlier summary: $conciseSummary"
                } else {
                    "خلاصه بخش قبلی گفتگو: $conciseSummary"
                }
            }
        }

        val currentUserMessage = when {
            prompt.toolResult?.actionTag == "SCHEDULE" && prompt.toolResult.pendingConfirmationType == null -> {
                if (isEnglish) {
                    "Note: The user currently has no saved calendar tasks for that day. Propose a realistic schedule starting at their requested time and ask if they want to save tasks.\nUser request: $cleanQuestion"
                } else {
                    "نکته واقعی تقویم: برای آن روز هنوز کاری در تقویم کاربر ثبت نشده است. بر اساس درخواست کاربر یک برنامه پیشنهادی منظم و مرحله‌به‌مرحله ارائه بده و در پایان یادآوری کن اگر مایل باشد می‌تواند کارها یا یادآورها را ثبت کند.\nدرخواست کاربر: $cleanQuestion"
                }
            }
            prompt.toolResult != null && prompt.toolResult.summaryText.isNotBlank() -> {
                if (isEnglish) {
                    "Verified tool result (executed=${prompt.toolResult.executed}): ${prompt.toolResult.summaryText}\nUser message: $cleanQuestion"
                } else {
                    "گزارش واقعی سیستم (executed=${prompt.toolResult.executed}): ${prompt.toolResult.summaryText}\nدرخواست کاربر: $cleanQuestion"
                }
            }
            else -> cleanQuestion
        }

        val systemInstruction = systemLines.joinToString("\n")
        val sessionType = if (historyTurns.isEmpty()) {
            "single-turn"
        } else {
            "multi-turn (${historyTurns.size} turns)"
        }
        val estimatedTotalChars = systemInstruction.length +
            historyTurns.sumOf { it.text.length } +
            currentUserMessage.length

        return LiteRtPromptRequest(
            systemInstruction = systemInstruction,
            historyTurns = historyTurns,
            currentUserMessage = currentUserMessage,
            sessionType = sessionType,
            estimatedTotalChars = estimatedTotalChars,
            enableNativeTools = enableNativeTools && prompt.toolResult == null
        )
    }

    private fun selectBudgetedHistoryTurns(
        recentMessages: List<com.example.data.local.entity.AssistantMessageEntity>,
        currentQuestion: String,
        maxTurns: Int,
        maxTotalChars: Int
    ): List<LiteRtTurn> {
        val candidates = recentMessages
            .filter { !it.isError && it.text.isNotBlank() }
            .let { list ->
                if (list.lastOrNull()?.let { it.isFromUser && it.text.trim() == currentQuestion } == true) {
                    list.dropLast(1)
                } else {
                    list
                }
            }

        if (candidates.isEmpty()) return emptyList()

        // Walk backward to select the freshest turns within char & count budget
        val selectedReversed = mutableListOf<LiteRtTurn>()
        var charCount = 0
        for (msg in candidates.asReversed()) {
            if (selectedReversed.size >= maxTurns) break
            val snippet = msg.text.replace(Regex("\\s+"), " ").trim().take(MAX_TURN_SNIPPET_CHARS)
            if (snippet.isBlank()) continue
            val lastAdded = selectedReversed.lastOrNull()
            if (lastAdded != null && lastAdded.isFromUser == msg.isFromUser && lastAdded.text == snippet) {
                continue
            }
            if (charCount + snippet.length > maxTotalChars && selectedReversed.isNotEmpty()) {
                break
            }
            selectedReversed.add(LiteRtTurn(isFromUser = msg.isFromUser, text = snippet))
            charCount += snippet.length
        }

        val chronological = selectedReversed.asReversed().toMutableList()
        // Enforce valid alternating USER -> MODEL... -> MODEL history before sending the new USER message
        while (chronological.isNotEmpty() && !chronological.first().isFromUser) {
            chronological.removeAt(0)
        }
        while (chronological.isNotEmpty() && chronological.last().isFromUser) {
            chronological.removeAt(chronological.lastIndex)
        }

        val normalized = mutableListOf<LiteRtTurn>()
        for (turn in chronological) {
            val prev = normalized.lastOrNull()
            if (prev != null && prev.isFromUser == turn.isFromUser) {
                normalized[normalized.lastIndex] = prev.copy(
                    text = "${prev.text}\n${turn.text}".take(MAX_TURN_SNIPPET_CHARS)
                )
            } else {
                normalized.add(turn)
            }
        }
        return normalized
    }

    private fun buildCompactPlannerContext(snapshot: String): String {
        val emptyMarkers = setOf(
            "هیچ هدفی ثبت نشده است.",
            "کار عقب‌افتاده‌ای وجود ندارد.",
            "برای امروز کاری ثبت نشده است.",
            "در ۷ روز آینده کار برنامه‌ریزی‌شده‌ای نیست.",
            "هیچ عادتی ثبت نشده است.",
            "روتینی ثبت نشده است.",
            "حافظه بلندمدت کاربر خالی است.",
            "هنوز مرور روزانه‌ای ثبت نشده است."
        )
        return snapshot.lineSequence()
            .map { it.trim() }
            .filter { line ->
                line.startsWith("- ") && line !in emptyMarkers
            }
            .take(8)
            .joinToString("\n")
    }

    private fun isLikelyContextualFollowUp(question: String, activeTopic: String): Boolean {
        if (activeTopic.isBlank()) return false
        val trimmed = question.trim()
        val lower = trimmed.lowercase()

        val pureGreetingOrThanks = lower in setOf(
            "سلام", "سلام خوبی", "درود", "چخبر", "چه خبر", "خوبی", "مرسی", "ممنون",
            "متشکرم", "یا حیدر", "یا علی", "hi", "hello", "hey"
        )
        if (pureGreetingOrThanks) return false

        val hasAnaphoraCue = listOf(
            " آن", " این", " همین", " اون", "درباره‌اش", "دربارش", "هزینه", "امکانات",
            "ادامه", "مراحل", "شروع کنم", "چیکار کنم", "چطور انجام", "that", "this", "more details"
        ).any { lower.contains(it) } ||
            lower.startsWith("حالا ") || lower.startsWith("پس ") || lower.startsWith("خب ")
        if (hasAnaphoraCue) return true

        val looksLikeStandaloneFactOrMath = lower.contains("چیست") || lower.contains("چیه") ||
            lower.contains("کیست") || lower.contains("کجاست") || lower.contains("چرا ") ||
            lower.contains("چند ") || Regex("""\d+\s*[+\-*/×÷]\s*\d+""").containsMatchIn(lower) ||
            lower.startsWith("what is") || lower.startsWith("who is") || lower.startsWith("why ")
        if (looksLikeStandaloneFactOrMath) return false

        val topicTokens = activeTopic.lowercase()
            .split(Regex("[\\s،.!؟?,:;()«»\"']+"))
            .filter { it.length >= 3 }
            .toSet()
        val questionTokens = lower
            .split(Regex("[\\s،.!؟?,:;()«»\"']+"))
            .filter { it.length >= 3 }
        if (questionTokens.any { it in topicTokens }) return true

        return trimmed.length <= 28 && questionTokens.size <= 2
    }

    private fun isPlannerRelatedQuestion(question: String): Boolean {
        val lower = question.lowercase()
        val keywords = listOf(
            "هدف", "کار", "فعالیت", "وظیفه", "عادت", "روتین", "برنامه",
            "امروز", "فردا", "هفته", "مرور", "پیشرفت", "یادآور",
            "goal", "task", "habit", "routine", "plan", "schedule", "today", "tomorrow", "reminder"
        )
        return keywords.any { lower.contains(it) }
    }

    fun buildConversationPrompt(
        prompt: AssistantPromptInput,
        displayName: String?
    ): String {
        val context = prompt.context
        val effectiveUserName = context.conversationFacts["user_name"] ?: displayName

        val factsBlock = if (context.conversationFacts.isEmpty()) {
            "نکته فردی ثبت‌شده در این گفتگو وجود ندارد."
        } else {
            context.conversationFacts.entries.joinToString("\n") { (k, v) ->
                val label = when (k) {
                    "user_name" -> "نام کاربر در این گفتگو"
                    "user_role" -> "حرفه/نقش کاربر"
                    else -> k
                }
                "- $label: $v"
            }
        }

        val summaryBlock = context.conversationSummary.takeIf { it.isNotBlank() }
            ?: "هنوز خلاصه بلندمدت برای این گفتگو تولید نشده است."

        val relevantOlderBlock = if (context.relevantPastMessages.isEmpty()) {
            "پیام قدیمی مرتبطی انتخاب نشده است."
        } else {
            context.relevantPastMessages.joinToString("\n") { msg ->
                val role = if (msg.isFromUser) "کاربر" else "دستیار"
                "$role: ${msg.text}"
            }
        }

        val historyBlock = if (context.recentConversation.isEmpty()) {
            "گفتگوی قبلی در این نشست وجود ندارد."
        } else {
            context.recentConversation.joinToString("\n") { msg ->
                val role = if (msg.isFromUser) "کاربر" else "دستیار"
                "$role: ${msg.text}"
            }
        }

        val toolBlock = prompt.toolResult?.let {
            """
            نتیجه واقعی موتورهای اجرایی روی پایگاه‌داده:
            - وضعیت اجرا: ${if (it.executed) "انجام و در پایگاه‌داده تأیید شد" else "انجام نشد / نیازمند اطلاعات یا تأیید کاربر"}
            - گزارش دقیق موتور: ${it.summaryText}
            """.trimIndent()
        } ?: "هیچ عملیات پایگاه‌داده‌ای در این نوبت اجرا نشده است."

        val basePrompt = if (prompt.detectedLanguage == "en") {
            "You are TAK1 AI (همراه تک1), an offline smart assistant. Respond naturally in clear, helpful English matching the user's intent."
        } else {
            "You are TAK1 AI (همراه تک1), an intelligent, calm, respectful smart assistant.\n" +
                "به زبان فارسی روان، معیار و طبیعی پاسخ بده و دقیقاً به منظور آخرین پیام کاربر بپرداز. " +
                "به احوالپرسی‌ها و عبارات محاوره‌ای گرم و محترمانه پاسخ بده، از الگوهای تکراری و درصدهای ساختگی پرهیز کن و فقط در صورت نیاز یک سؤال کوتاه بپرس."
        }

        return """
            $basePrompt
            شناسه گفتگوی ایزوله: ${context.sessionId}
            شخصیت فعال انتخاب‌شده توسط کاربر: **${prompt.personality.persianLabel} (${prompt.personality.englishLabel})**
            دستورالعمل لحن شخصیت: ${prompt.personality.toneInstruction}

            قوانین تکمیلی دقت و صداقت:
            1. صداقت و دقت مطلق: اگر عملیات در پایگاه‌داده اجرا نشده (executed=false)، هرگز نگو ثبت یا حذف شد. هیچ عدد، آمار، یا وضعیت تکمیل جعلی نساز و صرفاً داده‌های واقعی snapshot و گزارش ابزار را بازتاب بده. تغییر لحن شخصیت هرگز نباید دقت اعداد، تاریخ‌ها و حقایق را تغییر دهد.
            2. پیوستگی حافظه گفتگو: به حقایق استخراج‌شده، خلاصه زمینه همین گفتگو و پیام‌های قبلی توجه کن تا کاربر مجبور به تکرار اطلاعات (مثل نام یا هدف خود در این گفتگو) نشود.
            3. اگر کاربر صرفاً سلام کرد، کوتاه و گرم مطابق لحن شخصیت و با نام (${effectiveUserName ?: "دوست عزیز"}) احوالپرسی کن.
            4. اگر نتیجه ابزار واقعی موجود است، پاسخ را کاملاً منطبق با داده واقعی ابزار و با لحن شخصیت فعال بنویس.
            5. به تمام سؤالات عمومی، علمی، برنامه‌نویسی و مشاوره‌ای نیز دقیق پاسخ بده و از پاسخ‌های کلیشه‌ای یا تکراری بپرهیز.
            6. فقط در صورت نیاز واقعی، یک سؤال تکمیلی کوتاه و شفاف بپرس.

            دستورالعمل تکمیلی:
            ${prompt.instructions}

            حافظه اختصاصی همین گفتگو (ایزوله برای گفتگو #${context.sessionId}):
            $factsBlock
            موضوع فعال: ${context.activeTopic.ifBlank { "عمومی / برنامه‌ریزی" }}
            ${if (context.activeTopic.isNotBlank()) "توجه: اگر پیام فعلی کاربر کوتاه یا ارجاعی (مثل «آن»، «این»، «هزینه»، «امکانات») است، آن را مستقیماً در چارچوب موضوع فعال («${context.activeTopic}») پاسخ بده." else ""}
            خلاصه زمینه مکالمات قبلی این گفتگو:
            $summaryBlock

            پیام‌های قدیمی مرتبط در همین گفتگو:
            $relevantOlderBlock

            تاریخچه مکالمه اخیر همین گفتگو:
            $historyBlock

            وضعیت واقعی برنامه و حافظه بلندمدت کاربر:
            ${context.appSnapshotSummary}

            $toolBlock

            پیام فعلی کاربر:
            ${prompt.question}
        """.trimIndent()
    }
}

