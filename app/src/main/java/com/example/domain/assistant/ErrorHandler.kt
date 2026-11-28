package com.example.domain.assistant

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

enum class AssistantErrorCode {
    OFFLINE,
    UNCONFIGURED,
    TIMEOUT,
    NETWORK_ERROR,
    BAD_REQUEST,        // 400
    INVALID_KEY,        // 401
    FORBIDDEN,          // 403
    MODEL_NOT_FOUND,    // 404
    QUOTA_EXCEEDED,     // 429
    SERVER_ERROR,       // 500..599
    EMPTY_RESPONSE,
    SERVER_OR_QUOTA,    // retained for backwards compatibility
    UNKNOWN
}

data class AssistantErrorInfo(
    val code: AssistantErrorCode,
    val persianMessage: String,
    val englishMessage: String,
    val isRetryable: Boolean,
    val marksServiceUnavailable: Boolean
)

/**
 * Centralized ErrorHandler converting inference results, HTTP status codes, and exceptions
 * into structured, honest, localized error states with precise guidance.
 */
class ErrorHandler {

    fun mapInferenceResult(result: AiInferenceResult, providerName: String): AssistantErrorInfo =
        when (result) {
            is AiInferenceResult.NotConfigured -> AssistantErrorInfo(
                code = AssistantErrorCode.UNCONFIGURED,
                persianMessage = "کلید API سرویس هوش مصنوعی تنظیم نشده است. لطفاً در منوی کشویی > تنظیمات، کلید Gemini API خود را وارد کنید.",
                englishMessage = "Gemini API key is not configured. Please enter your API key in Settings or configure GEMINI_API_KEY.",
                isRetryable = false,
                marksServiceUnavailable = true
            )

            is AiInferenceResult.Timeout -> AssistantErrorInfo(
                code = AssistantErrorCode.TIMEOUT,
                persianMessage = "پاسخ‌گویی سرویس هوش مصنوعی بیش از حد معمول طول کشید (Timeout). لطفاً دوباره تلاش کنید.",
                englishMessage = "The AI service timed out. Please retry.",
                isRetryable = true,
                marksServiceUnavailable = false
            )

            is AiInferenceResult.EmptyResponse -> AssistantErrorInfo(
                code = AssistantErrorCode.EMPTY_RESPONSE,
                persianMessage = "پاسخ معتبری از مدل هوش مصنوعی دریافت نشد. لطفاً دوباره تلاش کنید.",
                englishMessage = "No valid response was returned by the AI model. Please try again.",
                isRetryable = true,
                marksServiceUnavailable = false
            )

            is AiInferenceResult.HttpError -> mapHttpStatusCode(result.statusCode, result.errorMessage ?: result.rawBody)

            is AiInferenceResult.Failure -> mapException(result.throwable)

            is AiInferenceResult.Success -> AssistantErrorInfo(
                code = AssistantErrorCode.UNKNOWN,
                persianMessage = "خطای غیرمنتظره در پردازش پاسخ.",
                englishMessage = "Unexpected response error.",
                isRetryable = true,
                marksServiceUnavailable = false
            )
        }

    fun mapHttpStatusCode(code: Int, rawBody: String?): AssistantErrorInfo {
        val bodyLower = rawBody.orEmpty().lowercase()
        return when (code) {
            400 -> AssistantErrorInfo(
                code = AssistantErrorCode.BAD_REQUEST,
                persianMessage = "پارامترهای درخواست برای مدل نامعتبر است (کد ۴۰۰).",
                englishMessage = "Invalid argument or model parameters (HTTP 400).",
                isRetryable = false,
                marksServiceUnavailable = false
            )

            401 -> AssistantErrorInfo(
                code = AssistantErrorCode.INVALID_KEY,
                persianMessage = "کلید API نامعتبر است یا منقضی شده است (خطای ۴۰۱). لطفاً در بخش تنظیمات یا پنل Secrets کلید معتبر وارد کنید.",
                englishMessage = "Invalid or expired API Key (HTTP 401). Please verify your key.",
                isRetryable = false,
                marksServiceUnavailable = true
            )

            403 -> AssistantErrorInfo(
                code = AssistantErrorCode.FORBIDDEN,
                persianMessage = if (bodyLower.contains("app check")) {
                    "احراز هویت برنامه (App Check) توسط گوگل رد شد (خطای ۴۰۳). برای استفاده مستقیم می‌توانید کلید API شخصی در تنظیمات وارد کنید."
                } else {
                    "دسترسی به سرویس هوش مصنوعی رد شد (خطای ۴۰۳). بررسی کنید دسترسی API برای این کلید فعال باشد."
                },
                englishMessage = "Access forbidden by AI service (HTTP 403).",
                isRetryable = false,
                marksServiceUnavailable = true
            )

            404 -> AssistantErrorInfo(
                code = AssistantErrorCode.MODEL_NOT_FOUND,
                persianMessage = "مدل یا آدرس سرویس هوش مصنوعی یافت نشد (خطای ۴۰۴).",
                englishMessage = "AI model or endpoint not found (HTTP 404).",
                isRetryable = false,
                marksServiceUnavailable = false
            )

            429 -> AssistantErrorInfo(
                code = AssistantErrorCode.QUOTA_EXCEEDED,
                persianMessage = "سهمیه درخواست‌های مدل پر شده است یا محدودیت نرخ فراخوانی اعمال شد (خطای ۴۲۹). لطفاً کمی بعد تلاش کنید یا از کلید API دیگری استفاده نمایید.",
                englishMessage = "Rate limit or quota exceeded (HTTP 429). Please retry later.",
                isRetryable = true,
                marksServiceUnavailable = false
            )

            in 500..599 -> AssistantErrorInfo(
                code = AssistantErrorCode.SERVER_ERROR,
                persianMessage = "سرور ابری هوش مصنوعی موقتاً با مشکل روبرو است (کد $code). لطفاً کمی بعد دوباره تلاش کنید.",
                englishMessage = "AI service server error (HTTP $code). Please try again shortly.",
                isRetryable = true,
                marksServiceUnavailable = false
            )

            else -> AssistantErrorInfo(
                code = AssistantErrorCode.UNKNOWN,
                persianMessage = "پاسخ ناموفق از سرویس هوش مصنوعی (کد $code).",
                englishMessage = "AI service returned status code $code.",
                isRetryable = true,
                marksServiceUnavailable = false
            )
        }
    }

