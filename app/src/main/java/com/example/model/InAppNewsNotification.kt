package com.example.model

import org.json.JSONArray
import org.json.JSONObject
import java.io.Serializable

data class InAppNewsNotification(
    val id: String,
    val articleId: String,
    val title: String,
    val summary: String,
    val authorName: String,
    val category: String,
    val isBreaking: Boolean,
    val newsType: String = "FEED",
    val publishedAtMillis: Long,
    val isRead: Boolean = false
) : Serializable {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("articleId", articleId)
        put("title", title)
        put("summary", summary)
        put("authorName", authorName)
        put("category", category)
        put("isBreaking", isBreaking)
        put("newsType", newsType)
        put("publishedAtMillis", publishedAtMillis)
        put("isRead", isRead)
    }

    companion object {
        fun fromArticle(article: NewsArticle, isRead: Boolean = false): InAppNewsNotification {
            return InAppNewsNotification(
                id = "notif_${article.id}",
                articleId = article.id,
                title = article.title.ifBlank { "New Report Published" },
                summary = article.summary.ifBlank { article.content.take(140) },
                authorName = article.authorName.ifBlank { "CityVoice Reporter" },
                category = article.category.ifBlank { "Local" },
                isBreaking = article.isBreaking || article.newsType.equals("BREAKING", ignoreCase = true),
                newsType = article.newsType,
                publishedAtMillis = article.sortTimestamp,
                isRead = isRead
            )
        }

        fun fromJson(obj: JSONObject): InAppNewsNotification? {
            val articleId = obj.optString("articleId", "").trim()
            if (articleId.isBlank()) return null
            return InAppNewsNotification(
                id = obj.optString("id", "notif_$articleId"),
                articleId = articleId,
                title = obj.optString("title", "New Report Published"),
                summary = obj.optString("summary", ""),
                authorName = obj.optString("authorName", "CityVoice Reporter"),
                category = obj.optString("category", "Local"),
                isBreaking = obj.optBoolean("isBreaking", false),
                newsType = obj.optString("newsType", "FEED"),
                publishedAtMillis = obj.optLong("publishedAtMillis", 0L),
                isRead = obj.optBoolean("isRead", false)
            )
        }

        fun listToJsonString(items: List<InAppNewsNotification>): String {
            val arr = JSONArray()
            items.take(30).forEach { arr.put(it.toJson()) }
            return arr.toString()
        }

        fun listFromJsonString(raw: String?): List<InAppNewsNotification> {
            if (raw.isNullOrBlank()) return emptyList()
            return try {
                val arr = JSONArray(raw)
                val out = mutableListOf<InAppNewsNotification>()
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { fromJson(it)?.let(out::add) }
                }
                out
            } catch (_: Exception) {
                emptyList()
            }
        }
    }
}

data class NotificationSyncDelta(
    val newlyTriggered: List<InAppNewsNotification>,
    val updatedHistory: List<InAppNewsNotification>,
    val updatedKnownIds: Set<String>,
    val updatedBaselineMillis: Long,
    val removedArticleIds: Set<String> = emptySet()
)

object NewsNotificationTracker {

    fun processIncomingArticles(
        articles: List<NewsArticle>,
        deletedIds: Set<String>,
        existingKnownIds: Set<String>,
        existingHistory: List<InAppNewsNotification>,
        baselineMillis: Long,
        hasReceivedLiveSnapshot: Boolean,
        locallyPublishedIds: Set<String>,
        nowMillis: Long = System.currentTimeMillis()
    ): NotificationSyncDelta {
        val realArticles = articles
            .filter { article ->
                article.id.isNotBlank() &&
                    !article.id.startsWith("seed_") &&
                    !article.authorId.equals("system", ignoreCase = true) &&
                    article.id !in deletedIds
            }
            .sortedByDescending { it.sortTimestamp }

        val activeArticleIds = realArticles.map { it.id }.toSet()
        // Prune existing history against explicit deletedIds AND against live articles once live data arrives
        val shouldPruneMissingFromLive = hasReceivedLiveSnapshot || realArticles.isNotEmpty()
        val validExistingHistory = existingHistory.filter { item ->
            item.articleId.isNotBlank() &&
                item.articleId !in deletedIds &&
                (!shouldPruneMissingFromLive || item.articleId in activeArticleIds)
        }
        val keptExistingIds = validExistingHistory.map { it.articleId }.toSet()
        val removedFromHistory = existingHistory
            .map { it.articleId }
            .filter { it.isNotBlank() && it !in keptExistingIds }
            .toSet()
        val removedIds = removedFromHistory + deletedIds

        val updatedKnown = (existingKnownIds + activeArticleIds).toMutableSet()
        val maxArticleMillis = realArticles.maxOfOrNull { it.sortTimestamp } ?: 0L

        // First-ever baseline on this device/account: seed up to 5 recent reports silently as read history
        if (baselineMillis <= 0L) {
            val seededHistory = if (validExistingHistory.isEmpty() && existingHistory.isEmpty()) {
                realArticles.take(5).map { InAppNewsNotification.fromArticle(it, isRead = true) }
            } else {
                validExistingHistory
            }
            return NotificationSyncDelta(
                newlyTriggered = emptyList(),
                updatedHistory = seededHistory,
                updatedKnownIds = updatedKnown,
                updatedBaselineMillis = maxOf(nowMillis, maxArticleMillis),
                removedArticleIds = removedIds
            )
        }

        // Detect newly published reports/admin articles:
        // - While app is open (hasReceivedLiveSnapshot == true): any real article whose ID wasn't known yet
        // - When reopening app (hasReceivedLiveSnapshot == false): any real article published after baselineMillis
        val candidates = realArticles.filter { article ->
            article.id !in existingKnownIds &&
                article.id !in locallyPublishedIds &&
                (hasReceivedLiveSnapshot || article.sortTimestamp > baselineMillis)
        }

        val newUnreadAlerts = candidates.map { InAppNewsNotification.fromArticle(it, isRead = false) }
        val localReadAlerts = realArticles
            .filter { it.id !in existingKnownIds && it.id in locallyPublishedIds }
            .map { InAppNewsNotification.fromArticle(it, isRead = true) }

        val combinedNew = (newUnreadAlerts + localReadAlerts)
        val mergedHistory = (combinedNew + validExistingHistory)
            .distinctBy { it.articleId }
            .sortedByDescending { it.publishedAtMillis }
            .take(30)

        return NotificationSyncDelta(
            newlyTriggered = newUnreadAlerts,
            updatedHistory = mergedHistory,
            updatedKnownIds = updatedKnown,
            updatedBaselineMillis = maxOf(baselineMillis, maxArticleMillis),
            removedArticleIds = removedIds
        )
    }
}
