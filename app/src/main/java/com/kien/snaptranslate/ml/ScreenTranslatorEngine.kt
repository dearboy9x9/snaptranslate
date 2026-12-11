package com.kien.snaptranslate.ml

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.graphics.ColorUtils
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.kien.snaptranslate.data.TranslatePrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

data class OcrBlock(
    val boundingBox: Rect,
    val text: String
)

data class TranslatedBlock(
    val boundingBox: Rect,
    val originalText: String,
    val translatedText: String,
    val backgroundColor: Int,
    val textColor: Int
)

enum class TranslationEngineMode {
    GEMINI_AI,
    OFFLINE_MLKIT
}

data class HybridTranslationOutcome(
    val blocks: List<TranslatedBlock>,
    val mode: TranslationEngineMode,
    val missingOfflineModels: Boolean = false
)

/**
 * Hybrid translation engine:
 * - Always runs ML Kit Chinese OCR 100% offline on device (never uploads images).
 * - Uses Gemini 2.5 Flash-Lite JSON batch translation when enabled + API Key + network available (5s timeout).
 * - Automatically falls back to offline ML Kit Translate on timeout, error, offline state, or disabled AI mode.
 * - Supports CNY (¥/￥/元) -> VNĐ price conversion in both Gemini AI and Offline modes.
 */
class ScreenTranslatorEngine {

    private val recognizer: TextRecognizer = TextRecognition.getClient(
        ChineseTextRecognizerOptions.Builder().build()
    )

    private val geminiClient = GeminiTranslatorClient()
    private val translators = mutableMapOf<String, Translator>()

    private fun getOrCreateTranslator(targetLanguage: String): Translator {
        return synchronized(translators) {
            translators.getOrPut(targetLanguage) {
                val options = TranslatorOptions.Builder()
                    .setSourceLanguage(TranslateLanguage.CHINESE)
                    .setTargetLanguage(targetLanguage)
                    .build()
                Translation.getClient(options)
            }
        }
    }

    /**
     * Runs ML Kit Chinese OCR offline on the software Bitmap and returns blocks containing
     * Chinese characters or CNY price tags (e.g. ¥199).
     */
    suspend fun recognizeChineseBlocks(bitmap: Bitmap): List<OcrBlock> = withContext(Dispatchers.Default) {
        if (bitmap.isRecycled) return@withContext emptyList()
        val image = InputImage.fromBitmap(bitmap, 0)
        val result = recognizer.process(image).await()

        val blocks = ArrayList<OcrBlock>(result.textBlocks.size)
        for (block in result.textBlocks) {
            val box = block.boundingBox ?: continue
            val normalized = normalizeChineseText(block.text)
            if (normalized.isNotBlank() &&
                (containsChinese(normalized) || PriceConverter.containsCnyPrice(normalized))
            ) {
                blocks.add(OcrBlock(Rect(box), normalized))
            }
        }
        blocks
    }

