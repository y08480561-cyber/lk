package com.example.domain.assistant

import android.content.Context
import android.os.StatFs
import android.util.Log
import com.example.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException

enum class OfflineAiSetupStatus(val persianTitle: String) {
    NOT_DOWNLOADED("مدل دانلود نشده"),
    READY_TO_DOWNLOAD("آماده برای دانلود"),
    CONNECTING("در حال اتصال به سرور"),
    DOWNLOADING("در حال دانلود"),
    PAUSED("متوقف‌شده"),
    CANCELLED("لغو شده"),
    FAILED("خطا در دانلود"),
    VERIFYING("در حال بررسی سلامت فایل"),
    PREPARING("در حال آماده‌سازی موتور هوش مصنوعی"),
    READY("آماده برای اجرای کاملاً آفلاین")
}

enum class DownloadStage(val label: String) {
    PRE_CHECK("PRE_CHECK"),
    CONNECTING("CONNECTING"),
    HTTP_RESPONSE("HTTP_RESPONSE"),
    RANGE_VALIDATION("RANGE_VALIDATION"),
    STREAMING("STREAMING"),
    VERIFYING("VERIFYING"),
    ENGINE_INIT("ENGINE_INIT")
}

data class ModelDownloadSnapshot(
    val status: OfflineAiSetupStatus = OfflineAiSetupStatus.NOT_DOWNLOADED,
    val progressPercent: Int = 0,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val availableDiskBytes: Long = 0L,
    val expectedSizeBytes: Long = ModelDownloadManager.EXPECTED_MODEL_SIZE_BYTES,
    val statusMessage: String = "مدل آفلاین Gemma 4 E2B-it هنوز دانلود نشده است.",
    val errorCode: Int? = null,
    val requiresAuthToken: Boolean = false,
    val sha256Hex: String? = null,
    val activeBackendLabel: String = "",
    val debugDiagnostic: String? = null
) {
    val isDownloadingOrActive: Boolean
        get() = status == OfflineAiSetupStatus.CONNECTING ||
            status == OfflineAiSetupStatus.DOWNLOADING ||
            status == OfflineAiSetupStatus.VERIFYING ||
            status == OfflineAiSetupStatus.PREPARING

    val canResume: Boolean
        get() = (status == OfflineAiSetupStatus.PAUSED ||
            status == OfflineAiSetupStatus.FAILED ||
            status == OfflineAiSetupStatus.READY_TO_DOWNLOAD) && downloadedBytes > 0L
}

