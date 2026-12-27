package com.example.util

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Base64
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.example.model.CustomFontItem
import com.example.ui.theme.AnekKannadaFamily
import com.example.ui.theme.BalooTammaFamily
import com.example.ui.theme.HubballiFamily
import com.example.ui.theme.NotoSansKannadaFamily
import com.example.ui.theme.NotoSerifKannadaFamily
import com.example.ui.theme.PlayfairDisplayFamily
import com.example.ui.theme.PoppinsFamily
import com.example.ui.theme.RobotoMonoFamily
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

data class EncodedCustomFontPayload(
    val id: String,
    val displayName: String,
    val fileName: String,
    val format: String,
    val fontDataBase64: String,
    val fileSizeBytes: Long
)

object CustomFontManager {
    private const val TAG = "CustomFontManager"
    const val MAX_RAW_FONT_BYTES = 1_500_000
    const val MAX_ENCODED_PAYLOAD_CHARS = 750_000
    private const val MAX_DECOMPRESSED_BYTES = 2_500_000
    const val GZ_PREFIX = "gz:"

    private val customFamiliesByKey = ConcurrentHashMap<String, FontFamily>()
    private val materializedFilesByKey = ConcurrentHashMap<String, File>()

    var registryRevision by mutableIntStateOf(0)
        private set

    var activeGlobalFontName by mutableStateOf("Default")
        private set

    fun setGlobalFontName(fontName: String?) {
        val normalized = fontName?.trim()?.ifBlank { "Default" } ?: "Default"
        if (activeGlobalFontName != normalized) {
            activeGlobalFontName = normalized
        }
    }

    /**
     * Validates TrueType (.ttf) or OpenType (.otf) SFNT magic headers.
     * Returns "ttf" or "otf", or null if the binary is not a supported font.
     */
    fun detectFontFormat(bytes: ByteArray): String? {
        if (bytes.size < 12) return null
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF

        // Standard TrueType: 0x00 0x01 0x00 0x00
        if (b0 == 0x00 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00) {
            return "ttf"
        }
        // Apple TrueType: 'true' (0x74 0x72 0x75 0x65)
        if (b0 == 0x74 && b1 == 0x72 && b2 == 0x75 && b3 == 0x65) {
            return "ttf"
        }
        // OpenType CFF: 'OTTO' (0x4F 0x54 0x54 0x4F)
        if (b0 == 0x4F && b1 == 0x54 && b2 == 0x54 && b3 == 0x4F) {
            return "otf"
        }
        return null
    }

