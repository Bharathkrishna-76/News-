package com.example.data

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.R
import com.example.model.AppConfig
import com.example.model.NewsArticle
import com.example.model.UserProfile
import com.example.model.UserRole
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

class NewsRepository(
    private val db: FirebaseFirestore,
    private val appContext: Context? = null
) {

    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            com.google.firebase.FirebaseApp.getInstance(),
            context.applicationContext.getString(R.string.firestore_database_id).trim()
        ),
        context.applicationContext
    )

    private val auth = Firebase.auth
    private val articlesCollection = db.collection("news_articles")
    private val usersCollection = db.collection("users")
    private val configCollection = db.collection("app_config")

    // Primary SuperAdmin email
    val primaryAdminEmail = "echo.cloud76@gmail.com"

    companion object {
        const val THEME_SYSTEM = "SYSTEM"
        const val THEME_DARK = "DARK"
        const val THEME_LIGHT = "LIGHT"

        fun normalizeThemeMode(mode: String?): String {
            return when (mode?.trim()?.uppercase()) {
                THEME_DARK -> THEME_DARK
                THEME_LIGHT -> THEME_LIGHT
                else -> THEME_SYSTEM
            }
        }

        fun resolveIsDarkTheme(themeMode: String?, isSystemInDark: Boolean): Boolean {
            return when (normalizeThemeMode(themeMode)) {
                THEME_DARK -> true
                THEME_LIGHT -> false
                else -> isSystemInDark
            }
        }
    }

    fun hasAcceptedTerms(): Boolean {
        val sp = appContext?.getSharedPreferences("cityvoice_prefs", Context.MODE_PRIVATE) ?: return false
        return sp.getBoolean("terms_accepted_v1", false)
    }

    fun setTermsAccepted(accepted: Boolean) {
        val sp = appContext?.getSharedPreferences("cityvoice_prefs", Context.MODE_PRIVATE) ?: return
        sp.edit().putBoolean("terms_accepted_v1", accepted).apply()
    }

    fun getSavedThemeMode(): String {
        val sp = appContext?.getSharedPreferences("cityvoice_prefs", Context.MODE_PRIVATE) ?: return THEME_SYSTEM
        return normalizeThemeMode(sp.getString("theme_mode", THEME_SYSTEM))
    }

    fun saveThemeMode(mode: String): String {
        val normalized = normalizeThemeMode(mode)
        val sp = appContext?.getSharedPreferences("cityvoice_prefs", Context.MODE_PRIVATE)
        sp?.edit()?.putString("theme_mode", normalized)?.commit()
        return normalized
    }

    // --- In-App News Notification Persistence (Per User Key) ---

    private fun notifPrefs(): android.content.SharedPreferences? =
        appContext?.getSharedPreferences("cityvoice_in_app_notifications", Context.MODE_PRIVATE)

    private fun safeNotifKey(userKey: String): String =
        userKey.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "default" }

    fun getNotificationBaselineMillis(userKey: String): Long {
        val k = safeNotifKey(userKey)
        return notifPrefs()?.getLong("baseline_$k", 0L) ?: 0L
    }

    fun getKnownNotificationArticleIds(userKey: String): Set<String> {
        val k = safeNotifKey(userKey)
        return notifPrefs()?.getStringSet("known_ids_$k", emptySet())?.toSet() ?: emptySet()
    }

    fun getNotificationHistory(userKey: String): List<com.example.model.InAppNewsNotification> {
        val k = safeNotifKey(userKey)
        return com.example.model.InAppNewsNotification.listFromJsonString(
            notifPrefs()?.getString("history_$k", null)
        )
    }

    fun saveNotificationState(
        userKey: String,
        baselineMillis: Long,
        knownIds: Set<String>,
        history: List<com.example.model.InAppNewsNotification>
    ) {
        val k = safeNotifKey(userKey)
        val trimmedKnown = if (knownIds.size > 200) knownIds.toList().takeLast(200).toSet() else knownIds.toSet()
        notifPrefs()?.edit()
            ?.putLong("baseline_$k", baselineMillis)
            ?.putStringSet("known_ids_$k", trimmedKnown)
            ?.putString("history_$k", com.example.model.InAppNewsNotification.listToJsonString(history))
            ?.apply()
    }

    fun saveNotificationHistoryOnly(
        userKey: String,
        history: List<com.example.model.InAppNewsNotification>
    ) {
        val k = safeNotifKey(userKey)
        notifPrefs()?.edit()
            ?.putString("history_$k", com.example.model.InAppNewsNotification.listToJsonString(history))
            ?.apply()
    }

    fun isUserAdmin(email: String?): Boolean {
        val clean = email.orEmpty().trim().lowercase()
        return clean == "echo.cloud76@gmail.com"
    }

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google to perform this action.")
    }

    // --- News Articles ---

    private fun parseTimestampFlexible(
        doc: com.google.firebase.firestore.DocumentSnapshot,
        field: String,
        data: Map<String, Any?>
    ): com.google.firebase.Timestamp? {
        val raw = data[field] ?: return null
        return when (raw) {
            is com.google.firebase.Timestamp -> raw
            is java.util.Date -> com.google.firebase.Timestamp(raw)
            is Number -> {
                val n = raw.toLong()
                if (n <= 0L) null else if (n < 10_000_000_000L) {
                    com.google.firebase.Timestamp(n, 0)
                } else {
                    com.google.firebase.Timestamp(n / 1000L, ((n % 1000L) * 1_000_000L).toInt())
                }
            }
            is String -> {
                val num = raw.trim().toLongOrNull()
                if (num != null && num > 0L) {
                    if (num < 10_000_000_000L) com.google.firebase.Timestamp(num, 0)
                    else com.google.firebase.Timestamp(num / 1000L, ((num % 1000L) * 1_000_000L).toInt())
                } else {
                    null
                }
            }
            else -> try {
                doc.getTimestamp(field, com.google.firebase.firestore.DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun parseNewsArticleDoc(doc: com.google.firebase.firestore.DocumentSnapshot): NewsArticle? {
        return try {
            val data = doc.getData(com.google.firebase.firestore.DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                ?: doc.data
                ?: return null
            val createdTs = parseTimestampFlexible(doc, "createdAt", data)
            val updatedTs = parseTimestampFlexible(doc, "updatedAt", data)
            val clientMillis = (data["clientTimestampMillis"] as? Number)?.toLong()
                ?: (data["clientTimestampMillis"] as? String)?.toLongOrNull()
                ?: 0L
            NewsArticle(
                id = doc.id,
                title = (data["title"] as? String).orEmpty(),
                content = (data["content"] as? String).orEmpty(),
                summary = (data["summary"] as? String).orEmpty(),
                category = (data["category"] as? String)?.ifBlank { "Local" } ?: "Local",
                language = (data["language"] as? String)?.ifBlank { "English" } ?: "English",
                newsType = (data["newsType"] as? String)?.ifBlank { "FEED" } ?: "FEED",
                fontFamily = (data["fontFamily"] as? String)?.ifBlank { "Default" } ?: "Default",
                authorName = (data["authorName"] as? String)?.ifBlank { "CityVoice Editor" } ?: "CityVoice Editor",
                authorId = (data["authorId"] as? String).orEmpty(),
                imageUrl = (data["imageUrl"] as? String).orEmpty(),
                youtubeUrl = (data["youtubeUrl"] as? String).orEmpty(),
                youtubeThumbnailUrl = (data["youtubeThumbnailUrl"] as? String).orEmpty(),
                location = (data["location"] as? String)?.ifBlank { "City Center" } ?: "City Center",
                isBreaking = parseBooleanFlexible(data["isBreaking"], default = false),
                viewsCount = ((data["viewsCount"] as? Number)?.toLong() ?: 0L).coerceAtLeast(0L),
                likesCount = ((data["likesCount"] as? Number)?.toLong() ?: 0L).coerceAtLeast(0L),
                totalWatchTimeSeconds = ((data["totalWatchTimeSeconds"] as? Number)?.toLong() ?: 0L).coerceAtLeast(0L),
                watchSessionsCount = ((data["watchSessionsCount"] as? Number)?.toLong() ?: 0L).coerceAtLeast(0L),
                likedBy = (data["likedBy"] as? List<*>)?.mapNotNull { it?.toString()?.takeIf { s -> s.isNotBlank() } } ?: emptyList(),
                showComments = parseBooleanFlexible(data["showComments"], default = true),
                showLikes = parseBooleanFlexible(data["showLikes"], default = true),
                showViews = parseBooleanFlexible(data["showViews"], default = true),
                clientTimestampMillis = clientMillis,
                createdAt = createdTs,
                updatedAt = updatedTs
            )
        } catch (e: Exception) {
            Log.w("NewsRepo", "Fallback parse for article doc ${doc.id}: ${e.message}")
            try {
                doc.toObject(NewsArticle::class.java)?.copy(id = doc.id)
            } catch (_: Exception) {
                null
            }
        }
    }

    fun observeArticles(): Flow<List<NewsArticle>> = callbackFlow {
        val instances = getAllFirestoreInstances()
        val latestArticlesBySource = java.util.concurrent.ConcurrentHashMap<String, List<NewsArticle>>()

        fun emitMerged() {
            val allArticles = latestArticlesBySource.values.flatten()
            val deduplicated = allArticles
                .filter { it.id.isNotBlank() }
                .groupBy { it.id }
                .map { (_, group) ->
                    group.maxByOrNull { it.sortTimestamp } ?: group.first()
                }
                .distinctBy { it.id }
                .sortedByDescending { it.sortTimestamp }

            trySend(deduplicated)
        }

        val registrations = mutableListOf<com.google.firebase.firestore.ListenerRegistration>()

        instances.forEachIndexed { index, fs ->
            try {
                val reg = fs.collection("news_articles")
                    .addSnapshotListener { snapshot, error ->
                        if (error != null) {
                            Log.w("NewsRepo", "Articles listener note on instance $index: ${error.message}")
                            return@addSnapshotListener
                        }
                        if (snapshot != null) {
                            val articles = snapshot.documents.mapNotNull { doc ->
                                parseNewsArticleDoc(doc)
                            }
                            latestArticlesBySource["instance_$index"] = articles
                            emitMerged()
                        }
                    }
                registrations.add(reg)
            } catch (e: Exception) {
                Log.w("NewsRepo", "Failed to register articles listener on instance $index: ${e.message}")
            }
        }

        awaitClose {
            registrations.forEach { it.remove() }
        }
    }

    suspend fun getArticlesOnce(preferServer: Boolean = false): List<NewsArticle> {
        val merged = mutableListOf<NewsArticle>()
        for (fs in getAllFirestoreInstances()) {
            try {
                val snapshot = if (preferServer) {
                    try {
                        fs.collection("news_articles")
                            .get(com.google.firebase.firestore.Source.SERVER)
                            .await()
                    } catch (_: Exception) {
                        fs.collection("news_articles").get().await()
                    }
                } else {
                    fs.collection("news_articles").get().await()
                }
                merged.addAll(snapshot.documents.mapNotNull { parseNewsArticleDoc(it) })
            } catch (e: Exception) {
                Log.w("NewsRepo", "One-shot article fetch notice: ${e.message}")
            }
        }
        return merged
            .filter { it.id.isNotBlank() }
            .groupBy { it.id }
            .map { (_, group) -> group.maxByOrNull { it.sortTimestamp } ?: group.first() }
            .sortedByDescending { it.sortTimestamp }
    }

    private suspend fun verifyActiveReporterPermission(uid: String) {
        val userEmail = auth.currentUser?.email.orEmpty().trim().lowercase()
        if (isUserAdmin(userEmail)) return
        val doc = usersCollection.document(uid).get().await()
        if (!doc.exists()) {
            throw SecurityException("Access Denied: Only Administrator or invited active Reporters can publish or modify news.")
        }
        val profile = doc.toObject(UserProfile::class.java)
            ?: throw SecurityException("Access Denied: Invalid reporter profile.")
        if (profile.isReader) {
            throw SecurityException("Access Denied: Reader accounts cannot publish or modify news reports.")
        }
        if (!profile.isActive || profile.status.equals("BLOCKED", ignoreCase = true) || profile.isLicenseExpired) {
            throw SecurityException("Access Denied: Your reporter account has been blocked or license expired.")
        }
    }

    private fun resolveCloudImageUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isBlank()) return ""
        if (trimmed.startsWith("file://") || trimmed.startsWith("/")) {
            return com.example.util.ImageStorageHelper.fileToDataUri(trimmed)
                ?: throw IllegalArgumentException("Could not encode local image for cloud sync. Please re-select the photo.")
        }
        if (trimmed.startsWith("content://")) {
            val ctx = appContext
                ?: throw IllegalArgumentException("Could not access local photo URI. Please re-select the photo.")
            return com.example.util.ImageStorageHelper.uriToDataUri(ctx, android.net.Uri.parse(trimmed))
                ?: throw IllegalArgumentException("Could not encode selected photo for cloud sync. Please try another photo.")
        }
        return com.example.util.ImageStorageHelper.normalizeImageUrl(trimmed)
    }

    suspend fun addArticle(article: NewsArticle) {
        val uid = requireUserId()
        verifyActiveReporterPermission(uid)

        val resolvedImageUrl = withContext(Dispatchers.IO) {
            resolveCloudImageUrl(article.imageUrl)
        }

        // Only store youtubeThumbnailUrl when the article actually has a YouTube link;
        // never duplicate an embedded Base64 photo here (saves 50% doc size & avoids stale overrides).
        val autoThumbnail = if (article.youtubeUrl.isNotBlank()) {
            NewsArticle.extractYouTubeThumbnail(article.youtubeUrl)
        } else {
            ""
        }

        val nowMillis = if (article.clientTimestampMillis > 0L) article.clientTimestampMillis else System.currentTimeMillis()
        val docId = if (article.id.isNotBlank() && !article.id.startsWith("seed_")) article.id else "article_${nowMillis}"
        val safeTitle = article.title.trim().take(300)
        val safeContent = article.content.trim().take(25000)
        require(safeTitle.isNotBlank()) { "Headline title is required." }
        require(safeContent.isNotBlank()) { "Article content is required." }
        val normalizedNewsType = when (article.newsType.trim().uppercase()) {
            "BREAKING" -> "BREAKING"
            "SCROLLING_TICKER" -> "SCROLLING_TICKER"
            else -> "FEED"
        }
        val safeYoutubeUrl = article.youtubeUrl.trim().let { raw ->
            if (raw.isBlank()) ""
            else com.example.util.SecurityHelper.safeHttpsYoutubeUri(raw)?.toString().orEmpty()
        }.take(500)
        // Do NOT include "id" in the document map so @DocumentId mappers never throw
        val payload = mapOf(
            "title" to safeTitle,
            "content" to safeContent,
            "summary" to article.summary.trim().take(1000),
            "category" to article.category.trim().ifBlank { "Local" }.take(60),
            "language" to article.language.trim().ifBlank { "English" }.take(40),
            "newsType" to normalizedNewsType,
            "fontFamily" to article.fontFamily.trim().ifBlank { "Default" }.take(80),
            "authorName" to article.authorName.trim().ifBlank { "CityVoice Reporter" }.take(100),
            "authorId" to uid,
            "imageUrl" to resolvedImageUrl,
            "youtubeUrl" to safeYoutubeUrl,
            "youtubeThumbnailUrl" to (if (safeYoutubeUrl.isNotBlank()) autoThumbnail.take(500) else ""),
            "location" to article.location.trim().ifBlank { "City Center" }.take(120),
            "isBreaking" to (article.isBreaking || normalizedNewsType == "BREAKING"),
            "viewsCount" to article.viewsCount.coerceAtLeast(0L),
            "likesCount" to article.likesCount.coerceAtLeast(0L),
            "totalWatchTimeSeconds" to article.totalWatchTimeSeconds.coerceAtLeast(0L),
            "watchSessionsCount" to article.watchSessionsCount.coerceAtLeast(0L),
            "likedBy" to article.likedBy,
            "isRealEngagementInitialized" to true,
            "showComments" to article.showComments,
            "showLikes" to article.showLikes,
            "showViews" to article.showViews,
            "clientTimestampMillis" to nowMillis,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )

        val atLeastOneSuccess = java.util.concurrent.atomic.AtomicBoolean(false)
        var primaryError: Exception? = null

        try {
            db.collection("news_articles").document(docId).set(payload, SetOptions.merge()).await()
            atLeastOneSuccess.set(true)
        } catch (e: Exception) {
            Log.w("NewsRepo", "Primary db write error for $docId: ${e.message}")
            primaryError = e
        }

        // Also sync write cleanly to all Firestore instances and await completion so all mobile devices receive it immediately
        try {
            coroutineScope {
                getAllFirestoreInstances()
                    .filter { it != db }
                    .map { f ->
                        async(Dispatchers.IO) {
                            try {
                                f.collection("news_articles").document(docId)
                                    .set(payload, SetOptions.merge())
                                    .await()
                                atLeastOneSuccess.set(true)
                            } catch (e: Exception) {
                                Log.w("NewsRepo", "Secondary db sync note for $docId: ${e.message}")
                            }
                        }
                    }.forEach { it.await() }
            }
        } catch (_: Exception) {}

        if (!atLeastOneSuccess.get()) {
            throw (primaryError ?: IllegalStateException("Failed to publish article to cloud database."))
        }
    }

    suspend fun updateArticle(article: NewsArticle) {
        val uid = requireUserId()
        verifyActiveReporterPermission(uid)
        require(article.id.isNotBlank()) { "Article ID must not be blank" }

        val resolvedImageUrl = withContext(Dispatchers.IO) {
            resolveCloudImageUrl(article.imageUrl)
        }

        val autoThumbnail = if (article.youtubeUrl.isNotBlank()) {
            NewsArticle.extractYouTubeThumbnail(article.youtubeUrl)
        } else {
            ""
        }

        val safeTitle = article.title.trim().take(300)
        val safeContent = article.content.trim().take(25000)
        require(safeTitle.isNotBlank()) { "Headline title is required." }
        require(safeContent.isNotBlank()) { "Article content is required." }
        val normalizedNewsType = when (article.newsType.trim().uppercase()) {
            "BREAKING" -> "BREAKING"
            "SCROLLING_TICKER" -> "SCROLLING_TICKER"
            else -> "FEED"
        }

        val safeYoutubeUrl = article.youtubeUrl.trim().let { raw ->
            if (raw.isBlank()) ""
            else com.example.util.SecurityHelper.safeHttpsYoutubeUri(raw)?.toString().orEmpty()
        }.take(500)

        val updates = mapOf(
            "title" to safeTitle,
            "content" to safeContent,
            "summary" to article.summary.trim().take(1000),
            "category" to article.category.trim().ifBlank { "Local" }.take(60),
            "language" to article.language.trim().ifBlank { "English" }.take(40),
            "newsType" to normalizedNewsType,
            "fontFamily" to article.fontFamily.trim().ifBlank { "Default" }.take(80),
            "imageUrl" to resolvedImageUrl,
            "youtubeUrl" to safeYoutubeUrl,
            "youtubeThumbnailUrl" to (if (safeYoutubeUrl.isNotBlank()) autoThumbnail.take(500) else ""),
            "location" to article.location.trim().ifBlank { "City Center" }.take(120),
            "isBreaking" to (article.isBreaking || normalizedNewsType == "BREAKING"),
            "showComments" to article.showComments,
            "showLikes" to article.showLikes,
            "showViews" to article.showViews,
            "updatedAt" to FieldValue.serverTimestamp()
        )
        try {
            db.collection("news_articles").document(article.id)
                .update(updates)
                .await()
        } catch (e: Exception) {
            Log.e("NewsRepo", "Failed to update article", e)
            throw e
        }
    }

    fun getLocalDeletedArticleIds(): Set<String> {
        val sp = appContext?.getSharedPreferences("cityvoice_deleted_articles", Context.MODE_PRIVATE) ?: return emptySet()
        return sp.getStringSet("deleted_ids", emptySet())?.toSet() ?: emptySet()
    }

    fun recordArticleDeletedLocally(id: String) {
        val sp = appContext?.getSharedPreferences("cityvoice_deleted_articles", Context.MODE_PRIVATE) ?: return
        val current = sp.getStringSet("deleted_ids", emptySet())?.toMutableSet() ?: mutableSetOf()
        current.add(id)
        sp.edit().putStringSet("deleted_ids", current).apply()
    }

    fun observeDeletedArticleIds(): Flow<Set<String>> = callbackFlow {
        val localDeleted = getLocalDeletedArticleIds()
        val deletedSet = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        deletedSet.addAll(localDeleted)
        trySend(deletedSet.toSet())

        val instances = getAllFirestoreInstances()
        val registrations = mutableListOf<com.google.firebase.firestore.ListenerRegistration>()

        instances.forEachIndexed { index, fs ->
            try {
                val reg = fs.collection("deleted_article_ids").addSnapshotListener { snapshot, error ->
                    if (error != null) {
                        Log.w("NewsRepo", "Deleted IDs listener note on instance $index: ${error.message}")
                        return@addSnapshotListener
                    }
                    if (snapshot != null) {
                        val ids = snapshot.documents.map { it.id }.filter { it.isNotBlank() }
                        deletedSet.addAll(ids)
                        ids.forEach { recordArticleDeletedLocally(it) }
                        trySend(deletedSet.toSet())
                    }
                }
                registrations.add(reg)
            } catch (e: Exception) {
                Log.w("NewsRepo", "Failed to register deleted IDs listener: ${e.message}")
            }
        }

        awaitClose {
            registrations.forEach { it.remove() }
        }
    }

    suspend fun deleteArticle(articleId: String) {
        val uid = requireUserId()
        verifyActiveReporterPermission(uid)
        val tombstone = mapOf(
            "id" to articleId,
            "deletedAt" to FieldValue.serverTimestamp()
        )
        try {
            db.collection("news_articles").document(articleId).delete().await()
            db.collection("deleted_article_ids").document(articleId)
                .set(tombstone, SetOptions.merge())
                .await()
            recordArticleDeletedLocally(articleId)
            // Also propagate delete & tombstone best-effort across any secondary Firestore instances
            getAllFirestoreInstances()
                .filter { it != db }
                .forEach { fs ->
                    try {
                        fs.collection("news_articles").document(articleId).delete().await()
                        fs.collection("deleted_article_ids").document(articleId)
                            .set(tombstone, SetOptions.merge())
                            .await()
                    } catch (_: Exception) {}
                }
        } catch (e: Exception) {
            Log.e("NewsRepo", "Failed to delete article", e)
            throw e
        }
    }

    // --- Real Views, Likes & Watch Time Analytics ---

    fun getLocalLikedArticleIds(userKey: String): Set<String> {
        val sp = appContext?.getSharedPreferences("cityvoice_liked_articles", Context.MODE_PRIVATE) ?: return emptySet()
        val key = "liked_${userKey.ifBlank { "default" }}"
        return sp.getStringSet(key, emptySet())?.toSet() ?: emptySet()
    }

    fun saveLocalLikedArticleIds(userKey: String, ids: Set<String>) {
        val sp = appContext?.getSharedPreferences("cityvoice_liked_articles", Context.MODE_PRIVATE) ?: return
        val key = "liked_${userKey.ifBlank { "default" }}"
        sp.edit().putStringSet(key, ids.toSet()).apply()
    }

    fun getLocalBookmarkedArticleIds(userKey: String): Set<String> {
        val sp = appContext?.getSharedPreferences("cityvoice_bookmarked_articles", Context.MODE_PRIVATE) ?: return emptySet()
        val key = "bookmarked_${userKey.ifBlank { "default" }}"
        return sp.getStringSet(key, emptySet())?.toSet() ?: emptySet()
    }

    fun saveLocalBookmarkedArticleIds(userKey: String, ids: Set<String>) {
        val sp = appContext?.getSharedPreferences("cityvoice_bookmarked_articles", Context.MODE_PRIVATE) ?: return
        val key = "bookmarked_${userKey.ifBlank { "default" }}"
        sp.edit().putStringSet(key, ids.toSet()).apply()
    }

    private fun buildFullArticlePayload(article: NewsArticle): Map<String, Any?> {
        val nowMillis = if (article.clientTimestampMillis > 0L) article.clientTimestampMillis else article.sortTimestamp
        return mapOf(
            "title" to article.title,
            "content" to article.content,
            "summary" to article.summary,
            "category" to article.category,
            "language" to article.language,
            "newsType" to article.newsType,
            "fontFamily" to article.fontFamily,
            "authorName" to article.authorName,
            "authorId" to article.authorId.ifBlank { "system" },
            "imageUrl" to article.imageUrl,
            "youtubeUrl" to article.youtubeUrl,
            "youtubeThumbnailUrl" to article.youtubeThumbnailUrl,
            "location" to article.location,
            "isBreaking" to article.isBreaking,
            "viewsCount" to article.viewsCount.coerceAtLeast(0L),
            "likesCount" to article.likesCount.coerceAtLeast(0L),
            "totalWatchTimeSeconds" to article.totalWatchTimeSeconds.coerceAtLeast(0L),
            "watchSessionsCount" to article.watchSessionsCount.coerceAtLeast(0L),
            "likedBy" to article.likedBy,
            "isRealEngagementInitialized" to true,
            "showComments" to article.showComments,
            "showLikes" to article.showLikes,
            "showViews" to article.showViews,
            "clientTimestampMillis" to nowMillis,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    suspend fun recordArticleView(articleId: String, fallbackArticle: NewsArticle? = null) {
        if (articleId.isBlank()) return
        if (auth.currentUser == null) return
        try {
            val docRef = db.collection("news_articles").document(articleId)
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(
                    mapOf(
                        "viewsCount" to FieldValue.increment(1L),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
        } catch (e: Exception) {
            Log.w("NewsRepo", "View increment note: ${e.message}")
        }
    }

    suspend fun toggleArticleLike(
        articleId: String,
        isNowLiked: Boolean,
        userKey: String,
        fallbackArticle: NewsArticle? = null
    ) {
        if (articleId.isBlank()) return
        val uid = auth.currentUser?.uid ?: return
        val delta = if (isNowLiked) 1L else -1L
        try {
            val docRef = db.collection("news_articles").document(articleId)
            val snap = docRef.get().await()
            if (snap.exists()) {
                val currentCount = (snap.getLong("likesCount") ?: 0L).coerceAtLeast(0L)
                val nextCount = (currentCount + delta).coerceAtLeast(0L)
                val updateMap = mutableMapOf<String, Any>(
                    "likesCount" to nextCount,
                    "likedBy" to if (isNowLiked) {
                        FieldValue.arrayUnion(uid)
                    } else {
                        FieldValue.arrayRemove(uid)
                    },
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                docRef.update(updateMap).await()
            }
        } catch (e: Exception) {
            Log.w("NewsRepo", "Like update note: ${e.message}")
        }
    }

    private fun parseWatchTimeDoc(doc: com.google.firebase.firestore.DocumentSnapshot): com.example.model.WatchTimeEntry? {
        return try {
            val data = doc.data ?: return null
            val duration = (data["durationSeconds"] as? Number)?.toLong() ?: 0L
            if (duration <= 0L) return null
            com.example.model.WatchTimeEntry(
                id = doc.id,
                articleId = (data["articleId"] as? String).orEmpty(),
                articleTitle = (data["articleTitle"] as? String).orEmpty(),
                authorName = (data["authorName"] as? String).orEmpty(),
                category = (data["category"] as? String).orEmpty(),
                userId = (data["userId"] as? String).orEmpty(),
                userName = (data["userName"] as? String)?.ifBlank { "Citizen Reader" } ?: "Citizen Reader",
                userEmail = (data["userEmail"] as? String).orEmpty(),
                durationSeconds = duration,
                recordedAtMillis = (data["recordedAtMillis"] as? Number)?.toLong() ?: 0L,
                createdAt = doc.getTimestamp("createdAt")
            )
        } catch (_: Exception) {
            null
        }
    }

    fun observeWatchTimeLogs(): Flow<List<com.example.model.WatchTimeEntry>> = callbackFlow {
        val user = auth.currentUser
        if (user == null) {
            trySend(emptyList())
            awaitClose {}
            return@callbackFlow
        }
        val query = if (isUserAdmin(user.email)) {
            db.collection("watch_time_logs")
        } else {
            db.collection("watch_time_logs").whereEqualTo("userId", user.uid)
        }
        val reg = query.addSnapshotListener { snapshot, error ->
            if (error != null) {
                Log.w("NewsRepo", "Watch time listener note: ${error.message}")
                return@addSnapshotListener
            }
            if (snapshot != null) {
                val logs = snapshot.documents.mapNotNull { parseWatchTimeDoc(it) }
                    .filter { it.id.isNotBlank() && it.durationSeconds > 0L }
                    .sortedByDescending { it.effectiveTimestampMillis }
                trySend(logs)
            }
        }
        awaitClose { reg.remove() }
    }

    suspend fun getWatchTimeLogsOnce(): List<com.example.model.WatchTimeEntry> {
        val user = auth.currentUser ?: return emptyList()
        return try {
            val query = if (isUserAdmin(user.email)) {
                db.collection("watch_time_logs")
            } else {
                db.collection("watch_time_logs").whereEqualTo("userId", user.uid)
            }
            val snapshot = query.get().await()
            snapshot.documents.mapNotNull { parseWatchTimeDoc(it) }
                .filter { it.id.isNotBlank() }
                .distinctBy { it.id }
                .sortedByDescending { it.effectiveTimestampMillis }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun recordWatchTime(entry: com.example.model.WatchTimeEntry, fallbackArticle: NewsArticle? = null) {
        if (entry.articleId.isBlank() || entry.durationSeconds <= 0L) return
        val uid = auth.currentUser?.uid ?: return
        val safeDuration = entry.durationSeconds.coerceIn(1L, 86400L)
        val docId = entry.id.ifBlank { "watch_${entry.recordedAtMillis.takeIf { it > 0L } ?: System.currentTimeMillis()}_${entry.articleId.take(12)}" }
        val payload = mapOf(
            "articleId" to entry.articleId.trim().take(120),
            "articleTitle" to entry.articleTitle.trim().take(300),
            "authorName" to entry.authorName.trim().take(100),
            "category" to entry.category.trim().take(60),
            "userId" to uid,
            "userName" to entry.userName.trim().ifBlank { "Citizen Reader" }.take(100),
            "userEmail" to entry.userEmail.trim().take(150),
            "durationSeconds" to safeDuration,
            "recordedAtMillis" to (if (entry.recordedAtMillis > 0L) entry.recordedAtMillis else System.currentTimeMillis()),
            "createdAt" to FieldValue.serverTimestamp()
        )
        try {
            db.collection("watch_time_logs").document(docId).set(payload, SetOptions.merge()).await()
            val artRef = db.collection("news_articles").document(entry.articleId)
            val snap = artRef.get().await()
            if (snap.exists()) {
                artRef.update(
                    mapOf(
                        "totalWatchTimeSeconds" to FieldValue.increment(safeDuration),
                        "watchSessionsCount" to FieldValue.increment(1L),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
        } catch (e: Exception) {
            Log.w("NewsRepo", "Failed to record watch time: ${e.message}")
        }
    }

    // --- User Active Daily Streaks ---

    fun getOrCreateDeviceStreakId(): String {
        val sp = appContext?.getSharedPreferences("cityvoice_streaks", Context.MODE_PRIVATE)
            ?: return "device_reader"
        val existing = sp.getString("device_streak_id", null)
        if (!existing.isNullOrBlank()) return existing
        val created = "device_" + java.util.UUID.randomUUID().toString().replace("-", "").take(12)
        sp.edit().putString("device_streak_id", created).apply()
        return created
    }

    fun getCachedUserStreak(userKey: String): com.example.model.UserStreak? {
        val sp = appContext?.getSharedPreferences("cityvoice_streaks", Context.MODE_PRIVATE) ?: return null
        val prefix = "streak_${userKey.replace(Regex("[^a-zA-Z0-9_-]"), "_")}_"
        val lastActiveDate = sp.getString("${prefix}lastDate", null) ?: return null
        val activeDatesStr = sp.getString("${prefix}dates", "") ?: ""
        return com.example.model.UserStreak(
            id = userKey,
            userId = userKey,
            userName = sp.getString("${prefix}name", "Citizen Reader") ?: "Citizen Reader",
            userEmail = sp.getString("${prefix}email", "") ?: "",
            role = sp.getString("${prefix}role", "READER") ?: "READER",
            currentStreakDays = sp.getInt("${prefix}current", 0),
            longestStreakDays = sp.getInt("${prefix}longest", 0),
            totalActiveDays = sp.getInt("${prefix}total", 0),
            todayReadStoriesCount = sp.getInt("${prefix}todayStories", 0),
            lastActiveDate = lastActiveDate,
            activeDates = activeDatesStr.split(",").filter { it.isNotBlank() },
            lastActiveMillis = sp.getLong("${prefix}lastMillis", 0L)
        )
    }

    fun saveCachedUserStreak(userKey: String, streak: com.example.model.UserStreak) {
        val sp = appContext?.getSharedPreferences("cityvoice_streaks", Context.MODE_PRIVATE) ?: return
        val prefix = "streak_${userKey.replace(Regex("[^a-zA-Z0-9_-]"), "_")}_"
        sp.edit()
            .putString("${prefix}name", streak.userName)
            .putString("${prefix}email", streak.userEmail)
            .putString("${prefix}role", streak.role)
            .putInt("${prefix}current", streak.currentStreakDays)
            .putInt("${prefix}longest", streak.longestStreakDays)
            .putInt("${prefix}total", streak.totalActiveDays)
            .putInt("${prefix}todayStories", streak.todayReadStoriesCount)
            .putString("${prefix}lastDate", streak.lastActiveDate)
            .putString("${prefix}dates", streak.activeDates.joinToString(","))
            .putLong("${prefix}lastMillis", streak.lastActiveMillis)
            .apply()
    }

    private fun parseUserStreakDoc(doc: com.google.firebase.firestore.DocumentSnapshot): com.example.model.UserStreak? {
        return try {
            val data = doc.data ?: return null
            val activeDates = (data["activeDates"] as? List<*>)
                ?.mapNotNull { it?.toString()?.takeIf { s -> s.isNotBlank() } }
                ?: emptyList()
            val lastMillis = (data["lastActiveMillis"] as? Number)?.toLong()
                ?: doc.getTimestamp("updatedAt")?.toDate()?.time
                ?: 0L
            com.example.model.UserStreak(
                id = doc.id,
                userId = (data["userId"] as? String)?.ifBlank { doc.id } ?: doc.id,
                userName = (data["userName"] as? String)?.ifBlank { "Citizen Reader" } ?: "Citizen Reader",
                userEmail = (data["userEmail"] as? String).orEmpty(),
                role = (data["role"] as? String)?.ifBlank { "READER" } ?: "READER",
                currentStreakDays = ((data["currentStreakDays"] as? Number)?.toInt() ?: 0).coerceAtLeast(0),
                longestStreakDays = ((data["longestStreakDays"] as? Number)?.toInt() ?: 0).coerceAtLeast(0),
                totalActiveDays = ((data["totalActiveDays"] as? Number)?.toInt() ?: activeDates.size).coerceAtLeast(0),
                todayReadStoriesCount = ((data["todayReadStoriesCount"] as? Number)?.toInt() ?: 0).coerceAtLeast(0),
                lastActiveDate = (data["lastActiveDate"] as? String).orEmpty(),
                activeDates = activeDates,
                lastActiveMillis = lastMillis,
                updatedAt = doc.getTimestamp("updatedAt")
            )
        } catch (e: Exception) {
            Log.w("NewsRepo", "Fallback parse for streak ${doc.id}: ${e.message}")
            null
        }
    }

    fun observeAllUserStreaks(): Flow<List<com.example.model.UserStreak>> = callbackFlow {
        val user = auth.currentUser
        if (user == null) {
            trySend(emptyList())
            awaitClose {}
            return@callbackFlow
        }
        val query = if (isUserAdmin(user.email)) {
            db.collection("user_streaks")
        } else {
            db.collection("user_streaks").whereEqualTo("userId", user.uid)
        }
        val reg = query.addSnapshotListener { snap, err ->
            if (err != null) {
                Log.w("NewsRepo", "Observe streaks err: ${err.message}")
                return@addSnapshotListener
            }
            if (snap != null) {
                val today = com.example.model.StreakCalculator.todayDateString()
                val yesterday = com.example.model.StreakCalculator.yesterdayDateString()
                val sorted = snap.documents.mapNotNull { parseUserStreakDoc(it) }
                    .filter { it.id.isNotBlank() }
                    .sortedWith(
                        compareByDescending<com.example.model.UserStreak> { it.effectiveCurrentStreak(today, yesterday) }
                            .thenByDescending { it.longestStreakDays }
                            .thenByDescending { it.totalActiveDays }
                            .thenByDescending { it.lastActiveMillis }
                    )
                trySend(sorted)
            }
        }
        awaitClose { reg.remove() }
    }

    suspend fun getAllUserStreaksOnce(): List<com.example.model.UserStreak> {
        val user = auth.currentUser ?: return emptyList()
        val today = com.example.model.StreakCalculator.todayDateString()
        val yesterday = com.example.model.StreakCalculator.yesterdayDateString()
        return try {
            val query = if (isUserAdmin(user.email)) {
                db.collection("user_streaks")
            } else {
                db.collection("user_streaks").whereEqualTo("userId", user.uid)
            }
            val snap = query.get().await()
            snap.documents.mapNotNull { parseUserStreakDoc(it) }
                .filter { it.id.isNotBlank() }
                .distinctBy { it.id }
                .sortedWith(
                    compareByDescending<com.example.model.UserStreak> { it.effectiveCurrentStreak(today, yesterday) }
                        .thenByDescending { it.longestStreakDays }
                        .thenByDescending { it.totalActiveDays }
                        .thenByDescending { it.lastActiveMillis }
                )
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun recordDailyStreakCheckIn(
        userKey: String,
        userName: String,
        userEmail: String,
        role: String,
        incrementStoryRead: Boolean = false
    ): com.example.model.StreakComputeResult {
        val authUid = auth.currentUser?.uid
        val safeDocId = authUid?.takeIf { it.isNotBlank() }
            ?: userKey.replace(Regex("[^a-zA-Z0-9_@.-]"), "_").ifBlank { getOrCreateDeviceStreakId() }
        val localCached = getCachedUserStreak(safeDocId)

        var cloudBest: com.example.model.UserStreak? = localCached
        if (authUid != null) {
            try {
                val snap = db.collection("user_streaks").document(safeDocId).get().await()
                if (snap.exists()) {
                    val parsed = parseUserStreakDoc(snap)
                    if (parsed != null && (cloudBest == null || parsed.lastActiveMillis >= cloudBest.lastActiveMillis || parsed.totalActiveDays > cloudBest.totalActiveDays)) {
                        cloudBest = parsed
                    }
                }
            } catch (_: Exception) {}
        }

        // If user just signed in with Google for the first time, merge any prior device-local streak days
        val deviceId = getOrCreateDeviceStreakId()
        if (cloudBest == null && safeDocId != deviceId) {
            val deviceCached = getCachedUserStreak(deviceId)
            if (deviceCached != null) {
                cloudBest = deviceCached.copy(id = safeDocId, userId = safeDocId)
            }
        }

        val computed = com.example.model.StreakCalculator.computeNextStreak(
            existing = cloudBest,
            userId = safeDocId,
            userName = userName,
            userEmail = userEmail,
            role = role,
            incrementStoryRead = incrementStoryRead
        )
        val updated = computed.streak
        saveCachedUserStreak(safeDocId, updated)

        if (authUid != null) {
            val payload = mapOf(
                "userId" to authUid,
                "userName" to updated.userName.trim().ifBlank { "Citizen Reader" }.take(100),
                "userEmail" to updated.userEmail.trim().take(150),
                "role" to updated.role.trim().ifBlank { "READER" }.take(20),
                "currentStreakDays" to updated.currentStreakDays.coerceAtLeast(0),
                "longestStreakDays" to updated.longestStreakDays.coerceAtLeast(0),
                "totalActiveDays" to updated.totalActiveDays.coerceAtLeast(0),
                "todayReadStoriesCount" to updated.todayReadStoriesCount.coerceAtLeast(0),
                "lastActiveDate" to updated.lastActiveDate.take(20),
                "activeDates" to updated.activeDates.takeLast(60),
                "lastActiveMillis" to updated.lastActiveMillis,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            try {
                db.collection("user_streaks").document(authUid)
                    .set(payload)
                    .await()
            } catch (e: Exception) {
                Log.w("NewsRepo", "Failed saving streak: ${e.message}")
            }
        }
        return computed
    }

    // --- User & Reporter Management ---

    private val commentsCollection = db.collection("comments")

    suspend fun getOrCreateUserProfile(user: FirebaseUser): UserProfile {
        val uid = user.uid
        val email = user.email.orEmpty().trim().lowercase()
        val docRef = usersCollection.document(uid)
        val snapshot = docRef.get().await()

        val googlePhoto = user.photoUrl?.toString().orEmpty().trim().take(1000)
        val googleName = user.displayName.orEmpty().trim().take(100)

        if (snapshot.exists()) {
            val existing = snapshot.toObject(UserProfile::class.java)
            if (existing != null) {
                // Check if user is the primary admin and ensure role is ADMIN
                if (isUserAdmin(email) && !existing.isAdmin) {
                    docRef.update(mapOf("role" to UserRole.ADMIN.name, "isActive" to true, "status" to "ACTIVE", "updatedAt" to FieldValue.serverTimestamp())).await()
                    return existing.copy(role = UserRole.ADMIN.name, isActive = true, status = "ACTIVE")
                }
                // If a non-admin was previously saved as ADMIN, correct them to REPORTER
                if (!isUserAdmin(email) && existing.isAdmin) {
                    docRef.update(mapOf("role" to UserRole.REPORTER.name, "updatedAt" to FieldValue.serverTimestamp())).await()
                    return existing.copy(role = UserRole.REPORTER.name)
                }

                // Always check if there is an active invite or updated license from administrator
                if (email.isNotBlank()) {
                    try {
                        val inviteDocId = "invite_" + email.replace("@", "_at_").replace(".", "_")
                        val directInviteDoc = usersCollection.document(inviteDocId).get().await()
                        val inviteData = if (directInviteDoc.exists()) directInviteDoc else {
                            val inviteQuery = usersCollection.whereEqualTo("email", email).get().await()
                            if (!inviteQuery.isEmpty) inviteQuery.documents.firstOrNull { it.id != uid } else null
                        }
                        if (inviteData != null && inviteData.exists()) {
                            val invitedProfile = inviteData.toObject(UserProfile::class.java)
                            if (invitedProfile != null) {
                                val updates = mutableMapOf<String, Any>()
                                var newExp = existing.licenseExpiresAtMillis
                                var newDays = existing.licenseDays
                                var needsUpdate = false

                                if (invitedProfile.licenseDays >= 0 && (invitedProfile.licenseDays != existing.licenseDays || invitedProfile.licenseExpiresAtMillis > existing.licenseExpiresAtMillis)) {
                                    newDays = invitedProfile.licenseDays.coerceAtLeast(0)
                                    newExp = if (invitedProfile.licenseExpiresAtMillis > 0L) invitedProfile.licenseExpiresAtMillis
                                             else if (newDays > 0) System.currentTimeMillis() + (newDays.toLong() * 24 * 60 * 60 * 1000L)
                                             else 0L
                                    updates["licenseDays"] = newDays
                                    updates["licenseExpiresAtMillis"] = newExp
                                    updates["isActive"] = invitedProfile.isActive
                                    updates["status"] = if (invitedProfile.isActive) "ACTIVE" else "BLOCKED"
                                    updates["updatedAt"] = FieldValue.serverTimestamp()
                                    needsUpdate = true
                                }
                                if (invitedProfile.role.isNotBlank() && invitedProfile.role != existing.role && !existing.isAdmin &&
                                    invitedProfile.role in listOf(UserRole.REPORTER.name, UserRole.READER.name)
                                ) {
                                    updates["role"] = invitedProfile.role
                                    updates["updatedAt"] = FieldValue.serverTimestamp()
                                    needsUpdate = true
                                }

                                if (needsUpdate) {
                                    docRef.update(updates).await()
                                    if (inviteData.id != uid) {
                                        try { inviteData.reference.delete().await() } catch (_: Exception) {}
                                    }
                                    return existing.copy(
                                        licenseDays = newDays,
                                        licenseExpiresAtMillis = newExp,
                                        isActive = invitedProfile.isActive,
                                        status = if (invitedProfile.isActive) "ACTIVE" else "BLOCKED",
                                        role = if (updates.containsKey("role")) updates["role"].toString() else existing.role
                                    )
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.i("NewsRepo", "Invite sync note: ${e.message}")
                    }
                }

                // Return profile even if blocked/expired so UI clearly shows Block/Expired lockout screen
                return existing
            }
        }

        // Check if there is a pending invite for this email in Firebase
        val isSuperAdmin = isUserAdmin(email)
        var assignedRole = if (isSuperAdmin) UserRole.ADMIN.name else UserRole.READER.name
        var initialLicenseDays = 0
        var computedExpiry = 0L
        var invitedDisplayName = ""
        var invitedIsActive = true
        var inviteRefToDelete: com.google.firebase.firestore.DocumentReference? = null

        if (email.isNotBlank()) {
            try {
                val inviteDocId = "invite_" + email.replace("@", "_at_").replace(".", "_")
                val directInviteDoc = usersCollection.document(inviteDocId).get().await()
                val inviteData = if (directInviteDoc.exists()) directInviteDoc else {
                    val inviteQuery = usersCollection.whereEqualTo("email", email).get().await()
                    if (!inviteQuery.isEmpty) inviteQuery.documents.firstOrNull { it.id != uid } else null
                }

                if (inviteData != null && inviteData.exists()) {
                    val invitedProfile = inviteData.toObject(UserProfile::class.java)
                    if (invitedProfile != null) {
                        assignedRole = if (invitedProfile.role.equals(UserRole.REPORTER.name, ignoreCase = true)) {
                            UserRole.REPORTER.name
                        } else {
                            UserRole.READER.name
                        }
                        initialLicenseDays = invitedProfile.licenseDays.coerceAtLeast(0)
                        computedExpiry = when {
                            invitedProfile.licenseExpiresAtMillis > 0L -> invitedProfile.licenseExpiresAtMillis
                            initialLicenseDays > 0 -> System.currentTimeMillis() + (initialLicenseDays.toLong() * 24 * 60 * 60 * 1000L)
                            else -> 0L
                        }
                        invitedDisplayName = invitedProfile.displayName.trim()
                        invitedIsActive = invitedProfile.isActive
                        if (inviteData.id != uid) {
                            inviteRefToDelete = inviteData.reference
                        }
                    }
                }
            } catch (e: Exception) {
                Log.i("NewsRepo", "Invite query check notice: ${e.message}")
            }
        }

        if (isSuperAdmin) {
            assignedRole = UserRole.ADMIN.name
            initialLicenseDays = 0
            computedExpiry = 0L // Admin never expires
            invitedIsActive = true
        }

        val defaultName = when (assignedRole) {
            UserRole.ADMIN.name -> "Administrator"
            UserRole.REPORTER.name -> "Reporter"
            else -> "Citizen Reader"
        }
        val safeEmail = email.ifBlank { "$uid@cityvoice.app" }.take(150)
        val safeDisplayName = googleName
            .ifBlank { invitedDisplayName }
            .ifBlank { safeEmail.substringBefore("@") }
            .ifBlank { defaultName }
            .take(100)
        val resolvedStatus = when {
            !invitedIsActive -> "BLOCKED"
            else -> "ACTIVE"
        }
        val newProfile = UserProfile(
            id = uid,
            email = safeEmail,
            displayName = safeDisplayName,
            role = assignedRole,
            photoUrl = googlePhoto,
            isActive = invitedIsActive,
            status = resolvedStatus,
            licenseDays = initialLicenseDays,
            licenseExpiresAtMillis = computedExpiry
        )

        val payload = mapOf(
            "email" to newProfile.email,
            "displayName" to newProfile.displayName,
            "role" to newProfile.role,
            "photoUrl" to newProfile.photoUrl,
            "isActive" to newProfile.isActive,
            "status" to newProfile.status,
            "licenseDays" to newProfile.licenseDays,
            "licenseExpiresAtMillis" to newProfile.licenseExpiresAtMillis,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        docRef.set(payload).await()
        if (inviteRefToDelete != null) {
            try { inviteRefToDelete.delete().await() } catch (_: Exception) {}
        }
        return newProfile
    }

    suspend fun inviteReporter(email: String, role: String, displayName: String, validityDays: Int = 30): UserProfile {
        val cleanEmail = email.trim().lowercase().take(150)
        require(cleanEmail.contains("@")) { "Invalid email address format." }

        val uniqueToken = "inv_" + java.util.UUID.randomUUID().toString().take(8)
        val inviteDocId = "invite_" + cleanEmail.replace("@", "_at_").replace(".", "_")
        val adminEmail = auth.currentUser?.email ?: primaryAdminEmail
        val safeDays = validityDays.coerceIn(1, 36500)
        val safeName = displayName.trim().ifBlank { "Reporter" }.take(100)
        val safeRole = if (isUserAdmin(cleanEmail)) UserRole.ADMIN.name else UserRole.REPORTER.name

        // If this user already exists with a real Google UID doc, update that doc instead of creating a duplicate!
        val existingRealDoc = try {
            usersCollection.whereEqualTo("email", cleanEmail).get().await()
                .documents.firstOrNull { !it.id.startsWith("invite_") }
        } catch (_: Exception) { null }

        if (existingRealDoc != null) {
            val newExpiry = System.currentTimeMillis() + (safeDays.toLong() * 24L * 60L * 60L * 1000L)
            val updatePayload = mapOf(
                "email" to cleanEmail,
                "displayName" to safeName,
                "role" to safeRole,
                "isActive" to true,
                "status" to "ACTIVE",
                "invitedBy" to adminEmail,
                "licenseDays" to safeDays,
                "licenseExpiresAtMillis" to newExpiry,
                "inviteToken" to uniqueToken,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            existingRealDoc.reference.set(updatePayload, SetOptions.merge()).await()
            try { usersCollection.document(inviteDocId).delete().await() } catch (_: Exception) {}
            return UserProfile(
                id = existingRealDoc.id,
                email = cleanEmail,
                displayName = safeName,
                role = safeRole,
                isActive = true,
                status = "ACTIVE",
                invitedBy = adminEmail,
                licenseDays = safeDays,
                licenseExpiresAtMillis = newExpiry,
                inviteToken = uniqueToken
            )
        }

        val docRef = usersCollection.document(inviteDocId)
        val invitedProfile = UserProfile(
            id = inviteDocId,
            email = cleanEmail,
            displayName = safeName,
            role = safeRole,
            isActive = true,
            status = "INVITED",
            invitedBy = adminEmail,
            licenseDays = safeDays,
            licenseExpiresAtMillis = 0L, // computed on first Google activation
            inviteToken = uniqueToken
        )

        val payload = mapOf(
            "email" to invitedProfile.email,
            "displayName" to invitedProfile.displayName,
            "role" to invitedProfile.role,
            "isActive" to true,
            "status" to "INVITED",
            "invitedBy" to adminEmail,
            "licenseDays" to safeDays,
            "licenseExpiresAtMillis" to 0L,
            "inviteToken" to uniqueToken,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        docRef.set(payload, SetOptions.merge()).await()
        logSecurityAuditEvent("INVITE_REPORTER", inviteDocId, "Invited $cleanEmail ($safeRole, ${safeDays}d)")
        return invitedProfile
    }

    private fun sanitizeReportersList(rawList: List<UserProfile>): List<UserProfile> {
        if (rawList.isEmpty()) return emptyList()

        // Filter out corrupted ghost docs (no email AND no displayName) and regular public READER accounts
        val staffOnly = rawList.filter { profile ->
            val hasEmail = profile.email.isNotBlank()
            val hasName = profile.displayName.isNotBlank()
            if (!hasEmail && !hasName) return@filter false
            val isStaffRole = profile.role.equals(UserRole.REPORTER.name, ignoreCase = true) ||
                profile.role.equals(UserRole.ADMIN.name, ignoreCase = true) ||
                isUserAdmin(profile.email) ||
                profile.id.startsWith("invite_")
            isStaffRole
        }

        // Group strictly by lowercased email (or id if email is somehow empty)
        val grouped = staffOnly.groupBy { profile ->
            if (profile.email.isNotBlank()) profile.email.trim().lowercase() else profile.id
        }

        val result = mutableListOf<UserProfile>()
        for ((_, profiles) in grouped) {
            if (profiles.size == 1) {
                result.add(profiles.first())
            } else {
                // Prefer real Google UID doc over invite_ doc, and pick latest updatedAt (NEVER maxOf, so decreases work!)
                val realUsers = profiles.filter { !it.id.startsWith("invite_") }
                val candidates = if (realUsers.isNotEmpty()) realUsers else profiles
                val newest = candidates.maxByOrNull { it.updatedAt?.toDate()?.time ?: 0L } ?: candidates.first()
                val adminRole = profiles.firstOrNull { isUserAdmin(it.email) || it.role.equals("ADMIN", ignoreCase = true) }?.role
                result.add(
                    if (adminRole != null && newest.role != adminRole) newest.copy(role = adminRole) else newest
                )
            }
        }
        return result.sortedWith(
            compareByDescending<UserProfile> { it.isSuperAdmin }
                .thenByDescending { it.isAdmin }
                .thenBy { it.displayName.ifBlank { it.email }.lowercase() }
        )
    }

    fun observeReporters(): Flow<List<UserProfile>> = flow {
        if (auth.currentUser == null) {
            emit(emptyList())
            return@flow
        }
        emitAll(
            usersCollection.snapshots().map { snapshot ->
                val raw = snapshot.toObjects(UserProfile::class.java)
                sanitizeReportersList(raw)
            }.catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val exceptionToLog = firestoreError ?: (error as? Exception)
                if (exceptionToLog != null) {
                    Log.w("NewsRepo", "Reporter flow notice: ${exceptionToLog.message}")
                }
                emit(emptyList())
            }
        )
    }

    suspend fun getReportersOnce(): List<UserProfile> {
        if (auth.currentUser == null) return emptyList()
        return try {
            val snapshot = usersCollection.get().await()
            val raw = snapshot.toObjects(UserProfile::class.java)
            // Quietly clean up corrupted ghost documents (no email AND no displayName AND role == READER)
            for (doc in snapshot.documents) {
                val em = doc.getString("email").orEmpty().trim()
                val dn = doc.getString("displayName").orEmpty().trim()
                val rl = doc.getString("role").orEmpty().trim()
                if (em.isBlank() && dn.isBlank() && rl.isBlank()) {
                    try { doc.reference.delete().await() } catch (_: Exception) {}
                }
            }
            sanitizeReportersList(raw)
        } catch (e: Exception) {
            Log.w("NewsRepo", "Reporter fetch notice: ${e.message}")
            emptyList()
        }
    }

    suspend fun updateReporterStatus(userId: String, isActive: Boolean) {
        requireUserId()
        try {
            val snap = usersCollection.document(userId).get().await()
            if (snap.exists()) {
                val currentStatus = snap.getString("status").orEmpty()
                val nextStatus = when {
                    !isActive -> "BLOCKED"
                    currentStatus.equals("INVITED", ignoreCase = true) -> "INVITED"
                    else -> "ACTIVE"
                }
                snap.reference.update(
                    mapOf(
                        "isActive" to isActive,
                        "status" to nextStatus,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
                logSecurityAuditEvent("UPDATE_REPORTER_STATUS", userId, "status=$nextStatus active=$isActive")
            }
        } catch (e: Exception) {
            Log.e("NewsRepo", "Failed to update reporter status", e)
            throw e
        }
    }

    suspend fun deleteReporter(userId: String) {
        requireUserId()
        try {
            val docSnap = try { usersCollection.document(userId).get().await() } catch (_: Exception) { null }
            val cleanEmail = docSnap?.getString("email").orEmpty().trim().lowercase()

            usersCollection.document(userId).delete().await()

            if (cleanEmail.isNotBlank()) {
                val inviteDocId = "invite_" + cleanEmail.replace("@", "_at_").replace(".", "_")
                try { usersCollection.document(inviteDocId).delete().await() } catch (_: Exception) {}
                try {
                    val allDocs = usersCollection.get().await()
                    for (m in allDocs.documents) {
                        val docEmail = m.getString("email").orEmpty().trim().lowercase()
                        val docName = m.getString("displayName").orEmpty().trim()
                        if (docEmail == cleanEmail || (docEmail.isBlank() && docName.isBlank() && m.getString("role").isNullOrBlank())) {
                            try { m.reference.delete().await() } catch (_: Exception) {}
                        }
                    }
                } catch (_: Exception) {}
            }
            logSecurityAuditEvent("DELETE_REPORTER", userId, "Removed staff access")
        } catch (e: Exception) {
            Log.e("NewsRepo", "Failed to delete reporter", e)
            throw e
        }
    }

    suspend fun renewReporterLicense(userId: String, days: Int, reporterEmail: String = "") {
        requireUserId()
        try {
            val safeDays = days.coerceAtLeast(0)
            val isExpired = safeDays <= 0

            // Inspect existing target doc so we preserve INVITED status & never create an empty ghost document
            val targetDocSnap = try { usersCollection.document(userId).get().await() } catch (_: Exception) { null }
            val existingStatus = targetDocSnap?.getString("status").orEmpty()
            val wasInvited = userId.startsWith("invite_") || existingStatus.equals("INVITED", ignoreCase = true)

            val newExpiry = when {
                isExpired -> System.currentTimeMillis() - 1000L
                wasInvited -> 0L // Invited reporters start their countdown upon Google activation, unless already active
                else -> System.currentTimeMillis() + (safeDays.toLong() * 24L * 60L * 60L * 1000L)
            }
            val nextStatus = when {
                isExpired -> "EXPIRED"
                wasInvited -> "INVITED"
                else -> "ACTIVE"
            }

            val payload = mutableMapOf<String, Any>(
                "licenseDays" to safeDays,
                "licenseExpiresAtMillis" to newExpiry,
                "isActive" to !isExpired,
                "status" to nextStatus,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            // Ensure role is never lost on partial updates
            val existingRole = targetDocSnap?.getString("role").orEmpty()
            if (existingRole.isBlank()) {
                payload["role"] = UserRole.REPORTER.name
            }

            // 1. Update ONLY if direct doc already exists (NEVER blindly set() a new blank ghost doc!)
            if (targetDocSnap != null && targetDocSnap.exists()) {
                usersCollection.document(userId).update(payload).await()
            }

            // 2. Fetch email if not passed, and update all real docs matching that email (case-insensitive safe)
            val cleanEmail = reporterEmail.trim().lowercase().ifBlank {
                targetDocSnap?.getString("email").orEmpty().trim().lowercase()
            }

            if (cleanEmail.isNotBlank()) {
                val inviteDocId = "invite_" + cleanEmail.replace("@", "_at_").replace(".", "_")
                val allUsers = try { usersCollection.get().await().documents } catch (_: Exception) { emptyList() }
                val emailMatches = allUsers.filter {
                    it.getString("email").orEmpty().trim().lowercase() == cleanEmail
                }
                val hasRealUidDoc = emailMatches.any { !it.id.startsWith("invite_") }

                for (doc in emailMatches) {
                    if (hasRealUidDoc && doc.id == inviteDocId) {
                        // Clean up redundant invite doc once real user doc exists
                        try { doc.reference.delete().await() } catch (_: Exception) {}
                    } else {
                        val docWasInvited = doc.id.startsWith("invite_") ||
                            doc.getString("status").orEmpty().equals("INVITED", ignoreCase = true)
                        val docExpiry = when {
                            isExpired -> System.currentTimeMillis() - 1000L
                            docWasInvited -> 0L
                            else -> System.currentTimeMillis() + (safeDays.toLong() * 24L * 60L * 60L * 1000L)
                        }
                        val docStatus = when {
                            isExpired -> "EXPIRED"
                            docWasInvited -> "INVITED"
                            else -> "ACTIVE"
                        }
                        val docPayload = mapOf<String, Any>(
                            "licenseDays" to safeDays,
                            "licenseExpiresAtMillis" to docExpiry,
                            "isActive" to !isExpired,
                            "status" to docStatus,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                        try { doc.reference.update(docPayload).await() } catch (_: Exception) {}
                    }
                }
            }
            logSecurityAuditEvent("RENEW_REPORTER_LICENSE", userId, "days=$safeDays status=$nextStatus")
        } catch (e: Exception) {
            Log.e("NewsRepo", "Failed to renew reporter license", e)
            throw e
        }
    }

    suspend fun updateReporterRole(userId: String, newRole: String) {
        requireUserId()
        try {
            val snap = usersCollection.document(userId).get().await()
            if (snap.exists()) {
                snap.reference.update(
                    mapOf(
                        "role" to newRole,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
                logSecurityAuditEvent("UPDATE_REPORTER_ROLE", userId, "role=$newRole")
            }
        } catch (e: Exception) {
            Log.e("NewsRepo", "Failed to update reporter role", e)
            throw e
        }
    }

    fun getCachedUserProfile(): UserProfile {
        val sp = appContext?.getSharedPreferences("cityvoice_user_profile", Context.MODE_PRIVATE)
            ?: return UserProfile(role = "READER")
        val id = sp.getString("id", auth.currentUser?.uid ?: "") ?: ""
        val email = sp.getString("email", auth.currentUser?.email ?: "") ?: ""
        val displayName = sp.getString("displayName", auth.currentUser?.displayName ?: "") ?: ""
        val city = sp.getString("city", "") ?: ""
        val district = sp.getString("district", "") ?: ""
        val phoneNumber = sp.getString("phoneNumber", "") ?: ""
        val role = sp.getString("role", if (isUserAdmin(email)) UserRole.ADMIN.name else "READER") ?: "READER"
        return UserProfile(
            id = id,
            email = email,
            displayName = displayName,
            city = city,
            district = district,
            phoneNumber = phoneNumber,
            role = role,
            isActive = true
        )
    }

    fun clearCachedUserProfile() {
        val sp = appContext?.getSharedPreferences("cityvoice_user_profile", Context.MODE_PRIVATE) ?: return
        sp.edit().clear().apply()
    }

    /**
     * Wipes account-scoped local caches and temporary staged APK artifacts on sign-out or
     * account switch so a subsequent device user cannot inspect prior staff metadata.
     */
    fun clearSensitiveSessionCaches() {
        clearCachedUserProfile()
        appContext?.getSharedPreferences("cityvoice_apk_releases", Context.MODE_PRIVATE)
            ?.edit()?.clear()?.apply()
        appContext?.getSharedPreferences("cityvoice_config", Context.MODE_PRIVATE)
            ?.edit()?.remove("secretPin")?.apply()
        appContext?.let { ctx ->
            com.example.util.ApkMetadataExtractor.cleanupAllStagedFiles(ctx)
        }
    }

    /**
     * Appends an immutable, sanitized security audit event to `/security_audit_logs/{logId}`.
     * Never stores passwords, OAuth tokens, or secret PINs, and never blocks core user flows.
     */
    suspend fun logSecurityAuditEvent(
        action: String,
        targetId: String = "",
        details: String = ""
    ) {
        val currentUser = auth.currentUser ?: return
        val cleanAction = action.trim().uppercase()
            .replace(Regex("[^A-Z0-9_\\-]"), "_")
            .take(64)
            .ifBlank { return }
        val cleanTarget = targetId.trim().take(128)
        val cleanDetails = details.trim().take(300)
        val now = System.currentTimeMillis()
        val logId = "audit_${now}_${java.util.UUID.randomUUID().toString().replace("-", "").take(8)}"
        val payload = mapOf(
            "actorUid" to currentUser.uid,
            "actorEmail" to currentUser.email.orEmpty().trim().lowercase().take(150),
            "action" to cleanAction,
            "targetId" to cleanTarget,
            "details" to cleanDetails,
            "clientTimestampMillis" to now,
            "createdAt" to FieldValue.serverTimestamp()
        )
        try {
            db.collection("security_audit_logs").document(logId).set(payload).await()
        } catch (e: Exception) {
            Log.w("NewsRepo", "Audit log write skipped: ${e.message}")
        }
    }

    fun saveCachedUserProfile(profile: UserProfile) {
        val sp = appContext?.getSharedPreferences("cityvoice_user_profile", Context.MODE_PRIVATE) ?: return
        sp.edit()
            .putString("id", profile.id)
            .putString("email", profile.email)
            .putString("displayName", profile.displayName)
            .putString("city", profile.city)
            .putString("district", profile.district)
            .putString("phoneNumber", profile.phoneNumber)
            .putString("role", profile.role)
            .apply()
    }

    suspend fun updateUserProfile(profile: UserProfile) {
        val authUser = auth.currentUser
        val uid = profile.id.ifBlank { authUser?.uid ?: "" }
        val cleanDisplayName = profile.displayName.trim()
            .ifBlank { authUser?.displayName?.trim().orEmpty() }
            .ifBlank { "Citizen Reader" }
            .take(100)
        val cleanCity = profile.city.trim().take(80)
        val cleanDistrict = profile.district.trim().take(80)
        val cleanPhone = profile.phoneNumber.trim().take(30)
        val fallbackEmail = authUser?.email?.trim()?.lowercase().orEmpty()
            .ifBlank { profile.email.trim().lowercase() }
            .take(150)

        saveCachedUserProfile(
            profile.copy(
                id = uid,
                displayName = cleanDisplayName,
                city = cleanCity,
                district = cleanDistrict,
                phoneNumber = cleanPhone,
                email = fallbackEmail
            )
        )
        if (uid.isBlank()) return // Saved locally for reader

        try {
            val docRef = db.collection("users").document(uid)
            val snap = docRef.get().await()
            if (snap.exists()) {
                // Firestore security rules require email immutability on non-admin self-updates
                val preservedEmail = snap.getString("email").orEmpty().trim().lowercase()
                    .ifBlank { fallbackEmail }
                    .take(150)
                val updatePayload = mapOf(
                    "displayName" to cleanDisplayName,
                    "city" to cleanCity,
                    "district" to cleanDistrict,
                    "phoneNumber" to cleanPhone,
                    "email" to preservedEmail,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                docRef.update(updatePayload).await()
                saveCachedUserProfile(
                    profile.copy(
                        id = uid,
                        displayName = cleanDisplayName,
                        city = cleanCity,
                        district = cleanDistrict,
                        phoneNumber = cleanPhone,
                        email = preservedEmail
                    )
                )
            } else {
                val createPayload = mapOf(
                    "email" to fallbackEmail.ifBlank { "$uid@cityvoice.app" },
                    "displayName" to cleanDisplayName,
                    "role" to if (isUserAdmin(fallbackEmail)) UserRole.ADMIN.name else UserRole.READER.name,
                    "photoUrl" to authUser?.photoUrl?.toString().orEmpty().take(1000),
                    "isActive" to true,
                    "status" to "ACTIVE",
                    "city" to cleanCity,
                    "district" to cleanDistrict,
                    "phoneNumber" to cleanPhone,
                    "licenseDays" to 0,
                    "licenseExpiresAtMillis" to 0L,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                docRef.set(createPayload).await()
            }
        } catch (e: Exception) {
            Log.e("NewsRepo", "Failed to update user profile", e)
            throw e
        }
    }

    // --- Comments & Feedback ---

    private fun parseCommentDoc(doc: com.google.firebase.firestore.DocumentSnapshot): com.example.model.ArticleComment? {
        return try {
            val data = doc.data ?: return null
            val text = (data["commentText"] as? String).orEmpty().trim()
            if (text.isBlank() || text == "❤️ Liked this report") return null
            com.example.model.ArticleComment(
                id = doc.id,
                articleId = (data["articleId"] as? String).orEmpty(),
                articleTitle = (data["articleTitle"] as? String).orEmpty(),
                userName = (data["userName"] as? String)?.ifBlank { "Citizen Reader" } ?: "Citizen Reader",
                userEmail = (data["userEmail"] as? String).orEmpty(),
                userId = (data["userId"] as? String).orEmpty(),
                commentText = text,
                clientTimestampMillis = (data["clientTimestampMillis"] as? Number)?.toLong() ?: 0L,
                createdAt = doc.getTimestamp("createdAt")
            )
        } catch (_: Exception) {
            null
        }
    }

    fun observeComments(): Flow<List<com.example.model.ArticleComment>> = callbackFlow {
        val instances = getAllFirestoreInstances()
        val latestBySource = java.util.concurrent.ConcurrentHashMap<String, List<com.example.model.ArticleComment>>()

        fun emitMerged() {
            val merged = latestBySource.values.flatten()
                .filter { it.id.isNotBlank() }
                .distinctBy { it.id }
                .sortedByDescending { it.createdAtMillis }
            trySend(merged)
        }

        val registrations = mutableListOf<com.google.firebase.firestore.ListenerRegistration>()
        instances.forEachIndexed { index, fs ->
            try {
                val reg = fs.collection("comments").addSnapshotListener { snapshot, error ->
                    if (error != null) {
                        Log.w("NewsRepo", "Comments listener note: ${error.message}")
                        return@addSnapshotListener
                    }
                    if (snapshot != null) {
                        latestBySource["inst_$index"] = snapshot.documents.mapNotNull { parseCommentDoc(it) }
                        emitMerged()
                    }
                }
                registrations.add(reg)
            } catch (e: Exception) {
                Log.w("NewsRepo", "Error registering comments listener: ${e.message}")
            }
        }

        awaitClose { registrations.forEach { it.remove() } }
    }

    suspend fun addComment(articleId: String, articleTitle: String, commentText: String, userName: String) {
        val uid = requireUserId()
        val cleanComment = commentText.trim().take(2000)
        require(cleanComment.isNotBlank()) { "Please enter a comment before posting." }
        require(cleanComment != "❤️ Liked this report") { "Invalid comment content." }
        val cleanArticleId = articleId.trim()
        require(cleanArticleId.isNotBlank()) { "Invalid article reference." }

        val articleSnap = try {
            db.collection("news_articles").document(cleanArticleId).get().await()
        } catch (_: Exception) { null }
        if (articleSnap != null && !articleSnap.exists()) {
            throw IllegalStateException("This story is not available for cloud comments yet.")
        }

        val nowMillis = System.currentTimeMillis()
        val docId = "comment_${nowMillis}_${java.util.UUID.randomUUID().toString().take(6)}"
        val authUser = auth.currentUser
        val effectiveEmail = authUser?.email.orEmpty().ifBlank {
            getCachedUserProfile().email
        }.trim().take(150)
        val effectiveName = (if (userName.isNotBlank() && userName != "Local Resident") {
            userName
        } else {
            authUser?.displayName?.takeIf { it.isNotBlank() }
                ?: getCachedUserProfile().displayName.takeIf { it.isNotBlank() }
                ?: "Citizen Reader"
        }).trim().take(100)
        val payload = mapOf(
            "articleId" to cleanArticleId,
            "articleTitle" to articleTitle.trim().take(300),
            "userName" to effectiveName,
            "userEmail" to effectiveEmail,
            "userId" to uid,
            "commentText" to cleanComment,
            "clientTimestampMillis" to nowMillis,
            "createdAt" to FieldValue.serverTimestamp()
        )
        db.collection("comments").document(docId).set(payload, SetOptions.merge()).await()
    }

    suspend fun deleteComment(commentId: String) {
        requireUserId()
        try {
            db.collection("comments").document(commentId).delete().await()
        } catch (e: Exception) {
            Log.e("NewsRepo", "Failed to delete comment", e)
            throw e
        }
    }

    // --- App Configuration Helpers ---

    private fun findField(data: Map<String, Any?>, vararg candidates: String): Any? {
        for (c in candidates) {
            if (data.containsKey(c)) return data[c]
        }
        val normalizedCandidates = candidates.map { it.replace("_", "").replace("-", "").lowercase() }
        for ((key, value) in data) {
            val cleanKey = key.trim().replace("_", "").replace("-", "").lowercase()
            if (cleanKey in normalizedCandidates) return value
        }
        return null
    }

    private fun parseBooleanFlexible(value: Any?, default: Boolean = false): Boolean {
        if (value == null) return default
        return when (value) {
            is Boolean -> value
            is Number -> value.toInt() == 1
            is String -> {
                when (value.trim().lowercase()) {
                    "true", "yes", "1", "t", "y", "suspended", "maintenance", "on", "enable", "enabled", "block", "blocked" -> true
                    "false", "no", "0", "f", "n", "active", "live", "off", "disable", "disabled", "unblock", "normal" -> false
                    else -> default
                }
            }
            else -> default
        }
    }

    fun parseAppConfig(data: Map<String, Any?>?): AppConfig {
        if (data == null) return getCachedAppConfig()

        // Match any suspension field name regardless of naming style or casing
        val rawSuspended = findField(
            data,
            "isAppSuspended",
            "suspended",
            "isSuspended",
            "is_app_suspended",
            "suspend",
            "suspendApp",
            "suspend_app",
            "appSuspended",
            "app_suspended",
            "maintenance",
            "maintenanceMode",
            "isMaintenance"
        )
        val statusVal = findField(data, "status", "appStatus", "app_status")?.toString()?.trim()?.lowercase()
        val isSuspended = when {
            rawSuspended != null -> parseBooleanFlexible(rawSuspended, default = false)
            statusVal != null -> statusVal in listOf("suspended", "maintenance", "blocked", "offline", "disabled")
            else -> false
        }

        val rawForce = findField(data, "isUpdateForce", "forceUpdate", "force_update", "is_update_force", "force")
        val isUpdateForce = parseBooleanFlexible(rawForce, default = false)

        val rawBroadcast = findField(data, "updateBroadcastActive", "broadcastActive", "broadcast", "isBroadcast", "updateBroadcast")
        val updateBroadcastActive = parseBooleanFlexible(rawBroadcast, default = false)

        val rawMsg = findField(data, "suspensionMessage", "maintenanceMessage", "suspendMessage", "message", "maintenance_message")
        val msg = rawMsg?.toString() ?: ""

        val rawAppName = findField(data, "appName", "app_name", "name")
        val rawNameStr = rawAppName?.toString()?.trim().orEmpty()
        val appName = if (rawNameStr.isBlank() || rawNameStr.contains("moodala", ignoreCase = true)) {
            "CityVoice"
        } else {
            rawNameStr
        }

        val rawAppVersion = findField(data, "appVersion", "app_version")
        val appVersion = rawAppVersion?.toString()?.trim()?.ifBlank { "v3.2.16" } ?: "v3.2.16"

        val rawLatestVersion = findField(data, "latestVersion", "latest_version", "version")
        val latestVersion = rawLatestVersion?.toString()?.trim()?.ifBlank { "3.2.16" } ?: "3.2.16"

        val latestVersionCode = (findField(data, "latestVersionCode", "latest_version_code", "versionCode") as? Number)?.toInt() ?: 0

        val rawUpdateTitle = findField(data, "updateTitle", "update_title")
        val updateTitle = rawUpdateTitle?.toString() ?: ""

        val rawUpdateNotes = findField(data, "updateNotes", "update_notes", "notes")
        val updateNotes = rawUpdateNotes?.toString() ?: ""

        val rawUpdateApkUrl = findField(data, "updateApkUrl", "update_apk_url", "apkUrl", "downloadUrl")
        val rawApkUrlStr = rawUpdateApkUrl?.toString()?.trim().orEmpty()
        val updateApkUrl = if (rawApkUrlStr.equals(AppConfig.LEGACY_PREVIEW_APK_URL, ignoreCase = true)) "" else rawApkUrlStr

        val activeReleaseId = findField(data, "activeReleaseId", "active_release_id")?.toString()?.trim().orEmpty()
        val activeDriveFileId = findField(data, "activeDriveFileId", "active_drive_file_id")?.toString()?.trim().orEmpty()
        val activeApkFileName = findField(data, "activeApkFileName", "active_apk_file_name")?.toString()?.trim().orEmpty()
        val activeApkSizeBytes = (findField(data, "activeApkSizeBytes", "active_apk_size_bytes") as? Number)?.toLong() ?: 0L
        val activeApkSha256 = findField(data, "activeApkSha256", "active_apk_sha256")?.toString()?.trim().orEmpty()
        val previousReleaseId = findField(data, "previousReleaseId", "previous_release_id")?.toString()?.trim().orEmpty()
        val rollbackNotice = findField(data, "rollbackNotice", "rollback_notice")?.toString()?.trim().orEmpty()

        val rawSecretPin = findField(data, "secretPin", "secret_pin", "adminPin", "pin")
        val secretPin = rawSecretPin?.toString()?.trim() ?: "7676"

        val rawLogo = findField(data, "customLogoUrl", "custom_logo_url", "logoUrl")
        val customLogoUrl = rawLogo?.toString() ?: ""

        val rawFont = findField(data, "defaultFontFamily", "default_font_family", "fontFamily")
        val defaultFontFamily = rawFont?.toString() ?: "Default"

        val rawMarquee = findField(data, "scrollingMarqueeText", "scrolling_marquee_text", "marquee")
        val scrollingMarqueeText = rawMarquee?.toString() ?: ""

        val rawTerms = findField(data, "termsAndConditionsNote", "terms_and_conditions_note", "termsAndConditions", "termsNote")
        val termsNote = AppConfig.resolveTermsWithDefaults(rawTerms?.toString())

        val updatedAtMillis = (findField(data, "updatedAtMillis", "updated_at_millis", "timestamp") as? Number)?.toLong()
            ?: (data["updatedAt"] as? com.google.firebase.Timestamp)?.toDate()?.time
            ?: 0L

        fun cleanBrand(v: String): String =
            v.replace("MoodalaKirana", "CityVoice", ignoreCase = true)
                .replace("Moodala Kirana", "CityVoice", ignoreCase = true)

        return AppConfig(
            appName = cleanBrand(appName),
            tagline = cleanBrand(findField(data, "tagline")?.toString() ?: "Live Local News & Public Voice"),
            aboutText = cleanBrand(findField(data, "aboutText", "about_text")?.toString() ?: ""),
            helpContactEmail = findField(data, "helpContactEmail", "help_contact_email", "email")?.toString() ?: "",
            helpContactPhone = findField(data, "helpContactPhone", "help_contact_phone", "phone")?.toString() ?: "",
            helplineAddress = findField(data, "helplineAddress", "helpline_address", "address")?.toString() ?: "",
            appVersion = appVersion,
            secretPin = secretPin,
            customLogoUrl = customLogoUrl,
            defaultFontFamily = defaultFontFamily,
            scrollingMarqueeText = cleanBrand(scrollingMarqueeText),
            latestVersion = latestVersion,
            latestVersionCode = latestVersionCode,
            updateTitle = cleanBrand(updateTitle),
            updateNotes = cleanBrand(updateNotes),
            updateApkUrl = updateApkUrl,
            activeReleaseId = activeReleaseId,
            activeDriveFileId = activeDriveFileId,
            activeApkFileName = activeApkFileName,
            activeApkSizeBytes = activeApkSizeBytes,
            activeApkSha256 = activeApkSha256,
            previousReleaseId = previousReleaseId,
            rollbackNotice = rollbackNotice,
            isUpdateForce = isUpdateForce,
            updateBroadcastActive = updateBroadcastActive,
            isAppSuspended = isSuspended,
            suspensionMessage = cleanBrand(msg),
            termsAndConditionsNote = cleanBrand(termsNote),
            updatedAtMillis = updatedAtMillis
        )
    }

    fun getCachedAppConfig(): AppConfig {
        val sp = appContext?.getSharedPreferences("cityvoice_config", Context.MODE_PRIVATE) ?: return AppConfig()
        if (!sp.contains("isAppSuspended") && !sp.contains("appName")) return AppConfig()
        fun cleanBrand(v: String): String =
            v.replace("MoodalaKirana", "CityVoice", ignoreCase = true)
                .replace("Moodala Kirana", "CityVoice", ignoreCase = true)
        val cachedName = (sp.getString("appName", "CityVoice") ?: "CityVoice").let {
            if (it.isBlank() || it.contains("moodala", ignoreCase = true)) "CityVoice" else cleanBrand(it)
        }
        val cachedTerms = AppConfig.resolveTermsWithDefaults(
            sp.getString("termsAndConditionsNote", AppConfig.DEFAULT_TERMS_AND_CONDITIONS)
        )
        return AppConfig(
            appName = cachedName,
            tagline = cleanBrand(sp.getString("tagline", "Live Local News & Public Voice") ?: "Live Local News & Public Voice"),
            aboutText = cleanBrand(sp.getString("aboutText", "") ?: ""),
            helpContactEmail = sp.getString("helpContactEmail", "") ?: "",
            helpContactPhone = sp.getString("helpContactPhone", "") ?: "",
            helplineAddress = sp.getString("helplineAddress", "") ?: "",
            appVersion = sp.getString("appVersion", "v3.2.16") ?: "v3.2.16",
            secretPin = sp.getString("secretPin", "7676") ?: "7676",
            customLogoUrl = sp.getString("customLogoUrl", "") ?: "",
            defaultFontFamily = sp.getString("defaultFontFamily", "Default") ?: "Default",
            scrollingMarqueeText = cleanBrand(sp.getString("scrollingMarqueeText", "") ?: ""),
            latestVersion = sp.getString("latestVersion", "3.2.16") ?: "3.2.16",
            latestVersionCode = sp.getInt("latestVersionCode", 0),
            updateTitle = cleanBrand(sp.getString("updateTitle", "🚀 CityVoice Latest Version Update") ?: ""),
            updateNotes = cleanBrand(sp.getString("updateNotes", "") ?: ""),
            updateApkUrl = (sp.getString("updateApkUrl", "") ?: "").let {
                if (it.equals(AppConfig.LEGACY_PREVIEW_APK_URL, ignoreCase = true)) "" else it
            },
            activeReleaseId = sp.getString("activeReleaseId", "") ?: "",
            activeDriveFileId = sp.getString("activeDriveFileId", "") ?: "",
            activeApkFileName = sp.getString("activeApkFileName", "") ?: "",
            activeApkSizeBytes = sp.getLong("activeApkSizeBytes", 0L),
            activeApkSha256 = sp.getString("activeApkSha256", "") ?: "",
            previousReleaseId = sp.getString("previousReleaseId", "") ?: "",
            rollbackNotice = sp.getString("rollbackNotice", "") ?: "",
            isUpdateForce = sp.getBoolean("isUpdateForce", false),
            updateBroadcastActive = sp.getBoolean("updateBroadcastActive", false),
            isAppSuspended = sp.getBoolean("isAppSuspended", false),
            suspensionMessage = sp.getString("suspensionMessage", "") ?: "",
            termsAndConditionsNote = cleanBrand(cachedTerms),
            updatedAtMillis = sp.getLong("updatedAtMillis", 0L)
        )
    }

    fun saveCachedAppConfig(config: AppConfig) {
        val sp = appContext?.getSharedPreferences("cityvoice_config", Context.MODE_PRIVATE) ?: return
        sp.edit()
            .putString("appName", config.appName)
            .putString("tagline", config.tagline)
            .putString("aboutText", config.aboutText)
            .putString("helpContactEmail", config.helpContactEmail)
            .putString("helpContactPhone", config.helpContactPhone)
            .putString("helplineAddress", config.helplineAddress)
            .putString("appVersion", config.appVersion)
            // Never persist plaintext admin gateway PIN on local disk
            .remove("secretPin")
            .putString("customLogoUrl", config.customLogoUrl)
            .putString("defaultFontFamily", config.defaultFontFamily)
            .putString("scrollingMarqueeText", config.scrollingMarqueeText)
            .putString("latestVersion", config.latestVersion)
            .putInt("latestVersionCode", config.latestVersionCode)
            .putString("updateTitle", config.updateTitle)
            .putString("updateNotes", config.updateNotes)
            .putString("updateApkUrl", config.updateApkUrl)
            .putString("activeReleaseId", config.activeReleaseId)
            .putString("activeDriveFileId", config.activeDriveFileId)
            .putString("activeApkFileName", config.activeApkFileName)
            .putLong("activeApkSizeBytes", config.activeApkSizeBytes)
            .putString("activeApkSha256", config.activeApkSha256)
            .putString("previousReleaseId", config.previousReleaseId)
            .putString("rollbackNotice", config.rollbackNotice)
            .putBoolean("isUpdateForce", config.isUpdateForce)
            .putBoolean("updateBroadcastActive", config.updateBroadcastActive)
            .putBoolean("isAppSuspended", config.isAppSuspended)
            .putString("suspensionMessage", config.suspensionMessage)
            .putString("termsAndConditionsNote", config.termsAndConditionsNote)
            .putLong("updatedAtMillis", config.updatedAtMillis)
            .apply()
    }

    fun getAllFirestoreInstances(): List<FirebaseFirestore> {
        return listOf(db)
    }

    fun observeAppConfig(): Flow<AppConfig> = callbackFlow {
        val cached = getCachedAppConfig()
        trySend(cached)

        if (auth.currentUser == null) {
            awaitClose {}
            return@callbackFlow
        }

        val reg = db.collection("app_config").document("general")
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w("NewsRepo", "Config doc listener note: ${error.message}")
                    return@addSnapshotListener
                }
                if (snapshot != null && snapshot.exists() && snapshot.data != null) {
                    val parsed = parseAppConfig(snapshot.data)
                    saveCachedAppConfig(parsed)
                    trySend(parsed)
                }
            }

        awaitClose { reg.remove() }
    }

    suspend fun updateAppConfig(config: AppConfig) {
        requireUserId()
        try {
            auth.currentUser?.getIdToken(false)?.await()
        } catch (_: Exception) {}

        val now = System.currentTimeMillis()
        val safeTerms = config.termsAndConditionsNote.trim()
            .ifBlank { AppConfig.DEFAULT_TERMS_AND_CONDITIONS }
            .take(10000)
        val safeAppName = config.appName.trim().ifBlank { "CityVoice" }.take(80)
        val safeApkUrl = com.example.util.DriveUrlConverter
            .convertToDirectDownload(config.updateApkUrl.trim())
            .take(1000)

        val configWithTimestamp = config.copy(
            appName = safeAppName,
            updateApkUrl = safeApkUrl,
            termsAndConditionsNote = safeTerms,
            updatedAtMillis = now
        )
        saveCachedAppConfig(configWithTimestamp)

        val payload = mapOf(
            "appName" to safeAppName,
            "tagline" to config.tagline.trim().take(200),
            "aboutText" to config.aboutText.trim().take(2000),
            "helpContactEmail" to config.helpContactEmail.trim().take(150),
            "helpContactPhone" to config.helpContactPhone.trim().take(50),
            "helplineAddress" to config.helplineAddress.trim().take(300),
            "appVersion" to config.appVersion.trim().take(40),
            "secretPin" to config.secretPin.trim().take(20),
            "customLogoUrl" to config.customLogoUrl.trim().take(950000),
            "defaultFontFamily" to config.defaultFontFamily.trim().take(80),
            "scrollingMarqueeText" to config.scrollingMarqueeText.trim().take(1000),
            "latestVersion" to config.latestVersion.trim().take(40),
            "latestVersionCode" to config.latestVersionCode.coerceAtLeast(0),
            "updateTitle" to config.updateTitle.trim().take(200),
            "updateNotes" to config.updateNotes.trim().take(2000),
            "updateApkUrl" to safeApkUrl,
            "activeReleaseId" to config.activeReleaseId.trim().take(128),
            "activeDriveFileId" to config.activeDriveFileId.trim().take(200),
            "activeApkFileName" to config.activeApkFileName.trim().take(200),
            "activeApkSizeBytes" to config.activeApkSizeBytes.coerceAtLeast(0L),
            "activeApkSha256" to config.activeApkSha256.trim().take(128),
            "previousReleaseId" to config.previousReleaseId.trim().take(128),
            "rollbackNotice" to config.rollbackNotice.trim().take(500),
            "isUpdateForce" to (if (config.isAppSuspended) false else config.isUpdateForce),
            "updateBroadcastActive" to (if (config.isAppSuspended) false else config.updateBroadcastActive),
            "isAppSuspended" to config.isAppSuspended,
            "suspensionMessage" to config.suspensionMessage.trim().take(1000),
            "termsAndConditionsNote" to safeTerms,
            "updatedAtMillis" to now,
            "updatedAt" to FieldValue.serverTimestamp()
        )

        // Overwrite full canonical document (never merge) so stale/legacy fields
        // in existing Firestore docs cannot trigger hasOnly() PERMISSION_DENIED.
        db.collection("app_config").document("general")
            .set(payload)
            .await()
        if (config.isAppSuspended) {
            logSecurityAuditEvent("APP_KILLSWITCH_ENABLED", "general", "App suspended by SuperAdmin")
        }
    }

    // --- Image Handling ---

    suspend fun uploadImage(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        val dataUri = com.example.util.ImageStorageHelper.uriToDataUri(context, uri)
        if (!dataUri.isNullOrBlank()) {
            return@withContext dataUri
        }
        val localUrl = com.example.util.ImageStorageHelper.saveImageLocally(context, uri)
        val fallbackDataUri = if (localUrl.isNotBlank()) {
            com.example.util.ImageStorageHelper.fileToDataUri(localUrl)
        } else {
            null
        }
        if (!fallbackDataUri.isNullOrBlank()) {
            return@withContext fallbackDataUri
        }
        throw IllegalStateException("Could not process selected image. Please choose another JPG/PNG photo.")
    }

    // --- Custom Brand Fonts (.ttf / .otf) ---

    fun getCachedCustomFonts(): List<com.example.model.CustomFontItem> {
        val sp = appContext?.getSharedPreferences("cityvoice_custom_fonts", Context.MODE_PRIVATE)
            ?: return emptyList()
        return com.example.model.CustomFontItem.listFromJsonString(sp.getString("fonts_json", null))
    }

    fun saveCachedCustomFonts(fonts: List<com.example.model.CustomFontItem>) {
        val sp = appContext?.getSharedPreferences("cityvoice_custom_fonts", Context.MODE_PRIVATE) ?: return
        sp.edit()
            .putString("fonts_json", com.example.model.CustomFontItem.listToJsonString(fonts))
            .apply()
    }

    private fun parseCustomFontDoc(doc: com.google.firebase.firestore.DocumentSnapshot): com.example.model.CustomFontItem? {
        return try {
            val data = doc.data ?: return null
            val name = (data["name"] as? String)?.trim().orEmpty()
            val payload = (data["fontDataBase64"] as? String)?.trim().orEmpty()
            if (name.isBlank() || payload.isBlank()) return null
            com.example.model.CustomFontItem(
                id = doc.id,
                name = name,
                fileName = (data["fileName"] as? String)?.trim().orEmpty().ifBlank { "$name.ttf" },
                format = (data["format"] as? String)?.trim()?.lowercase().orEmpty().ifBlank { "ttf" },
                fontDataBase64 = payload,
                fileSizeBytes = (data["fileSizeBytes"] as? Number)?.toLong() ?: 0L,
                createdBy = (data["createdBy"] as? String).orEmpty(),
                createdAtMillis = (data["createdAtMillis"] as? Number)?.toLong() ?: 0L,
                updatedAt = doc.getTimestamp("updatedAt")
            )
        } catch (e: Exception) {
            Log.w("NewsRepo", "Fallback parse for custom font ${doc.id}: ${e.message}")
            null
        }
    }

    fun observeCustomFonts(): Flow<List<com.example.model.CustomFontItem>> = callbackFlow {
        val cached = getCachedCustomFonts()
        if (cached.isNotEmpty()) {
            trySend(cached)
        }

        if (auth.currentUser == null) {
            awaitClose {}
            return@callbackFlow
        }

        val reg = db.collection("custom_fonts")
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w("NewsRepo", "Custom fonts listener note: ${error.message}")
                    return@addSnapshotListener
                }
                if (snapshot != null) {
                    val items = snapshot.documents
                        .mapNotNull { parseCustomFontDoc(it) }
                        .sortedByDescending { it.createdAtMillis }
                    saveCachedCustomFonts(items)
                    trySend(items)
                }
            }

        awaitClose { reg.remove() }
    }

    suspend fun getCustomFontsOnce(): List<com.example.model.CustomFontItem> {
        if (auth.currentUser == null) return getCachedCustomFonts()
        return try {
            val snap = db.collection("custom_fonts").get().await()
            val items = snap.documents
                .mapNotNull { parseCustomFontDoc(it) }
                .sortedByDescending { it.createdAtMillis }
            saveCachedCustomFonts(items)
            items
        } catch (e: Exception) {
            Log.w("NewsRepo", "One-shot custom fonts fetch note: ${e.message}")
            getCachedCustomFonts()
        }
    }

    suspend fun uploadCustomFont(
        context: Context,
        uri: Uri,
        displayName: String = ""
    ): com.example.model.CustomFontItem {
        val payload = withContext(Dispatchers.IO) {
            com.example.util.CustomFontManager.readUriFontData(context, uri, displayName)
        }
        return saveCustomFontPayload(payload)
    }

    suspend fun saveCustomFontPayload(
        encoded: com.example.util.EncodedCustomFontPayload
    ): com.example.model.CustomFontItem {
        requireUserId()
        try {
            auth.currentUser?.getIdToken(false)?.await()
        } catch (_: Exception) {}

        val now = System.currentTimeMillis()
        val creatorEmail = auth.currentUser?.email.orEmpty().trim().lowercase()
            .ifBlank { primaryAdminEmail }
            .take(150)

        val safeName = encoded.displayName.trim().ifBlank { "Custom Font" }.take(60)
        val safeFileName = encoded.fileName.trim().ifBlank { "custom_font.${encoded.format}" }.take(120)
        val safeFormat = if (encoded.format.equals("otf", ignoreCase = true)) "otf" else "ttf"
        val docId = encoded.id.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(120).ifBlank { "font_$now" }

        val payload = mapOf(
            "name" to safeName,
            "fileName" to safeFileName,
            "format" to safeFormat,
            "fontDataBase64" to encoded.fontDataBase64,
            "fileSizeBytes" to encoded.fileSizeBytes.coerceIn(1L, 1_500_000L),
            "createdBy" to creatorEmail,
            "createdAtMillis" to now,
            "updatedAt" to FieldValue.serverTimestamp()
        )

        db.collection("custom_fonts").document(docId)
            .set(payload)
            .await()

        val savedItem = com.example.model.CustomFontItem(
            id = docId,
            name = safeName,
            fileName = safeFileName,
            format = safeFormat,
            fontDataBase64 = encoded.fontDataBase64,
            fileSizeBytes = encoded.fileSizeBytes,
            createdBy = creatorEmail,
            createdAtMillis = now
        )
        val updatedCache = (listOf(savedItem) + getCachedCustomFonts().filterNot { it.id == docId })
        saveCachedCustomFonts(updatedCache)
        return savedItem
    }

    suspend fun deleteCustomFont(fontId: String) {
        requireUserId()
        require(fontId.isNotBlank()) { "Font ID must not be blank" }
        try {
            auth.currentUser?.getIdToken(false)?.await()
        } catch (_: Exception) {}

        db.collection("custom_fonts").document(fontId).delete().await()
        val remaining = getCachedCustomFonts().filterNot { it.id == fontId }
        saveCachedCustomFonts(remaining)
    }

    // --- Google Drive APK Releases (Staging, Rollout to All Accounts, & Instant Rollback) ---

    fun getCachedApkReleases(): List<com.example.model.ApkRelease> {
        val sp = appContext?.getSharedPreferences("cityvoice_apk_releases", Context.MODE_PRIVATE)
            ?: return emptyList()
        return com.example.model.ApkRelease.listFromJsonString(sp.getString("releases_json", null))
    }

    fun saveCachedApkReleases(releases: List<com.example.model.ApkRelease>) {
        val sp = appContext?.getSharedPreferences("cityvoice_apk_releases", Context.MODE_PRIVATE) ?: return
        sp.edit()
            .putString("releases_json", com.example.model.ApkRelease.listToJsonString(releases))
            .apply()
    }

    private fun parseApkReleaseDoc(doc: com.google.firebase.firestore.DocumentSnapshot): com.example.model.ApkRelease? {
        return try {
            val data = doc.data ?: return null
            val versionName = (data["versionName"] as? String)?.trim().orEmpty()
            val downloadUrl = (data["downloadUrl"] as? String)?.trim().orEmpty()
            if (versionName.isBlank() || downloadUrl.isBlank()) return null
            com.example.model.ApkRelease(
                id = doc.id,
                versionName = versionName,
                versionCode = (data["versionCode"] as? Number)?.toInt() ?: 0,
                packageName = (data["packageName"] as? String)?.trim().orEmpty(),
                fileName = (data["fileName"] as? String)?.trim().orEmpty().ifBlank { "CityVoice_v$versionName.apk" },
                fileSizeBytes = (data["fileSizeBytes"] as? Number)?.toLong() ?: 0L,
                sha256Checksum = (data["sha256Checksum"] as? String)?.trim().orEmpty(),
                driveFileId = (data["driveFileId"] as? String)?.trim().orEmpty(),
                downloadUrl = downloadUrl,
                releaseTitle = (data["releaseTitle"] as? String)?.trim().orEmpty(),
                releaseNotes = (data["releaseNotes"] as? String)?.trim().orEmpty(),
                status = com.example.model.ApkRelease.normalizeStatus(data["status"] as? String),
                mandatory = parseBooleanFlexible(data["mandatory"], default = false),
                uploadedBy = (data["uploadedBy"] as? String)?.trim().orEmpty(),
                uploadedAtMillis = (data["uploadedAtMillis"] as? Number)?.toLong() ?: 0L,
                rolledOutAtMillis = (data["rolledOutAtMillis"] as? Number)?.toLong() ?: 0L,
                rolledBackAtMillis = (data["rolledBackAtMillis"] as? Number)?.toLong() ?: 0L,
                rollbackReason = (data["rollbackReason"] as? String)?.trim().orEmpty(),
                updatedAt = doc.getTimestamp("updatedAt", com.google.firebase.firestore.DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            )
        } catch (e: Exception) {
            Log.w("NewsRepo", "Fallback parse for apk_release ${doc.id}: ${e.message}")
            null
        }
    }

    fun observeApkReleases(): Flow<List<com.example.model.ApkRelease>> = callbackFlow {
        val currentUser = auth.currentUser
        if (currentUser == null || !isUserAdmin(currentUser.email)) {
            trySend(emptyList())
            awaitClose {}
            return@callbackFlow
        }

        val cached = getCachedApkReleases()
        if (cached.isNotEmpty()) {
            trySend(cached)
        }

        val reg = db.collection("apk_releases")
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w("NewsRepo", "APK releases listener note: ${error.message}")
                    return@addSnapshotListener
                }
                if (snapshot != null) {
                    val list = snapshot.documents
                        .mapNotNull { parseApkReleaseDoc(it) }
                        .sortedByDescending { it.uploadedAtMillis }
                    saveCachedApkReleases(list)
                    trySend(list)
                }
            }

        awaitClose { reg.remove() }
    }

    private fun buildApkReleasePayload(release: com.example.model.ApkRelease): Map<String, Any> {
        val creatorEmail = release.uploadedBy.trim().ifBlank {
            auth.currentUser?.email.orEmpty().trim().lowercase().ifBlank { primaryAdminEmail }
        }.take(150)
        val safeUrl = com.example.util.DriveUrlConverter
            .convertToDirectDownload(release.downloadUrl.trim())
            .take(1000)

        return mapOf(
            "versionName" to release.versionName.trim().ifBlank { "1.0.0" }.take(40),
            "versionCode" to release.versionCode.coerceAtLeast(1),
            "packageName" to release.packageName.trim().take(150),
            "fileName" to release.fileName.trim().ifBlank { "CityVoice_Update.apk" }.take(200),
            "fileSizeBytes" to release.fileSizeBytes.coerceIn(0L, 1_073_741_824L),
            "sha256Checksum" to release.sha256Checksum.trim().take(128),
            "driveFileId" to release.driveFileId.trim().take(200),
            "downloadUrl" to safeUrl,
            "releaseTitle" to release.releaseTitle.trim().take(200),
            "releaseNotes" to release.releaseNotes.trim().take(2000),
            "status" to com.example.model.ApkRelease.normalizeStatus(release.status),
            "mandatory" to release.mandatory,
            "uploadedBy" to creatorEmail,
            "uploadedAtMillis" to release.uploadedAtMillis.coerceAtLeast(0L),
            "rolledOutAtMillis" to release.rolledOutAtMillis.coerceAtLeast(0L),
            "rolledBackAtMillis" to release.rolledBackAtMillis.coerceAtLeast(0L),
            "rollbackReason" to release.rollbackReason.trim().take(500),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    suspend fun saveApkRelease(release: com.example.model.ApkRelease): com.example.model.ApkRelease {
        requireUserId()
        try {
            auth.currentUser?.getIdToken(false)?.await()
        } catch (_: Exception) {}

        val now = System.currentTimeMillis()
        val cleanId = release.id.trim()
            .replace(Regex("[^a-zA-Z0-9_-]"), "_")
            .take(120)
            .ifBlank { "rel_v${release.versionName.replace(Regex("[^a-zA-Z0-9]"), "_")}_b${release.versionCode}_$now" }

        val normalized = release.copy(
            id = cleanId,
            downloadUrl = com.example.util.DriveUrlConverter.convertToDirectDownload(release.downloadUrl.trim()).take(1000),
            uploadedBy = release.uploadedBy.trim().ifBlank {
                auth.currentUser?.email.orEmpty().trim().lowercase().ifBlank { primaryAdminEmail }
            },
            uploadedAtMillis = if (release.uploadedAtMillis > 0L) release.uploadedAtMillis else now,
            status = com.example.model.ApkRelease.normalizeStatus(release.status)
        )

        db.collection("apk_releases").document(cleanId)
            .set(buildApkReleasePayload(normalized))
            .await()

        val updatedCache = (listOf(normalized) + getCachedApkReleases().filterNot { it.id == cleanId })
            .sortedByDescending { it.uploadedAtMillis }
        saveCachedApkReleases(updatedCache)
        logSecurityAuditEvent(
            action = "APK_RELEASE_SAVED",
            targetId = cleanId,
            details = "v${normalized.versionName} b${normalized.versionCode} status=${normalized.status}"
        )
        return normalized
    }

    suspend fun rolloutApkRelease(
        target: com.example.model.ApkRelease,
        currentConfig: AppConfig,
        existingReleases: List<com.example.model.ApkRelease>,
        releaseTitle: String = target.releaseTitle,
        releaseNotes: String = target.releaseNotes,
        mandatory: Boolean = target.mandatory
    ): Pair<com.example.model.ApkRelease, AppConfig> {
        requireUserId()
        val now = System.currentTimeMillis()
        val previouslyActive = existingReleases.firstOrNull { it.isActive && it.id != target.id }

        // Archive any previously active release so it remains available for instant 1-tap rollback
        existingReleases.filter { it.isActive && it.id != target.id }.forEach { oldActive ->
            saveApkRelease(oldActive.copy(status = com.example.model.ApkRelease.STATUS_ARCHIVED))
        }

        val resolvedTitle = releaseTitle.trim().ifBlank { "🚀 CityVoice v${target.versionName} Update Available" }
        val resolvedNotes = releaseNotes.trim().ifBlank { "• Latest CityVoice release v${target.versionName} (Build ${target.versionCode})" }
        val directUrl = com.example.util.DriveUrlConverter.convertToDirectDownload(target.downloadUrl.trim())

        val liveRelease = saveApkRelease(
            target.copy(
                downloadUrl = directUrl,
                releaseTitle = resolvedTitle,
                releaseNotes = resolvedNotes,
                mandatory = mandatory,
                status = com.example.model.ApkRelease.STATUS_ACTIVE,
                rolledOutAtMillis = now,
                rollbackReason = ""
            )
        )

        val previousId = previouslyActive?.id
            ?: currentConfig.activeReleaseId.takeIf { it.isNotBlank() && it != liveRelease.id }.orEmpty()

        val nextConfig = currentConfig.copy(
            latestVersion = liveRelease.versionName,
            latestVersionCode = liveRelease.versionCode,
            updateTitle = resolvedTitle,
            updateNotes = resolvedNotes,
            updateApkUrl = directUrl,
            activeReleaseId = liveRelease.id,
            activeDriveFileId = liveRelease.driveFileId,
            activeApkFileName = liveRelease.fileName,
            activeApkSizeBytes = liveRelease.fileSizeBytes,
            activeApkSha256 = liveRelease.sha256Checksum,
            previousReleaseId = previousId,
            rollbackNotice = "",
            isUpdateForce = if (currentConfig.isAppSuspended) false else mandatory,
            updateBroadcastActive = !currentConfig.isAppSuspended
        )

        updateAppConfig(nextConfig)
        logSecurityAuditEvent(
            action = "APK_ROLLOUT",
            targetId = liveRelease.id,
            details = "Rolled out v${liveRelease.versionName} (Build ${liveRelease.versionCode}) mandatory=$mandatory"
        )
        return liveRelease to nextConfig
    }

    suspend fun rollbackApkRelease(
        currentConfig: AppConfig,
        existingReleases: List<com.example.model.ApkRelease>,
        fallbackRelease: com.example.model.ApkRelease?,
        reason: String
    ): AppConfig {
        requireUserId()
        val now = System.currentTimeMillis()
        val cleanReason = reason.trim().ifBlank { "Rolled back by Administrator" }.take(500)

        // Mark currently active release(s) as ROLLED_BACK
        existingReleases
            .filter { (it.isActive || it.id == currentConfig.activeReleaseId) && it.id != fallbackRelease?.id }
            .forEach { broken ->
                saveApkRelease(
                    broken.copy(
                        status = com.example.model.ApkRelease.STATUS_ROLLED_BACK,
                        rolledBackAtMillis = now,
                        rollbackReason = cleanReason
                    )
                )
            }

        val updatedConfig = if (fallbackRelease != null) {
            val restoredUrl = com.example.util.DriveUrlConverter.convertToDirectDownload(fallbackRelease.downloadUrl.trim())
            val restoredTitle = fallbackRelease.releaseTitle.ifBlank {
                "🚀 CityVoice v${fallbackRelease.versionName} Stable Release"
            }
            val restoredNotes = fallbackRelease.releaseNotes.ifBlank {
                "• Restored stable release v${fallbackRelease.versionName} (Build ${fallbackRelease.versionCode})"
            }
            val restored = saveApkRelease(
                fallbackRelease.copy(
                    downloadUrl = restoredUrl,
                    status = com.example.model.ApkRelease.STATUS_ACTIVE,
                    rolledOutAtMillis = now,
                    rollbackReason = ""
                )
            )
            currentConfig.copy(
                latestVersion = restored.versionName,
                latestVersionCode = restored.versionCode,
                updateTitle = restoredTitle,
                updateNotes = restoredNotes,
                updateApkUrl = restoredUrl,
                activeReleaseId = restored.id,
                activeDriveFileId = restored.driveFileId,
                activeApkFileName = restored.fileName,
                activeApkSizeBytes = restored.fileSizeBytes,
                activeApkSha256 = restored.sha256Checksum,
                previousReleaseId = "",
                rollbackNotice = cleanReason,
                isUpdateForce = if (currentConfig.isAppSuspended) false else restored.mandatory,
                updateBroadcastActive = !currentConfig.isAppSuspended
            )
        } else {
            // Emergency halt: stop broadcasting immediately so no other users download the faulty release
            currentConfig.copy(
                updateBroadcastActive = false,
                isUpdateForce = false,
                activeReleaseId = "",
                previousReleaseId = "",
                rollbackNotice = cleanReason
            )
        }

        updateAppConfig(updatedConfig)
        logSecurityAuditEvent(
            action = "APK_ROLLBACK",
            targetId = fallbackRelease?.id ?: "HALTED",
            details = cleanReason.take(250)
        )
        return updatedConfig
    }

    suspend fun deleteApkRelease(release: com.example.model.ApkRelease) {
        requireUserId()
        require(release.id.isNotBlank()) { "Release ID must not be blank" }
        try {
            auth.currentUser?.getIdToken(false)?.await()
        } catch (_: Exception) {}

        db.collection("apk_releases").document(release.id).delete().await()
        val remaining = getCachedApkReleases().filterNot { it.id == release.id }
        saveCachedApkReleases(remaining)
        logSecurityAuditEvent("APK_RELEASE_DELETED", release.id, "v${release.versionName} b${release.versionCode}")
    }

    // --- Seed Initial Data (Multilingual: Kannada, English, Telugu, Hindi, YouTube Video) ---

    suspend fun seedInitialDataIfNeeded() {
        val currentUser = auth.currentUser ?: return
        if (!isUserAdmin(currentUser.email)) return
        try {
            // Reset legacy synthetic counts on system-seeded articles once so only real user engagement shows
            try {
                val sysDocs = db.collection("news_articles").whereEqualTo("authorId", "system").get().await()
                for (doc in sysDocs.documents) {
                    val initialized = doc.getBoolean("isRealEngagementInitialized") ?: false
                    if (!initialized) {
                        doc.reference.update(
                            mapOf(
                                "viewsCount" to 0L,
                                "likesCount" to 0L,
                                "totalWatchTimeSeconds" to 0L,
                                "watchSessionsCount" to 0L,
                                "likedBy" to emptyList<String>(),
                                "isRealEngagementInitialized" to true,
                                "updatedAt" to FieldValue.serverTimestamp()
                            )
                        ).await()
                    }
                }
                val oldLikeComments = db.collection("comments")
                    .whereEqualTo("commentText", "❤️ Liked this report")
                    .get()
                    .await()
                for (cDoc in oldLikeComments.documents) {
                    try { cDoc.reference.delete().await() } catch (_: Exception) {}
                }
            } catch (_: Exception) {}

            val snapshot = articlesCollection.limit(1).get().await()
            if (snapshot.isEmpty) {
                val sampleArticles = listOf(
                    "seed_1" to mapOf(
                        "title" to "City Council Approves New Downtown Green Corridor & Smart Transit",
                        "content" to "In a landmark 8-2 vote last night, the City Council approved the master plan for the Downtown Green Corridor. The project will transform four blocks of Central Avenue into a lush pedestrian plaza featuring native flora, smart LED lighting, solar benches, and dedicated bicycle lanes. Construction is slated to begin next spring with completion expected by late 2027.",
                        "summary" to "Central Avenue to be transformed into a sustainable pedestrian plaza and smart transit hub.",
                        "category" to "Local",
                        "language" to "English",
                        "newsType" to "BREAKING",
                        "authorName" to "Elena Rostova",
                        "authorId" to "system",
                        "imageUrl" to "https://images.unsplash.com/photo-1486406146926-c627a92ad1ab?q=80&w=1000&auto=format&fit=crop",
                        "youtubeUrl" to "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                        "youtubeThumbnailUrl" to "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
                        "location" to "Central District",
                        "isBreaking" to true,
                        "viewsCount" to 0L,
                        "likesCount" to 0L,
                        "totalWatchTimeSeconds" to 0L,
                        "watchSessionsCount" to 0L,
                        "likedBy" to emptyList<String>(),
                        "isRealEngagementInitialized" to true,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    ),
                    "seed_2" to mapOf(
                        "title" to "ನಗರದ ನೂತನ ಮೆಟ್ರೋ ಮಾರ್ಗ ವಿಸ್ತರಣೆಗೆ ಚಾಲನೆ: ಸಾರಿಗೆ ದಟ್ಟಣೆಗೆ ಮುಕ್ತಿ",
                        "content" to "ನಗರದ ಪ್ರಮುಖ ಉಪನಗರಗಳನ್ನು ಸಂಪರ್ಕಿಸುವ 18 ಕಿಲೋಮೀಟರ್ ಉದ್ದದ ನೂತನ ಮೆಟ್ರೋ ಎರಡನೇ ಹಂತದ ಕಾಮಗಾರಿಗೆ ಇಂದು ಮುಖ್ಯಮಂತ್ರಿಗಳು ಚಾಲನೆ ನೀಡಿದರು. ಈ ಯೋಜನೆಯಿಂದಾಗಿ ದೈನಂದಿನ 2 ಲಕ್ಷಕ್ಕೂ ಹೆಚ್ಚು ಪ್ರಯಾಣಿಕರಿಗೆ ಅನುಕೂಲವಾಗಲಿದ್ದು, ನಗರದ ಮುಖ್ಯ ರಸ್ತೆಗಳ ಸಂಚಾರ ದಟ್ಟಣೆ ಶೇ 35 ರಷ್ಟು ಕಡಿಮೆಯಾಗುವ ನಿರೀಕ್ಷೆಯಿದೆ.",
                        "summary" to "ನಗರದ ಮೆಟ್ರೋ ಎರಡನೇ ಹಂತದ ಹೊಸ ಮಾರ್ಗ ನಿರ್ಮಾಣಕ್ಕೆ ಇಂದು ಶಂಕುಸ್ಥಾಪನೆ ನೆರವೇರಿತು.",
                        "category" to "Local",
                        "language" to "Kannada",
                        "newsType" to "FEED",
                        "authorName" to "ಆನಂದ್ ಕುಮಾರ್",
                        "authorId" to "system",
                        "imageUrl" to "https://images.unsplash.com/photo-1544620347-c4fd4a3d5957?q=80&w=1000&auto=format&fit=crop",
                        "youtubeUrl" to "",
                        "youtubeThumbnailUrl" to "",
                        "location" to "ಬೆಂಗಳೂರು ಕೇಂದ್ರ",
                        "isBreaking" to false,
                        "viewsCount" to 0L,
                        "likesCount" to 0L,
                        "totalWatchTimeSeconds" to 0L,
                        "watchSessionsCount" to 0L,
                        "likedBy" to emptyList<String>(),
                        "isRealEngagementInitialized" to true,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    ),
                    "seed_3" to mapOf(
                        "title" to "నగరంలో ఆధునిక ఐటీ పార్క్ ప్రారంభం: 10,000 కొత్త ఉద్యోగావకాశాలు",
                        "content" to "రాష్ట్ర ఐటీ శాఖ ఆధ్వర్యంలో నగర శివారులో నిర్మించిన హైటెక్ ఇన్నోవేషన్ సెంటర్ ను ఈరోజు ఘనంగా ప్రారంభించారు. ప్రముఖ గ్లోబల్ టెక్ సంస్థలు ఇందులో తమ కార్యాలయాలను ఏర్పాటు చేస్తున్నట్లు ప్రకటించాయి. రానున్న రెండేళ్లలో దాదాపు పదివేల మంది స్థానిక యువతకు ఉపాధి లభించనుంది.",
                        "summary" to "నగరంలో అత్యాధునిక ఇన్నోవేషన్ పార్క్ ప్రారంభం, వేలాది యువతకు కొత్త కొలువులు.",
                        "category" to "Tech",
                        "language" to "Telugu",
                        "newsType" to "FEED",
                        "authorName" to "రమేష్ వర్మ",
                        "authorId" to "system",
                        "imageUrl" to "https://images.unsplash.com/photo-1519389950473-47ba0277781c?q=80&w=1000&auto=format&fit=crop",
                        "youtubeUrl" to "",
                        "youtubeThumbnailUrl" to "",
                        "location" to "హైటెక్ డిస్ట్రిక్ట్",
                        "isBreaking" to false,
                        "viewsCount" to 0L,
                        "likesCount" to 0L,
                        "totalWatchTimeSeconds" to 0L,
                        "watchSessionsCount" to 0L,
                        "likedBy" to emptyList<String>(),
                        "isRealEngagementInitialized" to true,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    ),
                    "seed_4" to mapOf(
                        "title" to "स्मार्ट सिटी मिशन के तहत शहर के 20 चौराहों पर लगे नए सौर ऊर्जा सिग्नल",
                        "content" to "शहर के यातायात को पर्यावरण अनुकूल और सुचारू बनाने के लिए नगर निगम ने 20 प्रमुख चौराहों पर आधुनिक सोलर पावर्ड ट्रैफिक सिग्नल्स स्थापित किए हैं। यह प्रणाली पावर कट के दौरान भी 24 घंटे निरंतर कार्य करेगी और आपातकालीन वाहनों को तुरंत ग्रीन कॉरिडोर प्रदान करेगी।",
                        "summary" to "शहर के प्रमुख चौराहों पर सौर ऊर्जा से संचालित हाईटेक ट्रैफिक लाइटें शुरू।",
                        "category" to "Local",
                        "language" to "Hindi",
                        "newsType" to "FEED",
                        "authorName" to "विकास शर्मा",
                        "authorId" to "system",
                        "imageUrl" to "https://images.unsplash.com/photo-1517732306149-e8f829eb588a?q=80&w=1000&auto=format&fit=crop",
                        "youtubeUrl" to "",
                        "youtubeThumbnailUrl" to "",
                        "location" to "सेंट्रल स्क्वेयर",
                        "isBreaking" to false,
                        "viewsCount" to 0L,
                        "likesCount" to 0L,
                        "totalWatchTimeSeconds" to 0L,
                        "watchSessionsCount" to 0L,
                        "likedBy" to emptyList<String>(),
                        "isRealEngagementInitialized" to true,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    ),
                    "seed_5" to mapOf(
                        "title" to "Watch Special Report: Inside the 25th Annual Spring Arts & River Festival",
                        "content" to "Watch our comprehensive video documentary on this year's landmark arts and music extravaganza along the waterfront. Over 60 acclaimed jazz ensembles, folk performers, and interactive digital exhibits attracted thousands of local families this weekend.",
                        "summary" to "Full video coverage of the riverside spring festival with exclusive artist interviews.",
                        "category" to "Culture",
                        "language" to "English",
                        "newsType" to "SCROLLING_TICKER",
                        "authorName" to "Sophia Chen",
                        "authorId" to "system",
                        "imageUrl" to "https://images.unsplash.com/photo-1514525253161-7a46d19cd819?q=80&w=1000&auto=format&fit=crop",
                        "youtubeUrl" to "https://www.youtube.com/watch?v=kJQP7kiw5Fk",
                        "youtubeThumbnailUrl" to "https://i.ytimg.com/vi/kJQP7kiw5Fk/hqdefault.jpg",
                        "location" to "Riverside Arena",
                        "isBreaking" to false,
                        "viewsCount" to 0L,
                        "likesCount" to 0L,
                        "totalWatchTimeSeconds" to 0L,
                        "watchSessionsCount" to 0L,
                        "likedBy" to emptyList<String>(),
                        "isRealEngagementInitialized" to true,
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
                for ((docId, item) in sampleArticles) {
                    articlesCollection.document(docId).set(item, SetOptions.merge()).await()
                }
            }

            // Only seed AppConfig if it doesn't exist, to avoid overwriting admin manual updates
            val configDoc = configCollection.document("general").get().await()
            if (!configDoc.exists()) {
                val cached = getCachedAppConfig()
                val updatePayload = mapOf(
                    "appName" to "CityVoice",
                    "tagline" to "Live Local News & Public Voice",
                    "appVersion" to "v3.2.16",
                    "latestVersion" to "3.2.16",
                    "updateTitle" to "🚀 CityVoice Latest Version Update",
                    "updateNotes" to "• Fixed Admin Broadcast & App Config sync permissions with canonical document overwrite\n• Deleted news stories clear from both in-app and system tray notifications\n• Seamless Google Sign-In & full historical feeds for new users",
                    "updateApkUrl" to "",
                    "isUpdateForce" to false,
                    "updateBroadcastActive" to false,
                    "isAppSuspended" to cached.isAppSuspended,
                    "termsAndConditionsNote" to AppConfig.DEFAULT_TERMS_AND_CONDITIONS,
                    "updatedAtMillis" to System.currentTimeMillis(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                configCollection.document("general").set(updatePayload).await()
            } else {
                val existingAppName = configDoc.getString("appName").orEmpty()
                if (existingAppName.contains("moodala", ignoreCase = true)) {
                    val canonical = parseAppConfig(configDoc.data).copy(appName = "CityVoice")
                    updateAppConfig(canonical)
                }
            }
        } catch (e: Exception) {
            Log.i("NewsRepo", "Skipped initial seeding: ${e.message}")
        }
    }
}
