package com.kien.snaptranslate.assist

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionSession
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import com.kien.snaptranslate.R
import com.kien.snaptranslate.TranslateOverlayActivity
import com.kien.snaptranslate.data.ScreenshotHolder

/**
 * Transparent Assistant session that receives the screen Bitmap straight into RAM via
 * onHandleScreenshot(), launches TranslateOverlayActivity via the privileged
 * startAssistantActivity() API (bypassing Android 14–17 BAL restrictions), and safely
 * dismisses itself after 150ms without ever freezing the screen.
 */
class SnapVoiceInteractionSession(context: Context) : VoiceInteractionSession(context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var screenshotReceived = false
    private var safetyTimeoutRunnable: Runnable? = null
    private var delayedDismissRunnable: Runnable? = null

    override fun onCreate() {
        super.onCreate()
        setTheme(R.style.Theme_SnapTranslate_Transparent)
    }

    override fun onCreateContentView(): View {
        // Zero-size transparent View to prevent any black screen flash during Assist invocation
        return View(context).apply {
            layoutParams = ViewGroup.LayoutParams(0, 0)
            background = null
            setWillNotDraw(true)
        }
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        screenshotReceived = false
        cancelDelayedDismiss()

        // Keep session window completely transparent and non-blocking so screen never feels frozen
        window?.window?.let { dialogWindow ->
            dialogWindow.setBackgroundDrawableResource(android.R.color.transparent)
            dialogWindow.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            dialogWindow.addFlags(
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            )
        }

        // 2-second safety guard: if onHandleScreenshot never arrives, notify user and close cleanly
        cancelSafetyTimeout()
        val timeout = Runnable {
            if (!screenshotReceived) {
                Toast.makeText(
                    context.applicationContext,
                    R.string.msg_screenshot_timeout_error,
                    Toast.LENGTH_LONG
                ).show()
                dismissSessionNow()
            }
        }
        safetyTimeoutRunnable = timeout
        mainHandler.postDelayed(timeout, SCREENSHOT_SAFETY_TIMEOUT_MS)
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        screenshotReceived = true
        cancelSafetyTimeout()

        if (screenshot == null || screenshot.isRecycled) {
            Toast.makeText(
                context.applicationContext,
                R.string.msg_screenshot_timeout_error,
                Toast.LENGTH_LONG
            ).show()
            dismissSessionNow()
            return
        }

        // Safely copy into a software ARGB_8888 Bitmap (fallback to original screenshot if copy returns null)
        val safeBitmap: Bitmap = try {
            screenshot.copy(Bitmap.Config.ARGB_8888, false) ?: screenshot
        } catch (_: Throwable) {
            screenshot
        }

        // Store solely in RAM singleton (never persisted to storage/MediaStore)
        ScreenshotHolder.set(safeBitmap)

        val overlayIntent = Intent(context, TranslateOverlayActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
        }

        // Use privileged startAssistantActivity() to bypass Android 14–17 Background Activity Launch (BAL)
        try {
            startAssistantActivity(overlayIntent)
        } catch (_: Throwable) {
            try {
                context.startActivity(overlayIntent)
            } catch (_: Throwable) {
            }
        }

        // Wait 150ms before hide()+finish() so TranslateOverlayActivity completes launch cleanly
        cancelDelayedDismiss()
        val dismiss = Runnable {
            delayedDismissRunnable = null
            dismissSessionNow()
        }
        delayedDismissRunnable = dismiss
        mainHandler.postDelayed(dismiss, POST_LAUNCH_DISMISS_DELAY_MS)
    }

    override fun onHide() {
        cancelSafetyTimeout()
        super.onHide()
    }

    override fun onDestroy() {
        cancelSafetyTimeout()
        cancelDelayedDismiss()
        super.onDestroy()
    }

    private fun dismissSessionNow() {
        cancelSafetyTimeout()
        cancelDelayedDismiss()
        try {
            hide()
        } catch (_: Exception) {
        }
        try {
            finish()
        } catch (_: Exception) {
        }
    }

    private fun cancelSafetyTimeout() {
        safetyTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        safetyTimeoutRunnable = null
    }

    private fun cancelDelayedDismiss() {
        delayedDismissRunnable?.let { mainHandler.removeCallbacks(it) }
        delayedDismissRunnable = null
    }

    companion object {
        private const val SCREENSHOT_SAFETY_TIMEOUT_MS = 2000L
        private const val POST_LAUNCH_DISMISS_DELAY_MS = 150L
    }
}
