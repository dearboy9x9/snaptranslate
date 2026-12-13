package com.kien.snaptranslate.service

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.google.mlkit.nl.translate.TranslateLanguage
import com.kien.snaptranslate.CaptureRequestActivity
import com.kien.snaptranslate.R
import com.kien.snaptranslate.TrampolineActivity
import com.kien.snaptranslate.data.TranslatePrefs

/**
 * Quick Settings Tile placed in Control Center.
 * - Always displays Tile.STATE_ACTIVE.
 * - If ScreenCaptureService.isSessionActive == true: collapses Control Center via transparent
 *   TrampolineActivity and triggers instant 1-tap capture with NO permission prompt.
 * - If ScreenCaptureService.isSessionActive == false: opens CaptureRequestActivity to request
 *   MediaProjection consent once and immediately capture the first frame.
 */
class TranslateTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTileAppearance()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) {
            unlockAndRun { handleTileClick() }
        } else {
            handleTileClick()
        }
    }

    private fun handleTileClick() {
        val targetActivity = if (ScreenCaptureService.isSessionActive) {
            TrampolineActivity::class.java
        } else {
            CaptureRequestActivity::class.java
        }
        val requestCode = if (ScreenCaptureService.isSessionActive) {
            REQUEST_CODE_INSTANT_CAPTURE
        } else {
            REQUEST_CODE_CONSENT_CAPTURE
        }

        val intent = Intent(this, targetActivity).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                requestCode,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun updateTileAppearance() {
        val tile = qsTile ?: return
        tile.label = getString(R.string.tile_label)
        tile.state = Tile.STATE_ACTIVE
        val defaultLang = TranslatePrefs.getDefaultTargetLanguage(this)
        tile.subtitle = if (defaultLang == TranslateLanguage.ENGLISH) {
            getString(R.string.tile_subtitle_en)
        } else {
            getString(R.string.tile_subtitle_vi)
        }
        tile.updateTile()
    }

    companion object {
        private const val REQUEST_CODE_CONSENT_CAPTURE = 1001
        private const val REQUEST_CODE_INSTANT_CAPTURE = 1002
    }
}
