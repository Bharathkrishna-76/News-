package com.example.util

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.view.WindowManager
import androidx.annotation.Keep
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import com.example.BuildConfig
import java.io.File
import java.net.URI
import java.security.KeyFactory
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

data class AppIntegrityReport(
    val packageName: String,
    val expectedPackageName: String,
    val isPackageValid: Boolean,
    val isDebuggableInRelease: Boolean,
    val signingCertSha256: String,
    val isDebugBuild: Boolean = false,
    val expectedSigningCertSha256: String = "",
    val isSigningCertPinned: Boolean = false,
    val isSigningCertValid: Boolean = true
) {
    val isHealthy: Boolean
        get() = isPackageValid && !isDebuggableInRelease && (!isSigningCertPinned || isSigningCertValid)

    val failureSummary: String
        get() = when {
            !isPackageValid -> "Installed application package ID does not match the official CityVoice package."
            isDebuggableInRelease -> "Release installation appears modified (debuggable flag enabled)."
            isSigningCertPinned && !isSigningCertValid -> "Application signing certificate does not match the official CityVoice release signature."
            else -> ""
        }
}

@Keep
data class SignedUpdateManifest(
    val versionCode: Int,
    val versionName: String,
    val apkDownloadUrl: String,
    val sha256: String,
    val mandatory: Boolean = false,
    val minVersionCode: Int = 0,
    val apkFileName: String = "",
    val apkSizeBytes: Long = 0L,
    val signatureBase64: String = ""
)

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
 * - Runtime APK authenticity & signing certificate verification (defense-in-depth; never sole auth)
 * - ECDSA P-256 (SHA256withECDSA) signed update manifest verification
 * - AndroidKeyStore HMAC-SHA256 sealing for offline-grace cached server state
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
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val LOCAL_SEAL_KEY_ALIAS = "cityvoice_local_access_seal_v1"

    /** Reasonable offline grace period (72 hours) so temporary Firebase/network outages never lock out legitimate users. */
    const val OFFLINE_GRACE_PERIOD_MS = 72L * 60L * 60L * 1000L

    private val SHA256_HEX_REGEX = Regex("^[0-9A-F]{64}$")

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
     * Normalizes valid YouTube URLs (including http:// or scheme-less youtu.be / www.youtube.com links)
     * into strict HTTPS URLs, or returns null if the URL is not an allowed YouTube host.
     */
    fun normalizeHttpsYoutubeUrl(rawUrl: String?): String? {
        val trimmed = rawUrl.orEmpty().trim()
        if (trimmed.isBlank()) return null
        val candidate = when {
            trimmed.startsWith("https://", ignoreCase = true) ->
                "https://" + trimmed.substring(8)
            trimmed.startsWith("http://", ignoreCase = true) ->
                "https://" + trimmed.substring(7)
            !trimmed.contains("://") ->
                "https://$trimmed"
            else -> trimmed
        }
        return if (isValidHttpsYoutubeUrl(candidate)) candidate else null
    }

    /**
     * Validates that a video link is strictly HTTPS and points to an official YouTube host
     * before passing it to an external ACTION_VIEW Intent.
     */
    fun safeHttpsYoutubeUri(rawUrl: String?): Uri? {
        val normalized = normalizeHttpsYoutubeUrl(rawUrl) ?: return null
        return try {
            Uri.parse(normalized)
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
     * Validates that a Firestore document ID does not contain path separators ('/'),
     * traversal segments ('..' or '.'), control/null characters, or excessive length.
     */
    fun isSafeFirestoreDocId(rawId: String?): Boolean {
        val id = rawId?.trim().orEmpty()
        if (id.isEmpty() || id.length > 128) return false
        if (id == "." || id == ".." || id.contains("..")) return false
        if (id.contains('/') || id.contains('\\')) return false
        if (id.any { it.code < 0x20 || it.code == 0x7F }) return false
        return true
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
     * Normalizes a SHA-256 certificate fingerprint (with or without colons/spaces) to
     * 64 uppercase hexadecimal characters, or returns an empty string if invalid.
     */
    fun normalizeCertFingerprint(raw: String?): String {
        val cleaned = raw.orEmpty()
            .trim()
            .replace(":", "")
            .replace("-", "")
            .replace(" ", "")
            .uppercase()
        return if (SHA256_HEX_REGEX.matches(cleaned)) cleaned else ""
    }

    /**
     * Pure-JVM integrity evaluation helper so both runtime checks and unit tests share
     * the exact same logic. Debug builds never false-positive on release certificate pins.
     */
    fun evaluateAppIntegrity(
        actualPackageName: String,
        expectedPackageName: String,
        isDebugBuild: Boolean,
        isAppFlagDebuggable: Boolean,
        actualSigningCertSha256: String,
        configuredOfficialCertSha256: String
    ): AppIntegrityReport {
        val normalizedActual = normalizeCertFingerprint(actualSigningCertSha256)
        val normalizedExpected = normalizeCertFingerprint(configuredOfficialCertSha256)
        val debuggableInRelease = !isDebugBuild && isAppFlagDebuggable
        // Only enforce release certificate pinning on non-debug builds when a valid 64-hex pin was provided at build time
        val certPinned = !isDebugBuild && normalizedExpected.isNotEmpty()
        val certValid = if (!certPinned) {
            true
        } else {
            normalizedActual.isNotEmpty() && constantTimeEquals(normalizedActual, normalizedExpected)
        }

        return AppIntegrityReport(
            packageName = actualPackageName,
            expectedPackageName = expectedPackageName,
            isPackageValid = actualPackageName == expectedPackageName,
            isDebuggableInRelease = debuggableInRelease,
            signingCertSha256 = normalizedActual,
            isDebugBuild = isDebugBuild,
            expectedSigningCertSha256 = normalizedExpected,
            isSigningCertPinned = certPinned,
            isSigningCertValid = certValid
        )
    }

    /**
     * Defense-in-depth APK authenticity & integrity inspection.
     * Validates expected package ID, rejects FLAG_DEBUGGABLE tampering on release builds,
     * and compares the installed signing certificate against BuildConfig.OFFICIAL_SIGNING_CERT_SHA256
     * when configured at release build time. Backend Firestore Rules remain authoritative.
     */
    fun inspectAppIntegrity(context: Context): AppIntegrityReport {
        val actualPkg = context.packageName
        val expectedPkg = BuildConfig.APPLICATION_ID
        val isDebuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val certSha = readInstalledSigningCertSha256(context)
        return evaluateAppIntegrity(
            actualPackageName = actualPkg,
            expectedPackageName = expectedPkg,
            isDebugBuild = BuildConfig.DEBUG,
            isAppFlagDebuggable = isDebuggable,
            actualSigningCertSha256 = certSha,
            configuredOfficialCertSha256 = BuildConfig.OFFICIAL_SIGNING_CERT_SHA256
        )
    }

    /**
     * Reads the currently installed application's signing certificate SHA-256 fingerprint
     * (64 uppercase hex characters without colons), or empty string if unreadable.
     */
    fun readInstalledSigningCertSha256(context: Context): String {
        return try {
            val pm = context.packageManager
            val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(
                        context.packageName,
                        PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
                    )
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                }
                val signingInfo = info.signingInfo
                if (signingInfo?.hasMultipleSigners() == true) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo?.signingCertificateHistory ?: signingInfo?.apkContentsSigners
                }
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures
            }
            val firstCert = signatures?.firstOrNull()?.toByteArray() ?: return ""
            sha256HexUpper(firstCert)
        } catch (_: Throwable) {
            ""
        }
    }

    /**
     * Reads the signing certificate SHA-256 fingerprint (64 uppercase hex characters) from a
     * downloaded APK archive file on disk prior to installation.
     */
    fun readApkSigningCertSha256(context: Context, apkFile: File): String {
        if (!apkFile.exists() || !apkFile.isFile) return ""
        return try {
            val pm = context.packageManager
            val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageArchiveInfo(
                        apkFile.absolutePath,
                        PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
                    )
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
                }
                val signingInfo = info?.signingInfo
                if (signingInfo?.hasMultipleSigners() == true) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo?.signingCertificateHistory ?: signingInfo?.apkContentsSigners
                }
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNATURES)?.signatures
            }
            val firstCert = signatures?.firstOrNull()?.toByteArray() ?: return ""
            sha256HexUpper(firstCert)
        } catch (_: Throwable) {
            ""
        }
    }

    private fun sha256HexUpper(bytes: ByteArray): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02X".format(it) }
    }

    /**
     * Deterministic canonical payload signed by the CI/offline private ECDSA P-256 key
     * and verified by the app's embedded public key before trusting an update manifest.
     */
    fun canonicalManifestSigningPayload(
        versionCode: Int,
        versionName: String,
        apkDownloadUrl: String,
        sha256: String,
        mandatory: Boolean,
        minVersionCode: Int
    ): String {
        return buildString {
            append("v1|")
            append("versionCode=").append(versionCode).append('|')
            append("versionName=").append(versionName.trim()).append('|')
            append("apkDownloadUrl=").append(apkDownloadUrl.trim()).append('|')
            append("sha256=").append(sha256.trim().lowercase()).append('|')
            append("mandatory=").append(mandatory).append('|')
            append("minVersionCode=").append(minVersionCode.coerceAtLeast(0))
        }
    }

    /**
     * Verifies an ECDSA P-256 (`SHA256withECDSA`) signature over [payloadBytes] using an
     * X.509 SubjectPublicKeyInfo EC public key encoded in Base64 (or PEM format).
     * Never returns true on blank, malformed, or mismatched inputs.
     */
    fun verifyEcdsaSha256Signature(
        payloadBytes: ByteArray,
        signatureBase64: String,
        publicKeyBase64: String
    ): Boolean {
        val cleanSig = signatureBase64.trim()
        val cleanPub = publicKeyBase64
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replace(Regex("\\s+"), "")
            .trim()
        if (payloadBytes.isEmpty() || cleanSig.isEmpty() || cleanPub.isEmpty()) return false

        return try {
            val pubKeyBytes = decodeBase64Strict(cleanPub) ?: return false
            val sigBytes = decodeBase64Strict(cleanSig) ?: return false
            if (pubKeyBytes.isEmpty() || sigBytes.isEmpty()) return false

            val keyFactory = KeyFactory.getInstance("EC")
            val publicKey = keyFactory.generatePublic(X509EncodedKeySpec(pubKeyBytes))
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(publicKey)
            verifier.update(payloadBytes)
            verifier.verify(sigBytes)
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Pure-Kotlin RFC 4648 Base64 decoder safe across Android API 24+ and JVM unit tests.
     */
    internal fun decodeBase64Strict(input: String): ByteArray? {
        val clean = input.replace(Regex("\\s+"), "")
        if (clean.isEmpty() || clean.length % 4 != 0) return null
        val out = ByteArray((clean.length / 4) * 3)
        var outIndex = 0
        var i = 0
        while (i < clean.length) {
            val c0 = base64CharValue(clean[i])
            val c1 = base64CharValue(clean[i + 1])
            val pad2 = clean[i + 2] == '='
            val pad3 = clean[i + 3] == '='
            val c2 = if (pad2) 0 else base64CharValue(clean[i + 2])
            val c3 = if (pad3) 0 else base64CharValue(clean[i + 3])
            if (c0 < 0 || c1 < 0 || (!pad2 && c2 < 0) || (!pad3 && c3 < 0)) return null
            if (pad2 && !pad3) return null
            if ((pad2 || pad3) && i + 4 < clean.length) return null

            val triple = (c0 shl 18) or (c1 shl 12) or (c2 shl 6) or c3
            out[outIndex++] = ((triple shr 16) and 0xFF).toByte()
            if (!pad2) out[outIndex++] = ((triple shr 8) and 0xFF).toByte()
            if (!pad3) out[outIndex++] = (triple and 0xFF).toByte()
            i += 4
        }
        return out.copyOf(outIndex)
    }

    private fun base64CharValue(c: Char): Int = when (c) {
        in 'A'..'Z' -> c.code - 'A'.code
        in 'a'..'z' -> c.code - 'a'.code + 26
        in '0'..'9' -> c.code - '0'.code + 52
        '+' -> 62
        '/' -> 63
        else -> -1
    }

    /**
     * Computes a device-bound HMAC-SHA256 seal using an AndroidKeyStore key so local
     * edits to SharedPreferences booleans cannot forge a verified server access snapshot.
     * Returns empty string if hardware KeyStore is unavailable (never crashes).
     */
    fun computeLocalAccessSeal(payload: String): String {
        if (payload.isEmpty()) return ""
        return try {
            val secretKey = getOrCreateLocalSealKey() ?: return ""
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(secretKey)
            mac.doFinal(payload.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        } catch (_: Throwable) {
            ""
        }
    }

    fun verifyLocalAccessSeal(payload: String, storedSealHex: String): Boolean {
        val cleanSeal = storedSealHex.trim().lowercase()
        if (payload.isEmpty() || cleanSeal.length != 64) return false
        val expected = computeLocalAccessSeal(payload)
        if (expected.length != 64) return false
        return constantTimeEquals(expected, cleanSeal)
    }

    fun isWithinOfflineGracePeriod(
        lastServerVerifiedAtMillis: Long,
        nowMillis: Long = System.currentTimeMillis(),
        gracePeriodMillis: Long = OFFLINE_GRACE_PERIOD_MS
    ): Boolean {
        if (lastServerVerifiedAtMillis <= 0L) return false
        if (nowMillis < lastServerVerifiedAtMillis - 300_000L) {
            // Clock rolled backward significantly — treat as expired to prevent clock-rollback bypass
            return false
        }
        return (nowMillis - lastServerVerifiedAtMillis) <= gracePeriodMillis
    }

    private fun getOrCreateLocalSealKey(): SecretKey? {
        return try {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER)
            ks.load(null)
            (ks.getKey(LOCAL_SEAL_KEY_ALIAS, null) as? SecretKey) ?: run {
                val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, KEYSTORE_PROVIDER)
                val spec = KeyGenParameterSpec.Builder(
                    LOCAL_SEAL_KEY_ALIAS,
                    KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
                ).build()
                keyGen.init(spec)
                keyGen.generateKey()
            }
        } catch (_: Throwable) {
            null
        }
    }

    internal fun isBlockedInternalHost(host: String): Boolean {
        val h = host.lowercase().trim().removePrefix("[").removeSuffix("]")
        if (h.isBlank()) return true
        if (
            h == "localhost" ||
            h.endsWith(".localhost") ||
            h == "0.0.0.0" ||
            h == "::" ||
            h == "::1" ||
            h.endsWith(".local") ||
            h.endsWith(".internal")
        ) {
            return true
        }
        // Block IPv6 link-local (fe80::/10), unique-local (fc00::/7), loopback, and IPv4-mapped addresses
        if (h.contains(':')) {
            val mappedV4 = h.substringAfter("::ffff:", "")
            if (mappedV4.isNotEmpty()) {
                return isBlockedInternalHost(mappedV4)
            }
            if (
                h.startsWith("fe8") || h.startsWith("fe9") || h.startsWith("fea") || h.startsWith("feb") ||
                h.startsWith("fc") || h.startsWith("fd") ||
                h.startsWith("0:0:0:0:0:0:0:1") || h.startsWith("0:0:0:0:0:0:0:0")
            ) {
                return true
            }
            // Reject raw IPv6 literals for untrusted remote image/update hosts
            return true
        }
        // Block integer/hex/octal obfuscated IPv4 host tricks (e.g., 2130706433, 0x7f000001, 0177.0.0.1)
        if (h.all { it.isDigit() } || h.startsWith("0x")) return true
        val dotParts = h.split('.')
        if (dotParts.size == 4 && dotParts.all { it.isNotEmpty() && it.all { ch -> ch.isDigit() || ch == 'x' || ch in 'a'..'f' } }) {
            // Any leading-zero octal or hex octet in a dotted IP is treated as suspicious/blocked
            if (dotParts.any { (it.length > 1 && it.startsWith("0")) || it.startsWith("0x") }) {
                return true
            }
            val o1 = dotParts[0].toIntOrNull() ?: return true
            val o2 = dotParts[1].toIntOrNull() ?: return true
            val o3 = dotParts[2].toIntOrNull() ?: return true
            val o4 = dotParts[3].toIntOrNull() ?: return true
            if (o1 !in 0..255 || o2 !in 0..255 || o3 !in 0..255 || o4 !in 0..255) return true
            if (o1 == 127 || o1 == 10 || o1 == 0) return true
            if (o1 == 100 && o2 in 64..127) return true // CGNAT shared address space
            if (o1 == 169 && o2 == 254) return true // Cloud metadata / link-local
            if (o1 == 192 && o2 == 168) return true
            if (o1 == 172 && o2 in 16..31) return true
            if (o1 >= 224) return true // Multicast & reserved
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
