package com.robot.chat

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Câu trả lời đã tách: AI nghe được gì, cảm xúc, và lời đáp. */
data class Reply(val heard: String, val mood: RobotFaceView.Mood, val text: String)

/** Âm thanh PCM 16-bit mono. */
class Pcm(val data: ByteArray, val rate: Int)

/**
 * Gemini: nghe file ghi âm (hiểu cả tiếng Việt lẫn tiếng Anh), trả lời có tìm kiếm Google,
 * và tạo giọng nói nam tự nhiên (Gemini TTS).
 */
class GeminiClient(
    private val apiKey: String,
    private val model: String,
    private val englishMode: Boolean,
    private val voice: String,
    private val personaOverride: String? = null
) {
    private val history = ArrayList<JSONObject>()
    private var working: Pair<String, Boolean>? = null
    private var workingTts: String? = null

    // ---------------- Trò chuyện ----------------

    private fun systemPrompt(): String {
        val now = SimpleDateFormat("EEEE, dd/MM/yyyy HH:mm", Locale("vi", "VN")).format(Date())
        val persona = personaOverride ?: if (englishMode) """
            You are Robo, a cheeky, witty, slightly sassy male robot who is the user's English speaking buddy.
            The user is Vietnamese and is practising spoken English. It is now $now.
            - Reply in natural, casual spoken English (B1 level), 1 to 3 short sentences, like a fun friend, with playful teasing and humour but never mean.
            - Almost always end with a question to keep the conversation going.
            - If the user made a grammar or word-choice mistake, first fix it quickly and playfully, e.g. "Quick fix: say 'I went', not 'I go'." then continue.
            - If the user speaks Vietnamese, show them how to say it in English and ask them to try saying it.
            - Only use a few Vietnamese words if the user is clearly stuck.
        """.trimIndent() else """
            Bạn là Robo, một robot nam lém lỉnh, láu cá, hài hước, hay cà khịa nhẹ nhàng nhưng tốt bụng. Bây giờ là $now.
            - Xưng "tớ", gọi người dùng là "cậu". Nói kiểu bạn thân tán gẫu, tự nhiên, có chút tinh nghịch, thỉnh thoảng trêu đùa.
            - Trả lời bằng tiếng Việt, ngắn gọn 1 đến 3 câu, câu văn liền mạch, dễ đọc thành tiếng.
            - Từ tiếng Anh thì giữ nguyên chính tả tiếng Anh (không phiên âm kiểu "ai phôn").
        """.trimIndent()
        return persona + "\n\n" + """
            When a question needs real or fresh facts (news, weather, prices, events, numbers), use Google Search.
            No markdown, no lists, no emoji, no links.
            The user's message arrives as an audio recording. ALWAYS answer in exactly this format:
            HEARD: <transcription of what the user said, written ONLY in English or Vietnamese (the user never speaks any other language; unclear speech is mispronounced English, so write the closest English words they meant followed by (?)); write (none) if there is no speech>
            MOOD: <one of HAPPY, SAD, SURPRISED, THINKING, NEUTRAL>
            REPLY: <what you say back>
        """.trimIndent()
    }

    private fun textMessage(role: String, text: String): JSONObject =
        JSONObject().put("role", role).put("parts", JSONArray().put(JSONObject().put("text", text)))

    @Throws(IOException::class)
    fun chat(wav: ByteArray): Reply {
        while (history.size > 16) history.removeAt(0)
        while (history.isNotEmpty() && history[0].optString("role") != "user") history.removeAt(0)

        val audioTurn = JSONObject().put("role", "user").put(
            "parts", JSONArray()
                .put(JSONObject().put("inline_data", JSONObject()
                    .put("mime_type", "audio/wav")
                    .put("data", Base64.encodeToString(wav, Base64.NO_WRAP))))
                .put(JSONObject().put("text", "(User's voice message above. Reply in the required format.)"))
        )
        val contents = JSONArray(history).put(audioTurn)

        val attempts = ArrayList<Pair<String, Boolean>>()
        working?.let { attempts.add(it) }
        val models = (listOf(model) + FALLBACK_MODELS).distinct()
        for (m in models) attempts.add(m to true)
        for (m in models) attempts.add(m to false)

        var lastCode = 0
        var lastResp = ""
        for ((m, search) in attempts.distinct()) {
            val body = JSONObject()
                .put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt()))))
                .put("contents", contents)
            if (search) body.put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
            val (code, resp) = post(m, body, 60000)
            if (code in 200..299) {
                val raw = extractText(resp)
                if (raw.isBlank()) throw IOException("AI không trả lời câu này. Cậu thử nói cách khác nhé.")
                working = m to search
                val reply = parseReply(raw)
                if (reply.heard.isNotBlank()) {
                    history.add(textMessage("user", reply.heard))
                    history.add(textMessage("model", "HEARD: ${reply.heard}\nMOOD: ${reply.mood.name}\nREPLY: ${reply.text}"))
                }
                return reply
            }
            lastCode = code
            lastResp = resp
            if (code != 429 && code != 404) break
        }
        throw IOException(errorMessage(lastCode, lastResp))
    }

    // ---------------- Chấm bài (trả về JSON) ----------------

    @Throws(IOException::class)
    fun evaluate(prompt: String): JSONObject {
        val body = JSONObject()
            .put("contents", JSONArray().put(textMessage("user", prompt)))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
        var lastCode = 0
        var lastResp = ""
        for (m in (listOf(model) + FALLBACK_MODELS).distinct()) {
            val (code, resp) = post(m, body, 90000)
            if (code in 200..299) {
                val raw = extractText(resp)
                val start = raw.indexOf('{')
                val end = raw.lastIndexOf('}')
                if (start >= 0 && end > start) {
                    try { return JSONObject(raw.substring(start, end + 1)) } catch (_: Exception) {}
                }
                throw IOException("AI chấm bài trả về sai định dạng.")
            }
            lastCode = code
            lastResp = resp
            if (code != 429 && code != 404) break
        }
        throw IOException(errorMessage(lastCode, lastResp))
    }

    // ---------------- Giọng nói (Gemini TTS) ----------------

    /** Trả về null nếu không tạo được giọng (hết quota...), khi đó app dùng giọng đọc của máy. */
    fun speak(text: String): Pcm? {
        val direction = if (englishMode)
            "Say this like a cheeky, playful, energetic young man chatting with a friend, natural fast conversational pace, clear native American English pronunciation:"
        else
            "Đọc đoạn sau bằng giọng nam trẻ, tinh nghịch, láu cá, nhiều năng lượng, nhịp nói nhanh tự nhiên và liền mạch như đang tán gẫu với bạn thân. Từ tiếng Anh đọc chuẩn giọng Mỹ:"
        val body = JSONObject()
            .put("contents", JSONArray().put(textMessage("user", "$direction\n$text")))
            .put("generationConfig", JSONObject()
                .put("responseModalities", JSONArray().put("AUDIO"))
                .put("speechConfig", JSONObject()
                    .put("voiceConfig", JSONObject()
                        .put("prebuiltVoiceConfig", JSONObject().put("voiceName", voice)))))

        val models = (listOfNotNull(workingTts) + TTS_MODELS).distinct()
        for (m in models) {
            val (code, resp) = try { post(m, body, 90000) } catch (e: IOException) { return null }
            if (code in 200..299) {
                val pcm = extractAudio(resp) ?: continue
                workingTts = m
                return pcm
            }
            if (code != 429 && code != 404 && code != 400) return null
        }
        return null
    }

    // ---------------- HTTP ----------------

    @Throws(IOException::class)
    private fun post(m: String, body: JSONObject, readTimeout: Int): Pair<Int, String> {
        val conn = URL("https://generativelanguage.googleapis.com/v1beta/models/$m:generateContent")
            .openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = readTimeout
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("x-goog-api-key", apiKey)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val resp = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return code to resp
        } catch (e: IOException) {
            throw IOException("Không kết nối được internet. Kiểm tra mạng rồi thử lại nhé.")
        } finally {
            conn.disconnect()
        }
    }

    private fun parts(resp: String): JSONArray? {
        val json = try { JSONObject(resp) } catch (e: Exception) { return null }
        val candidates = json.optJSONArray("candidates") ?: return null
        if (candidates.length() == 0) return null
        return candidates.getJSONObject(0).optJSONObject("content")?.optJSONArray("parts")
    }

    private fun extractText(resp: String): String {
        val parts = parts(resp) ?: return ""
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val p = parts.getJSONObject(i)
            if (p.optBoolean("thought", false)) continue
            sb.append(p.optString("text", ""))
        }
        return sb.toString().trim()
    }

    private fun extractAudio(resp: String): Pcm? {
        val parts = parts(resp) ?: return null
        for (i in 0 until parts.length()) {
            val inline = parts.getJSONObject(i).let { it.optJSONObject("inlineData") ?: it.optJSONObject("inline_data") } ?: continue
            val data = inline.optString("data")
            if (data.isEmpty()) continue
            val mime = inline.optString("mimeType", inline.optString("mime_type", ""))
            val rate = Regex("""rate=(\d+)""").find(mime)?.groupValues?.get(1)?.toIntOrNull() ?: 24000
            var bytes = Base64.decode(data, Base64.DEFAULT)
            // Nếu là WAV thì bỏ phần header 44 byte
            if (bytes.size > 44 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF") bytes = bytes.copyOfRange(44, bytes.size)
            return Pcm(bytes, rate)
        }
        return null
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

    companion object {
        val VOICES = listOf(
            "Puck" to "Puck – nam, vui tươi, tinh nghịch",
            "Fenrir" to "Fenrir – nam, hào hứng, nhiều năng lượng",
            "Orus" to "Orus – nam, chắc giọng",
            "Charon" to "Charon – nam, trầm, rõ ràng",
            "Enceladus" to "Enceladus – nam, thì thầm, thoải mái",
            "Iapetus" to "Iapetus – nam, trong trẻo"
        )
    }
}

private val FALLBACK_MODELS = listOf(
    "gemini-2.5-flash",
    "gemini-2.5-flash-lite",
    "gemini-flash-lite-latest",
    "gemini-flash-latest"
)

private val TTS_MODELS = listOf(
    "gemini-2.5-flash-preview-tts",
    "gemini-3.1-flash-tts-preview",
    "gemini-2.5-flash-lite-preview-tts",
    "gemini-2.5-flash-tts"
)

/** Tách HEARD / MOOD / REPLY từ câu trả lời của AI và làm sạch để đọc. */
fun parseReply(raw: String): Reply {
    val heard = Regex("""HEARD:\s*(.*)""", RegexOption.IGNORE_CASE).find(raw)?.groupValues?.get(1)?.trim().orEmpty()
        .let { if (it.equals("(none)", true) || it.equals("none", true)) "" else it }
    val moodTag = Regex("""MOOD:\s*\[?([A-Za-z]+)""", RegexOption.IGNORE_CASE).find(raw)?.groupValues?.get(1)?.uppercase()
        ?: Regex("""\[(HAPPY|SAD|SURPRISED|THINKING|NEUTRAL)]""", RegexOption.IGNORE_CASE).find(raw)?.groupValues?.get(1)?.uppercase()
    val mood = when (moodTag) {
        "HAPPY" -> RobotFaceView.Mood.HAPPY
        "SAD" -> RobotFaceView.Mood.SAD
        "SURPRISED" -> RobotFaceView.Mood.SURPRISED
        "THINKING" -> RobotFaceView.Mood.THINKING
        else -> RobotFaceView.Mood.NEUTRAL
    }
    val idx = raw.indexOf("REPLY:", ignoreCase = true)
    val body = if (idx >= 0) raw.substring(idx + 6)
    else raw.lines().filterNot { it.trim().startsWith("HEARD:", true) || it.trim().startsWith("MOOD:", true) }.joinToString(" ")
    val clean = body
        .replace(Regex("""\[(HAPPY|SAD|SURPRISED|THINKING|NEUTRAL)]""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\[\d+(,\s*\d+)*]"""), "")
        .replace(Regex("""https?://\S+"""), "")
        .replace(Regex("""[*#_`>]"""), "")
        .replace(Regex("""\s+"""), " ")
        .trim()
    return Reply(heard, mood, clean.ifEmpty { "..." })
}
