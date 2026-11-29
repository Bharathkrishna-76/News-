package com.example.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.PropertyName
import com.google.firebase.firestore.ServerTimestamp
import java.io.Serializable

enum class UserRole {
    ADMIN,
    REPORTER,
    READER
}

@Keep
@IgnoreExtraProperties
data class UserProfile(
    @DocumentId val id: String = "",
    val email: String = "",
    val displayName: String = "",
    val role: String = "READER", // "ADMIN", "REPORTER", or "READER"
    @get:PropertyName("isActive") @PropertyName("isActive") val isActive: Boolean = true, // Can be activated or blocked/deactivated by admin
    val status: String = "ACTIVE", // "ACTIVE", "INVITED", "PENDING"
    val invitedBy: String = "",
    val phoneNumber: String = "",
    val city: String = "",
    val district: String = "",
    val photoUrl: String = "",
    val licenseDays: Int = 30, // Default 30-day license for reporters
    val licenseExpiresAtMillis: Long = 0L, // 0 means unexpired / perpetual until set, or computed upon activation
    val inviteToken: String = "", // Unique token generated for each invitation
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) : Serializable {
    val isAdmin: Boolean get() = role.equals(UserRole.ADMIN.name, ignoreCase = true)
    val isReporter: Boolean get() = role.equals(UserRole.REPORTER.name, ignoreCase = true) || isAdmin
    val isReader: Boolean get() = !isAdmin && !role.equals(UserRole.REPORTER.name, ignoreCase = true)
    val isInvited: Boolean get() = status.equals("INVITED", ignoreCase = true)
    
    val isSuperAdmin: Boolean get() = email.equals("echo.cloud76@gmail.com", ignoreCase = true)

    // Check if reporter license is expired (only superadmin echo.cloud76@gmail.com is perpetual)
    val isLicenseExpired: Boolean get() {
        if (isSuperAdmin) return false
        if (status.equals("EXPIRED", ignoreCase = true)) return true
        if (licenseExpiresAtMillis > 0L) {
            return System.currentTimeMillis() > licenseExpiresAtMillis
        }
        return false
    }

    val daysRemaining: Int get() {
        if (isSuperAdmin) return 9999
        if (status.equals("EXPIRED", ignoreCase = true)) return 0
        if (licenseExpiresAtMillis > 0L) {
            val diff = licenseExpiresAtMillis - System.currentTimeMillis()
            return if (diff <= 0L) 0 else ((diff + 86399999L) / (1000L * 60 * 60 * 24L)).toInt()
        }
        return licenseDays.coerceAtLeast(0)
    }

    fun buildDirectLink(downloadBaseUrl: String): String {
        val cleanEmail = email.trim().lowercase()
        val token = if (inviteToken.isNotBlank()) inviteToken else cleanEmail.replace("@", "_at_").replace(".", "_")
        return "cityvoice://invite?email=${java.net.URLEncoder.encode(cleanEmail, "UTF-8")}&role=${role}&days=${licenseDays}&token=${token}&download=${java.net.URLEncoder.encode(downloadBaseUrl, "UTF-8")}"
    }
}

