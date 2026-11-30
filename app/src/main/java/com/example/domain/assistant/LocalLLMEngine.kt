package com.example.domain.assistant

import android.content.Context
import android.util.Log
import com.example.BuildConfig
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.ModelInfo
import com.google.ai.edge.litertlm.NoRepeatNgramConfig
import com.google.ai.edge.litertlm.RepetitionPenaltyConfig
import com.google.ai.edge.litertlm.SamplerConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicReference

enum class ModelStatus {
    NOT_INSTALLED,
    LOADING,
    READY,
    ERROR
}

enum class EngineBackendMode {
    CPU_SAFE,
    GPU_WITH_CPU_FALLBACK
}

enum class GenerationStopReason {
    COMPLETED,
    MAX_TOKENS,
    REPETITION_GUARD,
    CANCELLED,
    EMPTY_OUTPUT,
    ERROR
}

data class ModelLoadResult(
    val status: ModelStatus,
    val message: String,
    val backendUsed: String = ""
)

data class ModelInspectionSnapshot(
    val maxContextTokens: Int,
    val defaultTemperature: Float?,
    val defaultTopK: Int?,
    val defaultTopP: Float?,
    val supportsFunctionCalling: Boolean,
    val supportsThinking: Boolean
)

data class GenerationSettings(
    val temperature: Double = LocalLLMEngine.DEFAULT_TEMPERATURE,
    val topK: Int = LocalLLMEngine.DEFAULT_TOP_K,
    val topP: Double = LocalLLMEngine.DEFAULT_TOP_P,
    val repetitionPenalty: Float = LocalLLMEngine.DEFAULT_REPETITION_PENALTY,
    val presencePenalty: Float = LocalLLMEngine.DEFAULT_PRESENCE_PENALTY,
    val frequencyPenalty: Float = LocalLLMEngine.DEFAULT_FREQUENCY_PENALTY,
    val repetitionWindowSize: Int = LocalLLMEngine.DEFAULT_REPETITION_WINDOW,
    val noRepeatNgramSize: Int = LocalLLMEngine.DEFAULT_NO_REPEAT_NGRAM,
    val noRepeatWindowSize: Int = LocalLLMEngine.DEFAULT_REPETITION_WINDOW,
    val maxOutputTokens: Int = LocalLLMEngine.DEFAULT_MAX_OUTPUT_TOKENS,
    val seed: Int? = null
)

data class GenerationDiagnosticSnapshot(
    val timestampMs: Long,
    val inputPreviewSafe: String,
    val inputLengthChars: Int,
    val sessionMode: String,
    val backendUsed: String,
    val modelMaxContextTokens: Int?,
    val temperature: Double,
    val topK: Int,
    val topP: Double,
    val maxOutputTokens: Int,
    val repetitionPenalty: Float,
    val noRepeatNgramSize: Int,
    val promptTokenCount: Int,
    val outputTokenCount: Int,
    val outputCharCount: Int,
    val stopReason: GenerationStopReason,
    val latencyMs: Long,
    val abnormalRepetitionDetected: Boolean,
    val runtimeError: String? = null
) {
    fun toCompactReport(): String {
        return buildString {
            append("session=").append(sessionMode)
            append(" | backend=").append(backendUsed)
            append(" | temp=").append(temperature)
            append(", topK=").append(topK)
            append(", topP=").append(topP)
            append(", repPen=").append(repetitionPenalty)
            append(", ngram=").append(noRepeatNgramSize)
            append(", maxOut=").append(maxOutputTokens)
            append(" | inChars=").append(inputLengthChars)
            append(", promptTok=").append(promptTokenCount)
            append(", outTok=").append(outputTokenCount)
            append(" | stop=").append(stopReason.name)
            append(" | latency=").append(latencyMs).append("ms")
            if (abnormalRepetitionDetected) append(" | ABNORMAL_REPETITION")
            if (!runtimeError.isNullOrBlank()) append(" | err=").append(runtimeError)
        }
    }
}

data class RepetitionAnalysis(
    val isAbnormal: Boolean,
    val reason: String? = null,
    val loopStartCharIndex: Int = -1
)

/**
 * Pure Kotlin output sanitization, role-history normalization, and genuine repetition-loop
 * detection for on-device Gemma 3 1B IT outputs (never invents fake text).
 */
object LocalOutputQualityGuard {
    private val CONTROL_MARKER_REGEX = Regex(
        """(<start_of_turn>\s*(user|model|system)?|<end_of_turn>|<bos>|<eos>|<\|endoftext\|>|<\|im_end\|>)""",
        RegexOption.IGNORE_CASE
    )
    private val CHAR_LOOP_REGEX = Regex("""(.{14,}?)\1{2,}""")

    fun sanitizeModelOutput(raw: String): String {
        if (raw.isBlank()) return ""
        return raw
            .replace(CONTROL_MARKER_REGEX, "")
            .replace(Regex("^\\s*(دستیار|Assistant)\\s*:\\s*"), "")
            .trim()
    }

