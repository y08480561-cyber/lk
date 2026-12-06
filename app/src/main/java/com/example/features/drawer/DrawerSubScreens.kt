package com.example.features.drawer

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.filled.AlarmOn
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.example.domain.assistant.ConnectionTestResult
import com.example.domain.assistant.ModelDownloadManager
import com.example.domain.assistant.ModelDownloadSnapshot
import com.example.domain.assistant.OfflineAiSetupStatus
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.components.ConfirmDeleteDialog
import com.example.components.FormOutlinedInput
import com.example.components.GradientAddFab
import com.example.components.PersianTimePickerDialog
import com.example.components.SubScreenTopBar
import com.example.data.local.entity.CategoryEntity
import com.example.data.preferences.AssistantPersonality
import com.example.data.preferences.UserPreferences
import com.example.ui.theme.AccentThemePreset
import com.example.ui.theme.DangerRed
import com.example.ui.theme.DarkBackground
import com.example.ui.theme.DarkSurface
import com.example.ui.theme.DarkSurfaceElevated
import com.example.ui.theme.LocalAccentTheme
import com.example.ui.theme.SuccessGreen
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.utilities.PersianTextUtils

private val categoryColorChoices = listOf(
    0xFFD067C9L,
    0xFF7B74F2L,
    0xFF49C78AL,
    0xFF48A9FEL,
    0xFFE89138L,
    0xFFE86A92L
)

@Composable
fun CategoriesScreen(
    categories: List<CategoryEntity>,
    onSaveCategory: (String, Long, CategoryEntity?) -> Unit,
    onDeleteCategory: (CategoryEntity) -> Unit,
    onBack: () -> Unit
) {
    var editingCategory by remember { mutableStateOf<CategoryEntity?>(null) }
    var showFormDialog by remember { mutableStateOf(false) }
    var categoryToDelete by remember { mutableStateOf<CategoryEntity?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBackground)
            .navigationBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            SubScreenTopBar(title = "دسته بندی ها", onBack = onBack)

            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 100.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(categories, key = { it.id }) { cat ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = DarkSurface,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(Color(cat.colorHex))
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = cat.name,
                                style = MaterialTheme.typography.bodyLarge,
                                color = TextPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = {
                                editingCategory = cat
                                showFormDialog = true
                            }) {
                                Icon(Icons.Filled.Edit, contentDescription = "ویرایش", tint = TextSecondary)
                            }
                            if (!cat.isDefault) {
                                IconButton(onClick = { categoryToDelete = cat }) {
                                    Icon(Icons.Filled.DeleteOutline, contentDescription = "حذف", tint = DangerRed)
                                }
                            }
                        }
                    }
                }
            }
        }

        GradientAddFab(
            onClick = {
                editingCategory = null
                showFormDialog = true
            },
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 20.dp, bottom = 20.dp)
        )
    }

    if (showFormDialog) {
        CategoryFormDialog(
            editing = editingCategory,
            onSave = { name, colorHex ->
                onSaveCategory(name, colorHex, editingCategory)
                showFormDialog = false
            },
            onDismiss = { showFormDialog = false }
        )
    }

    categoryToDelete?.let { target ->
        ConfirmDeleteDialog(
            title = "حذف دسته‌بندی",
            message = "آیا از حذف دسته‌بندی «${target.name}» مطمئن هستید؟",
            onConfirm = {
                onDeleteCategory(target)
                categoryToDelete = null
            },
            onDismiss = { categoryToDelete = null }
        )
    }
}

