package com.example.features.goals

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircleOutline
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.components.ConfirmDeleteDialog
import com.example.components.EmptyStateView
import com.example.components.PlannerTopBar
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.GoalEntity
import com.example.presentation.PlannerUiState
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
fun GoalsScreen(
    state: PlannerUiState,
    onMenuClick: () -> Unit,
    onOpenGoalDetail: (Long) -> Unit,
    onEditGoal: (Long) -> Unit,
    onDeleteGoal: (Long) -> Unit
) {
    val accent = LocalAccentTheme.current
    val usePersianDigits = state.preferences.usePersianDigits
    // Tab 0 = فعال (right), Tab 1 = شروع نشده (left) — matching screenshots!
    var selectedTab by remember { mutableIntStateOf(0) }
    var showArchive by remember { mutableStateOf(false) }
    var showSearch by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var goalToDelete by remember { mutableStateOf<GoalEntity?>(null) }

    val categoryMap = remember(state.categories) { state.categories.associateBy { it.id } }

    val filteredGoals = remember(state.goals, selectedTab, showArchive, searchQuery) {
        state.goals.filter { goal ->
            val matchesBucket = if (showArchive) {
                goal.status == "COMPLETED" || goal.status == "ARCHIVED"
            } else {
                if (selectedTab == 0) goal.status == "ACTIVE" else goal.status == "NOT_STARTED"
            }
            val matchesQuery = searchQuery.isBlank() || goal.title.contains(searchQuery, ignoreCase = true)
            matchesBucket && matchesQuery
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBackground)
    ) {
        PlannerTopBar(
            title = if (showArchive) "بایگانی هدف ها" else "هدف ها",
            onMenuClick = onMenuClick,
            showArchiveAction = true,
            isArchiveActive = showArchive,
            onArchiveClick = { showArchive = !showArchive },
            showSearchAction = true,
            onSearchClick = { showSearch = !showSearch }
        )

        AnimatedVisibility(visible = showSearch) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("جستجو در هدف ها...", color = TextMuted) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = accent.primary) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Filled.Close, contentDescription = "پاک کردن", tint = TextSecondary)
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = accent.primary,
                    unfocusedBorderColor = DarkDivider,
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
            )
        }

        if (!showArchive) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
            ) {
                GoalTabItem(
                    label = "فعال",
                    icon = Icons.Filled.CheckCircleOutline,
                    isSelected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    modifier = Modifier.weight(1f).testTag("goals_tab_active")
                )
                GoalTabItem(
                    label = "شروع نشده",
                    icon = Icons.Filled.RemoveCircleOutline,
                    isSelected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    modifier = Modifier.weight(1f).testTag("goals_tab_not_started")
                )
            }
        }

        if (filteredGoals.isEmpty()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                EmptyStateView(
                    message = if (showArchive) "هیچ هدف تکمیل یا بایگانی‌شده‌ای وجود ندارد" else "هیچ هدفی هنوز ثبت نشده است"
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 110.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(filteredGoals, key = { it.id }) { goal ->
                    GoalItemCard(
                        goal = goal,
                        category = goal.categoryId?.let { categoryMap[it] },
                        linkedTasksCount = state.activities.count { it.goalId == goal.id },
                        usePersianDigits = usePersianDigits,
                        onClick = { onOpenGoalDetail(goal.id) },
                        onEdit = { onEditGoal(goal.id) },
                        onDelete = { goalToDelete = goal }
                    )
                }
            }
        }
    }

    goalToDelete?.let { target ->
        ConfirmDeleteDialog(
            title = "حذف هدف",
            message = "آیا از حذف هدف «${target.title}» مطمئن هستید؟",
            onConfirm = {
                onDeleteGoal(target.id)
                goalToDelete = null
            },
            onDismiss = { goalToDelete = null }
        )
    }
}

@Composable
private fun GoalTabItem(
    label: String,
    icon: ImageVector,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = LocalAccentTheme.current
    Column(
        modifier = modifier
            .clickable(onClick = onClick)
            .padding(top = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (isSelected) accent.primary else TextSecondary,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = if (isSelected) TextPrimary else TextSecondary,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.5.dp)
                .background(if (isSelected) accent.primary else DarkDivider)
        )
    }
}

@Composable
private fun GoalItemCard(
    goal: GoalEntity,
    category: CategoryEntity?,
    linkedTasksCount: Int,
    usePersianDigits: Boolean,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val accent = LocalAccentTheme.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = DarkSurface,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = goal.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    if (category != null) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(category.colorHex).copy(alpha = 0.16f))
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = category.name,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(category.colorHex)
                            )
                        }
                    }
                }
                IconButton(onClick = onEdit, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Filled.Edit, contentDescription = "ویرایش", tint = TextSecondary, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Filled.DeleteOutline, contentDescription = "حذف", tint = DangerRed, modifier = Modifier.size(18.dp))
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "شروع: ${JalaliCalendar.formatEpochDayLabel(goal.startEpochDay, usePersianDigits)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
                goal.endEpochDay?.let { end ->
                    Text(
                        text = "پایان: ${JalaliCalendar.epochDayToJalali(end).formatShort(usePersianDigits)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
            }

            if (goal.targetAmount != null && goal.targetAmount > 0.0) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "هدف: ${PersianTextUtils.formatCompactAmount(goal.targetAmount, goal.amountUnit, usePersianDigits)} • انجام‌شده: ${PersianTextUtils.formatCompactAmount(goal.currentAmount, goal.amountUnit, usePersianDigits)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = accent.primary,
                    fontWeight = FontWeight.Medium
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { goal.progress / 100f },
                color = if (goal.status == "COMPLETED") SuccessGreen else accent.primary,
                trackColor = DarkDivider,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(7.dp)
                    .clip(CircleShape)
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "پیشرفت: ${PersianTextUtils.formatInt(goal.progress, usePersianDigits)}٪",
                    style = MaterialTheme.typography.labelSmall,
                    color = accent.primary
                )
                if (linkedTasksCount > 0) {
                    Text(
                        text = "${PersianTextUtils.formatInt(linkedTasksCount, usePersianDigits)} فعالیت مرتبط",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )
                }
            }
        }
    }
}
