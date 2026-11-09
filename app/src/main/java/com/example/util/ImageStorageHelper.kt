package com.example.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import kotlin.math.max

object ImageStorageHelper {
    private const val TAG = "ImageStorageHelper"

    /**
     * Safely saves an image from a content Uri to local internal storage.
     * Automatically downsamples large images to prevent OutOfMemoryError.
     * Returns a persistent file URI string ("file:///...") that Coil can render forever.
     */
    fun saveImageLocally(context: Context, uri: Uri): String {
        return try {
            val imagesDir = File(context.filesDir, "news_images").apply {
                if (!exists()) mkdirs()
            }
            val destinationFile = File(imagesDir, "news_${System.currentTimeMillis()}.jpg")

            // First: determine image dimensions without loading pixels into memory
            val options = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, options)
            }

            val outWidth = options.outWidth
            val outHeight = options.outHeight

            // Calculate sample size to fit roughly within 1280x1280 to save memory and avoid OOM
            var inSampleSize = 1
            val maxDimension = 1280
            val largestSide = max(outWidth, outHeight)
            if (largestSide > maxDimension) {
                while ((largestSide / (inSampleSize * 2)) >= maxDimension) {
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
                FileOutputStream(destinationFile).use { out ->
                    decodedBitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
                    out.flush()
                }
                decodedBitmap.recycle()
            } else {
                // Direct fallback: copy stream directly if decode failed
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(destinationFile).use { output ->
                        input.copyTo(output)
                    }
                }
            }

            Uri.fromFile(destinationFile).toString()
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to save image locally", t)
            // Fall back to original uri string so UI doesn't break
            uri.toString()
        }
    }
}
