package com.example

import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.example.model.CustomFontItem
import com.example.util.ApkMetadataExtractor
import com.example.util.CustomFontManager
import com.example.util.GitHubReleaseService
import com.example.util.ImageStorageHelper
import com.example.util.PinVerifyResult
import com.example.util.SecurityHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SecurityStressAndInjectionTest {

    // Minimal valid JPEG header + EOI bytes (>= 12 bytes) for raster validation tests
    private val sampleValidJpegBytes = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
        0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01,
        0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
        0xFF.toByte(), 0xD9.toByte()
    )

    @Test
    fun sqlInjectionAndNoSqlPathInjectionPayloads_areSafelyRejectedOrNeutralized() {
        val sqlAndNoSqlPayloads = listOf(
            "' OR '1'='1",
            "\" OR \"1\"=\"1\" --",
            "'; DROP TABLE news_articles; --",
            "1 UNION SELECT username, password FROM users",
            "admin'--",
            "{\"${'$'}gt\": \"\"}",
            "../users/admin",
            "news_articles/abc/../../users/superadmin",
            "article_123/subcollection/doc",
            "article\u0000nullbyte",
            "..",
            "."
        )

        for (payload in sqlAndNoSqlPayloads) {
            // Firestore doc IDs with path separators, traversal, or control chars must be rejected
            if (payload.contains('/') || payload.contains("..") || payload == "." || payload.any { it.code < 0x20 }) {
                assertFalse("Firestore path-injection payload must be rejected: $payload", SecurityHelper.isSafeFirestoreDocId(payload))
            }

            // URL & deep-link validators must never accept SQL/NoSQL payloads
            assertFalse("Remote URL validator must reject SQL/NoSQL payload: $payload", SecurityHelper.isSafeRemoteHttpsUrl(payload))
            assertFalse("Invite deep-link validator must reject payload: $payload", SecurityHelper.isValidInviteDeepLinkString(payload))
            assertEquals("Image URL normalizer must reject SQL/NoSQL payload: $payload", "", ImageStorageHelper.normalizeImageUrl(payload))

            // File name & font ID sanitizers must strip all SQL/path metacharacters safely
            val safeApkName = ApkMetadataExtractor.sanitizeFileName(payload)
            assertFalse("Sanitized APK filename must not contain slash", safeApkName.contains('/'))
            assertFalse("Sanitized APK filename must not contain ..", safeApkName.contains(".."))
            assertTrue("Sanitized APK filename must end with .apk", safeApkName.endsWith(".apk"))

            val safeFontId = CustomFontManager.generateFontId(payload, nowMillis = 123456L)
            assertTrue("Generated font ID must be strictly alphanumeric/underscore", safeFontId.matches(Regex("^[a-z0-9_]+$")))
        }

        // Valid Firestore IDs must continue to pass
        assertTrue(SecurityHelper.isSafeFirestoreDocId("art_2026_breaking_01"))
        assertTrue(SecurityHelper.isSafeFirestoreDocId("user-uid-9f8e7d6c"))

        // PIN verification must reject SQLi auth-bypass strings and enforce lockout
        SecurityHelper.resetPinRateLimiterForTest()
        val now = 2_000_000L
        assertTrue(SecurityHelper.verifyGatewayPin("' OR '1'='1", "7676", now) is PinVerifyResult.Invalid)
        assertTrue(SecurityHelper.verifyGatewayPin("7676' OR '1'='1", "7676", now) is PinVerifyResult.Invalid)
        assertTrue(SecurityHelper.verifyGatewayPin("7676", "7676", now) is PinVerifyResult.Success)
    }

    @Test
    fun xmlXxeBillionLaughsAndSvgXssPayloads_areRejectedAcrossAllParsers() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val xxePayload = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE foo [
              <!ELEMENT foo ANY >
              <!ENTITY xxe SYSTEM "file:///etc/passwd" >
            ]>
            <foo>&xxe;</foo>
        """.trimIndent()

        val billionLaughsXml = """
            <?xml version="1.0"?>
            <!DOCTYPE lolz [
              <!ENTITY lol "lol">
              <!ENTITY lol2 "&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;">
              <!ENTITY lol3 "&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;">
            ]>
            <lolz>&lol3;</lolz>
        """.trimIndent()

        val svgXssPayload = """<svg xmlns="http://www.w3.org/2000/svg" onload="alert(document.domain)"><script>alert(1)</script></svg>"""

        val xxeB64 = Base64.encodeToString(xxePayload.toByteArray(), Base64.NO_WRAP)
        val svgB64 = Base64.encodeToString(svgXssPayload.toByteArray(), Base64.NO_WRAP)
        val htmlB64 = Base64.encodeToString("<script>alert(1)</script>".toByteArray(), Base64.NO_WRAP)

        // 1. SVG / HTML / XML Data URIs and script schemes must be blocked by ImageStorageHelper
        val dangerousImageUris = listOf(
            "data:image/svg+xml;base64,$svgB64",
            "data:image/svg+xml;utf8,$svgXssPayload",
            "data:text/html;base64,$htmlB64",
            "data:application/xml;base64,$xxeB64",
            "javascript:alert(1)",
            "vbscript:msgbox(1)",
            // XXE disguised as image/jpeg base64 must fail raster magic-header verification
            "data:image/jpeg;base64,$xxeB64"
        )
        for (uri in dangerousImageUris) {
            val resolved = ImageStorageHelper.resolveImageModel(uri, context)
            assertEquals("Dangerous XML/SVG/XSS image URI must resolve to empty string: ${uri.take(40)}", "", resolved)
            assertNull("fileToDataUri must reject XML/SVG/XSS payload: ${uri.take(40)}", ImageStorageHelper.fileToDataUri(uri, context))
        }

        // 2. XML / XXE / Billion Laughs payloads must be rejected by CustomFontManager (SFNT magic header check)
        assertNull(CustomFontManager.detectFontFormat(xxePayload.toByteArray()))
        assertNull(CustomFontManager.detectFontFormat(billionLaughsXml.toByteArray()))
        assertNull(CustomFontManager.detectFontFormat(svgXssPayload.toByteArray()))

        // 3. XML payloads saved with .apk extension must fail ApkMetadataExtractor ZIP magic check
        val fakeXmlApk = File(context.cacheDir, "xxe_fake.apk").apply { writeText(xxePayload) }
        try {
            assertFalse(ApkMetadataExtractor.hasZipMagicHeader(fakeXmlApk))
        } finally {
            fakeXmlApk.delete()
        }

        // 4. XML/XXE fed as signed update manifest JSON must fail cleanly without parsing XML
        val manifestResult = GitHubReleaseService.parseAndVerifySignedManifest(xxePayload, "invalidPubKey")
        assertNull(manifestResult)
    }

    @Test
    fun arbitraryLocalFileReadAndPathTraversal_areBlockedInImageAndFontHelpers() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // Simulate sensitive private XML file outside news_images (e.g. shared_prefs)
        val fakePrefsDir = File(context.filesDir, "shared_prefs_sim").apply { mkdirs() }
        val secretXml = File(fakePrefsDir, "auth_tokens.xml").apply {
            writeText("<?xml version='1.0'?><map><string name='secret'>TOP_SECRET</string></map>")
        }
        // Legitimate news_images dir with BOTH a real JPEG and a disguised XML file
        val newsImagesDir = File(context.filesDir, "news_images").apply { mkdirs() }
        val validJpeg = File(newsImagesDir, "real_photo.jpg").apply { writeBytes(sampleValidJpegBytes) }
        val disguisedXml = File(newsImagesDir, "disguised_secret.jpg").apply {
            writeText("<?xml version='1.0'?><secret>NOT_AN_IMAGE</secret>")
        }

        try {
            // 1. Direct & traversal attempts to read secretXml must be blocked
            val traversalPaths = listOf(
                secretXml.absolutePath,
                "file://${secretXml.absolutePath}",
                "${newsImagesDir.absolutePath}/../shared_prefs_sim/auth_tokens.xml",
                "file://${newsImagesDir.absolutePath}/../shared_prefs_sim/auth_tokens.xml",
                "/etc/passwd",
                "file:///etc/passwd"
            )
            for (badPath in traversalPaths) {
                assertNull("fileToDataUri must block arbitrary path: $badPath", ImageStorageHelper.fileToDataUri(badPath, context))
                assertEquals("resolveImageModel must block arbitrary path: $badPath", "", ImageStorageHelper.resolveImageModel(badPath, context))
                assertEquals("getFileSizeDescription must not leak size of arbitrary path: $badPath", "", ImageStorageHelper.getFileSizeDescription(badPath, context))
            }

            // 2. Non-image XML file even inside news_images must be blocked by raster magic-header check
            assertNull(
                "fileToDataUri must reject XML bytes disguised as .jpg inside news_images",
                ImageStorageHelper.fileToDataUri(disguisedXml.absolutePath, context)
            )

            // 3. Legitimate JPEG inside news_images must continue to work seamlessly
            val validDataUri = ImageStorageHelper.fileToDataUri(validJpeg.absolutePath, context)
            assertNotNull("Legitimate JPEG inside news_images must convert to data URI", validDataUri)
            assertTrue(validDataUri!!.startsWith("data:image/jpeg;base64,"))
            assertEquals(validJpeg.canonicalPath, (ImageStorageHelper.resolveImageModel(validJpeg.absolutePath, context) as? File)?.canonicalPath)

            // 4. CustomFontManager traversal font ID must never escape filesDir/custom_fonts
            val maliciousFont = CustomFontItem(
                id = "../../escaped_evil",
                name = "EvilFont",
                fileName = "../../evil.ttf",
                format = "../../xml",
                fontDataBase64 = Base64.encodeToString(byteArrayOf(0x00, 0x01, 0x00, 0x00, 0, 0, 0, 0, 0, 0, 0, 0), Base64.NO_WRAP)
            )
            CustomFontManager.materializeAndRegisterFonts(context, listOf(maliciousFont))
            val escapedFile = File(context.filesDir, "escaped_evil.ttf")
            assertFalse("Font materialization must never escape custom_fonts directory", escapedFile.exists())
        } finally {
            secretXml.delete()
            fakePrefsDir.deleteRecursively()
            validJpeg.delete()
            disguisedXml.delete()
            CustomFontManager.clearLoadedFonts(context)
        }
    }

    @Test
    fun ssrfAndIpObfuscationBypasses_areBlocked() {
        val blockedUrls = listOf(
            "https://169.254.169.254/latest/meta-data/",
            "https://127.0.0.1/admin",
            "https://localhost/internal",
            "https://sub.localhost/internal",
            "https://0.0.0.0/",
            "https://[::1]/",
            "https://[::ffff:127.0.0.1]/",
            "https://[fe80::1]/",
            "https://[fc00::1]/",
            "https://2130706433/",
            "https://0x7f000001/",
            "https://0177.0.0.1/",
            "https://100.64.0.1/",
            "https://10.0.0.1/",
            "https://172.16.0.5/",
            "https://192.168.1.1/",
            "https://metadata.internal/computeMetadata/v1/",
            "http://169.254.169.254/latest/meta-data/"
        )

        for (url in blockedUrls) {
            assertFalse("SecurityHelper must block SSRF URL: $url", SecurityHelper.isSafeRemoteHttpsUrl(url))
            assertEquals("ImageStorageHelper must block SSRF URL: $url", "", ImageStorageHelper.normalizeImageUrl(url))
        }

        // Legitimate public URLs must remain allowed
        assertTrue(SecurityHelper.isSafeRemoteHttpsUrl("https://github.com/Bharathkrishna-76/News-/releases/latest/download/CityVoice.apk"))
        assertEquals(
            "https://drive.google.com/uc?export=view&id=1AbCdEfGhIjK",
            ImageStorageHelper.normalizeImageUrl("https://drive.google.com/file/d/1AbCdEfGhIjK/view?usp=sharing")
        )
    }

    @Test
    fun decompressionBombAndOversizedPayloadDos_areStoppedSafely() {
        // 1. Construct a 4 MB GZIP decompression bomb (compresses to ~4 KB, exceeds 2.5 MB font limit)
        val fourMegs = ByteArray(4 * 1024 * 1024)
        val compressedBomb = ByteArrayOutputStream().use { baos ->
            GZIPOutputStream(baos).use { it.write(fourMegs) }
            baos.toByteArray()
        }
        val gzipBombPayload = CustomFontManager.GZ_PREFIX + Base64.encodeToString(compressedBomb, Base64.NO_WRAP)
        assertNull("GZIP decompression bomb (>2.5 MB) must be rejected cleanly", CustomFontManager.decodePayloadToBytes(gzipBombPayload))

        // 2. Oversized uncompressed font Base64 (> 1.5M chars) must be rejected before Base64 decode
        val hugeRawFont = "A".repeat(CustomFontManager.MAX_ENCODED_PAYLOAD_CHARS * 2 + 100)
        assertNull("Oversized raw font Base64 payload must be rejected", CustomFontManager.decodePayloadToBytes(hugeRawFont))

        // 3. Oversized image Data URI (> 1.2M Base64 chars) must be rejected cleanly
        val hugeImageDataUri = "data:image/jpeg;base64," + "A".repeat(1_250_000)
        assertEquals("", ImageStorageHelper.normalizeImageUrl(hugeImageDataUri))
        assertEquals("", ImageStorageHelper.resolveImageModel(hugeImageDataUri, null))
    }

    @Test
    fun highConcurrencyMultiThreadedStressTest_andReDoSResilience() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // Prepare valid ECDSA P-256 keypair & signature for parallel crypto stress
        val kpg = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }
        val kp = kpg.generateKeyPair()
        val pubB64 = Base64.encodeToString(kp.public.encoded, Base64.NO_WRAP)
        val canonicalPayload = SecurityHelper.canonicalManifestSigningPayload(
            versionCode = 43,
            versionName = "3.2.25",
            apkDownloadUrl = "https://github.com/Bharathkrishna-76/News-/releases/download/v3.2.25/CityVoice-v3.2.25-b43.apk",
            sha256 = "4f43631d63a4d61f8c628e12698bebb358da45cbab3aad41c4e980358fefc31f",
            mandatory = false,
            minVersionCode = 0
        )
        val sigBytes = Signature.getInstance("SHA256withECDSA").run {
            initSign(kp.private)
            update(canonicalPayload.toByteArray(Charsets.UTF_8))
            sign()
        }
        val sigB64 = Base64.encodeToString(sigBytes, Base64.NO_WRAP)
        val validJpegDataUri = "data:image/jpeg;base64," + Base64.encodeToString(sampleValidJpegBytes, Base64.NO_WRAP)

        // 1. High-concurrency stress: 16 threads x 150 iterations = 2,400 concurrent multi-subsystem ops
        val threadCount = 16
        val iterationsPerThread = 150
        val pool = Executors.newFixedThreadPool(threadCount)
        try {
            val tasks = (0 until threadCount).map { threadIdx ->
                Callable {
                    for (i in 0 until iterationsPerThread) {
                        // Concurrent image Base64 decoding & disk/memory cache writes
                        val diskModel = ImageStorageHelper.resolveImageModel(validJpegDataUri, context)
                        assertTrue(diskModel is File || diskModel is ByteBuffer)
                        val memModel = ImageStorageHelper.resolveImageModel(validJpegDataUri, null)
                        assertTrue(memModel is ByteBuffer)

                        // Concurrent URL / SSRF / doc-ID validation
                        assertTrue(SecurityHelper.isSafeRemoteHttpsUrl("https://i.ytimg.com/vi/abc$threadIdx$i/hqdefault.jpg"))
                        assertFalse(SecurityHelper.isSafeRemoteHttpsUrl("https://169.254.169.254/latest/meta-data/$i"))
                        assertTrue(SecurityHelper.isSafeFirestoreDocId("art_${threadIdx}_$i"))
                        assertFalse(SecurityHelper.isSafeFirestoreDocId("../users/$i"))

                        // Concurrent ECDSA signature verification (every 5th iter to keep runtime snappy)
                        if (i % 5 == 0) {
                            assertTrue(
                                SecurityHelper.verifyEcdsaSha256Signature(
                                    canonicalPayload.toByteArray(Charsets.UTF_8),
                                    sigB64,
                                    pubB64
                                )
                            )
                        }

                        // Concurrent font resolution & SHA-256 notes parsing
                        assertNotNull(CustomFontManager.resolveFontFamily("Kannada"))
                        val extracted = GitHubReleaseService.extractSha256FromReleaseNotes(
                            "Release v3.2.25\n- **SHA-256:** `4f43631d63a4d61f8c628e12698bebb358da45cbab3aad41c4e980358fefc31f`"
                        )
                        assertEquals("4f43631d63a4d61f8c628e12698bebb358da45cbab3aad41c4e980358fefc31f", extracted)
                    }
                    true
                }
            }

            val futures = pool.invokeAll(tasks, 30, TimeUnit.SECONDS)
            for (f in futures) {
                assertFalse("Stress task must not time out", f.isCancelled)
                assertTrue("Stress task must succeed cleanly", f.get())
            }
        } finally {
            pool.shutdownNow()
        }

        // 2. ReDoS / Catastrophic Backtracking Stress Test (50,000-char pathological inputs)
        val pathologicalUrl = "https://drive.google.com/file/d/" + "a_".repeat(25_000) + "!invalid"
        val pathologicalNotes = "SHA-256: " + " ".repeat(25_000) + "z".repeat(25_000) + " [min_build:" + "9".repeat(10_000)
        val pathologicalFileName = "CityVoice_" + "v1.2.".repeat(10_000) + "_build_" + "0".repeat(10_000) + ".apk"

        val startMs = System.currentTimeMillis()
        ImageStorageHelper.normalizeImageUrl(pathologicalUrl)
        GitHubReleaseService.extractSha256FromReleaseNotes(pathologicalNotes)
        GitHubReleaseService.extractMinVersionCode(pathologicalNotes)
        ApkMetadataExtractor.parseVersionFromFileName(pathologicalFileName)
        CustomFontManager.suggestDisplayName(pathologicalFileName)
        val elapsedMs = System.currentTimeMillis() - startMs

        assertTrue("Regex parsers must finish 50K-char pathological inputs under 2000ms (took ${elapsedMs}ms)", elapsedMs < 2000L)
    }
}
