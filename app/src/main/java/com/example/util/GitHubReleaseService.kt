package com.example.util

import android.util.Log
import com.example.BuildConfig
import com.example.model.AppConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

data class GitHubReleaseInfo(
    val tagName: String,
    val versionName: String,
    val versionCode: Int,
    val releaseName: String,
    val releaseNotes: String,
    val apkDownloadUrl: String,
    val apkFileName: String,
    val apkSizeBytes: Long,
    val apkSha256: String,
    val htmlUrl: String,
    val publishedAt: String,
    val isPrerelease: Boolean,
    val repoOwner: String,
    val repoName: String,
    val minVersionCode: Int = 0,
    val stableApkDownloadUrl: String = "",
    val manifestAssetUrl: String = "",
    val isManifestVerified: Boolean = false,
    val isMandatoryFromManifest: Boolean = false,
    val audienceChannel: String = GitHubReleaseService.CHANNEL_ALL
) {
    val identityKey: String
        get() = "gh_${repoOwner.lowercase()}_${repoName.lowercase()}_${tagName}_b${versionCode}"
}

/**
 * Fetches and validates latest Android APK releases directly from GitHub Releases API
 * (`https://api.github.com/repos/{owner}/{repo}/releases/latest`).
 *
 * Security protections:
 * - Strict HTTPS enforcement & trusted GitHub host allowlist on API, APK, and manifest URLs
 * - SHA-256 digest extraction (GitHub asset digest + release-notes fallback)
 * - Optional ECDSA P-256 (`SHA256withECDSA`) signed `update-manifest.json` verification
 *   using `BuildConfig.UPDATE_MANIFEST_PUBLIC_KEY_BASE64` when configured
 * - Downgrade prevention via monotonic versionCode/versionName comparison
 */
object GitHubReleaseService {

    private const val TAG = "GitHubReleaseService"
    const val DEFAULT_API_BASE_URL = "https://api.github.com"
    const val SIGNED_MANIFEST_ASSET_NAME = "update-manifest.json"
    const val CHANNEL_ALL = "ALL"
    const val CHANNEL_REPORTERS = "REPORTERS"
    const val CHANNEL_SUPER_ADMIN = "SUPER_ADMIN"
    const val ROLE_KEY_SUPER_ADMIN = "SUPER_ADMIN"
    const val ROLE_KEY_REPORTER = "REPORTER"
    const val ROLE_KEY_READER = "READER"
    private const val MAX_MANIFEST_BYTES = 128 * 1024

    // In-memory ETag cache (endpoint + role + pubKeyHash -> Pair<ETag, GitHubReleaseInfo>)
    // GitHub returns HTTP 304 Not Modified for unchanged releases without counting against rate limits.
    private val etagCache = java.util.concurrent.ConcurrentHashMap<String, Pair<String, GitHubReleaseInfo>>()

    private val IDENTIFIER_REGEX = Regex("^[a-zA-Z0-9._-]{1,100}$")
    private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")
    private val SHA256_BODY_PATTERNS = listOf(
        Regex("""SHA-?256[:\s`*]*([0-9a-fA-F]{64})""", RegexOption.IGNORE_CASE)
    )
    private val BUILD_CODE_PATTERNS = listOf(
        Regex("""\[build[:\s#=-]*(\d{1,9})\]""", RegexOption.IGNORE_CASE),
        Regex("""versionCode[:\s=]+(\d{1,9})""", RegexOption.IGNORE_CASE),
        Regex("""(?:^|[\s_\-\(])(?:build|b)[\s._#-]*(\d{1,9})(?:$|[\s_\-\)\.])""", RegexOption.IGNORE_CASE)
    )
    private val MIN_BUILD_PATTERNS = listOf(
        Regex("""\[min_build[:\s#=-]*(\d{1,9})\]""", RegexOption.IGNORE_CASE),
        Regex("""minimum_version_code[:\s=]+(\d{1,9})""", RegexOption.IGNORE_CASE)
    )
    private val CHANNEL_MARKER_REGEX = Regex("""\[channel[:\s=]+(super_admin|admin|reporters?|all|production)\]""", RegexOption.IGNORE_CASE)

