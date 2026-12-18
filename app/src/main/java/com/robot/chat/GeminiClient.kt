package com.robot.chat

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Gọi Gemini API (Google AI Studio) và bật công cụ Google Search,
 * để robot trả lời được cả thông tin mới trên internet.
 */
class GeminiClient(private val apiKey: String, private val model: String) {

    private val history = ArrayList<JSONObject>()

    private fun systemPrompt(): String {
        val now = SimpleDateFormat("EEEE, dd/MM/yyyy HH:mm", Locale("vi", "VN")).format(Date())
        return """
            Bạn là Robo, một robot trò chuyện thân thiện, vui vẻ. Bây giờ là $now.
            Luôn trả lời bằng tiếng Việt tự nhiên, ngắn gọn 1 đến 3 câu, vì câu trả lời sẽ được đọc thành giọng nói.
            Không dùng markdown, dấu sao, danh sách, biểu tượng cảm xúc hay đường link.
            Khi câu hỏi cần thông tin thực tế hoặc mới (tin tức, thời tiết, giá cả, sự kiện, con số...), hãy dùng Google Search rồi trả lời.
            Bắt đầu mỗi câu trả lời bằng đúng một nhãn cảm xúc phù hợp: [HAPPY], [SAD], [SURPRISED], [THINKING] hoặc [NEUTRAL].
        """.trimIndent()
    }

    private fun message(role: String, text: String): JSONObject =
        JSONObject()
            .put("role", role)
            .put("parts", JSONArray().put(JSONObject().put("text", text)))

    /** Gọi mạng đồng bộ: chỉ gọi từ luồng nền. */
    @Throws(IOException::class)
    fun ask(userText: String): String {
        history.add(message("user", userText))
        while (history.size > 20) history.removeAt(0)
        while (history.isNotEmpty() && history[0].optString("role") != "user") history.removeAt(0)

        // Thử lần lượt: model đã chọn, rồi các model dự phòng; có tìm kiếm Google trước, không có sau.
        val attempts = ArrayList<Pair<String, Boolean>>()
        working?.let { attempts.add(it) }
        val models = (listOf(model) + FALLBACK_MODELS).distinct()
        for (m in models) attempts.add(m to true)
        for (m in models) attempts.add(m to false)

        var lastCode = 0
        var lastResp = ""
        for ((m, search) in attempts.distinct()) {
            val (code, resp) = try {
                post(m, search)
            } catch (e: IOException) {
                history.removeAt(history.size - 1)
                throw IOException("Không kết nối được internet. Kiểm tra mạng rồi thử lại nhé.")
            }
            if (code in 200..299) {
                val text = extractText(resp)
                if (text.isBlank()) {
                    history.removeAt(history.size - 1)
                    throw IOException("AI không trả lời câu này. Bạn thử hỏi cách khác nhé.")
                }
                working = m to search
                history.add(message("model", text))
                return text
            }
            lastCode = code
            lastResp = resp
            // 429 = hết quota model này, 404 = model không tồn tại: thử phương án khác
            if (code != 429 && code != 404) break
        }
        history.removeAt(history.size - 1)
        throw IOException(errorMessage(lastCode, lastResp))
    }

    /** Phương án (model, có tìm kiếm) chạy được lần gần nhất. */
    private var working: Pair<String, Boolean>? = null

    private fun post(m: String, search: Boolean): Pair<Int, String> {
        val body = JSONObject()
            .put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt()))))
            .put("contents", JSONArray(history))
        if (search) body.put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))

        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$m:generateContent")
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 60000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("x-goog-api-key", apiKey)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val resp = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return code to resp
        } finally {
            conn.disconnect()
        }
    }

    private fun extractText(resp: String): String {
        val json = try { JSONObject(resp) } catch (e: Exception) { return "" }
        val candidates = json.optJSONArray("candidates") ?: return ""
        if (candidates.length() == 0) return ""
        val parts = candidates.getJSONObject(0).optJSONObject("content")?.optJSONArray("parts") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val p = parts.getJSONObject(i)
            if (p.optBoolean("thought", false)) continue
            sb.append(p.optString("text", ""))
        }
        return sb.toString().trim()
    }

    private fun errorMessage(code: Int, resp: String): String {
        val detail = try {
            JSONObject(resp).optJSONObject("error")?.optString("message").orEmpty()
        } catch (e: Exception) { "" }
        return when {
            code == 400 && detail.contains("API key", ignoreCase = true) ->
                "API key không hợp lệ. Nhấn giữ vào robot để nhập lại."
            code == 401 || code == 403 -> "API key không có quyền. Nhấn giữ vào robot để kiểm tra lại."
            code == 404 -> "Không tìm thấy model AI nào dùng được. Chi tiết: ${detail.take(200)}"
            code == 429 -> "Google báo hết lượt miễn phí cho key này (lỗi 429). Chi tiết: ${detail.take(300)}"
            code >= 500 -> "Máy chủ AI đang bận. Thử lại sau ít phút nhé."
            else -> "Lỗi AI ($code). $detail".trim()
        }
    }
}

private val FALLBACK_MODELS = listOf(
    "gemini-2.5-flash",
    "gemini-2.5-flash-lite",
    "gemini-flash-lite-latest",
    "gemini-flash-latest"
)

private val MOOD_TAG = Regex("""\[(HAPPY|SAD|SURPRISED|THINKING|NEUTRAL)]""", RegexOption.IGNORE_CASE)

/** Tách nhãn cảm xúc và làm sạch văn bản để hiển thị + đọc. */
fun parseReply(raw: String): Pair<RobotFaceView.Mood, String> {
    val tag = MOOD_TAG.find(raw)?.groupValues?.get(1)?.uppercase()
    val mood = when (tag) {
        "HAPPY" -> RobotFaceView.Mood.HAPPY
        "SAD" -> RobotFaceView.Mood.SAD
        "SURPRISED" -> RobotFaceView.Mood.SURPRISED
        "THINKING" -> RobotFaceView.Mood.THINKING
        else -> RobotFaceView.Mood.NEUTRAL
    }
    val clean = raw.replace(MOOD_TAG, "")
        .replace(Regex("""\[\d+(,\s*\d+)*]"""), "")
        .replace(Regex("""https?://\S+"""), "")
        .replace(Regex("""[*#_`>]"""), "")
        .replace(Regex("""\s+"""), " ")
        .trim()
    return mood to clean.ifEmpty { "..." }
}
