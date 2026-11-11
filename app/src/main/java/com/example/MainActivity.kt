package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.model.NewsArticle
import com.example.ui.screens.AdminAuthScreen
import com.example.ui.screens.AdminReportsScreen
import com.example.ui.screens.AppSuspendedView
import com.example.ui.screens.ArticleDetailScreen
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
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            com.example.util.DownloadHelper.registerInstallReceiver(this)
        } catch (e: Exception) {
            android.util.Log.w("MainActivity", "Install receiver registration bypassed: ${e.message}")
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
            android.util.Log.w("MainActivity", "FirebaseApp init handled: ${e.message}")
        }

        enableEdgeToEdge()

        val inviteUri = intent?.data
        val isInviteLink = inviteUri?.scheme == "cityvoice" && inviteUri.host == "invite"

        setContent {
            val viewModel: NewsViewModel = viewModel()

            // Request Notification permission on Android 13+ (API 33)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                val permissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                    androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
                ) { /* permission result handled */ }
                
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
            val systemDark = isSystemInDarkTheme()
            val isDark = when (themeMode) {
                "DARK" -> true
                "LIGHT" -> false
                else -> systemDark
            }

            CityVoiceTheme(darkTheme = isDark) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    var currentScreen by remember { 
                        mutableStateOf<Screen>(
                            if (isInviteLink) {
                                val currentUser = Firebase.auth.currentUser
                                if (currentUser != null) {
                                    viewModel.loadUserProfile(currentUser)
                                    Screen.AdminReports
                                } else {
                                    Screen.AdminAuth
                                }
                            } else {
                                Screen.Feed
                            }
                        ) 
                    }

                    val appConfig by viewModel.appConfig.collectAsState()

                    // Universal Root Killswitch:
                    // When app is suspended, lock out ALL screens (Feed, Detail, etc.) on ALL mobile devices immediately!
                    // Only AdminAuth and AdminReports are allowed so admin (echo.cloud76@gmail.com) or reporters can enter via the 10-second hold.
                    if (appConfig.isAppSuspended && currentScreen !is Screen.AdminReports && currentScreen !is Screen.AdminAuth) {
                        AppSuspendedView(
                            appConfig = appConfig,
                            onOpenAdminGateway = {
                                val user = Firebase.auth.currentUser
                                if (user != null) {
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
                                        val isSuperAdmin = user?.email?.equals("echo.cloud76@gmail.com", ignoreCase = true) == true
                                        val isStaff = isSuperAdmin || profile?.isAdmin == true || profile?.isReporter == true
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
                    }
                }
            }
        }
    }
}
