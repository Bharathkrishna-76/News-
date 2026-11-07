package com.example.model

import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.ServerTimestamp
import java.io.Serializable

enum class UserRole {
    ADMIN,
    REPORTER
}

data class UserProfile(
    @DocumentId val id: String = "",
    val email: String = "",
    val displayName: String = "",
    val role: String = UserRole.REPORTER.name, // "ADMIN" or "REPORTER"
    val isActive: Boolean = true, // Can be activated or blocked/deactivated by admin
    val status: String = "ACTIVE", // "ACTIVE", "INVITED", "PENDING"
    val invitedBy: String = "",
    val phoneNumber: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) : Serializable {
    val isAdmin: Boolean get() = role.equals(UserRole.ADMIN.name, ignoreCase = true)
    val isReporter: Boolean get() = role.equals(UserRole.REPORTER.name, ignoreCase = true) || isAdmin
    val isInvited: Boolean get() = status.equals("INVITED", ignoreCase = true)
}

data class AppConfig(
    @DocumentId val id: String = "general",
    val appName: String = "CityVoice",
    val tagline: String = "Live Local News & Public Voice",
    val aboutText: String = "CityVoice is an independent, hyper-local news network delivering transparent, real-time public reports, community journalism, and civic updates.",
    val helpContactEmail: String = "echo.cloud76@gmail.com",
    val helpContactPhone: String = "+91 98450 12345",
    val helplineAddress: String = "City Media Complex, 4th Floor, Metro Center",
    val appVersion: String = "v2.9.0",
    val secretPin: String = "7676",
    val customLogoUrl: String = "",
    val defaultFontFamily: String = "Default",
    val scrollingMarqueeText: String = "Welcome to CityVoice • Real-time verified local news • Live Kannada, English, Telugu & Hindi reports",
    val latestVersion: String = "2.9.0",
    val updateTitle: String = "🚀 CityVoice v2.9.0 Update!",
    val updateNotes: String = "• Google Drive Autolink: Paste any Drive link in Admin panel to fix 404 errors\n• New: Smart URL converter for direct APK downloads\n• Improved: Fixed public access permission issues\n• Fixed: Reporter invitation WhatsApp sharing",
    val updateApkUrl: String = "", // Instruct user to paste Drive link in Admin panel
    val isUpdateForce: Boolean = false,
    val updateBroadcastActive: Boolean = true
) : Serializable
