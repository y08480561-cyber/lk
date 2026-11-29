package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.preferences.UserPreferences
import com.example.data.repository.PlannerRepository
import com.example.data.repository.RoomConversationHistoryRepository
import com.example.domain.assistant.AIAvailabilityManager
import com.example.domain.assistant.AIEngine
import com.example.domain.assistant.AIProvider
import com.example.domain.assistant.AiAvailabilityStatus
import com.example.domain.assistant.AiGatewayClient
import com.example.domain.assistant.AiInferenceResult
import com.example.domain.assistant.AiProviderFactory
import com.example.domain.assistant.AiProviderPreset
import com.example.domain.assistant.AssistantErrorCode
import com.example.domain.assistant.AssistantSystemStatus
import com.example.domain.assistant.BackendProxyAiProvider
import com.example.domain.assistant.ContextManager
import com.example.domain.assistant.ConversationEngine
import com.example.domain.assistant.ConversationManager
import com.example.domain.assistant.ConversationMemory
import com.example.domain.assistant.DailyReviewEngine
import com.example.domain.assistant.ErrorHandler
import com.example.domain.assistant.FailoverAiProviderRouter
import com.example.domain.assistant.GoalManagementEngine
import com.example.domain.assistant.HabitEngine
import com.example.domain.assistant.IntentDetectionEngine
import com.example.domain.assistant.MemoryManager
import com.example.domain.assistant.MessageManager
import com.example.domain.assistant.OpenAiCompatibleAiProvider
import com.example.domain.assistant.PlanningEngine
import com.example.domain.assistant.PromptManager
import com.example.domain.assistant.RecommendationEngine
import com.example.domain.assistant.ResponseGenerator
import com.example.domain.assistant.SecretRedactor
import com.example.domain.assistant.TaskManagementEngine
import com.example.domain.assistant.UnconfiguredAiProvider
import com.example.domain.assistant.WeeklyReviewEngine
import com.example.utilities.ServiceAvailabilityProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Tak1AiBrainVerificationTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repository: PlannerRepository
    private lateinit var historyRepository: RoomConversationHistoryRepository

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = PlannerRepository(db)
        historyRepository = RoomConversationHistoryRepository(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun buildFullPipeline(
        aiProvider: AIProvider,
        onlineState: MutableStateFlow<Boolean> = MutableStateFlow(true),
        repo: PlannerRepository = repository,
        histRepo: RoomConversationHistoryRepository = historyRepository
    ): Triple<ConversationManager, ConversationEngine, AIAvailabilityManager> {
        val availabilityProvider = object : ServiceAvailabilityProvider {
            override val isAvailable: StateFlow<Boolean> = onlineState
            override fun refresh(): Boolean = onlineState.value
        }
        val errorHandler = ErrorHandler()
        val promptManager = PromptManager()
        val availabilityManager = AIAvailabilityManager(availabilityProvider, aiProvider)
        val aiEngine = AIEngine(aiProvider, availabilityManager, errorHandler)
        val conversationMemory = ConversationMemory(histRepo)
        val messageManager = MessageManager(histRepo, conversationMemory)
        val memoryManager = MemoryManager(repo)
        val contextManager = ContextManager(repo, memoryManager, conversationMemory)
        val intentEngine = IntentDetectionEngine(aiProvider)
        val planningEngine = PlanningEngine(repo)
        val taskEngine = TaskManagementEngine(repo, null)
        val habitEngine = HabitEngine(repo)
        val goalEngine = GoalManagementEngine(repo)
        val dailyReviewEngine = DailyReviewEngine(repo)
        val weeklyReviewEngine = WeeklyReviewEngine(repo)
        val recommendationEngine = RecommendationEngine(repo)
        val responseGenerator = ResponseGenerator(aiProvider, promptManager, errorHandler, aiEngine)

        val engine = ConversationEngine(
            memoryManager = memoryManager,
            contextManager = contextManager,
            intentEngine = intentEngine,
            planningEngine = planningEngine,
            taskEngine = taskEngine,
            habitEngine = habitEngine,
            goalEngine = goalEngine,
            dailyReviewEngine = dailyReviewEngine,
            weeklyReviewEngine = weeklyReviewEngine,
            recommendationEngine = recommendationEngine,
            responseGenerator = responseGenerator,
            availabilityProvider = availabilityProvider
        )

        val manager = ConversationManager(
            historyRepository = histRepo,
            messageManager = messageManager,
            conversationMemory = conversationMemory,
            contextManager = contextManager,
            conversationEngine = engine,
            availabilityManager = availabilityManager,
            errorHandler = errorHandler
        )
        return Triple(manager, engine, availabilityManager)
    }

    // 1. Real non-Gemini provider protocol (OpenAI-compatible /v1/chat/completions) & Proxy Groq format
    @Test
    fun scenario1_nonGeminiProvider_openAiCompatibleAndBackendProxy() = runTest {
        var capturedPath: String? = null
        var capturedPayload: JSONObject? = null
        val mockOpenAiHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedPath = req.url.encodedPath
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                capturedPayload = JSONObject(buf.readUtf8())
                val replyJson = """{"id":"chatcmpl-1","choices":[{"message":{"role":"assistant","content":"پاسخ از مدل غیرجمینای Qwen2.5"}}]}"""
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(replyJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val ollamaProvider = OpenAiCompatibleAiProvider(
            modelName = "qwen2.5:7b",
            baseEndpointProvider = { "http://localhost:11434" },
            gatewayClient = AiGatewayClient(mockOpenAiHttp)
        )
        assertTrue(ollamaProvider.isConfigured)
        assertEquals("http://localhost:11434/v1/chat/completions", ollamaProvider.endpointUrl)

        val (manager, _, _) = buildFullPipeline(ollamaProvider)
        val convId = manager.ensureDefaultConversation()
        val reply = manager.sendMessage(convId, "پایتخت ژاپن چیست؟")

        assertFalse(reply.isError)
        assertEquals("پاسخ از مدل غیرجمینای Qwen2.5", reply.text)
        assertEquals("/v1/chat/completions", capturedPath)
        assertEquals("qwen2.5:7b", capturedPayload?.getString("model"))
        assertFalse(ollamaProvider.providerName.contains("Gemini", ignoreCase = true))
    }

    // 2. Dynamic provider & model switching from settings
    @Test
    fun scenario2_providerAndModelSwitching_updatesRouterDynamically() = runTest {
        var currentPrefs = UserPreferences(
            aiProviderId = AiProviderPreset.TAK1_PROXY_GROQ.id,
            aiModelName = "llama-3.3-70b-versatile",
            backendProxyUrl = "https://proxy.example.test",
            openAiCompatBaseUrl = "http://localhost:11434"
        )
        var capturedRequests = mutableListOf<Pair<String, String>>()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                val json = JSONObject(buf.readUtf8())
                val model = json.optString("model", "")
                val isProxy = req.url.encodedPath.endsWith("/v1/ai/chat")
                capturedRequests.add(req.url.toString() to model)
                val body = if (isProxy) {
                    """{"provider":"${json.optString("provider")}","model":"$model","text":"پاسخ از $model"}"""
                } else {
                    """{"choices":[{"message":{"content":"پاسخ مستقیم از $model"}}]}"""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val router = AiProviderFactory.buildRouter(
            preferencesProvider = { currentPrefs },
            defaultBackendUrl = "",
            sessionTokenProvider = { "session-token-ram-only" },
            gatewayClient = AiGatewayClient(mockHttp)
        )

        val res1 = router.generateReplyDetailed("سلام")
        assertTrue(res1 is AiInferenceResult.Success)
        assertEquals("پاسخ از llama-3.3-70b-versatile", (res1 as AiInferenceResult.Success).text)
        assertEquals("https://proxy.example.test/v1/ai/chat", router.endpointUrl)

        // Switch provider & model via settings state
        currentPrefs = currentPrefs.copy(
            aiProviderId = AiProviderPreset.OLLAMA_OPENAI_COMPAT.id,
            aiModelName = "llama3.1:8b"
        )
        val res2 = router.generateReplyDetailed("سلام")
        assertTrue(res2 is AiInferenceResult.Success)
        assertEquals("پاسخ مستقیم از llama3.1:8b", (res2 as AiInferenceResult.Success).text)
        assertEquals("http://localhost:11434/v1/chat/completions", router.endpointUrl)
        assertEquals("llama3.1:8b", router.modelName)
    }

    // 3. All 5 intent detection fixes (e-commerce, تحلیل کن, خلاصه کن, میخواهم)
    @Test
    fun scenario3_intentDetection_fixesAllFiveDefects() = runTest {
        val intentEngine = IntentDetectionEngine(UnconfiguredAiProvider())

        // Defect 1: "برنامه اجرایی فروشگاه" must NOT trigger DAILY_PLAN
        val ecommerce1 = intentEngine.detect("من می‌خواهم یک فروشگاه اینترنتی بسازم.", null, false)
        assertEquals("GENERAL_CHAT", ecommerce1.intentType)
        assertFalse(ecommerce1.requiresTool)

        val ecommercePlan = intentEngine.detect(
            userMessage = "حالا برای همین فروشگاه یک برنامه اجرایی تهیه کن.",
            lastAssistantText = null,
            allowRemoteModel = false,
            activeTopic = "من می‌خواهم یک فروشگاه اینترنتی بسازم."
        )
        assertEquals("GENERAL_CHAT", ecommercePlan.intentType)
        assertFalse(ecommercePlan.requiresTool)
        assertNull(ecommercePlan.tool)

        // Defect 2: "تحلیل کن" in reasoning problem must NOT trigger QUERY_SUMMARY
        val reasoning = intentEngine.detect(
            "سه کار ۴ ساعته، ۳ ساعته و ۲ ساعته داریم و فقط ۶ ساعت وقت آزاد هست. تناقض را تحلیل کن و پاسخ مستدل بده.",
            null,
            false
        )
        assertEquals("GENERAL_CHAT", reasoning.intentType)
        assertFalse(reasoning.requiresTool)

        // Planner analysis STILL triggers QUERY_SUMMARY / HABIT_REPORT
        val habitReport = intentEngine.detect("تحلیل عادت‌های من را بده", null, false)
        assertEquals("HABIT_REPORT", habitReport.tool)
        val perfSummary = intentEngine.detect("خلاصه عملکرد و پیشنهاد بده", null, false)
        assertEquals("QUERY_SUMMARY", perfSummary.tool)

        // Defect 4: Text summarization must route to SUMMARIZATION (requiresTool=false), NOT QUERY_SUMMARY
        val summarizeText = intentEngine.detect(
            "این متن را در دو خط خلاصه کن: برنامه‌ریزی روزانه باعث کاهش استرس و افزایش تمرکز می‌شود.",
            null,
            false
        )
        assertEquals("SUMMARIZATION", summarizeText.intentType)
        assertFalse(summarizeText.requiresTool)
        assertNull(summarizeText.tool)

        // Defect 5: "میخواهم" / "می‌خواهم" supported in planner goal/memory statements
        val goalWithMiKham = intentEngine.detect("می‌خواهم هدف یادگیری کاتلین بسازم", null, false)
        assertEquals("CREATE_GOAL", goalWithMiKham.tool)
        val prefWithMiKhaham = intentEngine.detect("من می‌خواهم صبح‌ها ساعت ۶ بیدار بشم و ورزش کنم", null, false)
        assertEquals("SAVE_MEMORY", prefWithMiKhaham.tool)
    }

    // 4. Multi-turn topic preservation & short follow-ups & explicit topic shift
    @Test
    fun scenario4_topicPreservationAcrossFollowUpsAndTopicShift() = runTest {
        val capturedPrompts = mutableListOf<String>()
        val recordingProvider = object : AIProvider {
            override val providerName: String = "AuditProvider"
            override val isConfigured: Boolean = true
            override suspend fun detectStructuredIntent(prompt: String): String? = null
            override suspend fun generateReply(prompt: String): String {
                capturedPrompts.add(prompt)
                return "پاسخ درباره موضوع فعال"
            }
        }
        val (mgr, _, _) = buildFullPipeline(recordingProvider)
        val convId = mgr.createConversation("فروشگاه")

        val turns = listOf(
            "من می‌خواهم یک فروشگاه اینترنتی بسازم.",
            "چه امکاناتی نیاز دارم؟",
            "هزینه آن چقدر است؟",
            "حالا برای همین فروشگاه یک برنامه اجرایی تهیه کن."
        )
        turns.forEach { t ->
            val reply = mgr.sendMessage(convId, t)
            assertFalse(reply.isError)
            assertNull(reply.actionTag) // Never hijacked into DAILY_PLAN!
            val snap = mgr.conversationMemory.getSnapshot(convId)
            assertEquals("من می‌خواهم یک فروشگاه اینترنتی بسازم.", snap.activeTopic)
        }

        // Verify prompt for "هزینه آن چقدر است؟" and final turn explicitly carry activeTopic
        assertTrue(capturedPrompts[2].contains("موضوع فعال: من می‌خواهم یک فروشگاه اینترنتی بسازم."))
        assertTrue(capturedPrompts[3].contains("موضوع فعال: من می‌خواهم یک فروشگاه اینترنتی بسازم."))

        // Explicit topic shift updates activeTopic cleanly
        mgr.sendMessage(convId, "موضوع جدید: می‌خواهم یادگیری زبان انگلیسی را شروع کنم.")
        val shiftedSnap = mgr.conversationMemory.getSnapshot(convId)
        assertTrue(shiftedSnap.activeTopic.contains("یادگیری زبان انگلیسی"))
        assertNotEquals("من می‌خواهم یک فروشگاه اینترنتی بسازم.", shiftedSnap.activeTopic)
    }

    // 5. Persian idioms ("سنگ روی یخ میشم") do not trigger planning
    @Test
    fun scenario5_persianIdiom_neverTriggersPlanning() = runTest {
        val intentEngine = IntentDetectionEngine(UnconfiguredAiProvider())
        val idiom1 = intentEngine.detect("به نظرت اگر بدون برنامه جلو برم سنگ روی یخ می‌شم؟", null, false)
        val idiom2 = intentEngine.detect("سنگ روی یخ میشم اگر حواسم نباشه", null, false)

        assertEquals("GENERAL_CHAT", idiom1.intentType)
        assertFalse(idiom1.requiresTool)
        assertNull(idiom1.tool)

        assertEquals("GENERAL_CHAT", idiom2.intentType)
        assertFalse(idiom2.requiresTool)
        assertNull(idiom2.tool)
    }

    // 6. Security Audit: zero API keys in BuildConfig, DataStore, or ErrorHandler/Logs
    @Test
    fun scenario6_apiKeySecurityAudit_noKeysInApkOrPrefsOrLogs() {
        // Verify BuildConfig has NO GEMINI_API_KEY field and only non-secret TAK1_BACKEND_URL
        val buildConfigFields = BuildConfig::class.java.declaredFields.map { it.name }
        assertFalse(buildConfigFields.contains("GEMINI_API_KEY"))
        assertTrue(buildConfigFields.contains("TAK1_BACKEND_URL"))
        assertEquals("unconfigured", BuildConfig.TAK1_BACKEND_URL)

        // Verify UserPreferences contains no API key / secret fields
        val prefFieldNames = UserPreferences::class.java.declaredFields.map { it.name.lowercase() }
        assertFalse(prefFieldNames.any { it.contains("apikey") || it.contains("secret") || it.contains("password") })

        // Verify SecretRedactor & ErrorHandler scrub Bearer tokens and upstream keys
        val leaked = "Failed calling https://example.com?key=AIzaSySecretKey1234567890abcdef with Bearer my-jwt-secret-token and gsk_secretgroqkey123456"
        val redacted = SecretRedactor.redact(leaked)
        assertFalse(redacted.contains("AIzaSySecretKey"))
        assertFalse(redacted.contains("my-jwt-secret-token"))
        assertFalse(redacted.contains("gsk_secretgroqkey"))
        assertTrue(redacted.contains("***REDACTED***"))

        val mapped = ErrorHandler().mapException(RuntimeException(leaked))
        assertFalse(mapped.persianMessage.contains("AIzaSy"))
        assertFalse(mapped.persianMessage.contains("my-jwt-secret-token"))
    }

    // 7. Real Unconfigured check: zero fake/mock responses when unconfigured
    @Test
    fun scenario7_unconfiguredBackend_returnsHonestErrorAndZeroFakeReplies() = runTest {
        val realUnconfiguredRouter = AiProviderFactory.buildRouter(
            preferencesProvider = { UserPreferences() },
            defaultBackendUrl = BuildConfig.TAK1_BACKEND_URL,
            sessionTokenProvider = { "" }
        )
        assertFalse(realUnconfiguredRouter.isConfigured)

        val (mgr, _, avail) = buildFullPipeline(realUnconfiguredRouter)
        val snap = avail.currentSnapshot()
        assertEquals(AiAvailabilityStatus.UNCONFIGURED, snap.status)
        assertFalse(snap.isAvailable)

        val convId = mgr.ensureDefaultConversation()
        val reply = mgr.sendMessage(convId, "پایتخت ژاپن چیست؟")
        assertTrue(reply.isError)
        assertEquals(AssistantSystemStatus.UNAVAILABLE, mgr.systemStatus.value)
        assertFalse(reply.text.contains("توکیو"))
        assertTrue(reply.text.contains("پیکربندی نشده"))
    }

    // 8. Failover policy: switches to configured fallback on primary failure, never switches if fallback unconfigured
    @Test
    fun scenario8_failoverBehavior_configuredVsUnconfiguredFallback() = runTest {
        // 8A: Primary times out -> Fallback is configured -> succeeds via fallback
        val primaryTimeoutClient = OkHttpClient.Builder()
            .addInterceptor { throw SocketTimeoutException("Simulated timeout") }
            .build()
        val fallback200Client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"choices":[{"message":{"content":"پاسخ موفق از ارائه‌دهنده جایگزین"}}]}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val primaryProxy = BackendProxyAiProvider(
            preset = AiProviderPreset.TAK1_PROXY_GROQ,
            modelName = "llama-3.3-70b-versatile",
            baseUrlProvider = { "https://primary-down.example.test" },
            sessionTokenProvider = { "tok-123" },
            gatewayClient = AiGatewayClient(primaryTimeoutClient)
        )
        val configuredFallback = OpenAiCompatibleAiProvider(
            modelName = "qwen2.5:7b",
            baseEndpointProvider = { "http://localhost:11434" },
            gatewayClient = AiGatewayClient(fallback200Client)
        )

        val routerWithFallback = FailoverAiProviderRouter(
            primaryProviderSelector = { primaryProxy },
            fallbackProviderSelector = { configuredFallback }
        )
        val resWithFallback = routerWithFallback.generateReplyDetailed("سلام")
        assertTrue(resWithFallback is AiInferenceResult.Success)
        assertEquals("پاسخ موفق از ارائه‌دهنده جایگزین", (resWithFallback as AiInferenceResult.Success).text)

        // 8B: Primary returns 429 after retries, fallback is NOT configured -> honest HttpError(429)
        val attempts429 = AtomicInteger(0)
        val client429 = OkHttpClient.Builder()
            .addInterceptor { chain ->
                attempts429.incrementAndGet()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(429)
                    .message("Too Many Requests")
                    .body("""{"error":{"message":"Rate limit"}}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val primary429 = BackendProxyAiProvider(
            preset = AiProviderPreset.TAK1_PROXY_GROQ,
            modelName = "llama-3.3-70b-versatile",
            baseUrlProvider = { "https://proxy.example.test" },
            sessionTokenProvider = { "tok-123" },
            gatewayClient = AiGatewayClient(client429)
        )
        val routerWithoutFallback = FailoverAiProviderRouter(
            primaryProviderSelector = { primary429 },
            fallbackProviderSelector = { UnconfiguredAiProvider() }
        )
        val resNoFallback = routerWithoutFallback.generateReplyDetailed("سلام")
        assertTrue(resNoFallback is AiInferenceResult.HttpError)
        assertEquals(429, (resNoFallback as AiInferenceResult.HttpError).statusCode)
        assertEquals(3, attempts429.get()) // 1 initial + 2 retries

        // 8C: Auth 401 -> zero retries
        val attempts401 = AtomicInteger(0)
        val client401 = OkHttpClient.Builder()
            .addInterceptor { chain ->
                attempts401.incrementAndGet()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(401)
                    .message("Unauthorized")
                    .body("""{"error":"UNAUTHORIZED"}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val res401 = AiGatewayClient(client401).callBackendProxy(
            baseUrl = "https://proxy.example.test",
            sessionToken = "bad-token",
            providerId = "groq",
            model = "llama-3.3-70b-versatile",
            prompt = "سلام"
        )
        assertTrue(res401 is AiInferenceResult.HttpError)
        assertEquals(401, (res401 as AiInferenceResult.HttpError).statusCode)
        assertEquals(1, attempts401.get())
    }

    // Preserve Session 5 persistent long-term memory check across DB reopen
    @Test
    fun scenario9_persistentConsentedMemoryAcrossAppReopen() = runTest {
        val dbFile = File(context.cacheDir, "tak1_phase2_memory_test.db")
        if (dbFile.exists()) dbFile.delete()
        val testFact = "من می‌خواهم صبح‌ها ساعت ۶ بیدار بشم و ورزش کنم"

        val db1 = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        try {
            val repo1 = PlannerRepository(db1)
            val hist1 = RoomConversationHistoryRepository(db1)
            val onlineProvider = object : AIProvider {
                override val providerName: String = "TestProvider"
                override val isConfigured: Boolean = true
                override suspend fun detectStructuredIntent(prompt: String): String? = null
                override suspend fun generateReply(prompt: String): String = "ثبت شد."
            }
            val (mgr1, _, _) = buildFullPipeline(onlineProvider, repo = repo1, histRepo = hist1)
            val conv1 = mgr1.createConversation("گفتگوی اول")
            val askConsent = mgr1.sendMessage(conv1, testFact)
            assertEquals("SAVE_MEMORY", askConsent.pendingActionType)
            val confirmed = mgr1.sendMessage(conv1, "بله")
            assertEquals("MEMORY_SAVED", confirmed.actionTag)
            mgr1.deleteConversation(conv1)
        } finally {
            db1.close()
        }

        val db2 = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        try {
            val repo2 = PlannerRepository(db2)
            val hist2 = RoomConversationHistoryRepository(db2)
            val (mgr2, engine2, _) = buildFullPipeline(UnconfiguredAiProvider(), repo = repo2, histRepo = hist2)
            val conv2 = mgr2.createConversation("گفتگوی جدید")
            val savedMemories = engine2.memoryManager.getConsentedMemories()
            assertTrue(savedMemories.any { it.content == testFact && it.consentGranted })
            val ctx = engine2.contextManager.buildContext("امروز چیکار کنم؟", null, conv2)
            assertTrue(ctx.appSnapshotSummary.contains(testFact))
        } finally {
            db2.close()
            dbFile.delete()
        }
    }
}
