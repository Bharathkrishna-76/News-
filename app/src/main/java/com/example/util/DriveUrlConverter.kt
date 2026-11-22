package com.example.util

object DriveUrlConverter {
    /**
     * Converts a standard Google Drive sharing link into a direct download link.
     * Supports:
     * - https://drive.google.com/file/d/FILE_ID/view?usp=sharing
     * - https://drive.google.com/open?id=FILE_ID
     * - https://docs.google.com/file/d/FILE_ID/edit
     */
    fun convertToDirectDownload(url: String): String {
        val trimmed = url.trim()
        if (!isDriveUrl(trimmed)) {
            return trimmed
        }

        val fileId = extractFileId(trimmed)
        return if (fileId != null) {
            // Normalize any Drive or drive.usercontent link to direct download with confirm=t
            "https://drive.usercontent.google.com/download?id=$fileId&confirm=t&export=download"
        } else {
            trimmed
        }
    }

    private fun extractFileId(url: String): String? {
        // Pattern 1: /d/FILE_ID/
        val dPattern = "/d/([a-zA-Z0-9_-]+)".toRegex()
        val dMatch = dPattern.find(url)
        if (dMatch != null) {
            return dMatch.groupValues[1]
        }

        // Pattern 2: id=FILE_ID
        val idPattern = "[?&]id=([a-zA-Z0-9_-]+)".toRegex()
        val idMatch = idPattern.find(url)
        if (idMatch != null) {
            return idMatch.groupValues[1]
        }

        return null
    }

    fun isDriveUrl(url: String): Boolean {
        val trimmed = url.trim().lowercase()
        return trimmed.contains("drive.google.com") ||
            trimmed.contains("docs.google.com") ||
            trimmed.contains("drive.usercontent.google.com")
    }

    /**
     * Checks if the provided URL is publicly accessible and returning a real binary file
     * using a bounded byte-range GET request (never downloading the full APK).
     */
    suspend fun checkLinkAccessibility(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return null
        if (!trimmed.startsWith("https://", ignoreCase = true) && !trimmed.startsWith("http://", ignoreCase = true)) {
            return "Invalid URL: Link must start with https:// or http://"
        }

        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val client = okhttp3.OkHttpClient.Builder()
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
                    .build()

                val request = okhttp3.Request.Builder()
                    .url(trimmed)
                    .header("Range", "bytes=0-1023")
                    .get() // Use bounded GET because Drive warning pages return 200 on HEAD too
                    .build()

                client.newCall(request).execute().use { response ->
                    val contentType = response.header("Content-Type", "") ?: ""
                    val isHtml = contentType.contains("text/html", ignoreCase = true)

                    when {
                        response.code == 403 -> "Access Denied (403): The Google Drive file is private."
                        response.code == 404 -> "Not Found (404): Broken link."
                        (response.code == 200 || response.code == 206) && isHtml -> {
                            "Warning: Link leads to a Google Drive Web Page, not a direct file. Tap 'Auto-Link' to fix this."
                        }
                        response.code == 200 || response.code == 206 -> null // Success (Binary/Direct)
                        else -> "Warning: Unexpected response (${response.code})."
                    }
                }
            } catch (e: Exception) {
                "Connection Error: Unable to verify link."
            }
        }
    }
}
