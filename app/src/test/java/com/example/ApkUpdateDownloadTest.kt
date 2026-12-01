package com.example

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.example.model.AppConfig
import com.example.ui.screens.AppUpdateDialog
import com.example.util.ApkMetadataExtractor
import com.example.util.DownloadHelper
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ApkUpdateDownloadTest {

    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun tearDown() {
        DownloadHelper.resetDownloadState()
    }

    private fun buildSyntheticApkBytes(): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write("synthetic-manifest".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write(ByteArray(2048) { (it % 127).toByte() })
            zos.closeEntry()
        }
        return baos.toByteArray()
    }

    @Test
    fun downloadHelper_streamsDirectApk_verifiesSha256_andRejectsCorruptOrTamperedApk(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val apkBytes = buildSyntheticApkBytes()
        val exactSha256 = MessageDigest.getInstance("SHA-256")
            .digest(apkBytes)
            .joinToString("") { "%02x".format(it) }

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val baseUrl = "http://127.0.0.1:${server.address.port}"

        server.createContext("/release.apk") { ex ->
            ex.responseHeaders.add("Content-Type", "application/vnd.android.package-archive")
            ex.sendResponseHeaders(200, apkBytes.size.toLong())
            ex.responseBody.use { it.write(apkBytes) }
        }
        server.createContext("/corrupt.apk") { ex ->
            val junk = "NOT_A_VALID_APK".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/octet-stream")
            ex.sendResponseHeaders(200, junk.size.toLong())
            ex.responseBody.use { it.write(junk) }
        }
        server.start()

        try {
            val client = OkHttpClient.Builder().build()

            var finalDownloaded = 0L
            val downloadedFile = DownloadHelper.downloadApkToPrivateCache(
                context = context,
                initialUrl = "$baseUrl/release.apk",
                safeFileName = "CityVoice_v3.4.0.apk",
                expectedSha256 = exactSha256,
                verifyApkPackageAndSignature = false,
                client = client
            ) { done, _ -> finalDownloaded = done }

            assertTrue(downloadedFile.exists())
            assertEquals(apkBytes.size.toLong(), downloadedFile.length())
            assertEquals(apkBytes.size.toLong(), finalDownloaded)
            assertTrue(ApkMetadataExtractor.hasZipMagicHeader(downloadedFile))
            downloadedFile.delete()

            // Unsigned synthetic ZIP must be rejected when package & signing certificate verification is active
            var threwUnsignedError = false
            try {
                DownloadHelper.downloadApkToPrivateCache(
                    context = context,
                    initialUrl = "$baseUrl/release.apk",
                    safeFileName = "CityVoice_unsigned.apk",
                    expectedSha256 = exactSha256,
                    verifyApkPackageAndSignature = true,
                    client = client
                )
            } catch (e: IOException) {
                threwUnsignedError = e.message?.contains("Update rejected", ignoreCase = true) == true
            }
            assertTrue("Unsigned/invalid APK must be rejected by archive & signature check", threwUnsignedError)

            var threwChecksumError = false
            try {
                DownloadHelper.downloadApkToPrivateCache(
                    context = context,
                    initialUrl = "$baseUrl/release.apk",
                    safeFileName = "CityVoice_tampered.apk",
                    expectedSha256 = "0000000000000000000000000000000000000000000000000000000000000000",
                    verifyApkPackageAndSignature = false,
                    client = client
                )
            } catch (e: IOException) {
                threwChecksumError = e.message?.contains("checksum", ignoreCase = true) == true
            }
            assertTrue("Mismatched SHA-256 must fail", threwChecksumError)

            var threwCorruptError = false
            try {
                DownloadHelper.downloadApkToPrivateCache(
                    context = context,
                    initialUrl = "$baseUrl/corrupt.apk",
                    safeFileName = "CityVoice_corrupt.apk",
                    expectedSha256 = "",
                    verifyApkPackageAndSignature = false,
                    client = client
                )
            } catch (e: IOException) {
                threwCorruptError = e.message?.contains("not a valid Android APK", ignoreCase = true) == true
            }
            assertTrue("Non-ZIP file must be rejected", threwCorruptError)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun appUpdateDialog_displaysGitHubReleaseMetadataAndInstallCta() {
        val cfg = AppConfig(
            latestVersion = "3.4.0",
            latestVersionCode = 40,
            updateTitle = "Major Speed Update",
            updateNotes = "• Faster news feed\n• Automatic GitHub Releases updates",
            updateApkUrl = "https://github.com/cityvoice-org/CityVoice/releases/download/v3.4.0/CityVoice_v3.4.0_b40.apk",
            activeApkFileName = "CityVoice_v3.4.0_b40.apk",
            activeApkSizeBytes = 20L * 1024L * 1024L,
            githubRepoOwner = "cityvoice-org",
            githubRepoName = "CityVoice",
            githubReleasesEnabled = true,
            updateSource = "GITHUB",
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
