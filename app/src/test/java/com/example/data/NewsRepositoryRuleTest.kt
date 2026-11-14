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

    private companion object {
        const val DEFAULT_TIMEOUT_MS = 8000L
        const val FLOW_TIMEOUT_MS = 6000L
    }
}
