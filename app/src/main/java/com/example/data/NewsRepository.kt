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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class NewsRepository(private val db: FirebaseFirestore) {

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
        }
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

    fun observeArticles(): Flow<List<NewsArticle>> = flow {
        emitAll(
            articlesCollection.snapshots()
                .map { snapshot ->
                    val articles = snapshot.toObjects(NewsArticle::class.java)
                    // Sort by createdAt descending (newest first)
                    articles.sortedByDescending { it.createdAt?.seconds ?: 0L }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null) {
                        Log.e("NewsRepo", "Error observing news articles", exceptionToLog)
                    }
                    throw error
                }
        )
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

        val docId = if (article.id.isNotBlank() && !article.id.startsWith("seed_")) article.id else articlesCollection.document().id
        val docRef = articlesCollection.document(docId)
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
            docRef.set(payload).await()
        } catch (e: Exception) {
            Log.e("NewsRepo", "Failed to add article to Firestore", e)
            throw e
        }
    }

    suspend fun updateArticle(article: NewsArticle) {
        val uid = requireUserId()
        verifyActiveReporterPermission(uid)
        require(article.id.isNotBlank()) { "Article ID must not be blank" }

        val autoThumbnail = if (article.youtubeUrl.isNotBlank()) {
            NewsArticle.extractYouTubeThumbnail(article.youtubeUrl).ifBlank { article.imageUrl }
        } else {
            article.imageUrl
        }

        val docRef = articlesCollection.document(article.id)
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
            docRef.update(updates).await()
        } catch (e: Exception) {
            Log.e("NewsRepo", "Failed to update article", e)
            throw e
        }
    }

    suspend fun deleteArticle(articleId: String) {
        val uid = requireUserId()
        verifyActiveReporterPermission(uid)
        try {
            articlesCollection.document(articleId).delete().await()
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

        if (snapshot.exists()) {
            val existing = snapshot.toObject(UserProfile::class.java)
            if (existing != null) {
                // Check if user is the primary admin and ensure role is ADMIN
                if (isUserAdmin(email) && !existing.isAdmin) {
                    docRef.update("role", UserRole.ADMIN.name).await()
                    return existing.copy(role = UserRole.ADMIN.name)
                }
                // If a non-admin was previously saved as ADMIN, correct them to REPORTER
                if (!isUserAdmin(email) && existing.isAdmin) {
                    docRef.update("role", UserRole.REPORTER.name).await()
                    return existing.copy(role = UserRole.REPORTER.name)
                }
                if (!existing.isAdmin && (!existing.isActive || existing.status.equals("BLOCKED", ignoreCase = true) || existing.isLicenseExpired)) {
                    throw SecurityException("Access Denied: Your reporter account '${existing.email}' has been blocked or suspended by Administrator.")
                }
                return existing
            }
        }

        // Check if there is a pending invite for this email in Firebase
        val isSuperAdmin = isUserAdmin(email)
        var assignedRole = if (isSuperAdmin) UserRole.ADMIN.name else UserRole.REPORTER.name
        var initialLicenseDays = 30
        var computedExpiry = if (isSuperAdmin) 0L else (System.currentTimeMillis() + (30L * 24 * 60 * 60 * 1000))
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

        val newProfile = UserProfile(
            id = uid,
            email = email,
            displayName = user.displayName ?: (if (assignedRole == UserRole.ADMIN.name) "Administrator" else "Reporter"),
            role = assignedRole,
            isActive = true,
            status = "ACTIVE",
            licenseDays = initialLicenseDays,
            licenseExpiresAtMillis = computedExpiry
        )

        val payload = mapOf(
            "email" to newProfile.email,
            "displayName" to newProfile.displayName,
            "role" to newProfile.role,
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

    suspend fun renewReporterLicense(userId: String, additionalDays: Int) {
        requireUserId()
        try {
            val doc = usersCollection.document(userId).get().await()
            val existing = doc.toObject(UserProfile::class.java)
            val baseTime = if (existing != null && existing.licenseExpiresAtMillis > System.currentTimeMillis()) {
                existing.licenseExpiresAtMillis
            } else {
                System.currentTimeMillis()
            }
            val newExpiry = baseTime + (additionalDays.toLong() * 24 * 60 * 60 * 1000)
            usersCollection.document(userId).update(
                mapOf(
                    "licenseDays" to additionalDays,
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
        val payload = mapOf(
            "articleId" to articleId,
            "articleTitle" to articleTitle,
            "userName" to userName.ifBlank { "Local Resident" },
            "userEmail" to (auth.currentUser?.email ?: ""),
            "userId" to (auth.currentUser?.uid ?: ""),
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

    // --- App Configuration ---

    fun observeAppConfig(): Flow<AppConfig> = flow {
        emitAll(
            configCollection.document("general").snapshots().map { snapshot ->
                snapshot.toObject(AppConfig::class.java) ?: AppConfig()
            }.catch { e ->
                Log.e("NewsRepo", "Error observing app config", e)
                emit(AppConfig())
            }
        )
    }

    suspend fun updateAppConfig(config: AppConfig) {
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
            "isUpdateForce" to config.isUpdateForce,
            "updateBroadcastActive" to config.updateBroadcastActive,
            "isAppSuspended" to config.isAppSuspended,
            "suspensionMessage" to config.suspensionMessage
        )
        try {
            configCollection.document("general").set(payload).await()
        } catch (e: Exception) {
            Log.e("NewsRepo", "Failed to update app config", e)
            throw e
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
                val updatePayload = mapOf(
                    "appName" to "CityVoice",
                    "tagline" to "Live Local News & Public Voice",
                    "appVersion" to "v3.0.4",
                    "latestVersion" to "3.0.4",
                    "updateTitle" to "🚀 CityVoice Latest Version Update",
                    "updateNotes" to "• Updated security permissions & reporter access control\n• Live Open-Meteo weather integration\n• Automatic image compression under 300KB",
                    "updateApkUrl" to "https://ais-pre-i5p5xu2oaqof7x5ryrp3v3-479721705625.asia-southeast1.run.app/CityVoice.apk",
                    "isUpdateForce" to false,
                    "updateBroadcastActive" to false
                )
                configCollection.document("general").set(updatePayload).await()
            }
        } catch (e: Exception) {
            Log.i("NewsRepo", "Skipped initial seeding: ${e.message}")
        }
    }
}
