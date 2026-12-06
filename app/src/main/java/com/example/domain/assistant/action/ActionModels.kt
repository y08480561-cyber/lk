package com.example.domain.assistant.action

import com.example.data.local.entity.GoalEntity
import com.example.utilities.JalaliCalendar
import org.json.JSONObject

enum class AssistantModule(val key: String, val persianTitle: String) {
    GOALS("GOALS", "اهداف"),
    TASKS("TASKS", "فعالیت‌ها"),
    PLANNING("PLANNING", "برنامه‌ریزی و مرور"),
    HABITS("HABITS", "عادت‌ها"),
    ROUTINES("ROUTINES", "روتین‌ها"),
    REMINDERS("REMINDERS", "یادآورها"),
    NOTES("NOTES", "یادداشت‌ها"),
    STATS("STATS", "آمار و گزارش"),
    CATEGORIES("CATEGORIES", "دسته‌بندی‌ها"),
    PROFILE_SETTINGS("PROFILE_SETTINGS", "پروفایل و تنظیمات"),
    MEMORY_HISTORY("MEMORY_HISTORY", "حافظه و تاریخچه");

    companion object {
        fun fromKey(key: String?): AssistantModule? =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) }
    }
}

data class CapabilityDefinition(
    val actionName: String,
    val module: AssistantModule,
    val persianName: String,
    val description: String,
    val requiredParams: List<String> = emptyList(),
    val optionalParams: List<String> = emptyList(),
    val requiredPermissions: List<String> = emptyList(),
    val requiresConfirmation: Boolean = false,
    val isDestructive: Boolean = false
)

object ActionCardPayloadCodec {

    fun encodeGoalCard(goal: GoalEntity): String {
        val today = JalaliCalendar.todayEpochDay()
        val daysLeft = goal.endEpochDay?.let { it - today }
        return JSONObject().apply {
            put("type", "GOAL")
            put("goalId", goal.id)
            put("title", goal.title)
            put("status", goal.status)
            put("progress", goal.progress)
            goal.targetAmount?.let { put("targetAmount", it) }
            put("currentAmount", goal.currentAmount)
            put("amountUnit", goal.amountUnit)
            goal.endEpochDay?.let {
                put("endEpochDay", it)
                put("endJalali", JalaliCalendar.epochDayToJalali(it).formatShort(true))
            }
            daysLeft?.let { put("daysLeft", it) }
        }.toString()
    }

    fun encodeSummaryCard(
        type: String,
        title: String,
        subtitle: String,
        metricValue: String = "",
        extraLine: String = ""
    ): String {
        return JSONObject().apply {
            put("type", type)
            put("title", title)
            put("subtitle", subtitle)
            if (metricValue.isNotBlank()) put("metricValue", metricValue)
            if (extraLine.isNotBlank()) put("extraLine", extraLine)
        }.toString()
    }
}
