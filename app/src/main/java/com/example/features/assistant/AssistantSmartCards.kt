package com.example.features.assistant

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.TrendingUp
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.entity.AssistantMessageEntity
import com.example.data.local.entity.GoalEntity
import com.example.ui.theme.SuccessGreen
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.utilities.JalaliCalendar
import com.example.utilities.PersianTextUtils
import org.json.JSONObject

private val SmartCardNavy = Color(0xFF10192D)
private val SmartCardNavyInner = Color(0xFF0A1120)
private val SmartCardBorder = Color(0xFF24355B)
private val SmartCardGold = Color(0xFFF5B942)
private val SmartCardBlue = Color(0xFF3B82F6)
private val SmartCardLightBlue = Color(0xFF60A5FA)

@Composable
fun AssistantSmartCard(
    message: AssistantMessageEntity,
    goals: List<GoalEntity>,
    onOpenGoalDetail: (Long) -> Unit,
    onNavigateToModule: (String) -> Unit
) {
    val json = remember(message.actionDataJson) {
        message.actionDataJson?.takeIf { it.isNotBlank() }?.let {
            runCatching { JSONObject(it) }.getOrNull()
        }
    }

    val payloadType = json?.optString("type", "").orEmpty()
    val moduleKey = message.actionModule.orEmpty().uppercase()

    when {
        payloadType == "GOAL_LIST" -> {
            GoalListSmartCard(
                json = json,
                liveGoals = goals,
                onOpenGoalDetail = onOpenGoalDetail,
                onOpenAllGoals = { onNavigateToModule("GOALS") }
            )
        }

        payloadType == "GOAL" || (moduleKey == "GOALS" && (message.actionEntityId != null || json?.has("goalId") == true)) -> {
            val goalId = message.actionEntityId ?: json?.optLong("goalId", -1L)?.takeIf { it > 0L }
            val liveGoal = goalId?.let { id -> goals.firstOrNull { it.id == id } }
            GoalSingleSmartCard(
                goalId = goalId,
                liveGoal = liveGoal,
                json = json,
                onOpenGoalDetail = onOpenGoalDetail,
                onOpenAllGoals = { onNavigateToModule("GOALS") }
            )
        }

        json != null || moduleKey.isNotBlank() -> {
            ModuleSummarySmartCard(
                moduleKey = moduleKey.ifBlank { "PLANNING" },
                json = json,
                fallbackTag = message.actionTag,
                onNavigateToModule = onNavigateToModule
            )
        }
    }
}

