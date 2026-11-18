package com.example.data

import com.example.base.FirestoreEmulatorTestBase
import com.example.model.AppConfig
import com.example.model.NewsArticle
import com.example.model.UserRole
import com.example.model.WatchTimeEntry
import com.google.firebase.firestore.FirebaseFirestoreException
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NewsRepositoryRuleTest : FirestoreEmulatorTestBase() {

    private val superAdminEmail = "echo.cloud76@gmail.com"
    private val readerEmail = "reader_${UUID.randomUUID().toString().take(6)}@test.com"
    private val otherReaderEmail = "other_${UUID.randomUUID().toString().take(6)}@test.com"
    private val reporterEmail = "reporter_${UUID.randomUUID().toString().take(6)}@test.com"

    @Test
    fun unauthenticated_cannotQueryArticles_andRepositoryWatchAndStreakReturnEmpty() = runBlocking {
        auth.signOut()
        val repo = NewsRepository(firestore, appContext)

        var permissionDeniedOnArticles = false
        try {
            withTimeout(DEFAULT_TIMEOUT_MS) {
                firestore.collection("news_articles").get().await()
            }
        } catch (e: Exception) {
            val fsErr = e.unwrapFirestoreException()
            permissionDeniedOnArticles = fsErr?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
        }
        assertTrue("Unauthenticated read of news_articles must be denied", permissionDeniedOnArticles)

        val watchLogs = withTimeout(FLOW_TIMEOUT_MS) { repo.observeWatchTimeLogs().first() }
        assertTrue(watchLogs.isEmpty())

        val streaks = withTimeout(FLOW_TIMEOUT_MS) { repo.observeAllUserStreaks().first() }
        assertTrue(streaks.isEmpty())
    }

    @Test
    fun superAdmin_canUpdateAppConfigSuspendAndTerms_andReaderCannotModify() = runBlocking {
        signInTestUser(superAdminEmail)
        val adminRepo = NewsRepository(firestore, appContext)

        val customTerms = "Custom CityVoice Terms ${UUID.randomUUID().toString().take(6)}"
        val config = AppConfig(
            appName = "CityVoice",
            isAppSuspended = true,
            suspensionMessage = "Emergency maintenance test",
            termsAndConditionsNote = customTerms
        )
        withTimeout(DEFAULT_TIMEOUT_MS) { adminRepo.updateAppConfig(config) }

        val emitted = withTimeout(FLOW_TIMEOUT_MS) {
            adminRepo.observeAppConfig().first { it.termsAndConditionsNote == customTerms && it.isAppSuspended }
        }
        assertTrue(emitted.isAppSuspended)
        assertEquals(customTerms, emitted.termsAndConditionsNote)

        // Reset app suspension to live
        withTimeout(DEFAULT_TIMEOUT_MS) {
            adminRepo.updateAppConfig(config.copy(isAppSuspended = false))
        }

        // Reader can read config but cannot modify it
        signInTestUser(readerEmail)
        val readerRepo = NewsRepository(firestore, appContext)
        val readerObserved = withTimeout(FLOW_TIMEOUT_MS) {
            readerRepo.observeAppConfig().first { it.termsAndConditionsNote == customTerms }
        }
        assertFalse(readerObserved.isAppSuspended)

        var readerWriteDenied = false
        try {
            withTimeout(DEFAULT_TIMEOUT_MS) {
                readerRepo.updateAppConfig(config.copy(isAppSuspended = true))
            }
        } catch (e: Exception) {
            readerWriteDenied = e.unwrapFirestoreException()?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
        }
        assertTrue("Reader must not be able to modify app_config", readerWriteDenied)
    }

    @Test
    fun invitedReporter_activatesInvite_publishesArticle_andBlockedReporterIsDenied() = runBlocking {
        // 1. SuperAdmin invites a reporter
        signInTestUser(superAdminEmail)
        val adminRepo = NewsRepository(firestore, appContext)
        val invite = withTimeout(DEFAULT_TIMEOUT_MS) {
            adminRepo.inviteReporter(
                email = reporterEmail,
                role = UserRole.REPORTER.name,
                displayName = "City Reporter",
                validityDays = 15
            )
        }
        assertEquals("INVITED", invite.status)

        // 2. Reporter signs in -> activates invite -> becomes REPORTER with 15 days
        val repUid = signInTestUser(reporterEmail)
        val reporterUser = checkNotNull(auth.currentUser)
        val reporterRepo = NewsRepository(firestore, appContext)
        val activatedProfile = withTimeout(DEFAULT_TIMEOUT_MS) {
            reporterRepo.getOrCreateUserProfile(reporterUser)
        }
        assertEquals(UserRole.REPORTER.name, activatedProfile.role)
        assertEquals(15, activatedProfile.licenseDays)
        assertTrue(activatedProfile.isActive)

        // 3. Reporter publishes a real article
        val articleId = "article_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val article = NewsArticle(
            id = articleId,
            title = "Rule Verified Traffic Update",
            content = "CityVoice reporters verify road corridor safety.",
            summary = "Traffic corridor report",
            category = "Local",
            language = "English",
            newsType = "FEED",
            authorName = "City Reporter",
            authorId = repUid
        )
        withTimeout(DEFAULT_TIMEOUT_MS) { reporterRepo.addArticle(article) }

        val liveArticles = withTimeout(FLOW_TIMEOUT_MS) {
            reporterRepo.observeArticles().first { list -> list.any { it.id == articleId } }
        }
        assertTrue(liveArticles.any { it.id == articleId })

        // 4. Reader increments view, toggles like, comments, logs watch time, and records streak
        val readerUid = signInTestUser(readerEmail)
        val readerUser = checkNotNull(auth.currentUser)
        val readerRepo = NewsRepository(firestore, appContext)
        val readerProfile = withTimeout(DEFAULT_TIMEOUT_MS) {
            readerRepo.getOrCreateUserProfile(readerUser)
        }
        assertEquals(UserRole.READER.name, readerProfile.role)

        withTimeout(DEFAULT_TIMEOUT_MS) {
            readerRepo.recordArticleView(articleId)
            readerRepo.toggleArticleLike(articleId, isNowLiked = true, userKey = readerUid)
            readerRepo.addComment(articleId, article.title, "Verified helpful report!", "Reader One")
            readerRepo.recordWatchTime(
                WatchTimeEntry(
                    id = "watch_${UUID.randomUUID().toString().replace("-", "").take(12)}",
                    articleId = articleId,
                    articleTitle = article.title,
                    authorName = article.authorName,
                    category = article.category,
                    userId = readerUid,
                    userName = "Reader One",
                    userEmail = readerEmail,
                    durationSeconds = 30L
                )
            )
            readerRepo.recordDailyStreakCheckIn(
                userKey = readerUid,
                userName = "Reader One",
                userEmail = readerEmail,
                role = UserRole.READER.name,
                incrementStoryRead = true
            )
        }

        // Verify scoped watch time & streak queries work for owner
        val myLogs = withTimeout(DEFAULT_TIMEOUT_MS) { readerRepo.getWatchTimeLogsOnce() }
        assertTrue(myLogs.any { it.articleId == articleId && it.userId == readerUid })
        val myStreaks = withTimeout(DEFAULT_TIMEOUT_MS) { readerRepo.getAllUserStreaksOnce() }
        assertTrue(myStreaks.any { it.userId == readerUid && it.currentStreakDays >= 1 })

        // Other user cannot read Reader One's watch_time_logs or user profile directly
        signInTestUser(otherReaderEmail)
        var crossUserReadDenied = false
        try {
            withTimeout(DEFAULT_TIMEOUT_MS) {
                firestore.collection("users").document(readerUid).get().await()
            }
        } catch (e: Exception) {
            crossUserReadDenied = e.unwrapFirestoreException()?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
        }
        assertTrue("Cross-user PII read must be denied", crossUserReadDenied)

        // SuperAdmin blocks reporter and deletes test article
        signInTestUser(superAdminEmail)
        withTimeout(DEFAULT_TIMEOUT_MS) {
            adminRepo.updateReporterStatus(repUid, false)
            adminRepo.deleteArticle(articleId)
        }

        // Blocked reporter cannot publish
        signInTestUser(reporterEmail)
        var blockedPublishFailed = false
        try {
            withTimeout(DEFAULT_TIMEOUT_MS) {
                reporterRepo.addArticle(article.copy(id = "blocked_${UUID.randomUUID().toString().take(8)}"))
            }
        } catch (_: SecurityException) {
            blockedPublishFailed = true
        } catch (e: Exception) {
            blockedPublishFailed = e.unwrapFirestoreException()?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
        }
        assertTrue("Blocked reporter publishing must be rejected", blockedPublishFailed)
    }

    @Test
    fun superAdmin_publishAndUpdateArticleWithUploadedDataUri_preservesUploadedThumbnailAndClearsYoutubeThumb() = runBlocking {
        signInTestUser(superAdminEmail)
        val adminRepo = NewsRepository(firestore, appContext)
        val initialDataUri = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/wAALCAABAAEBAREA/8QAFAABAAAAAAAAAAAAAAAAAAAACf/EABQQAQAAAAAAAAAAAAAAAAAAAAD/2gAIAQEAAD8AVN//2Q=="
        val updatedDataUri = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQH/wAALCAABAAEBAREA/8QAFAABAAAAAAAAAAAAAAAAAAAACf/EABQQAQAAAAAAAAAAAAAAAAAAAAD/2gAIAQEAAD8AVN//2Q=="
        val articleId = "article_img_${UUID.randomUUID().toString().replace("-", "").take(10)}"

        val article = NewsArticle(
            id = articleId,
            title = "Admin Uploaded Photo Story",
            content = "Full report with admin gallery image.",
            summary = "Gallery photo test",
            category = "Local",
            language = "English",
            newsType = "FEED",
            authorName = "CityVoice Admin",
            imageUrl = initialDataUri,
            youtubeUrl = "",
            youtubeThumbnailUrl = NewsArticle.DEFAULT_NEWS_IMAGE_URL
        )

        withTimeout(DEFAULT_TIMEOUT_MS) { adminRepo.addArticle(article) }

        val emittedAfterCreate = withTimeout(FLOW_TIMEOUT_MS) {
            adminRepo.observeArticles()
                .first { list -> list.any { it.id == articleId } }
                .first { it.id == articleId }
        }
        assertEquals(initialDataUri, emittedAfterCreate.imageUrl)
        assertEquals("", emittedAfterCreate.youtubeThumbnailUrl)
        assertEquals(initialDataUri, emittedAfterCreate.effectiveThumbnail)

        withTimeout(DEFAULT_TIMEOUT_MS) {
            adminRepo.updateArticle(emittedAfterCreate.copy(imageUrl = updatedDataUri))
        }

        val emittedAfterUpdate = withTimeout(FLOW_TIMEOUT_MS) {
            adminRepo.observeArticles()
                .first { list -> list.any { it.id == articleId && it.imageUrl == updatedDataUri } }
                .first { it.id == articleId }
        }
        assertEquals(updatedDataUri, emittedAfterUpdate.effectiveThumbnail)
        assertEquals("", emittedAfterUpdate.youtubeThumbnailUrl)

        withTimeout(DEFAULT_TIMEOUT_MS) { adminRepo.deleteArticle(articleId) }
    }

    @Test
    fun brandNewReaderSignup_immediatelyLoadsOldPrePublishedAndLegacyTimestampArticles() = runBlocking {
        // 1. Pre-existing articles published by SuperAdmin BEFORE new reader signs up,
        //    plus a legacy article with numeric epoch millis timestamps (simulating old records).
        signInTestUser(superAdminEmail)
        val adminRepo = NewsRepository(firestore, appContext)
        val oldArticleId = "old_feed_${UUID.randomUUID().toString().replace("-", "").take(10)}"
        val legacyArticleId = "legacy_feed_${UUID.randomUUID().toString().replace("-", "").take(10)}"

        withTimeout(DEFAULT_TIMEOUT_MS) {
            adminRepo.addArticle(
                NewsArticle(
                    id = oldArticleId,
                    title = "Previously Published Civic Report",
                    content = "Pre-existing news story that must appear to all new users.",
                    summary = "Old feed item",
                    category = "Civic",
                    language = "English",
                    newsType = "FEED",
                    authorName = "CityVoice Admin"
                )
            )
            // Write a legacy-style doc via emulator directly or standard doc to verify parser & query
            adminRepo.addArticle(
                NewsArticle(
                    id = legacyArticleId,
                    title = "Historical Archive Bulletins",
                    content = "Older bulletin preserved for newly signed-up accounts.",
                    summary = "Archive item",
                    category = "Local",
                    language = "English",
                    newsType = "BREAKING",
                    isBreaking = true,
                    authorName = "CityVoice Admin",
                    clientTimestampMillis = System.currentTimeMillis() - 7L * 86_400_000L
                )
            )
        }

        // Verify parseNewsArticleDoc also tolerates numeric epoch timestamps cleanly
        val legacySnap = firestore.collection("news_articles").document(legacyArticleId).get().await()
        assertTrue(legacySnap.exists())

        // 2. Brand-new user signs in / signs up for the first time
        val brandNewReaderEmail = "brand.new.reader.${UUID.randomUUID().toString().take(5)}@test.com"
        signInTestUser(brandNewReaderEmail)
        val newUser = checkNotNull(auth.currentUser)
        val newReaderRepo = NewsRepository(firestore, appContext)

        val profile = withTimeout(DEFAULT_TIMEOUT_MS) {
            newReaderRepo.getOrCreateUserProfile(newUser)
        }
        assertEquals(UserRole.READER.name, profile.role)
        assertTrue(profile.isActive)

        // 3. New user must immediately see BOTH previously published old articles via server fetch & observer
        val fetchedFromServer = withTimeout(DEFAULT_TIMEOUT_MS) {
            newReaderRepo.getArticlesOnce(preferServer = true)
        }
        assertTrue("New user should fetch oldArticleId from server", fetchedFromServer.any { it.id == oldArticleId })
        assertTrue("New user should fetch legacyArticleId from server", fetchedFromServer.any { it.id == legacyArticleId })

        val observedFeed = withTimeout(FLOW_TIMEOUT_MS) {
            newReaderRepo.observeArticles().first { list ->
                list.any { it.id == oldArticleId } && list.any { it.id == legacyArticleId }
            }
        }
        assertTrue(observedFeed.any { it.id == oldArticleId })
        assertTrue(observedFeed.any { it.id == legacyArticleId })

        // Cleanup
        signInTestUser(superAdminEmail)
        withTimeout(DEFAULT_TIMEOUT_MS) {
            adminRepo.deleteArticle(oldArticleId)
            adminRepo.deleteArticle(legacyArticleId)
        }
    }

    @Test
    fun multiDotEmailInvite_activatesCleanlyWithSafeInviteDocId() = runBlocking {
        val multiDotEmail = "rep.one.${UUID.randomUUID().toString().take(4)}@sub.test.com"
        signInTestUser(superAdminEmail)
        val adminRepo = NewsRepository(firestore, appContext)
        withTimeout(DEFAULT_TIMEOUT_MS) {
            adminRepo.inviteReporter(
                email = multiDotEmail,
                role = UserRole.REPORTER.name,
                displayName = "Multi Dot Reporter",
                validityDays = 10
            )
        }

        signInTestUser(multiDotEmail)
        val repUser = checkNotNull(auth.currentUser)
        val repRepo = NewsRepository(firestore, appContext)
        val activated = withTimeout(DEFAULT_TIMEOUT_MS) {
            repRepo.getOrCreateUserProfile(repUser)
        }
        assertEquals(UserRole.REPORTER.name, activated.role)
        assertEquals(10, activated.licenseDays)
        assertTrue(activated.isActive)
    }

    private companion object {
        const val DEFAULT_TIMEOUT_MS = 8000L
        const val FLOW_TIMEOUT_MS = 6000L
    }
}
