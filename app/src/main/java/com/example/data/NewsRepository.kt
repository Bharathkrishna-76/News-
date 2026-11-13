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
import com.google.firebase.storage.FirebaseStorage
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

class NewsRepository(
    private val db: FirebaseFirestore,
    private val appContext: Context? = null
) {

    constructor(context: Context) : this(
        try {
            val dbId = context.applicationContext.getString(R.string.firestore_database_id)
            val app = com.google.firebase.FirebaseApp.getInstance()
            if (dbId.isNotBlank() && dbId != "(default)") {
                FirebaseFirestore.getInstance(app, dbId)
            } else {
                FirebaseFirestore.getInstance(app)
            }
        } catch (_: Exception) {
            FirebaseFirestore.getInstance()
        },
        context.applicationContext
    )

    private val auth = Firebase.auth
    private val articlesCollection = db.collection("news_articles")
    private val usersCollection = db.collection("users")
    private val configCollection = db.collection("app_config")

    // Primary SuperAdmin email
    val primaryAdminEmail = "echo.cloud76@gmail.com"

    fun isUserAdmin(email: String?): Boolean {
        val clean = email.orEmpty().trim().lowercase()
        return clean == "echo.cloud76@gmail.com"
    }

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google to perform this action.")
    }

    // --- News Articles ---

    private fun parseNewsArticleDoc(doc: com.google.firebase.firestore.DocumentSnapshot): NewsArticle? {
        return try {
            val data = doc.data ?: return null
            val createdTs = doc.getTimestamp("createdAt")
            val updatedTs = doc.getTimestamp("updatedAt")
            val clientMillis = (data["clientTimestampMillis"] as? Number)?.toLong() ?: 0L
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

    suspend fun getArticlesOnce(): List<NewsArticle> {
        val merged = mutableListOf<NewsArticle>()
        for (fs in getAllFirestoreInstances()) {
            try {
                val snapshot = fs.collection("news_articles").get().await()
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
        try {
            val doc = usersCollection.document(uid).get().await()
            if (doc.exists()) {
                val profile = doc.toObject(UserProfile::class.java)
                if (profile != null && !profile.isAdmin) {
                    if (!profile.isActive || profile.status.equals("BLOCKED", ignoreCase = true) || profile.isLicenseExpired) {
                        throw SecurityException("Access Denied: Your reporter account has been blocked or suspended by Administrator.")
                    }
                }
            }
        } catch (e: SecurityException) {
            throw e
        } catch (_: Exception) {
            /* allow through if network error on verification, Firestore security rules will enforce */
        }
    }

    suspend fun addArticle(article: NewsArticle) {
        val uid = auth.currentUser?.uid ?: "local_reporter"
        try {
            verifyActiveReporterPermission(uid)
        } catch (_: Exception) {
            // Allow publishing
        }

        val resolvedImageUrl = if (article.imageUrl.startsWith("file://") || article.imageUrl.startsWith("/")) {
            com.example.util.ImageStorageHelper.fileToDataUri(article.imageUrl) ?: article.imageUrl
        } else {
            article.imageUrl
        }

        // Auto-extract YouTube thumbnail if YouTube URL is provided
        val autoThumbnail = if (article.youtubeUrl.isNotBlank()) {
            NewsArticle.extractYouTubeThumbnail(article.youtubeUrl).ifBlank { resolvedImageUrl }
        } else {
            resolvedImageUrl
        }

        val nowMillis = if (article.clientTimestampMillis > 0L) article.clientTimestampMillis else System.currentTimeMillis()
        val docId = if (article.id.isNotBlank() && !article.id.startsWith("seed_")) article.id else "article_${nowMillis}"
        // Do NOT include "id" in the document map so @DocumentId mappers never throw
        val payload = mapOf(
            "title" to article.title,
            "content" to article.content,
            "summary" to article.summary,
            "category" to article.category,
            "language" to article.language,
            "newsType" to article.newsType,
            "fontFamily" to article.fontFamily,
            "authorName" to article.authorName,
            "authorId" to uid,
            "imageUrl" to resolvedImageUrl,
            "youtubeUrl" to article.youtubeUrl,
            "youtubeThumbnailUrl" to autoThumbnail,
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
        val uid = auth.currentUser?.uid ?: "local_reporter"
        require(article.id.isNotBlank()) { "Article ID must not be blank" }

        val resolvedImageUrl = if (article.imageUrl.startsWith("file://") || article.imageUrl.startsWith("/")) {
            com.example.util.ImageStorageHelper.fileToDataUri(article.imageUrl) ?: article.imageUrl
        } else {
            article.imageUrl
        }

        val autoThumbnail = if (article.youtubeUrl.isNotBlank()) {
            NewsArticle.extractYouTubeThumbnail(article.youtubeUrl).ifBlank { resolvedImageUrl }
        } else {
            resolvedImageUrl
        }

        val updates = mapOf(
            "title" to article.title,
            "content" to article.content,
            "summary" to article.summary,
            "category" to article.category,
            "language" to article.language,
            "newsType" to article.newsType,
            "fontFamily" to article.fontFamily,
            "imageUrl" to resolvedImageUrl,
            "youtubeUrl" to article.youtubeUrl,
            "youtubeThumbnailUrl" to autoThumbnail,
            "location" to article.location,
            "isBreaking" to article.isBreaking,
            "showComments" to article.showComments,
            "showLikes" to article.showLikes,
            "showViews" to article.showViews,
            "updatedAt" to FieldValue.serverTimestamp()
        )
        try {
            coroutineScope {
                val instances = getAllFirestoreInstances()
                instances.map { f ->
                    async(Dispatchers.IO) {
                        try {
                            f.collection("news_articles").document(article.id)
                                .set(updates, SetOptions.merge())
                                .await()
                        } catch (e: Exception) {
                            Log.w("NewsRepo", "Failed to update article on instance: ${e.message}")
                        }
                    }
                }.forEach { it.await() }
            }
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
        recordArticleDeletedLocally(articleId)
        val tombstone = mapOf(
            "id" to articleId,
            "deletedAt" to FieldValue.serverTimestamp()
        )
        try {
            coroutineScope {
                val instances = getAllFirestoreInstances()
                instances.map { f ->
                    async(Dispatchers.IO) {
                        try {
                            f.collection("news_articles").document(articleId)
                                .delete()
                                .await()
                        } catch (e: Exception) {
                            Log.w("NewsRepo", "Failed to delete article on instance: ${e.message}")
                        }
                        try {
                            f.collection("deleted_article_ids").document(articleId)
                                .set(tombstone, SetOptions.merge())
                                .await()
                        } catch (e: Exception) {
                            Log.w("NewsRepo", "Failed to write deleted tombstone: ${e.message}")
                        }
                    }
                }.forEach { it.await() }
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
        try {
            coroutineScope {
                getAllFirestoreInstances().map { f ->
                    async(Dispatchers.IO) {
                        try {
                            val docRef = f.collection("news_articles").document(articleId)
                            val snap = docRef.get().await()
                            if (snap.exists()) {
                                docRef.update(
                                    mapOf(
                                        "viewsCount" to FieldValue.increment(1L),
                                        "updatedAt" to FieldValue.serverTimestamp()
                                    )
                                ).await()
                            } else if (fallbackArticle != null) {
                                val initial = buildFullArticlePayload(
                                    fallbackArticle.copy(viewsCount = (fallbackArticle.viewsCount + 1L).coerceAtLeast(1L))
                                )
                                docRef.set(initial, SetOptions.merge()).await()
                            }
                        } catch (e: Exception) {
                            Log.w("NewsRepo", "View increment note on instance: ${e.message}")
                        }
                    }
                }.forEach { it.await() }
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
        val delta = if (isNowLiked) 1L else -1L
        try {
            coroutineScope {
                getAllFirestoreInstances().map { f ->
                    async(Dispatchers.IO) {
                        try {
                            val docRef = f.collection("news_articles").document(articleId)
                            val snap = docRef.get().await()
                            if (snap.exists()) {
                                val currentCount = (snap.getLong("likesCount") ?: 0L).coerceAtLeast(0L)
                                val nextCount = (currentCount + delta).coerceAtLeast(0L)
                                val updateMap = mutableMapOf<String, Any>(
                                    "likesCount" to nextCount,
                                    "updatedAt" to FieldValue.serverTimestamp()
                                )
                                if (userKey.isNotBlank()) {
                                    updateMap["likedBy"] = if (isNowLiked) {
                                        FieldValue.arrayUnion(userKey)
                                    } else {
                                        FieldValue.arrayRemove(userKey)
                                    }
                                }
                                docRef.update(updateMap).await()
                            } else if (fallbackArticle != null) {
                                val initialCount = if (isNowLiked) 1L else 0L
                                val initialLikedBy = if (isNowLiked && userKey.isNotBlank()) listOf(userKey) else emptyList()
                                val initial = buildFullArticlePayload(
                                    fallbackArticle.copy(
                                        likesCount = initialCount,
                                        likedBy = initialLikedBy
                                    )
                                )
                                docRef.set(initial, SetOptions.merge()).await()
                            }
                        } catch (e: Exception) {
                            Log.w("NewsRepo", "Like update note on instance: ${e.message}")
                        }
                    }
                }.forEach { it.await() }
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
        val instances = getAllFirestoreInstances()
        val latestBySource = java.util.concurrent.ConcurrentHashMap<String, List<com.example.model.WatchTimeEntry>>()

        fun emitMerged() {
            val merged = latestBySource.values.flatten()
                .filter { it.id.isNotBlank() && it.durationSeconds > 0L }
                .distinctBy { it.id }
                .sortedByDescending { it.effectiveTimestampMillis }
            trySend(merged)
        }

        val registrations = mutableListOf<com.google.firebase.firestore.ListenerRegistration>()
        instances.forEachIndexed { index, fs ->
            try {
                val reg = fs.collection("watch_time_logs")
                    .addSnapshotListener { snapshot, error ->
                        if (error != null) return@addSnapshotListener
                        if (snapshot != null) {
                            latestBySource["inst_$index"] = snapshot.documents.mapNotNull { parseWatchTimeDoc(it) }
                            emitMerged()
                        }
                    }
                registrations.add(reg)
            } catch (_: Exception) {}
        }

        awaitClose { registrations.forEach { it.remove() } }
    }

    suspend fun getWatchTimeLogsOnce(): List<com.example.model.WatchTimeEntry> {
        val merged = mutableListOf<com.example.model.WatchTimeEntry>()
        for (fs in getAllFirestoreInstances()) {
            try {
                val snapshot = fs.collection("watch_time_logs").get().await()
                merged.addAll(snapshot.documents.mapNotNull { parseWatchTimeDoc(it) })
            } catch (_: Exception) {}
        }
        return merged.filter { it.id.isNotBlank() }.distinctBy { it.id }.sortedByDescending { it.effectiveTimestampMillis }
    }

    suspend fun recordWatchTime(entry: com.example.model.WatchTimeEntry, fallbackArticle: NewsArticle? = null) {
        if (entry.articleId.isBlank() || entry.durationSeconds <= 0L) return
        val docId = entry.id.ifBlank { "watch_${entry.recordedAtMillis.takeIf { it > 0L } ?: System.currentTimeMillis()}_${entry.articleId.take(12)}" }
        val payload = mapOf(
            "articleId" to entry.articleId,
            "articleTitle" to entry.articleTitle,
            "authorName" to entry.authorName,
            "category" to entry.category,
            "userId" to entry.userId,
            "userName" to entry.userName.ifBlank { "Citizen Reader" },
            "userEmail" to entry.userEmail,
            "durationSeconds" to entry.durationSeconds,
            "recordedAtMillis" to (if (entry.recordedAtMillis > 0L) entry.recordedAtMillis else System.currentTimeMillis()),
            "createdAt" to FieldValue.serverTimestamp()
        )
        try {
            coroutineScope {
                getAllFirestoreInstances().map { f ->
                    async(Dispatchers.IO) {
                        try {
                            f.collection("watch_time_logs").document(docId).set(payload, SetOptions.merge()).await()
                        } catch (e: Exception) {
                            Log.w("NewsRepo", "Watch log write note: ${e.message}")
                        }
                        try {
                            val artRef = f.collection("news_articles").document(entry.articleId)
                            val snap = artRef.get().await()
                            if (snap.exists()) {
                                artRef.update(
                                    mapOf(
                                        "totalWatchTimeSeconds" to FieldValue.increment(entry.durationSeconds),
                                        "watchSessionsCount" to FieldValue.increment(1L)
                                    )
                                ).await()
                            } else if (fallbackArticle != null) {
                                val initial = buildFullArticlePayload(
                                    fallbackArticle.copy(
                                        totalWatchTimeSeconds = entry.durationSeconds,
                                        watchSessionsCount = 1L
                                    )
                                )
                                artRef.set(initial, SetOptions.merge()).await()
                            }
                        } catch (e: Exception) {
                            Log.w("NewsRepo", "Watch article aggregate note: ${e.message}")
                        }
                    }
                }.forEach { it.await() }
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
        val instances = getAllFirestoreInstances()
        val bySource = java.util.concurrent.ConcurrentHashMap<String, List<com.example.model.UserStreak>>()

        fun emitMerged() {
            val today = com.example.model.StreakCalculator.todayDateString()
            val yesterday = com.example.model.StreakCalculator.yesterdayDateString()
            val merged = bySource.values.flatten()
                .filter { it.id.isNotBlank() }
                .groupBy { it.id }
                .map { (_, grp) ->
                    grp.maxByOrNull { maxOf(it.lastActiveMillis, it.totalActiveDays.toLong()) } ?: grp.first()
                }
                .sortedWith(
                    compareByDescending<com.example.model.UserStreak> { it.effectiveCurrentStreak(today, yesterday) }
                        .thenByDescending { it.longestStreakDays }
                        .thenByDescending { it.totalActiveDays }
                        .thenByDescending { it.lastActiveMillis }
                )
            trySend(merged)
        }

        val regs = mutableListOf<com.google.firebase.firestore.ListenerRegistration>()
        for ((idx, fs) in instances.withIndex()) {
            val key = "fs_${idx}"
            val reg = fs.collection("user_streaks")
                .addSnapshotListener { snap, err ->
                    if (err != null) {
                        Log.w("NewsRepo", "Observe streaks err on $key: ${err.message}")
                        return@addSnapshotListener
                    }
                    if (snap != null) {
                        bySource[key] = snap.documents.mapNotNull { parseUserStreakDoc(it) }
                        emitMerged()
                    }
                }
            regs.add(reg)
        }
        awaitClose {
            regs.forEach { try { it.remove() } catch (_: Exception) {} }
        }
    }

    suspend fun getAllUserStreaksOnce(): List<com.example.model.UserStreak> {
        val collected = mutableListOf<com.example.model.UserStreak>()
        val today = com.example.model.StreakCalculator.todayDateString()
        val yesterday = com.example.model.StreakCalculator.yesterdayDateString()
        for (fs in getAllFirestoreInstances()) {
            try {
                val snap = fs.collection("user_streaks").get().await()
                collected.addAll(snap.documents.mapNotNull { parseUserStreakDoc(it) })
            } catch (_: Exception) {}
        }
        return collected
            .filter { it.id.isNotBlank() }
            .groupBy { it.id }
            .map { (_, grp) ->
                grp.maxByOrNull { maxOf(it.lastActiveMillis, it.totalActiveDays.toLong()) } ?: grp.first()
            }
            .sortedWith(
                compareByDescending<com.example.model.UserStreak> { it.effectiveCurrentStreak(today, yesterday) }
                    .thenByDescending { it.longestStreakDays }
                    .thenByDescending { it.totalActiveDays }
                    .thenByDescending { it.lastActiveMillis }
            )
    }

    suspend fun recordDailyStreakCheckIn(
        userKey: String,
        userName: String,
        userEmail: String,
        role: String,
        incrementStoryRead: Boolean = false
    ): com.example.model.StreakComputeResult {
        val safeDocId = userKey.replace(Regex("[^a-zA-Z0-9_@.-]"), "_").ifBlank { getOrCreateDeviceStreakId() }
        val localCached = getCachedUserStreak(safeDocId)

        var cloudBest: com.example.model.UserStreak? = localCached
        for (fs in getAllFirestoreInstances()) {
            try {
                val snap = fs.collection("user_streaks").document(safeDocId).get().await()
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

        val payload = mapOf(
            "userId" to updated.userId,
            "userName" to updated.userName,
            "userEmail" to updated.userEmail,
            "role" to updated.role,
            "currentStreakDays" to updated.currentStreakDays,
            "longestStreakDays" to updated.longestStreakDays,
            "totalActiveDays" to updated.totalActiveDays,
            "todayReadStoriesCount" to updated.todayReadStoriesCount,
            "lastActiveDate" to updated.lastActiveDate,
            "activeDates" to updated.activeDates,
            "lastActiveMillis" to updated.lastActiveMillis,
            "updatedAt" to FieldValue.serverTimestamp()
        )
        try {
            coroutineScope {
                getAllFirestoreInstances().map { fs ->
                    async(Dispatchers.IO) {
                        try {
                            fs.collection("user_streaks").document(safeDocId)
                                .set(payload, SetOptions.merge())
                                .await()
                        } catch (e: Exception) {
                            Log.w("NewsRepo", "Sync streak err: ${e.message}")
                        }
                    }
                }.forEach { it.await() }
            }
        } catch (e: Exception) {
            Log.w("NewsRepo", "Failed saving streak: ${e.message}")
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

        val googlePhoto = user.photoUrl?.toString().orEmpty()
        val googleName = user.displayName.orEmpty()

        if (snapshot.exists()) {
            val existing = snapshot.toObject(UserProfile::class.java)
            if (existing != null) {
                // Check if user is the primary admin and ensure role is ADMIN
                if (isUserAdmin(email) && !existing.isAdmin) {
                    docRef.update("role", UserRole.ADMIN.name).await()
                    return existing.copy(role = UserRole.ADMIN.name)
                }
                // If a non-admin was previously saved as ADMIN, correct them to REPORTER or READER
                if (!isUserAdmin(email) && existing.isAdmin) {
                    docRef.update("role", UserRole.REPORTER.name).await()
                    return existing.copy(role = UserRole.REPORTER.name)
                }
                // Only reporters can be blocked by license expiry or admin block; readers never expire
                if (existing.isReporter && !existing.isAdmin && (!existing.isActive || existing.status.equals("BLOCKED", ignoreCase = true) || existing.isLicenseExpired)) {
                    throw SecurityException("Access Denied: Your reporter account '${existing.email}' has been blocked or suspended by Administrator.")
                }

                // Always check if there is an active invite or updated license from administrator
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

                            if (invitedProfile.licenseDays > 0 && (invitedProfile.licenseDays != existing.licenseDays || invitedProfile.licenseExpiresAtMillis > existing.licenseExpiresAtMillis)) {
                                newDays = invitedProfile.licenseDays
                                newExp = if (invitedProfile.licenseExpiresAtMillis > 0L) invitedProfile.licenseExpiresAtMillis
                                         else System.currentTimeMillis() + (newDays.toLong() * 24 * 60 * 60 * 1000L)
                                updates["licenseDays"] = newDays
                                updates["licenseExpiresAtMillis"] = newExp
                                updates["isActive"] = true
                                updates["status"] = "ACTIVE"
                                needsUpdate = true
                            }
                            if (invitedProfile.role.isNotBlank() && invitedProfile.role != existing.role && !existing.isAdmin) {
                                updates["role"] = invitedProfile.role
                                needsUpdate = true
                            }

                            if (needsUpdate) {
                                docRef.set(updates, SetOptions.merge()).await()
                                if (inviteData.id != uid) {
                                    try { inviteData.reference.delete().await() } catch (_: Exception) {}
                                }
                                return existing.copy(
                                    licenseDays = newDays,
                                    licenseExpiresAtMillis = newExp,
                                    isActive = true,
                                    status = "ACTIVE",
                                    role = if (updates.containsKey("role")) updates["role"].toString() else existing.role
                                )
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.i("NewsRepo", "Invite sync note: ${e.message}")
                }

                return existing
            }
        }

        // Check if there is a pending invite for this email in Firebase
        val isSuperAdmin = isUserAdmin(email)
        var assignedRole = if (isSuperAdmin) UserRole.ADMIN.name else UserRole.READER.name
        var initialLicenseDays = 0
        var computedExpiry = 0L
        var foundInvite = isSuperAdmin

        try {
            val inviteDocId = "invite_" + email.replace("@", "_at_").replace(".", "_")
            val directInviteDoc = usersCollection.document(inviteDocId).get().await()
            val inviteData = if (directInviteDoc.exists()) directInviteDoc else {
                val inviteQuery = usersCollection.whereEqualTo("email", email).get().await()
                if (!inviteQuery.isEmpty) inviteQuery.documents.first() else null
            }

            if (inviteData != null && inviteData.exists()) {
                val invitedProfile = inviteData.toObject(UserProfile::class.java)
                if (invitedProfile != null) {
                    val updates = mutableMapOf<String, Any>()
                    
                    // Always merge newer license days/expiry from invite if present
                    val existingDays = snapshot.toObject(UserProfile::class.java)?.licenseDays ?: 0
                    if (invitedProfile.licenseDays > existingDays) {
                        updates["licenseDays"] = invitedProfile.licenseDays
                        updates["licenseExpiresAtMillis"] = System.currentTimeMillis() + (invitedProfile.licenseDays.toLong() * 24 * 60 * 60 * 1000)
                    }

                    assignedRole = if (invitedProfile.role.isNotBlank()) invitedProfile.role else UserRole.REPORTER.name
                    initialLicenseDays = if (invitedProfile.licenseDays > 0) invitedProfile.licenseDays else 30
                    computedExpiry = System.currentTimeMillis() + (initialLicenseDays.toLong() * 24 * 60 * 60 * 1000)
                    foundInvite = true
                    
                    if (updates.isNotEmpty()) {
                        docRef.update(updates).await()
                    }
                    if (inviteData.id != uid) {
                        try { inviteData.reference.delete().await() } catch (_: Exception) {}
                    }
                }
            }
        } catch (e: Exception) {
            Log.i("NewsRepo", "Invite query check notice: ${e.message}")
        }

        if (isSuperAdmin) {
            assignedRole = UserRole.ADMIN.name
            computedExpiry = 0L // Admin never expires
        }

        val defaultName = if (assignedRole == UserRole.ADMIN.name) "Administrator" else if (assignedRole == UserRole.REPORTER.name) "Reporter" else "Citizen Reader"
        val newProfile = UserProfile(
            id = uid,
            email = email,
            displayName = if (googleName.isNotBlank()) googleName else defaultName,
            role = assignedRole,
            photoUrl = googlePhoto,
            isActive = true,
            status = "ACTIVE",
            licenseDays = initialLicenseDays,
            licenseExpiresAtMillis = computedExpiry
        )

        val payload = mapOf(
            "email" to newProfile.email,
            "displayName" to newProfile.displayName,
            "role" to newProfile.role,
            "photoUrl" to newProfile.photoUrl,
            "isActive" to newProfile.isActive,
            "status" to "ACTIVE",
            "licenseDays" to newProfile.licenseDays,
            "licenseExpiresAtMillis" to newProfile.licenseExpiresAtMillis,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        docRef.set(payload).await()
        return newProfile
    }

    suspend fun inviteReporter(email: String, role: String, displayName: String, validityDays: Int = 30): UserProfile {
        val cleanEmail = email.trim().lowercase()
        require(cleanEmail.contains("@")) { "Invalid email address format." }

        val uniqueToken = "inv_" + java.util.UUID.randomUUID().toString().take(8)
        val inviteDocId = "invite_" + cleanEmail.replace("@", "_at_").replace(".", "_")
        val adminEmail = auth.currentUser?.email ?: primaryAdminEmail
        val safeDays = validityDays.coerceAtLeast(1)
        val safeName = displayName.trim().ifBlank { "Reporter" }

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
                "role" to role,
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
                role = role,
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
            role = role,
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
        saveCachedUserProfile(profile)
        val uid = profile.id.ifBlank { auth.currentUser?.uid ?: "" }
        if (uid.isBlank()) return // Saved locally for reader

        val payload = mapOf(
            "displayName" to profile.displayName,
            "city" to profile.city,
            "district" to profile.district,
            "phoneNumber" to profile.phoneNumber,
            "email" to profile.email,
            "updatedAt" to FieldValue.serverTimestamp()
        )
        try {
            coroutineScope {
                val instances = getAllFirestoreInstances()
                instances.map { f ->
                    async(Dispatchers.IO) {
                        try {
                            f.collection("users").document(uid)
                                .set(payload, SetOptions.merge())
                                .await()
                        } catch (e: Exception) {
                            Log.w("NewsRepo", "Failed to update user profile on instance: ${e.message}")
                        }
                    }
                }.forEach { it.await() }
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
        val nowMillis = System.currentTimeMillis()
        val docId = "comment_${nowMillis}_${java.util.UUID.randomUUID().toString().take(6)}"
        val authUser = auth.currentUser
        val effectiveEmail = authUser?.email.orEmpty().ifBlank { 
            getCachedUserProfile()?.email.orEmpty()
        }
        val effectiveName = if (userName.isNotBlank() && userName != "Local Resident") {
            userName
        } else {
            authUser?.displayName?.takeIf { it.isNotBlank() }
                ?: getCachedUserProfile()?.displayName?.takeIf { it.isNotBlank() }
                ?: "Citizen Reader"
        }
        val payload = mapOf(
            "articleId" to articleId,
            "articleTitle" to articleTitle,
            "userName" to effectiveName,
            "userEmail" to effectiveEmail,
            "userId" to (authUser?.uid ?: ""),
            "commentText" to commentText,
            "clientTimestampMillis" to nowMillis,
            "createdAt" to FieldValue.serverTimestamp()
        )
        val written = java.util.concurrent.atomic.AtomicBoolean(false)
        var lastError: Exception? = null
        coroutineScope {
            getAllFirestoreInstances().map { fs ->
                async(Dispatchers.IO) {
                    try {
                        fs.collection("comments").document(docId).set(payload, SetOptions.merge()).await()
                        written.set(true)
                    } catch (e: Exception) {
                        lastError = e
                    }
                }
            }.forEach { it.await() }
        }
        if (!written.get() && lastError != null) {
            throw lastError!!
        }
    }

    suspend fun deleteComment(commentId: String) {
        try {
            coroutineScope {
                getAllFirestoreInstances().map { fs ->
                    async(Dispatchers.IO) {
                        try {
                            fs.collection("comments").document(commentId).delete().await()
                        } catch (_: Exception) {}
                    }
                }.forEach { it.await() }
            }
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
        val appVersion = rawAppVersion?.toString()?.trim() ?: "v3.2.2"

        val rawLatestVersion = findField(data, "latestVersion", "latest_version", "version")
        val latestVersion = rawLatestVersion?.toString()?.trim() ?: "3.1.0"

        val rawUpdateTitle = findField(data, "updateTitle", "update_title")
        val updateTitle = rawUpdateTitle?.toString() ?: ""

        val rawUpdateNotes = findField(data, "updateNotes", "update_notes", "notes")
        val updateNotes = rawUpdateNotes?.toString() ?: ""

        val rawUpdateApkUrl = findField(data, "updateApkUrl", "update_apk_url", "apkUrl", "downloadUrl")
        val updateApkUrl = rawUpdateApkUrl?.toString() ?: ""

        val rawSecretPin = findField(data, "secretPin", "secret_pin", "adminPin", "pin")
        val secretPin = rawSecretPin?.toString()?.trim() ?: "7676"

        val rawLogo = findField(data, "customLogoUrl", "custom_logo_url", "logoUrl")
        val customLogoUrl = rawLogo?.toString() ?: ""

        val rawFont = findField(data, "defaultFontFamily", "default_font_family", "fontFamily")
        val defaultFontFamily = rawFont?.toString() ?: "Default"

        val rawMarquee = findField(data, "scrollingMarqueeText", "scrolling_marquee_text", "marquee")
        val scrollingMarqueeText = rawMarquee?.toString() ?: ""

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
            updateTitle = cleanBrand(updateTitle),
            updateNotes = cleanBrand(updateNotes),
            updateApkUrl = updateApkUrl,
            isUpdateForce = isUpdateForce,
            updateBroadcastActive = updateBroadcastActive,
            isAppSuspended = isSuspended,
            suspensionMessage = cleanBrand(msg),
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
        return AppConfig(
            appName = cachedName,
            tagline = cleanBrand(sp.getString("tagline", "Live Local News & Public Voice") ?: "Live Local News & Public Voice"),
            aboutText = cleanBrand(sp.getString("aboutText", "") ?: ""),
            helpContactEmail = sp.getString("helpContactEmail", "") ?: "",
            helpContactPhone = sp.getString("helpContactPhone", "") ?: "",
            helplineAddress = sp.getString("helplineAddress", "") ?: "",
            appVersion = sp.getString("appVersion", "v3.2.2") ?: "v3.2.2",
            secretPin = sp.getString("secretPin", "7676") ?: "7676",
            customLogoUrl = sp.getString("customLogoUrl", "") ?: "",
            defaultFontFamily = sp.getString("defaultFontFamily", "Default") ?: "Default",
            scrollingMarqueeText = cleanBrand(sp.getString("scrollingMarqueeText", "") ?: ""),
            latestVersion = sp.getString("latestVersion", "3.2.2") ?: "3.2.2",
            updateTitle = cleanBrand(sp.getString("updateTitle", "🚀 CityVoice Latest Version Update") ?: ""),
            updateNotes = cleanBrand(sp.getString("updateNotes", "") ?: ""),
            updateApkUrl = sp.getString("updateApkUrl", "") ?: "",
            isUpdateForce = sp.getBoolean("isUpdateForce", false),
            updateBroadcastActive = sp.getBoolean("updateBroadcastActive", false),
            isAppSuspended = sp.getBoolean("isAppSuspended", false),
            suspensionMessage = sp.getString("suspensionMessage", "") ?: "",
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
            .putString("secretPin", config.secretPin)
            .putString("customLogoUrl", config.customLogoUrl)
            .putString("defaultFontFamily", config.defaultFontFamily)
            .putString("scrollingMarqueeText", config.scrollingMarqueeText)
            .putString("latestVersion", config.latestVersion)
            .putString("updateTitle", config.updateTitle)
            .putString("updateNotes", config.updateNotes)
            .putString("updateApkUrl", config.updateApkUrl)
            .putBoolean("isUpdateForce", config.isUpdateForce)
            .putBoolean("updateBroadcastActive", config.updateBroadcastActive)
            .putBoolean("isAppSuspended", config.isAppSuspended)
            .putString("suspensionMessage", config.suspensionMessage)
            .putLong("updatedAtMillis", config.updatedAtMillis)
            .apply()
    }

    fun getAllFirestoreInstances(): List<FirebaseFirestore> {
        val list = mutableListOf<FirebaseFirestore>()
        val app = try { com.google.firebase.FirebaseApp.getInstance() } catch (_: Exception) { null }

        // 1. Primary named database for this applet
        val appletDbId = "ai-studio-android-cbd4c337-b738-42d2-aa2e-ee2ac467e95b"
        try {
            if (app != null) {
                val db1 = FirebaseFirestore.getInstance(app, appletDbId)
                if (!list.contains(db1)) list.add(db1)
            }
        } catch (_: Exception) {}

        // 2. String resource database if present
        try {
            val dbId = appContext?.getString(R.string.firestore_database_id)?.trim()
            if (app != null && !dbId.isNullOrBlank() && dbId != "(default)" && dbId != appletDbId) {
                val rDb = FirebaseFirestore.getInstance(app, dbId)
                if (!list.contains(rDb)) list.add(rDb)
            }
        } catch (_: Exception) {}

        // 3. Default database instance
        try {
            val defaultDb = if (app != null) FirebaseFirestore.getInstance(app) else FirebaseFirestore.getInstance()
            if (!list.contains(defaultDb)) list.add(defaultDb)
        } catch (_: Exception) {}

        // 4. Injected instance
        if (!list.contains(db)) list.add(db)
        return list
    }

    fun observeAppConfig(): Flow<AppConfig> = callbackFlow {
        val cached = getCachedAppConfig()
        trySend(cached)

        val instances = getAllFirestoreInstances()
        val latestConfigs = java.util.concurrent.ConcurrentHashMap<String, AppConfig>()

        fun evaluateAndEmit() {
            val configs = latestConfigs.values.toList()
            val chosen = if (configs.isEmpty()) {
                cached
            } else {
                val anySuspended = configs.any { it.isAppSuspended }
                val newest = configs.maxByOrNull { it.updatedAtMillis } ?: configs.first()
                if (anySuspended) {
                    newest.copy(isAppSuspended = true)
                } else {
                    newest
                }
            }

            saveCachedAppConfig(chosen)
            trySend(chosen)
        }

        val registrations = mutableListOf<com.google.firebase.firestore.ListenerRegistration>()

        instances.forEachIndexed { index, fs ->
            // Listen to entire collection so any updated config document is instantly picked up
            try {
                val colReg = fs.collection("app_config").addSnapshotListener { snapshot, error ->
                    if (error != null) {
                        Log.w("NewsRepo", "Config collection listener note on inst $index: ${error.message}")
                        return@addSnapshotListener
                    }
                    if (snapshot != null && !snapshot.isEmpty) {
                        for (doc in snapshot.documents) {
                            val data = doc.data
                            if (data != null) {
                                val parsed = parseAppConfig(data)
                                latestConfigs["col_${index}_${doc.id}"] = parsed
                            }
                        }
                        evaluateAndEmit()
                    }
                }
                registrations.add(colReg)
            } catch (e: Exception) {
                Log.w("NewsRepo", "Failed to add collection listener on inst $index: ${e.message}")
            }

            // Also listen specifically to individual key documents
            listOf("general", "config", "settings", "system", "app_status").forEach { docId ->
                try {
                    val reg = fs.collection("app_config").document(docId).addSnapshotListener { snapshot, error ->
                        if (error != null) {
                            Log.w("NewsRepo", "Config doc listener note on $docId: ${error.message}")
                            return@addSnapshotListener
                        }
                        if (snapshot != null && snapshot.exists() && snapshot.data != null) {
                            val parsed = parseAppConfig(snapshot.data)
                            latestConfigs["doc_${index}_$docId"] = parsed
                            evaluateAndEmit()
                        }
                    }
                    registrations.add(reg)
                } catch (e: Exception) {
                    Log.w("NewsRepo", "Failed to add config listener for $docId: ${e.message}")
                }
            }
        }

        awaitClose {
            registrations.forEach { it.remove() }
        }
    }

    suspend fun updateAppConfig(config: AppConfig) {
        val now = System.currentTimeMillis()
        val configWithTimestamp = config.copy(updatedAtMillis = now)
        saveCachedAppConfig(configWithTimestamp)

        val payload = mapOf(
            "appName" to config.appName,
            "tagline" to config.tagline,
            "aboutText" to config.aboutText,
            "helpContactEmail" to config.helpContactEmail,
            "helpContactPhone" to config.helpContactPhone,
            "helplineAddress" to config.helplineAddress,
            "appVersion" to config.appVersion,
            "secretPin" to config.secretPin,
            "customLogoUrl" to config.customLogoUrl,
            "defaultFontFamily" to config.defaultFontFamily,
            "scrollingMarqueeText" to config.scrollingMarqueeText,
            "latestVersion" to config.latestVersion,
            "updateTitle" to config.updateTitle,
            "updateNotes" to config.updateNotes,
            "updateApkUrl" to config.updateApkUrl,
            "isUpdateForce" to (if (config.isAppSuspended) false else config.isUpdateForce),
            "forceUpdate" to (if (config.isAppSuspended) false else config.isUpdateForce),
            "updateBroadcastActive" to (if (config.isAppSuspended) false else config.updateBroadcastActive),
            "isAppSuspended" to config.isAppSuspended,
            "suspended" to config.isAppSuspended,
            "is_app_suspended" to config.isAppSuspended,
            "isSuspended" to config.isAppSuspended,
            "suspend" to config.isAppSuspended,
            "appSuspended" to config.isAppSuspended,
            "maintenance" to config.isAppSuspended,
            "maintenanceMode" to config.isAppSuspended,
            "isMaintenance" to config.isAppSuspended,
            "status" to if (config.isAppSuspended) "SUSPENDED" else "ACTIVE",
            "appStatus" to if (config.isAppSuspended) "SUSPENDED" else "ACTIVE",
            "suspensionMessage" to config.suspensionMessage,
            "maintenanceMessage" to config.suspensionMessage,
            "updatedAtMillis" to now,
            "updatedAt" to FieldValue.serverTimestamp()
        )

        val targetDocs = listOf("general", "config", "settings", "system", "app_status")
        val instances = getAllFirestoreInstances()
        var atLeastOneSuccess = false
        val errors = mutableListOf<String>()

        coroutineScope {
            instances.map { f ->
                async(Dispatchers.IO) {
                    targetDocs.forEach { docId ->
                        try {
                            f.collection("app_config").document(docId)
                                .set(payload, SetOptions.merge())
                                .await()
                            atLeastOneSuccess = true
                            Log.d("NewsRepo", "Config successfully saved to instance: ${f.app.name} on doc $docId")
                        } catch (e: Exception) {
                            Log.w("NewsRepo", "Failed to write config to firestore instance: ${e.message}")
                            errors.add("$docId: ${e.message}")
                        }
                    }
                }
            }.forEach { it.await() }
        }

        if (!atLeastOneSuccess && errors.isNotEmpty()) {
            throw IllegalStateException("Failed to broadcast to Firestore: ${errors.firstOrNull()}")
        }
    }

    // --- Image Handling ---

    suspend fun uploadImage(context: Context, uri: Uri): String {
        val localUrl = com.example.util.ImageStorageHelper.saveImageLocally(context, uri)
        try {
            val user = auth.currentUser
            if (user != null) {
                val storageRef = FirebaseStorage.getInstance().reference.child("news_images/${System.currentTimeMillis()}.jpg")
                val localFile = java.io.File(android.net.Uri.parse(localUrl).path ?: "")
                if (localFile.exists()) {
                    val bytes = localFile.readBytes()
                    return kotlinx.coroutines.withTimeout(6000L) {
                        storageRef.putBytes(bytes).await()
                        storageRef.downloadUrl.await().toString()
                    }
                }
            }
        } catch (e: Throwable) {
            Log.w("NewsRepo", "Remote storage unavailable, embedding compressed Data URI for cross-device sync: ${e.message}")
        }
        return com.example.util.ImageStorageHelper.fileToDataUri(localUrl) ?: localUrl
    }

    // --- Seed Initial Data (Multilingual: Kannada, English, Telugu, Hindi, YouTube Video) ---

    suspend fun seedInitialDataIfNeeded() {
        try {
            // Reset legacy synthetic counts on system-seeded articles once so only real user engagement shows
            try {
                for (fs in getAllFirestoreInstances()) {
                    val sysDocs = fs.collection("news_articles").whereEqualTo("authorId", "system").get().await()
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
                                    "isRealEngagementInitialized" to true
                                )
                            ).await()
                        }
                    }
                    // Clean up legacy synthetic like-comments from older versions
                    val oldLikeComments = fs.collection("comments")
                        .whereEqualTo("commentText", "❤️ Liked this report")
                        .get()
                        .await()
                    for (cDoc in oldLikeComments.documents) {
                        try { cDoc.reference.delete().await() } catch (_: Exception) {}
                    }
                }
            } catch (_: Exception) {}

            val snapshot = articlesCollection.limit(1).get().await()
            if (snapshot.isEmpty) {
                val sampleArticles = listOf(
                    // 1. English Breaking News
                    mapOf(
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
                    // 2. Kannada (ಕನ್ನಡ) Local News
                    mapOf(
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
                    // 3. Telugu (తెలుగు) News
                    mapOf(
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
                    // 4. Hindi (हिंदी) News
                    mapOf(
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
                    // 5. YouTube Video News Feature
                    mapOf(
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
                for (item in sampleArticles) {
                    articlesCollection.add(item).await()
                }
            }

            // Only seed AppConfig if it doesn't exist, to avoid overwriting admin manual updates
            val configDoc = configCollection.document("general").get().await()
            if (!configDoc.exists()) {
                val cached = getCachedAppConfig()
                val updatePayload = mapOf(
                    "appName" to "CityVoice",
                    "tagline" to "Live Local News & Public Voice",
                    "appVersion" to "v3.1.4",
                    "latestVersion" to "3.1.4",
                    "updateTitle" to "🚀 CityVoice Latest Version Update",
                    "updateNotes" to "• Updated security permissions & reporter access control\n• Live Open-Meteo weather integration\n• Automatic image compression under 300KB",
                    "updateApkUrl" to "https://ais-pre-i5p5xu2oaqof7x5ryrp3v3-479721705625.asia-southeast1.run.app/CityVoice.apk",
                    "isUpdateForce" to false,
                    "updateBroadcastActive" to false,
                    "isAppSuspended" to cached.isAppSuspended,
                    "suspended" to cached.isAppSuspended
                )
                configCollection.document("general").set(updatePayload).await()
            } else {
                val existingAppName = configDoc.getString("appName").orEmpty()
                if (existingAppName.contains("moodala", ignoreCase = true)) {
                    configCollection.document("general").update("appName", "CityVoice").await()
                }
            }
        } catch (e: Exception) {
            Log.i("NewsRepo", "Skipped initial seeding: ${e.message}")
        }
    }
}
