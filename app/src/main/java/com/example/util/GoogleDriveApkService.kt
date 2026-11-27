package com.example.util

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

sealed class DriveAuthState {
    object Disconnected : DriveAuthState()
    object Authorizing : DriveAuthState()
    data class Connected(val connectedAtMillis: Long = System.currentTimeMillis()) : DriveAuthState()
    data class Error(val message: String) : DriveAuthState()
}

sealed class DriveAuthorizeOutcome {
    data class Authorized(val accessToken: String) : DriveAuthorizeOutcome()
    data class NeedsResolution(val pendingIntent: PendingIntent) : DriveAuthorizeOutcome()
    data class Failed(val message: String) : DriveAuthorizeOutcome()
}

data class DriveUploadResult(
    val fileId: String,
    val fileName: String,
    val fileSizeBytes: Long,
    val directDownloadUrl: String,
    val webViewLink: String = ""
)

object GoogleDriveApkService {
    const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
    const val RELEASE_FOLDER_NAME = "CityVoice APK Releases"
    private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    private const val JSON_MEDIA_TYPE = "application/json; charset=utf-8"

    // Strictly held in volatile memory only (never persisted to disk or logged)
    @Volatile
    private var cachedAccessToken: String? = null

    private val _authState = MutableStateFlow<DriveAuthState>(DriveAuthState.Disconnected)
    val authState: StateFlow<DriveAuthState> = _authState

