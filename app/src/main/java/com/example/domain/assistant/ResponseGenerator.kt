package com.example.domain.assistant

import com.example.data.preferences.AssistantPersonality
import com.example.domain.assistant.action.LiteRtToolExecutor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

class ResponseGenerator(
    private val aiProvider: AIProvider = UnconfiguredAiProvider(),
    private val promptManager: PromptManager = PromptManager(),
    private val errorHandler: ErrorHandler = ErrorHandler(),
    private val aiEngine: AIEngine? = null
) {

    private fun isEmptyCalendarScheduleProposal(tool: ToolExecutionResult?): Boolean {
        return tool != null &&
            tool.actionTag == "SCHEDULE" &&
            tool.pendingConfirmationType == null &&
            tool.summaryText.startsWith("برای این روز هنوز کاری ثبت نشده است")
    }

    fun canStream(prompt: AssistantPromptInput, isServiceAvailable: Boolean): Boolean {
        val allowsGeneration = prompt.toolResult == null || isEmptyCalendarScheduleProposal(prompt.toolResult)
        return isServiceAvailable &&
            allowsGeneration &&
            aiProvider is LocalLiteRtAiProvider &&
            aiProvider.isConfigured
    }

    fun generateStream(prompt: AssistantPromptInput): Flow<String> {
        val localProvider = aiProvider as? LocalLiteRtAiProvider ?: return emptyFlow()
        if (!localProvider.isConfigured) return emptyFlow()
        val displayName = resolveDisplayName(prompt.context.userName)
        val liteRtRequest = promptManager.buildLiteRtRequest(prompt, displayName)
        return localProvider.generateReplyStream(liteRtRequest)
    }

    fun generateStreamWithTools(
        prompt: AssistantPromptInput,
        toolExecutor: LiteRtToolExecutor? = null
    ): Flow<LocalStreamEvent> {
        val localProvider = aiProvider as? LocalLiteRtAiProvider ?: return emptyFlow()
        if (!localProvider.isConfigured) return emptyFlow()
        val displayName = resolveDisplayName(prompt.context.userName)
        val liteRtRequest = promptManager.buildLiteRtRequest(
            prompt = prompt,
            displayName = displayName,
            enableNativeTools = toolExecutor != null && prompt.toolResult == null
        )
        return localProvider.generateStreamWithTools(liteRtRequest, toolExecutor)
    }

    suspend fun generate(
        prompt: AssistantPromptInput,
        isServiceAvailable: Boolean,
        toolExecutor: LiteRtToolExecutor? = null
    ): ResponseGenerationOutcome {
        val displayName = resolveDisplayName(prompt.context.userName)
        val tool = prompt.toolResult

        // Deterministic local domain engine result when offline or when external AI provider is unconfigured:
        // preserve factual truth and apply personality framing cleanly without inventing data.
        if (!isServiceAvailable || !aiProvider.isConfigured) {
            if (tool != null && tool.summaryText.isNotBlank()) {
                val styled = applyDeterministicPersonalityTone(
                    coreSummary = tool.summaryText,
                    personality = prompt.personality,
                    hasPendingConfirmation = tool.pendingConfirmationType != null
                )
                return ResponseGenerationOutcome(
                    text = styled,
                    isRemoteSuccess = false,
                    isError = false
                )
            }
            if (!aiProvider.isConfigured) {
                val err = errorHandler.mapInferenceResult(
                    AiInferenceResult.NotConfigured,
                    aiProvider.providerName
                )
                return ResponseGenerationOutcome(
                    text = if (prompt.detectedLanguage == "en") err.englishMessage else err.persianMessage,
                    isRemoteSuccess = false,
                    isError = true,
                    errorReason = err.code.name
                )
            }
            val err = errorHandler.mapUnavailable(
                AiAvailabilitySnapshot(AiAvailabilityStatus.OFFLINE, isAvailable = false)
            )
            return ResponseGenerationOutcome(
                text = if (prompt.detectedLanguage == "en") err.englishMessage else err.persianMessage,
                isRemoteSuccess = false,
                isError = true,
                errorReason = err.code.name
            )
        }

        // When backed by on-device Gemma 4 E2B-it and a verified deterministic tool already ran
        // (e.g., Reminder CRUD / Task CRUD / DB Plan with confirmation), return the verified tool
        // summary directly with personality styling so factual IDs, dates, or times are never altered.
        if (aiProvider is LocalLiteRtAiProvider &&
            tool != null &&
            tool.summaryText.isNotBlank() &&
            !isEmptyCalendarScheduleProposal(tool)
        ) {
            val styled = applyDeterministicPersonalityTone(
                coreSummary = tool.summaryText,
                personality = prompt.personality,
                hasPendingConfirmation = tool.pendingConfirmationType != null
            )
            return ResponseGenerationOutcome(
                text = styled,
                isRemoteSuccess = false,
                isError = false
            )
        }

        val fullPrompt = if (aiProvider is LocalLiteRtAiProvider) null else {
            promptManager.buildConversationPrompt(prompt, displayName)
        }
        val liteRtRequest = if (aiProvider is LocalLiteRtAiProvider) {
            promptManager.buildLiteRtRequest(
                prompt = prompt,
                displayName = displayName,
                enableNativeTools = toolExecutor != null && tool == null
            )
        } else null

        try {
            var nativeExecutedTool: ToolExecutionResult? = null
            val result = if (aiProvider is LocalLiteRtAiProvider && liteRtRequest != null) {
                if (aiEngine != null) {
                    val outcome = aiEngine.generateReplyWithTools(liteRtRequest, toolExecutor)
                    nativeExecutedTool = outcome.executedToolResult
                    outcome.execution
                } else {
                    val outcome = aiProvider.generateReplyDetailed(liteRtRequest, toolExecutor)
                    nativeExecutedTool = outcome.executedToolResult
                    when (val rawResult = outcome.inference) {
                        is AiInferenceResult.Success -> AiExecutionResult.Success(rawResult.text)
                        else -> AiExecutionResult.Failure(
                            errorHandler.mapInferenceResult(rawResult, aiProvider.providerName)
                        )
                    }
                }
            } else if (aiEngine != null) {
                aiEngine.generateReply(fullPrompt!!)
            } else {
                when (val rawResult = aiProvider.generateReplyDetailed(fullPrompt!!)) {
                    is AiInferenceResult.Success -> AiExecutionResult.Success(rawResult.text)
                    else -> AiExecutionResult.Failure(
                        errorHandler.mapInferenceResult(rawResult, aiProvider.providerName)
                    )
                }
            }

            if (nativeExecutedTool?.pendingConfirmationType != null) {
                val confirmText = applyDeterministicPersonalityTone(
                    coreSummary = nativeExecutedTool.summaryText,
                    personality = prompt.personality,
                    hasPendingConfirmation = true
                )
                return ResponseGenerationOutcome(
                    text = confirmText,
                    isRemoteSuccess = false,
                    isError = false,
                    executedToolResult = nativeExecutedTool
                )
            }

            when (result) {
                is AiExecutionResult.Success -> {
                    val effectivePrompt = if (nativeExecutedTool != null && prompt.toolResult == null) {
                        prompt.copy(toolResult = nativeExecutedTool)
                    } else {
                        prompt
                    }
                    val validated = validate(result.text, effectivePrompt)
                    if (validated.isNotBlank()) {
                        return ResponseGenerationOutcome(
                            text = validated,
                            isRemoteSuccess = true,
                            executedToolResult = nativeExecutedTool
                        )
                    }
                }
                is AiExecutionResult.Failure -> {
                    val activeTool = nativeExecutedTool ?: tool
                    if (activeTool != null && activeTool.summaryText.isNotBlank()) {
                        return ResponseGenerationOutcome(
                            text = applyDeterministicPersonalityTone(
                                coreSummary = activeTool.summaryText,
                                personality = prompt.personality,
                                hasPendingConfirmation = activeTool.pendingConfirmationType != null
                            ),
                            isRemoteSuccess = false,
                            isError = false,
                            executedToolResult = nativeExecutedTool
                        )
                    }
                    return ResponseGenerationOutcome(
                        text = if (prompt.detectedLanguage == "en") {
                            result.errorInfo.englishMessage
                        } else {
                            result.errorInfo.persianMessage
                        },
                        isRemoteSuccess = false,
                        isError = true,
                        errorReason = result.errorInfo.code.name
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val info = errorHandler.mapException(e)
            if (tool == null || tool.summaryText.isBlank()) {
                return ResponseGenerationOutcome(
                    text = if (prompt.detectedLanguage == "en") info.englishMessage else info.persianMessage,
                    isRemoteSuccess = false,
                    isError = true,
                    errorReason = info.code.name
                )
            }
        }

        // Honest fallback: return verified local tool summary if one executed, else report error honestly
        return if (tool != null && tool.summaryText.isNotBlank()) {
            ResponseGenerationOutcome(
                text = applyDeterministicPersonalityTone(
                    coreSummary = tool.summaryText,
                    personality = prompt.personality,
                    hasPendingConfirmation = tool.pendingConfirmationType != null
                ),
                isRemoteSuccess = false,
                isError = false
            )
        } else {
            val err = errorHandler.mapInferenceResult(AiInferenceResult.EmptyResponse, aiProvider.providerName)
            ResponseGenerationOutcome(
                text = if (prompt.detectedLanguage == "en") err.englishMessage else err.persianMessage,
                isRemoteSuccess = false,
                isError = true,
                errorReason = err.code.name
            )
        }
    }

    fun applyDeterministicPersonalityTone(
        coreSummary: String,
        personality: AssistantPersonality,
        hasPendingConfirmation: Boolean = false
    ): String {
        val body = coreSummary.trim()
        if (hasPendingConfirmation) {
            return when (personality) {
                AssistantPersonality.CONCISE -> body
                AssistantPersonality.BOLD -> "⚡ تصمیم‌گیری سریع:\n$body"
                AssistantPersonality.POETIC -> "✨ در امتداد مسیر امروز:\n$body"
                AssistantPersonality.HUMOROUS -> "😄 یک لحظه هماهنگی قبل از اجرا:\n$body"
                AssistantPersonality.MOTIVATIONAL -> "🌱 یک قدم هوشمندانه جلوتر:\n$body"
            }
        }
        return when (personality) {
            AssistantPersonality.CONCISE ->
                body.lineSequence().filter { it.isNotBlank() }.joinToString("\n")
            AssistantPersonality.MOTIVATIONAL ->
                "$body\n\n💪 عالی پیش می‌روی؛ همین قدم‌های پیوسته نتیجه را می‌سازند."
            AssistantPersonality.POETIC ->
                "✨ هر گام کوچک، سطر تازه‌ای در دفتر روزهای روشن توست.\n\n$body"
            AssistantPersonality.HUMOROUS ->
                "$body\n\n😄 اگر کارها هم به همین مرتبی خودشون انجام می‌شدن که عالی بود؛ ولی من کنارتم!"
            AssistantPersonality.BOLD ->
                "⚡ روشن و بی‌پرده:\n$body\n\n🎯 الان وقت به تعویق انداختن نیست؛ اولین قدم را همین حالا بردار."
        }
    }

    fun validate(rawAnswer: String, prompt: AssistantPromptInput): String {
        var cleaned = LocalOutputQualityGuard.sanitizeModelOutput(rawAnswer)
        if (cleaned.startsWith("```") && cleaned.endsWith("```")) {
            cleaned = cleaned
                .removePrefix("```markdown")
                .removePrefix("```json")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()
        }
        cleaned = LocalOutputQualityGuard.sanitizeModelOutput(cleaned)

        val tool = prompt.toolResult
        if (tool != null && !tool.executed && cleaned.contains("با موفقیت ثبت شد")) {
            return tool.summaryText
        }
        if (tool?.pendingConfirmationType != null) {
            return tool.summaryText
        }

        val repAnalysis = LocalOutputQualityGuard.detectAbnormalRepetition(cleaned)
        if (repAnalysis.isAbnormal) {
            val prefix = LocalOutputQualityGuard.extractCoherentPrefixOrNull(
                cleaned,
                repAnalysis.loopStartCharIndex
            )
            cleaned = prefix ?: return ""
        }

        return cleaned
    }

    private fun resolveDisplayName(userName: String?): String? {
        val clean = userName?.trim().orEmpty()
        if (clean.isBlank() || clean == "کاربر همراه تک1" || clean == "کاربر گرامی") {
            return null
        }
        return clean
    }
}

typealias ResponseGenerationEngine = ResponseGenerator