@Composable
private fun GoalSingleSmartCard(
    goalId: Long?,
    liveGoal: GoalEntity?,
    json: JSONObject?,
    onOpenGoalDetail: (Long) -> Unit,
    onOpenAllGoals: () -> Unit
) {
    val today = remember { JalaliCalendar.todayEpochDay() }
    val title = liveGoal?.title ?: json?.optString("title", "هدف ثبت‌شده").orEmpty().ifBlank { "هدف ثبت‌شده" }
    val status = liveGoal?.status ?: json?.optString("status", "ACTIVE").orEmpty()
    val progress = (liveGoal?.progress ?: json?.optInt("progress", 0) ?: 0).coerceIn(0, 100)
    val targetAmount = liveGoal?.targetAmount
        ?: json?.takeIf { it.has("targetAmount") && !it.isNull("targetAmount") }?.optDouble("targetAmount", -1.0)?.takeIf { it > 0.0 }
    val currentAmount = liveGoal?.currentAmount ?: json?.optDouble("currentAmount", 0.0) ?: 0.0
    val amountUnit = liveGoal?.amountUnit ?: json?.optString("amountUnit", "").orEmpty()
    val endEpochDay = liveGoal?.endEpochDay
        ?: json?.takeIf { it.has("endEpochDay") && !it.isNull("endEpochDay") }?.optLong("endEpochDay", -1L)?.takeIf { it > 0L }
    val daysLeft = endEpochDay?.let { it - today }
        ?: json?.takeIf { it.has("daysLeft") && !it.isNull("daysLeft") }?.optLong("daysLeft")
    val endJalali = endEpochDay?.let { JalaliCalendar.epochDayToJalali(it).formatShort(true) }
        ?: json?.optString("endJalali", "").orEmpty()

    val (statusLabel, statusColor) = when (status) {
        "COMPLETED" -> "تکمیل‌شده" to SuccessGreen
        "NOT_STARTED" -> "شروع‌نشده" to SmartCardGold
        else -> "فعال" to SmartCardLightBlue
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = SmartCardNavy,
        border = BorderStroke(1.dp, SmartCardGold.copy(alpha = 0.42f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("smart_card_goal")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(SmartCardGold.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Flag,
                            contentDescription = null,
                            tint = SmartCardGold,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "کارت هوشمند هدف",
                        style = MaterialTheme.typography.labelMedium,
                        color = SmartCardGold,
                        fontWeight = FontWeight.Bold
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = statusColor.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = TextPrimary,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "پیشرفت",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                )
                Text(
                    text = "${PersianTextUtils.formatInt(progress)}٪",
                    style = MaterialTheme.typography.labelMedium,
                    color = SmartCardGold,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(modifier = Modifier.height(5.dp))
            LinearProgressIndicator(
                progress = { progress / 100f },
                color = SmartCardGold,
                trackColor = SmartCardNavyInner,
                strokeCap = StrokeCap.Round,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(7.dp)
                    .clip(RoundedCornerShape(999.dp))
            )

            if (targetAmount != null && targetAmount > 0.0) {
                val remaining = (targetAmount - currentAmount).coerceAtLeast(0.0)
                Spacer(modifier = Modifier.height(12.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = SmartCardNavyInner,
                    border = BorderStroke(1.dp, SmartCardBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        MetricRow(
                            label = "مقدار هدف",
                            value = PersianTextUtils.formatAmount(targetAmount, amountUnit, true),
                            valueColor = TextPrimary
                        )
                        MetricRow(
                            label = "انجام‌شده",
                            value = PersianTextUtils.formatAmount(currentAmount, amountUnit, true),
                            valueColor = SuccessGreen
                        )
                        MetricRow(
                            label = "باقیمانده",
                            value = PersianTextUtils.formatAmount(remaining, amountUnit, true),
                            valueColor = SmartCardGold
                        )
                    }
                }
            }

            if (endJalali.isNotBlank() || daysLeft != null) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Schedule,
                        contentDescription = null,
                        tint = SmartCardLightBlue,
                        modifier = Modifier.size(15.dp)
                    )
                    val deadlineText = buildString {
                        if (endJalali.isNotBlank()) append("مهلت: $endJalali")
                        if (daysLeft != null) {
                            if (isNotEmpty()) append(" • ")
                            append(
                                when {
                                    daysLeft > 0 -> "${PersianTextUtils.formatInt(daysLeft.toInt())} روز مانده"
                                    daysLeft == 0L -> "امروز"
                                    else -> "${PersianTextUtils.formatInt((-daysLeft).toInt())} روز گذشته"
                                }
                            )
                        }
                    }
                    Text(
                        text = deadlineText,
                        style = MaterialTheme.typography.labelSmall,
                        color = SmartCardLightBlue
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(
                    onClick = {
                        if (goalId != null && goalId > 0L) onOpenGoalDetail(goalId)
                        else onOpenAllGoals()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = SmartCardGold),
                    modifier = Modifier.testTag(
                        if (goalId != null && goalId > 0L) "smart_card_open_goal_$goalId"
                        else "smart_card_action_button"
                    )
                ) {
                    Text(
                        text = if (goalId != null && goalId > 0L) "مشاهده جزئیات هدف" else "رفتن به اهداف",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun GoalListSmartCard(
    json: JSONObject?,
    liveGoals: List<GoalEntity>,
    onOpenGoalDetail: (Long) -> Unit,
    onOpenAllGoals: () -> Unit
) {
    val activeLiveGoals = remember(liveGoals) {
        liveGoals.filter { it.status != "ARCHIVED" }.take(4)
    }
    val itemsArray = remember(json) { json?.optJSONArray("items") }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = SmartCardNavy,
        border = BorderStroke(1.dp, SmartCardBlue.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("smart_card_goal_list")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Outlined.Flag,
                        contentDescription = null,
                        tint = SmartCardGold,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "اهداف ثبت‌شده",
                        style = MaterialTheme.typography.titleSmall,
                        color = TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                }
                TextButton(
                    onClick = onOpenAllGoals,
                    colors = ButtonDefaults.textButtonColors(contentColor = SmartCardLightBlue),
                    modifier = Modifier.testTag("smart_card_module_GOALS")
                ) {
                    Text("همه اهداف", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            if (activeLiveGoals.isNotEmpty()) {
                activeLiveGoals.forEach { goal ->
                    GoalCompactRow(
                        title = goal.title,
                        progress = goal.progress,
                        targetLabel = goal.targetAmount?.takeIf { it > 0.0 }?.let {
                            PersianTextUtils.formatCompactAmount(it, goal.amountUnit, true)
                        },
                        onClick = { onOpenGoalDetail(goal.id) },
                        modifier = Modifier.testTag("smart_card_open_goal_${goal.id}")
                    )
                }
            } else if (itemsArray != null) {
                for (i in 0 until minOf(itemsArray.length(), 4)) {
                    val item = itemsArray.optJSONObject(i) ?: continue
                    val id = item.optLong("goalId", -1L)
                    val title = item.optString("title", "هدف")
                    val progress = item.optInt("progress", 0)
                    val targetAmt = item.takeIf { it.has("targetAmount") && !it.isNull("targetAmount") }
                        ?.optDouble("targetAmount", -1.0)?.takeIf { it > 0.0 }
                    val unit = item.optString("amountUnit", "")
                    GoalCompactRow(
                        title = title,
                        progress = progress,
                        targetLabel = targetAmt?.let { PersianTextUtils.formatCompactAmount(it, unit, true) },
                        onClick = { if (id > 0L) onOpenGoalDetail(id) else onOpenAllGoals() },
                        modifier = Modifier.testTag(if (id > 0L) "smart_card_open_goal_$id" else "smart_card_goal_item_$i")
                    )
                }
            }
        }
    }
}

@Composable
private fun GoalCompactRow(
    title: String,
    progress: Int,
    targetLabel: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = SmartCardNavyInner,
        border = BorderStroke(1.dp, SmartCardBorder),
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!targetLabel.isNullOrBlank()) {
                    Text(
                        text = "هدف: $targetLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = SmartCardGold
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "${PersianTextUtils.formatInt(progress)}٪",
                style = MaterialTheme.typography.labelMedium,
                color = SmartCardLightBlue,
                fontWeight = FontWeight.Bold
            )
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                contentDescription = null,
                tint = TextMuted,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun ModuleSummarySmartCard(
    moduleKey: String,
    json: JSONObject?,
    fallbackTag: String?,
    onNavigateToModule: (String) -> Unit
) {
    val (moduleTitle, icon) = moduleMeta(moduleKey)
    val cardTitle = json?.optString("title", "").orEmpty().ifBlank { moduleTitle }
    val subtitle = json?.optString("subtitle", "").orEmpty().ifBlank { fallbackTag.orEmpty() }
    val metricValue = json?.optString("metricValue", "").orEmpty()

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = SmartCardNavy,
        border = BorderStroke(1.dp, SmartCardBlue.copy(alpha = 0.4f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("smart_card_summary_$moduleKey")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(SmartCardBlue.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = SmartCardLightBlue,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = cardTitle,
                    style = MaterialTheme.typography.titleSmall,
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (metricValue.isNotBlank()) {
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = SmartCardGold.copy(alpha = 0.15f)
                ) {
                    Text(
                        text = metricValue,
                        style = MaterialTheme.typography.labelMedium,
                        color = SmartCardGold,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
            if (moduleKey != "MEMORY_HISTORY" && moduleKey != "NOTES") {
                Spacer(modifier = Modifier.width(4.dp))
                TextButton(
                    onClick = { onNavigateToModule(moduleKey) },
                    colors = ButtonDefaults.textButtonColors(contentColor = SmartCardLightBlue),
                    modifier = Modifier.testTag("smart_card_module_$moduleKey")
                ) {
                    Text("مشاهده", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun MetricRow(
    label: String,
    value: String,
    valueColor: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = valueColor,
            fontWeight = FontWeight.Bold
        )
    }
}

private fun moduleMeta(moduleKey: String): Pair<String, ImageVector> {
    return when (moduleKey.uppercase()) {
        "GOALS" -> "اهداف" to Icons.Outlined.Flag
        "TASKS" -> "فعالیت‌ها" to Icons.Outlined.CheckCircle
        "PLANNING" -> "برنامه‌ریزی و مرور" to Icons.Outlined.CalendarMonth
        "HABITS" -> "عادت‌ها" to Icons.Outlined.Repeat
        "ROUTINES" -> "روتین‌ها" to Icons.Outlined.Schedule
        "REMINDERS" -> "یادآورها" to Icons.Outlined.Alarm
        "NOTES" -> "یادداشت‌ها" to Icons.Outlined.Description
        "STATS" -> "آمار و گزارش" to Icons.AutoMirrored.Outlined.TrendingUp
        "CATEGORIES" -> "دسته‌بندی‌ها" to Icons.Outlined.Category
        "PROFILE_SETTINGS" -> "پروفایل و تنظیمات" to Icons.Outlined.PersonOutline
        else -> "همراه تک۱" to Icons.Outlined.CheckCircle
    }
}
