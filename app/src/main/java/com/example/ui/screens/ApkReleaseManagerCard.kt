package com.example.ui.screens

import android.app.Activity
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.ApkRelease
import com.example.model.AppConfig
import com.example.ui.theme.AccentAmber
import com.example.ui.theme.PrimaryIndigo
import com.example.ui.theme.SecondaryTeal
import com.example.ui.theme.SuccessGreen
import com.example.ui.viewmodel.ApkUploadProgressState
import com.example.util.ApkMetadataExtractor
import com.example.util.DriveAuthState
import com.example.util.DriveAuthorizeOutcome
import com.example.util.ExtractedApkMetadata
import com.example.util.GoogleDriveApkService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ApkReleaseManagerCard(
    appConfig: AppConfig,
    apkReleases: List<ApkRelease>,
    uploadProgress: ApkUploadProgressState,
    onUploadApkToDrive: (
        metadata: ExtractedApkMetadata,
        releaseTitle: String,
        releaseNotes: String,
        mandatory: Boolean,
        onSuccess: (ApkRelease) -> Unit,
        onError: (String) -> Unit
    ) -> Unit,
    onRolloutRelease: (
        release: ApkRelease,
        releaseTitle: String,
        releaseNotes: String,
        mandatory: Boolean,
        onSuccess: (ApkRelease, AppConfig) -> Unit,
        onError: (String) -> Unit
    ) -> Unit,
    onRollbackRelease: (
        fallbackRelease: ApkRelease?,
        reason: String,
        onSuccess: (AppConfig) -> Unit,
        onError: (String) -> Unit
    ) -> Unit,
    onDeleteRelease: (
        release: ApkRelease,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) -> Unit,
    onClearUploadProgress: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val driveAuthState by GoogleDriveApkService.authState.collectAsState()

    var inspectedApk by remember { mutableStateOf<ExtractedApkMetadata?>(null) }
    var isInspectingApk by remember { mutableStateOf(false) }
    var inspectError by remember { mutableStateOf<String?>(null) }

    var draftTitle by remember { mutableStateOf(appConfig.updateTitle.ifBlank { "🚀 CityVoice Update Available" }) }
    var draftNotes by remember { mutableStateOf("") }
    var draftMandatory by remember { mutableStateOf(false) }

    var pendingUploadAfterAuth by remember { mutableStateOf(false) }
    var busyReleaseId by remember { mutableStateOf<String?>(null) }
    var showRollbackDialog by remember { mutableStateOf(false) }
    var rollbackTargetRelease by remember { mutableStateOf<ApkRelease?>(null) }
    var rollbackReasonDraft by remember { mutableStateOf("") }
    var releasePendingDelete by remember { mutableStateOf<ApkRelease?>(null) }

    val isDriveConnected = driveAuthState is DriveAuthState.Connected || GoogleDriveApkService.hasActiveAccessToken()
    val isUploading = uploadProgress is ApkUploadProgressState.Uploading ||
        uploadProgress is ApkUploadProgressState.SavingRelease

    fun performStagedUpload(meta: ExtractedApkMetadata) {
        onUploadApkToDrive(
            meta,
            draftTitle.trim().ifBlank { "🚀 CityVoice v${meta.versionName} Update" },
            draftNotes.trim().ifBlank { "• Updated to v${meta.versionName} (Build ${meta.versionCode})" },
            draftMandatory,
            { saved ->
                inspectedApk = null
                draftNotes = ""
                Toast.makeText(
                    context,
                    "✅ Uploaded v${saved.versionName} (Build ${saved.versionCode}) to Google Drive! Review & tap 'Rollout to All' when ready.",
                    Toast.LENGTH_LONG
                ).show()
            },
            { err ->
                Toast.makeText(context, "❌ Upload failed: $err", Toast.LENGTH_LONG).show()
            }
        )
    }

    val driveAuthLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { activityResult ->
        if (activityResult.resultCode == Activity.RESULT_OK) {
            when (val outcome = GoogleDriveApkService.handleAuthorizationActivityResult(context, activityResult.data)) {
                is DriveAuthorizeOutcome.Authorized -> {
                    Toast.makeText(context, "✅ Google Drive connected!", Toast.LENGTH_SHORT).show()
                    if (pendingUploadAfterAuth) {
                        pendingUploadAfterAuth = false
                        inspectedApk?.let { performStagedUpload(it) }
                    }
                }
                is DriveAuthorizeOutcome.Failed -> {
                    pendingUploadAfterAuth = false
                    Toast.makeText(context, outcome.message, Toast.LENGTH_LONG).show()
                }
                else -> {
                    pendingUploadAfterAuth = false
                }
            }
        } else {
            pendingUploadAfterAuth = false
            Toast.makeText(context, "Google Drive authorization cancelled.", Toast.LENGTH_SHORT).show()
        }
    }

    fun triggerDriveAuthorization(autoUploadAfter: Boolean = false) {
        pendingUploadAfterAuth = autoUploadAfter
        scope.launch {
            when (val outcome = GoogleDriveApkService.requestDriveAuthorization(context)) {
                is DriveAuthorizeOutcome.Authorized -> {
                    Toast.makeText(context, "✅ Google Drive ready!", Toast.LENGTH_SHORT).show()
                    if (pendingUploadAfterAuth) {
                        pendingUploadAfterAuth = false
                        inspectedApk?.let { performStagedUpload(it) }
                    }
                }
                is DriveAuthorizeOutcome.NeedsResolution -> {
                    try {
                        val req = IntentSenderRequest.Builder(outcome.pendingIntent.intentSender).build()
                        driveAuthLauncher.launch(req)
                    } catch (e: Exception) {
                        pendingUploadAfterAuth = false
                        Toast.makeText(context, "Could not open Google Drive consent: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
                is DriveAuthorizeOutcome.Failed -> {
                    pendingUploadAfterAuth = false
                    Toast.makeText(context, outcome.message, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val apkPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            inspectError = null
            isInspectingApk = true
            onClearUploadProgress()
            scope.launch {
                try {
                    val previousTemp = inspectedApk?.stagedTempFile
                    val extracted = withContext(Dispatchers.IO) {
                        ApkMetadataExtractor.cleanupStagedFile(previousTemp)
                        ApkMetadataExtractor.inspectApkUri(context, uri)
                    }
                    inspectedApk = extracted
                    draftTitle = "🚀 ${appConfig.appName.ifBlank { "CityVoice" }} v${extracted.versionName} Update"
                    if (draftNotes.isBlank()) {
                        draftNotes = "• Updated to version ${extracted.versionName} (Build ${extracted.versionCode})\n• Performance improvements and bug fixes"
                    }
                    isInspectingApk = false
                } catch (e: Exception) {
                    isInspectingApk = false
                    inspectError = e.localizedMessage ?: "Unable to read the selected .apk file."
                }
            }
        }
    }

    val activeRelease = apkReleases.firstOrNull { it.isActive || it.id == appConfig.activeReleaseId }
    val previousSafeRelease = remember(apkReleases, appConfig.previousReleaseId, activeRelease) {
        apkReleases.firstOrNull { it.id == appConfig.previousReleaseId && it.id != activeRelease?.id }
            ?: apkReleases.firstOrNull {
                it.id != activeRelease?.id && (it.isArchived || it.isStaged)
            }
    }

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = PrimaryIndigo.copy(alpha = 0.07f)),
        border = BorderStroke(1.dp, PrimaryIndigo.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("apk_release_manager_card")
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(PrimaryIndigo.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.CloudUpload, contentDescription = null, tint = PrimaryIndigo, modifier = Modifier.size(22.dp))
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Google Drive APK Release Manager",
                            fontWeight = FontWeight.ExtraBold,
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "Upload APK → Auto-read Version & Build → Rollout or Rollback",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Google Drive Connection Status Bar
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (isDriveConnected) SuccessGreen.copy(alpha = 0.1f) else MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    1.dp,
                    if (isDriveConnected) SuccessGreen.copy(alpha = 0.4f) else MaterialTheme.colorScheme.outlineVariant
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(
                            imageVector = if (isDriveConnected) Icons.Default.CloudDone else Icons.Default.AddToDrive,
                            contentDescription = null,
                            tint = if (isDriveConnected) SuccessGreen else PrimaryIndigo,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(
                                text = when (driveAuthState) {
                                    is DriveAuthState.Authorizing -> "Connecting Google Drive..."
                                    is DriveAuthState.Connected -> "Google Drive Connected"
                                    is DriveAuthState.Error -> "Google Drive Needs Reconnect"
                                    DriveAuthState.Disconnected -> if (isDriveConnected) "Google Drive Connected" else "Google Drive Not Connected"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Bold,
                                color = if (isDriveConnected) SuccessGreen else MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (isDriveConnected) {
                                    "Uploads to '${GoogleDriveApkService.RELEASE_FOLDER_NAME}' with auto-public direct download"
                                } else {
                                    "Authorize Drive once to upload & host APKs automatically"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    if (isDriveConnected) {
                        TextButton(
                            onClick = { GoogleDriveApkService.disconnect() },
                            modifier = Modifier.testTag("admin_disconnect_drive_button")
                        ) {
                            Text("Disconnect", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        Button(
                            onClick = { triggerDriveAuthorization(autoUploadAfter = false) },
                            enabled = driveAuthState !is DriveAuthState.Authorizing,
                            colors = ButtonDefaults.buttonColors(containerColor = PrimaryIndigo),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier
                                .heightIn(min = 40.dp)
                                .testTag("admin_connect_drive_button")
                        ) {
                            if (driveAuthState is DriveAuthState.Authorizing) {
                                CircularProgressIndicator(modifier = Modifier.size(14.dp), color = Color.White, strokeWidth = 2.dp)
                            } else {
                                Text("Connect Drive", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            if (driveAuthState is DriveAuthState.Error) {
                Text(
                    text = (driveAuthState as DriveAuthState.Error).message,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            // Currently Live Rollout Card + Instant Rollback Control
            if (appConfig.updateBroadcastActive && appConfig.hasUploadedApkUrl) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = SuccessGreen.copy(alpha = 0.09f),
                    border = BorderStroke(1.dp, SuccessGreen.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("active_rollout_banner")
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(9.dp)
                                        .clip(CircleShape)
                                        .background(SuccessGreen)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "LIVE ROLLOUT • v${appConfig.latestVersion}" +
                                        if (appConfig.latestVersionCode > 0) " (Build ${appConfig.latestVersionCode})" else "",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = SuccessGreen
                                )
                            }
                            if (appConfig.isUpdateForce) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.error.copy(alpha = 0.15f)
                                ) {
                                    Text(
                                        text = "MANDATORY",
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }

                        Text(
                            text = buildString {
                                append(appConfig.activeApkFileName.ifBlank { "Google Drive APK" })
                                if (appConfig.activeApkSizeBytes > 0L) {
                                    val mb = appConfig.activeApkSizeBytes / (1024.0 * 1024.0)
                                    append(String.format(Locale.US, " • %.2f MB", mb))
                                }
                                append(" • All accounts receive direct download & install")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    rollbackTargetRelease = previousSafeRelease
                                    rollbackReasonDraft = ""
                                    showRollbackDialog = true
                                },
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 44.dp)
                                    .testTag("admin_rollback_live_button")
                            ) {
                                Icon(Icons.Default.History, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (previousSafeRelease != null) {
                                        "Rollback (v${previousSafeRelease.versionName})"
                                    } else {
                                        "Rollback / Halt Update"
                                    },
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            } else if (appConfig.rollbackNotice.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = AccentAmber.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, AccentAmber.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.WarningAmber, contentDescription = null, tint = AccentAmber, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Last Rollback Note: ${appConfig.rollbackNotice}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            // Step 1: Pick APK -> Automatic Version & Build Code Extraction -> Upload to Google Drive
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Step 1 • Upload New APK to Google Drive",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = PrimaryIndigo
                            )
                            Text(
                                text = "Version Name & Build Code are extracted automatically from the .apk manifest.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Button(
                        onClick = {
                            apkPickerLauncher.launch(
                                arrayOf(
                                    "application/vnd.android.package-archive",
                                    "application/octet-stream",
                                    "*/*"
                                )
                            )
                        },
                        enabled = !isInspectingApk && !isUploading,
                        colors = ButtonDefaults.buttonColors(containerColor = SecondaryTeal),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("admin_pick_apk_button")
                    ) {
                        if (isInspectingApk) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Reading APK Manifest & Build Code...", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        } else {
                            Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (inspectedApk == null) "Select Updated .APK File" else "Choose Different .APK File",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    inspectError?.let { err ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(err, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }

                    // Auto-Extracted APK Preview & Staging Form
                    inspectedApk?.let { meta ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = PrimaryIndigo.copy(alpha = 0.06f),
                            border = BorderStroke(
                                1.dp,
                                if (meta.isPackageMatch) PrimaryIndigo.copy(alpha = 0.35f) else MaterialTheme.colorScheme.error
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("inspected_apk_preview_card")
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Android, contentDescription = null, tint = SuccessGreen, modifier = Modifier.size(20.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "Auto-Detected APK Metadata",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = PrimaryIndigo
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            ApkMetadataExtractor.cleanupStagedFile(meta.stagedTempFile)
                                            inspectedApk = null
                                        },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(Icons.Default.Close, contentDescription = "Clear selected APK", modifier = Modifier.size(16.dp))
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    MetadataBadge(
                                        label = "VERSION",
                                        value = "v${meta.versionName}",
                                        modifier = Modifier.weight(1f)
                                    )
                                    MetadataBadge(
                                        label = "BUILD CODE",
                                        value = "#${meta.versionCode}",
                                        modifier = Modifier.weight(1f)
                                    )
                                    MetadataBadge(
                                        label = "SIZE",
                                        value = meta.formattedSize(),
                                        modifier = Modifier.weight(1f)
                                    )
                                }

                                Text(
                                    text = "File: ${meta.fileName}\nPackage: ${meta.packageName.ifBlank { context.packageName }}\nSHA-256: ${meta.sha256Checksum.take(18)}...",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    lineHeight = 16.sp
                                )

                                if (!meta.isPackageMatch) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.errorContainer,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = "⚠️ Package mismatch! Expected ${context.packageName}, found ${meta.packageName}. Users may not be able to update in-place.",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            modifier = Modifier.padding(8.dp)
                                        )
                                    }
                                }

                                OutlinedTextField(
                                    value = draftTitle,
                                    onValueChange = { draftTitle = it },
                                    label = { Text("Update Headline (Shown to Users)") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                )

                                OutlinedTextField(
                                    value = draftNotes,
                                    onValueChange = { draftNotes = it },
                                    label = { Text("Release Notes / What's New") },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(84.dp),
                                    shape = RoundedCornerShape(10.dp)
                                )

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Mandatory / Force Update", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                                        Text("Users must install before continuing", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Switch(checked = draftMandatory, onCheckedChange = { draftMandatory = it })
                                }

                                Button(
                                    onClick = {
                                        if (isDriveConnected) {
                                            performStagedUpload(meta)
                                        } else {
                                            triggerDriveAuthorization(autoUploadAfter = true)
                                        }
                                    },
                                    enabled = !isUploading,
                                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryIndigo),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .testTag("admin_upload_drive_apk_button")
                                ) {
                                    Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = if (isDriveConnected) {
                                            "Upload v${meta.versionName} (Build ${meta.versionCode}) to Google Drive"
                                        } else {
                                            "Connect Drive & Upload v${meta.versionName}"
                                        },
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        }
                    }

                    // Live Upload Progress Feedback
                    when (uploadProgress) {
                        is ApkUploadProgressState.Uploading -> {
                            val pct = (uploadProgress.fraction * 100).toInt().coerceIn(0, 100)
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = PrimaryIndigo.copy(alpha = 0.08f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "Uploading v${uploadProgress.versionName} (Build ${uploadProgress.versionCode}) to Google Drive...",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = PrimaryIndigo,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = "$pct%",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = PrimaryIndigo
                                        )
                                    }
                                    LinearProgressIndicator(
                                        progress = { uploadProgress.fraction.coerceIn(0f, 1f) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(7.dp)
                                            .clip(RoundedCornerShape(4.dp)),
                                        color = PrimaryIndigo
                                    )
                                    val doneMb = uploadProgress.uploadedBytes / (1024.0 * 1024.0)
                                    val totalMb = uploadProgress.totalBytes / (1024.0 * 1024.0)
                                    Text(
                                        text = String.format(Locale.US, "%.2f MB / %.2f MB • Enabling public direct download automatically", doneMb, totalMb),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        is ApkUploadProgressState.SavingRelease -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Staging v${uploadProgress.versionName} (Build ${uploadProgress.versionCode}) in Release History...",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = PrimaryIndigo
                                )
                            }
                        }
                        is ApkUploadProgressState.StagedSuccess -> {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = SuccessGreen.copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, SuccessGreen.copy(alpha = 0.4f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = SuccessGreen, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "v${uploadProgress.release.versionName} (Build ${uploadProgress.release.versionCode}) uploaded to Drive & staged! Tap 'Rollout to All' below when ready.",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = SuccessGreen,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    IconButton(onClick = onClearUploadProgress, modifier = Modifier.size(28.dp)) {
                                        Icon(Icons.Default.Close, contentDescription = "Dismiss", modifier = Modifier.size(14.dp))
                                    }
                                }
                            }
                        }
                        is ApkUploadProgressState.Error -> {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = uploadProgress.message,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(onClick = onClearUploadProgress, modifier = Modifier.size(28.dp)) {
                                        Icon(Icons.Default.Close, contentDescription = "Dismiss", modifier = Modifier.size(14.dp))
                                    }
                                }
                            }
                        }
                        ApkUploadProgressState.Idle -> Unit
                    }
                }
            }

            // Step 2: Staged Releases & Version History (Rollout / Instant Rollback)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Step 2 • Staged & Release History (${apkReleases.size})",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = PrimaryIndigo
                )

                if (apkReleases.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Default.Inventory2, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(26.dp))
                            Text(
                                text = "No APK releases uploaded yet",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Upload your signed .apk above to stage it on Google Drive, then rollout to all accounts or rollback anytime.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    val dateFmt = remember { SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()) }
                    apkReleases.forEach { release ->
                        val isBusy = busyReleaseId == release.id
                        val badgeColor = when {
                            release.isActive -> SuccessGreen
                            release.isStaged -> PrimaryIndigo
                            release.isRolledBack -> MaterialTheme.colorScheme.error
                            else -> AccentAmber
                        }
                        val badgeLabel = when {
                            release.isActive -> "LIVE"
                            release.isStaged -> "STAGED"
                            release.isRolledBack -> "ROLLED BACK"
                            else -> "ARCHIVED"
                        }

                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(
                                1.dp,
                                if (release.isActive) SuccessGreen.copy(alpha = 0.55f)
                                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("release_history_card_${release.id}")
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "v${release.versionName}",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.ExtraBold
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = MaterialTheme.colorScheme.surfaceVariant
                                        ) {
                                            Text(
                                                text = "Build ${release.versionCode}",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }

                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = badgeColor.copy(alpha = 0.14f)
                                    ) {
                                        Text(
                                            text = badgeLabel,
                                            color = badgeColor,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                        )
                                    }
                                }

                                Text(
                                    text = buildString {
                                        append(release.fileName)
                                        append(" • ")
                                        append(release.formattedSize())
                                        if (release.uploadedAtMillis > 0L) {
                                            append(" • ")
                                            append(dateFmt.format(Date(release.uploadedAtMillis)))
                                        }
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )

                                if (release.releaseNotes.isNotBlank()) {
                                    Text(
                                        text = release.releaseNotes,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                if (release.isRolledBack && release.rollbackReason.isNotBlank()) {
                                    Text(
                                        text = "Rollback reason: ${release.rollbackReason}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                        fontWeight = FontWeight.Medium
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (release.isActive) {
                                        OutlinedButton(
                                            onClick = {
                                                rollbackTargetRelease = previousSafeRelease
                                                rollbackReasonDraft = ""
                                                showRollbackDialog = true
                                            },
                                            enabled = !isBusy,
                                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 42.dp)
                                        ) {
                                            Icon(Icons.Default.History, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(15.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Rollback This Release", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                                        }
                                    } else {
                                        Button(
                                            onClick = {
                                                busyReleaseId = release.id
                                                onRolloutRelease(
                                                    release,
                                                    release.releaseTitle,
                                                    release.releaseNotes,
                                                    release.mandatory,
                                                    { live, _ ->
                                                        busyReleaseId = null
                                                        Toast.makeText(
                                                            context,
                                                            "🚀 Rolled out v${live.versionName} (Build ${live.versionCode}) to ALL accounts!",
                                                            Toast.LENGTH_LONG
                                                        ).show()
                                                    },
                                                    { err ->
                                                        busyReleaseId = null
                                                        Toast.makeText(context, "❌ Rollout failed: $err", Toast.LENGTH_LONG).show()
                                                    }
                                                )
                                            },
                                            enabled = !isBusy,
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = if (release.isStaged) PrimaryIndigo else SecondaryTeal
                                            ),
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 42.dp)
                                                .testTag("admin_rollout_release_${release.id}")
                                        ) {
                                            if (isBusy) {
                                                CircularProgressIndicator(modifier = Modifier.size(15.dp), color = Color.White, strokeWidth = 2.dp)
                                            } else {
                                                Icon(
                                                    imageVector = if (release.isStaged) Icons.Default.RocketLaunch else Icons.Default.Restore,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(15.dp)
                                                )
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text(
                                                    text = if (release.isStaged) "Rollout to All Accounts" else "Roll Back / Restore Live",
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }

                                        IconButton(
                                            onClick = { releasePendingDelete = release },
                                            enabled = !isBusy,
                                            modifier = Modifier
                                                .size(44.dp)
                                                .testTag("admin_delete_release_${release.id}")
                                        ) {
                                            Icon(
                                                Icons.Default.DeleteOutline,
                                                contentDescription = "Delete Release",
                                                tint = MaterialTheme.colorScheme.error
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Rollback Confirmation Dialog (Restore Previous Release OR Halt All Updates)
    if (showRollbackDialog) {
        AlertDialog(
            onDismissRequest = { showRollbackDialog = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.History, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Rollback Active Release", fontWeight = FontWeight.ExtraBold)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Current live release: v${appConfig.latestVersion}" +
                            if (appConfig.latestVersionCode > 0) " (Build ${appConfig.latestVersionCode})" else "",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold
                    )
                    OutlinedTextField(
                        value = rollbackReasonDraft,
                        onValueChange = { rollbackReasonDraft = it },
                        label = { Text("Reason for Rollback (Optional)") },
                        placeholder = { Text("e.g. Startup issue reported, reverting to stable build") },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    rollbackTargetRelease?.let { prev ->
                        Button(
                            onClick = {
                                showRollbackDialog = false
                                onRollbackRelease(
                                    prev,
                                    rollbackReasonDraft.ifBlank { "Rolled back to stable v${prev.versionName} (Build ${prev.versionCode})" },
                                    {
                                        Toast.makeText(
                                            context,
                                            "↩️ Rolled back to v${prev.versionName} (Build ${prev.versionCode}) for all accounts!",
                                            Toast.LENGTH_LONG
                                        ).show()
                                    },
                                    { err -> Toast.makeText(context, "❌ Rollback error: $err", Toast.LENGTH_LONG).show() }
                                )
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = SecondaryTeal),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 46.dp)
                                .testTag("confirm_rollback_previous_button")
                        ) {
                            Icon(Icons.Default.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                "Restore Previous v${prev.versionName} (Build ${prev.versionCode})",
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            showRollbackDialog = false
                            onRollbackRelease(
                                null,
                                rollbackReasonDraft.ifBlank { "Emergency rollout halt by Administrator" },
                                {
                                    Toast.makeText(
                                        context,
                                        "🛑 Rollout halted! Update prompt removed from all user accounts.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                },
                                { err -> Toast.makeText(context, "❌ Rollback error: $err", Toast.LENGTH_LONG).show() }
                            )
                        },
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 46.dp)
                            .testTag("confirm_rollback_halt_button")
                    ) {
                        Icon(Icons.Default.PauseCircleOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            "Halt & Stop Broadcast on All Accounts",
                            color = MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showRollbackDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Delete Staged / Archived Release Confirmation
    releasePendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { releasePendingDelete = null },
            title = { Text("Delete Release v${target.versionName}?") },
            text = {
                Text("This will remove v${target.versionName} (Build ${target.versionCode}) from your Release History and clean up the uploaded APK from Google Drive if connected.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        val del = target
                        releasePendingDelete = null
                        onDeleteRelease(
                            del,
                            { Toast.makeText(context, "🗑️ Deleted release v${del.versionName}", Toast.LENGTH_SHORT).show() },
                            { err -> Toast.makeText(context, "❌ Delete failed: $err", Toast.LENGTH_LONG).show() }
                        )
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { releasePendingDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun MetadataBadge(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, PrimaryIndigo.copy(alpha = 0.2f)),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = label,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                letterSpacing = 0.6.sp
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.ExtraBold,
                color = PrimaryIndigo,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
