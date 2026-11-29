package com.example.domain.assistant

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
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

data class ModelLoadResult(
    val status: ModelStatus,
    val message: String,
    val backendUsed: String = ""
)

class LocalLLMEngine(
    private val context: Context,
    private val minValidSizeBytes: Long = DEFAULT_MIN_VALID_MODEL_BYTES
) {

    companion object {
        const val MODEL_ASSET_NAME = "model.litertlm"
        const val MODEL_FILE_NAME = "model.litertlm"
        const val DEFAULT_MAX_NUM_TOKENS = 2048
        const val DEFAULT_MIN_VALID_MODEL_BYTES = 1024L
        const val DEFAULT_CPU_THREADS = 4

        const val DEFAULT_SYSTEM_PROMPT =
            "تو دستیار هوشمند فارسی‌زبان «همراه تک1» هستی که به‌صورت کاملاً آفلاین روی گوشی اجرا می‌شوی. " +
                "به زبان کاربر (فارسی طبیعی یا انگلیسی) پاسخ دقیق، صادقانه و بدون اطلاعات جعلی بده."
    }

    private val engineMutex = Mutex()
    private val generationMutex = Mutex()
    private val activeConversationRef = AtomicReference<Conversation?>(null)

    @Volatile
    private var engine: Engine? = null

    private val _statusState = MutableStateFlow(ModelStatus.NOT_INSTALLED)
    val statusState: StateFlow<ModelStatus> = _statusState.asStateFlow()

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
                        maxNumTokens = DEFAULT_MAX_NUM_TOKENS,
                        cacheDir = cacheDirPath
                    )
                    candidateEngine = Engine(config)
                    candidateEngine.initialize()
                    engine = candidateEngine
                    activeBackend = label
                    _statusState.value = ModelStatus.READY
                    lastError = null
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
        temperature: Double = 0.7,
        topK: Int = 40,
        topP: Double = 0.9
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
            var conversation: Conversation? = null
            try {
                val convConfig = ConversationConfig(
                    systemInstruction = Contents.of(systemPrompt),
                    samplerConfig = SamplerConfig(
                        topK = topK,
                        topP = topP,
                        temperature = temperature,
                        seed = 42
                    )
                )
                conversation = activeEngine.createConversation(convConfig)
                activeConversationRef.set(conversation)

                val builder = StringBuilder()
                conversation.sendMessageAsync(prompt).collect { msg ->
                    val chunk = extractTextFromMessage(msg)
                    if (chunk.isNotEmpty()) {
                        builder.append(chunk)
                    }
                }
                val finalText = builder.toString().trim()
                if (finalText.isBlank()) {
                    AiInferenceResult.EmptyResponse
                } else {
                    AiInferenceResult.Success(finalText)
                }
            } catch (e: CancellationException) {
                runCatching { conversation?.cancelProcess() }
                throw e
            } catch (oom: OutOfMemoryError) {
                runCatching { conversation?.cancelProcess() }
                AiInferenceResult.Failure(oom, "کمبود حافظه RAM هنگام پاسخ‌گویی مدل آفلاین.")
            } catch (t: Throwable) {
                AiInferenceResult.Failure(t, SecretRedactor.redact(t.localizedMessage ?: t.javaClass.simpleName))
            } finally {
                activeConversationRef.compareAndSet(conversation, null)
                runCatching { conversation?.close() }
            }
        }
    }

    fun generateStream(
        prompt: String,
        systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
        temperature: Double = 0.7,
        topK: Int = 40,
        topP: Double = 0.9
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
            var conversation: Conversation? = null
            try {
                val convConfig = ConversationConfig(
                    systemInstruction = Contents.of(systemPrompt),
                    samplerConfig = SamplerConfig(
                        topK = topK,
                        topP = topP,
                        temperature = temperature,
                        seed = 42
                    )
                )
                conversation = activeEngine.createConversation(convConfig)
                activeConversationRef.set(conversation)

                conversation.sendMessageAsync(prompt).collect { msg ->
                    val chunk = extractTextFromMessage(msg)
                    if (chunk.isNotEmpty()) {
                        emit(chunk)
                    }
                }
            } catch (e: CancellationException) {
                runCatching { conversation?.cancelProcess() }
                throw e
            } finally {
                activeConversationRef.compareAndSet(conversation, null)
                runCatching { conversation?.close() }
            }
        }
    }.flowOn(Dispatchers.IO)

    private fun extractTextFromMessage(message: com.google.ai.edge.litertlm.Message): String {
        val textParts = message.contents.contents
            .filterIsInstance<Content.Text>()
            .joinToString(separator = "") { it.text }
        return textParts.ifEmpty { message.toString() }
    }

    fun close() {
        cancelActiveGeneration()
        runCatching {
            engine?.close()
        }
        engine = null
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

    override suspend fun detectStructuredIntent(prompt: String): String? {
        if (!isConfigured) return null
        val intentSystem = "You are a strict JSON intent & tool extractor. Output ONLY a single valid JSON object with keys: intentType, requiresTool, tool, title, daysFromNow, time, hour, minute, language, isSensitive."
        return when (val res = localLLMEngine.generateDetailed(prompt, systemPrompt = intentSystem, temperature = 0.1, topK = 20)) {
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

    fun generateReplyStream(prompt: String): Flow<String> {
        return localLLMEngine.generateStream(prompt)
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
