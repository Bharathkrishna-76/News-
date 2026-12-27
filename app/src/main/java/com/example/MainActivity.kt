package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.model.NewsArticle
import com.example.ui.screens.AdminAuthScreen
import com.example.ui.screens.AdminReportsScreen
import com.example.ui.screens.AppIntegrityErrorView
import com.example.ui.screens.AppSuspendedView
import com.example.ui.screens.ArticleDetailScreen
import com.example.ui.screens.CityVoiceSplashScreen
import com.example.ui.screens.InAppNewsAlertBanner
import com.example.ui.screens.PublicFeedScreen
import com.example.ui.theme.CityVoiceTheme
import com.example.ui.viewmodel.NewsViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.auth

sealed class Screen {
    object Feed : Screen()
    data class Detail(val article: NewsArticle) : Screen()
    object AdminAuth : Screen()
    object AdminReports : Screen()
}

class MainActivity : ComponentActivity() {

    private var pendingArticleIdState by mutableStateOf<String?>(null)
    private var pendingInviteLinkState by mutableStateOf(false)
    private var pendingOpenAppUpdateState by mutableStateOf(false)
    private var pendingAutoStartUpdateState by mutableStateOf(false)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val extraId = intent.getStringExtra(com.example.util.AppNotificationHelper.EXTRA_ARTICLE_ID)
        if (com.example.util.SecurityHelper.isSafeFirestoreDocId(extraId)) {
            pendingArticleIdState = extraId?.trim()
        }
        if (intent.getBooleanExtra(com.example.util.AppNotificationHelper.EXTRA_OPEN_APP_UPDATE, false)) {
            pendingOpenAppUpdateState = true
            pendingAutoStartUpdateState = intent.getBooleanExtra(
                com.example.util.AppNotificationHelper.EXTRA_AUTO_START_UPDATE,
                true
            )
        }
        val uri = intent.data
        if (com.example.util.SecurityHelper.isValidInviteDeepLink(uri)) {
            pendingInviteLinkState = true
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            com.example.util.DownloadHelper.registerInstallReceiver(this)
        } catch (e: Exception) {
            if (BuildConfig.DEBUG) {
                android.util.Log.w("MainActivity", "Install receiver registration bypassed: ${e.message}")
            }
        }

        try {
            com.example.util.AppNotificationHelper.initChannels(this)
        } catch (_: Exception) {}

        try {
            if (com.google.firebase.FirebaseApp.getApps(this).isEmpty()) {
                val options = com.google.firebase.FirebaseOptions.fromResource(this)
                if (options != null) {
                    com.google.firebase.FirebaseApp.initializeApp(this, options)
                } else {
                    com.google.firebase.FirebaseApp.initializeApp(this)
                }
            }
        } catch (e: Exception) {
            if (BuildConfig.DEBUG) {
                android.util.Log.w("MainActivity", "FirebaseApp init handled: ${e.message}")
            }
        }

        enableEdgeToEdge()

        val inviteUri = intent?.data
        val isInviteLink = com.example.util.SecurityHelper.isValidInviteDeepLink(inviteUri)
        val rawArticleId = intent?.getStringExtra(com.example.util.AppNotificationHelper.EXTRA_ARTICLE_ID)
        pendingArticleIdState = if (com.example.util.SecurityHelper.isSafeFirestoreDocId(rawArticleId)) {
            rawArticleId?.trim()
        } else {
            null
        }
        if (intent?.getBooleanExtra(com.example.util.AppNotificationHelper.EXTRA_OPEN_APP_UPDATE, false) == true) {
            pendingOpenAppUpdateState = true
            pendingAutoStartUpdateState = intent.getBooleanExtra(
                com.example.util.AppNotificationHelper.EXTRA_AUTO_START_UPDATE,
                true
            )
        }

        setContent {
            val viewModel: NewsViewModel = viewModel()

            // Request Notification permission on Android 13+ (API 33)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                val permissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                    androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
                ) { granted ->
                    if (granted) {
                        viewModel.retryUpdateNotificationIfReady()
                    }
                }
                
