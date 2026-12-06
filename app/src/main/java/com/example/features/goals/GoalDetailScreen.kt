package com.example.features.goals

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.example.components.ConfirmDeleteDialog
import com.example.components.SubScreenTopBar
import com.example.data.local.entity.ActivityTaskEntity
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.GoalEntity
import com.example.domain.GoalStatus
import com.example.ui.theme.DangerRed
import com.example.ui.theme.DarkBackground
import com.example.ui.theme.DarkDivider
import com.example.ui.theme.DarkSurface
import com.example.ui.theme.LocalAccentTheme
import com.example.ui.theme.SuccessGreen
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.utilities.JalaliCalendar
import com.example.utilities.PersianTextUtils

@Composable
fun GoalDetailScreen(
    goal: GoalEntity?,
    category: CategoryEntity?,
    linkedActivities: List<ActivityTaskEntity>,
    usePersianDigits: Boolean,
    onBack: () -> Unit,
    onEdit: (Long) -> Unit,
    onDelete: (Long) -> Unit,
    onUpdateProgress: (GoalEntity, Int) -> Unit,
    onUpdateStatus: (GoalEntity, String) -> Unit,
    onToggleLinkedActivity: (ActivityTaskEntity) -> Unit,
    onAddLinkedActivity: (Long) -> Unit
) {
    val accent = LocalAccentTheme.current
    var showDeleteConfirm by remember { mutableStateOf(false) }

    if (goal == null) {
        Column(modifier = Modifier.fillMaxSize().background(DarkBackground)) {
            SubScreenTopBar(title = "جزئیات هدف", onBack = onBack)
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("هدف مورد نظر یافت نشد.", color = TextSecondary)
            }
        }
        return
    }

    val statusEnum = GoalStatus.fromKey(goal.status)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBackground)
            .navigationBarsPadding()
    ) {
        SubScreenTopBar(
            title = "جزئیات هدف",
            onBack = onBack,
            trailingContent = {
                IconButton(onClick = { onEdit(goal.id) }) {
                    Icon(Icons.Filled.Edit, contentDescription = "ویرایش", tint = TextPrimary)
                }
                IconButton(onClick = { showDeleteConfirm = true }) {
                    Icon(Icons.Filled.DeleteOutline, contentDescription = "حذف", tint = DangerRed)
                }
            }
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = DarkSurface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(18.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = goal.title,
                                style = MaterialTheme.typography.headlineMedium,
                                color = TextPrimary,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(accent.pillBg)
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text(statusEnum.persianTitle, style = MaterialTheme.typography.labelMedium, color = accent.primary)
                            }
                        }

                        if (category != null) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "دسته‌بندی: ${category.name}",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(category.colorHex)
                            )
                        }

                        if (goal.description.isNotBlank()) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(goal.description, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                        }

                        Spacer(modifier = Modifier.height(14.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "شروع: ${JalaliCalendar.epochDayToJalali(goal.startEpochDay).formatFull(usePersianDigits)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                            goal.endEpochDay?.let {
                                val daysLeft = it - JalaliCalendar.todayEpochDay()
                                val daysBadge = when {
                                    daysLeft > 0 -> " (${PersianTextUtils.formatInt(daysLeft.toInt(), usePersianDigits)} روز مانده)"
                                    daysLeft == 0L -> " (امروز)"
                                    else -> " (${PersianTextUtils.formatInt((-daysLeft).toInt(), usePersianDigits)} روز گذشته)"
                                }
                                Text(
                                    text = "پایان: ${JalaliCalendar.epochDayToJalali(it).formatFull(usePersianDigits)}$daysBadge",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (daysLeft < 0 && goal.status != "COMPLETED") DangerRed else TextSecondary
                                )
                            }
                        }

                        if (goal.targetAmount != null && goal.targetAmount > 0.0) {
                            val remaining = (goal.targetAmount - goal.currentAmount).coerceAtLeast(0.0)
                            Spacer(modifier = Modifier.height(14.dp))
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = accent.pillBg.copy(alpha = 0.7f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text("مقدار هدف:", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
                                        Text(
                                            text = PersianTextUtils.formatAmount(goal.targetAmount, goal.amountUnit, usePersianDigits),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = TextPrimary,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text("پیشرفت ثبت‌شده:", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
                                        Text(
                                            text = PersianTextUtils.formatAmount(goal.currentAmount, goal.amountUnit, usePersianDigits),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = SuccessGreen,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text("باقیمانده تا هدف:", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
                                        Text(
                                            text = PersianTextUtils.formatAmount(remaining, goal.amountUnit, usePersianDigits),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = accent.primary,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "پیشرفت: ${PersianTextUtils.formatInt(goal.progress, usePersianDigits)}٪",
                            style = MaterialTheme.typography.titleSmall,
                            color = accent.primary,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { goal.progress / 100f },
                            color = if (goal.progress >= 100) SuccessGreen else accent.primary,
                            trackColor = DarkDivider,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(10.dp)
                                .clip(CircleShape)
                        )
                        if (linkedActivities.isEmpty()) {
                            Slider(
                                value = goal.progress.toFloat(),
                                onValueChange = { onUpdateProgress(goal, it.toInt()) },
                                valueRange = 0f..100f,
                                colors = SliderDefaults.colors(
                                    thumbColor = accent.primary,
                                    activeTrackColor = accent.primary,
                                    inactiveTrackColor = DarkDivider
                                )
                            )
                        } else {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "پیشرفت به‌صورت خودکار بر اساس فعالیت‌های مرتبط محاسبه می‌شود.",
                                style = MaterialTheme.typography.labelSmall,
                                color = TextMuted
                            )
                        }
                    }
                }
            }

            // Status quick buttons
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (goal.status != GoalStatus.COMPLETED.key) {
                        Button(
                            onClick = { onUpdateStatus(goal, GoalStatus.COMPLETED.key) },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = SuccessGreen, contentColor = Color.White),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("تکمیل هدف", fontWeight = FontWeight.Bold)
                        }
                    }
                    if (goal.status != GoalStatus.ACTIVE.key) {
                        Button(
                            onClick = { onUpdateStatus(goal, GoalStatus.ACTIVE.key) },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = accent.primary, contentColor = Color.White),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("فعال‌سازی", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // Linked Activities Section
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "فعالیت‌های زیرمجموعه (${PersianTextUtils.formatInt(linkedActivities.size, usePersianDigits)})",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    Surface(
                        onClick = { onAddLinkedActivity(goal.id) },
                        shape = RoundedCornerShape(10.dp),
                        color = accent.pillBg
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, tint = accent.primary, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("افزودن گام", style = MaterialTheme.typography.labelMedium, color = accent.primary)
                        }
                    }
                }
            }

            if (linkedActivities.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = DarkSurface,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "هنوز فعالیتی به این هدف متصل نشده است.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            } else {
                items(linkedActivities, key = { it.id }) { act ->
                    Surface(
                        onClick = { onToggleLinkedActivity(act) },
                        shape = RoundedCornerShape(14.dp),
                        color = DarkSurface,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (act.isCompleted) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                                contentDescription = null,
                                tint = if (act.isCompleted) accent.primary else TextSecondary
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = act.title,
                                    color = if (act.isCompleted) TextMuted else TextPrimary,
                                    textDecoration = if (act.isCompleted) TextDecoration.LineThrough else TextDecoration.None,
                                    style = MaterialTheme.typography.bodyLarge
                                )
                                Text(
                                    text = JalaliCalendar.formatEpochDayLabel(act.dateEpochDay, usePersianDigits),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextSecondary
                                )
                            }
                        }
                    }
                }
            }

            // History / Creation info
            item {
                goal.completedAt?.let { doneMillis ->
                    val cal = java.util.Calendar.getInstance().apply { timeInMillis = doneMillis }
                    val doneEpoch = JalaliCalendar.calendarToEpochDay(cal)
                    Text(
                        text = "تاریخ تکمیل: ${JalaliCalendar.epochDayToJalali(doneEpoch).formatFull(usePersianDigits)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = SuccessGreen
                    )
                }
            }
        }
    }

    if (showDeleteConfirm) {
        ConfirmDeleteDialog(
            title = "حذف هدف",
            message = "آیا از حذف کامل «${goal.title}» مطمئن هستید؟",
            onConfirm = {
                showDeleteConfirm = false
                onDelete(goal.id)
                onBack()
            },
            onDismiss = { showDeleteConfirm = false }
        )
    }
}
