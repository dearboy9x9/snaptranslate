package com.kien.snaptranslate.data

import android.content.Context
import com.google.mlkit.nl.translate.TranslateLanguage

object TranslatePrefs {

    private const val PREFS_NAME = "snap_translate_prefs"
    private const val KEY_DEFAULT_TARGET_LANG = "default_target_lang"

    fun getDefaultTargetLanguage(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_DEFAULT_TARGET_LANG, TranslateLanguage.VIETNAMESE)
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
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DEFAULT_TARGET_LANG, normalized)
            .apply()
    }
}
