package com.example.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.ui.theme.AccentThemePreset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "planyar_prefs")

enum class AssistantPersonality(
    val key: String,
    val persianLabel: String,
    val englishLabel: String,
    val subtitle: String,
    val toneInstruction: String
) {
    MOTIVATIONAL(
        key = "MOTIVATIONAL",
        persianLabel = "انگیزشی",
        englishLabel = "Motivational",
        subtitle = "گرم، امیدوارکننده و مشوق در پیشرفت",
        toneInstruction = "Use an encouraging, warm, action-oriented motivational tone while preserving every real number, date, and fact strictly accurately."
    ),
    POETIC(
        key = "POETIC",
        persianLabel = "شاعرانه",
        englishLabel = "Poetic",
        subtitle = "لطیف، الهام‌بخش و تصویرساز",
        toneInstruction = "Use an eloquent, gentle, mildly poetic literary tone while keeping all numbers, dates, tasks, and factual details 100% accurate and clear."
    ),
    HUMOROUS(
        key = "HUMOROUS",
        persianLabel = "شوخ‌طبع",
        englishLabel = "Humorous",
        subtitle = "دوستانه و با طنز سبک و دلنشین",
        toneInstruction = "Use a light, friendly, clever conversational humor without exaggerating or changing any factual numbers, tasks, or statuses."
    ),
    CONCISE(
        key = "CONCISE",
        persianLabel = "کوتاه و دقیق",
        englishLabel = "Concise",
        subtitle = "مستقیم، خلاصه و بدون حاشیه",
        toneInstruction = "Be ultra-concise, direct, structured, and crisp. Zero fluff while preserving complete factual accuracy."
    ),
    BOLD(
        key = "BOLD",
        persianLabel = "جسورانه",
        englishLabel = "Bold",
        subtitle = "قاطع، صریح و متمرکز بر نتیجه",
        toneInstruction = "Use a direct, decisive, bold coaching voice that challenges procrastination directly while staying strictly truthful to real data."
    );

    companion object {
        fun fromKey(key: String?): AssistantPersonality =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: MOTIVATIONAL
    }
}

data class UserPreferences(
    val onboardingCompleted: Boolean = false,
    val coachTourDismissed: Boolean = false,
    val coachStepIndex: Int = 0,
    val userName: String = "کاربر همراه تک1",
    val userBio: String = "برنامه‌ریزی آرام و پیوسته",
    val accentThemeKey: String = AccentThemePreset.PURPLE_PINK.key,
    val assistantPersonalityKey: String = AssistantPersonality.MOTIVATIONAL.key,
    val notificationsEnabled: Boolean = true,
    val dailySummaryEnabled: Boolean = false,
    val dailySummaryHour: Int = 20,
    val dailySummaryMinute: Int = 0,
    val usePersianDigits: Boolean = true,
    val firstLaunchTimestamp: Long = 0L,
    val reviewReminderScheduled: Boolean = false,
    val reviewDialogShown: Boolean = false,
    val aiProviderId: String = "TAK1_PROXY_GROQ",
    val aiModelName: String = "llama-3.3-70b-versatile",
    val fallbackAiProviderId: String = "NONE",
    val fallbackAiModelName: String = "",
    val backendProxyUrl: String = "",
    val openAiCompatBaseUrl: String = ""
)

class UserPreferencesRepository(private val context: Context) {

    private object Keys {
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        val COACH_TOUR_DISMISSED = booleanPreferencesKey("coach_tour_dismissed")
        val COACH_STEP_INDEX = intPreferencesKey("coach_step_index")
        val USER_NAME = stringPreferencesKey("user_name")
        val USER_BIO = stringPreferencesKey("user_bio")
        val ACCENT_THEME_KEY = stringPreferencesKey("accent_theme_key")
        val ASSISTANT_PERSONALITY_KEY = stringPreferencesKey("assistant_personality_key")
        val NOTIFICATIONS_ENABLED = booleanPreferencesKey("notifications_enabled")
        val DAILY_SUMMARY_ENABLED = booleanPreferencesKey("daily_summary_enabled")
        val DAILY_SUMMARY_HOUR = intPreferencesKey("daily_summary_hour")
        val DAILY_SUMMARY_MINUTE = intPreferencesKey("daily_summary_minute")
        val USE_PERSIAN_DIGITS = booleanPreferencesKey("use_persian_digits")
        val FIRST_LAUNCH_TIMESTAMP = longPreferencesKey("first_launch_timestamp")
        val REVIEW_REMINDER_SCHEDULED = booleanPreferencesKey("review_reminder_scheduled")
        val REVIEW_DIALOG_SHOWN = booleanPreferencesKey("review_dialog_shown")
        val AI_PROVIDER_ID = stringPreferencesKey("ai_provider_id")
        val AI_MODEL_NAME = stringPreferencesKey("ai_model_name")
        val FALLBACK_AI_PROVIDER_ID = stringPreferencesKey("fallback_ai_provider_id")
        val FALLBACK_AI_MODEL_NAME = stringPreferencesKey("fallback_ai_model_name")
        val BACKEND_PROXY_URL = stringPreferencesKey("backend_proxy_url")
        val OPENAI_COMPAT_BASE_URL = stringPreferencesKey("openai_compat_base_url")
    }

