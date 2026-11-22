package com.example

import com.example.model.NewsArticle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NewsModelUnitTest {

  @Test
  fun testYouTubeThumbnailExtraction() {
    val standardUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
    val shortUrl = "https://youtu.be/dQw4w9WgXcQ"

    val id1 = NewsArticle.extractYouTubeId(standardUrl)
    val id2 = NewsArticle.extractYouTubeId(shortUrl)

    assertEquals("dQw4w9WgXcQ", id1)
    assertEquals("dQw4w9WgXcQ", id2)

    val thumb1 = NewsArticle.extractYouTubeThumbnail(standardUrl)
    assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", thumb1)
  }

  @Test
  fun testArticleVideoDetection() {
    val article = NewsArticle(
      title = "Live Metro Update",
      youtubeUrl = "https://youtu.be/dQw4w9WgXcQ"
    )
    assertTrue(article.isVideoArticle)
    assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", article.effectiveThumbnail)
  }

  @Test
  fun testNewlyPublishedArticleSortsAboveSeedArticles() {
    val seed = NewsArticle(id = "seed_1", title = "Seed")
    val published = NewsArticle(
      id = "article_1760000000000",
      title = "Breaking City Update",
      clientTimestampMillis = 1760000000000L
    )
    assertTrue(published.sortTimestamp > seed.sortTimestamp)
  }

  @Test
  fun testNewsArticleStartsWithZeroRealEngagementCounts() {
    val article = NewsArticle(id = "art_1", title = "Real News Story")
    assertEquals(0L, article.viewsCount)
    assertEquals(0L, article.likesCount)
    assertEquals(0L, article.totalWatchTimeSeconds)
    assertEquals(0L, article.watchSessionsCount)
    assertTrue(article.likedBy.isEmpty())
  }

  @Test
  fun testWatchTimeEntryAndFormatting() {
    val entry = com.example.model.WatchTimeEntry(
      id = "wt_1",
      articleId = "art_1",
      articleTitle = "City Metro Launch",
      durationSeconds = 125L,
      recordedAtMillis = 1760000000000L
    )
    assertEquals(1760000000000L, entry.effectiveTimestampMillis)
    assertEquals("0s", com.example.ui.screens.formatWatchDuration(0L))
    assertEquals("45s", com.example.ui.screens.formatWatchDuration(45L))
    assertEquals("2m 5s", com.example.ui.screens.formatWatchDuration(125L))
    assertEquals("1h 1m", com.example.ui.screens.formatWatchDuration(3665L))
  }

  @Test
  fun testStreakCalculatorProgressionAndReset() {
    val day1 = com.example.model.StreakCalculator.computeNextStreak(
      existing = null,
      userId = "u1",
      userName = "Reader One",
      userEmail = "r1@example.com",
      role = "READER",
      todayDate = "2026-11-10",
      yesterdayDate = "2026-11-09"
    )
    assertEquals(1, day1.streak.currentStreakDays)
    assertEquals(1, day1.streak.totalActiveDays)
    assertTrue(day1.unlockedNewDay)

    // Same day open should NOT inflate streak days, only story count
    val sameDayStory = com.example.model.StreakCalculator.computeNextStreak(
      existing = day1.streak,
      userId = "u1",
      userName = "Reader One",
      userEmail = "r1@example.com",
      role = "READER",
      todayDate = "2026-11-10",
      yesterdayDate = "2026-11-09",
      incrementStoryRead = true
    )
    assertEquals(1, sameDayStory.streak.currentStreakDays)
    assertEquals(1, sameDayStory.streak.todayReadStoriesCount)
    assertEquals(false, sameDayStory.unlockedNewDay)

    // Next consecutive day increments streak
    val day2 = com.example.model.StreakCalculator.computeNextStreak(
      existing = sameDayStory.streak,
      userId = "u1",
      userName = "Reader One",
      userEmail = "r1@example.com",
      role = "READER",
      todayDate = "2026-11-11",
      yesterdayDate = "2026-11-10"
    )
    assertEquals(2, day2.streak.currentStreakDays)
    assertEquals(2, day2.streak.longestStreakDays)
    assertEquals(2, day2.streak.totalActiveDays)
    assertTrue(day2.unlockedNewDay)

    // Gap resets current streak to 1 while preserving longestStreakDays & totalActiveDays
    val afterGap = com.example.model.StreakCalculator.computeNextStreak(
      existing = day2.streak,
      userId = "u1",
      userName = "Reader One",
      userEmail = "r1@example.com",
      role = "READER",
      todayDate = "2026-11-15",
      yesterdayDate = "2026-11-14"
    )
    assertEquals(1, afterGap.streak.currentStreakDays)
    assertEquals(2, afterGap.streak.longestStreakDays)
    assertEquals(3, afterGap.streak.totalActiveDays)
    assertTrue(afterGap.unlockedNewDay)
  }

  @Test
  fun testUserProfileLicenseValidityAndExpiration() {
    val expiredByStatus = com.example.model.UserProfile(
      id = "u_exp",
      email = "rep1@example.com",
      role = "REPORTER",
      status = "EXPIRED",
      isActive = false,
      licenseDays = 0,
      licenseExpiresAtMillis = System.currentTimeMillis() + 86_400_000L
    )
    assertTrue(expiredByStatus.isLicenseExpired)
    assertEquals(0, expiredByStatus.daysRemaining)

    val invitedZeroDays = com.example.model.UserProfile(
      id = "invite_rep2",
      email = "rep2@example.com",
      role = "REPORTER",
      status = "INVITED",
      isActive = true,
      licenseDays = 0,
      licenseExpiresAtMillis = 0L
    )
    assertEquals(0, invitedZeroDays.daysRemaining)

    val activeFiveDays = com.example.model.UserProfile(
      id = "u_active",
      email = "rep3@example.com",
      role = "REPORTER",
      status = "ACTIVE",
      isActive = true,
      licenseDays = 5,
      licenseExpiresAtMillis = System.currentTimeMillis() + (5L * 86_400_000L) - 10_000L
    )
    assertEquals(false, activeFiveDays.isLicenseExpired)
    assertEquals(5, activeFiveDays.daysRemaining)

    val superAdmin = com.example.model.UserProfile(
      id = "u_sa",
      email = "echo.cloud76@gmail.com",
      role = "ADMIN",
      status = "ACTIVE",
      licenseDays = 0
    )
    assertEquals(false, superAdmin.isLicenseExpired)
    assertEquals(9999, superAdmin.daysRemaining)
  }

  @Test
  fun testAppConfigDefaultTermsAndBranding() {
    val cfg = com.example.model.AppConfig()
    assertEquals("CityVoice", cfg.appName)
    assertEquals("v3.2.15", cfg.appVersion)
    assertEquals("3.2.15", cfg.latestVersion)
    assertEquals("", cfg.updateApkUrl)
    assertEquals(false, cfg.hasUploadedApkUrl)
    assertTrue(cfg.termsAndConditionsNote.contains("CityVoice"))
    assertTrue(cfg.termsAndConditionsNote.contains("Google"))
    assertTrue(cfg.termsAndConditionsNote.contains("advertisements", ignoreCase = true))
    assertTrue(cfg.termsAndConditionsNote.contains("future", ignoreCase = true))
  }

  @Test
  fun testNewsNotificationTrackerDetectsPublishedNewsCleanly() {
    val t0 = 1_760_000_000_000L
    val oldArticle = NewsArticle(
      id = "article_old_1",
      title = "Old Story",
      authorName = "Admin",
      authorId = "admin_1",
      clientTimestampMillis = t0 - 60_000L
    )
    val seedArticle = NewsArticle(
      id = "seed_1",
      title = "Starter Seed",
      authorId = "system",
      clientTimestampMillis = t0
    )

    // 1. Initial baseline setup seeds recent history quietly without triggering unread alert spam
    val initialDelta = com.example.model.NewsNotificationTracker.processIncomingArticles(
      articles = listOf(seedArticle, oldArticle),
      deletedIds = emptySet(),
      existingKnownIds = emptySet(),
      existingHistory = emptyList(),
      baselineMillis = 0L,
      hasReceivedLiveSnapshot = false,
      locallyPublishedIds = emptySet(),
      nowMillis = t0
    )
    assertTrue(initialDelta.newlyTriggered.isEmpty())
    assertEquals(1, initialDelta.updatedHistory.size)
    assertTrue(initialDelta.updatedHistory.first().isRead)
    assertTrue(initialDelta.updatedKnownIds.contains("article_old_1"))
    assertEquals(false, initialDelta.updatedKnownIds.contains("seed_1"))

    // 2. Live snapshot arrives with a brand new reporter-published article -> triggers unread notification
    val newBreaking = NewsArticle(
      id = "article_live_2",
      title = "Breaking: Metro Corridor Opens",
      summary = "Commuters celebrate new express corridor.",
      category = "Local",
      isBreaking = true,
      newsType = "BREAKING",
      authorName = "Reporter Kiran",
      authorId = "rep_2",
      clientTimestampMillis = t0 + 10_000L
    )
    val liveDelta = com.example.model.NewsNotificationTracker.processIncomingArticles(
      articles = listOf(newBreaking, oldArticle, seedArticle),
      deletedIds = emptySet(),
      existingKnownIds = initialDelta.updatedKnownIds,
      existingHistory = initialDelta.updatedHistory,
      baselineMillis = initialDelta.updatedBaselineMillis,
      hasReceivedLiveSnapshot = true,
      locallyPublishedIds = emptySet(),
      nowMillis = t0 + 10_000L
    )
    assertEquals(1, liveDelta.newlyTriggered.size)
    val alert = liveDelta.newlyTriggered.first()
    assertEquals("article_live_2", alert.articleId)
    assertEquals("Reporter Kiran", alert.authorName)
    assertTrue(alert.isBreaking)
    assertEquals(false, alert.isRead)

    // 3. Re-emitting same article after an edit does NOT duplicate notification
    val editedDelta = com.example.model.NewsNotificationTracker.processIncomingArticles(
      articles = listOf(newBreaking.copy(title = "Breaking: Metro Corridor Opens Today"), oldArticle),
      deletedIds = emptySet(),
      existingKnownIds = liveDelta.updatedKnownIds,
      existingHistory = liveDelta.updatedHistory,
      baselineMillis = liveDelta.updatedBaselineMillis,
      hasReceivedLiveSnapshot = true,
      locallyPublishedIds = emptySet(),
      nowMillis = t0 + 20_000L
    )
    assertTrue(editedDelta.newlyTriggered.isEmpty())

    // 4. Author's own locally published article does not trigger an unread alert on the publisher's screen
    val selfPublished = NewsArticle(
      id = "article_self_3",
      title = "My Self Published Story",
      authorName = "Admin",
      authorId = "admin_1",
      clientTimestampMillis = t0 + 30_000L
    )
    val selfDelta = com.example.model.NewsNotificationTracker.processIncomingArticles(
      articles = listOf(selfPublished, newBreaking, oldArticle),
      deletedIds = emptySet(),
      existingKnownIds = editedDelta.updatedKnownIds,
      existingHistory = editedDelta.updatedHistory,
      baselineMillis = editedDelta.updatedBaselineMillis,
      hasReceivedLiveSnapshot = true,
      locallyPublishedIds = setOf("article_self_3"),
      nowMillis = t0 + 30_000L
    )
    assertTrue(selfDelta.newlyTriggered.isEmpty())
    assertTrue(selfDelta.updatedHistory.any { it.articleId == "article_self_3" && it.isRead })

    // 5. Reopening app later after another admin report was published while closed STILL triggers alert
    val missedWhileClosed = NewsArticle(
      id = "article_admin_4",
      title = "Civic Water Advisory",
      authorName = "Administrator",
      authorId = "admin_1",
      clientTimestampMillis = t0 + 90_000L
    )
    val reopenDelta = com.example.model.NewsNotificationTracker.processIncomingArticles(
      articles = listOf(missedWhileClosed, selfPublished, newBreaking, oldArticle),
      deletedIds = emptySet(),
      existingKnownIds = selfDelta.updatedKnownIds,
      existingHistory = selfDelta.updatedHistory,
      baselineMillis = selfDelta.updatedBaselineMillis,
      hasReceivedLiveSnapshot = false,
      locallyPublishedIds = emptySet(),
      nowMillis = t0 + 120_000L
    )
    assertEquals(1, reopenDelta.newlyTriggered.size)
    assertEquals("article_admin_4", reopenDelta.newlyTriggered.first().articleId)

    // 6. Deleting an article via deletedIds OR removing it from live feed removes its notification from history
    val afterTombstoneDeleteDelta = com.example.model.NewsNotificationTracker.processIncomingArticles(
      articles = listOf(selfPublished, newBreaking, oldArticle),
      deletedIds = setOf("article_admin_4"),
      existingKnownIds = reopenDelta.updatedKnownIds,
      existingHistory = reopenDelta.updatedHistory,
      baselineMillis = reopenDelta.updatedBaselineMillis,
      hasReceivedLiveSnapshot = true,
      locallyPublishedIds = emptySet(),
      nowMillis = t0 + 130_000L
    )
    assertEquals(false, afterTombstoneDeleteDelta.updatedHistory.any { it.articleId == "article_admin_4" })
    assertTrue(afterTombstoneDeleteDelta.removedArticleIds.contains("article_admin_4"))

    // Also if article_live_2 vanishes from live snapshot without tombstone, it is pruned too
    val afterDirectRemovalDelta = com.example.model.NewsNotificationTracker.processIncomingArticles(
      articles = listOf(selfPublished, oldArticle),
      deletedIds = setOf("article_admin_4"),
      existingKnownIds = afterTombstoneDeleteDelta.updatedKnownIds,
      existingHistory = afterTombstoneDeleteDelta.updatedHistory,
      baselineMillis = afterTombstoneDeleteDelta.updatedBaselineMillis,
      hasReceivedLiveSnapshot = true,
      locallyPublishedIds = emptySet(),
      nowMillis = t0 + 140_000L
    )
    assertEquals(false, afterDirectRemovalDelta.updatedHistory.any { it.articleId == "article_live_2" })
    assertTrue(afterDirectRemovalDelta.removedArticleIds.contains("article_live_2"))
  }

  @Test
  fun testManualCityWeatherPresetsContainMajorCities() {
    val coords = com.example.ui.viewmodel.NewsViewModel.CITY_COORDINATES
    assertTrue(coords.containsKey("bengaluru"))
    assertTrue(coords.containsKey("mysuru"))
    assertTrue(coords.containsKey("mangaluru"))
    assertTrue(coords.containsKey("hubballi"))
  }

  @Test
  fun testImageNormalizationAndYoutubeShortsExtraction() {
    val helper = com.example.util.ImageStorageHelper
    assertEquals(
      "https://drive.google.com/uc?export=view&id=1AbCdEfGhIjK",
      helper.normalizeImageUrl("  https://drive.google.com/file/d/1AbCdEfGhIjK/view?usp=sharing  ")
    )
    assertEquals(
      "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
      NewsArticle.extractYouTubeThumbnail("https://www.youtube.com/shorts/dQw4w9WgXcQ")
    )
    assertEquals(
      "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
      NewsArticle.extractYouTubeThumbnail("https://www.youtube.com/live/dQw4w9WgXcQ?feature=share")
    )
    assertEquals("", helper.normalizeImageUrl("  null "))
    val fallbackArticle = NewsArticle(title = "Test", imageUrl = "   null  ")
    assertEquals(NewsArticle.DEFAULT_NEWS_IMAGE_URL, fallbackArticle.effectiveThumbnail)
    assertEquals(
      "https://drive.google.com/uc?export=view&id=1AbCdEfGhIjK",
      helper.resolveImageModel("https://drive.google.com/open?id=1AbCdEfGhIjK")
    )
  }

  @Test
  fun testThemeModeNormalizationAndResolution() {
    val repoClass = com.example.data.NewsRepository
    assertEquals("DARK", repoClass.normalizeThemeMode(" dark "))
    assertEquals("LIGHT", repoClass.normalizeThemeMode("Light"))
    assertEquals("SYSTEM", repoClass.normalizeThemeMode("unknown"))
    assertEquals("SYSTEM", repoClass.normalizeThemeMode(null))

    assertTrue(repoClass.resolveIsDarkTheme("DARK", isSystemInDark = false))
    assertEquals(false, repoClass.resolveIsDarkTheme("LIGHT", isSystemInDark = true))
    assertTrue(repoClass.resolveIsDarkTheme("SYSTEM", isSystemInDark = true))
    assertEquals(false, repoClass.resolveIsDarkTheme("SYSTEM", isSystemInDark = false))
  }

  @Test
  fun testUpdateReadyRequiresAdminUploadedApkAndNewerVersion() {
    // 1. Default config has no uploaded APK and broadcast off -> never ready
    val defaultCfg = com.example.model.AppConfig()
    assertEquals(false, defaultCfg.isUpdateReadyForUser("3.2.11"))

    // 2. Broadcast active with legacy preview URL only -> blocked (not admin-uploaded)
    val legacyPreviewCfg = com.example.model.AppConfig(
      latestVersion = "3.2.15",
      updateBroadcastActive = true,
      updateApkUrl = com.example.model.AppConfig.LEGACY_PREVIEW_APK_URL
    )
    assertEquals(false, legacyPreviewCfg.hasUploadedApkUrl)
    assertEquals("", legacyPreviewCfg.resolvedUpdateApkUrl())
    assertEquals(false, legacyPreviewCfg.isUpdateReadyForUser("3.2.11"))

    // 3. Broadcast active with blank URL -> blocked
    val blankUrlCfg = com.example.model.AppConfig(
      latestVersion = "3.2.15",
      updateBroadcastActive = true,
      updateApkUrl = "   "
    )
    assertEquals(false, blankUrlCfg.isUpdateReadyForUser("3.2.11"))

    // 4. Older/equal version -> blocked even with uploaded URL
    val olderCfg = com.example.model.AppConfig(
      latestVersion = "3.2.10",
      updateBroadcastActive = true,
      updateApkUrl = "https://example.com/CityVoice-v3.2.10.apk"
    )
    assertEquals(false, olderCfg.isUpdateReadyForUser("3.2.11"))

    // 5. Valid uploaded Drive/HTTPS APK + newer version + active broadcast -> ready & auto-converted
    val readyCfg = com.example.model.AppConfig(
      latestVersion = "3.2.15",
      updateBroadcastActive = true,
      updateApkUrl = "https://drive.google.com/file/d/1XyZ987AbC/view?usp=sharing"
    )
    assertTrue(readyCfg.isUpdateReadyForUser("3.2.11"))
    assertEquals(
      "https://drive.usercontent.google.com/download?id=1XyZ987AbC&confirm=t&export=download",
      readyCfg.resolvedUpdateApkUrl()
    )
  }

  @Test
  fun testEffectiveThumbnailPrefersUploadedImageOverStaleDefaultYoutubeThumb() {
    val uploadedDataUri = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/wAALCAABAAEBAREA/8QAFAABAAAAAAAAAAAAAAAAAAAACf/EABQQAQAAAAAAAAAAAAAAAAAAAAD/2gAIAQEAAD8AVN//2Q=="
    val nonVideoWithStaleThumb = NewsArticle(
      id = "art_uploaded",
      title = "Uploaded Feed Photo",
      imageUrl = uploadedDataUri,
      youtubeUrl = "",
      youtubeThumbnailUrl = NewsArticle.DEFAULT_NEWS_IMAGE_URL
    )
    assertEquals(uploadedDataUri, nonVideoWithStaleThumb.effectiveThumbnail)

    val emptyImagesFallback = NewsArticle(
      id = "art_default",
      title = "Text Only Story",
      imageUrl = "",
      youtubeUrl = "",
      youtubeThumbnailUrl = ""
    )
    assertEquals(NewsArticle.DEFAULT_NEWS_IMAGE_URL, emptyImagesFallback.effectiveThumbnail)
  }

  @Test
  fun testDriveUrlConverterNormalizesAllDriveFormatsAndRejectsInvalidSchemes() {
    val expected = "https://drive.usercontent.google.com/download?id=1HCrk1qBpbDWANnL1fRNgM1ViUZYkU_oe&confirm=t&export=download"

    assertEquals(
      expected,
      com.example.util.DriveUrlConverter.convertToDirectDownload(
        "https://drive.google.com/file/d/1HCrk1qBpbDWANnL1fRNgM1ViUZYkU_oe/view?usp=sharing"
      )
    )
    assertEquals(
      expected,
      com.example.util.DriveUrlConverter.convertToDirectDownload(
        "https://drive.google.com/open?id=1HCrk1qBpbDWANnL1fRNgM1ViUZYkU_oe"
      )
    )
    assertEquals(
      expected,
      com.example.util.DriveUrlConverter.convertToDirectDownload(
        "https://docs.google.com/file/d/1HCrk1qBpbDWANnL1fRNgM1ViUZYkU_oe/edit"
      )
    )
    assertEquals(
      expected,
      com.example.util.DriveUrlConverter.convertToDirectDownload(
        "https://drive.usercontent.google.com/download?id=1HCrk1qBpbDWANnL1fRNgM1ViUZYkU_oe&export=download"
      )
    )
    assertEquals(
      "https://example.com/releases/CityVoice.apk",
      com.example.util.DriveUrlConverter.convertToDirectDownload("  https://example.com/releases/CityVoice.apk  ")
    )

    assertTrue(com.example.util.DriveUrlConverter.isDriveUrl("https://drive.usercontent.google.com/download?id=abc123"))
    assertTrue(com.example.util.DriveUrlConverter.isDriveUrl("https://drive.google.com/file/d/abc123/view"))
    assertEquals(false, com.example.util.DriveUrlConverter.isDriveUrl("https://example.com/CityVoice.apk"))

    val invalidSchemeError = kotlinx.coroutines.runBlocking {
      com.example.util.DriveUrlConverter.checkLinkAccessibility("ftp://example.com/CityVoice.apk")
    }
    assertNotNull(invalidSchemeError)
    assertTrue(invalidSchemeError!!.contains("Invalid URL", ignoreCase = true))
  }
}
