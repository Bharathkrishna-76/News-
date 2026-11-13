package com.example.model

import com.google.firebase.Timestamp
import com.google.firebase.firestore.ServerTimestamp
import java.io.Serializable
import java.util.regex.Pattern

data class NewsArticle(
    val id: String = "",
    val title: String = "",
    val content: String = "",
    val summary: String = "",
    val category: String = "Local",
    val language: String = "English", // Kannada, English, Telugu, Hindi, etc.
    val newsType: String = "FEED", // "FEED", "BREAKING", "SCROLLING_TICKER"
    val fontFamily: String = "Default", // "Default", "Serif", "Monospace", "Cursive"
    val authorName: String = "CityVoice Editor",
    val authorId: String = "",
    val imageUrl: String = "",
    val youtubeUrl: String = "",
    val youtubeThumbnailUrl: String = "",
    val location: String = "City Center",
    val isBreaking: Boolean = false,
    val viewsCount: Long = 0L,
    val likesCount: Long = 0L,
    val totalWatchTimeSeconds: Long = 0L,
    val watchSessionsCount: Long = 0L,
    val likedBy: List<String> = emptyList(),
    val showComments: Boolean = true,
    val showLikes: Boolean = true,
    val showViews: Boolean = true,
    val clientTimestampMillis: Long = 0L,
    @get:ServerTimestamp val createdAt: Timestamp? = null,
    @get:ServerTimestamp val updatedAt: Timestamp? = null
) : Serializable {

    val createdAtMillis: Long
        get() = createdAt?.toDate()?.time
            ?: clientTimestampMillis.takeIf { it > 0L }
            ?: System.currentTimeMillis()

    val sortTimestamp: Long
        get() {
            val cMillis = createdAt?.toDate()?.time ?: 0L
            if (cMillis > 0L) return cMillis
            if (clientTimestampMillis > 0L) return clientTimestampMillis
            val uMillis = updatedAt?.toDate()?.time ?: 0L
            if (uMillis > 0L) return uMillis
            if (id.startsWith("article_")) {
                val ts = id.removePrefix("article_").takeWhile { it.isDigit() }.toLongOrNull()
                if (ts != null && ts > 0L) return ts
            }
            if (id.startsWith("seed_")) {
                val seedNum = id.removePrefix("seed_").toLongOrNull() ?: 1L
                return 1700000000000L - (seedNum * 86400000L)
            }
            return System.currentTimeMillis()
        }

    val effectiveThumbnail: String
        get() {
            if (youtubeThumbnailUrl.isNotBlank()) {
                return youtubeThumbnailUrl.replace("img.youtube.com", "i.ytimg.com")
            }
            if (youtubeUrl.isNotBlank()) {
                val extracted = extractYouTubeThumbnail(youtubeUrl)
                if (extracted.isNotBlank()) return extracted
            }
            return if (imageUrl.isNotBlank()) imageUrl else "https://images.unsplash.com/photo-1504711434969-e33886168f5c?q=80&w=1000&auto=format&fit=crop"
        }

    val isVideoArticle: Boolean
        get() = youtubeUrl.isNotBlank()

    companion object {
        fun extractYouTubeId(url: String): String? {
            if (url.isBlank()) return null
            val pattern = "(?:youtu\\.be\\/|youtube\\.com\\/(?:embed\\/|v\\/|watch\\?v=|watch\\?.+&v=))([\\w-]{11})"
            val matcher = Pattern.compile(pattern, Pattern.CASE_INSENSITIVE).matcher(url)
            return if (matcher.find()) matcher.group(1) else null
        }

        fun extractYouTubeThumbnail(url: String): String {
            val videoId = extractYouTubeId(url)
            return if (videoId != null) "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" else ""
        }
    }
}
