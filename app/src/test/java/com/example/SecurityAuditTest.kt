package com.example

import com.example.model.AppConfig
import com.example.util.ApkMetadataExtractor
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

    @Test
    fun normalizeHttpsYoutubeUrl_upgradesHttpAndSchemelessLinks_blocksUnsafeHosts() {
        assertEquals(
            "https://youtu.be/dQw4w9WgXcQ",
            SecurityHelper.normalizeHttpsYoutubeUrl("youtu.be/dQw4w9WgXcQ")
        )
        assertEquals(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            SecurityHelper.normalizeHttpsYoutubeUrl("http://www.youtube.com/watch?v=dQw4w9WgXcQ")
        )
        assertEquals(
            "https://m.youtube.com/shorts/abc123XYZ",
            SecurityHelper.normalizeHttpsYoutubeUrl("m.youtube.com/shorts/abc123XYZ")
        )
        assertEquals(null, SecurityHelper.normalizeHttpsYoutubeUrl(""))
        assertEquals(null, SecurityHelper.normalizeHttpsYoutubeUrl("https://evil.com/watch?v=123"))
        assertEquals(null, SecurityHelper.normalizeHttpsYoutubeUrl("javascript:alert(1)"))
    }

    @Test
    fun newsArticle_effectiveThumbnailPrioritizesCustomCoverPhoto_andFormatsRelativeTime() {
        val customCover = "https://images.unsplash.com/photo-1504711434969-e33886168f5c"
        val withBoth = com.example.model.NewsArticle(
            id = "article_1",
            title = "Test",
            imageUrl = customCover,
            youtubeUrl = "https://youtu.be/dQw4w9WgXcQ"
        )
        assertEquals(customCover, withBoth.effectiveThumbnail)

        val youtubeOnly = com.example.model.NewsArticle(
            id = "article_2",
            title = "Video Only",
            imageUrl = "",
            youtubeUrl = "https://youtu.be/dQw4w9WgXcQ"
        )
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", youtubeOnly.effectiveThumbnail)

        val now = 1_750_000_000_000L
        assertEquals("Just now", com.example.model.NewsArticle.formatRelativePublishedTime(now - 20_000L, now))
        assertEquals("15m ago", com.example.model.NewsArticle.formatRelativePublishedTime(now - 15L * 60_000L, now))
        assertEquals("4h ago", com.example.model.NewsArticle.formatRelativePublishedTime(now - 4L * 3_600_000L, now))
        assertEquals("3d ago", com.example.model.NewsArticle.formatRelativePublishedTime(now - 3L * 86_400_000L, now))
    }

    @Test
    fun appIntegrityEvaluation_detectsTamperingAndCertMismatch_withoutFalsePositivesInDebug() {
        val officialCert = "AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99"
        val rogueCert = "11:22:33:44:55:66:77:88:99:00:AA:BB:CC:DD:EE:FF:11:22:33:44:55:66:77:88:99:00:AA:BB:CC:DD:EE:FF"

        // 1. Official release build with matching package & pinned cert -> healthy
        val healthyRelease = SecurityHelper.evaluateAppIntegrity(
            actualPackageName = "com.aistudio.cityvoice.vnmzqa",
            expectedPackageName = "com.aistudio.cityvoice.vnmzqa",
            isDebugBuild = false,
            isAppFlagDebuggable = false,
            actualSigningCertSha256 = officialCert,
            configuredOfficialCertSha256 = officialCert.replace(":", "").lowercase()
        )
        assertTrue(healthyRelease.isHealthy)
        assertTrue(healthyRelease.isSigningCertPinned)
        assertTrue(healthyRelease.isSigningCertValid)

        // 2. Re-signed / cloned release APK with different certificate -> rejected
        val resignedRelease = SecurityHelper.evaluateAppIntegrity(
            actualPackageName = "com.aistudio.cityvoice.vnmzqa",
            expectedPackageName = "com.aistudio.cityvoice.vnmzqa",
            isDebugBuild = false,
            isAppFlagDebuggable = false,
            actualSigningCertSha256 = rogueCert,
            configuredOfficialCertSha256 = officialCert
        )
        assertFalse(resignedRelease.isHealthy)
        assertTrue(resignedRelease.isSigningCertPinned)
        assertFalse(resignedRelease.isSigningCertValid)
        assertTrue(resignedRelease.failureSummary.contains("signing certificate", ignoreCase = true))

        // 3. Repackaged package ID -> rejected
        val repackaged = SecurityHelper.evaluateAppIntegrity(
            actualPackageName = "com.clone.cityvoice",
            expectedPackageName = "com.aistudio.cityvoice.vnmzqa",
            isDebugBuild = false,
            isAppFlagDebuggable = false,
            actualSigningCertSha256 = officialCert,
            configuredOfficialCertSha256 = officialCert
        )
        assertFalse(repackaged.isHealthy)
        assertFalse(repackaged.isPackageValid)

        // 4. FLAG_DEBUGGABLE forced on in release -> rejected
        val debuggableRelease = SecurityHelper.evaluateAppIntegrity(
            actualPackageName = "com.aistudio.cityvoice.vnmzqa",
            expectedPackageName = "com.aistudio.cityvoice.vnmzqa",
            isDebugBuild = false,
            isAppFlagDebuggable = true,
            actualSigningCertSha256 = officialCert,
            configuredOfficialCertSha256 = officialCert
        )
        assertFalse(debuggableRelease.isHealthy)
        assertTrue(debuggableRelease.isDebuggableInRelease)

        // 5. Debug build with different cert -> healthy (no false positives for developers/preview)
        val debugBuild = SecurityHelper.evaluateAppIntegrity(
            actualPackageName = "com.aistudio.cityvoice.vnmzqa",
            expectedPackageName = "com.aistudio.cityvoice.vnmzqa",
            isDebugBuild = true,
            isAppFlagDebuggable = true,
            actualSigningCertSha256 = rogueCert,
            configuredOfficialCertSha256 = officialCert
        )
        assertTrue(debugBuild.isHealthy)
        assertFalse(debugBuild.isSigningCertPinned)
    }

    @Test
    fun signedUpdateManifest_ecdsaP256Verification_acceptsAuthenticAndRejectsTamperedOrWrongKey() {
        val kpg = java.security.KeyPairGenerator.getInstance("EC")
        kpg.initialize(java.security.spec.ECGenParameterSpec("secp256r1"))
        val officialPair = kpg.generateKeyPair()
        val attackerPair = kpg.generateKeyPair()

        val officialPubB64 = java.util.Base64.getEncoder().encodeToString(officialPair.public.encoded)
        val attackerPubB64 = java.util.Base64.getEncoder().encodeToString(attackerPair.public.encoded)
        val officialPem = "-----BEGIN PUBLIC KEY-----\n$officialPubB64\n-----END PUBLIC KEY-----"

        val apkUrl = "https://github.com/Bharathkrishna-76/News-/releases/download/v3.2.25/CityVoice-v3.2.25-b44.apk"
        val sha256 = "a".repeat(64)
        val canonical = SecurityHelper.canonicalManifestSigningPayload(
            versionCode = 44,
            versionName = "3.2.25",
            apkDownloadUrl = apkUrl,
            sha256 = sha256,
            mandatory = true,
            minVersionCode = 40
        )

        val signer = java.security.Signature.getInstance("SHA256withECDSA")
        signer.initSign(officialPair.private)
        signer.update(canonical.toByteArray(Charsets.UTF_8))
        val sigB64 = java.util.Base64.getEncoder().encodeToString(signer.sign())

        // 1. Valid signature with raw Base64 and PEM-wrapped public key passes
        assertTrue(
            "Authentic ECDSA P-256 signature must verify",
            SecurityHelper.verifyEcdsaSha256Signature(canonical.toByteArray(Charsets.UTF_8), sigB64, officialPubB64)
        )
        assertTrue(
            "PEM-wrapped EC public key must verify",
            SecurityHelper.verifyEcdsaSha256Signature(canonical.toByteArray(Charsets.UTF_8), sigB64, officialPem)
        )

        // 2. Tampered SHA-256 hash in payload is rejected
        val tamperedCanonical = SecurityHelper.canonicalManifestSigningPayload(
            versionCode = 44,
            versionName = "3.2.25",
            apkDownloadUrl = apkUrl,
            sha256 = "b".repeat(64),
            mandatory = true,
            minVersionCode = 40
        )
        assertFalse(
            SecurityHelper.verifyEcdsaSha256Signature(tamperedCanonical.toByteArray(Charsets.UTF_8), sigB64, officialPubB64)
        )

        // 3. Wrong public key is rejected
        assertFalse(
            SecurityHelper.verifyEcdsaSha256Signature(canonical.toByteArray(Charsets.UTF_8), sigB64, attackerPubB64)
        )

        // 4. Empty or malformed signatures/keys are rejected
        assertFalse(SecurityHelper.verifyEcdsaSha256Signature(canonical.toByteArray(Charsets.UTF_8), "", officialPubB64))
        assertFalse(SecurityHelper.verifyEcdsaSha256Signature(canonical.toByteArray(Charsets.UTF_8), "not-valid-b64!!!", officialPubB64))
        assertFalse(SecurityHelper.verifyEcdsaSha256Signature(canonical.toByteArray(Charsets.UTF_8), sigB64, ""))
    }

    @Test
    fun githubReleaseService_extractsBodySha256Fallback_andBlocksDowngrades() {
        val sampleSha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val releaseNotes = """
            ### CityVoice v3.2.25 [build:44]
            - **SHA-256:** `$sampleSha`
            - **Mandatory Update Floor:** [min_build:42]
        """.trimIndent()
        assertEquals(sampleSha, com.example.util.GitHubReleaseService.extractSha256FromReleaseNotes(releaseNotes))

        // Downgrade must never be reported as newer
        assertFalse(
            com.example.util.GitHubReleaseService.isReleaseNewerThan(
                candidateVersionName = "3.2.20",
                candidateVersionCode = 38,
                installedVersionName = "3.2.25",
                installedVersionCode = 43
            )
        )
        assertTrue(
            com.example.util.GitHubReleaseService.isReleaseNewerThan(
                candidateVersionName = "3.2.26",
                candidateVersionCode = 44,
                installedVersionName = "3.2.25",
                installedVersionCode = 43
            )
        )
    }

    @Test
    fun offlineGracePeriod_allowsTemporaryOutages_andRejectsExpiredOrRolledBackClocks() {
        val base = 1_750_000_000_000L
        assertTrue(SecurityHelper.isWithinOfflineGracePeriod(base, nowMillis = base + 3_600_000L))
        assertTrue(SecurityHelper.isWithinOfflineGracePeriod(base, nowMillis = base + SecurityHelper.OFFLINE_GRACE_PERIOD_MS))
        assertFalse(SecurityHelper.isWithinOfflineGracePeriod(base, nowMillis = base + SecurityHelper.OFFLINE_GRACE_PERIOD_MS + 1_000L))
        assertFalse(SecurityHelper.isWithinOfflineGracePeriod(base, nowMillis = base - 600_000L))
        assertFalse(SecurityHelper.isWithinOfflineGracePeriod(0L, nowMillis = base))
    }
}