                LaunchedEffect(Unit) {
                    val hasNotif = androidx.core.content.ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        android.Manifest.permission.POST_NOTIFICATIONS
                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                    if (!hasNotif) {
                        permissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            }

            // Keep user persistent login session across app relaunches until explicit logout
            LaunchedEffect(Unit) {
                val existingAuthUser = Firebase.auth.currentUser
                if (existingAuthUser != null) {
                    viewModel.loadUserProfile(existingAuthUser)
                }
            }

            val themeMode by viewModel.themeMode.collectAsState()
            val appConfig by viewModel.appConfig.collectAsState()
            val effectiveUpdateConfig by viewModel.effectiveUpdateConfig.collectAsState()
            val systemDark = isSystemInDarkTheme()
            val isDark = com.example.data.NewsRepository.resolveIsDarkTheme(themeMode, systemDark)

            // Automatically check GitHub Releases on launch, notification click, and app resume
            val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
            LaunchedEffect(pendingOpenAppUpdateState, appConfig.githubReleasesEnabled, appConfig.githubRepoOwner, appConfig.githubRepoName) {
                if (viewModel.hasConfiguredGitHubReleaseSource()) {
                    viewModel.checkForGitHubUpdates(force = pendingOpenAppUpdateState)
                }
            }
            DisposableEffect(lifecycleOwner) {
                val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                    if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && viewModel.hasConfiguredGitHubReleaseSource()) {
                        viewModel.checkForGitHubUpdates(force = false)
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }

            CityVoiceTheme(
                darkTheme = isDark,
                defaultFontFamilyName = appConfig.defaultFontFamily
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    val integrityReport = remember {
                        com.example.util.SecurityHelper.inspectAppIntegrity(this@MainActivity)
                    }
                    if (!integrityReport.isHealthy) {
                        LaunchedEffect(integrityReport) {
                            viewModel.logAppIntegrityWarning(integrityReport)
                        }
                        AppIntegrityErrorView(report = integrityReport)
                    } else {
                    var currentScreen by remember {
                        mutableStateOf<Screen>(
                            if (isInviteLink) {
                                val currentUser = Firebase.auth.currentUser
                                val isVerifiedSuperAdmin = currentUser != null &&
                                    currentUser.isEmailVerified &&
                                    currentUser.email.equals("echo.cloud76@gmail.com", ignoreCase = true)
                                if (isVerifiedSuperAdmin) {
                                    viewModel.loadUserProfile(currentUser)
                                    Screen.AdminReports
                                } else {
                                    // Fail-closed: always verify invite & staff role via AdminAuthScreen
                                    Screen.AdminAuth
                                }
                            } else {
                                Screen.Feed
                            }
                        )
                    }

                    val articlesList by viewModel.articles.collectAsState()
                    val activeInAppNotification by viewModel.activeInAppNotification.collectAsState()
                    val currentUserProfile by viewModel.currentUserProfile.collectAsState()
                    var showSplash by rememberSaveable {
                        mutableStateOf(
                            !isInviteLink &&
                                !pendingOpenAppUpdateState &&
                                pendingArticleIdState.isNullOrBlank()
                        )
                    }
                    LaunchedEffect(pendingOpenAppUpdateState, pendingInviteLinkState, pendingArticleIdState) {
                        if (pendingOpenAppUpdateState || pendingInviteLinkState || !pendingArticleIdState.isNullOrBlank()) {
                            showSplash = false
                        }
                    }
                    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }
                    DisposableEffect(Unit) {
                        val listener = com.google.firebase.auth.FirebaseAuth.AuthStateListener { firebaseAuth ->
                            currentUser = firebaseAuth.currentUser
                        }
                        Firebase.auth.addAuthStateListener(listener)
                        onDispose {
                            Firebase.auth.removeAuthStateListener(listener)
                        }
                    }
                    val isSuperAdminUser = currentUser?.isEmailVerified == true &&
                        currentUser?.email?.equals("echo.cloud76@gmail.com", ignoreCase = true) == true

                    // Fail-closed route guard: immediately evict unauthenticated, unverified,
                    // reader, deactivated, or license-expired users from Screen.AdminReports.
                    LaunchedEffect(currentScreen, currentUser, currentUserProfile) {
                        if (currentScreen is Screen.AdminReports) {
                            val user = currentUser
                            if (user == null || !user.isEmailVerified) {
                                currentScreen = Screen.Feed
                            } else if (!isSuperAdminUser) {
                                val profile = currentUserProfile
                                if (profile != null && profile.id == user.uid) {
                                    val allowedStaff = (profile.isAdmin || profile.isReporter) &&
                                        profile.isActive &&
                                        !profile.isLicenseExpired &&
                                        !profile.status.equals("BLOCKED", ignoreCase = true) &&
                                        !profile.status.equals("EXPIRED", ignoreCase = true)
                                    if (!allowedStaff) {
                                        currentScreen = Screen.Feed
                                    }
                                }
                            }
                        }
                    }

                    // Universal Root Killswitch:
                    // When app is suspended, block ALL non-Admin mobile screens (Readers AND Reporters, even if on AdminReports) immediately!
                    // Only verified SuperAdmin (echo.cloud76@gmail.com) can stay in AdminReports, or AdminAuth to sign in as Admin.
                    val isBlockedBySuspend = appConfig.isAppSuspended &&
                        !(isSuperAdminUser && currentScreen is Screen.AdminReports) &&
                        currentScreen !is Screen.AdminAuth

                    LaunchedEffect(pendingInviteLinkState, currentUser, currentUserProfile) {
                        if (pendingInviteLinkState) {
                            val user = Firebase.auth.currentUser
                            val profile = currentUserProfile
                            val isVerifiedSa = user?.isEmailVerified == true &&
                                user.email?.equals("echo.cloud76@gmail.com", ignoreCase = true) == true
                            val isStaff = isVerifiedSa || (
                                user?.isEmailVerified == true &&
                                    profile != null &&
                                    profile.id == user.uid &&
                                    (profile.isAdmin || profile.isReporter) &&
                                    profile.isActive &&
                                    !profile.isLicenseExpired
                                )
                            currentScreen = if (user != null && isStaff) {
                                viewModel.loadUserProfile(user)
                                Screen.AdminReports
                            } else {
                                Screen.AdminAuth
                            }
                            pendingInviteLinkState = false
                        }
                    }

                    val deletedIds by viewModel.deletedArticleIds.collectAsState()
                    LaunchedEffect(pendingArticleIdState, articlesList, deletedIds, isBlockedBySuspend) {
                        val targetId = pendingArticleIdState
                        if (!targetId.isNullOrBlank() && !isBlockedBySuspend) {
                            if (targetId in deletedIds) {
                                viewModel.removeNotificationForDeletedArticle(targetId)
                                pendingArticleIdState = null
                            } else {
                                val match = articlesList.find { it.id == targetId }
                                if (match != null) {
                                    viewModel.markNotificationRead(match.id)
                                    currentScreen = Screen.Detail(match)
                                    pendingArticleIdState = null
                                }
                            }
                        }
                    }

                    Box(modifier = Modifier.fillMaxSize()) {
                        if (isBlockedBySuspend) {
                            AppSuspendedView(
                                appConfig = appConfig,
                                onOpenAdminGateway = {
                                    val user = Firebase.auth.currentUser
                                    val isSa = user?.isEmailVerified == true &&
                                        user.email?.equals("echo.cloud76@gmail.com", ignoreCase = true) == true
                                    if (user != null && isSa) {
                                        viewModel.loadUserProfile(user)
                                        currentScreen = Screen.AdminReports
                                    } else {
                                        currentScreen = Screen.AdminAuth
                                    }
                                }
                            )
                        } else {
                            // Handle back press
                            BackHandler(enabled = currentScreen !is Screen.Feed) {
                                currentScreen = Screen.Feed
                            }

                            when (val screen = currentScreen) {
                                is Screen.Feed -> {
                                    PublicFeedScreen(
                                        viewModel = viewModel,
                                        onNavigateToAdmin = {
                                            val user = Firebase.auth.currentUser
                                            val profile = viewModel.currentUserProfile.value
                                            val isSuperAdmin = user?.isEmailVerified == true &&
                                                user.email?.equals("echo.cloud76@gmail.com", ignoreCase = true) == true
                                            val isStaff = isSuperAdmin || (
                                                user?.isEmailVerified == true &&
                                                    profile != null &&
                                                    profile.id == user.uid &&
                                                    (profile.isAdmin || profile.isReporter) &&
                                                    profile.isActive &&
                                                    !profile.isLicenseExpired
                                                )
                                            if (user != null && isStaff) {
                                                viewModel.loadUserProfile(user)
                                                currentScreen = Screen.AdminReports
                                            } else {
                                                currentScreen = Screen.AdminAuth
                                            }
                                        },
                                        onArticleClick = { article ->
                                            currentScreen = Screen.Detail(article)
                                        }
                                    )
                                }
                                is Screen.Detail -> {
                                    ArticleDetailScreen(
                                        article = screen.article,
                                        viewModel = viewModel,
                                        onBack = { currentScreen = Screen.Feed }
                                    )
                                }
                                is Screen.AdminAuth -> {
                                    AdminAuthScreen(
                                        viewModel = viewModel,
                                        onAuthSuccess = {
                                            currentScreen = Screen.AdminReports
                                        },
                                        onBack = { currentScreen = Screen.Feed }
                                    )
                                }
                                is Screen.AdminReports -> {
                                    AdminReportsScreen(
                                        viewModel = viewModel,
                                        onBack = { currentScreen = Screen.Feed },
                                        onSignOut = { currentScreen = Screen.Feed }
                                    )
                                }
                            }

                            // Floating Live In-App News Notification Banner (triggers when Reporters or Admin publish news)
                            if (currentScreen !is Screen.AdminAuth) {
                                InAppNewsAlertBanner(
                                    notification = activeInAppNotification,
                                    onOpenArticle = { notif ->
                                        viewModel.markNotificationRead(notif.articleId)
                                        val found = viewModel.findArticleById(notif.articleId)
                                        if (found != null) {
                                            currentScreen = Screen.Detail(found)
                                        } else {
                                            viewModel.removeNotificationForDeletedArticle(notif.articleId)
                                        }
                                    },
                                    onDismiss = { viewModel.dismissActiveInAppNotification() },
                                    modifier = Modifier.align(Alignment.TopCenter)
                                )
                            }

                            // Direct Update Modal triggered by clicking the Android App Update Notification
                            if (pendingOpenAppUpdateState && effectiveUpdateConfig.hasUploadedApkUrl && !appConfig.isAppSuspended) {
                                com.example.ui.screens.AppUpdateDialog(
                                    appConfig = effectiveUpdateConfig,
                                    autoStartDownload = pendingAutoStartUpdateState,
                                    onDismiss = {
                                        pendingOpenAppUpdateState = false
                                        pendingAutoStartUpdateState = false
                                    }
                                )
                            }

                            // Global floating update alert for Admin/Reporter dashboard and Detail screens
                            // (PublicFeedScreen already shows its own top banner & dialog)
                            var showGlobalUpdateModal by remember { mutableStateOf(false) }
                            var dismissedGlobalUpdateKey by remember { mutableStateOf("") }
                            val globalUpdateKey = effectiveUpdateConfig.updateIdentityKey()
                            val globalUpdateReady = !pendingOpenAppUpdateState &&
                                !appConfig.isAppSuspended &&
                                (currentScreen is Screen.AdminReports || currentScreen is Screen.Detail) &&
                                effectiveUpdateConfig.isUpdateReadyForUser(
                                    BuildConfig.VERSION_NAME,
                                    BuildConfig.VERSION_CODE
                                )
                            if (globalUpdateReady && dismissedGlobalUpdateKey != globalUpdateKey) {
                                Surface(
                                    onClick = { showGlobalUpdateModal = true },
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    tonalElevation = 6.dp,
                                    shadowElevation = 6.dp,
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .navigationBarsPadding()
                                        .displayCutoutPadding()
                                        .imePadding()
                                        .widthIn(max = 560.dp)
                                        .padding(horizontal = 16.dp, vertical = 16.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                                    ) {
                                        Text(
                                            text = "🚀 Update v${effectiveUpdateConfig.latestVersion} (Build ${effectiveUpdateConfig.latestVersionCode}) ready — Tap to install",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.weight(1f)
                                        )
                                        TextButton(
                                            onClick = { dismissedGlobalUpdateKey = globalUpdateKey }
                                        ) {
                                            Text("Later")
                                        }
                                    }
                                }
                            }
                            if (showGlobalUpdateModal && effectiveUpdateConfig.hasUploadedApkUrl && !appConfig.isAppSuspended) {
                                com.example.ui.screens.AppUpdateDialog(
                                    appConfig = effectiveUpdateConfig,
                                    autoStartDownload = false,
                                    onDismiss = {
                                        showGlobalUpdateModal = false
                                        dismissedGlobalUpdateKey = globalUpdateKey
                                    }
                                )
                            }
                        }

                        // Content-driven animated broadcast splash screen on cold start
                        // (runs over live feed so Firestore stories load underneath with zero wait)
                        AnimatedVisibility(
                            visible = showSplash,
                            exit = fadeOut(animationSpec = tween(durationMillis = 420)) +
                                scaleOut(targetScale = 1.06f, animationSpec = tween(durationMillis = 420)),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            CityVoiceSplashScreen(
                                appConfig = appConfig,
                                articles = articlesList,
                                onSplashFinished = { showSplash = false }
                            )
                        }
                    }
                    }
                }
            }
        }
    }
}
