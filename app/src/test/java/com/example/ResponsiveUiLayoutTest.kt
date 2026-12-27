package com.example

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.model.AppConfig
import com.example.model.ArticleComment
import com.example.model.InAppNewsNotification
import com.example.model.NewsArticle
import com.example.model.StreakCalculator
import com.example.model.UserProfile
import com.example.model.UserStreak
import com.example.model.WatchTimeEntry
import com.example.ui.screens.AdminStreaksDashboardTab
import com.example.ui.screens.AppIntegrityErrorView
import com.example.ui.screens.AppUpdateDialog
import com.example.ui.screens.CityVoiceSplashScreen
import com.example.ui.screens.DailyhuntVideoCard
import com.example.ui.screens.GoogleNewsCompactRowCard
import com.example.ui.screens.GoogleNewsLeadHeroCard
import com.example.ui.screens.NotificationsCenterDialog
import com.example.ui.screens.ScrollingNewsMarquee
import com.example.ui.screens.SettingsDialog
import com.example.ui.screens.UserProfilePageView
import com.example.ui.screens.UserStreakProfileCard
import com.example.ui.screens.WatchTimeAnalyticsTab
import com.example.ui.theme.CityVoiceTheme
import com.example.util.AppIntegrityReport
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class ResponsiveUiLayoutTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val sampleArticle = NewsArticle(
        id = "article_1760000000000",
        title = "Metro Corridor Express Service Opens With Extended Commuter Hours Across Central Wards",
        summary = "Civic authorities confirm daily rapid transit service with feeder buses and smart ticketing.",
        content = "Full newsroom report covering station access, commuter schedules, and safety upgrades across every ward.",
        category = "Infrastructure & Transit",
        language = "English",
        newsType = "BREAKING",
        authorName = "Senior Civic Correspondent Bharath Krishna",
        location = "Bengaluru Central District",
        isBreaking = true,
        viewsCount = 1284L,
        likesCount = 342L,
        youtubeUrl = "https://youtu.be/dQw4w9WgXcQ",
        clientTimestampMillis = 1760000000000L
    )

    private val sampleConfig = AppConfig(
        appName = "CityVoice",
        appVersion = "v3.2.25",
        latestVersion = "3.2.26",
        latestVersionCode = 44,
        updateBroadcastActive = true,
        updateApkUrl = "https://github.com/Bharathkrishna-76/News-/releases/download/v3.2.26/CityVoice.apk",
        scrollingMarqueeText = "Breaking Civic Transit Update • Verified Local News • Kannada, English, Telugu & Hindi"
    )

    private val sampleProfile = UserProfile(
        id = "user_01",
        email = "very.long.reporter.name@cityvoice-news.example.com",
        displayName = "Bharath Krishna Senior Bureau Reporter",
        role = "READER",
        city = "Bengaluru",
        district = "Bengaluru Urban"
    )

    private val today = StreakCalculator.todayDateString()
    private val sampleStreak = UserStreak(
        id = "user_01",
        userId = "user_01",
        userName = "Bharath Krishna Senior Reader",
        userEmail = "bharath.reader@example.com",
        role = "READER",
        currentStreakDays = 7,
        longestStreakDays = 14,
        totalActiveDays = 21,
        todayReadStoriesCount = 4,
        lastActiveDate = today,
        activeDates = StreakCalculator.lastNDates(7)
    )

    private val sampleNotifications = listOf(
        InAppNewsNotification(
            id = "notif_1",
            articleId = sampleArticle.id,
            title = sampleArticle.title,
            summary = sampleArticle.summary,
            authorName = sampleArticle.authorName,
            category = sampleArticle.category,
            isBreaking = true,
            newsType = "BREAKING",
            publishedAtMillis = 1760000000000L,
            isRead = false
        )
    )

    private val sampleWatchLogs = listOf(
        WatchTimeEntry(
            id = "wt_1",
            articleId = sampleArticle.id,
            articleTitle = sampleArticle.title,
            authorName = sampleArticle.authorName,
            category = sampleArticle.category,
            userId = "user_01",
            userName = "Reader One Long Display Name",
            userEmail = "reader.one@cityvoice.example.com",
            durationSeconds = 245L,
            recordedAtMillis = 1760000000000L
        )
    )

    private val sampleComments = listOf(
        ArticleComment(
            id = "c_1",
            articleId = sampleArticle.id,
            articleTitle = sampleArticle.title,
            userName = "Citizen Reader",
            userEmail = "citizen@example.com",
            userId = "user_01",
            commentText = "Great civic update for daily commuters.",
            clientTimestampMillis = 1760000000000L
        )
    )

    private val sampleIntegrityReport = AppIntegrityReport(
        packageName = "com.example.tampered",
        expectedPackageName = "com.aistudio.cityvoice.vnmzqa",
        isPackageValid = false,
        isDebuggableInRelease = false,
        signingCertSha256 = "AA:BB:CC:DD",
        isDebugBuild = false,
        expectedSigningCertSha256 = "11:22:33:44",
        isSigningCertPinned = true,
        isSigningCertValid = false
    )

    private fun displayWidthPx(): Float {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        return ctx.resources.displayMetrics.widthPixels.toFloat()
    }

    private fun density(): Float {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        return ctx.resources.displayMetrics.density
    }

    private fun assertFitsHorizontally(interaction: SemanticsNodeInteraction, label: String) {
        val node: SemanticsNode = interaction.fetchSemanticsNode()
        val bounds = node.boundsInRoot
        val maxWidth = displayWidthPx()
        assertTrue(
            "$label overflows left: left=${bounds.left}, maxWidth=$maxWidth",
            bounds.left >= -2f
        )
        assertTrue(
            "$label overflows right: right=${bounds.right}, maxWidth=$maxWidth",
            bounds.right <= maxWidth + 2f
        )
        assertTrue(
            "$label has zero/negative width: width=${bounds.width}",
            bounds.width > 0f
        )
    }

    private fun assertTouchTargetAtLeast48Dp(interaction: SemanticsNodeInteraction, label: String) {
        val node = interaction.fetchSemanticsNode()
        val bounds = node.touchBoundsInRoot
        val minPx = 48f * density() - 2f
        assertTrue(
            "$label touch target width too small: ${bounds.width}px < ${minPx}px (density=${density()})",
            bounds.width >= minPx
        )
        assertTrue(
            "$label touch target height too small: ${bounds.height}px < ${minPx}px (density=${density()})",
            bounds.height >= minPx
        )
    }

    private fun verifyCoreFeedCardsAndProfile(fontScale: Float = 1.0f) {
        composeTestRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale = fontScale)
            ) {
                CityVoiceTheme(darkTheme = false) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        GoogleNewsLeadHeroCard(
                            article = sampleArticle,
                            commentsCount = 12,
                            isBookmarked = false,
                            isLiked = true,
                            onBookmarkClick = {},
                            onLikeClick = {},
                            onShareClick = {},
                            onWatchVideo = {},
                            onClick = {}
                        )
                        GoogleNewsCompactRowCard(
                            article = sampleArticle,
                            commentsCount = 5,
                            isBookmarked = true,
                            isLiked = false,
                            onBookmarkClick = {},
                            onLikeClick = {},
                            onShareClick = {},
                            onClick = {}
                        )
                        DailyhuntVideoCard(
                            article = sampleArticle,
                            commentsCount = 8,
                            isBookmarked = false,
                            isLiked = false,
                            onBookmarkClick = {},
                            onLikeClick = {},
                            onShareClick = {},
                            onWatchVideo = {},
                            onClick = {}
                        )
                        UserStreakProfileCard(
                            streak = sampleStreak,
                            onOpenDetails = {}
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()

        val rootBounds = composeTestRule.onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue("Root width must be positive", rootBounds.width > 0f)
        assertTrue(
            "Root overflows display width: ${rootBounds.right} > ${displayWidthPx()}",
            rootBounds.right <= displayWidthPx() + 2f
        )

        // Scroll Watch button into view (needed on short landscape screens) and verify bounds
        val watchButton = composeTestRule.onNodeWithText("Watch")
        watchButton.performScrollTo()
        composeTestRule.waitForIdle()
        assertFitsHorizontally(watchButton, "Video Watch button")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w320dp-h568dp-mdpi")
    fun testFeedCards_320dp_mdpi() {
        verifyCoreFeedCardsAndProfile(fontScale = 1.0f)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w320dp-h568dp-mdpi")
    fun testFeedCards_320dp_mdpi_enlargedFont_1_5x() {
        verifyCoreFeedCardsAndProfile(fontScale = 1.5f)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w360dp-h740dp-xxhdpi")
    fun testFeedCards_360dp_xxhdpi() {
        verifyCoreFeedCardsAndProfile(fontScale = 1.0f)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w393dp-h851dp-xxhdpi")
    fun testFeedCards_393dp_xxhdpi() {
        verifyCoreFeedCardsAndProfile(fontScale = 1.0f)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w432dp-h960dp-xxxhdpi")
    fun testFeedCards_432dp_xxxhdpi() {
        verifyCoreFeedCardsAndProfile(fontScale = 1.0f)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w800dp-h360dp-land-xxhdpi")
    fun testFeedCards_800x360_landscape() {
        verifyCoreFeedCardsAndProfile(fontScale = 1.0f)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w840dp-h1180dp-xhdpi")
    fun testFeedCards_840dp_tablet() {
        verifyCoreFeedCardsAndProfile(fontScale = 1.0f)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w320dp-h568dp-mdpi")
    fun testUserProfilePage_320dp_enlargedFont() {
        composeTestRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.5f)) {
                CityVoiceTheme(darkTheme = false) {
                    UserProfilePageView(
                        userProfile = sampleProfile,
                        currentUser = null,
                        onSignInWithGoogle = {},
                        onEditProfile = {},
                        onOpenAdmin = {},
                        onSignOut = {},
                        likedCount = 42,
                        savedCount = 18,
                        commentsCount = 9,
                        userStreak = sampleStreak,
                        inviteDownloadUrl = "https://bharathkrishna-76.github.io/News-/",
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
        assertFitsHorizontally(composeTestRule.onRoot(), "UserProfilePageView root")
        assertTrue(
            "Sign in or guest profile should render",
            composeTestRule.onAllNodesWithText("Sign in", substring = true, ignoreCase = true)
                .fetchSemanticsNodes().isNotEmpty()
        )
    }

    @Test
    @Config(sdk = [36], qualifiers = "w320dp-h568dp-mdpi")
    fun testSettingsDialog_320dp_enlargedFont() {
        composeTestRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.35f)) {
                CityVoiceTheme(darkTheme = true) {
                    SettingsDialog(
                        appConfig = sampleConfig,
                        currentThemeMode = "DARK",
                        onThemeChange = {},
                        onCheckForUpdatesNow = {},
                        onDismiss = {}
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Settings").assertIsDisplayed()
        assertFitsHorizontally(composeTestRule.onNodeWithText("Settings"), "Settings title")
        composeTestRule.onNodeWithTag("close_settings_button").let {
            assertTouchTargetAtLeast48Dp(it, "Close Settings button")
            assertFitsHorizontally(it, "Close Settings button")
        }
        composeTestRule.onAllNodesWithText("Check Updates", substring = true)
            .fetchSemanticsNodes().let { nodes ->
                assertTrue("Check Updates button should render", nodes.isNotEmpty())
            }
    }

    @Test
    @Config(sdk = [36], qualifiers = "w360dp-h740dp-xxhdpi")
    fun testAppUpdateDialog_360dp() {
        composeTestRule.setContent {
            CityVoiceTheme(darkTheme = false) {
                AppUpdateDialog(
                    appConfig = sampleConfig,
                    autoStartDownload = false,
                    onDismiss = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        assertTrue(
            "Update dialog title should render",
            composeTestRule.onAllNodesWithText("Update", substring = true, ignoreCase = true)
                .fetchSemanticsNodes().isNotEmpty()
        )
    }

    @Test
    @Config(sdk = [36], qualifiers = "w320dp-h568dp-mdpi")
    fun testNotificationsCenterDialog_320dp() {
        composeTestRule.setContent {
            CityVoiceTheme(darkTheme = false) {
                NotificationsCenterDialog(
                    notifications = sampleNotifications,
                    unreadCount = 1,
                    onOpenNotification = {},
                    onMarkAllRead = {},
                    onClearAll = {},
                    onDismiss = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        assertTrue(
            "Notifications dialog should show sample notification",
            composeTestRule.onAllNodesWithText(sampleArticle.title, substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        )
    }

    @Test
    @Config(sdk = [36], qualifiers = "w320dp-h568dp-mdpi")
    fun testAdminDashboards_320dp_and_enlargedFont() {
        composeTestRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.3f)) {
                CityVoiceTheme(darkTheme = false) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        AdminStreaksDashboardTab(streaks = listOf(sampleStreak))
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        assertFitsHorizontally(composeTestRule.onRoot(), "AdminStreaksDashboardTab root")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w320dp-h568dp-mdpi")
    fun testWatchTimeAnalyticsTab_320dp() {
        composeTestRule.setContent {
            CityVoiceTheme(darkTheme = false) {
                WatchTimeAnalyticsTab(
                    watchLogs = sampleWatchLogs,
                    articles = listOf(sampleArticle),
                    comments = sampleComments,
                    isAdmin = true,
                    currentUserDisplayName = "Super Admin"
                )
            }
        }
        composeTestRule.waitForIdle()
        assertFitsHorizontally(composeTestRule.onRoot(), "WatchTimeAnalyticsTab root")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w800dp-h360dp-land-xxhdpi")
    fun testSplashScreen_landscapeShortHeight() {
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            CityVoiceTheme(darkTheme = true) {
                CityVoiceSplashScreen(
                    appConfig = sampleConfig,
                    articles = listOf(sampleArticle),
                    onSplashFinished = {}
                )
            }
        }
        composeTestRule.mainClock.advanceTimeBy(1800L)
        composeTestRule.waitForIdle()
        assertFitsHorizontally(composeTestRule.onRoot(), "CityVoiceSplashScreen landscape root")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w320dp-h568dp-mdpi")
    fun testMarqueeAndIntegrityError_320dp() {
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            CityVoiceTheme(darkTheme = false) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    ScrollingNewsMarquee(
                        articles = listOf(sampleArticle),
                        customMarqueeText = sampleConfig.scrollingMarqueeText,
                        onArticleClick = {}
                    )
                    AppIntegrityErrorView(
                        report = sampleIntegrityReport,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
        composeTestRule.mainClock.advanceTimeBy(500L)
        composeTestRule.waitForIdle()
        assertFitsHorizontally(composeTestRule.onRoot(), "Marquee + Integrity root")
    }

    @Test
    @Config(sdk = [36], qualifiers = "w840dp-h1180dp-xhdpi")
    fun testAdminDashboards_tablet() {
        composeTestRule.setContent {
            CityVoiceTheme(darkTheme = false) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.weight(1f)) {
                        AdminStreaksDashboardTab(streaks = listOf(sampleStreak))
                    }
                    Box(modifier = Modifier.weight(1f)) {
                        WatchTimeAnalyticsTab(
                            watchLogs = sampleWatchLogs,
                            articles = listOf(sampleArticle),
                            comments = sampleComments,
                            isAdmin = true,
                            currentUserDisplayName = "Super Admin"
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        assertFitsHorizontally(composeTestRule.onRoot(), "Tablet dashboards root")
    }
}
