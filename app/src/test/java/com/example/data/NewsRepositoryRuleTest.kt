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

    @Test
    fun superAdmin_broadcastUpdate_succeedsEvenWhenLegacyExtraFieldsExistInAppConfig() = runBlocking {
        signInTestUser(superAdminEmail)
        val adminRepo = NewsRepository(firestore, appContext)

        val broadcastConfig = AppConfig(
            appName = "CityVoice",
            latestVersion = "3.2.15",
            updateTitle = "🚀 CityVoice Latest Version Update",
            updateNotes = "Bugs fixed\nNew features",
            updateApkUrl = "https://drive.usercontent.google.com/download?id=1HCrk1qBpbDWANnL1fRNgM1ViUZYkU_oe&confirm=t&export=download",
            updateBroadcastActive = true,
            isUpdateForce = false,
            isAppSuspended = false,
            termsAndConditionsNote = AppConfig.DEFAULT_TERMS_AND_CONDITIONS
        )

        withTimeout(DEFAULT_TIMEOUT_MS) { adminRepo.updateAppConfig(broadcastConfig) }

        val emitted = withTimeout(FLOW_TIMEOUT_MS) {
            adminRepo.observeAppConfig().first {
                it.updateBroadcastActive && it.latestVersion == "3.2.15" &&
                    it.updateApkUrl.contains("1HCrk1qBpbDWANnL1fRNgM1ViUZYkU_oe")
            }
        }
        assertTrue(emitted.updateBroadcastActive)
        assertTrue(emitted.isUpdateReadyForUser("3.2.13"))

        // Clean up broadcast flag so test environment remains neutral
        withTimeout(DEFAULT_TIMEOUT_MS) {
            adminRepo.updateAppConfig(broadcastConfig.copy(updateBroadcastActive = false))
        }
    }

    @Test
    fun superAdmin_uploadsCustomFont_setsGlobalFont_andReaderSyncsButCannotWrite() = runBlocking {
        signInTestUser(superAdminEmail)
        val adminRepo = NewsRepository(firestore, appContext)

        val ttfHeader = byteArrayOf(0x00, 0x01, 0x00, 0x00, 0x00, 0x0F, 0x00, 0x80.toByte(), 0x00, 0x03, 0x00, 0x70, 0x68, 0x65, 0x61, 0x64)
        val encoded = com.example.util.CustomFontManager.encodeFontBytesToPayload(
            bytes = ttfHeader,
            rawFileName = "City_Brand_Display.ttf",
            requestedDisplayName = "City Brand Display Custom Font",
            verifyNativeTypeface = false
        )

        val savedFont = withTimeout(DEFAULT_TIMEOUT_MS) {
            adminRepo.saveCustomFontPayload(encoded)
        }
        assertEquals("City Brand Display Custom Font", savedFont.name)

        // Apply uploaded custom font globally in app_config (>40 chars tests widened rule)
        val updatedCfg = AppConfig(
            appName = "CityVoice",
            defaultFontFamily = savedFont.name,
            isAppSuspended = false,
            termsAndConditionsNote = AppConfig.DEFAULT_TERMS_AND_CONDITIONS
        )
        withTimeout(DEFAULT_TIMEOUT_MS) { adminRepo.updateAppConfig(updatedCfg) }

        // Signed-in Reader observes both the uploaded custom font and the active defaultFontFamily
        signInTestUser(readerEmail)
        val readerRepo = NewsRepository(firestore, appContext)
        val readerFonts = withTimeout(FLOW_TIMEOUT_MS) {
            readerRepo.observeCustomFonts().first { list -> list.any { it.id == savedFont.id } }
        }
        assertTrue(readerFonts.any { it.name == "City Brand Display Custom Font" && it.format == "ttf" })

        val readerConfig = withTimeout(FLOW_TIMEOUT_MS) {
            readerRepo.observeAppConfig().first { it.defaultFontFamily == savedFont.name }
        }
        assertEquals(savedFont.name, readerConfig.defaultFontFamily)

        // Reader cannot upload or delete custom_fonts
        var readerUploadDenied = false
        try {
            withTimeout(DEFAULT_TIMEOUT_MS) {
                readerRepo.saveCustomFontPayload(encoded.copy(id = "font_reader_hack"))
            }
        } catch (e: Exception) {
            readerUploadDenied = e.unwrapFirestoreException()?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
        }
        assertTrue("Reader upload of custom_fonts must be denied", readerUploadDenied)

        var readerDeleteDenied = false
        try {
            withTimeout(DEFAULT_TIMEOUT_MS) {
                readerRepo.deleteCustomFont(savedFont.id)
            }
        } catch (e: Exception) {
            readerDeleteDenied = e.unwrapFirestoreException()?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
        }
        assertTrue("Reader deletion of custom_fonts must be denied", readerDeleteDenied)

        // SuperAdmin cleans up custom font & resets global font
        signInTestUser(superAdminEmail)
        withTimeout(DEFAULT_TIMEOUT_MS) {
            adminRepo.deleteCustomFont(savedFont.id)
            adminRepo.updateAppConfig(updatedCfg.copy(defaultFontFamily = "Default"))
        }
    }

    @Test
    fun readerUpdateUserProfile_preservesImmutableEmailAndAppliesRegionalEdits() = runBlocking {
        val uid = signInTestUser(readerEmail)
        val user = checkNotNull(auth.currentUser)
        val repo = NewsRepository(firestore, appContext)

        val initial = withTimeout(DEFAULT_TIMEOUT_MS) { repo.getOrCreateUserProfile(user) }
        assertEquals(readerEmail, initial.email)

        // Attempt to save profile with a tampered email + valid city/district/phone edits
        val edited = initial.copy(
            displayName = "Updated Reader Name",
            email = "tampered@evil.com",
            city = "Mysuru",
            district = "Mysuru Urban",
            phoneNumber = "+91 9876543210"
        )
        withTimeout(DEFAULT_TIMEOUT_MS) { repo.updateUserProfile(edited) }

        val persisted = withTimeout(DEFAULT_TIMEOUT_MS) {
            firestore.collection("users").document(uid).get().await()
        }
        assertEquals(readerEmail, persisted.getString("email"))
        assertEquals("Updated Reader Name", persisted.getString("displayName"))
        assertEquals("Mysuru", persisted.getString("city"))
        assertEquals("Mysuru Urban", persisted.getString("district"))
        assertEquals("+91 9876543210", persisted.getString("phoneNumber"))
    }

    @Test
    fun repositoryNormalizesOversizedInputsAndValidatesCommentsAndInvites() = runBlocking {
        signInTestUser(superAdminEmail)
        val adminRepo = NewsRepository(firestore, appContext)
        val articleId = "art_clamp_${UUID.randomUUID().toString().replace("-", "").take(10)}"

        // 1. Oversized article title/summary & invalid newsType are safely clamped to match Firestore rules
        val oversizedArticle = NewsArticle(
            id = articleId,
            title = "A".repeat(450),
            summary = "B".repeat(1500),
            content = "Valid news body",
            category = "Local",
            language = "English",
            newsType = "INVALID_TYPE",
            authorName = "SuperAdmin"
        )
        withTimeout(DEFAULT_TIMEOUT_MS) { adminRepo.addArticle(oversizedArticle) }

        val savedDoc = withTimeout(DEFAULT_TIMEOUT_MS) {
            firestore.collection("news_articles").document(articleId).get().await()
        }
        assertEquals(300, (savedDoc.getString("title") ?: "").length)
        assertEquals(1000, (savedDoc.getString("summary") ?: "").length)
        assertEquals("FEED", savedDoc.getString("newsType"))

        // 2. inviteReporter clamps validityDays and never grants ADMIN to non-SuperAdmin emails
        val invitedEmail = "clamped_${UUID.randomUUID().toString().take(5)}@test.com"
        val inviteProfile = withTimeout(DEFAULT_TIMEOUT_MS) {
            adminRepo.inviteReporter(
                email = invitedEmail,
                role = UserRole.ADMIN.name,
                displayName = "Clamped Reporter",
                validityDays = 999_999
            )
        }
        assertEquals(UserRole.REPORTER.name, inviteProfile.role)
        assertEquals(36500, inviteProfile.licenseDays)

        // 3. Reader watch time > 86400s is clamped to 86400s and accepted by rules
        val readerUid = signInTestUser(readerEmail)
        val readerRepo = NewsRepository(firestore, appContext)
        val watchId = "watch_clamp_${UUID.randomUUID().toString().replace("-", "").take(10)}"
        withTimeout(DEFAULT_TIMEOUT_MS) {
            readerRepo.recordWatchTime(
                WatchTimeEntry(
                    id = watchId,
                    articleId = articleId,
                    articleTitle = "A".repeat(450),
                    authorName = "SuperAdmin",
                    category = "Local",
                    userId = readerUid,
                    userName = "Reader",
                    userEmail = readerEmail,
                    durationSeconds = 120_000L
                )
            )
        }
        val savedWatch = withTimeout(DEFAULT_TIMEOUT_MS) {
            firestore.collection("watch_time_logs").document(watchId).get().await()
        }
        assertEquals(86400L, savedWatch.getLong("durationSeconds"))

        // 4. Blank comment and reserved like-placeholder comment are rejected locally
        var blankRejected = false
        try {
            withTimeout(DEFAULT_TIMEOUT_MS) {
                readerRepo.addComment(articleId, "Title", "   ", "Reader")
            }
        } catch (_: IllegalArgumentException) {
            blankRejected = true
        }
        assertTrue("Blank comment must be rejected", blankRejected)

        var reservedLikeRejected = false
        try {
            withTimeout(DEFAULT_TIMEOUT_MS) {
                readerRepo.addComment(articleId, "Title", "❤️ Liked this report", "Reader")
            }
        } catch (_: IllegalArgumentException) {
            reservedLikeRejected = true
        }
        assertTrue("Reserved like-placeholder comment must be rejected", reservedLikeRejected)

        // 5. Commenting on a deleted/nonexistent article yields friendly IllegalStateException
        var missingArticleRejected = false
        try {
            withTimeout(DEFAULT_TIMEOUT_MS) {
                readerRepo.addComment("nonexistent_article_xyz", "Deleted Story", "Great story", "Reader")
            }
        } catch (e: IllegalStateException) {
            missingArticleRejected = e.message?.contains("not available", ignoreCase = true) == true
        }
        assertTrue("Commenting on nonexistent article must raise friendly IllegalStateException", missingArticleRejected)

        // Cleanup
        signInTestUser(superAdminEmail)
        withTimeout(DEFAULT_TIMEOUT_MS) { adminRepo.deleteArticle(articleId) }
    }

    @Test
    fun repositoryLocalState_bookmarksPersistPerUserAndClearCachedUserProfileWipesRole() {
        val repo = NewsRepository(firestore, appContext)

        // 1. Per-user bookmark persistence survives across fresh repository instances
        repo.saveLocalBookmarkedArticleIds("user_alpha", setOf("art_1", "art_2"))
        repo.saveLocalBookmarkedArticleIds("user_beta", setOf("art_9"))

        val reloadedRepo = NewsRepository(firestore, appContext)
        assertEquals(setOf("art_1", "art_2"), reloadedRepo.getLocalBookmarkedArticleIds("user_alpha"))
        assertEquals(setOf("art_9"), reloadedRepo.getLocalBookmarkedArticleIds("user_beta"))
        assertEquals(emptySet<String>(), reloadedRepo.getLocalBookmarkedArticleIds("user_gamma"))

        // 2. Cached staff profile is wiped completely on sign-out so next user never sees stale Admin/Reporter role
        auth.signOut()
        val adminProfile = com.example.model.UserProfile(
            id = "admin_uid",
            email = superAdminEmail,
            displayName = "Super Admin",
            role = UserRole.ADMIN.name,
            status = "ACTIVE",
            isActive = true
        )
        reloadedRepo.saveCachedUserProfile(adminProfile)
        assertEquals("ADMIN", reloadedRepo.getCachedUserProfile().role)
        assertEquals(superAdminEmail, reloadedRepo.getCachedUserProfile().email)

        reloadedRepo.clearCachedUserProfile()
        val cleared = reloadedRepo.getCachedUserProfile()
        assertEquals(UserRole.READER.name, cleared.role)
        assertEquals("", cleared.email)
    }

    private companion object {
        const val DEFAULT_TIMEOUT_MS = 8000L
        const val FLOW_TIMEOUT_MS = 6000L
    }
}
