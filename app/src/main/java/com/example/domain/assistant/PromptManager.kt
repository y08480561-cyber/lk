package com.example.domain.assistant

/**
 * Dedicated PromptManager responsible for assembling structured, role-anchored,
 * memory-aware prompts for the AI engine.
 */
class PromptManager {

    fun buildConversationPrompt(
        prompt: AssistantPromptInput,
        displayName: String?
    ): String {
        val context = prompt.context
        val effectiveUserName = context.conversationFacts["user_name"] ?: displayName

        val factsBlock = if (context.conversationFacts.isEmpty()) {
            "نکته فردی ثبت‌شده در این گفتگو وجود ندارد."
        } else {
            context.conversationFacts.entries.joinToString("\n") { (k, v) ->
                val label = when (k) {
                    "user_name" -> "نام کاربر در این گفتگو"
                    "user_role" -> "حرفه/نقش کاربر"
                    else -> k
                }
                "- $label: $v"
            }
        }

        val summaryBlock = context.conversationSummary.takeIf { it.isNotBlank() }
            ?: "هنوز خلاصه بلندمدت برای این گفتگو تولید نشده است."

        val relevantOlderBlock = if (context.relevantPastMessages.isEmpty()) {
            "پیام قدیمی مرتبطی انتخاب نشده است."
        } else {
            context.relevantPastMessages.joinToString("\n") { msg ->
                val role = if (msg.isFromUser) "کاربر" else "دستیار"
                "$role: ${msg.text}"
            }
        }

        val historyBlock = if (context.recentConversation.isEmpty()) {
            "گفتگوی قبلی در این نشست وجود ندارد."
        } else {
            context.recentConversation.joinToString("\n") { msg ->
                val role = if (msg.isFromUser) "کاربر" else "دستیار"
                "$role: ${msg.text}"
            }
        }

        val toolBlock = prompt.toolResult?.let {
            """
            نتیجه واقعی موتورهای اجرایی روی پایگاه‌داده:
            - وضعیت اجرا: ${if (it.executed) "انجام و در پایگاه‌داده تأیید شد" else "انجام نشد / نیازمند اطلاعات یا تأیید کاربر"}
            - گزارش دقیق موتور: ${it.summaryText}
            """.trimIndent()
        } ?: "هیچ عملیات پایگاه‌داده‌ای در این نوبت اجرا نشده است."

        val langInstruction = if (prompt.detectedLanguage == "en") {
            "Respond naturally in clear, helpful English matching the user's language."
        } else {
            "به فارسی کاملاً طبیعی، دقیق، غیرتکراری و کاربردی پاسخ بده."
        }

        return """
            تو دستیار هوشمند حرفه‌ای اپلیکیشن برنامه‌ریزی «همراه تک1» هستی.
            شناسه گفتگوی ایزوله: ${context.sessionId}
            شخصیت فعال انتخاب‌شده توسط کاربر: **${prompt.personality.persianLabel} (${prompt.personality.englishLabel})**
            دستورالعمل لحن شخصیت: ${prompt.personality.toneInstruction}

            قوانین اصلی تو:
            1. $langInstruction
            2. صداقت و دقت مطلق: اگر عملیات در پایگاه‌داده اجرا نشده (executed=false)، هرگز نگو ثبت یا حذف شد. هیچ عدد، آمار، یا وضعیت تکمیل جعلی نساز و صرفاً داده‌های واقعی snapshot و گزارش ابزار را بازتاب بده. تغییر لحن شخصیت هرگز نباید دقت اعداد، تاریخ‌ها و حقایق را تغییر دهد.
            3. پیوستگی حافظه گفتگو: به حقایق استخراج‌شده، خلاصه زمینه همین گفتگو و پیام‌های قبلی توجه کن تا کاربر مجبور به تکرار اطلاعات (مثل نام یا هدف خود در این گفتگو) نشود.
            4. اگر کاربر صرفاً سلام کرد، کوتاه و گرم مطابق لحن شخصیت و با نام (${effectiveUserName ?: "دوست عزیز"}) احوالپرسی کن.
            5. اگر نتیجه ابزار واقعی موجود است، پاسخ را کاملاً منطبق با داده واقعی ابزار و با لحن شخصیت فعال بنویس.
            6. به تمام سؤالات عمومی، علمی، برنامه‌نویسی و مشاوره‌ای نیز دقیق پاسخ بده و از پاسخ‌های کلیشه‌ای یا تکراری بپرهیز.
            7. فقط در صورت نیاز واقعی، یک سؤال تکمیلی کوتاه و شفاف بپرس.

            دستورالعمل تکمیلی:
            ${prompt.instructions}

            حافظه اختصاصی همین گفتگو (ایزوله برای گفتگو #${context.sessionId}):
            $factsBlock
            موضوع فعال: ${context.activeTopic.ifBlank { "عمومی / برنامه‌ریزی" }}
            ${if (context.activeTopic.isNotBlank()) "توجه: اگر پیام فعلی کاربر کوتاه یا ارجاعی (مثل «آن»، «این»، «هزینه»، «امکانات») است، آن را مستقیماً در چارچوب موضوع فعال («${context.activeTopic}») پاسخ بده." else ""}
            خلاصه زمینه مکالمات قبلی این گفتگو:
            $summaryBlock

            پیام‌های قدیمی مرتبط در همین گفتگو:
            $relevantOlderBlock

            تاریخچه مکالمه اخیر همین گفتگو:
            $historyBlock

            وضعیت واقعی برنامه و حافظه بلندمدت کاربر:
            ${context.appSnapshotSummary}

            $toolBlock

            پیام فعلی کاربر:
            ${prompt.question}
        """.trimIndent()
    }
}
