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
            if (com.google.firebase.FirebaseApp.getApps(this).isEmpty()) {
                val options = com.google.firebase.FirebaseOptions.Builder()
                    .setApplicationId(packageName)
                    .setProjectId("cityvoice-app")
                    .setApiKey("dummy-api-key")
                    .build()
                com.google.firebase.FirebaseApp.initializeApp(this, options)
            }
        } catch (e: Exception) {
            android.util.Log.w("MainActivity", "FirebaseApp init handled: ${e.message}")
        }

        enableEdgeToEdge()

        val inviteUri = intent?.data
        val isInviteLink = inviteUri?.scheme == "cityvoice" && inviteUri.host == "invite"

        setContent {
            val viewModel: NewsViewModel = viewModel()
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

                    LaunchedEffect(appConfig.isAppSuspended) {
                        if (appConfig.isAppSuspended && currentScreen is Screen.Detail) {
                            currentScreen = Screen.Feed
                        }
                    }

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
                                    if (user != null) {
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