    fun sanitizeStreamChunk(rawChunk: String, isStartOfStream: Boolean): String {
        if (rawChunk.isEmpty()) return ""
        var cleaned = rawChunk.replace(CONTROL_MARKER_REGEX, "")
        if (isStartOfStream) {
            cleaned = cleaned
                .trimStart()
                .replace(Regex("^(دستیار|Assistant)\\s*:\\s*"), "")
        }
        return cleaned
    }

    fun normalizeAlternatingTurns(turns: List<LiteRtTurn>): List<LiteRtTurn> {
        val cleaned = turns.mapNotNull { t ->
            val cleanText = sanitizeModelOutput(t.text)
            if (cleanText.isBlank()) null else t.copy(text = cleanText)
        }.toMutableList()
        while (cleaned.isNotEmpty() && !cleaned.first().isFromUser) {
            cleaned.removeAt(0)
        }
        while (cleaned.isNotEmpty() && cleaned.last().isFromUser) {
            cleaned.removeAt(cleaned.lastIndex)
        }
        val merged = mutableListOf<LiteRtTurn>()
        for (turn in cleaned) {
            val prev = merged.lastOrNull()
            if (prev != null && prev.isFromUser == turn.isFromUser) {
                if (prev.text != turn.text) {
                    merged[merged.lastIndex] = prev.copy(text = "${prev.text}\n${turn.text}")
                }
            } else {
                merged.add(turn)
            }
        }
        return merged
    }

    fun detectAbnormalRepetition(text: String): RepetitionAnalysis {
        val clean = text.trim()
        if (clean.length < 36) return RepetitionAnalysis(isAbnormal = false)

        CHAR_LOOP_REGEX.find(clean)?.let { match ->
            return RepetitionAnalysis(
                isAbnormal = true,
                reason = "consecutive_char_span_loop",
                loopStartCharIndex = match.range.first
            )
        }

        val wordMatches = Regex("""\S+""").findAll(clean).toList()
        val words = wordMatches.map { it.value.lowercase().trim('،', '.', '!', '؟', '?', ':', '؛', '«', '»') }
        if (words.size < 12) return RepetitionAnalysis(isAbnormal = false)

        // Check consecutive n-gram repetitions (3..7 word phrases repeated >= 3 times in a row)
        for (n in 3..7) {
            if (words.size < n * 3) continue
            for (start in 0..(words.size - n * 3)) {
                val pattern = words.subList(start, start + n)
                var repeats = 1
                var cursor = start + n
                while (cursor + n <= words.size && words.subList(cursor, cursor + n) == pattern) {
                    repeats++
                    cursor += n
                }
                if (repeats >= 3) {
                    val loopWordIdx = start + n
                    val charIdx = wordMatches.getOrNull(loopWordIdx)?.range?.first ?: -1
                    return RepetitionAnalysis(
                        isAbnormal = true,
                        reason = "consecutive_${n}gram_loop(x$repeats)",
                        loopStartCharIndex = charIdx
                    )
                }
            }
        }

        // Check global lexical collapse across long sequences with dominant repeated 2/3-grams
        if (words.size >= 24) {
            val uniqueRatio = words.distinct().size.toDouble() / words.size.toDouble()
            val bigrams = mutableMapOf<String, Int>()
            for (i in 0 until words.size - 1) {
                val bg = "${words[i]} ${words[i + 1]}"
                bigrams[bg] = (bigrams[bg] ?: 0) + 1
            }
            val topBigramCount = bigrams.values.maxOrNull() ?: 0
            if (uniqueRatio < 0.40 && topBigramCount >= 5) {
                val topBg = bigrams.maxByOrNull { it.value }?.key
                val firstLoopIdx = if (topBg != null) {
                    val firstWord = topBg.substringBefore(' ')
                    val secondOccurrence = wordMatches.drop(4).firstOrNull {
                        it.value.lowercase().contains(firstWord)
                    }
                    secondOccurrence?.range?.first ?: -1
                } else -1
                return RepetitionAnalysis(
                    isAbnormal = true,
                    reason = "lexical_collapse(uniqueRatio=${"%.2f".format(uniqueRatio)},top2gram=$topBigramCount)",
                    loopStartCharIndex = firstLoopIdx
                )
            }
        }

        return RepetitionAnalysis(isAbnormal = false)
    }

    fun extractCoherentPrefixOrNull(text: String, loopStartCharIndex: Int): String? {
        if (loopStartCharIndex <= 0 || loopStartCharIndex > text.length) return null
        val rawPrefix = text.substring(0, loopStartCharIndex).trim()
        val sentenceBoundary = maxOf(
            rawPrefix.lastIndexOf('.'),
            rawPrefix.lastIndexOf('؟'),
            rawPrefix.lastIndexOf('!'),
            rawPrefix.lastIndexOf('\n')
        )
        val candidate = if (sentenceBoundary >= 18) {
            rawPrefix.substring(0, sentenceBoundary + 1).trim()
        } else {
            rawPrefix
        }
        val words = candidate.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.size < 5 || candidate.length < 20) return null
        if (detectAbnormalRepetition(candidate).isAbnormal) return null
        return candidate
    }
}

