package com.example.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.model.AppConfig
import com.example.model.NewsArticle
import com.example.model.UserProfile
import com.example.ui.theme.*
import com.example.ui.viewmodel.NewsViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CategoryItem(val name: String, val icon: String)

enum class FeedNavigationTab(val label: String) {
    HEADLINES("Headlines"),
    BREAKING("Breaking"),
    VIDEOS("Video Desk"),
    SAVED("Saved"),
    PROFILE("Profile")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PublicFeedScreen(
    viewModel: NewsViewModel,
    onNavigateToAdmin: () -> Unit,
    onArticleClick: (NewsArticle) -> Unit
) {
    val context = LocalContext.current
    val articles by viewModel.articles.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val selectedCategory by viewModel.selectedCategory.collectAsState()
    val selectedLanguage by viewModel.selectedLanguage.collectAsState()
    val bookmarkedIds by viewModel.bookmarkedIds.collectAsState()
    val likedIds by viewModel.likedIds.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val appConfig by viewModel.appConfig.collectAsState()
    
    val currentUserProfile by viewModel.currentUserProfile.collectAsState()
    val allComments by viewModel.allComments.collectAsState()
    val currentUserStreak by viewModel.currentUserStreak.collectAsState()
    val streakBanner by viewModel.streakMilestoneBanner.collectAsState()
    val inAppNotifications by viewModel.inAppNotifications.collectAsState()
    val unreadNotificationCount by viewModel.unreadNotificationCount.collectAsState()
    val userLocationName by viewModel.userLocationName.collectAsState()
    val userTemperature by viewModel.userTemperature.collectAsState()
    val weatherIcon by viewModel.weatherIcon.collectAsState()
    val currentUser by viewModel.currentUser.collectAsState()
    
    val credentialManager = remember { androidx.credentials.CredentialManager.create(context) }
    val scope = rememberCoroutineScope()
    var isSigningInGoogle by remember { mutableStateOf(false) }
    var showProfileEditDialog by remember { mutableStateOf(false) }
    var showStreakDialog by remember { mutableStateOf(false) }
    var showNotificationsDialog by remember { mutableStateOf(false) }
    var showWeatherCityDialog by remember { mutableStateOf(false) }
    var isSearchExpanded by remember { mutableStateOf(false) }
    val feedListState = rememberLazyListState()

    if (showWeatherCityDialog) {
        WeatherCityPickerDialog(
            currentCity = userLocationName,
            onSelectCity = { chosenCity ->
                viewModel.selectWeatherCity(chosenCity)
                showWeatherCityDialog = false
                android.widget.Toast.makeText(context, "Weather updated for $chosenCity", android.widget.Toast.LENGTH_SHORT).show()
            },
            onDismiss = { showWeatherCityDialog = false }
        )
    }

    if (showStreakDialog) {
        UserStreakDetailsDialog(
            streak = currentUserStreak,
            onDismiss = { showStreakDialog = false }
        )
    }

    if (showNotificationsDialog) {
        NotificationsCenterDialog(
            notifications = inAppNotifications,
            unreadCount = unreadNotificationCount,
            onOpenNotification = { notif ->
                viewModel.markNotificationRead(notif.articleId)
                showNotificationsDialog = false
                val target = viewModel.findArticleById(notif.articleId)
                if (target != null) {
                    onArticleClick(target)
                } else {
                    viewModel.removeNotificationForDeletedArticle(notif.articleId)
                    android.widget.Toast.makeText(context, "Story was deleted and removed from notifications.", android.widget.Toast.LENGTH_SHORT).show()
                }
            },
            onMarkAllRead = { viewModel.markAllNotificationsRead() },
            onClearAll = { viewModel.clearAllNotifications() },
            onDismiss = { showNotificationsDialog = false }
        )
    }

    if (showProfileEditDialog) {
        val activeProfile = currentUserProfile ?: UserProfile(
            id = currentUser?.uid ?: "local_reader",
            email = currentUser?.email ?: "",
            displayName = currentUser?.displayName ?: "",
            role = "READER"
        )
        UserProfileSetupDialog(
            userProfile = activeProfile,
            isFirstLaunch = false,
            onDismiss = { showProfileEditDialog = false },
            onSaveProfile = { updatedProfile ->
                viewModel.updateUserProfile(
                    updatedProfile,
                    onSuccess = {
                        showProfileEditDialog = false
                        android.widget.Toast.makeText(context, "Regional preferences saved!", android.widget.Toast.LENGTH_SHORT).show()
                    },
                    onError = { err ->
                        android.widget.Toast.makeText(context, err, android.widget.Toast.LENGTH_LONG).show()
                    }
                )
            }
        )
    }

    var showSettingsDialog by remember { mutableStateOf(false) }
    var showSecretPinDialog by remember { mutableStateOf(false) }
    var dismissedUpdateSession by remember { mutableStateOf(false) }
    var showAppUpdateModal by remember { mutableStateOf(false) }
    val hasAcceptedTerms by viewModel.hasAcceptedTerms.collectAsState()
    var termsChecked by remember(hasAcceptedTerms) { mutableStateOf(hasAcceptedTerms) }
    var showFullTermsPreview by remember { mutableStateOf(!hasAcceptedTerms) }
    var attemptedAutoSignIn by remember { mutableStateOf(false) }
    var showStartupSignInDialog by remember(currentUser) { mutableStateOf(currentUser == null) }

    LaunchedEffect(currentUser, hasAcceptedTerms) {
        if (currentUser != null) {
            showStartupSignInDialog = false
        } else if (hasAcceptedTerms && !attemptedAutoSignIn) {
            attemptedAutoSignIn = true
            isSigningInGoogle = true
            com.example.util.GoogleSignInHelper.attemptAutoSignIn(
                context = context,
                credentialManager = credentialManager,
                scope = scope,
                onSuccess = { user ->
                    isSigningInGoogle = false
                    showStartupSignInDialog = false
                    viewModel.loadUserProfile(user)
                },
                onUnauthenticated = {
                    isSigningInGoogle = false
                    showStartupSignInDialog = true
                }
            )
        } else {
            showStartupSignInDialog = true
        }
    }

    if (showStartupSignInDialog) {
        val effectiveTerms = appConfig.termsAndConditionsNote.ifBlank {
            com.example.model.AppConfig.DEFAULT_TERMS_AND_CONDITIONS
        }
        var startupSignInError by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { /* mandatory */ },
            properties = androidx.compose.ui.window.DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .background(PrimaryIndigo, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Lock, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (!hasAcceptedTerms) "Welcome to ${appConfig.appName}" else "Google Sign-In Required",
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 18.sp
                        )
                        if (!hasAcceptedTerms) {
                            Text(
                                text = "Terms & Conditions • First-Time Login",
                                style = MaterialTheme.typography.labelSmall,
                                color = PrimaryIndigo,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = if (!hasAcceptedTerms) {
                            "Before signing in with Google for the first time, please review and accept our Terms & Conditions."
                        } else {
                            "Please sign in with Google to access live news, discussions, and updates."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
                    )

                    if (!hasAcceptedTerms || showFullTermsPreview) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Description,
                                        contentDescription = null,
                                        tint = PrimaryIndigo,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "Terms & Conditions",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = PrimaryIndigo
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 100.dp, max = 180.dp)
                                        .verticalScroll(rememberScrollState())
                                ) {
                                    Text(
                                        text = effectiveTerms,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                                        lineHeight = 18.sp,
                                        modifier = Modifier.testTag("terms_conditions_note_text")
                                    )
                                }
                            }
                        }
                    }

                    if (!hasAcceptedTerms) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { termsChecked = !termsChecked }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = termsChecked,
                                onCheckedChange = { termsChecked = it },
                                modifier = Modifier.testTag("terms_accept_checkbox")
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "I have read and agree to the ${appConfig.appName} Terms & Conditions.",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    } else {
                        TextButton(
                            onClick = { showFullTermsPreview = !showFullTermsPreview },
                            modifier = Modifier.align(Alignment.Start)
                        ) {
                            Text(
                                text = if (showFullTermsPreview) "Hide Terms & Conditions" else "View Terms & Conditions",
                                fontSize = 12.sp
                            )
                        }
                    }

                    if (isSigningInGoogle) {
                        Spacer(modifier = Modifier.height(4.dp))
                        CircularProgressIndicator(modifier = Modifier.size(36.dp), color = PrimaryIndigo)
                        Text("Signing in with Google...", style = MaterialTheme.typography.bodySmall, color = PrimaryIndigo)
                    }

                    if (!startupSignInError.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = startupSignInError.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.acceptTermsAndConditions()
                        startupSignInError = null
                        isSigningInGoogle = true
                        com.example.util.GoogleSignInHelper.signIn(
                            context = context,
                            credentialManager = credentialManager,
                            scope = scope,
                            onSuccess = { user ->
                                isSigningInGoogle = false
                                startupSignInError = null
                                showStartupSignInDialog = false
                                viewModel.loadUserProfile(user)
                                android.widget.Toast.makeText(context, "✅ Successfully Done! Signed in as ${user.displayName?.ifBlank { user.email } ?: user.email}", android.widget.Toast.LENGTH_SHORT).show()
                            },
                            onError = { err ->
                                isSigningInGoogle = false
                                startupSignInError = err
                                android.widget.Toast.makeText(context, err, android.widget.Toast.LENGTH_LONG).show()
                            },
                            onCancelled = {
                                isSigningInGoogle = false
                            }
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .testTag("startup_google_signin_button"),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryIndigo),
                    enabled = !isSigningInGoogle && termsChecked
                ) {
                    Icon(Icons.Default.Login, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (termsChecked) "Accept & Sign in with Google" else "Accept Terms to Sign In",
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        maxLines = 2,
                        textAlign = TextAlign.Center
                    )
                }
            }
        )
    }

    fun normalizeVersion(v: String): String = AppConfig.normalizeVersion(v)

    val currentAppVersion = com.example.BuildConfig.VERSION_NAME
    val currentAppVersionCode = com.example.BuildConfig.VERSION_CODE
    val prefs = remember { context.getSharedPreferences("cityvoice_prefs", android.content.Context.MODE_PRIVATE) }
    var dismissedVersion by remember { mutableStateOf(prefs.getString("dismissed_version", "") ?: "") }
    
    var activeNavTab by remember { mutableStateOf(FeedNavigationTab.HEADLINES) }
    val themeMode by viewModel.themeMode.collectAsState()

    androidx.activity.compose.BackHandler(enabled = activeNavTab != FeedNavigationTab.HEADLINES) {
        activeNavTab = FeedNavigationTab.HEADLINES
    }

    val effectiveUpdateConfig by viewModel.effectiveUpdateConfig.collectAsState()
    val githubLatestRelease by viewModel.githubLatestRelease.collectAsState()
    val githubCheckState by viewModel.githubCheckState.collectAsState()
    val inviteDownloadUrl = remember(githubLatestRelease, effectiveUpdateConfig, appConfig) {
        viewModel.resolveGitHubPagesUrl().ifBlank { viewModel.resolveDirectInviteDownloadUrl() }
    }
    LaunchedEffect(activeNavTab) {
        if (activeNavTab == FeedNavigationTab.PROFILE &&
            githubLatestRelease == null &&
            viewModel.hasConfiguredGitHubReleaseSource()
        ) {
            viewModel.checkForGitHubUpdates(force = false)
        }
    }

    LaunchedEffect(
        effectiveUpdateConfig.updateBroadcastActive,
        effectiveUpdateConfig.latestVersion,
        effectiveUpdateConfig.latestVersionCode,
        effectiveUpdateConfig.activeReleaseId,
        effectiveUpdateConfig.isAppSuspended,
        effectiveUpdateConfig.updateApkUrl
    ) {
        val identityKey = effectiveUpdateConfig.updateIdentityKey()
        val isReady = effectiveUpdateConfig.isUpdateReadyForUser(currentAppVersion, currentAppVersionCode)
        if (isReady && dismissedVersion != identityKey) {
            dismissedUpdateSession = false
            showAppUpdateModal = true
        } else if (!isReady) {
            showAppUpdateModal = false
        }
    }


    // 5-Second Hold State Tracking on Brand Logo
    var isHoldingLogo by remember { mutableStateOf(false) }
    var holdProgress by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(isHoldingLogo) {
        if (isHoldingLogo) {
            val totalDurationMs = 10000L
            val stepMs = 50L
            var accumulated = 0L
            while (accumulated < totalDurationMs && isHoldingLogo) {
                delay(stepMs)
                accumulated += stepMs
                holdProgress = (accumulated.toFloat() / totalDurationMs).coerceIn(0f, 1f)
            }
            if (accumulated >= totalDurationMs && isHoldingLogo) {
                isHoldingLogo = false
                holdProgress = 0f
                showSecretPinDialog = true
            }
        } else {
            holdProgress = 0f
        }
    }

    // Live Weather (manual city selection — zero device location access)
    LaunchedEffect(Unit) {
        viewModel.fetchLiveWeather()
    }

    val categories = remember {
        listOf(
            CategoryItem("All", "⚡"),
            CategoryItem("Local", "🏙️"),
            CategoryItem("Politics", "🏛️"),
            CategoryItem("Weather", "🌦️"),
            CategoryItem("Culture", "🎭"),
            CategoryItem("Tech", "🚀"),
            CategoryItem("Crime", "🚨"),
            CategoryItem("Sports", "⚽"),
            CategoryItem("Business", "💼")
        )
    }

    val mainLanguages = remember {
        listOf(
            "All" to "All",
            "Kannada" to "ಕನ್ನಡ",
            "English" to "English",
            "Telugu" to "తెలుగు",
            "Hindi" to "हिंदी"
        )
    }

    // Filter articles according to search, category, language, and active bottom tab
    val filteredArticles = articles.filter { article ->
        val matchesSearch = searchQuery.isBlank() ||
                article.title.contains(searchQuery, ignoreCase = true) ||
                article.summary.contains(searchQuery, ignoreCase = true) ||
                article.content.contains(searchQuery, ignoreCase = true) ||
                article.location.contains(searchQuery, ignoreCase = true) ||
                article.authorName.contains(searchQuery, ignoreCase = true) ||
                article.category.contains(searchQuery, ignoreCase = true)

        val matchesCategory = selectedCategory == "All" || article.category.equals(selectedCategory, ignoreCase = true)
        val matchesLanguage = selectedLanguage == "All" || article.language.equals(selectedLanguage, ignoreCase = true)

        val matchesTab = when (activeNavTab) {
            FeedNavigationTab.HEADLINES -> true
            FeedNavigationTab.BREAKING -> article.isBreaking || article.newsType == "BREAKING" || article.newsType == "SCROLLING_TICKER"
            FeedNavigationTab.VIDEOS -> article.isVideoArticle
            FeedNavigationTab.SAVED -> bookmarkedIds.contains(article.id)
            FeedNavigationTab.PROFILE -> false
        }

        matchesSearch && matchesCategory && matchesLanguage && matchesTab
    }

    val liveArticleIds = remember(articles) { articles.map { it.id }.toSet() }
    val activeSavedCount = remember(bookmarkedIds, liveArticleIds) { bookmarkedIds.count { it in liveArticleIds } }
    val activeLikedCount = remember(likedIds, liveArticleIds) { likedIds.count { it in liveArticleIds } }
    val breakingCount = articles.count { it.isBreaking || it.newsType == "BREAKING" || it.newsType == "SCROLLING_TICKER" }
    val videoCount = articles.count { it.isVideoArticle }

    val todayFormatted = remember {
        SimpleDateFormat("EEE, MMM d", Locale.getDefault()).format(Date())
    }

    fun shareArticle(article: NewsArticle) {
        val downloadPageUrl = viewModel.resolveGitHubPagesUrl().ifBlank { inviteDownloadUrl }
        val linkFooter = if (downloadPageUrl.isNotBlank()) "\n\nDownload ${appConfig.appName} app:\n$downloadPageUrl" else ""
        val shareText = "${article.title}\n\n${article.summary.ifBlank { article.content.take(150) }}...\n\nRead more on ${appConfig.appName}$linkFooter"
        val sendIntent = Intent().apply {
            action = Intent.ACTION_SEND
            putExtra(Intent.EXTRA_TEXT, shareText)
            type = "text/plain"
        }
        val shareIntent = Intent.createChooser(sendIntent, "Share News Report via")
        try {
            context.startActivity(shareIntent)
        } catch (e: Exception) {
            /* ignore */
        }
    }

    fun watchVideo(article: NewsArticle) {
        val safeUri = com.example.util.SecurityHelper.safeHttpsYoutubeUri(article.youtubeUrl)
        if (safeUri != null) {
            val intent = Intent(Intent.ACTION_VIEW, safeUri)
            try {
                context.startActivity(intent)
            } catch (e: Exception) {
                onArticleClick(article)
            }
        } else {
            onArticleClick(article)
        }
    }

    if (appConfig.isAppSuspended) {
        AppSuspendedView(
            appConfig = appConfig,
            onOpenAdminGateway = onNavigateToAdmin
        )
    } else {
        Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
        topBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.98f),
                tonalElevation = 2.dp,
                shadowElevation = 1.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    val user = currentUser
                    val userEmail = user?.email?.trim()?.lowercase().orEmpty()
                    val isSuperAdmin = userEmail == "echo.cloud76@gmail.com"
                    val isStaff = isSuperAdmin || (currentUserProfile != null && (currentUserProfile!!.isAdmin || currentUserProfile!!.isReporter))

                    // Single compact Top Bar row so the news feed gets maximum vertical screen space
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 4.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .then(
                                    if (isStaff) {
                                        Modifier.clickable { onNavigateToAdmin() }
                                    } else {
                                        Modifier.pointerInput(Unit) {
                                            detectTapGestures(
                                                onPress = {
                                                    isHoldingLogo = true
                                                    try {
                                                        tryAwaitRelease()
                                                    } finally {
                                                        isHoldingLogo = false
                                                    }
                                                }
                                            )
                                        }
                                    }
                                )
                                .padding(2.dp)
                                .testTag("app_branding_logo")
                        ) {
                            Surface(
                                modifier = Modifier.requiredSize(34.dp),
                                shape = RoundedCornerShape(10.dp),
                                color = PrimaryIndigo,
                                shadowElevation = 2.dp
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    if (appConfig.customLogoUrl.isNotBlank()) {
                                        CityVoiceImage(
                                            source = appConfig.customLogoUrl,
                                            contentDescription = "Logo",
                                            contentScale = ContentScale.Crop,
                                            showBrandedFallbackOnError = false,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.Campaign,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                    if (holdProgress > 0.05f) {
                                        CircularProgressIndicator(
                                            progress = { holdProgress },
                                            color = Color.White,
                                            strokeWidth = 2.5.dp,
                                            modifier = Modifier.size(28.dp)
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.width(8.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = appConfig.appName,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.ExtraBold,
                                        letterSpacing = (-0.4).sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    Spacer(modifier = Modifier.width(5.dp))
                                    LivePulseDot()
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text(
                                        text = "LIVE",
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = LiveBroadcastRed,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                                Text(
                                    text = if (isStaff) "Tap for Studio Portal" else todayFormatted,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isStaff) PrimaryIndigo else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = if (isStaff) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        // Compact right actions: Search toggle + Streak + Bell + Settings
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            if (activeNavTab != FeedNavigationTab.PROFILE) {
                                IconButton(
                                    onClick = {
                                        if (isSearchExpanded && searchQuery.isNotBlank()) {
                                            viewModel.setSearchQuery("")
                                        }
                                        isSearchExpanded = !isSearchExpanded
                                    },
                                    modifier = Modifier.testTag("toggle_search_button")
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(
                                                if (isSearchExpanded || searchQuery.isNotBlank()) {
                                                    PrimaryIndigo.copy(alpha = 0.16f)
                                                } else {
                                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                                                }
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = if (isSearchExpanded || searchQuery.isNotBlank()) Icons.Default.Close else Icons.Outlined.Search,
                                            contentDescription = if (isSearchExpanded) "Close search" else "Search news",
                                            tint = if (isSearchExpanded || searchQuery.isNotBlank()) PrimaryIndigo else MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }

                            IconButton(
                                onClick = { showNotificationsDialog = true },
                                modifier = Modifier.testTag("notifications_bell_button")
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            if (unreadNotificationCount > 0) PrimaryIndigo.copy(alpha = 0.16f)
                                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    BadgedBox(
                                        badge = {
                                            if (unreadNotificationCount > 0) {
                                                Badge(containerColor = LiveBroadcastRed) {
                                                    Text(
                                                        text = if (unreadNotificationCount > 9) "9+" else "$unreadNotificationCount",
                                                        fontSize = 9.sp,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                }
                                            }
                                        }
                                    ) {
                                        Icon(
                                            imageVector = if (unreadNotificationCount > 0) Icons.Filled.NotificationsActive else Icons.Outlined.Notifications,
                                            contentDescription = "News Notifications",
                                            tint = if (unreadNotificationCount > 0) PrimaryIndigo else MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }

                            IconButton(
                                onClick = { showSettingsDialog = true },
                                modifier = Modifier.testTag("settings_button")
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Tune,
                                        contentDescription = "Settings",
                                        tint = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Expandable Search Bar (hidden during normal browsing to maximize news area)
                    AnimatedVisibility(visible = activeNavTab != FeedNavigationTab.PROFILE && (isSearchExpanded || searchQuery.isNotBlank())) {
                        Box(modifier = Modifier.padding(top = 8.dp)) {
                            GoogleNewsSearchBar(
                                query = searchQuery,
                                onQueryChange = viewModel::setSearchQuery,
                                onClear = {
                                    viewModel.setSearchQuery("")
                                    isSearchExpanded = false
                                }
                            )
                        }
                    }
                }
            }
        },
        bottomBar = {
            // M3 NavigationBar handles WindowInsets.navigationBars natively (avoid double padding)
            NavigationBar(
                modifier = Modifier.fillMaxWidth(),
                containerColor = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp
            ) {
                NavigationBarItem(
                    selected = activeNavTab == FeedNavigationTab.HEADLINES,
                    onClick = { activeNavTab = FeedNavigationTab.HEADLINES },
                    icon = {
                        Icon(
                            imageVector = if (activeNavTab == FeedNavigationTab.HEADLINES) Icons.Filled.Newspaper else Icons.Outlined.Newspaper,
                            contentDescription = "Headlines"
                        )
                    },
                    label = { Text("Headlines", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = PrimaryIndigo,
                        indicatorColor = PrimaryIndigo.copy(alpha = 0.15f)
                    )
                )

                NavigationBarItem(
                    selected = activeNavTab == FeedNavigationTab.BREAKING,
                    onClick = { activeNavTab = FeedNavigationTab.BREAKING },
                    icon = {
                        BadgedBox(
                            badge = {
                                if (breakingCount > 0) {
                                    Badge(containerColor = LiveBroadcastRed) {
                                        Text("$breakingCount", fontSize = 9.sp)
                                    }
                                }
                            }
                        ) {
                            Icon(
                                imageVector = if (activeNavTab == FeedNavigationTab.BREAKING) Icons.Filled.FlashOn else Icons.Outlined.FlashOn,
                                contentDescription = "Breaking"
                            )
                        }
                    },
                    label = { Text("Breaking", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = LiveBroadcastRed,
                        indicatorColor = LiveBroadcastRed.copy(alpha = 0.15f)
                    )
                )

                NavigationBarItem(
                    selected = activeNavTab == FeedNavigationTab.VIDEOS,
                    onClick = { activeNavTab = FeedNavigationTab.VIDEOS },
                    icon = {
                        BadgedBox(
                            badge = {
                                if (videoCount > 0) {
                                    Badge(containerColor = VideoPlayRed) {
                                        Text("$videoCount", fontSize = 9.sp)
                                    }
                                }
                            }
                        ) {
                            Icon(
                                imageVector = if (activeNavTab == FeedNavigationTab.VIDEOS) Icons.Filled.PlayCircle else Icons.Outlined.PlayCircle,
                                contentDescription = "Video Desk"
                            )
                        }
                    },
                    label = { Text("Videos", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = VideoPlayRed,
                        indicatorColor = VideoPlayRed.copy(alpha = 0.15f)
                    )
                )

                NavigationBarItem(
                    selected = activeNavTab == FeedNavigationTab.SAVED,
                    onClick = { activeNavTab = FeedNavigationTab.SAVED },
                    icon = {
                        BadgedBox(
                            badge = {
                                if (activeSavedCount > 0) {
                                    Badge(containerColor = AccentAmber) {
                                        Text("$activeSavedCount", fontSize = 9.sp)
                                    }
                                }
                            }
                        ) {
                            Icon(
                                imageVector = if (activeNavTab == FeedNavigationTab.SAVED) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                                contentDescription = "Saved"
                            )
                        }
                    },
                    label = { Text("Saved", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = AccentAmber,
                        indicatorColor = AccentAmber.copy(alpha = 0.15f)
                    )
                )

                NavigationBarItem(
                    selected = activeNavTab == FeedNavigationTab.PROFILE,
                    onClick = { activeNavTab = FeedNavigationTab.PROFILE },
                    icon = {
                        Icon(
                            imageVector = if (activeNavTab == FeedNavigationTab.PROFILE) Icons.Filled.AccountCircle else Icons.Outlined.AccountCircle,
                            contentDescription = "Profile"
                        )
                    },
                    label = { Text("Profile", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = PrimaryIndigo,
                        indicatorColor = PrimaryIndigo.copy(alpha = 0.15f)
                    )
                )
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(padding)
                .imePadding()
        ) {
            if (activeNavTab == FeedNavigationTab.PROFILE) {
                UserProfilePageView(
                    userProfile = currentUserProfile,
                    currentUser = currentUser,
                    onSignInWithGoogle = {
                        if (!hasAcceptedTerms) {
                            showStartupSignInDialog = true
                        } else {
                            isSigningInGoogle = true
                            com.example.util.GoogleSignInHelper.signIn(
                                context = context,
                                credentialManager = credentialManager,
                                scope = scope,
                                onSuccess = { user ->
                                    isSigningInGoogle = false
                                    viewModel.loadUserProfile(user)
                                    android.widget.Toast.makeText(context, "✅ Successfully Done! Signed in as ${user.displayName ?: user.email}.", android.widget.Toast.LENGTH_SHORT).show()
                                },
                                onError = { err ->
                                    isSigningInGoogle = false
                                    android.widget.Toast.makeText(context, err, android.widget.Toast.LENGTH_LONG).show()
                                },
                                onCancelled = {
                                    isSigningInGoogle = false
                                }
                            )
                        }
                    },
                    onEditProfile = { showProfileEditDialog = true },
                    onOpenAdmin = onNavigateToAdmin,
                    onSignOut = {
                        viewModel.detachObserversBeforeSignOut()
                        com.example.util.GoogleSignInHelper.signOutAsync(credentialManager, scope) {
                            viewModel.loadUserProfile(null)
                            android.widget.Toast.makeText(context, "Signed out successfully", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    },
                    isSigningIn = isSigningInGoogle,
                    likedCount = activeLikedCount,
                    savedCount = activeSavedCount,
                    commentsCount = allComments.count { it.userId == (currentUser?.uid ?: "") || (it.userEmail.isNotBlank() && it.userEmail.equals(currentUser?.email, ignoreCase = true)) },
                    userStreak = currentUserStreak,
                    onOpenStreakDetails = { showStreakDialog = true },
                    appName = appConfig.appName.ifBlank { "CityVoice" },
                    inviteDownloadUrl = inviteDownloadUrl,
                    isRefreshingInviteLink = githubCheckState is com.example.ui.viewmodel.GitHubReleaseCheckState.Checking,
                    onRefreshInviteLink = {
                        viewModel.checkForGitHubUpdates(force = true)
                    }
                )
            } else {
                val user = currentUser
                val userEmail = user?.email?.trim()?.lowercase().orEmpty()
                val isSuperAdmin = userEmail == "echo.cloud76@gmail.com"
                val isStaff = isSuperAdmin || (currentUserProfile != null && (currentUserProfile!!.isAdmin || currentUserProfile!!.isReporter))
                val tickerArticles = remember(articles) {
                    (articles.filter { it.isBreaking || it.newsType == "SCROLLING_TICKER" || it.newsType == "BREAKING" } + articles.take(5)).distinctBy { it.id }
                }
                val isUpdateAvailable = effectiveUpdateConfig.isUpdateReadyForUser(currentAppVersion, currentAppVersionCode) && !dismissedUpdateSession
                val latestStory = articles.firstOrNull()
                val displayArticles = remember(filteredArticles) { filteredArticles.distinctBy { it.id } }

                // All feed chrome (weather, ticker, streak banner, language & category pills, JUST IN,
                // section header) scrolls naturally inside LazyColumn so every phone screen size gets
                // full-height uninterrupted reading & scrolling.
                Box(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = feedListState,
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth()
                            .widthIn(max = 680.dp)
                            .align(Alignment.TopCenter),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 24.dp)
                    ) {
                        // Compact edition & weather strip (scrolls away naturally)
                        item(key = "header_meta_weather") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 8.dp)
                                ) {
                                    if (isStaff) {
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = PrimaryIndigo.copy(alpha = 0.14f),
                                            modifier = Modifier.clickable { onNavigateToAdmin() }
                                        ) {
                                            Text(
                                                text = if (isSuperAdmin) "ADMIN" else "REPORTER",
                                                color = PrimaryIndigo,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.ExtraBold,
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = todayFormatted,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    } else {
                                        Text(
                                            text = "Verified Local & Public News",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    UserStreakPill(
                                        streak = currentUserStreak,
                                        onClick = { showStreakDialog = true }
                                    )

                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                                        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)),
                                        modifier = Modifier
                                            .clickable { showWeatherCityDialog = true }
                                            .testTag("weather_pill")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.LocationCity,
                                                contentDescription = "Weather City",
                                                tint = SecondaryTeal,
                                                modifier = Modifier.size(13.dp)
                                            )
                                            Spacer(modifier = Modifier.width(3.dp))
                                            Text(
                                                text = userLocationName,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.widthIn(max = 96.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            AnimatedWeatherStatus(
                                                weatherIcon = weatherIcon,
                                                userTemperature = userTemperature
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Right-to-Left Live Flash / Scrolling Ticker
                        if ((tickerArticles.isNotEmpty() || appConfig.scrollingMarqueeText.isNotBlank()) && activeNavTab != FeedNavigationTab.SAVED) {
                            item(key = "header_ticker") {
                                ScrollingNewsMarquee(
                                    articles = tickerArticles,
                                    customMarqueeText = appConfig.scrollingMarqueeText,
                                    onArticleClick = onArticleClick
                                )
                            }
                        }

                        // Daily Active Streak Celebration Banner
                        if (!streakBanner.isNullOrBlank()) {
                            item(key = "header_streak_banner") {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = Color(0xFFFF6B35).copy(alpha = 0.13f),
                                    border = BorderStroke(1.dp, Color(0xFFFF6B35).copy(alpha = 0.35f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { showStreakDialog = true }
                                        .testTag("streak_milestone_banner")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp, end = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = streakBanner.orEmpty(),
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = Color(0xFFD84315),
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(
                                            onClick = { viewModel.dismissStreakBanner() }
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "Dismiss streak banner",
                                                tint = Color(0xFFD84315),
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // In-App Update Top Floating Alert Banner
                        if (isUpdateAvailable) {
                            item(key = "header_update_banner") {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = PrimaryIndigo.copy(alpha = 0.12f),
                                    border = BorderStroke(1.dp, PrimaryIndigo.copy(alpha = 0.35f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { showAppUpdateModal = true }
                                        .testTag("update_alert_banner")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                            Icon(
                                                imageVector = Icons.Default.RocketLaunch,
                                                contentDescription = null,
                                                tint = PrimaryIndigo,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Column {
                                                Text(
                                                    text = "Update Available: v${effectiveUpdateConfig.latestVersion}",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = FontWeight.Bold,
                                                    color = PrimaryIndigo
                                                )
                                                Text(
                                                    text = effectiveUpdateConfig.updateTitle.ifBlank { "Tap to install the latest CityVoice app version" },
                                                    style = MaterialTheme.typography.labelSmall,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }

                                        Button(
                                            onClick = { showAppUpdateModal = true },
                                            shape = RoundedCornerShape(10.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = PrimaryIndigo),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                        ) {
                                            Text("Update", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }

                        // Languages Bar (All, Kannada, English, Telugu, Hindi)
                        item(key = "header_languages") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                mainLanguages.forEach { (langKey, langDisplay) ->
                                    val isSelected = selectedLanguage.equals(langKey, ignoreCase = true)
                                    Surface(
                                        shape = RoundedCornerShape(20.dp),
                                        color = if (isSelected) PrimaryIndigo else MaterialTheme.colorScheme.surface,
                                        border = if (isSelected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(20.dp))
                                            .clickable { viewModel.setSelectedLanguage(langKey) }
                                    ) {
                                        Text(
                                            text = langDisplay,
                                            fontSize = 12.sp,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Category Chips (Dailyhunt & Google News style)
                        if (activeNavTab == FeedNavigationTab.HEADLINES) {
                            item(key = "header_categories") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    categories.forEach { cat ->
                                        val isSelected = selectedCategory.equals(cat.name, ignoreCase = true)
                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = if (isSelected) SecondaryTeal else MaterialTheme.colorScheme.surface,
                                            border = if (isSelected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(12.dp))
                                                .clickable { viewModel.setSelectedCategory(cat.name) }
                                                .testTag("category_tab_${cat.name}")
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(cat.icon, fontSize = 12.sp)
                                                Spacer(modifier = Modifier.width(5.dp))
                                                Text(
                                                    text = cat.name,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurface,
                                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Live Just In Flash Bar for Newest Posted Story
                        if (latestStory != null && activeNavTab == FeedNavigationTab.HEADLINES && searchQuery.isBlank()) {
                            item(key = "header_just_in") {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = BreakingRed.copy(alpha = 0.12f),
                                    border = BorderStroke(1.dp, BreakingRed.copy(alpha = 0.4f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable { onArticleClick(latestStory) }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(9.dp)
                                                .clip(CircleShape)
                                                .background(BreakingRed)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "JUST IN • ${latestStory.authorName}: ${latestStory.title}",
                                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = resolveFontFamily(latestStory.fontFamily)),
                                            fontWeight = FontWeight.Bold,
                                            color = BreakingRed,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = BreakingRed
                                        ) {
                                            Text(
                                                text = "TOP STORY",
                                                color = Color.White,
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Black,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Feed Section Header
                        item(key = "header_section_title") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = when (activeNavTab) {
                                        FeedNavigationTab.HEADLINES -> if (selectedCategory == "All") "Top Stories for You" else "$selectedCategory News"
                                        FeedNavigationTab.BREAKING -> "⚡ Live Breaking Flash"
                                        FeedNavigationTab.VIDEOS -> "🎥 Video Desk Reports"
                                        FeedNavigationTab.SAVED -> "🔖 Saved Bookmarks"
                                        FeedNavigationTab.PROFILE -> "👤 User Profile"
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.ExtraBold
                                )

                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = if (displayArticles.size == 1) "1 story" else "${displayArticles.size} stories",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    IconButton(onClick = { viewModel.refreshArticles() }) {
                                        Icon(
                                            imageVector = Icons.Default.Refresh,
                                            contentDescription = "Refresh stories",
                                            tint = PrimaryIndigo,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Main Feed Body
                        if (isLoading) {
                            item(key = "feed_loading") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(220.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(
                                        color = PrimaryIndigo,
                                        strokeWidth = 3.dp,
                                        modifier = Modifier.size(36.dp)
                                    )
                                }
                            }
                        } else if (displayArticles.isEmpty()) {
                            item(key = "feed_empty") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 48.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        modifier = Modifier.padding(24.dp)
                                    ) {
                                        Surface(
                                            shape = CircleShape,
                                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                            modifier = Modifier.size(64.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    imageVector = if (activeNavTab == FeedNavigationTab.SAVED) Icons.Outlined.BookmarkBorder else Icons.Outlined.SearchOff,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.size(28.dp)
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(14.dp))
                                        Text(
                                            text = if (activeNavTab == FeedNavigationTab.SAVED) "No bookmarks saved yet" else "No news reports found",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = if (activeNavTab == FeedNavigationTab.SAVED) "Tap the bookmark icon on any story to save it here" else "Try clearing search or language filters",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            textAlign = TextAlign.Center
                                        )
                                    }
                                }
                            }
                        } else {
                            itemsIndexed(
                                displayArticles,
                                key = { _, item -> item.id.ifBlank { "story_${item.hashCode()}" } }
                            ) { index, article ->
                                val isBookmarked = bookmarkedIds.contains(article.id)
                                val isLiked = likedIds.contains(article.id)
                                val commentsForArticle = allComments.count { it.articleId == article.id }

                                if (index == 0 && activeNavTab == FeedNavigationTab.HEADLINES && searchQuery.isBlank()) {
                                    GoogleNewsLeadHeroCard(
                                        article = article,
                                        commentsCount = commentsForArticle,
                                        isBookmarked = isBookmarked,
                                        isLiked = isLiked,
                                        onBookmarkClick = { viewModel.toggleBookmark(article.id) },
                                        onLikeClick = {
                                            if (currentUser == null) {
                                                android.widget.Toast.makeText(context, "Please sign in with Google to like reports.", android.widget.Toast.LENGTH_SHORT).show()
                                                showStartupSignInDialog = true
                                            } else {
                                                val nowLiked = viewModel.toggleLike(article.id, article.title)
                                                android.widget.Toast.makeText(context, if (nowLiked) "❤️ Liked report" else "Like removed", android.widget.Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                        onShareClick = { shareArticle(article) },
                                        onWatchVideo = { watchVideo(article) },
                                        onClick = { onArticleClick(article) }
                                    )
                                } else if (article.isVideoArticle) {
                                    DailyhuntVideoCard(
                                        article = article,
                                        commentsCount = commentsForArticle,
                                        isBookmarked = isBookmarked,
                                        isLiked = isLiked,
                                        onBookmarkClick = { viewModel.toggleBookmark(article.id) },
                                        onLikeClick = {
                                            if (currentUser == null) {
                                                android.widget.Toast.makeText(context, "Please sign in with Google to like reports.", android.widget.Toast.LENGTH_SHORT).show()
                                                showStartupSignInDialog = true
                                            } else {
                                                val nowLiked = viewModel.toggleLike(article.id, article.title)
                                                android.widget.Toast.makeText(context, if (nowLiked) "❤️ Liked report" else "Like removed", android.widget.Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                        onShareClick = { shareArticle(article) },
                                        onWatchVideo = { watchVideo(article) },
                                        onClick = { onArticleClick(article) }
                                    )
                                } else {
                                    GoogleNewsCompactRowCard(
                                        article = article,
                                        commentsCount = commentsForArticle,
                                        isBookmarked = isBookmarked,
                                        isLiked = isLiked,
                                        onBookmarkClick = { viewModel.toggleBookmark(article.id) },
                                        onLikeClick = {
                                            if (currentUser == null) {
                                                android.widget.Toast.makeText(context, "Please sign in with Google to like reports.", android.widget.Toast.LENGTH_SHORT).show()
                                                showStartupSignInDialog = true
                                            } else {
                                                val nowLiked = viewModel.toggleLike(article.id, article.title)
                                                android.widget.Toast.makeText(context, if (nowLiked) "❤️ Liked report" else "Like removed", android.widget.Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                        onShareClick = { shareArticle(article) },
                                        onClick = { onArticleClick(article) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

    // Settings Dialog
    if (showSettingsDialog) {
        val activeUpdateRole = viewModel.currentUpdateRoleKey(currentUserProfile)
        val visibleGitHubRelease = githubLatestRelease?.takeIf { rel ->
            com.example.util.GitHubReleaseService.isReleaseVisibleToRole(
                audienceChannel = rel.audienceChannel,
                isPrerelease = rel.isPrerelease,
                roleKey = activeUpdateRole
            )
        }
        val channelLabel = when (activeUpdateRole) {
            com.example.util.GitHubReleaseService.ROLE_KEY_SUPER_ADMIN -> "Super Admin (All Builds)"
            com.example.util.GitHubReleaseService.ROLE_KEY_REPORTER -> "Reporter Beta & Live"
            else -> "Live Release (Readers)"
        }
        SettingsDialog(
            appConfig = effectiveUpdateConfig,
            currentThemeMode = themeMode,
            onThemeChange = { viewModel.setThemeMode(it) },
            githubLatestRelease = visibleGitHubRelease,
            updateChannelLabel = channelLabel,
            onCheckForUpdatesNow = { onResult ->
                if (viewModel.hasConfiguredGitHubReleaseSource()) {
                    viewModel.checkForGitHubUpdates(force = true) { res ->
                        res.fold(
                            onSuccess = { rel ->
                                val isVisible = com.example.util.GitHubReleaseService.isReleaseVisibleToRole(
                                    audienceChannel = rel.audienceChannel,
                                    isPrerelease = rel.isPrerelease,
                                    roleKey = viewModel.currentUpdateRoleKey()
                                )
                                val isNewer = isVisible && com.example.util.GitHubReleaseService.isReleaseNewerThan(
                                    rel.versionName,
                                    rel.versionCode,
                                    currentAppVersion,
                                    currentAppVersionCode
                                )
                                if (isNewer) {
                                    dismissedVersion = ""
                                    dismissedUpdateSession = false
                                    prefs.edit().remove("dismissed_version").apply()
                                    showAppUpdateModal = true
                                    onResult("🚀 Update v${rel.versionName} (Build ${rel.versionCode}) is ready! Tap 'Update App' to install.")
                                } else {
                                    onResult("✅ You are on the latest release (v$currentAppVersion Build $currentAppVersionCode).")
                                }
                            },
                            onFailure = { err ->
                                onResult("⚠️ Could not check for updates: ${err.localizedMessage ?: "Network error"}")
                            }
                        )
                    }
                } else {
                    val cfg = effectiveUpdateConfig
                    val cloudBuildText = if (cfg.latestVersionCode > 0) " (Build ${cfg.latestVersionCode})" else ""
                    val msg = when {
                        cfg.isUpdateReadyForUser(currentAppVersion, currentAppVersionCode) ->
                            "🚀 New Update v${cfg.latestVersion}$cloudBuildText is ready for direct install!"
                        else ->
                            "✅ You have the latest version (v$currentAppVersion Build $currentAppVersionCode)."
                    }
                    onResult(msg)
                }
            },
            onDismiss = { showSettingsDialog = false }
        )
    }

    // Secret 5-second Hold PIN Dialog
    if (showSecretPinDialog) {
        SecretPinDialog(
            onDismiss = { showSecretPinDialog = false },
            onVerifyPin = { enteredPin -> viewModel.verifySecretPin(enteredPin) },
            onPinSuccess = {
                showSecretPinDialog = false
                onNavigateToAdmin()
            }
        )
    }

    // Real-Time Firebase / GitHub Releases In-App Update Dialog
    if (showAppUpdateModal && !dismissedUpdateSession && !appConfig.isAppSuspended) {
        AppUpdateDialog(
            appConfig = effectiveUpdateConfig,
            onDismiss = {
                showAppUpdateModal = false
                dismissedUpdateSession = true
                val newDismissed = effectiveUpdateConfig.updateIdentityKey()
                prefs.edit().putString("dismissed_version", newDismissed).apply()
                dismissedVersion = newDismissed
            }
        )
    }
}

// ---------------------------------------------------------------------------
// 🌟 Google News & Dailyhunt Premium Components
// ---------------------------------------------------------------------------

@Composable
private fun LivePulseDot() {
    val infiniteTransition = rememberInfiniteTransition(label = "pulse_live")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 0.85f,
        targetValue = 1.3f,
        animationSpec = infiniteRepeatable(
            animation = tween(850),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_scale"
    )
    Box(
        modifier = Modifier
            .size(7.dp)
            .scale(pulseScale)
            .clip(CircleShape)
            .background(LiveBroadcastRed)
    )
}

@Composable
private fun AnimatedWeatherStatus(weatherIcon: String, userTemperature: String) {
    val infiniteTransition = rememberInfiniteTransition(label = "weather_anim")
    val weatherRotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 15f,
        animationSpec = infiniteRepeatable(
            animation = tween(2000, easing = androidx.compose.animation.core.LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "weather_rotate"
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = weatherIcon,
            fontSize = 13.sp,
            modifier = Modifier.graphicsLayer { rotationZ = weatherRotation }
        )
        Spacer(modifier = Modifier.width(3.dp))
        Text(
            text = userTemperature,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.ExtraBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
fun GoogleNewsSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = null,
                tint = PrimaryIndigo,
                modifier = Modifier.size(19.dp)
            )

            Spacer(modifier = Modifier.width(10.dp))

            TextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = {
                    Text(
                        "Search stories, city, topics...",
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                    )
                },
                modifier = Modifier
                    .weight(1f)
                    .testTag("search_input"),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent
                ),
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium
            )

            if (query.isNotEmpty()) {
                IconButton(onClick = onClear) {
                    Icon(Icons.Default.Close, contentDescription = "Clear", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

/**
 * Lead Spotlight Hero Card (Google News "Briefing Lead Story")
 */
@Composable
fun GoogleNewsLeadHeroCard(
    article: NewsArticle,
    commentsCount: Int = 0,
    isBookmarked: Boolean,
    isLiked: Boolean,
    onBookmarkClick: () -> Unit,
    onLikeClick: () -> Unit,
    onShareClick: () -> Unit,
    onWatchVideo: () -> Unit,
    onClick: () -> Unit
) {
    val thumbnail = article.effectiveThumbnail

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .clickable(onClick = onClick)
            .testTag("lead_hero_card_${article.id}"),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f))
    ) {
        Column {
            if (thumbnail.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .heightIn(min = 160.dp, max = 230.dp)
                ) {
                    CityVoiceImage(
                        source = thumbnail,
                        contentDescription = article.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )

                    // Scrim gradient
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        Color.Black.copy(alpha = 0.45f),
                                        Color.Transparent,
                                        Color.Black.copy(alpha = 0.8f)
                                    )
                                )
                            )
                    )

                    // Top Badges
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f, fill = false),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = PrimaryIndigo.copy(alpha = 0.95f),
                                shadowElevation = 2.dp
                            ) {
                                Text(
                                    text = "TOP STORY • ${article.category.uppercase()}",
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }

                            if (article.isBreaking || article.newsType == "BREAKING") {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = LiveBroadcastRed.copy(alpha = 0.95f),
                                    shadowElevation = 2.dp
                                ) {
                                    Text(
                                        text = "BREAKING",
                                        color = Color.White,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        maxLines = 1,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                                    )
                                }
                            } else if (article.newsType == "SCROLLING_TICKER") {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = SecondaryTeal.copy(alpha = 0.95f),
                                    shadowElevation = 2.dp
                                ) {
                                    Text(
                                        text = "TICKER",
                                        color = Color.White,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        maxLines = 1,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }

                        if (article.isVideoArticle) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = VideoPlayRed.copy(alpha = 0.95f),
                                modifier = Modifier.clickable(onClick = onWatchVideo)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(13.dp))
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text("VIDEO", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                }
                            }
                        }
                    }

                    // Bottom metadata inside hero image
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.LocationOn, contentDescription = null, tint = Color.White.copy(alpha = 0.9f), modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "${article.location} • ${article.language.uppercase()} • ${article.formattedPublishedTime}",
                            color = Color.White.copy(alpha = 0.95f),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Column(modifier = Modifier.padding(16.dp)) {
                val heroFontFamily = resolveFontFamily(article.fontFamily)
                Text(
                    text = article.title,
                    style = MaterialTheme.typography.titleLarge.copy(fontFamily = heroFontFamily),
                    fontWeight = FontWeight.Bold,
                    lineHeight = 25.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = article.summary.ifBlank { article.content },
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = heroFontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 20.sp
                )

                Spacer(modifier = Modifier.height(14.dp))

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f), thickness = 0.8.dp)

                Spacer(modifier = Modifier.height(8.dp))

                // Action Bar: Author, Likes, Bookmark, Share
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(PrimaryIndigo.copy(alpha = 0.15f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = article.authorName.take(1).uppercase(),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = PrimaryIndigo
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = article.authorName,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (article.showViews) {
                            Icon(
                                imageVector = Icons.Outlined.Visibility,
                                contentDescription = "Views",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                text = "${article.viewsCount}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                        }

                        if (article.showComments) {
                            Icon(
                                imageVector = Icons.Outlined.ModeComment,
                                contentDescription = "Comments",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                text = "$commentsCount",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                        }

                        // Like Button (if enabled by reporter)
                        if (article.showLikes) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(onClick = onLikeClick)
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            ) {
                                Icon(
                                    imageVector = if (isLiked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                                    contentDescription = "Like",
                                    tint = if (isLiked) LiveBroadcastRed else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(3.dp))
                                Text(
                                    text = "${article.likesCount}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isLiked) LiveBroadcastRed else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }

                        // Bookmark Button (48dp touch target)
                        IconButton(onClick = onBookmarkClick) {
                            Icon(
                                imageVector = if (isBookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                                contentDescription = "Bookmark",
                                tint = if (isBookmarked) AccentAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        // Share Button (48dp touch target)
                        IconButton(onClick = onShareClick) {
                            Icon(
                                imageVector = Icons.Outlined.Share,
                                contentDescription = "Share",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Signature Google News 2-Column Magazine Card
 * Left: Category pill, headline, author, reading time. Right: 1:1 rounded square thumbnail.
 */
@Composable
fun GoogleNewsCompactRowCard(
    article: NewsArticle,
    commentsCount: Int = 0,
    isBookmarked: Boolean,
    isLiked: Boolean,
    onBookmarkClick: () -> Unit,
    onLikeClick: () -> Unit,
    onShareClick: () -> Unit,
    onClick: () -> Unit
) {
    val thumbnail = article.effectiveThumbnail

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .testTag("news_row_card_${article.id}"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Left Column: Text & Meta
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = PrimaryIndigo.copy(alpha = 0.1f)
                        ) {
                            Text(
                                text = "${article.language.uppercase()} • ${article.category.uppercase()}",
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                color = PrimaryIndigo,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }

                        if (article.isBreaking || article.newsType == "BREAKING") {
                            Spacer(modifier = Modifier.width(6.dp))
                            Badge(containerColor = LiveBroadcastRed) {
                                Text("FLASH", fontSize = 8.sp, fontWeight = FontWeight.Bold)
                            }
                        } else if (article.newsType == "SCROLLING_TICKER") {
                            Spacer(modifier = Modifier.width(6.dp))
                            Badge(containerColor = SecondaryTeal) {
                                Text("TICKER", fontSize = 8.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    val compactFontFamily = resolveFontFamily(article.fontFamily)
                    Text(
                        text = article.title,
                        style = MaterialTheme.typography.titleMedium.copy(fontFamily = compactFontFamily),
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 20.sp
                    )

                    if (article.summary.isNotBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = article.summary,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = compactFontFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            lineHeight = 16.sp
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = "📍 ${article.location} • ${article.formattedPublishedTime} • ${(article.content.length / 220).coerceAtLeast(1)} min read",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Right Column: 1:1 Rounded Square Thumbnail
                if (thumbnail.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .size(92.dp)
                            .clip(RoundedCornerShape(14.dp))
                    ) {
                        CityVoiceImage(
                            source = thumbnail,
                            contentDescription = article.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )

                        if (article.isVideoArticle) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(VideoPlayRed.copy(alpha = 0.85f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Footer: Author & Quick Action Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "By ${article.authorName}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 6.dp)
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (article.showViews) {
                        Icon(
                            imageVector = Icons.Outlined.Visibility,
                            contentDescription = "Views",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = "${article.viewsCount}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                    }

                    if (article.showComments) {
                        Icon(
                            imageVector = Icons.Outlined.ModeComment,
                            contentDescription = "Comments",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = "$commentsCount",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                    }

                    if (article.showLikes) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(onClick = onLikeClick)
                                .padding(horizontal = 5.dp, vertical = 4.dp)
                        ) {
                            Icon(
                                imageVector = if (isLiked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                                contentDescription = "Like",
                                tint = if (isLiked) LiveBroadcastRed else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                text = "${article.likesCount}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isLiked) LiveBroadcastRed else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                    }

                    IconButton(onClick = onBookmarkClick) {
                        Icon(
                            imageVector = if (isBookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                            contentDescription = "Bookmark",
                            tint = if (isBookmarked) AccentAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(17.dp)
                        )
                    }

                    IconButton(onClick = onShareClick) {
                        Icon(
                            imageVector = Icons.Outlined.Share,
                            contentDescription = "Share",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Dedicated Dailyhunt Video Card with Auto YouTube Playback
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DailyhuntVideoCard(
    article: NewsArticle,
    commentsCount: Int = 0,
    isBookmarked: Boolean,
    isLiked: Boolean,
    onBookmarkClick: () -> Unit,
    onLikeClick: () -> Unit,
    onShareClick: () -> Unit,
    onWatchVideo: () -> Unit,
    onClick: () -> Unit
) {
    val thumbnail = article.effectiveThumbnail

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .testTag("video_card_${article.id}"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        border = BorderStroke(1.dp, VideoPlayRed.copy(alpha = 0.25f))
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .heightIn(min = 160.dp, max = 260.dp)
            ) {
                CityVoiceImage(
                    source = thumbnail,
                    contentDescription = article.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )

                // Dark gradient overlay
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.75f))
                            )
                        )
                )

                // Big Centered YouTube Play Button
                Surface(
                    shape = CircleShape,
                    color = VideoPlayRed.copy(alpha = 0.92f),
                    shadowElevation = 6.dp,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(52.dp)
                        .clickable(onClick = onWatchVideo)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.PlayArrow, contentDescription = "Play Video", tint = Color.White, modifier = Modifier.size(30.dp))
                    }
                }

                // Top YouTube, Language, Category & Report Type Badges
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .fillMaxWidth()
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color.Black.copy(alpha = 0.72f),
                        modifier = Modifier.weight(1f, fill = false).padding(end = 6.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.VideoLibrary, contentDescription = null, tint = VideoPlayRed, modifier = Modifier.size(13.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "${article.language.uppercase()} • ${article.category.uppercase()}",
                                color = Color.White,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (article.isBreaking || article.newsType == "BREAKING") {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = LiveBroadcastRed.copy(alpha = 0.95f)
                        ) {
                            Text(
                                text = "BREAKING",
                                color = Color.White,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.ExtraBold,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                            )
                        }
                    } else if (article.newsType == "SCROLLING_TICKER") {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = SecondaryTeal.copy(alpha = 0.95f)
                        ) {
                            Text(
                                text = "TICKER",
                                color = Color.White,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.ExtraBold,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                // Bottom Views, Location & Published Time
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (article.showViews) {
                        Icon(Icons.Default.Visibility, contentDescription = null, tint = Color.White, modifier = Modifier.size(13.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    Text(
                        text = buildString {
                            if (article.showViews) append("${article.viewsCount} views • ")
                            append(article.location)
                            append(" • ")
                            append(article.formattedPublishedTime)
                        },
                        color = Color.White.copy(alpha = 0.95f),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Column(modifier = Modifier.padding(14.dp)) {
                val videoFontFamily = resolveFontFamily(article.fontFamily)
                Text(
                    text = article.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontFamily = videoFontFamily),
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                if (article.summary.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = article.summary,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = videoFontFamily),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 17.sp
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "By ${article.authorName}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(8.dp))

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    OutlinedButton(
                        onClick = onWatchVideo,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, VideoPlayRed),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.heightIn(min = 40.dp)
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, tint = VideoPlayRed, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Watch", color = VideoPlayRed, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (article.showComments) {
                            Icon(
                                imageVector = Icons.Outlined.ModeComment,
                                contentDescription = "Comments",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                text = "$commentsCount",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                        }

                        if (article.showLikes) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(onClick = onLikeClick)
                                    .padding(horizontal = 5.dp, vertical = 4.dp)
                            ) {
                                Icon(
                                    imageVector = if (isLiked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                                    contentDescription = "Like",
                                    tint = if (isLiked) LiveBroadcastRed else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(3.dp))
                                Text(
                                    text = "${article.likesCount}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isLiked) LiveBroadcastRed else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }

                        IconButton(onClick = onBookmarkClick) {
                            Icon(
                                imageVector = if (isBookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                                contentDescription = "Bookmark",
                                tint = if (isBookmarked) AccentAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(17.dp)
                            )
                        }

                        IconButton(onClick = onShareClick) {
                            Icon(
                                imageVector = Icons.Outlined.Share,
                                contentDescription = "Share",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AppSuspendedView(
    appConfig: AppConfig,
    onOpenAdminGateway: () -> Unit
) {
    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }
    DisposableEffect(Unit) {
        val listener = com.google.firebase.auth.FirebaseAuth.AuthStateListener { fa ->
            currentUser = fa.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }
    val isSuperAdmin = currentUser?.email?.equals("echo.cloud76@gmail.com", ignoreCase = true) == true

    var showPinDialog by remember { mutableStateOf(false) }
    var enteredPin by remember { mutableStateOf("") }
    var pinError by remember { mutableStateOf(false) }

    val displayMessage = remember(appConfig.suspensionMessage, appConfig.appName) {
        if (appConfig.suspensionMessage.isNotBlank()) appConfig.suspensionMessage
        else "The ${appConfig.appName} service is currently undergoing scheduled maintenance. Regular news feeds and app services are temporarily unavailable. Please check back later."
    }

    var isHoldingLogo by remember { mutableStateOf(false) }
    var holdProgress by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(isHoldingLogo) {
        if (isHoldingLogo) {
            val totalDurationMs = 10000L
            val stepMs = 50L
            var accumulated = 0L
            while (accumulated < totalDurationMs && isHoldingLogo) {
                kotlinx.coroutines.delay(stepMs)
                accumulated += stepMs
                holdProgress = (accumulated.toFloat() / totalDurationMs).coerceIn(0f, 1f)
            }
            if (isHoldingLogo && holdProgress >= 1f) {
                isHoldingLogo = false
                holdProgress = 0f
                if (isSuperAdmin) {
                    onOpenAdminGateway()
                } else {
                    showPinDialog = true
                }
            }
        } else {
            holdProgress = 0f
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 480.dp),
            shape = RoundedCornerShape(26.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.5.dp, Color.Red.copy(alpha = 0.35f)),
            elevation = CardDefaults.cardElevation(defaultElevation = 6.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Secret 10-second hold on Maintenance Logo
                Box(
                    modifier = Modifier
                        .size(96.dp)
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onPress = {
                                    isHoldingLogo = true
                                    try {
                                        tryAwaitRelease()
                                    } finally {
                                        isHoldingLogo = false
                                    }
                                }
                            )
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (holdProgress > 0f) {
                        CircularProgressIndicator(
                            progress = { holdProgress },
                            modifier = Modifier.size(96.dp),
                            color = PrimaryIndigo,
                            strokeWidth = 4.dp
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(80.dp)
                            .clip(CircleShape)
                            .background(if (holdProgress > 0f) PrimaryIndigo.copy(alpha = 0.2f) else Color.Red.copy(alpha = 0.12f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (holdProgress > 0f) Icons.Default.LockOpen else Icons.Default.Block,
                            contentDescription = "Maintenance Icon",
                            tint = if (holdProgress > 0f) PrimaryIndigo else Color.Red,
                            modifier = Modifier.size(46.dp)
                        )
                    }
                }

                if (isHoldingLogo && holdProgress > 0f) {
                    val remainingSec = kotlin.math.ceil((1f - holdProgress) * 10).toInt().coerceAtLeast(1)
                    Text(
                        text = "Authenticating... Hold for ${remainingSec}s",
                        style = MaterialTheme.typography.labelSmall,
                        color = PrimaryIndigo,
                        fontWeight = FontWeight.Bold
                    )
                }

                Text(
                    text = "App Temporarily Suspended",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center
                )

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = displayMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        lineHeight = 22.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(16.dp)
                    )
                }

                if (appConfig.helpContactEmail.isNotBlank()) {
                    Text(
                        text = "Contact Support: ${appConfig.helpContactEmail}",
                        style = MaterialTheme.typography.labelMedium,
                        color = PrimaryIndigo,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }

    if (showPinDialog) {
        AlertDialog(
            onDismissRequest = {
                showPinDialog = false
                enteredPin = ""
                pinError = false
            },
            title = {
                Text("Administrator Verification", fontWeight = FontWeight.Bold)
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.verticalScroll(rememberScrollState())
                ) {
                    Text("Enter the 4-digit administrator security PIN to open the management portal.")
                    OutlinedTextField(
                        value = enteredPin,
                        onValueChange = {
                            if (it.length <= 6) {
                                enteredPin = it
                                pinError = false
                            }
                        },
                        label = { Text("Admin PIN") },
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        isError = pinError,
                        supportingText = if (pinError) { { Text("Invalid PIN or temporarily locked", color = MaterialTheme.colorScheme.error) } } else null,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val correctPin = appConfig.secretPin.ifBlank { "7676" }
                        when (com.example.util.SecurityHelper.verifyGatewayPin(enteredPin, correctPin)) {
                            is com.example.util.PinVerifyResult.Success -> {
                                showPinDialog = false
                                enteredPin = ""
                                onOpenAdminGateway()
                            }
                            else -> {
                                pinError = true
                            }
                        }
                    }
                ) {
                    Text("Unlock")
                }
            },
            dismissButton = {
                TextButton(onClick = { showPinDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WeatherCityPickerDialog(
    currentCity: String,
    onSelectCity: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var customCity by remember(currentCity) { mutableStateOf(currentCity) }
    val presetCities = remember {
        listOf(
            "Bengaluru", "Mysuru", "Mangaluru", "Hubballi",
            "Belagavi", "Davanagere", "Shivamogga", "Kalaburagi",
            "Tumakuru", "Udupi", "Ballari", "Hyderabad", "Chennai", "Mumbai"
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.LocationCity, contentDescription = null, tint = SecondaryTeal)
                Text("Select Weather City", fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Choose your city manually for live weather updates. No device or background location is ever accessed.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = customCity,
                    onValueChange = { customCity = it },
                    label = { Text("City Name") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("weather_city_input"),
                    shape = RoundedCornerShape(12.dp)
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    presetCities.forEach { city ->
                        FilterChip(
                            selected = customCity.equals(city, ignoreCase = true),
                            onClick = { customCity = city },
                            label = { Text(city, fontSize = 11.sp) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSelectCity(customCity.trim().ifBlank { "Bengaluru" }) },
                colors = ButtonDefaults.buttonColors(containerColor = PrimaryIndigo),
                modifier = Modifier.testTag("weather_city_save_button")
            ) {
                Text("Update Weather", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
