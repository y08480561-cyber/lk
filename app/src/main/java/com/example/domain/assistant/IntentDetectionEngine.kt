package com.example.domain.assistant

import android.util.Log
import com.example.data.local.entity.AssistantMessageEntity
import com.example.domain.assistant.action.PersianNumberAndDateParser
import com.example.utilities.JalaliCalendar
import com.example.utilities.PersianTextUtils
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

private const val TAG = "IntentDetectionEngine"

class IntentDetectionEngine(
    private val aiProvider: AIProvider = UnconfiguredAiProvider()
) {

    suspend fun detect(
        userMessage: String,
        lastAssistantText: String?,
        allowRemoteModel: Boolean,
        recentHistory: List<AssistantMessageEntity> = emptyList(),
        activeTopic: String = ""
    ): DetectedIntent {
        val trimmed = userMessage.trim()
        val normalized = normalizeColloquial(PersianTextUtils.toEnglishDigits(trimmed))
        val lang = detectLanguage(trimmed)

        if (isPureGreeting(normalized)) {
            return DetectedIntent(
                intentType = "GREETING",
                requiresTool = false,
                tool = null,
                detectedLanguage = lang
            )
        }

        // Explicit Persian idioms / opinion questions / general business conversations
        if (isGeneralConversationalIdiomOrOpinion(normalized)) {
            return DetectedIntent(
                intentType = "GENERAL_CHAT",
                requiresTool = false,
                tool = null,
                detectedLanguage = lang
            )
        }

        // Text summarization request (must NOT route to planner QUERY_SUMMARY)
        if (isTextSummarizationRequest(normalized)) {
            return DetectedIntent(
                intentType = "SUMMARIZATION",
                requiresTool = false,
                tool = null,
                detectedLanguage = lang
            )
        }

        // Explicit general knowledge / tech / definition questions must not be hijacked into planner CRUD
        if (isGeneralKnowledgeOrTechQuestion(normalized)) {
            return DetectedIntent(
                intentType = "GENERAL_CHAT",
                requiresTool = false,
                tool = null,
                detectedLanguage = lang
            )
        }

        // Check memory candidate statement (e.g., "ساعت ۱۱ می‌خوابم", "صبح‌ها آزادترم")
        detectMemoryCandidate(trimmed, normalized)?.let { (level, content) ->
            if (!hasPlannerActionCue(normalized, activeTopic, recentHistory)) {
                return DetectedIntent(
                    intentType = "MEMORY_ACTION",
                    requiresTool = true,
                    tool = "SAVE_MEMORY",
                    isSensitive = true,
                    detectedLanguage = lang,
                    memoryCandidateLevel = level,
                    memoryCandidateContent = content
                )
            }
        }

        if (isCapabilityQuestionWithoutDetails(normalized)) {
            return DetectedIntent(
                intentType = "PLANNING",
                requiresTool = false,
                tool = null,
                detectedLanguage = lang
            )
        }

        val hasPendingForm = lastAssistantText != null && (
            lastAssistantText.contains("عنوان هدف") ||
                lastAssistantText.contains("عنوان کار") ||
                lastAssistantText.contains("عنوان فعالیت") ||
                lastAssistantText.contains("نام عادت") ||
                lastAssistantText.contains("چک‌پوینت صبحگاهی") ||
                lastAssistantText.contains("مرور پایان روز")
            )

        if (!hasPendingForm && !hasPlannerActionCue(normalized, activeTopic, recentHistory)) {
            return DetectedIntent(
                intentType = "GENERAL_CHAT",
                requiresTool = false,
                tool = null,
                detectedLanguage = lang
            )
        }

        val localCandidate = detectLocal(trimmed, normalized, lastAssistantText, lang, recentHistory, activeTopic)
        if (!allowRemoteModel || !aiProvider.isConfigured || aiProvider is LocalLiteRtAiProvider) {
            return localCandidate
        }

        val todayJalali = JalaliCalendar.formatEpochDayWithWeekday(JalaliCalendar.todayEpochDay())
        val recentContextText = recentHistory.takeLast(4).joinToString(" | ") {
            val role = if (it.isFromUser) "کاربر" else "دستیار"
            "$role: ${it.text.take(80)}"
        }.ifBlank { "ندارد" }

        return try {
            val prompt = """
                تحلیل دقیق نیت و استخراج پارامتر برای دستیار هوشمند (زبان فارسی و انگلیسی):
                تاریخ امروز: $todayJalali
                موضوع فعال گفتگو: ${activeTopic.ifBlank { "نامشخص" }}
                خلاصه پیام‌های اخیر: $recentContextText
                پیام قبلی دستیار: "${lastAssistantText ?: "ندارد"}"
                پیام کاربر (ممکن است محاوره‌ای یا دارای غلط املایی باشد): "$trimmed"

                قوانین:
                1. اگر کاربر فقط می‌پرسد می‌توانی هدف/کار/عادت ثبت کنی و هنوز عنوان مشخصی نداده، requiresTool=false و tool=NONE بگذار.
                2. اگر پیام درباره موضوعی غیر از برنامه‌ریزی شخصی اپ است (مثل ساخت فروشگاه اینترنتی، برنامه اجرایی پروژه یا کسب‌وکار، خلاصه‌سازی متن، تحلیل منطقی/ریاضی، ضرب‌المثل‌هایی مثل «سنگ روی یخ»)، حتماً requiresTool=false و tool=NONE بگذار.
                3. اگر در پیام قبلی از کاربر عنوان یا اطلاعات مرور صبحگاهی/شبانه خواسته شده و الان کاربر جزئیات را داده، ابزار متناسب را انتخاب کن.
                4. دستورات انگلیسی و فارسی هر دو پشتیبانی شوند؛ مثل:
                   - "Add exercise tomorrow at 8 AM." -> tool=CREATE_TASK, title="exercise", daysFromNow=1, time="08:00"
                   - "Move my unfinished tasks to tomorrow." -> tool=RESCHEDULE_PLAN, isSensitive=true
                   - "Show my highest priority tasks." -> tool=QUERY_HIGH_PRIORITY
                   - "Mark today's reading task as completed." -> tool=COMPLETE_TASK, title="reading"
                   - "مرور صبحگاهی" -> MORNING_REVIEW، "مرور شبانه" -> EVENING_REVIEW، "مرور هفتگی" -> WEEKLY_REVIEW
                   - "برنامه بلندمدت" -> LONG_TERM_PLAN، "اهداف عقب‌افتاده" -> CHECK_DELAYED_GOALS
                   - "ساعت ۸ یادآور آب خوردن بذار" -> tool=CREATE_REMINDER, title="آب خوردن", hour=8, minute=0
                   - "یادآورهای من را نشان بده" -> tool=LIST_REMINDERS
                   - "یادآور جلسه را حذف کن" -> tool=DELETE_REMINDER, title="جلسه", isSensitive=true
                5. برای حذف کار/هدف/عادت/یادآور یا جابجایی برنامه (DELETE_*, RESCHEDULE_PLAN, SAVE_MEMORY)، حتماً isSensitive=true بگذار.
                6. اگر کاربر ترجیح یا محدودیت زمانی شخصی گفت، memoryLevel و memoryContent را پر کن. اگر جستجو در حافظه خواست، tool=SEARCH_MEMORY و searchQuery را پر کن.
                7. زبان پاسخ را در language ('fa' یا 'en') مشخص کن.
            """.trimIndent()

            val jsonStr = aiProvider.detectStructuredIntent(prompt)
                ?: return detectLocal(trimmed, normalized, lastAssistantText, lang, recentHistory, activeTopic)

            val json = JSONObject(jsonStr)
            val requiresTool = json.optBoolean("requiresTool", false)
            val tool = json.optString("tool", "NONE").takeIf { it.isNotBlank() && it.uppercase() != "NONE" }
            val title = json.optString("title", "").trim()
            val isSensitive = json.optBoolean("isSensitive", false) ||
                (tool?.startsWith("DELETE_") == true || tool == "RESCHEDULE_PLAN" || tool == "SAVE_MEMORY")
            val detectedLang = json.optString("language", lang).ifBlank { lang }
            val memLevel = json.optString("memoryLevel", "").takeIf { it.isNotBlank() }
            val memContent = json.optString("memoryContent", "").takeIf { it.isNotBlank() }

            val isCreateWithoutTitle = tool in listOf("CREATE_GOAL", "CREATE_TASK", "CREATE_HABIT") && title.isBlank()
            val validTool = requiresTool && tool != null && !isCreateWithoutTitle

            DetectedIntent(
                intentType = json.optString("intentType", if (validTool) "PLANNING" else "GENERAL_CHAT"),
                requiresTool = validTool,
                tool = if (validTool) tool else null,
                parametersJson = jsonStr,
                isSensitive = isSensitive,
                detectedLanguage = detectedLang,
                memoryCandidateLevel = memLevel,
                memoryCandidateContent = memContent
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Remote intent failed, using local analyzer: ${SecretRedactor.redact(e.message)}")
            detectLocal(trimmed, normalized, lastAssistantText, lang, recentHistory, activeTopic)
        }
    }

    fun detectLocal(
        raw: String,
        normalizedInput: String = normalizeColloquial(PersianTextUtils.toEnglishDigits(raw.trim())),
        lastAssistantText: String? = null,
        lang: String = detectLanguage(raw),
        recentHistory: List<AssistantMessageEntity> = emptyList(),
        activeTopic: String = ""
    ): DetectedIntent {
        val s = normalizedInput
        val lower = s.lowercase()
        if (isPureGreeting(s)) return DetectedIntent("GREETING", false, null, detectedLanguage = lang)
        if (isGeneralConversationalIdiomOrOpinion(s)) return DetectedIntent("GENERAL_CHAT", false, null, detectedLanguage = lang)
        if (isTextSummarizationRequest(s)) return DetectedIntent("SUMMARIZATION", false, null, detectedLanguage = lang)
        if (isGeneralKnowledgeOrTechQuestion(s)) return DetectedIntent("GENERAL_CHAT", false, null, detectedLanguage = lang)
        if (isCapabilityQuestionWithoutDetails(s)) return DetectedIntent("PLANNING", false, null, detectedLanguage = lang)

        if (!lastAssistantText.isNullOrBlank()) {
            when {
                lastAssistantText.contains("عنوان هدف") ->
                    return DetectedIntent("GOAL_ACTION", true, "CREATE_GOAL", detectedLanguage = lang)
                lastAssistantText.contains("عنوان کار") || lastAssistantText.contains("عنوان فعالیت") ->
                    return DetectedIntent("TASK_ACTION", true, "CREATE_TASK", detectedLanguage = lang)
                lastAssistantText.contains("نام عادت") ->
                    return DetectedIntent("HABIT_ACTION", true, "CREATE_HABIT", detectedLanguage = lang)
                lastAssistantText.contains("چک‌پوینت صبحگاهی") ->
                    return DetectedIntent("MORNING_REVIEW", true, "MORNING_REVIEW", detectedLanguage = lang)
                lastAssistantText.contains("مرور پایان روز") ->
                    return DetectedIntent("EVENING_REVIEW", true, "EVENING_REVIEW", detectedLanguage = lang)
            }
        }

        // Guard: non-planner project/business execution plans must NOT trigger DAILY_PLAN
        if (isNonPlannerProjectContext(s, activeTopic, recentHistory)) {
            return DetectedIntent("GENERAL_CHAT", false, null, detectedLanguage = lang)
        }

        val hasDeleteVerb = s.contains("حذف") || s.contains("پاک کن") || lower.contains("delete") || lower.contains("remove")
        val hasTaskEntity = s.contains("کار") || s.contains("وظیفه") || s.contains("فعالیت") || s.contains("تسک") ||
            s.contains("برنامه") || lower.contains("task") || lower.contains("todo")
        val hasCompletionVerb = s.contains("تیک بزن") || s.contains("انجام دادم") || s.contains("انجام شد") ||
            s.contains("تکمیل شد") || (lower.contains("mark") && (lower.contains("completed") || lower.contains("done"))) ||
            (lower.contains("complete") && (lower.contains("task") || lower.contains("habit")))
        val hasTaskCompletionSubject = s.contains("تیک بزن") || hasTaskEntity || s.contains("تمرین") ||
            s.contains("مطالعه") || lower.contains("reading")

        return when {
            // Session history clearing (sensitive, confirmation required)
            (s.contains("تاریخچه") || s.contains("پیام ها") || s.contains("پیام‌ها")) &&
                (s.contains("پاک") || s.contains("حذف")) &&
                (s.contains("گفتگو") || s.contains("چت") || s.contains("جلسه") || s.contains("مکالمه")) ->
                DetectedIntent("MEMORY_ACTION", true, "CLEAR_SESSION_HISTORY", isSensitive = true, detectedLanguage = lang)

            hasDeleteVerb && (s.contains("یادآور") || lower.contains("reminder")) ->
                DetectedIntent("REMINDER_ACTION", true, "DELETE_REMINDER", isSensitive = true, detectedLanguage = lang)
            hasDeleteVerb && (s.contains("هدف") || lower.contains("goal")) ->
                DetectedIntent("GOAL_ACTION", true, "DELETE_GOAL", isSensitive = true, detectedLanguage = lang)
            hasDeleteVerb && (s.contains("عادت") || lower.contains("habit")) ->
                DetectedIntent("HABIT_ACTION", true, "DELETE_HABIT", isSensitive = true, detectedLanguage = lang)
            hasDeleteVerb && (s.contains("روتین") || lower.contains("routine")) ->
                DetectedIntent("ROUTINE_ACTION", true, "DELETE_ROUTINE", isSensitive = true, detectedLanguage = lang)
            hasDeleteVerb && (s.contains("یادداشت") || lower.contains("note")) ->
                DetectedIntent("NOTE_ACTION", true, "DELETE_NOTE", isSensitive = true, detectedLanguage = lang)
            hasDeleteVerb && hasTaskEntity ->
                DetectedIntent("TASK_ACTION", true, "DELETE_TASK", isSensitive = true, detectedLanguage = lang)

            (s.contains("لیست یادآور") || s.contains("یادآورها") || s.contains("چه یادآور") || lower.contains("list reminder") || lower.contains("my reminders")) ->
                DetectedIntent("REMINDER_ACTION", true, "LIST_REMINDERS", detectedLanguage = lang)
            (s.contains("تغییر") || s.contains("ویرایش")) && (s.contains("یادآور") || lower.contains("reminder")) ->
                DetectedIntent("REMINDER_ACTION", true, "UPDATE_REMINDER", detectedLanguage = lang)
            isPureReminderCreationRequest(s, lower) ->
                DetectedIntent("REMINDER_ACTION", true, "CREATE_REMINDER", detectedLanguage = lang)

            s.contains("مرور صبح") || s.contains("چک‌پوینت صبح") || lower.contains("morning review") || lower.contains("morning checkpoint") ->
                DetectedIntent("MORNING_REVIEW", true, "MORNING_REVIEW", detectedLanguage = lang)
            s.contains("مرور شب") || s.contains("گزارش پایان روز") || s.contains("مرور پایان روز") || lower.contains("evening review") || lower.contains("daily review") ->
                DetectedIntent("EVENING_REVIEW", true, "EVENING_REVIEW", detectedLanguage = lang)
            s.contains("مرور هفت") || (s.contains("گزارش") && s.contains("هفته")) || lower.contains("weekly review") || lower.contains("weekly report") ->
                DetectedIntent("WEEKLY_REVIEW", true, "WEEKLY_REVIEW", detectedLanguage = lang)

            // Dashboard Stats & Categories
            (s.contains("آمار") && (s.contains("داشبورد") || s.contains("کلی") || s.contains("من") || s.contains("عملکرد") || s.contains("چطوره"))) ||
                lower.contains("dashboard stats") ->
                DetectedIntent("STATS_QUERY", true, "GET_DASHBOARD_STATS", detectedLanguage = lang)
            (s.contains("دسته بندی") || s.contains("دسته‌بندی")) && (s.contains("نشون") || s.contains("لیست") || s.contains("نمایش") || s.contains("بگو")) ->
                DetectedIntent("CATEGORY_QUERY", true, "LIST_CATEGORIES", detectedLanguage = lang)

            // Profile & Safe Settings
            ((s.contains("اسم") || s.contains("نام") || s.contains("پروفایل")) && (s.contains("بذار") || s.contains("بگذار") || s.contains("تغییر") || s.contains("ویرایش"))) ->
                DetectedIntent("PROFILE_ACTION", true, "UPDATE_USER_PROFILE", detectedLanguage = lang)
            (s.contains("پروفایل") && (s.contains("نشون") || s.contains("چیه") || s.contains("بگو"))) ->
                DetectedIntent("PROFILE_ACTION", true, "GET_USER_PROFILE", detectedLanguage = lang)
            ((s.contains("اعداد فارسی") || s.contains("ارقام فارسی") || s.contains("تنظیمات") || s.contains("شخصیت دستیار") || s.contains("لحن دستیار")) &&
                (s.contains("فعال") || s.contains("غیرفعال") || s.contains("خاموش") || s.contains("تغییر") || s.contains("بذار"))) ->
                DetectedIntent("SETTINGS_ACTION", true, "UPDATE_APP_SETTINGS", detectedLanguage = lang)
            (s.contains("تنظیمات") && (s.contains("نشون") || s.contains("چیه") || s.contains("وضعیت"))) ->
                DetectedIntent("SETTINGS_ACTION", true, "GET_APP_SETTINGS", detectedLanguage = lang)

            // Notes
            (s.contains("یادداشت") || lower.contains("note")) &&
                (s.contains("بگرد") || s.contains("جستجو") || s.contains("پیدا") || lower.contains("search")) ->
                DetectedIntent("NOTE_ACTION", true, "SEARCH_NOTES", detectedLanguage = lang)
            (s.contains("یادداشت") || lower.contains("notes")) &&
                (s.contains("نشون") || s.contains("نشان") || s.contains("لیست") || s.contains("چیا") || s.contains("بگو") || lower.contains("list")) ->
                DetectedIntent("NOTE_ACTION", true, "LIST_NOTES", detectedLanguage = lang)
            (s.contains("یادداشت") && (s.contains("ویرایش") || s.contains("تغییر"))) ->
                DetectedIntent("NOTE_ACTION", true, "EDIT_NOTE", detectedLanguage = lang)
            (s.contains("یادداشت") || s.contains("برای بعد نگه دار") || s.contains("به عنوان یادداشت") || lower.contains("create note")) ->
                DetectedIntent("NOTE_ACTION", true, "CREATE_NOTE", detectedLanguage = lang)

            // Routines
            (s.contains("روتین") || lower.contains("routine")) &&
                (s.contains("انجام") || s.contains("تیک") || s.contains("تکمیل")) ->
                DetectedIntent("ROUTINE_ACTION", true, "COMPLETE_ROUTINE_STEP", detectedLanguage = lang)
            (s.contains("روتین") || lower.contains("routine")) &&
                (s.contains("بساز") || s.contains("ثبت") || s.contains("ایجاد") || s.contains("جدید") || s.contains("اضافه")) ->
                DetectedIntent("ROUTINE_ACTION", true, "CREATE_ROUTINE", detectedLanguage = lang)
            (s.contains("روتین") || lower.contains("routine")) ->
                DetectedIntent("ROUTINE_ACTION", true, "LIST_ROUTINES", detectedLanguage = lang)

            // Goals full operations (ordered from specific -> general)
            (s.contains("هدف") || lower.contains("goal")) &&
                (s.contains("عقب") || s.contains("تأخیر") || s.contains("تاخیر")) || lower.contains("delayed goal") ->
                DetectedIntent("GOAL_ACTION", true, "CHECK_DELAYED_GOALS", detectedLanguage = lang)

            (s.contains("هدف") || lower.contains("goal")) &&
                (s.contains("جستجو") || s.contains("بگرد") || s.contains("پیدا")) ->
                DetectedIntent("GOAL_ACTION", true, "SEARCH_GOALS", detectedLanguage = lang)

            (s.contains("تقسیم") || s.contains("خرد کن") || s.contains("مراحل هدف") || lower.contains("split goal")) &&
                (s.contains("هدف") || lower.contains("goal")) ->
                DetectedIntent("GOAL_ACTION", true, "SPLIT_GOAL", detectedLanguage = lang)

            (s.contains("هدف") || lower.contains("goal")) &&
                (s.contains("خلاصه") || s.contains("وضعیت کلی")) ->
                DetectedIntent("GOAL_ACTION", true, "SUMMARIZE_GOALS", detectedLanguage = lang)

            (s.contains("هدف") || lower.contains("goal")) &&
                (s.contains("تکمیل") || s.contains("کامل شد") || s.contains("انجام شد") || s.contains("رسیدم")) ->
                DetectedIntent("GOAL_ACTION", true, "COMPLETE_GOAL", detectedLanguage = lang)

            (s.contains("هدف") || activeTopic.contains("هدف") || hasRecentGoalContext(recentHistory)) &&
                ((s.contains("اضافه کن") && PersianNumberAndDateParser.parseNumericTarget(raw) != null) ||
                    ((s.contains("پیشرفت") || s.contains("پس انداز") || s.contains("پس‌انداز")) &&
                        (s.contains("ثبت کن") || s.contains("کردم") || s.contains("برسون") || s.contains("درصد")))) &&
                !PersianNumberAndDateParser.isExplicitGoalSaveCommand(raw) ->
                DetectedIntent("GOAL_ACTION", true, "UPDATE_GOAL_PROGRESS", detectedLanguage = lang)

            (s.contains("هدف") || activeTopic.contains("هدف") || hasRecentGoalContext(recentHistory)) &&
                (s.contains("تغییر بده") || s.contains("تغییر کن") || s.contains("ویرایش") ||
                    s.contains("عوض کن") || s.contains("تمدید") || s.contains("به ") && s.contains("تغییر")) &&
                !s.contains("یادآور") && !hasTaskEntity ->
                DetectedIntent("GOAL_ACTION", true, "UPDATE_GOAL", detectedLanguage = lang)

            isGoalListRequest(s, lower) ->
                DetectedIntent("GOAL_ACTION", true, "LIST_GOALS", detectedLanguage = lang)

            isGoalDetailFollowUp(s, activeTopic, recentHistory) ->
                DetectedIntent("GOAL_ACTION", true, "GET_GOAL_DETAIL", detectedLanguage = lang)

            hasGoalCreationCue(raw, s, lower) ->
                DetectedIntent("GOAL_ACTION", true, "CREATE_GOAL", detectedLanguage = lang)

            (s.contains("اولویت") && (s.contains("بالا") || s.contains("مهم"))) ||
                lower.contains("highest priority") || lower.contains("high priority") || lower.contains("priority tasks") ->
                DetectedIntent("TASK_ACTION", true, "QUERY_HIGH_PRIORITY", detectedLanguage = lang)

            (s.contains("حافظه") && !s.contains("رم") && !s.contains("کامپیوتر") && !s.contains("گوشی") &&
                (s.contains("بگرد") || s.contains("جستجو") || s.contains("پیدا") || s.contains("چی یادت"))) ||
                lower.contains("search memory") || lower.contains("what do you remember") ->
                DetectedIntent("MEMORY_ACTION", true, "SEARCH_MEMORY", detectedLanguage = lang)

            s.contains("برنامه بلندمدت") || s.contains("بلند مدت") || lower.contains("long term plan") || lower.contains("long-term plan") ->
                DetectedIntent("PLANNING", true, "LONG_TERM_PLAN", detectedLanguage = lang)

            s.contains("جابجا") || s.contains("دوباره تنظیم") ||
                (s.contains("وقت ندارم") && !s.contains("حوصله ندارم") && (hasTaskEntity || s.contains("فردا"))) ||
                ((s.contains("انتقال") || s.contains("منتقل")) && (s.contains("کار") || s.contains("وظیفه") || s.contains("ناتمام"))) ||
                lower.contains("reschedule") || (lower.contains("move") && (lower.contains("unfinished") || lower.contains("tasks"))) ->
                DetectedIntent("PLANNING", true, "RESCHEDULE_PLAN", isSensitive = true, detectedLanguage = lang)

            ((s.contains("ویرایش") || s.contains("تغییر ساعت") || s.contains("تغییر بده")) &&
                (hasTaskEntity || s.contains("ساعت"))) || lower.contains("edit task") ->
                DetectedIntent("TASK_ACTION", true, "EDIT_TASK", detectedLanguage = lang)

            hasCompletionVerb && hasTaskCompletionSubject ->
                if (s.contains("عادت") || lower.contains("habit")) DetectedIntent("HABIT_ACTION", true, "CHECK_HABIT", detectedLanguage = lang)
                else DetectedIntent("TASK_ACTION", true, "COMPLETE_TASK", detectedLanguage = lang)

            s.contains("تحلیل عادت") || s.contains("استمرار عادت") || s.contains("وضعیت عادت") || lower.contains("habit report") ->
                DetectedIntent("HABIT_ACTION", true, "HABIT_REPORT", detectedLanguage = lang)

            (s.contains("عادت") || lower.contains("habits")) &&
                (s.contains("نشون") || s.contains("نشان") || s.contains("لیست") || s.contains("چیا") || lower.contains("list")) ->
                DetectedIntent("HABIT_ACTION", true, "LIST_HABITS", detectedLanguage = lang)

            isPlannerSummaryOrAnalysisRequest(s) ->
                DetectedIntent("RECOMMENDATION_QUERY", true, "QUERY_SUMMARY", detectedLanguage = lang)

            s.contains("انجام نشده") || s.contains("باقیمانده") || s.contains("کارهای عقب") || s.contains("ناتمام") || lower.contains("unfinished") ->
                DetectedIntent("TASK_ACTION", true, "QUERY_UNFINISHED", detectedLanguage = lang)

            (s.contains("کار") || s.contains("وظیفه") || s.contains("فعالیت") || lower.contains("tasks")) &&
                (s.contains("نشون") || s.contains("نشان") || s.contains("لیست") || s.contains("بگو") || lower.contains("list")) ->
                DetectedIntent("TASK_ACTION", true, "LIST_TASKS", detectedLanguage = lang)

            (s.contains("این هفته") && (s.contains("برنامه") || s.contains("بچین"))) || lower.contains("weekly plan") ->
                DetectedIntent("PLANNING", true, "WEEKLY_PLAN", detectedLanguage = lang)

            hasTaskCreationCue(s) ->
                DetectedIntent("TASK_ACTION", true, "CREATE_TASK", detectedLanguage = lang)

            hasHabitCreationCue(s, lower) ->
                DetectedIntent("HABIT_ACTION", true, "CREATE_HABIT", detectedLanguage = lang)

            isDailyPlannerSchedulingRequest(s, lower) ->
                DetectedIntent("PLANNING", true, "DAILY_PLAN", detectedLanguage = lang)

            else -> DetectedIntent("GENERAL_CHAT", false, null, detectedLanguage = lang)
        }
    }

    fun isConfirmationYes(raw: String): Boolean {
        val clean = normalizeColloquial(raw).lowercase().trim()
        return clean in setOf(
            "تایید", "تأیید", "بله", "آره", "اره", "اوکی", "موافقم", "انجام بده", "حله", "باشه", "yes", "confirm", "ok"
        )
    }

    fun isConfirmationNo(raw: String): Boolean {
        val clean = normalizeColloquial(raw).lowercase().trim()
        return clean in setOf(
            "لغو", "نه", "خیر", "نکن", "انصراف", "بیخیال", "بی‌خیال", "کنسل", "no", "cancel"
        )
    }

    private fun detectMemoryCandidate(raw: String, normalized: String): Pair<String, String>? {
        if (normalized.contains("ساعت چنده") || normalized.contains("ساعت چند") || normalized.contains("چنده")) {
            return null
        }
        val hasPersonalScheduleOrHabitCue =
            normalized.contains("می‌خوابم") || normalized.contains("میخوابم") ||
                normalized.contains("بیدار میشم") || normalized.contains("بیدار بشم") ||
                normalized.contains("بیدار شوم") || normalized.contains("وقت آزادم") ||
                normalized.contains("سر کارم") || normalized.contains("صبح‌ها") ||
                normalized.contains("صبحها") || normalized.contains("شب‌ها") ||
                normalized.contains("شبها") || normalized.contains("معمولاً ساعت") ||
                normalized.contains("معمولا ساعت")

        val hasPersonalPrefCue =
            normalized.contains("دوست دارم") || normalized.contains("ترجیح میدم") ||
                normalized.contains("ترجیح می‌دهم") || normalized.contains("یادت باشه") ||
                ((normalized.contains("میخواهم") || normalized.contains("می‌خواهم")) &&
                    hasPersonalScheduleOrHabitCue &&
                    !normalized.contains("فروشگاه") &&
                    !normalized.contains("سایت") &&
                    !normalized.contains("پروژه"))

        return when {
            (normalized.contains("می‌خوابم") || normalized.contains("میخوابم") ||
                normalized.contains("بیدار میشم") || normalized.contains("وقت آزادم") ||
                normalized.contains("سر کارم")) && raw.length in 10..140 ->
                "CONSTRAINT" to raw.trim()
            hasPersonalPrefCue && raw.length in 10..140 ->
                "PREFERENCE" to raw.trim()
            else -> null
        }
    }

    private fun isGeneralKnowledgeOrTechQuestion(s: String): Boolean {
        if (hasExplicitPlannerCommand(s)) return false
        val lower = s.lowercase()
        val hasTechOrGeneralMarker = s.contains("چیست") || s.contains("چیه") || s.contains("کیست") ||
            s.contains("کجاست") || s.contains("تفاوت ") || s.contains("چرا آسمان") ||
            s.contains("ویندوز") || s.contains("لینوکس") || s.contains("فتوشاپ") ||
            s.contains("حافظه رم") || s.contains("کامپیوتر") || s.contains("فایل ") ||
            s.contains("هوش مصنوعی") || s.contains("چطور کار می") || s.contains("چگونه کار می") ||
            s.contains("کار نمی‌کند") || s.contains("کار نمیکند") || s.contains("ساعت چنده") ||
            lower.contains("kotlin") || lower.contains("python") || lower.contains("java")
        val mentionsPlannerEntity = s.contains("وظیفه") || s.contains("یادآور") || s.contains("عادت") ||
            s.contains("روتین") || s.contains("برنامه امروز") || s.contains("برنامه فردا") ||
            s.contains("تیک بزن") || s.contains("هدف جدید")
        return hasTechOrGeneralMarker && !mentionsPlannerEntity
    }

    private fun isGeneralConversationalIdiomOrOpinion(s: String): Boolean {
        val idiomOrOpinion = s.contains("سنگ روی یخ") ||
            s.contains("به نظرت") ||
            s.contains("فکر می‌کنی") ||
            s.contains("فکر میکنی") ||
            (s.contains("حوصله ندارم") && !s.contains("برنامه")) ||
            (s.contains("بدون برنامه") && !s.contains("برنامه بچین") && !s.contains("برنامه بساز"))
        return idiomOrOpinion && !hasExplicitPlannerCommand(s)
    }

    private fun isTextSummarizationRequest(s: String): Boolean {
        val asksSummary = s.contains("خلاصه کن") || s.contains("خلاصه‌اش کن") || s.contains("خلاصه اش کن") ||
            s.contains("خلاصه‌سازی") || s.contains("خلاصه سازی") || s.lowercase().contains("summarize")
        if (!asksSummary) return false
        val targetsPlannerData = s.contains("عملکرد") || s.contains("پیشرفت") || s.contains("گزارش") ||
            s.contains("عادت") || s.contains("کارهای") || s.contains("وظایف") || s.contains("این هفته")
        return !targetsPlannerData
    }

    private fun isPlannerSummaryOrAnalysisRequest(s: String): Boolean {
        if (s.contains("هوش مصنوعی") || s.contains("علم") || s.contains("تکنولوژی") || s.contains("فناوری")) {
            return false
        }
        val hasPlannerNoun = s.contains("من") || s.contains("کار") || s.contains("هدف") ||
            s.contains("عادت") || s.contains("برنامه") || s.contains("هفته") || s.contains("امروز") || s.contains("گزارش")
        val hasSummaryWord = s.contains("خلاصه") && (
            s.contains("پیشرفت") || s.contains("عملکرد") || s.contains("برنامه") ||
                s.contains("هفته") || s.contains("کار") || s.contains("هدف") || s.contains("عادت")
            )
        val hasProgressOrRecommendation = ((s.contains("پیشرفت") || s.contains("عملکرد")) && hasPlannerNoun) ||
            s.contains("پیشنهاد بهبود")
        val hasPlannerAnalysis = s.contains("تحلیل") && !s.contains("عادت") && (
            (s.contains("عملکرد") && hasPlannerNoun) || (s.contains("پیشرفت") && hasPlannerNoun) ||
                s.contains("برنامه") || s.contains("کارها") || s.contains("وظایف") || s.contains("هفته") || s.contains("امروز")
            )
        return hasSummaryWord || hasProgressOrRecommendation || hasPlannerAnalysis
    }

    private fun isNonPlannerProjectContext(
        s: String,
        activeTopic: String,
        recentHistory: List<AssistantMessageEntity>
    ): Boolean {
        val nonPlannerKeywords = listOf(
            "فروشگاه", "کسب‌وکار", "کسب و کار", "بیزینس", "استارتاپ", "تجارت",
            "وب‌سایت", "وبسایت", "سایت", "اپلیکیشن", "پروژه", "برنامه اجرایی",
            "بازاریابی", "مارکتینگ", "مشتری", "درآمد", "محصول", "طراحی"
        )
        val hasExplicitDailySchedule = s.contains("برنامه روزانه") || s.contains("برنامه امروز") ||
            s.contains("برنامه فردا") || s.contains("برنامه سبک") || s.contains("زمان‌بندی")
        if (hasExplicitDailySchedule) return false

        if (nonPlannerKeywords.any { s.contains(it) }) return true

        val topicLower = activeTopic.lowercase()
        val recentText = recentHistory.takeLast(4).joinToString(" ") { it.text }
        val inProjectTopic = nonPlannerKeywords.any { topicLower.contains(it) || recentText.contains(it) }
        return inProjectTopic && (s.contains("برنامه") || s.contains("اجرایی") || s.contains("مرحله")) &&
            !hasExplicitPlannerCommand(s)
    }

    private fun hasExplicitPlannerCommand(s: String): Boolean {
        return s.contains("ثبت کار") || s.contains("افزودن کار") || s.contains("ثبت هدف") ||
            s.contains("ساخت هدف") || s.contains("به عنوان هدف") || s.contains("هدف ذخیره") ||
            s.contains("ثبت عادت") || s.contains("ساخت عادت") ||
            s.contains("تیک بزن") || s.contains("برنامه روزانه") || s.contains("برنامه امروز") ||
            s.contains("مرور صبح") || s.contains("مرور شب") || s.contains("مرور هفت") ||
            s.contains("یادداشت کن") || s.contains("برای بعد نگه دار")
    }

    private fun hasGoalCreationCue(raw: String, s: String, lower: String): Boolean {
        if (s.contains("فروشگاه") || s.contains("سایت") || s.contains("پروژه")) return false
        if (PersianNumberAndDateParser.isExplicitGoalSaveCommand(raw)) return true
        return s.startsWith("هدف") || s.contains("ساخت هدف") || s.contains("هدف جدید") ||
            s.contains("ثبت هدف") || lower.contains("create goal") ||
            (s.contains("هدف") && (s.contains("بساز") || s.contains("بذار") || s.contains("اضافه کن") || s.contains("می‌خواهم") || s.contains("میخواهم")))
    }

    private fun isGoalListRequest(s: String, lower: String): Boolean {
        val mentionsGoals = s.contains("هدفهام") || s.contains("هدف هام") || s.contains("اهدافم") ||
            s.contains("هدف‌هایم") || s.contains("هدف هایم") || s.contains("اهداف") || s.contains("لیست هدف") ||
            lower.contains("my goals") || lower.contains("list goals") || lower.contains("show goals")
        if (!mentionsGoals) return false
        val hasDisplayVerb = s.contains("نشون") || s.contains("نشان") || s.contains("بگو") ||
            s.contains("لیست") || s.contains("چیا") || s.contains("چیست") || s.contains("چندتا") ||
            lower.contains("show") || lower.contains("list")
        return hasDisplayVerb || s == "هدفهام" || s == "اهدافم" || s == "اهداف"
    }

    private fun isGoalDetailFollowUp(
        s: String,
        activeTopic: String,
        recentHistory: List<AssistantMessageEntity>
    ): Boolean {
        if (s.contains("جزئیات هدف") || (s.contains("هدف") && (s.contains("جزئیات") || s.contains("چقدر مونده") || s.contains("چند روزش")))) {
            return true
        }
        val hasGoalCtx = activeTopic.contains("هدف") || hasRecentGoalContext(recentHistory)
        if (!hasGoalCtx) return false
        return s.contains("چند روزش") || s.contains("چقدر مونده") || s.contains("بقیه‌اش") ||
            s.contains("بقیش") || s.contains("چقدرش مونده")
    }

    private fun hasRecentGoalContext(recentHistory: List<AssistantMessageEntity>): Boolean {
        return recentHistory.takeLast(4).any {
            it.actionModule == "GOALS" ||
                it.actionTag?.contains("GOAL") == true ||
                it.text.contains("هدف")
        }
    }

    private fun hasHabitCreationCue(s: String, lower: String): Boolean {
        return s.startsWith("عادت") || s.contains("ساخت عادت") || s.contains("عادت جدید") ||
            s.contains("ثبت عادت") || lower.contains("create habit") ||
            (s.contains("عادت") && (s.contains("بساز") || s.contains("بذار") || s.contains("اضافه کن") || s.contains("می‌خواهم") || s.contains("میخواهم")))
    }

    private fun isDailyPlannerSchedulingRequest(s: String, lower: String): Boolean {
        if (s.contains("برنامه اجرایی")) return false
        return s.contains("برنامه روزانه") || s.contains("برنامه امروز") || s.contains("برنامه فردا") ||
            s.contains("برنامه سبک") || s.contains("زمان‌بندی") || s.contains("بچین") ||
            lower.contains("schedule") || lower.contains("daily plan") ||
            (s.contains("برنامه") && !s.contains("تمرین") && !s.contains("ورزش") && !s.contains("غذا") &&
                !s.contains("فروشگاه") && !s.contains("بدون برنامه"))
    }

    private fun normalizeColloquial(text: String): String {
        return text
            .replace("فراد", "فردا")
            .replace("صب ", "صبح ")
            .replace("برنامم", "برنامه‌ام")
            .replace("تایید", "تأیید")
            .replace("ي", "ی")
            .replace("ك", "ک")
    }

    private fun detectLanguage(text: String): String {
        val latinCount = text.count { it in 'a'..'z' || it in 'A'..'Z' }
        val persianCount = text.count { it in '\u0600'..'\u06FF' }
        return if (latinCount > persianCount && persianCount < 3) "en" else "fa"
    }

    private fun isPureGreeting(s: String): Boolean {
        val clean = s.replace("!", "").replace("؟", "").replace("?", "").replace(".", "").trim().lowercase()
        return clean in setOf(
            "سلام", "سلام خوبی", "سلام وقت بخیر", "سلام داداش", "درود", "صبح بخیر",
            "عصر بخیر", "شب بخیر", "خسته نباشی", "خدا قوت",
            "چخبر", "چه خبر", "چطوری", "خوبی", "مرسی", "ممنون", "متشکرم",
            "یا حیدر", "یا علی", "hi", "hello", "hey", "good morning", "good evening"
        )
    }

    private fun isCapabilityQuestionWithoutDetails(s: String): Boolean {
        val asksCapability = s.contains("میتونی") || s.contains("می‌تونی") ||
            s.contains("میتوانی") || s.contains("می‌توانی") ||
            s.contains("کمکم کن") || s.contains("کمک کن") ||
            s.lowercase().contains("can you")
        if (!asksCapability) return false
        return (s.contains("هدف") || s.contains("کار") || s.contains("فعالیت") || s.contains("عادت") || s.contains("goal") || s.contains("habit")) &&
            !s.contains("ساعت") && !s.contains("فردا")
    }

    private fun hasTaskCreationCue(s: String): Boolean {
        val lower = s.lowercase()
        val isQuestionOrProblem = s.contains("چطور") || s.contains("چیست") || s.contains("چیه") ||
            s.contains("کار نمی‌کند") || s.contains("کار نمیکند") || s.contains("چه کارهایی")
        if (isQuestionOrProblem) return false
        return (s.startsWith("کار ") && !s.contains("در کارم")) ||
            (s.startsWith("فعالیت ") && !s.contains("چیست")) ||
            s.contains("قرار بده") ||
            s.contains("افزودن کار") || s.contains("اضافه کردن کار") || s.contains("کار جدید") ||
            s.contains("فعالیت جدید") || s.contains("ثبت کار") ||
            (s.contains("اضافه کن") && (s.contains("کار") || s.contains("برنامه") || s.contains("وظیفه"))) ||
            s.contains("در برنامه‌ام") || s.contains("تو برنامه‌ام") ||
            lower.startsWith("add ") || lower.contains("add task") ||
            (lower.startsWith("schedule ") && !lower.contains("my day") && !lower.contains("week")) ||
            lower.contains("create task")
    }

    private fun hasPlannerActionCue(
        s: String,
        activeTopic: String = "",
        recentHistory: List<AssistantMessageEntity> = emptyList()
    ): Boolean {
        if (isNonPlannerProjectContext(s, activeTopic, recentHistory)) {
            return false
        }
        if (isGeneralKnowledgeOrTechQuestion(s)) {
            return false
        }
        val lower = s.lowercase()
        val plannerCues = listOf(
            "هدف", "اهداف", "وظیفه", "فعالیت", "عادت", "روتین", "یادداشت",
            "کار جدید", "ثبت کار", "افزودن کار", "کارهای امروز", "کارهای عقب", "کارهای من",
            "انجام نشده", "باقیمانده", "ناتمام", "زمان‌بندی", "بچین", "قرار بده",
            "تغییر ساعت", "تیک بزن", "جابجا", "پیشنهاد بهبود",
            "مرور", "صبحگاهی", "شبانه", "هفتگی", "بلندمدت", "اولویت", "منتقل",
            "یادآور", "یادآوری", "یادم بنداز", "الارم", "آلارم",
            "آمار", "دسته بندی", "دسته‌بندی", "پروفایل", "تنظیمات", "اعداد فارسی",
            "تاریخچه گفتگو", "تاریخچه این گفتگو", "برای بعد نگه دار",
            "برنامه روزانه", "برنامه امروز", "برنامه فردا", "برنامه سبک", "این هفته",
            "goal", "task", "habit", "routine", "note", "schedule", "remind", "reminder", "daily plan", "weekly plan",
            "add ", "move ", "mark ", "unfinished", "priority", "morning",
            "evening", "weekly", "long term", "delayed", "search memory", "what do you remember", "reschedule"
        )
        if (plannerCues.any { lower.contains(it) }) return true

        if (isPlannerSummaryOrAnalysisRequest(s)) return true
        if ((s.contains("حذف") || s.contains("پاک کن") || lower.contains("delete") || lower.contains("remove")) &&
            (s.contains("کار") || s.contains("برنامه") || s.contains("تسک") || s.contains("گفتگو") || s.contains("تاریخچه"))) {
            return true
        }
        if ((s.contains("حافظه") && (s.contains("بگرد") || s.contains("جستجو") || s.contains("پیدا") || s.contains("چی یادت")))) {
            return true
        }
        if ((s.contains("ویرایش") || s.contains("تغییر بده") || s.contains("عوض کن")) &&
            (s.contains("کار") || s.contains("برنامه") || s.contains("ساعت") || s.contains("اسم") || s.contains("نام"))) {
            return true
        }
        if (isGoalDetailFollowUp(s, activeTopic, recentHistory)) return true
        if (hasRecentGoalContext(recentHistory) && (s.contains("تغییر بده") || s.contains("اضافه کن") || s.contains("پس انداز") || s.contains("پس‌انداز"))) {
            return true
        }
        if (hasTaskCreationCue(s)) return true
        if (s.contains("برنامه") && !s.contains("برنامه اجرایی") && !s.contains("فروشگاه") &&
            !s.contains("بدون برنامه") && !s.contains("تمرین") && !s.contains("ورزش") && !s.contains("غذا")) {
            return true
        }
        if (s.contains("عقب") && (s.contains("هدف") || s.contains("کار") || s.contains("برنامه"))) return true
        return false
    }

    private fun isPureReminderCreationRequest(s: String, lower: String): Boolean {
        val mentionsReminder = s.contains("یادآور") || s.contains("یادم بنداز") || s.contains("یادآوری کن") ||
            lower.contains("remind me") || lower.contains("set reminder") || lower.contains("create reminder")
        if (!mentionsReminder) return false
        val mentionsTaskOrGoal = s.contains("کار") || s.contains("فعالیت") || s.contains("وظیفه") ||
            s.contains("هدف") || s.contains("عادت") || s.contains("برنامه") ||
            lower.contains("task") || lower.contains("activity")
        return !mentionsTaskOrGoal
    }
}
