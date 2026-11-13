package com.example.model

import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.ServerTimestamp
import java.io.Serializable

enum class UserRole {
    ADMIN,
    REPORTER,
    READER
}

data class UserProfile(
    @DocumentId val id: String = "",
    val email: String = "",
    val displayName: String = "",
    val role: String = "READER", // "ADMIN", "REPORTER", or "READER"
    val isActive: Boolean = true, // Can be activated or blocked/deactivated by admin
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

data class AppConfig(
    @DocumentId val id: String = "general",
    val appName: String = "CityVoice",
    val tagline: String = "Live Local News & Public Voice",
    val aboutText: String = "CityVoice is an independent, hyper-local news network delivering transparent, real-time public reports, community journalism, and civic updates.",
    val helpContactEmail: String = "echo.cloud76@gmail.com",
    val helpContactPhone: String = "+91 98450 12345",
    val helplineAddress: String = "City Media Complex, 4th Floor, Metro Center",
    val appVersion: String = "v3.2.4",
    val secretPin: String = "7676",
    val customLogoUrl: String = "",
    val defaultFontFamily: String = "Default",
    val scrollingMarqueeText: String = "Welcome to CityVoice • Real-time verified local news • Live Kannada, English, Telugu & Hindi reports",
    val latestVersion: String = "3.2.4",
    val updateTitle: String = "🚀 CityVoice Latest Version Update",
    val updateNotes: String = "• Real-time news sync across all devices\n• Instant remote killswitch maintenance broadcast\n• Flexible reporter license validity management\n• Permanent article deletion & persistent session sign-in",
    val updateApkUrl: String = "https://ais-pre-i5p5xu2oaqof7x5ryrp3v3-479721705625.asia-southeast1.run.app/CityVoice.apk",
    val isUpdateForce: Boolean = false,
    val updateBroadcastActive: Boolean = false,
    val isAppSuspended: Boolean = false,
    val suspensionMessage: String = "App is temporarily undergoing scheduled maintenance. Please check back later.",
    val updatedAtMillis: Long = 0L
) : Serializable
