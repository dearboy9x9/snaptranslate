package com.kien.snaptranslate.ml

import com.google.mlkit.nl.translate.TranslateLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Lightweight REST client for Gemini 2.5 Flash-Lite structured JSON batch translation.
 * Enforces strict 5-second timeout so ScreenTranslatorEngine can immediately fall back
 * to offline ML Kit Translate on poor network or API issues.
 */
class GeminiTranslatorClient {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    /**
     * Translates all OCR blocks in a single lightweight JSON batch call.
     * Returns a Map of block id -> translated text, or throws on timeout / HTTP / parse failure.
     */
    suspend fun translateBatch(
        apiKey: String,
        ocrBlocks: List<OcrBlock>,
        targetLanguage: String,
        convertPricesToVnd: Boolean,
        cnyToVndRate: Int
    ): Map<Int, String> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank() || ocrBlocks.isEmpty()) {
            throw IllegalArgumentException("Missing API key or empty OCR blocks")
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

        val requestPayload = buildRequestJson(
            systemPrompt = systemPrompt,
            userJsonText = inputArray.toString()
        )

        val request = Request.Builder()
            .url(ENDPOINT_URL)
            .addHeader("x-goog-api-key", apiKey)
            .addHeader("Content-Type", "application/json; charset=utf-8")
            .post(requestPayload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        client.newCall(request).execute().use { response ->
            val rawBody = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("Gemini API HTTP ${response.code}: ${rawBody.take(200)}")
            }
            parseResponseJson(rawBody)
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
        val candidates = root.optJSONArray("candidates")
            ?: throw IOException("No candidates in Gemini response")
        if (candidates.length() == 0) {
            throw IOException("Empty candidates array")
        }

        val parts = candidates.getJSONObject(0)
            .optJSONObject("content")
            ?.optJSONArray("parts")
            ?: throw IOException("Missing content parts in Gemini response")

        val textBuilder = StringBuilder()
        for (i in 0 until parts.length()) {
            val partText = parts.optJSONObject(i)?.optString("text").orEmpty()
            textBuilder.append(partText)
        }

        val cleanedJson = stripMarkdownFences(textBuilder.toString().trim())
        val resultArray = JSONArray(cleanedJson)
        val map = HashMap<Int, String>(resultArray.length())

        for (i in 0 until resultArray.length()) {
            val item = resultArray.optJSONObject(i) ?: continue
            if (item.has("id") && item.has("tr")) {
                val id = item.getInt("id")
                val translated = item.optString("tr").trim()
                if (translated.isNotEmpty()) {
                    map[id] = translated
                }
            }
        }

        if (map.isEmpty()) {
            throw IOException("Parsed empty translation map from Gemini")
        }
        return map
    }

    private fun stripMarkdownFences(raw: String): String {
        if (!raw.startsWith("```")) return raw
        val firstNewLine = raw.indexOf('\n')
        val lastFence = raw.lastIndexOf("```")
        return if (firstNewLine != -1 && lastFence > firstNewLine) {
            raw.substring(firstNewLine + 1, lastFence).trim()
        } else {
            raw
        }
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
        private const val ENDPOINT_URL =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash-lite:generateContent"
        private const val TIMEOUT_SECONDS = 5L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
