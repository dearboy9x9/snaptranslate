package com.kien.snaptranslate.service

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import com.kien.snaptranslate.MainActivity
import com.kien.snaptranslate.R
import com.kien.snaptranslate.TranslateOverlayActivity
import com.kien.snaptranslate.data.ScreenshotHolder

/**
 * AccessibilityService responsible solely for capturing the screen straight into RAM
 * via takeScreenshot() without writing any image file to storage or MediaStore.
 */
class TranslateAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Not used: this service only takes screenshots on explicit user action.
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) {
            instance = null
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    fun captureScreen() {
        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshotResult: ScreenshotResult) {
                    val hardwareBuffer = screenshotResult.hardwareBuffer
                    val colorSpace = screenshotResult.colorSpace

                    // Convert HardwareBuffer -> hardware Bitmap -> software ARGB_8888 Bitmap,
                    // then immediately close hardwareBuffer to prevent native memory leaks.
                    val softwareBitmap: Bitmap? = try {
                        val hwBitmap = Bitmap.wrapHardwareBuffer(hardwareBuffer, colorSpace)
                        try {
                            hwBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                        } finally {
                            hwBitmap?.recycle()
                        }
                    } catch (_: Throwable) {
                        null
                    } finally {
                        hardwareBuffer.close()
                    }

                    if (softwareBitmap == null) {
                        Toast.makeText(
                            this@TranslateAccessibilityService,
                            R.string.msg_screenshot_failed,
                            Toast.LENGTH_SHORT
                        ).show()
                        return
                    }

                    // Store solely in RAM singleton (never persisted to storage/MediaStore).
                    ScreenshotHolder.set(softwareBitmap)

                    val overlayIntent = Intent(
                        this@TranslateAccessibilityService,
                        TranslateOverlayActivity::class.java
                    ).apply {
                        addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_NO_ANIMATION or
                                Intent.FLAG_ACTIVITY_CLEAR_TOP
                        )
                    }
                    startActivity(overlayIntent)
                }

                override fun onFailure(errorCode: Int) {
                    val messageRes = if (errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                        R.string.msg_screenshot_throttled
                    } else {
                        R.string.msg_screenshot_failed
                    }
                    Toast.makeText(
                        this@TranslateAccessibilityService,
                        messageRes,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )
    }

    companion object {
        @Volatile
        private var instance: TranslateAccessibilityService? = null

        private val mainHandler = Handler(Looper.getMainLooper())
        private var pendingCaptureRunnable: Runnable? = null

        fun isRunning(): Boolean = instance != null

        fun isServiceEnabled(context: Context): Boolean {
            if (instance != null) return true
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false

            val component = ComponentName(context, TranslateAccessibilityService::class.java)
            val fullName = component.flattenToString()
            val shortName = component.flattenToShortString()
            return enabledServices.split(':').any { entry ->
                entry.equals(fullName, ignoreCase = true) ||
                    entry.equals(shortName, ignoreCase = true)
            }
        }

        /**
         * Waits for Control Center blur/collapse animation to finish (400ms),
         * then triggers screen capture via the active AccessibilityService.
         */
        fun scheduleCapture(context: Context, delayMs: Long = 400L) {
            val appContext = context.applicationContext
            pendingCaptureRunnable?.let { mainHandler.removeCallbacks(it) }

            val runnable = Runnable {
                pendingCaptureRunnable = null
                val service = instance
                if (service != null) {
                    service.captureScreen()
                } else {
                    Toast.makeText(
                        appContext,
                        R.string.msg_enable_accessibility_first,
                        Toast.LENGTH_LONG
                    ).show()
                    val setupIntent = Intent(appContext, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    }
                    appContext.startActivity(setupIntent)
                }
            }

            pendingCaptureRunnable = runnable
            mainHandler.postDelayed(runnable, delayMs)
        }
    }
}
