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

        val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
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
                return fileToDataUri(uri.toString())
            }

            val bitmap = decodeContentUriToBitmap(context, uri)
            val compressedBytes = if (bitmap != null) {
                try {
                    compressBitmapToJpeg(bitmap, MAX_RAW_JPEG_BYTES)
                } finally {
                    bitmap.recycle()
                }
            } else {
                // Only if direct bitmap decoding failed, inspect raw bytes via decodeBytesWithExifAndScale
                val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (raw != null && raw.size <= MAX_RAW_JPEG_BYTES) raw else null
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

            val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            if (raw != null && raw.isNotEmpty()) {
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
    fun getFileSizeDescription(uriOrPath: String): String {
        return try {
            val file = if (uriOrPath.startsWith("file://")) {
                File(Uri.parse(uriOrPath).path ?: "")
            } else if (uriOrPath.startsWith("/")) {
                File(uriOrPath)
            } else {
                null
            }
            if (file != null && file.exists()) {
                val bytes = file.length()
                if (bytes < 1024 * 1024) {
                    "${bytes / 1024} KB"
                } else {
                    String.format("%.2f MB", bytes / (1024.0 * 1024.0))
                }
            } else if (uriOrPath.startsWith("data:image")) {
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
     * Converts a local compressed image file into a compact base64 Data URI (<= ~150 KB JPEG)
     * so images embedded in Firestore documents render reliably on all user mobiles.
     */
    fun fileToDataUri(localUrl: String): String? {
        return try {
            if (localUrl.startsWith("data:image", ignoreCase = true)) return localUrl
            val path = if (localUrl.startsWith("file://")) Uri.parse(localUrl).path else localUrl
            if (path.isNullOrBlank()) return null
            val file = File(path)
            if (!file.exists() || file.length() == 0L) return null

            val rawBytes = file.readBytes()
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

            if (finalBytes.isEmpty() || finalBytes.size > 450 * 1024) return null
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
     * Normalizes remote/local image URLs: trims whitespace, upgrades img.youtube.com -> i.ytimg.com,
     * and converts Google Drive share links to direct viewable URLs.
     */
    fun normalizeImageUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank() || trimmed.equals("null", ignoreCase = true) || trimmed.equals("undefined", ignoreCase = true)) {
            return ""
        }
        val ytNormalized = trimmed.replace("img.youtube.com", "i.ytimg.com")
        if (ytNormalized.contains("drive.google.com", ignoreCase = true)) {
            val fileIdMatch = Regex("/file/d/([a-zA-Z0-9_-]+)").find(ytNormalized)
                ?: Regex("[?&]id=([a-zA-Z0-9_-]+)").find(ytNormalized)
            val fileId = fileIdMatch?.groupValues?.getOrNull(1)
            if (!fileId.isNullOrBlank()) {
                return "https://drive.google.com/uc?export=view&id=$fileId"
            }
        }
        return ytNormalized
    }

    /**
     * Resolves an image URL/path for Coil:
     * - "data:image/...;base64,..." is atomically cached to a deterministic File in cacheDir (when context != null)
     *   or wrapped as a Coil-compatible ByteBuffer backed by an in-memory LRU cache (when context == null).
     * - "file://..." / local paths resolve to File when they exist.
     * - HTTP/HTTPS/Drive/YouTube URLs are normalized cleanly.
     */
    fun resolveImageModel(source: String, context: Context? = null): Any {
        val normalized = normalizeImageUrl(source)
        if (normalized.isBlank()) return ""

        if (normalized.startsWith("data:image", ignoreCase = true) && normalized.contains("base64,", ignoreCase = true)) {
            return try {
                val b64 = normalized.substringAfter("base64,").trim()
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
                    if (bytes.isNotEmpty()) {
                        val tempFile = File(cacheFolder, "img_${key}.tmp")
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
                }
                val cachedBytes = synchronized(memoryDecodedCache) { memoryDecodedCache[key] }
                if (cachedBytes != null && cachedBytes.isNotEmpty()) {
                    return ByteBuffer.wrap(cachedBytes)
                }
                val bytes = decodeBase64Flexible(b64)
                if (bytes.isNotEmpty()) {
                    synchronized(memoryDecodedCache) {
                        memoryDecodedCache[key] = bytes
                    }
                    ByteBuffer.wrap(bytes)
                } else {
                    normalized
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Base64 decode error: ${t.message}")
                normalized
            }
        }

        if (normalized.startsWith("file://")) {
            val filePath = Uri.parse(normalized).path
            if (!filePath.isNullOrBlank()) {
                val f = File(filePath)
                if (f.exists() && f.length() > 0L) return f
            }
        } else if (normalized.startsWith("/")) {
            val f = File(normalized)
            if (f.exists() && f.length() > 0L) return f
        }

        return normalized
    }
}
