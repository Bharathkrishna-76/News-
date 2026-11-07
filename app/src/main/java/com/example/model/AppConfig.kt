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
    val aboutText: String = "CityVoice is an independent, hyper-local news network delivering transparent, real-time public reports, breaking civic updates, and community journalism across Kannada, English, Telugu, and Hindi.",
    val helpContactEmail: String = "echo.cloud76@gmail.com",
    val helpContactPhone: String = "+91 98450 12345",
    val helplineAddress: String = "City Media Complex, 4th Floor, Metro Center",
    val appVersion: String = "v2.5.0",
    val secretPin: String = "7676",
    val customLogoUrl: String = "",
    val defaultFontFamily: String = "Default", // "Default", "Serif", "Monospace", "Cursive", "Kannada", etc.
    val scrollingMarqueeText: String = "Welcome to CityVoice • Real-time verified local news • Live Kannada, English, Telugu & Hindi reports",
    val latestVersion: String = "2.5.0",
    val updateTitle: String = "New CityVoice Update Available!",
    val updateNotes: String = "• Google News & Dailyhunt premium layout\n• Added Kannada fonts (Noto Sans, Anek, Hubballi)\n• Real-time breaking marquee ticker\n• Auto YouTube video thumbnail desk",
    val updateApkUrl: String = "https://ais-dev-i5p5xu2oaqof7x5ryrp3v3-479721705625.asia-southeast1.run.app",
    val isUpdateForce: Boolean = false,
    val updateBroadcastActive: Boolean = false
) : Serializable

