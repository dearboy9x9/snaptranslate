package com.kien.snaptranslate.ml

import com.google.mlkit.nl.translate.TranslateLanguage
import com.kien.snaptranslate.data.TranslatePrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * Structured error thrown by GeminiTranslatorClient so UI and SharedPreferences always record
 * the exact HTTP status code, server message, and user-facing short fallback reason.
 */
class GeminiApiException(
    val httpCode: Int?,
    val serverMessage: String,
    val shortBannerReason: String,
    val detailedError: String,
    cause: Throwable? = null
) : Exception(detailedError, cause)

data class GeminiBatchResult(
    val translations: Map<Int, String>,
    val modelUsed: String,
    val elapsedMs: Long
)

/**
 * REST client for Gemini structured JSON batch translation.
 * - connectTimeout = 10s, readTimeout = 15s (handles dense Taobao screens smoothly)
 * - Auto-sanitizes API keys (.trim() + strips stray newlines/spaces)
 * - Automatically retries once with gemini-2.5-flash if gemini-2.5-flash-lite returns HTTP 404
 * - Safely strips markdown fences and slices from first '[' to last ']' before JSON parsing
 */
class GeminiTranslatorClient {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    /**
     * Translates all OCR blocks in a single lightweight JSON batch call.
     * Automatically falls back from gemini-2.5-flash-lite to gemini-2.5-flash on HTTP 404.
     */
    suspend fun translateBatch(
        apiKey: String,
        ocrBlocks: List<OcrBlock>,
        targetLanguage: String,
        convertPricesToVnd: Boolean,
        cnyToVndRate: Int
    ): GeminiBatchResult = withContext(Dispatchers.IO) {
        val cleanKey = TranslatePrefs.sanitizeApiKey(apiKey)
        if (cleanKey.isEmpty()) {
            throw GeminiApiException(
                httpCode = null,
                serverMessage = "API Key trống",
                shortBannerReason = "Offline (Chưa nhập Gemini API Key)",
                detailedError = "Chưa nhập Gemini API Key"
            )
        }
        if (ocrBlocks.isEmpty()) {
            return@withContext GeminiBatchResult(emptyMap(), PRIMARY_MODEL, 0L)
        }

        val inputArray = JSONArray()
        ocrBlocks.forEachIndexed { index, block ->
            inputArray.put(
                JSONObject()
                    .put("id", index)
                    .put("t", block.text)
            )
        }

        val systemPrompt = buildSystemInstruction(
            targetLanguage = targetLanguage,
            convertPricesToVnd = convertPricesToVnd,
            cnyToVndRate = cnyToVndRate
        )
        val payloadString = buildRequestJson(
            systemPrompt = systemPrompt,
            userJsonText = inputArray.toString()
        ).toString()

        val startTime = System.currentTimeMillis()
        try {
            val map = executeModelCall(PRIMARY_MODEL, cleanKey, payloadString)
            GeminiBatchResult(
                translations = map,
                modelUsed = PRIMARY_MODEL,
                elapsedMs = System.currentTimeMillis() - startTime
            )
        } catch (primaryErr: GeminiApiException) {
            // Auto-retry once with gemini-2.5-flash if primary model returns HTTP 404
            if (primaryErr.httpCode == 404) {
                val map = executeModelCall(FALLBACK_MODEL, cleanKey, payloadString)
                GeminiBatchResult(
                    translations = map,
                    modelUsed = FALLBACK_MODEL,
                    elapsedMs = System.currentTimeMillis() - startTime
                )
            } else {
                throw primaryErr
            }
        }
    }

    /**
     * Sends a lightweight test translation ("4U空拍 包邮 ¥199") for the MainActivity "Test Key" button.
     */
    suspend fun testConnection(
        apiKey: String,
        targetLanguage: String,
        convertPricesToVnd: Boolean,
        cnyToVndRate: Int
    ): GeminiBatchResult {
        val sampleBlock = OcrBlock(
            boundingBox = android.graphics.Rect(0, 0, 100, 40),
            text = TEST_SAMPLE_TEXT
        )
        return translateBatch(
            apiKey = apiKey,
            ocrBlocks = listOf(sampleBlock),
            targetLanguage = targetLanguage,
            convertPricesToVnd = convertPricesToVnd,
            cnyToVndRate = cnyToVndRate
        )
    }

