package com.example.domain.assistant

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

private const val GATEWAY_TAG = "AiGatewayClient"

data class ConnectionTestResult(
    val isSuccess: Boolean,
    val statusCode: Int,
    val latencyMs: Long,
    val message: String,
    val modelUsed: String,
    val providerUsed: String = "",
    val endpointUsed: String = ""
)

object SecretRedactor {
    private val BEARER_REGEX = Regex("""(Bearer\s+)[A-Za-z0-9._~+/=-]+""", RegexOption.IGNORE_CASE)
    private val QUERY_KEY_REGEX = Regex(
        """([?&](?:key|api_key|token|secret|sig|signature|jwt|x-amz-signature|x-amz-credential|x-amz-security-token)=)[^&\s"']+""",
        RegexOption.IGNORE_CASE
    )
    private val TOKEN_PREFIX_REGEX = Regex("""\b(AIza[0-9A-Za-z_-]{16,}|sk-[0-9A-Za-z_-]{12,}|gsk_[0-9A-Za-z_-]{12,}|xai-[0-9A-Za-z_-]{12,}|hf_[0-9A-Za-z_-]{8,})\b""")

    fun redact(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw
            .replace(BEARER_REGEX, "$1***REDACTED***")
            .replace(QUERY_KEY_REGEX, "$1***REDACTED***")
            .replace(TOKEN_PREFIX_REGEX, "***REDACTED***")
    }

    fun sanitizeUrlForLog(rawUrl: String?): String {
        if (rawUrl.isNullOrBlank()) return ""
        return runCatching {
            val uri = java.net.URI(rawUrl.trim())
            val scheme = uri.scheme ?: "https"
            val host = uri.host ?: return@runCatching redact(rawUrl)
            val portPart = if (uri.port != -1) ":${uri.port}" else ""
            val pathPart = uri.rawPath.orEmpty()
            "$scheme://$host$portPart$pathPart"
        }.getOrElse { redact(rawUrl.substringBefore('?')) }
    }
}

/**
 * Provider-agnostic HTTP gateway client for TAK1 AI Brain.
 * Supports:
 * 1. TAK1 Secure Backend Proxy (/v1/ai/chat, /v1/ai/health) — keeps all third-party LLM keys strictly on server env vars.
 * 2. OpenAI-Compatible Chat Completions endpoints (e.g., local Ollama /v1/chat/completions or user-hosted OpenAI-compatible gateway).
 *
 * Security guarantees:
 * - Zero embedded API keys in source, BuildConfig, or DataStore.
 * - Redacts all auth headers/tokens from Logcat and error payloads.
 */
