package com.example.domain.assistant

import com.example.data.local.entity.ActivityTaskEntity
import com.example.data.local.entity.GoalEntity
import com.example.data.local.entity.GoalMilestoneEntity
import com.example.data.local.entity.IdempotencyRecordEntity
import com.example.data.repository.PlannerRepository
import com.example.domain.assistant.action.ActionCardPayloadCodec
import com.example.domain.assistant.action.AssistantModule
import com.example.domain.assistant.action.PersianNumberAndDateParser
import com.example.utilities.JalaliCalendar
import com.example.utilities.PersianTextUtils
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

class GoalManagementEngine(
    private val repository: PlannerRepository
) {

    sealed class GoalLookupResult {
        data class Found(val goal: GoalEntity) : GoalLookupResult()
        data class Ambiguous(val candidates: List<GoalEntity>) : GoalLookupResult()
        data object NotFound : GoalLookupResult()
    }

    suspend fun createGoal(
        params: JSONObject?,
        userMessage: String,
        idempotencyKey: String? = null
    ): ToolExecutionResult {
        if (!idempotencyKey.isNullOrBlank()) {
            repository.getIdempotencyRecord(idempotencyKey)?.let { existing ->
                val verified = existing.createdEntityId?.let { repository.getGoalById(it) }
                return ToolExecutionResult(
                    executed = true,
                    actionTag = existing.resultTag,
                    summaryText = existing.resultMessage,
                    createdEntityId = existing.createdEntityId,
                    actionModule = AssistantModule.GOALS.key,
                    actionDataJson = verified?.let { ActionCardPayloadCodec.encodeGoalCard(it) }
                )
            }
        }

        val today = JalaliCalendar.todayEpochDay()
        val normalized = PersianNumberAndDateParser.normalizeForParsing(userMessage)
        val parsedTarget = PersianNumberAndDateParser.parseNumericTarget(userMessage)
        val paramTarget = params?.takeIf { it.has("targetAmount") && !it.isNull("targetAmount") }
            ?.optDouble("targetAmount", -1.0)?.takeIf { it > 0.0 }
        val targetAmount = paramTarget ?: parsedTarget?.amount
        val amountUnit = params?.optString("amountUnit", "")?.trim()?.takeIf { it.isNotBlank() }
            ?: parsedTarget?.unit
            ?: ""
        val currentAmount = params?.takeIf { it.has("currentAmount") && !it.isNull("currentAmount") }
            ?.optDouble("currentAmount", 0.0)?.coerceAtLeast(0.0) ?: 0.0

        val rawTitle = params?.optString("title", "")?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: PersianNumberAndDateParser.extractTitleForGoal(userMessage)
                .ifBlank { extractGoalTitleFallback(userMessage) }

        if (rawTitle.isBlank() || rawTitle.length < 2) {
            return ToolExecutionResult(
                executed = false,
                actionTag = null,
                summaryText = "بله، حتماً. برای ثبت هدف فقط این موارد را بگو:\n\n۱. **عنوان هدف** چیست؟\n۲. **مقدار یا مبلغ هدف** (در صورت وجود) و **تاریخ پایان** هدف چه زمانی است؟"
            )
        }

        val daysFromNow = params?.takeIf { it.has("daysFromNow") && !it.isNull("daysFromNow") }
            ?.optLong("daysFromNow", -1L)
            ?.takeIf { it in 1L..3650L }
            ?: PersianNumberAndDateParser.parseDeadlineDaysOffset(userMessage, today)
            ?: inferGoalDaysOffset(normalized, today)

        val endDay = today + daysFromNow
        val priority = params?.optInt("priority", 2)?.coerceIn(1, 3) ?: 2
        val description = params?.optString("description", "")?.trim().orEmpty()
        val initialProgress = if (targetAmount != null && targetAmount > 0.0) {
            ((currentAmount / targetAmount) * 100.0).roundToInt().coerceIn(0, 100)
        } else {
            params?.optInt("progress", 0)?.coerceIn(0, 100) ?: 0
        }

        val categoryId = params?.takeIf { it.has("categoryId") && !it.isNull("categoryId") }
            ?.optLong("categoryId", -1L)?.takeIf { it > 0L }
            ?: inferGoalCategoryId(rawTitle, amountUnit)

        val id = repository.saveGoal(
            GoalEntity(
                title = rawTitle,
                description = description,
                categoryId = categoryId,
                startEpochDay = today,
                endEpochDay = endDay,
                status = if (initialProgress >= 100) "COMPLETED" else "ACTIVE",
                progress = initialProgress,
                priority = priority,
                targetAmount = targetAmount,
                currentAmount = currentAmount,
                amountUnit = amountUnit
            )
        )
        val verified = repository.getGoalById(id)
            ?: return ToolExecutionResult(false, null, "ذخیره هدف در پایگاه‌داده تأیید نشد.")

        val endLabel = JalaliCalendar.epochDayToJalali(endDay).formatShort(true)
        val targetDetails = if (verified.targetAmount != null && verified.targetAmount > 0.0) {
            "\nمبلغ/مقدار هدف: **${PersianTextUtils.formatAmount(verified.targetAmount, verified.amountUnit, true)}**" +
                "\nباقیمانده: **${PersianTextUtils.formatAmount((verified.targetAmount - verified.currentAmount).coerceAtLeast(0.0), verified.amountUnit, true)}**"
        } else ""
        val summary = "هدف **«${verified.title}»** با موفقیت در برنامه ذخیره و در پایگاه‌داده تأیید شد (شناسه ${PersianTextUtils.formatInt(verified.id.toInt())}، مهلت پایان: $endLabel).$targetDetails"

        if (!idempotencyKey.isNullOrBlank()) {
            repository.saveIdempotencyRecord(
                IdempotencyRecordEntity(
                    idempotencyKey = idempotencyKey,
                    operationType = "CREATE_GOAL",
                    resultTag = "GOAL_CREATED",
                    resultMessage = summary,
                    createdEntityId = verified.id
                )
            )
        }

        return ToolExecutionResult(
            executed = true,
            actionTag = "GOAL_CREATED",
            summaryText = summary,
            createdEntityId = verified.id,
            actionModule = AssistantModule.GOALS.key,
            actionDataJson = ActionCardPayloadCodec.encodeGoalCard(verified)
        )
    }

    suspend fun listGoals(params: JSONObject? = null): ToolExecutionResult {
        val statusFilter = params?.optString("status", "")?.trim()?.uppercase().orEmpty()
        val allGoals = repository.getGoalsOnce()
        val goals = when (statusFilter) {
            "ACTIVE" -> allGoals.filter { it.status == "ACTIVE" }
            "COMPLETED" -> allGoals.filter { it.status == "COMPLETED" }
            "NOT_STARTED" -> allGoals.filter { it.status == "NOT_STARTED" }
            else -> allGoals.filter { it.status != "ARCHIVED" }
        }
        if (goals.isEmpty()) {
            return ToolExecutionResult(
                executed = true,
                actionTag = "LIST_GOALS",
                summaryText = "در حال حاضر هیچ هدفی در برنامه ثبت نشده است. اگر هدفی در ذهن داری بگو تا همین الان ثبتش کنم.",
                actionModule = AssistantModule.GOALS.key
            )
        }
        val today = JalaliCalendar.todayEpochDay()
        val lines = goals.mapIndexed { idx, g -> formatGoalLine(idx + 1, g, today) }
        val cardJson = if (goals.size == 1) {
            ActionCardPayloadCodec.encodeGoalCard(goals.first())
        } else {
            val arr = JSONArray()
            goals.take(5).forEach { arr.put(JSONObject(ActionCardPayloadCodec.encodeGoalCard(it))) }
            JSONObject().apply {
                put("type", "GOAL_LIST")
                put("count", goals.size)
                put("items", arr)
            }.toString()
        }
        return ToolExecutionResult(
            executed = true,
            actionTag = "LIST_GOALS",
            summaryText = "فهرست اهداف ثبت‌شده شما (${PersianTextUtils.formatInt(goals.size)} هدف):\n\n${lines.joinToString("\n\n")}",
            createdEntityId = goals.firstOrNull()?.id,
            actionModule = AssistantModule.GOALS.key,
            actionDataJson = cardJson
        )
    }

    suspend fun getGoalDetail(
        params: JSONObject?,
        userMessage: String,
        lastReferencedGoalId: Long? = null
    ): ToolExecutionResult {
        return when (val lookup = resolveTargetGoal(params, userMessage, lastReferencedGoalId)) {
            GoalLookupResult.NotFound -> ToolExecutionResult(
                executed = false,
                actionTag = null,
                summaryText = "هدفی مطابق درخواست شما در برنامه پیدا نشد."
            )
            is GoalLookupResult.Ambiguous -> buildDisambiguationResult(lookup.candidates, "مشاهده جزئیات")
            is GoalLookupResult.Found -> {
                val g = lookup.goal
                val today = JalaliCalendar.todayEpochDay()
                val milestones = repository.getGoalMilestonesOnce(g.id)
                val tasks = repository.getAllActivitiesOnce().filter { it.goalId == g.id && !it.isArchived }
                val sb = StringBuilder(formatGoalLine(1, g, today))
                if (milestones.isNotEmpty() || tasks.isNotEmpty()) {
                    sb.append("\n• گام‌های ثبت‌شده: ${PersianTextUtils.formatInt(tasks.size)} فعالیت (${PersianTextUtils.formatInt(tasks.count { it.isCompleted })} تکمیل‌شده)، ${PersianTextUtils.formatInt(milestones.size)} مایلستون")
                }
                ToolExecutionResult(
                    executed = true,
                    actionTag = "GOAL_DETAIL",
                    summaryText = sb.toString(),
                    createdEntityId = g.id,
                    actionModule = AssistantModule.GOALS.key,
                    actionDataJson = ActionCardPayloadCodec.encodeGoalCard(g)
                )
            }
        }
    }

    suspend fun searchGoals(params: JSONObject?, userMessage: String): ToolExecutionResult {
        val rawQuery = params?.optString("query", "")?.trim()?.takeIf { it.isNotBlank() }
            ?: userMessage.replace(Regex("(جستجو|بگرد|پیدا کن|در اهداف|هدف|اهداف|رو|را|بده|نشون)"), " ")
                .replace(Regex("\\s+"), " ").trim()
        val matches = if (rawQuery.isBlank()) repository.getGoalsOnce() else repository.searchGoalsOnce(rawQuery)
        if (matches.isEmpty()) {
            return ToolExecutionResult(
                executed = true,
                actionTag = "SEARCH_GOALS",
                summaryText = "هیچ هدفی با عبارت «$rawQuery» یافت نشد.",
                actionModule = AssistantModule.GOALS.key
            )
        }
        val today = JalaliCalendar.todayEpochDay()
        val lines = matches.mapIndexed { idx, g -> formatGoalLine(idx + 1, g, today) }
        return ToolExecutionResult(
            executed = true,
            actionTag = "SEARCH_GOALS",
            summaryText = "نتایج جستجو در اهداف برای «$rawQuery»:\n\n${lines.joinToString("\n\n")}",
            createdEntityId = matches.firstOrNull()?.id,
            actionModule = AssistantModule.GOALS.key,
            actionDataJson = matches.firstOrNull()?.let { ActionCardPayloadCodec.encodeGoalCard(it) }
        )
    }

    suspend fun updateGoal(
        params: JSONObject?,
        userMessage: String,
        lastReferencedGoalId: Long? = null
    ): ToolExecutionResult {
        return when (val lookup = resolveTargetGoal(params, userMessage, lastReferencedGoalId)) {
            GoalLookupResult.NotFound -> ToolExecutionResult(
                executed = false,
                actionTag = null,
                summaryText = "هنوز هدفی برای ویرایش پیدا نشد. ابتدا یک هدف بسازید یا نام دقیق آن را بفرمایید."
            )
            is GoalLookupResult.Ambiguous -> buildDisambiguationResult(lookup.candidates, "ویرایش")
            is GoalLookupResult.Found -> {
                val target = lookup.goal
                val today = JalaliCalendar.todayEpochDay()
                val parsedAmount = PersianNumberAndDateParser.parseNumericTarget(userMessage)
                val paramTarget = params?.takeIf { it.has("targetAmount") && !it.isNull("targetAmount") }
                    ?.optDouble("targetAmount", -1.0)?.takeIf { it > 0.0 }
                val newTargetAmount = paramTarget ?: parsedAmount?.amount ?: target.targetAmount
                val newUnit = params?.optString("amountUnit", "")?.trim()?.takeIf { it.isNotBlank() }
                    ?: parsedAmount?.unit?.takeIf { it.isNotBlank() }
                    ?: target.amountUnit.ifBlank { if (newTargetAmount != null) "تومان" else "" }

                val paramCurrent = params?.takeIf { it.has("currentAmount") && !it.isNull("currentAmount") }
                    ?.optDouble("currentAmount", -1.0)?.takeIf { it >= 0.0 }
                val newCurrentAmount = paramCurrent ?: target.currentAmount

                val newDays = params?.takeIf { it.has("daysFromNow") && !it.isNull("daysFromNow") }
                    ?.optLong("daysFromNow", -1L)?.takeIf { it in 1L..3650L }
                    ?: PersianNumberAndDateParser.parseDeadlineDaysOffset(userMessage, today)
                val newEndDay = if (newDays != null) today + newDays else target.endEpochDay

                val paramNewTitle = params?.optString("newTitle", "")?.trim()?.takeIf { it.isNotBlank() }
                val updatedTitle = when {
                    paramNewTitle != null -> paramNewTitle
                    newTargetAmount != null && newTargetAmount != target.targetAmount &&
                        (target.title.startsWith("پس‌انداز") || target.title.startsWith("پس انداز")) ->
                        "پس‌انداز ${PersianTextUtils.formatCompactAmount(newTargetAmount, newUnit, true)}"
                    else -> target.title
                }

                val newProgress = if (newTargetAmount != null && newTargetAmount > 0.0) {
                    ((newCurrentAmount / newTargetAmount) * 100.0).roundToInt().coerceIn(0, 100)
                } else {
                    params?.takeIf { it.has("progress") && !it.isNull("progress") }
                        ?.optInt("progress", target.progress)?.coerceIn(0, 100) ?: target.progress
                }
                val newStatus = if (newProgress >= 100) "COMPLETED" else target.status

                val updated = target.copy(
                    title = updatedTitle,
                    targetAmount = newTargetAmount,
                    currentAmount = newCurrentAmount,
                    amountUnit = newUnit,
                    endEpochDay = newEndDay,
                    progress = newProgress,
                    status = newStatus,
                    completedAt = if (newStatus == "COMPLETED") (target.completedAt ?: System.currentTimeMillis()) else null
                )
                repository.updateGoal(updated)
                val verified = repository.getGoalById(target.id)
                    ?: return ToolExecutionResult(false, null, "تغییر هدف در پایگاه‌داده تأیید نشد.")

                val amountNote = if (verified.targetAmount != null && verified.targetAmount > 0.0) {
                    val remaining = (verified.targetAmount - verified.currentAmount).coerceAtLeast(0.0)
                    "\nمقدار جدید هدف: **${PersianTextUtils.formatAmount(verified.targetAmount, verified.amountUnit, true)}** (باقیمانده: ${PersianTextUtils.formatAmount(remaining, verified.amountUnit, true)}، پیشرفت: ${PersianTextUtils.formatInt(verified.progress)}٪)"
                } else ""
                val deadlineNote = verified.endEpochDay?.let {
                    "\nمهلت: ${JalaliCalendar.epochDayToJalali(it).formatShort(true)}"
                }.orEmpty()

                ToolExecutionResult(
                    executed = true,
                    actionTag = "GOAL_UPDATED",
                    summaryText = "هدف **«${verified.title}»** با موفقیت به‌روزرسانی و در پایگاه‌داده ذخیره شد.$amountNote$deadlineNote",
                    createdEntityId = verified.id,
                    actionModule = AssistantModule.GOALS.key,
                    actionDataJson = ActionCardPayloadCodec.encodeGoalCard(verified)
                )
            }
        }
    }

    suspend fun updateGoalProgress(
        params: JSONObject?,
        userMessage: String,
        lastReferencedGoalId: Long? = null
    ): ToolExecutionResult {
        return when (val lookup = resolveTargetGoal(params, userMessage, lastReferencedGoalId)) {
            GoalLookupResult.NotFound -> ToolExecutionResult(false, null, "هدفی برای ثبت پیشرفت پیدا نشد.")
            is GoalLookupResult.Ambiguous -> buildDisambiguationResult(lookup.candidates, "ثبت پیشرفت")
            is GoalLookupResult.Found -> {
                val target = lookup.goal
                val norm = PersianNumberAndDateParser.normalizeForParsing(userMessage)
                val parsedAmount = PersianNumberAndDateParser.parseNumericTarget(userMessage)
                val addAmount = params?.takeIf { it.has("addAmount") && !it.isNull("addAmount") }
                    ?.optDouble("addAmount", -1.0)?.takeIf { it > 0.0 }
                    ?: if (parsedAmount != null && (norm.contains("اضافه") || norm.contains("پس انداز") || norm.contains("پسانداز") || norm.contains("جمع") || norm.contains("بیشتر"))) {
                        parsedAmount.amount
                    } else null

                val explicitCurrent = params?.takeIf { it.has("currentAmount") && !it.isNull("currentAmount") }
                    ?.optDouble("currentAmount", -1.0)?.takeIf { it >= 0.0 }
                val pctMatch = Regex("(\\d{1,3})\\s*(?:درصد|%|٪)").find(norm)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(0, 100)
                    ?: params?.takeIf { it.has("progress") && !it.isNull("progress") }?.optInt("progress", -1)?.takeIf { it in 0..100 }

                val newCurrent = when {
                    addAmount != null -> target.currentAmount + addAmount
                    explicitCurrent != null -> explicitCurrent
                    parsedAmount != null && target.targetAmount != null -> parsedAmount.amount
                    else -> target.currentAmount
                }.coerceAtLeast(0.0)

                val newProgress = when {
                    target.targetAmount != null && target.targetAmount > 0.0 && (addAmount != null || explicitCurrent != null || parsedAmount != null) ->
                        ((newCurrent / target.targetAmount) * 100.0).roundToInt().coerceIn(0, 100)
                    pctMatch != null -> pctMatch
                    else -> return ToolExecutionResult(
                        executed = false,
                        actionTag = null,
                        summaryText = "لطفاً مقدار یا درصد پیشرفت را مشخص کنید (مثلاً «۲ میلیون اضافه کن» یا «پیشرفت ۵۰ درصد»)."
                    )
                }

                val newStatus = if (newProgress >= 100) "COMPLETED" else if (target.status == "NOT_STARTED" && newProgress > 0) "ACTIVE" else target.status
                repository.updateGoal(
                    target.copy(
                        currentAmount = newCurrent,
                        progress = newProgress,
                        status = newStatus,
                        completedAt = if (newStatus == "COMPLETED") System.currentTimeMillis() else null
                    )
                )
                val verified = repository.getGoalById(target.id)
                    ?: return ToolExecutionResult(false, null, "ثبت پیشرفت در پایگاه‌داده تأیید نشد.")

                val detail = if (verified.targetAmount != null && verified.targetAmount > 0.0) {
                    val rem = (verified.targetAmount - verified.currentAmount).coerceAtLeast(0.0)
                    "\nانجام‌شده: **${PersianTextUtils.formatAmount(verified.currentAmount, verified.amountUnit, true)}** از ${PersianTextUtils.formatAmount(verified.targetAmount, verified.amountUnit, true)} | باقیمانده: **${PersianTextUtils.formatAmount(rem, verified.amountUnit, true)}**"
                } else ""
                ToolExecutionResult(
                    executed = true,
                    actionTag = "GOAL_PROGRESS_UPDATED",
                    summaryText = "پیشرفت هدف **«${verified.title}»** به **${PersianTextUtils.formatInt(verified.progress)}٪** به‌روزرسانی شد.$detail",
                    createdEntityId = verified.id,
                    actionModule = AssistantModule.GOALS.key,
                    actionDataJson = ActionCardPayloadCodec.encodeGoalCard(verified)
                )
            }
        }
    }

    suspend fun completeGoal(
        params: JSONObject?,
        userMessage: String,
        lastReferencedGoalId: Long? = null
    ): ToolExecutionResult {
        return when (val lookup = resolveTargetGoal(params, userMessage, lastReferencedGoalId)) {
            GoalLookupResult.NotFound -> ToolExecutionResult(false, null, "هدفی برای تکمیل یافت نشد.")
            is GoalLookupResult.Ambiguous -> buildDisambiguationResult(lookup.candidates, "تکمیل")
            is GoalLookupResult.Found -> {
                val target = lookup.goal
                val doneAmount = target.targetAmount ?: target.currentAmount
                repository.updateGoal(
                    target.copy(
                        status = "COMPLETED",
                        progress = 100,
                        currentAmount = doneAmount,
                        completedAt = System.currentTimeMillis()
                    )
                )
                val verified = repository.getGoalById(target.id)
                    ?: return ToolExecutionResult(false, null, "تکمیل هدف در پایگاه‌داده تأیید نشد.")
                ToolExecutionResult(
                    executed = true,
                    actionTag = "GOAL_COMPLETED",
                    summaryText = "تبریک! هدف **«${verified.title}»** با ۱۰۰٪ پیشرفت تکمیل شد.",
                    createdEntityId = verified.id,
                    actionModule = AssistantModule.GOALS.key,
                    actionDataJson = ActionCardPayloadCodec.encodeGoalCard(verified)
                )
            }
        }
    }

    suspend fun summarizeGoals(): ToolExecutionResult {
        val goals = repository.getGoalsOnce().filter { it.status != "ARCHIVED" }
        if (goals.isEmpty()) {
            return ToolExecutionResult(
                executed = true,
                actionTag = "GOALS_SUMMARY",
                summaryText = "هنوز هدفی ثبت نشده است تا خلاصه پیشرفت تهیه شود.",
                actionModule = AssistantModule.GOALS.key
            )
        }
        val today = JalaliCalendar.todayEpochDay()
        val active = goals.filter { it.status == "ACTIVE" }
        val completed = goals.filter { it.status == "COMPLETED" }
        val overdue = active.filter { it.endEpochDay != null && it.endEpochDay < today }
        val avgProgress = goals.map { it.progress }.average().roundToInt()

        val financialGoals = goals.filter { it.targetAmount != null && it.targetAmount > 0.0 }
        val financialLine = if (financialGoals.isNotEmpty()) {
            val totalTarget = financialGoals.sumOf { it.targetAmount ?: 0.0 }
            val totalCurrent = financialGoals.sumOf { it.currentAmount }
            val unit = financialGoals.firstOrNull { it.amountUnit.isNotBlank() }?.amountUnit ?: "تومان"
            "\n• مجموع اهداف عددی: ${PersianTextUtils.formatAmount(totalCurrent, unit, true)} از ${PersianTextUtils.formatAmount(totalTarget, unit, true)}"
        } else ""

        val summary = buildString {
            append("**خلاصه وضعیت اهداف شما:**\n")
            append("• کل اهداف: ${PersianTextUtils.formatInt(goals.size)} (فعال: ${PersianTextUtils.formatInt(active.size)} | تکمیل‌شده: ${PersianTextUtils.formatInt(completed.size)} | نیازمند توجه/عقب‌افتاده: ${PersianTextUtils.formatInt(overdue.size)})\n")
            append("• میانگین پیشرفت: **${PersianTextUtils.formatInt(avgProgress)}٪**")
            append(financialLine)
        }
        return ToolExecutionResult(
            executed = true,
            actionTag = "GOALS_SUMMARY",
            summaryText = summary,
            createdEntityId = active.firstOrNull()?.id ?: goals.firstOrNull()?.id,
            actionModule = AssistantModule.GOALS.key,
            actionDataJson = ActionCardPayloadCodec.encodeSummaryCard(
                type = "GOALS_SUMMARY",
                title = "خلاصه اهداف",
                subtitle = "${PersianTextUtils.formatInt(active.size)} هدف فعال • ${PersianTextUtils.formatInt(completed.size)} تکمیل‌شده",
                metricValue = "${PersianTextUtils.formatInt(avgProgress)}٪"
            )
        )
    }

    suspend fun splitGoal(params: JSONObject?, userMessage: String): ToolExecutionResult {
        val today = JalaliCalendar.todayEpochDay()
        val goals = repository.getGoalsOnce().filter { it.status != "ARCHIVED" }
        if (goals.isEmpty()) {
            return ToolExecutionResult(
                executed = false,
                actionTag = null,
                summaryText = "هنوز هدفی در برنامه ثبت نشده است. ابتدا عنوان و مهلت هدفت را بگو تا ثبتش کنم و بعد آن را به مراحل کوچک تقسیم کنیم."
            )
        }

        val goalId = params?.takeIf { it.has("goalId") && !it.isNull("goalId") }?.optLong("goalId")?.takeIf { it > 0 }
        val targetTitle = params?.optString("title", "")?.trim().orEmpty()
        val targetGoal = when {
            goalId != null -> goals.firstOrNull { it.id == goalId }
            targetTitle.isNotBlank() -> goals.firstOrNull { it.title.contains(targetTitle, ignoreCase = true) }
            else -> goals.firstOrNull { userMessage.contains(it.title, ignoreCase = true) }
        } ?: goals.first()

        val subtasksArray = params?.optJSONArray("subtasks")
        val extractedSubtasks = buildList {
            if (subtasksArray != null) {
                for (i in 0 until subtasksArray.length()) {
                    val item = subtasksArray.optString(i, "").trim()
                    if (item.isNotBlank()) add(item)
                }
            }
        }

        val finalSubtasks = if (extractedSubtasks.isNotEmpty()) {
            extractedSubtasks
        } else {
            listOf(
                "تعریف نقشه راه و منابع برای «${targetGoal.title}»",
                "انجام اولین گام عملی «${targetGoal.title}» (۳۰ دقیقه)",
                "بررسی موانع و تنظیم برنامه هفتگی «${targetGoal.title}»",
                "ارزیابی پیشرفت میانی «${targetGoal.title}»"
            )
        }

        val milestonesToSave = mutableListOf<GoalMilestoneEntity>()
        finalSubtasks.forEachIndexed { idx, stepTitle ->
            val taskId = repository.saveActivity(
                ActivityTaskEntity(
                    title = stepTitle,
                    goalId = targetGoal.id,
                    categoryId = targetGoal.categoryId,
                    dateEpochDay = today + idx.toLong(),
                    startTimeMinutes = (10 + idx).coerceAtMost(21) * 60,
                    durationMinutes = 45,
                    priority = if (idx == 0) 3 else 2
                )
            )
            milestonesToSave.add(
                GoalMilestoneEntity(
                    goalId = targetGoal.id,
                    title = stepTitle,
                    isCompleted = false,
                    orderIndex = idx,
                    targetEpochDay = today + idx.toLong(),
                    linkedActivityId = taskId
                )
            )
        }
        repository.saveGoalMilestones(milestonesToSave)
        val verifiedMilestones = repository.getGoalMilestonesOnce(targetGoal.id)

        return ToolExecutionResult(
            executed = true,
            actionTag = "GOAL_SPLIT",
            summaryText = "هدف **«${targetGoal.title}»** به ${PersianTextUtils.formatInt(finalSubtasks.size)} مرحله (مایلستون) قابل اجرا تقسیم و به تقویم روزهای آینده متصل شد (مجموع مایلستون‌های ثبت‌شده: ${PersianTextUtils.formatInt(verifiedMilestones.size)}):\n" +
                finalSubtasks.mapIndexed { i, t -> "${PersianTextUtils.formatInt(i + 1)}. $t" }.joinToString("\n"),
            createdEntityId = targetGoal.id,
            actionModule = AssistantModule.GOALS.key,
            actionDataJson = ActionCardPayloadCodec.encodeGoalCard(targetGoal)
        )
    }

    suspend fun checkDelayedGoalsAndSuggest(): ToolExecutionResult {
        val today = JalaliCalendar.todayEpochDay()
        val activeGoals = repository.getGoalsOnce().filter { it.status == "ACTIVE" }
        if (activeGoals.isEmpty()) {
            return ToolExecutionResult(
                executed = true,
                actionTag = "DELAYED_GOALS",
                summaryText = "در حال حاضر هدف فعالی برای بررسی تأخیر ثبت نشده است.",
                actionModule = AssistantModule.GOALS.key
            )
        }

        val delayedList = activeGoals.mapNotNull { g ->
            val end = g.endEpochDay ?: return@mapNotNull null
            val totalSpan = (end - g.startEpochDay).coerceAtLeast(1L)
            val elapsed = (today - g.startEpochDay).coerceAtLeast(0L)
            val expectedPct = ((elapsed * 100) / totalSpan).toInt().coerceIn(0, 100)
            val lag = expectedPct - g.progress
            if (today > end || lag >= 20) {
                Triple(g, expectedPct, lag)
            } else null
        }

        if (delayedList.isEmpty()) {
            return ToolExecutionResult(
                executed = true,
                actionTag = "DELAYED_GOALS",
                summaryText = "همه اهداف فعال شما (${PersianTextUtils.formatInt(activeGoals.size)} هدف) طبق زمان‌بندی در مسیر طبیعی خود قرار دارند.",
                actionModule = AssistantModule.GOALS.key
            )
        }

        val sb = StringBuilder("**اهداف عقب‌افتاده و نیازمند اصلاح (${PersianTextUtils.formatInt(delayedList.size)} هدف):**\n\n")
        delayedList.forEach { (g, expected, _) ->
            val end = g.endEpochDay ?: today
            val suggestedNewEnd = JalaliCalendar.epochDayToJalali(maxOf(today + 14, end + 14)).formatShort(true)
            val statusStr = if (today > end) "مهلت گذشته" else "عقب‌تر از برنامه (پیشرفت واقعی ${PersianTextUtils.formatInt(g.progress)}٪ در برابر انتظار ${PersianTextUtils.formatInt(expected)}٪)"
            sb.append("• **${g.title}** — $statusStr\n")
            sb.append("  پیشنهاد واقع‌بینانه: تمدید مهلت به $suggestedNewEnd و شکستن هدف به گام‌های روزانه ۲۵ دقیقه‌ای.\n")
        }

        val firstDelayed = delayedList.first().first
        val payload = JSONObject().apply {
            put("goalId", firstDelayed.id)
            put("extendDays", 14L)
        }.toString()

        return ToolExecutionResult(
            executed = true,
            actionTag = "DELAYED_GOALS",
            summaryText = sb.toString().trim() + "\n\nآیا تأیید می‌کنی مهلت هدف «${firstDelayed.title}» را ۲ هفته تمدید کنم؟",
            pendingConfirmationType = "ADJUST_GOAL_TIMELINE",
            pendingConfirmationPayload = payload,
            createdEntityId = firstDelayed.id,
            actionModule = AssistantModule.GOALS.key,
            actionDataJson = ActionCardPayloadCodec.encodeGoalCard(firstDelayed)
        )
    }

    suspend fun confirmAdjustGoalTimeline(payloadJson: String?): ToolExecutionResult {
        val json = payloadJson?.let { runCatching { JSONObject(it) }.getOrNull() }
        val goalId = json?.optLong("goalId", 0L) ?: 0L
        val extendDays = json?.optLong("extendDays", 14L) ?: 14L
        val goal = repository.getGoalById(goalId)
            ?: return ToolExecutionResult(false, null, "هدف مورد نظر پیدا نشد.")
        val baseDay = maxOf(JalaliCalendar.todayEpochDay(), goal.endEpochDay ?: JalaliCalendar.todayEpochDay())
        val newEnd = baseDay + extendDays
        repository.updateGoal(goal.copy(endEpochDay = newEnd))
        val verified = repository.getGoalById(goalId)
            ?: return ToolExecutionResult(false, null, "به‌روزرسانی مهلت هدف تأیید نشد.")
        val label = JalaliCalendar.epochDayToJalali(newEnd).formatShort(true)
        return ToolExecutionResult(
            executed = true,
            actionTag = "GOAL_UPDATED",
            summaryText = "مهلت هدف **«${verified.title}»** با موفقیت به **$label** تغییر یافت تا برنامه واقع‌بینانه‌تری داشته باشی.",
            createdEntityId = verified.id,
            actionModule = AssistantModule.GOALS.key,
            actionDataJson = ActionCardPayloadCodec.encodeGoalCard(verified)
        )
    }

    suspend fun requestDeleteGoal(
        params: JSONObject?,
        userMessage: String,
        lastReferencedGoalId: Long? = null
    ): ToolExecutionResult {
        return when (val lookup = resolveTargetGoal(params, userMessage, lastReferencedGoalId)) {
            GoalLookupResult.NotFound -> ToolExecutionResult(
                executed = false,
                actionTag = null,
                summaryText = "هدفی با این نام پیدا نشد."
            )
            is GoalLookupResult.Ambiguous -> buildDisambiguationResult(lookup.candidates, "حذف")
            is GoalLookupResult.Found -> {
                val target = lookup.goal
                val payload = JSONObject().apply {
                    put("goalId", target.id)
                    put("title", target.title)
                }.toString()

                ToolExecutionResult(
                    executed = false,
                    actionTag = null,
                    summaryText = "آیا مطمئنی می‌خواهی هدف **«${target.title}»** حذف شود؟",
                    pendingConfirmationType = "DELETE_GOAL",
                    pendingConfirmationPayload = payload,
                    createdEntityId = target.id,
                    actionModule = AssistantModule.GOALS.key
                )
            }
        }
    }

    suspend fun confirmDeleteGoal(payloadJson: String?): ToolExecutionResult {
        val json = payloadJson?.let { runCatching { JSONObject(it) }.getOrNull() }
        val goalId = json?.optLong("goalId", 0L) ?: 0L
        val goal = repository.getGoalById(goalId)
            ?: return ToolExecutionResult(
                executed = false,
                actionTag = null,
                summaryText = "این هدف دیگر در برنامه وجود ندارد."
            )
        repository.deleteGoal(goalId)
        if (repository.getGoalById(goalId) != null) {
            return ToolExecutionResult(false, null, "حذف هدف در پایگاه‌داده تأیید نشد.")
        }
        return ToolExecutionResult(
            executed = true,
            actionTag = "GOAL_DELETED",
            summaryText = "هدف **«${goal.title}»** با تأیید شما حذف شد.",
            actionModule = AssistantModule.GOALS.key
        )
    }

    private suspend fun resolveTargetGoal(
        params: JSONObject?,
        userMessage: String,
        lastReferencedGoalId: Long?
    ): GoalLookupResult {
        val goals = repository.getGoalsOnce().filter { it.status != "ARCHIVED" }
        if (goals.isEmpty()) return GoalLookupResult.NotFound

        val explicitId = params?.takeIf { it.has("goalId") && !it.isNull("goalId") }?.optLong("goalId")?.takeIf { it > 0 }
        if (explicitId != null) {
            return goals.firstOrNull { it.id == explicitId }?.let { GoalLookupResult.Found(it) }
                ?: GoalLookupResult.NotFound
        }

        val queryTitle = params?.optString("title", "")?.trim()?.takeIf { it.isNotBlank() }
            ?: params?.optString("query", "")?.trim()?.takeIf { it.isNotBlank() }

        if (!queryTitle.isNullOrBlank()) {
            val matched = goals.filter { it.title.contains(queryTitle, ignoreCase = true) }
            if (matched.size == 1) return GoalLookupResult.Found(matched.first())
            if (matched.size > 1) return GoalLookupResult.Ambiguous(matched)
        }

        val normMsg = PersianNumberAndDateParser.normalizeForParsing(userMessage)
        val titleMatches = goals.filter { g ->
            val gNorm = PersianNumberAndDateParser.normalizeForParsing(g.title)
            normMsg.contains(gNorm, ignoreCase = true)
        }
        if (titleMatches.size == 1) return GoalLookupResult.Found(titleMatches.first())
        if (titleMatches.size > 1) return GoalLookupResult.Ambiguous(titleMatches)

        val activeGoals = goals.filter { it.status == "ACTIVE" }
        if (activeGoals.size == 1) return GoalLookupResult.Found(activeGoals.first())
        if (goals.size == 1) return GoalLookupResult.Found(goals.first())

        if (lastReferencedGoalId != null && (normMsg.contains("هدفم") || normMsg.contains("این هدف") || normMsg.contains("همون") || normMsg.contains("همین"))) {
            goals.firstOrNull { it.id == lastReferencedGoalId }?.let { return GoalLookupResult.Found(it) }
        }

        return GoalLookupResult.Ambiguous(activeGoals.ifEmpty { goals })
    }

    private fun buildDisambiguationResult(candidates: List<GoalEntity>, operationLabel: String): ToolExecutionResult {
        val listText = candidates.take(5).mapIndexed { index, goal ->
            val targetStr = goal.targetAmount?.let { " (${PersianTextUtils.formatCompactAmount(it, goal.amountUnit, true)})" }.orEmpty()
            "${PersianTextUtils.formatInt(index + 1)}. **${goal.title}**$targetStr"
        }.joinToString("\n")
        return ToolExecutionResult(
            executed = false,
            actionTag = null,
            summaryText = "چند هدف در برنامه ثبت شده است. لطفاً مشخص کنید کدام هدف را می‌خواهید $operationLabel کنید:\n\n$listText",
            actionModule = AssistantModule.GOALS.key
        )
    }

    private fun formatGoalLine(index: Int, g: GoalEntity, today: Long): String {
        val statusFa = when (g.status) {
            "COMPLETED" -> "تکمیل‌شده"
            "NOT_STARTED" -> "شروع‌نشده"
            else -> "فعال"
        }
        val deadlinePart = g.endEpochDay?.let { end ->
            val diff = end - today
            val endStr = JalaliCalendar.epochDayToJalali(end).formatShort(true)
            val remStr = when {
                diff > 0 -> "${PersianTextUtils.formatInt(diff.toInt())} روز مانده"
                diff == 0L -> "امروز"
                else -> "${PersianTextUtils.formatInt((-diff).toInt())} روز گذشته"
            }
            " | مهلت: $endStr ($remStr)"
        }.orEmpty()
        val amountPart = if (g.targetAmount != null && g.targetAmount > 0.0) {
            val remaining = (g.targetAmount - g.currentAmount).coerceAtLeast(0.0)
            "\n  مبلغ/مقدار هدف: ${PersianTextUtils.formatAmount(g.targetAmount, g.amountUnit, true)} | انجام‌شده: ${PersianTextUtils.formatAmount(g.currentAmount, g.amountUnit, true)} | باقیمانده: ${PersianTextUtils.formatAmount(remaining, g.amountUnit, true)}"
        } else ""
        return "${PersianTextUtils.formatInt(index)}. **${g.title}** [$statusFa — ${PersianTextUtils.formatInt(g.progress)}٪]$deadlinePart$amountPart"
    }

    private suspend fun inferGoalCategoryId(title: String, unit: String): Long? {
        val categories = repository.getCategoriesOnce()
        if (categories.isEmpty()) return null
        val lower = title.lowercase()
        val targetName = when {
            unit in listOf("تومان", "ریال", "دلار", "یورو") || lower.contains("پس‌انداز") || lower.contains("پس انداز") || lower.contains("پول") -> "مالی"
            lower.contains("ورزش") || lower.contains("سلامت") || lower.contains("وزن") || lower.contains("دویدن") -> "سلامت"
            lower.contains("زبان") || lower.contains("کتاب") || lower.contains("آموزش") || lower.contains("مطالعه") || lower.contains("کاتلین") -> "آموزش"
            lower.contains("شغل") || lower.contains("کار") || lower.contains("پروژه") -> "کار"
            else -> null
        } ?: return null
        return categories.firstOrNull { it.name.contains(targetName) }?.id
    }

    private fun extractGoalTitleFallback(original: String): String {
        return original
            .replace(Regex("^(ساخت|ایجاد|افزودن|ثبت)\\s*هدف\\s*(جدید)?[:：]?\\s*"), "")
            .replace(Regex("^هدف\\s*(جدید)?[:：]?\\s*"), "")
            .replace(Regex("(برام|برای من|لطفا|لطفاً|میخوام|می‌خواهم|یک|یه)\\s*"), " ")
            .replace(Regex("(ثبت کن|ذخیره کن|بساز|اضافه کن|ایجاد کن)"), " ")
            .replace(Regex("تا\\s*.*$"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun inferGoalDaysOffset(normalized: String, today: Long): Long {
        PersianNumberAndDateParser.parseDeadlineDaysOffset(normalized, today)?.let { return it }
        if (normalized.contains("دو هفته")) return 14L
        if (normalized.contains("هفته")) return 7L
        if (normalized.contains("ماه")) return 30L
        return 30L
    }
}
