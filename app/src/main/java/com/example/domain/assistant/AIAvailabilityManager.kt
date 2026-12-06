package com.example.domain.assistant

import com.example.utilities.ServiceAvailabilityProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AiAvailabilityStatus {
    AVAILABLE,
    OFFLINE,
    UNCONFIGURED,
    TEMPORARILY_UNAVAILABLE
}

data class AiAvailabilitySnapshot(
    val status: AiAvailabilityStatus,
    val isAvailable: Boolean,
    val reasonMessage: String? = null
)

/**
 * Monitors real-time AI engine readiness:
 * - When `localLlmEngine` is attached (100% offline LiteRT-LM mode), availability depends ONLY
 *   on local model installation & initialization status (NEVER blocked by lack of internet).
 * - Otherwise preserves network + provider readiness checks for standalone provider tests.
 */
class AIAvailabilityManager(
    private val networkAvailability: ServiceAvailabilityProvider,
    private val aiProvider: AIProvider,
    private val localLlmEngine: LocalLLMEngine? = null
) {
    @Volatile
    private var consecutiveFailures: Int = 0

    @Volatile
    private var lastFailureReason: String? = null

    private val _availabilityState = MutableStateFlow(computeSnapshot())
    val availabilityState: StateFlow<AiAvailabilitySnapshot> = _availabilityState.asStateFlow()

    fun refreshAvailability(): AiAvailabilitySnapshot {
        networkAvailability.refresh()
        consecutiveFailures = 0
        lastFailureReason = null
        val snapshot = computeSnapshot()
        _availabilityState.value = snapshot
        return snapshot
    }

    fun currentSnapshot(): AiAvailabilitySnapshot {
        val snapshot = computeSnapshot()
        _availabilityState.value = snapshot
        return snapshot
    }

    fun reportInferenceSuccess() {
        consecutiveFailures = 0
        lastFailureReason = null
        _availabilityState.value = computeSnapshot()
    }

    fun reportInferenceFailure(errorInfo: AssistantErrorInfo) {
        if (errorInfo.marksServiceUnavailable) {
            consecutiveFailures = if (!errorInfo.isRetryable) 3 else consecutiveFailures + 1
            lastFailureReason = errorInfo.persianMessage
        }
        _availabilityState.value = computeSnapshot()
    }

    private fun computeSnapshot(): AiAvailabilitySnapshot {
        val engine = localLlmEngine
        if (engine != null) {
            return when (engine.status) {
                ModelStatus.READY -> AiAvailabilitySnapshot(
                    status = AiAvailabilityStatus.AVAILABLE,
                    isAvailable = true,
                    reasonMessage = null
                )
                ModelStatus.LOADING -> AiAvailabilitySnapshot(
                    status = AiAvailabilityStatus.TEMPORARILY_UNAVAILABLE,
                    isAvailable = false,
                    reasonMessage = "موتور هوش مصنوعی آفلاین در حال بارگذاری است؛ لطفاً چند لحظه صبر کنید."
                )
                ModelStatus.ERROR -> AiAvailabilitySnapshot(
                    status = AiAvailabilityStatus.TEMPORARILY_UNAVAILABLE,
                    isAvailable = false,
                    reasonMessage = engine.errorMessage
                        ?: "خطا در آماده‌سازی موتور هوش مصنوعی آفلاین. از بخش «راه‌اندازی هوش مصنوعی آفلاین» وضعیت را بررسی کنید."
                )
                ModelStatus.NOT_INSTALLED -> AiAvailabilitySnapshot(
                    status = AiAvailabilityStatus.UNCONFIGURED,
                    isAvailable = false,
                    reasonMessage = "مدل هوش مصنوعی آفلاین (Gemma 4 E2B-it، حدود ۲.۵۹ گیگابایت) هنوز نصب و آماده نشده است. از دکمه «راه‌اندازی مدل» مدل را دریافت کنید."
                )
            }
        }

        val hasNetwork = networkAvailability.isAvailable.value
        if (!hasNetwork) {
            return AiAvailabilitySnapshot(
                status = AiAvailabilityStatus.OFFLINE,
                isAvailable = false,
                reasonMessage = "اتصال اینترنت برقرار نیست؛ ارسال پیام به موتور هوش مصنوعی موقتاً غیرفعال است."
            )
        }
        if (!aiProvider.isConfigured) {
            return AiAvailabilitySnapshot(
                status = AiAvailabilityStatus.UNCONFIGURED,
                isAvailable = false,
                reasonMessage = "سرویس هوش مصنوعی پیکربندی نشده است. لطفاً در منوی کشویی > راه‌اندازی هوش مصنوعی آفلاین یا تنظیمات، موتور را آماده کنید."
            )
        }
        if (consecutiveFailures >= 3) {
            return AiAvailabilitySnapshot(
                status = AiAvailabilityStatus.TEMPORARILY_UNAVAILABLE,
                isAvailable = false,
                reasonMessage = lastFailureReason
                    ?: "سرویس هوش مصنوعی موقتاً با خطا روبرو شد. لطفاً دوباره تلاش کنید."
            )
        }
        return AiAvailabilitySnapshot(
            status = AiAvailabilityStatus.AVAILABLE,
            isAvailable = true,
            reasonMessage = null
        )
    }
}
