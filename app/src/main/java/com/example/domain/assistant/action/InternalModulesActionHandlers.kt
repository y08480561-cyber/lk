package com.example.domain.assistant.action

import com.example.data.local.entity.NoteEntity
import com.example.data.local.entity.RoutineEntity
import com.example.data.local.entity.RoutineStepEntity
import com.example.data.preferences.AssistantPersonality
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.repository.PlannerRepository
import com.example.domain.assistant.ToolExecutionResult
import com.example.utilities.JalaliCalendar
import com.example.utilities.PersianTextUtils
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import kotlin.math.roundToInt

class InternalModulesActionHandlers(
    private val repository: PlannerRepository,
    private val preferencesRepository: UserPreferencesRepository? = null
) {

    // -------- Habits (List) --------
    suspend fun listHabits(): ToolExecutionResult {
        val habits = repository.getHabitsOnce().filter { it.status != "ARCHIVED" }
        if (habits.isEmpty()) {
            return ToolExecutionResult(
                executed = true,
                actionTag = "LIST_HABITS",
                summaryText = "هنوز عادتی در برنامه ثبت نکرده‌اید.",
                actionModule = AssistantModule.HABITS.key
            )
        }
        val lines = habits.mapIndexed { idx, h ->
            "${PersianTextUtils.formatInt(idx + 1)}. **${h.title}** — زنجیره فعلی: ${PersianTextUtils.formatInt(h.currentStreak)} روز (رکورد: ${PersianTextUtils.formatInt(h.bestStreak)} روز)"
        }
        return ToolExecutionResult(
            executed = true,
            actionTag = "LIST_HABITS",
            summaryText = "عادت‌های ثبت‌شده شما (${PersianTextUtils.formatInt(habits.size)} مورد):\n\n${lines.joinToString("\n")}",
            createdEntityId = habits.firstOrNull()?.id,
            actionModule = AssistantModule.HABITS.key,
            actionDataJson = ActionCardPayloadCodec.encodeSummaryCard(
                type = "HABITS_LIST",
                title = "عادت‌های فعال شما",
                subtitle = "${PersianTextUtils.formatInt(habits.size)} عادت پیگیری‌شده",
                metricValue = "${PersianTextUtils.formatInt(habits.maxOfOrNull { it.currentStreak } ?: 0)} روز"
            )
        )
    }

    // -------- Routines --------
    suspend fun listRoutines(): ToolExecutionResult {
        val today = JalaliCalendar.todayEpochDay()
        val routines = repository.getRoutinesOnce()
        if (routines.isEmpty()) {
            return ToolExecutionResult(
                executed = true,
                actionTag = "LIST_ROUTINES",
                summaryText = "هنوز روتینی ثبت نشده است. می‌توانید بگویید مثلاً «روتین صبحگاهی بساز: آب خوردن، ورزش».",
                actionModule = AssistantModule.ROUTINES.key
            )
        }
        val lines = routines.mapIndexed { idx, r ->
            val steps = repository.getRoutineStepsOnce(r.id)
            val doneToday = steps.count { it.completedEpochDay == today }
            val timeStr = PersianTextUtils.formatTime(r.executionHour, r.executionMinute, true)
            "${PersianTextUtils.formatInt(idx + 1)}. **${r.title}** (ساعت $timeStr) — ${PersianTextUtils.formatInt(doneToday)}/${PersianTextUtils.formatInt(steps.size)} گام امروز"
        }
        return ToolExecutionResult(
            executed = true,
            actionTag = "LIST_ROUTINES",
            summaryText = "روتین‌های شما (${PersianTextUtils.formatInt(routines.size)} مورد):\n\n${lines.joinToString("\n")}",
            createdEntityId = routines.firstOrNull()?.id,
            actionModule = AssistantModule.ROUTINES.key,
            actionDataJson = ActionCardPayloadCodec.encodeSummaryCard(
                type = "ROUTINES_LIST",
                title = "روتین‌های روزانه",
                subtitle = "${PersianTextUtils.formatInt(routines.size)} روتین فعال",
                metricValue = routines.first().title
            )
        )
    }

    suspend fun createRoutine(params: JSONObject?, userMessage: String): ToolExecutionResult {
        val norm = PersianNumberAndDateParser.normalizeForParsing(userMessage)
        val colonParts = userMessage.split(":", "：", limit = 2)
        val rawTitle = params?.optString("title", "")?.trim()?.takeIf { it.isNotBlank() }
            ?: colonParts.firstOrNull()
                ?.replace(Regex("(ساخت|ایجاد|ثبت|اضافه کردن)?\\s*روتین\\s*(جدید)?"), " ")
                ?.replace(Regex("(برام|برای من|بساز|ثبت کن|ایجاد کن|اضافه کن)"), " ")
                ?.replace(Regex("\\s+"), " ")
                ?.trim()
                ?.takeIf { it.length >= 2 }
            ?: if (norm.contains("صبح")) "روتین صبحگاهی" else if (norm.contains("شب")) "روتین شبانه" else "روتین جدید"

        val hour = params?.takeIf { it.has("hour") }?.optInt("hour", 7)?.coerceIn(0, 23)
            ?: if (norm.contains("شب")) 22 else 7
        val minute = params?.takeIf { it.has("minute") }?.optInt("minute", 0)?.coerceIn(0, 59) ?: 0

        val routineId = repository.saveRoutine(
            RoutineEntity(
                title = rawTitle,
                executionHour = hour,
                executionMinute = minute,
                isActive = true
            )
        )
        val verified = repository.getRoutineById(routineId)
            ?: return ToolExecutionResult(false, null, "ذخیره روتین در پایگاه‌داده تأیید نشد.")

        val stepTitles = mutableListOf<String>()
        params?.optJSONArray("steps")?.let { arr ->
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "").trim()
                if (s.isNotBlank()) stepTitles.add(s)
            }
        }
        if (stepTitles.isEmpty() && colonParts.size > 1) {
            colonParts[1].split("،", ",", " و ", "\n")
                .map { it.trim() }
                .filter { it.length >= 2 }
                .forEach { stepTitles.add(it) }
        }
        stepTitles.forEachIndexed { idx, stepTitle ->
            repository.addRoutineStep(
                RoutineStepEntity(
                    routineId = verified.id,
                    title = stepTitle,
                    orderIndex = idx
                )
            )
        }
        val savedSteps = repository.getRoutineStepsOnce(verified.id)
        val timeStr = PersianTextUtils.formatTime(verified.executionHour, verified.executionMinute, true)
        val stepsNote = if (savedSteps.isNotEmpty()) {
            "\nمراحل ثبت‌شده (${PersianTextUtils.formatInt(savedSteps.size)} گام): ${savedSteps.joinToString("، ") { it.title }}"
        } else ""

        return ToolExecutionResult(
            executed = true,
            actionTag = "ROUTINE_CREATED",
            summaryText = "روتین **«${verified.title}»** (ساعت $timeStr) در پایگاه‌داده ثبت شد.$stepsNote",
            createdEntityId = verified.id,
            actionModule = AssistantModule.ROUTINES.key,
            actionDataJson = ActionCardPayloadCodec.encodeSummaryCard(
                type = "ROUTINE",
                title = verified.title,
                subtitle = "ساعت $timeStr • ${PersianTextUtils.formatInt(savedSteps.size)} گام",
                metricValue = "ثبت شد"
            )
        )
    }

    suspend fun completeRoutineStep(params: JSONObject?, userMessage: String): ToolExecutionResult {
        val today = JalaliCalendar.todayEpochDay()
        val routines = repository.getRoutinesOnce()
        if (routines.isEmpty()) {
            return ToolExecutionResult(false, null, "روتینی در برنامه ثبت نشده است.")
        }
        val query = params?.optString("title", "")?.trim().orEmpty()
        val targetRoutine = routines.firstOrNull { r ->
            (query.isNotBlank() && r.title.contains(query, ignoreCase = true)) ||
                userMessage.contains(r.title, ignoreCase = true)
        } ?: routines.first()

        val steps = repository.getRoutineStepsOnce(targetRoutine.id)
        if (steps.isEmpty()) {
            return ToolExecutionResult(false, null, "برای روتین «${targetRoutine.title}» هنوز گامی تعریف نشده است.")
        }
        val stepToComplete = steps.firstOrNull { step ->
            step.completedEpochDay != today &&
                (query.isBlank() || step.title.contains(query, ignoreCase = true) || userMessage.contains(step.title, ignoreCase = true))
        } ?: steps.firstOrNull { it.completedEpochDay != today }

        if (stepToComplete == null) {
            return ToolExecutionResult(
                executed = true,
                actionTag = "ROUTINE_STEP_COMPLETED",
                summaryText = "تمام گام‌های روتین «${targetRoutine.title}» برای امروز قبلاً تکمیل شده‌اند.",
                createdEntityId = targetRoutine.id,
                actionModule = AssistantModule.ROUTINES.key
            )
        }
        repository.toggleRoutineStepToday(stepToComplete, today)
        return ToolExecutionResult(
            executed = true,
            actionTag = "ROUTINE_STEP_COMPLETED",
            summaryText = "گام «${stepToComplete.title}» از روتین **«${targetRoutine.title}»** برای امروز تکمیل شد.",
            createdEntityId = targetRoutine.id,
            actionModule = AssistantModule.ROUTINES.key,
            actionDataJson = ActionCardPayloadCodec.encodeSummaryCard(
                type = "ROUTINE",
                title = targetRoutine.title,
                subtitle = "گام انجام‌شده: ${stepToComplete.title}",
                metricValue = "✓"
            )
        )
    }

    suspend fun requestDeleteRoutine(params: JSONObject?, userMessage: String): ToolExecutionResult {
        val routines = repository.getRoutinesOnce()
        val title = params?.optString("title", "")?.trim().orEmpty()
        val target = routines.firstOrNull {
            (title.isNotBlank() && it.title.contains(title, ignoreCase = true)) ||
                userMessage.contains(it.title, ignoreCase = true)
        } ?: return ToolExecutionResult(false, null, "روتینی با این نام پیدا نشد.")

        val payload = JSONObject().apply {
            put("routineId", target.id)
            put("title", target.title)
        }.toString()
        return ToolExecutionResult(
            executed = false,
            actionTag = null,
            summaryText = "آیا مطمئن هستید روتین **«${target.title}»** حذف شود؟",
            pendingConfirmationType = "DELETE_ROUTINE",
            pendingConfirmationPayload = payload,
            createdEntityId = target.id,
            actionModule = AssistantModule.ROUTINES.key
        )
    }

    suspend fun confirmDeleteRoutine(payloadJson: String?): ToolExecutionResult {
        val json = payloadJson?.let { runCatching { JSONObject(it) }.getOrNull() }
        val routineId = json?.optLong("routineId", 0L) ?: 0L
        val routine = repository.getRoutineById(routineId)
            ?: return ToolExecutionResult(false, null, "روتین مورد نظر پیدا نشد.")
        repository.deleteRoutine(routineId)
        if (repository.getRoutineById(routineId) != null) {
            return ToolExecutionResult(false, null, "حذف روتین در پایگاه‌داده تأیید نشد.")
        }
        return ToolExecutionResult(
            executed = true,
            actionTag = "ROUTINE_DELETED",
            summaryText = "روتین **«${routine.title}»** با تأیید شما حذف شد.",
            actionModule = AssistantModule.ROUTINES.key
        )
    }

    // -------- Notes --------
    suspend fun createNote(params: JSONObject?, userMessage: String): ToolExecutionResult {
        val rawContent = params?.optString("content", "")?.trim()?.takeIf { it.isNotBlank() }
            ?: extractNoteContent(userMessage)
        if (rawContent.length < 2) {
            return ToolExecutionResult(
                executed = false,
                actionTag = null,
                summaryText = "متن یادداشت مشخص نیست. لطفاً بنویسید چه نکته‌ای را ذخیره کنم."
            )
        }
        val title = params?.optString("title", "")?.trim()?.takeIf { it.isNotBlank() }
            ?: rawContent.take(36).let { if (rawContent.length > 36) "$it..." else it }
        val categoryTag = params?.optString("categoryTag", "عمومی")?.trim()?.ifBlank { "عمومی" } ?: "عمومی"

        val id = repository.saveNote(
            NoteEntity(
                title = title,
                content = rawContent,
                categoryTag = categoryTag
            )
        )
        val verified = repository.getNoteById(id)
            ?: return ToolExecutionResult(false, null, "ذخیره یادداشت در پایگاه‌داده تأیید نشد.")

        return ToolExecutionResult(
            executed = true,
            actionTag = "NOTE_CREATED",
            summaryText = "یادداشت **«${verified.title}»** در پایگاه‌داده ذخیره شد.",
            createdEntityId = verified.id,
            actionModule = AssistantModule.NOTES.key,
            actionDataJson = ActionCardPayloadCodec.encodeSummaryCard(
                type = "NOTE",
                title = verified.title,
                subtitle = verified.content.take(90),
                metricValue = verified.categoryTag
            )
        )
    }

    suspend fun listNotes(): ToolExecutionResult {
        val notes = repository.getNotesOnce()
        if (notes.isEmpty()) {
            return ToolExecutionResult(
                executed = true,
                actionTag = "LIST_NOTES",
                summaryText = "هنوز یادداشتی ثبت نشده است.",
                actionModule = AssistantModule.NOTES.key
            )
        }
        val lines = notes.take(10).mapIndexed { idx, n ->
            "${PersianTextUtils.formatInt(idx + 1)}. **${n.title}**: ${n.content.take(80)}"
        }
        return ToolExecutionResult(
            executed = true,
            actionTag = "LIST_NOTES",
            summaryText = "یادداشت‌های ذخیره‌شده شما (${PersianTextUtils.formatInt(notes.size)} مورد):\n\n${lines.joinToString("\n")}",
            createdEntityId = notes.firstOrNull()?.id,
            actionModule = AssistantModule.NOTES.key,
            actionDataJson = ActionCardPayloadCodec.encodeSummaryCard(
                type = "NOTES_LIST",
                title = "یادداشت‌های شما",
                subtitle = notes.first().content.take(80),
                metricValue = "${PersianTextUtils.formatInt(notes.size)} یادداشت"
            )
        )
    }

    suspend fun searchNotes(params: JSONObject?, userMessage: String): ToolExecutionResult {
        val query = params?.optString("query", "")?.trim()?.takeIf { it.isNotBlank() }
            ?: userMessage.replace(Regex("(جستجو|بگرد|پیدا کن|در یادداشت‌ها|در یادداشت ها|یادداشت)"), " ")
                .replace(Regex("\\s+"), " ").trim()
        val results = repository.searchNotesOnce(query)
        if (results.isEmpty()) {
            return ToolExecutionResult(
                executed = true,
                actionTag = "SEARCH_NOTES",
                summaryText = "یادداشتی مطابق «$query» پیدا نشد.",
                actionModule = AssistantModule.NOTES.key
            )
        }
        val lines = results.take(8).mapIndexed { idx, n ->
            "${PersianTextUtils.formatInt(idx + 1)}. **${n.title}**: ${n.content.take(80)}"
        }
        return ToolExecutionResult(
            executed = true,
            actionTag = "SEARCH_NOTES",
            summaryText = "نتایج جستجو در یادداشت‌ها:\n\n${lines.joinToString("\n")}",
            createdEntityId = results.firstOrNull()?.id,
            actionModule = AssistantModule.NOTES.key
        )
    }

    suspend fun editNote(params: JSONObject?, userMessage: String): ToolExecutionResult {
        val notes = repository.getNotesOnce()
        if (notes.isEmpty()) return ToolExecutionResult(false, null, "یادداشتی برای ویرایش وجود ندارد.")
        val noteId = params?.takeIf { it.has("noteId") }?.optLong("noteId", -1L)?.takeIf { it > 0L }
        val query = params?.optString("query", "")?.trim().orEmpty()
        val target = when {
            noteId != null -> notes.firstOrNull { it.id == noteId }
            query.isNotBlank() -> notes.firstOrNull { it.title.contains(query, true) || it.content.contains(query, true) }
            else -> notes.first()
        } ?: return ToolExecutionResult(false, null, "یادداشت مورد نظر پیدا نشد.")

        val newContent = params?.optString("content", "")?.trim()?.takeIf { it.isNotBlank() }
            ?: extractNoteContent(userMessage).takeIf { it.length >= 2 }
            ?: return ToolExecutionResult(false, null, "متن جدید یادداشت را مشخص کنید.")
        val newTitle = params?.optString("title", "")?.trim()?.takeIf { it.isNotBlank() } ?: target.title
        repository.updateNote(target.copy(title = newTitle, content = newContent))
        val verified = repository.getNoteById(target.id)
            ?: return ToolExecutionResult(false, null, "به‌روزرسانی یادداشت تأیید نشد.")
        return ToolExecutionResult(
            executed = true,
            actionTag = "NOTE_UPDATED",
            summaryText = "یادداشت **«${verified.title}»** با موفقیت ویرایش شد.",
            createdEntityId = verified.id,
            actionModule = AssistantModule.NOTES.key
        )
    }

    suspend fun requestDeleteNote(params: JSONObject?, userMessage: String): ToolExecutionResult {
        val notes = repository.getNotesOnce()
        if (notes.isEmpty()) return ToolExecutionResult(false, null, "یادداشتی برای حذف وجود ندارد.")
        val query = params?.optString("query", "")?.trim()?.takeIf { it.isNotBlank() }
            ?: params?.optString("title", "")?.trim().orEmpty()
        val target = notes.firstOrNull {
            (query.isNotBlank() && (it.title.contains(query, true) || it.content.contains(query, true))) ||
                userMessage.contains(it.title, true)
        } ?: notes.first()

        val payload = JSONObject().apply {
            put("noteId", target.id)
            put("title", target.title)
        }.toString()
        return ToolExecutionResult(
            executed = false,
            actionTag = null,
            summaryText = "آیا مطمئن هستید یادداشت **«${target.title}»** حذف شود؟",
            pendingConfirmationType = "DELETE_NOTE",
            pendingConfirmationPayload = payload,
            createdEntityId = target.id,
            actionModule = AssistantModule.NOTES.key
        )
    }

    suspend fun confirmDeleteNote(payloadJson: String?): ToolExecutionResult {
        val json = payloadJson?.let { runCatching { JSONObject(it) }.getOrNull() }
        val noteId = json?.optLong("noteId", 0L) ?: 0L
        val note = repository.getNoteById(noteId)
            ?: return ToolExecutionResult(false, null, "یادداشت مورد نظر دیگر وجود ندارد.")
        repository.deleteNote(noteId)
        if (repository.getNoteById(noteId) != null) {
            return ToolExecutionResult(false, null, "حذف یادداشت در پایگاه‌داده تأیید نشد.")
        }
        return ToolExecutionResult(
            executed = true,
            actionTag = "NOTE_DELETED",
            summaryText = "یادداشت **«${note.title}»** با تأیید شما حذف شد.",
            actionModule = AssistantModule.NOTES.key
        )
    }

    // -------- Dashboard Stats & Categories --------
    suspend fun getDashboardStats(): ToolExecutionResult {
        val today = JalaliCalendar.todayEpochDay()
        val allTasks = repository.getAllActivitiesOnce()
        val todayTasks = allTasks.filter { it.dateEpochDay == today }
        val doneToday = todayTasks.count { it.isCompleted }
        val totalDone = allTasks.count { it.isCompleted }
        val taskRate = if (allTasks.isEmpty()) 0 else ((totalDone * 100.0) / allTasks.size).roundToInt()

        val goals = repository.getGoalsOnce()
        val activeGoals = goals.count { it.status == "ACTIVE" }
        val completedGoals = goals.count { it.status == "COMPLETED" }

        val habits = repository.getHabitsOnce().filter { it.status == "ACTIVE" }
        val bestStreak = habits.maxOfOrNull { it.bestStreak } ?: 0
        val notesCount = repository.getNotesOnce().size
        val routinesCount = repository.getRoutinesOnce().size

        val summary = buildString {
            append("**آمار واقعی عملکرد شما در همراه تک۱:**\n")
            append("• **فعالیت‌های امروز**: ${PersianTextUtils.formatInt(doneToday)} انجام‌شده از ${PersianTextUtils.formatInt(todayTasks.size)}\n")
            append("• **نرخ تکمیل کل فعالیت‌ها**: ${PersianTextUtils.formatInt(taskRate)}٪ (${PersianTextUtils.formatInt(totalDone)} از ${PersianTextUtils.formatInt(allTasks.size)})\n")
            append("• **اهداف**: ${PersianTextUtils.formatInt(activeGoals)} فعال | ${PersianTextUtils.formatInt(completedGoals)} تکمیل‌شده\n")
            append("• **عادت‌ها**: ${PersianTextUtils.formatInt(habits.size)} عادت فعال (بهترین زنجیره: ${PersianTextUtils.formatInt(bestStreak)} روز)\n")
            append("• **روتین‌ها**: ${PersianTextUtils.formatInt(routinesCount)} | **یادداشت‌ها**: ${PersianTextUtils.formatInt(notesCount)}")
        }
        return ToolExecutionResult(
            executed = true,
            actionTag = "DASHBOARD_STATS",
            summaryText = summary,
            actionModule = AssistantModule.STATS.key,
            actionDataJson = ActionCardPayloadCodec.encodeSummaryCard(
                type = "STATS",
                title = "آمار و عملکرد",
                subtitle = "${PersianTextUtils.formatInt(activeGoals)} هدف فعال • ${PersianTextUtils.formatInt(doneToday)}/${PersianTextUtils.formatInt(todayTasks.size)} کار امروز",
                metricValue = "${PersianTextUtils.formatInt(taskRate)}٪"
            )
        )
    }

    suspend fun listCategories(): ToolExecutionResult {
        val categories = repository.getCategoriesOnce()
        if (categories.isEmpty()) {
            return ToolExecutionResult(true, "LIST_CATEGORIES", "دسته‌بندی‌ای ثبت نشده است.", actionModule = AssistantModule.CATEGORIES.key)
        }
        val lines = categories.mapIndexed { idx, c -> "${PersianTextUtils.formatInt(idx + 1)}. ${c.name}" }
        return ToolExecutionResult(
            executed = true,
            actionTag = "LIST_CATEGORIES",
            summaryText = "دسته‌بندی‌های موجود در برنامه:\n${lines.joinToString("\n")}",
            actionModule = AssistantModule.CATEGORIES.key
        )
    }

    // -------- User Profile & Safe Settings --------
    suspend fun getUserProfile(): ToolExecutionResult {
        val repo = preferencesRepository ?: return ToolExecutionResult(
            executed = false,
            actionTag = null,
            summaryText = "دسترسی به مخزن پروفایل کاربر در این محیط فعال نیست."
        )
        val prefs = repo.preferencesFlow.first()
        return ToolExecutionResult(
            executed = true,
            actionTag = "GET_USER_PROFILE",
            summaryText = "**اطلاعات پروفایل شما:**\n• نام: **${prefs.userName}**\n• بیوگرافی: ${prefs.userBio}",
            actionModule = AssistantModule.PROFILE_SETTINGS.key
        )
    }

    suspend fun updateUserProfile(params: JSONObject?, userMessage: String): ToolExecutionResult {
        val repo = preferencesRepository ?: return ToolExecutionResult(
            executed = false,
            actionTag = null,
            summaryText = "ذخیره‌ساز تنظیمات پروفایل در دسترس نیست."
        )
        val current = repo.preferencesFlow.first()
        val nameFromParam = params?.optString("userName", "")?.trim()?.takeIf { it.isNotBlank() }
        val bioFromParam = params?.optString("userBio", "")?.trim()?.takeIf { it.isNotBlank() }
        val extractedName = nameFromParam ?: extractProfileName(userMessage)
        val newName = extractedName ?: current.userName
        val newBio = bioFromParam ?: current.userBio
        if (extractedName == null && bioFromParam == null) {
            return ToolExecutionResult(false, null, "لطفاً نام جدید را مشخص کنید (مثلاً «اسم من رو علی بذار»).")
        }
        repo.updateProfile(newName, newBio)
        val verified = repo.preferencesFlow.first()
        return ToolExecutionResult(
            executed = true,
            actionTag = "PROFILE_UPDATED",
            summaryText = "پروفایل شما با نام **«${verified.userName}»** به‌روزرسانی و ذخیره شد.",
            actionModule = AssistantModule.PROFILE_SETTINGS.key
        )
    }

    suspend fun getAppSettings(): ToolExecutionResult {
        val repo = preferencesRepository ?: return ToolExecutionResult(
            executed = false,
            actionTag = null,
            summaryText = "دسترسی به مخزن تنظیمات برنامه در این محیط فعال نیست."
        )
        val prefs = repo.preferencesFlow.first()
        val personality = AssistantPersonality.fromKey(prefs.assistantPersonalityKey)
        val summary = buildString {
            append("**وضعیت تنظیمات فعلی برنامه:**\n")
            append("• شخصیت دستیار: **${personality.persianLabel}**\n")
            append("• اعداد فارسی: ${if (prefs.usePersianDigits) "فعال" else "غیرفعال"}\n")
            append("• اعلان‌ها: ${if (prefs.notificationsEnabled) "فعال" else "غیرفعال"}\n")
            append("• مرور روزانه: ${if (prefs.dailySummaryEnabled) "فعال (${PersianTextUtils.formatTime(prefs.dailySummaryHour, prefs.dailySummaryMinute, true)})" else "غیرفعال"}")
        }
        return ToolExecutionResult(
            executed = true,
            actionTag = "GET_APP_SETTINGS",
            summaryText = summary,
            actionModule = AssistantModule.PROFILE_SETTINGS.key
        )
    }

    suspend fun updateAppSettings(params: JSONObject?, userMessage: String): ToolExecutionResult {
        val repo = preferencesRepository ?: return ToolExecutionResult(
            executed = false,
            actionTag = null,
            summaryText = "ذخیره‌ساز تنظیمات برنامه در دسترس نیست."
        )
        val norm = PersianNumberAndDateParser.normalizeForParsing(userMessage)
        val changes = mutableListOf<String>()

        if (params?.has("usePersianDigits") == true) {
            val enable = params.optBoolean("usePersianDigits", true)
            repo.setUsePersianDigits(enable)
            changes.add("اعداد فارسی ${if (enable) "فعال" else "غیرفعال"} شد")
        } else if (norm.contains("اعداد فارسی") || norm.contains("ارقام فارسی")) {
            val enable = !norm.contains("غیرفعال") && !norm.contains("خاموش")
            repo.setUsePersianDigits(enable)
            changes.add("اعداد فارسی ${if (enable) "فعال" else "غیرفعال"} شد")
        }

        if (params?.has("notificationsEnabled") == true) {
            val enable = params.optBoolean("notificationsEnabled", true)
            repo.setNotificationsEnabled(enable)
            changes.add("اعلان‌ها ${if (enable) "فعال" else "غیرفعال"} شد")
        } else if (norm.contains("اعلان") || norm.contains("نوتیفیکیشن")) {
            val enable = !norm.contains("غیرفعال") && !norm.contains("خاموش") && !norm.contains("قطع")
            repo.setNotificationsEnabled(enable)
            changes.add("اعلان‌ها ${if (enable) "فعال" else "غیرفعال"} شد")
        }

        params?.optString("personality", "")?.trim()?.takeIf { it.isNotBlank() }?.let { key ->
            val p = AssistantPersonality.fromKey(key)
            repo.setAssistantPersonality(p.key)
            changes.add("شخصیت دستیار به «${p.persianLabel}» تغییر کرد")
        } ?: run {
            val matchedPersonality = when {
                norm.contains("خلاصه") || norm.contains("کوتاه") -> AssistantPersonality.CONCISE
                norm.contains("شاعرانه") -> AssistantPersonality.POETIC
                norm.contains("شوخ") -> AssistantPersonality.HUMOROUS
                norm.contains("قاطع") || norm.contains("جدی") -> AssistantPersonality.BOLD
                norm.contains("انگیزشی") -> AssistantPersonality.MOTIVATIONAL
                else -> null
            }
            if (matchedPersonality != null && (norm.contains("لحن") || norm.contains("شخصیت") || norm.contains("سبک"))) {
                repo.setAssistantPersonality(matchedPersonality.key)
                changes.add("شخصیت دستیار به «${matchedPersonality.persianLabel}» تغییر کرد")
            }
        }

        if (changes.isEmpty()) {
            return ToolExecutionResult(
                executed = false,
                actionTag = null,
                summaryText = "فقط تنظیمات مجاز کاربر (اعداد فارسی، اعلان‌ها، شخصیت دستیار) قابل تغییر از طریق گفتگو هستند. لطفاً تنظیم مورد نظر را دقیق بفرمایید."
            )
        }
        return ToolExecutionResult(
            executed = true,
            actionTag = "SETTINGS_UPDATED",
            summaryText = "تنظیمات با موفقیت به‌روزرسانی شد:\n• ${changes.joinToString("\n• ")}",
            actionModule = AssistantModule.PROFILE_SETTINGS.key
        )
    }

    // -------- Clear Session History (Confirmation gated) --------
    fun requestClearSessionHistory(sessionId: Long): ToolExecutionResult {
        val payload = JSONObject().apply { put("sessionId", sessionId) }.toString()
        return ToolExecutionResult(
            executed = false,
            actionTag = null,
            summaryText = "آیا مطمئن هستید تمام پیام‌های این گفتگو پاک شود؟ این کار قابل بازگشت نیست.",
            pendingConfirmationType = "CLEAR_SESSION_HISTORY",
            pendingConfirmationPayload = payload,
            actionModule = AssistantModule.MEMORY_HISTORY.key
        )
    }

    suspend fun confirmClearSessionHistory(payloadJson: String?, fallbackSessionId: Long): ToolExecutionResult {
        val json = payloadJson?.let { runCatching { JSONObject(it) }.getOrNull() }
        val sessionId = json?.optLong("sessionId", fallbackSessionId)?.takeIf { it > 0L } ?: fallbackSessionId
        repository.clearSessionMessages(sessionId)
        val remaining = repository.getRecentAssistantMessagesForSessionOnce(sessionId, 5)
        if (remaining.isNotEmpty()) {
            return ToolExecutionResult(false, null, "پاک‌سازی تاریخچه گفتگو در پایگاه‌داده تأیید نشد.")
        }
        return ToolExecutionResult(
            executed = true,
            actionTag = "SESSION_HISTORY_CLEARED",
            summaryText = "تاریخچه پیام‌های این گفتگو با تأیید شما پاک شد.",
            actionModule = AssistantModule.MEMORY_HISTORY.key
        )
    }

    private fun extractNoteContent(raw: String): String {
        val colonIdx = raw.indexOfAny(charArrayOf(':', '：'))
        if (colonIdx in 1 until raw.length - 1) {
            return raw.substring(colonIdx + 1).trim()
        }
        return raw
            .replace(Regex("(?<![\\p{L}\\p{N}])(این\\s+رو|اینو|این\\s+یادداشت\\s+رو|یادداشت\\s+کن|یادداشت\\s+بساز|یادداشت\\s+جدید|برای\\s+بعد\\s+نگه\\s+دار|ذخیره\\s+کن|ثبت\\s+کن|لطفاً|لطفا)(?![\\p{L}\\p{N}])"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun extractProfileName(raw: String): String? {
        val norm = PersianNumberAndDateParser.normalizeForParsing(raw)
        Regex("(?:اسم|نام)\\s*(?:من|کاربر)?\\s*(?:رو|را)?\\s*(?:به)?\\s*([\\p{L}\\s]{2,25})\\s*(?:بذار|بگذار|تغییر بده|ثبت کن|کن)").find(norm)?.let {
            val name = it.groupValues[1].trim()
            if (name.isNotBlank()) return name
        }
        Regex("اسمم\\s+([\\p{L}\\s]{2,25})\\s*(?:هست|است|بذار)").find(norm)?.let {
            val name = it.groupValues[1].trim()
            if (name.isNotBlank()) return name
        }
        return null
    }
}
