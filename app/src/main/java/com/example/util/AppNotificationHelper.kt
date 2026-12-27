package com.example.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R

object AppNotificationHelper {

    const val CHANNEL_NEWS_ID = "cityvoice_news_channel"
    const val CHANNEL_SYSTEM_ID = "cityvoice_system_channel"

    const val EXTRA_ARTICLE_ID = "extra_article_id"
    const val EXTRA_OPEN_APP_UPDATE = "extra_open_app_update"
    const val EXTRA_AUTO_START_UPDATE = "extra_auto_start_update"

    private const val NOTIFICATION_ID_NEWS = 2001
    private const val NOTIFICATION_ID_SUSPENSION = 2002
    private const val NOTIFICATION_ID_AUTH = 2003
    private const val NOTIFICATION_ID_APP_UPDATE = 2004

    fun initChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            
            val newsChannel = NotificationChannel(
                CHANNEL_NEWS_ID,
                "News & Breaking Bulletins",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Real-time alerts when new reports or breaking stories are published."
                enableVibration(true)
            }

            val systemChannel = NotificationChannel(
                CHANNEL_SYSTEM_ID,
                "System & Maintenance Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Immediate announcements when app status, updates, or maintenance changes."
                enableVibration(true)
            }

            notificationManager.createNotificationChannel(newsChannel)
            notificationManager.createNotificationChannel(systemChannel)
        }
    }

    private fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun notificationIdForArticle(articleId: String): Int {
        return NOTIFICATION_ID_NEWS + kotlin.math.abs(articleId.hashCode() % 10000)
    }

    fun showNewsNotification(context: Context, title: String, message: String, articleId: String = "") {
        initChannels(context)
        if (!hasNotificationPermission(context)) {
            Log.i("NotificationHelper", "POST_NOTIFICATIONS not yet granted by user")
            return
        }

        try {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                if (articleId.isNotBlank()) {
                    putExtra(EXTRA_ARTICLE_ID, articleId)
                }
            }
            val requestCode = if (articleId.isNotBlank()) articleId.hashCode() else 0
            val pendingIntent = PendingIntent.getActivity(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(context, CHANNEL_NEWS_ID)
                .setSmallIcon(R.drawable.ic_stat_news)
                .setContentTitle(title)
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()

            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            if (articleId.isNotBlank()) {
                val uniqueId = notificationIdForArticle(articleId)
                notificationManager?.notify(articleId, uniqueId, notification)
            } else {
                val fallbackId = NOTIFICATION_ID_NEWS + (System.currentTimeMillis() % 1000).toInt()
                notificationManager?.notify(fallbackId, notification)
            }
        } catch (e: Exception) {
            Log.w("NotificationHelper", "Failed to show news notification: ${e.message}")
        }
    }

    fun cancelNewsNotification(context: Context, articleId: String) {
        if (articleId.isBlank()) return
        try {
            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val id = notificationIdForArticle(articleId)
            notificationManager.cancel(articleId, id)
            notificationManager.cancel(id)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                try {
                    notificationManager.activeNotifications
                        ?.filter { it.tag == articleId || it.id == id }
                        ?.forEach { active ->
                            if (active.tag != null) {
                                notificationManager.cancel(active.tag, active.id)
                            } else {
                                notificationManager.cancel(active.id)
                            }
                        }
                } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            Log.w("NotificationHelper", "Failed to cancel news notification: ${e.message}")
        }
    }

    fun cancelNewsNotifications(context: Context, articleIds: Collection<String>) {
        articleIds.forEach { id ->
            if (id.isNotBlank()) cancelNewsNotification(context, id)
        }
    }

    fun showSuspensionNotification(context: Context, isSuspended: Boolean, message: String) {
        initChannels(context)
        if (!hasNotificationPermission(context)) {
            Log.i("NotificationHelper", "POST_NOTIFICATIONS not yet granted by user")
            return
        }

        try {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val title = if (isSuspended) "⛔ App Temporarily Suspended" else "✅ CityVoice Is Live & Active"
            val body = if (message.isNotBlank()) message else if (isSuspended) {
                "The app is currently undergoing maintenance. Regular feeds are temporarily locked."
            } else {
                "Maintenance complete. All public feeds and stories are active."
            }

            val notification = NotificationCompat.Builder(context, CHANNEL_SYSTEM_ID)
                .setSmallIcon(R.drawable.ic_stat_news)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()

            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            notificationManager?.notify(NOTIFICATION_ID_SUSPENSION, notification)
        } catch (e: Exception) {
            Log.w("NotificationHelper", "Failed to show suspension notification: ${e.message}")
        }
    }

    fun showAuthNotification(context: Context, title: String, message: String) {
        initChannels(context)
        if (!hasNotificationPermission(context)) return

        try {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(context, CHANNEL_SYSTEM_ID)
                .setSmallIcon(R.drawable.ic_stat_news)
                .setContentTitle(title)
                .setContentText(message)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()

            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            notificationManager?.notify(NOTIFICATION_ID_AUTH, notification)
        } catch (e: Exception) {
            Log.w("NotificationHelper", "Auth notification skipped: ${e.message}")
        }
    }

    /**
     * Displays a high-priority app update notification. Tapping the notification launches
     * MainActivity directly into AppUpdateDialog and automatically starts downloading/installing the APK.
     */
    fun showAppUpdateNotification(
        context: Context,
        title: String,
        message: String,
        versionLabel: String = "",
        autoStartInstallOnTap: Boolean = true
    ): Boolean {
        initChannels(context)
        if (!hasNotificationPermission(context)) {
            Log.i("NotificationHelper", "POST_NOTIFICATIONS not yet granted for app update alert")
            return false
        }

        return try {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_OPEN_APP_UPDATE, true)
                putExtra(EXTRA_AUTO_START_UPDATE, autoStartInstallOnTap)
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                NOTIFICATION_ID_APP_UPDATE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val resolvedTitle = title.ifBlank {
                if (versionLabel.isNotBlank()) "🚀 CityVoice $versionLabel Update Ready" else "🚀 New CityVoice Update Available"
            }
            val resolvedBody = message.ifBlank {
                "Tap here to download and install the latest CityVoice APK update automatically."
            }

            val notification = NotificationCompat.Builder(context, CHANNEL_SYSTEM_ID)
                .setSmallIcon(R.drawable.ic_stat_news)
                .setContentTitle(resolvedTitle)
                .setContentText(resolvedBody)
                .setStyle(NotificationCompat.BigTextStyle().bigText(resolvedBody))
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .addAction(
                    R.drawable.ic_stat_news,
                    "Update APK Now",
                    pendingIntent
                )
                .build()

            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            if (notificationManager != null) {
                notificationManager.notify(NOTIFICATION_ID_APP_UPDATE, notification)
                true
            } else {
                false
            }
        } catch (e: Exception) {
            Log.w("NotificationHelper", "Failed to show app update notification: ${e.message}")
            false
        }
    }

    fun cancelAppUpdateNotification(context: Context) {
        try {
            val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            notificationManager?.cancel(NOTIFICATION_ID_APP_UPDATE)
        } catch (_: Exception) {}
    }
}
