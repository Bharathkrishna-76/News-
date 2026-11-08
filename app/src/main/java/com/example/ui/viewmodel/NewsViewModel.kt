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
import kotlinx.coroutines.launch

class NewsViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = NewsRepository(application)
    private var reportersJob: Job? = null

    private val _articles = MutableStateFlow<List<NewsArticle>>(emptyList())
    val articles: StateFlow<List<NewsArticle>> = _articles

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery

    private val _selectedCategory = MutableStateFlow("All")
    val selectedCategory: StateFlow<String> = _selectedCategory

    private val _selectedLanguage = MutableStateFlow("All")
    val selectedLanguage: StateFlow<String> = _selectedLanguage

    private val _bookmarkedIds = MutableStateFlow<Set<String>>(emptySet())
    val bookmarkedIds: StateFlow<Set<String>> = _bookmarkedIds

    private val _likedIds = MutableStateFlow<Set<String>>(emptySet())
    val likedIds: StateFlow<Set<String>> = _likedIds

    private val _isLoading = MutableStateFlow(true)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage

    private val _appConfig = MutableStateFlow(AppConfig())
    val appConfig: StateFlow<AppConfig> = _appConfig

    private val _currentUserProfile = MutableStateFlow<UserProfile?>(null)
    val currentUserProfile: StateFlow<UserProfile?> = _currentUserProfile

    private val _reportersList = MutableStateFlow<List<UserProfile>>(emptyList())
    val reportersList: StateFlow<List<UserProfile>> = _reportersList

    private val _allComments = MutableStateFlow<List<com.example.model.ArticleComment>>(emptyList())
    val allComments: StateFlow<List<com.example.model.ArticleComment>> = _allComments

    // Theme mode: "SYSTEM", "DARK", "LIGHT"
    private val _themeMode = MutableStateFlow("SYSTEM")
    val themeMode: StateFlow<String> = _themeMode

    init {
        viewModelScope.launch {
            try {
                repository.seedInitialDataIfNeeded()
            } catch (e: Exception) {
                // Ignore initial seeding errors
            }

            // Observe Articles
            launch {
                repository.observeArticles()
                    .catch { e ->
                        _errorMessage.value = e.localizedMessage ?: "Failed to load articles"
                        _isLoading.value = false
                        if (_articles.value.isEmpty()) {
                            _articles.value = getCuratedDefaultArticles()
                        }
                    }
                    .collect { list ->
                        if (list.isEmpty()) {
                            _articles.value = getCuratedDefaultArticles()
                        } else {
                            _articles.value = list
                        }
                        _isLoading.value = false
                    }
            }

            // Observe App Config
            launch {
                repository.observeAppConfig()
                    .collect { config ->
                        _appConfig.value = config
                    }
            }

            // Observe Reporters list
            refreshReporters()

            // Observe All Comments for Feedback tab
            launch {
                repository.observeComments()
                    .collect { list ->
                        _allComments.value = list
                    }
            }

            // Check current auth user on start
            Firebase.auth.currentUser?.let { user ->
                loadUserProfile(user)
            }
        }
    }

    fun setThemeMode(mode: String) {
        _themeMode.value = mode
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
        val current = _bookmarkedIds.value.toMutableSet()
        if (current.contains(articleId)) {
            current.remove(articleId)
        } else {
            current.add(articleId)
        }
        _bookmarkedIds.value = current
    }

    fun toggleLike(articleId: String) {
        val current = _likedIds.value.toMutableSet()
        if (current.contains(articleId)) {
            current.remove(articleId)
        } else {
            current.add(articleId)
        }
        _likedIds.value = current
    }

    private fun getCuratedDefaultArticles(): List<NewsArticle> {
        return listOf(
            NewsArticle(
                id = "default_1",
                title = "City Council Approves New Downtown Green Corridor & High-Speed Transit Hub",
                content = "In a landmark 8-2 vote last night, the City Council approved the master plan for the Downtown Green Corridor. The project will transform four blocks of Central Avenue into a lush pedestrian plaza featuring native flora, smart LED lighting, solar benches, and dedicated bicycle lanes. Construction is slated to begin next spring with completion expected by late 2027.",
                summary = "Central Avenue to be transformed into a sustainable pedestrian plaza and smart transit hub.",
                category = "Local",
                language = "English",
                newsType = "BREAKING",
                fontFamily = "Poppins",
                authorName = "Elena Rostova",
                imageUrl = "https://images.unsplash.com/photo-1486406146926-c627a92ad1ab?q=80&w=1000&auto=format&fit=crop",
                youtubeUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                youtubeThumbnailUrl = "https://img.youtube.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
                location = "Central District",
                isBreaking = true,
                viewsCount = 3840L,
                likesCount = 512L
            ),
            NewsArticle(
                id = "default_2",
                title = "ನಗರದ ನೂತನ ಮೆಟ್ರೋ ಮಾರ್ಗ ವಿಸ್ತರಣೆಗೆ ಚಾಲನೆ: ಸಾರಿಗೆ ದಟ್ಟಣೆಗೆ ಮುಕ್ತಿ",
                content = "ನಗರದ ಪ್ರಮುಖ ಉಪನಗರಗಳನ್ನು ಸಂಪರ್ಕಿಸುವ 18 ಕಿಲೋಮೀಟರ್ ಉದ್ದದ ನೂತನ ಮೆಟ್ರೋ ಎರಡನೇ ಹಂತದ ಕಾಮಗಾರಿಗೆ ಇಂದು ಮುಖ್ಯಮಂತ್ರಿಗಳು ಚಾಲನೆ ನೀಡಿದರು. ಈ ಯೋಜನೆಯಿಂದಾಗಿ ದೈನಂದಿನ 2 ಲಕ್ಷಕ್ಕೂ ಹೆಚ್ಚು ಪ್ರಯಾಣಿಕರಿಗೆ ಅನುಕೂಲವಾಗಲಿದ್ದು, ನಗರದ ಮುಖ್ಯ ರಸ್ತೆಗಳ ಸಂಚಾರ ದಟ್ಟಣೆ ಶೇ 35 ರಷ್ಟು ಕಡಿಮೆಯಾಗುವ ನಿರೀಕ್ಷೆಯಿದೆ.",
                summary = "ನಗರದ ಮೆಟ್ರೋ ಎರಡನೇ ಹಂತದ ಹೊಸ ಮಾರ್ಗ ನಿರ್ಮಾಣಕ್ಕೆ ಇಂದು ಶಂಕುಸ್ಥಾಪನೆ ನೆರವೇರಿತು.",
                category = "Local",
                language = "Kannada",
                newsType = "FEED",
                fontFamily = "Noto Sans Kannada",
                authorName = "ಆನಂದ್ ಕುಮಾರ್",
                imageUrl = "https://images.unsplash.com/photo-1544620347-c4fd4a3d5957?q=80&w=1000&auto=format&fit=crop",
                location = "ಬೆಂಗಳೂರು ಕೇಂದ್ರ",
                isBreaking = false,
                viewsCount = 4290L,
                likesCount = 890L
            ),
            NewsArticle(
                id = "default_3",
                title = "Watch Live Report: 25th Annual Spring Arts & Riverside Cultural Festival",
                content = "Watch our comprehensive video documentary on this year's landmark arts and music extravaganza along the waterfront. Over 60 acclaimed jazz ensembles, folk performers, and interactive digital exhibits attracted thousands of local families this weekend.",
                summary = "Full video coverage of the riverside spring festival with exclusive artist interviews.",
                category = "Culture",
                language = "English",
                newsType = "SCROLLING_TICKER",
                fontFamily = "Playfair Display",
                authorName = "Sophia Chen",
                imageUrl = "https://images.unsplash.com/photo-1514525253161-7a46d19cd819?q=80&w=1000&auto=format&fit=crop",
                youtubeUrl = "https://www.youtube.com/watch?v=kJQP7kiw5Fk",
                youtubeThumbnailUrl = "https://img.youtube.com/vi/kJQP7kiw5Fk/hqdefault.jpg",
                location = "Riverside Arena",
                isBreaking = false,
                viewsCount = 5820L,
                likesCount = 1240L
            ),
            NewsArticle(
                id = "default_4",
                title = "నగరంలో అత్యాధునిక ఏఐ ఇన్నోవేషన్ సెంటర్ ప్రారంభం: 10,000 ఉద్యోగాలు",
                content = "రాష్ట్ర ఐటీ శాఖ ఆధ్వర్యంలో నగర శివారులో నిర్మించిన హైటెక్ ఇన్నోవేషన్ సెంటర్ ను ఈరోజు ఘనంగా ప్రారంభించారు. ప్రముఖ గ్లోబల్ టెక్ సంస్థలు ఇందులో తమ కార్యాలయాలను ఏర్పాటు చేస్తున్నట్లు ప్రకటించాయి.",
                summary = "నగరంలో అత్యాధునిక ఇన్నోవేషన్ పార్క్ ప్రారంభం, వేలాది యువతకు కొత్త కొలువులు.",
                category = "Tech",
                language = "Telugu",
                newsType = "FEED",
                fontFamily = "Default",
                authorName = "రమేష్ వర్మ",
                imageUrl = "https://images.unsplash.com/photo-1519389950473-47ba0277781c?q=80&w=1000&auto=format&fit=crop",
                location = "హైటెక్ సిటీ",
                isBreaking = false,
                viewsCount = 2890L,
                likesCount = 475L
            ),
            NewsArticle(
                id = "default_5",
                title = "स्मार्ट सिटी मिशन: शहर के 20 चौराहों पर लगे नए सौर ऊर्जा युक्त आधुनिक ट्रैफिक सिग्नल्स",
                content = "शहर के यातायात को पर्यावरण अनुकूल और सुचारू बनाने के लिए नगर निगम ने 20 प्रमुख चौराहों पर आधुनिक सोलर पावर्ड ट्रैफिक सिग्नल्स स्थापित किए हैं। यह प्रणाली पावर कट के दौरान भी निरंतर कार्य करेगी।",
                summary = "शहर के प्रमुख चौराहों पर सौर ऊर्जा से संचालित हाईटेक ट्रैफिक लाइटें शुरू।",
                category = "Local",
                language = "Hindi",
                newsType = "FEED",
                fontFamily = "Default",
                authorName = "विकास शर्मा",
                imageUrl = "https://images.unsplash.com/photo-1517732306149-e8f829eb588a?q=80&w=1000&auto=format&fit=crop",
                location = "सेंट्रल स्क्वेयर",
                isBreaking = false,
                viewsCount = 3110L,
                likesCount = 620L
            ),
            NewsArticle(
                id = "default_6",
                title = "ರಾಜ್ಯಾದ್ಯಂತ ಸುರಿಯುತ್ತಿರುವ ಮುಂಗಾರು ಪೂರ್ವ ಮಳೆ: ಜಲಾಶಯಗಳಲ್ಲಿ ನೀರಿನ ಮಟ್ಟ ಹೆಚ್ಚಳ",
                content = "ಕಳೆದ ಮೂರು ದಿನಗಳಿಂದ ರಾಜ್ಯದ ಕರಾವಳಿ ಹಾಗೂ ಮಲೆನಾಡು ಭಾಗಗಳಲ್ಲಿ ಭಾರಿ ಮಳೆಯಾಗುತ್ತಿದ್ದು, ಪ್ರಮುಖ ಜಲಾಶಯಗಳಿಗೆ ನೀರಿನ ಒಳಹರಿವು ಹೆಚ್ಚಾಗಿದೆ. ಕೃಷಿ ಚಟುವಟಿಕೆಗಳು ಗರಿಗೆದರಿದ್ದು ರೈತರ ಮುಖದಲ್ಲಿ ಮಂದಹಾಸ ಮೂಡಿದೆ.",
                summary = "ಕರಾವಳಿ ಮತ್ತು ಮಲೆನಾಡಿನಲ್ಲಿ ಉತ್ತಮ ಮಳೆ, ರೈತರಲ್ಲಿ ಹರ್ಷ.",
                category = "Weather",
                language = "Kannada",
                newsType = "FEED",
                fontFamily = "Baloo Tamma 2",
                authorName = "ಕೀರ್ತಿ ನಾರಾಯಣ್",
                imageUrl = "https://images.unsplash.com/photo-1534274988757-a28bf1a57c17?q=80&w=1000&auto=format&fit=crop",
                location = "ಮಲೆನಾಡು ವಿಭಾಗ",
                isBreaking = false,
                viewsCount = 3680L,
                likesCount = 740L
            )
        )
    }


    fun verifySecretPin(pin: String): Boolean {
        val currentSecret = _appConfig.value.secretPin.ifBlank { "7676" }
        return pin.trim() == currentSecret.trim()
    }

    fun startObservingReporters() {
        reportersJob?.cancel()
        reportersJob = viewModelScope.launch {
            repository.observeReporters()
                .collect { list ->
                    if (list.isNotEmpty()) {
                        _reportersList.value = list
                    }
                }
        }
    }

    fun refreshReporters() {
        viewModelScope.launch {
            try {
                val list = repository.getReportersOnce()
                if (list.isNotEmpty()) {
                    _reportersList.value = list
                }
            } catch (e: Exception) {
                Log.e("NewsViewModel", "Error refreshing reporters", e)
            }
        }
        startObservingReporters()
    }

    fun loadUserProfile(user: FirebaseUser?) {
        if (user == null) {
            _currentUserProfile.value = null
            return
        }
        viewModelScope.launch {
            try {
                val profile = repository.getOrCreateUserProfile(user)
                _currentUserProfile.value = profile
                
                // Final security check for non-admins
                val isSuperAdmin = user.email.equals(repository.primaryAdminEmail, ignoreCase = true)
                if (!isSuperAdmin && !profile.isActive) {
                    Firebase.auth.signOut()
                    _currentUserProfile.value = null
                } else if (isSuperAdmin || profile.isAdmin) {
                    refreshReporters()
                }
            } catch (e: Exception) {
                val isSuperAdmin = user.email.equals(repository.primaryAdminEmail, ignoreCase = true)
                if (isSuperAdmin) {
                    // SuperAdmin fallback
                    _currentUserProfile.value = UserProfile(
                        id = user.uid,
                        email = user.email.orEmpty(),
                        displayName = user.displayName ?: "Administrator",
                        role = UserRole.ADMIN.name,
                        isActive = true
                    )
                    refreshReporters()
                } else {
                    // All other users must be verified in Firestore
                    Firebase.auth.signOut()
                    _currentUserProfile.value = null
                }
            }
        }
    }

    fun addArticle(article: NewsArticle, onSuccess: () -> Unit, onError: (String) -> Unit) {
        val user = Firebase.auth.currentUser
        if (user == null) {
            onError("You must be signed in to publish news.")
            return
        }
        val profile = _currentUserProfile.value
        val isSuperAdmin = user.email.equals(repository.primaryAdminEmail, ignoreCase = true)

        if (profile != null && !profile.isActive && !isSuperAdmin) {
            onError("Your reporter account has been deactivated by the Administrator.")
            return
        }
        if (profile != null && profile.isLicenseExpired && !isSuperAdmin) {
            onError("Your reporter validity license has expired. Contact Administrator to renew.")
            return
        }

        viewModelScope.launch {
            try {
                repository.addArticle(article)
                onSuccess()
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "Failed to add article")
            }
        }
    }

    fun deleteReporter(userId: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                repository.deleteReporter(userId)
                refreshReporters()
                onSuccess()
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "Failed to delete reporter")
            }
        }
    }

    fun updateArticle(article: NewsArticle, onSuccess: () -> Unit, onError: (String) -> Unit) {
        val profile = _currentUserProfile.value
        if (profile != null && !profile.isActive) {
            onError("Your reporter account has been deactivated by the Administrator.")
            return
        }
        if (profile != null && profile.isLicenseExpired) {
            onError("Your reporter validity license has expired. Contact Administrator to renew.")
            return
        }

        viewModelScope.launch {
            try {
                repository.updateArticle(article)
                onSuccess()
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "Failed to update article")
            }
        }
    }

    fun deleteArticle(articleId: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                repository.deleteArticle(articleId)
                onSuccess()
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "Failed to delete article")
            }
        }
    }

    fun uploadImage(context: Context, uri: Uri, onSuccess: (String) -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                val url = repository.uploadImage(context, uri)
                onSuccess(url)
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "Failed to upload image")
            }
        }
    }

    fun toggleReporterStatus(userId: String, isActive: Boolean, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                repository.updateReporterStatus(userId, isActive)
                onSuccess()
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "Failed to update reporter status")
            }
        }
    }

    fun renewReporterLicense(userId: String, days: Int, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                repository.renewReporterLicense(userId, days)
                onSuccess()
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "Failed to renew license")
            }
        }
    }

    fun updateReporterRole(userId: String, newRole: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                repository.updateReporterRole(userId, newRole)
                onSuccess()
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "Failed to update reporter role")
            }
        }
    }

    fun inviteReporter(email: String, role: String, displayName: String, validityDays: Int = 30, onSuccess: (UserProfile) -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                val profile = repository.inviteReporter(email, role, displayName, validityDays)
                onSuccess(profile)
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "Failed to invite reporter")
            }
        }
    }

    fun addComment(
        articleId: String,
        articleTitle: String,
        commentText: String,
        userName: String = "Local Resident",
        onSuccess: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                repository.addComment(articleId, articleTitle, commentText, userName)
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

    fun updateAppConfig(config: AppConfig, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                repository.updateAppConfig(config)
                onSuccess()
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "Failed to save settings")
            }
        }
    }
}
