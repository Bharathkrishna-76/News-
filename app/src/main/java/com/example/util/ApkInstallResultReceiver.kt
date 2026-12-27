package com.example.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import java.io.File

/**
 * Receives installation status callbacks from Android's [PackageInstaller.Session].
 * Non-exported so only the Android OS PackageManager can deliver status intents.
 */
class ApkInstallResultReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null || intent.action != ACTION_INSTALL_RESULT) return

        val status = intent.getIntExtra(
            PackageInstaller.EXTRA_STATUS,
            PackageInstaller.STATUS_FAILURE
        )
        val statusMessage = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    val launched = runCatching {
                        context.startActivity(confirmIntent)
                        true
                    }.getOrDefault(false)
                    if (!launched) {
                        val fallbackPath = intent.getStringExtra(EXTRA_APK_FILE_PATH).orEmpty()
                        if (fallbackPath.isNotBlank()) {
                            DownloadHelper.launchLegacyFileProviderInstaller(context, File(fallbackPath))
                        } else {
                            DownloadHelper.onInstallFailure(status, "Could not open the Android install screen.")
                        }
                    }
                } else {
                    val fallbackPath = intent.getStringExtra(EXTRA_APK_FILE_PATH).orEmpty()
                    if (fallbackPath.isNotBlank()) {
                        DownloadHelper.launchLegacyFileProviderInstaller(context, File(fallbackPath))
                    } else {
                        DownloadHelper.onInstallFailure(status, "Android installer did not return a confirmation screen.")
                    }
                }
            }

            PackageInstaller.STATUS_SUCCESS -> {
                DownloadHelper.onInstallSuccess()
            }

            else -> {
                DownloadHelper.onInstallFailure(status, statusMessage)
            }
        }
    }

    companion object {
        const val ACTION_INSTALL_RESULT = "com.aistudio.cityvoice.vnmzqa.ACTION_APK_INSTALL_RESULT"
        const val EXTRA_APK_FILE_PATH = "extra_apk_file_path"
    }
}
