package com.example.util

import android.util.Log
import com.example.model.AppConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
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
    val stableApkDownloadUrl: String = ""
) {
    val identityKey: String
        get() = "gh_${repoOwner.lowercase()}_${repoName.lowercase()}_${tagName}_b${versionCode}"
}

/**
 * Fetches and validates latest Android APK releases directly from GitHub Releases API
 * (`https://api.github.com/repos/{owner}/{repo}/releases/latest`).
 */
object GitHubReleaseService {

    private const val TAG = "GitHubReleaseService"
    const val DEFAULT_API_BASE_URL = "https://api.github.com"

    private val IDENTIFIER_REGEX = Regex("^[a-zA-Z0-9._-]{1,100}$")
    private val BUILD_CODE_PATTERNS = listOf(
        Regex("""\[build[:\s#=-]*(\d{1,9})\]""", RegexOption.IGNORE_CASE),
        Regex("""versionCode[:\s=]+(\d{1,9})""", RegexOption.IGNORE_CASE),
        Regex("""(?:^|[\s_\-\(])(?:build|b)[\s._#-]*(\d{1,9})(?:$|[\s_\-\)\.])""", RegexOption.IGNORE_CASE)
    )
    private val MIN_BUILD_PATTERNS = listOf(
        Regex("""\[min_build[:\s#=-]*(\d{1,9})\]""", RegexOption.IGNORE_CASE),
        Regex("""minimum_version_code[:\s=]+(\d{1,9})""", RegexOption.IGNORE_CASE)
    )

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
        // Strip trailing build suffix like "-b35" or "+35" if present for clean semver comparison
        val base = cleaned.substringBefore("+").let { s ->
            s.replace(Regex("""[-_](?:b|build)\d+$""", RegexOption.IGNORE_CASE), "")
        }.trim()
        return base.ifBlank { cleaned }
    }

    fun extractVersionCode(tagName: String, assetFileName: String, releaseNotes: String): Int {
        // 1. Explicit "+35" semver build metadata in tag
        val plusMeta = tagName.substringAfter("+", "")
        if (plusMeta.isNotBlank()) {
            val digits = plusMeta.takeWhile { it.isDigit() }.toIntOrNull()
            if (digits != null && digits > 0) return digits
        }
        // 2. Check asset file name, tag name, then release notes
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

    fun parseReleaseJson(
        jsonBody: String,
        repoOwner: String,
        repoName: String,
        includePrereleases: Boolean = false,
        requireTrustedHost: Boolean = true
    ): GitHubReleaseInfo? {
        val trimmed = jsonBody.trim()
        if (trimmed.isEmpty()) return null

        val releaseObj: JSONObject = if (trimmed.startsWith("[")) {
            val array = JSONArray(trimmed)
            var picked: JSONObject? = null
            for (i in 0 until array.length()) {
                val candidate = array.optJSONObject(i) ?: continue
                if (candidate.optBoolean("draft", false)) continue
                if (!includePrereleases && candidate.optBoolean("prerelease", false)) continue
                picked = candidate
                break
            }
            picked ?: return null
        } else {
            val single = JSONObject(trimmed)
            if (single.optBoolean("draft", false)) return null
            if (!includePrereleases && single.optBoolean("prerelease", false)) return null
            single
        }

        val tagName = releaseObj.optString("tag_name", "").trim()
        if (tagName.isBlank()) return null

        val releaseName = releaseObj.optString("name", "").trim()
        val body = releaseObj.optString("body", "").trim()
        val htmlUrl = releaseObj.optString("html_url", "").trim()
        val publishedAt = releaseObj.optString("published_at", "").trim()
        val isPrerelease = releaseObj.optBoolean("prerelease", false)

        val assets = releaseObj.optJSONArray("assets") ?: JSONArray()
        var bestApk: JSONObject? = null
        var hasStableCityVoiceApk = false
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name", "").trim()
            val contentType = asset.optString("content_type", "").trim()
            val downloadUrl = asset.optString("browser_download_url", "").trim()
            val isApk = name.endsWith(".apk", ignoreCase = true) ||
                contentType.equals("application/vnd.android.package-archive", ignoreCase = true)
            if (!isApk || downloadUrl.isBlank()) continue
            if (requireTrustedHost && !isTrustedGitHubDownloadUrl(downloadUrl)) continue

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
        val sha256 = if (rawDigest.startsWith("sha256:", ignoreCase = true)) {
            rawDigest.substringAfter(":").trim()
        } else {
            ""
        }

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
            stableApkDownloadUrl = stableUrl
        )
    }

    suspend fun fetchLatestRelease(
        owner: String,
        repo: String,
        includePrereleases: Boolean = false,
        apiBaseUrl: String = DEFAULT_API_BASE_URL,
        client: OkHttpClient = defaultHttpClient,
        requireTrustedDownloadHost: Boolean = true
    ): Result<GitHubReleaseInfo> = withContext(Dispatchers.IO) {
        val cleanOwner = owner.trim()
        val cleanRepo = repo.trim().removeSuffix(".git")
        if (!isValidGitHubIdentifier(cleanOwner) || !isValidGitHubIdentifier(cleanRepo)) {
            return@withContext Result.failure(
                IllegalArgumentException("Invalid GitHub repository owner/name. Use format 'owner/repo'.")
            )
        }

        val base = apiBaseUrl.trimEnd('/')
        val endpoint = if (includePrereleases) {
            "$base/repos/$cleanOwner/$cleanRepo/releases?per_page=10"
        } else {
            "$base/repos/$cleanOwner/$cleanRepo/releases/latest"
        }

        try {
            val request = Request.Builder()
                .url(endpoint)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "CityVoice-Android-Updater/1.0")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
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
                    includePrereleases = includePrereleases,
                    requireTrustedHost = requireTrustedDownloadHost
                ) ?: return@withContext Result.failure(
                    IllegalStateException("Latest GitHub Release on $cleanOwner/$cleanRepo does not have an attached .apk file.")
                )

                Result.success(parsed)
            }
        } catch (e: Exception) {
            Log.w(TAG, "GitHub release check failed: ${e.message}")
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
            // In HYBRID or DRIVE mode, prefer GitHub if its release is strictly newer than the Drive rollout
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
            isUpdateForce = baseConfig.isUpdateForce || forceFromMinCode,
            updateBroadcastActive = true,
            updateSource = "GITHUB"
        )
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
