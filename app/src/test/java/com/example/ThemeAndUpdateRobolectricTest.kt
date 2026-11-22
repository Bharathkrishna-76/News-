package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.NewsRepository
import com.example.model.AppConfig
import com.example.util.DownloadHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class ThemeAndUpdateRobolectricTest {

    @Test
    fun themeMode_persistsAcrossColdRestartPreferences() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("cityvoice_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        // Simulate initial launch before any user choice
        assertEquals(
            NewsRepository.THEME_SYSTEM,
            NewsRepository.normalizeThemeMode(prefs.getString("theme_mode", NewsRepository.THEME_SYSTEM))
        )

        // User chooses DARK, closes app, and reopens app
        prefs.edit().putString("theme_mode", NewsRepository.normalizeThemeMode("DARK")).commit()
        val freshPrefsAfterDark = context.getSharedPreferences("cityvoice_prefs", Context.MODE_PRIVATE)
        assertEquals(
            NewsRepository.THEME_DARK,
            NewsRepository.normalizeThemeMode(freshPrefsAfterDark.getString("theme_mode", NewsRepository.THEME_SYSTEM))
        )

        // User chooses LIGHT, closes app, and reopens app
        freshPrefsAfterDark.edit().putString("theme_mode", NewsRepository.normalizeThemeMode("LIGHT")).commit()
        val freshPrefsAfterLight = context.getSharedPreferences("cityvoice_prefs", Context.MODE_PRIVATE)
        assertEquals(
            NewsRepository.THEME_LIGHT,
            NewsRepository.normalizeThemeMode(freshPrefsAfterLight.getString("theme_mode", NewsRepository.THEME_SYSTEM))
        )
    }

    @Test
    fun downloadHelper_refusesBlankOrLegacyPreviewUrlWhenNoApkUploaded() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertFalse(DownloadHelper.downloadApk(context, ""))
        assertFalse(DownloadHelper.downloadApk(context, "   "))
        assertFalse(DownloadHelper.downloadApk(context, AppConfig.LEGACY_PREVIEW_APK_URL))
        assertFalse(DownloadHelper.downloadApk(context, "not-a-valid-url"))
    }

    @Test
    fun imageStorageHelper_compressesUriToDataUriAndResolvesToCacheFileAndByteBuffer() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sourceFile = java.io.File(context.cacheDir, "sample_upload.jpg")
        val bmp = android.graphics.Bitmap.createBitmap(120, 80, android.graphics.Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.BLUE)
        java.io.FileOutputStream(sourceFile).use { out ->
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out)
        }
        bmp.recycle()

        val uri = android.net.Uri.fromFile(sourceFile)
        val dataUri = com.example.util.ImageStorageHelper.uriToDataUri(context, uri)
        org.junit.Assert.assertNotNull(dataUri)
        org.junit.Assert.assertTrue(dataUri!!.startsWith("data:image/jpeg;base64,"))
        org.junit.Assert.assertTrue(dataUri.length < 750_000)

        val resolvedWithContext = com.example.util.ImageStorageHelper.resolveImageModel(dataUri, context)
        org.junit.Assert.assertTrue(resolvedWithContext is java.io.File)
        val cachedFile = resolvedWithContext as java.io.File
        org.junit.Assert.assertTrue(cachedFile.exists() && cachedFile.length() > 0L)

        val resolvedInMemory = com.example.util.ImageStorageHelper.resolveImageModel(dataUri, null)
        org.junit.Assert.assertTrue(resolvedInMemory is java.nio.ByteBuffer)
        org.junit.Assert.assertTrue((resolvedInMemory as java.nio.ByteBuffer).remaining() > 0)
    }

    @Test
    fun appNotificationHelper_cancelsSystemNotificationWhenArticleDeleted() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context as android.app.Application
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        val shadowNm = org.robolectric.Shadows.shadowOf(nm)

        val articleIdA = "art_keep_101"
        val articleIdB = "art_delete_202"
        com.example.util.AppNotificationHelper.showNewsNotification(context, "Keep Story", "Still live", articleIdA)
        com.example.util.AppNotificationHelper.showNewsNotification(context, "Delete Story", "Soon deleted", articleIdB)

        org.junit.Assert.assertEquals(2, shadowNm.size())

        com.example.util.AppNotificationHelper.cancelNewsNotification(context, articleIdB)
        org.junit.Assert.assertEquals(1, shadowNm.size())
        org.junit.Assert.assertNotNull(
            shadowNm.getNotification(articleIdA, com.example.util.AppNotificationHelper.notificationIdForArticle(articleIdA))
        )
        org.junit.Assert.assertNull(
            shadowNm.getNotification(articleIdB, com.example.util.AppNotificationHelper.notificationIdForArticle(articleIdB))
        )
    }

    @Test
    fun customFontManager_validatesGzipEncodesMaterializesAndResolvesCustomFonts() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        com.example.util.CustomFontManager.clearLoadedFonts(context)
        com.example.util.CustomFontManager.setGlobalFontName("Default")

        // 1. Magic byte format detection (TTF 00010000, Apple 'true', OTF 'OTTO', invalid)
        val ttfHeader = byteArrayOf(0x00, 0x01, 0x00, 0x00, 0x00, 0x0F, 0x00, 0x80.toByte(), 0x00, 0x03, 0x00, 0x70, 0x68, 0x65, 0x61, 0x64)
        val otfHeader = byteArrayOf(0x4F, 0x54, 0x54, 0x4F, 0x00, 0x0C, 0x00, 0x80.toByte(), 0x00, 0x03, 0x00, 0x40, 0x43, 0x46, 0x46, 0x20)
        val invalidBytes = "not-a-font-file".toByteArray()

        assertEquals("ttf", com.example.util.CustomFontManager.detectFontFormat(ttfHeader))
        assertEquals("otf", com.example.util.CustomFontManager.detectFontFormat(otfHeader))
        org.junit.Assert.assertNull(com.example.util.CustomFontManager.detectFontFormat(invalidBytes))

        // 2. Reject invalid file cleanly
        var threwInvalid = false
        try {
            com.example.util.CustomFontManager.encodeFontBytesToPayload(
                bytes = invalidBytes,
                rawFileName = "broken.txt",
                verifyNativeTypeface = false
            )
        } catch (_: IllegalArgumentException) {
            threwInvalid = true
        }
        org.junit.Assert.assertTrue("Invalid binary must throw IllegalArgumentException", threwInvalid)

        // 3. Encode valid TTF -> gzipped payload -> decode roundtrip -> materialize to filesDir
        val encoded = com.example.util.CustomFontManager.encodeFontBytesToPayload(
            bytes = ttfHeader,
            rawFileName = "Namma_Metro_Display.ttf",
            verifyNativeTypeface = false
        )
        assertEquals("ttf", encoded.format)
        assertEquals("Namma Metro Display", encoded.displayName)
        org.junit.Assert.assertTrue(encoded.fontDataBase64.startsWith(com.example.util.CustomFontManager.GZ_PREFIX))

        val decoded = com.example.util.CustomFontManager.decodePayloadToBytes(encoded.fontDataBase64)
        org.junit.Assert.assertNotNull(decoded)
        org.junit.Assert.assertArrayEquals(ttfHeader, decoded)

        val item = com.example.model.CustomFontItem(
            id = encoded.id,
            name = encoded.displayName,
            fileName = encoded.fileName,
            format = encoded.format,
            fontDataBase64 = encoded.fontDataBase64,
            fileSizeBytes = encoded.fileSizeBytes,
            createdBy = "echo.cloud76@gmail.com",
            createdAtMillis = 1_760_000_000_000L
        )
        // JSON offline cache roundtrip
        val serializedJson = com.example.model.CustomFontItem.listToJsonString(listOf(item))
        val restoredList = com.example.model.CustomFontItem.listFromJsonString(serializedJson)
        assertEquals(1, restoredList.size)
        assertEquals(item.name, restoredList.first().name)

        // Materialize & resolve custom font both directly and as global fallback for "Default"
        com.example.util.CustomFontManager.materializeAndRegisterFonts(context, restoredList)
        val materializedFile = com.example.util.CustomFontManager.getMaterializedFile("Namma Metro Display")
        org.junit.Assert.assertNotNull(materializedFile)
        org.junit.Assert.assertTrue(materializedFile!!.exists())

        val directCustom = com.example.util.CustomFontManager.getCustomFontFamily("Namma Metro Display")
        org.junit.Assert.assertNotNull(directCustom)

        com.example.util.CustomFontManager.setGlobalFontName("Namma Metro Display")
        assertEquals(
            directCustom,
            com.example.util.CustomFontManager.resolveFontFamily("Default")
        )
        // Specific article override still resolves built-in font cleanly
        assertEquals(
            androidx.compose.ui.text.font.FontFamily.Serif,
            com.example.util.CustomFontManager.resolveFontFamily("Serif")
        )

        com.example.util.CustomFontManager.clearLoadedFonts(context)
        com.example.util.CustomFontManager.setGlobalFontName("Default")
    }

    @Test
    fun downloadHelper_registerInstallReceiverIsIdempotentAndTracksFilename() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Registering repeatedly must not throw or leak duplicate receivers
        DownloadHelper.registerInstallReceiver(context)
        DownloadHelper.registerInstallReceiver(context)
        org.junit.Assert.assertTrue(DownloadHelper.currentPendingFileName().endsWith(".apk"))
    }
}