@Keep
@IgnoreExtraProperties
data class AppConfig(
    @DocumentId val id: String = "general",
    val appName: String = "CityVoice",
    val tagline: String = "Live Local News & Public Voice",
    val aboutText: String = "CityVoice is an independent, hyper-local news network delivering transparent, real-time public reports, community journalism, and civic updates.",
    val helpContactEmail: String = "echo.cloud76@gmail.com",
    val helpContactPhone: String = "+91 98450 12345",
    val helplineAddress: String = "City Media Complex, 4th Floor, Metro Center",
    val appVersion: String = "v3.2.21",
    val secretPin: String = "7676",
    val customLogoUrl: String = "",
    val defaultFontFamily: String = "Default",
    val scrollingMarqueeText: String = "Welcome to CityVoice • Real-time verified local news • Live Kannada, English, Telugu & Hindi reports",
    val latestVersion: String = "3.2.21",
    val latestVersionCode: Int = 0,
    val updateTitle: String = "🚀 CityVoice Latest Version Update",
    val updateNotes: String = "• New custom CityVoice adaptive app icon across all launcher shapes and densities\n• Content-driven animated broadcast splash screen with rising city skyline, sonar waves, live voice equalizer & live headline wire\n• Seamless GitHub Releases auto-update with clickable notifications",
    val updateApkUrl: String = "",
    val activeReleaseId: String = "",
    val activeDriveFileId: String = "",
    val activeApkFileName: String = "",
    val activeApkSizeBytes: Long = 0L,
    val activeApkSha256: String = "",
    val previousReleaseId: String = "",
    val rollbackNotice: String = "",
    val isUpdateForce: Boolean = false,
    val updateBroadcastActive: Boolean = false,
    val githubRepoOwner: String = "",
    val githubRepoName: String = "",
    val githubReleasesEnabled: Boolean = false,
    val githubAutoCheckEnabled: Boolean = true,
    val githubIncludePrereleases: Boolean = false,
    val updateSource: String = "GITHUB",
    val isAppSuspended: Boolean = false,
    val suspensionMessage: String = "App is temporarily undergoing scheduled maintenance. Please check back later.",
    val termsAndConditionsNote: String = DEFAULT_TERMS_AND_CONDITIONS,
    val updatedAtMillis: Long = 0L
) : Serializable {
    val hasUploadedApkUrl: Boolean
        get() = isValidUploadedApkUrl(updateApkUrl)

    val hasGitHubReleaseConfig: Boolean
        get() = githubRepoOwner.trim().isNotBlank() && githubRepoName.trim().isNotBlank()

    val githubRepoSlug: String
        get() = if (hasGitHubReleaseConfig) "${githubRepoOwner.trim()}/${githubRepoName.trim()}" else ""

    val isGitHubUpdateSource: Boolean
        get() = updateSource.equals("GITHUB", ignoreCase = true) ||
            activeReleaseId.startsWith("gh_", ignoreCase = true) ||
            updateApkUrl.contains("github.com", ignoreCase = true) ||
            updateApkUrl.contains("githubusercontent.com", ignoreCase = true)

    fun resolvedUpdateApkUrl(): String {
        val trimmed = updateApkUrl.trim()
        if (!isValidUploadedApkUrl(trimmed)) return ""
        return trimmed
    }

    fun isUpdateReadyForUser(currentVersionName: String, currentVersionCode: Int = 0): Boolean {
        if (isAppSuspended) return false
        if (!updateBroadcastActive) return false
        if (!hasUploadedApkUrl) return false
        if (latestVersionCode > 0 && currentVersionCode > 0) {
            if (latestVersionCode > currentVersionCode) return true
            if (latestVersionCode < currentVersionCode) return false
            return isVersionNewer(latestVersion, currentVersionName)
        }
        return isVersionNewer(latestVersion, currentVersionName)
    }

    fun updateIdentityKey(): String =
        "${normalizeVersion(latestVersion)}_${latestVersionCode}_${activeReleaseId.trim()}"

    companion object {
        const val LEGACY_PREVIEW_APK_URL = "https://ais-pre-i5p5xu2oaqof7x5ryrp3v3-479721705625.asia-southeast1.run.app/CityVoice.apk"

        fun normalizeVersion(version: String?): String =
            version.orEmpty().trim().lowercase().removePrefix("v")

        fun isVersionNewer(latest: String?, current: String?): Boolean {
            val cleanLatest = normalizeVersion(latest)
            val cleanCurrent = normalizeVersion(current)
            if (cleanLatest.isBlank() || cleanLatest == cleanCurrent) return false
            val numRegex = Regex("^\\d+")
            val latestParts = cleanLatest.split('.').map { numRegex.find(it)?.value?.toIntOrNull() ?: 0 }
            val currentParts = cleanCurrent.split('.').map { numRegex.find(it)?.value?.toIntOrNull() ?: 0 }
            for (i in 0 until maxOf(latestParts.size, currentParts.size)) {
                val l = latestParts.getOrElse(i) { 0 }
                val c = currentParts.getOrElse(i) { 0 }
                if (l > c) return true
                if (l < c) return false
            }
            return false
        }

        fun isValidUploadedApkUrl(url: String?): Boolean {
            val trimmed = url.orEmpty().trim()
            if (trimmed.isBlank()) return false
            if (trimmed.equals(LEGACY_PREVIEW_APK_URL, ignoreCase = true)) return false
            return com.example.util.SecurityHelper.isSafeRemoteHttpsUrl(trimmed)
        }

        const val DEFAULT_TERMS_AND_CONDITIONS =
            "Welcome to CityVoice Live Local News & Public Voice.\n\n" +
            "Before signing in with Google, please read and agree to the following Terms & Conditions:\n\n" +
            "1. Authentic Community Participation: Use your verified Google account responsibly. Spam, impersonation, hate speech, harassment, or knowingly false information in comments or reports is strictly prohibited.\n" +
            "2. Account & Editorial Roles: Reader accounts may browse stories, like, comment, and track reading streaks. Editorial publishing access is restricted solely to Administrator-invited journalists with active licenses.\n" +
            "3. Privacy & Usage Analytics: Your name, email, watch duration, comments, and daily active streak progress are stored securely in CityVoice's encrypted Firebase database strictly to power personalization, newsroom analytics, and streak leaderboards.\n" +
            "4. Service Availability: CityVoice Administrators reserve the right to moderate comments, revoke editorial access, or temporarily suspend app services for maintenance at any time.\n" +
            "5. Future Advertisements & Sponsored Content: CityVoice is provided free to readers, and future app updates may introduce relevant advertisements, local promotions, or sponsored placements within feeds or banners to support ongoing newsroom operations.\n\n" +
            "By continuing to sign in with Google, you acknowledge and accept these Terms & Conditions."

        fun resolveTermsWithDefaults(raw: String?): String {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isBlank()) return DEFAULT_TERMS_AND_CONDITIONS
            val isLegacyDefault = trimmed.contains("4. Service Availability: CityVoice Administrators") &&
                !trimmed.contains("5. Future Advertisements", ignoreCase = true)
            return if (isLegacyDefault) DEFAULT_TERMS_AND_CONDITIONS else trimmed
        }
    }
}

