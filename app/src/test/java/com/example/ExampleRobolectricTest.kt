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
}
