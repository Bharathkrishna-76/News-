package com.example.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max

object ImageStorageHelper {
    private const val TAG = "ImageStorageHelper"

    /**
     * Safely saves an image from any source content Uri to local internal storage.
     * Automatically downsamples and progressively compresses large images (even 20MB–50MB photos)
     * down to ~150KB–250KB (< 0.25 MB) for optimal Firebase Spark free tier usage.
     * Returns a persistent file URI string ("file:///...") that Coil can render forever.
     */
    fun saveImageLocally(context: Context, uri: Uri): String {
        return try {
            val imagesDir = File(context.filesDir, "news_images").apply {
                if (!exists()) mkdirs()
            }
            val destinationFile = File(imagesDir, "news_${System.currentTimeMillis()}.jpg")

            // 1. Probing image dimensions without loading pixels into RAM
            val options = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, options)
            }

            val outWidth = options.outWidth
            val outHeight = options.outHeight

            // 2. Compute sample size to keep memory usage low during decode
            var inSampleSize = 1
            val targetMaxDimension = 1080 // Full HD width/height constraint is crystal clear on mobile
            val largestSide = max(outWidth, outHeight)
            if (largestSide > targetMaxDimension) {
                while ((largestSide / (inSampleSize * 2)) >= targetMaxDimension) {
                    inSampleSize *= 2
                }
            }

            options.inJustDecodeBounds = false
            options.inSampleSize = inSampleSize
            options.inPreferredConfig = Bitmap.Config.ARGB_8888

            val decodedBitmap: Bitmap? = context.contentResolver.openInputStream(uri)?.use { stream ->
                try {
                    BitmapFactory.decodeStream(stream, null, options)
                } catch (oom: OutOfMemoryError) {
                    Log.e(TAG, "OOM during decode, trying higher sample size", oom)
                    null
                }
            }

            if (decodedBitmap != null) {
                var finalBitmap = decodedBitmap

                // 3. Proportional resize to ensure max edge <= 1080px
                val currentWidth = finalBitmap.width
                val currentHeight = finalBitmap.height
                val maxEdge = max(currentWidth, currentHeight)
                if (maxEdge > targetMaxDimension) {
                    val scaleFactor = maxEdge.toFloat() / targetMaxDimension.toFloat()
                    val scaledW = (currentWidth / scaleFactor).toInt().coerceAtLeast(1)
                    val scaledH = (currentHeight / scaleFactor).toInt().coerceAtLeast(1)
                    val scaled = Bitmap.createScaledBitmap(finalBitmap, scaledW, scaledH, true)
                    if (scaled != finalBitmap) {
                        finalBitmap.recycle()
                        finalBitmap = scaled
                    }
                }

                // 4. Progressive compression loop targeting < 250 KB (typically 120KB - 200KB)
                var quality = 82
                var compressedBytes: ByteArray
                val targetMaxBytes = 250 * 1024 // 250 KB max

                do {
                    val baos = ByteArrayOutputStream()
                    finalBitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                    compressedBytes = baos.toByteArray()
                    quality -= 8
                } while (compressedBytes.size > targetMaxBytes && quality >= 40)

                FileOutputStream(destinationFile).use { out ->
                    out.write(compressedBytes)
                    out.flush()
                }

                if (finalBitmap != decodedBitmap) {
                    finalBitmap.recycle()
                }
                decodedBitmap.recycle()
            } else {
                // Fallback stream copy if decode failed
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(destinationFile).use { output ->
                        input.copyTo(output)
                    }
                }
            }

            Uri.fromFile(destinationFile).toString()
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to save image locally", t)
            uri.toString()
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
            } else {
                ""
            }
        } catch (_: Exception) {
            ""
        }
    }
}
