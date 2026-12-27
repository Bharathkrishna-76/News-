package com.example.ui.viewmodel

import android.app.Application
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.NewsRepository
import com.example.model.AppConfig
import com.example.model.NewsArticle
import com.example.model.UserProfile
import com.example.model.UserRole
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import java.util.Calendar
import java.util.Locale

sealed class GitHubReleaseCheckState {
    object Idle : GitHubReleaseCheckState()
    object Checking : GitHubReleaseCheckState()
    data class UpdateAvailable(val release: com.example.util.GitHubReleaseInfo) : GitHubReleaseCheckState()
    data class UpToDate(val release: com.example.util.GitHubReleaseInfo?) : GitHubReleaseCheckState()
    data class Error(val message: String) : GitHubReleaseCheckState()
}

class NewsViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = NewsRepository(application)
    private var reportersJob: Job? = null
    private var cloudObserversJob: Job? = null
    private var lastObservedUid: String? = null
    private val _currentUser = MutableStateFlow<FirebaseUser?>(Firebase.auth.currentUser)
    val currentUser: StateFlow<FirebaseUser?> = _currentUser

    private val authStateListener = com.google.firebase.auth.FirebaseAuth.AuthStateListener { firebaseAuth ->
        val user = firebaseAuth.currentUser
        _currentUser.value = user
        if (user != null) {
            startCloudObservers(user)
        } else {
            stopCloudObservers()
        }
        val newRoleKey = currentUpdateRoleKey()
        val cached = _githubLatestRelease.value
        if (cached != null && !com.example.util.GitHubReleaseService.isReleaseVisibleToRole(
                audienceChannel = cached.audienceChannel,
                isPrerelease = cached.isPrerelease,
                roleKey = newRoleKey
            )
        ) {
            _githubLatestRelease.value = null
            recomputeEffectiveUpdateConfigAndNotify()
        }
        if (hasConfiguredGitHubReleaseSource() && newRoleKey != lastGitHubCheckRoleKey) {
            checkForGitHubUpdates(force = false)
        }
    }

    fun detachObserversBeforeSignOut() {
        stopCloudObservers()
    }

    private val _deletedArticleIds = MutableStateFlow<Set<String>>(repository.getLocalDeletedArticleIds())
    val deletedArticleIds: StateFlow<Set<String>> = _deletedArticleIds

    private var latestFirestoreArticles = listOf<NewsArticle>()
    private val pendingLocalArticles = mutableMapOf<String, NewsArticle>()

    private val _articles = MutableStateFlow<List<NewsArticle>>(
        getCuratedDefaultArticles().filterNot { it.id in repository.getLocalDeletedArticleIds() }
    )
    val articles: StateFlow<List<NewsArticle>> = _articles

    private fun rebuildArticlesList() {
        val deleted = _deletedArticleIds.value
        val cloudIds = latestFirestoreArticles.map { it.id }.toSet()
        // Remove pending new articles once confirmed in Firestore snapshot
        pendingLocalArticles.keys.removeAll { it in cloudIds }
        val combinedCloud = (pendingLocalArticles.values.toList() + latestFirestoreArticles)
            .filterNot { it.id in deleted }
            .distinctBy { it.id }
        val publishedCloudIds = combinedCloud.map { it.id }.toSet()
        val remainingCurated = getCuratedDefaultArticles().filterNot { it.id in publishedCloudIds || it.id in deleted }
        val fullList = (combinedCloud + remainingCurated).distinctBy { it.id }.sortedByDescending { it.sortTimestamp }
        _articles.value = fullList
        val currentUserKey = getCurrentLikeUserKey()
        val isSignedIn = Firebase.auth.currentUser != null
        val cloudLikedIds = latestFirestoreArticles
            .filterNot { it.id in deleted }
            .filter { currentUserKey in it.likedBy }
            .map { it.id }
            .toSet()
        val cleanedLikes = if (isSignedIn && latestFirestoreArticles.isNotEmpty()) {
            // For synced cloud articles, Firestore likedBy is authoritative so unlikes sync across devices.
            // Preserve local likes only for local/curated items not yet present in latestFirestoreArticles.
            val localOnlyLikes = _likedIds.value.filterNot { it in cloudIds || it in deleted }.toSet()
            (localOnlyLikes + cloudLikedIds) - deleted
        } else {
            (_likedIds.value + cloudLikedIds) - deleted
        }
        if (cleanedLikes != _likedIds.value) {
            _likedIds.value = cleanedLikes
            repository.saveLocalLikedArticleIds(currentUserKey, cleanedLikes)
        }
        val cleanedBookmarks = _bookmarkedIds.value - deleted
        if (cleanedBookmarks != _bookmarkedIds.value) {
            _bookmarkedIds.value = cleanedBookmarks
            repository.saveLocalBookmarkedArticleIds(currentUserKey, cleanedBookmarks)
        }
        _isLoading.value = false
    }

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery

    private val _selectedCategory = MutableStateFlow("All")
    val selectedCategory: StateFlow<String> = _selectedCategory

    private val _selectedLanguage = MutableStateFlow("All")
    val selectedLanguage: StateFlow<String> = _selectedLanguage

    private fun getCurrentLikeUserKey(): String {
        val u = Firebase.auth.currentUser
        return u?.uid?.takeIf { it.isNotBlank() } ?: "device_reader"
    }

    private val _bookmarkedIds = MutableStateFlow<Set<String>>(
        repository.getLocalBookmarkedArticleIds(getCurrentLikeUserKey()) - repository.getLocalDeletedArticleIds()
    )
    val bookmarkedIds: StateFlow<Set<String>> = _bookmarkedIds

    private val _likedIds = MutableStateFlow<Set<String>>(
        repository.getLocalLikedArticleIds(getCurrentLikeUserKey()) - repository.getLocalDeletedArticleIds()
    )
    val likedIds: StateFlow<Set<String>> = _likedIds

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage

    private val _appConfig = MutableStateFlow(repository.getCachedAppConfig())
    val appConfig: StateFlow<AppConfig> = _appConfig

    private val _customFonts = MutableStateFlow(repository.getCachedCustomFonts())
    val customFonts: StateFlow<List<com.example.model.CustomFontItem>> = _customFonts

    private val _githubLatestRelease = MutableStateFlow<com.example.util.GitHubReleaseInfo?>(null)
    val githubLatestRelease: StateFlow<com.example.util.GitHubReleaseInfo?> = _githubLatestRelease

    private val _githubCheckState = MutableStateFlow<GitHubReleaseCheckState>(GitHubReleaseCheckState.Idle)
    val githubCheckState: StateFlow<GitHubReleaseCheckState> = _githubCheckState

    private val _effectiveUpdateConfig = MutableStateFlow(repository.getCachedAppConfig())
    val effectiveUpdateConfig: StateFlow<AppConfig> = _effectiveUpdateConfig

    private val _serverReporterLicenses = MutableStateFlow<Map<String, com.example.model.ReporterLicense>>(emptyMap())
    val serverReporterLicenses: StateFlow<Map<String, com.example.model.ReporterLicense>> = _serverReporterLicenses

    private var lastGitHubCheckAtMillis: Long = 0L
    private var lastGitHubCheckRoleKey: String = ""
    private val githubCheckRequestSeq = java.util.concurrent.atomic.AtomicLong(0L)
    private val updateNotifPrefs by lazy {
        getApplication<Application>().getSharedPreferences("cityvoice_update_notifications", Context.MODE_PRIVATE)
    }

    private val _currentUserProfile = MutableStateFlow<UserProfile?>(repository.getCachedUserProfileForSession())
    val currentUserProfile: StateFlow<UserProfile?> = _currentUserProfile

    private val _reportersList = MutableStateFlow<List<UserProfile>>(emptyList())
    val reportersList: StateFlow<List<UserProfile>> = _reportersList

    private val _allComments = MutableStateFlow<List<com.example.model.ArticleComment>>(emptyList())
    val allComments: StateFlow<List<com.example.model.ArticleComment>> = _allComments

    private val _watchTimeLogs = MutableStateFlow<List<com.example.model.WatchTimeEntry>>(emptyList())
    val watchTimeLogs: StateFlow<List<com.example.model.WatchTimeEntry>> = _watchTimeLogs

    private fun getCurrentStreakUserKey(): String {
        return Firebase.auth.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: repository.getOrCreateDeviceStreakId()
    }

    private val _currentUserStreak = MutableStateFlow<com.example.model.UserStreak?>(
        repository.getCachedUserStreak(
            Firebase.auth.currentUser?.uid?.takeIf { it.isNotBlank() }
                ?: repository.getOrCreateDeviceStreakId()
        )
    )
    val currentUserStreak: StateFlow<com.example.model.UserStreak?> = _currentUserStreak

    private val _allUserStreaks = MutableStateFlow<List<com.example.model.UserStreak>>(emptyList())
    val allUserStreaks: StateFlow<List<com.example.model.UserStreak>> = _allUserStreaks

    private val _streakMilestoneBanner = MutableStateFlow<String?>(null)
    val streakMilestoneBanner: StateFlow<String?> = _streakMilestoneBanner

    private val _hasAcceptedTerms = MutableStateFlow(repository.hasAcceptedTerms())
    val hasAcceptedTerms: StateFlow<Boolean> = _hasAcceptedTerms

    private val _inAppNotifications = MutableStateFlow<List<com.example.model.InAppNewsNotification>>(emptyList())
    val inAppNotifications: StateFlow<List<com.example.model.InAppNewsNotification>> = _inAppNotifications

    private val _activeInAppNotification = MutableStateFlow<com.example.model.InAppNewsNotification?>(null)
    val activeInAppNotification: StateFlow<com.example.model.InAppNewsNotification?> = _activeInAppNotification

    private val _unreadNotificationCount = MutableStateFlow(0)
    val unreadNotificationCount: StateFlow<Int> = _unreadNotificationCount

    private val locallyPublishedIdsThisSession = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private var hasReceivedLiveArticleSnapshot = false

    private fun currentNotifUserKey(): String =
        Firebase.auth.currentUser?.uid?.takeIf { it.isNotBlank() } ?: "device_reader"

    private fun refreshNotificationStatesFromHistory(userKey: String, history: List<com.example.model.InAppNewsNotification>) {
        _inAppNotifications.value = history
        _unreadNotificationCount.value = history.count { !it.isRead }
    }

    private fun processIncomingArticlesForNotifications(articles: List<com.example.model.NewsArticle>) {
        val userKey = currentNotifUserKey()
        val existingHistory = (if (_inAppNotifications.value.isNotEmpty()) {
            _inAppNotifications.value
        } else {
            repository.getNotificationHistory(userKey)
        }).filterNot { it.articleId in _deletedArticleIds.value }

        val delta = com.example.model.NewsNotificationTracker.processIncomingArticles(
            articles = articles,
            deletedIds = _deletedArticleIds.value,
            existingKnownIds = repository.getKnownNotificationArticleIds(userKey),
            existingHistory = existingHistory,
            baselineMillis = repository.getNotificationBaselineMillis(userKey),
            hasReceivedLiveSnapshot = hasReceivedLiveArticleSnapshot,
            locallyPublishedIds = locallyPublishedIdsThisSession
        )
        hasReceivedLiveArticleSnapshot = true

        repository.saveNotificationState(
            userKey = userKey,
            baselineMillis = delta.updatedBaselineMillis,
            knownIds = delta.updatedKnownIds,
            history = delta.updatedHistory
        )
        refreshNotificationStatesFromHistory(userKey, delta.updatedHistory)

        if (delta.removedArticleIds.isNotEmpty()) {
            val activeId = _activeInAppNotification.value?.articleId
            if (activeId != null && activeId in delta.removedArticleIds) {
                _activeInAppNotification.value = null
            }
            try {
                com.example.util.AppNotificationHelper.cancelNewsNotifications(
                    getApplication(),
                    delta.removedArticleIds
                )
            } catch (_: Exception) {}
        }

        val newestAlert = delta.newlyTriggered.firstOrNull()
        if (newestAlert != null) {
            _activeInAppNotification.value = newestAlert
            try {
                val label = if (newestAlert.isBreaking) "🚨 BREAKING: ${newestAlert.title}" else "📰 New Report: ${newestAlert.title}"
                val brandName = _appConfig.value.appName.ifBlank { "CityVoice" }
                val body = "By ${newestAlert.authorName} • ${newestAlert.summary.ifBlank { "Tap to read on $brandName" }}"
                com.example.util.AppNotificationHelper.showNewsNotification(
                    context = getApplication(),
                    title = label,
                    message = body,
                    articleId = newestAlert.articleId
                )
            } catch (_: Exception) {}
        }
    }

    private fun pruneNotificationsForArticleIds(idsToRemove: Set<String>) {
        val cleanIds = idsToRemove.filter { it.isNotBlank() }.toSet()
        if (cleanIds.isEmpty()) return

        if (_activeInAppNotification.value?.articleId in cleanIds) {
            _activeInAppNotification.value = null
        }

        val userKey = currentNotifUserKey()
        val currentList = if (_inAppNotifications.value.isNotEmpty()) {
            _inAppNotifications.value
        } else {
            repository.getNotificationHistory(userKey)
        }
        val pruned = currentList.filterNot { it.articleId in cleanIds }
        if (pruned.size != currentList.size || _inAppNotifications.value.any { it.articleId in cleanIds }) {
            repository.saveNotificationHistoryOnly(userKey, pruned)
            refreshNotificationStatesFromHistory(userKey, pruned)
        }

        try {
            com.example.util.AppNotificationHelper.cancelNewsNotifications(getApplication(), cleanIds)
        } catch (_: Exception) {}
    }

    fun removeNotificationForDeletedArticle(articleId: String) {
        if (articleId.isBlank()) return
        pruneNotificationsForArticleIds(setOf(articleId))
    }

    fun dismissActiveInAppNotification() {
        _activeInAppNotification.value = null
    }

    fun markNotificationRead(articleId: String) {
        val userKey = currentNotifUserKey()
        val updated = _inAppNotifications.value.map {
            if (it.articleId == articleId) it.copy(isRead = true) else it
        }
        if (_activeInAppNotification.value?.articleId == articleId) {
            _activeInAppNotification.value = null
        }
        repository.saveNotificationHistoryOnly(userKey, updated)
        refreshNotificationStatesFromHistory(userKey, updated)
    }

    fun markAllNotificationsRead() {
        val userKey = currentNotifUserKey()
        val updated = _inAppNotifications.value.map { it.copy(isRead = true) }
        _activeInAppNotification.value = null
        repository.saveNotificationHistoryOnly(userKey, updated)
        refreshNotificationStatesFromHistory(userKey, updated)
    }

    fun clearAllNotifications() {
        val userKey = currentNotifUserKey()
        val clearedIds = _inAppNotifications.value.map { it.articleId }.toSet()
        _activeInAppNotification.value = null
        repository.saveNotificationHistoryOnly(userKey, emptyList())
        refreshNotificationStatesFromHistory(userKey, emptyList())
        try {
            com.example.util.AppNotificationHelper.cancelNewsNotifications(getApplication(), clearedIds)
        } catch (_: Exception) {}
    }

    fun findArticleById(articleId: String): NewsArticle? {
        if (articleId.isBlank()) return null
        return _articles.value.find { it.id == articleId }
    }

    fun acceptTermsAndConditions() {
        repository.setTermsAccepted(true)
        _hasAcceptedTerms.value = true
    }

    // Theme mode: "SYSTEM", "DARK", "LIGHT" (persisted synchronously via SharedPreferences)
    private val _themeMode = MutableStateFlow(repository.getSavedThemeMode())
    val themeMode: StateFlow<String> = _themeMode

    // Live Weather (zero device/background location permissions — manual or profile city only)
    private val weatherPrefs by lazy {
        getApplication<Application>().getSharedPreferences("cityvoice_weather", Context.MODE_PRIVATE)
    }
    private val _userLocationName = MutableStateFlow("Bengaluru")
    val userLocationName: StateFlow<String> = _userLocationName

    private val _userTemperature = MutableStateFlow("28°C")
    val userTemperature: StateFlow<String> = _userTemperature

    private val _weatherIcon = MutableStateFlow("⛅")
    val weatherIcon: StateFlow<String> = _weatherIcon

    init {
        val savedCity = weatherPrefs.getString("selected_city", "")?.trim().orEmpty()
        if (savedCity.isNotBlank()) {
            _userLocationName.value = savedCity
        }
        val localDeleted = _deletedArticleIds.value
        val initialHistory = repository.getNotificationHistory(currentNotifUserKey())
            .filterNot { it.articleId in localDeleted }
        if (localDeleted.isNotEmpty()) {
            repository.saveNotificationHistoryOnly(currentNotifUserKey(), initialHistory)
            try {
                com.example.util.AppNotificationHelper.cancelNewsNotifications(getApplication(), localDeleted)
            } catch (_: Exception) {}
        }
        refreshNotificationStatesFromHistory(currentNotifUserKey(), initialHistory)
        com.example.util.CustomFontManager.setGlobalFontName(_appConfig.value.defaultFontFamily)
        com.example.util.CustomFontManager.materializeAndRegisterFonts(getApplication(), _customFonts.value)
        Firebase.auth.addAuthStateListener(authStateListener)
        val initialUser = Firebase.auth.currentUser
        if (initialUser != null) {
            startCloudObservers(initialUser)
        } else {
            recordDailyActivity(incrementStoryRead = false)
        }
        viewModelScope.launch {
            _currentUserProfile
                .map { currentUpdateRoleKey(it) }
                .distinctUntilChanged()
                .collect { roleKey ->
                    val cached = _githubLatestRelease.value
                    if (cached != null && !com.example.util.GitHubReleaseService.isReleaseVisibleToRole(
                            audienceChannel = cached.audienceChannel,
                            isPrerelease = cached.isPrerelease,
                            roleKey = roleKey
                        )
                    ) {
                        _githubLatestRelease.value = null
                        recomputeEffectiveUpdateConfigAndNotify()
                    }
                    if (hasConfiguredGitHubReleaseSource() && roleKey != lastGitHubCheckRoleKey) {
                        checkForGitHubUpdates(force = false)
                    }
                }
        }
        // Periodic update polling for ALL users (including signed-out Readers) while app is open
        viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(120_000L)
                if (hasConfiguredGitHubReleaseSource()) {
                    checkForGitHubUpdates(force = false)
                }
            }
        }
    }

    private fun stopCloudObservers() {
        cloudObserversJob?.cancel()
        cloudObserversJob = null
        reportersJob?.cancel()
        reportersJob = null
        lastObservedUid = null
        hasReceivedLiveArticleSnapshot = false
        repository.clearSensitiveSessionCaches()
        _currentUserProfile.value = null
        _activeInAppNotification.value = null
        _inAppNotifications.value = emptyList()
        _unreadNotificationCount.value = 0
        _reportersList.value = emptyList()
        _watchTimeLogs.value = emptyList()
        _allUserStreaks.value = emptyList()
        _allComments.value = emptyList()
        _serverReporterLicenses.value = emptyMap()
        pendingLocalArticles.clear()
        locallyPublishedIdsThisSession.clear()
        com.example.util.DownloadHelper.resetDownloadState()
        _bookmarkedIds.value = repository.getLocalBookmarkedArticleIds("device_reader") - _deletedArticleIds.value
        _likedIds.value = repository.getLocalLikedArticleIds("device_reader") - _deletedArticleIds.value
        _currentUserStreak.value = repository.getCachedUserStreak(repository.getOrCreateDeviceStreakId())
        latestFirestoreArticles = emptyList()
        rebuildArticlesList()
    }

    private fun startCloudObservers(user: FirebaseUser) {
        cloudObserversJob?.cancel()
        reportersJob?.cancel()
        reportersJob = null
        // Account-switch isolation: wipe previous user's sensitive state before observing the new UID
        if ((lastObservedUid != null && lastObservedUid != user.uid) || _currentUserProfile.value?.id != user.uid) {
            if (lastObservedUid != null && lastObservedUid != user.uid) {
                repository.clearSensitiveSessionCaches()
            }
            _currentUserProfile.value = repository.getCachedUserProfileForSession()
            _activeInAppNotification.value = null
            _inAppNotifications.value = emptyList()
            _unreadNotificationCount.value = 0
            _reportersList.value = emptyList()
            _watchTimeLogs.value = emptyList()
            _allUserStreaks.value = emptyList()
            _allComments.value = emptyList()
            _serverReporterLicenses.value = emptyMap()
            pendingLocalArticles.clear()
            locallyPublishedIdsThisSession.clear()
            com.example.util.DownloadHelper.resetDownloadState()
        }
        lastObservedUid = user.uid
        hasReceivedLiveArticleSnapshot = false
        _isLoading.value = latestFirestoreArticles.isEmpty()
        val localDeleted = _deletedArticleIds.value + repository.getLocalDeletedArticleIds()
        val persistedHistory = repository.getNotificationHistory(user.uid)
            .filterNot { it.articleId in localDeleted }
        if (localDeleted.isNotEmpty()) {
            repository.saveNotificationHistoryOnly(user.uid, persistedHistory)
            try {
                com.example.util.AppNotificationHelper.cancelNewsNotifications(getApplication(), localDeleted)
            } catch (_: Exception) {}
        }
        refreshNotificationStatesFromHistory(user.uid, persistedHistory)
        cloudObserversJob = viewModelScope.launch {
            // Ensure Firebase Auth ID token is ready before attaching Firestore listeners/queries
            // so brand-new signups never hit a transient PERMISSION_DENIED token handoff race.
            try {
                user.getIdToken(false).await()
            } catch (_: Exception) {}

            launch(Dispatchers.IO) {
                try {
                    repository.seedInitialDataIfNeeded()
                } catch (_: Exception) {}
            }

            launch {
                repository.observeDeletedArticleIds()
                    .collect { deletedSet ->
                        _deletedArticleIds.value = deletedSet
                        pruneNotificationsForArticleIds(deletedSet)
                        rebuildArticlesList()
                    }
            }

            launch {
                repository.observeArticles()
                    .catch { e ->
                        Log.w("NewsViewModel", "Firestore observe offline or error: ${e.message}")
                        _isLoading.value = false
                        rebuildArticlesList()
                    }
                    .collect { list ->
                        latestFirestoreArticles = list
                        rebuildArticlesList()
                        processIncomingArticlesForNotifications(list)
                    }
            }

            launch {
                // Force a server-preferred fetch right after login so ALL previously published old feeds
                // appear immediately for newly signed-up or newly signed-in users without clobbering newer live edits.
                val firstPass = try {
                    repository.getArticlesFromServerOrNull()
                } catch (e: Exception) {
                    Log.w("NewsViewModel", "Initial server feed sync note: ${e.message}")
                    null
                }
                if (firstPass != null) {
                    val deletedNow = _deletedArticleIds.value
                    val liveFirstPass = firstPass.filterNot { it.id in deletedNow }
                    latestFirestoreArticles = if (latestFirestoreArticles.isEmpty()) {
                        liveFirstPass
                    } else {
                        (latestFirestoreArticles + liveFirstPass)
                            .filterNot { it.id in deletedNow }
                            .groupBy { it.id }
                            .map { (_, group) ->
                                group.maxByOrNull { it.updatedAt?.toDate()?.time ?: it.sortTimestamp } ?: group.first()
                            }
                            .sortedByDescending { it.sortTimestamp }
                    }
                    rebuildArticlesList()
                    processIncomingArticlesForNotifications(latestFirestoreArticles)
                } else {
                    // Brief follow-up retry in case Auth token propagation took a moment on cold signup
                    kotlinx.coroutines.delay(1500L)
                    val retryPass = try {
                        repository.getArticlesFromServerOrNull()
                    } catch (_: Exception) {
                        null
                    }
                    if (retryPass != null) {
                        val deletedNow = _deletedArticleIds.value
                        val liveRetryPass = retryPass.filterNot { it.id in deletedNow }
                        latestFirestoreArticles = if (latestFirestoreArticles.isEmpty()) {
                            liveRetryPass
                        } else {
                            (latestFirestoreArticles + liveRetryPass)
                                .filterNot { it.id in deletedNow }
                                .groupBy { it.id }
                                .map { (_, group) ->
                                    group.maxByOrNull { it.updatedAt?.toDate()?.time ?: it.sortTimestamp } ?: group.first()
                                }
                                .sortedByDescending { it.sortTimestamp }
                        }
                        rebuildArticlesList()
                        processIncomingArticlesForNotifications(latestFirestoreArticles)
                    } else {
                        _isLoading.value = false
                    }
                }
            }

            launch {
                var prevSuspended: Boolean? = null
                repository.observeAppConfig()
                    .collect { config ->
                        val wasSuspended = prevSuspended
                        _appConfig.value = config
                        com.example.util.CustomFontManager.setGlobalFontName(config.defaultFontFamily)
                        prevSuspended = config.isAppSuspended

                        recomputeEffectiveUpdateConfigAndNotify()
                        if (hasConfiguredGitHubReleaseSource()) {
                            checkForGitHubUpdates(force = false)
                        }

                        if (wasSuspended != null && !wasSuspended && config.isAppSuspended) {
                            com.example.util.AppNotificationHelper.showSuspensionNotification(
                                getApplication(),
                                true,
                                config.suspensionMessage
                            )
                        } else if (wasSuspended != null && wasSuspended && !config.isAppSuspended) {
                            com.example.util.AppNotificationHelper.showSuspensionNotification(
                                getApplication(),
                                false,
                                ""
                            )
                        }
                    }
            }
            launch {
                repository.observeCustomFonts()
                    .collect { fonts ->
                        _customFonts.value = fonts
                        withContext(Dispatchers.IO) {
                            com.example.util.CustomFontManager.materializeAndRegisterFonts(getApplication(), fonts)
                        }
                    }
            }

            if (repository.isUserAdmin(user.email)) {
                launch {
                    repository.observeReporterLicenses()
                        .collect { licenses ->
                            _serverReporterLicenses.value = licenses
                        }
                }
            }

            launch {
                repository.observeComments()
                    .collect { list ->
                        _allComments.value = list
                    }
            }

            launch {
                repository.observeWatchTimeLogs()
                    .collect { logs ->
                        _watchTimeLogs.value = logs
                    }
            }

            refreshWatchTimeLogs()

            launch {
                repository.observeAllUserStreaks()
                    .collect { streaks ->
                        _allUserStreaks.value = streaks
                        val myKey = getCurrentStreakUserKey()
                        streaks.find { it.id == myKey || it.userId == myKey }?.let { cloudMine ->
                            val localMine = _currentUserStreak.value
                            if (localMine == null || cloudMine.lastActiveMillis >= localMine.lastActiveMillis) {
                                _currentUserStreak.value = cloudMine
                                repository.saveCachedUserStreak(myKey, cloudMine)
                            }
                        }
                    }
            }

            refreshUserStreaks()
            // Sync authoritative role/invite/license first, then listen live for Admin role/license changes
            launch {
                val loaded = loadUserProfileAndAwait(user)
                if (loaded != null) {
                    repository.observeUserProfile(user).collect { liveProfile ->
                        if (liveProfile != null && liveProfile.id == user.uid) {
                            _currentUserProfile.value = liveProfile
                        }
                    }
                }
            }
        }
    }

    fun setThemeMode(mode: String) {
        val persisted = repository.saveThemeMode(mode)
        _themeMode.value = persisted
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setSelectedCategory(category: String) {
        _selectedCategory.value = category
    }

    fun setSelectedLanguage(language: String) {
        _selectedLanguage.value = language
    }

    fun toggleBookmark(articleId: String) {
        if (articleId.isBlank()) return
        val userKey = getCurrentLikeUserKey()
        val current = _bookmarkedIds.value.toMutableSet()
        if (current.contains(articleId)) {
            current.remove(articleId)
        } else {
            current.add(articleId)
        }
        _bookmarkedIds.value = current
        repository.saveLocalBookmarkedArticleIds(userKey, current)
    }

    fun recordArticleView(articleId: String) {
        if (articleId.isBlank()) return
        val existing = _articles.value.find { it.id == articleId }
        // Optimistic UI update
        latestFirestoreArticles = latestFirestoreArticles.map {
            if (it.id == articleId) it.copy(viewsCount = it.viewsCount + 1L) else it
        }
        pendingLocalArticles[articleId]?.let {
            pendingLocalArticles[articleId] = it.copy(viewsCount = it.viewsCount + 1L)
        }
        if (existing != null && latestFirestoreArticles.none { it.id == articleId }) {
            val updated = existing.copy(viewsCount = existing.viewsCount + 1L)
            latestFirestoreArticles = listOf(updated) + latestFirestoreArticles
        }
        rebuildArticlesList()

        viewModelScope.launch {
            repository.recordArticleView(articleId, existing)
        }
        recordDailyActivity(incrementStoryRead = true)
    }

    fun dismissStreakBanner() {
        _streakMilestoneBanner.value = null
    }

    fun refreshUserStreaks() {
        viewModelScope.launch {
            try {
                val fresh = repository.getAllUserStreaksOnce()
                if (fresh.isNotEmpty()) {
                    _allUserStreaks.value = (fresh + _allUserStreaks.value)
                        .distinctBy { it.id }
                }
            } catch (_: Exception) {}
        }
    }

    fun recordDailyActivity(incrementStoryRead: Boolean = false) {
        viewModelScope.launch {
            try {
                val authUser = Firebase.auth.currentUser
                val profile = _currentUserProfile.value
                val key = getCurrentStreakUserKey()
                val resolvedName = profile?.displayName?.takeIf { it.isNotBlank() }
                    ?: authUser?.displayName?.takeIf { it.isNotBlank() }
                    ?: authUser?.email?.substringBefore("@")?.takeIf { it.isNotBlank() }
                    ?: "Citizen Reader"
                val resolvedEmail = authUser?.email.orEmpty().ifBlank { profile?.email.orEmpty() }
                val resolvedRole = when {
                    repository.isUserAdmin(resolvedEmail) -> UserRole.ADMIN.name
                    profile != null && profile.role.isNotBlank() -> profile.role
                    else -> UserRole.READER.name
                }
                val result = repository.recordDailyStreakCheckIn(
                    userKey = key,
                    userName = resolvedName,
                    userEmail = resolvedEmail,
                    role = resolvedRole,
                    incrementStoryRead = incrementStoryRead
                )
                _currentUserStreak.value = result.streak
                val currentList = _allUserStreaks.value.toMutableList()
                currentList.removeAll { it.id == result.streak.id }
                currentList.add(0, result.streak)
                _allUserStreaks.value = currentList

                if (result.unlockedNewDay) {
                    val days = result.streak.currentStreakDays
                    _streakMilestoneBanner.value = if (days <= 1) {
                        "🔥 Day 1 Active Streak Started! Open CityVoice daily to build your streak."
                    } else {
                        "🔥 $days-Day Active Streak! Keep opening CityVoice daily to climb the leaderboard."
                    }
                }
            } catch (e: Exception) {
                Log.w("NewsViewModel", "Streak check-in note: ${e.message}")
            }
        }
    }

    fun toggleLike(articleId: String, articleTitle: String = "News Article"): Boolean {
        val userKey = getCurrentLikeUserKey()
        val current = _likedIds.value.toMutableSet()
        val isNowLiked = !current.contains(articleId)
        if (isNowLiked) {
            current.add(articleId)
        } else {
            current.remove(articleId)
        }
        _likedIds.value = current
        repository.saveLocalLikedArticleIds(userKey, current)

        val existing = _articles.value.find { it.id == articleId }
        val delta = if (isNowLiked) 1L else -1L
        latestFirestoreArticles = latestFirestoreArticles.map {
            if (it.id == articleId) {
                val updatedLikedBy = if (isNowLiked) (it.likedBy + userKey).distinct() else it.likedBy.filterNot { k -> k == userKey }
                it.copy(
                    likesCount = (it.likesCount + delta).coerceAtLeast(0L),
                    likedBy = updatedLikedBy
                )
            } else it
        }
        pendingLocalArticles[articleId]?.let {
            val updatedLikedBy = if (isNowLiked) (it.likedBy + userKey).distinct() else it.likedBy.filterNot { k -> k == userKey }
            pendingLocalArticles[articleId] = it.copy(
                likesCount = (it.likesCount + delta).coerceAtLeast(0L),
                likedBy = updatedLikedBy
            )
        }
        if (existing != null && latestFirestoreArticles.none { it.id == articleId }) {
            val updatedLikedBy = if (isNowLiked) (existing.likedBy + userKey).distinct() else existing.likedBy.filterNot { k -> k == userKey }
            latestFirestoreArticles = listOf(
                existing.copy(
                    likesCount = (existing.likesCount + delta).coerceAtLeast(0L),
                    likedBy = updatedLikedBy
                )
            ) + latestFirestoreArticles
        }
        rebuildArticlesList()

        viewModelScope.launch {
            repository.toggleArticleLike(articleId, isNowLiked, userKey, existing)
        }
        return isNowLiked
    }

    fun refreshWatchTimeLogs() {
        viewModelScope.launch {
            try {
                val fresh = repository.getWatchTimeLogsOnce()
                if (fresh.isNotEmpty()) {
                    _watchTimeLogs.value = (fresh + _watchTimeLogs.value)
                        .distinctBy { it.id }
                        .sortedByDescending { it.effectiveTimestampMillis }
                }
            } catch (_: Exception) {}
        }
    }

    fun recordWatchTime(article: NewsArticle, durationSeconds: Long) {
        if (article.id.isBlank() || durationSeconds < 2L) return
        val nowMillis = System.currentTimeMillis()
        val authUser = Firebase.auth.currentUser
        val profile = _currentUserProfile.value
        val resolvedName = profile?.displayName?.takeIf { it.isNotBlank() }
            ?: authUser?.displayName?.takeIf { it.isNotBlank() }
            ?: authUser?.email?.substringBefore("@")?.takeIf { it.isNotBlank() }
            ?: "Citizen Reader"
        val resolvedEmail = authUser?.email.orEmpty().ifBlank { profile?.email.orEmpty() }
        val entry = com.example.model.WatchTimeEntry(
            id = "watch_${nowMillis}_${article.id.take(12)}",
            articleId = article.id,
            articleTitle = article.title,
            authorName = article.authorName,
            category = article.category,
            userId = authUser?.uid ?: profile?.id.orEmpty(),
            userName = resolvedName,
            userEmail = resolvedEmail,
            durationSeconds = durationSeconds,
            recordedAtMillis = nowMillis
        )
        _watchTimeLogs.value = (listOf(entry) + _watchTimeLogs.value)
            .distinctBy { it.id }
            .sortedByDescending { it.effectiveTimestampMillis }

        latestFirestoreArticles = latestFirestoreArticles.map {
            if (it.id == article.id) {
                it.copy(
                    totalWatchTimeSeconds = it.totalWatchTimeSeconds + durationSeconds,
                    watchSessionsCount = it.watchSessionsCount + 1L
                )
            } else it
        }
        rebuildArticlesList()

        viewModelScope.launch {
            repository.recordWatchTime(entry, article)
        }
    }

    fun resolveGitHubReleaseTarget(): Pair<String, String>? {
        val buildRepo = com.example.BuildConfig.GITHUB_RELEASE_REPO.trim()
        if (buildRepo.isNotBlank()) {
            val parsed = com.example.util.GitHubReleaseService.parseOwnerAndRepo(buildRepo)
            if (parsed != null) return parsed
        }
        val cfg = _appConfig.value
        if (cfg.githubReleasesEnabled && cfg.hasGitHubReleaseConfig) {
            return cfg.githubRepoOwner.trim() to cfg.githubRepoName.trim()
        }
        return null
    }

    fun hasConfiguredGitHubReleaseSource(): Boolean = resolveGitHubReleaseTarget() != null

    fun resolveGitHubPagesUrl(): String =
        com.example.util.GitHubReleaseService.buildGitHubPagesUrl(resolveGitHubReleaseTarget())

    fun resolveDirectInviteDownloadUrl(): String =
        resolveGitHubPagesUrl().ifBlank {
            com.example.util.GitHubReleaseService.buildDirectInviteApkUrl(
                latestRelease = _githubLatestRelease.value,
                effectiveConfig = _effectiveUpdateConfig.value,
                repoTarget = resolveGitHubReleaseTarget()
            )
        }

    fun currentUpdateRoleKey(profile: UserProfile? = _currentUserProfile.value): String {
        val currentEmail = profile?.email?.ifBlank { Firebase.auth.currentUser?.email.orEmpty() }
            ?: Firebase.auth.currentUser?.email.orEmpty()
        return when {
            (profile != null && (profile.isSuperAdmin || profile.isAdmin)) ||
                repository.isUserAdmin(currentEmail) -> com.example.util.GitHubReleaseService.ROLE_KEY_SUPER_ADMIN
            profile != null && profile.isReporter && profile.isActive && !profile.isLicenseExpired ->
                com.example.util.GitHubReleaseService.ROLE_KEY_REPORTER
            else -> com.example.util.GitHubReleaseService.ROLE_KEY_READER
        }
    }

    private fun recomputeEffectiveUpdateConfigAndNotify() {
        val rawConfig = _appConfig.value
        val buildRepo = com.example.util.GitHubReleaseService.parseOwnerAndRepo(
            com.example.BuildConfig.GITHUB_RELEASE_REPO
        )
        val effectiveBase = if (buildRepo != null) {
            rawConfig.copy(
                githubRepoOwner = buildRepo.first,
                githubRepoName = buildRepo.second,
                githubReleasesEnabled = true,
                githubAutoCheckEnabled = true
            )
        } else {
            rawConfig
        }

        val roleKey = currentUpdateRoleKey()
        val eligibleRelease = _githubLatestRelease.value?.takeIf { rel ->
            com.example.util.GitHubReleaseService.isReleaseVisibleToRole(
                audienceChannel = rel.audienceChannel,
                isPrerelease = rel.isPrerelease,
                roleKey = roleKey
            )
        }

        val merged = com.example.util.GitHubReleaseService.mergeWithAppConfig(
            baseConfig = effectiveBase,
            githubRelease = eligibleRelease,
            currentVersionName = com.example.BuildConfig.VERSION_NAME,
            currentVersionCode = com.example.BuildConfig.VERSION_CODE
        )
        _effectiveUpdateConfig.value = merged

        if (merged.isUpdateReadyForUser(com.example.BuildConfig.VERSION_NAME, com.example.BuildConfig.VERSION_CODE)) {
            val identityKey = merged.updateIdentityKey()
            val lastNotifiedKey = updateNotifPrefs.getString("last_notified_update_key", "").orEmpty()
            if (identityKey != lastNotifiedKey) {
                val versionLabel = buildString {
                    append("v").append(merged.latestVersion)
                    if (merged.latestVersionCode > 0) append(" (Build ${merged.latestVersionCode})")
                }
                val sourceHint = when (eligibleRelease?.audienceChannel) {
                    com.example.util.GitHubReleaseService.CHANNEL_SUPER_ADMIN -> "Super Admin Test Release"
                    com.example.util.GitHubReleaseService.CHANNEL_REPORTERS -> "Reporter Beta Release"
                    else -> if (merged.isGitHubUpdateSource) "New Live Release" else "Official Release"
                }
                val posted = com.example.util.AppNotificationHelper.showAppUpdateNotification(
                    context = getApplication(),
                    title = merged.updateTitle.ifBlank { "🚀 ${merged.appName} $versionLabel Ready" },
                    message = "$sourceHint $versionLabel is live! Tap to download & install the updated APK.",
                    versionLabel = versionLabel,
                    autoStartInstallOnTap = true
                )
                if (posted) {
                    updateNotifPrefs.edit().putString("last_notified_update_key", identityKey).apply()
                }
            }
        }
    }

    fun retryUpdateNotificationIfReady() {
        recomputeEffectiveUpdateConfigAndNotify()
    }

    fun checkForGitHubUpdates(
        force: Boolean = true,
        ownerOverride: String = "",
        repoOverride: String = "",
        includePrereleasesOverride: Boolean? = null,
        onComplete: ((Result<com.example.util.GitHubReleaseInfo>) -> Unit)? = null
    ) {
        val cfg = _appConfig.value
        val resolved = resolveGitHubReleaseTarget()
        val targetOwner = ownerOverride.trim().ifBlank { resolved?.first.orEmpty() }
        val targetRepo = repoOverride.trim().ifBlank { resolved?.second.orEmpty() }
        val roleKey = currentUpdateRoleKey()
        val includePre = includePrereleasesOverride
            ?: (cfg.githubIncludePrereleases ||
                roleKey == com.example.util.GitHubReleaseService.ROLE_KEY_SUPER_ADMIN ||
                roleKey == com.example.util.GitHubReleaseService.ROLE_KEY_REPORTER)

        if (targetOwner.isBlank() || targetRepo.isBlank()) {
            val err = IllegalStateException("Automatic GitHub release repository is not linked in this build.")
            if (force) {
                _githubCheckState.value = GitHubReleaseCheckState.Error(err.message ?: "Missing GitHub repository")
            }
            onComplete?.invoke(Result.failure(err))
            return
        }

        val now = System.currentTimeMillis()
        val roleChanged = roleKey != lastGitHubCheckRoleKey
        if (!force && !roleChanged && (now - lastGitHubCheckAtMillis) < 30_000L && _githubLatestRelease.value != null) {
            return
        }
        lastGitHubCheckAtMillis = now
        lastGitHubCheckRoleKey = roleKey
        val requestSeq = githubCheckRequestSeq.incrementAndGet()

        viewModelScope.launch {
            _githubCheckState.value = GitHubReleaseCheckState.Checking
            val result = com.example.util.GitHubReleaseService.fetchLatestRelease(
                owner = targetOwner,
                repo = targetRepo,
                includePrereleases = includePre,
                targetRoleKey = roleKey
            )
            // Ignore stale in-flight responses if a newer role/manual check superseded this one
            if (requestSeq != githubCheckRequestSeq.get()) {
                return@launch
            }
            result.fold(
                onSuccess = { release ->
                    val activeRoleNow = currentUpdateRoleKey()
                    if (!com.example.util.GitHubReleaseService.isReleaseVisibleToRole(
                            audienceChannel = release.audienceChannel,
                            isPrerelease = release.isPrerelease,
                            roleKey = activeRoleNow
                        )
                    ) {
                        recomputeEffectiveUpdateConfigAndNotify()
                        onComplete?.invoke(Result.success(release))
                        return@fold
                    }
                    _githubLatestRelease.value = release
                    val isNewer = com.example.util.GitHubReleaseService.isReleaseNewerThan(
                        candidateVersionName = release.versionName,
                        candidateVersionCode = release.versionCode,
                        installedVersionName = com.example.BuildConfig.VERSION_NAME,
                        installedVersionCode = com.example.BuildConfig.VERSION_CODE
                    )
                    _githubCheckState.value = if (isNewer) {
                        GitHubReleaseCheckState.UpdateAvailable(release)
                    } else {
                        GitHubReleaseCheckState.UpToDate(release)
                    }
                    recomputeEffectiveUpdateConfigAndNotify()
                    onComplete?.invoke(Result.success(release))
                },
                onFailure = { error ->
                    _githubCheckState.value = GitHubReleaseCheckState.Error(
                        error.localizedMessage ?: "Failed to check GitHub Releases."
                    )
                    onComplete?.invoke(Result.failure(error))
                }
            )
        }
    }

    fun logAppIntegrityWarning(report: com.example.util.AppIntegrityReport) {
        if (report.isHealthy) return
        viewModelScope.launch {
            repository.logSecurityAuditEvent(
                action = "INTEGRITY_CHECK_FAILED",
                targetId = report.packageName.take(128),
                details = report.failureSummary.take(300)
            )
        }
    }

    fun updateAppConfig(config: AppConfig, onSuccess: () -> Unit = {}, onError: (String) -> Unit = {}) {
        val previous = _appConfig.value
        _appConfig.value = config
        com.example.util.CustomFontManager.setGlobalFontName(config.defaultFontFamily)
        recomputeEffectiveUpdateConfigAndNotify()
        viewModelScope.launch {
            try {
                val saved = repository.updateAppConfig(config)
                _appConfig.value = saved
                com.example.util.CustomFontManager.setGlobalFontName(saved.defaultFontFamily)
                recomputeEffectiveUpdateConfigAndNotify()
                onSuccess()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // Roll back optimistic local state so UI reflects true server state
                _appConfig.value = previous
                com.example.util.CustomFontManager.setGlobalFontName(previous.defaultFontFamily)
                recomputeEffectiveUpdateConfigAndNotify()
                onError(e.localizedMessage ?: "Failed to save settings")
            }
        }
    }

    fun setAppSuspended(
        suspended: Boolean,
        suspensionMessage: String,
        onSuccess: (AppConfig) -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        val previous = _appConfig.value
        val optimistic = previous.copy(
            isAppSuspended = suspended,
            suspensionMessage = suspensionMessage.trim()
        )
        _appConfig.value = optimistic
        recomputeEffectiveUpdateConfigAndNotify()
        viewModelScope.launch {
            try {
                val saved = repository.setAppSuspended(
                    currentConfig = previous,
                    suspended = suspended,
                    suspensionMessage = suspensionMessage
                )
                _appConfig.value = saved
                recomputeEffectiveUpdateConfigAndNotify()
                onSuccess(saved)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _appConfig.value = previous
                recomputeEffectiveUpdateConfigAndNotify()
                onError(e.localizedMessage ?: "Failed to update app suspension status")
            }
        }
    }

    fun refreshArticles() {
        viewModelScope.launch {
            try {
                val freshDeleted = repository.getDeletedArticleIdsOnce()
                if (freshDeleted.isNotEmpty()) {
                    val mergedDeleted = _deletedArticleIds.value + freshDeleted
                    if (mergedDeleted != _deletedArticleIds.value) {
                        _deletedArticleIds.value = mergedDeleted
                        pruneNotificationsForArticleIds(mergedDeleted)
                    }
                }
                val freshServer = repository.getArticlesFromServerOrNull()
                if (freshServer != null) {
                    // Authoritative server replace removes any deleted/ghost entries cleanly
                    latestFirestoreArticles = freshServer
                    rebuildArticlesList()
                } else {
                    val fallback = repository.getArticlesOnce(preferServer = false)
                    if (fallback.isNotEmpty()) {
                        latestFirestoreArticles = fallback
                        rebuildArticlesList()
                    }
                }
                val freshFonts = repository.getCustomFontsOnce()
                if (freshFonts != _customFonts.value) {
                    _customFonts.value = freshFonts
                    withContext(Dispatchers.IO) {
                        com.example.util.CustomFontManager.materializeAndRegisterFonts(getApplication(), freshFonts)
                    }
                }
            } catch (e: Exception) {
                Log.w("NewsViewModel", "Manual refresh notice: ${e.message}")
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun addArticle(article: NewsArticle, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            val nowMillis = System.currentTimeMillis()
            val nowTimestamp = com.google.firebase.Timestamp.now()
            val currentUid = Firebase.auth.currentUser?.uid.orEmpty()
            val resolvedAuthor = article.authorName.ifBlank {
                _currentUserProfile.value?.displayName?.ifBlank { null }
                    ?: Firebase.auth.currentUser?.displayName?.ifBlank { null }
                    ?: "CityVoice Reporter"
            }
            val normalizedYoutube = if (article.youtubeUrl.isNotBlank()) {
                com.example.util.SecurityHelper.normalizeHttpsYoutubeUrl(article.youtubeUrl) ?: article.youtubeUrl.trim()
            } else ""
            val articleWithId = article.copy(
                id = if (article.id.isBlank()) "article_${nowMillis}" else article.id,
                authorName = resolvedAuthor,
                authorId = currentUid,
                youtubeUrl = normalizedYoutube,
                youtubeThumbnailUrl = if (normalizedYoutube.isNotBlank()) NewsArticle.extractYouTubeThumbnail(normalizedYoutube) else "",
                clientTimestampMillis = if (article.clientTimestampMillis > 0L) article.clientTimestampMillis else nowMillis,
                createdAt = article.createdAt ?: nowTimestamp,
                updatedAt = nowTimestamp
            )
            // Keep ONLY in pending buffer until cloud confirms so failed writes roll back cleanly with zero ghosts
            locallyPublishedIdsThisSession.add(articleWithId.id)
            pendingLocalArticles[articleWithId.id] = articleWithId
            rebuildArticlesList()

            try {
                repository.addArticle(articleWithId)
                refreshArticles()
                try {
                    com.example.util.AppNotificationHelper.showNewsNotification(
                        context = getApplication(),
                        title = "📰 News Published: ${articleWithId.title}",
                        message = articleWithId.summary.ifBlank { articleWithId.content.take(120) },
                        articleId = articleWithId.id
                    )
                } catch (_: Exception) {}
                onSuccess()
            } catch (e: Exception) {
                Log.e("NewsViewModel", "Remote Firestore sync error", e)
                pendingLocalArticles.remove(articleWithId.id)
                locallyPublishedIdsThisSession.remove(articleWithId.id)
                latestFirestoreArticles = latestFirestoreArticles.filterNot { it.id == articleWithId.id }
                rebuildArticlesList()
                onError(e.localizedMessage ?: "Failed to broadcast news to all apps. Check network/authorization.")
            }
        }
    }

    fun updateArticle(article: NewsArticle, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            val previousArticles = _articles.value
            val previousLatest = latestFirestoreArticles
            val normalizedYoutube = if (article.youtubeUrl.isNotBlank()) {
                com.example.util.SecurityHelper.normalizeHttpsYoutubeUrl(article.youtubeUrl) ?: article.youtubeUrl.trim()
            } else ""
            val updatedArticle = article.copy(
                youtubeUrl = normalizedYoutube,
                youtubeThumbnailUrl = if (normalizedYoutube.isNotBlank()) NewsArticle.extractYouTubeThumbnail(normalizedYoutube) else "",
                updatedAt = com.google.firebase.Timestamp.now()
            )
            if (updatedArticle.id.isNotBlank()) {
                val existedInCloud = latestFirestoreArticles.any { it.id == updatedArticle.id }
                latestFirestoreArticles = if (existedInCloud) {
                    latestFirestoreArticles.map { if (it.id == updatedArticle.id) updatedArticle else it }
                } else {
                    listOf(updatedArticle) + latestFirestoreArticles
                }
                rebuildArticlesList()
            }
            try {
                repository.updateArticle(updatedArticle)
                refreshArticles()
                onSuccess()
            } catch (e: Exception) {
                Log.e("NewsViewModel", "Remote update failed: ${e.message}", e)
                pendingLocalArticles.remove(updatedArticle.id)
                latestFirestoreArticles = previousLatest
                _articles.value = previousArticles
                rebuildArticlesList()
                onError(e.localizedMessage ?: "Failed to update news report. Check network/authorization.")
            }
        }
    }

    fun deleteArticle(articleId: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            val previousDeleted = _deletedArticleIds.value
            val previousLatest = latestFirestoreArticles
            val updated = previousDeleted.toMutableSet()
            updated.add(articleId)
            _deletedArticleIds.value = updated

            pendingLocalArticles.remove(articleId)
            latestFirestoreArticles = latestFirestoreArticles.filterNot { it.id == articleId }
            val currentList = _articles.value.toMutableList()
            currentList.removeAll { it.id == articleId }
            _articles.value = currentList
            pruneNotificationsForArticleIds(setOf(articleId))

            try {
                repository.deleteArticle(articleId)
                pruneNotificationsForArticleIds(setOf(articleId))
                rebuildArticlesList()
                onSuccess()
            } catch (e: Exception) {
                Log.e("NewsViewModel", "Remote delete failed: ${e.message}", e)
                _deletedArticleIds.value = previousDeleted
                latestFirestoreArticles = previousLatest
                rebuildArticlesList()
                onError(e.localizedMessage ?: "Failed to delete news report. Check authorization.")
            }
        }
    }

    fun verifySecretPin(pin: String): Boolean {
        val currentSecret = _appConfig.value.secretPin.ifBlank { "7676" }
        return com.example.util.SecurityHelper.verifyGatewayPin(pin, currentSecret) is com.example.util.PinVerifyResult.Success
    }

    fun logSecurityAuditEvent(action: String, targetId: String = "", details: String = "") {
        viewModelScope.launch(Dispatchers.IO) {
            repository.logSecurityAuditEvent(action, targetId, details)
        }
    }

    fun startObservingReporters() {
        reportersJob?.cancel()
        reportersJob = viewModelScope.launch {
            repository.observeReporters()
                .collect { list ->
                    _reportersList.value = list
                }
        }
    }

    fun refreshReporters() {
        viewModelScope.launch {
            try {
                val list = repository.getReportersOnce()
                _reportersList.value = list
            } catch (e: Exception) {
                Log.e("NewsViewModel", "Error refreshing reporters", e)
            }
        }
        startObservingReporters()
    }

    suspend fun verifyAndLoadEditorialProfile(user: FirebaseUser): Result<UserProfile> {
        val deleted = _deletedArticleIds.value
        val userKey = user.uid.takeIf { it.isNotBlank() } ?: "device_reader"
        _likedIds.value = repository.getLocalLikedArticleIds(userKey) - deleted
        _bookmarkedIds.value = repository.getLocalBookmarkedArticleIds(userKey) - deleted
        return try {
            val profile = repository.getOrCreateUserProfile(user)
            _currentUserProfile.value = profile
            if (user.isEmailVerified && repository.isUserAdmin(user.email)) {
                refreshReporters()
            }
            recordDailyActivity(incrementStoryRead = false)
            Result.success(profile)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("NewsViewModel", "Editorial profile verification error", e)
            if (user.isEmailVerified && repository.isUserAdmin(user.email)) {
                val fallbackAdmin = UserProfile(
                    id = user.uid,
                    email = user.email ?: "",
                    displayName = user.displayName ?: "Administrator",
                    role = UserRole.ADMIN.name,
                    photoUrl = user.photoUrl?.toString().orEmpty(),
                    isActive = true,
                    status = "ACTIVE"
                )
                _currentUserProfile.value = fallbackAdmin
                refreshReporters()
                Result.success(fallbackAdmin)
            } else {
                Result.failure(e)
            }
        }
    }

    private suspend fun loadUserProfileAndAwait(user: FirebaseUser): UserProfile? {
        val deleted = _deletedArticleIds.value
        val userKey = user.uid.takeIf { it.isNotBlank() } ?: "device_reader"
        _likedIds.value = repository.getLocalLikedArticleIds(userKey) - deleted
        _bookmarkedIds.value = repository.getLocalBookmarkedArticleIds(userKey) - deleted
        return try {
            val profile = repository.getOrCreateUserProfile(user)
            _currentUserProfile.value = profile
            if (user.isEmailVerified && repository.isUserAdmin(user.email)) {
                refreshReporters()
            }
            recordDailyActivity(incrementStoryRead = false)
            profile
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: SecurityException) {
            _errorMessage.value = e.message
            _currentUserProfile.value = null
            null
        } catch (e: Exception) {
            Log.e("NewsViewModel", "Error loading profile", e)
            val existingForUser = _currentUserProfile.value?.takeIf { it.id == user.uid }
            val fallback = when {
                user.isEmailVerified && repository.isUserAdmin(user.email) -> UserProfile(
                    id = user.uid,
                    email = user.email ?: "",
                    displayName = user.displayName ?: "Administrator",
                    role = UserRole.ADMIN.name,
                    photoUrl = user.photoUrl?.toString().orEmpty(),
                    isActive = true,
                    status = "ACTIVE"
                )
                existingForUser != null -> existingForUser
                else -> UserProfile(
                    id = user.uid,
                    email = user.email ?: "",
                    displayName = user.displayName ?: "Citizen Reader",
                    role = UserRole.READER.name,
                    photoUrl = user.photoUrl?.toString().orEmpty(),
                    isActive = true,
                    status = "ACTIVE"
                )
            }
            _currentUserProfile.value = fallback
            recordDailyActivity(incrementStoryRead = false)
            fallback
        }
    }

    fun loadUserProfile(user: FirebaseUser?) {
        val deleted = _deletedArticleIds.value
        if (user == null) {
            repository.clearCachedUserProfile()
            _currentUserProfile.value = null
            _bookmarkedIds.value = repository.getLocalBookmarkedArticleIds("device_reader") - deleted
            _likedIds.value = repository.getLocalLikedArticleIds("device_reader") - deleted
            _currentUserStreak.value = repository.getCachedUserStreak(repository.getOrCreateDeviceStreakId())
            return
        }
        viewModelScope.launch {
            loadUserProfileAndAwait(user)
        }
    }

    fun updateUserProfile(profile: UserProfile, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                repository.updateUserProfile(profile)
                _currentUserProfile.value = profile
                onSuccess()
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "Failed to update profile")
            }
        }
    }

    fun updateReporterStatus(userId: String, isActive: Boolean, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                _reportersList.value = _reportersList.value.map {
                    if (it.id == userId) {
                        val nextStatus = when {
                            !isActive -> "BLOCKED"
                            it.isInvited -> "INVITED"
                            else -> "ACTIVE"
                        }
                        it.copy(isActive = isActive, status = nextStatus)
                    } else it
                }
                repository.updateReporterStatus(userId, isActive)
                onSuccess()
                refreshReporters()
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "Failed to update status")
            }
        }
    }

    // Alias for toggleReporterStatus used in AdminReportsScreen
    fun toggleReporterStatus(userId: String, isActive: Boolean, onSuccess: () -> Unit, onError: (String) -> Unit) {
        updateReporterStatus(userId, isActive, onSuccess, onError)
    }

    fun renewReporterLicense(userId: String, days: Int, reporterEmail: String = "", onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                val safeDays = days.coerceAtLeast(0)
                val isExpired = safeDays <= 0
                val cleanEmail = reporterEmail.trim().lowercase()

                // Optimistically update ONLY the matching reporter entry in place (never create duplicates)
                _reportersList.value = _reportersList.value.map { profile ->
                    val isTarget = profile.id == userId ||
                        (cleanEmail.isNotBlank() && profile.email.trim().lowercase() == cleanEmail)
                    if (isTarget) {
                        val wasInvited = profile.isInvited || profile.id.startsWith("invite_")
                        val nextStatus = when {
                            isExpired -> "EXPIRED"
                            wasInvited -> "INVITED"
                            else -> "ACTIVE"
                        }
                        val nextExpiry = when {
                            isExpired -> System.currentTimeMillis() - 1000L
                            wasInvited -> 0L
                            else -> System.currentTimeMillis() + (safeDays.toLong() * 24L * 60L * 60L * 1000L)
                        }
                        profile.copy(
                            licenseDays = safeDays,
                            licenseExpiresAtMillis = nextExpiry,
                            isActive = !isExpired,
                            status = nextStatus
                        )
                    } else {
                        profile
                    }
                }

                repository.renewReporterLicense(userId, safeDays, reporterEmail)
                onSuccess()
                refreshReporters()
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "Failed to renew license")
                refreshReporters()
            }
        }
    }

    fun deleteReporter(userId: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                _reportersList.value = _reportersList.value.filterNot { it.id == userId }
                repository.deleteReporter(userId)
                onSuccess()
                refreshReporters()
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "Failed to delete reporter")
                refreshReporters()
            }
        }
    }

    fun updateReporterRole(userId: String, newRole: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                _reportersList.value = _reportersList.value.map {
                    if (it.id == userId) it.copy(role = newRole) else it
                }
                repository.updateReporterRole(userId, newRole)
                onSuccess()
                refreshReporters()
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "Failed to update reporter role")
            }
        }
    }

    fun inviteReporter(email: String, role: String, displayName: String, validityDays: Int = 30, onSuccess: (UserProfile) -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                val profile = repository.inviteReporter(email, role, displayName, validityDays)
                val cleanEmail = profile.email.trim().lowercase()
                val withoutDup = _reportersList.value.filterNot {
                    it.id == profile.id || (cleanEmail.isNotBlank() && it.email.trim().lowercase() == cleanEmail)
                }
                _reportersList.value = listOf(profile) + withoutDup
                onSuccess(profile)
                refreshReporters()
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "Failed to invite reporter")
            }
        }
    }

    fun addComment(
        articleId: String,
        articleTitle: String,
        commentText: String,
        userName: String = "",
        onSuccess: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                val profile = _currentUserProfile.value
                val authUser = Firebase.auth.currentUser
                val effectiveName = if (userName.isNotBlank() && userName != "Local Resident") {
                    userName
                } else {
                    profile?.displayName?.takeIf { it.isNotBlank() }
                        ?: authUser?.displayName?.takeIf { it.isNotBlank() }
                        ?: authUser?.email?.substringBefore("@")?.takeIf { it.isNotBlank() }
                        ?: "Citizen Reader"
                }
                repository.addComment(articleId, articleTitle, commentText, effectiveName)
                onSuccess()
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "Failed to post comment")
            }
        }
    }

    fun deleteComment(commentId: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                repository.deleteComment(commentId)
                onSuccess()
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "Failed to delete comment")
            }
        }
    }

    fun uploadImage(context: Context, uri: Uri, onSuccess: (String) -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                val url = repository.uploadImage(context, uri)
                onSuccess(url)
            } catch (t: Throwable) {
                Log.e("NewsViewModel", "Image processing fallback", t)
                onError(t.localizedMessage ?: "Failed to save image")
            }
        }
    }

    fun uploadCustomFont(
        context: Context,
        uri: Uri,
        displayName: String = "",
        onSuccess: (com.example.model.CustomFontItem) -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                val saved = repository.uploadCustomFont(context, uri, displayName)
                val updatedList = (listOf(saved) + _customFonts.value.filterNot { it.id == saved.id })
                _customFonts.value = updatedList
                withContext(Dispatchers.IO) {
                    com.example.util.CustomFontManager.materializeAndRegisterFonts(getApplication(), updatedList)
                }
                onSuccess(saved)
            } catch (t: Throwable) {
                Log.e("NewsViewModel", "Custom font upload failed", t)
                onError(t.localizedMessage ?: "Failed to upload custom font")
            }
        }
    }

    fun deleteCustomFont(
        fontItem: com.example.model.CustomFontItem,
        onSuccess: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                repository.deleteCustomFont(fontItem.id)
                val updatedList = _customFonts.value.filterNot { it.id == fontItem.id }
                _customFonts.value = updatedList
                withContext(Dispatchers.IO) {
                    com.example.util.CustomFontManager.materializeAndRegisterFonts(getApplication(), updatedList)
                }
                val activeFont = _appConfig.value.defaultFontFamily
                if (activeFont.equals(fontItem.name, ignoreCase = true) ||
                    activeFont.equals("custom:${fontItem.id}", ignoreCase = true)
                ) {
                    val resetConfig = _appConfig.value.copy(defaultFontFamily = "Default")
                    _appConfig.value = resetConfig
                    com.example.util.CustomFontManager.setGlobalFontName("Default")
                    try {
                        repository.updateAppConfig(resetConfig)
                    } catch (_: Exception) {}
                }
                onSuccess()
            } catch (t: Throwable) {
                Log.e("NewsViewModel", "Custom font deletion failed", t)
                onError(t.localizedMessage ?: "Failed to delete custom font")
            }
        }
    }

    // --- Weather (Zero Location Access — Manual City / Profile City Only) ---

    fun fetchLiveWeather(latitude: Double? = null, longitude: Double? = null) {
        val targetLat: Double
        val targetLon: Double
        if (latitude != null && longitude != null) {
            targetLat = latitude
            targetLon = longitude
        } else {
            val savedLat = weatherPrefs.getFloat("selected_lat", Float.NaN)
            val savedLon = weatherPrefs.getFloat("selected_lon", Float.NaN)
            if (!savedLat.isNaN() && !savedLon.isNaN()) {
                targetLat = savedLat.toDouble()
                targetLon = savedLon.toDouble()
            } else {
                val preset = findPresetCoordinates(_userLocationName.value)
                targetLat = preset?.first ?: 12.9716
                targetLon = preset?.second ?: 77.5946
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val urlStr = "https://api.open-meteo.com/v1/forecast?latitude=$targetLat&longitude=$targetLon&current_weather=true"
                val connection = java.net.URL(urlStr).openConnection() as java.net.HttpURLConnection
                connection.connectTimeout = 4000
                connection.readTimeout = 4000
                if (connection.responseCode == 200) {
                    val response = connection.inputStream.bufferedReader().use { it.readText() }
                    val tempMatch = Regex("\"temperature\":\\s*([0-9.-]+)").find(response)
                    val codeMatch = Regex("\"weathercode\":\\s*([0-9]+)").find(response)
                    val tempVal = tempMatch?.groupValues?.get(1)?.toDoubleOrNull()
                    val codeVal = codeMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0

                    if (tempVal != null) {
                        val icon = when (codeVal) {
                            0 -> "☀️"
                            1, 2, 3 -> "⛅"
                            45, 48 -> "🌫️"
                            51, 53, 55, 61, 63, 65, 80, 81, 82 -> "🌧️"
                            95, 96, 99 -> "⛈️"
                            else -> "⛅"
                        }
                        _userTemperature.value = "${Math.round(tempVal)}°C"
                        _weatherIcon.value = icon
                    }
                }
            } catch (_: Exception) {
                val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                val estTemp = if (hour in 6..11) 24 + (hour - 6) else if (hour in 12..16) 30 - (hour - 12) / 2 else 23
                _userTemperature.value = "${estTemp}°C"
            }
        }
    }

    fun selectWeatherCity(cityName: String) {
        val clean = cityName.trim()
        if (clean.isBlank()) {
            fetchLiveWeather()
            return
        }
        val preset = findPresetCoordinates(clean)
        if (preset != null) {
            _userLocationName.value = clean
            weatherPrefs.edit()
                .putString("selected_city", clean)
                .putFloat("selected_lat", preset.first.toFloat())
                .putFloat("selected_lon", preset.second.toFloat())
                .apply()
            fetchLiveWeather(preset.first, preset.second)
            return
        }

        _userLocationName.value = clean
        weatherPrefs.edit().putString("selected_city", clean).apply()

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val encoded = java.net.URLEncoder.encode(clean, "UTF-8")
                val urlStr = "https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=1&language=en&format=json"
                val connection = java.net.URL(urlStr).openConnection() as java.net.HttpURLConnection
                connection.connectTimeout = 4000
                connection.readTimeout = 4000
                if (connection.responseCode == 200) {
                    val body = connection.inputStream.bufferedReader().use { it.readText() }
                    val latMatch = Regex("\"latitude\":\\s*([0-9.-]+)").find(body)
                    val lonMatch = Regex("\"longitude\":\\s*([0-9.-]+)").find(body)
                    val nameMatch = Regex("\"name\":\\s*\"([^\"]+)\"").find(body)
                    val lat = latMatch?.groupValues?.get(1)?.toDoubleOrNull()
                    val lon = lonMatch?.groupValues?.get(1)?.toDoubleOrNull()
                    val resolvedName = nameMatch?.groupValues?.get(1)?.takeIf { it.isNotBlank() } ?: clean
                    if (lat != null && lon != null) {
                        _userLocationName.value = resolvedName
                        weatherPrefs.edit()
                            .putString("selected_city", resolvedName)
                            .putFloat("selected_lat", lat.toFloat())
                            .putFloat("selected_lon", lon.toFloat())
                            .apply()
                        fetchLiveWeather(lat, lon)
                        return@launch
                    }
                }
            } catch (_: Exception) {}
            fetchLiveWeather()
        }
    }

    private fun findPresetCoordinates(cityName: String): Pair<Double, Double>? {
        val key = cityName.trim().lowercase()
        return CITY_COORDINATES.entries.firstOrNull { (presetName, _) ->
            key == presetName || key.contains(presetName)
        }?.value
    }

    override fun onCleared() {
        super.onCleared()
        try {
            Firebase.auth.removeAuthStateListener(authStateListener)
        } catch (_: Exception) {}
        cloudObserversJob?.cancel()
        reportersJob?.cancel()
    }

    companion object {
        val CITY_COORDINATES: Map<String, Pair<Double, Double>> = mapOf(
            "bengaluru" to (12.9716 to 77.5946),
            "bangalore" to (12.9716 to 77.5946),
            "mysuru" to (12.2958 to 76.6394),
            "mysore" to (12.2958 to 76.6394),
            "mangaluru" to (12.9141 to 74.8560),
            "mangalore" to (12.9141 to 74.8560),
            "hubballi" to (15.3647 to 75.1240),
            "dharwad" to (15.4589 to 75.0078),
            "belagavi" to (15.8497 to 74.4977),
            "kalaburagi" to (17.3297 to 76.8343),
            "davanagere" to (14.4644 to 75.9218),
            "shivamogga" to (13.9299 to 75.5681),
            "tumakuru" to (13.3379 to 77.1173),
            "udupi" to (13.3409 to 74.7421),
            "ballari" to (15.1394 to 76.9214),
            "vijayapura" to (16.8302 to 75.7100),
            "raichur" to (16.2120 to 77.3439),
            "hassan" to (13.0072 to 76.0962),
            "bidar" to (17.9104 to 77.5199),
            "hyderabad" to (17.3850 to 78.4867),
            "chennai" to (13.0827 to 80.2707),
            "mumbai" to (19.0760 to 72.8777),
            "delhi" to (28.6139 to 77.2090)
        )

        fun getCuratedDefaultArticles(): List<NewsArticle> = listOf(
            NewsArticle(
                id = "seed_1",
                title = "City Council Approves New Downtown Green Corridor & Smart Transit",
                summary = "Central Avenue to be transformed into a sustainable pedestrian plaza and smart transit hub.",
                content = "In a landmark 8-2 vote last night, the City Council approved the master plan for the Downtown Green Corridor. The project will transform four blocks of Central Avenue into a lush pedestrian plaza featuring native flora, smart LED lighting, solar benches, and dedicated bicycle lanes. Construction is slated to begin next spring with completion expected by late 2027.",
                category = "Local",
                language = "English",
                newsType = "BREAKING",
                fontFamily = "Default",
                authorName = "Elena Rostova",
                imageUrl = "https://images.unsplash.com/photo-1486406146926-c627a92ad1ab?q=80&w=1000&auto=format&fit=crop",
                youtubeUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                youtubeThumbnailUrl = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
                location = "Central District",
                isBreaking = true,
                viewsCount = 0L,
                likesCount = 0L
            ),
            NewsArticle(
                id = "seed_2",
                title = "ನಗರದ ನೂತನ ಮೆಟ್ರೋ ಮಾರ್ಗ ವಿಸ್ತರಣೆಗೆ ಚಾಲನೆ: ಸಾರಿಗೆ ದಟ್ಟಣೆಗೆ ಮುಕ್ತಿ",
                summary = "ನಗರದ ಮೆಟ್ರೋ ಎರಡನೇ ಹಂತದ ಹೊಸ ಮಾರ್ಗ ನಿರ್ಮಾಣಕ್ಕೆ ಇಂದು ಶಂಕುಸ್ಥಾಪನೆ ನೆರವೇರಿತು.",
                content = "ನಗರದ ಪ್ರಮುಖ ಉಪನಗರಗಳನ್ನು ಸಂಪರ್ಕಿಸುವ 18 ಕಿಲೋಮೀಟರ್ ಉದ್ದದ ನೂತನ ಮೆಟ್ರೋ ಎರಡನೇ ಹಂತದ ಕಾಮಗಾರಿಗೆ ಇಂದು ಮುಖ್ಯಮಂತ್ರಿಗಳು ಚಾಲನೆ ನೀಡಿದರು. ಈ ಯೋಜನೆಯಿಂದಾಗಿ ದೈನಂದಿನ 2 ಲಕ್ಷಕ್ಕೂ ಹೆಚ್ಚು ಪ್ರಯಾಣಿಕರಿಗೆ ಅನುಕೂಲವಾಗಲಿದ್ದು, ನಗರದ ಮುಖ್ಯ ರಸ್ತೆಗಳ ಸಂಚಾರ ದಟ್ಟಣೆ ಶೇ 35 ರಷ್ಟು ಕಡಿಮೆಯಾಗುವ ನಿರೀಕ್ಷೆಯಿದೆ.",
                category = "Local",
                language = "Kannada",
                newsType = "FEED",
                fontFamily = "Anek Kannada",
                authorName = "ಆನಂದ್ ಕುಮಾರ್",
                imageUrl = "https://images.unsplash.com/photo-1544620347-c4fd4a3d5957?q=80&w=1000&auto=format&fit=crop",
                location = "ಬೆಂಗಳೂರು ಕೇಂದ್ರ",
                isBreaking = false,
                viewsCount = 0L,
                likesCount = 0L
            ),
            NewsArticle(
                id = "seed_3",
                title = "Watch Special Video Report: Inside the 25th Annual Spring Arts & River Festival",
                summary = "Full video coverage of the riverside spring festival with exclusive artist interviews.",
                content = "Watch our comprehensive video documentary on this year's landmark arts and music extravaganza along the waterfront. Over 60 acclaimed jazz ensembles, folk performers, and interactive digital exhibits attracted thousands of local families this weekend.",
                category = "Culture",
                language = "English",
                newsType = "FEED",
                fontFamily = "Poppins",
                authorName = "Sophia Chen",
                imageUrl = "https://images.unsplash.com/photo-1514525253161-7a46d19cd819?q=80&w=1000&auto=format&fit=crop",
                youtubeUrl = "https://www.youtube.com/watch?v=kJQP7kiw5Fk",
                youtubeThumbnailUrl = "https://i.ytimg.com/vi/kJQP7kiw5Fk/hqdefault.jpg",
                location = "Riverside Waterfront",
                isBreaking = false,
                viewsCount = 0L,
                likesCount = 0L
            ),
            NewsArticle(
                id = "seed_4",
                title = "నగరంలో ఆధునిక ఐటీ పార్క్ ప్రారంభం: 10,000 కొత్త ఉద్యోగావకాశాలు",
                summary = "నగరంలో అత్యాధునిక ఇన్నోవేషన్ పార్క్ ప్రారంభం, వేలాది యువతకు కొత్త కొలువులు.",
                content = "రాష్ట్ర ఐటీ శాఖ ఆధ్వర్యంలో నగర శివారులో నిర్మించిన హైటెక్ ఇన్నోవేషన్ సెంటర్ ను ఈరోజు ఘనంగా ప్రారంభించారు. ప్రముఖ గ్లోబల్ టెక్ సంస్థలు ఇందులో తమ కార్యాలయాలను ఏర్పాటు చేస్తున్నట్లు ప్రకటించాయి. రానున్న రెండేళ్లలో దాదాపు పదివేల మంది స్థానిక యువతకు ఉపాధి లభించనుంది.",
                category = "Tech",
                language = "Telugu",
                newsType = "FEED",
                fontFamily = "Default",
                authorName = "రమేష్ వర్మ",
                imageUrl = "https://images.unsplash.com/photo-1519389950473-47ba0277781c?q=80&w=1000&auto=format&fit=crop",
                location = "హైటెక్ డిస్ట్రిక్ట్",
                isBreaking = false,
                viewsCount = 0L,
                likesCount = 0L
            ),
            NewsArticle(
                id = "seed_5",
                title = "स्मार्ट सिटी मिशन के तहत शहर के 20 चौराहों पर लगे नए सौर ऊर्जा सिग्नल",
                summary = "शहर के प्रमुख चौराहों पर सौर ऊर्जा से संचालित हाईटेक ट्रैफिक लाइटें शुरू।",
                content = "शहर के यातायात को पर्यावरण अनुकूल और सुचारू बनाने के लिए नगर निगम ने 20 प्रमुख चौराहों पर आधुनिक सोलर पावर्ड ट्रैफिक सिग्नल्स स्थापित किए हैं। यह प्रणाली पावर कट के दौरान भी 24 घंटे निरंतर कार्य करेगी और आपातकालीन वाहनों को तुरंत ग्रीन कॉरिडोर प्रदान करेगी।",
                category = "Weather",
                language = "Hindi",
                newsType = "FEED",
                fontFamily = "Default",
                authorName = "विकास शर्मा",
                imageUrl = "https://images.unsplash.com/photo-1517732306149-e8f829eb588a?q=80&w=1000&auto=format&fit=crop",
                location = "सेंट्रल स्क्वेयर",
                isBreaking = false,
                viewsCount = 0L,
                likesCount = 0L
            ),
            NewsArticle(
                id = "seed_6",
                title = "Deep Space Observatory Captures High-Resolution Images of Distant Nebula",
                summary = "Astronomers release unprecedented imagery of stellar nursery 4,000 light-years away.",
                content = "The international scientific consortium operating the New Horizon Deep Space Observatory today released breathtaking high-resolution imagery of the Eagle Nebula core. The images reveal brand-new proto-planetary disks forming in cosmic dust clouds.",
                category = "Tech",
                language = "English",
                newsType = "FEED",
                fontFamily = "Playfair",
                authorName = "David Marcus",
                imageUrl = "https://images.unsplash.com/photo-1451187580459-43490279c0fa?q=80&w=1000&auto=format&fit=crop",
                youtubeUrl = "https://www.youtube.com/watch?v=L_LUpnjgPso",
                youtubeThumbnailUrl = "https://i.ytimg.com/vi/L_LUpnjgPso/hqdefault.jpg",
                location = "Space Observatory",
                isBreaking = false,
                viewsCount = 0L,
                likesCount = 0L
            ),
            // Additional Kannada Articles
            NewsArticle(
                id = "seed_7",
                title = "ಕೃಷಿ ಮೇಳಕ್ಕೆ ಭರ್ಜರಿ ಚಾಲನೆ: ಆಧುನಿಕ ನೀರಾವರಿ ಪದ್ಧತಿಗಳಿಗೆ ರೈತರ ಅಭೂತಪೂರ್ವ ಮೆಚ್ಚುಗೆ",
                summary = "ರಾಜ್ಯ ಮಟ್ಟದ ಕೃಷಿ ಮೇಳದಲ್ಲಿ ಹನಿ ನೀರಾವರಿ ಮತ್ತು ಸೌರ ವಿದ್ಯುತ್ ಉಪಕರಣಗಳ ಪ್ರದರ್ಶನ.",
                content = "ನಗರದ ಕೃಷಿ ವಿಶ್ವವಿದ್ಯಾಲಯದ ಆವರಣದಲ್ಲಿ ಆಯೋಜಿಸಲಾಗಿರುವ ನಾಲ್ಕು ದಿನಗಳ ಬೃಹತ್ ಕೃಷಿ ಮೇಳಕ್ಕೆ ಕೃಷಿ ಸಚಿವರು ಇಂದು ಚಾಲನೆ ನೀಡಿದರು. ಮೊದಲ ದಿನವೇ 50,000 ಕ್ಕೂ ಹೆಚ್ಚು ರೈತರು ಭೇಟಿ ನೀಡಿದ್ದು, ಡ್ರೋನ್ ಆಧಾರಿತ ರಸಗೊಬ್ಬರ ಸಿಂಪಡಣೆ ಮತ್ತು ಸ್ಮಾರ್ಟ್ ಕೃಷಿ ತಂತ್ರಜ್ಞಾನಗಳು ಪ್ರಮುಖ ಆಕರ್ಷಣೆಯಾಗಿವೆ.",
                category = "Local",
                language = "Kannada",
                newsType = "BREAKING",
                fontFamily = "Anek Kannada",
                authorName = "ಮಂಜುನಾಥ್ ಗೌಡ",
                imageUrl = "https://images.unsplash.com/photo-1592982537447-7440770cbfc9?q=80&w=1000&auto=format&fit=crop",
                location = "ಕೃಷಿ ವಿವಿ ಮೈದಾನ",
                isBreaking = true,
                viewsCount = 0L,
                likesCount = 0L
            ),
            NewsArticle(
                id = "seed_8",
                title = "ಐತಿಹಾಸಿಕ ಕೋಟೆ ನವೀಕರಣ ಕಾಮಗಾರಿ ಪೂರ್ಣ: ಪ್ರವಾಸಿಗರಿಗೆ ಮುಕ್ತ ಪ್ರವೇಶ",
                summary = "ಐನೂರು ವರ್ಷಗಳ ಇತಿಹಾಸವಿರುವ ಕೋಟೆಯ ಪಾರಂಪರಿಕ ಸಂರಕ್ಷಣಾ ಕಾಮಗಾರಿ ಯಶಸ್ವಿಯಾಗಿ ಮುಕ್ತಾಯ.",
                content = "ಪುರಾತತ್ವ ಇಲಾಖೆಯ ನೇತೃತ್ವದಲ್ಲಿ ಕಳೆದ 18 ತಿಂಗಳುಗಳಿಂದ ನಡೆಯುತ್ತಿದ್ದ ಕೋಟೆಯ ಜೀರ್ಣೋದ್ಧಾರ ಕಾಮಗಾರಿ ಸಂಪೂರ್ಣಗೊಂಡಿದೆ. ನೂತನ ಲೈಟ್ ಅಂಡ್ ಸೌಂಡ್ ಶೋ ಮತ್ತು ಪಾರಂಪರಿಕ ಮ್ಯೂಸಿಯಂ ಅನ್ನು ಸಾರ್ವಜನಿಕರಿಗೆ ನಾಳೆಯಿಂದ ತೆರೆಯಲಾಗುವುದು.",
                category = "Culture",
                language = "Kannada",
                newsType = "FEED",
                fontFamily = "Anek Kannada",
                authorName = "ಸುರೇಶ್ ಭಟ್",
                imageUrl = "https://images.unsplash.com/photo-1590050752117-238cb0fb12b1?q=80&w=1000&auto=format&fit=crop",
                location = "ಪಾರಂಪರಿಕ ತಾಣ",
                isBreaking = false,
                viewsCount = 0L,
                likesCount = 0L
            ),
            // Additional Telugu Articles
            NewsArticle(
                id = "seed_9",
                title = "గోదావరి నది తీరంలో సరికొత్త ఎకో-టూరిజం ప్రాజెక్టుకు శ్రీకారం",
                summary = "నదీ తీర ప్రాంతాన్ని అంతర్జాతీయ పర్యాటక కేంద్రంగా తీర్చిదిద్దేందుకు రూ. 250 కోట్ల ప్రణాళిక.",
                content = "పర్యాటక శాఖ ఆధ్వర్యంలో నదీ తీర ప్రాంతంలో వాటర్ స్పోర్ట్స్, అడ్వెంచర్ పార్క్ మరియు సాంస్కృతిక వేదికల నిర్మాణం ప్రారంభమైంది. పర్యావరణానికి ఎటువంటి హాని కలగకుండా నిర్మిస్తున్న ఈ ప్రాజెక్ట్ వచ్చే ఏడాది నాటికి అందుబాటులోకి రానుంది.",
                category = "Culture",
                language = "Telugu",
                newsType = "BREAKING",
                fontFamily = "Default",
                authorName = "శ్రీనివాస రావు",
                imageUrl = "https://images.unsplash.com/photo-1507525428034-b723cf961d3e?q=80&w=1000&auto=format&fit=crop",
                location = "గోదావరి రివర్ ఫ్రంట్",
                isBreaking = true,
                viewsCount = 0L,
                likesCount = 0L
            ),
            NewsArticle(
                id = "seed_10",
                title = "రైతులకు 90 శాతం రాయితీతో కూడిన సౌర మోటార్లు: వ్యవసాయ శాఖ ప్రకటన",
                summary = "స్వచ్ఛ ఇంధన వినియోగాన్ని ప్రోత్సహించేందుకు ప్రభుత్వం వినూత్న పథకాన్ని ప్రకటించింది.",
                content = "రాష్ట్ర వ్యాప్తంగా 50,000 మంది సన్నకారు రైతులకు ఉచిత సోలార్ పంపుసెట్లు అందించే కార్యక్రమం ప్రారంభమైంది. దీని ద్వారా విద్యుత్ ఖర్చులు తగ్గడమే కాకుండా రైతులకు పగటి పూట నిరంతర విద్యుత్ సరఫరా లభిస్తుందని అధికారులు తెలిపారు.",
                category = "Weather",
                language = "Telugu",
                newsType = "FEED",
                fontFamily = "Default",
                authorName = "కృష్ణమూర్తి",
                imageUrl = "https://images.unsplash.com/photo-1497440001374-f26997328c1b?q=80&w=1000&auto=format&fit=crop",
                location = "వ్యవసాయ భవన్",
                isBreaking = false,
                viewsCount = 0L,
                likesCount = 0L
            ),
            // Additional Hindi Articles
            NewsArticle(
                id = "seed_11",
                title = "नई शिक्षा नीति के अंतर्गत शहर के 15 सरकारी स्कूलों का आधुनिक कायाकल्प",
                summary = "डिजिटल क्लासरूम, रोबोटिक्स लैब और स्मार्ट लाइब्रेरी से सुसज्जित हुए मॉडल स्कूल।",
                content = "शिक्षा विभाग ने शहर के 15 प्रमुख विद्यालयों को स्मार्ट स्कूलों में परिवर्तित कर दिया है। छात्रों को कोडिंग, विज्ञान के आधुनिक प्रयोग और डिजिटल तकनीक का निःशुल्क प्रशिक्षण दिया जाएगा। अभिभावकों ने इस पहल का गर्मजोशी से स्वागत किया है।",
                category = "Local",
                language = "Hindi",
                newsType = "BREAKING",
                fontFamily = "Default",
                authorName = "अमित सक्सेना",
                imageUrl = "https://images.unsplash.com/photo-1509062522246-3755977927d7?q=80&w=1000&auto=format&fit=crop",
                location = "शिक्षा संकुल",
                isBreaking = true,
                viewsCount = 0L,
                likesCount = 0L
            ),
            NewsArticle(
                id = "seed_12",
                title = "शास्त्रीय संगीत व नृत्य संध्या में गूंजे सुर, देश भर के प्रसिद्ध कलाकारों ने दी प्रस्तुतियां",
                summary = "तीन दिवसीय अखिल भारतीय सांस्कृतिक महोत्सव का भव्य शुभारंभ, भारी संख्या में पहुंचे कला प्रेमी।",
                content = "नगर कला केंद्र में आयोजित वार्षिक संगीत समारोह में प्रख्यात शास्त्रीय गायकों और नर्तकों ने अपनी कला से दर्शकों को मंत्रमुग्ध कर दिया। समापन सत्र में युवा प्रतिभाओं को विशेष सम्मान से नवाजा गया।",
                category = "Culture",
                language = "Hindi",
                newsType = "FEED",
                fontFamily = "Default",
                authorName = "नेहा त्रिवेदी",
                imageUrl = "https://images.unsplash.com/photo-1465847899084-d164df4dedc6?q=80&w=1000&auto=format&fit=crop",
                location = "कला भवन",
                isBreaking = false,
                viewsCount = 0L,
                likesCount = 0L
            )
        )
    }
}
