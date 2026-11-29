package com.example.domain.assistant

import com.example.data.preferences.UserPreferences
import com.example.domain.OfflineAssistantEngine
import com.example.utilities.PersianTextUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

sealed interface AiInferenceResult {
    data class Success(val text: String) : AiInferenceResult
    data object NotConfigured : AiInferenceResult
    data object Timeout : AiInferenceResult
    data object EmptyResponse : AiInferenceResult
    data class HttpError(
        val statusCode: Int,
        val rawBody: String?,
        val errorMessage: String? = null
    ) : AiInferenceResult
    data class Failure(val throwable: Throwable, val message: String? = SecretRedactor.redact(throwable.localizedMessage)) : AiInferenceResult
}

/**
 * Provider-independent AI Provider contract for TAK1 AI Brain.
 * Keeps domain logic completely decoupled from Gemini or any single LLM vendor.
 */
interface AIProvider {
    val providerId: String get() = providerName
    val providerName: String
    val modelName: String get() = ""
    val endpointUrl: String get() = ""
    val isConfigured: Boolean

    suspend fun detectStructuredIntent(prompt: String): String?
    suspend fun generateReply(prompt: String): String?

    suspend fun generateReplyDetailed(prompt: String): AiInferenceResult {
        if (!isConfigured) return AiInferenceResult.NotConfigured
        return try {
            val text = generateReply(prompt)
            if (!text.isNullOrBlank()) {
                AiInferenceResult.Success(text)
            } else {
                AiInferenceResult.EmptyResponse
            }
        } catch (e: TimeoutCancellationException) {
            AiInferenceResult.Timeout
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AiInferenceResult.Failure(e)
        }
    }

    suspend fun testConnection(): ConnectionTestResult {
        if (!isConfigured) {
            return ConnectionTestResult(
                isSuccess = false,
                statusCode = 0,
                latencyMs = 0L,
                message = "ارائه‌دهنده «$providerName» هنوز پیکربندی نشده است.",
                modelUsed = modelName,
                providerUsed = providerName,
                endpointUsed = endpointUrl.ifBlank { "(unconfigured)" }
            )
        }
        val start = System.currentTimeMillis()
        val result = generateReplyDetailed("Respond with OK")
        val latency = System.currentTimeMillis() - start
        return when (result) {
            is AiInferenceResult.Success -> ConnectionTestResult(
                isSuccess = true,
                statusCode = 200,
                latencyMs = latency,
                message = "اتصال موفق به $providerName (${modelName.ifBlank { "default" }}).",
                modelUsed = modelName,
                providerUsed = providerName,
                endpointUsed = endpointUrl
            )
            is AiInferenceResult.HttpError -> {
                val info = ErrorHandler().mapHttpStatusCode(result.statusCode, result.errorMessage ?: result.rawBody)
                ConnectionTestResult(
                    isSuccess = false,
                    statusCode = result.statusCode,
                    latencyMs = latency,
                    message = info.persianMessage,
                    modelUsed = modelName,
                    providerUsed = providerName,
                    endpointUsed = endpointUrl
                )
            }
            else -> {
                val info = ErrorHandler().mapInferenceResult(result, providerName)
                ConnectionTestResult(
                    isSuccess = false,
                    statusCode = -1,
                    latencyMs = latency,
                    message = info.persianMessage,
                    modelUsed = modelName,
                    providerUsed = providerName,
                    endpointUsed = endpointUrl
                )
            }
        }
    }
}

typealias AiProvider = AIProvider

