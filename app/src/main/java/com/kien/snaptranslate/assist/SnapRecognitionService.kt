package com.kien.snaptranslate.assist

import android.content.Intent
import android.speech.RecognitionService

/**
 * Minimal RecognitionService stub required by Android's VoiceInteractionServiceInfo
 * and RoleController (ROLE_ASSISTANT) validation on Android 14–17 so the app appears
 * in "Default digital assistant app" settings.
 */
class SnapRecognitionService : RecognitionService() {

    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        // Not used: Dịch Nhanh only uses Assist API screenshot capture.
    }

    override fun onCancel(listener: Callback?) {
        // No-op
    }

    override fun onStopListening(listener: Callback?) {
        // No-op
    }
}
