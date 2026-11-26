package com.example

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.model.ApkRelease
import com.example.model.AppConfig
import com.example.ui.screens.ApkReleaseManagerCard
import com.example.ui.screens.AppUpdateDialog
import com.example.ui.viewmodel.ApkUploadProgressState
import com.example.util.ApkMetadataExtractor
import com.example.util.DownloadHelper
import com.example.util.GoogleDriveApkService
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ApkReleaseAndDriveTest {

    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun tearDown() {
        GoogleDriveApkService.disconnect()
        DownloadHelper.resetDownloadState()
    }

    private fun createSyntheticApkFile(dir: File, name: String, payloadSizeBytes: Int = 8192): File {
        val file = File(dir, name)
        val bytes = ByteArray(payloadSizeBytes) { (it % 251).toByte() }
        // Standard ZIP / APK local file header magic bytes ("PK\x03\x04")
        bytes[0] = 0x50
        bytes[1] = 0x4B
        bytes[2] = 0x03
        bytes[3] = 0x04
        FileOutputStream(file).use { it.write(bytes) }
        return file
    }

    @Test
    fun apkMetadataExtractor_validatesZipSignature_sanitizesPath_computesSha256_andExtractsVersionAndBuildCode() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // 1. Reject non-APK plain text file
        val badFile = File(context.cacheDir, "fake_update.apk")
        badFile.writeText("<html>not an apk</html>")
        assertFalse(ApkMetadataExtractor.hasZipMagicHeader(badFile))
        var threwForBad = false
        try {
            ApkMetadataExtractor.inspectApkFile(context, badFile)
        } catch (_: IllegalArgumentException) {
            threwForBad = true
        }
        assertTrue("Non-ZIP file must be rejected as invalid APK", threwForBad)
        badFile.delete()

        // 2. Sanitize path-traversal filenames cleanly
        val sanitized = ApkMetadataExtractor.sanitizeFileName("../../evil/CityVoice v3.3.0 (final)")
        assertFalse(sanitized.contains(".."))
        assertFalse(sanitized.contains("/"))
        assertTrue(sanitized.endsWith(".apk"))

        // 3. Extract versionName, buildCode, size, and exact SHA-256 from valid ZIP/APK archive
        val validApk = createSyntheticApkFile(context.cacheDir, "CityVoice_v3.3.0_build42.apk", 16384)
        assertTrue(ApkMetadataExtractor.hasZipMagicHeader(validApk))
        val expectedSha = ApkMetadataExtractor.computeSha256(validApk)
        assertEquals(64, expectedSha.length)

        val meta = ApkMetadataExtractor.inspectApkFile(context, validApk)
        assertEquals("3.3.0", meta.versionName)
        assertEquals(42, meta.versionCode)
        assertEquals(16384L, meta.fileSizeBytes)
        assertEquals(expectedSha, meta.sha256Checksum)
        assertTrue(meta.isPackageMatch)

        ApkMetadataExtractor.cleanupStagedFile(validApk)
        assertFalse(validApk.exists())
    }

    @Test
    fun appConfig_updateDetection_prioritizesBuildCode_andHandlesRolloutRollbackAndSuspension() {
        val driveUrl = GoogleDriveApkService.buildDirectDownloadUrl("1DriveFileIdAbc123")
        val baseConfig = AppConfig(
            latestVersion = "3.2.15",
            latestVersionCode = 34,
            updateApkUrl = driveUrl,
            updateBroadcastActive = true,
            activeReleaseId = "rel_b34",
            isAppSuspended = false
        )

        // Same versionName (3.2.15) but higher cloud build code (34 > 33) -> update MUST trigger
        assertTrue(baseConfig.isUpdateReadyForUser(currentVersionName = "3.2.15", currentVersionCode = 33))

        // Already on build 34 -> no update needed
        assertFalse(baseConfig.isUpdateReadyForUser(currentVersionName = "3.2.15", currentVersionCode = 34))

        // Cloud build rolled back to older build 32 while user is on 33 -> do not nag user with downgrade
        val rolledBackOlder = baseConfig.copy(latestVersion = "3.2.14", latestVersionCode = 32)
        assertFalse(rolledBackOlder.isUpdateReadyForUser(currentVersionName = "3.2.15", currentVersionCode = 33))

        // Broadcast halted by emergency rollback -> immediately stops prompting all users
        val haltedConfig = baseConfig.copy(updateBroadcastActive = false)
        assertFalse(haltedConfig.isUpdateReadyForUser(currentVersionName = "3.2.15", currentVersionCode = 33))

        // App suspended -> maintenance screen takes precedence over update dialog
        val suspendedConfig = baseConfig.copy(isAppSuspended = true)
        assertFalse(suspendedConfig.isUpdateReadyForUser(currentVersionName = "3.2.15", currentVersionCode = 33))

        // Identity key distinguishes different builds cleanly
        val keyA = baseConfig.updateIdentityKey()
        val keyB = baseConfig.copy(latestVersionCode = 35, activeReleaseId = "rel_b35").updateIdentityKey()
        assertFalse("Update identity key must change between releases", keyA == keyB)
    }

    @Test
    fun apkRelease_jsonCacheRoundtrip_sortsByUploadTime_andNormalizesStatus() {
        val older = ApkRelease(
            id = "rel_1",
            versionName = "3.2.14",
            versionCode = 32,
            packageName = "com.aistudio.cityvoice.vnmzqa",
            fileName = "CityVoice_v3.2.14.apk",
            fileSizeBytes = 14_500_000L,
            sha256Checksum = "abcdef1234567890abcdef",
            driveFileId = "drv_old",
            downloadUrl = "https://drive.usercontent.google.com/download?id=drv_old&confirm=t&export=download",
            status = ApkRelease.STATUS_ARCHIVED,
            uploadedAtMillis = 1_760_000_000_000L
        )
        val newer = ApkRelease(
            id = "rel_2",
            versionName = "3.2.15",
            versionCode = 33,
            packageName = "com.aistudio.cityvoice.vnmzqa",
            fileName = "CityVoice_v3.2.15.apk",
            fileSizeBytes = 15_200_000L,
            sha256Checksum = "99887766554433221100ff",
            driveFileId = "drv_new",
            downloadUrl = "https://drive.usercontent.google.com/download?id=drv_new&confirm=t&export=download",
            status = ApkRelease.STATUS_STAGED,
            mandatory = true,
            uploadedAtMillis = 1_760_100_000_000L
        )

        val json = ApkRelease.listToJsonString(listOf(older, newer))
        val restored = ApkRelease.listFromJsonString(json)

        assertEquals(2, restored.size)
        assertEquals("rel_2", restored[0].id)
        assertTrue(restored[0].isStaged)
        assertTrue(restored[0].mandatory)
        assertEquals("rel_1", restored[1].id)
        assertTrue(restored[1].isArchived)
        assertTrue(restored[0].formattedSize().endsWith("MB"))
        assertEquals("998877665544...", restored[0].shortChecksum())
        assertEquals(ApkRelease.STATUS_STAGED, ApkRelease.normalizeStatus("UNKNOWN_STATE"))
    }

    @Test
    fun googleDriveApkService_endToEndResumableUpload_folderCreation_publicShare_delete_and401Reset() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val apkFile = createSyntheticApkFile(context.cacheDir, "CityVoice_v3.3.0_b35.apk", 32 * 1024)
        val expectedBytes = apkFile.readBytes()

        val receivedCalls = CopyOnWriteArrayList<String>()
        val uploadedPayload = AtomicReference<ByteArray>()
        val permissionBody = AtomicReference<String>()
        val initParents = AtomicReference<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        val baseUrl = "http://127.0.0.1:$port"

        // Drive v3 API mock endpoints
        server.createContext("/drive/v3/files") { ex ->
            val method = ex.requestMethod
            val path = ex.requestURI.path
            val auth = ex.requestHeaders.getFirst("Authorization")
            receivedCalls.add("$method $path")

            if (auth == "Bearer expired_token") {
                val resp = """{"error":{"code":401,"message":"Invalid Credentials"}}""".toByteArray()
                ex.sendResponseHeaders(401, resp.size.toLong())
                ex.responseBody.use { it.write(resp) }
                return@createContext
            }

            when {
                method == "GET" && path == "/drive/v3/files" -> {
                    val resp = """{"files":[]}""".toByteArray()
                    ex.sendResponseHeaders(200, resp.size.toLong())
                    ex.responseBody.use { it.write(resp) }
                }
                method == "POST" && path == "/drive/v3/files" -> {
                    ex.requestBody.readBytes()
                    val resp = """{"id":"folder_cv_releases"}""".toByteArray()
                    ex.sendResponseHeaders(200, resp.size.toLong())
                    ex.responseBody.use { it.write(resp) }
                }
                method == "POST" && path.endsWith("/permissions") -> {
                    permissionBody.set(ex.requestBody.readBytes().toString(Charsets.UTF_8))
                    val resp = """{"id":"anyoneWithLink"}""".toByteArray()
                    ex.sendResponseHeaders(200, resp.size.toLong())
                    ex.responseBody.use { it.write(resp) }
                }
                method == "DELETE" && path == "/drive/v3/files/drv_apk_991" -> {
                    ex.sendResponseHeaders(204, -1)
                    ex.close()
                }
                else -> {
                    ex.sendResponseHeaders(404, -1)
                    ex.close()
                }
            }
        }

        // Resumable upload initiation endpoint
        server.createContext("/upload/drive/v3/files") { ex ->
            val auth = ex.requestHeaders.getFirst("Authorization")
            receivedCalls.add("${ex.requestMethod} ${ex.requestURI.path}")
            if (auth == "Bearer expired_token") {
                val resp = """{"error":{"code":401}}""".toByteArray()
                ex.sendResponseHeaders(401, resp.size.toLong())
                ex.responseBody.use { it.write(resp) }
                return@createContext
            }
            val metaStr = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            initParents.set(JSONObject(metaStr).optJSONArray("parents")?.optString(0).orEmpty())
            ex.responseHeaders.add("Location", "$baseUrl/upload-session/session_777")
            ex.sendResponseHeaders(200, 0)
            ex.responseBody.close()
        }

        // Resumable upload PUT stream endpoint
        server.createContext("/upload-session/session_777") { ex ->
            receivedCalls.add("${ex.requestMethod} ${ex.requestURI.path}")
            uploadedPayload.set(ex.requestBody.readBytes())
            val resp = """{"id":"drv_apk_991","name":"CityVoice_v3.3.0_b35.apk","size":"${expectedBytes.size}","webViewLink":"https://drive.google.com/file/d/drv_apk_991/view"}""".toByteArray()
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }

        server.start()
        try {
            val client = OkHttpClient.Builder().build()
            val progressReports = CopyOnWriteArrayList<Float>()

            GoogleDriveApkService.setAccessTokenForSession("valid_drive_token_xyz")
            assertTrue(GoogleDriveApkService.hasActiveAccessToken())

            val result = GoogleDriveApkService.uploadApkToDrive(
                accessToken = "valid_drive_token_xyz",
                apkFile = apkFile,
                driveDisplayFileName = "CityVoice_v3.3.0_b35.apk",
                description = "CityVoice v3.3.0 (Build 35)",
                onProgress = { fraction, _, _ -> progressReports.add(fraction) },
                client = client,
                apiBaseUrl = "$baseUrl/drive/v3",
                uploadBaseUrl = "$baseUrl/upload/drive/v3"
            )

            assertEquals("drv_apk_991", result.fileId)
            assertEquals("CityVoice_v3.3.0_b35.apk", result.fileName)
            assertEquals(expectedBytes.size.toLong(), result.fileSizeBytes)
            assertEquals(
                "https://drive.usercontent.google.com/download?id=drv_apk_991&confirm=t&export=download",
                result.directDownloadUrl
            )
            assertEquals("folder_cv_releases", initParents.get())
            assertEquals(expectedBytes.size, uploadedPayload.get()?.size)
            assertTrue("Expected live progress callbacks reaching 1.0", progressReports.isNotEmpty() && progressReports.last() >= 0.99f)

            val permJson = JSONObject(permissionBody.get())
            assertEquals("reader", permJson.getString("role"))
            assertEquals("anyone", permJson.getString("type"))

            // Delete release from Drive cleanly
            val deleted = GoogleDriveApkService.deleteDriveFileBestEffort(
                fileId = "drv_apk_991",
                accessToken = "valid_drive_token_xyz",
                client = client,
                apiBaseUrl = "$baseUrl/drive/v3"
            )
            assertTrue(deleted)

            // Expired token (401) must disconnect volatile Drive session immediately
            var threw401 = false
            try {
                GoogleDriveApkService.uploadApkToDrive(
                    accessToken = "expired_token",
                    apkFile = apkFile,
                    driveDisplayFileName = "CityVoice_v3.3.0_b35.apk",
                    description = "Expired session test",
                    client = client,
                    apiBaseUrl = "$baseUrl/drive/v3",
                    uploadBaseUrl = "$baseUrl/upload/drive/v3"
                )
            } catch (_: IOException) {
                threw401 = true
            }
            assertTrue(threw401)
            assertFalse("401 must immediately clear in-memory access token", GoogleDriveApkService.hasActiveAccessToken())
        } finally {
            server.stop(0)
            apkFile.delete()
        }
    }

    @Test
    fun downloadHelper_bypassesDriveHtmlConfirmPage_verifiesSha256_andRejectsCorruptOrTamperedApk() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sourceApk = createSyntheticApkFile(context.cacheDir, "server_apk_fixture.apk", 24 * 1024)
        val apkBytes = sourceApk.readBytes()
        val exactSha256 = ApkMetadataExtractor.computeSha256(sourceApk)
        sourceApk.delete()

        val confirmHitCount = AtomicInteger(0)
        val binaryQuery = AtomicReference<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        val baseUrl = "http://127.0.0.1:$port"

        // Simulates Google Drive large-file HTML virus-scan warning page
        server.createContext("/drive-confirm") { ex ->
            confirmHitCount.incrementAndGet()
            val html = """
                <html><body>
                <form id="download-form" action="$baseUrl/binary-apk" method="get">
                  <input type="hidden" name="id" value="drv_apk_991">
                  <input type="hidden" name="export" value="download">
                  <input type="hidden" name="confirm" value="t">
                  <input type="hidden" name="uuid" value="scan-uuid-123">
                </form>
                </body></html>
            """.trimIndent().toByteArray()
            ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            ex.sendResponseHeaders(200, html.size.toLong())
            ex.responseBody.use { it.write(html) }
        }

        // Serves valid binary APK
        server.createContext("/binary-apk") { ex ->
            binaryQuery.set(ex.requestURI.query.orEmpty())
            ex.responseHeaders.add("Content-Type", "application/vnd.android.package-archive")
            ex.sendResponseHeaders(200, apkBytes.size.toLong())
            ex.responseBody.use { it.write(apkBytes) }
        }

        // Serves invalid non-ZIP payload disguised as binary
        server.createContext("/corrupt-apk") { ex ->
            val junk = "THIS_IS_NOT_AN_APK_BINARY_FILE".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/octet-stream")
            ex.sendResponseHeaders(200, junk.size.toLong())
            ex.responseBody.use { it.write(junk) }
        }

        server.start()
        try {
            val client = OkHttpClient.Builder().build()

            // 1. Transparent Drive HTML bypass + progress + SHA-256 verification succeeds
            var finalDownloaded = 0L
            val downloadedFile = DownloadHelper.downloadApkToPrivateCache(
                context = context,
                initialUrl = "$baseUrl/drive-confirm",
                safeFileName = "CityVoice_v3.3.0.apk",
                expectedSha256 = exactSha256,
                client = client
            ) { done, _ -> finalDownloaded = done }

            assertEquals(1, confirmHitCount.get())
            assertTrue(binaryQuery.get().contains("confirm=t"))
            assertTrue(binaryQuery.get().contains("uuid=scan-uuid-123"))
            assertTrue(downloadedFile.exists())
            assertEquals(apkBytes.size.toLong(), downloadedFile.length())
            assertEquals(apkBytes.size.toLong(), finalDownloaded)
            assertTrue(ApkMetadataExtractor.hasZipMagicHeader(downloadedFile))
            downloadedFile.delete()

            // 2. Tampered / mismatched SHA-256 must fail and delete downloaded file
            var threwChecksumError = false
            try {
                DownloadHelper.downloadApkToPrivateCache(
                    context = context,
                    initialUrl = "$baseUrl/binary-apk",
                    safeFileName = "CityVoice_tampered.apk",
                    expectedSha256 = "0000000000000000000000000000000000000000000000000000000000000000",
                    client = client
                )
            } catch (e: IOException) {
                threwChecksumError = e.message?.contains("checksum", ignoreCase = true) == true
            }
            assertTrue("Mismatched SHA-256 must throw checksum error", threwChecksumError)

            // 3. Corrupt non-ZIP payload must fail and delete downloaded file
            var threwCorruptError = false
            try {
                DownloadHelper.downloadApkToPrivateCache(
                    context = context,
                    initialUrl = "$baseUrl/corrupt-apk",
                    safeFileName = "CityVoice_corrupt.apk",
                    expectedSha256 = "",
                    client = client
                )
            } catch (e: IOException) {
                threwCorruptError = e.message?.contains("not a valid Android APK", ignoreCase = true) == true
            }
            assertTrue("Non-ZIP file must be rejected as invalid APK", threwCorruptError)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun apkReleaseManagerCard_rendersLiveRollout_stagedRolloutTrigger_andOneTapRollbackDialog() {
        val activeRel = ApkRelease(
            id = "rel_live_35",
            versionName = "3.3.0",
            versionCode = 35,
            fileName = "CityVoice_v3.3.0.apk",
            fileSizeBytes = 18_000_000L,
            sha256Checksum = "aaaa1111bbbb2222cccc3333",
            driveFileId = "drv_35",
            downloadUrl = GoogleDriveApkService.buildDirectDownloadUrl("drv_35"),
            releaseTitle = "CityVoice 3.3.0",
            releaseNotes = "New Drive release system",
            status = ApkRelease.STATUS_ACTIVE,
            uploadedAtMillis = 1_760_200_000_000L,
            rolledOutAtMillis = 1_760_200_050_000L
        )
        val stagedRel = ApkRelease(
            id = "rel_staged_36",
            versionName = "3.3.1",
            versionCode = 36,
            fileName = "CityVoice_v3.3.1.apk",
            fileSizeBytes = 18_500_000L,
            sha256Checksum = "dddd4444eeee5555ffff6666",
            driveFileId = "drv_36",
            downloadUrl = GoogleDriveApkService.buildDirectDownloadUrl("drv_36"),
            releaseTitle = "CityVoice 3.3.1 Hotfix",
            releaseNotes = "Fixes minor feed glitch",
            status = ApkRelease.STATUS_STAGED,
            uploadedAtMillis = 1_760_300_000_000L
        )
        val prevRel = ApkRelease(
            id = "rel_prev_34",
            versionName = "3.2.15",
            versionCode = 34,
            fileName = "CityVoice_v3.2.15.apk",
            fileSizeBytes = 17_800_000L,
            sha256Checksum = "111122223333444455556666",
            driveFileId = "drv_34",
            downloadUrl = GoogleDriveApkService.buildDirectDownloadUrl("drv_34"),
            status = ApkRelease.STATUS_ARCHIVED,
            uploadedAtMillis = 1_760_100_000_000L
        )
        val cfg = AppConfig(
            latestVersion = activeRel.versionName,
            latestVersionCode = activeRel.versionCode,
            updateApkUrl = activeRel.downloadUrl,
            updateBroadcastActive = true,
            activeReleaseId = activeRel.id,
            activeDriveFileId = activeRel.driveFileId,
            activeApkFileName = activeRel.fileName,
            activeApkSizeBytes = activeRel.fileSizeBytes,
            previousReleaseId = prevRel.id
        )

        var rolledOutId: String? = null
        var rollbackFallbackId: String? = null

        composeRule.setContent {
            MaterialTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    ApkReleaseManagerCard(
                        appConfig = cfg,
                        apkReleases = listOf(stagedRel, activeRel, prevRel),
                        uploadProgress = ApkUploadProgressState.Idle,
                        onUploadApkToDrive = { _, _, _, _, _, _ -> },
                        onRolloutRelease = { rel, _, _, _, onOk, _ ->
                            rolledOutId = rel.id
                            onOk(rel.copy(status = ApkRelease.STATUS_ACTIVE), cfg)
                        },
                        onRollbackRelease = { fallback, _, onOk, _ ->
                            rollbackFallbackId = fallback?.id ?: "HALTED"
                            onOk(cfg.copy(updateBroadcastActive = fallback != null))
                        },
                        onDeleteRelease = { _, _, _ -> },
                        onClearUploadProgress = {}
                    )
                }
            }
        }

        // Verify Drive manager card, live banner, and staged release rollout button
        composeRule.onNodeWithTag("apk_release_manager_card").assertExists()
        composeRule.onNodeWithTag("active_rollout_banner").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("admin_rollout_release_rel_staged_36").performScrollTo().performClick()
        assertEquals("rel_staged_36", rolledOutId)

        // Open 1-tap Rollback dialog and trigger Restore Previous Release
        composeRule.onNodeWithTag("admin_rollback_live_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("confirm_rollback_previous_button").assertIsDisplayed().performClick()
        assertEquals("rel_prev_34", rollbackFallbackId)
    }

    @Test
    fun appUpdateDialog_displaysAutoExtractedBuildCodeAndDirectInstallCta() {
        val cfg = AppConfig(
            latestVersion = "3.4.0",
            latestVersionCode = 40,
            updateTitle = "Major Speed Update",
            updateNotes = "• Faster news feed\n• Zero-interruption updates",
            updateApkUrl = GoogleDriveApkService.buildDirectDownloadUrl("drv_40"),
            activeApkFileName = "CityVoice_v3.4.0.apk",
            activeApkSizeBytes = 20L * 1024L * 1024L,
            updateBroadcastActive = true,
            isUpdateForce = false
        )

        composeRule.setContent {
            MaterialTheme {
                AppUpdateDialog(appConfig = cfg, onDismiss = {})
            }
        }

        composeRule.onNodeWithText("Major Speed Update").assertIsDisplayed()
        composeRule.onNodeWithText("Version 3.4.0 • Build 40 • 20.0 MB").assertIsDisplayed()
        composeRule.onNodeWithTag("dialog_update_now_button").assertIsDisplayed()
    }
}
