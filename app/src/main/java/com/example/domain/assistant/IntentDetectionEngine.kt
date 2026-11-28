package com.example.domain.assistant

import android.util.Log
import com.example.utilities.JalaliCalendar
import com.example.utilities.PersianTextUtils
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

private const val TAG = "IntentDetectionEngine"

class IntentDetectionEngine(
    private val aiProvider: AiProvider = FirebaseAiProvider()
) {

    suspend fun detect(
        userMessage: String,
        lastAssistantText: String?,
        allowRemoteModel: Boolean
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

        // Check memory candidate statement (e.g., "ساعت ۱۱ می‌خوابم", "صبح‌ها آزادترم")
        detectMemoryCandidate(trimmed, normalized)?.let { (level, content) ->
            if (!hasPlannerActionCue(normalized)) {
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

        if (!hasPendingForm && !hasPlannerActionCue(normalized)) {
            return DetectedIntent(
                intentType = "GENERAL_CHAT",
                requiresTool = false,
                tool = null,
                detectedLanguage = lang
            )
        }

        if (!allowRemoteModel || !aiProvider.isConfigured) {
            return detectLocal(trimmed, normalized, lastAssistantText, lang)
        }

        val todayJalali = JalaliCalendar.formatEpochDayWithWeekday(JalaliCalendar.todayEpochDay())
        return try {
            val prompt = """
                تحلیل دقیق نیت و استخراج پارامتر برای دستیار هوشمند (زبان فارسی و انگلیسی):
                تاریخ امروز: $todayJalali
                پیام قبلی دستیار: "${lastAssistantText ?: "ندارد"}"
                پیام کاربر (ممکن است محاوره‌ای یا دارای غلط املایی باشد): "$trimmed"

                قوانین:
                1. اگر کاربر فقط می‌پرسد می‌توانی هدف/کار/عادت ثبت کنی و هنوز عنوان مشخصی نداده، requiresTool=false و tool=NONE بگذار.
                2. اگر در پیام قبلی از کاربر عنوان یا اطلاعات مرور صبحگاهی/شبانه خواسته شده و الان کاربر جزئیات را داده، ابزار متناسب را انتخاب کن.
                3. دستورات انگلیسی و فارسی هر دو پشتیبانی شوند؛ مثل:
                   - "Add exercise tomorrow at 8 AM." -> tool=CREATE_TASK, title="exercise", daysFromNow=1, time="08:00"
                   - "Move my unfinished tasks to tomorrow." -> tool=RESCHEDULE_PLAN, isSensitive=true
                   - "Show my highest priority tasks." -> tool=QUERY_HIGH_PRIORITY
                   - "Mark today's reading task as completed." -> tool=COMPLETE_TASK, title="reading"
                   - "مرور صبحگاهی" -> MORNING_REVIEW، "مرور شبانه" -> EVENING_REVIEW، "مرور هفتگی" -> WEEKLY_REVIEW
                   - "برنامه بلندمدت" -> LONG_TERM_PLAN، "اهداف عقب‌افتاده" -> CHECK_DELAYED_GOALS
                4. برای حذف کار/هدف/عادت یا جابجایی برنامه (DELETE_*, RESCHEDULE_PLAN, SAVE_MEMORY)، حتماً isSensitive=true بگذار.
                5. اگر کاربر ترجیح یا محدودیت زمانی شخصی گفت، memoryLevel و memoryContent را پر کن. اگر جستجو در حافظه خواست، tool=SEARCH_MEMORY و searchQuery را پر کن.
                6. زبان پاسخ را در language ('fa' یا 'en') مشخص کن.
            """.trimIndent()

            val jsonStr = aiProvider.detectStructuredIntent(prompt)
                ?: return detectLocal(trimmed, normalized, lastAssistantText, lang)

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
            Log.w(TAG, "Remote intent failed, using local analyzer: ${e.message}")
            detectLocal(trimmed, normalized, lastAssistantText, lang)
        }
    }

    fun detectLocal(
        raw: String,
        normalizedInput: String = normalizeColloquial(PersianTextUtils.toEnglishDigits(raw.trim())),
        lastAssistantText: String? = null,
        lang: String = detectLanguage(raw)
    ): DetectedIntent {
        val s = normalizedInput
        val lower = s.lowercase()
        if (isPureGreeting(s)) return DetectedIntent("GREETING", false, null, detectedLanguage = lang)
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

        return when {
            (s.contains("حذف") || s.contains("پاک کن") || lower.contains("delete") || lower.contains("remove")) && (s.contains("هدف") || lower.contains("goal")) ->
                DetectedIntent("GOAL_ACTION", true, "DELETE_GOAL", isSensitive = true, detectedLanguage = lang)
            (s.contains("حذف") || s.contains("پاک کن") || lower.contains("delete") || lower.contains("remove")) && (s.contains("عادت") || lower.contains("habit")) ->
                DetectedIntent("HABIT_ACTION", true, "DELETE_HABIT", isSensitive = true, detectedLanguage = lang)
            s.contains("حذف") || s.contains("پاک کن") || lower.contains("delete") || lower.contains("remove") ->
                DetectedIntent("TASK_ACTION", true, "DELETE_TASK", isSensitive = true, detectedLanguage = lang)

            s.contains("مرور صبح") || s.contains("چک‌پوینت صبح") || lower.contains("morning review") || lower.contains("morning checkpoint") ->
                DetectedIntent("MORNING_REVIEW", true, "MORNING_REVIEW", detectedLanguage = lang)
            s.contains("مرور شب") || s.contains("گزارش پایان روز") || s.contains("مرور پایان روز") || lower.contains("evening review") || lower.contains("daily review") ->
                DetectedIntent("EVENING_REVIEW", true, "EVENING_REVIEW", detectedLanguage = lang)
            s.contains("مرور هفت") || (s.contains("گزارش") && s.contains("هفته")) || lower.contains("weekly review") || lower.contains("weekly report") ->
                DetectedIntent("WEEKLY_REVIEW", true, "WEEKLY_REVIEW", detectedLanguage = lang)

            (s.contains("اولویت") && (s.contains("بالا") || s.contains("مهم"))) ||
                lower.contains("highest priority") || lower.contains("high priority") || lower.contains("priority tasks") ->
                DetectedIntent("TASK_ACTION", true, "QUERY_HIGH_PRIORITY", detectedLanguage = lang)

            (s.contains("حافظه") && (s.contains("بگرد") || s.contains("جستجو") || s.contains("پیدا") || s.contains("چی یادت"))) ||
                lower.contains("search memory") || lower.contains("what do you remember") ->
                DetectedIntent("MEMORY_ACTION", true, "SEARCH_MEMORY", detectedLanguage = lang)

            (s.contains("هدف") && (s.contains("عقب") || s.contains("تأخیر") || s.contains("تاخیر"))) || lower.contains("delayed goal") ->
                DetectedIntent("GOAL_ACTION", true, "CHECK_DELAYED_GOALS", detectedLanguage = lang)

            s.contains("برنامه بلندمدت") || s.contains("بلند مدت") || lower.contains("long term plan") || lower.contains("long-term plan") ->
                DetectedIntent("PLANNING", true, "LONG_TERM_PLAN", detectedLanguage = lang)

            s.contains("جابجا") || s.contains("دوباره تنظیم") || s.contains("وقت ندارم") ||
                ((s.contains("انتقال") || s.contains("منتقل")) && (s.contains("کار") || s.contains("وظیفه") || s.contains("ناتمام"))) ||
                lower.contains("reschedule") || (lower.contains("move") && (lower.contains("unfinished") || lower.contains("tasks"))) ->
                DetectedIntent("PLANNING", true, "RESCHEDULE_PLAN", isSensitive = true, detectedLanguage = lang)

            s.contains("ویرایش") || s.contains("تغییر ساعت") || s.contains("تغییر بده") || lower.contains("edit task") ->
                DetectedIntent("TASK_ACTION", true, "EDIT_TASK", detectedLanguage = lang)

            s.contains("تیک بزن") || s.contains("انجام دادم") || s.contains("انجام شد") ||
                (lower.contains("mark") && (lower.contains("completed") || lower.contains("done"))) ||
                (lower.contains("complete") && (lower.contains("task") || lower.contains("habit"))) ->
                if (s.contains("عادت") || lower.contains("habit")) DetectedIntent("HABIT_ACTION", true, "CHECK_HABIT", detectedLanguage = lang)
                else DetectedIntent("TASK_ACTION", true, "COMPLETE_TASK", detectedLanguage = lang)

            s.contains("تحلیل عادت") || s.contains("استمرار عادت") || s.contains("وضعیت عادت") || lower.contains("habit report") ->
                DetectedIntent("HABIT_ACTION", true, "HABIT_REPORT", detectedLanguage = lang)

            s.contains("تقسیم") || s.contains("خرد کن") || s.contains("مراحل هدف") || lower.contains("split goal") ->
                DetectedIntent("GOAL_ACTION", true, "SPLIT_GOAL", detectedLanguage = lang)

            s.contains("خلاصه") || s.contains("پیشرفت") || s.contains("عملکرد") || s.contains("پیشنهاد بهبود") || (s.contains("تحلیل") && !s.contains("عادت")) ->
                DetectedIntent("RECOMMENDATION_QUERY", true, "QUERY_SUMMARY", detectedLanguage = lang)

            s.contains("انجام نشده") || s.contains("باقیمانده") || s.contains("عقب") || s.contains("ناتمام") || lower.contains("unfinished") ->
                DetectedIntent("TASK_ACTION", true, "QUERY_UNFINISHED", detectedLanguage = lang)

            (s.contains("این هفته") && (s.contains("برنامه") || s.contains("بچین"))) || lower.contains("weekly plan") ->
                DetectedIntent("PLANNING", true, "WEEKLY_PLAN", detectedLanguage = lang)

            hasTaskCreationCue(s) ->
                DetectedIntent("TASK_ACTION", true, "CREATE_TASK", detectedLanguage = lang)

            s.startsWith("هدف") || s.contains("ساخت هدف") || s.contains("هدف جدید") || s.contains("ثبت هدف") || lower.contains("create goal") ->
                DetectedIntent("GOAL_ACTION", true, "CREATE_GOAL", detectedLanguage = lang)

            s.startsWith("عادت") || s.contains("ساخت عادت") || s.contains("عادت جدید") || s.contains("ثبت عادت") || lower.contains("create habit") ->
                DetectedIntent("HABIT_ACTION", true, "CREATE_HABIT", detectedLanguage = lang)

            s.contains("برنامه روزانه") || s.contains("برنامه امروز") || s.contains("برنامه سبک") || s.contains("زمان‌بندی") || s.contains("بچین") ||
                lower.contains("schedule") || lower.contains("daily plan") ||
                (s.contains("برنامه") && !s.contains("تمرین") && !s.contains("ورزش") && !s.contains("غذا")) ->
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
        return when {
            (normalized.contains("می‌خوابم") || normalized.contains("میخوابم") || normalized.contains("بیدار میشم") || normalized.contains("وقت آزادم") || normalized.contains("سر کارم")) &&
                raw.length in 10..140 -> "CONSTRAINT" to raw.trim()
            (normalized.contains("دوست دارم") || normalized.contains("ترجیح میدم") || normalized.contains("ترجیح می‌دهم") || normalized.contains("یادت باشه")) &&
                raw.length in 10..140 -> "PREFERENCE" to raw.trim()
            else -> null
        }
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
        val clean = s.replace("!", "").replace("؟", "").replace(".", "").trim().lowercase()
        return clean in setOf(
            "سلام", "سلام خوبی", "سلام وقت بخیر", "درود", "صبح بخیر",
            "عصر بخیر", "شب بخیر", "خسته نباشی", "hi", "hello", "hey"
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
        return s.startsWith("کار") || s.startsWith("فعالیت") || s.contains("قرار بده") ||
            s.contains("افزودن کار") || s.contains("اضافه کردن کار") || s.contains("کار جدید") ||
            s.contains("فعالیت جدید") || s.contains("اضافه کن") || s.contains("ثبت کار") ||
            s.contains("در برنامه‌ام") || s.contains("تو برنامه‌ام") ||
            lower.startsWith("add ") || lower.contains("add task") ||
            (lower.startsWith("schedule ") && !lower.contains("my day") && !lower.contains("week")) ||
            lower.contains("create task")
    }

    private fun hasPlannerActionCue(s: String): Boolean {
        val lower = s.lowercase()
        val cues = listOf(
            "هدف", "کار", "فعالیت", "وظیفه", "عادت", "روتین", "برنامه", "تقسیم", "خرد کن",
            "خلاصه", "پیشرفت", "گزارش", "عملکرد", "انجام شده", "انجام نشده", "عقب",
            "باقیمانده", "ناتمام", "زمان‌بندی", "بچین", "ثبت", "اضافه", "بساز", "قرار بده",
            "ویرایش", "تغییر", "حذف", "پاک کن", "تیک", "تکمیل", "جابجا", "پیشنهاد", "تحلیل",
            "مرور", "صبحگاهی", "شبانه", "هفتگی", "بلندمدت", "اولویت", "حافظه", "منتقل",
            "goal", "task", "habit", "plan", "schedule", "summary", "delete", "remind",
            "add ", "move ", "mark ", "completed", "unfinished", "priority", "morning",
            "evening", "weekly", "long term", "delayed", "memory", "remember"
        )
        return cues.any { lower.contains(it) }
    }
}
