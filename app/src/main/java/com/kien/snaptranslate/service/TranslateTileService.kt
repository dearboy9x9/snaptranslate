package com.kien.snaptranslate.service

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.google.mlkit.nl.translate.TranslateLanguage
import com.kien.snaptranslate.R
import com.kien.snaptranslate.TrampolineActivity
import com.kien.snaptranslate.data.TranslatePrefs

/**
 * Quick Settings Tile placed in Control Center.
 * - Reflects live Accessibility status via Tile.STATE_ACTIVE / Tile.STATE_INACTIVE.
 * - If Accessibility is OFF when clicked: collapses Control Center and opens Accessibility Settings
 *   directly with a brief Vietnamese prompt.
 * - If Accessibility is ON: collapses Control Center via startActivityAndCollapse(PendingIntent)
 *   (API 34+) and launches TrampolineActivity.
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
        val enabled = TranslateAccessibilityService.isRunning() ||
            TranslateAccessibilityService.isServiceEnabled(this)

        if (!enabled) {
            Toast.makeText(
                applicationContext,
                R.string.msg_tile_enable_accessibility,
                Toast.LENGTH_SHORT
            ).show()
            val settingsIntent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            collapseAndLaunchActivity(settingsIntent, REQUEST_CODE_ACCESSIBILITY_SETTINGS)
            return
        }

        val trampolineIntent = Intent(this, TrampolineActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
        }
        collapseAndLaunchActivity(trampolineIntent, REQUEST_CODE_TRAMPOLINE)
    }

    private fun collapseAndLaunchActivity(intent: Intent, requestCode: Int) {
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
        val enabled = TranslateAccessibilityService.isRunning() ||
            TranslateAccessibilityService.isServiceEnabled(this)

        tile.label = getString(R.string.tile_label)
        tile.state = if (enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = if (!enabled) {
            getString(R.string.tile_subtitle_disabled)
        } else {
            val defaultLang = TranslatePrefs.getDefaultTargetLanguage(this)
            if (defaultLang == TranslateLanguage.ENGLISH) {
                getString(R.string.tile_subtitle_en)
            } else {
                getString(R.string.tile_subtitle_vi)
            }
        }
        tile.updateTile()
    }

    companion object {
        private const val REQUEST_CODE_TRAMPOLINE = 1001
        private const val REQUEST_CODE_ACCESSIBILITY_SETTINGS = 1002
    }
}
