package com.kien.snaptranslate.data

import android.content.Context
import com.google.mlkit.nl.translate.TranslateLanguage

object TranslatePrefs {

    private const val PREFS_NAME = "snap_translate_prefs"
    private const val KEY_DEFAULT_TARGET_LANG = "default_target_lang"
    private const val KEY_GEMINI_ENABLED = "gemini_enabled"
    private const val KEY_GEMINI_API_KEY = "gemini_api_key"
    private const val KEY_PRICE_CONVERSION_ENABLED = "price_conversion_enabled"
    private const val KEY_CNY_TO_VND_RATE = "cny_to_vnd_rate"
    private const val KEY_LAST_AI_ERROR = "last_ai_error"
    private const val KEY_CAPTURE_TIMEOUT_MINUTES = "capture_timeout_minutes"
    private const val KEY_CAPTURE_DELAY_MS = "capture_delay_ms"

    const val DEFAULT_CNY_TO_VND_RATE = 4000
    const val DEFAULT_CAPTURE_TIMEOUT_MINUTES = 5
    const val DEFAULT_CAPTURE_DELAY_MS = 600
    const val MIN_CAPTURE_DELAY_MS = 300
    const val MAX_CAPTURE_DELAY_MS = 1000

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * Strips leading/trailing spaces, accidental line breaks, and whitespace from pasted API keys.
     */
    fun sanitizeApiKey(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        return raw.trim().filterNot { it.isWhitespace() }
    }

    fun getDefaultTargetLanguage(context: Context): String {
        val saved = prefs(context).getString(KEY_DEFAULT_TARGET_LANG, TranslateLanguage.VIETNAMESE)
        return if (saved == TranslateLanguage.ENGLISH) {
            TranslateLanguage.ENGLISH
        } else {
            TranslateLanguage.VIETNAMESE
        }
    }

    fun setDefaultTargetLanguage(context: Context, languageCode: String) {
        val normalized = if (languageCode == TranslateLanguage.ENGLISH) {
            TranslateLanguage.ENGLISH
        } else {
            TranslateLanguage.VIETNAMESE
        }
        prefs(context).edit()
            .putString(KEY_DEFAULT_TARGET_LANG, normalized)
            .apply()
    }

    fun isGeminiEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_GEMINI_ENABLED, true)

    fun setGeminiEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit()
            .putBoolean(KEY_GEMINI_ENABLED, enabled)
            .apply()
    }

    fun getGeminiApiKey(context: Context): String =
        sanitizeApiKey(prefs(context).getString(KEY_GEMINI_API_KEY, ""))

    fun setGeminiApiKey(context: Context, apiKey: String) {
        prefs(context).edit()
            .putString(KEY_GEMINI_API_KEY, sanitizeApiKey(apiKey))
            .apply()
    }

    fun isPriceConversionEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PRICE_CONVERSION_ENABLED, true)

    fun setPriceConversionEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit()
            .putBoolean(KEY_PRICE_CONVERSION_ENABLED, enabled)
            .apply()
    }

    fun getCnyToVndRate(context: Context): Int {
        val saved = prefs(context).getInt(KEY_CNY_TO_VND_RATE, DEFAULT_CNY_TO_VND_RATE)
        return if (saved > 0) saved else DEFAULT_CNY_TO_VND_RATE
    }

    fun setCnyToVndRate(context: Context, rate: Int) {
        val validRate = if (rate > 0) rate else DEFAULT_CNY_TO_VND_RATE
        prefs(context).edit()
            .putInt(KEY_CNY_TO_VND_RATE, validRate)
            .apply()
    }

    /**
     * Idle auto-shutdown timeout for the persistent MediaProjection session: 2, 5 (default), or 10 minutes.
     */
    fun getCaptureTimeoutMinutes(context: Context): Int {
        val saved = prefs(context).getInt(
            KEY_CAPTURE_TIMEOUT_MINUTES,
            DEFAULT_CAPTURE_TIMEOUT_MINUTES
        )
        return if (saved in setOf(2, 5, 10)) saved else DEFAULT_CAPTURE_TIMEOUT_MINUTES
    }

    fun setCaptureTimeoutMinutes(context: Context, minutes: Int) {
        val valid = if (minutes in setOf(2, 5, 10)) minutes else DEFAULT_CAPTURE_TIMEOUT_MINUTES
        prefs(context).edit()
            .putInt(KEY_CAPTURE_TIMEOUT_MINUTES, valid)
            .apply()
    }

    /**
     * Delay (ms) after collapsing Control Center before flushing old buffered frames and capturing.
     * Range: 300..1000 ms (50ms step), default: 600 ms.
     */
    fun getCaptureDelayMs(context: Context): Int {
        val saved = prefs(context).getInt(KEY_CAPTURE_DELAY_MS, DEFAULT_CAPTURE_DELAY_MS)
        return saved.coerceIn(MIN_CAPTURE_DELAY_MS, MAX_CAPTURE_DELAY_MS)
    }

    fun setCaptureDelayMs(context: Context, delayMs: Int) {
        val clamped = delayMs.coerceIn(MIN_CAPTURE_DELAY_MS, MAX_CAPTURE_DELAY_MS)
        prefs(context).edit()
            .putInt(KEY_CAPTURE_DELAY_MS, clamped)
            .apply()
    }

    fun getLastAiError(context: Context): String =
        prefs(context).getString(KEY_LAST_AI_ERROR, "")?.trim().orEmpty()

    fun setLastAiError(context: Context, detail: String) {
        prefs(context).edit()
            .putString(KEY_LAST_AI_ERROR, detail.trim())
            .apply()
    }

    fun clearLastAiError(context: Context) {
        prefs(context).edit()
            .remove(KEY_LAST_AI_ERROR)
            .apply()
    }
}