    fun suggestDisplayName(rawFileName: String): String {
        val base = rawFileName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("\\.(ttf|otf)$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("[_\\-]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return base.ifBlank { "Custom Font" }.take(60)
    }

    fun generateFontId(displayName: String, nowMillis: Long = System.currentTimeMillis()): String {
        val slug = displayName
            .lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(36)
            .ifBlank { "brand_font" }
        return "font_${slug}_${nowMillis}"
    }

    fun readUriFontData(
        context: Context,
        uri: Uri,
        requestedDisplayName: String = ""
    ): EncodedCustomFontPayload {
        val resolver = context.contentResolver
        var fileName = ""
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) fileName = cursor.getString(idx).orEmpty()
                }
            }
        } catch (_: Exception) {}

        if (fileName.isBlank()) {
            fileName = uri.lastPathSegment?.substringAfterLast('/') ?: "custom_font.ttf"
        }

        val rawBytes = resolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArrayOutputStream()
            val chunk = ByteArray(16_384)
            var total = 0
            while (true) {
                val read = input.read(chunk)
                if (read <= 0) break
                total += read
                if (total > MAX_RAW_FONT_BYTES) {
                    throw IllegalArgumentException(
                        "Font file is larger than 1.5 MB. Choose a lighter .ttf or .otf file."
                    )
                }
                buffer.write(chunk, 0, read)
            }
            buffer.toByteArray()
        } ?: throw IllegalStateException("Could not open selected font file.")

        return encodeFontBytesToPayload(
            bytes = rawBytes,
            rawFileName = fileName,
            requestedDisplayName = requestedDisplayName,
            tempValidationDir = context.cacheDir
        )
    }

    fun encodeFontBytesToPayload(
        bytes: ByteArray,
        rawFileName: String,
        requestedDisplayName: String = "",
        tempValidationDir: File? = null,
        verifyNativeTypeface: Boolean = Build.FINGERPRINT != "robolectric"
    ): EncodedCustomFontPayload {
        if (bytes.size < 12) {
            throw IllegalArgumentException("Invalid font file: file is empty or corrupted.")
        }
        if (bytes.size > MAX_RAW_FONT_BYTES) {
            throw IllegalArgumentException("Font file exceeds 1.5 MB limit.")
        }

        val format = detectFontFormat(bytes)
            ?: throw IllegalArgumentException("Unsupported file. Please choose a valid .ttf or .otf font file.")

        if (verifyNativeTypeface && tempValidationDir != null) {
            val verifyFile = File(tempValidationDir, "verify_font_${System.currentTimeMillis()}.$format")
            try {
                verifyFile.writeBytes(bytes)
                val parsed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    Typeface.Builder(verifyFile).build()
                } else {
                    Typeface.createFromFile(verifyFile)
                }
                if (parsed == null) {
                    throw IllegalArgumentException("Android could not parse this font file. Please pick another .ttf or .otf.")
                }
            } catch (e: IllegalArgumentException) {
                throw e
            } catch (e: Exception) {
                throw IllegalArgumentException("Corrupt font binary: ${e.localizedMessage ?: "unreadable"}")
            } finally {
                try { verifyFile.delete() } catch (_: Exception) {}
            }
        }

        val cleanFileName = rawFileName.substringAfterLast('/').substringAfterLast('\\')
            .ifBlank { "custom_font.$format" }
            .take(120)
        val cleanDisplayName = requestedDisplayName.trim()
            .ifBlank { suggestDisplayName(cleanFileName) }
            .take(60)

        val compressedBytes = ByteArrayOutputStream().use { baos ->
            GZIPOutputStream(baos).use { gzip ->
                gzip.write(bytes)
            }
            baos.toByteArray()
        }
        val encoded = GZ_PREFIX + Base64.encodeToString(compressedBytes, Base64.NO_WRAP)
        if (encoded.length > MAX_ENCODED_PAYLOAD_CHARS) {
            throw IllegalArgumentException(
                "Compressed font exceeds 750 KB cloud sync limit. Please choose a smaller or subset .ttf/.otf file."
            )
        }

        return EncodedCustomFontPayload(
            id = generateFontId(cleanDisplayName),
            displayName = cleanDisplayName,
            fileName = cleanFileName,
            format = format,
            fontDataBase64 = encoded,
            fileSizeBytes = bytes.size.toLong()
        )
    }

    fun decodePayloadToBytes(payload: String): ByteArray? {
        val trimmed = payload.trim()
        if (trimmed.isBlank() || trimmed.length > MAX_ENCODED_PAYLOAD_CHARS * 2) return null
        return try {
            if (trimmed.startsWith(GZ_PREFIX)) {
                val b64 = trimmed.removePrefix(GZ_PREFIX)
                val compressed = Base64.decode(b64, Base64.DEFAULT)
                GZIPInputStream(ByteArrayInputStream(compressed)).use { gzip ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16_384)
                    var total = 0
                    while (true) {
                        val r = gzip.read(buf)
                        if (r <= 0) break
                        total += r
                        if (total > MAX_DECOMPRESSED_BYTES) return null
                        out.write(buf, 0, r)
                    }
                    out.toByteArray()
                }
            } else {
                val clean = if (trimmed.contains("base64,")) trimmed.substringAfter("base64,") else trimmed
                val decoded = Base64.decode(clean, Base64.DEFAULT)
                if (decoded.size > MAX_DECOMPRESSED_BYTES) null else decoded
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to decode custom font payload: ${e.message}")
            null
        }
    }

    fun materializeAndRegisterFonts(context: Context?, fonts: List<CustomFontItem>) {
        if (context == null) return
        val dir = File(context.filesDir, "custom_fonts")
        if (!dir.exists()) {
            dir.mkdirs()
        }

        val activeFileNames = mutableSetOf<String>()
        val nextFamilies = HashMap<String, FontFamily>()
        val nextFiles = HashMap<String, File>()

        val dirCanonical = dir.canonicalPath
        for (item in fonts) {
            val safeId = item.id.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(100).ifBlank { continue }
            val safeExt = if (item.format.equals("otf", ignoreCase = true)) "otf" else "ttf"
            val targetName = "$safeId.$safeExt"
            val targetFile = File(dir, targetName)
            if (!targetFile.canonicalPath.startsWith(dirCanonical + File.separator)) continue

            val rawBytes = decodePayloadToBytes(item.fontDataBase64) ?: continue
            if (detectFontFormat(rawBytes) == null) continue

            if (!targetFile.exists() || targetFile.length().toInt() != rawBytes.size) {
                try {
                    targetFile.writeBytes(rawBytes)
                } catch (e: Exception) {
                    Log.w(TAG, "Unable to write custom font file ${targetFile.name}: ${e.message}")
                    continue
                }
            }

            activeFileNames.add(targetName)
            val family = FontFamily(
                Font(targetFile, FontWeight.Normal),
                Font(targetFile, FontWeight.Bold)
            )
            val nameKey = item.name.trim().lowercase()
            val idKey = "custom:${item.id.trim().lowercase()}"
            if (nameKey.isNotBlank()) {
                nextFamilies[nameKey] = family
                nextFiles[nameKey] = targetFile
            }
            nextFamilies[idKey] = family
            nextFiles[idKey] = targetFile
        }

        // Remove orphaned font files from deleted entries
        dir.listFiles()?.forEach { existingFile ->
            if (existingFile.name !in activeFileNames) {
                try { existingFile.delete() } catch (_: Exception) {}
            }
        }

        customFamiliesByKey.clear()
        customFamiliesByKey.putAll(nextFamilies)
        materializedFilesByKey.clear()
        materializedFilesByKey.putAll(nextFiles)
        bumpRegistryRevisionOnMainThread()
    }

    fun clearLoadedFonts(context: Context? = null) {
        customFamiliesByKey.clear()
        materializedFilesByKey.clear()
        context?.let {
            File(it.filesDir, "custom_fonts").listFiles()?.forEach { f ->
                try { f.delete() } catch (_: Exception) {}
            }
        }
        bumpRegistryRevisionOnMainThread()
    }

    private fun bumpRegistryRevisionOnMainThread() {
        try {
            val mainLooper = android.os.Looper.getMainLooper()
            if (mainLooper == null || android.os.Looper.myLooper() == mainLooper) {
                registryRevision++
            } else {
                android.os.Handler(mainLooper).post {
                    registryRevision++
                }
            }
        } catch (_: Throwable) {
            registryRevision++
        }
    }

    fun getCustomFontFamily(fontNameOrId: String?): FontFamily? {
        // Touch revision so Compose callers recompose when new fonts finish syncing
        @Suppress("UNUSED_VARIABLE")
        val rev = registryRevision
        val key = fontNameOrId?.trim()?.lowercase().orEmpty()
        if (key.isBlank()) return null
        return customFamiliesByKey[key]
    }

    fun getMaterializedFile(fontNameOrId: String?): File? {
        val key = fontNameOrId?.trim()?.lowercase().orEmpty()
        if (key.isBlank()) return null
        return materializedFilesByKey[key]
    }

    fun resolveBuiltInFontFamilyOrNull(fontName: String?): FontFamily? {
        return when (fontName?.trim()?.lowercase().orEmpty()) {
            "kannada", "noto sans kannada", "noto_sans_kannada", "noto" -> NotoSansKannadaFamily
            "noto serif kannada", "noto_serif_kannada" -> NotoSerifKannadaFamily
            "anek kannada", "anek_kannada", "anek" -> AnekKannadaFamily
            "hubballi" -> HubballiFamily
            "baloo", "baloo tamma", "baloo_tamma_2" -> BalooTammaFamily
            "poppins" -> PoppinsFamily
            "playfair", "playfair display", "playfair_display" -> PlayfairDisplayFamily
            "roboto_mono", "roboto mono" -> RobotoMonoFamily
            "serif" -> FontFamily.Serif
            "monospace" -> FontFamily.Monospace
            "cursive" -> FontFamily.Cursive
            else -> null
        }
    }

    fun resolveFontFamily(
        fontName: String?,
        fallbackGlobalFont: String = activeGlobalFontName
    ): FontFamily {
        val clean = fontName?.trim().orEmpty()
        if (clean.isBlank() || clean.equals("Default", ignoreCase = true)) {
            val globalClean = fallbackGlobalFont.trim()
            if (globalClean.isBlank() || globalClean.equals("Default", ignoreCase = true)) {
                return FontFamily.Default
            }
            return resolveBuiltInFontFamilyOrNull(globalClean)
                ?: getCustomFontFamily(globalClean)
                ?: FontFamily.Default
        }
        return resolveBuiltInFontFamilyOrNull(clean)
            ?: getCustomFontFamily(clean)
            ?: run {
                val globalClean = fallbackGlobalFont.trim()
                if (globalClean.isBlank() || globalClean.equals("Default", ignoreCase = true) || globalClean.equals(clean, ignoreCase = true)) {
                    FontFamily.Default
                } else {
                    resolveBuiltInFontFamilyOrNull(globalClean)
                        ?: getCustomFontFamily(globalClean)
                        ?: FontFamily.Default
                }
            }
    }
}
