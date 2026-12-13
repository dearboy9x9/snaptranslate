package com.kien.snaptranslate.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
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
import com.kien.snaptranslate.data.TranslatePrefs
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Persistent "Consent once, translate all session" MediaProjection ForegroundService (Android 14–17).
 *
 * Key Android 14–17 guarantees:
 * - Calls startForeground(..., FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) before getMediaProjection().
 * - Keeps ONE MediaProjection, ONE ImageReader (RGBA_8888, maxImages=2), and ONE VirtualDisplay alive
 *   for the whole session (never recreating them on the same projection token).
 * - While idle, drains incoming frames via acquireLatestImage()?.close() for near-zero CPU usage.
 * - On demand (requestCapture()):
 *   1. Waits captureDelayMs (default 600ms, configurable 300–1000ms) for Control Center blur to finish.
 *   2. Explicitly flushes any stale Control Center blur frame via acquireLatestImage()?.close().
 *   3. Waits an extra 80ms to capture a fresh post-flush frame (or arms pendingCapture with 1.5s timeout).
 * - Auto-shuts down cleanly after 5 minutes (configurable: 2/5/10 min) of inactivity, when the user taps
 *   "Tắt ngay" on the notification, or when Android revokes MediaProjection via Callback.onStop().
 */
class ScreenCaptureService : Service() {

    private enum class CapturePhase {
        IDLE,
        WAITING_DISMISS,    // Waiting captureDelayMs while Control Center blur animates away
        POST_FLUSH_WAIT,    // 80ms fresh window strictly after flushing old buffered frames
        PENDING_NEXT_FRAME  // Waiting up to 1.5s for next rendered frame if none arrived in 80ms
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val isShuttingDown = AtomicBoolean(false)

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private var captureWidth: Int = 0
    private var captureHeight: Int = 0

    // Accessed strictly on captureHandler thread to eliminate race conditions:
    private var capturePhase: CapturePhase = CapturePhase.IDLE
    private var postFlushImage: Image? = null
    private var staticFallbackImage: Image? = null

    private var flushStepRunnable: Runnable? = null
    private var postFlushGrabRunnable: Runnable? = null
    private var pendingFrameTimeoutRunnable: Runnable? = null
    private var idleAutoStopRunnable: Runnable? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            mainHandler.post {
                stopSession(toastMessage = null)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Handle "Tắt ngay" notification action immediately
        if (intent?.action == ACTION_STOP_SESSION) {
            stopSession(toastMessage = getString(R.string.msg_session_stopped_manual))
            return START_NOT_STICKY
        }

        // Mandatory on Android 14–17: call startForeground(FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        // BEFORE invoking MediaProjectionManager.getMediaProjection().
        ensureNotificationChannel()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildSessionNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        )

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val resultData = intent?.let {
            IntentCompat.getParcelableExtra(it, EXTRA_RESULT_DATA, Intent::class.java)
        }

        if (resultCode != Activity.RESULT_OK || resultData == null) {
            stopSession(toastMessage = null)
            return START_NOT_STICKY
        }

        // Tear down any previous session cleanly before binding the new projection token
        releaseCaptureResourcesOnly()
        isShuttingDown.set(false)

        if (!initializePersistentSession(resultCode, resultData)) {
            showFailureToast()
            stopSession(toastMessage = null)
            return START_NOT_STICKY
        }

        activeInstance = this
        isSessionActive = true
        resetIdleAutoStopTimer()

        // Capture the first screenshot after the configured delay + buffer flush
        requestCaptureInternal()

        return START_NOT_STICKY
    }

