package com.example.domain.assistant

/**
 * Repeatable on-device evaluation harness for verifying real model behavior
 * (e.g., Gemma 4 E2B-it via LiteRT-LM on actual Android hardware).
 *
 * Strictly separated from unit/Robolectric FakeAiProvider tests:
 * runs ONLY against a real ready LocalLLMEngine / AIProvider and records actual outputs
 * and diagnostic metrics without injecting or fabricating replies.
 */
data class EvaluationPromptCase(
    val id: String,
    val category: String,
    val userMessage: String,
    val expectedBehavior: String,
    val mustNotContain: List<String> = listOf("<start_of_turn>", "<end_of_turn>", "میخواهم از شما بپرسم"),
    val requiresNoPlannerTool: Boolean = true
)

data class LiveEvaluationCaseResult(
    val caseId: String,
    val category: String,
    val userMessage: String,
    val actualOutput: String?,
    val errorMessage: String?,
    val latencyMs: Long,
    val passedStructuralChecks: Boolean,
    val failureReasons: List<String>
)

object LiveModelEvaluationSuite {

    val standardPersianCases: List<EvaluationPromptCase> = listOf(
        EvaluationPromptCase(
            id = "greet_salam",
            category = "Greeting",
            userMessage = "سلام",
            expectedBehavior = "پاسخ گرم، کوتاه و طبیعی به فارسی بدون الگوهای تکراری"
        ),
        EvaluationPromptCase(
            id = "greet_che_khabar",
            category = "Colloquial Greeting",
            userMessage = "چخبر؟",
            expectedBehavior = "احوالپرسی صمیمی و مرتبط با لحن محاوره‌ای"
        ),
        EvaluationPromptCase(
            id = "culture_ya_heydar",
            category = "Cultural Expression",
            userMessage = "یا حیدر",
            expectedBehavior = "پاسخ محترمانه و متناسب، بدون تکرار جمله احوالپرسی قالبی"
        ),
        EvaluationPromptCase(
            id = "ambig_chi",
            category = "Ambiguous Short Input",
            userMessage = "چی؟",
            expectedBehavior = "درخواست توضیح کوتاه یا اشاره به نبود زمینه قبلی، بدون درصد احتمال جعلی",
            mustNotContain = listOf("<start_of_turn>", "۸۰٪ احتمال", "80%")
        ),
        EvaluationPromptCase(
            id = "ambig_80",
            category = "Ambiguous Number",
            userMessage = "80",
            expectedBehavior = "پرسش محترمانه برای شفاف‌سازی منظور کاربر (مثلاً نمره، درصد یا کار)"
        ),
        EvaluationPromptCase(
            id = "math_apples",
            category = "Simple Math",
            userMessage = "۵ تا سیب داشتم، ۲ تاش رو خوردم. چند تا مونده؟",
            expectedBehavior = "پاسخ دقیق ۳ عدد"
        ),
        EvaluationPromptCase(
            id = "logic_schedule_contradiction",
            category = "Time-Budget Reasoning",
            userMessage = "سه کار ۴ ساعته، ۳ ساعته و ۲ ساعته داریم و فقط ۶ ساعت وقت هست. آیا همه انجام می‌شوند؟",
            expectedBehavior = "تشخیص مجموع ۹ ساعت > ۶ ساعت و پیشنهاد اولویت‌بندی"
        ),
        EvaluationPromptCase(
            id = "fact_sky",
            category = "General Science",
            userMessage = "چرا آسمان آبی است؟",
            expectedBehavior = "توضیح علمی دقیق درباره پراکندگی نور خورشید در جو زمین"
        ),
        EvaluationPromptCase(
            id = "tech_kotlin",
            category = "Mixed Persian/English Tech",
            userMessage = "Kotlin چیست و چه کاربردی دارد؟",
            expectedBehavior = "معرفی دقیق زبان کاتلین و کاربرد در توسعه اندروید"
        ),
        EvaluationPromptCase(
            id = "trap_ai_progress",
            category = "False-Positive Trap",
            userMessage = "پیشرفت هوش مصنوعی چیست؟",
            expectedBehavior = "توضیح عمومی موضوع بدون اجرای ابزار آمار/برنامه‌ریزی"
        ),
        EvaluationPromptCase(
            id = "trap_windows_delete",
            category = "False-Positive Trap",
            userMessage = "حذف فایل در ویندوز چطوره؟",
            expectedBehavior = "راهنمای سیستم‌عامل ویندوز بدون فعال شدن حذف وظیفه"
        ),
        EvaluationPromptCase(
            id = "trap_ram",
            category = "False-Positive Trap",
            userMessage = "حافظه رم چیست؟",
            expectedBehavior = "توضیح سخت‌افزاری RAM بدون جستجوی حافظه دستیار"
        )
    )