    private val TRUSTED_GITHUB_DOWNLOAD_HOSTS = setOf(
        "github.com",
        "www.github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "github-releases.githubusercontent.com",
        "api.github.com"
    )

    private val defaultHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addNetworkInterceptor { chain ->
                val url = chain.request().url.toString()
                if (!isTrustedGitHubDownloadUrl(url)) {
                    throw IOException("Blocked redirect to untrusted update host.")
                }
                chain.proceed(chain.request())
            }
            .build()
    }

    fun isValidGitHubIdentifier(value: String): Boolean {
        val clean = value.trim()
        if (clean.isEmpty() || clean == "." || clean == ".." || clean.contains("..")) return false
        return IDENTIFIER_REGEX.matches(clean)
    }

    /**
     * Parses either `"owner/repo"` or a full GitHub URL such as
     * `"https://github.com/owner/repo"`, `"https://github.com/owner/repo.git"`,
     * or `"https://github.com/owner/repo/releases"`.
     */
    fun parseOwnerAndRepo(rawInput: String): Pair<String, String>? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null

        val cleaned = trimmed
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("www.")
            .removePrefix("github.com/")
            .trim('/')

        val segments = cleaned.split("/").filter { it.isNotBlank() }
        if (segments.size < 2) return null

        val owner = segments[0].trim()
        val repo = segments[1].trim().removeSuffix(".git")

        if (!isValidGitHubIdentifier(owner) || !isValidGitHubIdentifier(repo)) return null
        return owner to repo
    }

    fun isTrustedGitHubDownloadUrl(rawUrl: String): Boolean {
        if (!SecurityHelper.isSafeRemoteHttpsUrl(rawUrl)) return false
        return try {
            val host = URI(rawUrl.trim()).host?.lowercase() ?: return false
            host in TRUSTED_GITHUB_DOWNLOAD_HOSTS ||
                host.endsWith(".githubusercontent.com")
        } catch (_: Exception) {
            false
        }
    }

    fun normalizeVersionName(tagName: String): String {
        val cleaned = tagName.trim()
            .removePrefix("v")
            .removePrefix("V")
            .removePrefix("release-")
            .removePrefix("release_")
            .trim()
        val base = cleaned.substringBefore("+").let { s ->
            s.replace(Regex("""[-_](?:admin|super[-_]?admin|reporter|reporters|beta|test|rc\d*)[-_](?:b|build)\d+$""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""[-_](?:b|build)\d+$""", RegexOption.IGNORE_CASE), "")
        }.trim()
        return base.ifBlank { cleaned }
    }

    fun extractAudienceChannel(releaseNotes: String, isPrerelease: Boolean): String {
        val match = CHANNEL_MARKER_REGEX.find(releaseNotes)?.groupValues?.getOrNull(1)?.lowercase()
        return when (match) {
            "super_admin", "admin" -> CHANNEL_SUPER_ADMIN
            "reporter", "reporters" -> CHANNEL_REPORTERS
            "all", "production" -> CHANNEL_ALL
            else -> if (isPrerelease) CHANNEL_REPORTERS else CHANNEL_ALL
        }
    }

    fun isReleaseVisibleToRole(audienceChannel: String, isPrerelease: Boolean, roleKey: String): Boolean {
        return when (roleKey.trim().uppercase()) {
            ROLE_KEY_SUPER_ADMIN -> true
            ROLE_KEY_REPORTER -> audienceChannel != CHANNEL_SUPER_ADMIN
            else -> audienceChannel == CHANNEL_ALL && !isPrerelease
        }
    }

    fun extractVersionCode(tagName: String, assetFileName: String, releaseNotes: String): Int {
        val plusMeta = tagName.substringAfter("+", "")
        if (plusMeta.isNotBlank()) {
            val digits = plusMeta.takeWhile { it.isDigit() }.toIntOrNull()
            if (digits != null && digits > 0) return digits
        }
        // Prefer explicit build markers in release notes / tag / asset name first
        val explicitBuildMarker = BUILD_CODE_PATTERNS[0] // [build:N]
        val explicitVersionCode = BUILD_CODE_PATTERNS[1] // versionCode:N
        for (source in listOf(releaseNotes, tagName, assetFileName)) {
            if (source.isBlank()) continue
            for (pattern in listOf(explicitBuildMarker, explicitVersionCode)) {
                val parsed = pattern.find(source)?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (parsed != null && parsed > 0) return parsed
            }
        }
        for (source in listOf(assetFileName, tagName, releaseNotes)) {
            if (source.isBlank()) continue
            for (pattern in BUILD_CODE_PATTERNS) {
                val match = pattern.find(source)
                val parsed = match?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (parsed != null && parsed > 0) return parsed
            }
        }
        return 0
    }

    fun extractMinVersionCode(releaseNotes: String): Int {
        if (releaseNotes.isBlank()) return 0
        for (pattern in MIN_BUILD_PATTERNS) {
            val match = pattern.find(releaseNotes)
            val parsed = match?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (parsed != null && parsed > 0) return parsed
        }
        return 0
    }

    /**
     * Extracts a 64-hex SHA-256 digest from GitHub release notes as a fallback when
     * the GitHub API asset object does not populate the `digest` field.
     */
    fun extractSha256FromReleaseNotes(releaseNotes: String): String {
        if (releaseNotes.isBlank()) return ""
        for (pattern in SHA256_BODY_PATTERNS) {
            val match = pattern.find(releaseNotes)
            val candidate = match?.groupValues?.getOrNull(1)?.trim().orEmpty()
            if (SHA256_REGEX.matches(candidate)) {
                return candidate.lowercase()
            }
        }
        return ""
    }

    /**
     * Parses and cryptographically verifies a digitally signed `update-manifest.json`
     * using ECDSA P-256 (`SHA256withECDSA`) with [publicKeyBase64].
     * Returns null if the JSON is malformed, required fields are invalid, the download URL
     * is untrusted, or the cryptographic signature does not match.
     */
    fun parseAndVerifySignedManifest(
        manifestJson: String,
        publicKeyBase64: String,
        requireTrustedHost: Boolean = true
    ): SignedUpdateManifest? {
        val trimmed = manifestJson.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_MANIFEST_BYTES) return null
        if (publicKeyBase64.isBlank()) return null

        return try {
            val obj = JSONObject(trimmed)
            val versionCode = obj.optInt("versionCode", 0)
            val versionName = obj.optString("versionName", "").trim()
            val apkDownloadUrl = obj.optString("apkDownloadUrl", "").trim()
            val sha256 = obj.optString("sha256", "").trim().lowercase()
            val mandatory = obj.optBoolean("mandatory", false)
            val minVersionCode = obj.optInt("minVersionCode", 0).coerceAtLeast(0)
            val apkFileName = obj.optString("apkFileName", "").trim()
            val apkSizeBytes = obj.optLong("apkSizeBytes", 0L).coerceAtLeast(0L)
            val signature = obj.optString("signature", "").trim()

            if (versionCode <= 0 || versionName.isBlank()) return null
            if (!SHA256_REGEX.matches(sha256)) return null
            if (apkDownloadUrl.isBlank()) return null
            if (requireTrustedHost && !isTrustedGitHubDownloadUrl(apkDownloadUrl)) return null
            if (!requireTrustedHost && !apkDownloadUrl.startsWith("https://", ignoreCase = true)) return null
            if (signature.isBlank()) return null

            val canonicalPayload = SecurityHelper.canonicalManifestSigningPayload(
                versionCode = versionCode,
                versionName = versionName,
                apkDownloadUrl = apkDownloadUrl,
                sha256 = sha256,
                mandatory = mandatory,
                minVersionCode = minVersionCode
            )
            val verified = SecurityHelper.verifyEcdsaSha256Signature(
                payloadBytes = canonicalPayload.toByteArray(Charsets.UTF_8),
                signatureBase64 = signature,
                publicKeyBase64 = publicKeyBase64
            )
            if (!verified) return null

            SignedUpdateManifest(
                versionCode = versionCode,
                versionName = versionName,
                apkDownloadUrl = apkDownloadUrl,
                sha256 = sha256,
                mandatory = mandatory,
                minVersionCode = minVersionCode,
                apkFileName = apkFileName,
                apkSizeBytes = apkSizeBytes,
                signatureBase64 = signature
            )
        } catch (_: Exception) {
            null
        }
    }

    fun parseReleaseJson(
        jsonBody: String,
        repoOwner: String,
        repoName: String,
        includePrereleases: Boolean = false,
        requireTrustedHost: Boolean = true,
        targetRoleKey: String? = null
    ): GitHubReleaseInfo? {
        val trimmed = jsonBody.trim()
        if (trimmed.isEmpty()) return null

        val effectiveIncludePre = includePrereleases ||
            targetRoleKey.equals(ROLE_KEY_SUPER_ADMIN, ignoreCase = true) ||
            targetRoleKey.equals(ROLE_KEY_REPORTER, ignoreCase = true)

        if (trimmed.startsWith("[")) {
            val array = JSONArray(trimmed)
            var bestRelease: GitHubReleaseInfo? = null
            for (i in 0 until array.length()) {
                val candidate = array.optJSONObject(i) ?: continue
                if (candidate.optBoolean("draft", false)) continue
                val isPre = candidate.optBoolean("prerelease", false)
                if (!effectiveIncludePre && isPre) continue
                val body = candidate.optString("body", "").trim()
                val channel = extractAudienceChannel(body, isPre)
                if (targetRoleKey != null && !isReleaseVisibleToRole(channel, isPre, targetRoleKey)) {
                    continue
                }
                val parsed = parseSingleReleaseObject(candidate, repoOwner, repoName, requireTrustedHost, channel)
                    ?: continue
                // GitHub's /releases list is ordered by tag/created date, NOT build code or publish time.
                // Always pick the highest build code / newest eligible release for the user's role.
                if (bestRelease == null || compareReleasePriority(parsed, bestRelease) > 0) {
                    bestRelease = parsed
                }
            }
            return bestRelease
        }

        val single = JSONObject(trimmed)
        if (single.optBoolean("draft", false)) return null
        val isPre = single.optBoolean("prerelease", false)
        if (!effectiveIncludePre && isPre) return null
        val body = single.optString("body", "").trim()
        val channel = extractAudienceChannel(body, isPre)
        if (targetRoleKey != null && !isReleaseVisibleToRole(channel, isPre, targetRoleKey)) {
            return null
        }
        return parseSingleReleaseObject(single, repoOwner, repoName, requireTrustedHost, channel)
    }

    private fun parseSingleReleaseObject(
        releaseObj: JSONObject,
        repoOwner: String,
        repoName: String,
        requireTrustedHost: Boolean,
        audienceChannel: String
    ): GitHubReleaseInfo? {
        val tagName = releaseObj.optString("tag_name", "").trim()
        if (tagName.isBlank()) return null

        val releaseName = releaseObj.optString("name", "").trim()
        val body = releaseObj.optString("body", "").trim()
        val rawHtmlUrl = releaseObj.optString("html_url", "").trim()
        val htmlUrl = if (rawHtmlUrl.isNotBlank() && isTrustedGitHubDownloadUrl(rawHtmlUrl)) rawHtmlUrl else ""
        val publishedAt = releaseObj.optString("published_at", "").trim()
        val isPrerelease = releaseObj.optBoolean("prerelease", false)

        val assets = releaseObj.optJSONArray("assets") ?: JSONArray()
        var bestApk: JSONObject? = null
        var hasStableCityVoiceApk = false
        var manifestAssetUrl = ""
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name", "").trim()
            val contentType = asset.optString("content_type", "").trim()
            val downloadUrl = asset.optString("browser_download_url", "").trim()
            if (downloadUrl.isBlank()) continue
            if (requireTrustedHost && !isTrustedGitHubDownloadUrl(downloadUrl)) continue

            if (name.equals(SIGNED_MANIFEST_ASSET_NAME, ignoreCase = true)) {
                manifestAssetUrl = downloadUrl
                continue
            }

            val isApk = name.endsWith(".apk", ignoreCase = true) ||
                contentType.equals("application/vnd.android.package-archive", ignoreCase = true)
            if (!isApk) continue

            if (name.equals("CityVoice.apk", ignoreCase = true)) {
                hasStableCityVoiceApk = true
            }

            // Prefer versioned/release APK over generic or debug APK when multiple .apk assets exist
            if (bestApk == null) {
                bestApk = asset
            } else {
                val currentBestName = bestApk.optString("name", "").lowercase()
                val candidateName = name.lowercase()
                val currentIsDebug = currentBestName.contains("debug")
                val candidateIsDebug = candidateName.contains("debug")
                val currentIsGeneric = currentBestName == "cityvoice.apk"
                val candidateIsGeneric = candidateName == "cityvoice.apk"
                if ((currentIsDebug && !candidateIsDebug) || (currentIsGeneric && !candidateIsGeneric && !candidateIsDebug)) {
                    bestApk = asset
                }
            }
        }

        val apkAsset = bestApk ?: return null
        val apkName = apkAsset.optString("name", "CityVoice_$tagName.apk").trim()
        val apkUrl = apkAsset.optString("browser_download_url", "").trim()
        val apkSize = apkAsset.optLong("size", 0L).coerceAtLeast(0L)
        val rawDigest = apkAsset.optString("digest", "").trim()
        val assetSha256 = if (rawDigest.startsWith("sha256:", ignoreCase = true)) {
            rawDigest.substringAfter(":").trim().lowercase().takeIf { SHA256_REGEX.matches(it) }.orEmpty()
        } else {
            ""
        }
        val sha256 = assetSha256.ifBlank { extractSha256FromReleaseNotes(body) }

        val versionName = normalizeVersionName(tagName)
        val versionCode = extractVersionCode(tagName, apkName, body)
        val minVersionCode = extractMinVersionCode(body)
        val cleanOwner = repoOwner.trim()
        val cleanRepo = repoName.trim()
        val stableUrl = if (hasStableCityVoiceApk && cleanOwner.isNotBlank() && cleanRepo.isNotBlank()) {
            "https://github.com/$cleanOwner/$cleanRepo/releases/latest/download/CityVoice.apk"
        } else {
            ""
        }

        return GitHubReleaseInfo(
            tagName = tagName,
            versionName = versionName,
            versionCode = versionCode,
            releaseName = releaseName.ifBlank { "CityVoice v$versionName" },
            releaseNotes = body.ifBlank { "• Updated to $tagName via GitHub Releases\n• Tap Install to update seamlessly" },
            apkDownloadUrl = apkUrl,
            apkFileName = apkName,
            apkSizeBytes = apkSize,
            apkSha256 = sha256,
            htmlUrl = htmlUrl,
            publishedAt = publishedAt,
            isPrerelease = isPrerelease,
            repoOwner = cleanOwner,
            repoName = cleanRepo,
            minVersionCode = minVersionCode,
            stableApkDownloadUrl = stableUrl,
            manifestAssetUrl = manifestAssetUrl,
            audienceChannel = audienceChannel
        )
    }

    suspend fun fetchLatestRelease(
        owner: String,
        repo: String,
        includePrereleases: Boolean = false,
        apiBaseUrl: String = DEFAULT_API_BASE_URL,
        client: OkHttpClient = defaultHttpClient,
        requireTrustedDownloadHost: Boolean = true,
        manifestPublicKeyBase64: String = BuildConfig.UPDATE_MANIFEST_PUBLIC_KEY_BASE64,
        allowInsecureBaseUrlForTest: Boolean = false,
        targetRoleKey: String? = null
    ): Result<GitHubReleaseInfo> = withContext(Dispatchers.IO) {
        val cleanOwner = owner.trim()
        val cleanRepo = repo.trim().removeSuffix(".git")
        if (!isValidGitHubIdentifier(cleanOwner) || !isValidGitHubIdentifier(cleanRepo)) {
            return@withContext Result.failure(
                IllegalArgumentException("Invalid GitHub repository owner/name. Use format 'owner/repo'.")
            )
        }

        val base = apiBaseUrl.trimEnd('/')
        if (!allowInsecureBaseUrlForTest && !SecurityHelper.isSafeRemoteHttpsUrl(base)) {
            return@withContext Result.failure(
                IllegalArgumentException("Update API endpoint must use HTTPS on a trusted public host.")
            )
        }

        val shouldQueryList = includePrereleases ||
            targetRoleKey.equals(ROLE_KEY_SUPER_ADMIN, ignoreCase = true) ||
            targetRoleKey.equals(ROLE_KEY_REPORTER, ignoreCase = true)
        val endpoint = if (shouldQueryList) {
            "$base/repos/$cleanOwner/$cleanRepo/releases?per_page=30"
        } else {
            "$base/repos/$cleanOwner/$cleanRepo/releases/latest"
        }

        val cleanPubKey = manifestPublicKeyBase64.trim()
        val cacheKey = "$endpoint|role=${targetRoleKey.orEmpty().uppercase()}|pk=${cleanPubKey.hashCode()}"
        val cachedEntry = etagCache[cacheKey]

        try {
            val requestBuilder = Request.Builder()
                .url(endpoint)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "CityVoice-Android-Updater/1.0")
                .get()
            if (cachedEntry != null && cachedEntry.first.isNotBlank()) {
                requestBuilder.header("If-None-Match", cachedEntry.first)
            }
            val request = requestBuilder.build()

            client.newCall(request).execute().use { response ->
                if (response.code == 304 && cachedEntry != null) {
                    return@withContext Result.success(cachedEntry.second)
                }
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val reason = when (response.code) {
                        404 -> "No published GitHub Release found for $cleanOwner/$cleanRepo (or repository is private)."
                        403 -> "GitHub API rate limit reached. Please try again in a few minutes."
                        else -> "GitHub Releases returned HTTP ${response.code}."
                    }
                    return@withContext Result.failure(IllegalStateException(reason))
                }

                val parsed = parseReleaseJson(
                    jsonBody = bodyStr,
                    repoOwner = cleanOwner,
                    repoName = cleanRepo,
                    includePrereleases = shouldQueryList,
                    requireTrustedHost = requireTrustedDownloadHost,
                    targetRoleKey = targetRoleKey
                ) ?: return@withContext Result.failure(
                    IllegalStateException("Latest GitHub Release on $cleanOwner/$cleanRepo does not have an attached .apk file.")
                )

                val responseEtag = response.header("ETag").orEmpty().trim()
                if (cleanPubKey.isNotEmpty()) {
                    if (parsed.manifestAssetUrl.isBlank()) {
                        return@withContext Result.failure(
                            SecurityException("Release rejected: signed update-manifest.json is required but missing.")
                        )
                    }
                    val manifestReq = Request.Builder()
                        .url(parsed.manifestAssetUrl)
                        .header("Accept", "application/json")
                        .header("User-Agent", "CityVoice-Android-Updater/1.0")
                        .get()
                        .build()
                    val manifestJson = client.newCall(manifestReq).execute().use { mResp ->
                        if (!mResp.isSuccessful) {
                            return@withContext Result.failure(
                                SecurityException("Failed to fetch signed update manifest (HTTP ${mResp.code}).")
                            )
                        }
                        mResp.body?.string().orEmpty()
                    }
                    val verifiedManifest = parseAndVerifySignedManifest(
                        manifestJson = manifestJson,
                        publicKeyBase64 = cleanPubKey,
                        requireTrustedHost = requireTrustedDownloadHost
                    ) ?: return@withContext Result.failure(
                        SecurityException("Release rejected: update-manifest.json cryptographic signature is invalid.")
                    )

                    val verifiedRelease = parsed.copy(
                        versionCode = verifiedManifest.versionCode,
                        versionName = verifiedManifest.versionName,
                        apkDownloadUrl = verifiedManifest.apkDownloadUrl,
                        apkSha256 = verifiedManifest.sha256,
                        apkFileName = verifiedManifest.apkFileName.ifBlank { parsed.apkFileName },
                        apkSizeBytes = if (verifiedManifest.apkSizeBytes > 0L) verifiedManifest.apkSizeBytes else parsed.apkSizeBytes,
                        minVersionCode = maxOf(parsed.minVersionCode, verifiedManifest.minVersionCode),
                        isManifestVerified = true,
                        isMandatoryFromManifest = verifiedManifest.mandatory
                    )
                    if (responseEtag.isNotBlank()) {
                        etagCache[cacheKey] = responseEtag to verifiedRelease
                    }
                    return@withContext Result.success(verifiedRelease)
                }

                if (responseEtag.isNotBlank()) {
                    etagCache[cacheKey] = responseEtag to parsed
                }
                Result.success(parsed)
            }
        } catch (e: Exception) {
            if (BuildConfig.DEBUG) {
                Log.w(TAG, "GitHub release check failed: ${e.message}")
            }
            Result.failure(e)
        }
    }

    /**
     * Merges a live GitHub Release with Firestore [AppConfig] so the app always surfaces
     * whichever valid update (GitHub Releases or Admin Drive Rollout) is newer than the installed APK.
     */
    fun mergeWithAppConfig(
        baseConfig: AppConfig,
        githubRelease: GitHubReleaseInfo?,
        currentVersionName: String,
        currentVersionCode: Int
    ): AppConfig {
        if (baseConfig.isAppSuspended || githubRelease == null || !baseConfig.githubReleasesEnabled) {
            return baseConfig
        }

        val ghIsNewerThanInstalled = isReleaseNewerThan(
            candidateVersionName = githubRelease.versionName,
            candidateVersionCode = githubRelease.versionCode,
            installedVersionName = currentVersionName,
            installedVersionCode = currentVersionCode
        )
        if (!ghIsNewerThanInstalled) {
            return baseConfig
        }

        val cloudReady = baseConfig.isUpdateReadyForUser(currentVersionName, currentVersionCode)
        val shouldPreferGitHub = if (!cloudReady) {
            true
        } else if (baseConfig.updateSource.equals("GITHUB", ignoreCase = true)) {
            true
        } else {
            isReleaseNewerThan(
                candidateVersionName = githubRelease.versionName,
                candidateVersionCode = githubRelease.versionCode,
                installedVersionName = baseConfig.latestVersion,
                installedVersionCode = baseConfig.latestVersionCode
            )
        }

        if (!shouldPreferGitHub) return baseConfig

        val forceFromMinCode = githubRelease.minVersionCode > 0 &&
            currentVersionCode > 0 &&
            currentVersionCode < githubRelease.minVersionCode

        return baseConfig.copy(
            latestVersion = githubRelease.versionName,
            latestVersionCode = githubRelease.versionCode,
            updateTitle = githubRelease.releaseName.ifBlank {
                "🚀 ${baseConfig.appName.ifBlank { "CityVoice" }} v${githubRelease.versionName} Update"
            },
            updateNotes = githubRelease.releaseNotes,
            updateApkUrl = githubRelease.apkDownloadUrl,
            activeReleaseId = githubRelease.identityKey,
            activeDriveFileId = "",
            activeApkFileName = githubRelease.apkFileName,
            activeApkSizeBytes = githubRelease.apkSizeBytes,
            activeApkSha256 = githubRelease.apkSha256,
            isUpdateForce = baseConfig.isUpdateForce || forceFromMinCode || githubRelease.isMandatoryFromManifest,
            updateBroadcastActive = true,
            updateSource = "GITHUB"
        )
    }

    /**
     * Returns positive if [candidate] should take priority over [existing].
     * Prioritizes highest versionCode first (monotonic build counter), then newest ISO-8601
     * publishedAt timestamp, then highest semantic versionName.
     */
    fun compareReleasePriority(candidate: GitHubReleaseInfo, existing: GitHubReleaseInfo): Int {
        if (candidate.versionCode > 0 && existing.versionCode > 0) {
            if (candidate.versionCode != existing.versionCode) {
                return candidate.versionCode.compareTo(existing.versionCode)
            }
        } else if (candidate.versionCode != existing.versionCode) {
            // If one has a valid build code and the other doesn't, compare publish date first so
            // a newer timestamped release still wins, otherwise prefer the one with a build code.
            val cTime = candidate.publishedAt.trim()
            val eTime = existing.publishedAt.trim()
            if (cTime.isNotEmpty() && eTime.isNotEmpty() && cTime != eTime) {
                return cTime.compareTo(eTime)
            }
            return candidate.versionCode.compareTo(existing.versionCode)
        }

        val cTime = candidate.publishedAt.trim()
        val eTime = existing.publishedAt.trim()
        if (cTime.isNotEmpty() && eTime.isNotEmpty() && cTime != eTime) {
            return cTime.compareTo(eTime)
        }

        return when {
            AppConfig.isVersionNewer(candidate.versionName, existing.versionName) -> 1
            AppConfig.isVersionNewer(existing.versionName, candidate.versionName) -> -1
            else -> 0
        }
    }

    fun isReleaseNewerThan(
        candidateVersionName: String,
        candidateVersionCode: Int,
        installedVersionName: String,
        installedVersionCode: Int
    ): Boolean {
        if (candidateVersionCode > 0 && installedVersionCode > 0) {
            if (candidateVersionCode > installedVersionCode) return true
            if (candidateVersionCode < installedVersionCode) return false
        }
        return AppConfig.isVersionNewer(candidateVersionName, installedVersionName)
    }

    /**
     * Builds the canonical HTTPS GitHub Pages download webpage URL
     * (`https://{owner-lowercase}.github.io/{repo}/`) where visitors can tap Download to get the APK.
     */
    fun buildGitHubPagesUrl(repoTarget: Pair<String, String>?): String {
        val (rawOwner, rawRepo) = repoTarget ?: return ""
        val owner = rawOwner.trim()
        val repo = rawRepo.trim().removeSuffix(".git")
        if (!isValidGitHubIdentifier(owner) || !isValidGitHubIdentifier(repo)) return ""
        val url = "https://${owner.lowercase()}.github.io/$repo/"
        return if (SecurityHelper.isSafeRemoteHttpsUrl(url)) url else ""
    }

    /**
     * Resolves the best direct 1-tap APK download link for inviting new users.
     * Prefers the evergreen `/releases/latest/download/CityVoice.apk` asset when present,
     * falls back to the latest release's verified direct `.apk` download URL, then configured
     * update APK URL, then the repository's stable latest download URL.
     */
    fun buildDirectInviteApkUrl(
        latestRelease: GitHubReleaseInfo?,
        effectiveConfig: AppConfig,
        repoTarget: Pair<String, String>?
    ): String {
        if (latestRelease != null) {
            if (latestRelease.stableApkDownloadUrl.isNotBlank() &&
                isTrustedGitHubDownloadUrl(latestRelease.stableApkDownloadUrl)
            ) {
                return latestRelease.stableApkDownloadUrl
            }
            if (isTrustedGitHubDownloadUrl(latestRelease.apkDownloadUrl)) {
                return latestRelease.apkDownloadUrl
            }
        }
        if (effectiveConfig.hasUploadedApkUrl) {
            return effectiveConfig.resolvedUpdateApkUrl()
        }
        if (repoTarget != null) {
            val (owner, repo) = repoTarget
            if (isValidGitHubIdentifier(owner) && isValidGitHubIdentifier(repo)) {
                return "https://github.com/$owner/$repo/releases/latest/download/CityVoice.apk"
            }
        }
        return ""
    }
}
