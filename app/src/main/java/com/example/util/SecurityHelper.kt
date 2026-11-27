package com.example.util

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import com.example.BuildConfig
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class AppIntegrityReport(
    val packageName: String,
    val expectedPackageName: String,
    val isPackageValid: Boolean,
    val isDebuggableInRelease: Boolean,
    val signingCertSha256: String
) {
    val isHealthy: Boolean get() = isPackageValid && !isDebuggableInRelease
}

sealed class PinVerifyResult {
    object Success : PinVerifyResult()
    data class Invalid(val remainingAttempts: Int) : PinVerifyResult()
    data class LockedOut(val retryAfterSeconds: Int) : PinVerifyResult()
}

/**
 * Centralized defensive security helpers:
 * - Strict HTTPS + SSRF host validation
 * - Allowlisted YouTube URI validation for external ACTION_VIEW intents
 * - Deep link sanity checks
 * - Constant-time gateway PIN verification with brute-force lockout
 * - Runtime APK integrity signal inspection (defense-in-depth; never sole auth)
 * - Dynamic FLAG_SECURE protection for sensitive Admin/Editorial screens
 */
object SecurityHelper {

    private val ALLOWED_YOUTUBE_HOSTS = setOf(
        "youtube.com",
        "www.youtube.com",
        "m.youtube.com",
        "youtu.be"
    )

    private const val MAX_PIN_ATTEMPTS = 5
    private const val PIN_LOCKOUT_MS = 60_000L

    private val failedPinAttempts = AtomicInteger(0)
    private val pinLockoutUntilMs = AtomicLong(0L)

