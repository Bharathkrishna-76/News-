package com.example

import com.example.model.AppConfig
import com.example.util.ApkMetadataExtractor
import com.example.util.DriveUrlConverter
import com.example.util.GoogleDriveApkService
import com.example.util.PinVerifyResult
import com.example.util.SecurityHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileOutputStream

class SecurityAuditTest {

    @Before
    fun setUp() {
        SecurityHelper.resetPinRateLimiterForTest()
    }

    @After
    fun tearDown() {
        SecurityHelper.resetPinRateLimiterForTest()
        GoogleDriveApkService.disconnect()
    }

    @Test
    fun remoteHttpsUrlValidation_blocksCleartextAndPrivateAddresses_allowsTrustedHttps() {
        val unsafeUrls = listOf(
            "",
            "   ",
            "http://example.com/app.apk",
            "http://drive.google.com/uc?id=123",
            "javascript:alert(1)",
            "file:///etc/passwd",
            "intent://evil#Intent;end",
            "https://localhost/app.apk",
            "https://127.0.0.1/app.apk",
            "https://169.254.169.254/latest/meta-data/",
            "https://10.0.0.1/internal.apk",
            "https://172.16.0.1/internal.apk",
            "https://172.31.255.254/internal.apk",
            "https://192.168.1.1/router.apk",
            "https://0.0.0.0/app.apk",
            "https://[::1]/app.apk",
            "https://metadata.google.internal/computeMetadata/v1/"
        )
        unsafeUrls.forEach { url ->
            assertFalse("Expected unsafe URL to be rejected: $url", SecurityHelper.isSafeRemoteHttpsUrl(url))
            assertFalse("Expected AppConfig to reject unsafe APK URL: $url", AppConfig.isValidUploadedApkUrl(url))
        }

        val safeUrls = listOf(
            "https://drive.usercontent.google.com/download?id=1AbCdEfGhIj&confirm=t&export=download",
            "https://drive.google.com/file/d/1AbCdEfGhIj/view?usp=sharing",
            "https://releases.cityvoice.example.org/CityVoice_v3.2.16.apk"
        )
        safeUrls.forEach { url ->
            assertTrue("Expected safe HTTPS URL to pass: $url", SecurityHelper.isSafeRemoteHttpsUrl(url))
            assertTrue("Expected AppConfig to accept safe HTTPS APK URL: $url", AppConfig.isValidUploadedApkUrl(url))
        }
    }

    @Test
    fun youtubeUriAllowlist_blocksOpenRedirectsAndCleartext_allowsOfficialYoutubeHttpsOnly() {
        val blocked = listOf(
            "",
            "http://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://evil.com/watch?v=dQw4w9WgXcQ",
            "https://youtube.com.evil.com/watch?v=123",
            "intent://youtube.com/#Intent;scheme=https;end",
            "javascript:alert(1)",
            "file:///data/data/com.aistudio.cityvoice.vnmzqa/shared_prefs/cityvoice_config.xml"
        )
        blocked.forEach { raw ->
            assertFalse("Expected blocked YouTube URI: $raw", SecurityHelper.isValidHttpsYoutubeUrl(raw))
        }

        val allowed = listOf(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://m.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://youtube.com/shorts/abc123XYZ",
            "https://youtu.be/dQw4w9WgXcQ"
        )
        allowed.forEach { raw ->
            assertTrue("Expected valid YouTube URI: $raw", SecurityHelper.isValidHttpsYoutubeUrl(raw))
        }
    }

    @Test
    fun inviteDeepLinkValidator_acceptsOnlyValidSchemeHostAndBoundedLength() {
        assertTrue(SecurityHelper.isValidInviteDeepLinkString("cityvoice://invite?token=abc123"))
        assertFalse(SecurityHelper.isValidInviteDeepLinkString(null))
        assertFalse(SecurityHelper.isValidInviteDeepLinkString("https://evil.com/invite"))
        assertFalse(SecurityHelper.isValidInviteDeepLinkString("cityvoice://admin?bypass=true"))
        val oversized = "cityvoice://invite?payload=" + "a".repeat(1200)
        assertFalse(SecurityHelper.isValidInviteDeepLinkString(oversized))
    }

