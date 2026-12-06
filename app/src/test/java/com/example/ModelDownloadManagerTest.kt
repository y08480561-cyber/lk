package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.example.domain.assistant.LocalLLMEngine
import com.example.domain.assistant.ModelDownloadManager
import com.example.domain.assistant.ModelDownloadSnapshot
import com.example.domain.assistant.OfflineAiSetupStatus
import com.example.features.assistant.OfflineAiSetupScreen
import com.example.presentation.LocalModelTestResult
import com.example.ui.theme.PlanYarTheme
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.BufferedSource
import okio.buffer
import okio.source
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ModelDownloadManagerTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var engine: LocalLLMEngine

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        cleanupModelFiles()
        engine = LocalLLMEngine(context, minValidSizeBytes = 256L)
    }

    @After
    fun tearDown() {
        engine.close()
        cleanupModelFiles()
    }

    private fun cleanupModelFiles() {
        File(context.filesDir, ModelDownloadManager.MODEL_FILE_NAME).delete()
        File(context.filesDir, ModelDownloadManager.PART_FILE_NAME).delete()
        File(context.filesDir, ModelDownloadManager.META_FILE_NAME).delete()
        File(context.filesDir, "model.litertlm").delete()
        File(context.filesDir, "model.litertlm.part").delete()
        File(context.filesDir, "model.litertlm.meta").delete()
    }

    private fun sha256(bytes: ByteArray): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }

    private fun createClient(handler: (okhttp3.Request) -> Response): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()
    }

    @Test
    fun freshDownload_streamsAtomicallyPromotesVerifiesSha256_andCleansPart() = runTest {
        val payload = ByteArray(4096) { i -> ((i * 31 + 7) and 0xFF).toByte() }
        val expectedHash = sha256(payload)

        val client = createClient { req ->
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(payload.toResponseBody("application/octet-stream".toMediaType()))
                .build()
        }

        val manager = ModelDownloadManager(
            context = context,
            localLLMEngine = engine,
            httpClient = client,
            minValidSizeBytes = 512L,
            expectedSha256 = expectedHash,
            diskSpaceBufferBytes = 512L,
            storageSpaceProvider = { 10L * 1024L * 1024L }
        )

        val snap = manager.startOrResumeDownload()

        // Binary promotion + SHA-256 verification succeeded before native LiteRT-LM load
        assertTrue(manager.modelFile.exists())
        assertFalse(manager.partFile.exists())
        assertArrayEquals(payload, manager.modelFile.readBytes())
        assertEquals(expectedHash, snap.sha256Hex)
        assertEquals(payload.size.toLong(), snap.downloadedBytes)
    }

    @Test
    fun resumeDownload_usesRangeHeaderAndAppendsHttp206ToExistingPart() = runTest {
        val fullPayload = ByteArray(4096) { i -> ((i * 17 + 3) and 0xFF).toByte() }
        val expectedHash = sha256(fullPayload)
        val splitPoint = 1536
        managerWritePart(fullPayload.copyOfRange(0, splitPoint), fullPayload.size.toLong())

        var capturedRangeHeader: String? = null
        val client = createClient { req ->
            capturedRangeHeader = req.header("Range")
            val slice = fullPayload.copyOfRange(splitPoint, fullPayload.size)
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(206)
                .message("Partial Content")
                .header("Content-Range", "bytes $splitPoint-${fullPayload.size - 1}/${fullPayload.size}")
                .body(slice.toResponseBody("application/octet-stream".toMediaType()))
                .build()
        }

        val manager = ModelDownloadManager(
            context = context,
            localLLMEngine = engine,
            httpClient = client,
            minValidSizeBytes = 512L,
            expectedSha256 = expectedHash,
            diskSpaceBufferBytes = 512L,
            storageSpaceProvider = { 10L * 1024L * 1024L }
        )

        assertEquals(OfflineAiSetupStatus.PAUSED, manager.refreshStateSnapshot().status)
        val snap = manager.startOrResumeDownload()

        assertEquals("bytes=$splitPoint-", capturedRangeHeader)
        assertTrue(manager.modelFile.exists())
        assertFalse(manager.partFile.exists())
        assertArrayEquals(fullPayload, manager.modelFile.readBytes())
        assertEquals(expectedHash, snap.sha256Hex)
    }

    @Test
    fun auth401And403_promptsForToken_andNeverPersistsTokenOnDisk() = runTest {
        val payload = ByteArray(2048) { 0x5A }
        val secretToken = "hf_test_ephemeral_token_987654"
        var observedAuthHeader: String? = null

        val client = createClient { req ->
            val auth = req.header("Authorization")
            if (auth == null) {
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(401)
                    .message("Unauthorized")
                    .body("Unauthorized".toResponseBody("text/plain".toMediaType()))
                    .build()
            } else {
                observedAuthHeader = auth
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            }
        }

        val manager = ModelDownloadManager(
            context = context,
            localLLMEngine = engine,
            httpClient = client,
            minValidSizeBytes = 512L,
            diskSpaceBufferBytes = 512L,
            storageSpaceProvider = { 10L * 1024L * 1024L }
        )

        val unauthSnap = manager.startOrResumeDownload()
        assertEquals(OfflineAiSetupStatus.FAILED, unauthSnap.status)
        assertEquals(401, unauthSnap.errorCode)
        assertTrue(unauthSnap.requiresAuthToken)

        manager.startOrResumeDownload(optionalBearerToken = secretToken)
        assertEquals("Bearer $secretToken", observedAuthHeader)
        assertTrue(manager.modelFile.exists())

        // Verify token was NEVER persisted in filesDir, meta file, or SharedPreferences
        context.filesDir.walkTopDown().filter { it.isFile }.forEach { f ->
            val text = runCatching { f.readText() }.getOrDefault("")
            assertFalse("Token leaked in ${f.name}", text.contains(secretToken))
        }
        val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
        if (prefsDir.exists()) {
            prefsDir.walkTopDown().filter { it.isFile }.forEach { f ->
                assertFalse("Token leaked in ${f.name}", f.readText().contains(secretToken))
            }
        }
    }

    @Test
    fun http404_429_timeout_htmlBody_andShaMismatch_areHandledSafely() = runTest {
        // 1. 404
        val mgr404 = ModelDownloadManager(
            context, engine,
            httpClient = createClient { req ->
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(404).message("Not Found")
                    .body("Not Found".toResponseBody("text/plain".toMediaType())).build()
            },
            minValidSizeBytes = 256L, diskSpaceBufferBytes = 256L, storageSpaceProvider = { 10_000_000L }
        )
        val s404 = mgr404.startOrResumeDownload()
        assertEquals(OfflineAiSetupStatus.FAILED, s404.status)
        assertEquals(404, s404.errorCode)

        // 2. 429
        val mgr429 = ModelDownloadManager(
            context, engine,
            httpClient = createClient { req ->
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(429).message("Too Many Requests")
                    .body("Rate limit".toResponseBody("text/plain".toMediaType())).build()
            },
            minValidSizeBytes = 256L, diskSpaceBufferBytes = 256L, storageSpaceProvider = { 10_000_000L }
        )
        val s429 = mgr429.startOrResumeDownload()
        assertEquals(OfflineAiSetupStatus.FAILED, s429.status)
        assertEquals(429, s429.errorCode)

        // 3. SocketTimeoutException
        val mgrTimeout = ModelDownloadManager(
            context, engine,
            httpClient = createClient { throw SocketTimeoutException("read timed out") },
            minValidSizeBytes = 256L, diskSpaceBufferBytes = 256L, storageSpaceProvider = { 10_000_000L }
        )
        val sTimeout = mgrTimeout.startOrResumeDownload()
        assertEquals(OfflineAiSetupStatus.FAILED, sTimeout.status)
        assertTrue(sTimeout.statusMessage.contains("Timeout"))

        // 4. HTML error disguised as HTTP 200
        val htmlBytes = ("<!DOCTYPE html><html><body>Error</body></html>" + " ".repeat(600)).toByteArray()
        val mgrHtml = ModelDownloadManager(
            context, engine,
            httpClient = createClient { req ->
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(htmlBytes.toResponseBody("text/html".toMediaType())).build()
            },
            minValidSizeBytes = 256L, diskSpaceBufferBytes = 256L, storageSpaceProvider = { 10_000_000L }
        )
        val sHtml = mgrHtml.startOrResumeDownload()
        assertEquals(OfflineAiSetupStatus.FAILED, sHtml.status)
        assertFalse(mgrHtml.modelFile.exists())

        // 5. SHA-256 mismatch
        val binary = ByteArray(1024) { 0x22 }
        val mgrSha = ModelDownloadManager(
            context, engine,
            httpClient = createClient { req ->
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(binary.toResponseBody("application/octet-stream".toMediaType())).build()
            },
            minValidSizeBytes = 256L,
            expectedSha256 = "0".repeat(64),
            diskSpaceBufferBytes = 256L,
            storageSpaceProvider = { 10_000_000L }
        )
        val sSha = mgrSha.startOrResumeDownload()
        assertEquals(OfflineAiSetupStatus.FAILED, sSha.status)
        assertTrue(sSha.statusMessage.contains("SHA-256"))
        assertFalse(mgrSha.modelFile.exists())
    }

    @Test
    fun lowStorageSpace_blocksDownloadBeforeNetworkRequest() = runTest {
        var networkCalled = false
        val mgr = ModelDownloadManager(
            context, engine,
            httpClient = createClient {
                networkCalled = true
                throw AssertionError("Should not touch network when storage is insufficient")
            },
            minValidSizeBytes = 100L * 1024L * 1024L,
            diskSpaceBufferBytes = 64L * 1024L * 1024L,
            storageSpaceProvider = { 10L * 1024L * 1024L }
        )

        val snap = mgr.startOrResumeDownload()
        assertFalse(networkCalled)
        assertEquals(OfflineAiSetupStatus.FAILED, snap.status)
        assertTrue(snap.statusMessage.contains("فضای ذخیره‌سازی"))
    }

    @Test
    fun cancelAndDelete_cleanUpAllModelArtifacts() = runTest {
        val payload = ByteArray(2048) { 0x11 }
        val mgr = ModelDownloadManager(
            context, engine,
            httpClient = createClient { req ->
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(payload.toResponseBody("application/octet-stream".toMediaType())).build()
            },
            minValidSizeBytes = 256L, diskSpaceBufferBytes = 256L, storageSpaceProvider = { 10_000_000L }
        )
        mgr.startOrResumeDownload()
        assertTrue(mgr.modelFile.exists())

        val deleted = mgr.deleteDownloadedModel()
        assertEquals(OfflineAiSetupStatus.NOT_DOWNLOADED, deleted.status)
        assertFalse(mgr.modelFile.exists())
        assertFalse(mgr.partFile.exists())
        assertFalse(mgr.metaFile.exists())
    }

    @Test
    fun concurrentStartDownload_neverTriggersDuplicateParallelDownloads() = runTest {
        val calls = AtomicInteger(0)
        val payload = ByteArray(2048) { 0x33 }
        val mgr = ModelDownloadManager(
            context, engine,
            httpClient = createClient { req ->
                calls.incrementAndGet()
                Thread.sleep(60)
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(payload.toResponseBody("application/octet-stream".toMediaType())).build()
            },
            minValidSizeBytes = 256L, diskSpaceBufferBytes = 256L, storageSpaceProvider = { 10_000_000L }
        )

        val jobs = listOf(
            async { mgr.startOrResumeDownload() },
            async { mgr.startOrResumeDownload() }
        )
        jobs.awaitAll()
        assertEquals(1, calls.get())
        assertTrue(mgr.modelFile.exists())
    }

    @Test
    fun offlineAiSetupScreen_rendersStatusesControlsAndTestResult() {
        var downloadClicks = 0
        var testClicks = 0
        val currentSnapshot = androidx.compose.runtime.mutableStateOf(
            ModelDownloadSnapshot(
                status = OfflineAiSetupStatus.PAUSED,
                progressPercent = 45,
                downloadedBytes = 225L * 1024L * 1024L,
                totalBytes = 500L * 1024L * 1024L,
                availableDiskBytes = 4096L * 1024L * 1024L,
                statusMessage = "دانلود متوقف شد؛ از همین نقطه قابل ادامه است."
            )
        )
        val testRes = androidx.compose.runtime.mutableStateOf<LocalModelTestResult?>(null)

        composeTestRule.setContent {
            PlanYarTheme {
                OfflineAiSetupScreen(
                    snapshot = currentSnapshot.value,
                    isTestingModel = false,
                    testResult = testRes.value,
                    onRefreshState = {},
                    onStartOrResumeDownload = { downloadClicks++ },
                    onPauseDownload = {},
                    onCancelDownload = {},
                    onPrepareEngine = {},
                    onDeleteModel = {},
                    onRunLocalTest = { testClicks++ },
                    onBack = {}
                )
            }
        }

        composeTestRule.onNodeWithTag("offline_ai_list")
            .performScrollToNode(hasTestTag("offline_ai_status_title"))
        composeTestRule.onNodeWithTag("offline_ai_status_title").assertIsDisplayed()
        composeTestRule.onNodeWithTag("offline_ai_list")
            .performScrollToNode(hasTestTag("offline_ai_download_button"))
        composeTestRule.onNodeWithTag("offline_ai_download_button").assertIsDisplayed()
        composeTestRule.onNodeWithText("ادامه دانلود مدل").assertIsDisplayed()
        composeTestRule.onNodeWithTag("offline_ai_download_button").performClick()
        assertEquals(1, downloadClicks)
        composeTestRule.onNodeWithTag("offline_ai_list")
            .performScrollToNode(hasTestTag("offline_ai_test_button"))
        composeTestRule.onNodeWithTag("offline_ai_test_button").assertIsNotEnabled()

        composeTestRule.runOnIdle {
            currentSnapshot.value = ModelDownloadSnapshot(
                status = OfflineAiSetupStatus.READY,
                progressPercent = 100,
                downloadedBytes = 520L * 1024L * 1024L,
                totalBytes = 520L * 1024L * 1024L,
                availableDiskBytes = 3500L * 1024L * 1024L,
                activeBackendLabel = "CPU (4 threads)",
                statusMessage = "مدل آفلاین Gemma 4 E2B-it آماده اجراست."
            )
            testRes.value = LocalModelTestResult(
                isSuccess = true,
                prompt = "سلام",
                responseText = "سلام! من دستیار آفلاین شما هستم.",
                latencyMs = 420L,
                backendUsed = "CPU (4 threads)"
            )
        }

        composeTestRule.onNodeWithTag("offline_ai_list")
            .performScrollToNode(hasTestTag("offline_ai_delete_button"))
        composeTestRule.onNodeWithTag("offline_ai_delete_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("offline_ai_list")
            .performScrollToNode(hasTestTag("offline_ai_test_button"))
        composeTestRule.onNodeWithTag("offline_ai_test_button").assertIsEnabled()
        composeTestRule.onNodeWithTag("offline_ai_test_button").performClick()
        assertEquals(1, testClicks)
        composeTestRule.onNodeWithTag("offline_ai_list")
            .performScrollToNode(hasTestTag("offline_ai_test_result"))
        composeTestRule.onNodeWithTag("offline_ai_test_result").assertIsDisplayed()
    }

    @Test
    fun startOrResumeDownload_executesNetworkOffMainThread_evenWhenCalledFromMainThread() = runTest {
        val payload = ByteArray(1024) { 0x44 }
        val executedOnMainThread = AtomicReference<Boolean?>(null)
        val mainThread = Looper.getMainLooper().thread

        val manager = ModelDownloadManager(
            context = context,
            localLLMEngine = engine,
            httpClient = createClient { req ->
                executedOnMainThread.set(Thread.currentThread() == mainThread)
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            },
            minValidSizeBytes = 256L,
            diskSpaceBufferBytes = 256L,
            storageSpaceProvider = { 10_000_000L }
        )

        withContext(Dispatchers.Main.immediate) {
            manager.startOrResumeDownload()
        }

        assertEquals(false, executedOnMainThread.get())
        assertTrue(manager.modelFile.exists())
    }

    @Test
    fun redirect302And307_followsToSignedCdn_andUsesCanonicalUrlOnResume() {
        val fullPayload = ByteArray(3072) { i -> ((i * 13 + 5) and 0xFF).toByte() }
        val expectedHash = sha256(fullPayload)
        val splitPoint = 1024
        val canonicalPathsSeen = mutableListOf<String>()
        val cdnSignedSecret = "cdn_temp_sig_xyz789"

        ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            val serverThread = thread(start = true) {
                var requestCount = 0
                while (requestCount < 4) {
                    val socket = runCatching { server.accept() }.getOrNull() ?: break
                    requestCount++
                    socket.use { sock ->
                        val reader = sock.getInputStream().bufferedReader(Charsets.UTF_8)
                        val requestLine = reader.readLine() ?: return@use
                        val headers = mutableMapOf<String, String>()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            val idx = line.indexOf(':')
                            if (idx > 0) {
                                headers[line.substring(0, idx).trim().lowercase()] =
                                    line.substring(idx + 1).trim()
                            }
                        }
                        val path = requestLine.split(" ").getOrNull(1).orEmpty()
                        val out = sock.getOutputStream()

                        when {
                            path == "/resolve/main/gemma-4-E2B-it.litertlm" -> {
                                canonicalPathsSeen.add(path)
                                val redirectCode = if (canonicalPathsSeen.size == 1) 302 else 307
                                val location = "http://127.0.0.1:$port/cdn/blob?X-Amz-Signature=$cdnSignedSecret"
                                val respHeaders = "HTTP/1.1 $redirectCode Redirect\r\n" +
                                    "Location: $location\r\n" +
                                    "Content-Length: 0\r\n" +
                                    "Connection: close\r\n\r\n"
                                out.write(respHeaders.toByteArray(Charsets.US_ASCII))
                            }
                            path.startsWith("/cdn/blob") -> {
                                val rangeHeader = headers["range"]
                                if (rangeHeader == null) {
                                    // Send partial slice then close unexpectedly to simulate mid-stream drop
                                    val firstChunk = fullPayload.copyOfRange(0, splitPoint)
                                    val respHeaders = "HTTP/1.1 200 OK\r\n" +
                                        "Content-Type: application/octet-stream\r\n" +
                                        "Content-Length: ${fullPayload.size}\r\n" +
                                        "Connection: close\r\n\r\n"
                                    out.write(respHeaders.toByteArray(Charsets.US_ASCII))
                                    out.write(firstChunk)
                                    out.flush()
                                } else {
                                    val slice = fullPayload.copyOfRange(splitPoint, fullPayload.size)
                                    val respHeaders = "HTTP/1.1 206 Partial Content\r\n" +
                                        "Content-Type: application/octet-stream\r\n" +
                                        "Content-Range: bytes $splitPoint-${fullPayload.size - 1}/${fullPayload.size}\r\n" +
                                        "Content-Length: ${slice.size}\r\n" +
                                        "Connection: close\r\n\r\n"
                                    out.write(respHeaders.toByteArray(Charsets.US_ASCII))
                                    out.write(slice)
                                    out.flush()
                                }
                            }
                        }
                    }
                }
            }

            kotlinx.coroutines.runBlocking {
                val manager = ModelDownloadManager(
                    context = context,
                    localLLMEngine = engine,
                    httpClient = ModelDownloadManager.defaultDownloadClient(),
                    modelUrl = "http://127.0.0.1:$port/resolve/main/gemma-4-E2B-it.litertlm",
                    minValidSizeBytes = 512L,
                    expectedSha256 = expectedHash,
                    diskSpaceBufferBytes = 512L,
                    storageSpaceProvider = { 10_000_000L }
                )

                val firstAttempt = manager.startOrResumeDownload()
                assertEquals(OfflineAiSetupStatus.FAILED, firstAttempt.status)
                assertTrue(manager.partFile.exists())
                assertEquals(splitPoint.toLong(), manager.partFile.length())
                // Temporary CDN signature must NEVER appear in debug diagnostic or meta
                assertFalse(firstAttempt.debugDiagnostic.orEmpty().contains(cdnSignedSecret))
                assertFalse(manager.metaFile.readText().contains(cdnSignedSecret))

                val resumedAttempt = manager.startOrResumeDownload()
                assertEquals(2, canonicalPathsSeen.size)
                assertTrue(manager.modelFile.exists())
                assertArrayEquals(fullPayload, manager.modelFile.readBytes())
                assertEquals(expectedHash, resumedAttempt.sha256Hex)
            }
            serverThread.join(2000)
        }
    }

    @Test
    fun resumeReceivingHttp200_overwritesFromByteZeroWithoutAppending() = runTest {
        val oldStalePrefix = ByteArray(1200) { 0x09 }
        val freshFullPayload = ByteArray(2048) { i -> ((i + 11) and 0xFF).toByte() }
        val expectedHash = sha256(freshFullPayload)
        managerWritePart(oldStalePrefix, freshFullPayload.size.toLong())

        var capturedRange: String? = null
        val manager = ModelDownloadManager(
            context = context,
            localLLMEngine = engine,
            httpClient = createClient { req ->
                capturedRange = req.header("Range")
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(freshFullPayload.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            },
            minValidSizeBytes = 512L,
            expectedSha256 = expectedHash,
            diskSpaceBufferBytes = 512L,
            storageSpaceProvider = { 10_000_000L }
        )

        val snap = manager.startOrResumeDownload()
        assertEquals("bytes=${oldStalePrefix.size}-", capturedRange)
        assertTrue(manager.modelFile.exists())
        assertEquals(freshFullPayload.size.toLong(), manager.modelFile.length())
        assertArrayEquals(freshFullPayload, manager.modelFile.readBytes())
        assertEquals(expectedHash, snap.sha256Hex)
    }

    @Test
    fun http206WithMismatchedContentRange_refusesToAppendToPartialFile() = runTest {
        val originalPart = ByteArray(1024) { 0x1A }
        managerWritePart(originalPart, 4096L)

        val manager = ModelDownloadManager(
            context = context,
            localLLMEngine = engine,
            httpClient = createClient { req ->
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("Partial Content")
                    // Mismatched start offset (0 instead of 1024)
                    .header("Content-Range", "bytes 0-511/4096")
                    .body(ByteArray(512) { 0x7F }.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            },
            minValidSizeBytes = 512L,
            diskSpaceBufferBytes = 512L,
            storageSpaceProvider = { 10_000_000L },
            debugLoggingEnabled = true
        )

        val snap = manager.startOrResumeDownload()
        assertEquals(OfflineAiSetupStatus.FAILED, snap.status)
        assertEquals(206, snap.errorCode)
        assertFalse(manager.modelFile.exists())
        // Crucially: partial file must remain untouched and NOT corrupted by wrong append
        assertTrue(manager.partFile.exists())
        assertArrayEquals(originalPart, manager.partFile.readBytes())
        assertTrue(snap.debugDiagnostic.orEmpty().contains("RANGE_VALIDATION"))
    }

    @Test
    fun http416_resetsStalePartialAndRestartsFromZero_andHandles403_408_429_503() = runTest {
        val stalePart = ByteArray(9999) { 0x77 }
        val cleanPayload = ByteArray(2048) { 0x2B }
        val expectedHash = sha256(cleanPayload)
        managerWritePart(stalePart, 9999L)

        var callNum = 0
        val mgr416 = ModelDownloadManager(
            context = context,
            localLLMEngine = engine,
            httpClient = createClient { req ->
                callNum++
                if (callNum == 1) {
                    assertNotNull(req.header("Range"))
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(416)
                        .message("Range Not Satisfiable")
                        .header("Content-Range", "bytes */2048")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()
                } else {
                    assertEquals(null, req.header("Range"))
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(cleanPayload.toResponseBody("application/octet-stream".toMediaType()))
                        .build()
                }
            },
            minValidSizeBytes = 512L,
            expectedSha256 = expectedHash,
            diskSpaceBufferBytes = 512L,
            storageSpaceProvider = { 10_000_000L }
        )
        mgr416.startOrResumeDownload()
        assertEquals(2, callNum)
        assertTrue(mgr416.modelFile.exists())
        assertArrayEquals(cleanPayload, mgr416.modelFile.readBytes())
        mgr416.deleteDownloadedModel()

        // 403 License / Auth required
        val mgr403 = ModelDownloadManager(
            context, engine,
            httpClient = createClient { req ->
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(403).message("Forbidden")
                    .body("Accept license".toResponseBody("text/plain".toMediaType())).build()
            },
            minValidSizeBytes = 256L, diskSpaceBufferBytes = 256L, storageSpaceProvider = { 10_000_000L },
            debugLoggingEnabled = true
        )
        val s403 = mgr403.startOrResumeDownload()
        assertEquals(OfflineAiSetupStatus.FAILED, s403.status)
        assertEquals(403, s403.errorCode)
        assertTrue(s403.requiresAuthToken)
        assertTrue(s403.statusMessage.contains("مجوز"))
        assertTrue(s403.debugDiagnostic.orEmpty().contains("http=403"))

        // 408 Request Timeout
        val mgr408 = ModelDownloadManager(
            context, engine,
            httpClient = createClient { req ->
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(408).message("Request Timeout")
                    .body("Timeout".toResponseBody("text/plain".toMediaType())).build()
            },
            minValidSizeBytes = 256L, diskSpaceBufferBytes = 256L, storageSpaceProvider = { 10_000_000L }
        )
        val s408 = mgr408.startOrResumeDownload()
        assertEquals(OfflineAiSetupStatus.FAILED, s408.status)
        assertEquals(408, s408.errorCode)

        // 503 Server Error
        val mgr503 = ModelDownloadManager(
            context, engine,
            httpClient = createClient { req ->
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(503).message("Service Unavailable")
                    .body("Upstream unavailable".toResponseBody("text/plain".toMediaType())).build()
            },
            minValidSizeBytes = 256L, diskSpaceBufferBytes = 256L, storageSpaceProvider = { 10_000_000L }
        )
        val s503 = mgr503.startOrResumeDownload()
        assertEquals(OfflineAiSetupStatus.FAILED, s503.status)
        assertEquals(503, s503.errorCode)
    }

    @Test
    fun midStreamDisconnect_keepsPartialFileForResume_andReportsExactReason() = runTest {
        val firstBytes = ByteArray(700) { 0x6C }
        val failingStream = object : InputStream() {
            private var pos = 0
            override fun read(): Int {
                if (pos < firstBytes.size) return firstBytes[pos++].toInt() and 0xFF
                throw EOFException("Unexpected end of stream")
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (pos < firstBytes.size) {
                    val toCopy = minOf(len, firstBytes.size - pos)
                    System.arraycopy(firstBytes, pos, b, off, toCopy)
                    pos += toCopy
                    return toCopy
                }
                throw EOFException("Unexpected end of stream")
            }
        }

        val manager = ModelDownloadManager(
            context = context,
            localLLMEngine = engine,
            httpClient = createClient { req ->
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        object : okhttp3.ResponseBody() {
                            override fun contentType() = "application/octet-stream".toMediaType()
                            override fun contentLength() = 4096L
                            override fun source(): BufferedSource = failingStream.source().buffer()
                        }
                    )
                    .build()
            },
            minValidSizeBytes = 512L,
            diskSpaceBufferBytes = 512L,
            storageSpaceProvider = { 10_000_000L },
            debugLoggingEnabled = true
        )

        val snap = manager.startOrResumeDownload()
        assertEquals(OfflineAiSetupStatus.FAILED, snap.status)
        assertTrue(snap.statusMessage.contains("ارتباط هنگام دانلود قطع شد"))
        assertTrue(manager.partFile.exists())
        assertEquals(firstBytes.size.toLong(), manager.partFile.length())
        assertTrue(snap.debugDiagnostic.orEmpty().contains("STAGE=STREAMING", ignoreCase = true))
        assertTrue(snap.debugDiagnostic.orEmpty().contains("ex=EOFException"))
    }

    @Test
    fun completeModelAlreadyPresent_neverReDownloadsFromNetwork() = runTest {
        val existingModelBytes = ByteArray(2048) { 0x55 }
        val modelTarget = File(context.filesDir, ModelDownloadManager.MODEL_FILE_NAME)
        modelTarget.writeBytes(existingModelBytes)
        File(context.filesDir, ModelDownloadManager.META_FILE_NAME)
            .writeText("""{"totalBytes":${existingModelBytes.size}}""")

        var networkCalled = false
        val manager = ModelDownloadManager(
            context = context,
            localLLMEngine = engine,
            httpClient = createClient {
                networkCalled = true
                throw AssertionError("Network must NOT be called when complete model exists")
            },
            minValidSizeBytes = 512L,
            diskSpaceBufferBytes = 512L,
            storageSpaceProvider = { 10_000_000L }
        )

        manager.startOrResumeDownload()
        assertFalse(networkCalled)
        assertArrayEquals(existingModelBytes, manager.modelFile.readBytes())
    }

    @Test
    fun init_cleansUpLegacyGemma3ModelArtifacts() {
        val legacyModel = File(context.filesDir, "model.litertlm").apply { writeBytes(ByteArray(128)) }
        val legacyPart = File(context.filesDir, "model.litertlm.part").apply { writeBytes(ByteArray(64)) }
        val legacyMeta = File(context.filesDir, "model.litertlm.meta").apply { writeText("""{"totalBytes":500}""") }

        val manager = ModelDownloadManager(
            context = context,
            localLLMEngine = engine,
            httpClient = createClient { throw AssertionError("No network expected") }
        )

        assertFalse(legacyModel.exists())
        assertFalse(legacyPart.exists())
        assertFalse(legacyMeta.exists())
        assertEquals(OfflineAiSetupStatus.NOT_DOWNLOADED, manager.refreshStateSnapshot().status)
        assertEquals("gemma-4-E2B-it.litertlm", ModelDownloadManager.MODEL_SOURCE_FILE)
    }

    @Test
    fun defaultExpectedSizeAndStorageGuard_blocksDownloadWhenFreeSpaceUnderGemma4Requirement() = runTest {
        var networkCalled = false
        val mgr = ModelDownloadManager(
            context = context,
            localLLMEngine = engine,
            httpClient = createClient {
                networkCalled = true
                throw AssertionError("Network must NOT be touched when device lacks space for Gemma 4 (~2.59 GB)")
            },
            storageSpaceProvider = { 1_500L * 1024L * 1024L }
        )

        val snap = mgr.startOrResumeDownload()
        assertFalse(networkCalled)
        assertEquals(OfflineAiSetupStatus.FAILED, snap.status)
        assertTrue(snap.statusMessage.contains("فضای ذخیره‌سازی"))
    }

    private fun managerWritePart(bytes: ByteArray, totalBytes: Long) {
        val part = File(context.filesDir, ModelDownloadManager.PART_FILE_NAME)
        val meta = File(context.filesDir, ModelDownloadManager.META_FILE_NAME)
        part.writeBytes(bytes)
        meta.writeText("""{"totalBytes":$totalBytes}""")
    }
}
