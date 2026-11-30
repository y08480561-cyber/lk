package com.example.domain.assistant

import com.example.data.repository.PlannerRepository
import com.example.utilities.JalaliCalendar
import com.example.utilities.PersianTextUtils

class ContextManager(
    private val repository: PlannerRepository,
    private val memoryManager: MemoryManager,
    private val conversationMemory: ConversationMemory? = null
) {

    suspend fun buildContext(
        userMessage: String,
        userName: String?,
        sessionId: Long = 1L
    ): MemoryContext {
        val today = JalaliCalendar.todayEpochDay()
        val todayJalali = JalaliCalendar.formatEpochDayWithWeekday(today)

        val goals = repository.getGoalsOnce()
        val allActivities = repository.getAllActivitiesOnce()
        val habits = repository.getHabitsOnce()
        val recentHabitLogs = repository.getHabitLogsSinceOnce(today - 6)
        val routines = repository.getRoutinesOnce()
        val consentedMemories = memoryManager.getConsentedMemories()

        val goalsSummary = if (goals.isEmpty()) {
            "هیچ هدفی ثبت نشده است."
        } else {
            goals.joinToString("\n") { g ->
                val endLabel = g.endEpochDay?.let { JalaliCalendar.epochDayToJalali(it).formatShort(true) } ?: "بدون مهلت"
                "- [ID:${g.id}] «${g.title}» | پیشرفت: ${g.progress}% | اولویت: ${g.priority} | وضعیت: ${g.status} | پایان: $endLabel"
            }
        }

        val overdueTasks = allActivities.filter { it.dateEpochDay < today && !it.isCompleted }
        val overdueSummary = if (overdueTasks.isEmpty()) {
            "کار عقب‌افتاده‌ای وجود ندارد."
        } else {
            overdueTasks.joinToString("\n") { t ->
                val dayLabel = JalaliCalendar.epochDayToJalali(t.dateEpochDay).formatShort(true)
                "- [ID:${t.id}] «${t.title}» | تاریخ سررسید: $dayLabel | اولویت: ${t.priority}"
            }
        }

        val todayTasks = allActivities.filter { it.dateEpochDay == today }
        val todayTasksSummary = if (todayTasks.isEmpty()) {
            "برای امروز کاری ثبت نشده است."
        } else {
            todayTasks.joinToString("\n") { t ->
                val time = t.startTimeMinutes?.let { PersianTextUtils.formatTimeFromMinutes(it) } ?: "بدون ساعت"
                val status = if (t.isCompleted) "انجام‌شده ✓" else "در انتظار"
                "- [ID:${t.id}] «${t.title}» | ساعت: $time (${t.durationMinutes} دقیقه) | اولویت: ${t.priority} | $status"
            }
        }

        val upcomingTasks = allActivities.filter { it.dateEpochDay in (today + 1)..(today + 7) && !it.isCompleted }.take(10)
        val upcomingSummary = if (upcomingTasks.isEmpty()) {
            "در ۷ روز آینده کار برنامه‌ریزی‌شده‌ای نیست."
        } else {
            upcomingTasks.joinToString("\n") { t ->
                val dateLabel = JalaliCalendar.epochDayToJalali(t.dateEpochDay).formatShort(true)
                val time = t.startTimeMinutes?.let { PersianTextUtils.formatTimeFromMinutes(it) } ?: "بدون ساعت"
                "- [ID:${t.id}] «${t.title}» | $dateLabel ساعت $time"
            }
        }

        val habitsSummary = if (habits.isEmpty()) {
            "هیچ عادتی ثبت نشده است."
        } else {
            habits.joinToString("\n") { h ->
                val doneLast7 = recentHabitLogs.count { it.habitId == h.id && it.completed }
                val target = h.targetDaysPerWeek.coerceAtLeast(1)
                val pct = ((doneLast7 * 100) / target).coerceAtMost(100)
                "- [ID:${h.id}] «${h.title}» | تکرار: ${h.frequencyType} | زنجیره: ${h.currentStreak} (بهترین: ${h.bestStreak}) | موفقیت هفته: $pct%"
            }
        }

        val routinesSummary = if (routines.isEmpty()) {
            "روتینی ثبت نشده است."
        } else {
            routines.joinToString("\n") { r ->
                val time = PersianTextUtils.formatTime(r.executionHour, r.executionMinute)
                "- [ID:${r.id}] «${r.title}» ساعت $time"
            }
        }

        val memoryBlock = if (consentedMemories.isEmpty()) {
            "حافظه بلندمدت کاربر خالی است."
        } else {
            consentedMemories.joinToString("\n") { m ->
                "- [${m.level}] ${m.content}"
            }
        }

        val recentReviews = repository.getRecentDailyReviewsOnce(5)
        val reviewsBlock = if (recentReviews.isEmpty()) {
            "هنوز مرور روزانه‌ای ثبت نشده است."
        } else {
            recentReviews.joinToString("\n") { r ->
                val day = JalaliCalendar.epochDayToJalali(r.epochDay).formatShort(true)
                val obs = r.mainObstacle ?: "-"
                "- $day (${r.reviewPhase}): انرژی=${r.energyLevel} | مانع=$obs | انجام‌شده=${r.completedCount} | انجام‌نشده=${r.missedCount}"
            }
        }

        val snapshot = """
            تاریخ امروز: $todayJalali
            نام کاربر: ${userName?.takeIf { it.isNotBlank() } ?: "کاربر گرامی"}

            حافظه ثبت‌شده کاربر (با رضایت):
            $memoryBlock

            اهداف:
            $goalsSummary

            کارهای عقب‌افتاده:
            $overdueSummary

            کارهای امروز:
            $todayTasksSummary

            کارهای هفته پیش‌رو:
            $upcomingSummary

            عادت‌ها:
            $habitsSummary

            روتین‌ها:
            $routinesSummary

            مرورهای اخیر:
            $reviewsBlock
        """.trimIndent()

        // Strictly isolated to `sessionId` (never reads messages or memory from other conversations)
        val trimmedInput = userMessage.trim()
        val recentMessages = memoryManager.getRecentMessages(sessionId, 12)
            .let { list ->
                if (list.lastOrNull()?.let { it.isFromUser && it.text.trim() == trimmedInput } == true) {
                    list.dropLast(1)
                } else {
                    list
                }
            }
            .takeLast(10)

        val memSnapshot = conversationMemory?.getSnapshot(sessionId)
        val recentIds = recentMessages.map { it.id }.toSet()
        val relevantPast = conversationMemory?.retrieveRelevantPastMessages(
            conversationId = sessionId,
            query = userMessage,
            excludeIds = recentIds,
            limit = 4
        ).orEmpty()

        return MemoryContext(
            userName = memSnapshot?.facts?.get("user_name") ?: userName,
            todayJalali = todayJalali,
            recentConversation = recentMessages,
            appSnapshotSummary = snapshot,
            consentedMemories = consentedMemories,
            sessionId = sessionId,
            conversationSummary = memSnapshot?.rollingSummary.orEmpty(),
            conversationFacts = memSnapshot?.facts.orEmpty(),
            activeTopic = memSnapshot?.activeTopic.orEmpty(),
            relevantPastMessages = relevantPast
        )
    }
}

typealias ContextUnderstandingEngine = ContextManager
