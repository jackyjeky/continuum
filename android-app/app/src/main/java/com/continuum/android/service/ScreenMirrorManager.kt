package com.continuum.android.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import com.continuum.android.protocol.MirrorFramePacket
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

class ScreenMirrorManager(
    private val context: Context,
    private val onFrame: (ByteArray) -> Unit,
    private val onStateChanged: (active: Boolean, width: Int, height: Int, fps: Int, error: String?) -> Unit
) {
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private val busy = AtomicBoolean(false)
    private var lastFrameMs = 0L

    @Volatile
    var isActive: Boolean = false
        private set

    fun start(
        mediaProjection: MediaProjection,
        maxWidth: Int = 540,
        fps: Int = 15,
        quality: Int = 65
    ) {
        stop()
        projection = mediaProjection

        val targetFps = fps.coerceIn(5, 30)
        val minIntervalMs = 1000L / targetFps
        val jpegQuality = quality.coerceIn(35, 90)

        val (screenW, screenH, densityDpi) = readDisplayMetrics()
        val boundedMaxW = maxWidth.coerceIn(320, 1080)
        val scale = (boundedMaxW.toFloat() / screenW.toFloat()).coerceAtMost(1f)
        // Even dimensions help encoders and scaling stay sharp.
        val outW = ((screenW * scale).toInt() and 1.inv()).coerceAtLeast(240)
        val outH = ((screenH * scale).toInt() and 1.inv()).coerceAtLeast(320)

        val thread = HandlerThread("continuum-mirror").apply { start() }
        val handler = Handler(thread.looper)
        captureThread = thread
        captureHandler = handler

        // Android 14/15 requirement: register MediaProjection.Callback BEFORE createVirtualDisplay.
        mediaProjection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stop()
            }
        }, handler)

        val reader = ImageReader.newInstance(outW, outH, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ r ->
            val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            try {
                val now = SystemClock.elapsedRealtime()
                if (now - lastFrameMs < minIntervalMs || !busy.compareAndSet(false, true)) {
                    return@setOnImageAvailableListener
                }
                lastFrameMs = now
                val plane = image.planes.firstOrNull() ?: return@setOnImageAvailableListener
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * outW
                val paddedW = outW + (rowPadding / pixelStride.coerceAtLeast(1))

                val fullBmp = Bitmap.createBitmap(paddedW, outH, Bitmap.Config.ARGB_8888)
                fullBmp.copyPixelsFromBuffer(buffer)
                val finalBmp = if (rowPadding > 0 && paddedW > outW) {
                    Bitmap.createBitmap(fullBmp, 0, 0, outW, outH).also {
                        fullBmp.recycle()
                    }
                } else {
                    fullBmp
                }

                val out = ByteArrayOutputStream(32 * 1024)
                finalBmp.compress(Bitmap.CompressFormat.JPEG, jpegQuality, out)
                finalBmp.recycle()

                val packet = MirrorFramePacket.encode(outW, outH, 0, out.toByteArray())
                onFrame(packet)
            } catch (_: Throwable) {
                // Skip transient frame errors while screen rotates or resizes.
            } finally {
                image.close()
                busy.set(false)
            }
        }, handler)

        virtualDisplay = mediaProjection.createVirtualDisplay(
            "ContinuumMirror",
            outW,
            outH,
            densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler
        )

        isActive = true
        onStateChanged(true, outW, outH, targetFps, null)
    }

    fun stop() {
        val wasActive = isActive
        isActive = false
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        val oldProj = projection
        projection = null
        if (oldProj != null) {
            runCatching { oldProj.stop() }
        }
        captureThread?.quitSafely()
        captureThread = null
        captureHandler = null
        busy.set(false)
        if (wasActive) {
            onStateChanged(false, 0, 0, 0, null)
        }
    }

    private fun readDisplayMetrics(): Triple<Int, Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        return Triple(
            dm.widthPixels.coerceAtLeast(1),
            dm.heightPixels.coerceAtLeast(1),
            dm.densityDpi.coerceAtLeast(120)
        )
    }
}
