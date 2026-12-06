package com.example.navigation

enum class MainTab {
    TODAY,
    ACTIVITIES,
    HABITS,
    GOALS
}

object Routes {
    const val ONBOARDING = "onboarding"
    const val MAIN = "main"
    const val GOAL_FORM = "goal_form?goalId={goalId}"
    const val GOAL_DETAIL = "goal_detail/{goalId}"
    const val HABIT_FORM = "habit_form?habitId={habitId}"
    const val ACTIVITY_FORM = "activity_form?activityId={activityId}&epochDay={epochDay}"
    const val ROUTINES = "routines"
    const val STATISTICS = "statistics"
    const val ASSISTANT = "assistant"
    const val OFFLINE_AI_SETUP = "offline_ai_setup"
    const val CATEGORIES = "categories"
    const val THEME_CUSTOMIZATION = "theme_customization"
    const val SETTINGS = "settings"
    const val GUIDE = "guide"
    const val ABOUT = "about"

    fun goalForm(goalId: Long? = null): String =
        if (goalId != null) "goal_form?goalId=$goalId" else "goal_form"

    fun goalDetail(goalId: Long): String = "goal_detail/$goalId"

    fun habitForm(habitId: Long? = null): String =
        if (habitId != null) "habit_form?habitId=$habitId" else "habit_form"

    fun activityForm(activityId: Long? = null, epochDay: Long? = null): String {
        val params = buildList {
            if (activityId != null) add("activityId=$activityId")
            if (epochDay != null) add("epochDay=$epochDay")
        }
        return if (params.isEmpty()) "activity_form" else "activity_form?${params.joinToString("&")}"
    }
}