    /**
     * Hybrid translation entrypoint: attempts Gemini AI batch translation first (when configured),
     * then automatically falls back to ML Kit Offline Translate on any failure/timeout.
     */
    suspend fun translateHybrid(
        context: Context,
        bitmap: Bitmap,
        ocrBlocks: List<OcrBlock>,
        targetLanguage: String
    ): HybridTranslationOutcome = withContext(Dispatchers.Default) {
        if (bitmap.isRecycled || ocrBlocks.isEmpty()) {
            return@withContext HybridTranslationOutcome(
                blocks = emptyList(),
                mode = TranslationEngineMode.OFFLINE_MLKIT
            )
        }

        val geminiEnabled = TranslatePrefs.isGeminiEnabled(context)
        val apiKey = TranslatePrefs.getGeminiApiKey(context)
        val convertPrices = TranslatePrefs.isPriceConversionEnabled(context) &&
            targetLanguage == TranslateLanguage.VIETNAMESE
        val cnyRate = TranslatePrefs.getCnyToVndRate(context)

        // 1. Try Gemini AI if user enabled AI mode, provided API key, and device has network
        if (geminiEnabled && apiKey.isNotBlank() && hasInternetConnection(context)) {
            try {
                val translatedMap = geminiClient.translateBatch(
                    apiKey = apiKey,
                    ocrBlocks = ocrBlocks,
                    targetLanguage = targetLanguage,
                    convertPricesToVnd = convertPrices,
                    cnyToVndRate = cnyRate
                )
                val renderedBlocks = ocrBlocks.mapIndexed { index, block ->
                    val aiText = translatedMap[index]?.takeIf { it.isNotBlank() } ?: block.text
                    val finalText = if (convertPrices) {
                        PriceConverter.annotateVndPrices(aiText, cnyRate)
                    } else {
                        aiText
                    }
                    buildTranslatedBlock(bitmap, block, finalText)
                }
                return@withContext HybridTranslationOutcome(
                    blocks = renderedBlocks,
                    mode = TranslationEngineMode.GEMINI_AI
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Auto-fallback silently to Offline ML Kit below
            }
        }

        // 2. Offline ML Kit Translate fallback
        if (!ModelManagerHelper.isPairDownloaded(targetLanguage)) {
            return@withContext HybridTranslationOutcome(
                blocks = emptyList(),
                mode = TranslationEngineMode.OFFLINE_MLKIT,
                missingOfflineModels = true
            )
        }

        val offlineBlocks = translateBlocksOffline(
            bitmap = bitmap,
            ocrBlocks = ocrBlocks,
            targetLanguage = targetLanguage,
            convertPricesToVnd = convertPrices,
            cnyToVndRate = cnyRate
        )
        HybridTranslationOutcome(
            blocks = offlineBlocks,
            mode = TranslationEngineMode.OFFLINE_MLKIT
        )
    }

    /**
     * Translates OCR blocks using offline ML Kit Translate + optional Regex CNY->VNĐ annotation.
     */
    suspend fun translateBlocksOffline(
        bitmap: Bitmap,
        ocrBlocks: List<OcrBlock>,
        targetLanguage: String,
        convertPricesToVnd: Boolean = false,
        cnyToVndRate: Int = TranslatePrefs.DEFAULT_CNY_TO_VND_RATE
    ): List<TranslatedBlock> = withContext(Dispatchers.Default) {
        if (bitmap.isRecycled || ocrBlocks.isEmpty()) return@withContext emptyList()

        val translator = getOrCreateTranslator(targetLanguage)

        coroutineScope {
            ocrBlocks.map { block ->
                async {
                    val rawTranslated = if (containsChinese(block.text)) {
                        try {
                            translator.translate(block.text).await().trim()
                        } catch (_: Exception) {
                            block.text
                        }
                    } else {
                        block.text
                    }
                    val baseText = rawTranslated.ifBlank { block.text }
                    val finalText = if (convertPricesToVnd) {
                        PriceConverter.annotateVndPrices(baseText, cnyToVndRate)
                    } else {
                        baseText
                    }
                    buildTranslatedBlock(bitmap, block, finalText)
                }
            }.awaitAll()
        }
    }

    private fun buildTranslatedBlock(
        bitmap: Bitmap,
        block: OcrBlock,
        translatedText: String
    ): TranslatedBlock {
        val bgColor = sampleCornerBackgroundColor(bitmap, block.boundingBox)
        val textColor = pickContrastingTextColor(bgColor)
        return TranslatedBlock(
            boundingBox = block.boundingBox,
            originalText = block.text,
            translatedText = translatedText,
            backgroundColor = bgColor,
            textColor = textColor
        )
    }

    private fun hasInternetConnection(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun close() {
        try {
            recognizer.close()
        } catch (_: Exception) {
        }
        synchronized(translators) {
            translators.values.forEach { translator ->
                try {
                    translator.close()
                } catch (_: Exception) {
                }
            }
            translators.clear()
        }
    }

    companion object {
        private val DARK_TEXT_COLOR = Color.parseColor("#111111")
        private const val LIGHT_TEXT_COLOR = Color.WHITE

        fun containsChinese(text: String): Boolean {
            for (ch in text) {
                val code = ch.code
                if (code in 0x4E00..0x9FFF ||
                    code in 0x3400..0x4DBF ||
                    code in 0xF900..0xFAFF
                ) {
                    return true
                }
            }
            return false
        }

        /**
         * Collapses hard line wraps inside Chinese paragraphs so translation engines receive
         * fluent sentences instead of broken line fragments.
         */
        private fun normalizeChineseText(raw: String): String {
            val lines = raw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) return ""
            val sb = StringBuilder(raw.length)
            for (i in lines.indices) {
                val line = lines[i]
                if (i > 0) {
                    val prevLast = sb.lastOrNull()
                    val currFirst = line.firstOrNull()
                    val bothAsciiWord = prevLast != null && currFirst != null &&
                        prevLast.code < 128 && currFirst.code < 128 &&
                        prevLast.isLetterOrDigit() && currFirst.isLetterOrDigit()
                    if (bothAsciiWord) {
                        sb.append(' ')
                    }
                }
                sb.append(line)
            }
            return sb.toString()
        }

        /**
         * Samples average background color from the 4 outer corners of the boundingBox.
         */
        fun sampleCornerBackgroundColor(bitmap: Bitmap, box: Rect): Int {
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
                return Color.WHITE
            }
            val maxX = bitmap.width - 1
            val maxY = bitmap.height - 1

            val left = (box.left - 2).coerceIn(0, maxX)
            val right = (box.right + 2).coerceIn(0, maxX)
            val top = (box.top - 2).coerceIn(0, maxY)
            val bottom = (box.bottom + 2).coerceIn(0, maxY)

            val corners = intArrayOf(
                bitmap.getPixel(left, top),
                bitmap.getPixel(right, top),
                bitmap.getPixel(left, bottom),
                bitmap.getPixel(right, bottom)
            )

            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (pixel in corners) {
                rSum += Color.red(pixel)
                gSum += Color.green(pixel)
                bSum += Color.blue(pixel)
            }
            return Color.rgb(rSum / 4, gSum / 4, bSum / 4)
        }

        /**
         * Computes relative luminance and chooses black or white text for maximum contrast.
         */
        fun pickContrastingTextColor(backgroundColor: Int): Int {
            val luminance = ColorUtils.calculateLuminance(backgroundColor)
            return if (luminance > 0.45) DARK_TEXT_COLOR else LIGHT_TEXT_COLOR
        }
    }
}
