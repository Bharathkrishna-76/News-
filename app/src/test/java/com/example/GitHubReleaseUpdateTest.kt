package com.example

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.model.AppConfig
import com.example.model.ReporterLicense
import com.example.util.AppNotificationHelper
import com.example.util.GitHubReleaseInfo
import com.example.util.GitHubReleaseService
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.net.InetSocketAddress

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class GitHubReleaseUpdateTest {

    @Test
    fun parseOwnerAndRepo_handlesUrlsAndSlugsAndRejectsInvalid() {
        assertEquals("octocat" to "CityVoice", GitHubReleaseService.parseOwnerAndRepo("octocat/CityVoice"))
        assertEquals("octocat" to "CityVoice", GitHubReleaseService.parseOwnerAndRepo("https://github.com/octocat/CityVoice"))
        assertEquals("octocat" to "CityVoice", GitHubReleaseService.parseOwnerAndRepo("https://github.com/octocat/CityVoice.git"))
        assertEquals("octocat" to "CityVoice", GitHubReleaseService.parseOwnerAndRepo("https://github.com/octocat/CityVoice/releases/latest"))
        assertNull(GitHubReleaseService.parseOwnerAndRepo("invalid_single_segment"))
        assertNull(GitHubReleaseService.parseOwnerAndRepo("../evil/repo"))
        assertNull(GitHubReleaseService.parseOwnerAndRepo("owner/repo?inject=1"))
    }

    @Test
    fun extractVersionCode_parsesFilenameTagAndNotes() {
        assertEquals(35, GitHubReleaseService.extractVersionCode("v3.2.17", "CityVoice_v3.2.17_b35.apk", ""))
        assertEquals(42, GitHubReleaseService.extractVersionCode("v3.3.0+42", "CityVoice.apk", ""))
        assertEquals(51, GitHubReleaseService.extractVersionCode("v3.4.0", "app-release.apk", "Changelog [build:51]"))
        assertEquals(60, GitHubReleaseService.extractVersionCode("v3.5.0", "app.apk", "versionCode: 60"))
        assertEquals(0, GitHubReleaseService.extractVersionCode("v3.2.17", "CityVoice.apk", "Regular release notes"))
    }

    @Test
    fun parseReleaseJson_prefersReleaseApkAndVerifiesGitHubHost() {
        val json = """
            {
              "tag_name": "v3.2.17",
              "name": "CityVoice v3.2.17 Release",
              "body": "Fixes and GitHub auto-update support [build:35]",
              "html_url": "https://github.com/cityvoice-org/CityVoice/releases/tag/v3.2.17",
              "published_at": "2026-11-28T10:00:00Z",
              "draft": false,
              "prerelease": false,
              "assets": [
                {
                  "name": "CityVoice-debug.apk",
                  "content_type": "application/vnd.android.package-archive",
                  "size": 12000000,
                  "browser_download_url": "https://github.com/cityvoice-org/CityVoice/releases/download/v3.2.17/CityVoice-debug.apk"
                },
                {
                  "name": "CityVoice-v3.2.17-release.apk",
                  "content_type": "application/vnd.android.package-archive",
                  "size": 15400000,
                  "digest": "sha256:abcdef1234567890abcdef1234567890abcdef1234567890abcdef1234567890",
                  "browser_download_url": "https://github.com/cityvoice-org/CityVoice/releases/download/v3.2.17/CityVoice-v3.2.17-release.apk"
                }
              ]
            }
        """.trimIndent()

        val parsed = GitHubReleaseService.parseReleaseJson(json, "cityvoice-org", "CityVoice")
        assertNotNull(parsed)
        assertEquals("v3.2.17", parsed!!.tagName)
        assertEquals("3.2.17", parsed.versionName)
        assertEquals(35, parsed.versionCode)
        assertEquals("CityVoice-v3.2.17-release.apk", parsed.apkFileName)
        assertEquals("abcdef1234567890abcdef1234567890abcdef1234567890abcdef1234567890", parsed.apkSha256)
        assertEquals(15400000L, parsed.apkSizeBytes)
    }

    @Test
    fun parseReleaseJson_rejectsUntrustedNonGitHubDownloadHost() {
        val maliciousJson = """
            {
              "tag_name": "v3.2.18",
              "name": "Malicious Redirect",
              "body": "Fake APK",
              "draft": false,
              "prerelease": false,
              "assets": [
                {
                  "name": "CityVoice.apk",
                  "size": 1000,
                  "browser_download_url": "https://evil.attacker.example/CityVoice.apk"
                }
              ]
            }
        """.trimIndent()

        val parsed = GitHubReleaseService.parseReleaseJson(
            jsonBody = maliciousJson,
            repoOwner = "cityvoice-org",
            repoName = "CityVoice",
            requireTrustedHost = true
        )
        assertNull(parsed)
    }

    @Test
    fun fetchLatestRelease_readsFromLocalMockGitHubApiServer(): Unit = runBlocking {
        val payload = """
            {
              "tag_name": "v3.2.18",
              "name": "CityVoice 3.2.18 Hotfix",
              "body": "Instant GitHub update [build:36]",
              "html_url": "https://github.com/cityvoice-org/CityVoice/releases/tag/v3.2.18",
              "published_at": "2026-11-28T11:00:00Z",
              "draft": false,
              "prerelease": false,
              "assets": [
                {
                  "name": "CityVoice_v3.2.18_b36.apk",
                  "content_type": "application/vnd.android.package-archive",
                  "size": 18200000,
                  "browser_download_url": "https://github.com/cityvoice-org/CityVoice/releases/download/v3.2.18/CityVoice_v3.2.18_b36.apk"
                }
              ]
            }
        """.trimIndent().toByteArray()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/repos/cityvoice-org/CityVoice/releases/latest") { exchange ->
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val result = GitHubReleaseService.fetchLatestRelease(
                owner = "cityvoice-org",
                repo = "CityVoice",
                apiBaseUrl = baseUrl,
                client = okhttp3.OkHttpClient.Builder().build(),
                allowInsecureBaseUrlForTest = true
            )
            assertTrue("Expected fetchLatestRelease success, got: ${result.exceptionOrNull()}", result.isSuccess)
            val info = result.getOrThrow()
            assertEquals("3.2.18", info.versionName)
            assertEquals(36, info.versionCode)
            assertEquals("CityVoice_v3.2.18_b36.apk", info.apkFileName)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun mergeWithAppConfig_promotesNewerGitHubReleaseAndMarksReady() {
        val base = AppConfig(
            appName = "CityVoice",
            githubRepoOwner = "cityvoice-org",
            githubRepoName = "CityVoice",
            githubReleasesEnabled = true,
            updateBroadcastActive = false,
            latestVersion = "3.2.16",
            latestVersionCode = 34
        )
        val gh = GitHubReleaseInfo(
            tagName = "v3.2.17",
            versionName = "3.2.17",
            versionCode = 35,
            releaseName = "CityVoice v3.2.17",
            releaseNotes = "• Faster startup",
            apkDownloadUrl = "https://github.com/cityvoice-org/CityVoice/releases/download/v3.2.17/CityVoice_v3.2.17_b35.apk",
            apkFileName = "CityVoice_v3.2.17_b35.apk",
            apkSizeBytes = 16000000L,
            apkSha256 = "",
            htmlUrl = "https://github.com/cityvoice-org/CityVoice/releases/tag/v3.2.17",
            publishedAt = "2026-11-28T12:00:00Z",
            isPrerelease = false,
            repoOwner = "cityvoice-org",
            repoName = "CityVoice"
        )

        val merged = GitHubReleaseService.mergeWithAppConfig(base, gh, "3.2.16", 34)
        assertTrue(merged.updateBroadcastActive)
        assertTrue(merged.isGitHubUpdateSource)
        assertTrue(merged.isUpdateReadyForUser("3.2.16", 34))
        assertFalse(merged.isUpdateReadyForUser("3.2.17", 35))
        assertEquals("CityVoice_v3.2.17_b35.apk", merged.activeApkFileName)
    }

    @Test
    fun reporterLicense_modelValidatesDeterministicIdAndServerStatus() {
        assertEquals(
            "lic_john_doe_at_news_org",
            ReporterLicense.documentIdForEmail("John.Doe@News.ORG")
        )

        val now = 1_750_000_000_000L
        val activeLic = ReporterLicense(
            id = "lic_rep_at_test_com",
            email = "rep@test.com",
            licenseDays = 30,
            expiresAtMillis = now + 86_400_000L,
            status = ReporterLicense.STATUS_ACTIVE,
            isActive = true
        )
        assertTrue(activeLic.isEffectivelyActive(now))

        val revokedLic = activeLic.copy(status = ReporterLicense.STATUS_REVOKED, isActive = false)
        assertFalse(revokedLic.isEffectivelyActive(now))

        val expiredLic = activeLic.copy(expiresAtMillis = now - 1000L)
        assertFalse(expiredLic.isEffectivelyActive(now))
    }

    @Test
    fun appUpdateNotification_postsClickableAutoInstallIntentAndCancelsCleanly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context as Application
        Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNm = Shadows.shadowOf(nm)

        AppNotificationHelper.showAppUpdateNotification(
            context = context,
            title = "CityVoice v3.2.18 Available",
            message = "Tap to download and install directly from GitHub Releases.",
            versionLabel = "v3.2.18",
            autoStartInstallOnTap = true
        )

        assertEquals(1, shadowNm.allNotifications.size)
        val notification = shadowNm.allNotifications.first()
        val pendingIntent = notification.contentIntent
        assertNotNull("Expected contentIntent for tap-to-update", pendingIntent)
        val savedIntent = Shadows.shadowOf(pendingIntent).savedIntent
        assertTrue(savedIntent.getBooleanExtra(AppNotificationHelper.EXTRA_OPEN_APP_UPDATE, false))
        assertTrue(savedIntent.getBooleanExtra(AppNotificationHelper.EXTRA_AUTO_START_UPDATE, false))

        AppNotificationHelper.cancelAppUpdateNotification(context)
        assertTrue(shadowNm.allNotifications.isEmpty())
    }

    @Test
    fun parseAndVerifySignedManifest_verifiesJsonSignatureAndRejectsTamperedOrUntrustedHost() {
        val kpg = java.security.KeyPairGenerator.getInstance("EC")
        kpg.initialize(java.security.spec.ECGenParameterSpec("secp256r1"))
        val officialPair = kpg.generateKeyPair()
        val attackerPair = kpg.generateKeyPair()

        val officialPubB64 = java.util.Base64.getEncoder().encodeToString(officialPair.public.encoded)
        val attackerPubB64 = java.util.Base64.getEncoder().encodeToString(attackerPair.public.encoded)

        val apkUrl = "https://github.com/Bharathkrishna-76/News-/releases/download/v3.2.25/CityVoice-v3.2.25-b44.apk"
        val sha256 = "a".repeat(64)
        val canonical = com.example.util.SecurityHelper.canonicalManifestSigningPayload(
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

        val validJson = """
            {
              "schemaVersion": 1,
              "versionCode": 44,
              "versionName": "3.2.25",
              "apkFileName": "CityVoice-v3.2.25-b44.apk",
              "apkDownloadUrl": "$apkUrl",
              "apkSizeBytes": 24000000,
              "sha256": "$sha256",
              "mandatory": true,
              "minVersionCode": 40,
              "signatureAlgorithm": "SHA256withECDSA",
              "signature": "$sigB64"
            }
        """.trimIndent()

        val verified = GitHubReleaseService.parseAndVerifySignedManifest(validJson, officialPubB64, requireTrustedHost = true)
        assertNotNull("Valid signed JSON manifest must verify", verified)
        assertEquals(44, verified!!.versionCode)
        assertEquals("3.2.25", verified.versionName)
        assertEquals(sha256, verified.sha256)
        assertTrue(verified.mandatory)
        assertEquals(40, verified.minVersionCode)

        // Tampered SHA-256 must be rejected
        assertNull(GitHubReleaseService.parseAndVerifySignedManifest(validJson.replace(sha256, "b".repeat(64)), officialPubB64))
        // Wrong public key must be rejected
        assertNull(GitHubReleaseService.parseAndVerifySignedManifest(validJson, attackerPubB64))
        // Untrusted non-GitHub host must be rejected even with a valid signature
        val evilUrl = "https://evil.example.com/CityVoice.apk"
        val evilCanonical = com.example.util.SecurityHelper.canonicalManifestSigningPayload(44, "3.2.25", evilUrl, sha256, false, 0)
        val evilSigner = java.security.Signature.getInstance("SHA256withECDSA")
        evilSigner.initSign(officialPair.private)
        evilSigner.update(evilCanonical.toByteArray(Charsets.UTF_8))
        val evilSig = java.util.Base64.getEncoder().encodeToString(evilSigner.sign())
        val evilJson = """
            {
              "versionCode": 44,
              "versionName": "3.2.25",
              "apkDownloadUrl": "$evilUrl",
              "sha256": "$sha256",
              "mandatory": false,
              "minVersionCode": 0,
              "signature": "$evilSig"
            }
        """.trimIndent()
        assertNull(GitHubReleaseService.parseAndVerifySignedManifest(evilJson, officialPubB64, requireTrustedHost = true))
    }

    @Test
    fun roleChannels_filterReleasesCorrectlyForSuperAdminReporterAndReader() {
        val listJson = """
            [
              {
                "tag_name": "v3.2.25-empty",
                "name": "Empty Draft Tag",
                "body": "[channel:super_admin] No APK attached",
                "draft": false,
                "prerelease": true,
                "assets": []
              },
              {
                "tag_name": "v3.2.25-admin-b46",
                "name": "[Super Admin] Test Build 46",
                "body": "Private test [build:46] [channel:super_admin]",
                "draft": false,
                "prerelease": true,
                "assets": [
                  {
                    "name": "CityVoice-ADMIN-v3.2.25-admin-b46-b46.apk",
                    "content_type": "application/vnd.android.package-archive",
                    "size": 15000000,
                    "browser_download_url": "https://github.com/cityvoice-org/CityVoice/releases/download/v3.2.25-admin-b46/CityVoice-ADMIN-v3.2.25-admin-b46-b46.apk"
                  }
                ]
              },
              {
                "tag_name": "v3.2.25-reporter-b45",
                "name": "[Reporter Beta] Build 45",
                "body": "Reporter beta [build:45] [channel:reporters]",
                "draft": false,
                "prerelease": true,
                "assets": [
                  {
                    "name": "CityVoice-REPORTER-v3.2.25-reporter-b45-b45.apk",
                    "content_type": "application/vnd.android.package-archive",
                    "size": 15000000,
                    "browser_download_url": "https://github.com/cityvoice-org/CityVoice/releases/download/v3.2.25-reporter-b45/CityVoice-REPORTER-v3.2.25-reporter-b45-b45.apk"
                  }
                ]
              },
              {
                "tag_name": "v3.2.25-b44",
                "name": "CityVoice Live Build 44",
                "body": "Public live update [build:44] [channel:all]",
                "draft": false,
                "prerelease": false,
                "assets": [
                  {
                    "name": "CityVoice-v3.2.25-b44.apk",
                    "content_type": "application/vnd.android.package-archive",
                    "size": 15000000,
                    "browser_download_url": "https://github.com/cityvoice-org/CityVoice/releases/download/v3.2.25-b44/CityVoice-v3.2.25-b44.apk"
                  }
                ]
              }
            ]
        """.trimIndent()

        val superAdminRel = GitHubReleaseService.parseReleaseJson(
            listJson, "cityvoice-org", "CityVoice", targetRoleKey = GitHubReleaseService.ROLE_KEY_SUPER_ADMIN
        )
        assertNotNull(superAdminRel)
        assertEquals(46, superAdminRel!!.versionCode)
        assertEquals("3.2.25", superAdminRel.versionName)
        assertEquals(GitHubReleaseService.CHANNEL_SUPER_ADMIN, superAdminRel.audienceChannel)

        val reporterRel = GitHubReleaseService.parseReleaseJson(
            listJson, "cityvoice-org", "CityVoice", targetRoleKey = GitHubReleaseService.ROLE_KEY_REPORTER
        )
        assertNotNull(reporterRel)
        assertEquals(45, reporterRel!!.versionCode)
        assertEquals("3.2.25", reporterRel.versionName)
        assertEquals(GitHubReleaseService.CHANNEL_REPORTERS, reporterRel.audienceChannel)

        val readerRel = GitHubReleaseService.parseReleaseJson(
            listJson, "cityvoice-org", "CityVoice", targetRoleKey = GitHubReleaseService.ROLE_KEY_READER
        )
        assertNotNull(readerRel)
        assertEquals(44, readerRel!!.versionCode)
        assertEquals("3.2.25", readerRel.versionName)
        assertEquals(GitHubReleaseService.CHANNEL_ALL, readerRel.audienceChannel)
    }

    @Test
    fun outOfOrderReleases_picksHighestBuildCodeForEachRole() {
        // Mirrors real GitHub API order where v3.2.25-rc1 (Build 44) precedes v3.2.25-admin-b57 (Build 57)
        val liveLikeJson = """
            [
              {
                "tag_name": "v3.2.25-rc1",
                "name": "TEST: CityVoice v3.2.25-rc1 (Build 44)",
                "body": "### [TEST — ADMIN & STAFF ONLY] CityVoice v3.2.25-rc1 [build:44]",
                "published_at": "2026-12-27T10:14:02Z",
                "draft": false,
                "prerelease": true,
                "assets": [
                  {
                    "name": "CityVoice-TEST-v3.2.25-rc1-b44.apk",
                    "content_type": "application/vnd.android.package-archive",
                    "size": 15000000,
                    "browser_download_url": "https://github.com/Bharathkrishna-76/News-/releases/download/v3.2.25-rc1/CityVoice-TEST-v3.2.25-rc1-b44.apk"
                  }
                ]
              },
              {
                "tag_name": "v3.2.25-admin-b57",
                "name": "[Super Admin] CityVoice v3.2.25-admin-b57 (Build 57)",
                "body": "### [SUPER ADMIN ONLY] CityVoice v3.2.25 [build:57] [channel:super_admin]",
                "published_at": "2026-12-27T10:40:40Z",
                "draft": false,
                "prerelease": true,
                "assets": [
                  {
                    "name": "CityVoice-ADMIN-v3.2.25-admin-b57-b57.apk",
                    "content_type": "application/vnd.android.package-archive",
                    "size": 15000000,
                    "browser_download_url": "https://github.com/Bharathkrishna-76/News-/releases/download/v3.2.25-admin-b57/CityVoice-ADMIN-v3.2.25-admin-b57-b57.apk"
                  }
                ]
              },
              {
                "tag_name": "v3.2.26",
                "name": "CityVoice v3.2.26 (Build 56)",
                "body": "### CityVoice v3.2.26 [build:56]",
                "published_at": "2026-12-01T06:13:57Z",
                "draft": false,
                "prerelease": false,
                "assets": [
                  {
                    "name": "CityVoice-v3.2.26-b56.apk",
                    "content_type": "application/vnd.android.package-archive",
                    "size": 15000000,
                    "browser_download_url": "https://github.com/Bharathkrishna-76/News-/releases/download/v3.2.26/CityVoice-v3.2.26-b56.apk"
                  },
                  {
                    "name": "CityVoice.apk",
                    "content_type": "application/vnd.android.package-archive",
                    "size": 15000000,
                    "browser_download_url": "https://github.com/Bharathkrishna-76/News-/releases/download/v3.2.26/CityVoice.apk"
                  }
                ]
              }
            ]
        """.trimIndent()

        val superAdminRel = GitHubReleaseService.parseReleaseJson(
            liveLikeJson, "Bharathkrishna-76", "News-", targetRoleKey = GitHubReleaseService.ROLE_KEY_SUPER_ADMIN
        )
        assertNotNull(superAdminRel)
        assertEquals("Super Admin must receive Build 57 even when Build 44 appears first", 57, superAdminRel!!.versionCode)
        assertEquals("v3.2.25-admin-b57", superAdminRel.tagName)
        assertEquals(GitHubReleaseService.CHANNEL_SUPER_ADMIN, superAdminRel.audienceChannel)

        val reporterRel = GitHubReleaseService.parseReleaseJson(
            liveLikeJson, "Bharathkrishna-76", "News-", targetRoleKey = GitHubReleaseService.ROLE_KEY_REPORTER
        )
        assertNotNull(reporterRel)
        assertEquals("Reporter must receive Build 56 over older Build 44 and must not see Super Admin Build 57", 56, reporterRel!!.versionCode)
        assertEquals("v3.2.26", reporterRel.tagName)

        val readerRel = GitHubReleaseService.parseReleaseJson(
            liveLikeJson, "Bharathkrishna-76", "News-", targetRoleKey = GitHubReleaseService.ROLE_KEY_READER
        )
        assertNotNull(readerRel)
        assertEquals("Reader must receive live Build 56 only", 56, readerRel!!.versionCode)
        assertEquals("v3.2.26", readerRel.tagName)
    }

    @Test
    fun fetchLatestRelease_usesEtagCacheOn304NotModified(): Unit = runBlocking {
        var callCount = 0
        var sawIfNoneMatch = ""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/repos/etag-owner/etag-repo/releases/latest") { exchange ->
            callCount += 1
            sawIfNoneMatch = exchange.requestHeaders.getFirst("If-None-Match").orEmpty()
            if (callCount == 1) {
                val body = """
                    {
                      "tag_name": "v3.2.30",
                      "name": "CityVoice v3.2.30",
                      "body": "ETag release [build:61] [channel:all]",
                      "draft": false,
                      "prerelease": false,
                      "assets": [
                        {
                          "name": "CityVoice-v3.2.30-b61.apk",
                          "content_type": "application/vnd.android.package-archive",
                          "size": 15000000,
                          "browser_download_url": "https://github.com/etag-owner/etag-repo/releases/download/v3.2.30/CityVoice-v3.2.30-b61.apk"
                        }
                      ]
                    }
                """.trimIndent().toByteArray(Charsets.UTF_8)
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.responseHeaders.add("ETag", "\"etag-v3230\"")
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            } else {
                exchange.sendResponseHeaders(304, -1)
                exchange.close()
            }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val testClient = okhttp3.OkHttpClient.Builder().build()
            val first = GitHubReleaseService.fetchLatestRelease(
                owner = "etag-owner",
                repo = "etag-repo",
                apiBaseUrl = baseUrl,
                client = testClient,
                manifestPublicKeyBase64 = "",
                allowInsecureBaseUrlForTest = true,
                targetRoleKey = GitHubReleaseService.ROLE_KEY_READER
            )
            assertTrue("Expected first fetch success, got: ${first.exceptionOrNull()}", first.isSuccess)
            assertEquals(61, first.getOrNull()?.versionCode)

            val second = GitHubReleaseService.fetchLatestRelease(
                owner = "etag-owner",
                repo = "etag-repo",
                apiBaseUrl = baseUrl,
                client = testClient,
                manifestPublicKeyBase64 = "",
                allowInsecureBaseUrlForTest = true,
                targetRoleKey = GitHubReleaseService.ROLE_KEY_READER
            )
            assertTrue("304 Not Modified must reuse cached release, got: ${second.exceptionOrNull()}", second.isSuccess)
            assertEquals("\"etag-v3230\"", sawIfNoneMatch)
            assertEquals(61, second.getOrNull()?.versionCode)
            assertEquals("v3.2.30", second.getOrNull()?.tagName)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun buildGitHubPagesUrl_formatsValidPagesUrlAndRejectsInvalidIdentifiers() {
        assertEquals(
            "https://bharathkrishna-76.github.io/News-/",
            GitHubReleaseService.buildGitHubPagesUrl("Bharathkrishna-76" to "News-")
        )
        assertEquals(
            "https://octocat.github.io/CityVoice/",
            GitHubReleaseService.buildGitHubPagesUrl("OctoCat" to "CityVoice.git")
        )
        assertEquals("", GitHubReleaseService.buildGitHubPagesUrl(null))
        assertEquals("", GitHubReleaseService.buildGitHubPagesUrl("../bad" to "repo"))
        assertEquals("", GitHubReleaseService.buildGitHubPagesUrl("owner" to "repo?x=1"))
    }
}

