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
        if (!trimmed.contains("drive.google.com") && !trimmed.contains("docs.google.com")) {
            return trimmed
        }

        val fileId = extractFileId(trimmed)
        return if (fileId != null) {
            "https://drive.google.com/uc?export=download&id=$fileId"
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
        val idPattern = "id=([a-zA-Z0-9_-]+)".toRegex()
        val idMatch = idPattern.find(url)
        if (idMatch != null) {
            return idMatch.groupValues[1]
        }

        return null
    }

    fun isDriveUrl(url: String): Boolean {
        val trimmed = url.trim()
        return trimmed.contains("drive.google.com") || trimmed.contains("docs.google.com")
    }

    /**
     * Checks if the provided URL is publicly accessible and not returning a 403 or 404.
     * Note: This is a best-effort check from the device's network.
     */
    suspend fun checkLinkAccessibility(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return null
        
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val client = okhttp3.OkHttpClient.Builder()
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
                    .build()
                
                val request = okhttp3.Request.Builder()
                    .url(trimmed)
                    .head()
                    .build()
                
                client.newCall(request).execute().use { response ->
                    when (response.code) {
                        200 -> null // Accessible
                        403 -> "Access Denied (403): The Google Drive file is likely private. Please set sharing to 'Anyone with the link'."
                        404 -> "Not Found (404): The link appears to be broken or the file was deleted."
                        else -> "Warning: Server returned code ${response.code}. This link might not work for all users."
                    }
                }
            } catch (e: Exception) {
                "Connection Error: Unable to verify link. Please ensure the URL is correct and public."
            }
        }
    }
}
