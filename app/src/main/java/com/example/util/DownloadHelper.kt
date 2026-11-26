package com.example.util

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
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
    private var downloadId: Long = -1L

    @Volatile
    private var pendingFileName: String = "CityVoice_Update.apk"

    @Volatile
    private var pendingInstallApkPath: String? = null

    private val receiverRegistered = java.util.concurrent.atomic.AtomicBoolean(false)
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
     * Seamless in-app APK updater:
     * 1. Streams APK directly into app-private cache (zero storage permissions needed, no browser redirect).
     * 2. Automatically bypasses Google Drive large-file confirmation HTML pages.
     * 3. Verifies binary APK header & optional SHA-256 integrity checksum.
     * 4. Checks Android O+ unknown-source install permission and triggers the system installer directly.
     */
    fun startSeamlessInAppUpdate(
        context: Context,
        url: String,
        fileName: String = "CityVoice_Update.apk",
        expectedSha256: String = "",
        client: OkHttpClient = okHttpClient
    ): Boolean {
        val rawTrimmed = url.trim()
        if (!AppConfig.isValidUploadedApkUrl(rawTrimmed)) {
            val msg = "No new APK update has been uploaded by the Administrator yet."
            _downloadState.value = UpdateDownloadState.Error(msg)
            showToast(context, msg, Toast.LENGTH_LONG)
            return false
        }

        val appContext = context.applicationContext ?: context
        val safeFileName = ApkMetadataExtractor.sanitizeFileName(fileName.ifBlank { "CityVoice_Update.apk" })
        pendingFileName = safeFileName
        val cleanUrl = DriveUrlConverter.convertToDirectDownload(rawTrimmed)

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
     * Streams the APK directly via OkHttp, handling Google Drive virus-scan HTML confirmation pages
     * transparently and verifying the binary ZIP/APK header + optional SHA-256 checksum.
     */
    internal suspend fun downloadApkToPrivateCache(
        context: Context,
        initialUrl: String,
        safeFileName: String,
        expectedSha256: String = "",
        client: OkHttpClient = okHttpClient,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): File = withContext(Dispatchers.IO) {
        val baseDir = context.externalCacheDir ?: context.cacheDir
        val updatesDir = File(baseDir, UPDATES_SUBDIR).apply { mkdirs() }
        val canonicalBase = updatesDir.canonicalPath
        val targetFile = File(updatesDir, safeFileName)
        require(targetFile.canonicalPath.startsWith(canonicalBase + File.separator)) {
            "Unsafe APK target path."
        }
        if (targetFile.exists()) targetFile.delete()

        var currentUrl = initialUrl
        var attempts = 0
        while (attempts < 2) {
            attempts++
            val req = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", "CityVoice-Android-Updater/1.0")
                .get()
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException(
                        when (resp.code) {
                            403 -> "Access denied (403). Admin needs to ensure the Google Drive APK is shared publicly."
                            404 -> "Update APK not found (404). Admin may have removed or rolled back this release."
                            else -> "Download failed with HTTP ${resp.code}."
                        }
                    )
                }

                val contentType = resp.header("Content-Type", "").orEmpty()
                val body = resp.body ?: throw IOException("Empty response received from update server.")

                if (contentType.contains("text/html", ignoreCase = true)) {
                    val html = body.string()
                    val resolvedConfirmUrl = extractDriveConfirmDownloadUrl(html, currentUrl)
                    if (resolvedConfirmUrl != null && attempts < 2) {
                        currentUrl = resolvedConfirmUrl
                        return@use
                    }
                    throw IOException("Google Drive returned a web page instead of the APK binary. Please check Drive sharing permissions.")
                }

                val totalBytes = body.contentLength()
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                var lastEmit = 0L

                body.byteStream().use { input ->
                    FileOutputStream(targetFile).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 100L || (totalBytes > 0L && downloaded >= totalBytes)) {
                                lastEmit = now
                                onProgress(downloaded, totalBytes)
                            }
                        }
                        output.flush()
                    }
                }

                _downloadState.value = UpdateDownloadState.Verifying(safeFileName)

                if (!ApkMetadataExtractor.hasZipMagicHeader(targetFile)) {
                    targetFile.delete()
                    throw IOException("Downloaded file is not a valid Android APK package.")
                }

                if (expectedSha256.isNotBlank()) {
                    val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!actualSha.equals(expectedSha256, ignoreCase = true)) {
                        targetFile.delete()
                        throw IOException("APK integrity verification failed (checksum mismatch). Please retry.")
                    }
                }

                return@withContext targetFile
            }
        }
        throw IOException("Unable to download APK after Drive confirmation.")
    }

    /**
     * Parses Google Drive's large-file virus-scan confirmation HTML page to extract the direct
     * binary download URL with `confirm` + `uuid` parameters.
     */
    internal fun extractDriveConfirmDownloadUrl(html: String, fallbackUrl: String): String? {
        val actionMatch = Regex("""<form[^>]*id=["']download-form["'][^>]*action=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(html)
            ?: Regex("""<form[^>]*action=["'](https://drive\.usercontent\.google\.com/download[^"']*)["']""", RegexOption.IGNORE_CASE)
                .find(html)

        if (actionMatch != null) {
            val baseAction = actionMatch.groupValues[1].replace("&amp;", "&")
            val params = mutableListOf<String>()
            val inputRegex = Regex("""<input[^>]*type=["']hidden["'][^>]*>""", RegexOption.IGNORE_CASE)
            inputRegex.findAll(html).forEach { match ->
                val tag = match.value
                val name = Regex("""name=["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(tag)?.groupValues?.getOrNull(1)
                val value = Regex("""value=["']([^"']*)["']""", RegexOption.IGNORE_CASE).find(tag)?.groupValues?.getOrNull(1)
                if (!name.isNullOrBlank() && value != null) {
                    params.add("${java.net.URLEncoder.encode(name, "UTF-8")}=${java.net.URLEncoder.encode(value, "UTF-8")}")
                }
            }
            if (params.isNotEmpty()) {
                val sep = if (baseAction.contains("?")) "&" else "?"
                return "$baseAction$sep${params.joinToString("&")}"
            }
        }

        val hrefMatch = Regex("""href=["']([^"']*confirm=[^"']+)["']""", RegexOption.IGNORE_CASE).find(html)
        if (hrefMatch != null) {
            val raw = hrefMatch.groupValues[1].replace("&amp;", "&")
            return if (raw.startsWith("http", ignoreCase = true)) raw
            else "https://drive.google.com$raw"
        }

        return if (DriveUrlConverter.isDriveUrl(fallbackUrl) && !fallbackUrl.contains("confirm=t")) {
            DriveUrlConverter.convertToDirectDownload(fallbackUrl)
        } else {
            null
        }
    }

    fun launchApkInstaller(context: Context, apkFile: File): Boolean {
        return try {
            if (!apkFile.exists()) return false
            val authority = "${context.packageName}.fileprovider"
            val uri = FileProvider.getUriForFile(context, authority, apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            showToast(context, "Unable to launch package installer: ${e.message}", Toast.LENGTH_LONG)
            false
        }
    }

    /**
     * Legacy / convenience entry point: triggers seamless in-app APK download & install when possible,
     * preserving backward-compatible boolean return semantics.
     */
    fun downloadApk(
        context: Context,
        url: String,
        fileName: String = "CityVoice_Update.apk",
        expectedSha256: String = ""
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
            expectedSha256 = expectedSha256
        )
    }

    /**
     * Registers a process-scoped receiver once on applicationContext to listen for system DownloadManager
     * completions (backward compatibility for any queued system downloads).
     */
    fun registerInstallReceiver(context: Context) {
        if (!receiverRegistered.compareAndSet(false, true)) return
        val appContext = context.applicationContext ?: context
        val onComplete = object : BroadcastReceiver() {
            override fun onReceive(recvContext: Context, intent: Intent) {
                val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1)
                if (downloadId != -1L && downloadId == id) {
                    val manager = recvContext.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
                    var succeeded = true
                    if (manager != null) {
                        try {
                            manager.query(DownloadManager.Query().setFilterById(id)).use { cursor ->
                                if (cursor != null && cursor.moveToFirst()) {
                                    val statusIdx = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
                                    if (statusIdx >= 0) {
                                        succeeded = cursor.getInt(statusIdx) == DownloadManager.STATUS_SUCCESSFUL
                                    }
                                }
                            }
                        } catch (_: Exception) {}
                    }
                    if (succeeded) {
                        installFromPublicDownloads(recvContext, pendingFileName)
                    } else {
                        showToast(recvContext, "Update download failed. Please check the APK link.", Toast.LENGTH_LONG)
                    }
                }
            }
        }

        val filter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(onComplete, filter, Context.RECEIVER_EXPORTED)
            } else {
                appContext.registerReceiver(onComplete, filter)
            }
        } catch (e: Exception) {
            receiverRegistered.set(false)
            throw e
        }
    }

    internal fun currentPendingFileName(): String = pendingFileName

    private fun installFromPublicDownloads(context: Context, fileName: String) {
        try {
            val file = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), fileName)
            if (file.exists()) {
                launchApkInstaller(context, file)
            }
        } catch (e: Exception) {
            showToast(context, "Auto-install failed. Please tap the download notification manually.", Toast.LENGTH_LONG)
        }
    }
}