    private fun executeModelCall(
        modelName: String,
        cleanKey: String,
        payloadString: String
    ): Map<Int, String> {
        val url = "$BASE_ENDPOINT/$modelName:generateContent"
        val request = Request.Builder()
            .url(url)
            .addHeader("x-goog-api-key", cleanKey)
            .addHeader("Content-Type", "application/json; charset=utf-8")
            .post(payloadString.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val rawBody: String
        val statusCode: Int
        try {
            client.newCall(request).execute().use { response ->
                statusCode = response.code
                rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw buildHttpException(statusCode, rawBody, modelName)
                }
            }
        } catch (e: GeminiApiException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw GeminiApiException(
                httpCode = null,
                serverMessage = e.message ?: "Timeout",
                shortBannerReason = "Offline (Quá thời gian chờ ${READ_TIMEOUT_SECONDS}s)",
                detailedError = "Quá thời gian chờ (${READ_TIMEOUT_SECONDS}s): ${e.message ?: "Timeout"}",
                cause = e
            )
        } catch (e: UnknownHostException) {
            throw GeminiApiException(
                httpCode = null,
                serverMessage = e.message ?: "Không phân giải được máy chủ",
                shortBannerReason = "Offline (Không có kết nối mạng)",
                detailedError = "Lỗi mạng (UnknownHost): ${e.message ?: "Không kết nối được tới Gemini"}",
                cause = e
            )
        } catch (e: ConnectException) {
            throw GeminiApiException(
                httpCode = null,
                serverMessage = e.message ?: "Kết nối bị từ chối",
                shortBannerReason = "Offline (Lỗi kết nối mạng)",
                detailedError = "Lỗi kết nối mạng: ${e.message ?: "ConnectException"}",
                cause = e
            )
        } catch (e: IOException) {
            val detail = e.message ?: e.javaClass.simpleName
            throw GeminiApiException(
                httpCode = null,
                serverMessage = detail,
                shortBannerReason = "Offline (Lỗi mạng: ${detail.take(45)})",
                detailedError = "Lỗi mạng ($detail)",
                cause = e
            )
        }

        return try {
            parseResponseJson(rawBody)
        } catch (e: GeminiApiException) {
            throw e
        } catch (e: Exception) {
            val msg = e.message ?: e.javaClass.simpleName
            throw GeminiApiException(
                httpCode = statusCode,
                serverMessage = msg,
                shortBannerReason = "Offline (Lỗi JSON: ${msg.take(45)})",
                detailedError = "Lỗi phân tích JSON ($modelName): $msg",
                cause = e
            )
        }
    }

    private fun buildHttpException(
        code: Int,
        rawBody: String,
        modelName: String
    ): GeminiApiException {
        val serverMsg = extractServerErrorMessage(rawBody)
        val shortReason = when (code) {
            400 -> {
                if (serverMsg.contains("API key", ignoreCase = true) ||
                    serverMsg.contains("API_KEY", ignoreCase = true)
                ) {
                    "Offline (Lỗi HTTP 400: API Key không hợp lệ)"
                } else {
                    "Offline (Lỗi HTTP 400: ${serverMsg.take(45)})"
                }
            }
            401, 403 -> "Offline (Lỗi HTTP $code: API Key bị từ chối)"
            404 -> "Offline (Lỗi HTTP 404: Không tìm thấy model $modelName)"
            429 -> "Offline (Lỗi HTTP 429: Quá giới hạn lượt)"
            in 500..599 -> "Offline (Lỗi HTTP $code: Máy chủ Gemini quá tải)"
            else -> "Offline (Lỗi HTTP $code: ${serverMsg.take(40)})"
        }

        return GeminiApiException(
            httpCode = code,
            serverMessage = serverMsg,
            shortBannerReason = shortReason,
            detailedError = "[HTTP $code · $modelName] $serverMsg"
        )
    }