class ModelDownloadManager(
    private val context: Context,
    private val localLLMEngine: LocalLLMEngine,
    private val httpClient: OkHttpClient = defaultDownloadClient(),
    private val modelUrl: String = MODEL_URL,
    private val minValidSizeBytes: Long = DEFAULT_MIN_VALID_SIZE_BYTES,
    private val expectedSha256: String? = null,
    private val diskSpaceBufferBytes: Long = DEFAULT_DISK_BUFFER_BYTES,
    private val storageSpaceProvider: (() -> Long)? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val debugLoggingEnabled: Boolean = BuildConfig.DEBUG
) {

    companion object {
        private const val TAG = "ModelDownloadManager"
        const val MODEL_NAME = "Gemma 4 E2B-it"
        const val MODEL_SOURCE_FILE = "gemma-4-E2B-it.litertlm"
        const val MODEL_REPOSITORY = "litert-community/gemma-4-E2B-it-litert-lm"
        const val MODEL_URL =
            "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm"

        const val MODEL_FILE_NAME = LocalLLMEngine.MODEL_FILE_NAME
        const val PART_FILE_NAME = "gemma-4-E2B-it.litertlm.part"
        const val META_FILE_NAME = "gemma-4-E2B-it.litertlm.meta"

        // Official Gemma 4 E2B-it .litertlm artifact is ~2.59 GB; reject partial binaries, HTML/JSON errors, or legacy Gemma 3 1B files.
        const val EXPECTED_MODEL_SIZE_BYTES = 2_590_000_000L
        const val DEFAULT_MIN_VALID_SIZE_BYTES = 1_800L * 1024L * 1024L
        const val DEFAULT_DISK_BUFFER_BYTES = 256L * 1024L * 1024L
        private const val IO_BUFFER_SIZE = 64 * 1024
        private val LEGACY_MODEL_FILES = listOf(
            "model.litertlm",
            "model.litertlm.part",
            "model.litertlm.meta"
        )

        /**
         * Prefer IPv4 addresses first when both A and AAAA records are returned, while keeping
         * IPv6 addresses as fallback (helps avoid IPv6 blackhole timeouts on mobile carriers).
         */
        private val ipv4PreferredDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val all = Dns.SYSTEM.lookup(hostname)
                if (all.size <= 1) return all
                val v4 = all.filterIsInstance<Inet4Address>()
                val others = all.filter { it !is Inet4Address }
                return v4 + others
            }
        }

        fun defaultDownloadClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .dns(ipv4PreferredDns)
            .build()
    }

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val stateMutex = Mutex()
    private val jobStartLock = Any()
    private val activeJobRef = AtomicReference<Job?>(null)
    private val activeCallRef = AtomicReference<Call?>(null)
    private val pauseRequested = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)

    private val _state = MutableStateFlow(computeInitialSnapshot())
    val state: StateFlow<ModelDownloadSnapshot> = _state.asStateFlow()

    internal val modelFile: File get() = File(context.filesDir, MODEL_FILE_NAME)
    internal val partFile: File get() = File(context.filesDir, PART_FILE_NAME)
    internal val metaFile: File get() = File(context.filesDir, META_FILE_NAME)

    fun refreshStateSnapshot(): ModelDownloadSnapshot {
        val currentStatus = _state.value.status
        if (currentStatus == OfflineAiSetupStatus.CONNECTING ||
            currentStatus == OfflineAiSetupStatus.DOWNLOADING ||
            currentStatus == OfflineAiSetupStatus.VERIFYING ||
            currentStatus == OfflineAiSetupStatus.PREPARING
        ) {
            return _state.value
        }
        val next = computeInitialSnapshot()
        _state.value = next
        return next
    }

    suspend fun refreshStateAndAutoPrepareIfPresent(
        backendMode: EngineBackendMode = EngineBackendMode.CPU_SAFE
    ): ModelDownloadSnapshot = withContext(ioDispatcher) {
        val current = refreshStateSnapshot()
        if (hasValidInstalledModelFile() && !localLLMEngine.isReady()) {
            return@withContext prepareLocalEngine(backendMode)
        }
        current
    }

    fun markReadyToDownload(hasNetwork: Boolean = true): ModelDownloadSnapshot {
        if (hasValidInstalledModelFile()) {
            return refreshStateSnapshot()
        }
        val availableSpace = queryAvailableBytes().coerceAtLeast(0L)
        val partBytes = partFile.takeIf { it.exists() }?.length() ?: 0L
        val savedMeta = readMeta()
        val total = savedMeta?.totalBytes ?: 0L
        val next = if (!hasNetwork) {
            ModelDownloadSnapshot(
                status = OfflineAiSetupStatus.NOT_DOWNLOADED,
                downloadedBytes = partBytes,
                totalBytes = total,
                progressPercent = computePercent(partBytes, total),
                availableDiskBytes = availableSpace,
                statusMessage = "برای دانلود یک‌باره مدل آفلاین اتصال اینترنت لازم است؛ پس از دانلود، برنامه کاملاً آفلاین کار می‌کند."
            )
        } else {
            ModelDownloadSnapshot(
                status = OfflineAiSetupStatus.READY_TO_DOWNLOAD,
                downloadedBytes = partBytes,
                totalBytes = total,
                progressPercent = computePercent(partBytes, total),
                availableDiskBytes = availableSpace,
                statusMessage = if (partBytes > 0L) {
                    "بخشی از فایل مدل ذخیره شده است و آماده ادامه دانلود است."
                } else {
                    "فضای ذخیره‌سازی و شرایط دانلود آماده است."
                }
            )
        }
        _state.value = next
        return next
    }

    fun startDownloadAsync(
        optionalBearerToken: String? = null,
        backendMode: EngineBackendMode = EngineBackendMode.CPU_SAFE
    ): Job = synchronized(jobStartLock) {
        val existing = activeJobRef.get()
        if (existing != null && existing.isActive) {
            return existing
        }
        val tokenCopy = optionalBearerToken?.trim()?.takeIf { it.isNotEmpty() }
        val job = scope.launch {
            startOrResumeDownload(
                optionalBearerToken = tokenCopy,
                backendMode = backendMode
            )
        }
        activeJobRef.set(job)
        return job
    }

    suspend fun startOrResumeDownload(
        optionalBearerToken: String? = null,
        backendMode: EngineBackendMode = EngineBackendMode.CPU_SAFE
    ): ModelDownloadSnapshot = withContext(ioDispatcher) {
        stateMutex.withLock {
            pauseRequested.set(false)
            cancelRequested.set(false)
            cleanupLegacyArtifactsIfPresent()

            if (hasValidInstalledModelFile()) {
                return@withLock prepareEngineInternal(backendMode, readMeta()?.sha256Hex)
            }

            if (!modelUrl.startsWith("https://", ignoreCase = true) && !isLoopbackHttpUrl(modelUrl)) {
                val diagnostic = recordDebugDiagnostic(
                    stage = DownloadStage.PRE_CHECK,
                    httpCode = null,
                    throwable = null,
                    downloadedBytes = 0L,
                    detail = "Rejected non-HTTPS model URL"
                )
                val failed = ModelDownloadSnapshot(
                    status = OfflineAiSetupStatus.FAILED,
                    availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                    statusMessage = "آدرس دانلود مدل باید از پروتکل امن HTTPS استفاده کند.",
                    debugDiagnostic = diagnostic
                )
                _state.value = failed
                return@withLock failed
            }

            val tokenInMemoryOnly = optionalBearerToken?.trim()?.takeIf { it.isNotEmpty() }
            val rawFreeSpace = queryAvailableBytes()
            val displayFreeSpace = rawFreeSpace.coerceAtLeast(0L)
            val existingPartLenBeforeConnect = partFile.takeIf { it.exists() && it.isFile }?.length() ?: 0L
            val savedMetaTotal = readMeta()?.totalBytes ?: 0L
            val baselineExpectedBytes = maxOf(
                minValidSizeBytes,
                savedMetaTotal,
                if (minValidSizeBytes == DEFAULT_MIN_VALID_SIZE_BYTES) EXPECTED_MODEL_SIZE_BYTES else 0L
            )
            val requiredPreConnectBytes = (baselineExpectedBytes - existingPartLenBeforeConnect)
                .coerceAtLeast(if (existingPartLenBeforeConnect > 0L) 0L else minValidSizeBytes) + diskSpaceBufferBytes

            if (rawFreeSpace in 0L until requiredPreConnectBytes) {
                val neededMb = requiredPreConnectBytes / (1024 * 1024)
                val availMb = displayFreeSpace / (1024 * 1024)
                val diagnostic = recordDebugDiagnostic(
                    stage = DownloadStage.PRE_CHECK,
                    httpCode = null,
                    throwable = null,
                    downloadedBytes = existingPartLenBeforeConnect,
                    detail = "Insufficient storage before connect: free=$displayFreeSpace, required=$requiredPreConnectBytes"
                )
                val failed = ModelDownloadSnapshot(
                    status = OfflineAiSetupStatus.FAILED,
                    downloadedBytes = existingPartLenBeforeConnect,
                    totalBytes = savedMetaTotal,
                    availableDiskBytes = displayFreeSpace,
                    statusMessage = "فضای ذخیره‌سازی کافی نیست (فضای آزاد: $availMb مگابایت، حداقل موردنیاز: $neededMb مگابایت).",
                    debugDiagnostic = diagnostic
                )
                _state.value = failed
                return@withLock failed
            }

            ensureFilesDirExists()
            var existingBytes = if (partFile.exists() && partFile.isFile) partFile.length() else 0L
            var knownTotalBytes = readMeta()?.totalBytes ?: 0L

            _state.value = ModelDownloadSnapshot(
                status = OfflineAiSetupStatus.CONNECTING,
                progressPercent = computePercent(existingBytes, knownTotalBytes),
                downloadedBytes = existingBytes,
                totalBytes = knownTotalBytes,
                availableDiskBytes = displayFreeSpace,
                statusMessage = "در حال اتصال به مخزن رسمی Hugging Face..."
            )

            var currentStage = DownloadStage.CONNECTING
            var lastHttpCode: Int? = null

            for (attempt in 0..1) {
                val useRange = existingBytes > 0L && attempt == 0
                currentStage = DownloadStage.CONNECTING
                lastHttpCode = null

                val requestBuilder = Request.Builder()
                    .url(modelUrl)
                    .get()
                    .header("Accept", "application/octet-stream, */*")
                    .header("Accept-Encoding", "identity")
                    .header("User-Agent", "TAK1-AI-Brain-Android/1.0")
                if (useRange) {
                    requestBuilder.header("Range", "bytes=$existingBytes-")
                }
                if (!tokenInMemoryOnly.isNullOrEmpty()) {
                    requestBuilder.header("Authorization", "Bearer $tokenInMemoryOnly")
                }

                val call = httpClient.newCall(requestBuilder.build())
                activeCallRef.set(call)

                try {
                    call.execute().use { response ->
                        currentStage = DownloadStage.HTTP_RESPONSE
                        val code = response.code
                        lastHttpCode = code
                        val redirectInfo = inspectRedirectChain(response)

                        if (code == 416) {
                            currentStage = DownloadStage.RANGE_VALIDATION
                            val range416 = parseUnsatisfiedRangeTotal(response.header("Content-Range"))
                            if (existingBytes > 0L &&
                                range416 != null &&
                                existingBytes == range416 &&
                                existingBytes >= minValidSizeBytes
                            ) {
                                // Partial file was already completely downloaded; verify & promote cleanly.
                                currentStage = DownloadStage.VERIFYING
                                _state.value = ModelDownloadSnapshot(
                                    status = OfflineAiSetupStatus.VERIFYING,
                                    progressPercent = 100,
                                    downloadedBytes = existingBytes,
                                    totalBytes = range416,
                                    availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                                    statusMessage = "فایل مدل به‌طور کامل موجود است؛ در حال بررسی یکپارچگی..."
                                )
                                val verifiedSha = verifyAndPromotePartFile(expectedTotalBytes = range416)
                                currentStage = DownloadStage.ENGINE_INIT
                                return@withLock prepareEngineInternal(backendMode, verifiedSha)
                            }

                            if (useRange && attempt == 0) {
                                recordDebugDiagnostic(
                                    stage = currentStage,
                                    httpCode = 416,
                                    throwable = null,
                                    downloadedBytes = existingBytes,
                                    detail = "HTTP 416 on Range=bytes=$existingBytes- (Content-Range=${response.header("Content-Range")}); resetting partial file and retrying from 0. $redirectInfo"
                                )
                                deletePartialFiles()
                                existingBytes = 0L
                                knownTotalBytes = 0L
                                return@use
                            }

                            val diag = recordDebugDiagnostic(
                                stage = currentStage,
                                httpCode = 416,
                                throwable = null,
                                downloadedBytes = existingBytes,
                                detail = "Unresolved HTTP 416 (Content-Range=${response.header("Content-Range")}). $redirectInfo"
                            )
                            val failed = ModelDownloadSnapshot(
                                status = OfflineAiSetupStatus.FAILED,
                                downloadedBytes = existingBytes,
                                totalBytes = knownTotalBytes,
                                availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                                errorCode = 416,
                                statusMessage = "سرور امکان ادامه دانلود یا شروع مجدد با بازه درخواستی را فراهم نکرد (کد ۴۱۶).",
                                debugDiagnostic = diag
                            )
                            _state.value = failed
                            return@withLock failed
                        }

                        if (code == 401 || code == 403) {
                            val diag = recordDebugDiagnostic(
                                stage = currentStage,
                                httpCode = code,
                                throwable = null,
                                downloadedBytes = existingBytes,
                                detail = "Auth/License rejected (HTTP $code). $redirectInfo"
                            )
                            val userMsg = if (code == 403) {
                                "دسترسی به مدل نیازمند پذیرش مجوز در Hugging Face یا توکن معتبر است (کد ۴۰۳)."
                            } else {
                                "احراز هویت برای دسترسی به فایل مدل لازم است (کد ۴۰۱). در صورت نیاز توکن موقت Hugging Face را وارد کنید."
                            }
                            val failed = ModelDownloadSnapshot(
                                status = OfflineAiSetupStatus.FAILED,
                                downloadedBytes = existingBytes,
                                totalBytes = knownTotalBytes,
                                progressPercent = computePercent(existingBytes, knownTotalBytes),
                                availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                                errorCode = code,
                                requiresAuthToken = true,
                                statusMessage = userMsg,
                                debugDiagnostic = diag
                            )
                            _state.value = failed
                            return@withLock failed
                        }

                        if (code == 404) {
                            val diag = recordDebugDiagnostic(
                                stage = currentStage,
                                httpCode = 404,
                                throwable = null,
                                downloadedBytes = existingBytes,
                                detail = "Model artifact not found (HTTP 404). $redirectInfo"
                            )
                            val failed = ModelDownloadSnapshot(
                                status = OfflineAiSetupStatus.FAILED,
                                downloadedBytes = existingBytes,
                                totalBytes = knownTotalBytes,
                                availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                                errorCode = 404,
                                statusMessage = "فایل مدل در آدرس رسمی یافت نشد (خطای ۴۰۴). لطفاً وضعیت مخزن را بررسی کنید.",
                                debugDiagnostic = diag
                            )
                            _state.value = failed
                            return@withLock failed
                        }

                        if (code == 408) {
                            val diag = recordDebugDiagnostic(
                                stage = currentStage,
                                httpCode = 408,
                                throwable = null,
                                downloadedBytes = existingBytes,
                                detail = "Server request timeout (HTTP 408). $redirectInfo"
                            )
                            val failed = ModelDownloadSnapshot(
                                status = OfflineAiSetupStatus.FAILED,
                                downloadedBytes = existingBytes,
                                totalBytes = knownTotalBytes,
                                progressPercent = computePercent(existingBytes, knownTotalBytes),
                                availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                                errorCode = 408,
                                statusMessage = "مهلت پاسخگویی سرور به پایان رسید (کد ۴۰۸). فایل موقت حفظ شده و می‌توانید ادامه دانلود را بزنید.",
                                debugDiagnostic = diag
                            )
                            _state.value = failed
                            return@withLock failed
                        }

                        if (code == 429) {
                            val diag = recordDebugDiagnostic(
                                stage = currentStage,
                                httpCode = 429,
                                throwable = null,
                                downloadedBytes = existingBytes,
                                detail = "Rate limited by server/CDN (HTTP 429). $redirectInfo"
                            )
                            val failed = ModelDownloadSnapshot(
                                status = OfflineAiSetupStatus.FAILED,
                                downloadedBytes = existingBytes,
                                totalBytes = knownTotalBytes,
                                progressPercent = computePercent(existingBytes, knownTotalBytes),
                                availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                                errorCode = 429,
                                statusMessage = "دانلود توسط سرور محدود شده است (کد ۴۲۹). لطفاً چند دقیقه بعد ادامه دانلود را بزنید.",
                                debugDiagnostic = diag
                            )
                            _state.value = failed
                            return@withLock failed
                        }

                        if (code in 300..399) {
                            val diag = recordDebugDiagnostic(
                                stage = currentStage,
                                httpCode = code,
                                throwable = null,
                                downloadedBytes = existingBytes,
                                detail = "Redirect was not followed (HTTP $code, hasLocation=${!response.header("Location").isNullOrBlank()}). $redirectInfo"
                            )
                            val failed = ModelDownloadSnapshot(
                                status = OfflineAiSetupStatus.FAILED,
                                downloadedBytes = existingBytes,
                                totalBytes = knownTotalBytes,
                                progressPercent = computePercent(existingBytes, knownTotalBytes),
                                availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                                errorCode = code,
                                statusMessage = "تغییر مسیر سرور برای انتقال به CDN تکمیل نشد (کد $code).",
                                debugDiagnostic = diag
                            )
                            _state.value = failed
                            return@withLock failed
                        }

                        if (code in 500..599) {
                            val diag = recordDebugDiagnostic(
                                stage = currentStage,
                                httpCode = code,
                                throwable = null,
                                downloadedBytes = existingBytes,
                                detail = "Upstream server/CDN 5xx error (HTTP $code). $redirectInfo"
                            )
                            val failed = ModelDownloadSnapshot(
                                status = OfflineAiSetupStatus.FAILED,
                                downloadedBytes = existingBytes,
                                totalBytes = knownTotalBytes,
                                progressPercent = computePercent(existingBytes, knownTotalBytes),
                                availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                                errorCode = code,
                                statusMessage = "خطای موقت در سرور یا شبکه CDN رخ داد (کد $code). فایل موقت حفظ شده و می‌توانید ادامه دهید.",
                                debugDiagnostic = diag
                            )
                            _state.value = failed
                            return@withLock failed
                        }

                        if (code != 200 && code != 206) {
                            val diag = recordDebugDiagnostic(
                                stage = currentStage,
                                httpCode = code,
                                throwable = null,
                                downloadedBytes = existingBytes,
                                detail = "Unexpected HTTP status $code. $redirectInfo"
                            )
                            val failed = ModelDownloadSnapshot(
                                status = OfflineAiSetupStatus.FAILED,
                                downloadedBytes = existingBytes,
                                totalBytes = knownTotalBytes,
                                availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                                errorCode = code,
                                statusMessage = "پاسخ ناموفق از سرور دانلود مدل (کد HTTP $code).",
                                debugDiagnostic = diag
                            )
                            _state.value = failed
                            return@withLock failed
                        }

                        val contentType = response.header("Content-Type")?.lowercase().orEmpty()
                        if (contentType.contains("text/html") || contentType.contains("application/xhtml")) {
                            val diag = recordDebugDiagnostic(
                                stage = currentStage,
                                httpCode = code,
                                throwable = null,
                                downloadedBytes = existingBytes,
                                detail = "Server returned HTML content-type ($contentType) instead of model binary. $redirectInfo"
                            )
                            val failed = ModelDownloadSnapshot(
                                status = OfflineAiSetupStatus.FAILED,
                                downloadedBytes = existingBytes,
                                totalBytes = knownTotalBytes,
                                availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                                errorCode = code,
                                statusMessage = "پاسخ سرور به جای فایل مدل یک صفحه وب بود. دسترسی یا مجوز مخزن را بررسی کنید.",
                                debugDiagnostic = diag
                            )
                            _state.value = failed
                            return@withLock failed
                        }

                        val body = response.body
                            ?: run {
                                val diag = recordDebugDiagnostic(
                                    stage = currentStage,
                                    httpCode = code,
                                    throwable = null,
                                    downloadedBytes = existingBytes,
                                    detail = "Empty HTTP response body. $redirectInfo"
                                )
                                val failed = ModelDownloadSnapshot(
                                    status = OfflineAiSetupStatus.FAILED,
                                    downloadedBytes = existingBytes,
                                    totalBytes = knownTotalBytes,
                                    availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                                    errorCode = code,
                                    statusMessage = "بدنه پاسخ سرور برای فایل مدل خالی بود.",
                                    debugDiagnostic = diag
                                )
                                _state.value = failed
                                return@withLock failed
                            }

                        currentStage = DownloadStage.RANGE_VALIDATION
                        val contentLength = body.contentLength()
                        val contentRangeHeader = response.header("Content-Range")
                        var isResumedAppend = false
                        val totalBytes: Long

                        if (code == 206) {
                            if (!useRange) {
                                val diag = recordDebugDiagnostic(
                                    stage = currentStage,
                                    httpCode = 206,
                                    throwable = null,
                                    downloadedBytes = existingBytes,
                                    detail = "Unexpected 206 Partial Content without Range request. $redirectInfo"
                                )
                                val failed = ModelDownloadSnapshot(
                                    status = OfflineAiSetupStatus.FAILED,
                                    downloadedBytes = existingBytes,
                                    totalBytes = knownTotalBytes,
                                    availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                                    errorCode = 206,
                                    statusMessage = "سرور پاسخ جزئی غیرمنتظره ارسال کرد (کد ۲۰۶ بدون درخواست Range).",
                                    debugDiagnostic = diag
                                )
                                _state.value = failed
                                return@withLock failed
                            }

                            val parsedRange = parsePartialContentRange(contentRangeHeader)
                            val lengthMismatch = parsedRange != null &&
                                contentLength > 0L &&
                                (parsedRange.end - parsedRange.start + 1L) != contentLength

                            if (parsedRange == null || parsedRange.start != existingBytes || lengthMismatch) {
                                val reason = when {
                                    parsedRange == null -> "Missing or malformed Content-Range='$contentRangeHeader'"
                                    parsedRange.start != existingBytes ->
                                        "Content-Range start (${parsedRange.start}) != local partial bytes ($existingBytes)"
                                    else ->
                                        "Content-Range span (${parsedRange.end - parsedRange.start + 1}) != Content-Length ($contentLength)"
                                }
                                val diag = recordDebugDiagnostic(
                                    stage = currentStage,
                                    httpCode = 206,
                                    throwable = null,
                                    downloadedBytes = existingBytes,
                                    detail = "Refused unsafe append: $reason. $redirectInfo"
                                )
                                val failed = ModelDownloadSnapshot(
                                    status = OfflineAiSetupStatus.FAILED,
                                    downloadedBytes = existingBytes,
                                    totalBytes = knownTotalBytes,
                                    progressPercent = computePercent(existingBytes, knownTotalBytes),
                                    availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                                    errorCode = 206,
                                    statusMessage = "سرور امکان ادامه دقیق دانلود از بایت فعلی را فراهم نکرد.",
                                    debugDiagnostic = diag
                                )
                                _state.value = failed
                                return@withLock failed
                            }

                            isResumedAppend = true
                            totalBytes = parsedRange.total ?: if (contentLength > 0L) existingBytes + contentLength else 0L
                        } else {
                            // HTTP 200 OK: never append to existing .part file; reset and rewrite cleanly from byte 0.
                            if (useRange || existingBytes > 0L) {
                                recordDebugDiagnostic(
                                    stage = currentStage,
                                    httpCode = 200,
                                    throwable = null,
                                    downloadedBytes = existingBytes,
                                    detail = "Server returned 200 OK instead of 206 for Range=bytes=$existingBytes-; overwriting part file from byte 0. $redirectInfo"
                                )
                                existingBytes = 0L
                                if (partFile.exists()) {
                                    partFile.delete()
                                }
                                if (metaFile.exists()) {
                                    metaFile.delete()
                                }
                            }
                            isResumedAppend = false
                            totalBytes = if (contentLength > 0L) contentLength else 0L
                        }

                        knownTotalBytes = totalBytes

                        val remainingRequired = if (totalBytes > 0L) {
                            (totalBytes - existingBytes).coerceAtLeast(0L) + diskSpaceBufferBytes
                        } else {
                            minValidSizeBytes + diskSpaceBufferBytes
                        }
                        val rawCurrentFree = queryAvailableBytes()
                        val displayCurrentFree = rawCurrentFree.coerceAtLeast(0L)
                        if (rawCurrentFree in 0L until remainingRequired) {
                            val neededMb = remainingRequired / (1024 * 1024)
                            val freeMb = displayCurrentFree / (1024 * 1024)
                            val diag = recordDebugDiagnostic(
                                stage = DownloadStage.PRE_CHECK,
                                httpCode = code,
                                throwable = null,
                                downloadedBytes = existingBytes,
                                detail = "Insufficient storage for remaining bytes: free=$displayCurrentFree, needed=$remainingRequired"
                            )
                            val failed = ModelDownloadSnapshot(
                                status = OfflineAiSetupStatus.FAILED,
                                downloadedBytes = existingBytes,
                                totalBytes = totalBytes,
                                progressPercent = computePercent(existingBytes, totalBytes),
                                availableDiskBytes = displayCurrentFree,
                                statusMessage = "فضای ذخیره‌سازی گوشی کافی نیست (آزاد: $freeMb مگابایت، موردنیاز: $neededMb مگابایت).",
                                debugDiagnostic = diag
                            )
                            _state.value = failed
                            return@withLock failed
                        }

                        writeMeta(totalBytes = totalBytes, sha256Hex = null)

                        currentStage = DownloadStage.STREAMING
                        var downloadedSoFar = existingBytes
                        var lastReportTimeMs = System.currentTimeMillis()
                        var bytesSinceLastReport = 0L

                        _state.value = ModelDownloadSnapshot(
                            status = OfflineAiSetupStatus.DOWNLOADING,
                            progressPercent = computePercent(downloadedSoFar, totalBytes),
                            downloadedBytes = downloadedSoFar,
                            totalBytes = totalBytes,
                            availableDiskBytes = displayCurrentFree,
                            statusMessage = "در حال دریافت مدل Gemma 4 E2B-it..."
                        )

                        body.byteStream().use { input ->
                            FileOutputStream(partFile, isResumedAppend).use { output ->
                                val buffer = ByteArray(IO_BUFFER_SIZE)
                                while (true) {
                                    if (cancelRequested.get()) {
                                        throw DownloadCancelledException()
                                    }
                                    if (pauseRequested.get()) {
                                        throw DownloadPausedException()
                                    }
                                    val read = input.read(buffer)
                                    if (read < 0) break
                                    if (read > 0) {
                                        output.write(buffer, 0, read)
                                        downloadedSoFar += read
                                        bytesSinceLastReport += read

                                        val now = System.currentTimeMillis()
                                        val elapsedMs = now - lastReportTimeMs
                                        if (elapsedMs >= 250L || (totalBytes > 0L && downloadedSoFar >= totalBytes)) {
                                            val speed = if (elapsedMs > 0L) (bytesSinceLastReport * 1000L) / elapsedMs else 0L
                                            _state.value = ModelDownloadSnapshot(
                                                status = OfflineAiSetupStatus.DOWNLOADING,
                                                progressPercent = computePercent(downloadedSoFar, totalBytes),
                                                downloadedBytes = downloadedSoFar,
                                                totalBytes = totalBytes,
                                                speedBytesPerSec = speed,
                                                availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                                                statusMessage = "در حال دانلود مدل آفلاین..."
                                            )
                                            lastReportTimeMs = now
                                            bytesSinceLastReport = 0L
                                        }
                                    }
                                }
                                output.flush()
                                runCatching { output.fd.sync() }
                            }
                        }

                        // Download finished -> verify integrity before promoting to gemma-4-E2B-it.litertlm
                        currentStage = DownloadStage.VERIFYING
                        _state.value = ModelDownloadSnapshot(
                            status = OfflineAiSetupStatus.VERIFYING,
                            progressPercent = 100,
                            downloadedBytes = downloadedSoFar,
                            totalBytes = if (totalBytes > 0L) totalBytes else downloadedSoFar,
                            availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                            statusMessage = "در حال بررسی سلامت و یکپارچگی فایل مدل..."
                        )

                        val verifiedSha = verifyAndPromotePartFile(expectedTotalBytes = totalBytes)
                        currentStage = DownloadStage.ENGINE_INIT
                        return@withLock prepareEngineInternal(backendMode, verifiedSha)
                    }
                } catch (_: DownloadPausedException) {
                    val partLen = partFile.takeIf { it.exists() }?.length() ?: existingBytes
                    val paused = ModelDownloadSnapshot(
                        status = OfflineAiSetupStatus.PAUSED,
                        progressPercent = computePercent(partLen, knownTotalBytes),
                        downloadedBytes = partLen,
                        totalBytes = knownTotalBytes,
                        availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                        statusMessage = "دانلود متوقف شد؛ از همین نقطه قابل ادامه است."
                    )
                    _state.value = paused
                    return@withLock paused
                } catch (_: DownloadCancelledException) {
                    deletePartialFiles()
                    val cancelled = ModelDownloadSnapshot(
                        status = OfflineAiSetupStatus.CANCELLED,
                        progressPercent = 0,
                        downloadedBytes = 0L,
                        totalBytes = 0L,
                        availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                        statusMessage = "دانلود مدل لغو و فایل موقت پاکسازی شد."
                    )
                    _state.value = cancelled
                    return@withLock cancelled
                } catch (e: CancellationException) {
                    if (cancelRequested.get()) {
                        deletePartialFiles()
                        _state.value = ModelDownloadSnapshot(
                            status = OfflineAiSetupStatus.CANCELLED,
                            availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                            statusMessage = "دانلود مدل لغو شد."
                        )
                    } else if (pauseRequested.get()) {
                        val partLen = partFile.takeIf { it.exists() }?.length() ?: 0L
                        _state.value = ModelDownloadSnapshot(
                            status = OfflineAiSetupStatus.PAUSED,
                            progressPercent = computePercent(partLen, knownTotalBytes),
                            downloadedBytes = partLen,
                            totalBytes = knownTotalBytes,
                            availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                            statusMessage = "دانلود متوقف شد."
                        )
                    }
                    throw e
                } catch (t: Throwable) {
                    if (cancelRequested.get()) {
                        deletePartialFiles()
                        val cancelled = ModelDownloadSnapshot(
                            status = OfflineAiSetupStatus.CANCELLED,
                            availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                            statusMessage = "دانلود مدل لغو شد."
                        )
                        _state.value = cancelled
                        return@withLock cancelled
                    }
                    if (pauseRequested.get()) {
                        val partLen = partFile.takeIf { it.exists() }?.length() ?: existingBytes
                        val paused = ModelDownloadSnapshot(
                            status = OfflineAiSetupStatus.PAUSED,
                            progressPercent = computePercent(partLen, knownTotalBytes),
                            downloadedBytes = partLen,
                            totalBytes = knownTotalBytes,
                            availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                            statusMessage = "دانلود متوقف شد؛ فایل موقت حفظ گردید."
                        )
                        _state.value = paused
                        return@withLock paused
                    }
                    val partLen = partFile.takeIf { it.exists() }?.length() ?: existingBytes
                    val diag = recordDebugDiagnostic(
                        stage = currentStage,
                        httpCode = lastHttpCode,
                        throwable = t,
                        downloadedBytes = partLen,
                        detail = t.message
                    )
                    val failed = ModelDownloadSnapshot(
                        status = OfflineAiSetupStatus.FAILED,
                        progressPercent = computePercent(partLen, knownTotalBytes),
                        downloadedBytes = partLen,
                        totalBytes = knownTotalBytes,
                        availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                        errorCode = lastHttpCode,
                        statusMessage = mapDownloadExceptionToPersian(t, currentStage),
                        debugDiagnostic = diag
                    )
                    _state.value = failed
                    return@withLock failed
                } finally {
                    activeCallRef.compareAndSet(call, null)
                }
            }
            return@withLock _state.value
        }
    }

    fun pauseDownload() {
        pauseRequested.set(true)
        runCatching { activeCallRef.get()?.cancel() }
        val partLen = partFile.takeIf { it.exists() }?.length() ?: _state.value.downloadedBytes
        val total = _state.value.totalBytes.takeIf { it > 0L } ?: (readMeta()?.totalBytes ?: 0L)
        if (_state.value.isDownloadingOrActive) {
            _state.value = _state.value.copy(
                status = OfflineAiSetupStatus.PAUSED,
                downloadedBytes = partLen,
                totalBytes = total,
                progressPercent = computePercent(partLen, total),
                speedBytesPerSec = 0L,
                statusMessage = "دانلود متوقف شد؛ از همین نقطه قابل ادامه است."
            )
        }
    }

    fun cancelDownload() {
        cancelRequested.set(true)
        runCatching { activeCallRef.get()?.cancel() }
        runCatching { activeJobRef.get()?.cancel() }
        deletePartialFiles()
        _state.value = ModelDownloadSnapshot(
            status = OfflineAiSetupStatus.CANCELLED,
            progressPercent = 0,
            downloadedBytes = 0L,
            totalBytes = 0L,
            availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
            statusMessage = "دانلود مدل لغو و فایل نیمه‌تمام حذف شد."
        )
    }

    suspend fun deleteDownloadedModel(): ModelDownloadSnapshot = withContext(ioDispatcher) {
        cancelDownload()
        localLLMEngine.close()
        if (modelFile.exists()) {
            modelFile.delete()
        }
        deletePartialFiles()
        val deleted = ModelDownloadSnapshot(
            status = OfflineAiSetupStatus.NOT_DOWNLOADED,
            progressPercent = 0,
            downloadedBytes = 0L,
            totalBytes = 0L,
            availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
            statusMessage = "فایل مدل آفلاین از حافظه برنامه حذف شد."
        )
        _state.value = deleted
        deleted
    }

    suspend fun prepareLocalEngine(
        backendMode: EngineBackendMode = EngineBackendMode.CPU_SAFE
    ): ModelDownloadSnapshot = withContext(ioDispatcher) {
        stateMutex.withLock {
            cleanupLegacyArtifactsIfPresent()
            if (!hasValidInstalledModelFile()) {
                val missing = ModelDownloadSnapshot(
                    status = OfflineAiSetupStatus.NOT_DOWNLOADED,
                    availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                    statusMessage = "فایل مدل آفلاین در حافظه خصوصی یافت نشد یا ناقص است."
                )
                _state.value = missing
                return@withLock missing
            }
            prepareEngineInternal(backendMode, readMeta()?.sha256Hex)
        }
    }

    private suspend fun prepareEngineInternal(
        backendMode: EngineBackendMode,
        shaHex: String?
    ): ModelDownloadSnapshot {
        val fileLen = modelFile.length()
        _state.value = ModelDownloadSnapshot(
            status = OfflineAiSetupStatus.PREPARING,
            progressPercent = 100,
            downloadedBytes = fileLen,
            totalBytes = fileLen,
            availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
            sha256Hex = shaHex,
            statusMessage = "در حال بارگذاری و آماده‌سازی موتور LiteRT-LM..."
        )
        val loadRes = localLLMEngine.initializeModel(backendMode)
        val resultSnapshot = if (loadRes.status == ModelStatus.READY) {
            ModelDownloadSnapshot(
                status = OfflineAiSetupStatus.READY,
                progressPercent = 100,
                downloadedBytes = fileLen,
                totalBytes = fileLen,
                availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                sha256Hex = shaHex,
                activeBackendLabel = loadRes.backendUsed,
                statusMessage = loadRes.message
            )
        } else {
            val diag = recordDebugDiagnostic(
                stage = DownloadStage.ENGINE_INIT,
                httpCode = null,
                throwable = null,
                downloadedBytes = fileLen,
                detail = loadRes.message
            )
            ModelDownloadSnapshot(
                status = OfflineAiSetupStatus.FAILED,
                progressPercent = 100,
                downloadedBytes = fileLen,
                totalBytes = fileLen,
                availableDiskBytes = queryAvailableBytes().coerceAtLeast(0L),
                sha256Hex = shaHex,
                statusMessage = loadRes.message,
                debugDiagnostic = diag
            )
        }
        _state.value = resultSnapshot
        return resultSnapshot
    }

    private fun verifyAndPromotePartFile(expectedTotalBytes: Long): String {
        if (!partFile.exists() || partFile.length() <= 0L) {
            throw IncompleteModelException("فایل ناقص است (فایل موقت خالی یا ناموجود است).")
        }
        val actualLen = partFile.length()
        if (actualLen < minValidSizeBytes) {
            // Check if this is actually an HTML/JSON error before deleting vs keeping
            val headBytes = ByteArray(16)
            val headRead = FileInputStream(partFile).use { it.read(headBytes) }
            val headPrefix = String(headBytes, 0, headRead.coerceAtLeast(0), Charsets.UTF_8).trimStart().lowercase()
            partFile.delete()
            metaFile.delete()
            if (headPrefix.startsWith("<!doc") || headPrefix.startsWith("<html") || headPrefix.startsWith("{\"error")) {
                throw IncompleteModelException("فایل دریافت‌شده به جای مدل باینری، صفحه خطای HTML/JSON بوده است.")
            }
            throw IncompleteModelException("فایل ناقص است (حجم دریافت‌شده $actualLen بایت کمتر از حداقل مجاز است).")
        }
        if (expectedTotalBytes > 0L && actualLen != expectedTotalBytes) {
            if (actualLen > expectedTotalBytes) {
                partFile.delete()
                metaFile.delete()
                throw IncompleteModelException("حجم فایل موقت ($actualLen) از حجم رسمی ($expectedTotalBytes) بیشتر شده و برای جلوگیری از خرابی حذف شد.")
            }
            // Keep .part intact so user can resume the missing tail!
            throw IncompleteModelException("فایل ناقص است ($actualLen از $expectedTotalBytes بایت دریافت شده). می‌توانید ادامه دانلود را بزنید.")
        }

        // Guard against HTML/JSON error pages returned with HTTP 200
        val headBytes = ByteArray(16)
        val headRead = FileInputStream(partFile).use { it.read(headBytes) }
        val headPrefix = String(headBytes, 0, headRead.coerceAtLeast(0), Charsets.UTF_8).trimStart().lowercase()
        if (headPrefix.startsWith("<!doc") || headPrefix.startsWith("<html") || headPrefix.startsWith("{\"error")) {
            partFile.delete()
            metaFile.delete()
            throw IncompleteModelException("فایل دریافت‌شده یک صفحه خطا به جای فایل باینری مدل .litertlm بوده است.")
        }

        val sha256 = computeSha256(partFile)
        val expectedHash = expectedSha256?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (expectedHash != null && sha256 != expectedHash) {
            partFile.delete()
            metaFile.delete()
            throw IncompleteModelException("عدم تطابق امضای SHA-256 فایل مدل؛ فایل دانلودشده خراب است و حذف شد.")
        }

        if (modelFile.exists() && !modelFile.delete()) {
            throw IOException("امکان جایگزینی فایل قبلی مدل در حافظه خصوصی وجود ندارد.")
        }
        if (!partFile.renameTo(modelFile)) {
            partFile.copyTo(modelFile, overwrite = true)
            partFile.delete()
        }
        writeMeta(totalBytes = modelFile.length(), sha256Hex = sha256)
        return sha256
    }

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(IO_BUFFER_SIZE)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun hasValidInstalledModelFile(): Boolean {
        if (!modelFile.exists() || !modelFile.isFile) return false
        val len = modelFile.length()
        if (len < minValidSizeBytes) return false
        val meta = readMeta()
        val sourceFile = meta?.modelSourceFile
        if (!sourceFile.isNullOrBlank() && sourceFile != MODEL_SOURCE_FILE) return false
        val savedTotal = meta?.totalBytes ?: 0L
        if (savedTotal > 0L && len != savedTotal) return false
        return true
    }

    private fun computeInitialSnapshot(): ModelDownloadSnapshot {
        cleanupLegacyArtifactsIfPresent()
        val freeBytes = queryAvailableBytes().coerceAtLeast(0L)
        val meta = readMeta()
        return when {
            localLLMEngine.isReady() && hasValidInstalledModelFile() -> {
                val len = modelFile.length()
                ModelDownloadSnapshot(
                    status = OfflineAiSetupStatus.READY,
                    progressPercent = 100,
                    downloadedBytes = len,
                    totalBytes = len,
                    availableDiskBytes = freeBytes,
                    sha256Hex = meta?.sha256Hex,
                    activeBackendLabel = localLLMEngine.activeBackendLabel,
                    statusMessage = "مدل آفلاین Gemma 4 E2B-it نصب و آماده اجرای کاملاً آفلاین است."
                )
            }
            hasValidInstalledModelFile() -> {
                val len = modelFile.length()
                ModelDownloadSnapshot(
                    status = OfflineAiSetupStatus.PREPARING,
                    progressPercent = 100,
                    downloadedBytes = len,
                    totalBytes = len,
                    availableDiskBytes = freeBytes,
                    sha256Hex = meta?.sha256Hex,
                    statusMessage = "فایل مدل Gemma 4 E2B-it روی گوشی موجود است؛ آماده بارگذاری در موتور LiteRT-LM."
                )
            }
            partFile.exists() && partFile.length() > 0L -> {
                val partLen = partFile.length()
                val total = meta?.totalBytes ?: 0L
                ModelDownloadSnapshot(
                    status = OfflineAiSetupStatus.PAUSED,
                    progressPercent = computePercent(partLen, total),
                    downloadedBytes = partLen,
                    totalBytes = total,
                    availableDiskBytes = freeBytes,
                    statusMessage = "دانلود نیمه‌تمام در حافظه وجود دارد و آماده ادامه است."
                )
            }
            else -> ModelDownloadSnapshot(
                status = OfflineAiSetupStatus.NOT_DOWNLOADED,
                progressPercent = 0,
                downloadedBytes = 0L,
                totalBytes = 0L,
                availableDiskBytes = freeBytes,
                statusMessage = "مدل آفلاین Gemma 4 E2B-it (حدود ۲.۵۹ گیگابایت) هنوز دانلود نشده است."
            )
        }
    }

    private data class ParsedContentRange(
        val start: Long,
        val end: Long,
        val total: Long?
    )

    private fun parsePartialContentRange(header: String?): ParsedContentRange? {
        if (header.isNullOrBlank()) return null
        val match = Regex("""^bytes\s+(\d+)-(\d+)/(\d+|\*)$""", RegexOption.IGNORE_CASE)
            .matchEntire(header.trim()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        if (end < start) return null
        val totalStr = match.groupValues[3]
        val total = if (totalStr == "*") null else totalStr.toLongOrNull()
        if (total != null && total <= end) return null
        return ParsedContentRange(start = start, end = end, total = total)
    }

    private fun parseUnsatisfiedRangeTotal(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val match = Regex("""^bytes\s+\*/(\d+)$""", RegexOption.IGNORE_CASE)
            .matchEntire(header.trim()) ?: return null
        return match.groupValues[1].toLongOrNull()
    }

    private fun inspectRedirectChain(response: Response): String {
        var hops = 0
        var cur: Response? = response.priorResponse
        val codes = mutableListOf<Int>()
        while (cur != null) {
            hops++
            codes.add(cur.code)
            cur = cur.priorResponse
        }
        val finalHost = SecretRedactor.sanitizeUrlForLog(response.request.url.toString())
            .substringAfter("://", "")
            .substringBefore('/')
        return if (hops > 0) {
            "redirects=$hops (${codes.reversed().joinToString("->")}), finalHost=$finalHost"
        } else {
            "redirects=0, host=$finalHost"
        }
    }

    private fun recordDebugDiagnostic(
        stage: DownloadStage,
        httpCode: Int?,
        throwable: Throwable?,
        downloadedBytes: Long,
        detail: String?
    ): String? {
        if (!debugLoggingEnabled) return null
        val safeUrl = SecretRedactor.sanitizeUrlForLog(modelUrl)
        val exType = throwable?.javaClass?.simpleName ?: "None"
        val partExists = partFile.exists()
        val partLen = if (partExists) partFile.length() else 0L
        val safeDetail = SecretRedactor.redact(detail)
        val line = buildString {
            append("stage=").append(stage.label)
            append(" | http=").append(httpCode ?: "-")
            append(" | ex=").append(exType)
            append(" | rx=").append(downloadedBytes)
            append(" | part=").append(if (partExists) "${partLen}B" else "absent")
            append(" | url=").append(safeUrl)
            if (safeDetail.isNotBlank()) {
                append(" | detail=").append(safeDetail)
            }
        }
        runCatching {
            if (throwable != null) {
                Log.e(TAG, line, throwable)
            } else {
                Log.w(TAG, line)
            }
        }
        return line
    }

    private fun isLoopbackHttpUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.startsWith("http://127.0.0.1") ||
            lower.startsWith("http://localhost") ||
            lower.startsWith("http://[::1]")
    }

    private fun computePercent(downloaded: Long, total: Long): Int {
        if (total <= 0L) return 0
        return ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
    }

    private fun ensureFilesDirExists() {
        val dir = context.filesDir
        if (!dir.exists()) dir.mkdirs()
    }

    private fun deletePartialFiles() {
        runCatching { if (partFile.exists()) partFile.delete() }
        runCatching { if (metaFile.exists()) metaFile.delete() }
    }

    /**
     * Returns available bytes in [Context.getFilesDir], or -1L if storage space could not be queried.
     */
    private fun queryAvailableBytes(): Long {
        storageSpaceProvider?.let { return it().coerceAtLeast(0L) }
        return runCatching {
            val dir = context.filesDir
            if (!dir.exists()) dir.mkdirs()
            StatFs(dir.absolutePath).availableBytes.coerceAtLeast(0L)
        }.getOrElse {
            runCatching { context.filesDir.usableSpace.coerceAtLeast(0L) }.getOrDefault(-1L)
        }
    }

    private fun cleanupLegacyArtifactsIfPresent() {
        runCatching {
            val dir = context.filesDir
            LEGACY_MODEL_FILES.forEach { legacyName ->
                if (legacyName != MODEL_FILE_NAME && legacyName != PART_FILE_NAME && legacyName != META_FILE_NAME) {
                    val f = File(dir, legacyName)
                    if (f.exists() && f.isFile) {
                        f.delete()
                    }
                }
            }
        }
    }

    private data class DownloadMeta(
        val totalBytes: Long,
        val sha256Hex: String?,
        val modelSourceFile: String? = null
    )

    private fun writeMeta(totalBytes: Long, sha256Hex: String?) {
        runCatching {
            ensureFilesDirExists()
            val json = JSONObject().apply {
                put("totalBytes", totalBytes)
                put("modelVersion", MODEL_NAME)
                put("modelSourceFile", MODEL_SOURCE_FILE)
                if (!sha256Hex.isNullOrBlank()) put("sha256", sha256Hex)
            }
            metaFile.writeText(json.toString())
        }
    }

    private fun readMeta(): DownloadMeta? {
        if (!metaFile.exists()) return null
        return runCatching {
            val json = JSONObject(metaFile.readText())
            DownloadMeta(
                totalBytes = json.optLong("totalBytes", 0L),
                sha256Hex = json.optString("sha256", "").takeIf { it.isNotBlank() },
                modelSourceFile = json.optString("modelSourceFile", "").takeIf { it.isNotBlank() }
            )
        }.getOrNull()
    }

    private fun mapDownloadExceptionToPersian(throwable: Throwable, stage: DownloadStage): String {
        if (throwable is IncompleteModelException) {
            return throwable.message ?: "فایل ناقص است."
        }
        val msg = SecretRedactor.redact(throwable.message).lowercase()
        return when {
            msg.contains("enospc") || msg.contains("no space left") ->
                "فضای ذخیره‌سازی گوشی کافی نیست."
            throwable is UnknownHostException ||
                throwable is ConnectException ||
                throwable is NoRouteToHostException ||
                msg.contains("unable to resolve host") ||
                msg.contains("failed to connect") ->
                "اتصال به سرور برقرار نشد. اینترنت دستگاه را بررسی کرده و ادامه دانلود را بزنید."
            throwable is SocketTimeoutException || msg.contains("timeout") || msg.contains("timed out") ->
                "زمان انتظار اتصال به سرور به پایان رسید (Timeout). فایل موقت حفظ شده و می‌توانید ادامه دانلود را بزنید."
            throwable is SSLException ->
                "خطای امنیت اتصال (SSL/TLS) هنگام برقراری ارتباط با سرور رخ داد."
            throwable is ProtocolException && msg.contains("too many follow-up") ->
                "تغییر مسیر سرور (Redirect) بیش از حد مجاز تکرار شد و متوقف گردید."
            stage == DownloadStage.STREAMING &&
                (throwable is EOFException || throwable is SocketException || throwable is InterruptedIOException || throwable is IOException) ->
                "ارتباط هنگام دانلود قطع شد. فایل موقت حفظ شده و می‌توانید ادامه دانلود را بزنید."
            throwable is EOFException || throwable is SocketException || throwable is InterruptedIOException ->
                "ارتباط هنگام دانلود قطع شد. فایل موقت حفظ شده و می‌توانید ادامه دانلود را بزنید."
            throwable is ProtocolException ->
                "خطای پروتکل ارتباطی با سرور رخ داد: ${SecretRedactor.redact(throwable.message)}"
            throwable.javaClass.name == "android.os.NetworkOnMainThreadException" ->
                "خطای داخلی اجرای شبکه در رشته اصلی؛ لطفاً برنامه را به‌روزرسانی کنید."
            throwable is IOException && !throwable.message.isNullOrBlank() ->
                "ارتباط هنگام دانلود قطع شد (${SecretRedactor.redact(throwable.message)})."
            else ->
                "خطا در دریافت فایل مدل: ${SecretRedactor.redact(throwable.localizedMessage ?: throwable.javaClass.simpleName)}"
        }
    }

    private class DownloadPausedException : IOException("Paused")
    private class DownloadCancelledException : IOException("Cancelled")
    private class IncompleteModelException(message: String) : IOException(message)
}
