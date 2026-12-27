package com.example.util

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest

data class ExtractedApkMetadata(
    val versionName: String,
    val versionCode: Int,
    val packageName: String,
    val appLabel: String,
    val fileName: String,
    val fileSizeBytes: Long,
    val sha256Checksum: String,
    val stagedTempFile: File,
    val isPackageMatch: Boolean,
    val extractedFromManifest: Boolean
) {
    fun formattedSize(): String {
        if (fileSizeBytes <= 0L) return "0 KB"
        val kb = fileSizeBytes / 1024.0
        val mb = kb / 1024.0
        return if (mb >= 1.0) String.format(java.util.Locale.US, "%.2f MB", mb)
        else String.format(java.util.Locale.US, "%.0f KB", kb)
    }
}

object ApkMetadataExtractor {
    const val MAX_APK_SIZE_BYTES = 500L * 1024L * 1024L // 500 MB safety ceiling
    private const val INSPECT_DIR_NAME = "apk_inspect"

    /**
     * Copies a user-selected APK Uri into a strictly confined app cache directory, validates
     * its ZIP/APK signature, computes SHA-256, and automatically extracts versionName,
     * versionCode (build code), and packageName from the APK's AndroidManifest.
     */
    fun inspectApkUri(context: Context, uri: Uri): ExtractedApkMetadata {
        val rawFileName = resolveDisplayName(context, uri)
            .ifBlank { "CityVoice_Update.apk" }
        val safeBaseName = sanitizeFileName(rawFileName)

        val inspectDir = File(context.cacheDir, INSPECT_DIR_NAME).apply { mkdirs() }
        val inspectCanonical = inspectDir.canonicalPath
        val tempFile = File(inspectDir, "staged_${System.currentTimeMillis()}_$safeBaseName")
        require(tempFile.canonicalPath.startsWith(inspectCanonical + File.separator)) {
            "Invalid APK file path."
        }

        val digest = MessageDigest.getInstance("SHA-256")
        var totalBytes = 0L

        val inputStream = context.contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("Unable to open the selected APK file.")

        try {
            inputStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var bytesRead: Int
                    while (input.read(buffer).also { bytesRead = it } != -1) {
                        totalBytes += bytesRead
                        if (totalBytes > MAX_APK_SIZE_BYTES) {
                            throw IllegalArgumentException("APK file exceeds the 500 MB upload limit.")
                        }
                        digest.update(buffer, 0, bytesRead)
                        output.write(buffer, 0, bytesRead)
                    }
                    output.flush()
                }
            }