enum class AiProviderPreset(
    val id: String,
    val persianTitle: String,
    val upstreamId: String,
    val defaultModel: String,
    val suggestedModels: List<String>,
    val usesOpenAiDirectEndpoint: Boolean,
    val subtitle: String
) {
    TAK1_PROXY_GROQ(
        id = "TAK1_PROXY_GROQ",
        persianTitle = "Groq (از طریق سرور واسط امن TAK1)",
        upstreamId = "groq",
        defaultModel = "llama-3.3-70b-versatile",
        suggestedModels = listOf("llama-3.3-70b-versatile", "llama-3.1-8b-instant", "qwen-qwq-32b"),
        usesOpenAiDirectEndpoint = false,
        subtitle = "مدل متن‌باز Llama 3.3 با سرعت بالا — کلید فقط روی سرور"
    ),
    TAK1_PROXY_OPENROUTER(
        id = "TAK1_PROXY_OPENROUTER",
        persianTitle = "OpenRouter (از طریق سرور واسط امن TAK1)",
        upstreamId = "openrouter",
        defaultModel = "meta-llama/llama-3.3-70b-instruct:free",
        suggestedModels = listOf(
            "meta-llama/llama-3.3-70b-instruct:free",
            "qwen/qwen-2.5-72b-instruct:free",
            "mistralai/mistral-7b-instruct:free"
        ),
        usesOpenAiDirectEndpoint = false,
        subtitle = "دسترسی به مدل‌های غیرجمینای از طریق سرور واسط"
    ),
    OLLAMA_OPENAI_COMPAT(
        id = "OLLAMA_OPENAI_COMPAT",
        persianTitle = "Ollama / OpenAI-Compatible (مستقیم)",
        upstreamId = "ollama",
        defaultModel = "qwen2.5:7b",
        suggestedModels = listOf("qwen2.5:7b", "llama3.1:8b", "gemma2:9b"),
        usesOpenAiDirectEndpoint = true,
        subtitle = "اتصال مستقیم به سرور سازگار با /v1/chat/completions بدون نیاز به جمینای"
    ),
    TAK1_PROXY_OPENAI(
        id = "TAK1_PROXY_OPENAI",
        persianTitle = "OpenAI-Compatible Gateway (از طریق سرور واسط)",
        upstreamId = "openai",
        defaultModel = "gpt-4o-mini",
        suggestedModels = listOf("gpt-4o-mini", "gpt-4.1-mini"),
        usesOpenAiDirectEndpoint = false,
        subtitle = "مدل‌های OpenAI از طریق سرور واسط امن (نیازمند تنظیم کلید روی سرور)"
    ),
    TAK1_PROXY_GEMINI(
        id = "TAK1_PROXY_GEMINI",
        persianTitle = "Gemini (اختیاری - فقط از طریق سرور واسط)",
        upstreamId = "gemini",
        defaultModel = "gemini-2.5-flash",
        suggestedModels = listOf("gemini-2.5-flash", "gemini-2.5-pro"),
        usesOpenAiDirectEndpoint = false,
        subtitle = "اختیاری و کاملاً ایزوله پشت سرور واسط؛ هیچ کلیدی در APK نیست"
    );

    companion object {
        fun fromId(id: String?): AiProviderPreset =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: TAK1_PROXY_GROQ
    }
}

class UnconfiguredAiProvider(
    override val providerName: String = "None (Unconfigured)"
) : AIProvider {
    override val providerId: String = "NONE"
    override val isConfigured: Boolean = false
    override suspend fun detectStructuredIntent(prompt: String): String? = null
    override suspend fun generateReply(prompt: String): String? = null
    override suspend fun generateReplyDetailed(prompt: String): AiInferenceResult =
        AiInferenceResult.NotConfigured
}

/**
 * Routes AI requests through the user-hosted TAK1 Backend Proxy (/v1/ai/chat).
 * No LLM API key is ever stored in the Android app.
 */
