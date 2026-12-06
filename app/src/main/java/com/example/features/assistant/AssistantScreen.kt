package com.example.features.assistant

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.outlined.TrendingUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.NorthWest
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.entity.ActivityTaskEntity
import com.example.data.local.entity.AssistantMessageEntity
import com.example.data.local.entity.ConversationSessionEntity
import com.example.data.local.entity.DailyReviewEntity
import com.example.data.local.entity.GoalEntity
import com.example.data.local.entity.HabitEntity
import com.example.data.local.entity.UserMemoryEntity
import com.example.data.local.entity.WeeklyReviewEntity
import com.example.data.preferences.AssistantPersonality
import com.example.domain.assistant.MemorySearchHit
import com.example.domain.assistant.OfflineAiSetupStatus
import com.example.domain.assistant.ReviewEnergyLevel
import com.example.domain.assistant.ReviewObstacle
import com.example.ui.theme.DangerRed
import com.example.ui.theme.DarkDivider
import com.example.ui.theme.DarkSurface
import com.example.ui.theme.SuccessGreen
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.WarningOrange
import com.example.utilities.PersianTextUtils
import kotlinx.coroutines.delay
import java.util.Calendar

private data class StarterPromptItem(
    val text: String,
    val icon: ImageVector
)

private val starterSuggestions = listOf(
    StarterPromptItem("می‌خوام تا سه ماه دیگه ۱۰ میلیون تومان پس‌انداز کنم. این رو به عنوان هدف ذخیره کن.", Icons.Outlined.Flag),
    StarterPromptItem("هدفهام رو نشون بده.", Icons.Outlined.CheckBox),
    StarterPromptItem("برای امروز یه برنامه سبک بچین", Icons.Outlined.WbSunny),
    StarterPromptItem("آمار عملکردم چطوره؟", Icons.AutoMirrored.Outlined.TrendingUp),
    StarterPromptItem("یه گزارش از عملکرد این هفته‌ام بده", Icons.Outlined.CalendarMonth)
)

