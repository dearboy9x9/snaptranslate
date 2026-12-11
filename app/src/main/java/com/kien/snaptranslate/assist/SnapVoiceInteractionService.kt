package com.kien.snaptranslate.assist

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.quicksettings.TileService
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.widget.Toast
import com.kien.snaptranslate.R
import com.kien.snaptranslate.service.TranslateTileService
import java.lang.ref.WeakReference

/**
 * Digital Assistant service (Assist API, similar to Circle to Search).
 * Replaces AccessibilityService completely so banking apps never conflict and zero background
 * event polling occurs.
 */
class SnapVoiceInteractionService : VoiceInteractionService() {

    override fun onReady() {
        super.onReady()
        instanceRef = WeakReference(this)
        requestTileRefresh(this)
        notifyStateChanged()
    }

    override fun onShutdown() {
        if (instanceRef?.get() === this) {
            instanceRef = null
        }
        requestTileRefresh(this)
        notifyStateChanged()
        super.onShutdown()
    }

    /**
     * Requests a screenshot directly from Android's Assist framework without Accessibility permission.
     */
    fun triggerAssistScreenshot() {
        showSession(Bundle(), VoiceInteractionSession.SHOW_WITH_SCREENSHOT)
    }

    companion object {
        @Volatile
        private var instanceRef: WeakReference<SnapVoiceInteractionService>? = null

        @Volatile
        var onStateChangedListener: (() -> Unit)? = null

        private val mainHandler = Handler(Looper.getMainLooper())
        private var pendingAssistRunnable: Runnable? = null

        fun isReady(): Boolean = instanceRef?.get() != null

        fun isActiveAssistant(context: Context): Boolean {
            if (isReady()) return true
            return try {
                isActiveService(
                    context,
                    ComponentName(context, SnapVoiceInteractionService::class.java)
                )
            } catch (_: Exception) {
                false
            }
        }

        /**
         * Triggers Assist screenshot capture directly if this service is ready.
         */
        fun triggerAssistScreenshot(): Boolean {
            val service = instanceRef?.get() ?: return false
            service.triggerAssistScreenshot()
            return true
        }

        /**
         * Waits for Control Center blur/collapse animation to finish (400ms),
         * then requests a screenshot via Assist API.
         */
        fun scheduleAssistCapture(context: Context, delayMs: Long = 400L) {
            val appContext = context.applicationContext
            pendingAssistRunnable?.let { mainHandler.removeCallbacks(it) }

            val runnable = Runnable {
                pendingAssistRunnable = null
                if (!triggerAssistScreenshot()) {
                    Toast.makeText(
                        appContext,
                        R.string.msg_tile_enable_assistant,
                        Toast.LENGTH_LONG
                    ).show()
                    openAssistantSettings(appContext)
                }
            }

            pendingAssistRunnable = runnable
            mainHandler.postDelayed(runnable, delayMs)
        }

        fun buildAssistantSettingsIntent(context: Context): Intent {
            val primary = Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            return if (primary.resolveActivity(context.packageManager) != null) {
                primary
            } else {
                Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
            }
        }

        fun openAssistantSettings(context: Context) {
            try {
                context.startActivity(buildAssistantSettingsIntent(context))
            } catch (_: ActivityNotFoundException) {
                val fallback = Intent(Settings.ACTION_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallback)
            }
        }

        private fun notifyStateChanged() {
            mainHandler.post {
                onStateChangedListener?.invoke()
            }
        }

        fun requestTileRefresh(context: Context) {
            try {
                TileService.requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, TranslateTileService::class.java)
                )
            } catch (_: Exception) {
            }
        }
    }
}
