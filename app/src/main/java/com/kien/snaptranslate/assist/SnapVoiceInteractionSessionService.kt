package com.kien.snaptranslate.assist

import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService

/**
 * Factory service that spawns a lightweight transparent SnapVoiceInteractionSession
 * whenever the user triggers the Digital Assistant or taps the Control Center tile.
 */
class SnapVoiceInteractionSessionService : VoiceInteractionSessionService() {

    override fun onNewSession(args: Bundle?): VoiceInteractionSession {
        return SnapVoiceInteractionSession(this)
    }
}
