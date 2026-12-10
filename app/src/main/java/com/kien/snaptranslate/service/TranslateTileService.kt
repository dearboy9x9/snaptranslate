package com.kien.snaptranslate.service

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.google.mlkit.nl.translate.TranslateLanguage
import com.kien.snaptranslate.R
import com.kien.snaptranslate.TrampolineActivity
import com.kien.snaptranslate.data.TranslatePrefs

/**
 * Quick Settings Tile placed in Control Center.
 * Uses startActivityAndCollapse(PendingIntent) (API 34+) to collapse Control Center cleanly
 * and launch the transparent TrampolineActivity.
 */
class TranslateTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTileAppearance()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) {
            unlockAndRun { collapseAndLaunchTrampoline() }
        } else {
            collapseAndLaunchTrampoline()
        }
    }

    private fun collapseAndLaunchTrampoline() {
        val intent = Intent(this, TrampolineActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                REQUEST_CODE_TRAMPOLINE,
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
        tile.state = Tile.STATE_INACTIVE

        val enabled = TranslateAccessibilityService.isServiceEnabled(this)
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
    }
}