class AiGatewayClient(
    private val httpClient: OkHttpClient = defaultHttpClient()
) {
    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private const val MAX_RETRIES = 2

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()

        fun isValidHttpUrl(raw: String?): Boolean {
            val trimmed = raw?.trim().orEmpty()
            return trimmed.startsWith("https://", ignoreCase = true) ||
                trimmed.startsWith("http://", ignoreCase = true)
        }
    }

    suspend fun callBackendProxy(
        baseUrl: String,
        sessionToken: String?,
        providerId: String,
        model: String,
        prompt: String,
        jsonMode: Boolean = false,
        temperature: Float = if (jsonMode) 0.1f else 0.65f
    ): AiInferenceResult = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        val cleanToken = sessionToken?.trim().orEmpty()
        if (!isValidHttpUrl(cleanBase) || cleanToken.isBlank()) {
            return@withContext AiInferenceResult.NotConfigured
        }

        val endpoint = "$cleanBase/v1/ai/chat"
        val bodyJson = JSONObject().apply {
            put("provider", providerId.trim())
            put("model", model.trim())
            put("prompt", prompt)
            put("jsonMode", jsonMode)
            put("temperature", temperature.toDouble())
        }.toString()

        executeWithRetry(
            endpointLabel = endpoint,
            buildRequest = {
                Request.Builder()
                    .url(endpoint)
                    .addHeader("Authorization", "Bearer $cleanToken")
                    .addHeader("Accept", "application/json")
                    .post(bodyJson.toRequestBody(JSON_MEDIA))
                    .build()
            },
            parseSuccess = { rawBody ->
                val root = JSONObject(rawBody)
                val text = root.optString("text", "").trim()
                if (text.isNotBlank()) AiInferenceResult.Success(text) else AiInferenceResult.EmptyResponse
            },
            mapSpecialError = { code, rawBody ->
                val parsedErr = runCatching { JSONObject(rawBody).optString("error", "") }.getOrDefault("")
                if (code == 503 && parsedErr == "SERVER_PROVIDER_UNCONFIGURED") {
                    AiInferenceResult.NotConfigured
                } else {
                    null
                }
            }
        )
    }

    suspend fun testBackendProxyHealth(
        baseUrl: String,
        sessionToken: String?,
        providerId: String,
        model: String
    ): ConnectionTestResult = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        if (!isValidHttpUrl(cleanBase)) {
            return@withContext ConnectionTestResult(
                isSuccess = false,
                statusCode = 0,
                latencyMs = 0L,
                message = "آدرس سرور واسط (Backend Proxy URL) تنظیم نشده است.",
                modelUsed = model,
                providerUsed = providerId,
                endpointUsed = "(unconfigured)"
            )
        }
        val endpoint = "$cleanBase/v1/ai/health"
        val startMs = System.currentTimeMillis()
        try {
            val req = Request.Builder()
                .url(endpoint)
                .apply {
                    val tok = sessionToken?.trim().orEmpty()
                    if (tok.isNotBlank()) addHeader("Authorization", "Bearer $tok")
                }
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val latency = System.currentTimeMillis() - startMs
                val raw = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(raw) }.getOrNull()
                val providersObj = json?.optJSONObject("providersConfigured")
                val upstreamReady = providersObj?.optBoolean(providerId.lowercase(), false) ?: false
                when {
                    resp.code == 200 && upstreamReady && !sessionToken.isNullOrBlank() -> ConnectionTestResult(
                        isSuccess = true,
                        statusCode = 200,
                        latencyMs = latency,
                        message = "اتصال به سرور واسط TAK1 برقرار است و Provider '$providerId' روی سرور فعال است.",
                        modelUsed = model,
                        providerUsed = providerId,
                        endpointUsed = endpoint
                    )
                    resp.code == 200 && upstreamReady && sessionToken.isNullOrBlank() -> ConnectionTestResult(
                        isSuccess = false,
                        statusCode = 401,
                        latencyMs = latency,
                        message = "سرور واسط در دسترس است اما توکن نشست (Session Token) در حافظه موقت وارد نشده است.",
                        modelUsed = model,
                        providerUsed = providerId,
                        endpointUsed = endpoint
                    )
                    resp.code == 503 || !upstreamReady -> ConnectionTestResult(
                        isSuccess = false,
                        statusCode = 503,
                        latencyMs = latency,
                        message = "سرور واسط پاسخ داد اما کلید سرویس '$providerId' در متغیرهای محیطی سرور (Server Env) تنظیم نشده است.",
                        modelUsed = model,
                        providerUsed = providerId,
                        endpointUsed = endpoint
                    )
                    else -> ConnectionTestResult(
                        isSuccess = false,
                        statusCode = resp.code,
                        latencyMs = latency,
                        message = "سرور واسط وضعیت ناموفق برگرداند (کد ${resp.code}).",
                        modelUsed = model,
                        providerUsed = providerId,
                        endpointUsed = endpoint
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val latency = System.currentTimeMillis() - startMs
            val err = ErrorHandler().mapException(e)
            ConnectionTestResult(
                isSuccess = false,
                statusCode = -1,
                latencyMs = latency,
                message = err.persianMessage,
                modelUsed = model,
                providerUsed = providerId,
                endpointUsed = endpoint
            )
        }
    }

    suspend fun callOpenAiCompatible(
        endpointUrl: String,
        bearerToken: String?,
        model: String,
        prompt: String,
        jsonMode: Boolean = false,
        temperature: Float = if (jsonMode) 0.1f else 0.65f
    ): AiInferenceResult = withContext(Dispatchers.IO) {
        val normalizedEndpoint = normalizeChatCompletionsEndpoint(endpointUrl)
        if (normalizedEndpoint.isBlank() || model.isBlank()) {
            return@withContext AiInferenceResult.NotConfigured
        }

        val messagesArr = JSONArray().put(
            JSONObject().apply {
                put("role", "user")
                put("content", prompt)
            }
        )
        val payload = JSONObject().apply {
            put("model", model.trim())
            put("messages", messagesArr)
            put("temperature", temperature.toDouble())
            if (jsonMode) {
                put("response_format", JSONObject().put("type", "json_object"))
            }
        }.toString()

        executeWithRetry(
            endpointLabel = normalizedEndpoint,
            buildRequest = {
                Request.Builder()
                    .url(normalizedEndpoint)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Accept", "application/json")
                    .apply {
                        val tok = bearerToken?.trim().orEmpty()
                        if (tok.isNotBlank()) {
                            addHeader("Authorization", "Bearer $tok")
                        }
                    }
                    .post(payload.toRequestBody(JSON_MEDIA))
                    .build()
            },
            parseSuccess = { rawBody ->
                val text = parseOpenAiChatResponse(rawBody)
                if (!text.isNullOrBlank()) AiInferenceResult.Success(text) else AiInferenceResult.EmptyResponse
            }
        )
    }

    suspend fun testOpenAiCompatible(
        endpointUrl: String,
        bearerToken: String?,
        model: String,
        providerName: String
    ): ConnectionTestResult {
        val normalizedEndpoint = normalizeChatCompletionsEndpoint(endpointUrl)
        if (normalizedEndpoint.isBlank()) {
            return ConnectionTestResult(
                isSuccess = false,
                statusCode = 0,
                latencyMs = 0L,
                message = "آدرس سرویس OpenAI-Compatible (مانند Ollama یا سرور شخصی) تنظیم نشده است.",
                modelUsed = model,
                providerUsed = providerName,
                endpointUsed = "(unconfigured)"
            )
        }
        val start = System.currentTimeMillis()
        val result = callOpenAiCompatible(
            endpointUrl = normalizedEndpoint,
            bearerToken = bearerToken,
            model = model,
            prompt = "Respond with exactly one word: OK",
            jsonMode = false,
            temperature = 0.0f
        )
        val latency = System.currentTimeMillis() - start
        return when (result) {
            is AiInferenceResult.Success -> ConnectionTestResult(
                isSuccess = true,
                statusCode = 200,
                latencyMs = latency,
                message = "اتصال موفق به $providerName! پاسخ مدل: «${result.text.take(60)}»",
                modelUsed = model,
                providerUsed = providerName,
                endpointUsed = normalizedEndpoint
            )
            is AiInferenceResult.HttpError -> {
                val mapped = ErrorHandler().mapHttpStatusCode(result.statusCode, result.errorMessage ?: result.rawBody)
                ConnectionTestResult(
                    isSuccess = false,
                    statusCode = result.statusCode,
                    latencyMs = latency,
                    message = mapped.persianMessage,
                    modelUsed = model,
                    providerUsed = providerName,
                    endpointUsed = normalizedEndpoint
                )
            }
            else -> {
                val mapped = ErrorHandler().mapInferenceResult(result, providerName)
                ConnectionTestResult(
                    isSuccess = false,
                    statusCode = -1,
                    latencyMs = latency,
                    message = mapped.persianMessage,
                    modelUsed = model,
                    providerUsed = providerName,
                    endpointUsed = normalizedEndpoint
                )
            }
        }
    }

    fun normalizeChatCompletionsEndpoint(rawUrl: String?): String {
        val clean = rawUrl?.trim()?.trimEnd('/').orEmpty()
        if (!isValidHttpUrl(clean)) return ""
        return when {
            clean.endsWith("/chat/completions") -> clean
            clean.endsWith("/v1") -> "$clean/chat/completions"
            else -> "$clean/v1/chat/completions"
        }
    }

    private suspend fun executeWithRetry(
        endpointLabel: String,
        buildRequest: () -> Request,
        parseSuccess: (String) -> AiInferenceResult,
        mapSpecialError: ((Int, String) -> AiInferenceResult?)? = null
    ): AiInferenceResult {
        var attempt = 0
        var backoffMs = 400L

        while (true) {
            attempt += 1
            try {
                val response = httpClient.newCall(buildRequest()).execute()
                response.use { resp ->
                    val code = resp.code
                    val rawBody = resp.body?.string().orEmpty()
                    val safeBody = SecretRedactor.redact(rawBody)
                    Log.d(GATEWAY_TAG, "HTTP $code from ${SecretRedactor.redact(endpointLabel)} (attempt $attempt)")

                    if (code in 200..299) {
                        return parseSuccess(rawBody)
                    }

                    mapSpecialError?.invoke(code, safeBody)?.let { return it }

                    val errorMsg = extractApiErrorMessage(safeBody)
                    // Never retry auth / bad-request / missing-model failures
                    if (code in listOf(400, 401, 403, 404)) {
                        return AiInferenceResult.HttpError(code, safeBody, errorMsg)
                    }

                    // Controlled exponential backoff retry on 429 or 5xx
                    if ((code == 429 || code in 500..599) && attempt <= MAX_RETRIES) {
                        val retryAfterHeaderSec = resp.header("Retry-After")?.toLongOrNull()
                        val waitMs = if (retryAfterHeaderSec != null && retryAfterHeaderSec in 1L..5L) {
                            retryAfterHeaderSec * 1000L
                        } else {
                            backoffMs
                        }
                        Log.w(GATEWAY_TAG, "Transient HTTP $code, retrying in ${waitMs}ms")
                        delay(waitMs)
                        backoffMs *= 2
                        continue
                    }

                    return AiInferenceResult.HttpError(code, safeBody, errorMsg)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SocketTimeoutException) {
                if (attempt <= MAX_RETRIES) {
                    delay(backoffMs)
                    backoffMs *= 2
                    continue
                }
                return AiInferenceResult.Timeout
            } catch (e: UnknownHostException) {
                return AiInferenceResult.Failure(e, "Network unreachable")
            } catch (e: ConnectException) {
                return AiInferenceResult.Failure(e, "Connection refused")
            } catch (e: IOException) {
                if (attempt <= MAX_RETRIES) {
                    delay(backoffMs)
                    backoffMs *= 2
                    continue
                }
                return AiInferenceResult.Failure(e)
            } catch (e: Exception) {
                Log.e(GATEWAY_TAG, "Gateway error: ${SecretRedactor.redact(e.message)}")
                return AiInferenceResult.Failure(e, SecretRedactor.redact(e.message))
            }
        }
    }

    private fun parseOpenAiChatResponse(rawBody: String): String? {
        return try {
            val root = JSONObject(rawBody)
            val choices = root.optJSONArray("choices") ?: return null
            if (choices.length() == 0) return null
            val first = choices.optJSONObject(0) ?: return null
            val msg = first.optJSONObject("message")
            val content = msg?.optString("content", "")?.trim()
            if (!content.isNullOrBlank()) content else first.optString("text", "").trim().takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            Log.e(GATEWAY_TAG, "Failed parsing OpenAI response JSON: ${e.message}")
            null
        }
    }

    private fun extractApiErrorMessage(safeBody: String): String? {
        return try {
            val root = JSONObject(safeBody)
            val errObj = root.optJSONObject("error")
            when {
                errObj != null -> errObj.optString("message", "").takeIf { it.isNotBlank() }
                root.has("message") -> root.optString("message", "").takeIf { it.isNotBlank() }
                else -> null
            }?.let { SecretRedactor.redact(it) }
        } catch (_: Exception) {
            null
        }
    }
}
