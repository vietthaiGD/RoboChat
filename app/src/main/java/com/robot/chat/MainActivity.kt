package com.robot.chat

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.InputType
import android.text.method.ScrollingMovementMethod
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private lateinit var face: RobotFaceView
    private lateinit var subtitle: TextView
    private lateinit var hintView: TextView

    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var gemini: GeminiClient? = null

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("robot", Context.MODE_PRIVATE) }

    /** true khi đang trong cuộc trò chuyện (nghe → trả lời → nghe tiếp). */
    private var active = false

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
            setPadding(dp(16), dp(4), dp(16), dp(16))
            text = "Chạm robot để nói • Nhấn giữ để cài đặt"
        }
        root.addView(face, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(subtitle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(180)))
        root.addView(hintView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(root)

        face.setOnClickListener { if (active) stopConversation() else startConversation() }
        face.setOnLongClickListener { showSettings(); true }

        tts = TextToSpeech(this) { status -> main.post { onTtsInit(status) } }

        face.mood = RobotFaceView.Mood.SLEEPING
        subtitle.text = "Xin chào! Chạm vào mình để trò chuyện nhé."
        if (apiKey().isBlank()) showSettings()
    }

    // ---------------- Giọng nói (TTS) ----------------

    private fun onTtsInit(status: Int) {
        val engine = tts ?: return
        if (status != TextToSpeech.SUCCESS) {
            toast("Không khởi động được giọng đọc trên máy này.")
            return
        }
        val r = engine.setLanguage(Locale("vi", "VN"))
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
            toast("Máy chưa có giọng đọc tiếng Việt. Cài trong Cài đặt > Chuyển văn bản thành giọng nói.")
        }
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
    }

    private fun speak(raw: String) {
        val (mood, text) = parseReply(raw)
        face.mood = mood
        subtitle.text = text
        subtitle.scrollTo(0, 0)
        val engine = tts
        if (engine != null && ttsReady) {
            val spoken = text.take(TextToSpeech.getMaxSpeechInputLength() - 1)
            val res = engine.speak(spoken, TextToSpeech.QUEUE_FLUSH, null, "reply")
            if (res == TextToSpeech.ERROR) afterSpeaking()
        } else {
            // Không có giọng đọc: vẫn nhép miệng một lúc theo độ dài câu
            face.speaking = true
            main.postDelayed({ afterSpeaking() }, 1500L + text.length * 60L)
        }
    }

    private fun afterSpeaking() {
        face.speaking = false
        if (active) main.postDelayed({ if (active) listen() }, 400)
    }

    // ---------------- Nghe (nhận dạng giọng nói) ----------------

    private fun startConversation() {
        if (apiKey().isBlank()) {
            showSettings()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            showError("Máy chưa có dịch vụ nhận dạng giọng nói. Hãy cài hoặc cập nhật ứng dụng Google.")
            return
        }
        active = true
        listen()
    }

    private fun listen() {
        tts?.stop()
        face.speaking = false
        face.mood = RobotFaceView.Mood.LISTENING
        subtitle.text = "Mình đang nghe…"
        val rec = recognizer ?: SpeechRecognizer.createSpeechRecognizer(this).also {
            it.setRecognitionListener(listener)
            recognizer = it
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }
        rec.startListening(intent)
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {
            face.level = rmsdB
        }

        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {
            face.level = 0f
        }

        override fun onError(error: Int) {
            if (!active) return
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                    stopConversation("Mình không nghe thấy gì. Chạm vào mình để nói tiếp nhé.", RobotFaceView.Mood.NEUTRAL)
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                    showError("Ứng dụng cần quyền micro để nghe bạn nói.")
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                    showError("Lỗi mạng khi nhận dạng giọng nói.")
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                    recognizer?.cancel()
                    main.postDelayed({ if (active) listen() }, 600)
                }
                else -> showError("Lỗi nhận dạng giọng nói (mã $error). Chạm để thử lại.")
            }
        }

        override fun onResults(results: Bundle?) {
            if (!active) return
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.trim().orEmpty()
            if (text.isEmpty()) {
                stopConversation("Mình chưa nghe rõ. Chạm để nói lại nhé.", RobotFaceView.Mood.NEUTRAL)
            } else {
                ask(text)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!text.isNullOrBlank()) subtitle.text = "Bạn: $text"
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    // ---------------- Hỏi AI ----------------

    private fun ask(text: String) {
        face.mood = RobotFaceView.Mood.THINKING
        subtitle.text = "Bạn: $text"
        val client = gemini ?: GeminiClient(apiKey(), model()).also { gemini = it }
        worker.execute {
            val result = runCatching { client.ask(text) }
            main.post {
                if (!active) return@post
                result
                    .onSuccess { speak(it) }
                    .onFailure { showError(it.message ?: "Có lỗi xảy ra. Thử lại nhé.") }
            }
        }
    }

    // ---------------- Trạng thái ----------------

    private fun stopConversation(
        message: String = "Chạm vào mình để trò chuyện nhé.",
        mood: RobotFaceView.Mood = RobotFaceView.Mood.SLEEPING
    ) {
        active = false
        recognizer?.cancel()
        tts?.stop()
        face.speaking = false
        face.level = 0f
        face.mood = mood
        subtitle.text = message
    }

    private fun showError(message: String) {
        stopConversation(message, RobotFaceView.Mood.ERROR)
    }

    // ---------------- Cài đặt ----------------

    private fun apiKey(): String = prefs.getString("key", "").orEmpty()
    private fun model(): String = prefs.getString("model", DEFAULT_MODEL).orEmpty().ifBlank { DEFAULT_MODEL }

    private fun showSettings() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(8), dp(22), 0)
        }
        val info = TextView(this).apply {
            text = "Lấy API key miễn phí tại:\naistudio.google.com/apikey"
            setTextIsSelectable(true)
            setPadding(0, 0, 0, dp(8))
        }
        val keyInput = EditText(this).apply {
            setHint("Dán Gemini API key vào đây")
            setText(apiKey())
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        }
        val modelLabel = TextView(this).apply {
            text = "Model AI (để mặc định nếu không chắc):"
            setPadding(0, dp(12), 0, 0)
        }
        val modelInput = EditText(this).apply {
            setText(model())
            setSingleLine(true)
        }
        box.addView(info)
        box.addView(keyInput)
        box.addView(modelLabel)
        box.addView(modelInput)

        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Cài đặt Robo")
            .setView(box)
            .setPositiveButton("Lưu") { _, _ ->
                prefs.edit()
                    .putString("key", keyInput.text.toString().trim())
                    .putString("model", modelInput.text.toString().trim().ifEmpty { DEFAULT_MODEL })
                    .apply()
                gemini = null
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
            else showError("Cần quyền micro để robot nghe được bạn.")
        }
    }

    override fun onPause() {
        super.onPause()
        if (active) stopConversation()
    }

    override fun onDestroy() {
        recognizer?.destroy()
        recognizer = null
        tts?.shutdown()
        tts = null
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    companion object {
        private const val REQ_MIC = 1
        private const val DEFAULT_MODEL = "gemini-flash-latest"
        private val BG = 0xFF0B1020.toInt()
    }
}
