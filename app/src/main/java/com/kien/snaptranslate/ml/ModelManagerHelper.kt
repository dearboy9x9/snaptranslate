package com.kien.snaptranslate.ml

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import kotlinx.coroutines.tasks.await

data class OfflineModelStatus(
    val chineseDownloaded: Boolean,
    val vietnameseDownloaded: Boolean,
    val englishDownloaded: Boolean
) {
    val allDownloaded: Boolean
        get() = chineseDownloaded && vietnameseDownloaded && englishDownloaded
}

object ModelManagerHelper {

    private val modelManager: RemoteModelManager
        get() = RemoteModelManager.getInstance()

    private val requiredLanguages = listOf(
        TranslateLanguage.CHINESE,
        TranslateLanguage.VIETNAMESE,
        TranslateLanguage.ENGLISH
    )

    suspend fun getModelStatus(): OfflineModelStatus {
        val zh = isLanguageDownloaded(TranslateLanguage.CHINESE)
        val vi = isLanguageDownloaded(TranslateLanguage.VIETNAMESE)
        val en = isLanguageDownloaded(TranslateLanguage.ENGLISH)
        return OfflineModelStatus(
            chineseDownloaded = zh,
            vietnameseDownloaded = vi,
            englishDownloaded = en
        )
    }

    suspend fun isLanguageDownloaded(languageCode: String): Boolean {
        val model = TranslateRemoteModel.Builder(languageCode).build()
        return try {
            modelManager.isModelDownloaded(model).await()
        } catch (_: Exception) {
            false
        }
    }

    suspend fun isPairDownloaded(targetLanguage: String): Boolean {
        return isLanguageDownloaded(TranslateLanguage.CHINESE) &&
            isLanguageDownloaded(targetLanguage)
    }

    fun isWifiConnected(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    suspend fun downloadAllModelsOverWifi(
        onProgress: (completedIndex: Int, totalCount: Int, languageCode: String) -> Unit
    ) {
        val conditions = DownloadConditions.Builder()
            .requireWifi()
            .build()

        val missingLanguages = requiredLanguages.filter { !isLanguageDownloaded(it) }
        val total = missingLanguages.size
        if (total == 0) return

        missingLanguages.forEachIndexed { index, langCode ->
            onProgress(index + 1, total, langCode)
            val model = TranslateRemoteModel.Builder(langCode).build()
            modelManager.download(model, conditions).await()
        }
    }
}