    /**
     * Validates a remote URL strictly for HTTPS and blocks loopback, link-local,
     * metadata, and private RFC1918 addresses.
     */
    fun isSafeRemoteHttpsUrl(rawUrl: String?): Boolean {
        val trimmed = rawUrl.orEmpty().trim()
        if (trimmed.isBlank() || trimmed.length > 1000) return false
        if (!trimmed.startsWith("https://", ignoreCase = true)) return false
        return try {
            val parsed = URI(trimmed)
            val host = parsed.host?.lowercase()?.trim().orEmpty()
            if (host.isBlank() || !host.contains('.')) return false
            !isBlockedInternalHost(host)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Pure-JVM check that a video link is strictly HTTPS and points to an official YouTube host.
     */
    fun isValidHttpsYoutubeUrl(rawUrl: String?): Boolean {
        val trimmed = rawUrl.orEmpty().trim()
        if (!isSafeRemoteHttpsUrl(trimmed)) return false
        return try {
            val parsed = URI(trimmed)
            val host = parsed.host?.lowercase()?.trim().orEmpty()
            host in ALLOWED_YOUTUBE_HOSTS
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Validates that a video link is strictly HTTPS and points to an official YouTube host
     * before passing it to an external ACTION_VIEW Intent.
     */
    fun safeHttpsYoutubeUri(rawUrl: String?): Uri? {
        val trimmed = rawUrl.orEmpty().trim()
        if (!isValidHttpsYoutubeUrl(trimmed)) return null
        return try {
            Uri.parse(trimmed)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Pure-JVM validator for incoming reporter invitation deep links (`cityvoice://invite?...`).
     */
    fun isValidInviteDeepLinkString(rawUri: String?): Boolean {
        val trimmed = rawUri.orEmpty().trim()
        if (trimmed.isBlank() || trimmed.length > 1024) return false
        return try {
            val parsed = URI(trimmed)
            parsed.scheme.equals("cityvoice", ignoreCase = true) &&
                parsed.host.equals("invite", ignoreCase = true)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Validates incoming reporter invitation deep links (`cityvoice://invite?...`).
     * Never grants roles directly from deep-link query parameters; only routes to auth verification.
     */
    fun isValidInviteDeepLink(uri: Uri?): Boolean {
        if (uri == null) return false
        return isValidInviteDeepLinkString(uri.toString())
    }

    /**
     * Constant-time string comparison to avoid timing side-channels.
     */
    fun constantTimeEquals(a: String, b: String): Boolean {
        val bytesA = a.toByteArray(Charsets.UTF_8)
        val bytesB = b.toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(bytesA, bytesB)
    }

    /**
     * Rate-limited constant-time verification for the hidden Admin gateway UI shortcut PIN.
     * Note: This PIN only reveals the Google Sign-In admin screen — true admin privileges
     * are strictly enforced by Firebase Auth + Firestore Security Rules.
     */
    fun verifyGatewayPin(
        enteredPin: String,
        expectedPin: String,
        nowMillis: Long = System.currentTimeMillis()
    ): PinVerifyResult {
        val lockedUntil = pinLockoutUntilMs.get()
        if (lockedUntil > nowMillis) {
            val waitSec = ((lockedUntil - nowMillis + 999L) / 1000L).toInt().coerceAtLeast(1)
            return PinVerifyResult.LockedOut(waitSec)
        }

        val cleanEntered = enteredPin.trim()
        val cleanExpected = expectedPin.trim().ifBlank { "7676" }

        if (cleanEntered.isNotEmpty() && constantTimeEquals(cleanEntered, cleanExpected)) {
            failedPinAttempts.set(0)
            pinLockoutUntilMs.set(0L)
            return PinVerifyResult.Success
        }

        val fails = failedPinAttempts.incrementAndGet()
        return if (fails >= MAX_PIN_ATTEMPTS) {
            pinLockoutUntilMs.set(nowMillis + PIN_LOCKOUT_MS)
            failedPinAttempts.set(0)
            PinVerifyResult.LockedOut((PIN_LOCKOUT_MS / 1000L).toInt())
        } else {
            PinVerifyResult.Invalid(MAX_PIN_ATTEMPTS - fails)
        }
    }

    internal fun resetPinRateLimiterForTest() {
        failedPinAttempts.set(0)
        pinLockoutUntilMs.set(0L)
    }

    /**
     * Defense-in-depth APK integrity inspection. Detects unexpected package ID repackaging
     * or FLAG_DEBUGGABLE tampering on release builds. Backend Firestore Rules & App Check
     * remain the authoritative security enforcement layer.
     */
    fun inspectAppIntegrity(context: Context): AppIntegrityReport {
        val actualPkg = context.packageName
        val expectedPkg = BuildConfig.APPLICATION_ID
        val isDebuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val debuggableInRelease = !BuildConfig.DEBUG && isDebuggable
        val certSha = readSigningCertSha256(context)
        return AppIntegrityReport(
            packageName = actualPkg,
            expectedPackageName = expectedPkg,
            isPackageValid = actualPkg == expectedPkg,
            isDebuggableInRelease = debuggableInRelease,
            signingCertSha256 = certSha
        )
    }

    private fun readSigningCertSha256(context: Context): String {
        return try {
            val pm = context.packageManager
            val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                info.signingInfo?.apkContentsSigners
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures
            }
            val firstCert = signatures?.firstOrNull()?.toByteArray() ?: return ""
            MessageDigest.getInstance("SHA-256")
                .digest(firstCert)
                .joinToString(":") { "%02X".format(it) }
        } catch (_: Throwable) {
            ""
        }
    }

    internal fun isBlockedInternalHost(host: String): Boolean {
        val h = host.lowercase().trim().removePrefix("[").removeSuffix("]")
        if (h == "localhost" || h == "0.0.0.0" || h == "::1" || h.endsWith(".local") || h.endsWith(".internal")) {
            return true
        }
        val ipv4 = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""").matchEntire(h)
        if (ipv4 != null) {
            val o1 = ipv4.groupValues[1].toIntOrNull() ?: return true
            val o2 = ipv4.groupValues[2].toIntOrNull() ?: return true
            if (o1 == 127 || o1 == 10 || o1 == 0) return true
            if (o1 == 169 && o2 == 254) return true // Cloud metadata / link-local
            if (o1 == 192 && o2 == 168) return true
            if (o1 == 172 && o2 in 16..31) return true
        }
        return false
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

    /**
     * Dynamically applies FLAG_SECURE while sensitive Admin/Editorial screens are visible,
     * preventing screenshots and recent-apps thumbnail leaks on shared or stolen devices.
     */
    @Composable
    fun SecureScreenFlag() {
        val context = LocalContext.current
        DisposableEffect(context) {
            val window = context.findActivity()?.window
            window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            onDispose {
                window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }
}
