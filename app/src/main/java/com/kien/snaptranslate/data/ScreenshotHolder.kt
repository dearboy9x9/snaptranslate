package com.kien.snaptranslate.data

import android.graphics.Bitmap

/**
 * In-memory Singleton holding the captured screen software Bitmap.
 * Images are strictly kept in RAM and never written to storage or MediaStore.
 */
object ScreenshotHolder {

    @Volatile
    private var screenshotBitmap: Bitmap? = null

    @Synchronized
    fun set(bitmap: Bitmap?) {
        val previous = screenshotBitmap
        if (previous != null && previous !== bitmap && !previous.isRecycled) {
            previous.recycle()
        }
        screenshotBitmap = bitmap
    }

    @Synchronized
    fun get(): Bitmap? {
        val current = screenshotBitmap
        return if (current != null && !current.isRecycled) current else null
    }

    @Synchronized
    fun clear() {
        val current = screenshotBitmap
        screenshotBitmap = null
        if (current != null && !current.isRecycled) {
            current.recycle()
        }
    }
}
