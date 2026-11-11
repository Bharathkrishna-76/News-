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

    fun observeArticles(): Flow<List<NewsArticle>> = callbackFlow {
        val instances = getAllFirestoreInstances()
        val latestArticlesBySource = java.util.concurrent.ConcurrentHashMap<String, List<NewsArticle>>()

        fun emitMerged() {
            val allArticles = latestArticlesBySource.values.flatten()
            val deduplicated = allArticles
                .filter { it.id.isNotBlank() }
                .groupBy { it.id }
                .map { (_, group) ->
                    group.maxByOrNull { it.updatedAt?.seconds ?: it.createdAt?.seconds ?: 0L } ?: group.first()
                }
                .distinctBy { it.id }
                .sortedByDescending { it.createdAt?.seconds ?: 0L }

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
                            val articles = try {
                                snapshot.documents.mapNotNull { doc ->
                                    try {
                                        doc.toObject(NewsArticle::class.java)?.copy(id = doc.id)
                                    } catch (e: Exception) {
                                        Log.w("NewsRepo", "Failed to deserialize article doc ${doc.id}: ${e.message}")
                                        null
                                    }
                                }
                            } catch (e: Exception) {
                                Log.e("NewsRepo", "Error mapping articles from snapshot", e)
                                emptyList()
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

        // Auto-extract YouTube thumbnail if YouTube URL is provided
        val autoThumbnail = if (article.youtubeUrl.isNotBlank()) {
            NewsArticle.extractYouTubeThumbnail(article.youtubeUrl).ifBlank { article.imageUrl }
        } else {
            article.imageUrl
        }

        val docId = if (article.id.isNotBlank() && !article.id.startsWith("seed_")) article.id else "article_${System.currentTimeMillis()}"
        val payload = mapOf(
            "id" to docId,
            "title" to article.title,
            "content" to article.content,
            "summary" to article.summary,
            "category" to article.category,
            "language" to article.language,
            "newsType" to article.newsType,
            "fontFamily" to article.fontFamily,
            "authorName" to article.authorName,
            "authorId" to uid,
            "imageUrl" to article.imageUrl,
            "youtubeUrl" to article.youtubeUrl,
            "youtubeThumbnailUrl" to autoThumbnail,
            "location" to article.location,
            "isBreaking" to article.isBreaking,
            "viewsCount" to article.viewsCount,
            "likesCount" to article.likesCount,
            "showComments" to article.showComments,
            "showLikes" to article.showLikes,
            "showViews" to article.showViews,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        try {
            db.collection("news_articles").document(docId).set(payload, SetOptions.merge()).await()
        } catch (e: Exception) {
            Log.e("NewsRepo", "Primary write failed for article $docId", e)
            throw e
        }

        try {
            coroutineScope {
                val instances = getAllFirestoreInstances()
                instances.map { f ->
                    async(Dispatchers.IO) {
                        try {
                            f.collection("news_articles").document(docId)
                                .set(payload, SetOptions.merge())
                                .await()
                        } catch (e: Exception) {
                            Log.w("NewsRepo", "Failed to add article to secondary instance: ${e.message}")
                        }
                    }
                }.forEach { it.await() }
            }
        } catch (e: Exception) {
            Log.w("NewsRepo", "Secondary broadcast warning: ${e.message}")
        }
    }

    suspend fun updateArticle(article: NewsArticle) {
        val uid = auth.currentUser?.uid ?: "local_reporter"
        require(article.id.isNotBlank()) { "Article ID must not be blank" }

        val autoThumbnail = if (article.youtubeUrl.isNotBlank()) {
            NewsArticle.extractYouTubeThumbnail(article.youtubeUrl).ifBlank { article.imageUrl }
        } else {
            article.imageUrl
        }

        val updates = mapOf(
            "title" to article.title,
            "content" to article.content,
            "summary" to article.summary,
            "category" to article.category,
            "language" to article.language,
            "newsType" to article.newsType,
            "fontFamily" to article.fontFamily,
            "imageUrl" to article.imageUrl,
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

                // Sync latest Google displayName / photoUrl if missing
                if ((existing.photoUrl.isBlank() && googlePhoto.isNotBlank()) || (existing.displayName.isBlank() && googleName.isNotBlank())) {
                    val updates = mutableMapOf<String, Any>()
                    if (existing.photoUrl.isBlank() && googlePhoto.isNotBlank()) updates["photoUrl"] = googlePhoto
                    if (existing.displayName.isBlank() && googleName.isNotBlank()) updates["displayName"] = googleName
                    try { docRef.update(updates).await() } catch (_: Exception) {}
                    return existing.copy(
                        photoUrl = if (googlePhoto.isNotBlank()) googlePhoto else existing.photoUrl,
                        displayName = if (existing.displayName.isBlank() && googleName.isNotBlank()) googleName else existing.displayName
                    )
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
                    assignedRole = if (invitedProfile.role.isNotBlank()) invitedProfile.role else UserRole.REPORTER.name
                    initialLicenseDays = if (invitedProfile.licenseDays > 0) invitedProfile.licenseDays else 30
                    // Activate upon sign-in with full granted license period
                    computedExpiry = System.currentTimeMillis() + (initialLicenseDays.toLong() * 24 * 60 * 60 * 1000)
                    foundInvite = true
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

        // Generate unique token for this invitation cycle
        val uniqueToken = "inv_" + java.util.UUID.randomUUID().toString().take(8)
        val docId = "invite_" + cleanEmail.replace("@", "_at_").replace(".", "_")
        val docRef = usersCollection.document(docId)
        val adminEmail = auth.currentUser?.email ?: primaryAdminEmail

        val invitedProfile = UserProfile(
            id = docId,
            email = cleanEmail,
            displayName = displayName.ifBlank { "Reporter" },
            role = role,
            isActive = true,
            status = "INVITED",
            invitedBy = adminEmail,
            licenseDays = validityDays,
            licenseExpiresAtMillis = 0L, // computed on activation
            inviteToken = uniqueToken
        )

        val payload = mapOf(
            "email" to invitedProfile.email,
            "displayName" to invitedProfile.displayName,
            "role" to invitedProfile.role,
            "isActive" to true,
            "status" to "INVITED",
            "invitedBy" to adminEmail,
            "licenseDays" to validityDays,
            "licenseExpiresAtMillis" to 0L,
            "inviteToken" to uniqueToken,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        docRef.set(payload).await()
        return invitedProfile
    }

    fun observeReporters(): Flow<List<UserProfile>> = flow {
        if (auth.currentUser == null) {
            emit(emptyList())
            return@flow
        }
        emitAll(
            usersCollection.snapshots().map { snapshot ->
                snapshot.toObjects(UserProfile::class.java)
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
            snapshot.toObjects(UserProfile::class.java)
        } catch (e: Exception) {
            Log.w("NewsRepo", "Reporter fetch notice: ${e.message}")
            emptyList()
        }
    }

    suspend fun updateReporterStatus(userId: String, isActive: Boolean) {
        requireUserId()
        try {
            usersCollection.document(userId).update("isActive", isActive).await()
        } catch (e: Exception) {
            Log.e("NewsRepo", "Failed to update reporter status", e)
            throw e
        }
    }

    suspend fun deleteReporter(userId: String) {
        requireUserId()
        try {
            usersCollection.document(userId).delete().await()
        } catch (e: Exception) {
            Log.e("NewsRepo", "Failed to delete reporter", e)
            throw e
        }
    }

    suspend fun renewReporterLicense(userId: String, days: Int) {
        requireUserId()
        try {
            val newExpiry = System.currentTimeMillis() + (days.toLong() * 24 * 60 * 60 * 1000L)
            usersCollection.document(userId).update(
                mapOf(
                    "licenseDays" to days,
                    "licenseExpiresAtMillis" to newExpiry,
                    "isActive" to true,
                    "status" to "ACTIVE"
                )
            ).await()
        } catch (e: Exception) {
            Log.e("NewsRepo", "Failed to renew reporter license", e)
            throw e
        }
    }

    suspend fun updateReporterRole(userId: String, newRole: String) {
        requireUserId()
        try {
            usersCollection.document(userId).update("role", newRole).await()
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

    fun observeComments(): Flow<List<com.example.model.ArticleComment>> = flow {
        emitAll(
            commentsCollection.snapshots().map { snapshot ->
                snapshot.toObjects(com.example.model.ArticleComment::class.java)
                    .sortedByDescending { it.createdAt?.seconds ?: 0L }
            }.catch { e ->
                Log.e("NewsRepo", "Error observing comments", e)
                emit(emptyList())
            }
        )
    }

    suspend fun addComment(articleId: String, articleTitle: String, commentText: String, userName: String) {
        val docRef = commentsCollection.document()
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
            "createdAt" to FieldValue.serverTimestamp()
        )
        docRef.set(payload).await()
    }

    suspend fun deleteComment(commentId: String) {
        try {
            commentsCollection.document(commentId).delete().await()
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
        val appName = rawAppName?.toString()?.trim() ?: "CityVoice"

        val rawAppVersion = findField(data, "appVersion", "app_version")
        val appVersion = rawAppVersion?.toString()?.trim() ?: "v3.1.0"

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

        return AppConfig(
            appName = appName,
            tagline = findField(data, "tagline")?.toString() ?: "Live Local News & Public Voice",
            aboutText = findField(data, "aboutText", "about_text")?.toString() ?: "",
            helpContactEmail = findField(data, "helpContactEmail", "help_contact_email", "email")?.toString() ?: "",
            helpContactPhone = findField(data, "helpContactPhone", "help_contact_phone", "phone")?.toString() ?: "",
            helplineAddress = findField(data, "helplineAddress", "helpline_address", "address")?.toString() ?: "",
            appVersion = appVersion,
            secretPin = secretPin,
            customLogoUrl = customLogoUrl,
            defaultFontFamily = defaultFontFamily,
            scrollingMarqueeText = scrollingMarqueeText,
            latestVersion = latestVersion,
            updateTitle = updateTitle,
            updateNotes = updateNotes,
            updateApkUrl = updateApkUrl,
            isUpdateForce = isUpdateForce,
            updateBroadcastActive = updateBroadcastActive,
            isAppSuspended = isSuspended,
            suspensionMessage = msg,
            updatedAtMillis = updatedAtMillis
        )
    }

    fun getCachedAppConfig(): AppConfig {
        val sp = appContext?.getSharedPreferences("cityvoice_config", Context.MODE_PRIVATE) ?: return AppConfig()
        if (!sp.contains("isAppSuspended") && !sp.contains("appName")) return AppConfig()
        return AppConfig(
            appName = sp.getString("appName", "CityVoice") ?: "CityVoice",
            tagline = sp.getString("tagline", "Live Local News & Public Voice") ?: "Live Local News & Public Voice",
            aboutText = sp.getString("aboutText", "") ?: "",
            helpContactEmail = sp.getString("helpContactEmail", "") ?: "",
            helpContactPhone = sp.getString("helpContactPhone", "") ?: "",
            helplineAddress = sp.getString("helplineAddress", "") ?: "",
            appVersion = sp.getString("appVersion", "v3.1.0") ?: "v3.1.0",
            secretPin = sp.getString("secretPin", "7676") ?: "7676",
            customLogoUrl = sp.getString("customLogoUrl", "") ?: "",
            defaultFontFamily = sp.getString("defaultFontFamily", "Default") ?: "Default",
            scrollingMarqueeText = sp.getString("scrollingMarqueeText", "") ?: "",
            latestVersion = sp.getString("latestVersion", "3.1.0") ?: "3.1.0",
            updateTitle = sp.getString("updateTitle", "🚀 CityVoice Latest Version Update") ?: "",
            updateNotes = sp.getString("updateNotes", "") ?: "",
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
        return try {
            val user = auth.currentUser
            if (user != null) {
                val storageRef = FirebaseStorage.getInstance().reference.child("news_images/${System.currentTimeMillis()}.jpg")
                val localFile = java.io.File(android.net.Uri.parse(localUrl).path ?: "")
                if (localFile.exists()) {
                    val bytes = localFile.readBytes()
                    storageRef.putBytes(bytes).await()
                    storageRef.downloadUrl.await().toString()
                } else {
                    localUrl
                }
            } else {
                localUrl
            }
        } catch (e: Throwable) {
            Log.w("NewsRepo", "Remote storage not ready, using persistent local image: ${e.message}")
            localUrl
        }
    }

    // --- Seed Initial Data (Multilingual: Kannada, English, Telugu, Hindi, YouTube Video) ---

    suspend fun seedInitialDataIfNeeded() {
        try {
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
                        "youtubeThumbnailUrl" to "https://img.youtube.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
                        "location" to "Central District",
                        "isBreaking" to true,
                        "viewsCount" to 1420L,
                        "likesCount" to 342L,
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
                        "viewsCount" to 1890L,
                        "likesCount" to 425L,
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
                        "viewsCount" to 1240L,
                        "likesCount" to 290L,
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
                        "viewsCount" to 1670L,
                        "likesCount" to 318L,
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
                        "youtubeThumbnailUrl" to "https://img.youtube.com/vi/kJQP7kiw5Fk/hqdefault.jpg",
                        "location" to "Riverside Arena",
                        "isBreaking" to false,
                        "viewsCount" to 3150L,
                        "likesCount" to 712L,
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
            }
        } catch (e: Exception) {
            Log.i("NewsRepo", "Skipped initial seeding: ${e.message}")
        }
    }
}
