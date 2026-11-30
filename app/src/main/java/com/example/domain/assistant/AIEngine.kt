package com.example.domain.assistant

import android.util.Log
import kotlinx.coroutines.CancellationException

private const val TAG = "AIEngine"

sealed interface AiExecutionResult {
    data class Success(val text: String) : AiExecutionResult
    data class Failure(val errorInfo: AssistantErrorInfo) : AiExecutionResult
}

/**
 * Dedicated AIEngine responsible for executing model requests via AiProvider,
 * integrating with AIAvailabilityManager and ErrorHandler.
 */
class AIEngine(
    private val aiProvider: AIProvider,
    private val availabilityManager: AIAvailabilityManager,
    private val errorHandler: ErrorHandler
) {
    val providerName: String get() = aiProvider.providerName
    val modelName: String get() = aiProvider.modelName
    val endpointUrl: String get() = aiProvider.endpointUrl
    val isConfigured: Boolean get() = aiProvider.isConfigured

    suspend fun detectStructuredIntent(prompt: String): String? {
        if (!aiProvider.isConfigured) return null
        return try {
            aiProvider.detectStructuredIntent(prompt)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Intent detection call failed: ${SecretRedactor.redact(e.message)}")
            null
        }
    }

    suspend fun generateReply(fullPrompt: String): AiExecutionResult {
        val snapshot = availabilityManager.currentSnapshot()
        if (!snapshot.isAvailable) {
            return AiExecutionResult.Failure(errorHandler.mapUnavailable(snapshot))
        }

        return try {
            handleProviderResult(aiProvider.generateReplyDetailed(fullPrompt))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "AIEngine failure: ${SecretRedactor.redact(e.message)}")
            val info = errorHandler.mapException(e)
            availabilityManager.reportInferenceFailure(info)
            AiExecutionResult.Failure(info)
        }
    }

    suspend fun generateReply(request: LiteRtPromptRequest): AiExecutionResult {
        val localProvider = aiProvider as? LocalLiteRtAiProvider
            ?: return generateReply(request.currentUserMessage)
        val snapshot = availabilityManager.currentSnapshot()
        if (!snapshot.isAvailable) {
            return AiExecutionResult.Failure(errorHandler.mapUnavailable(snapshot))
        }

        return try {
            handleProviderResult(localProvider.generateReplyDetailed(request))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "AIEngine failure: ${SecretRedactor.redact(e.message)}")
            val info = errorHandler.mapException(e)
            availabilityManager.reportInferenceFailure(info)
            AiExecutionResult.Failure(info)
        }
    }

    private fun handleProviderResult(result: AiInferenceResult): AiExecutionResult {
        return when (result) {
            is AiInferenceResult.Success -> {
                availabilityManager.reportInferenceSuccess()
                AiExecutionResult.Success(result.text)
            }
            else -> {
                val info = errorHandler.mapInferenceResult(result, aiProvider.providerName)
                availabilityManager.reportInferenceFailure(info)
                AiExecutionResult.Failure(info)
            }
        }
    }
}
