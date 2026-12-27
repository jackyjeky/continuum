package com.continuum.android.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.continuum.android.BuildConfig
import com.continuum.android.MainActivity

/**
 * Local app notifications (chat messages, incoming transfer offers, transfer results).
 * These use standard `POST_NOTIFICATIONS` and work in both `standard` and `full` flavors.
 */
object LocalNotificationHelper {
    const val CHANNEL_PERSISTENT_ID = "continuum_persistent"
    const val CHANNEL_ALERTS_ID = "continuum_alerts"

    private const val ID_CHAT_BASE = 5100
    private const val ID_TRANSFER_BASE = 5200

    fun ensureChannels(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(CHANNEL_PERSISTENT_ID) == null) {
            val desc = if (BuildConfig.FULL_EDITION) {
                "Keeps notifications, SMS sync, photos, and transfers connected over Wi-Fi."
            } else {
                "Keeps photos, file transfers, Quick Chat, and remote control connected over Wi-Fi."
            }
            val persistent = NotificationChannel(
                CHANNEL_PERSISTENT_ID,
                "Continuum Background Link",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = desc
                setShowBadge(false)
            }
            nm.createNotificationChannel(persistent)
        }
        if (nm.getNotificationChannel(CHANNEL_ALERTS_ID) == null) {
            val alerts = NotificationChannel(
                CHANNEL_ALERTS_ID,
                "Messages & Transfers",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Alerts for incoming Quick Chat messages and file transfers from Windows."
            }
            nm.createNotificationChannel(alerts)
        }
    }

    private fun openAppIntent(context: Context, tabIndex: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("continuum_tab", tabIndex)
        }
        return PendingIntent.getActivity(
            context,
            tabIndex + 100,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun post(
        context: Context,
        notificationId: Int,
        title: String,
        body: String,
        tabIndex: Int,
        autoCancel: Boolean = true
    ) {
        if (!PermissionHelpers.hasPostNotificationsPermission(context)) return
        ensureChannels(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val notif = NotificationCompat.Builder(context, CHANNEL_ALERTS_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(autoCancel)
            .setContentIntent(openAppIntent(context, tabIndex))
            .build()
        runCatching { nm.notify(notificationId, notif) }
    }

    fun notifyIncomingChat(context: Context, senderName: String, preview: String) {
        val id = ID_CHAT_BASE + (senderName.hashCode() and 0x1F)
        post(context, id, senderName, preview, tabIndex = 1)
    }

    fun notifyIncomingTransferOffer(context: Context, fileName: String, sizeLabel: String) {
        val id = ID_TRANSFER_BASE + (fileName.hashCode() and 0x1F)
        post(context, id, "Incoming file from Windows", "$fileName ($sizeLabel)", tabIndex = 2)
    }

    fun notifyTransferCompleted(context: Context, fileName: String) {
        val id = ID_TRANSFER_BASE + (fileName.hashCode() and 0x1F)
        post(context, id, "Transfer complete", fileName, tabIndex = 2)
    }

    fun notifyTransferFailed(context: Context, fileName: String, error: String?) {
        val id = ID_TRANSFER_BASE + (fileName.hashCode() and 0x1F)
        val detail = if (error.isNullOrBlank()) fileName else "$fileName — $error"
        post(context, id, "Transfer failed", detail, tabIndex = 2)
    }
}
