package com.continuum.android.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Telephony
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.continuum.android.ContinuumApplication
import com.continuum.android.MainActivity

class ContinuumForegroundService : Service() {
    companion object {
        const val CHANNEL_ID = "continuum_persistent"
        const val NOTIFICATION_ID = 4747

        const val ACTION_START = "com.continuum.android.action.START_SERVICE"
        const val ACTION_STOP = "com.continuum.android.action.STOP_SERVICE"
        const val ACTION_START_MIRROR = "com.continuum.android.action.START_MIRROR"
        const val ACTION_STOP_MIRROR = "com.continuum.android.action.STOP_MIRROR"

        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "projection_data"
        const val EXTRA_MAX_WIDTH = "max_width"
        const val EXTRA_FPS = "fps"
        const val EXTRA_QUALITY = "quality"

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            val intent = Intent(context, ContinuumForegroundService::class.java).apply {
                action = ACTION_START
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context) {
            if (!isRunning) return
            val intent = Intent(context, ContinuumForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }

        fun startMediaProjection(
            context: Context,
            resultCode: Int,
            data: Intent,
            maxWidth: Int,
            fps: Int,
            quality: Int
        ) {
            val intent = Intent(context, ContinuumForegroundService::class.java).apply {
                action = ACTION_START_MIRROR
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_DATA, data)
                putExtra(EXTRA_MAX_WIDTH, maxWidth)
                putExtra(EXTRA_FPS, fps)
                putExtra(EXTRA_QUALITY, quality)
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stopMediaProjection(context: Context) {
            if (!isRunning) return
            val intent = Intent(context, ContinuumForegroundService::class.java).apply {
                action = ACTION_STOP_MIRROR
            }
            runCatching { context.startService(intent) }
        }
    }

    private var smsObserver: ContentObserver? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        ensureChannel()
        promoteForeground(withMediaProjection = false, text = "Ready — keeping Wi-Fi link alive")
        ContinuumApplication.getController(applicationContext).ensureStartedForService()
        registerSmsObserver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val controller = ContinuumApplication.getController(applicationContext)
        when (intent?.action) {
            ACTION_STOP -> {
                controller.stopMirror()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_STOP_MIRROR -> {
                controller.stopMirror()
                promoteForeground(withMediaProjection = false, text = "Connected over local Wi-Fi")
            }

            ACTION_START_MIRROR -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_DATA)
                }
                val maxWidth = intent.getIntExtra(EXTRA_MAX_WIDTH, 540)
                val fps = intent.getIntExtra(EXTRA_FPS, 15)
                val quality = intent.getIntExtra(EXTRA_QUALITY, 65)

                if (resultCode == Activity.RESULT_OK && data != null) {
                    // Android 14/15 requires MEDIA_PROJECTION FGS type BEFORE getMediaProjection().
                    promoteForeground(withMediaProjection = true, text = "Screen mirroring active")
                    val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    val projection = runCatching { mpm.getMediaProjection(resultCode, data) }.getOrNull()
                    if (projection != null) {
                        controller.startMirrorWithProjection(projection, maxWidth, fps, quality)
                    } else {
                        promoteForeground(withMediaProjection = false, text = "Connected over local Wi-Fi")
                        controller.onMirrorPermissionDenied("Failed to create MediaProjection session.")
                    }
                } else {
                    controller.onMirrorPermissionDenied("Screen capture permission denied.")
                }
            }

            else -> {
                promoteForeground(withMediaProjection = controller.mirrorState.value.active, text = "Continuum Wi-Fi companion active")
                controller.ensureStartedForService()
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        unregisterSmsObserver()
        isRunning = false
        ContinuumApplication.getController(applicationContext).refreshCapabilities()
        super.onDestroy()
    }

    private fun promoteForeground(withMediaProjection: Boolean, text: String) {
        val notification = buildNotification(text)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (withMediaProjection) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            }
        } else {
            0
        }
        runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
        }.onFailure {
            runCatching { startForeground(NOTIFICATION_ID, notification) }
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Continuum Background Link",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps notifications, SMS sync, photos, and transfers connected over Wi-Fi."
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(statusText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, ContinuumForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Continuum")
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openIntent)
            .addAction(0, "Open", openIntent)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    private fun registerSmsObserver() {
        if (!PermissionHelpers.hasSmsPermissions(this)) return
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                super.onChange(selfChange)
                ContinuumApplication.getController(applicationContext).syncSmsThreads()
            }
        }
        runCatching {
            contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, observer)
            smsObserver = observer
        }
    }

    private fun unregisterSmsObserver() {
        smsObserver?.let { obs -> runCatching { contentResolver.unregisterContentObserver(obs) } }
        smsObserver = null
    }
}
