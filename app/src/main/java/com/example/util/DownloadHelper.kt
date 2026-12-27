package com.example.util

import android.app.Activity
import android.app.PendingIntent
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.example.BuildConfig
import com.example.model.AppConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

sealed class UpdateDownloadState {
    object Idle : UpdateDownloadState()
    data class Downloading(
        val progress: Float,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val fileName: String
    ) : UpdateDownloadState()
    data class Verifying(val fileName: String) : UpdateDownloadState()
    data class NeedsInstallPermission(val apkFilePath: String, val fileName: String) : UpdateDownloadState()
    data class ReadyToInstall(val apkFilePath: String, val fileName: String) : UpdateDownloadState()
    data class Error(val message: String) : UpdateDownloadState()
}

object DownloadHelper {
    private const val UPDATES_SUBDIR = "updates"

    @Volatile
    private var pendingFileName: String = "CityVoice_Update.apk"

    @Volatile
    private var pendingInstallApkPath: String? = null

    private val downloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var activeDownloadJob: Job? = null

    private val _downloadState = MutableStateFlow<UpdateDownloadState>(UpdateDownloadState.Idle)
    val downloadState: StateFlow<UpdateDownloadState> = _downloadState

    private val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addNetworkInterceptor { chain ->
                val hopUrl = chain.request().url.toString()
                if (!SecurityHelper.isSafeRemoteHttpsUrl(hopUrl)) {
                    throw IOException("Blocked unsafe or non-HTTPS redirect during APK download.")
                }
                chain.proceed(chain.request())
            }
            .build()
    }

    private fun showToast(context: Context, message: String, duration: Int = Toast.LENGTH_LONG) {
        try {
            if (Looper.myLooper() != null) {
                Toast.makeText(context, message, duration).show()
            } else {
                Handler(Looper.getMainLooper()).post {
                    try {
                        Toast.makeText(context.applicationContext ?: context, message, duration).show()
                    } catch (_: Throwable) {}
                }
            }
        } catch (_: Throwable) {}
    }

    fun resetDownloadState() {
        activeDownloadJob?.cancel()
        activeDownloadJob = null
        _downloadState.value = UpdateDownloadState.Idle
    }

    fun canInstallPackages(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                context.packageManager.canRequestPackageInstalls()
            } catch (_: Throwable) {
                true
            }
        } else {
            true
        }
    }

    fun buildInstallPermissionSettingsIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    /**
     * Seamless & hardened in-app APK updater:
     * 1. Streams APK over HTTPS into app-private cache (blocking non-HTTPS/private redirects and oversized payloads).
     * 2. Verifies binary APK header, SHA-256 hash, package ID match, downgrade floor, and signing certificate match.
     * 3. Checks Android O+ unknown-source install permission and triggers the system installer via private FileProvider.
     */
    fun startSeamlessInAppUpdate(
        context: Context,
        url: String,
        fileName: String = "CityVoice_Update.apk",
        expectedSha256: String = "",
        expectedMinVersionCode: Int = 0,
        client: OkHttpClient = okHttpClient
    ): Boolean {
        val rawTrimmed = url.trim()
        if (!AppConfig.isValidUploadedApkUrl(rawTrimmed)) {
            val msg = "No valid APK update release is available yet."
            _downloadState.value = UpdateDownloadState.Error(msg)
            showToast(context, msg, Toast.LENGTH_LONG)
            return false
        }

        val appContext = context.applicationContext ?: context
        val safeFileName = ApkMetadataExtractor.sanitizeFileName(fileName.ifBlank { "CityVoice_Update.apk" })
        pendingFileName = safeFileName
        val cleanUrl = rawTrimmed

        activeDownloadJob?.cancel()
        activeDownloadJob = downloadScope.launch {
            _downloadState.value = UpdateDownloadState.Downloading(
                progress = 0f,
                downloadedBytes = 0L,
                totalBytes = -1L,
                fileName = safeFileName
            )
            try {
                val apkFile = downloadApkToPrivateCache(
                    context = appContext,
                    initialUrl = cleanUrl,
                    safeFileName = safeFileName,
                    expectedSha256 = expectedSha256.trim().lowercase(),
                    expectedMinVersionCode = expectedMinVersionCode,
                    client = client
                ) { downloaded, total ->
                    val frac = if (total > 0L) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else -1f
                    _downloadState.value = UpdateDownloadState.Downloading(
                        progress = frac,
                        downloadedBytes = downloaded,
                        totalBytes = total,
                        fileName = safeFileName
                    )
                }

                pendingInstallApkPath = apkFile.absolutePath

                withContext(Dispatchers.Main) {
                    if (!canInstallPackages(appContext)) {
                        _downloadState.value = UpdateDownloadState.NeedsInstallPermission(
                            apkFilePath = apkFile.absolutePath,
                            fileName = safeFileName
                        )
                    } else {
                        _downloadState.value = UpdateDownloadState.ReadyToInstall(
                            apkFilePath = apkFile.absolutePath,
                            fileName = safeFileName
                        )
                        launchApkInstaller(context, apkFile)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = e.localizedMessage?.takeIf { it.isNotBlank() }
                    ?: "Failed to download APK update. Please check your connection and try again."
                _downloadState.value = UpdateDownloadState.Error(msg)
            }
        }
        return true
    }

    /**
     * Called automatically on Activity resume after the user grants "Allow from this source"
     * so installation continues immediately without re-downloading the APK.
     */
    fun resumePendingInstallIfReady(context: Context): Boolean {
        val state = _downloadState.value
        val path = when (state) {
            is UpdateDownloadState.NeedsInstallPermission -> state.apkFilePath
            is UpdateDownloadState.ReadyToInstall -> state.apkFilePath
            else -> pendingInstallApkPath
        } ?: return false

        val file = File(path)
        if (!file.exists()) return false

        if (canInstallPackages(context)) {
            _downloadState.value = UpdateDownloadState.ReadyToInstall(
                apkFilePath = file.absolutePath,
                fileName = file.name
            )
            return launchApkInstaller(context, file)
        }
        return false
    }

    /**
     * Streams the APK directly via OkHttp into app-private cache and verifies:
     * - ZIP/APK binary header & max size ceiling
     * - SHA-256 checksum (constant-time)
     * - Package name match (`apk.packageName == context.packageName`)
     * - Downgrade protection (`apk.versionCode >= installedVersionCode`)
     * - Signing certificate match against the installed app & pinned official release certificate
     */
    internal suspend fun downloadApkToPrivateCache(
        context: Context,
        initialUrl: String,
        safeFileName: String,
        expectedSha256: String = "",
        expectedMinVersionCode: Int = 0,
        verifyApkPackageAndSignature: Boolean = true,
        client: OkHttpClient = okHttpClient,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): File = withContext(Dispatchers.IO) {
        // Use internal app cacheDir rather than externalCacheDir: OEM installers (MIUI/HyperOS,
        // ColorOS, OxygenOS, Vivo) frequently drop externalCacheDir reads mid-stage and close silently.
        val baseDir = context.cacheDir
        val updatesDir = File(baseDir, UPDATES_SUBDIR).apply { mkdirs() }
        val canonicalBase = updatesDir.canonicalPath
        val targetFile = File(updatesDir, safeFileName)
        require(targetFile.canonicalPath.startsWith(canonicalBase + File.separator)) {
            "Unsafe APK target path."
        }
        if (targetFile.exists()) targetFile.delete()

        val req = Request.Builder()
            .url(initialUrl)
            .header("User-Agent", "CityVoice-Android-Updater/1.0")
            .get()
            .build()

        try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException(
                        when (resp.code) {
                            403 -> "Access denied (403) while downloading the release APK."
                            404 -> "Update APK not found (404). The release may have been removed."
                            else -> "Download failed with HTTP ${resp.code}."
                        }
                    )
                }

                val contentType = resp.header("Content-Type", "").orEmpty()
                val body = resp.body ?: throw IOException("Empty response received from update server.")

                if (contentType.contains("text/html", ignoreCase = true)) {
                    throw IOException("Release server returned a web page instead of the APK binary.")
                }

                val totalBytes = body.contentLength()
                if (totalBytes > ApkMetadataExtractor.MAX_APK_SIZE_BYTES) {
                    throw IOException("Update APK exceeds the maximum allowed package size.")
                }

                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                var lastEmit = 0L

                body.byteStream().use { input ->
                    FileOutputStream(targetFile).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            downloaded += read
                            if (downloaded > ApkMetadataExtractor.MAX_APK_SIZE_BYTES) {
                                throw IOException("Update APK exceeded the maximum allowed download size.")
                            }
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 100L || (totalBytes > 0L && downloaded >= totalBytes)) {
                                lastEmit = now
                                onProgress(downloaded, totalBytes)
                            }
                        }
                        output.flush()
                        runCatching { output.fd.sync() }
                    }
                }

                _downloadState.value = UpdateDownloadState.Verifying(safeFileName)

                if (!ApkMetadataExtractor.hasZipMagicHeader(targetFile)) {
                    throw IOException("Downloaded file is not a valid Android APK package.")
                }

                val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                if (expectedSha256.isNotBlank()) {
                    if (!SecurityHelper.constantTimeEquals(actualSha.lowercase(), expectedSha256.trim().lowercase())) {
                        throw IOException("Update rejected: APK SHA-256 checksum integrity verification failed.")
                    }
                }

                if (verifyApkPackageAndSignature) {
                    verifyDownloadedApkArchive(
                        context = context,
                        apkFile = targetFile,
                        expectedMinVersionCode = expectedMinVersionCode
                    )
                }

                return@withContext targetFile
            }
        } catch (e: Exception) {
            runCatching { if (targetFile.exists()) targetFile.delete() }
            throw e
        }
    }

    /**
     * Verifies the downloaded APK's package ID, downgrade floor, and signing certificate
     * against the currently installed CityVoice build (and official pinned certificate if set).
     */
    internal fun verifyDownloadedApkArchive(
        context: Context,
        apkFile: File,
        expectedMinVersionCode: Int = 0
    ) {
        val pm = context.packageManager
        val archiveInfo = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(
                    apkFile.absolutePath,
                    PackageManager.PackageInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(apkFile.absolutePath, 0)
            }
        } catch (_: Throwable) {
            null
        } ?: throw IOException("Update rejected: could not read Android package metadata from APK.")

        val downloadedPkg = archiveInfo.packageName.orEmpty().trim()
        if (downloadedPkg != context.packageName) {
            throw IOException("Update rejected: downloaded APK package ($downloadedPkg) does not match CityVoice.")
        }

        val downloadedVersionCode = PackageInfoCompat.getLongVersionCode(archiveInfo)
        val installedVersionCode = getInstalledVersionCode(context)
        val requiredFloor = maxOf(installedVersionCode, expectedMinVersionCode.toLong())
        if (requiredFloor > 0L && downloadedVersionCode < requiredFloor) {
            throw IOException("Update rejected: downgrade to older build ($downloadedVersionCode < $requiredFloor) is blocked.")
        }

        val downloadedCert = SecurityHelper.readApkSigningCertSha256(context, apkFile)
        if (downloadedCert.isBlank()) {
            throw IOException("Update rejected: downloaded APK does not contain a valid signing certificate.")
        }

        val installedCert = SecurityHelper.readInstalledSigningCertSha256(context)
        if (installedCert.isNotBlank() && !SecurityHelper.constantTimeEquals(downloadedCert, installedCert)) {
            throw IOException("Update rejected: APK is signed with an unauthorized certificate.")
        }

        val pinnedOfficialCert = SecurityHelper.normalizeCertFingerprint(BuildConfig.OFFICIAL_SIGNING_CERT_SHA256)
        if (!BuildConfig.DEBUG && pinnedOfficialCert.isNotEmpty() &&
            !SecurityHelper.constantTimeEquals(downloadedCert, pinnedOfficialCert)
        ) {
            throw IOException("Update rejected: APK signature does not match the official release certificate.")
        }
    }

    private fun getInstalledVersionCode(context: Context): Long {
        return try {
            val pm = context.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, 0)
            }
            PackageInfoCompat.getLongVersionCode(info)
        } catch (_: Throwable) {
            BuildConfig.VERSION_CODE.toLong()
        }
    }

    fun launchApkInstaller(context: Context, apkFile: File): Boolean {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            onInstallFailure(PackageInstaller.STATUS_FAILURE_INVALID, "Downloaded APK file is missing or empty.")
            return false
        }
        // Primary: PackageInstaller.Session streams the APK directly into Android OS PackageManager,
        // avoiding OEM FileProvider staging failures and returning real status/error codes.
        if (launchPackageInstallerSession(context, apkFile)) {
            return true
        }
        // Fallback: hardened ACTION_VIEW via internal cacheDir FileProvider + ClipData + explicit grants.
        return launchLegacyFileProviderInstaller(context, apkFile)
    }

    private fun launchPackageInstallerSession(context: Context, apkFile: File): Boolean {
        val appContext = context.applicationContext ?: context
        val installer = try {
            appContext.packageManager.packageInstaller
        } catch (_: Throwable) {
            return false
        }

        var sessionId = -1
        var session: PackageInstaller.Session? = null
        return try {
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(appContext.packageName)
                setSize(apkFile.length())
            }
            sessionId = installer.createSession(params)
            session = installer.openSession(sessionId)

            apkFile.inputStream().use { input ->
                session.openWrite("cityvoice_update.apk", 0, apkFile.length()).use { out ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                    session.fsync(out)
                }
            }

            val callbackIntent = Intent(appContext, ApkInstallResultReceiver::class.java).apply {
                action = ApkInstallResultReceiver.ACTION_INSTALL_RESULT
                putExtra(ApkInstallResultReceiver.EXTRA_APK_FILE_PATH, apkFile.absolutePath)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE
            } else {
                0
            }
            val pendingIntent = PendingIntent.getBroadcast(appContext, sessionId, callbackIntent, flags)
            session.commit(pendingIntent.intentSender)
            session.close()
            session = null
            true
        } catch (_: Throwable) {
            runCatching { session?.close() }
            if (sessionId >= 0) {
                runCatching { installer.abandonSession(sessionId) }
            }
            false
        }
    }

    internal fun launchLegacyFileProviderInstaller(context: Context, apkFile: File): Boolean {
        return try {
            if (!apkFile.exists()) return false
            val authority = "${context.packageName}.fileprovider"
            val uri = FileProvider.getUriForFile(context, authority, apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                clipData = ClipData.newRawUri("CityVoice Update", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            // Explicitly grant URI read access to resolved OEM installer packages so trampoline
            // activities do not drop the temporary permission while staging the APK.
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.queryIntentActivities(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }
            for (info in resolved) {
                val pkg = info.activityInfo?.packageName.orEmpty()
                if (pkg.isNotBlank()) {
                    runCatching {
                        context.grantUriPermission(pkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }
            }
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            val msg = "Unable to launch package installer: ${e.message ?: "Unknown error"}"
            _downloadState.value = UpdateDownloadState.Error(msg)
            showToast(context, msg, Toast.LENGTH_LONG)
            false
        }
    }

    internal fun onInstallSuccess() {
        pendingInstallApkPath?.let { path ->
            runCatching { File(path).delete() }
        }
        pendingInstallApkPath = null
        _downloadState.value = UpdateDownloadState.Idle
    }

    internal fun onInstallFailure(status: Int, statusMessage: String) {
        val message = when (status) {
            PackageInstaller.STATUS_FAILURE_ABORTED ->
                "Installation was cancelled. Tap Update to try again."
            PackageInstaller.STATUS_FAILURE_CONFLICT ->
                "Install conflict: an older or differently signed CityVoice app is installed. Uninstall the old app first, then install again."
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                "This APK is not compatible with your phone's Android version or processor."
            PackageInstaller.STATUS_FAILURE_STORAGE ->
                "Not enough free storage to install CityVoice. Free up space and try again."
            PackageInstaller.STATUS_FAILURE_INVALID ->
                "The downloaded APK file appears invalid or incomplete. Please retry the download."
            PackageInstaller.STATUS_FAILURE_BLOCKED ->
                "Installation was blocked by device security or Play Protect. Allow installs from this source and retry."
            else -> statusMessage.takeIf { it.isNotBlank() }
                ?: "Installation failed (code $status). Please retry."
        }
        _downloadState.value = UpdateDownloadState.Error(message)
    }

    /**
     * Convenience entry point: triggers seamless, verified in-app APK download & install.
     */
    fun downloadApk(
        context: Context,
        url: String,
        fileName: String = "CityVoice_Update.apk",
        expectedSha256: String = "",
        expectedMinVersionCode: Int = 0
    ): Boolean {
        val rawTrimmed = url.trim()
        if (!AppConfig.isValidUploadedApkUrl(rawTrimmed)) {
            showToast(
                context,
                "No new APK update has been uploaded by the Administrator yet.",
                Toast.LENGTH_LONG
            )
            return false
        }
        return startSeamlessInAppUpdate(
            context = context,
            url = rawTrimmed,
            fileName = fileName,
            expectedSha256 = expectedSha256,
            expectedMinVersionCode = expectedMinVersionCode
        )
    }

    /**
     * Compatibility stub preserved for existing callers.
     * Insecure exported public-Downloads DownloadManager auto-installation was removed in favor
     * of private-cache HTTPS streaming with SHA-256 + signing certificate verification.
     */
    @Suppress("UNUSED_PARAMETER")
    fun registerInstallReceiver(context: Context) {
        // Intentionally no-op: all updates use private-cache verified downloads via FileProvider.
    }

    internal fun currentPendingFileName(): String = pendingFileName
}
