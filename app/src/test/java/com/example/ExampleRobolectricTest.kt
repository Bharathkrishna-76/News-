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
}
