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
}
