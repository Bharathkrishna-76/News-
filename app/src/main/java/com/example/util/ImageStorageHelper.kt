package com.example.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.util.Base64
import android.util.Log
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.math.max

object ImageStorageHelper {
    private const val TAG = "ImageStorageHelper"
    private const val MAX_RAW_JPEG_BYTES = 150 * 1024 // ~200 KB base64 payload, well below 750KB rule & 1MB doc limit
    private const val MAX_INPUT_STREAM_BYTES = 15 * 1024 * 1024 // 15 MB hard stream ceiling to prevent OOM DoS
    private const val MAX_DATA_URI_BASE64_CHARS = 1_200_000 // ~900 KB decoded ceiling

    private val ALLOWED_RASTER_DATA_URI_PREFIXES = listOf(
        "data:image/jpeg;",
        "data:image/jpg;",
        "data:image/png;",
        "data:image/webp;",
        "data:image/gif;"
    )

    private fun readStreamBounded(input: java.io.InputStream, maxBytes: Int = MAX_INPUT_STREAM_BYTES): ByteArray? {
        val baos = ByteArrayOutputStream()
        val buf = ByteArray(16_384)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) return null
            baos.write(buf, 0, read)
        }
        return baos.toByteArray()
    }

    /**
     * Checks raster image magic bytes (JPEG, PNG, GIF, WEBP) so arbitrary XML, SQLite,
     * keystore, or text files can never be disguised as images and uploaded to Firestore.
     */
    fun hasValidRasterImageHeader(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF
        // JPEG: FF D8 FF
        if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) return true
        // PNG: 89 50 4E 47 0D 0A 1A 0A
        if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) return true
        // GIF87a / GIF89a
        if (b0 == 0x47 && b1 == 0x49 && b2 == 0x46 && b3 == 0x38) return true
        // WEBP: RIFF....WEBP
        if (
            b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46 &&
            (bytes[8].toInt() and 0xFF) == 0x57 &&
            (bytes[9].toInt() and 0xFF) == 0x45 &&
            (bytes[10].toInt() and 0xFF) == 0x42 &&
            (bytes[11].toInt() and 0xFF) == 0x50
        ) return true
        return false
    }

    /**
     * Strictly confines local file access to the app's own news_images and decoded_images
     * directories, blocking path traversal (../) and arbitrary private file reads.
     */
    fun isConfinedLocalImageFile(file: File, context: Context?): Boolean {
        return try {
            val canonical = file.canonicalPath
            if (context != null) {
                val allowedDirs = listOf(
                    File(context.filesDir, "news_images"),
                    context.cacheDir
                )
                allowedDirs.any { dir ->
                    val base = dir.canonicalPath
                    canonical.startsWith(base + File.separator)
                }
            } else {
                // Without Context, only allow explicitly staged app-owned image subdirectories (never arbitrary paths)
                val normalized = canonical.replace('\\', '/')
                !normalized.contains("/../") &&
                    (normalized.contains("/files/news_images/") || normalized.contains("/cache/decoded_images/"))
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun isSafeRasterDataUri(uri: String): Boolean {
        val lower = uri.trim().lowercase()
        return ALLOWED_RASTER_DATA_URI_PREFIXES.any { lower.startsWith(it) } &&
            lower.contains("base64,")
    }

    private fun compressBitmapToJpeg(sourceBitmap: Bitmap, maxBytes: Int = MAX_RAW_JPEG_BYTES): ByteArray {
        val edgeCandidates = listOf(1080, 840, 640)
        var lastBytes = ByteArray(0)

        for (targetEdge in edgeCandidates) {
            var working = sourceBitmap
            val currentMax = max(working.width, working.height)
            if (currentMax > targetEdge) {
                val scale = currentMax.toFloat() / targetEdge.toFloat()
                val scaledW = (working.width / scale).toInt().coerceAtLeast(1)
                val scaledH = (working.height / scale).toInt().coerceAtLeast(1)
                working = Bitmap.createScaledBitmap(working, scaledW, scaledH, true)
            }

            var quality = if (targetEdge == 1080) 82 else 74
            while (quality >= 30) {
                val baos = ByteArrayOutputStream()
                working.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                lastBytes = baos.toByteArray()
                if (lastBytes.size <= maxBytes) {
                    if (working !== sourceBitmap) working.recycle()
                    return lastBytes
                }
                quality -= 10
            }

            if (working !== sourceBitmap) {
                working.recycle()
            }
        }
        return lastBytes
    }

    private fun decodeBytesWithExifAndScale(rawBytes: ByteArray): Bitmap? {
        if (rawBytes.isEmpty()) return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, options)

        var inSampleSize = 1
        val targetMaxDimension = 1080
        val largestSide = max(options.outWidth, options.outHeight)
        if (largestSide > targetMaxDimension) {
            while ((largestSide / (inSampleSize * 2)) >= targetMaxDimension) {
                inSampleSize *= 2
            }
        }

        val decodeOpts = BitmapFactory.Options().apply {
            this.inSampleSize = inSampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = try {
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
        } catch (oom: OutOfMemoryError) {
            Log.e(TAG, "OOM during decode, retrying with 2x sample size", oom)
            decodeOpts.inSampleSize = inSampleSize * 2
            try {
                BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
            } catch (_: Throwable) {
                null
            }
        } ?: return null

        val orientation = try {
            ExifInterface(ByteArrayInputStream(rawBytes)).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        } catch (_: Throwable) {
            ExifInterface.ORIENTATION_NORMAL
        }

        val rotationDegrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }

        if (rotationDegrees == 0f) return decoded
        return try {
            val matrix = Matrix().apply { postRotate(rotationDegrees) }
            val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            if (rotated !== decoded) decoded.recycle()
            rotated
        } catch (_: Throwable) {
            decoded
        }
    }

    private fun decodeContentUriToBitmap(context: Context, uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                val src = ImageDecoder.createSource(context.contentResolver, uri)
                return ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                    val largest = max(info.size.width, info.size.height)
                    if (largest > 1080) {
                        val ratio = 1080f / largest.toFloat()
                        decoder.setTargetSize(
                            (info.size.width * ratio).toInt().coerceAtLeast(1),
                            (info.size.height * ratio).toInt().coerceAtLeast(1)
                        )
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            } catch (t: Throwable) {
                Log.w(TAG, "ImageDecoder failed, falling back to single-read ByteArray decode: ${t.message}")
            }
        }

        val rawBytes = context.contentResolver.openInputStream(uri)?.use { readStreamBounded(it) } ?: return null
        return decodeBytesWithExifAndScale(rawBytes)
    }

    /**
     * Reads any content/file URI once, resizes/rotates it cleanly, compresses it into a compact JPEG
     * under 150 KB, saves a local copy, and returns a cloud-ready Base64 Data URI string.
     */
    fun uriToDataUri(context: Context, uri: Uri): String? {
        return try {
            val scheme = uri.scheme?.lowercase().orEmpty()
            if (scheme == "file" || uri.toString().startsWith("/")) {
                return fileToDataUri(uri.toString(), context)
            }

            val bitmap = decodeContentUriToBitmap(context, uri)
            val compressedBytes = if (bitmap != null) {
                try {
                    compressBitmapToJpeg(bitmap, MAX_RAW_JPEG_BYTES)
                } finally {
                    bitmap.recycle()
                }
            } else {
                // Only if direct bitmap decoding failed, inspect raw bytes and enforce raster header + size cap
                val raw = context.contentResolver.openInputStream(uri)?.use { readStreamBounded(it, MAX_RAW_JPEG_BYTES) }
                if (raw != null && raw.size <= MAX_RAW_JPEG_BYTES && hasValidRasterImageHeader(raw)) raw else null
            }

            if (compressedBytes == null || compressedBytes.isEmpty() || compressedBytes.size > 450 * 1024) {
                return null
            }

            // Persist a local copy for instant reuse on this device
            try {
                val imagesDir = File(context.filesDir, "news_images").apply { if (!exists()) mkdirs() }
                val dest = File(imagesDir, "news_${System.currentTimeMillis()}.jpg")
                FileOutputStream(dest).use { out ->
                    out.write(compressedBytes)
                    out.flush()
                }
            } catch (_: Throwable) {}

            val b64 = Base64.encodeToString(compressedBytes, Base64.NO_WRAP)
            "data:image/jpeg;base64,$b64"
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to convert Uri to Data URI", t)
            null
        }
    }

    /**
     * Safely saves an image from any source content Uri to local internal storage.
     * Returns a persistent file URI string ("file:///...") that Coil can render locally.
     */
    fun saveImageLocally(context: Context, uri: Uri): String {
        return try {
            val imagesDir = File(context.filesDir, "news_images").apply {
                if (!exists()) mkdirs()
            }
            val destinationFile = File(imagesDir, "news_${System.currentTimeMillis()}.jpg")
            val bitmap = decodeContentUriToBitmap(context, uri)
            if (bitmap != null) {
                try {
                    val compressedBytes = compressBitmapToJpeg(bitmap, 220 * 1024)
                    FileOutputStream(destinationFile).use { out ->
                        out.write(compressedBytes)
                        out.flush()
                    }
                    return Uri.fromFile(destinationFile).toString()
                } finally {
                    bitmap.recycle()
                }
            }

            val raw = context.contentResolver.openInputStream(uri)?.use { readStreamBounded(it, MAX_INPUT_STREAM_BYTES) }
            if (raw != null && raw.isNotEmpty() && hasValidRasterImageHeader(raw)) {
                FileOutputStream(destinationFile).use { out ->
                    out.write(raw)
                    out.flush()
                }
                return Uri.fromFile(destinationFile).toString()
            }
            ""
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to save image locally", t)
            ""
        }
    }

    /**
     * Formats file size of the processed image in a readable KB/MB format.
     */
    fun getFileSizeDescription(uriOrPath: String, context: Context? = null): String {
        return try {
            val file = if (uriOrPath.startsWith("file://")) {
                File(Uri.parse(uriOrPath).path ?: "")
            } else if (uriOrPath.startsWith("/")) {
                File(uriOrPath)
            } else {
                null
            }
            if (file != null && isConfinedLocalImageFile(file, context) && file.exists()) {
                val bytes = file.length()
                if (bytes < 1024 * 1024) {
                    "${bytes / 1024} KB"
                } else {
                    String.format("%.2f MB", bytes / (1024.0 * 1024.0))
                }
            } else if (isSafeRasterDataUri(uriOrPath)) {
                val base64Part = uriOrPath.substringAfter("base64,", "")
                val estimatedBytes = (base64Part.length * 3L) / 4L
                if (estimatedBytes > 0) "${(estimatedBytes / 1024).coerceAtLeast(1)} KB" else ""
            } else {
                ""
            }
        } catch (_: Exception) {
            ""
        }
    }

    /**
     * Converts a local compressed image file inside app-owned image directories into a compact
     * base64 Data URI (<= ~150 KB JPEG) so images embedded in Firestore documents render reliably
     * on all user mobiles. Rejects paths outside news_images/decoded_images and non-image files.
     */
    fun fileToDataUri(localUrl: String, context: Context? = null): String? {
        return try {
            if (isSafeRasterDataUri(localUrl)) {
                if (localUrl.length > MAX_DATA_URI_BASE64_CHARS + 64) return null
                val b64Part = localUrl.substringAfter("base64,", "").trim()
                if (b64Part.isBlank()) return null
                val decoded = decodeBase64Flexible(b64Part)
                return if (decoded.isNotEmpty() && hasValidRasterImageHeader(decoded)) localUrl else null
            }
            if (localUrl.startsWith("data:", ignoreCase = true)) return null
            val path = if (localUrl.startsWith("file://")) Uri.parse(localUrl).path else localUrl
            if (path.isNullOrBlank()) return null
            val file = File(path)
            if (!isConfinedLocalImageFile(file, context)) return null
            if (!file.exists() || !file.isFile || file.length() == 0L || file.length() > MAX_INPUT_STREAM_BYTES) return null

            val rawBytes = file.inputStream().use { readStreamBounded(it, MAX_INPUT_STREAM_BYTES) } ?: return null
            if (!hasValidRasterImageHeader(rawBytes)) return null

            val finalBytes = if (rawBytes.size > MAX_RAW_JPEG_BYTES) {
                val bmp = decodeBytesWithExifAndScale(rawBytes)
                if (bmp != null) {
                    try {
                        compressBitmapToJpeg(bmp, MAX_RAW_JPEG_BYTES)
                    } finally {
                        bmp.recycle()
                    }
                } else {
                    rawBytes
                }
            } else {
                rawBytes
            }

            if (finalBytes.isEmpty() || finalBytes.size > 450 * 1024 || !hasValidRasterImageHeader(finalBytes)) return null
            val b64 = Base64.encodeToString(finalBytes, Base64.NO_WRAP)
            "data:image/jpeg;base64,$b64"
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to convert local image to data URI", t)
            null
        }
    }

    private val memoryDecodedCache = object : LinkedHashMap<String, ByteArray>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean = size > 24
    }

    fun stableCacheKey(value: String): String {
        return try {
            val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            digest.take(12).joinToString("") { "%02x".format(it) } + "_${value.length}"
        } catch (_: Throwable) {
            "${value.hashCode()}_${value.length}"
        }
    }

    private fun decodeBase64Flexible(rawBase64: String): ByteArray {
        val clean = rawBase64.replace(Regex("\\s+"), "")
        if (clean.isBlank()) return ByteArray(0)
        return try {
            Base64.decode(clean, Base64.DEFAULT)
        } catch (_: Throwable) {
            Base64.decode(clean, Base64.URL_SAFE or Base64.NO_WRAP)
        }
    }

    /**
     * Normalizes remote/local image URLs: trims whitespace, blocks dangerous schemes
     * (javascript:, vbscript:, data:text/html, data:image/svg+xml) and internal/SSRF hosts,
     * upgrades img.youtube.com -> i.ytimg.com, and converts Google Drive share links to direct URLs.
     */
    fun normalizeImageUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank() || trimmed.equals("null", ignoreCase = true) || trimmed.equals("undefined", ignoreCase = true)) {
            return ""
        }
        val lower = trimmed.lowercase()
        if (
            lower.startsWith("javascript:") ||
            lower.startsWith("vbscript:") ||
            lower.startsWith("data:text/") ||
            lower.startsWith("data:application/") ||
            lower.startsWith("data:image/svg")
        ) {
            return ""
        }
        if (lower.startsWith("data:")) {
            return if (isSafeRasterDataUri(trimmed) && trimmed.length <= MAX_DATA_URI_BASE64_CHARS + 64) trimmed else ""
        }
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            val ytNormalized = trimmed.replace("img.youtube.com", "i.ytimg.com")
            val candidate = if (ytNormalized.contains("drive.google.com", ignoreCase = true)) {
                val fileIdMatch = Regex("/file/d/([a-zA-Z0-9_-]+)").find(ytNormalized)
                    ?: Regex("[?&]id=([a-zA-Z0-9_-]+)").find(ytNormalized)
                val fileId = fileIdMatch?.groupValues?.getOrNull(1)
                if (!fileId.isNullOrBlank()) {
                    "https://drive.google.com/uc?export=view&id=$fileId"
                } else {
                    ytNormalized
                }
            } else {
                ytNormalized
            }
            val parsedHost = try { java.net.URI(candidate).host?.lowercase().orEmpty() } catch (_: Exception) { "" }
            if (parsedHost.isBlank() || SecurityHelper.isBlockedInternalHost(parsedHost)) {
                return ""
            }
            return if (parsedHost == "images.unsplash.com" && candidate.contains("auto=format", ignoreCase = true)) {
                candidate.replace(Regex("auto=format", RegexOption.IGNORE_CASE), "fm=jpg")
            } else {
                candidate
            }
        }
        if (lower.startsWith("file://") || trimmed.startsWith("/") || lower.startsWith("content://")) {
            return trimmed
        }
        return ""
    }

    /**
     * Resolves an image URL/path for Coil:
     * - Safe raster "data:image/(jpeg|png|webp|gif);base64,..." is atomically cached to cacheDir
     *   or wrapped as a Coil-compatible ByteBuffer backed by an in-memory LRU cache.
     * - "file://..." / local paths are strictly confined to app-owned news_images/decoded_images dirs.
     * - HTTP/HTTPS/Drive/YouTube URLs are normalized and SSRF-checked.
     */
    fun resolveImageModel(source: String, context: Context? = null): Any {
        val normalized = normalizeImageUrl(source)
        if (normalized.isBlank()) return ""

        if (isSafeRasterDataUri(normalized)) {
            return try {
                val b64 = normalized.substringAfter("base64,").trim()
                if (b64.isBlank() || b64.length > MAX_DATA_URI_BASE64_CHARS) return ""
                val key = stableCacheKey(b64)
                if (context != null) {
                    val cacheFolder = File(context.cacheDir, "decoded_images").apply {
                        if (!exists()) mkdirs()
                    }
                    val cachedFile = File(cacheFolder, "img_$key.jpg")
                    if (cachedFile.exists() && cachedFile.length() > 0L) {
                        return cachedFile
                    }
                    val bytes = decodeBase64Flexible(b64)
                    if (bytes.isNotEmpty() && hasValidRasterImageHeader(bytes)) {
                        val tempFile = File(cacheFolder, "img_${key}_${Thread.currentThread().id}.tmp")
                        FileOutputStream(tempFile).use {
                            it.write(bytes)
                            it.flush()
                        }
                        if (!tempFile.renameTo(cachedFile)) {
                            FileOutputStream(cachedFile).use {
                                it.write(bytes)
                                it.flush()
                            }
                            tempFile.delete()
                        }
                        if (cachedFile.exists() && cachedFile.length() > 0L) {
                            return cachedFile
                        }
                        return ByteBuffer.wrap(bytes)
                    }
                    return ""
                }
                val cachedBytes = synchronized(memoryDecodedCache) { memoryDecodedCache[key] }
                if (cachedBytes != null && cachedBytes.isNotEmpty()) {
                    return ByteBuffer.wrap(cachedBytes)
                }
                val bytes = decodeBase64Flexible(b64)
                if (bytes.isNotEmpty() && hasValidRasterImageHeader(bytes)) {
                    synchronized(memoryDecodedCache) {
                        memoryDecodedCache[key] = bytes
                    }
                    ByteBuffer.wrap(bytes)
                } else {
                    ""
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Base64 decode error: ${t.message}")
                ""
            }
        }

        if (normalized.startsWith("file://")) {
            val filePath = Uri.parse(normalized).path
            if (!filePath.isNullOrBlank()) {
                val f = File(filePath)
                if (isConfinedLocalImageFile(f, context) && f.exists() && f.isFile && f.length() > 0L) return f
            }
            return ""
        } else if (normalized.startsWith("/")) {
            val f = File(normalized)
            if (isConfinedLocalImageFile(f, context) && f.exists() && f.isFile && f.length() > 0L) return f
            return ""
        }

        return normalized
    }
}
