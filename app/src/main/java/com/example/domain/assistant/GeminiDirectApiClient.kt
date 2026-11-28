package com.example.domain.assistant

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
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

private const val TAG = "GeminiDirectApiClient"
private const val BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"

data class ConnectionTestResult(
    val isSuccess: Boolean,
    val statusCode: Int,
    val latencyMs: Long,
    val message: String,
    val modelUsed: String
)

class GeminiDirectApiClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()
) {

    private val primaryModel = "gemini-2.5-flash"
    private val fallbackModel = "gemini-1.5-flash"
    private val liteModel = "gemini-2.5-flash-lite"

    /**
     * Executes prompt inference with exponential backoff on transient errors (429, 500, 503),
     * and immediate honest failure propagation on non-retryable errors (401, 403, 400).
     */
    suspend fun generateContent(
        apiKey: String,
        prompt: String,
        isStructuredJson: Boolean = false,
        useLiteModel: Boolean = false
    ): AiInferenceResult {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank() || cleanKey == "your_api_key_here") {
            return AiInferenceResult.NotConfigured
        }

        val targetModel = when {
            useLiteModel -> liteModel
            else -> primaryModel
        }

        return executeWithRetryAndFallback(
            apiKey = cleanKey,
            prompt = prompt,
            modelName = targetModel,
            isStructuredJson = isStructuredJson,
            attemptFallbackOn404 = !useLiteModel
        )
    }

    private suspend fun executeWithRetryAndFallback(
        apiKey: String,
        prompt: String,
        modelName: String,
        isStructuredJson: Boolean,
        attemptFallbackOn404: Boolean
    ): AiInferenceResult {
        val maxRetries = 2
        var currentAttempt = 0
        var backoffDelayMs = 1500L

        while (true) {
            currentAttempt++
            val url = "$BASE_URL/$modelName:generateContent?key=$apiKey"
            val requestBodyJson = buildRequestBody(prompt, isStructuredJson)

            Log.d(TAG, "Request [$currentAttempt] to model: $modelName (JSON mode: $isStructuredJson)")

            val request = Request.Builder()
                .url(url)
                .post(requestBodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .addHeader("User-Agent", "PlanYar-Android/1.0")
                .build()

            val startTime = System.currentTimeMillis()
            try {
                client.newCall(request).execute().use { response ->
                    val elapsed = System.currentTimeMillis() - startTime
                    val code = response.code
                    val bodyString = response.body?.string().orEmpty()

                    Log.d(TAG, "Response [$code] in ${elapsed}ms: ${bodyString.take(300)}")

                    when (code) {
                        200 -> {
                            val parsedText = extractTextFromGeminiResponse(bodyString)
                            return if (parsedText.isNotBlank()) {
                                AiInferenceResult.Success(parsedText)
                            } else {
                                AiInferenceResult.EmptyResponse
                            }
                        }

                        401 -> {
                            // Invalid key -> DO NOT RETRY (immediate non-retryable failure)
                            Log.e(TAG, "HTTP 401 Unauthorized: Invalid API Key")
                            return AiInferenceResult.HttpError(
                                statusCode = 401,
                                rawBody = bodyString,
                                errorMessage = extractErrorMessage(bodyString) ?: "کلید API نامعتبر است"
                            )
                        }

                        403 -> {
                            // Forbidden -> DO NOT RETRY
                            Log.e(TAG, "HTTP 403 Forbidden: Permission denied or App Check error")
                            return AiInferenceResult.HttpError(
                                statusCode = 403,
                                rawBody = bodyString,
                                errorMessage = extractErrorMessage(bodyString) ?: "دسترسی توسط گوگل رد شد (۴۰۳)"
                            )
                        }

                        400 -> {
                            // Bad Request -> DO NOT RETRY
                            Log.e(TAG, "HTTP 400 Bad Request: Invalid parameters")
                            return AiInferenceResult.HttpError(
                                statusCode = 400,
                                rawBody = bodyString,
                                errorMessage = extractErrorMessage(bodyString) ?: "درخواست نامعتبر است (۴۰۰)"
                            )
                        }

                        404 -> {
                            // Model not found -> try fallback model once if primary
                            if (attemptFallbackOn404 && modelName != fallbackModel) {
                                Log.w(TAG, "Model $modelName returned 404, attempting fallback to $fallbackModel")
                                return executeWithRetryAndFallback(
                                    apiKey = apiKey,
                                    prompt = prompt,
                                    modelName = fallbackModel,
                                    isStructuredJson = isStructuredJson,
                                    attemptFallbackOn404 = false
                                )
                            }
                            return AiInferenceResult.HttpError(
                                statusCode = 404,
                                rawBody = bodyString,
                                errorMessage = "مدل یافت نشد (۴۰۴)"
                            )
                        }

                        429 -> {
                            // Quota exceeded / rate limit -> exponential backoff retry
                            Log.w(TAG, "HTTP 429 Quota Exceeded / Rate Limit. Attempt $currentAttempt of ${maxRetries + 1}")
                            if (currentAttempt <= maxRetries) {
                                delay(backoffDelayMs)
                                backoffDelayMs *= 2
                                // loop continues to retry
                            } else {
                                return AiInferenceResult.HttpError(
                                    statusCode = 429,
                                    rawBody = bodyString,
                                    errorMessage = extractErrorMessage(bodyString)
                                        ?: "سهمیه درخواست‌های مدل پر شده است (خطای ۴۲۹)"
                                )
                            }
                        }

                        in 500..599 -> {
                            // Transient server error -> controlled retry
                            Log.w(TAG, "HTTP $code Transient Server Error. Attempt $currentAttempt of ${maxRetries + 1}")
                            if (currentAttempt <= maxRetries) {
                                delay(1000L * currentAttempt)
                                // loop continues to retry
                            } else {
                                return AiInferenceResult.HttpError(
                                    statusCode = code,
                                    rawBody = bodyString,
                                    errorMessage = "خطای موقت در سرور هوش مصنوعی گوگل ($code)"
                                )
                            }
                        }

                        else -> {
                            return AiInferenceResult.HttpError(
                                statusCode = code,
                                rawBody = bodyString,
                                errorMessage = extractErrorMessage(bodyString) ?: "خطای ناشناخته ($code)"
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnknownHostException) {
                Log.e(TAG, "Network disconnect / UnknownHostException: ${e.message}")
                return AiInferenceResult.Failure(e, "عدم دسترسی به اینترنت")
            } catch (e: ConnectException) {
                Log.e(TAG, "Network connect failure: ${e.message}")
                return AiInferenceResult.Failure(e, "عدم برقراری اتصال به سرور")
            } catch (e: SocketTimeoutException) {
                Log.e(TAG, "Socket timeout: ${e.message}")
                return AiInferenceResult.Timeout
            } catch (e: IOException) {
                Log.e(TAG, "I/O error during request: ${e.message}")
                return AiInferenceResult.Failure(e, e.localizedMessage)
            } catch (e: Exception) {
                Log.e(TAG, "Unexpected error: ${e.message}", e)
                return AiInferenceResult.Failure(e, e.localizedMessage)
            }
        }
    }

    /**
     * Ping test for checking API key validity and network connectivity directly.
     */
    suspend fun testConnection(apiKey: String): ConnectionTestResult {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank() || cleanKey == "your_api_key_here") {
            return ConnectionTestResult(
                isSuccess = false,
                statusCode = 0,
                latencyMs = 0L,
                message = "کلید API وارد نشده است.",
                modelUsed = primaryModel
            )
        }

        val testPrompt = "پاسخ را فقط با یک کلمه 'متصل' ارسال کن."
        val startTime = System.currentTimeMillis()
        val result = generateContent(apiKey = cleanKey, prompt = testPrompt, isStructuredJson = false)
        val elapsed = System.currentTimeMillis() - startTime

        return when (result) {
            is AiInferenceResult.Success -> ConnectionTestResult(
                isSuccess = true,
                statusCode = 200,
                latencyMs = elapsed,
                message = "اتصال به موتور Gemini با موفقیت برقرار شد. پاسخ دریافت شد: ${result.text.trim()}",
                modelUsed = primaryModel
            )
            is AiInferenceResult.HttpError -> ConnectionTestResult(
                isSuccess = false,
                statusCode = result.statusCode,
                latencyMs = elapsed,
                message = "خطا در برقراری ارتباط (کد ${result.statusCode}): ${result.errorMessage ?: result.rawBody}",
                modelUsed = primaryModel
            )
            is AiInferenceResult.Failure -> ConnectionTestResult(
                isSuccess = false,
                statusCode = -1,
                latencyMs = elapsed,
                message = "خطای شبکه یا سیستم: ${result.message ?: result.throwable.localizedMessage}",
                modelUsed = primaryModel
            )
            is AiInferenceResult.Timeout -> ConnectionTestResult(
                isSuccess = false,
                statusCode = -2,
                latencyMs = elapsed,
                message = "زمان انتظار برای پاسخ مدل منقضی شد (Timeout).",
                modelUsed = primaryModel
            )
            is AiInferenceResult.EmptyResponse -> ConnectionTestResult(
                isSuccess = false,
                statusCode = 200,
                latencyMs = elapsed,
                message = "پاسخ دریافتی از مدل خالی بود.",
                modelUsed = primaryModel
            )
            is AiInferenceResult.NotConfigured -> ConnectionTestResult(
                isSuccess = false,
                statusCode = 0,
                latencyMs = 0L,
                message = "کلید API تنظیم نشده است.",
                modelUsed = primaryModel
            )
        }
    }

    private fun buildRequestBody(prompt: String, isStructuredJson: Boolean): String {
        val root = JSONObject()
        val contentsArray = JSONArray()
        val contentObj = JSONObject()
        contentObj.put("role", "user")

        val partsArray = JSONArray()
        val partObj = JSONObject()
        partObj.put("text", prompt)
        partsArray.put(partObj)
        contentObj.put("parts", partsArray)
        contentsArray.put(contentObj)
        root.put("contents", contentsArray)

        val genConfig = JSONObject()
        if (isStructuredJson) {
            genConfig.put("temperature", 0.1)
            genConfig.put("responseMimeType", "application/json")
        } else {
            genConfig.put("temperature", 0.65)
        }
        root.put("generationConfig", genConfig)

        return root.toString()
    }

    private fun extractTextFromGeminiResponse(rawJson: String): String {
        return try {
            val json = JSONObject(rawJson)
            val candidates = json.optJSONArray("candidates") ?: return ""
            if (candidates.length() == 0) return ""
            val firstCandidate = candidates.optJSONObject(0) ?: return ""
            val content = firstCandidate.optJSONObject("content") ?: return ""
            val parts = content.optJSONArray("parts") ?: return ""
            if (parts.length() == 0) return ""
            parts.optJSONObject(0)?.optString("text", "").orEmpty()
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing Gemini response JSON", e)
            ""
        }
    }

    private fun extractErrorMessage(rawJson: String): String? {
        return try {
            val json = JSONObject(rawJson)
            val error = json.optJSONObject("error")
            error?.optString("message", null)
        } catch (_: Exception) {
            null
        }
    }
}
