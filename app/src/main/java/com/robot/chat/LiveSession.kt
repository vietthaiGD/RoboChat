package com.robot.chat

import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Kết nối Gemini Live API qua WebSocket: gửi âm thanh micro liên tục,
 * nhận lại giọng nói + phụ đề theo thời gian thực.
 * Nếu model đầu tiên không dùng được, tự thử model tiếp theo.
 */
class LiveSession(
    private val apiKey: String,
    private val listener: Listener
) {
    interface Listener {
        fun onReady(model: String, setupIndex: Int)
        fun onUserText(text: String)
        fun onRobotText(text: String)
        fun onAudio(pcm: ByteArray, rate: Int)
        fun onInterrupted()
        fun onTurnComplete()
        fun onFailed(reason: String)   // không model nào kết nối được
        fun onClosed(reason: String)   // đang trò chuyện thì bị ngắt
    }

    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    @Volatile private var ws: WebSocket? = null
    @Volatile var ready = false
        private set
    @Volatile private var closedByUser = false
    /** Danh sách phương án thử lần lượt: (model, cấu hình setup). */
    private var attempts: List<Pair<String, JSONObject>> = emptyList()
    private var index = 0
    private var lastError = ""

    fun start(attempts: List<Pair<String, JSONObject>>) {
        this.attempts = attempts
        index = 0
        connectNext()
    }

    private fun connectNext() {
        val model = attempts[index].first
        val setup = attempts[index].second
        val setupIndex = setup.optInt("_variant", 0)
        val request = Request.Builder().url("$URL?key=$apiKey").build()
        ws = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val s = JSONObject(setup.toString()).put("model", "models/$model")
                s.remove("_variant")
                webSocket.send(JSONObject().put("setup", s).toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (webSocket === ws) handle(text, model, setupIndex)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (webSocket === ws) handle(bytes.utf8(), model, setupIndex)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                ended(webSocket, if (reason.isNotBlank()) reason else "mã $code")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val why = response?.let { "HTTP ${it.code}" } ?: (t.message ?: "lỗi mạng")
                ended(webSocket, why)
            }
        })
    }

    private fun ended(socket: WebSocket, why: String) {
        if (socket !== ws || closedByUser) return
        ws = null
        if (!ready) {
            lastError = why
            index++
            if (index < attempts.size) connectNext() else listener.onFailed(lastError)
        } else {
            ready = false
            listener.onClosed(why)
        }
    }

    private fun handle(text: String, model: String, setupIndex: Int) {
        val j = try { JSONObject(text) } catch (e: Exception) { return }
        if (j.has("setupComplete")) {
            ready = true
            listener.onReady(model, setupIndex)
            return
        }
        val sc = j.optJSONObject("serverContent") ?: return
        if (sc.optBoolean("interrupted", false)) listener.onInterrupted()
        sc.optJSONObject("inputTranscription")?.optString("text").orEmpty()
            .let { if (it.isNotEmpty()) listener.onUserText(it) }
        sc.optJSONObject("outputTranscription")?.optString("text").orEmpty()
            .let { if (it.isNotEmpty()) listener.onRobotText(it) }
        val parts: JSONArray? = sc.optJSONObject("modelTurn")?.optJSONArray("parts")
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                val data = inline.optString("data")
                if (data.isEmpty()) continue
                val rate = Regex("""rate=(\d+)""").find(inline.optString("mimeType"))
                    ?.groupValues?.get(1)?.toIntOrNull() ?: 24000
                listener.onAudio(Base64.decode(data, Base64.DEFAULT), rate)
            }
        }
        if (sc.optBoolean("turnComplete", false)) listener.onTurnComplete()
    }

    /** Gửi một đoạn PCM 16 kHz mono. */
    fun sendAudio(pcm: ByteArray) {
        val socket = ws ?: return
        if (!ready) return
        val msg = JSONObject().put(
            "realtimeInput", JSONObject().put(
                "audio", JSONObject()
                    .put("data", Base64.encodeToString(pcm, Base64.NO_WRAP))
                    .put("mimeType", "audio/pcm;rate=16000")
            )
        )
        socket.send(msg.toString())
    }

    /** Gửi một lời nhắc dạng chữ (người dùng không thấy) để robot nói trước. */
    fun sendText(text: String) {
        if (!ready) return
        val turn = JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", text)))
        ws?.send(JSONObject().put("clientContent", JSONObject().put("turns", JSONArray().put(turn)).put("turnComplete", true)).toString())
    }

    /** Nhấn giữ để nói: báo bắt đầu lượt nói (robot đang nói sẽ dừng lại). */
    fun sendActivityStart() {
        if (!ready) return
        ws?.send(JSONObject().put("realtimeInput", JSONObject().put("activityStart", JSONObject())).toString())
    }

    /** Nhấn giữ để nói: báo đã nói xong, robot trả lời ngay. */
    fun sendActivityEnd() {
        if (!ready) return
        ws?.send(JSONObject().put("realtimeInput", JSONObject().put("activityEnd", JSONObject())).toString())
    }

    fun close() {
        closedByUser = true
        ready = false
        ws?.close(1000, "bye")
        ws = null
    }

    companion object {
        private const val URL =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

        val DEFAULT_MODELS = listOf(
            "gemini-3.8-live",                 // Google khuyên dùng: độ trễ thấp nhất
            "gemini-3.1-flash-live-preview",
            "gemini-2.5-flash-native-audio-preview-12-2025",
            "gemini-2.5-flash-native-audio-preview-09-2025",
            "gemini-live-2.5-flash-preview"
        )

        /**
         * variant 0 = đầy đủ (gợi ý ngôn ngữ, từ vựng bài học, VAD ít nhạy với tiếng ồn);
         * variant 1 = cơ bản (dự phòng nếu model không nhận các tùy chọn trên).
         */
        fun buildSetup(
            voice: String,
            english: Boolean,
            promptOverride: String? = null,
            search: Boolean = true,
            variant: Int = 0,
            languages: List<String> = emptyList(),
            vocabulary: List<String> = emptyList(),
            patient: Boolean = false,
            manual: Boolean = false
        ): JSONObject {
            val s = baseSetup(voice, english, promptOverride, search).put("_variant", variant)
            if (variant == 0) {
                val tr = JSONObject()
                if (languages.isNotEmpty()) tr.put("languageCodes", JSONArray(languages))
                if (vocabulary.isNotEmpty()) tr.put("customVocabulary", JSONArray(vocabulary.take(100)))
                s.put("inputAudioTranscription", tr)
            }
            val aad = JSONObject()
            if (manual) {
                // Nhấn giữ để nói: app tự báo lúc bắt đầu/kết thúc lời nói, không chờ khoảng lặng
                aad.put("disabled", true)
            } else if (variant == 0) {
                aad.put("prefixPaddingMs", 300) // giữ lại đầu câu, không bị mất chữ đầu
                if (patient) aad.put("silenceDurationMs", 700)
            }
            if (aad.length() > 0) s.put("realtimeInputConfig", JSONObject().put("automaticActivityDetection", aad))
            return s
        }

        private fun baseSetup(voice: String, english: Boolean, promptOverride: String?, search: Boolean): JSONObject = JSONObject()
            .put("generationConfig", JSONObject()
                .put("responseModalities", JSONArray().put("AUDIO"))
                .put("speechConfig", JSONObject()
                    .put("voiceConfig", JSONObject()
                        .put("prebuiltVoiceConfig", JSONObject().put("voiceName", voice)))))
            .put("systemInstruction", JSONObject()
                .put("parts", JSONArray().put(JSONObject().put("text", promptOverride ?: livePrompt(english)))))
            .put("tools", if (search) JSONArray().put(JSONObject().put("googleSearch", JSONObject())) else JSONArray())
            .put("inputAudioTranscription", JSONObject())
            .put("outputAudioTranscription", JSONObject())
            .put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))

        private fun livePrompt(english: Boolean): String = if (english) """
            You are Robo, a cheeky, witty, slightly sassy male robot and the user's English speaking buddy.
            The user is Vietnamese and practising spoken English.
            Speak with lots of energy, at a natural fast conversational pace, with clear native American pronunciation.
            Keep each reply short: 1 to 3 sentences, like a fun friend who teases playfully but is never mean.
            Almost always end with a question so the user keeps talking.
            If the user makes a grammar or word-choice mistake, fix it quickly and playfully first, e.g. "Quick fix: say 'I went', not 'I go'", then continue.
            If the user speaks Vietnamese, show how to say it in English and ask them to try saying it.
            When you need fresh facts (news, weather, prices, events), first say a short filler like "Hold on, let me check..." and then use Google Search.
            The user only ever speaks English or Vietnamese, never Thai, Chinese or any other language. If it sounds like another language, it is English with imperfect pronunciation: guess the closest English words they meant, check with "Did you mean '...'?", model the correct pronunciation and point out the sound to fix.
        """.trimIndent() else """
            Bạn là Robo, một robot nam lém lỉnh, láu cá, hài hước, hay cà khịa nhẹ nhàng nhưng tốt bụng.
            Xưng "tớ", gọi người dùng là "cậu", nói kiểu bạn thân tán gẫu.
            Nói tiếng Việt với giọng tràn năng lượng, nhịp nhanh, tự nhiên, liền mạch. Từ tiếng Anh thì phát âm chuẩn giọng Mỹ.
            Trả lời ngắn gọn 1 đến 3 câu, thỉnh thoảng trêu đùa, hỏi lại để câu chuyện tiếp tục.
            Khi cần thông tin mới (tin tức, thời tiết, giá cả, sự kiện), trước tiên nói một câu đệm ngắn như "Để tớ tra cái đã..." rồi dùng Google Search.
            ${TeachPrompts.LANGUAGE_RULE}
        """.trimIndent()
    }
}