            if (totalBytes < 4L || !hasZipMagicHeader(tempFile)) {
                throw IllegalArgumentException("Selected file is not a valid Android .apk package.")
            }

            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            return inspectApkFile(
                context = context,
                apkFile = tempFile,
                originalFileName = safeBaseName,
                fileSizeBytes = totalBytes,
                sha256Checksum = sha256
            )
        } catch (e: Exception) {
            try { tempFile.delete() } catch (_: Exception) {}
            throw e
        }
    }

    /**
     * Extracts versionName, versionCode, and packageName from a local APK file using
     * Android's PackageManager.getPackageArchiveInfo.
     */
    fun inspectApkFile(
        context: Context,
        apkFile: File,
        originalFileName: String = apkFile.name,
        fileSizeBytes: Long = apkFile.length(),
        sha256Checksum: String = computeSha256(apkFile)
    ): ExtractedApkMetadata {
        if (!apkFile.exists() || apkFile.length() < 4L || !hasZipMagicHeader(apkFile)) {
            throw IllegalArgumentException("File is not a valid Android .apk archive.")
        }

        val pm = context.packageManager
        val pkgInfo = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(
                    apkFile.absolutePath,
                    PackageManager.PackageInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(apkFile.absolutePath, 0)
            }
        } catch (_: Throwable) {
            null
        }

        if (pkgInfo != null) {
            val extractedVersionName = pkgInfo.versionName?.trim().orEmpty()
            val extractedVersionCodeLong = PackageInfoCompat.getLongVersionCode(pkgInfo)
            val extractedVersionCode = extractedVersionCodeLong
                .coerceIn(1L, Int.MAX_VALUE.toLong())
                .toInt()
            val extractedPackage = pkgInfo.packageName.orEmpty().trim()
            val extractedLabel = try {
                pkgInfo.applicationInfo?.let { appInfo ->
                    appInfo.sourceDir = apkFile.absolutePath
                    appInfo.publicSourceDir = apkFile.absolutePath
                    pm.getApplicationLabel(appInfo)?.toString()?.trim().orEmpty()
                }.orEmpty()
            } catch (_: Throwable) {
                ""
            }

            if (extractedVersionName.isNotBlank() && extractedVersionCode > 0) {
                return ExtractedApkMetadata(
                    versionName = extractedVersionName,
                    versionCode = extractedVersionCode,
                    packageName = extractedPackage,
                    appLabel = extractedLabel.ifBlank { "CityVoice" },
                    fileName = sanitizeFileName(originalFileName),
                    fileSizeBytes = fileSizeBytes,
                    sha256Checksum = sha256Checksum,
                    stagedTempFile = apkFile,
                    isPackageMatch = extractedPackage.isBlank() ||
                        extractedPackage.equals(context.packageName, ignoreCase = true),
                    extractedFromManifest = true
                )
            }
        }

        // Fallback parser only when manifest info cannot be read (e.g. non-binary test archive)
        val fallback = parseVersionFromFileName(originalFileName)
            ?: throw IllegalArgumentException(
                "Could not read AndroidManifest version from APK. Please select a valid signed Android .apk file."
            )

        return ExtractedApkMetadata(
            versionName = fallback.first,
            versionCode = fallback.second,
            packageName = context.packageName,
            appLabel = "CityVoice",
            fileName = sanitizeFileName(originalFileName),
            fileSizeBytes = fileSizeBytes,
            sha256Checksum = sha256Checksum,
            stagedTempFile = apkFile,
            isPackageMatch = true,
            extractedFromManifest = false
        )
    }

    fun parseVersionFromFileName(fileName: String): Pair<String, Int>? {
        val clean = fileName.trim()
        val versionMatch = Regex("""(?:^|[_\-\s])v?(\d+\.\d+(?:\.\d+)?)(?:[_\-\s.]|$)""", RegexOption.IGNORE_CASE)
            .find(clean)
        val buildMatch = Regex("""(?:build|code|b|vc)[_\-\s]?(\d+)""", RegexOption.IGNORE_CASE)
            .find(clean)
        val versionName = versionMatch?.groupValues?.getOrNull(1)?.trim().orEmpty()
        if (versionName.isBlank()) return null
        val buildCode = buildMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: deriveSyntheticBuildCode(versionName)
        return versionName to buildCode.coerceAtLeast(1)
    }

    private fun deriveSyntheticBuildCode(versionName: String): Int {
        val parts = versionName.split('.').mapNotNull { it.toIntOrNull() }
        val major = parts.getOrElse(0) { 1 }
        val minor = parts.getOrElse(1) { 0 }
        val patch = parts.getOrElse(2) { 0 }
        return (major * 10000 + minor * 100 + patch).coerceAtLeast(1)
    }

    fun hasZipMagicHeader(file: File): Boolean {
        if (!file.exists() || file.length() < 4L) return false
        return try {
            FileInputStream(file).use { fis ->
                val header = ByteArray(4)
                val read = fis.read(header)
                read == 4 &&
                    header[0] == 0x50.toByte() && // 'P'
                    header[1] == 0x4B.toByte() && // 'K'
                    header[2] == 0x03.toByte() &&
                    header[3] == 0x04.toByte()
            }
        } catch (_: Exception) {
            false
        }
    }

    fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(64 * 1024)
            var n: Int
            while (fis.read(buf).also { n = it } != -1) {
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun sanitizeFileName(rawName: String): String {
        val base = rawName.substringAfterLast('/').substringAfterLast('\\').trim()
        val hasApkExt = base.endsWith(".apk", ignoreCase = true)
        val stem = if (hasApkExt) base.dropLast(4) else base
        val cleanedStem = stem
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .replace(Regex("\\.{2,}"), "_")
            .trim('.', '_', ' ')
            .take(116)
            .ifBlank { "CityVoice_Update" }
        return "$cleanedStem.apk"
    }

    fun cleanupStagedFile(file: File?) {
        if (file == null) return
        try {
            if (file.exists()) file.delete()
        } catch (_: Exception) {}
    }

    fun cleanupAllStagedFiles(context: Context) {
        try {
            val dir = File(context.cacheDir, INSPECT_DIR_NAME)
            if (dir.exists()) {
                dir.listFiles()?.forEach { runCatching { it.delete() } }
            }
        } catch (_: Exception) {}
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = cursor.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        } catch (_: Exception) {}
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "CityVoice_Update.apk"
    }
}
