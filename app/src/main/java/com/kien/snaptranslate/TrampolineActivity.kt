package com.kien.snaptranslate

import android.app.Activity
import android.os.Build
import android.os.Bundle
import com.kien.snaptranslate.assist.SnapVoiceInteractionService

/**
 * Transparent trampoline Activity invoked by TranslateTileService.
 * Finishes immediately and waits 400ms (so Control Center blur/shade completely disappears)
 * before triggering SnapVoiceInteractionService.triggerAssistScreenshot().
 */
class TrampolineActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        disableTransitions()

        // Close immediately so no window interferes with the underlying app:
        // wait 400ms after Quick Settings collapse (or 100ms for direct ACTION_ASSIST).
        val delayMs = if (intent?.action == android.content.Intent.ACTION_ASSIST) {
            DIRECT_ASSIST_DELAY_MS
        } else {
            CONTROL_CENTER_DISMISS_DELAY_MS
        }
        SnapVoiceInteractionService.scheduleAssistCapture(
            context = applicationContext,
            delayMs = delayMs
        )

        finish()
        disableExitTransitionLegacy()
    }

    private fun disableTransitions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    private fun disableExitTransitionLegacy() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        private const val CONTROL_CENTER_DISMISS_DELAY_MS = 400L
        private const val DIRECT_ASSIST_DELAY_MS = 100L
    }
}