class LocalLLMEngine(
    private val context: Context,
    private val minValidSizeBytes: Long = DEFAULT_MIN_VALID_MODEL_BYTES
) {

    companion object {
        private const val TAG = "LocalLLMEngine"
        const val MODEL_ASSET_NAME = "model.litertlm"
        const val MODEL_FILE_NAME = "model.litertlm"
        const val DEFAULT_MAX_NUM_TOKENS = 2048
        const val DEFAULT_MIN_VALID_MODEL_BYTES = 1024L
        const val DEFAULT_CPU_THREADS = 4

        const val DEFAULT_TEMPERATURE = 0.65
        const val DEFAULT_TOP_K = 40
        const val DEFAULT_TOP_P = 0.90
        const val DEFAULT_REPETITION_PENALTY = 1.12f
        const val DEFAULT_PRESENCE_PENALTY = 0.15f
        const val DEFAULT_FREQUENCY_PENALTY = 0.10f
        const val DEFAULT_REPETITION_WINDOW = 64
        const val DEFAULT_NO_REPEAT_NGRAM = 4
        const val DEFAULT_MAX_OUTPUT_TOKENS = 320

        const val DEFAULT_SYSTEM_PROMPT =
            "تو «همراه تک1» (TAK1 AI)، دستیار هوشمند فارسی‌زبان و کاملاً آفلاین هستی. " +
                "به فارسی کاملاً طبیعی، روان، دقیق و غیرتکراری پاسخ بده (یا انگلیسی اگر پیام کاربر انگلیسی بود). " +
                "مستقیم جواب بده، از عبارت‌های کلیشه‌ای و تکرار جملات بپرهیز، برای کارهای پیچیده مرحله‌به‌مرحله بنویس و اگر اطلاعات کافی نبود یک سؤال کوتاه بپرس."
    }

    private val engineMutex = Mutex()
    private val generationMutex = Mutex()
    private val activeConversationRef = AtomicReference<Conversation?>(null)

    @Volatile
    private var engine: Engine? = null

    @Volatile
    var modelInspection: ModelInspectionSnapshot? = null
        private set

    private val _statusState = MutableStateFlow(ModelStatus.NOT_INSTALLED)
    val statusState: StateFlow<ModelStatus> = _statusState.asStateFlow()

    private val _lastDiagnostic = MutableStateFlow<GenerationDiagnosticSnapshot?>(null)
    val lastDiagnostic: StateFlow<GenerationDiagnosticSnapshot?> = _lastDiagnostic.asStateFlow()

    @Volatile
    private var lastError: String? = null

    @Volatile
    private var activeBackend: String = "CPU"

    val status: ModelStatus get() = _statusState.value
    val errorMessage: String? get() = lastError
    val activeBackendLabel: String get() = activeBackend

    internal val modelFile: File
        get() = File(context.filesDir, MODEL_FILE_NAME)

    fun isReady(): Boolean = _statusState.value == ModelStatus.READY && engine != null

    fun hasValidLocalModelFile(): Boolean {
        val target = modelFile
        return target.exists() && target.isFile && target.length() >= minValidSizeBytes
    }

    suspend fun initializeModel(
        backendMode: EngineBackendMode = EngineBackendMode.CPU_SAFE
    ): ModelLoadResult = withContext(Dispatchers.IO) {
        engineMutex.withLock {
            if (_statusState.value == ModelStatus.READY && engine != null) {
                return@withLock ModelLoadResult(
                    status = ModelStatus.READY,
                    message = "موتور آفلاین LiteRT-LM از قبل بارگذاری شده و آماده است ($activeBackend).",
                    backendUsed = activeBackend
                )
            }

            val targetFile = modelFile
            if (!targetFile.exists() || targetFile.length() == 0L) {
                _statusState.value = ModelStatus.NOT_INSTALLED
                lastError = "فایل مدل آفلاین ($MODEL_FILE_NAME) هنوز در حافظه خصوصی برنامه دانلود نشده است."
                return@withLock ModelLoadResult(ModelStatus.NOT_INSTALLED, lastError!!)
            }

            if (targetFile.length() < minValidSizeBytes) {
                _statusState.value = ModelStatus.ERROR
                lastError = "فایل مدل آفلاین ناقص یا خراب است (${targetFile.length()} بایت). لطفاً مدل را دوباره دانلود کنید."
                return@withLock ModelLoadResult(ModelStatus.ERROR, lastError!!)
            }

            _statusState.value = ModelStatus.LOADING
            lastError = null

            val inspected = inspectModelMetadata(targetFile.absolutePath)
            modelInspection = inspected
            val maxContext = inspected?.maxContextTokens?.takeIf { it in 512..DEFAULT_MAX_NUM_TOKENS }
                ?: DEFAULT_MAX_NUM_TOKENS

            val backendsToTry = when (backendMode) {
                EngineBackendMode.CPU_SAFE -> listOf("CPU ($DEFAULT_CPU_THREADS threads)" to Backend.CPU(threadCount = DEFAULT_CPU_THREADS))
                EngineBackendMode.GPU_WITH_CPU_FALLBACK -> listOf(
                    "GPU" to Backend.GPU(),
                    "CPU ($DEFAULT_CPU_THREADS threads)" to Backend.CPU(threadCount = DEFAULT_CPU_THREADS)
                )
            }

            var lastFailure: Throwable? = null
            for ((label, backend) in backendsToTry) {
                var candidateEngine: Engine? = null
                try {
                    val cacheDirPath = context.cacheDir?.absolutePath
                    val config = EngineConfig(
                        modelPath = targetFile.absolutePath,
                        backend = backend,
                        maxNumTokens = maxContext,
                        cacheDir = cacheDirPath
                    )
                    candidateEngine = Engine(config)
                    candidateEngine.initialize()
                    engine = candidateEngine
                    activeBackend = label
                    _statusState.value = ModelStatus.READY
                    lastError = null
                    logDebug("Engine initialized: backend=$label, maxContext=$maxContext, inspected=$inspected")
                    return@withLock ModelLoadResult(
                        status = ModelStatus.READY,
                        message = "مدل آفلاین Gemma 3 1B IT با موفقیت روی $label آماده اجرا شد.",
                        backendUsed = label
                    )
                } catch (e: CancellationException) {
                    runCatching { candidateEngine?.close() }
                    throw e
                } catch (oom: OutOfMemoryError) {
                    runCatching { candidateEngine?.close() }
                    engine = null
                    _statusState.value = ModelStatus.ERROR
                    lastError = "کمبود حافظه RAM هنگام بارگذاری مدل LiteRT-LM. لطفاً برنامه‌های پس‌زمینه را ببندید و دوباره تلاش کنید."
                    return@withLock ModelLoadResult(ModelStatus.ERROR, lastError!!)
                } catch (t: Throwable) {
                    runCatching { candidateEngine?.close() }
                    lastFailure = t
                }
            }

            engine = null
            _statusState.value = ModelStatus.ERROR
            val reason = SecretRedactor.redact(lastFailure?.localizedMessage ?: lastFailure?.javaClass?.simpleName)
            lastError = "خطا در راه‌اندازی موتور LiteRT-LM: $reason"
            ModelLoadResult(ModelStatus.ERROR, lastError!!)
        }
    }

    private fun inspectModelMetadata(modelPath: String): ModelInspectionSnapshot? {
        return runCatching {
            ModelInfo.from(modelPath).use { info ->
                val llm = info as? ModelInfo.Llm
                val sampler = runCatching { llm?.defaultSamplerParams() }.getOrNull()
                ModelInspectionSnapshot(
                    maxContextTokens = runCatching { info.maxContextTokens() }.getOrDefault(DEFAULT_MAX_NUM_TOKENS),
                    defaultTemperature = sampler?.temperature,
                    defaultTopK = sampler?.topK,
                    defaultTopP = sampler?.topP,
                    supportsFunctionCalling = runCatching { llm?.supportsFunctionCalling() ?: false }.getOrDefault(false),
                    supportsThinking = runCatching { llm?.supportsThinking() ?: false }.getOrDefault(false)
                )
            }
        }.getOrNull()
    }

    fun cancelActiveGeneration() {
        runCatching {
            activeConversationRef.get()?.cancelProcess()
        }
    }

    suspend fun generate(
        prompt: String,
        systemPrompt: String = DEFAULT_SYSTEM_PROMPT
    ): String {
        return when (val result = generateDetailed(prompt, systemPrompt)) {
            is AiInferenceResult.Success -> result.text
            is AiInferenceResult.NotConfigured ->
                "موتور هوش مصنوعی محلی LiteRT-LM آماده نیست. وضعیت فعلی: ${_statusState.value} (${lastError ?: "مدل نصب نشده است"})"
            is AiInferenceResult.EmptyResponse ->
                "مدل آفلاین پاسخ معتبری تولید نکرد. لطفاً دوباره امتحان کنید."
            is AiInferenceResult.Timeout ->
                "زمان پردازش مدل آفلاین به پایان رسید."
            is AiInferenceResult.HttpError ->
                result.errorMessage ?: "خطای غیرمنتظره موتور محلی"
            is AiInferenceResult.Failure ->
                result.message?.takeIf { it.isNotBlank() }?.let { "خطای استنتاج آفلاین: $it" }
                    ?: "خطای استنتاج در موتور محلی LiteRT-LM"
        }
    }

    suspend fun generateDetailed(
        prompt: String,
        systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
        temperature: Double = DEFAULT_TEMPERATURE,
        topK: Int = DEFAULT_TOP_K,
        topP: Double = DEFAULT_TOP_P,
        settings: GenerationSettings = GenerationSettings(
            temperature = temperature,
            topK = topK,
            topP = topP
        )
    ): AiInferenceResult {
        val request = LiteRtPromptRequest(
            systemInstruction = systemPrompt,
            historyTurns = emptyList(),
            currentUserMessage = prompt.trim(),
            sessionType = "single-turn",
            estimatedTotalChars = systemPrompt.length + prompt.trim().length
        )
        return generateDetailed(request, settings)
    }

    @OptIn(ExperimentalApi::class)
    suspend fun generateDetailed(
        request: LiteRtPromptRequest,
        settings: GenerationSettings = GenerationSettings()
    ): AiInferenceResult = withContext(Dispatchers.IO) {
        val currentEngine = engine
        if (_statusState.value != ModelStatus.READY || currentEngine == null) {
            return@withContext AiInferenceResult.NotConfigured
        }

        generationMutex.withLock {
            val activeEngine = engine
            if (_statusState.value != ModelStatus.READY || activeEngine == null) {
                return@withLock AiInferenceResult.NotConfigured
            }
            val startMs = System.currentTimeMillis()
            var conversation: Conversation? = null
            var promptTokenCount = 0
            var outputTokenCount = 0
            var chunkCounter = 0
            var abnormalRepetition = false
            var stopReason = GenerationStopReason.COMPLETED
            var runtimeError: String? = null
            var outputTextForDiag = ""

            try {
                val normalizedHistory = LocalOutputQualityGuard.normalizeAlternatingTurns(request.historyTurns)
                val (budgetedConv, measuredPromptTokens) = createBudgetedConversation(
                    activeEngine = activeEngine,
                    systemInstruction = request.systemInstruction,
                    historyTurns = normalizedHistory,
                    currentUserMessage = request.currentUserMessage,
                    settings = settings
                )
                conversation = budgetedConv
                activeConversationRef.set(conversation)
                promptTokenCount = measuredPromptTokens

                val builder = StringBuilder()
                val repConfig = buildRepetitionPenaltyConfig(settings)
                val ngramConfig = buildNoRepeatNgramConfig(settings)
                var abortedForLoop = false

                conversation.sendMessageAsync(
                    message = Message.user(request.currentUserMessage),
                    extraContext = emptyMap(),
                    repetitionPenaltyConfig = repConfig,
                    noRepeatNgramConfig = ngramConfig,
                    maxOutputToken = settings.maxOutputTokens
                ).collect { msg ->
                    if (abortedForLoop) return@collect
                    val chunk = extractTextFromMessage(msg)
                    if (chunk.isNotEmpty()) {
                        chunkCounter++
                        builder.append(chunk)
                        if (chunkCounter >= 8 && chunkCounter % 3 == 0) {
                            val currentSanitized = LocalOutputQualityGuard.sanitizeModelOutput(builder.toString())
                            val check = LocalOutputQualityGuard.detectAbnormalRepetition(currentSanitized)
                            if (check.isAbnormal) {
                                abnormalRepetition = true
                                abortedForLoop = true
                                stopReason = GenerationStopReason.REPETITION_GUARD
                                runCatching { conversation.cancelProcess() }
                            }
                        }
                    }
                }

                val benchmark = runCatching { conversation.getBenchmarkInfo() }.getOrNull()
                outputTokenCount = benchmark?.lastDecodeTokenCount?.takeIf { it > 0 } ?: chunkCounter

                var finalText = LocalOutputQualityGuard.sanitizeModelOutput(builder.toString())
                val finalCheck = LocalOutputQualityGuard.detectAbnormalRepetition(finalText)
                if (finalCheck.isAbnormal) {
                    abnormalRepetition = true
                    stopReason = GenerationStopReason.REPETITION_GUARD
                    val coherentPrefix = LocalOutputQualityGuard.extractCoherentPrefixOrNull(
                        finalText,
                        finalCheck.loopStartCharIndex
                    )
                    if (coherentPrefix != null) {
                        finalText = coherentPrefix
                    } else {
                        outputTextForDiag = finalText
                        runtimeError = "تکرار غیرعادی در خروجی مدل (${finalCheck.reason}) شناسایی شد."
                        return@withLock AiInferenceResult.Failure(
                            IllegalStateException("Abnormal repetition detected: ${finalCheck.reason}"),
                            "مدل محلی دچار تکرار غیرعادی خروجی شد. لطفاً پرسش را کوتاه‌تر یا دقیق‌تر بپرسید."
                        )
                    }
                } else if (outputTokenCount >= settings.maxOutputTokens) {
                    stopReason = GenerationStopReason.MAX_TOKENS
                }

                outputTextForDiag = finalText
                if (finalText.isBlank()) {
                    stopReason = GenerationStopReason.EMPTY_OUTPUT
                    AiInferenceResult.EmptyResponse
                } else {
                    AiInferenceResult.Success(finalText)
                }
            } catch (e: CancellationException) {
                stopReason = GenerationStopReason.CANCELLED
                runCatching { conversation?.cancelProcess() }
                throw e
            } catch (oom: OutOfMemoryError) {
                stopReason = GenerationStopReason.ERROR
                runtimeError = "OutOfMemoryError"
                runCatching { conversation?.cancelProcess() }
                AiInferenceResult.Failure(oom, "کمبود حافظه RAM هنگام پاسخ‌گویی مدل آفلاین.")
            } catch (t: Throwable) {
                stopReason = GenerationStopReason.ERROR
                runtimeError = SecretRedactor.redact(t.localizedMessage ?: t.javaClass.simpleName)
                AiInferenceResult.Failure(t, runtimeError)
            } finally {
                val latencyMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                recordDiagnostic(
                    request = request,
                    settings = settings,
                    promptTokenCount = promptTokenCount,
                    outputTokenCount = outputTokenCount,
                    outputCharCount = outputTextForDiag.length,
                    stopReason = stopReason,
                    latencyMs = latencyMs,
                    abnormalRepetition = abnormalRepetition,
                    runtimeError = runtimeError
                )
                activeConversationRef.compareAndSet(conversation, null)
                runCatching { conversation?.close() }
            }
        }
    }

    fun generateStream(
        prompt: String,
        systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
        temperature: Double = DEFAULT_TEMPERATURE,
        topK: Int = DEFAULT_TOP_K,
        topP: Double = DEFAULT_TOP_P,
        settings: GenerationSettings = GenerationSettings(
            temperature = temperature,
            topK = topK,
            topP = topP
        )
    ): Flow<String> {
        val request = LiteRtPromptRequest(
            systemInstruction = systemPrompt,
            historyTurns = emptyList(),
            currentUserMessage = prompt.trim(),
            sessionType = "single-turn",
            estimatedTotalChars = systemPrompt.length + prompt.trim().length
        )
        return generateStream(request, settings)
    }

    @OptIn(ExperimentalApi::class)
    fun generateStream(
        request: LiteRtPromptRequest,
        settings: GenerationSettings = GenerationSettings()
    ): Flow<String> = flow {
        val currentEngine = engine
        if (_statusState.value != ModelStatus.READY || currentEngine == null) {
            return@flow
        }

        generationMutex.withLock {
            val activeEngine = engine
            if (_statusState.value != ModelStatus.READY || activeEngine == null) {
                return@withLock
            }
            val startMs = System.currentTimeMillis()
            var conversation: Conversation? = null
            var promptTokenCount = 0
            var outputTokenCount = 0
            var chunkCounter = 0
            var abnormalRepetition = false
            var stopReason = GenerationStopReason.COMPLETED
            var runtimeError: String? = null
            val totalAcc = StringBuilder()

            try {
                val normalizedHistory = LocalOutputQualityGuard.normalizeAlternatingTurns(request.historyTurns)
                val (budgetedConv, measuredPromptTokens) = createBudgetedConversation(
                    activeEngine = activeEngine,
                    systemInstruction = request.systemInstruction,
                    historyTurns = normalizedHistory,
                    currentUserMessage = request.currentUserMessage,
                    settings = settings
                )
                conversation = budgetedConv
                activeConversationRef.set(conversation)
                promptTokenCount = measuredPromptTokens

                val repConfig = buildRepetitionPenaltyConfig(settings)
                val ngramConfig = buildNoRepeatNgramConfig(settings)
                var abortedForLoop = false
                var emittedAnyContent = false

                conversation.sendMessageAsync(
                    message = Message.user(request.currentUserMessage),
                    extraContext = emptyMap(),
                    repetitionPenaltyConfig = repConfig,
                    noRepeatNgramConfig = ngramConfig,
                    maxOutputToken = settings.maxOutputTokens
                ).collect { msg ->
                    if (abortedForLoop) return@collect
                    val rawChunk = extractTextFromMessage(msg)
                    if (rawChunk.isNotEmpty()) {
                        chunkCounter++
                        val chunkToAppend = LocalOutputQualityGuard.sanitizeStreamChunk(
                            rawChunk = rawChunk,
                            isStartOfStream = !emittedAnyContent
                        )
                        if (chunkToAppend.isNotEmpty() && (emittedAnyContent || chunkToAppend.isNotBlank())) {
                            emittedAnyContent = true
                            totalAcc.append(chunkToAppend)
                            emit(chunkToAppend)
                        }
                        if (chunkCounter >= 8 && chunkCounter % 3 == 0) {
                            val check = LocalOutputQualityGuard.detectAbnormalRepetition(totalAcc.toString())
                            if (check.isAbnormal) {
                                abnormalRepetition = true
                                abortedForLoop = true
                                stopReason = GenerationStopReason.REPETITION_GUARD
                                runCatching { conversation.cancelProcess() }
                            }
                        }
                    }
                }

                val benchmark = runCatching { conversation.getBenchmarkInfo() }.getOrNull()
                outputTokenCount = benchmark?.lastDecodeTokenCount?.takeIf { it > 0 } ?: chunkCounter
                if (!abnormalRepetition && outputTokenCount >= settings.maxOutputTokens) {
                    stopReason = GenerationStopReason.MAX_TOKENS
                } else if (!abnormalRepetition && totalAcc.isBlank()) {
                    stopReason = GenerationStopReason.EMPTY_OUTPUT
                }
            } catch (e: CancellationException) {
                stopReason = GenerationStopReason.CANCELLED
                runCatching { conversation?.cancelProcess() }
                throw e
            } catch (t: Throwable) {
                stopReason = GenerationStopReason.ERROR
                runtimeError = SecretRedactor.redact(t.localizedMessage ?: t.javaClass.simpleName)
                throw t
            } finally {
                val latencyMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                recordDiagnostic(
                    request = request,
                    settings = settings,
                    promptTokenCount = promptTokenCount,
                    outputTokenCount = outputTokenCount,
                    outputCharCount = totalAcc.length,
                    stopReason = stopReason,
                    latencyMs = latencyMs,
                    abnormalRepetition = abnormalRepetition,
                    runtimeError = runtimeError
                )
                activeConversationRef.compareAndSet(conversation, null)
                runCatching { conversation?.close() }
            }
        }
    }.flowOn(Dispatchers.IO)

    private fun createBudgetedConversation(
        activeEngine: Engine,
        systemInstruction: String,
        historyTurns: List<LiteRtTurn>,
        currentUserMessage: String,
        settings: GenerationSettings
    ): Pair<Conversation, Int> {
        val maxContext = modelInspection?.maxContextTokens?.takeIf { it in 512..DEFAULT_MAX_NUM_TOKENS }
            ?: DEFAULT_MAX_NUM_TOKENS
        val promptTokenBudget = (maxContext - settings.maxOutputTokens - 64).coerceAtLeast(256)
        val remainingHistory = historyTurns.toMutableList()
        var conv = createConfiguredConversation(activeEngine, systemInstruction, remainingHistory, settings)
        var measured = runCatching { conv.getTokenCount() }.getOrDefault(0)
        // Approximate extra tokens for currentUserMessage so total prompt + output stays inside context
        val estimatedUserTokens = (currentUserMessage.length / 2).coerceAtLeast(16)
        while (remainingHistory.size >= 2 && (measured + estimatedUserTokens) > promptTokenBudget) {
            runCatching { conv.close() }
            remainingHistory.removeAt(0)
            if (remainingHistory.isNotEmpty() && !remainingHistory.first().isFromUser) {
                remainingHistory.removeAt(0)
            }
            conv = createConfiguredConversation(activeEngine, systemInstruction, remainingHistory, settings)
            measured = runCatching { conv.getTokenCount() }.getOrDefault(0)
        }
        return conv to measured
    }

    private fun createConfiguredConversation(
        activeEngine: Engine,
        systemInstruction: String,
        historyTurns: List<LiteRtTurn>,
        settings: GenerationSettings
    ): Conversation {
        val resolvedSeed = settings.seed ?: ((System.nanoTime() and 0x7FFFFFFFL).toInt())
        val initialMessages = historyTurns.map { turn ->
            if (turn.isFromUser) Message.user(turn.text) else Message.model(turn.text)
        }
        val convConfig = ConversationConfig(
            systemInstruction = Contents.of(systemInstruction.trim().ifBlank { DEFAULT_SYSTEM_PROMPT }),
            initialMessages = initialMessages,
            samplerConfig = SamplerConfig(
                topK = settings.topK,
                topP = settings.topP,
                temperature = settings.temperature,
                seed = resolvedSeed
            ),
            maxOutputToken = settings.maxOutputTokens
        )
        return activeEngine.createConversation(convConfig)
    }

    private fun buildRepetitionPenaltyConfig(settings: GenerationSettings): RepetitionPenaltyConfig {
        return RepetitionPenaltyConfig(
            repetitionPenalty = settings.repetitionPenalty,
            presencePenalty = settings.presencePenalty,
            frequencyPenalty = settings.frequencyPenalty,
            windowSize = settings.repetitionWindowSize
        )
    }

    private fun buildNoRepeatNgramConfig(settings: GenerationSettings): NoRepeatNgramConfig? {
        return if (settings.noRepeatNgramSize >= 2) {
            NoRepeatNgramConfig(
                noRepeatNgramSize = settings.noRepeatNgramSize,
                windowSize = settings.noRepeatWindowSize
            )
        } else {
            null
        }
    }

    private fun recordDiagnostic(
        request: LiteRtPromptRequest,
        settings: GenerationSettings,
        promptTokenCount: Int,
        outputTokenCount: Int,
        outputCharCount: Int,
        stopReason: GenerationStopReason,
        latencyMs: Long,
        abnormalRepetition: Boolean,
        runtimeError: String?
    ) {
        val safePreview = SecretRedactor.redact(
            request.currentUserMessage.replace(Regex("\\s+"), " ").trim()
        ).take(120)
        val snap = GenerationDiagnosticSnapshot(
            timestampMs = System.currentTimeMillis(),
            inputPreviewSafe = safePreview,
            inputLengthChars = request.estimatedTotalChars,
            sessionMode = request.sessionType,
            backendUsed = activeBackend,
            modelMaxContextTokens = modelInspection?.maxContextTokens,
            temperature = settings.temperature,
            topK = settings.topK,
            topP = settings.topP,
            maxOutputTokens = settings.maxOutputTokens,
            repetitionPenalty = settings.repetitionPenalty,
            noRepeatNgramSize = settings.noRepeatNgramSize,
            promptTokenCount = promptTokenCount,
            outputTokenCount = outputTokenCount,
            outputCharCount = outputCharCount,
            stopReason = stopReason,
            latencyMs = latencyMs,
            abnormalRepetitionDetected = abnormalRepetition,
            runtimeError = runtimeError
        )
        _lastDiagnostic.value = snap
        logDebug("Inference diag -> ${snap.toCompactReport()} | preview=\"${snap.inputPreviewSafe}\"")
    }

    private fun logDebug(message: String) {
        if (BuildConfig.DEBUG) {
            runCatching {
                Log.d(TAG, SecretRedactor.redact(message))
            }
        }
    }

    private fun extractTextFromMessage(message: Message): String {
        return message.contents.contents
            .filterIsInstance<Content.Text>()
            .joinToString(separator = "") { it.text }
    }

    fun close() {
        cancelActiveGeneration()
        runCatching {
            engine?.close()
        }
        engine = null
        modelInspection = null
        lastError = null
        _statusState.value = ModelStatus.NOT_INSTALLED
    }
}

