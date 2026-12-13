package com.kien.snaptranslate

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import com.kien.snaptranslate.service.ScreenCaptureService

/**
 * Transparent zero-animation Activity invoked by TranslateTileService when a MediaProjection
 * session is already active. Collapses Control Center cleanly, finishes immediately, and
 * triggers an instant 1-tap capture on ScreenCaptureService (or falls back to CaptureRequestActivity
 * if the session was revoked).
 */
class TrampolineActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        disableTransitions()

        val triggered = ScreenCaptureService.requestCapture()
        if (!triggered) {
            val consentIntent = Intent(this, CaptureRequestActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
            }
            startActivity(consentIntent)
        }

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
}
