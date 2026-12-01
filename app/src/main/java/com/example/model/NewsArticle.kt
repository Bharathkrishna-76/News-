package com.example.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.PropertyName
import com.google.firebase.firestore.ServerTimestamp
import java.io.Serializable
import java.util.regex.Pattern

@Keep
@IgnoreExtraProperties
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
    @get:PropertyName("isBreaking") @PropertyName("isBreaking") val isBreaking: Boolean = false,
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
            val cleanImg = com.example.util.ImageStorageHelper.normalizeImageUrl(imageUrl)
            if (cleanImg.isNotBlank()) return cleanImg
            if (youtubeUrl.isNotBlank()) {
                val extracted = extractYouTubeThumbnail(youtubeUrl)
                if (extracted.isNotBlank()) return extracted
                val ytThumb = com.example.util.ImageStorageHelper.normalizeImageUrl(youtubeThumbnailUrl)
                if (ytThumb.isNotBlank()) return ytThumb
            }
            val legacyThumb = com.example.util.ImageStorageHelper.normalizeImageUrl(youtubeThumbnailUrl)
            return legacyThumb.ifBlank { DEFAULT_NEWS_IMAGE_URL }
        }

    val isVideoArticle: Boolean
        get() = youtubeUrl.isNotBlank()

    val formattedPublishedTime: String
        get() = formatRelativePublishedTime(sortTimestamp)

    companion object {
        const val DEFAULT_NEWS_IMAGE_URL = "https://images.unsplash.com/photo-1504711434969-e33886168f5c?q=80&w=1000&auto=format&fit=crop"

        fun extractYouTubeId(url: String): String? {
            if (url.isBlank()) return null
            val pattern = "(?:youtu\\.be\\/|youtube\\.com\\/(?:embed\\/|v\\/|shorts\\/|live\\/|watch\\?v=|watch\\?.+&v=))([\\w-]{11})"
            val matcher = Pattern.compile(pattern, Pattern.CASE_INSENSITIVE).matcher(url.trim())
            return if (matcher.find()) matcher.group(1) else null
        }

        fun extractYouTubeThumbnail(url: String): String {
            val videoId = extractYouTubeId(url)
            return if (videoId != null) "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" else ""
        }

        fun formatRelativePublishedTime(
            timestampMillis: Long,
            nowMillis: Long = System.currentTimeMillis()
        ): String {
            if (timestampMillis <= 0L) return "Just now"
            val diff = (nowMillis - timestampMillis).coerceAtLeast(0L)
            return when {
                diff < 60_000L -> "Just now"
                diff < 3_600_000L -> "${diff / 60_000L}m ago"
                diff < 86_400_000L -> "${diff / 3_600_000L}h ago"
                diff < 7L * 86_400_000L -> "${diff / 86_400_000L}d ago"
                else -> java.text.SimpleDateFormat("MMM d, yyyy", java.util.Locale.getDefault())
                    .format(java.util.Date(timestampMillis))
            }
        }
    }
}