    private val defaultClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(180, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun hasActiveAccessToken(): Boolean = !cachedAccessToken.isNullOrBlank()

    fun currentAccessToken(): String? = cachedAccessToken

    fun setAccessTokenForSession(token: String?) {
        cachedAccessToken = token?.trim()?.takeIf { it.isNotBlank() }
        _authState.value = if (cachedAccessToken != null) {
            DriveAuthState.Connected()
        } else {
            DriveAuthState.Disconnected
        }
    }

    fun disconnect() {
        cachedAccessToken = null
        _authState.value = DriveAuthState.Disconnected
    }

    /**
     * Initiates Google Play Services Identity OAuth authorization for the least-privilege
     * Google Drive `drive.file` scope.
     */
    suspend fun requestDriveAuthorization(context: Context): DriveAuthorizeOutcome {
        _authState.value = DriveAuthState.Authorizing
        return try {
            val request = AuthorizationRequest.builder()
                .setRequestedScopes(listOf(Scope(DRIVE_FILE_SCOPE)))
                .build()
            val result = Identity.getAuthorizationClient(context)
                .authorize(request)
                .await()

            when {
                result.hasResolution() && result.pendingIntent != null -> {
                    DriveAuthorizeOutcome.NeedsResolution(result.pendingIntent!!)
                }
                !result.accessToken.isNullOrBlank() -> {
                    val token = result.accessToken!!
                    cachedAccessToken = token
                    _authState.value = DriveAuthState.Connected()
                    DriveAuthorizeOutcome.Authorized(token)
                }
                else -> {
                    val msg = "Google Drive did not return an authorization token. Please try again."
                    _authState.value = DriveAuthState.Error(msg)
                    DriveAuthorizeOutcome.Failed(msg)
                }
            }
        } catch (e: Exception) {
            val msg = e.localizedMessage?.takeIf { it.isNotBlank() }
                ?: "Unable to authorize Google Drive on this device."
            _authState.value = DriveAuthState.Error(msg)
            DriveAuthorizeOutcome.Failed(msg)
        }
    }

    /**
     * Completes Drive authorization after the user confirms the Google OAuth consent sheet.
     */
    fun handleAuthorizationActivityResult(context: Context, data: Intent?): DriveAuthorizeOutcome {
        return try {
            val result = Identity.getAuthorizationClient(context)
                .getAuthorizationResultFromIntent(data)
            val token = result.accessToken
            if (!token.isNullOrBlank()) {
                cachedAccessToken = token
                _authState.value = DriveAuthState.Connected()
                DriveAuthorizeOutcome.Authorized(token)
            } else {
                val msg = "Google Drive consent was cancelled or no access token was granted."
                _authState.value = DriveAuthState.Error(msg)
                DriveAuthorizeOutcome.Failed(msg)
            }
        } catch (e: Exception) {
            val msg = e.localizedMessage?.takeIf { it.isNotBlank() }
                ?: "Google Drive authorization failed."
            _authState.value = DriveAuthState.Error(msg)
            DriveAuthorizeOutcome.Failed(msg)
        }
    }

    /**
     * Uploads an inspected APK file to Google Drive inside the dedicated "CityVoice APK Releases"
     * folder using Drive v3 resumable upload with live progress reporting, then automatically sets
     * public "Anyone with the link can view/download" permissions so all users can download directly.
     */
    suspend fun uploadApkToDrive(
        accessToken: String,
        apkFile: File,
        driveDisplayFileName: String,
        description: String,
        onProgress: (fraction: Float, uploadedBytes: Long, totalBytes: Long) -> Unit = { _, _, _ -> },
        client: OkHttpClient = defaultClient,
        apiBaseUrl: String = "https://www.googleapis.com/drive/v3",
        uploadBaseUrl: String = "https://www.googleapis.com/upload/drive/v3"
    ): DriveUploadResult = withContext(Dispatchers.IO) {
        require(accessToken.isNotBlank()) { "Google Drive is not connected. Please connect Drive first." }
        require(apkFile.exists() && apkFile.length() > 0L) { "Selected APK file could not be read." }

        val safeFileName = ApkMetadataExtractor.sanitizeFileName(driveDisplayFileName)
        val totalBytes = apkFile.length()

        // 1. Find or create dedicated release folder
        val folderId = ensureReleaseFolder(
            accessToken = accessToken,
            client = client,
            apiBaseUrl = apiBaseUrl
        )

        // 2. Initiate resumable upload session
        val metadataJson = JSONObject().apply {
            put("name", safeFileName)
            put("mimeType", APK_MIME_TYPE)
            put("description", description.take(500))
            if (!folderId.isNullOrBlank()) {
                put("parents", JSONArray().put(folderId))
            }
        }

        val initRequest = Request.Builder()
            .url("$uploadBaseUrl/files?uploadType=resumable&fields=id,name,size,webViewLink")
            .header("Authorization", "Bearer $accessToken")
            .header("X-Upload-Content-Type", APK_MIME_TYPE)
            .header("X-Upload-Content-Length", totalBytes.toString())
            .post(metadataJson.toString().toRequestBody(JSON_MEDIA_TYPE.toMediaType()))
            .build()

        val uploadSessionUrl = client.newCall(initRequest).execute().use { resp ->
            if (resp.code == 401) {
                disconnect()
                throw IOException("Google Drive session expired (401). Please tap 'Connect Google Drive' again.")
            }
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string()?.take(240).orEmpty()
                throw IOException("Google Drive rejected upload initialization (${resp.code}): $errBody")
            }
            val location = resp.header("Location")?.trim()
                ?: throw IOException("Google Drive did not return a resumable upload session URL.")
            val expectedScheme = if (uploadBaseUrl.startsWith("https://", ignoreCase = true)) "https://" else "http://"
            if (!location.startsWith(expectedScheme, ignoreCase = true)) {
                throw IOException("Rejected unsafe Google Drive upload session URL scheme.")
            }
            location
        }

        // 3. Stream APK binary bytes with live progress updates
        val streamingBody = object : RequestBody() {
            override fun contentType() = APK_MIME_TYPE.toMediaType()
            override fun contentLength(): Long = totalBytes
            override fun writeTo(sink: BufferedSink) {
                FileInputStream(apkFile).use { fis ->
                    val buffer = ByteArray(64 * 1024)
                    var uploaded = 0L
                    var read: Int
                    var lastReportTime = 0L
                    while (fis.read(buffer).also { read = it } != -1) {
                        sink.write(buffer, 0, read)
                        uploaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastReportTime >= 120L || uploaded >= totalBytes) {
                            lastReportTime = now
                            val fraction = (uploaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                            onProgress(fraction, uploaded, totalBytes)
                        }
                    }
                    sink.flush()
                }
            }
        }

        val uploadRequest = Request.Builder()
            .url(uploadSessionUrl)
            .header("Content-Type", APK_MIME_TYPE)
            .put(streamingBody)
            .build()

        val uploadedJson = client.newCall(uploadRequest).execute().use { resp ->
            if (resp.code == 401) {
                disconnect()
                throw IOException("Google Drive authorization expired during upload. Please reconnect and retry.")
            }
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("Google Drive APK upload failed (${resp.code}): ${bodyStr.take(240)}")
            }
            JSONObject(bodyStr)
        }

        val fileId = uploadedJson.optString("id", "").trim()
        if (fileId.isBlank()) {
            throw IOException("Google Drive upload succeeded but did not return a file ID.")
        }

