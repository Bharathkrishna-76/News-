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
    assertEquals("https://img.youtube.com/vi/dQw4w9WgXcQ/hqdefault.jpg", thumb1)
  }

  @Test
  fun testArticleVideoDetection() {
    val article = NewsArticle(
      title = "Live Metro Update",
      youtubeUrl = "https://youtu.be/dQw4w9WgXcQ"
    )
    assertTrue(article.isVideoArticle)
    assertEquals("https://img.youtube.com/vi/dQw4w9WgXcQ/hqdefault.jpg", article.effectiveThumbnail)
  }
}
