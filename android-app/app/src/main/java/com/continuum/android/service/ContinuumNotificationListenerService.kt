package com.continuum.android.service

import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Base64
import com.continuum.android.ContinuumApplication
import com.continuum.android.protocol.NotificationItem
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap

class ContinuumNotificationListenerService : NotificationListenerService() {
    companion object {
        @Volatile
        var instance: ContinuumNotificationListenerService? = null
            private set

        private val replyActions = ConcurrentHashMap<String, Notification.Action>()
        private val iconCache = ConcurrentHashMap<String, String>()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        val controller = ContinuumApplication.getController(applicationContext)
        controller.refreshCapabilities()
        syncAllActiveNotifications()
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
        ContinuumApplication.getController(applicationContext).refreshCapabilities()
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName == packageName) return
        val item = convertSbn(sbn) ?: return
        ContinuumApplication.getController(applicationContext).onNotificationPosted(item)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        replyActions.remove(sbn.key)
        if (sbn.packageName == packageName) return
        ContinuumApplication.getController(applicationContext).onNotificationRemoved(sbn.key)
    }

    fun syncAllActiveNotifications() {
        val list = runCatching { activeNotifications }.getOrNull() ?: return
        val items = list
            .filter { it.packageName != packageName }
            .mapNotNull { convertSbn(it) }
            .sortedByDescending { it.timestamp }
            .take(80)
        ContinuumApplication.getController(applicationContext).onNotificationsSynced(items)
    }

    fun replyToNotification(key: String, replyText: String): Pair<Boolean, String?> {
        val action = replyActions[key] ?: return false to "No reply action available for this notification."
        val remoteInputs = action.remoteInputs
        if (remoteInputs.isNullOrEmpty() || action.actionIntent == null) {
            return false to "This app does not expose inline reply."
        }
        return runCatching {
            val intent = Intent()
            val results = Bundle()
            for (input in remoteInputs) {
                results.putCharSequence(input.resultKey, replyText)
            }
            RemoteInput.addResultsToIntent(remoteInputs, intent, results)
            action.actionIntent.send(this, 0, intent)
            true to null
        }.getOrElse { err ->
            false to (err.message ?: "Failed to deliver inline reply")
        }
    }

    fun dismissNotificationByKey(key: String): Boolean {
        replyActions.remove(key)
        return runCatching {
            cancelNotification(key)
            true
        }.getOrDefault(false)
    }

    private fun convertSbn(sbn: StatusBarNotification): NotificationItem? {
        val notification = sbn.notification ?: return null
        val extras = notification.extras ?: Bundle.EMPTY

        val isGroupSummary = (notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        if (isGroupSummary) return null

        val title = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?: ""
        val text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            ?: ""
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()

        if (title.isBlank() && text.isBlank()) return null

        val replyAction = findReplyAction(notification)
        if (replyAction != null) {
            replyActions[sbn.key] = replyAction
        } else {
            replyActions.remove(sbn.key)
        }

        val appName = runCatching {
            val info = packageManager.getApplicationInfo(sbn.packageName, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(sbn.packageName.substringAfterLast('.'))

        val isOngoing = (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0 || !sbn.isClearable
        val iconB64 = loadAppIconBase64(sbn.packageName)

        return NotificationItem(
            key = sbn.key,
            packageName = sbn.packageName,
            appName = appName,
            title = title,
            text = text,
            subText = subText,
            timestamp = sbn.postTime,
            canReply = replyAction != null,
            replyLabel = replyAction?.title?.toString(),
            iconBase64 = iconB64,
            category = notification.category,
            isOngoing = isOngoing
        )
    }

    private fun findReplyAction(notification: Notification): Notification.Action? {
        val actions = notification.actions ?: return null
        return actions.firstOrNull { action ->
            val inputs = action.remoteInputs
            !inputs.isNullOrEmpty() && action.actionIntent != null &&
                inputs.any { it.allowFreeFormInput }
        }
    }

    private fun loadAppIconBase64(packageName: String): String? {
        iconCache[packageName]?.let { return it }
        val encoded = runCatching {
            val drawable = packageManager.getApplicationIcon(packageName)
            val bmp = drawableToBitmap(drawable, 48)
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 85, out)
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }.getOrNull() ?: return null
        if (iconCache.size < 64) {
            iconCache[packageName] = encoded
        }
        return encoded
    }

    private fun drawableToBitmap(drawable: Drawable, sizePx: Int): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            return Bitmap.createScaledBitmap(drawable.bitmap, sizePx, sizePx, true)
        }
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap
    }
}