    val preferencesFlow: Flow<UserPreferences> = context.dataStore.data.map { prefs ->
        UserPreferences(
            onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
            coachTourDismissed = prefs[Keys.COACH_TOUR_DISMISSED] ?: false,
            coachStepIndex = prefs[Keys.COACH_STEP_INDEX] ?: 0,
            userName = prefs[Keys.USER_NAME] ?: "کاربر همراه تک1",
            userBio = prefs[Keys.USER_BIO] ?: "برنامه‌ریزی آرام و پیوسته",
            accentThemeKey = prefs[Keys.ACCENT_THEME_KEY] ?: AccentThemePreset.PURPLE_PINK.key,
            assistantPersonalityKey = prefs[Keys.ASSISTANT_PERSONALITY_KEY] ?: AssistantPersonality.MOTIVATIONAL.key,
            notificationsEnabled = prefs[Keys.NOTIFICATIONS_ENABLED] ?: true,
            dailySummaryEnabled = prefs[Keys.DAILY_SUMMARY_ENABLED] ?: false,
            dailySummaryHour = prefs[Keys.DAILY_SUMMARY_HOUR] ?: 20,
            dailySummaryMinute = prefs[Keys.DAILY_SUMMARY_MINUTE] ?: 0,
            usePersianDigits = prefs[Keys.USE_PERSIAN_DIGITS] ?: true,
            firstLaunchTimestamp = prefs[Keys.FIRST_LAUNCH_TIMESTAMP] ?: 0L,
            reviewReminderScheduled = prefs[Keys.REVIEW_REMINDER_SCHEDULED] ?: false,
            reviewDialogShown = prefs[Keys.REVIEW_DIALOG_SHOWN] ?: false,
            aiProviderId = prefs[Keys.AI_PROVIDER_ID] ?: "TAK1_PROXY_GROQ",
            aiModelName = prefs[Keys.AI_MODEL_NAME] ?: "llama-3.3-70b-versatile",
            fallbackAiProviderId = prefs[Keys.FALLBACK_AI_PROVIDER_ID] ?: "NONE",
            fallbackAiModelName = prefs[Keys.FALLBACK_AI_MODEL_NAME] ?: "",
            backendProxyUrl = prefs[Keys.BACKEND_PROXY_URL] ?: "",
            openAiCompatBaseUrl = prefs[Keys.OPENAI_COMPAT_BASE_URL] ?: ""
        )
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.dataStore.edit { it[Keys.ONBOARDING_COMPLETED] = completed }
    }

    suspend fun setCoachTourDismissed(dismissed: Boolean) {
        context.dataStore.edit { it[Keys.COACH_TOUR_DISMISSED] = dismissed }
    }

    suspend fun setCoachStepIndex(step: Int) {
        context.dataStore.edit { it[Keys.COACH_STEP_INDEX] = step }
    }

    suspend fun updateProfile(name: String, bio: String) {
        context.dataStore.edit {
            it[Keys.USER_NAME] = name.trim().ifEmpty { "کاربر همراه تک1" }
            it[Keys.USER_BIO] = bio.trim()
        }
    }

    suspend fun setAccentTheme(key: String) {
        context.dataStore.edit { it[Keys.ACCENT_THEME_KEY] = key }
    }

    suspend fun setAssistantPersonality(personalityKey: String) {
        val valid = AssistantPersonality.fromKey(personalityKey).key
        context.dataStore.edit { it[Keys.ASSISTANT_PERSONALITY_KEY] = valid }
    }

    suspend fun setNotificationsEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.NOTIFICATIONS_ENABLED] = enabled }
    }

    suspend fun setDailySummaryReminder(enabled: Boolean, hour: Int, minute: Int) {
        context.dataStore.edit {
            it[Keys.DAILY_SUMMARY_ENABLED] = enabled
            it[Keys.DAILY_SUMMARY_HOUR] = hour
            it[Keys.DAILY_SUMMARY_MINUTE] = minute
        }
    }

    suspend fun setUsePersianDigits(enabled: Boolean) {
        context.dataStore.edit { it[Keys.USE_PERSIAN_DIGITS] = enabled }
    }

    suspend fun recordFirstLaunchIfNeeded(): Long {
        var ts = 0L
        context.dataStore.edit { prefs ->
            val existing = prefs[Keys.FIRST_LAUNCH_TIMESTAMP] ?: 0L
            if (existing == 0L) {
                ts = System.currentTimeMillis()
                prefs[Keys.FIRST_LAUNCH_TIMESTAMP] = ts
            } else {
                ts = existing
            }
        }
        return ts
    }

    suspend fun setReviewReminderScheduled(scheduled: Boolean) {
        context.dataStore.edit { it[Keys.REVIEW_REMINDER_SCHEDULED] = scheduled }
    }

    suspend fun setReviewDialogShown(shown: Boolean) {
        context.dataStore.edit { it[Keys.REVIEW_DIALOG_SHOWN] = shown }
    }

    suspend fun setAiConfiguration(
        providerId: String,
        modelName: String,
        fallbackProviderId: String,
        fallbackModelName: String,
        backendProxyUrl: String,
        openAiCompatBaseUrl: String
    ) {
        context.dataStore.edit { prefs ->
            prefs[Keys.AI_PROVIDER_ID] = providerId.trim().ifBlank { "TAK1_PROXY_GROQ" }
            prefs[Keys.AI_MODEL_NAME] = modelName.trim()
            prefs[Keys.FALLBACK_AI_PROVIDER_ID] = fallbackProviderId.trim().ifBlank { "NONE" }
            prefs[Keys.FALLBACK_AI_MODEL_NAME] = fallbackModelName.trim()
            prefs[Keys.BACKEND_PROXY_URL] = backendProxyUrl.trim().trimEnd('/')
            prefs[Keys.OPENAI_COMPAT_BASE_URL] = openAiCompatBaseUrl.trim().trimEnd('/')
            prefs.remove(stringPreferencesKey("custom_gemini_api_key"))
        }
    }
}
