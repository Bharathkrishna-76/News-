package com.example.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.PropertyName

/**
 * Authoritative server-side reporter license record stored in `/reporter_licenses/{licenseId}`.
 *
 * Security invariants enforced by Firestore Security Rules:
 * - Only SuperAdmin can create, update, renew, revoke, or delete license records.
 * - Reporters can only read their own license document (matched by verified email).
 * - Prevents device-clock manipulation or local client tampering from extending/forging access.
 */
@Keep
@IgnoreExtraProperties
data class ReporterLicense(
    @DocumentId
    val id: String = "",
    val email: String = "",
    val userId: String = "",
    val displayName: String = "",
    val role: String = "REPORTER",
    val licenseDays: Int = 30,
    val expiresAtMillis: Long = 0L,
    val status: String = STATUS_GRANTED, // GRANTED, ACTIVE, REVOKED, EXPIRED
    @get:PropertyName("isActive")
    @set:PropertyName("isActive")
    var isActive: Boolean = true,
    val grantedBy: String = "",
    val grantedAt: Timestamp? = null,
    val updatedAt: Timestamp? = null
) {
    fun isEffectivelyActive(nowMillis: Long = System.currentTimeMillis()): Boolean {
        if (!isActive) return false
        if (status.equals(STATUS_REVOKED, ignoreCase = true) ||
            status.equals(STATUS_EXPIRED, ignoreCase = true) ||
            status.equals("BLOCKED", ignoreCase = true)
        ) {
            return false
        }
        if (licenseDays <= 0) return false
        if (expiresAtMillis > 0L && nowMillis > expiresAtMillis) return false
        return true
    }

    companion object {
        const val STATUS_GRANTED = "GRANTED"
        const val STATUS_ACTIVE = "ACTIVE"
        const val STATUS_REVOKED = "REVOKED"
        const val STATUS_EXPIRED = "EXPIRED"

        fun documentIdForEmail(email: String): String {
            val clean = email.trim().lowercase()
            return "lic_" + clean.replace("@", "_at_").replace(".", "_")
        }
    }
}
