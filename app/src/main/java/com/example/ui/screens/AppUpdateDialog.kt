package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.model.AppConfig
import com.example.ui.theme.PrimaryIndigo
import com.example.ui.theme.SecondaryTeal
import com.example.ui.theme.SuccessGreen
import com.example.util.DownloadHelper
import com.example.util.UpdateDownloadState
import java.io.File
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppUpdateDialog(
    appConfig: AppConfig,
    autoStartDownload: Boolean = false,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val isForced = appConfig.isUpdateForce
    val downloadState by DownloadHelper.downloadState.collectAsState()
    var hasAutoStarted by remember(appConfig.updateIdentityKey()) { mutableStateOf(false) }

    // If opened by tapping an Android Update Notification, begin downloading & installing automatically
    LaunchedEffect(autoStartDownload, appConfig.updateApkUrl) {
        if (autoStartDownload && !hasAutoStarted && appConfig.hasUploadedApkUrl) {
            val current = DownloadHelper.downloadState.value
            if (current is UpdateDownloadState.Idle || current is UpdateDownloadState.Error) {
                hasAutoStarted = true
                com.example.util.AppNotificationHelper.cancelAppUpdateNotification(context)
                val targetUrl = appConfig.resolvedUpdateApkUrl()
                val targetName = appConfig.activeApkFileName.ifBlank {
                    "CityVoice_v${appConfig.latestVersion.ifBlank { "latest" }}.apk"
                }
                DownloadHelper.startSeamlessInAppUpdate(
                    context = context,
                    url = targetUrl,
                    fileName = targetName,
                    expectedSha256 = appConfig.activeApkSha256,
                    expectedMinVersionCode = appConfig.latestVersionCode
                )
            }
        }
    }

    // Automatically resume APK installation the exact moment the user returns from
    // enabling "Install unknown apps" permission — zero extra taps, zero re-download!
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (DownloadHelper.downloadState.value is UpdateDownloadState.NeedsInstallPermission) {
                    DownloadHelper.resumePendingInstallIfReady(context)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val isDownloadingOrVerifying = downloadState is UpdateDownloadState.Downloading ||
        downloadState is UpdateDownloadState.Verifying

    AlertDialog(
        onDismissRequest = {
            if (!isForced && !isDownloadingOrVerifying) onDismiss()
        },
        modifier = Modifier
            .safeDrawingPadding()
            .fillMaxWidth(0.94f)
            .widthIn(max = 520.dp),
        properties = androidx.compose.ui.window.DialogProperties(
            dismissOnBackPress = !isForced && !isDownloadingOrVerifying,
            dismissOnClickOutside = !isForced && !isDownloadingOrVerifying,
            usePlatformDefaultWidth = false
        )
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 8.dp,
            border = BorderStroke(1.dp, PrimaryIndigo.copy(alpha = 0.3f)),
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp, vertical = 18.dp)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    if (!isForced && !isDownloadingOrVerifying) {
                        IconButton(
                            onClick = {
                                DownloadHelper.resetDownloadState()
                                onDismiss()
                            },
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .size(48.dp)
                                .testTag("dialog_close_icon_button")
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Close",
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    // Rocket Icon with Gradient Circle
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(top = 8.dp)
                            .size(64.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.linearGradient(listOf(PrimaryIndigo, SecondaryTeal))
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.RocketLaunch,
                            contentDescription = "Update Available",
                            tint = Color.White,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = if (isForced) "⚠️ Mandatory Update Required" else (appConfig.updateTitle.ifBlank { "New Update Available!" }),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.ExtraBold,
                    textAlign = TextAlign.Center,
                    color = if (isForced) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                )

                Spacer(modifier = Modifier.height(6.dp))

                // Version + Auto-Extracted Build Code Badge
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = PrimaryIndigo.copy(alpha = 0.12f)
                ) {
                    val versionLabel = buildString {
                        append("Version ${appConfig.latestVersion.ifBlank { com.example.BuildConfig.VERSION_NAME }}")
                        if (appConfig.latestVersionCode > 0) {
                            append(" • Build ${appConfig.latestVersionCode}")
                        }
                        if (appConfig.activeApkSizeBytes > 0L) {
                            val mb = appConfig.activeApkSizeBytes / (1024.0 * 1024.0)
                            append(String.format(Locale.US, " • %.1f MB", mb))
                        }
                    }
                    Text(
                        text = versionLabel,
                        color = PrimaryIndigo,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                    )
                }

                Spacer(modifier = Modifier.height(5.dp))

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = SuccessGreen.copy(alpha = 0.12f)
                ) {
                    Text(
                        text = "Verified Official Release",
                        color = SuccessGreen,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                // What's New Box
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = "WHAT'S NEW",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = PrimaryIndigo,
                            letterSpacing = 0.8.sp
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = appConfig.updateNotes.ifBlank {
                                "• Performance improvements and bug fixes\n• Enhanced security and stability"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            lineHeight = 20.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Seamless In-App Download & Install Status Area
                when (val state = downloadState) {
                    is UpdateDownloadState.Downloading -> {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = PrimaryIndigo.copy(alpha = 0.08f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("update_download_progress_box")
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "Downloading update...",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = PrimaryIndigo,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                                    )
                                    val pctText = if (state.progress >= 0f) "${(state.progress * 100).toInt()}%" else "..."
                                    Text(
                                        text = pctText,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = PrimaryIndigo
                                    )
                                }
                                if (state.progress >= 0f) {
                                    LinearProgressIndicator(
                                        progress = { state.progress.coerceIn(0f, 1f) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(8.dp)
                                            .clip(RoundedCornerShape(4.dp)),
                                        color = PrimaryIndigo
                                    )
                                } else {
                                    LinearProgressIndicator(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(8.dp)
                                            .clip(RoundedCornerShape(4.dp)),
                                        color = PrimaryIndigo
                                    )
                                }
                                val doneMb = state.downloadedBytes / (1024.0 * 1024.0)
                                val detail = if (state.totalBytes > 0L) {
                                    val totalMb = state.totalBytes / (1024.0 * 1024.0)
                                    String.format(Locale.US, "%.2f MB / %.2f MB • Will open installer automatically", doneMb, totalMb)
                                } else {
                                    String.format(Locale.US, "%.2f MB downloaded • Will open installer automatically", doneMb)
                                }
                                Text(
                                    text = detail,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    is UpdateDownloadState.Verifying -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = PrimaryIndigo)
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "Verifying APK integrity & launching installer...",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Bold,
                                color = PrimaryIndigo
                            )
                        }
                    }

                    is UpdateDownloadState.NeedsInstallPermission -> {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = SecondaryTeal.copy(alpha = 0.1f),
                            border = BorderStroke(1.dp, SecondaryTeal.copy(alpha = 0.4f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Security, contentDescription = null, tint = SecondaryTeal, modifier = Modifier.size(20.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "1-Time Install Permission Needed",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = SecondaryTeal
                                    )
                                }
                                Text(
                                    text = "APK is downloaded & verified! Toggle 'Allow from this source' and return — installation starts automatically.",
                                    style = MaterialTheme.typography.bodySmall,
                                    textAlign = TextAlign.Center,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Button(
                                    onClick = {
                                        try {
                                            context.startActivity(DownloadHelper.buildInstallPermissionSettingsIntent(context))
                                        } catch (_: Exception) {}
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = SecondaryTeal),
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("dialog_grant_install_permission_button")
                                ) {
                                    Icon(Icons.Default.InstallMobile, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Allow & Install Automatically", fontWeight = FontWeight.Bold, maxLines = 2, textAlign = TextAlign.Center)
                                }
                            }
                        }
                    }

                    is UpdateDownloadState.ReadyToInstall -> {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = SuccessGreen, modifier = Modifier.size(20.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Update ready! Launching Android Installer...",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = SuccessGreen
                                )
                            }
                            Button(
                                onClick = {
                                    DownloadHelper.launchApkInstaller(context, File(state.apkFilePath))
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = SuccessGreen),
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp)
                                    .testTag("dialog_open_installer_button")
                            ) {
                                Icon(Icons.Default.InstallMobile, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("OPEN INSTALLER NOW", fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }

                    is UpdateDownloadState.Error -> {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = state.message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                            Button(
                                onClick = {
                                    val targetUrl = appConfig.resolvedUpdateApkUrl()
                                    val targetName = appConfig.activeApkFileName.ifBlank {
                                        "CityVoice_v${appConfig.latestVersion}.apk"
                                    }
                                    DownloadHelper.startSeamlessInAppUpdate(
                                        context = context,
                                        url = targetUrl,
                                        fileName = targetName,
                                        expectedSha256 = appConfig.activeApkSha256,
                                        expectedMinVersionCode = appConfig.latestVersionCode
                                    )
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp)
                                    .testTag("dialog_update_retry_button"),
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = PrimaryIndigo)
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("RETRY DOWNLOAD", fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }

                    UpdateDownloadState.Idle -> {
                        Button(
                            onClick = {
                                val targetUrl = appConfig.resolvedUpdateApkUrl()
                                if (targetUrl.isBlank()) {
                                    android.widget.Toast.makeText(
                                        context,
                                        "Administrator has not rolled out an APK update yet.",
                                        android.widget.Toast.LENGTH_LONG
                                    ).show()
                                } else {
                                    val targetName = appConfig.activeApkFileName.ifBlank {
                                        "CityVoice_v${appConfig.latestVersion}.apk"
                                    }
                                    DownloadHelper.startSeamlessInAppUpdate(
                                        context = context,
                                        url = targetUrl,
                                        fileName = targetName,
                                        expectedSha256 = appConfig.activeApkSha256,
                                        expectedMinVersionCode = appConfig.latestVersionCode
                                    )
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 54.dp)
                                .testTag("dialog_update_now_button"),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isForced) MaterialTheme.colorScheme.error else PrimaryIndigo
                            )
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = if (isForced) "DOWNLOAD & INSTALL UPDATE" else "UPDATE APP NOW",
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 15.sp,
                                maxLines = 2,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                if (!isForced && !isDownloadingOrVerifying) {
                    Spacer(modifier = Modifier.height(10.dp))
                    TextButton(
                        onClick = {
                            DownloadHelper.resetDownloadState()
                            onDismiss()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("dialog_update_later_button")
                    ) {
                        Text(
                            text = "LATER / REMIND ME",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