// TAK1 Dark Navy / Black + Blue & Gold Design System
private val Tak1Bg = Color(0xFF070B14)
private val Tak1HeaderBg = Color(0xFF0C1222)
private val Tak1SuggestionBg = Color(0xFF10192D)
private val Tak1SuggestionBorder = Color(0xFF22335A)
private val Tak1UserBubbleBg = Color(0xFF15223C)
private val Tak1UserBubbleBorder = Color(0xFF283E6B)
private val Tak1ComposerBg = Color(0xFF0F172A)
private val Tak1ComposerBorder = Color(0xFF273961)
private val Tak1Blue = Color(0xFF3B82F6)
private val Tak1LightBlue = Color(0xFF60A5FA)
private val Tak1Gold = Color(0xFFF5B942)
private val Tak1GoldDeep = Color(0xFFD97706)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantScreen(
    messages: List<AssistantMessageEntity>,
    isThinking: Boolean,
    onSendMessage: (String) -> Unit,
    onClearHistory: () -> Unit,
    onBack: () -> Unit,
    userName: String = "",
    goals: List<GoalEntity> = emptyList(),
    todayTasks: List<ActivityTaskEntity> = emptyList(),
    habits: List<HabitEntity> = emptyList(),
    sessions: List<ConversationSessionEntity> = emptyList(),
    activeSessionId: Long = 1L,
    hasMoreMessages: Boolean = false,
    isFetchingHistory: Boolean = false,
    isServiceAvailable: Boolean = true,
    availabilityMessage: String? = null,
    errorMessage: String? = null,
    canRetry: Boolean = false,
    userMemories: List<UserMemoryEntity> = emptyList(),
    selectedPersonality: AssistantPersonality = AssistantPersonality.MOTIVATIONAL,
    todayMorningReview: DailyReviewEntity? = null,
    todayEveningReview: DailyReviewEntity? = null,
    latestWeeklyReview: WeeklyReviewEntity? = null,
    memorySearchResults: List<MemorySearchHit> = emptyList(),
    onLoadOlderMessages: () -> Unit = {},
    onRetryLastMessage: () -> Unit = {},
    onRefreshAvailability: () -> Unit = {},
    onConfirmAction: (Long, Boolean) -> Unit = { _, _ -> },
    onSelectSession: (Long) -> Unit = {},
    onRenameSession: (Long, String) -> Unit = { _, _ -> },
    onDeleteSession: (Long) -> Unit = {},
    onSelectPersonality: (String) -> Unit = {},
    onSearchMemories: (String) -> Unit = {},
    onSaveMemory: (String, String) -> Unit = { _, _ -> },
    onUpdateMemory: (UserMemoryEntity) -> Unit = {},
    onDeleteMemory: (Long) -> Unit = {},
    onSubmitMorningReview: (Int, ReviewEnergyLevel, ReviewObstacle?, String) -> Unit = { _, _, _, _ -> },
    onSubmitEveningReview: (ReviewEnergyLevel, ReviewObstacle, String) -> Unit = { _, _, _ -> },
    onGenerateWeeklyReview: () -> Unit = {},
    streamingText: String? = null,
    onCancelGeneration: (() -> Unit)? = null,
    onOpenOfflineAiSetup: (() -> Unit)? = null,
    isSheetMode: Boolean = false,
    isExpanded: Boolean = true,
    onToggleExpand: (() -> Unit)? = null,
    onOpenGoalDetail: (Long) -> Unit = {},
    onNavigateToModule: (String) -> Unit = {},
    modelSetupStatus: OfflineAiSetupStatus = OfflineAiSetupStatus.NOT_DOWNLOADED,
    modelDownloadProgress: Int = 0,
    modelDownloadedBytes: Long = 0L,
    modelTotalBytes: Long = 0L,
    activeBackendLabel: String = ""
) {
    val context = LocalContext.current
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current

    var inputText by remember { mutableStateOf("") }
    var copiedMessageId by remember { mutableStateOf<Long?>(null) }
    var showAttachPicker by remember { mutableStateOf(false) }
    var showSessionsSheet by remember { mutableStateOf(false) }
    val messageFeedback = remember { mutableStateMapOf<Long, Int>() }
    val listState = rememberLazyListState()

    val speechLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val spoken = matches?.firstOrNull()?.trim().orEmpty()
            if (spoken.isNotBlank()) {
                inputText = if (inputText.isBlank()) spoken else "$inputText $spoken"
            }
        }
    }

    LaunchedEffect(copiedMessageId) {
        if (copiedMessageId != null) {
            delay(1800L)
            copiedMessageId = null
        }
    }

    LaunchedEffect(messages.lastOrNull()?.id, isThinking, streamingText) {
        val totalCount = messages.size + (if (hasMoreMessages) 1 else 0) + (if (isThinking) 1 else 0)
        if (totalCount > 0) {
            listState.animateScrollToItem(totalCount - 1)
        }
    }

    if (isSheetMode) {
        BackHandler(onBack = onBack)
    }

    val cleanDisplayName = remember(userName) {
        userName.trim().takeIf {
            it.isNotBlank() && it != "کاربر همراه تک1" && it != "کاربر گرامی"
        }
    }

    val topShape = if (isSheetMode && !isExpanded) {
        RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    } else {
        RoundedCornerShape(0.dp)
    }

    val sendGradient = remember {
        Brush.linearGradient(colors = listOf(Tak1Blue, Tak1Gold))
    }

    Surface(
        shape = topShape,
        color = Tak1Bg,
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Tak1Bg)
                .navigationBarsPadding()
                .imePadding()
        ) {
            AssistantHeaderBar(
                isExpanded = !isSheetMode || isExpanded,
                showNewChatButton = messages.isNotEmpty(),
                isThinking = isThinking,
                isServiceAvailable = isServiceAvailable,
                modelSetupStatus = modelSetupStatus,
                modelDownloadProgress = modelDownloadProgress,
                activeBackendLabel = activeBackendLabel,
                onNewChat = onClearHistory,
                onOpenSessions = { showSessionsSheet = true },
                onToggleExpand = onToggleExpand,
                onBack = onBack
            )

            // Honest AI service unavailable / setup progress banner
            AnimatedVisibility(visible = !isServiceAvailable) {
                val isDownloadingOrPreparing = modelSetupStatus == OfflineAiSetupStatus.DOWNLOADING ||
                    modelSetupStatus == OfflineAiSetupStatus.CONNECTING ||
                    modelSetupStatus == OfflineAiSetupStatus.VERIFYING ||
                    modelSetupStatus == OfflineAiSetupStatus.PREPARING
                val bannerAccent = when {
                    modelSetupStatus == OfflineAiSetupStatus.FAILED -> DangerRed
                    isDownloadingOrPreparing -> Tak1Gold
                    else -> WarningOrange
                }
                Surface(
                    color = bannerAccent.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, bannerAccent.copy(alpha = 0.45f)),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .testTag("assistant_unavailable_banner")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.CloudOff,
                                contentDescription = null,
                                tint = bannerAccent,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = when {
                                    modelSetupStatus == OfflineAiSetupStatus.DOWNLOADING ->
                                        "در حال دانلود مدل Gemma 4 E2B-it ($modelDownloadProgress٪)..."
                                    modelSetupStatus == OfflineAiSetupStatus.CONNECTING ->
                                        "در حال اتصال به مخزن رسمی مدل..."
                                    modelSetupStatus == OfflineAiSetupStatus.VERIFYING ->
                                        "در حال بررسی صحت فایل مدل..."
                                    modelSetupStatus == OfflineAiSetupStatus.PREPARING ->
                                        "در حال بارگذاری مدل در حافظه دستگاه..."
                                    else -> availabilityMessage
                                        ?: "مدل هوش مصنوعی آفلاین در حال حاضر آماده نیست؛ تاریخچه گفتگو محفوظ می‌ماند."
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = TextPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            if (onOpenOfflineAiSetup != null) {
                                TextButton(
                                    onClick = onOpenOfflineAiSetup,
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("assistant_open_offline_setup_button")
                                ) {
                                    Text(
                                        text = if (isDownloadingOrPreparing) "وضعیت دانلود" else "راه‌اندازی مدل",
                                        color = Tak1Gold,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                            TextButton(
                                onClick = onRefreshAvailability,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("assistant_refresh_availability_button")
                            ) {
                                Text("تلاش مجدد", color = bannerAccent)
                            }
                        }

                        if (isDownloadingOrPreparing) {
                            if (modelTotalBytes > 0L || modelDownloadProgress > 0) {
                                LinearProgressIndicator(
                                    progress = { (modelDownloadProgress / 100f).coerceIn(0f, 1f) },
                                    color = Tak1Gold,
                                    trackColor = Tak1SuggestionBg,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(5.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .testTag("assistant_model_download_progress")
                                )
                            } else {
                                LinearProgressIndicator(
                                    color = Tak1Gold,
                                    trackColor = Tak1SuggestionBg,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(5.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .testTag("assistant_model_download_progress")
                                )
                            }
                        }
                    }
                }
            }

            // Error banner with Retry button
            AnimatedVisibility(visible = errorMessage != null && isServiceAvailable) {
                Surface(
                    color = DangerRed.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, DangerRed.copy(alpha = 0.45f)),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .testTag("assistant_error_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = errorMessage.orEmpty(),
                            style = MaterialTheme.typography.labelSmall,
                            color = TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        if (canRetry) {
                            TextButton(
                                onClick = onRetryLastMessage,
                                modifier = Modifier.testTag("assistant_retry_button")
                            ) {
                                Icon(Icons.Filled.Refresh, contentDescription = null, tint = DangerRed, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("تلاش مجدد", color = DangerRed)
                            }
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                if (messages.isEmpty() && !isThinking) {
                    WelcomeStarterContent(
                        displayName = cleanDisplayName,
                        enabled = isServiceAvailable && !isThinking,
                        onSelectPrompt = { prompt ->
                            onSendMessage(prompt)
                        }
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp)
                    ) {
                        if (isFetchingHistory) {
                            item(key = "fetching_older_history") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 6.dp)
                                        .testTag("assistant_fetching_indicator"),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    CircularProgressIndicator(
                                        strokeWidth = 2.dp,
                                        color = Tak1Gold,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "در حال دریافت پیام‌های قبلی...",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = TextSecondary
                                    )
                                }
                            }
                        } else if (hasMoreMessages) {
                            item(key = "load_older_messages") {
                                Box(
                                    modifier = Modifier.fillMaxWidth(),
                                    contentAlignment = Alignment.Center
                                ) {
                                    OutlinedButton(
                                        onClick = onLoadOlderMessages,
                                        shape = RoundedCornerShape(20.dp),
                                        border = BorderStroke(1.dp, Tak1SuggestionBorder),
                                        modifier = Modifier.testTag("load_older_messages_button")
                                    ) {
                                        Text(
                                            text = "بارگذاری پیام‌های قبلی",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = Tak1LightBlue
                                        )
                                    }
                                }
                            }
                        }

                        items(messages, key = { it.id }) { msg ->
                            if (msg.isFromUser) {
                                UserPromptCard(
                                    text = msg.text,
                                    timestamp = msg.timestamp
                                )
                            } else {
                                AssistantReplyBlock(
                                    message = msg,
                                    goals = goals,
                                    feedbackState = messageFeedback[msg.id] ?: 0,
                                    isCopied = copiedMessageId == msg.id,
                                    onConfirm = { onConfirmAction(msg.id, true) },
                                    onCancel = { onConfirmAction(msg.id, false) },
                                    onRetry = onRetryLastMessage,
                                    onThumbUp = {
                                        messageFeedback[msg.id] = if (messageFeedback[msg.id] == 1) 0 else 1
                                    },
                                    onThumbDown = {
                                        messageFeedback[msg.id] = if (messageFeedback[msg.id] == -1) 0 else -1
                                    },
                                    onCopy = {
                                        clipboardManager.setText(AnnotatedString(msg.text))
                                        copiedMessageId = msg.id
                                        Toast.makeText(context, "متن پاسخ کپی شد", Toast.LENGTH_SHORT).show()
                                    },
                                    onOpenGoalDetail = onOpenGoalDetail,
                                    onNavigateToModule = onNavigateToModule
                                )
                            }
                        }

                        if (isThinking) {
                            item(key = "assistant_thinking") {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        GlowingSparkleOrb(size = 34.dp, showGlow = false)
                                        Spacer(modifier = Modifier.width(12.dp))
                                        CircularProgressIndicator(
                                            strokeWidth = 2.dp,
                                            color = Tak1Gold,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Text(
                                            text = if (streamingText.isNullOrBlank()) {
                                                "در حال پردازش آفلاین روی دستگاه..."
                                            } else {
                                                "در حال نوشتن پاسخ..."
                                            },
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = TextSecondary,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (onCancelGeneration != null) {
                                            TextButton(
                                                onClick = onCancelGeneration,
                                                modifier = Modifier.testTag("assistant_cancel_generation_button")
                                            ) {
                                                Text("توقف", color = DangerRed)
                                            }
                                        }
                                    }
                                    if (!streamingText.isNullOrBlank()) {
                                        Surface(
                                            shape = RoundedCornerShape(14.dp),
                                            color = Tak1SuggestionBg,
                                            border = BorderStroke(1.dp, Tak1SuggestionBorder),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("assistant_streaming_bubble")
                                        ) {
                                            Text(
                                                text = streamingText,
                                                style = MaterialTheme.typography.bodyMedium.copy(
                                                    textDirection = detectTextDirection(streamingText)
                                                ),
                                                color = TextPrimary,
                                                modifier = Modifier.padding(14.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            AssistantPillComposer(
                inputText = inputText,
                isThinking = isThinking,
                isServiceAvailable = isServiceAvailable,
                buttonGradient = sendGradient,
                cursorColor = Tak1Gold,
                onTextChange = { inputText = it },
                onSend = {
                    val trimmed = inputText.trim()
                    if (trimmed.isNotBlank() && !isThinking && isServiceAvailable) {
                        inputText = ""
                        onSendMessage(trimmed)
                    }
                },
                onAttach = { showAttachPicker = true },
                onVoiceInput = {
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(
                            RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                            RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                        )
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fa-IR")
                        putExtra(RecognizerIntent.EXTRA_PROMPT, "درباره برنامه‌ات صحبت کن...")
                    }
                    try {
                        speechLauncher.launch(intent)
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(
                            context,
                            "سرویس تایپ صوتی روی این دستگاه فعال نیست",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            )
        }
    }

    if (showAttachPicker) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showAttachPicker = false },
            sheetState = sheetState,
            containerColor = DarkSurface,
            contentColor = TextPrimary
        ) {
            PlannerAttachmentSheetContent(
                goals = goals.filter { it.status == "ACTIVE" },
                todayTasks = todayTasks,
                habits = habits.filter { it.status == "ACTIVE" },
                accentColor = Tak1Gold,
                onSelectReference = { prefix ->
                    inputText = if (inputText.isBlank()) prefix else "$inputText $prefix"
                    showAttachPicker = false
                }
            )
        }
    }

    if (showSessionsSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showSessionsSheet = false },
            sheetState = sheetState,
            containerColor = DarkSurface,
            contentColor = TextPrimary
        ) {
            ConversationSessionsSheetContent(
                sessions = sessions,
                activeSessionId = activeSessionId,
                accentColor = Tak1Blue,
                onStartNewSession = {
                    showSessionsSheet = false
                    onClearHistory()
                },
                onSelectSession = { sId ->
                    showSessionsSheet = false
                    onSelectSession(sId)
                },
                onRenameSession = onRenameSession,
                onDeleteSession = onDeleteSession
            )
        }
    }
}

@Composable
private fun AssistantHeaderBar(
    isExpanded: Boolean,
    showNewChatButton: Boolean,
    isThinking: Boolean,
    isServiceAvailable: Boolean,
    modelSetupStatus: OfflineAiSetupStatus,
    modelDownloadProgress: Int,
    activeBackendLabel: String,
    onNewChat: () -> Unit,
    onOpenSessions: () -> Unit,
    onToggleExpand: (() -> Unit)?,
    onBack: () -> Unit
) {
    Surface(
        color = Tak1HeaderBg,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (isExpanded) Modifier.statusBarsPadding() else Modifier)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isExpanded) {
                Column {
                    Text(
                        text = "همراه تک۱",
                        style = MaterialTheme.typography.titleMedium,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary
                    )
                    val (statusText, statusColor) = when {
                        !isServiceAvailable -> when (modelSetupStatus) {
                            OfflineAiSetupStatus.DOWNLOADING,
                            OfflineAiSetupStatus.CONNECTING -> "دانلود مدل ${modelDownloadProgress}٪" to Tak1Gold
                            OfflineAiSetupStatus.VERIFYING,
                            OfflineAiSetupStatus.PREPARING -> "در حال آماده‌سازی مدل..." to Tak1Gold
                            OfflineAiSetupStatus.FAILED -> "خطای مدل آفلاین" to DangerRed
                            else -> "مدل غیرفعال" to WarningOrange
                        }
                        isThinking -> "در حال پردازش آفلاین..." to Tak1Gold
                        activeBackendLabel.isNotBlank() -> "آماده • Gemma 4 E2B ($activeBackendLabel)" to SuccessGreen
                        else -> "آماده • آفلاین (Gemma 4 E2B)" to SuccessGreen
                    }
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 10.sp,
                        color = statusColor,
                        modifier = Modifier.testTag("assistant_status_label")
                    )
                }
            }

            AnimatedVisibility(
                visible = showNewChatButton,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isExpanded) {
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    IconButton(
                        onClick = onNewChat,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("assistant_new_chat_button")
                    ) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(Tak1UserBubbleBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = "گفتگوی جدید",
                                tint = Tak1Gold,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            IconButton(
                onClick = onOpenSessions,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("assistant_sessions_button")
            ) {
                Icon(
                    imageVector = Icons.Outlined.History,
                    contentDescription = "تاریخچه گفتگوها",
                    tint = TextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }

            if (onToggleExpand != null) {
                IconButton(
                    onClick = onToggleExpand,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = if (isExpanded) Icons.Filled.CloseFullscreen else Icons.Filled.OpenInFull,
                        contentDescription = if (isExpanded) "کوچک کردن صفحه" else "تمام صفحه",
                        tint = TextSecondary,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }

            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("subscreen_back_button")
            ) {
                Icon(
                    imageVector = if (isExpanded) Icons.AutoMirrored.Filled.ArrowBack else Icons.Filled.Close,
                    contentDescription = "بازگشت",
                    tint = if (isExpanded) Tak1Gold else TextSecondary
                )
            }
        }
    }
}

@Composable
private fun WelcomeStarterContent(
    displayName: String?,
    enabled: Boolean,
    onSelectPrompt: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        GlowingSparkleOrb(size = 84.dp, showGlow = true)

        Spacer(modifier = Modifier.height(22.dp))

        val greetingHeadline = if (displayName != null) {
            "سلام $displayName! همراه تک۱ آماده کمک به توست"
        } else {
            "سلام! همراه تک۱ آماده برنامه‌ریزی و مدیریت اهداف توست"
        }

        Text(
            text = greetingHeadline,
            style = MaterialTheme.typography.titleMedium,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = TextPrimary,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = "از ثبت هدف مالی و زمان‌بندی روزانه تا مدیریت روتین‌ها و آمار واقعی:",
            style = MaterialTheme.typography.bodySmall,
            fontSize = 13.sp,
            color = TextSecondary,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(20.dp))

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            starterSuggestions.forEachIndexed { index, item ->
                Surface(
                    onClick = { if (enabled) onSelectPrompt(item.text) },
                    shape = RoundedCornerShape(18.dp),
                    color = Tak1SuggestionBg,
                    border = BorderStroke(1.dp, Tak1SuggestionBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("assistant_suggestion_$index")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = item.icon,
                            contentDescription = null,
                            tint = if (index == 0) Tak1Gold else Tak1LightBlue,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = item.text,
                            style = MaterialTheme.typography.bodyMedium,
                            fontSize = 14.sp,
                            color = if (enabled) TextPrimary else TextMuted,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Icon(
                            imageVector = Icons.Filled.NorthWest,
                            contentDescription = null,
                            tint = Tak1Gold.copy(alpha = 0.8f),
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UserPromptCard(text: String, timestamp: Long) {
    val timeLabel = remember(timestamp) { formatTimestampLabel(timestamp) }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = Tak1UserBubbleBg,
            border = BorderStroke(1.dp, Tak1UserBubbleBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        textDirection = detectTextDirection(text)
                    ),
                    fontSize = 15.sp,
                    lineHeight = 24.sp,
                    color = TextPrimary,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = timeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 10.sp,
                    color = Tak1LightBlue.copy(alpha = 0.75f),
                    modifier = Modifier
                        .align(Alignment.End)
                        .testTag("message_timestamp")
                )
            }
        }
    }
}

@Composable
private fun AssistantReplyBlock(
    message: AssistantMessageEntity,
    goals: List<GoalEntity>,
    feedbackState: Int,
    isCopied: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onThumbUp: () -> Unit,
    onThumbDown: () -> Unit,
    onCopy: () -> Unit,
    onOpenGoalDetail: (Long) -> Unit,
    onNavigateToModule: (String) -> Unit
) {
    val formattedText = remember(message.text) {
        parseBoldMarkdown(message.text)
    }
    val timeLabel = remember(message.timestamp) {
        formatTimestampLabel(message.timestamp)
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        GlowingSparkleOrb(size = 34.dp, showGlow = false)
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "همراه تک۱",
                    style = MaterialTheme.typography.labelMedium,
                    color = Tak1Gold,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = timeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 10.sp,
                    color = TextMuted
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = formattedText,
                style = MaterialTheme.typography.bodyLarge.copy(
                    textDirection = detectTextDirection(message.text)
                ),
                fontSize = 15.sp,
                lineHeight = 26.sp,
                color = if (message.isError) DangerRed else TextPrimary
            )

            if (message.actionTag != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = SuccessGreen,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "در برنامه ثبت شد",
                        style = MaterialTheme.typography.labelSmall,
                        color = SuccessGreen,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            if (!message.isError &&
                message.pendingActionStatus != "PENDING" &&
                (message.actionModule != null || message.actionDataJson != null || message.actionEntityId != null)
            ) {
                Spacer(modifier = Modifier.height(10.dp))
                AssistantSmartCard(
                    message = message,
                    goals = goals,
                    onOpenGoalDetail = onOpenGoalDetail,
                    onNavigateToModule = onNavigateToModule
                )
            }

            if (message.pendingActionStatus == "PENDING") {
                Spacer(modifier = Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = onConfirm,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Tak1Gold,
                            contentColor = Color(0xFF0B101B)
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.testTag("assistant_confirm_button")
                    ) {
                        Text("تأیید و اجرا", fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = onCancel,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, DarkDivider),
                        modifier = Modifier.testTag("assistant_cancel_button")
                    ) {
                        Text("لغو", color = TextSecondary)
                    }
                }
            } else if (message.pendingActionStatus == "CONFIRMED") {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "✓ توسط شما تأیید شد",
                    style = MaterialTheme.typography.labelSmall,
                    color = SuccessGreen
                )
            } else if (message.pendingActionStatus == "CANCELLED") {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "عملیات لغو شد",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted
                )
            }

            if (message.isError) {
                Spacer(modifier = Modifier.height(6.dp))
                TextButton(onClick = onRetry) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, tint = Tak1Gold, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("تلاش مجدد", color = Tak1Gold)
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onThumbUp, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = if (feedbackState == 1) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp,
                        contentDescription = "پاسخ مفید بود",
                        tint = if (feedbackState == 1) Tak1Gold else TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(onClick = onThumbDown, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = if (feedbackState == -1) Icons.Filled.ThumbDown else Icons.Outlined.ThumbDown,
                        contentDescription = "پاسخ مفید نبود",
                        tint = if (feedbackState == -1) DangerRed else TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(onClick = onCopy, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = if (isCopied) Icons.Filled.Check else Icons.Outlined.ContentCopy,
                        contentDescription = "کپی کردن متن پاسخ",
                        tint = if (isCopied) SuccessGreen else TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun AssistantPillComposer(
    inputText: String,
    isThinking: Boolean,
    isServiceAvailable: Boolean,
    buttonGradient: Brush,
    cursorColor: Color,
    onTextChange: (String) -> Unit,
    onSend: () -> Unit,
    onAttach: () -> Unit,
    onVoiceInput: () -> Unit
) {
    val hasText = inputText.isNotBlank()
    val canInteract = !isThinking && isServiceAvailable

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Tak1Bg)
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = Tak1ComposerBg,
            border = BorderStroke(1.dp, Tak1ComposerBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(
                            if (!canInteract) Brush.linearGradient(
                                listOf(Color(0xFF28324B), Color(0xFF28324B))
                            ) else buttonGradient
                        )
                        .clickable(enabled = canInteract) {
                            if (hasText) onSend() else onVoiceInput()
                        }
                        .testTag("assistant_send_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (hasText) Icons.AutoMirrored.Filled.Send else Icons.Filled.Mic,
                        contentDescription = if (hasText) "ارسال پیام" else "ورودی صوتی",
                        tint = if (canInteract) Color.White else Color.White.copy(alpha = 0.45f),
                        modifier = Modifier.size(21.dp)
                    )
                }

                IconButton(
                    onClick = onAttach,
                    enabled = canInteract,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("assistant_attach_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.AttachFile,
                        contentDescription = "پیوست موردی از برنامه",
                        tint = if (canInteract) Tak1LightBlue else TextMuted,
                        modifier = Modifier
                            .size(21.dp)
                            .rotate(45f)
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 8.dp, horizontal = 8.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (inputText.isEmpty()) {
                        Text(
                            text = if (isServiceAvailable) {
                                "درباره هدف، برنامه یا کارهایت بنویس..."
                            } else {
                                "موتور هوش مصنوعی در دسترس نیست"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextMuted
                        )
                    }
                    BasicTextField(
                        value = inputText,
                        onValueChange = onTextChange,
                        enabled = canInteract,
                        maxLines = 4,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = TextPrimary,
                            textDirection = detectTextDirection(inputText)
                        ),
                        cursorBrush = SolidColor(cursorColor),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            onSend = {
                                if (hasText && canInteract) onSend()
                            }
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("assistant_input_field")
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = "اجرای عملیات روی داده‌های واقعی برنامه با تأیید مستقیم پایگاه‌داده",
            style = MaterialTheme.typography.labelSmall,
            fontSize = 11.sp,
            color = TextMuted,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 2.dp)
        )
    }
}

@Composable
private fun GlowingSparkleOrb(size: Dp, showGlow: Boolean) {
    Box(
        modifier = Modifier
            .size(size)
            .then(
                if (showGlow) {
                    Modifier.drawBehind {
                        val center = Offset(this.size.width / 2f, this.size.height / 2f)
                        val haloRadius = this.size.minDimension * 0.95f
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    Color(0x663B82F6),
                                    Color(0x38F5B942),
                                    Color.Transparent
                                ),
                                center = center,
                                radius = haloRadius
                            ),
                            center = center,
                            radius = haloRadius
                        )
                    }
                } else {
                    Modifier
                }
            )
            .clip(CircleShape)
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        Tak1Blue,
                        Color(0xFF1D4ED8),
                        Tak1GoldDeep,
                        Tak1Gold
                    )
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(size * 0.56f)) {
            val w = this.size.width
            val h = this.size.height
            val strokeWidth = (w * 0.09f).coerceAtLeast(1.8f)

            val cx = w * 0.44f
            val cy = h * 0.54f
            val rx = w * 0.40f
            val ry = h * 0.40f
            val curve = 0.14f

            val starPath = Path().apply {
                moveTo(cx, cy - ry)
                quadraticTo(cx + rx * curve, cy - ry * curve, cx + rx, cy)
                quadraticTo(cx + rx * curve, cy + ry * curve, cx, cy + ry)
                quadraticTo(cx - rx * curve, cy + ry * curve, cx - rx, cy)
                quadraticTo(cx - rx * curve, cy - ry * curve, cx, cy - ry)
                close()
            }
            drawPath(
                path = starPath,
                color = Color.White,
                style = Stroke(
                    width = strokeWidth,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )

            val px = w * 0.80f
            val py = h * 0.22f
            val pr = w * 0.11f
            drawLine(
                color = Color.White,
                start = Offset(px, py - pr),
                end = Offset(px, py + pr),
                strokeWidth = strokeWidth * 0.85f,
                cap = StrokeCap.Round
            )
            drawLine(
                color = Color.White,
                start = Offset(px - pr, py),
                end = Offset(px + pr, py),
                strokeWidth = strokeWidth * 0.85f,
                cap = StrokeCap.Round
            )

            drawCircle(
                color = Color.White,
                radius = w * 0.068f,
                center = Offset(w * 0.18f, h * 0.84f),
                style = Stroke(width = strokeWidth * 0.8f)
            )
        }
    }
}

private fun formatTimestampLabel(timestampMillis: Long): String {
    val cal = Calendar.getInstance().apply { timeInMillis = timestampMillis }
    return PersianTextUtils.formatTime(
        hour = cal.get(Calendar.HOUR_OF_DAY),
        minute = cal.get(Calendar.MINUTE),
        usePersianDigits = true
    )
}

private fun parseBoldMarkdown(raw: String): AnnotatedString {
    return buildAnnotatedString {
        var idx = 0
        while (idx < raw.length) {
            val start = raw.indexOf("**", idx)
            if (start == -1) {
                append(raw.substring(idx))
                break
            }
            val end = raw.indexOf("**", start + 2)
            if (end == -1) {
                append(raw.substring(idx))
                break
            }
            if (start > idx) {
                append(raw.substring(idx, start))
            }
            withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = Color.White)) {
                append(raw.substring(start + 2, end))
            }
            idx = end + 2
        }
    }
}

private fun detectTextDirection(text: String): TextDirection {
    val hasRtl = text.any { ch ->
        ch in '\u0600'..'\u06FF' ||
            ch in '\u0750'..'\u077F' ||
            ch in '\u08A0'..'\u08FF' ||
            ch in '\uFB50'..'\uFDFF' ||
            ch in '\uFE70'..'\uFEFF'
    }
    val hasLtr = text.any { it in 'A'..'Z' || it in 'a'..'z' }
    return when {
        hasRtl -> TextDirection.Rtl
        hasLtr -> TextDirection.Ltr
        else -> TextDirection.Rtl
    }
}
