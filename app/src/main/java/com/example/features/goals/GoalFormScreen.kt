package com.example.features.goals

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.components.CategoryPickerDialog
import com.example.components.FormBottomActionBar
import com.example.components.FormOutlinedInput
import com.example.components.FormSelectorCard
import com.example.components.JalaliDatePickerDialog
import com.example.components.PersianTimePickerDialog
import com.example.components.SubScreenTopBar
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.GoalEntity
import com.example.domain.GoalStatus
import com.example.domain.PriorityLevel
import com.example.ui.theme.DarkBackground
import com.example.ui.theme.DarkDivider
import com.example.ui.theme.DarkSurface
import com.example.ui.theme.LocalAccentTheme
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.utilities.JalaliCalendar
import com.example.utilities.PersianTextUtils

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType

@Composable
fun GoalFormScreen(
    existingGoal: GoalEntity?,
    categories: List<CategoryEntity>,
    usePersianDigits: Boolean,
    onSave: (
        goalId: Long?,
        title: String,
        description: String,
        categoryId: Long?,
        startEpochDay: Long,
        endEpochDay: Long?,
        status: String,
        progress: Int,
        priority: Int,
        reminderEnabled: Boolean,
        reminderHour: Int,
        reminderMinute: Int,
        targetAmount: Double?,
        currentAmount: Double,
        amountUnit: String
    ) -> Unit,
    onCancel: () -> Unit
) {
    val accent = LocalAccentTheme.current
    var title by remember { mutableStateOf(existingGoal?.title ?: "") }
    var description by remember { mutableStateOf(existingGoal?.description ?: "") }
    var selectedCategoryId by remember { mutableStateOf(existingGoal?.categoryId) }
    var startEpochDay by remember { mutableLongStateOf(existingGoal?.startEpochDay ?: JalaliCalendar.todayEpochDay()) }
    var endEpochDay by remember { mutableStateOf(existingGoal?.endEpochDay) }
    var reminderEnabled by remember { mutableStateOf(existingGoal?.reminderEnabled ?: false) }
    var reminderHour by remember { mutableIntStateOf(existingGoal?.reminderHour ?: 9) }
    var reminderMinute by remember { mutableIntStateOf(existingGoal?.reminderMinute ?: 0) }
    var showMoreSettings by remember { mutableStateOf(existingGoal != null) }
    var selectedStatus by remember { mutableStateOf(existingGoal?.status ?: GoalStatus.ACTIVE.key) }
    var progress by remember { mutableIntStateOf(existingGoal?.progress ?: 0) }
    var priority by remember { mutableIntStateOf(existingGoal?.priority ?: PriorityLevel.MEDIUM.value) }
    var targetAmountText by remember {
        mutableStateOf(
            existingGoal?.targetAmount?.let {
                if (kotlin.math.abs(it - it.toLong()) < 0.001) it.toLong().toString() else it.toString()
            } ?: ""
        )
    }
    var currentAmountText by remember {
        mutableStateOf(
            existingGoal?.currentAmount?.takeIf { it > 0.0 }?.let {
                if (kotlin.math.abs(it - it.toLong()) < 0.001) it.toLong().toString() else it.toString()
            } ?: ""
        )
    }
    var amountUnit by remember { mutableStateOf(existingGoal?.amountUnit ?: "") }

    LaunchedEffect(existingGoal?.id) {
        if (existingGoal != null) {
            title = existingGoal.title
            description = existingGoal.description
            selectedCategoryId = existingGoal.categoryId
            startEpochDay = existingGoal.startEpochDay
            endEpochDay = existingGoal.endEpochDay
            reminderEnabled = existingGoal.reminderEnabled
            reminderHour = existingGoal.reminderHour
            reminderMinute = existingGoal.reminderMinute
            selectedStatus = existingGoal.status
            progress = existingGoal.progress
            priority = existingGoal.priority
            targetAmountText = existingGoal.targetAmount?.let {
                if (kotlin.math.abs(it - it.toLong()) < 0.001) it.toLong().toString() else it.toString()
            } ?: ""
            currentAmountText = existingGoal.currentAmount.takeIf { it > 0.0 }?.let {
                if (kotlin.math.abs(it - it.toLong()) < 0.001) it.toLong().toString() else it.toString()
            } ?: ""
            amountUnit = existingGoal.amountUnit
        }
    }

    var showCategoryDialog by remember { mutableStateOf(false) }
    var showStartDateDialog by remember { mutableStateOf(false) }
    var showEndDateDialog by remember { mutableStateOf(false) }
    var showReminderDialog by remember { mutableStateOf(false) }

    val selectedCategoryName = categories.firstOrNull { it.id == selectedCategoryId }?.name ?: "انتخاب"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBackground)
            .navigationBarsPadding()
    ) {
        SubScreenTopBar(
            title = if (existingGoal == null) "ساخت هدف جدید" else "ویرایش هدف",
            onBack = onCancel
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            FormOutlinedInput(
                value = title,
                onValueChange = { title = it },
                label = "عنوان هدف",
                placeholder = "مثلاً: یادگیری زبان انگلیسی",
                testTag = "goal_title_input"
            )

            FormSelectorCard(
                icon = Icons.Filled.GridView,
                label = "دسته بندی",
                pillText = selectedCategoryName,
                onClick = { showCategoryDialog = true },
                testTag = "goal_category_selector"
            )

            FormSelectorCard(
                icon = Icons.Filled.Event,
                label = "تاریخ شروع",
                pillText = JalaliCalendar.formatEpochDayLabel(startEpochDay, usePersianDigits),
                onClick = { showStartDateDialog = true },
                testTag = "goal_start_date_selector"
            )

            FormSelectorCard(
                icon = Icons.Filled.Event,
                label = "تاریخ پایان",
                pillText = endEpochDay?.let {
                    JalaliCalendar.epochDayToJalali(it).formatShort(usePersianDigits)
                } ?: "انتخاب",
                onClick = { showEndDateDialog = true },
                testTag = "goal_end_date_selector"
            )

            FormSelectorCard(
                icon = Icons.Filled.Alarm,
                label = "یادآوری",
                pillText = if (reminderEnabled) {
                    PersianTextUtils.formatTime(reminderHour, reminderMinute, usePersianDigits)
                } else {
                    PersianTextUtils.formatInt(0, usePersianDigits)
                },
                onClick = { showReminderDialog = true },
                testTag = "goal_reminder_selector"
            )

            // "تنظیمات بیشتر" switch row matching screenshot
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "تنظیمات بیشتر",
                    style = MaterialTheme.typography.bodyLarge,
                    color = TextPrimary
                )
                Switch(
                    checked = showMoreSettings,
                    onCheckedChange = { showMoreSettings = it },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = accent.primary,
                        checkedTrackColor = accent.pillBg,
                        uncheckedThumbColor = TextSecondary,
                        uncheckedTrackColor = DarkSurface
                    ),
                    modifier = Modifier.testTag("goal_more_settings_switch")
                )
            }

            AnimatedVisibility(visible = showMoreSettings) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = DarkSurface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        FormOutlinedInput(
                            value = description,
                            onValueChange = { description = it },
                            label = "توضیحات و انگیزه هدف",
                            singleLine = false,
                            minLines = 3,
                            testTag = "goal_description_input"
                        )

                        Text("هدف عددی / مالی (اختیاری)", style = MaterialTheme.typography.labelLarge, color = TextSecondary)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(modifier = Modifier.weight(1f)) {
                                FormOutlinedInput(
                                    value = targetAmountText,
                                    onValueChange = { targetAmountText = it },
                                    label = "مقدار هدف",
                                    placeholder = "مثلاً 10000000",
                                    testTag = "goal_target_amount_input"
                                )
                            }
                            Box(modifier = Modifier.weight(0.75f)) {
                                FormOutlinedInput(
                                    value = amountUnit,
                                    onValueChange = { amountUnit = it },
                                    label = "واحد",
                                    placeholder = "تومان / صفحه",
                                    testTag = "goal_amount_unit_input"
                                )
                            }
                        }
                        FormOutlinedInput(
                            value = currentAmountText,
                            onValueChange = { currentAmountText = it },
                            label = "مقدار فعلی انجام‌شده / پس‌اندازشده",
                            placeholder = "0",
                            testTag = "goal_current_amount_input"
                        )

                        Text("وضعیت شروع", style = MaterialTheme.typography.labelLarge, color = TextSecondary)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(GoalStatus.ACTIVE, GoalStatus.NOT_STARTED).forEach { st ->
                                FilterChip(
                                    selected = selectedStatus == st.key,
                                    onClick = { selectedStatus = st.key },
                                    label = { Text(st.persianTitle) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = accent.pillBg,
                                        selectedLabelColor = accent.primary,
                                        labelColor = TextSecondary
                                    )
                                )
                            }
                        }

                        Text("اولویت", style = MaterialTheme.typography.labelLarge, color = TextSecondary)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PriorityLevel.entries.forEach { p ->
                                FilterChip(
                                    selected = priority == p.value,
                                    onClick = { priority = p.value },
                                    label = { Text(p.persianLabel) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = accent.pillBg,
                                        selectedLabelColor = accent.primary,
                                        labelColor = TextSecondary
                                    )
                                )
                            }
                        }

                        Column {
                            Text(
                                text = "میزان پیشرفت اولیه: ${PersianTextUtils.formatInt(progress, usePersianDigits)}٪",
                                style = MaterialTheme.typography.labelLarge,
                                color = TextSecondary
                            )
                            Slider(
                                value = progress.toFloat(),
                                onValueChange = { progress = it.toInt() },
                                valueRange = 0f..100f,
                                colors = SliderDefaults.colors(
                                    thumbColor = accent.primary,
                                    activeTrackColor = accent.primary,
                                    inactiveTrackColor = DarkDivider
                                )
                            )
                        }

                        if (reminderEnabled) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("یادآوری روزانه فعال است", color = accent.primary, style = MaterialTheme.typography.bodySmall)
                                Surface(
                                    onClick = { reminderEnabled = false },
                                    shape = RoundedCornerShape(8.dp),
                                    color = accent.pillBg
                                ) {
                                    Text(
                                        text = "حذف یادآور",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = accent.primary,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }

        FormBottomActionBar(
            onSubmit = {
                val parsedTarget = PersianTextUtils.toEnglishDigits(targetAmountText)
                    .replace(",", "")
                    .trim()
                    .toDoubleOrNull()
                    ?.takeIf { it > 0.0 }
                val parsedCurrent = PersianTextUtils.toEnglishDigits(currentAmountText)
                    .replace(",", "")
                    .trim()
                    .toDoubleOrNull()
                    ?.coerceAtLeast(0.0) ?: 0.0
                val effectiveProgress = if (parsedTarget != null && parsedTarget > 0.0) {
                    ((parsedCurrent / parsedTarget) * 100.0).toInt().coerceIn(0, 100)
                } else {
                    progress
                }
                onSave(
                    existingGoal?.id,
                    title,
                    description,
                    selectedCategoryId,
                    startEpochDay,
                    endEpochDay,
                    selectedStatus,
                    effectiveProgress,
                    priority,
                    reminderEnabled,
                    reminderHour,
                    reminderMinute,
                    parsedTarget,
                    parsedCurrent,
                    amountUnit.trim()
                )
            },
            onCancel = onCancel
        )
    }

    if (showCategoryDialog) {
        CategoryPickerDialog(
            categories = categories,
            selectedCategoryId = selectedCategoryId,
            onSelect = {
                selectedCategoryId = it?.id
                showCategoryDialog = false
            },
            onDismiss = { showCategoryDialog = false }
        )
    }

    if (showStartDateDialog) {
        JalaliDatePickerDialog(
            initialEpochDay = startEpochDay,
            usePersianDigits = usePersianDigits,
            onDateSelected = {
                startEpochDay = it
                showStartDateDialog = false
            },
            onDismiss = { showStartDateDialog = false }
        )
    }

    if (showEndDateDialog) {
        JalaliDatePickerDialog(
            initialEpochDay = endEpochDay ?: (startEpochDay + 30),
            usePersianDigits = usePersianDigits,
            onDateSelected = {
                endEpochDay = it
                showEndDateDialog = false
            },
            onDismiss = { showEndDateDialog = false }
        )
    }

    if (showReminderDialog) {
        PersianTimePickerDialog(
            initialHour = reminderHour,
            initialMinute = reminderMinute,
            usePersianDigits = usePersianDigits,
            onTimeSelected = { h, m ->
                reminderHour = h
                reminderMinute = m
                reminderEnabled = true
                showReminderDialog = false
            },
            onDismiss = { showReminderDialog = false }
        )
    }
}