class BackendProxyAiProvider(
    private val preset: AiProviderPreset,
    override val modelName: String,
    private val baseUrlProvider: () -> String,
    private val sessionTokenProvider: () -> String?,
    private val gatewayClient: AiGatewayClient = AiGatewayClient()
) : AIProvider {

    override val providerId: String = preset.id
    override val providerName: String = preset.persianTitle
    override val endpointUrl: String
        get() {
            val base = baseUrlProvider().trim().trimEnd('/')
            return if (AiGatewayClient.isValidHttpUrl(base)) "$base/v1/ai/chat" else ""
        }

    override val isConfigured: Boolean
        get() = AiGatewayClient.isValidHttpUrl(baseUrlProvider()) &&
            !sessionTokenProvider().isNullOrBlank() &&
            modelName.isNotBlank()

    override suspend fun detectStructuredIntent(prompt: String): String? {
        if (!isConfigured) return null
        return when (
            val res = gatewayClient.callBackendProxy(
                baseUrl = baseUrlProvider(),
                sessionToken = sessionTokenProvider(),
                providerId = preset.upstreamId,
                model = modelName,
                prompt = prompt,
                jsonMode = true,
                temperature = 0.1f
            )
        ) {
            is AiInferenceResult.Success -> res.text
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
        return gatewayClient.callBackendProxy(
            baseUrl = baseUrlProvider(),
            sessionToken = sessionTokenProvider(),
            providerId = preset.upstreamId,
            model = modelName,
            prompt = prompt,
            jsonMode = false,
            temperature = 0.65f
        )
    }

    override suspend fun testConnection(): ConnectionTestResult {
        return gatewayClient.testBackendProxyHealth(
            baseUrl = baseUrlProvider(),
            sessionToken = sessionTokenProvider(),
            providerId = preset.upstreamId,
            model = modelName
        )
    }
}

/**
 * Real non-Gemini OpenAI-compatible Chat Completions provider (e.g. Ollama, vLLM, LM Studio, or user-hosted gateway).
 * Uses standard POST /v1/chat/completions JSON schema.
 */
class OpenAiCompatibleAiProvider(
    override val providerId: String = AiProviderPreset.OLLAMA_OPENAI_COMPAT.id,
    override val providerName: String = AiProviderPreset.OLLAMA_OPENAI_COMPAT.persianTitle,
    override val modelName: String = AiProviderPreset.OLLAMA_OPENAI_COMPAT.defaultModel,
    private val baseEndpointProvider: () -> String,
    private val optionalBearerTokenProvider: () -> String? = { null },
    private val gatewayClient: AiGatewayClient = AiGatewayClient()
) : AIProvider {

    override val endpointUrl: String
        get() = gatewayClient.normalizeChatCompletionsEndpoint(baseEndpointProvider())

    override val isConfigured: Boolean
        get() = endpointUrl.isNotBlank() && modelName.isNotBlank()

    override suspend fun detectStructuredIntent(prompt: String): String? {
        if (!isConfigured) return null
        return when (
            val res = gatewayClient.callOpenAiCompatible(
                endpointUrl = baseEndpointProvider(),
                bearerToken = optionalBearerTokenProvider(),
                model = modelName,
                prompt = prompt,
                jsonMode = true,
                temperature = 0.1f
            )
        ) {
            is AiInferenceResult.Success -> res.text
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
        return gatewayClient.callOpenAiCompatible(
            endpointUrl = baseEndpointProvider(),
            bearerToken = optionalBearerTokenProvider(),
            model = modelName,
            prompt = prompt,
            jsonMode = false,
            temperature = 0.65f
        )
    }

    override suspend fun testConnection(): ConnectionTestResult {
        return gatewayClient.testOpenAiCompatible(
            endpointUrl = baseEndpointProvider(),
            bearerToken = optionalBearerTokenProvider(),
            model = modelName,
            providerName = providerName
        )
    }
}

/**
 * Dynamic multi-provider router with strict failover policy:
 * - Always resolves the currently selected primary provider & model from Settings.
 * - Fails over to the fallback provider ONLY if a distinct fallback provider is explicitly
 *   configured and ready, and the primary fails with connectivity/timeout/rate-limit/server errors
 *   (or primary is unconfigured while fallback is configured).
 * - Never generates fake or simulated fallback replies.
 */
class FailoverAiProviderRouter(
    private val primaryProviderSelector: () -> AIProvider,
    private val fallbackProviderSelector: () -> AIProvider? = { null }
) : AIProvider {

    override val providerId: String
        get() = primaryProviderSelector().providerId

    override val providerName: String
        get() = primaryProviderSelector().providerName

    override val modelName: String
        get() = primaryProviderSelector().modelName

    override val endpointUrl: String
        get() = primaryProviderSelector().endpointUrl

    override val isConfigured: Boolean
        get() {
            val primary = primaryProviderSelector()
            val fallback = fallbackProviderSelector()
            return primary.isConfigured || (fallback != null && fallback.isConfigured)
        }

    fun activePrimary(): AIProvider = primaryProviderSelector()
    fun activeFallback(): AIProvider? = fallbackProviderSelector()?.takeIf {
        it.isConfigured && it.providerId != activePrimary().providerId
    }

    override suspend fun detectStructuredIntent(prompt: String): String? {
        val primary = primaryProviderSelector()
        if (primary.isConfigured) {
            val res = primary.detectStructuredIntent(prompt)
            if (!res.isNullOrBlank()) return res
        }
        val fallback = activeFallback()
        if (fallback != null) {
            return fallback.detectStructuredIntent(prompt)
        }
        return null
    }

    override suspend fun generateReply(prompt: String): String? {
        return when (val res = generateReplyDetailed(prompt)) {
            is AiInferenceResult.Success -> res.text
            else -> null
        }
    }

    override suspend fun generateReplyDetailed(prompt: String): AiInferenceResult {
        val primary = primaryProviderSelector()
        val fallback = activeFallback()

        if (!primary.isConfigured) {
            return fallback?.generateReplyDetailed(prompt) ?: AiInferenceResult.NotConfigured
        }

        val primaryResult = primary.generateReplyDetailed(prompt)
        if (primaryResult is AiInferenceResult.Success) {
            return primaryResult
        }

        val shouldFailover = when (primaryResult) {
            is AiInferenceResult.Timeout,
            is AiInferenceResult.NotConfigured,
            is AiInferenceResult.Failure -> true
            is AiInferenceResult.HttpError -> primaryResult.statusCode == 429 || primaryResult.statusCode in 500..599
            is AiInferenceResult.EmptyResponse -> true
            is AiInferenceResult.Success -> false
        }

        if (shouldFailover && fallback != null) {
            return fallback.generateReplyDetailed(prompt)
        }

        return primaryResult
    }

    override suspend fun testConnection(): ConnectionTestResult {
        return primaryProviderSelector().testConnection()
    }
}

object AiProviderFactory {
    fun buildProvider(
        providerId: String,
        modelNameOverride: String,
        backendProxyUrl: String,
        openAiCompatBaseUrl: String,
        sessionAuthToken: String?,
        gatewayClient: AiGatewayClient = AiGatewayClient()
    ): AIProvider {
        if (providerId.isBlank() || providerId.equals("NONE", ignoreCase = true)) {
            return UnconfiguredAiProvider()
        }
        val preset = AiProviderPreset.fromId(providerId)
        val effectiveModel = modelNameOverride.trim().ifBlank { preset.defaultModel }
        return if (preset.usesOpenAiDirectEndpoint) {
            OpenAiCompatibleAiProvider(
                providerId = preset.id,
                providerName = preset.persianTitle,
                modelName = effectiveModel,
                baseEndpointProvider = { openAiCompatBaseUrl },
                optionalBearerTokenProvider = { sessionAuthToken },
                gatewayClient = gatewayClient
            )
        } else {
            BackendProxyAiProvider(
                preset = preset,
                modelName = effectiveModel,
                baseUrlProvider = { backendProxyUrl },
                sessionTokenProvider = { sessionAuthToken },
                gatewayClient = gatewayClient
            )
        }
    }

    fun buildRouter(
        preferencesProvider: () -> UserPreferences,
        defaultBackendUrl: String,
        sessionTokenProvider: () -> String?,
        gatewayClient: AiGatewayClient = AiGatewayClient()
    ): FailoverAiProviderRouter {
        return FailoverAiProviderRouter(
            primaryProviderSelector = {
                val prefs = preferencesProvider()
                val effectiveBackend = prefs.backendProxyUrl.ifBlank { defaultBackendUrl }
                buildProvider(
                    providerId = prefs.aiProviderId,
                    modelNameOverride = prefs.aiModelName,
                    backendProxyUrl = effectiveBackend,
                    openAiCompatBaseUrl = prefs.openAiCompatBaseUrl,
                    sessionAuthToken = sessionTokenProvider(),
                    gatewayClient = gatewayClient
                )
            },
            fallbackProviderSelector = {
                val prefs = preferencesProvider()
                val fbId = prefs.fallbackAiProviderId.trim()
                if (fbId.isBlank() || fbId.equals("NONE", ignoreCase = true)) {
                    null
                } else {
                    val effectiveBackend = prefs.backendProxyUrl.ifBlank { defaultBackendUrl }
                    buildProvider(
                        providerId = fbId,
                        modelNameOverride = prefs.fallbackAiModelName,
                        backendProxyUrl = effectiveBackend,
                        openAiCompatBaseUrl = prefs.openAiCompatBaseUrl,
                        sessionAuthToken = sessionTokenProvider(),
                        gatewayClient = gatewayClient
                    )
                }
            }
        )
    }
}

/**
 * Provider-agnostic AssistantModel adapter for GPTResponseEngine legacy callers.
 */
class ProviderBackedAssistantModel(
    private val aiProvider: AIProvider,
    private val offlineFallback: OfflineAssistantEngine? = null,
    private val recentAssistantMessageProvider: (suspend () -> String?)? = null
) : AssistantModel {
    private val intentEngine = IntentDetectionEngine(aiProvider)
    private val promptManager = PromptManager()
    private val responseGenerator = ResponseGenerator(aiProvider, promptManager, ErrorHandler())

    override suspend fun detectIntent(userMessage: String): DetectedIntent {
        val lastText = recentAssistantMessageProvider?.invoke()
        return intentEngine.detect(
            userMessage = userMessage,
            lastAssistantText = lastText,
            allowRemoteModel = aiProvider.isConfigured
        )
    }

    override suspend fun generate(prompt: AssistantPromptInput): String {
        val cleanQuestion = PersianTextUtils.toEnglishDigits(prompt.question.trim())
        val tool = prompt.toolResult
        if (tool != null && tool.summaryText.isNotBlank()) {
            return responseGenerator.applyDeterministicPersonalityTone(
                coreSummary = tool.summaryText,
                personality = prompt.personality,
                hasPendingConfirmation = tool.pendingConfirmationType != null
            )
        }
        val outcome = responseGenerator.generate(prompt, isServiceAvailable = aiProvider.isConfigured)
        if (!outcome.isError) return outcome.text

        if (offlineFallback != null) {
            val offline = offlineFallback.generateOfflineReply(
                text = cleanQuestion,
                userName = prompt.context.userName,
                lastAssistantText = prompt.context.recentConversation.lastOrNull { !it.isFromUser }?.text
            )
            if (offline.second != null) return offline.first
        }
        return outcome.text
    }

    override suspend fun validate(answer: String, prompt: AssistantPromptInput): String {
        return responseGenerator.validate(answer, prompt)
    }
}
