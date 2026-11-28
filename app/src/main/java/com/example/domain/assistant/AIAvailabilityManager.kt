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
 * Monitors real-time AI engine readiness by combining:
 * 1. Device network availability
 * 2. AiProvider configuration status (FirebaseApp / AI Logic)
 * 3. Runtime consecutive failure circuit breaker
 */
class AIAvailabilityManager(
    private val networkAvailability: ServiceAvailabilityProvider,
    private val aiProvider: AiProvider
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
            consecutiveFailures += 1
            lastFailureReason = errorInfo.persianMessage
        }
        _availabilityState.value = computeSnapshot()
    }

    private fun computeSnapshot(): AiAvailabilitySnapshot {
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
                reasonMessage = "کلید API هوش مصنوعی تنظیم نشده است. لطفاً در منوی کشویی > تنظیمات، کلید Gemini API خود را وارد کنید."
            )
        }
        if (consecutiveFailures >= 3) {
            return AiAvailabilitySnapshot(
                status = AiAvailabilityStatus.TEMPORARILY_UNAVAILABLE,
                isAvailable = false,
                reasonMessage = lastFailureReason
                    ?: "سرویس هوش مصنوعی موقتاً با خطا روبرو شد. لطفاً اتصال را بررسی کرده و دکمه تلاش مجدد را بزنید."
            )
        }
        return AiAvailabilitySnapshot(
            status = AiAvailabilityStatus.AVAILABLE,
            isAvailable = true,
            reasonMessage = null
        )
    }
}
