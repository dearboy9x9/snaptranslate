package com.kien.snaptranslate.ml

import java.util.Locale
import kotlin.math.roundToLong

/**
 * Detects Chinese Yuan (¥, ￥, 元) price expressions and appends compact VNĐ estimates
 * (e.g., ¥199 (~796k), ¥1200 (~4.8tr)) for both Offline fallback and safety post-processing.
 */
object PriceConverter {

    // Matches ¥199, ￥89.5, ¥1,200, ¥ 259.90
    private val PREFIX_SYMBOL_REGEX = Regex(
        """([¥￥])\s*(\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))?"""
    )

    // Matches 199元, 89.5 元, or ML Kit translated variants like "199 nhân dân tệ", "89.5 NDT", "199 tệ", "199 yuan"
    private val SUFFIX_UNIT_REGEX = Regex(
        """(?i)(\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d{1,2}))?\s*(?:元|nhân dân tệ|ndt|cny|rmb|tệ|yuan)(?!\p{L})"""
    )

    // Quick detector used during OCR filtering so standalone price blocks like "¥199" are kept
    private val DETECT_PRICE_REGEX = Regex(
        """(?:[¥￥]\s*\d)|(?:\d\s*元)"""
    )

    private val ALREADY_ANNOTATED_LOOKAHEAD = Regex("""^\s*\(~""")

    fun containsCnyPrice(text: String): Boolean = DETECT_PRICE_REGEX.containsMatchIn(text)

    /**
     * Appends compact VNĐ annotations next to detected CNY prices unless already annotated.
     */
    fun annotateVndPrices(text: String, rate: Int): String {
        if (text.isBlank() || rate <= 0) return text
        var result = annotateWithRegex(text, PREFIX_SYMBOL_REGEX, numGroup = 2, decGroup = 3, rate = rate)
        result = annotateWithRegex(result, SUFFIX_UNIT_REGEX, numGroup = 1, decGroup = 2, rate = rate)
        return result
    }

    private fun annotateWithRegex(
        input: String,
        regex: Regex,
        numGroup: Int,
        decGroup: Int,
        rate: Int
    ): String {
        val matches = regex.findAll(input).toList()
        if (matches.isEmpty()) return input

        val sb = StringBuilder(input.length + matches.size * 12)
        var lastIndex = 0
        for (match in matches) {
            sb.append(input, lastIndex, match.range.last + 1)
            val tail = input.substring(match.range.last + 1)
            if (!ALREADY_ANNOTATED_LOOKAHEAD.containsMatchIn(tail)) {
                val intPart = match.groups[numGroup]?.value?.replace(",", "")
                val decPart = match.groups[decGroup]?.value
                val numericStr = if (decPart != null) "$intPart.$decPart" else intPart
                val cnyValue = numericStr?.toDoubleOrNull()
                if (cnyValue != null && cnyValue > 0.0) {
                    val vnd = cnyValue * rate.toDouble()
                    sb.append(" (~").append(formatVndCompact(vnd)).append(")")
                }
            }
            lastIndex = match.range.last + 1
        }
        sb.append(input, lastIndex, input.length)
        return sb.toString()
    }

    /**
     * Formats VNĐ amount compactly to fit inside UI bounding boxes:
     * - >= 1,000,000 -> "4.8tr", "1.25tr", "2tr"
     * - >= 1,000 -> "796k", "12.5k"
     * - < 1,000 -> "500đ"
     */
    fun formatVndCompact(vndAmount: Double): String {
        return when {
            vndAmount >= 1_000_000.0 -> {
                val millions = vndAmount / 1_000_000.0
                val rounded = ((millions * 100.0).roundToLong()) / 100.0
                "${trimDecimal(rounded)}tr"
            }
            vndAmount >= 1_000.0 -> {
                val thousands = vndAmount / 1_000.0
                if (thousands >= 100.0) {
                    "${thousands.roundToLong()}k"
                } else {
                    val rounded = ((thousands * 10.0).roundToLong()) / 10.0
                    "${trimDecimal(rounded)}k"
                }
            }
            else -> "${vndAmount.roundToLong()}đ"
        }
    }

    private fun trimDecimal(value: Double): String {
        val formatted = String.format(Locale.US, "%.2f", value)
        return formatted.trimEnd('0').trimEnd('.')
    }
}
