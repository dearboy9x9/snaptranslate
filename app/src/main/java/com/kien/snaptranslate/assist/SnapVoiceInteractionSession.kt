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
 * onHandleScreenshot(), hands it to TranslateOverlayActivity via ScreenshotHolder,
 * and immediately closes itself without flashing any dark Assistant UI.
 */
class SnapVoiceInteractionSession(context: Context) : VoiceInteractionSession(context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var screenshotReceived = false
    private var safetyTimeoutRunnable: Runnable? = null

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

        // Ensure the session dialog window has zero background tint or dim
        window?.window?.let { dialogWindow ->
            dialogWindow.setBackgroundDrawableResource(android.R.color.transparent)
            dialogWindow.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }

        // Safety timeout in case an OEM ROM suppresses onHandleScreenshot completely
        cancelSafetyTimeout()
        val timeout = Runnable {
            if (!screenshotReceived) {
                Toast.makeText(
                    context.applicationContext,
                    R.string.msg_enable_use_screenshot,
                    Toast.LENGTH_LONG
                ).show()
                dismissSession()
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
                R.string.msg_enable_use_screenshot,
                Toast.LENGTH_LONG
            ).show()
            dismissSession()
            return
        }

        // Always copy into our own software ARGB_8888 Bitmap so hardware buffers and
        // system-owned Assist bitmaps are safely detached and readable via getPixel().
        val softwareBitmap: Bitmap? = try {
            screenshot.copy(Bitmap.Config.ARGB_8888, false)
        } catch (_: Throwable) {
            null
        }

        if (softwareBitmap == null) {
            Toast.makeText(
                context.applicationContext,
                R.string.msg_screenshot_failed,
                Toast.LENGTH_SHORT
            ).show()
            dismissSession()
            return
        }

        // Store solely in RAM singleton (never persisted to storage/MediaStore)
        ScreenshotHolder.set(softwareBitmap)

        val overlayIntent = Intent(context, TranslateOverlayActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
        }
        context.startActivity(overlayIntent)

        dismissSession()
    }

    override fun onHide() {
        cancelSafetyTimeout()
        super.onHide()
    }

    override fun onDestroy() {
        cancelSafetyTimeout()
        super.onDestroy()
    }

    private fun dismissSession() {
        cancelSafetyTimeout()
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

    companion object {
        private const val SCREENSHOT_SAFETY_TIMEOUT_MS = 2500L
    }
}