/**
 * 100% offline AIProvider backed exclusively by Google LiteRT-LM on-device inference.
 */
class LocalLiteRtAiProvider(
    private val localLLMEngine: LocalLLMEngine
) : AIProvider {

    override val providerId: String = "LITERT_LM_LOCAL"
    override val providerName: String = "LiteRT-LM آفلاین (Gemma 3 1B IT)"
    override val modelName: String = "gemma3-1b-it-int4.litertlm"
    override val endpointUrl: String = "local://filesDir/${LocalLLMEngine.MODEL_FILE_NAME}"
    override val isConfigured: Boolean
        get() = localLLMEngine.isReady()

    fun lastDiagnosticSnapshot(): GenerationDiagnosticSnapshot? = localLLMEngine.lastDiagnostic.value

    override suspend fun detectStructuredIntent(prompt: String): String? {
        if (!isConfigured) return null
        val intentSystem = "You are a strict JSON intent & tool extractor. Output ONLY a single valid JSON object with keys: intentType, requiresTool, tool, title, daysFromNow, time, hour, minute, language, isSensitive."
        val intentSettings = GenerationSettings(
            temperature = 0.1,
            topK = 20,
            topP = 0.85,
            repetitionPenalty = 1.05f,
            presencePenalty = 0.0f,
            frequencyPenalty = 0.0f,
            noRepeatNgramSize = 0,
            maxOutputTokens = 160,
            seed = 42
        )
        return when (val res = localLLMEngine.generateDetailed(prompt, systemPrompt = intentSystem, settings = intentSettings)) {
            is AiInferenceResult.Success -> extractJsonObject(res.text)
            else -> null
        }
    }

    override suspend fun generateReply(prompt: String): String? {
        return when (val res = generateReplyDetailed(prompt)) {
            is AiInferenceResult.Success -> res.text
            else -> null
        }
    }

    override suspend fun generateReplyDetailed(prompt: String): AiInferenceResult {
        if (!isConfigured) return AiInferenceResult.NotConfigured
        return localLLMEngine.generateDetailed(prompt)
    }

    suspend fun generateReplyDetailed(request: LiteRtPromptRequest): AiInferenceResult {
        if (!isConfigured) return AiInferenceResult.NotConfigured
        return localLLMEngine.generateDetailed(request)
    }

    fun generateReplyStream(prompt: String): Flow<String> {
        return localLLMEngine.generateStream(prompt)
    }

    fun generateReplyStream(request: LiteRtPromptRequest): Flow<String> {
        return localLLMEngine.generateStream(request)
    }

    private fun extractJsonObject(raw: String): String? {
        val cleaned = raw
            .replace("```json", "")
            .replace("```", "")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start == -1 || end <= start) return null
        return cleaned.substring(start, end + 1)
    }
}

