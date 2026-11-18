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
import android.widget.Toast
import androidx.core.content.FileProvider
import com.example.model.AppConfig
import java.io.File

object DownloadHelper {
    private var downloadId: Long = -1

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

    /**
     * Downloads an APK file using the system DownloadManager and prompts for install when done.
     * Refuses to fall back to any hardcoded default URL when no update APK has been uploaded.
     */
    fun downloadApk(context: Context, url: String, fileName: String = "CityVoice_Update.apk"): Boolean {
        val rawTrimmed = url.trim()
        if (!AppConfig.isValidUploadedApkUrl(rawTrimmed)) {
            showToast(
                context,
                "No new APK update has been uploaded by the Administrator yet.",
                Toast.LENGTH_LONG
            )
            return false
        }
        val cleanUrl = DriveUrlConverter.convertToDirectDownload(rawTrimmed)
        return try {
            // Delete old file if exists to prevent conflict
            try {
                val file = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), fileName)
                if (file.exists()) file.delete()
            } catch (_: Exception) {}

            val request = DownloadManager.Request(Uri.parse(cleanUrl)).apply {
                setTitle("Downloading CityVoice Update")
                setDescription("Installing the latest version...")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                setMimeType("application/vnd.android.package-archive")
            }

            val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            downloadId = manager.enqueue(request)

            showToast(context, "Download started... Will autoinstall when finished", Toast.LENGTH_LONG)
            true
        } catch (e: Exception) {
            try {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(cleanUrl))
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                true
            } catch (ex: Exception) {
                showToast(context, "Failed to download update: ${ex.message}", Toast.LENGTH_SHORT)
                false
            }
        }
    }

    /**
     * Registers a receiver to listen for download completion and trigger installation.
     * Call this in MainActivity.onCreate.
     */
    fun registerInstallReceiver(context: Context) {
        val onComplete = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1)
                if (downloadId != -1L && downloadId == id) {
                    val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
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
                        installApk(context)
                    } else {
                        showToast(context, "Update download failed. Please check the APK link.", Toast.LENGTH_LONG)
                    }
                }
            }
        }

        val filter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(onComplete, filter, Context.RECEIVER_EXPORTED)
        } else {
            context.registerReceiver(onComplete, filter)
        }
    }

    private fun installApk(context: Context) {
        try {
            val file = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "CityVoice_Update.apk")
            if (file.exists()) {
                val authority = "${context.packageName}.fileprovider"
                val uri = FileProvider.getUriForFile(context, authority, file)

                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(intent)
            }
        } catch (e: Exception) {
            showToast(context, "Auto-install failed. Please tap the download notification manually.", Toast.LENGTH_LONG)
        }
    }
}