@Composable
private fun CategoryFormDialog(
    editing: CategoryEntity?,
    onSave: (String, Long) -> Unit,
    onDismiss: () -> Unit
) {
    val accent = LocalAccentTheme.current
    var name by remember { mutableStateOf(editing?.name ?: "") }
    var selectedColor by remember { mutableLongStateOf(editing?.colorHex ?: categoryColorChoices.first()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = DarkSurfaceElevated,
        title = {
            Text(
                text = if (editing == null) "دسته‌بندی جدید" else "ویرایش دسته‌بندی",
                color = TextPrimary,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FormOutlinedInput(value = name, onValueChange = { name = it }, label = "نام دسته‌بندی")
                Text("رنگ دسته‌بندی", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    categoryColorChoices.forEach { hex ->
                        val active = hex == selectedColor
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(Color(hex))
                                .then(if (active) Modifier.border(2.5.dp, Color.White, CircleShape) else Modifier)
                                .clickable { selectedColor = hex },
                            contentAlignment = Alignment.Center
                        ) {
                            if (active) {
                                Icon(Icons.Filled.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name, selectedColor) }) {
                Text("ذخیره", color = accent.primary, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("انصراف", color = TextSecondary)
            }
        }
    )
}

@Composable
fun ThemeCustomizationScreen(
    selectedKey: String,
    onSelectPreset: (String) -> Unit,
    onBack: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBackground)
            .navigationBarsPadding()
    ) {
        SubScreenTopBar(title = "شخصی‌سازی رنگ و تم", onBack = onBack)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "رنگ اصلی رابط تاریک را انتخاب کنید:",
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary
            )

            AccentThemePreset.entries.forEach { preset ->
                val isSelected = preset.key == selectedKey
                Surface(
                    onClick = { onSelectPreset(preset.key) },
                    shape = RoundedCornerShape(16.dp),
                    color = DarkSurface,
                    border = if (isSelected) androidx.compose.foundation.BorderStroke(1.5.dp, preset.primary) else null,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(preset.gradient)
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Text(
                            text = preset.persianName,
                            style = MaterialTheme.typography.bodyLarge,
                            color = TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        if (isSelected) {
                            Icon(Icons.Filled.Check, contentDescription = "انتخاب شده", tint = preset.primary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsScreen(
    preferences: UserPreferences,
    runtimeSessionToken: String = "",
    apiTestResult: ConnectionTestResult? = null,
    isTestingApi: Boolean = false,
    onSaveAiConfiguration: (String, String, String, String, String, String, String) -> Unit = { _, _, _, _, _, _, _ -> },
    onTestAiConnection: (String, String, String, String, String) -> Unit = { _, _, _, _, _ -> },
    modelDownloadSnapshot: ModelDownloadSnapshot = ModelDownloadSnapshot(),
    onOpenOfflineAiSetup: () -> Unit = {},
    onSetNotifications: (Boolean) -> Unit,
    onSetDailySummary: (Boolean, Int, Int) -> Unit,
    onSetPersianDigits: (Boolean) -> Unit,
    onSelectAssistantPersonality: (String) -> Unit = {},
    onTestNotification: () -> Unit,
    onResetCoachTour: () -> Unit,
    onReopenOnboarding: () -> Unit,
    onClearAllData: () -> Unit,
    onBack: () -> Unit
) {
    val accent = LocalAccentTheme.current
    val context = LocalContext.current
    var showTimePicker by remember { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBackground)
            .navigationBarsPadding()
    ) {
        SubScreenTopBar(title = "تنظیمات", onBack = onBack)

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                val isModelReady = modelDownloadSnapshot.status == OfflineAiSetupStatus.READY
                Surface(shape = RoundedCornerShape(16.dp), color = DarkSurface, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.Memory,
                                contentDescription = null,
                                tint = if (isModelReady) SuccessGreen else accent.primary,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "موتور هوش مصنوعی آفلاین (LiteRT-LM)",
                                style = MaterialTheme.typography.titleMedium,
                                color = accent.primary,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            text = "مدل زبانی ${ModelDownloadManager.MODEL_NAME} پس از یک بار دانلود، به‌صورت ۱۰۰٪ آفلاین و بدون نیاز به اینترنت یا سرور ابری روی گوشی شما اجرا می‌شود.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = DarkSurfaceElevated,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "وضعیت فعلی: ${modelDownloadSnapshot.status.persianTitle}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (isModelReady) SuccessGreen else TextPrimary,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = modelDownloadSnapshot.statusMessage,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextSecondary
                                )
                                if (modelDownloadSnapshot.activeBackendLabel.isNotBlank()) {
                                    Text(
                                        text = "شتاب‌دهنده فعال: ${modelDownloadSnapshot.activeBackendLabel}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = accent.primary
                                    )
                                }
                            }
                        }
                        Button(
                            onClick = onOpenOfflineAiSetup,
                            colors = ButtonDefaults.buttonColors(containerColor = accent.primary, contentColor = Color.White),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("settings_offline_ai_button")
                        ) {
                            Text("مدیریت و راه‌اندازی مدل آفلاین", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            item {
                val canExactAlarms = remember(context) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
                        am?.canScheduleExactAlarms() == true
                    } else {
                        true
                    }
                }
                Surface(shape = RoundedCornerShape(16.dp), color = DarkSurface, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text("اعلان‌ها و یادآورها (AlarmManager)", style = MaterialTheme.typography.titleMedium, color = accent.primary, fontWeight = FontWeight.Bold)
                        SettingSwitchRow(
                            title = "فعال‌سازی اعلان‌های یادآور",
                            subtitle = "ارسال اعلان محلی دقیق برای هدف‌ها، عادت‌ها و یادآورها",
                            checked = preferences.notificationsEnabled,
                            onCheckedChange = onSetNotifications
                        )
                        SettingSwitchRow(
                            title = "یادآور مرور روزانه",
                            subtitle = "ساعت ${PersianTextUtils.formatTime(preferences.dailySummaryHour, preferences.dailySummaryMinute, preferences.usePersianDigits)}",
                            checked = preferences.dailySummaryEnabled,
                            onCheckedChange = { enabled ->
                                onSetDailySummary(enabled, preferences.dailySummaryHour, preferences.dailySummaryMinute)
                            }
                        )
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !canExactAlarms) {
                            OutlinedButton(
                                onClick = {
                                    runCatching {
                                        val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                                            data = Uri.parse("package:${context.packageName}")
                                        }
                                        context.startActivity(intent)
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Filled.AlarmOn, contentDescription = null, tint = accent.primary, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("اعطای دسترسی آلارم دقیق در تنظیمات اندروید", color = accent.primary)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = { showTimePicker = true },
                                colors = ButtonDefaults.buttonColors(containerColor = accent.pillBg, contentColor = accent.primary),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                            ) {
                                Text("تنظیم ساعت مرور")
                            }
                            Button(
                                onClick = onTestNotification,
                                colors = ButtonDefaults.buttonColors(containerColor = accent.primary, contentColor = Color.White),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Filled.NotificationsActive, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("تست اعلان")
                            }
                        }
                    }
                }
            }

            item {
                Surface(shape = RoundedCornerShape(16.dp), color = DarkSurface, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("نمایش و راهنما", style = MaterialTheme.typography.titleMedium, color = accent.primary, fontWeight = FontWeight.Bold)
                        SettingSwitchRow(
                            title = "استفاده از اعداد فارسی",
                            subtitle = "نمایش تاریخ‌ها و آمار با ارقام فارسی (۰ تا ۹)",
                            checked = preferences.usePersianDigits,
                            onCheckedChange = onSetPersianDigits
                        )
                        Surface(
                            onClick = onResetCoachTour,
                            shape = RoundedCornerShape(12.dp),
                            color = DarkSurfaceElevated,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.Replay, contentDescription = null, tint = accent.primary)
                                Spacer(modifier = Modifier.width(10.dp))
                                Text("نمایش مجدد نکات راهنمای صفحه امروز", color = TextPrimary, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        Surface(
                            onClick = onReopenOnboarding,
                            shape = RoundedCornerShape(12.dp),
                            color = DarkSurfaceElevated,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.Add, contentDescription = null, tint = accent.primary)
                                Spacer(modifier = Modifier.width(10.dp))
                                Text("مرور دوباره صفحات معرفی اولیه", color = TextPrimary, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }

            item {
                val activePersonality = AssistantPersonality.fromKey(preferences.assistantPersonalityKey)
                Surface(shape = RoundedCornerShape(16.dp), color = DarkSurface, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("شخصیت دستیار هوشمند", style = MaterialTheme.typography.titleMedium, color = accent.primary, fontWeight = FontWeight.Bold)
                        Text(
                            text = "لحن پاسخ‌گویی دستیار را انتخاب کنید (بدون تغییر در دقت داده‌های واقعی):",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                        AssistantPersonality.entries.forEach { preset ->
                            val selected = preset == activePersonality
                            Surface(
                                onClick = { onSelectAssistantPersonality(preset.key) },
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) accent.pillBg else DarkSurfaceElevated,
                                border = if (selected) androidx.compose.foundation.BorderStroke(1.dp, accent.primary) else null,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("${preset.persianLabel} (${preset.englishLabel})", color = TextPrimary, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                        Text(preset.subtitle, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                                    }
                                    if (selected) {
                                        Icon(Icons.Filled.Check, contentDescription = "فعال", tint = accent.primary)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                Surface(
                    onClick = { showResetConfirm = true },
                    shape = RoundedCornerShape(16.dp),
                    color = DarkSurface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.DeleteForever, contentDescription = null, tint = DangerRed)
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text("پاکسازی کامل داده‌های محلی", color = DangerRed, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                            Text("حذف تمام هدف‌ها، عادت‌ها، فعالیت‌ها و گفتگوها از حافظه گوشی", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }

    if (showTimePicker) {
        PersianTimePickerDialog(
            initialHour = preferences.dailySummaryHour,
            initialMinute = preferences.dailySummaryMinute,
            usePersianDigits = preferences.usePersianDigits,
            onTimeSelected = { h, m ->
                onSetDailySummary(true, h, m)
                showTimePicker = false
            },
            onDismiss = { showTimePicker = false }
        )
    }

    if (showResetConfirm) {
        ConfirmDeleteDialog(
            title = "پاکسازی پایگاه‌داده",
            message = "تمام داده‌های ذخیره شده روی این گوشی به‌طور دائمی حذف خواهند شد. ادامه می‌دهید؟",
            onConfirm = {
                onClearAllData()
                showResetConfirm = false
            },
            onDismiss = { showResetConfirm = false }
        )
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val accent = LocalAccentTheme.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = TextPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = accent.primary,
                checkedTrackColor = accent.pillBg,
                uncheckedThumbColor = TextSecondary,
                uncheckedTrackColor = DarkSurfaceElevated
            )
        )
    }
}

@Composable
fun AboutAndGuideScreen(
    onReopenOnboarding: () -> Unit,
    onBack: () -> Unit
) {
    val accent = LocalAccentTheme.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBackground)
            .navigationBarsPadding()
    ) {
        SubScreenTopBar(title = "درباره همراه تک1 و حریم خصوصی", onBack = onBack)

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Surface(shape = RoundedCornerShape(16.dp), color = DarkSurface, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Shield, contentDescription = null, tint = SuccessGreen)
                            Spacer(modifier = Modifier.width(10.dp))
                            Text("۱۰۰٪ محلی و بدون سرور", style = MaterialTheme.typography.titleMedium, color = TextPrimary, fontWeight = FontWeight.Bold)
                        }
                        Text(
                            text = "همراه تک1 تمامی هدف‌ها، عادت‌ها، فعالیت‌ها، روتین‌ها و تاریخچه گفتگوهای دستیار را فقط در پایگاه‌داده داخلی گوشی شما (Room و DataStore) ذخیره می‌کند.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary
                        )
                        Text(
                            text = "هیچ حساب کاربری ابری، سرور خارجی یا پشتیبان‌گیری خودکار روی اینترنت وجود ندارد؛ بنابراین پاک کردن داده‌های برنامه یا حذف نصب برنامه، اطلاعات محلی را پاک خواهد کرد.",
                            style = MaterialTheme.typography.bodySmall,
                            color = accent.primary
                        )
                    }
                }
            }

            item {
                Surface(shape = RoundedCornerShape(16.dp), color = DarkSurface, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("هوش مصنوعی کاملاً آفلاین LiteRT-LM", style = MaterialTheme.typography.titleMedium, color = TextPrimary, fontWeight = FontWeight.Bold)
                        Text(
                            text = "دستیار هوشمند همراه تک1 از موتور رسمی Google LiteRT-LM و مدل Gemma 4 E2B-it (حدود ۲.۵۹ گیگابایت) روی خود گوشی استفاده می‌کند. مدل فقط یک‌بار از مخزن رسمی دانلود شده و پس از آن تمام مکالمات، ابزارهای ثبت کار و یادآورهای AlarmManager بدون اینترنت اجرا می‌شوند.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary
                        )
                    }
                }
            }

            item {
                Button(
                    onClick = onReopenOnboarding,
                    colors = ButtonDefaults.buttonColors(containerColor = accent.primary, contentColor = Color.White),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().height(50.dp)
                ) {
                    Text("مشاهده مجدد راهنمای شروع", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun AppGuideScreen(
    onBack: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBackground)
            .navigationBarsPadding()
            .testTag("app_guide_screen")
    ) {
        SubScreenTopBar(title = "", onBack = onBack)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .testTag("app_guide_empty_content")
        )
    }
}