    @Test
    fun gatewayPinVerification_usesConstantTimeMatch_andEnforcesBruteForceLockout() {
        assertTrue(SecurityHelper.constantTimeEquals("7676", "7676"))
        assertFalse(SecurityHelper.constantTimeEquals("7676", "7675"))
        assertFalse(SecurityHelper.constantTimeEquals("7676", "76760"))

        // 4 wrong attempts return Invalid with decrementing remaining attempts
        for (i in 1..4) {
            val res = SecurityHelper.verifyGatewayPin("0000", "7676", nowMillis = 10_000L + i)
            assertTrue("Attempt $i should return Invalid", res is PinVerifyResult.Invalid)
            assertEquals(5 - i, (res as PinVerifyResult.Invalid).remainingAttempts)
        }

        // 5th wrong attempt triggers 60-second lockout
        val locked = SecurityHelper.verifyGatewayPin("0000", "7676", nowMillis = 20_000L)
        assertTrue("5th failed attempt must trigger lockout", locked is PinVerifyResult.LockedOut)
        assertTrue((locked as PinVerifyResult.LockedOut).retryAfterSeconds >= 59)

        // Even the correct PIN is rejected while locked out
        val blockedEvenIfRight = SecurityHelper.verifyGatewayPin("7676", "7676", nowMillis = 40_000L)
        assertTrue("Correct PIN must still be blocked during lockout window", blockedEvenIfRight is PinVerifyResult.LockedOut)

        // After 60 seconds, lockout expires and valid PIN succeeds and resets failure counter
        val recovered = SecurityHelper.verifyGatewayPin("7676", "7676", nowMillis = 85_000L)
        assertTrue("Valid PIN after lockout expiry must succeed", recovered is PinVerifyResult.Success)
    }

    @Test
    fun driveFileIdValidation_blocksPathTraversalAndQueryInjection() {
        assertTrue(GoogleDriveApkService.isValidDriveFileId("1AbCdEfGhIjKlMnOpQrStUvWxYz"))
        assertTrue(GoogleDriveApkService.isValidDriveFileId("drv_apk_991"))
        assertFalse(GoogleDriveApkService.isValidDriveFileId("../permissions"))
        assertFalse(GoogleDriveApkService.isValidDriveFileId("abc?fields=*"))
        assertFalse(GoogleDriveApkService.isValidDriveFileId("ab"))
        assertFalse(GoogleDriveApkService.isValidDriveFileId(""))
    }

    @Test
    fun driveTokenHandling_staysVolatileAndClearsImmediatelyOnDisconnect() {
        assertFalse(GoogleDriveApkService.hasActiveAccessToken())
        GoogleDriveApkService.setAccessTokenForSession("ephemeral_oauth_token")
        assertTrue(GoogleDriveApkService.hasActiveAccessToken())
        GoogleDriveApkService.disconnect()
        assertFalse(GoogleDriveApkService.hasActiveAccessToken())
        assertEquals(null, GoogleDriveApkService.currentAccessToken())
    }

    @Test
    fun driveUrlConverter_alwaysGeneratesHttpsDirectDownloadUrl() {
        val converted = DriveUrlConverter.convertToDirectDownload("https://drive.google.com/file/d/1AbCdEfGhIj12345/view?usp=sharing")
        assertTrue(converted.startsWith("https://drive.usercontent.google.com/download?id=1AbCdEfGhIj12345"))
    }

    @Test
    fun apkFileSanitizerAndMagicHeaderCheck_blockPathTraversalAndNonApkFiles() {
        val sanitized = ApkMetadataExtractor.sanitizeFileName("../../evil/path/CityVoice v3.2.16.apk")
        assertFalse(sanitized.contains(".."))
        assertFalse(sanitized.contains("/"))
        assertTrue(sanitized.endsWith(".apk"))

        val tempBad = File.createTempFile("bad_payload", ".apk")
        val tempGood = File.createTempFile("good_payload", ".apk")
        try {
            tempBad.writeText("<html>not a zip</html>")
            assertFalse(ApkMetadataExtractor.hasZipMagicHeader(tempBad))

            val zipBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00)
            FileOutputStream(tempGood).use { it.write(zipBytes) }
            assertTrue(ApkMetadataExtractor.hasZipMagicHeader(tempGood))
            assertEquals(64, ApkMetadataExtractor.computeSha256(tempGood).length)
        } finally {
            ApkMetadataExtractor.cleanupStagedFile(tempBad)
            ApkMetadataExtractor.cleanupStagedFile(tempGood)
            assertFalse(tempBad.exists())
            assertFalse(tempGood.exists())
        }
    }
}
