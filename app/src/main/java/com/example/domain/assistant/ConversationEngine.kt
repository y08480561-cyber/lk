package com.example.domain.assistant

import android.content.Context
import com.example.data.local.entity.AssistantMessageEntity
import com.example.data.preferences.AssistantPersonality
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.repository.PlannerRepository
import com.example.domain.assistant.action.AssistantCapabilityRegistry
import com.example.domain.assistant.action.LiteRtToolExecutor
import com.example.domain.assistant.action.LiteRtToolInvocationResult
import com.example.domain.assistant.action.Tak1ActionEngine
import com.example.domain.assistant.action.Tak1LiteRtToolBridge
import com.example.utilities.PersianTextUtils
import com.example.utilities.ServiceAvailabilityProvider
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.util.UUID

class ConversationEngine(
    val memoryManager: MemoryManager,
    val contextManager: ContextManager,
    val intentEngine: IntentDetectionEngine,
    val planningEngine: PlanningEngine,
    val taskEngine: TaskManagementEngine,
    val habitEngine: HabitEngine,
    val goalEngine: GoalManagementEngine,
    val dailyReviewEngine: DailyReviewEngine,
    val weeklyReviewEngine: WeeklyReviewEngine,
    val recommendationEngine: RecommendationEngine,
    val responseGenerator: ResponseGenerator,
    private val availabilityProvider: ServiceAvailabilityProvider? = null,
    private val personalityProvider: (() -> AssistantPersonality)? = null,
    val toolRouter: ToolRouter? = null,
    private val localLLMEngine: LocalLLMEngine? = null,
    repository: PlannerRepository? = null,
    preferencesRepository: UserPreferencesRepository? = null,
    appContext: Context? = null,
    tak1ActionEngine: Tak1ActionEngine? = null
) {
    private val resolvedActionEngine: Tak1ActionEngine? = tak1ActionEngine ?: repository?.let { repo ->
        Tak1ActionEngine(
            repository = repo,
            goalEngine = goalEngine,
            taskEngine = taskEngine,
            habitEngine = habitEngine,
            planningEngine = planningEngine,
            dailyReviewEngine = dailyReviewEngine,
            weeklyReviewEngine = weeklyReviewEngine,
            recommendationEngine = recommendationEngine,
            memoryManager = memoryManager,
            toolRouter = toolRouter,
            preferencesRepository = preferencesRepository,
            appContext = appContext
        )
    }

    suspend fun processMessage(
        userMessage: String,
        userName: String? = null,
        sessionId: Long = 1L,
        personality: AssistantPersonality = personalityProvider?.invoke() ?: AssistantPersonality.MOTIVATIONAL,
        idempotencyKey: String? = null,
        skipUserMessagePersist: Boolean = false,
        onStreamingChunk: ((String) -> Unit)? = null,
        preloadedContext: MemoryContext? = null
    ): AssistantMessageEntity {
        val cleanInput = userMessage.trim()
        if (!skipUserMessagePersist) {
            memoryManager.recordUserMessageIfPending(cleanInput, sessionId)
        }

        val effectiveIdempotencyKey = idempotencyKey ?: "msg_${sessionId}_${cleanInput.hashCode()}_${System.currentTimeMillis() / 3000L}"

        // Check if there is a pending sensitive confirmation or memory consent waiting in this session
        val pendingMsg = memoryManager.getPendingConfirmation(sessionId)
        if (pendingMsg != null) {
            if (intentEngine.isConfirmationYes(cleanInput)) {
                return resolvePendingConfirmation(
                    messageId = pendingMsg.id,
                    approved = true,
                    sessionId = sessionId,
                    recordUserReply = false
                )
            } else if (intentEngine.isConfirmationNo(cleanInput)) {
                return resolvePendingConfirmation(
                    messageId = pendingMsg.id,
                    approved = false,
                    sessionId = sessionId,
                    recordUserReply = false
                )
            }
        }

        val recent = memoryManager.getRecentMessages(sessionId, 4)
        val lastAiText = recent.lastOrNull { !it.isFromUser }?.text
        val isServiceReady = (availabilityProvider?.refresh() ?: true) || (localLLMEngine?.isReady() == true)

        // 1. Context Retrieval (provides activeTopic + isolated recent history for intent & reply)
        val context = preloadedContext ?: contextManager.buildContext(
            userMessage = cleanInput,
            userName = userName,
            sessionId = sessionId
        )

        // 2. Context-Aware Intent Detection
        val intent = intentEngine.detect(
            userMessage = cleanInput,
            lastAssistantText = lastAiText,
            allowRemoteModel = isServiceReady,
            recentHistory = context.recentConversation,
            activeTopic = context.activeTopic
        )

        // 3. Domain Engine Execution (with Idempotency + Verification)
        var executionResult = executeIntentOnEngines(intent, cleanInput, context, effectiveIdempotencyKey)

        // 4. Construct Prompt
        val prompt = AssistantPromptInput(
            question = cleanInput,
            context = context,
            toolResult = executionResult,
            instructions = "پاسخ دقیق، مرتبط، شفاف و به زبان کاربر بده. اطلاعات نامطمئن را قطعی اعلام نکن.",
            detectedLanguage = intent.detectedLanguage,
            personality = personality
        )

        val nativeToolExecutor = if (executionResult == null && resolvedActionEngine != null) {
            buildNativeToolExecutor(cleanInput, context, effectiveIdempotencyKey)
        } else {
            null
        }

        // 5. Generate & Validate Response (stream incrementally when backed by LocalLiteRtAiProvider)
        var outcome: ResponseGenerationOutcome? = null
        if (onStreamingChunk != null && responseGenerator.canStream(prompt, isServiceReady)) {
            try {
                val acc = StringBuilder()
                var completedEvent: LocalStreamEvent.Completed? = null
                responseGenerator.generateStreamWithTools(prompt, nativeToolExecutor).collect { event ->
                    when (event) {
                        is LocalStreamEvent.TextChunk -> {
                            if (event.delta.isNotEmpty()) {
                                acc.append(event.delta)
                                val displayStream = acc.toString().trimStart()
                                if (displayStream.isNotEmpty()) {
                                    onStreamingChunk(displayStream)
                                }
                            }
                        }
                        is LocalStreamEvent.ToolExecuted -> {
                            executionResult = event.result
                        }
                        is LocalStreamEvent.Completed -> {
                            completedEvent = event
                            if (event.toolResult != null && executionResult == null) {
                                executionResult = event.toolResult
                            }
                        }
                    }
                }
                val streamedRaw = (completedEvent?.finalText?.takeIf { it.isNotBlank() } ?: acc.toString()).trim()
                if (executionResult?.pendingConfirmationType != null) {
                    val styledConfirm = responseGenerator.applyDeterministicPersonalityTone(
                        coreSummary = executionResult.summaryText,
                        personality = personality,
                        hasPendingConfirmation = true
                    )
                    outcome = ResponseGenerationOutcome(
                        text = styledConfirm,
                        isRemoteSuccess = false,
                        isError = false,
                        executedToolResult = executionResult
                    )
                } else if (streamedRaw.isNotEmpty()) {
                    val parsedCall = if (executionResult == null) toolRouter?.parseToolCallFromJson(streamedRaw) else null
                    if (parsedCall != null) {
                        executionResult = toolRouter!!.executeAction(parsedCall.action, parsedCall.arguments)
                        val styled = responseGenerator.applyDeterministicPersonalityTone(
                            coreSummary = executionResult.summaryText,
                            personality = personality,
                            hasPendingConfirmation = executionResult.pendingConfirmationType != null
                        )
                        outcome = ResponseGenerationOutcome(text = styled, isRemoteSuccess = false, isError = false)
                    } else {
                        val effectivePrompt = if (executionResult != null && prompt.toolResult == null) {
                            prompt.copy(toolResult = executionResult)
                        } else {
                            prompt
                        }
                        val validated = responseGenerator.validate(streamedRaw, effectivePrompt)
                        if (validated.isNotBlank()) {
                            outcome = ResponseGenerationOutcome(
                                text = validated,
                                isRemoteSuccess = true,
                                executedToolResult = executionResult
                            )
                        } else if (executionResult != null && executionResult.summaryText.isNotBlank()) {
                            val styled = responseGenerator.applyDeterministicPersonalityTone(
                                coreSummary = executionResult.summaryText,
                                personality = personality,
                                hasPendingConfirmation = executionResult.pendingConfirmationType != null
                            )
                            outcome = ResponseGenerationOutcome(
                                text = styled,
                                isRemoteSuccess = false,
                                isError = false,
                                executedToolResult = executionResult
                            )
                        } else {
                            outcome = ResponseGenerationOutcome(
                                text = if (intent.detectedLanguage == "en") {
                                    "The local model produced a repetitive response and was stopped. Please ask more concisely."
                                } else {
                                    "مدل محلی دچار تکرار غیرعادی خروجی شد و متوقف گردید. لطفاً پرسش را کوتاه‌تر یا دقیق‌تر بپرسید."
                                },
                                isRemoteSuccess = false,
                                isError = true,
                                errorReason = GenerationStopReason.REPETITION_GUARD.name
                            )
                        }
                    }
                } else if (executionResult != null && executionResult.summaryText.isNotBlank()) {
                    val styled = responseGenerator.applyDeterministicPersonalityTone(
                        coreSummary = executionResult.summaryText,
                        personality = personality,
                        hasPendingConfirmation = executionResult.pendingConfirmationType != null
                    )
                    outcome = ResponseGenerationOutcome(
                        text = styled,
                        isRemoteSuccess = false,
                        isError = false,
                        executedToolResult = executionResult
                    )
                } else {
                    val diag = localLLMEngine?.lastDiagnostic?.value
                    val errText = when (diag?.stopReason) {
                        GenerationStopReason.REPETITION_GUARD ->
                            if (intent.detectedLanguage == "en") {
                                "The local model produced a repetitive response and was stopped."
                            } else {
                                "مدل محلی دچار تکرار غیرعادی خروجی شد و متوقف گردید. لطفاً دوباره امتحان کنید."
                            }
                        else ->
                            if (intent.detectedLanguage == "en") {
                                "No valid output was produced by the local model."
                            } else {
                                "مدل آفلاین خروجی معتبری تولید نکرد. لطفاً دوباره امتحان کنید."
                            }
                    }
                    outcome = ResponseGenerationOutcome(
                        text = errText,
                        isRemoteSuccess = false,
                        isError = true,
                        errorReason = diag?.stopReason?.name ?: GenerationStopReason.EMPTY_OUTPUT.name
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val errInfo = ErrorHandler().mapException(e)
                outcome = ResponseGenerationOutcome(
                    text = if (intent.detectedLanguage == "en") errInfo.englishMessage else errInfo.persianMessage,
                    isRemoteSuccess = false,
                    isError = true,
                    errorReason = errInfo.code.name
                )
            }
        }

        if (outcome == null) {
            val generated = responseGenerator.generate(
                prompt = prompt,
                isServiceAvailable = isServiceReady,
                toolExecutor = nativeToolExecutor
            )
            if (executionResult == null && generated.executedToolResult != null) {
                executionResult = generated.executedToolResult
            }
            if (executionResult == null && generated.isRemoteSuccess) {
                val parsedCall = toolRouter?.parseToolCallFromJson(generated.text)
                if (parsedCall != null) {
                    executionResult = toolRouter.executeAction(parsedCall.action, parsedCall.arguments)
                    val styled = responseGenerator.applyDeterministicPersonalityTone(
                        coreSummary = executionResult.summaryText,
                        personality = personality,
                        hasPendingConfirmation = executionResult.pendingConfirmationType != null
                    )
                    outcome = ResponseGenerationOutcome(text = styled, isRemoteSuccess = false, isError = false)
                } else {
                    outcome = generated
                }
            } else {
                outcome = generated
            }
        }

        val finalOutcome = outcome
        val pendingType = executionResult?.pendingConfirmationType
        val pendingPayload = executionResult?.pendingConfirmationPayload
        val pendingStatus = if (pendingType != null) "PENDING" else null

        // 6. Persist in Session History with Smart Action Card metadata
        val executedTool = executionResult?.takeIf { it.executed }
        return memoryManager.saveAssistantTurn(
            sessionId = sessionId,
            userMessage = if (skipUserMessagePersist) "" else cleanInput,
            answer = finalOutcome.text,
            actionTag = executedTool?.actionTag,
            isError = finalOutcome.isError,
            pendingActionType = pendingType,
            pendingActionPayload = pendingPayload,
            pendingActionStatus = pendingStatus,
            actionModule = executionResult?.actionModule,
            actionEntityId = executionResult?.createdEntityId,
            actionDataJson = executedTool?.actionDataJson
        )
    }

    suspend fun resolvePendingConfirmation(
        messageId: Long,
        approved: Boolean,
        sessionId: Long = 1L,
        recordUserReply: Boolean = false
    ): AssistantMessageEntity {
        val pendingMsg = memoryManager.getRecentMessages(sessionId, 25)
            .firstOrNull { it.id == messageId }
            ?: memoryManager.getPendingConfirmation(sessionId)

        if (pendingMsg == null || pendingMsg.pendingActionStatus != "PENDING") {
            return memoryManager.saveAssistantTurn(
                sessionId = sessionId,
                userMessage = if (recordUserReply) (if (approved) "تأیید" else "لغو") else "",
                answer = "عملیات در انتظار تأیید یافت نشد یا قبلاً تعیین وضعیت شده است."
            )
        }

        memoryManager.updateConfirmationStatus(
            messageId = pendingMsg.id,
            newStatus = if (approved) "CONFIRMED" else "CANCELLED"
        )

        if (!approved) {
            return memoryManager.saveAssistantTurn(
                sessionId = sessionId,
                userMessage = if (recordUserReply) "لغو" else "",
                answer = "عملیات لغو شد و تغییری در اطلاعات شما ایجاد نشد."
            )
        }

        val confirmKey = "confirm_${pendingMsg.id}_${pendingMsg.pendingActionType}"
        val result = when (pendingMsg.pendingActionType) {
            "DELETE_TASK" -> taskEngine.confirmDeleteTask(pendingMsg.pendingActionPayload)
            "DELETE_GOAL" -> goalEngine.confirmDeleteGoal(pendingMsg.pendingActionPayload)
            "DELETE_HABIT" -> habitEngine.confirmDeleteHabit(pendingMsg.pendingActionPayload)
            "DELETE_ROUTINE" -> resolvedActionEngine?.moduleHandlers?.confirmDeleteRoutine(pendingMsg.pendingActionPayload)
                ?: ToolExecutionResult(false, null, "سرویس مدیریت روتین‌ها در دسترس نیست.")
            "DELETE_NOTE" -> resolvedActionEngine?.moduleHandlers?.confirmDeleteNote(pendingMsg.pendingActionPayload)
                ?: ToolExecutionResult(false, null, "سرویس مدیریت یادداشت‌ها در دسترس نیست.")
            "CLEAR_SESSION_HISTORY" -> resolvedActionEngine?.moduleHandlers?.confirmClearSessionHistory(
                pendingMsg.pendingActionPayload,
                sessionId
            ) ?: ToolExecutionResult(false, null, "سرویس پاک‌سازی تاریخچه در دسترس نیست.")
            "DELETE_REMINDER" -> {
                val reminderId = pendingMsg.pendingActionPayload
                    ?.let { runCatching { JSONObject(it).optLong("reminderId", -1L) }.getOrNull() }
                    ?.takeIf { it > 0L }
                toolRouter?.executeAction(
                    "DELETE_REMINDER",
                    mapOf("reminder_id" to reminderId, "confirmed" to true)
                ) ?: ToolExecutionResult(false, null, "سرویس مدیریت یادآورها در دسترس نیست.")
            }
            "RESCHEDULE_PLAN" -> planningEngine.confirmReschedulePlan(pendingMsg.pendingActionPayload)
            "APPLY_STRUCTURED_PLAN" -> planningEngine.applyStructuredPlan(pendingMsg.pendingActionPayload, confirmKey)
            "ADJUST_GOAL_TIMELINE" -> goalEngine.confirmAdjustGoalTimeline(pendingMsg.pendingActionPayload)
            "SAVE_MEMORY" -> {
                val json = pendingMsg.pendingActionPayload?.let { runCatching { JSONObject(it) }.getOrNull() }
                val level = json?.optString("level", "PREFERENCE") ?: "PREFERENCE"
                val content = json?.optString("content", "")?.trim().orEmpty()
                when {
                    content.isBlank() -> ToolExecutionResult(false, null, "محتوای حافظه معتبر نبود.")
                    memoryManager.containsSensitivePersonalData(content) ->
                        ToolExecutionResult(
                            executed = false,
                            actionTag = null,
                            summaryText = "برای حفظ امنیت حریم خصوصی، داده‌های حساس مثل رمز عبور، شماره کارت یا کد ملی در حافظه دستیار ذخیره نمی‌شوند."
                        )
                    else -> {
                        val savedId = memoryManager.saveMemoryWithConsent(level, content, consentGranted = true)
                        ToolExecutionResult(
                            executed = true,
                            actionTag = "MEMORY_SAVED",
                            summaryText = "اطلاعات «$content» با رضایت شما در حافظه دستیار ذخیره شد. هر زمان می‌توانید از بخش حافظه آن را مشاهده، ویرایش یا حذف کنید.",
                            createdEntityId = savedId
                        )
                    }
                }
            }
            else -> ToolExecutionResult(false, null, "نوع عملیات تأییدی نامشخص است.")
        }

        return memoryManager.saveAssistantTurn(
            sessionId = sessionId,
            userMessage = if (recordUserReply) "تأیید" else "",
            answer = result.summaryText,
            actionTag = result.takeIf { it.executed }?.actionTag,
            actionModule = result.actionModule,
            actionEntityId = result.createdEntityId,
            actionDataJson = result.takeIf { it.executed }?.actionDataJson
        )
    }

    private fun buildNativeToolExecutor(
        userMessage: String,
        context: MemoryContext,
        baseIdempotencyKey: String
    ): LiteRtToolExecutor? {
        val engine = resolvedActionEngine ?: return null
        val lastReferencedGoalId = context.recentConversation
            .lastOrNull { (it.actionModule == "GOALS" || it.actionTag?.contains("GOAL") == true) && it.actionEntityId != null }
            ?.actionEntityId
        return LiteRtToolExecutor { toolName, rawArgs ->
            val resolved = Tak1LiteRtToolBridge.resolveActionAndParams(toolName, rawArgs)
            if (resolved == null) {
                return@LiteRtToolExecutor LiteRtToolInvocationResult(
                    toolName = toolName,
                    mappedActionName = toolName,
                    executionResult = ToolExecutionResult(
                        executed = false,
                        actionTag = null,
                        summaryText = "ابزار «$toolName» در لیست قابلیت‌های مجاز برنامه نیست و اجرا نشد."
                    )
                )
            }
            val (actionName, params) = resolved
            if (actionName == "SAVE_MEMORY") {
                val content = params.optString("memoryContent", params.optString("content", userMessage)).trim()
                val level = params.optString("memoryLevel", "PREFERENCE").trim().ifBlank { "PREFERENCE" }
                val res = if (content.isBlank() || memoryManager.containsSensitivePersonalData(content)) {
                    ToolExecutionResult(
                        executed = false,
                        actionTag = null,
                        summaryText = "موارد حساس یا نامعتبر در حافظه دستیار ذخیره نمی‌شوند."
                    )
                } else {
                    val payload = JSONObject().apply {
                        put("level", level)
                        put("content", content)
                    }.toString()
                    ToolExecutionResult(
                        executed = false,
                        actionTag = null,
                        summaryText = "آیا مایل هستی این مورد را با رضایت شما در حافظه بلندمدت دستیار ذخیره کنم؟\n\n«$content»",
                        pendingConfirmationType = "SAVE_MEMORY",
                        pendingConfirmationPayload = payload
                    )
                }
                return@LiteRtToolExecutor LiteRtToolInvocationResult(toolName, actionName, res)
            }

            if (!AssistantCapabilityRegistry.isSupported(actionName)) {
                return@LiteRtToolExecutor LiteRtToolInvocationResult(
                    toolName = toolName,
                    mappedActionName = actionName,
                    executionResult = ToolExecutionResult(
                        executed = false,
                        actionTag = null,
                        summaryText = "عملیات «$actionName» پشتیبانی نمی‌شود."
                    )
                )
            }

            val callKey = "${baseIdempotencyKey}_${actionName}"
            val dispatched = engine.dispatch(
                rawAction = actionName,
                params = params,
                userMessage = userMessage,
                context = context,
                idempotencyKey = callKey,
                lastReferencedGoalId = lastReferencedGoalId
            ) ?: ToolExecutionResult(
                executed = false,
                actionTag = null,
                summaryText = "امکان اجرای عملیات «$actionName» وجود نداشت."
            )
            LiteRtToolInvocationResult(
                toolName = toolName,
                mappedActionName = actionName,
                executionResult = dispatched
            )
        }
    }

    private suspend fun executeIntentOnEngines(
        intent: DetectedIntent,
        userMessage: String,
        context: MemoryContext,
        idempotencyKey: String
    ): ToolExecutionResult? {
        if (!intent.requiresTool || intent.tool.isNullOrBlank() || intent.tool == "NONE") {
            return null
        }
        val params = intent.parametersJson?.let { runCatching { JSONObject(it) }.getOrNull() }
        val lastReferencedGoalId = context.recentConversation
            .lastOrNull { (it.actionModule == "GOALS" || it.actionTag?.contains("GOAL") == true) && it.actionEntityId != null }
            ?.actionEntityId

        if (intent.tool.uppercase() != "SAVE_MEMORY" && resolvedActionEngine != null) {
            return resolvedActionEngine.dispatch(
                rawAction = intent.tool,
                params = params,
                userMessage = userMessage,
                context = context,
                idempotencyKey = idempotencyKey,
                lastReferencedGoalId = lastReferencedGoalId
            )
        }

        return when (intent.tool.uppercase()) {
            "CREATE_REMINDER" -> toolRouter?.executeAction(
                "CREATE_REMINDER",
                extractReminderArguments(params, userMessage, requireExplicitTime = true)
            )
            "UPDATE_REMINDER" -> toolRouter?.executeAction(
                "UPDATE_REMINDER",
                extractReminderArguments(params, userMessage, requireExplicitTime = false)
            )
            "DELETE_REMINDER" -> toolRouter?.executeAction(
                "DELETE_REMINDER",
                extractDeleteReminderArguments(params, userMessage)
            )
            "LIST_REMINDERS" -> toolRouter?.executeAction("LIST_REMINDERS", emptyMap())
            "CREATE_TASK" -> taskEngine.createTask(params, userMessage, idempotencyKey)
            "EDIT_TASK" -> taskEngine.editTask(params, userMessage)
            "COMPLETE_TASK" -> taskEngine.completeTask(params, userMessage, idempotencyKey)
            "DELETE_TASK" -> taskEngine.requestDeleteTask(params, userMessage)
            "QUERY_HIGH_PRIORITY" -> taskEngine.queryHighPriorityTasks()
            "CREATE_HABIT" -> habitEngine.createHabit(params, userMessage, idempotencyKey)
            "CHECK_HABIT" -> habitEngine.checkInHabit(params, userMessage)
            "HABIT_REPORT" -> habitEngine.analyzeHabitsReport()
            "DELETE_HABIT" -> habitEngine.requestDeleteHabit(params, userMessage)
            "CREATE_GOAL" -> goalEngine.createGoal(params, userMessage, idempotencyKey)
            "LIST_GOALS" -> goalEngine.listGoals(params)
            "GET_GOAL_DETAIL" -> goalEngine.getGoalDetail(params, userMessage, lastReferencedGoalId)
            "SEARCH_GOALS" -> goalEngine.searchGoals(params, userMessage)
            "UPDATE_GOAL" -> goalEngine.updateGoal(params, userMessage, lastReferencedGoalId)
            "UPDATE_GOAL_PROGRESS" -> goalEngine.updateGoalProgress(params, userMessage, lastReferencedGoalId)
            "COMPLETE_GOAL" -> goalEngine.completeGoal(params, userMessage, lastReferencedGoalId)
            "SUMMARIZE_GOALS" -> goalEngine.summarizeGoals()
            "SPLIT_GOAL" -> goalEngine.splitGoal(params, userMessage)
            "CHECK_DELAYED_GOALS" -> goalEngine.checkDelayedGoalsAndSuggest()
            "DELETE_GOAL" -> goalEngine.requestDeleteGoal(params, userMessage, lastReferencedGoalId)
            "LIST_TASKS" -> toolRouter?.executeAction("LIST_TASKS", emptyMap())
            "DAILY_PLAN", "QUERY_SCHEDULE" -> {
                val isLight = userMessage.contains("سبک")
                val targetDayOffset = when {
                    params?.has("daysFromNow") == true -> params.optLong("daysFromNow", 0L).coerceIn(0L, 7L)
                    userMessage.contains("فردا") || userMessage.lowercase().contains("tomorrow") -> 1L
                    else -> 0L
                }
                val avail = extractAvailableMinutes(params, userMessage)
                planningEngine.buildDailyPlan(
                    memories = context.consentedMemories,
                    isLightPlan = isLight,
                    availableMinutesParam = avail,
                    targetDayOffset = targetDayOffset
                )
            }
            "WEEKLY_PLAN" -> planningEngine.buildWeeklyPlan(context.consentedMemories)
            "LONG_TERM_PLAN" -> planningEngine.buildLongTermPlan()
            "RESCHEDULE_PLAN" -> planningEngine.requestRescheduleOverdueOrToday(userMessage)
            "MORNING_REVIEW" -> dailyReviewEngine.runMorningCheckpoint(params, userMessage, idempotencyKey)
            "EVENING_REVIEW" -> {
                val energy = ReviewEnergyLevel.fromInput(
                    params?.optString("energyLevel")?.takeIf { it.isNotBlank() } ?: userMessage
                )
                val obstacle = ReviewObstacle.fromInput(
                    params?.optString("mainObstacle")?.takeIf { it.isNotBlank() } ?: userMessage
                )
                val note = params?.optString("note", "")?.trim().orEmpty()
                dailyReviewEngine.submitEveningReview(
                    energyLevel = energy,
                    mainObstacle = obstacle,
                    note = note,
                    idempotencyKey = idempotencyKey
                )
            }
            "WEEKLY_REVIEW" -> weeklyReviewEngine.generateWeeklyReview(idempotencyKey)
            "QUERY_WEEKLY_REPORT" -> recommendationEngine.analyzeAndRecommend(isWeeklyReport = true)
            "QUERY_SUMMARY" -> {
                val isWeekly = userMessage.contains("هفته")
                recommendationEngine.analyzeAndRecommend(isWeeklyReport = isWeekly)
            }
            "QUERY_UNFINISHED" -> recommendationEngine.buildUnfinishedTasksReport()
            "SEARCH_MEMORY" -> {
                val q = params?.optString("searchQuery", "")?.takeIf { it.isNotBlank() } ?: userMessage
                memoryManager.searchMemoryTool(q, context.sessionId)
            }
            "SAVE_MEMORY" -> {
                val level = intent.memoryCandidateLevel ?: params?.optString("memoryLevel", "PREFERENCE") ?: "PREFERENCE"
                val content = intent.memoryCandidateContent ?: params?.optString("memoryContent", userMessage) ?: userMessage
                if (memoryManager.containsSensitivePersonalData(content)) {
                    return ToolExecutionResult(
                        executed = false,
                        actionTag = null,
                        summaryText = "برای امنیت اطلاعات شما، موارد حساس مانند رمز عبور، شماره کارت یا کد ملی در حافظه دستیار ذخیره نمی‌شوند."
                    )
                }
                val payload = JSONObject().apply {
                    put("level", level)
                    put("content", content)
                }.toString()
                ToolExecutionResult(
                    executed = false,
                    actionTag = null,
                    summaryText = "آیا مایل هستی این مورد را با رضایت شما در حافظه بلندمدت دستیار ذخیره کنم تا در برنامه‌ریزی‌های آینده لحاظ شود؟\n\n«$content»",
                    pendingConfirmationType = "SAVE_MEMORY",
                    pendingConfirmationPayload = payload
                )
            }
            else -> null
        }
    }

    private fun extractReminderArguments(
        params: JSONObject?,
        raw: String,
        requireExplicitTime: Boolean
    ): Map<String, Any?> {
        val norm = PersianTextUtils.toEnglishDigits(raw)
        var hour = params?.takeIf { it.has("hour") && !it.isNull("hour") }?.optInt("hour", -1)?.takeIf { it in 0..23 }
        var minute = params?.takeIf { it.has("minute") && !it.isNull("minute") }?.optInt("minute", 0)?.takeIf { it in 0..59 }
        val timeParam = params?.optString("time", "")?.trim().orEmpty()
        if (hour == null && timeParam.isNotBlank()) {
            val m = Regex("(\\d{1,2})(?::(\\d{1,2}))?").find(PersianTextUtils.toEnglishDigits(timeParam))
            if (m != null) {
                hour = m.groupValues[1].toIntOrNull()?.coerceIn(0, 23)
                minute = m.groupValues.getOrNull(2)?.toIntOrNull()?.coerceIn(0, 59) ?: 0
            }
        }
        if (hour == null) {
            val timeMatch = Regex("(?:ساعت|at)\\s*(\\d{1,2})(?:[:.](\\d{1,2}))?").find(norm)
                ?: Regex("(\\d{1,2}):(\\d{1,2})").find(norm)
            if (timeMatch != null) {
                var parsedH = timeMatch.groupValues[1].toIntOrNull()
                val parsedM = timeMatch.groupValues.getOrNull(2)?.toIntOrNull()?.coerceIn(0, 59) ?: 0
                if (parsedH != null) {
                    if ((norm.contains("عصر") || norm.contains("شب") || norm.lowercase().contains("pm")) && parsedH in 1..11) {
                        parsedH += 12
                    }
                    hour = parsedH.coerceIn(0, 23)
                    minute = parsedM
                }
            }
        }
        val daysOffset = when {
            params?.has("days_offset") == true -> params.optInt("days_offset", 0)
            params?.has("daysFromNow") == true -> params.optInt("daysFromNow", 0)
            norm.contains("پس‌فردا") || norm.contains("پس فردا") -> 2
            norm.contains("فردا") || norm.lowercase().contains("tomorrow") -> 1
            else -> 0
        }
        val isDaily = params?.optBoolean("is_daily", false) == true ||
            norm.contains("هر روز") || norm.contains("روزانه") || norm.lowercase().contains("daily")

        val titleFromParam = params?.optString("title", "")?.trim()?.takeIf { it.isNotBlank() }
        val cleanedTitle = titleFromParam ?: norm
            .replace(Regex("(?<![\\p{L}\\p{N}])برای\\s+(?=فردا|امروز|پس‌فردا|پس فردا|ساعت|at\\b|tomorrow|today)"), " ")
            .replace(Regex("(?:ساعت|at)\\s*\\d{1,2}(?:[:.]\\d{1,2})?"), " ")
            .replace(Regex("\\d{1,2}:\\d{1,2}"), " ")
            .replace(Regex("(?<![\\p{L}\\p{N}])(فردا|امروز|پس‌فردا|پس فردا|صبح|عصر|شب|هر روز|روزانه)(?![\\p{L}\\p{N}])"), " ")
            .replace(Regex("(?<![\\p{L}\\p{N}])(یادآور|یادآوری|یادم بنداز|بذار|بگذار|ثبت کن|تنظیم کن|برام|برای من|تغییر بده|ویرایش کن|لطفاً|لطفا|رو|را|کن|به)(?![\\p{L}\\p{N}])"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .takeIf { it.isNotBlank() }

        return mapOf(
            "title" to cleanedTitle,
            "hour" to hour,
            "minute" to (minute ?: 0),
            "days_offset" to daysOffset,
            "is_daily" to isDaily,
            "require_explicit_time" to requireExplicitTime
        )
    }

    private fun extractDeleteReminderArguments(params: JSONObject?, raw: String): Map<String, Any?> {
        val titleFromParam = params?.optString("title", "")?.trim()?.takeIf { it.isNotBlank() }
        val query = titleFromParam ?: raw
            .replace(Regex("(?<![\\p{L}\\p{N}])(یادآور|حذف کن|حذف|پاک کن|لطفاً|لطفا|رو|را|کن|برام|برای من)(?![\\p{L}\\p{N}])"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return mapOf("title" to query, "query" to query)
    }

    private fun extractAvailableMinutes(params: JSONObject?, raw: String): Int? {
        val fromParam = params?.takeIf { it.has("availableMinutes") && !it.isNull("availableMinutes") }
            ?.optInt("availableMinutes", -1)?.takeIf { it > 0 }
        if (fromParam != null) return fromParam
        val norm = PersianTextUtils.toEnglishDigits(raw)
        Regex("(\\d+)\\s*(ساعت|hour)").find(norm)?.let {
            return (it.groupValues[1].toIntOrNull() ?: return@let) * 60
        }
        Regex("(\\d+)\\s*(دقیقه|min)").find(norm)?.let {
            return it.groupValues[1].toIntOrNull()
        }
        return null
    }
}