    private fun extractServerErrorMessage(rawBody: String): String {
        if (rawBody.isBlank()) return "Phản hồi rỗng từ máy chủ"
        return try {
            val root = JSONObject(rawBody)
            val errObj = root.optJSONObject("error")
            val message = errObj?.optString("message")?.trim().orEmpty()
            val status = errObj?.optString("status")?.trim().orEmpty()
            when {
                message.isNotEmpty() && status.isNotEmpty() -> "$status: $message"
                message.isNotEmpty() -> message
                else -> rawBody.take(220)
            }
        } catch (_: Exception) {
            rawBody.take(220)
        }
    }

    private fun buildRequestJson(systemPrompt: String, userJsonText: String): JSONObject {
        val itemProps = JSONObject()
            .put("id", JSONObject().put("type", "INTEGER"))
            .put("tr", JSONObject().put("type", "STRING"))

        val responseSchema = JSONObject()
            .put("type", "ARRAY")
            .put(
                "items",
                JSONObject()
                    .put("type", "OBJECT")
                    .put("properties", itemProps)
                    .put("required", JSONArray().put("id").put("tr"))
            )

        val generationConfig = JSONObject()
            .put("temperature", 0.1)
            .put("responseMimeType", "application/json")
            .put("responseSchema", responseSchema)

        val systemInstruction = JSONObject().put(
            "parts",
            JSONArray().put(JSONObject().put("text", systemPrompt))
        )

        val userContent = JSONObject()
            .put("role", "user")
            .put(
                "parts",
                JSONArray().put(JSONObject().put("text", userJsonText))
            )

        return JSONObject()
            .put("systemInstruction", systemInstruction)
            .put("contents", JSONArray().put(userContent))
            .put("generationConfig", generationConfig)
    }

    private fun parseResponseJson(rawBody: String): Map<Int, String> {
        val root = JSONObject(rawBody)

        // Check for promptFeedback block reason if candidates are absent
        val candidates = root.optJSONArray("candidates")
        if (candidates == null || candidates.length() == 0) {
            val blockReason = root.optJSONObject("promptFeedback")
                ?.optString("blockReason")
                ?.takeIf { it.isNotBlank() }
            val msg = if (blockReason != null) {
                "Nội dung bị chặn ($blockReason)"
            } else {
                "Không có candidates trong phản hồi"
            }
            throw JSONException(msg)
        }

        val firstCandidate = candidates.getJSONObject(0)
        val parts = firstCandidate.optJSONObject("content")?.optJSONArray("parts")
            ?: throw JSONException(
                "Thiếu content.parts (finishReason=${firstCandidate.optString("finishReason", "UNKNOWN")})"
            )

        // Skip internal reasoning/thought parts (e.g., on gemini-2.5-flash)
        val textBuilder = StringBuilder()
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            if (part.optBoolean("thought", false)) continue
            textBuilder.append(part.optString("text").orEmpty())
        }

        val extractedArrayJson = extractJsonArraySlice(textBuilder.toString())
        val resultArray = JSONArray(extractedArrayJson)
        val map = HashMap<Int, String>(resultArray.length())

        for (i in 0 until resultArray.length()) {
            val item = resultArray.optJSONObject(i) ?: continue
            val parsedId = when {
                !item.has("id") -> null
                else -> item.optString("id").trim().toIntOrNull()
            }
            val translated = item.optString("tr").trim()
            if (parsedId != null && translated.isNotEmpty()) {
                map[parsedId] = translated
            }
        }