    private fun initializePersistentSession(resultCode: Int, resultData: Intent): Boolean {
        val projectionManager = getSystemService(MediaProjectionManager::class.java)
        val projection = try {
            projectionManager?.getMediaProjection(resultCode, resultData)
        } catch (_: Throwable) {
            null
        } ?: return false

        mediaProjection = projection

        // Mandatory on Android 14+ BEFORE createVirtualDisplay()
        projection.registerCallback(projectionCallback, mainHandler)

        val windowManager = getSystemService(WindowManager::class.java)
        val bounds = windowManager.maximumWindowMetrics.bounds
        val width = bounds.width()
        val height = bounds.height()
        val densityDpi = resources.displayMetrics.densityDpi

        if (width <= 0 || height <= 0) {
            return false
        }
        captureWidth = width
        captureHeight = height

        val thread = HandlerThread("SnapTranslateCapture").apply { start() }
        val bgHandler = Handler(thread.looper)
        captureThread = thread
        captureHandler = bgHandler

        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader = reader

        reader.setOnImageAvailableListener({ r ->
            if (isShuttingDown.get()) {
                safeDrainImage(r)
                return@setOnImageAvailableListener
            }

            when (capturePhase) {
                CapturePhase.IDLE -> {
                    // Idle mode: drain immediately to prevent buffer stalls with ~0% CPU usage
                    safeDrainImage(r)
                }
                CapturePhase.WAITING_DISMISS -> {
                    // Keep only the single newest image as a last-resort static-screen fallback
                    // (always closing the previous one first so ImageReader never stalls).
                    // It will ONLY be used if zero frames arrive after the flush + pending wait.
                    clearStaticFallbackImage()
                    staticFallbackImage = safeAcquireLatest(r)
                }
                CapturePhase.POST_FLUSH_WAIT -> {
                    // Fresh frame strictly AFTER the captureDelayMs flush: discard any pre-flush image
                    clearStaticFallbackImage()
                    clearPostFlushImage()
                    postFlushImage = safeAcquireLatest(r)
                }
                CapturePhase.PENDING_NEXT_FRAME -> {
                    // Brand-new frame arrived while waiting: discard any pre-flush image and capture
                    clearStaticFallbackImage()
                    clearPostFlushImage()
                    val freshImg = safeAcquireLatest(r) ?: return@setOnImageAvailableListener
                    capturePhase = CapturePhase.IDLE
                    cancelPendingFrameTimeout()
                    deliverCapturedImage(freshImg)
                }
            }
        }, bgHandler)

        return try {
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
            true
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * On-demand capture sequence tuned for MagicOS / Android 14–17 Control Center blur:
     * 1. Reset idle timer and wait captureDelayMs (default 600ms, configurable 300–1000ms).
     * 2. Explicitly flush stale frames in ImageReader via acquireLatestImage()?.close().
     * 3. Wait 80ms, then capture the fresh frame (or arm pendingCapture with 1.5s timeout).
     */
    fun requestCaptureInternal() {
        if (isShuttingDown.get() || !isSessionActive) return

        resetIdleAutoStopTimer()
        cancelCaptureTimers()

        val captureDelayMs = TranslatePrefs.getCaptureDelayMs(this).toLong()
        val bgHandler = captureHandler ?: return

        bgHandler.post {
            capturePhase = CapturePhase.WAITING_DISMISS
            clearPostFlushImage()
            clearStaticFallbackImage()
            imageReader?.let { safeDrainImage(it) }
        }

        // Step 1 -> Step 2: After captureDelayMs, flush stale buffered frames and wait 80ms
        val flushStep = Runnable {
            flushStepRunnable = null
            if (isShuttingDown.get()) return@Runnable
            bgHandler.post {
                flushStaleBufferAndWaitPostFlush()
            }
        }
        flushStepRunnable = flushStep
        mainHandler.postDelayed(flushStep, captureDelayMs)
    }

    private fun flushStaleBufferAndWaitPostFlush() {
        if (isShuttingDown.get()) return
        val reader = imageReader ?: return

        // Step 2: Explicitly flush any leftover Control Center blur frame in ImageReader
        safeDrainImage(reader)
        clearPostFlushImage()
        capturePhase = CapturePhase.POST_FLUSH_WAIT

        // Step 3: Wait 80ms for a clean post-flush frame before reading
        val grabStep = Runnable {
            postFlushGrabRunnable = null
            if (isShuttingDown.get()) return@Runnable
            captureHandler?.post {
                grabFreshFrameOrArmPending()
            }
        }
        postFlushGrabRunnable = grabStep
        mainHandler.postDelayed(grabStep, POST_FLUSH_WAIT_MS)
    }

    private fun grabFreshFrameOrArmPending() {
        if (isShuttingDown.get()) return
        val reader = imageReader ?: return

        // 1. Try grabbing a brand-new frame right now
        val freshNow = safeAcquireLatest(reader)
        if (freshNow != null) {
            capturePhase = CapturePhase.IDLE
            clearPostFlushImage()
            clearStaticFallbackImage()
            deliverCapturedImage(freshNow)
            return
        }

        // 2. Otherwise use a fresh frame captured during the 80ms post-flush window
        val postFlush = postFlushImage
        if (postFlush != null) {
            postFlushImage = null
            capturePhase = CapturePhase.IDLE
            clearStaticFallbackImage()
            deliverCapturedImage(postFlush)
            return
        }

        // 3. No frame arrived in the 80ms window (screen may be static):
        //    Arm PENDING_NEXT_FRAME with a safety timeout (1.5s if no fallback, or 350ms if static
        //    fallback image from the end of captureDelayMs is available so static pages stay snappy).
        capturePhase = CapturePhase.PENDING_NEXT_FRAME
        val waitMs = if (staticFallbackImage != null) {
            STATIC_FALLBACK_WAIT_MS
        } else {
            PENDING_FRAME_TIMEOUT_MS
        }

        val timeout = Runnable {
            pendingFrameTimeoutRunnable = null
            captureHandler?.post {
                if (capturePhase == CapturePhase.PENDING_NEXT_FRAME) {
                    capturePhase = CapturePhase.IDLE
                    val fallback = staticFallbackImage
                    staticFallbackImage = null
                    if (fallback != null) {
                        deliverCapturedImage(fallback)
                    } else {
                        mainHandler.post { showFailureToast() }
                    }
                }
            }
        }
        pendingFrameTimeoutRunnable = timeout
        mainHandler.postDelayed(timeout, waitMs)
    }

    private fun deliverCapturedImage(image: Image) {
        val bitmap = try {
            imageToBitmap(image, captureWidth, captureHeight)
        } catch (_: Throwable) {
            null
        } finally {
            try {
                image.close()
            } catch (_: Exception) {
            }
        }

        mainHandler.post {
            if (isShuttingDown.get()) {
                bitmap?.recycle()
                return@post
            }
            if (bitmap == null) {
                showFailureToast()
                return@post
            }

            // Store solely in RAM singleton (never persisted to storage/MediaStore)
            ScreenshotHolder.set(bitmap)

            // Reset auto-shutdown countdown on every successful capture
            resetIdleAutoStopTimer()

            val overlayIntent = Intent(this, TranslateOverlayActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
            }
            startActivity(overlayIntent)
        }
    }

    private fun imageToBitmap(image: Image, width: Int, height: Int): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer ?: return null
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        if (pixelStride <= 0 || width <= 0 || height <= 0) return null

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

    private fun resetIdleAutoStopTimer() {
        idleAutoStopRunnable?.let { mainHandler.removeCallbacks(it) }
        val minutes = TranslatePrefs.getCaptureTimeoutMinutes(this)
        val delayMs = minutes * 60_000L

        val runnable = Runnable {
            idleAutoStopRunnable = null
            stopSession(
                toastMessage = getString(R.string.msg_session_auto_stopped_fmt, minutes)
            )
        }
        idleAutoStopRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun refreshNotificationForNewTimeout() {
        if (isShuttingDown.get() || !isSessionActive) return
        resetIdleAutoStopTimer()
        val manager = getSystemService(NotificationManager::class.java) ?: return
        try {
            manager.notify(NOTIFICATION_ID, buildSessionNotification())
        } catch (_: Exception) {
        }
    }

    /**
     * Fully releases MediaProjection, VirtualDisplay, ImageReader, clears RAM bitmap,
     * removes the foreground notification, and stops the service.
     */
    fun stopSession(toastMessage: String?) {
        if (!isShuttingDown.compareAndSet(false, true)) return

        isSessionActive = false
        if (activeInstance === this) {
            activeInstance = null
        }

        idleAutoStopRunnable?.let { mainHandler.removeCallbacks(it) }
        idleAutoStopRunnable = null
        cancelCaptureTimers()

        releaseCaptureResourcesOnly()
        ScreenshotHolder.clear()

        if (!toastMessage.isNullOrBlank()) {
            Toast.makeText(applicationContext, toastMessage, Toast.LENGTH_SHORT).show()
        }

        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
        stopSelf()
    }

    private fun releaseCaptureResourcesOnly() {
        val bgHandler = captureHandler
        val readerToClose = imageReader
        val displayToRelease = virtualDisplay
        val projectionToStop = mediaProjection
        val threadToQuit = captureThread

        imageReader = null
        virtualDisplay = null
        mediaProjection = null
        captureThread = null
        captureHandler = null

        val cleanupMedia = {
            capturePhase = CapturePhase.IDLE
            clearPostFlushImage()
            clearStaticFallbackImage()
            readerToClose?.let { r ->
                try {
                    r.setOnImageAvailableListener(null, null)
                } catch (_: Exception) {
                }
                try {
                    r.close()
                } catch (_: Exception) {
                }
            }
            displayToRelease?.let { d ->
                try {
                    d.release()
                } catch (_: Exception) {
                }
            }
            projectionToStop?.let { p ->
                try {
                    p.unregisterCallback(projectionCallback)
                } catch (_: Exception) {
                }
                try {
                    p.stop()
                } catch (_: Exception) {
                }
            }
            threadToQuit?.let { t ->
                try {
                    t.quitSafely()
                } catch (_: Exception) {
                }
            }
        }

        if (bgHandler != null && threadToQuit != null && threadToQuit.isAlive) {
            bgHandler.post { cleanupMedia() }
        } else {
            cleanupMedia()
        }
    }

    private fun clearPostFlushImage() {
        try {
            postFlushImage?.close()
        } catch (_: Exception) {
        }
        postFlushImage = null
    }

    private fun clearStaticFallbackImage() {
        try {
            staticFallbackImage?.close()
        } catch (_: Exception) {
        }
        staticFallbackImage = null
    }

    private fun safeAcquireLatest(reader: ImageReader): Image? = try {
        reader.acquireLatestImage()
    } catch (_: Throwable) {
        null
    }

    private fun safeDrainImage(reader: ImageReader) {
        try {
            reader.acquireLatestImage()?.close()
        } catch (_: Throwable) {
        }
    }

    private fun cancelCaptureTimers() {
        flushStepRunnable?.let { mainHandler.removeCallbacks(it) }
        flushStepRunnable = null
        postFlushGrabRunnable?.let { mainHandler.removeCallbacks(it) }
        postFlushGrabRunnable = null
        cancelPendingFrameTimeout()
    }

    private fun cancelPendingFrameTimeout() {
        pendingFrameTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingFrameTimeoutRunnable = null
    }

    override fun onDestroy() {
        isSessionActive = false
        if (activeInstance === this) {
            activeInstance = null
        }
        idleAutoStopRunnable?.let { mainHandler.removeCallbacks(it) }
        idleAutoStopRunnable = null
        cancelCaptureTimers()
        releaseCaptureResourcesOnly()
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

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

    private fun buildSessionNotification(): Notification {
        val minutes = TranslatePrefs.getCaptureTimeoutMinutes(this)
        val stopIntent = Intent(this, ScreenCaptureService::class.java).apply {
            action = ACTION_STOP_SESSION
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            REQUEST_CODE_STOP_ACTION,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_translate)
            .setContentTitle(getString(R.string.capture_notif_title))
            .setContentText(getString(R.string.capture_notif_text_fmt, minutes))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setSilent(true)
            .addAction(
                0,
                getString(R.string.action_stop_session_now),
                stopPendingIntent
            )
            .build()
    }

    private fun showFailureToast() {
        Toast.makeText(applicationContext, R.string.msg_screenshot_failed, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val CHANNEL_ID = "snap_translate_capture"
        private const val NOTIFICATION_ID = 4001
        private const val REQUEST_CODE_STOP_ACTION = 4002
        private const val VIRTUAL_DISPLAY_NAME = "SnapTranslateCapture"
        private const val POST_FLUSH_WAIT_MS = 80L
        private const val STATIC_FALLBACK_WAIT_MS = 350L
        private const val PENDING_FRAME_TIMEOUT_MS = 1500L

        private const val EXTRA_RESULT_CODE = "extra_result_code"
        private const val EXTRA_RESULT_DATA = "extra_result_data"
        const val ACTION_STOP_SESSION = "com.kien.snaptranslate.action.STOP_CAPTURE_SESSION"

        @Volatile
        var isSessionActive: Boolean = false
            private set

        @Volatile
        private var activeInstance: ScreenCaptureService? = null

        /**
         * Triggers an instant 1-tap capture if a MediaProjection session is currently active.
         * Returns true if dispatched, false if consent needs to be requested via CaptureRequestActivity.
         */
        fun requestCapture(): Boolean {
            val service = activeInstance ?: return false
            if (!isSessionActive) return false
            service.requestCaptureInternal()
            return true
        }

        /**
         * Updates the active session's notification and idle countdown immediately when the user
         * changes the auto-shutdown timeout in MainActivity.
         */
        fun onTimeoutPreferenceChanged() {
            activeInstance?.refreshNotificationForNewTimeout()
        }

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
