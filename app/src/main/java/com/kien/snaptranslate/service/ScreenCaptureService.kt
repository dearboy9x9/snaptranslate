package com.kien.snaptranslate.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat
import com.kien.snaptranslate.R
import com.kien.snaptranslate.TranslateOverlayActivity
import com.kien.snaptranslate.data.ScreenshotHolder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ultra-fast single-frame MediaProjection ForegroundService (Android 14–17 compliant).
 * 1. Immediately enters foreground with FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION before calling getMediaProjection().
 * 2. Waits 350ms for the system permission dialog to fade away completely.
 * 3. Registers mandatory MediaProjection.Callback(), captures 1 RGBA_8888 frame into RAM (ScreenshotHolder),
 *    trims rowPadding, launches TranslateOverlayActivity, and releases/stops itself immediately.
 */
class ScreenCaptureService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val frameCaptured = AtomicBoolean(false)
    private val isStopping = AtomicBoolean(false)

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private var startCaptureRunnable: Runnable? = null
    private var safetyTimeoutRunnable: Runnable? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            if (!frameCaptured.get()) {
                mainHandler.post { stopAndCleanup() }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Mandatory on Android 14–17: call startForeground(FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        // BEFORE invoking MediaProjectionManager.getMediaProjection().
        ensureNotificationChannel()
        val notification = buildCaptureNotification()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        )

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val resultData = intent?.let {
            IntentCompat.getParcelableExtra(it, EXTRA_RESULT_DATA, Intent::class.java)
        }

        if (resultCode != Activity.RESULT_OK || resultData == null) {
            stopAndCleanup()
            return START_NOT_STICKY
        }

        frameCaptured.set(false)
        isStopping.set(false)

        // Wait 350ms for the system MediaProjection consent dialog animation to completely vanish
        startCaptureRunnable?.let { mainHandler.removeCallbacks(it) }
        val delayedStart = Runnable {
            startCaptureRunnable = null
            beginSingleFrameCapture(resultCode, resultData)
        }
        startCaptureRunnable = delayedStart
        mainHandler.postDelayed(delayedStart, DIALOG_DISMISS_DELAY_MS)

        return START_NOT_STICKY
    }

    private fun beginSingleFrameCapture(resultCode: Int, resultData: Intent) {
        if (isStopping.get()) return

        val projectionManager = getSystemService(MediaProjectionManager::class.java)
        val projection = try {
            projectionManager?.getMediaProjection(resultCode, resultData)
        } catch (_: Throwable) {
            null
        }

        if (projection == null) {
            showFailureToast()
            stopAndCleanup()
            return
        }
        mediaProjection = projection

        // Mandatory on Android 14+ BEFORE createVirtualDisplay()
        projection.registerCallback(projectionCallback, mainHandler)

        val windowManager = getSystemService(WindowManager::class.java)
        val bounds = windowManager.maximumWindowMetrics.bounds
        val width = bounds.width()
        val height = bounds.height()
        val densityDpi = resources.displayMetrics.densityDpi

        if (width <= 0 || height <= 0) {
            showFailureToast()
            stopAndCleanup()
            return
        }

        val thread = HandlerThread("SnapTranslateCapture").apply { start() }
        val bgHandler = Handler(thread.looper)
        captureThread = thread
        captureHandler = bgHandler

        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader = reader

        reader.setOnImageAvailableListener({ r ->
            if (frameCaptured.get() || isStopping.get()) return@setOnImageAvailableListener
            val image = try {
                r.acquireLatestImage()
            } catch (_: Throwable) {
                null
            } ?: return@setOnImageAvailableListener

            if (!frameCaptured.compareAndSet(false, true)) {
                try {
                    image.close()
                } catch (_: Exception) {
                }
                return@setOnImageAvailableListener
            }

            val bitmap = try {
                imageToBitmap(image, width, height)
            } catch (_: Throwable) {
                null
            } finally {
                try {
                    image.close()
                } catch (_: Exception) {
                }
            }

            mainHandler.post {
                onFirstFrameReady(bitmap)
            }
        }, bgHandler)

        try {
            virtualDisplay = projection.createVirtualDisplay(
                VIRTUAL_DISPLAY_NAME,
                width,
                height,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                bgHandler
            )
        } catch (_: Throwable) {
            showFailureToast()
            stopAndCleanup()
            return
        }

        // Safety timeout: never leave the foreground service running if no frame arrives
        val timeout = Runnable {
            if (!frameCaptured.get()) {
                showFailureToast()
                stopAndCleanup()
            }
        }
        safetyTimeoutRunnable = timeout
        mainHandler.postDelayed(timeout, CAPTURE_SAFETY_TIMEOUT_MS)
    }

    private fun imageToBitmap(image: Image, width: Int, height: Int): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer ?: return null
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        if (pixelStride <= 0) return null

        val rowPadding = rowStride - pixelStride * width
        val paddedWidth = width + rowPadding / pixelStride

        val rawBitmap = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
        rawBitmap.copyPixelsFromBuffer(buffer)

        return if (paddedWidth == width) {
            rawBitmap
        } else {
            val cropped = Bitmap.createBitmap(rawBitmap, 0, 0, width, height)
            rawBitmap.recycle()
            cropped
        }
    }

    private fun onFirstFrameReady(bitmap: Bitmap?) {
        // Release MediaProjection & VirtualDisplay immediately after capturing the 1st frame
        releaseCaptureResources()

        if (bitmap == null) {
            showFailureToast()
            stopServiceNow()
            return
        }

        // Store solely in RAM singleton (never persisted to storage/MediaStore)
        ScreenshotHolder.set(bitmap)

        // Launch TranslateOverlayActivity immediately while service is still in foreground (BAL-safe)
        val overlayIntent = Intent(this, TranslateOverlayActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
        }
        startActivity(overlayIntent)

        // Remove notification and destroy service immediately (zero background battery usage)
        stopServiceNow()
    }

    private fun stopAndCleanup() {
        releaseCaptureResources()
        stopServiceNow()
    }

    private fun releaseCaptureResources() {
        isStopping.set(true)
        startCaptureRunnable?.let { mainHandler.removeCallbacks(it) }
        startCaptureRunnable = null
        safetyTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        safetyTimeoutRunnable = null

        imageReader?.let { reader ->
            try {
                reader.setOnImageAvailableListener(null, null)
            } catch (_: Exception) {
            }
            try {
                reader.close()
            } catch (_: Exception) {
            }
        }
        imageReader = null

        virtualDisplay?.let { display ->
            try {
                display.release()
            } catch (_: Exception) {
            }
        }
        virtualDisplay = null

        mediaProjection?.let { projection ->
            try {
                projection.unregisterCallback(projectionCallback)
            } catch (_: Exception) {
            }
            try {
                projection.stop()
            } catch (_: Exception) {
            }
        }
        mediaProjection = null

        captureThread?.let { thread ->
            try {
                thread.quitSafely()
            } catch (_: Exception) {
            }
        }
        captureThread = null
        captureHandler = null
    }

    private fun stopServiceNow() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
        stopSelf()
    }

    override fun onDestroy() {
        releaseCaptureResources()
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val existing = manager.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.capture_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.capture_channel_desc)
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildCaptureNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_translate)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.capture_notif_text))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    private fun showFailureToast() {
        Toast.makeText(applicationContext, R.string.msg_screenshot_failed, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val CHANNEL_ID = "snap_translate_capture"
        private const val NOTIFICATION_ID = 4001
        private const val VIRTUAL_DISPLAY_NAME = "SnapTranslateCapture"
        private const val DIALOG_DISMISS_DELAY_MS = 350L
        private const val CAPTURE_SAFETY_TIMEOUT_MS = 4000L

        private const val EXTRA_RESULT_CODE = "extra_result_code"
        private const val EXTRA_RESULT_DATA = "extra_result_data"

        fun createStartIntent(
            context: Context,
            resultCode: Int,
            resultData: Intent
        ): Intent = Intent(context, ScreenCaptureService::class.java).apply {
            putExtra(EXTRA_RESULT_CODE, resultCode)
            putExtra(EXTRA_RESULT_DATA, resultData)
        }
    }
}
