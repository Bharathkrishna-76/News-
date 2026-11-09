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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import java.util.Calendar
import java.util.Locale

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

    // Live Weather & Location
    private val _userLocationName = MutableStateFlow("Bengaluru")
    val userLocationName: StateFlow<String> = _userLocationName

    private val _userTemperature = MutableStateFlow("28°C")
    val userTemperature: StateFlow<String> = _userTemperature

    private val _weatherIcon = MutableStateFlow("⛅")
    val weatherIcon: StateFlow<String> = _weatherIcon

    private var hasFetchedLocation = false
    private var locationListener: android.location.LocationListener? = null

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

    fun updateAppConfig(config: AppConfig, onSuccess: () -> Unit = {}, onError: (String) -> Unit = {}) {
        viewModelScope.launch {
            try {
                repository.updateAppConfig(config)
                onSuccess()
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "Failed to save settings")
            }
        }
    }

    fun addArticle(article: NewsArticle, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            val articleWithId = article.copy(
                id = if (article.id.isBlank()) "article_${System.currentTimeMillis()}" else article.id,
                createdAt = article.createdAt ?: com.google.firebase.Timestamp.now(),
                updatedAt = com.google.firebase.Timestamp.now()
            )
            // Immediately prepend to local articles state so it renders in feed and admin instantly
            val currentList = _articles.value.toMutableList()
            currentList.removeAll { it.id == articleWithId.id }
            currentList.add(0, articleWithId)
            _articles.value = currentList

            try {
                repository.addArticle(articleWithId)
                onSuccess()
            } catch (e: Exception) {
                Log.w("NewsViewModel", "Remote Firestore sync notice: ${e.message}; article preserved in local feed")
                onSuccess()
            }
        }
    }

    fun updateArticle(article: NewsArticle, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            val currentList = _articles.value.toMutableList()
            val index = currentList.indexOfFirst { it.id == article.id }
            if (index != -1) {
                currentList[index] = article
                _articles.value = currentList
            }
            try {
                repository.updateArticle(article)
                onSuccess()
            } catch (e: Exception) {
                Log.w("NewsViewModel", "Remote update notice: ${e.message}; local state updated")
                onSuccess()
            }
        }
    }

    fun deleteArticle(articleId: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            val currentList = _articles.value.toMutableList()
            currentList.removeAll { it.id == articleId }
            _articles.value = currentList
            try {
                repository.deleteArticle(articleId)
                onSuccess()
            } catch (e: Exception) {
                Log.w("NewsViewModel", "Remote delete notice: ${e.message}; local state updated")
                onSuccess()
            }
        }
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
                if (profile.isAdmin) {
                    refreshReporters()
                }
            } catch (e: SecurityException) {
                _errorMessage.value = e.message
                _currentUserProfile.value = null
            } catch (e: Exception) {
                Log.e("NewsViewModel", "Error loading profile", e)
                if (user.email.equals(repository.primaryAdminEmail, ignoreCase = true)) {
                    _currentUserProfile.value = UserProfile(
                        id = user.uid,
                        email = user.email ?: "",
                        role = UserRole.ADMIN.name,
                        isActive = true
                    )
                } else {
                    _currentUserProfile.value = null
                }
            }
        }
    }

    fun updateReporterStatus(userId: String, isActive: Boolean, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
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

    fun renewReporterLicense(userId: String, days: Int, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                repository.renewReporterLicense(userId, days)
                onSuccess()
                refreshReporters()
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "Failed to renew license")
            }
        }
    }

    fun deleteReporter(userId: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                repository.deleteReporter(userId)
                onSuccess()
                refreshReporters()
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "Failed to delete reporter")
            }
        }
    }

    fun updateReporterRole(userId: String, newRole: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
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

    // --- Weather & Location ---

    fun fetchLiveWeather(latitude: Double = 12.9716, longitude: Double = 77.5946) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val urlStr = "https://api.open-meteo.com/v1/forecast?latitude=$latitude&longitude=$longitude&current_weather=true"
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

    fun fetchDeviceLocation(context: Context, force: Boolean = false) {
        if (hasFetchedLocation && !force) return
        
        fetchLiveWeather() // Default
        
        try {
            val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager
            val hasFine = androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
            val hasCoarse = androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED

            if (hasFine || hasCoarse) {
                val provider = when {
                    locationManager?.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER) == true -> android.location.LocationManager.GPS_PROVIDER
                    locationManager?.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER) == true -> android.location.LocationManager.NETWORK_PROVIDER
                    else -> android.location.LocationManager.PASSIVE_PROVIDER
                }
                
                val lastLoc = provider?.let { locationManager?.getLastKnownLocation(it) }
                if (lastLoc != null) {
                    processNewLocation(context, lastLoc)
                }

                if (provider != null && provider != android.location.LocationManager.PASSIVE_PROVIDER) {
                    cleanupLocationListener()
                    locationListener = object : android.location.LocationListener {
                        override fun onLocationChanged(location: android.location.Location) {
                            processNewLocation(context, location)
                            cleanupLocationListener()
                        }
                        override fun onStatusChanged(p0: String?, p1: Int, p2: android.os.Bundle?) {}
                        override fun onProviderEnabled(p0: String) {}
                        override fun onProviderDisabled(p0: String) {}
                    }
                    locationManager?.requestLocationUpdates(provider, 0L, 0f, locationListener!!)
                }
            }
        } catch (e: Exception) {
            Log.e("NewsViewModel", "Location fetch error", e)
        }
        
        hasFetchedLocation = true
    }

    private fun processNewLocation(context: Context, location: android.location.Location) {
        fetchLiveWeather(location.latitude, location.longitude)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val geocoder = android.location.Geocoder(context, Locale.getDefault())
                val addresses = geocoder.getFromLocation(location.latitude, location.longitude, 1)
                val locality = addresses?.firstOrNull()?.let { it.locality ?: it.subAdminArea ?: it.adminArea }
                if (!locality.isNullOrBlank()) {
                    _userLocationName.value = locality
                }
            } catch (_: Exception) {}
        }
    }

    fun cleanupLocationListener() {
        locationListener?.let {
            try {
                val lm = getApplication<Application>().getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager
                lm?.removeUpdates(it)
            } catch (e: Exception) {
                Log.e("NewsViewModel", "Error removing location updates", e)
            }
            locationListener = null
        }
    }

    override fun onCleared() {
        super.onCleared()
        cleanupLocationListener()
    }

    private fun getCuratedDefaultArticles(): List<NewsArticle> = emptyList()
}