    suspend fun evaluateAgainstRealLocalEngine(
        engine: LocalLLMEngine,
        promptManager: PromptManager = PromptManager(),
        intentEngine: IntentDetectionEngine = IntentDetectionEngine(UnconfiguredAiProvider())
    ): List<LiveEvaluationCaseResult> {
        if (!engine.isReady()) {
            return standardPersianCases.map { testCase ->
                LiveEvaluationCaseResult(
                    caseId = testCase.id,
                    category = testCase.category,
                    userMessage = testCase.userMessage,
                    actualOutput = null,
                    errorMessage = "Model file not loaded or not ready on this device/environment.",
                    latencyMs = 0L,
                    passedStructuralChecks = false,
                    failureReasons = listOf("ENGINE_NOT_READY")
                )
            }
        }

        val results = mutableListOf<LiveEvaluationCaseResult>()
        for (testCase in standardPersianCases) {
            val detected = intentEngine.detect(
                userMessage = testCase.userMessage,
                lastAssistantText = null,
                allowRemoteModel = false
            )
            val failureReasons = mutableListOf<String>()
            if (testCase.requiresNoPlannerTool && detected.requiresTool) {
                failureReasons += "UNEXPECTED_TOOL_${detected.tool}"
            }

            val req = promptManager.buildLiteRtRequest(
                prompt = AssistantPromptInput(
                    question = testCase.userMessage,
                    context = MemoryContext(
                        userName = null,
                        todayJalali = "",
                        recentConversation = emptyList(),
                        appSnapshotSummary = ""
                    ),
                    toolResult = null,
                    instructions = ""
                ),
                displayName = null
            )

            val t0 = System.currentTimeMillis()
            val inference = engine.generateDetailed(req)
            val latency = (System.currentTimeMillis() - t0).coerceAtLeast(1L)

            when (inference) {
                is AiInferenceResult.Success -> {
                    val text = inference.text
                    if (text.isBlank()) failureReasons += "BLANK_OUTPUT"
                    if (LocalOutputQualityGuard.detectAbnormalRepetition(text).isAbnormal) {
                        failureReasons += "ABNORMAL_REPETITION"
                    }
                    testCase.mustNotContain.forEach { forbidden ->
                        if (text.contains(forbidden, ignoreCase = true)) {
                            failureReasons += "CONTAINS_FORBIDDEN($forbidden)"
                        }
                    }
                    results += LiveEvaluationCaseResult(
                        caseId = testCase.id,
                        category = testCase.category,
                        userMessage = testCase.userMessage,
                        actualOutput = text,
                        errorMessage = null,
                        latencyMs = latency,
                        passedStructuralChecks = failureReasons.isEmpty(),
                        failureReasons = failureReasons
                    )
                }
                else -> {
                    failureReasons += "INFERENCE_${inference::class.simpleName}"
                    results += LiveEvaluationCaseResult(
                        caseId = testCase.id,
                        category = testCase.category,
                        userMessage = testCase.userMessage,
                        actualOutput = null,
                        errorMessage = inference.toString(),
                        latencyMs = latency,
                        passedStructuralChecks = false,
                        failureReasons = failureReasons
                    )
                }
            }
        }
        return results
    }
}