        if (map.isEmpty()) {
            throw JSONException("Mảng JSON dịch trả về rỗng")
        }
        return map
    }

    /**
     * Strips markdown code fences (```json / ```) and extracts strictly from the first '['
     * to the last ']' so stray prose or formatting never breaks JSONArray parsing.
     */
    private fun extractJsonArraySlice(raw: String): String {
        var cleaned = raw.trim()
        // Remove opening ```json or ``` and closing ```
        cleaned = cleaned
            .replace(Regex("""^```(?:json)?\s*""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*```$"""), "")
            .trim()

        val firstBracket = cleaned.indexOf('[')
        val lastBracket = cleaned.lastIndexOf(']')
        if (firstBracket == -1 || lastBracket == -1 || lastBracket < firstBracket) {
            throw JSONException("Không tìm thấy mảng JSON [...] trong phản hồi: ${cleaned.take(80)}")
        }
        return cleaned.substring(firstBracket, lastBracket + 1)
    }

    private fun buildSystemInstruction(
        targetLanguage: String,
        convertPricesToVnd: Boolean,
        cnyToVndRate: Int
    ): String {
        return if (targetLanguage == TranslateLanguage.ENGLISH) {
            buildEnglishSystemInstruction()
        } else {
            buildVietnameseSystemInstruction(convertPricesToVnd, cnyToVndRate)
        }
    }

    private fun buildVietnameseSystemInstruction(
        convertPricesToVnd: Boolean,
        cnyToVndRate: Int
    ): String {
        val priceRule = if (convertPricesToVnd && cnyToVndRate > 0) {
            val ex199 = PriceConverter.formatVndCompact(199.0 * cnyToVndRate)
            val ex1200 = PriceConverter.formatVndCompact(1200.0 * cnyToVndRate)
            """
            - QUY ĐỔI GIÁ TỆ (CNY → VNĐ): Khi gặp mức giá có ký hiệu ¥, ￥ hoặc 元 (ví dụ ¥199, ￥89.5, 1200元), hãy nhân với tỷ giá 1 CNY = $cnyToVndRate VNĐ và ghi chú gọn ngay bên cạnh theo dạng (~...k) hoặc (~...tr). Ví dụ: ¥199 (~$ex199), ¥1200 (~$ex1200).
            """.trimIndent()
        } else {
            "- Giữ nguyên các con số giá tiền, không cần quy đổi sang VNĐ."
        }

        return """
            Bạn là chuyên gia dịch màn hình mua sắm & thương mại điện tử Trung Quốc sang tiếng Việt.
            Đầu vào là mảng JSON gồm các khối văn bản OCR trên cùng một màn hình: [{"id":0,"t":"..."}, ...].
            Hãy đọc toàn bộ mảng để hiểu ngữ cảnh sản phẩm rồi trả về ĐÚNG định dạng JSON: [{"id":0,"tr":"..."}, ...] (giữ nguyên mọi id, không thêm giải thích).

            QUY TẮC DỊCH:
            - Dịch ngắn gọn, súc tích để chữ nằm vừa vặn trong khung giao diện gốc, tự nhiên như người Việt mua bán hàng.
            $priceRule

            TỪ ĐIỂN THUẬT NGỮ CHUYÊN NGÀNH (ƯU TIÊN DÙNG CHÍNH XÁC):
            1. Sàn TMĐT Trung Quốc: 包邮 = Freeship; 拍下 = Đặt mua; 券后 = Giá sau mã; 现货 = Có sẵn; 预售 = Đặt trước/Order.
            2. Cầu lông: 手胶 = Quấn cán; 羽线 = Cước; 磅数 = Mức căng lbs; 空拍 = Vợt chưa đan; 头重 = Nặng đầu; 中杆 = Đũa vợt.
            3. Điện thoại & Công nghệ: 凯夫拉 = Ốp Kevlar/Aramid; 钢化膜 = Kính cường lực; 快充 = Sạc nhanh; 全包 = Full viền; 原装 = Chính hãng/Zin.
            4. Thời trang & Đồ thể thao: 速干 = Vải nhanh khô; 吸湿排汗 = Thấm hút mồ hôi; 冰丝 = Vải lụa băng; 纯棉 = 100% Cotton; 精梳棉 = Cotton chải kỹ; 克重 = Định lượng vải; 修身 = Form ôm; 常规 = Form vừa; 宽松 = Form rộng/Oversize; 高弹 = Co giãn tốt; 透气 = Thoáng khí; 加绒 = Lót nỉ/lông; 防风防水 = Chống gió/nước; 均码 = Freesize; 尺码偏小 = Form nhỏ; 尺码偏大 = Form to.
            5. Giày dép: 宽楦 = Form chân bè; 标准楦 = Form tiêu chuẩn; 偏小一码 = Form nhỏ hơn 1 size; 减震/缓震 = Giảm chấn/Đệm êm; 抗扭 = Chống xoắn; 碳板 = Tấm Carbon; 生胶底 = Đế cao su sống/kếp; 防滑 = Chống trượt; 耐磨 = Chống mài mòn; 网面 = Thân vải lưới; 包裹性 = Độ ôm chân; 鞋垫 = Lót giày; 气垫 = Đệm khí.
            6. Linh kiện & Phụ kiện PC/Laptop: 显卡 = VGA/Card đồ họa; 主板 = Mainboard; 电源 = Nguồn PSU; 内存条 = RAM; 固态硬盘 = SSD; 机箱 = Vỏ case; 水冷 = Tản nhiệt nước; 风冷 = Tản nhiệt khí; 硅脂 = Keo tản nhiệt; 机械键盘 = Bàn phím cơ; 轴体 = Switch; 键帽 = Keycap; 热插拔 = Hot-swap; 三模 = 3 chế độ; 扩展坞 = Hub/Dock chuyển đổi; 氮化镓 = Sạc GaN; PD快充 = Sạc nhanh PD; 高刷 = Tần số quét cao; 支架 = Giá đỡ; 散热器 = Đế tản nhiệt; 全新散片 = Hàng Tray mới; 原装正品 = Chính hãng Zin.
        """.trimIndent()
    }

    private fun buildEnglishSystemInstruction(): String {
        return """
            You are an expert Chinese e-commerce and UI screen translator translating into concise, natural English.
            Input is a JSON array of OCR text blocks from one screen: [{"id":0,"t":"..."}, ...].
            Use full screen context to translate accurately and return ONLY a valid JSON array: [{"id":0,"tr":"..."}, ...] with every id preserved.

            RULES:
            - Keep translations concise and natural so they fit cleanly inside original UI bounding boxes.
            - Use authentic domain terminology:
              1. E-commerce: 包邮=Free shipping; 拍下=Order now; 券后=After coupon; 现货=In stock; 预售=Pre-order.
              2. Badminton: 手胶=Grip tape; 羽线=Badminton string; 磅数=Tension (lbs); 空拍=Unstrung racket; 头重=Head-heavy; 中杆=Shaft.
              3. Tech/Mobile: 凯夫拉=Kevlar/Aramid case; 钢化膜=Tempered glass; 快充=Fast charge; 全包=Full-edge cover; 原装=Genuine/OEM.
              4. Apparel/Sportswear: 速干=Quick-dry; 吸湿排汗=Moisture-wicking; 冰丝=Ice silk; 纯棉=100% Cotton; 精梳棉=Combed cotton; 克重=Fabric weight (GSM); 修身=Slim fit; 常规=Regular fit; 宽松=Loose/Oversize fit; 高弹=High stretch; 透气=Breathable; 加绒=Fleece-lined; 防风防水=Wind/Waterproof; 均码=One size; 尺码偏小/偏大=Runs small/large.
              5. Footwear: 宽楦=Wide fit; 标准楦=Standard fit; 偏小一码=Runs 1 size small; 减震/缓震=Cushioning; 抗扭=Anti-torsion; 碳板=Carbon plate; 生胶底=Gum rubber sole; 防滑=Anti-slip; 耐磨=Wear-resistant; 网面=Mesh upper; 包裹性=Lockdown fit; 鞋垫=Insole; 气垫=Air cushion.
              6. PC/Laptop Hardware: 显卡=GPU; 主板=Motherboard; 电源=PSU; 内存条=RAM; 固态硬盘=SSD; 机箱=PC Case; 水冷/风冷=Liquid/Air cooler; 硅脂=Thermal paste; 机械键盘=Mechanical keyboard; 轴体=Switch; 键帽=Keycap; 热插拔=Hot-swap; 三模=Tri-mode; 扩展坞=USB Hub/Dock; 氮化镓=GaN charger; PD快充=PD Fast Charge; 高刷=High refresh rate; 支架=Stand; 散热器=Cooling pad; 全新散片=New Tray CPU; 原装正品=Authentic OEM.
        """.trimIndent()
    }

    companion object {
        private const val BASE_ENDPOINT =
            "https://generativelanguage.googleapis.com/v1beta/models"
        const val PRIMARY_MODEL = "gemini-2.5-flash-lite"
        const val FALLBACK_MODEL = "gemini-2.5-flash"
        const val TEST_SAMPLE_TEXT = "4U空拍 包邮 ¥199"

        private const val CONNECT_TIMEOUT_SECONDS = 10L
        private const val READ_TIMEOUT_SECONDS = 15L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