        // 4. Grant public read permission so all app accounts can download directly without 403
        makeFilePubliclyReadable(
            accessToken = accessToken,
            fileId = fileId,
            client = client,
            apiBaseUrl = apiBaseUrl
        )

        val directUrl = buildDirectDownloadUrl(fileId)
        DriveUploadResult(
            fileId = fileId,
            fileName = uploadedJson.optString("name", safeFileName).ifBlank { safeFileName },
            fileSizeBytes = uploadedJson.optString("size", "").toLongOrNull() ?: totalBytes,
            directDownloadUrl = directUrl,
            webViewLink = uploadedJson.optString("webViewLink", "")
        )
    }

    internal fun ensureReleaseFolder(
        accessToken: String,
        client: OkHttpClient = defaultClient,
        apiBaseUrl: String = "https://www.googleapis.com/drive/v3"
    ): String? {
        return try {
            val query = "name='${RELEASE_FOLDER_NAME.replace("'", "\\'")}' and mimeType='application/vnd.google-apps.folder' and trashed=false"
            val encodedQuery = URLEncoder.encode(query, "UTF-8")
            val searchReq = Request.Builder()
                .url("$apiBaseUrl/files?q=$encodedQuery&fields=files(id,name)&pageSize=1")
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build()

            client.newCall(searchReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    val files = JSONObject(body).optJSONArray("files")
                    if (files != null && files.length() > 0) {
                        val existingId = files.optJSONObject(0)?.optString("id", "").orEmpty()
                        if (existingId.isNotBlank()) return existingId
                    }
                }
            }

            val folderJson = JSONObject().apply {
                put("name", RELEASE_FOLDER_NAME)
                put("mimeType", "application/vnd.google-apps.folder")
            }
            val createReq = Request.Builder()
                .url("$apiBaseUrl/files?fields=id")
                .header("Authorization", "Bearer $accessToken")
                .post(folderJson.toString().toRequestBody(JSON_MEDIA_TYPE.toMediaType()))
                .build()

            client.newCall(createReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    JSONObject(body).optString("id", "").takeIf { it.isNotBlank() }
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private val SAFE_DRIVE_FILE_ID_REGEX = Regex("^[a-zA-Z0-9_-]{3,128}$")

    internal fun isValidDriveFileId(fileId: String): Boolean =
        SAFE_DRIVE_FILE_ID_REGEX.matches(fileId.trim())

    internal fun makeFilePubliclyReadable(
        accessToken: String,
        fileId: String,
        client: OkHttpClient = defaultClient,
        apiBaseUrl: String = "https://www.googleapis.com/drive/v3"
    ) {
        val cleanId = fileId.trim()
        require(isValidDriveFileId(cleanId)) { "Invalid Google Drive file ID." }
        val permJson = JSONObject().apply {
            put("role", "reader")
            put("type", "anyone")
        }
        val permReq = Request.Builder()
            .url("$apiBaseUrl/files/$cleanId/permissions")
            .header("Authorization", "Bearer $accessToken")
            .post(permJson.toString().toRequestBody(JSON_MEDIA_TYPE.toMediaType()))
            .build()

        client.newCall(permReq).execute().use { resp ->
            if (!resp.isSuccessful) {
                val err = resp.body?.string()?.take(200).orEmpty()
                throw IOException("Uploaded to Drive, but failed to enable public download permission (${resp.code}): $err")
            }
        }
    }

    suspend fun deleteDriveFileBestEffort(
        fileId: String,
        accessToken: String? = cachedAccessToken,
        client: OkHttpClient = defaultClient,
        apiBaseUrl: String = "https://www.googleapis.com/drive/v3"
    ): Boolean = withContext(Dispatchers.IO) {
        val token = accessToken?.trim().orEmpty()
        val cleanId = fileId.trim()
        if (token.isBlank() || !isValidDriveFileId(cleanId)) return@withContext false
        try {
            val req = Request.Builder()
                .url("$apiBaseUrl/files/$cleanId")
                .header("Authorization", "Bearer $token")
                .delete()
                .build()
            client.newCall(req).execute().use { resp ->
                resp.isSuccessful || resp.code == 404
            }
        } catch (_: Exception) {
            false
        }
    }

    fun buildDirectDownloadUrl(fileId: String): String =
        "https://drive.usercontent.google.com/download?id=${fileId.trim()}&confirm=t&export=download"
}