    fun mapUnavailable(snapshot: AiAvailabilitySnapshot): AssistantErrorInfo {
        return when (snapshot.status) {
            AiAvailabilityStatus.OFFLINE -> AssistantErrorInfo(
                code = AssistantErrorCode.OFFLINE,
                persianMessage = snapshot.reasonMessage
                    ?: "سرویس هوش مصنوعی در حال حاضر در دسترس نیست (اتصال اینترنت برقرار نیست). لطفاً پس از برقراری اتصال دوباره تلاش کنید.",
                englishMessage = "The AI service is currently unavailable because there is no internet connection.",
                isRetryable = true,
                marksServiceUnavailable = true
            )

            AiAvailabilityStatus.UNCONFIGURED -> AssistantErrorInfo(
                code = AssistantErrorCode.UNCONFIGURED,
                persianMessage = snapshot.reasonMessage
                    ?: "سرویس هوش مصنوعی در این محیط پیکربندی نشده است. لطفاً کلید API را در تنظیمات وارد کنید.",
                englishMessage = "The AI service is not configured in this environment.",
                isRetryable = false,
                marksServiceUnavailable = true
            )

            AiAvailabilityStatus.TEMPORARILY_UNAVAILABLE -> AssistantErrorInfo(
                code = AssistantErrorCode.SERVER_OR_QUOTA,
                persianMessage = snapshot.reasonMessage
                    ?: "موتور هوش مصنوعی موقتاً در دسترس نیست. لطفاً وضعیت اتصال را بررسی کرده و تلاش مجدد بزنید.",
                englishMessage = "The AI service is temporarily unavailable. Please retry.",
                isRetryable = true,
                marksServiceUnavailable = true
            )

            AiAvailabilityStatus.AVAILABLE -> AssistantErrorInfo(
                code = AssistantErrorCode.UNKNOWN,
                persianMessage = "سرویس هوش مصنوعی آماده است.",
                englishMessage = "AI service is available.",
                isRetryable = false,
                marksServiceUnavailable = false
            )
        }
    }

    fun mapException(throwable: Throwable): AssistantErrorInfo {
        val msg = throwable.message.orEmpty().lowercase()
        return when {
            throwable is UnknownHostException || throwable is ConnectException || msg.contains("unable to resolve host") || msg.contains("no address associated with hostname") ->
                AssistantErrorInfo(
                    code = AssistantErrorCode.NETWORK_ERROR,
                    persianMessage = "خطا در اتصال به اینترنت. لطفاً ارتباط شبکه دستگاه خود را بررسی کنید.",
                    englishMessage = "Network error. Please check your internet connection.",
                    isRetryable = true,
                    marksServiceUnavailable = true
                )

            throwable is SocketTimeoutException || msg.contains("timeout") ->
                AssistantErrorInfo(
                    code = AssistantErrorCode.TIMEOUT,
                    persianMessage = "زمان انتظار برای دریافت پاسخ به پایان رسید (Timeout). لطفاً دوباره تلاش کنید.",
                    englishMessage = "Request timed out. Please retry.",
                    isRetryable = true,
                    marksServiceUnavailable = false
                )

            msg.contains("401") || msg.contains("unauthorized") || msg.contains("api_key_invalid") ->
                mapHttpStatusCode(401, msg)

            msg.contains("400") || msg.contains("bad request") || msg.contains("invalid_argument") ->
                mapHttpStatusCode(400, msg)

            msg.contains("404") || msg.contains("not found") ->
                mapHttpStatusCode(404, msg)

            msg.contains("429") || msg.contains("quota") || msg.contains("resource_exhausted") || msg.contains("rate limit") ->
                mapHttpStatusCode(429, msg)

            msg.contains("403") || msg.contains("app check") || msg.contains("permission_denied") || msg.contains("forbidden") ->
                mapHttpStatusCode(403, msg)

            msg.contains("500") || msg.contains("502") || msg.contains("503") || msg.contains("504") || msg.contains("internal server error") ->
                mapHttpStatusCode(500, msg)

            throwable is IOException || msg.contains("network") ->
                AssistantErrorInfo(
                    code = AssistantErrorCode.NETWORK_ERROR,
                    persianMessage = "خطای ارتباط با شبکه هنگام ارتباط با هوش مصنوعی. پیام شما حفظ شده است؛ لطفاً دوباره تلاش کنید.",
                    englishMessage = "Network error while contacting the AI service. Please retry.",
                    isRetryable = true,
                    marksServiceUnavailable = true
                )

            else -> AssistantErrorInfo(
                code = AssistantErrorCode.UNKNOWN,
                persianMessage = "در حال حاضر امکان دریافت پاسخ از سرویس هوش مصنوعی وجود ندارد. لطفاً دوباره تلاش کنید.",
                englishMessage = "Could not reach the AI service right now. Please try again.",
                isRetryable = true,
                marksServiceUnavailable = false
            )
        }
    }
}
