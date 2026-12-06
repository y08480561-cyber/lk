package com.example.domain.assistant.action

object AssistantCapabilityRegistry {

    val capabilities: List<CapabilityDefinition> = listOf(
        // Goals
        CapabilityDefinition("CREATE_GOAL", AssistantModule.GOALS, "ایجاد هدف", "ثبت هدف جدید به همراه مبلغ/مقدار هدف و مهلت زمانی", listOf("title"), listOf("targetAmount", "currentAmount", "amountUnit", "daysFromNow", "priority")),
        CapabilityDefinition("LIST_GOALS", AssistantModule.GOALS, "نمایش اهداف", "دریافت فهرست اهداف ثبت‌شده از پایگاه‌داده", emptyList(), listOf("status")),
        CapabilityDefinition("GET_GOAL_DETAIL", AssistantModule.GOALS, "جزئیات هدف", "مشاهده جزئیات کامل، مانده مبلغ و روزهای باقیمانده هدف", emptyList(), listOf("goalId", "title")),
        CapabilityDefinition("SEARCH_GOALS", AssistantModule.GOALS, "جستجوی اهداف", "جستجو در عنوان و توضیحات اهداف", listOf("query")),
        CapabilityDefinition("UPDATE_GOAL", AssistantModule.GOALS, "ویرایش هدف", "تغییر مبلغ هدف، عنوان، اولویت یا مهلت زمانی هدف", emptyList(), listOf("goalId", "title", "targetAmount", "currentAmount", "amountUnit", "daysFromNow")),
        CapabilityDefinition("UPDATE_GOAL_PROGRESS", AssistantModule.GOALS, "ثبت پیشرفت هدف", "به‌روزرسانی یا افزودن مبلغ/درصد پیشرفت هدف", emptyList(), listOf("goalId", "title", "addAmount", "currentAmount", "progress")),
        CapabilityDefinition("COMPLETE_GOAL", AssistantModule.GOALS, "تکمیل هدف", "علامت‌گذاری هدف به‌عنوان تکمیل‌شده", emptyList(), listOf("goalId", "title")),
        CapabilityDefinition("CHECK_DELAYED_GOALS", AssistantModule.GOALS, "بررسی اهداف عقب‌افتاده", "تحلیل تأخیر اهداف فعال و پیشنهاد اصلاح مهلت"),
        CapabilityDefinition("SUMMARIZE_GOALS", AssistantModule.GOALS, "خلاصه اهداف", "خلاصه آماری و مالی همه اهداف فعال و تکمیل‌شده"),
        CapabilityDefinition("SPLIT_GOAL", AssistantModule.GOALS, "تقسیم هدف به گام‌ها", "ایجاد مراحل اجرایی و مایلستون برای یک هدف", emptyList(), listOf("goalId", "title", "subtasks")),
        CapabilityDefinition("DELETE_GOAL", AssistantModule.GOALS, "حذف هدف", "حذف هدف پس از تأیید صریح کاربر", listOf("title"), requiresConfirmation = true, isDestructive = true),

        // Tasks / Activities
        CapabilityDefinition("CREATE_TASK", AssistantModule.TASKS, "ایجاد کار/فعالیت", "ثبت فعالیت در تقویم روزانه", listOf("title"), listOf("daysFromNow", "time", "priority", "reminder")),
        CapabilityDefinition("LIST_TASKS", AssistantModule.TASKS, "نمایش کارها", "فهرست فعالیت‌های امروز یا روز مشخص"),
        CapabilityDefinition("EDIT_TASK", AssistantModule.TASKS, "ویرایش کار", "تغییر عنوان، زمان یا تاریخ کار", emptyList(), listOf("title", "newTitle", "time")),
        CapabilityDefinition("COMPLETE_TASK", AssistantModule.TASKS, "تکمیل کار", "علامت‌گذاری کار به‌عنوان انجام‌شده", emptyList(), listOf("title")),
        CapabilityDefinition("DELETE_TASK", AssistantModule.TASKS, "حذف کار", "حذف فعالیت پس از تأیید کاربر", emptyList(), listOf("title"), requiresConfirmation = true, isDestructive = true),
        CapabilityDefinition("QUERY_HIGH_PRIORITY", AssistantModule.TASKS, "کارهای اولویت بالا", "نمایش فعالیت‌های مهم و اولویت بالا"),
        CapabilityDefinition("QUERY_UNFINISHED", AssistantModule.TASKS, "کارهای ناتمام", "گزارش فعالیت‌های انجام‌نشده و عقب‌افتاده"),

        // Planning & Reviews
        CapabilityDefinition("DAILY_PLAN", AssistantModule.PLANNING, "برنامه روزانه", "تنظیم برنامه روزانه بر اساس کارها و ترجیحات"),
        CapabilityDefinition("WEEKLY_PLAN", AssistantModule.PLANNING, "برنامه هفتگی", "ساخت برنامه هفتگی پیشنهادی"),
        CapabilityDefinition("LONG_TERM_PLAN", AssistantModule.PLANNING, "برنامه بلندمدت", "نمای کلی برنامه‌ریزی اهداف بلندمدت"),
        CapabilityDefinition("RESCHEDULE_PLAN", AssistantModule.PLANNING, "جابجایی برنامه", "انتقال کارهای ناتمام به روزهای آینده پس از تأیید", requiresConfirmation = true),
        CapabilityDefinition("MORNING_REVIEW", AssistantModule.PLANNING, "مرور صبحگاهی", "ثبت وضعیت انرژی و زمان آزاد صبح"),
        CapabilityDefinition("EVENING_REVIEW", AssistantModule.PLANNING, "مرور پایان روز", "ثبت جمع‌بندی پایان روز و موانع"),
        CapabilityDefinition("WEEKLY_REVIEW", AssistantModule.PLANNING, "مرور هفتگی", "تولید گزارش تحلیلی عملکرد هفته"),
        CapabilityDefinition("QUERY_SUMMARY", AssistantModule.PLANNING, "تحلیل و پیشنهاد", "پیشنهاد بهبود و خلاصه عملکرد"),

        // Habits
        CapabilityDefinition("CREATE_HABIT", AssistantModule.HABITS, "ایجاد عادت", "ثبت عادت روزانه یا هفتگی", listOf("title")),
        CapabilityDefinition("LIST_HABITS", AssistantModule.HABITS, "نمایش عادت‌ها", "مشاهده فهرست عادت‌ها و زنجیره فعلی"),
        CapabilityDefinition("CHECK_HABIT", AssistantModule.HABITS, "ثبت تیک عادت", "تیک‌زدن انجام عادت برای امروز"),
        CapabilityDefinition("HABIT_REPORT", AssistantModule.HABITS, "تحلیل عادت‌ها", "گزارش استمرار و زنجیره عادت‌ها"),
        CapabilityDefinition("DELETE_HABIT", AssistantModule.HABITS, "حذف عادت", "حذف عادت پس از تأیید کاربر", requiresConfirmation = true, isDestructive = true),

        // Routines
        CapabilityDefinition("CREATE_ROUTINE", AssistantModule.ROUTINES, "ایجاد روتین", "ثبت روتین روزانه به همراه مراحل", listOf("title"), listOf("hour", "minute", "steps")),
        CapabilityDefinition("LIST_ROUTINES", AssistantModule.ROUTINES, "نمایش روتین‌ها", "نمایش روتین‌ها و وضعیت تکمیل گام‌های امروز"),
        CapabilityDefinition("COMPLETE_ROUTINE_STEP", AssistantModule.ROUTINES, "تکمیل گام روتین", "علامت‌گذاری گام یا کل روتین برای امروز"),
        CapabilityDefinition("DELETE_ROUTINE", AssistantModule.ROUTINES, "حذف روتین", "حذف روتین پس از تأیید کاربر", requiresConfirmation = true, isDestructive = true),

        // Reminders
        CapabilityDefinition("CREATE_REMINDER", AssistantModule.REMINDERS, "ایجاد یادآور", "ثبت و زمان‌بندی یادآور محلی", listOf("title"), listOf("hour", "minute", "days_offset", "is_daily"), requiredPermissions = listOf("POST_NOTIFICATIONS")),
        CapabilityDefinition("LIST_REMINDERS", AssistantModule.REMINDERS, "نمایش یادآورها", "فهرست یادآورهای فعال"),
        CapabilityDefinition("UPDATE_REMINDER", AssistantModule.REMINDERS, "ویرایش یادآور", "تغییر ساعت یا عنوان یادآور"),
        CapabilityDefinition("DELETE_REMINDER", AssistantModule.REMINDERS, "حذف یادآور", "حذف یادآور پس از تأیید کاربر", requiresConfirmation = true, isDestructive = true),

        // Notes
        CapabilityDefinition("CREATE_NOTE", AssistantModule.NOTES, "ذخیره یادداشت", "ثبت یادداشت جدید در پایگاه‌داده", listOf("content"), listOf("title", "categoryTag")),
        CapabilityDefinition("LIST_NOTES", AssistantModule.NOTES, "نمایش یادداشت‌ها", "نمایش یادداشت‌های ذخیره‌شده"),
        CapabilityDefinition("SEARCH_NOTES", AssistantModule.NOTES, "جستجوی یادداشت", "جستجو در متن و عنوان یادداشت‌ها", listOf("query")),
        CapabilityDefinition("EDIT_NOTE", AssistantModule.NOTES, "ویرایش یادداشت", "تغییر متن یا عنوان یادداشت"),
        CapabilityDefinition("DELETE_NOTE", AssistantModule.NOTES, "حذف یادداشت", "حذف یادداشت پس از تأیید کاربر", requiresConfirmation = true, isDestructive = true),

        // Stats & Categories
        CapabilityDefinition("GET_DASHBOARD_STATS", AssistantModule.STATS, "آمار داشبورد", "گزارش کامل آماری از اهداف، کارها، عادت‌ها و یادداشت‌ها"),
        CapabilityDefinition("LIST_CATEGORIES", AssistantModule.CATEGORIES, "نمایش دسته‌بندی‌ها", "نمایش دسته‌بندی‌های ثبت‌شده در برنامه"),

        // Profile & Safe Settings
        CapabilityDefinition("GET_USER_PROFILE", AssistantModule.PROFILE_SETTINGS, "مشاهده پروفایل", "نمایش نام و بیوی ثبت‌شده کاربر"),
        CapabilityDefinition("UPDATE_USER_PROFILE", AssistantModule.PROFILE_SETTINGS, "ویرایش پروفایل", "به‌روزرسانی نام یا بیوی کاربر"),
        CapabilityDefinition("GET_APP_SETTINGS", AssistantModule.PROFILE_SETTINGS, "مشاهده تنظیمات", "نمایش وضعیت تنظیمات مجاز برنامه"),
        CapabilityDefinition("UPDATE_APP_SETTINGS", AssistantModule.PROFILE_SETTINGS, "تغییر تنظیمات", "تغییر تنظیمات مجاز مثل اعداد فارسی، اعلان‌ها یا شخصیت دستیار"),

        // Memory & Session History
        CapabilityDefinition("SAVE_MEMORY", AssistantModule.MEMORY_HISTORY, "ذخیره در حافظه", "ثبت ترجیح یا نکته در حافظه بلندمدت با رضایت کاربر", requiresConfirmation = true),
        CapabilityDefinition("SEARCH_MEMORY", AssistantModule.MEMORY_HISTORY, "جستجو در حافظه", "جستجو در حافظه کوتاه‌مدت، بلندمدت و عملیاتی"),
        CapabilityDefinition("CLEAR_SESSION_HISTORY", AssistantModule.MEMORY_HISTORY, "پاک‌سازی تاریخچه گفتگو", "حذف پیام‌های جلسه فعلی پس از تأیید صریح", requiresConfirmation = true, isDestructive = true)
    )

    private val byName = capabilities.associateBy { it.actionName.uppercase() }

    fun find(actionName: String?): CapabilityDefinition? {
        if (actionName.isNullOrBlank()) return null
        val normalized = normalizeAlias(actionName)
        return byName[normalized]
    }

    fun normalizeAlias(actionName: String): String {
        return when (actionName.trim().uppercase()) {
            "CREATE_ACTIVITY" -> "CREATE_TASK"
            "EDIT_REMINDER" -> "UPDATE_REMINDER"
            "CREATE_DAILY_PLAN", "QUERY_SCHEDULE" -> "DAILY_PLAN"
            "QUERY_WEEKLY_REPORT" -> "WEEKLY_REVIEW"
            else -> actionName.trim().uppercase()
        }
    }

    fun isSupported(actionName: String?): Boolean = find(actionName) != null

    fun buildPersianCapabilityOverview(): String {
        return AssistantModule.entries.joinToString("\n") { mod ->
            val items = capabilities.filter { it.module == mod }.joinToString("، ") { it.persianName }
            "• **${mod.persianTitle}**: $items"
        }
    }
}
