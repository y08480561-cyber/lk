package com.example.features.assistant

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.components.ConfirmDeleteDialog
import com.example.components.FormOutlinedInput
import com.example.components.SubScreenTopBar
import com.example.domain.assistant.ModelDownloadManager
import com.example.domain.assistant.ModelDownloadSnapshot
import com.example.domain.assistant.OfflineAiSetupStatus
import com.example.presentation.LocalModelTestResult
import com.example.ui.theme.DangerRed
import com.example.ui.theme.DarkBackground
import com.example.ui.theme.DarkDivider
import com.example.ui.theme.DarkSurface
import com.example.ui.theme.DarkSurfaceElevated
import com.example.ui.theme.LocalAccentTheme
import com.example.ui.theme.SuccessGreen
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.WarningOrange
import java.util.Locale

@Composable
fun OfflineAiSetupScreen(
    snapshot: ModelDownloadSnapshot,
    isTestingModel: Boolean,
    testResult: LocalModelTestResult?,
    onRefreshState: () -> Unit,
    onStartOrResumeDownload: (String?) -> Unit,
    onPauseDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onPrepareEngine: () -> Unit,
    onDeleteModel: () -> Unit,
    onRunLocalTest: (String) -> Unit,
    onBack: () -> Unit
) {
    val accent = LocalAccentTheme.current
    var showTokenInput by remember { mutableStateOf(false) }
    var inMemoryToken by remember { mutableStateOf("") }
    var testPrompt by remember { mutableStateOf("سلام! خودت را به فارسی در دو جمله معرفی کن.") }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        onRefreshState()
    }

    LaunchedEffect(snapshot.requiresAuthToken) {
        if (snapshot.requiresAuthToken) {
            showTokenInput = true
        }
    }

    val statusColor = when (snapshot.status) {
        OfflineAiSetupStatus.READY -> SuccessGreen
        OfflineAiSetupStatus.FAILED -> DangerRed
        OfflineAiSetupStatus.PAUSED, OfflineAiSetupStatus.CANCELLED -> WarningOrange
        OfflineAiSetupStatus.DOWNLOADING,
        OfflineAiSetupStatus.CONNECTING,
        OfflineAiSetupStatus.VERIFYING,
        OfflineAiSetupStatus.PREPARING -> accent.primary
        OfflineAiSetupStatus.READY_TO_DOWNLOAD,
        OfflineAiSetupStatus.NOT_DOWNLOADED -> TextSecondary
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DarkBackground)
            .navigationBarsPadding()
            .imePadding()
    ) {
        SubScreenTopBar(
            title = "راه‌اندازی هوش مصنوعی آفلاین",
            onBack = onBack
        )

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .testTag("offline_ai_list"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Model Spec Card
            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = DarkSurface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.Memory,
                                contentDescription = null,
                                tint = accent.primary,
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${ModelDownloadManager.MODEL_NAME} (LiteRT-LM)",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = TextPrimary,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = ModelDownloadManager.MODEL_SOURCE_FILE,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextSecondary
                                )
                            }
                        }

                        Text(
                            text = "این مدل رسمی (~۲.۵۹ گیگابایت) فقط یک بار از مخزن Hugging Face در حافظه خصوصی برنامه دانلود می‌شود و پس از نصب، تمامی گفتگوها و اجرای ابزارهای برنامه‌ریزی به‌صورت ۱۰۰٪ آفلاین روی گوشی اجرا می‌شوند.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            SpecBadge(
                                label = "حجم تقریبی / فضای آزاد",
                                value = "${formatBytes(snapshot.expectedSizeBytes)} • آزاد: ${formatBytes(snapshot.availableDiskBytes)}",
                                modifier = Modifier.weight(1f)
                            )
                            SpecBadge(
                                label = "حالت اجرایی",
                                value = snapshot.activeBackendLabel.ifBlank { "CPU-Safe (arm64)" },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            // Live Setup Status & Progress Card
            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = DarkSurface,
                    border = BorderStroke(1.dp, statusColor.copy(alpha = 0.4f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("offline_ai_status_card")
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val icon = when (snapshot.status) {
                                OfflineAiSetupStatus.READY -> Icons.Filled.CheckCircle
                                OfflineAiSetupStatus.FAILED -> Icons.Filled.ErrorOutline
                                else -> Icons.Filled.CloudDownload
                            }
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = statusColor,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = snapshot.status.persianTitle,
                                style = MaterialTheme.typography.titleMedium,
                                color = statusColor,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("offline_ai_status_title")
                            )
                            if (snapshot.totalBytes > 0L || snapshot.downloadedBytes > 0L) {
                                Text(
                                    text = "${snapshot.progressPercent}%",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = TextPrimary,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        Text(
                            text = snapshot.statusMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextPrimary
                        )

                        if (com.example.BuildConfig.DEBUG &&
                            snapshot.status == OfflineAiSetupStatus.FAILED &&
                            !snapshot.debugDiagnostic.isNullOrBlank()
                        ) {
                            Surface(
                                color = DangerRed.copy(alpha = 0.1f),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("offline_ai_debug_diagnostic")
                            ) {
                                Text(
                                    text = "Debug: ${snapshot.debugDiagnostic}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = DangerRed,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }

                        if (snapshot.isDownloadingOrActive || snapshot.downloadedBytes > 0L) {
                            if (snapshot.totalBytes > 0L) {
                                LinearProgressIndicator(
                                    progress = { (snapshot.progressPercent / 100f).coerceIn(0f, 1f) },
                                    color = statusColor,
                                    trackColor = DarkSurfaceElevated,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(8.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .testTag("offline_ai_progress_bar")
                                )
                            } else {
                                LinearProgressIndicator(
                                    color = statusColor,
                                    trackColor = DarkSurfaceElevated,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(8.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .testTag("offline_ai_progress_bar")
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                val sizeText = if (snapshot.totalBytes > 0L) {
                                    "${formatBytes(snapshot.downloadedBytes)} / ${formatBytes(snapshot.totalBytes)}"
                                } else {
                                    "دریافت‌شده: ${formatBytes(snapshot.downloadedBytes)}"
                                }
                                Text(
                                    text = sizeText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextSecondary
                                )
                                if (snapshot.speedBytesPerSec > 0L && snapshot.status == OfflineAiSetupStatus.DOWNLOADING) {
                                    Text(
                                        text = "${formatBytes(snapshot.speedBytesPerSec)}/s",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = accent.primary
                                    )
                                }
                            }
                        }

                        if (!snapshot.sha256Hex.isNullOrBlank()) {
                            Text(
                                text = "SHA-256: ${snapshot.sha256Hex.take(16)}...",
                                style = MaterialTheme.typography.labelSmall,
                                color = TextMuted
                            )
                        }

                        // Primary Action Buttons
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            when (snapshot.status) {
                                OfflineAiSetupStatus.NOT_DOWNLOADED,
                                OfflineAiSetupStatus.READY_TO_DOWNLOAD,
                                OfflineAiSetupStatus.PAUSED,
                                OfflineAiSetupStatus.CANCELLED,
                                OfflineAiSetupStatus.FAILED -> {
                                    Button(
                                        onClick = {
                                            onStartOrResumeDownload(inMemoryToken.trim().takeIf { it.isNotEmpty() })
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = accent.primary,
                                            contentColor = Color.White
                                        ),
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("offline_ai_download_button")
                                    ) {
                                        Icon(Icons.Filled.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = if (snapshot.canResume) "ادامه دانلود مدل" else "دانلود و نصب مدل آفلاین",
                                            fontWeight = FontWeight.Bold
                                        )
                                    }

                                    if (snapshot.downloadedBytes > 0L) {
                                        OutlinedButton(
                                            onClick = onCancelDownload,
                                            border = BorderStroke(1.dp, WarningOrange.copy(alpha = 0.6f)),
                                            shape = RoundedCornerShape(14.dp),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 48.dp)
                                                .testTag("offline_ai_cancel_button")
                                        ) {
                                            Icon(Icons.Filled.Cancel, contentDescription = null, tint = WarningOrange, modifier = Modifier.size(18.dp))
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text("حذف فایل نیمه‌تمام و شروع مجدد", color = WarningOrange)
                                        }
                                    }
                                }

                                OfflineAiSetupStatus.CONNECTING,
                                OfflineAiSetupStatus.DOWNLOADING -> {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        OutlinedButton(
                                            onClick = onPauseDownload,
                                            border = BorderStroke(1.dp, accent.primary),
                                            shape = RoundedCornerShape(14.dp),
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("offline_ai_pause_button")
                                        ) {
                                            Icon(Icons.Filled.Pause, contentDescription = null, tint = accent.primary, modifier = Modifier.size(18.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("توقف", color = accent.primary)
                                        }
                                        OutlinedButton(
                                            onClick = onCancelDownload,
                                            border = BorderStroke(1.dp, DangerRed),
                                            shape = RoundedCornerShape(14.dp),
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("offline_ai_cancel_button")
                                        ) {
                                            Icon(Icons.Filled.Cancel, contentDescription = null, tint = DangerRed, modifier = Modifier.size(18.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("لغو", color = DangerRed)
                                        }
                                    }
                                }

                                OfflineAiSetupStatus.VERIFYING,
                                OfflineAiSetupStatus.PREPARING -> {
                                    Button(
                                        onClick = onPrepareEngine,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = accent.pillBg,
                                            contentColor = accent.primary
                                        ),
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("offline_ai_prepare_button")
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            color = accent.primary,
                                            strokeWidth = 2.dp
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("آماده‌سازی موتور LiteRT-LM", fontWeight = FontWeight.Bold)
                                    }
                                }

                                OfflineAiSetupStatus.READY -> {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        OutlinedButton(
                                            onClick = onPrepareEngine,
                                            border = BorderStroke(1.dp, DarkDivider),
                                            shape = RoundedCornerShape(14.dp),
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("offline_ai_prepare_button")
                                        ) {
                                            Icon(Icons.Filled.Refresh, contentDescription = null, tint = TextPrimary, modifier = Modifier.size(18.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("بررسی موتور", color = TextPrimary)
                                        }
                                        OutlinedButton(
                                            onClick = { showDeleteConfirm = true },
                                            border = BorderStroke(1.dp, DangerRed.copy(alpha = 0.7f)),
                                            shape = RoundedCornerShape(14.dp),
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("offline_ai_delete_button")
                                        ) {
                                            Icon(Icons.Filled.DeleteOutline, contentDescription = null, tint = DangerRed, modifier = Modifier.size(18.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("حذف مدل", color = DangerRed)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Optional Volatile RAM Token Section (never persisted anywhere)
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = DarkSurface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TextButton(
                            onClick = { showTokenInput = !showTokenInput },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("offline_ai_token_toggle")
                        ) {
                            Icon(Icons.Filled.Key, contentDescription = null, tint = accent.primary, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (showTokenInput) "بستن بخش توکن اختیاری Hugging Face" else "تنظیم توکن اختیاری Hugging Face (در صورت نیاز مخزن)",
                                color = accent.primary,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        AnimatedVisibility(visible = showTokenInput) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = inMemoryToken,
                                    onValueChange = { inMemoryToken = it },
                                    label = { Text("توکن اختیاری Hugging Face", color = accent.primary) },
                                    placeholder = { Text("hf_...", color = TextMuted) },
                                    singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = accent.primary,
                                        unfocusedBorderColor = DarkDivider,
                                        focusedTextColor = TextPrimary,
                                        unfocusedTextColor = TextPrimary,
                                        cursorColor = accent.primary
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("offline_ai_token_input")
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Filled.Shield,
                                        contentDescription = null,
                                        tint = SuccessGreen,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "این توکن فقط در حافظه موقت RAM هنگام دانلود استفاده می‌شود و هرگز روی حافظه یا DataStore ذخیره نمی‌گردد.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TextSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Real On-Device Local Inference Test Card
            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = DarkSurface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "آزمایش واقعی مدل روی دستگاه",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "پس از نصب مدل، می‌توانید مستقیماً بدون اینترنت استنتاج واقعی موتور LiteRT-LM را بررسی کنید:",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )

                        FormOutlinedInput(
                            value = testPrompt,
                            onValueChange = { testPrompt = it },
                            label = "پرسش آزمایشی به فارسی یا انگلیسی",
                            singleLine = false,
                            minLines = 2,
                            testTag = "offline_ai_test_input"
                        )

                        Button(
                            onClick = { onRunLocalTest(testPrompt) },
                            enabled = !isTestingModel && snapshot.status == OfflineAiSetupStatus.READY,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = accent.primary,
                                contentColor = Color.White
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("offline_ai_test_button")
                        ) {
                            if (isTestingModel) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    color = Color.White,
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("در حال اجرای واقعی مدل...")
                            } else {
                                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("اجرای آزمایشی آفلاین", fontWeight = FontWeight.Bold)
                            }
                        }

                        if (testResult != null) {
                            Surface(
                                color = if (testResult.isSuccess) SuccessGreen.copy(alpha = 0.14f) else DangerRed.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("offline_ai_test_result")
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = if (testResult.isSuccess) {
                                            "پاسخ واقعی LiteRT-LM (${testResult.backendUsed} • ${testResult.latencyMs}ms)"
                                        } else {
                                            "خطای اجرای آزمایشی (${testResult.latencyMs}ms)"
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (testResult.isSuccess) SuccessGreen else DangerRed,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = testResult.responseText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = TextPrimary
                                    )
                                    if (com.example.BuildConfig.DEBUG && testResult.diagnosticSummary.isNotBlank()) {
                                        Text(
                                            text = testResult.diagnosticSummary,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = TextSecondary,
                                            modifier = Modifier.testTag("offline_ai_test_diagnostic")
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDeleteConfirm) {
        ConfirmDeleteDialog(
            title = "حذف مدل آفلاین",
            message = "فایل مدل Gemma 4 E2B-it (~۲.۵۹ گیگابایت) از حافظه خصوصی برنامه حذف می‌شود و تا زمان دانلود مجدد، گفتگوی عمومی آفلاین غیرفعال خواهد شد. ادامه می‌دهید؟",
            onConfirm = {
                inMemoryToken = ""
                onDeleteModel()
                showDeleteConfirm = false
            },
            onDismiss = { showDeleteConfirm = false }
        )
    }
}

@Composable
private fun SpecBadge(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = DarkSurfaceElevated,
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(text = label, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                color = TextPrimary,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "۰ مگابایت"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024.0) {
        String.format(Locale.US, "%.2f GB", mb / 1024.0)
    } else if (mb >= 1.0) {
        String.format(Locale.US, "%.1f MB", mb)
    } else {
        val kb = bytes / 1024.0
        String.format(Locale.US, "%.0f KB", kb)
    }
}
