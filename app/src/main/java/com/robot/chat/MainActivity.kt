package com.robot.chat

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.ScrollingMovementMethod
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private lateinit var face: RobotFaceView
    private lateinit var subtitle: TextView
    private lateinit var hintView: TextView

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var gemini: GeminiClient? = null
    private lateinit var recorder: VoiceRecorder
    private lateinit var player: VoicePlayer

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("robot", Context.MODE_PRIVATE) }

    /** true khi đang trong cuộc trò chuyện (nghe → trả lời → nghe tiếp). */
    private var active = false

    /** Tăng mỗi lần dừng, để bỏ qua kết quả cũ trả về muộn. */
    private var session = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            fitsSystemWindows = true
        }
        face = RobotFaceView(this)
        subtitle = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(8), dp(20), dp(8))
            setLineSpacing(0f, 1.15f)
            movementMethod = ScrollingMovementMethod()
        }
        hintView = TextView(this).apply {
            setTextColor(0xFF7A86A8.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(10), dp(16), dp(16))
        }
        root.addView(face, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(subtitle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(200)))
        root.addView(hintView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(root)

        face.setOnClickListener { if (active) stopConversation() else startConversation() }
        face.setOnLongClickListener { showSettings(); true }
        hintView.setOnClickListener {
            prefs.edit().putBoolean("english", !english()).apply()
            stopConversation()
            gemini = null
            applyTtsLanguage()
            updateHint()
            subtitle.text = if (english()) "English mode on! Tap me and let's chat." else "Đã về chế độ tiếng Việt. Chạm vào tớ để tán gẫu nào!"
        }

        recorder = VoiceRecorder(
            onLevel = { lv -> main.post { face.level = lv } },
            onSpeechStart = { main.post { if (active) subtitle.text = if (english()) "I'm all ears…" else "Tớ đang nghe nè…" } },
            onDone = { wav -> main.post { if (active) ask(wav) } },
            onNoSpeech = {
                main.post {
                    if (active) stopConversation(
                        if (english()) "Hello? Anyone there? Tap me when you're ready." else "Ơ, cậu im lặng thế? Chạm vào tớ khi muốn nói tiếp nhé.",
                        RobotFaceView.Mood.NEUTRAL
                    )
                }
            },
            onError = { msg -> main.post { showError(msg) } }
        )
        player = VoicePlayer(
            onLevel = { lv -> main.post { face.mouthLevel = lv } },
            onDone = { main.post { afterSpeaking() } }
        )

        tts = TextToSpeech(this) { status -> main.post { onTtsInit(status) } }

        face.mood = RobotFaceView.Mood.SLEEPING
        updateHint()
        subtitle.text = if (english()) "Hey! I'm Robo. Tap me and let's practise English." else "Ê, tớ là Robo đây! Chạm vào tớ để tán gẫu nhé."
        if (apiKey().isBlank()) showSettings()
    }

    private fun updateHint() {
        hintView.text = (if (english()) "Chế độ: Luyện tiếng Anh" else "Chế độ: Tiếng Việt") +
            " (chạm để đổi)\nChạm robot để nói • Nhấn giữ robot để cài đặt"
    }

    // ---------------- Giọng đọc dự phòng của máy ----------------

    private fun onTtsInit(status: Int) {
        val engine = tts ?: return
        if (status != TextToSpeech.SUCCESS) return
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                main.post { face.speaking = true }
            }

            override fun onDone(utteranceId: String?) {
                main.post { afterSpeaking() }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                main.post { afterSpeaking() }
            }
        })
        ttsReady = true
        applyTtsLanguage()
    }

    private fun applyTtsLanguage() {
        val engine = tts ?: return
        if (!ttsReady) return
        engine.setLanguage(if (english()) Locale.US else Locale("vi", "VN"))
        engine.setSpeechRate(1.15f)
        engine.setPitch(0.85f)
    }

    // ---------------- Vòng trò chuyện ----------------

    private fun startConversation() {
        if (apiKey().isBlank()) {
            showSettings()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        active = true
        session++
        listen()
    }

    private fun listen() {
        player.stop()
        tts?.stop()
        face.speaking = false
        face.mouthLevel = -1f
        face.mood = RobotFaceView.Mood.LISTENING
        subtitle.text = if (english()) "Go ahead, I'm listening…" else "Nói đi, tớ nghe đây…"
        recorder.start()
    }

    private fun ask(wav: ByteArray) {
        face.mood = RobotFaceView.Mood.THINKING
        face.level = 0f
        subtitle.text = if (english()) "Hmm, let me think…" else "Để tớ nghĩ xíu…"
        val client = gemini ?: GeminiClient(apiKey(), model(), english(), voice()).also { gemini = it }
        val mySession = session
        worker.execute {
            val reply = try {
                client.chat(wav)
            } catch (e: Exception) {
                main.post { if (session == mySession) showError(e.message ?: "Có lỗi xảy ra. Thử lại nhé.") }
                return@execute
            }
            if (reply.heard.isNotBlank()) main.post { if (session == mySession) showHeard(reply.heard) }
            val pcm = try { client.speak(reply.text) } catch (e: Exception) { null }
            main.post {
                if (session != mySession || !active) return@post
                showReply(reply)
                if (pcm != null) {
                    face.mouthLevel = 0f
                    face.speaking = true
                    player.play(pcm.data, pcm.rate)
                } else {
                    speakWithDevice(reply.text)
                }
            }
        }
    }

    private fun showHeard(heard: String) {
        val sb = SpannableStringBuilder()
        appendHeard(sb, heard)
        sb.append(if (english()) "…" else "…")
        subtitle.text = sb
    }

    private fun appendHeard(sb: SpannableStringBuilder, heard: String) {
        val start = sb.length
        sb.append(if (english()) "You: " else "Cậu: ").append(heard).append("\n")
        sb.setSpan(ForegroundColorSpan(0xFF8FA0C8.toInt()), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(RelativeSizeSpan(0.72f), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun showReply(reply: Reply) {
        face.mood = reply.mood
        val sb = SpannableStringBuilder()
        if (reply.heard.isNotBlank()) appendHeard(sb, reply.heard)
        sb.append(reply.text)
        subtitle.text = sb
        subtitle.scrollTo(0, 0)
    }

    private fun speakWithDevice(text: String) {
        face.mouthLevel = -1f
        val engine = tts
        if (engine != null && ttsReady) {
            val spoken = text.take(TextToSpeech.getMaxSpeechInputLength() - 1)
            if (engine.speak(spoken, TextToSpeech.QUEUE_FLUSH, null, "reply") == TextToSpeech.ERROR) afterSpeaking()
        } else {
            face.speaking = true
            val mySession = session
            main.postDelayed({ if (session == mySession) afterSpeaking() }, 1500L + text.length * 60L)
        }
    }

    private fun afterSpeaking() {
        face.speaking = false
        face.mouthLevel = -1f
        if (active) {
            val mySession = session
            main.postDelayed({ if (active && session == mySession) listen() }, 350)
        }
    }

    private fun stopConversation(
        message: String? = null,
        mood: RobotFaceView.Mood = RobotFaceView.Mood.SLEEPING
    ) {
        active = false
        session++
        recorder.stop()
        player.stop()
        tts?.stop()
        face.speaking = false
        face.mouthLevel = -1f
        face.level = 0f
        face.mood = mood
        subtitle.text = message ?: if (english()) "Taking a nap. Tap me to chat again!" else "Tớ đi ngủ đây. Chạm vào tớ để nói tiếp nhé!"
    }

    private fun showError(message: String) {
        stopConversation(message, RobotFaceView.Mood.ERROR)
    }

    // ---------------- Cài đặt ----------------

    private fun apiKey(): String = prefs.getString("key", "").orEmpty()
    private fun model(): String = prefs.getString("model", DEFAULT_MODEL).orEmpty().ifBlank { DEFAULT_MODEL }
    private fun english(): Boolean = prefs.getBoolean("english", false)
    private fun voice(): String = prefs.getString("voice", "Puck").orEmpty().ifBlank { "Puck" }

    private fun label(text: String) = TextView(this).apply {
        this.text = text
        setTextColor(0xFFB8C2DC.toInt())
        setPadding(0, dp(14), 0, dp(2))
    }

    private fun showSettings() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(8), dp(22), dp(8))
        }
        val info = TextView(this).apply {
            text = "Lấy API key miễn phí tại:\naistudio.google.com/apikey"
            setTextIsSelectable(true)
        }
        val keyInput = EditText(this).apply {
            setHint("Dán Gemini API key vào đây")
            setText(apiKey())
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        }

        val modeGroup = RadioGroup(this)
        val rbVi = RadioButton(this).apply { id = 1001; text = "Trò chuyện tiếng Việt" }
        val rbEn = RadioButton(this).apply { id = 1002; text = "Luyện nói tiếng Anh (robot nói tiếng Anh, sửa lỗi cho bạn)" }
        modeGroup.addView(rbVi)
        modeGroup.addView(rbEn)
        modeGroup.check(if (english()) 1002 else 1001)

        val voiceGroup = RadioGroup(this)
        GeminiClient.VOICES.forEachIndexed { i, (name, desc) ->
            voiceGroup.addView(RadioButton(this).apply { id = 2000 + i; text = desc; tag = name })
        }
        val currentVoice = GeminiClient.VOICES.indexOfFirst { it.first == voice() }.coerceAtLeast(0)
        voiceGroup.check(2000 + currentVoice)

        val modelInput = EditText(this).apply {
            setText(model())
            setSingleLine(true)
        }

        box.addView(info)
        box.addView(keyInput)
        box.addView(label("Chế độ"))
        box.addView(modeGroup)
        box.addView(label("Giọng robot (giọng AI của Google)"))
        box.addView(voiceGroup)
        box.addView(label("Model AI (để mặc định nếu không chắc)"))
        box.addView(modelInput)
        val scroll = ScrollView(this).apply { addView(box) }

        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Cài đặt Robo")
            .setView(scroll)
            .setPositiveButton("Lưu") { _, _ ->
                val chosenVoice = voiceGroup.findViewById<RadioButton>(voiceGroup.checkedRadioButtonId)?.tag as? String ?: "Puck"
                prefs.edit()
                    .putString("key", keyInput.text.toString().trim())
                    .putString("model", modelInput.text.toString().trim().ifEmpty { DEFAULT_MODEL })
                    .putBoolean("english", modeGroup.checkedRadioButtonId == 1002)
                    .putString("voice", chosenVoice)
                    .apply()
                stopConversation()
                gemini = null
                applyTtsLanguage()
                updateHint()
                toast("Đã lưu")
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    // ---------------- Vòng đời ----------------

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startConversation()
            else showError("Cần quyền micro để tớ nghe được cậu.")
        }
    }

    override fun onPause() {
        super.onPause()
        if (active) stopConversation()
    }

    override fun onDestroy() {
        recorder.stop()
        player.stop()
        tts?.shutdown()
        tts = null
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    companion object {
        private const val REQ_MIC = 1
        private const val DEFAULT_MODEL = "gemini-2.5-flash"
        private val BG = 0xFF0B1020.toInt()
    }
}
