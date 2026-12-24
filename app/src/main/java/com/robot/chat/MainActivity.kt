package com.robot.chat

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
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
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.max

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

    // ----- Chế độ Live (thời gian thực) -----
    @Volatile private var live: LiveSession? = null
    private lateinit var liveMic: LiveMic
    private lateinit var stream: StreamPlayer
    private var liveUnavailable = false
    private var inCommMode = false
    @Volatile private var liveBargeIn = true
    private val liveUser = StringBuilder()
    private val liveRobot = StringBuilder()
    private val gate = NoiseGate()
    private var currentModel = ""
    private var robotTurnDone = true
    private var lastActivity = 0L
    private var lastUserTextAt = 0L
    private var lastAudioAt = 0L
    private var reconnects = 0

    // ----- Chế độ học -----
    private var mode = MODE_CHAT
    private var lesson: Lesson? = null
    private var teachPrompt: String? = null
    private val transcript = StringBuilder()
    private var endRequested = false
    private var finishing = false
    private lateinit var progress: Progress
    private fun isLearning() = mode == MODE_LESSON || mode == MODE_PLACEMENT || mode == MODE_REVIEW ||
        mode == MODE_LESSON_REVIEW || mode == MODE_DAILY || mode == MODE_GAME
    private var gameDef: GameDef? = null
    private var dailyJson: org.json.JSONObject? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        progress = Progress(this)
        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_CHAT
        when (mode) {
            MODE_PLACEMENT -> teachPrompt = TeachPrompts.placement()
            MODE_REVIEW -> teachPrompt = TeachPrompts.review(progress.mistakesText(12), progress.level)
            MODE_LESSON, MODE_LESSON_REVIEW -> {
                lesson = Curriculum.lesson(this, intent.getIntExtra(EXTRA_LESSON, 1))
                lesson?.let {
                    teachPrompt = if (mode == MODE_LESSON)
                        TeachPrompts.lesson(it, progress.level, progress.learnerNotes, progress.mistakesText(4))
                    else
                        TeachPrompts.lessonReview(it, progress.level, progress.learnerNotes, progress.mistakesText(3), progress.reviewCount(it.id))
                    vocabulary = (it.vocab.map { p -> p.first } + it.phrases.map { p -> p.first }).distinct()
                }
                if (lesson == null) mode = MODE_CHAT
            }
            MODE_GAME -> {
                gameDef = Games.def(this, intent.getStringExtra(EXTRA_GAME) ?: "")
                val g = gameDef
                if (g == null) mode = MODE_CHAT else {
                    teachPrompt = Games.prompt(this, g, progress)
                    vocabulary = Games.vocab(this, progress).map { it.first }
                }
            }
            MODE_DAILY -> {
                dailyJson = progress.dailyWords()
                val d = dailyJson
                if (d == null) mode = MODE_CHAT else {
                    teachPrompt = TeachPrompts.dailyPractice(d, progress.level)
                    vocabulary = TeachPrompts.dailyWordList(d)
                }
            }
        }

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
        if (isLearning()) {
            root.addView(TextView(this).apply {
                setTextColor(0xFFFFD45C.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(12), dp(16), 0)
                text = when (mode) {
                    MODE_PLACEMENT -> "Kiểm tra trình độ đầu vào"
                    MODE_REVIEW -> "Ôn tập lỗi sai"
                    MODE_DAILY -> "✨ Từ vựng hôm nay"
                    MODE_GAME -> "${gameDef?.icon} ${gameDef?.title}"
                    MODE_LESSON_REVIEW -> "🔁 Ôn tập Bài ${lesson?.id}: ${lesson?.title}"
                    else -> "Bài ${lesson?.id}: ${lesson?.title}"
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        root.addView(face, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val cardText = when {
            mode == MODE_DAILY -> dailyJson?.let { TeachPrompts.dailyCard(it) }
            mode == MODE_GAME -> gameDef?.let { "LUẬT CHƠI\n" + it.rules + "\n\nKỷ lục của bạn: " + progress.gameBest(it.id).let { b -> if (b < 0) "chưa có" else "$b điểm" } }
            else -> lesson?.card()
        }
        cardText?.let { ct ->
            val card = TextView(this).apply {
                setTextColor(0xFFDDE4F5.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                setBackgroundColor(0xFF141C33.toInt())
                text = ct
            }
            root.addView(ScrollView(this).apply { addView(card) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(190)).apply { setMargins(dp(12), 0, dp(12), 0) })
        }
        root.addView(subtitle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(if (isLearning()) 150 else 200)))
        micButton = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(18), dp(16), dp(18))
            visibility = if (holdMode()) android.view.View.VISIBLE else android.view.View.GONE
        }
        setMicIdle()
        root.addView(micButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { setMargins(dp(16), dp(4), dp(16), dp(8)) })
        root.addView(hintView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(root)

        micButton.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { pressMic(); true }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    if (ev.actionMasked == android.view.MotionEvent.ACTION_UP) v.performClick()
                    releaseMic(); true
                }
                else -> true
            }
        }

        face.setOnClickListener { if (active) stopConversation() else startConversation() }
        face.setOnLongClickListener { showSettings(); true }
        hintView.setOnClickListener {
            if (isLearning()) {
                finishLearning()
                return@setOnClickListener
            }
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

        liveMic = LiveMic(
            onChunk = { pcm, rms ->
                val s = live
                if (s != null && liveManual) {
                    // Nhấn giữ: chỉ gửi khi đang giữ nút (và thêm 0,3 giây sau khi thả để không mất chữ cuối)
                    if (holding || SystemClock.uptimeMillis() < tailUntil) s.sendAudio(pcm)
                } else if (s != null) {
                    val robotTalking = stream.playing
                    val out = gate.process(pcm, rms, robotTalking)
                    if (!liveBargeIn && robotTalking) s.sendAudio(ByteArray(pcm.size))
                    else out.forEach { s.sendAudio(it) }
                }
                val lv = (rms / 3000.0).toFloat().coerceIn(0f, 1f)
                main.post { if (!face.speaking) face.level = lv }
            },
            onError = { msg -> main.post { showError(msg) } }
        )
        stream = StreamPlayer(
            onLevel = { lv -> main.post { face.mouthLevel = lv } },
            onDrained = { main.post { onRobotFinishedSpeaking() } }
        )

        tts = TextToSpeech(this) { status -> main.post { onTtsInit(status) } }

        face.mood = RobotFaceView.Mood.SLEEPING
        updateHint()
        subtitle.text = when {
            isLearning() -> "Chạm vào tớ để bắt đầu buổi học nhé!"
            english() -> "Hey! I'm Robo. Tap me and let's practise English."
            else -> "Ê, tớ là Robo đây! Chạm vào tớ để tán gẫu nhé."
        }
        if (apiKey().isBlank() || mode == MODE_SETTINGS) showSettings()
        else if (holdMode() && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            // Kết nối sẵn để lúc bạn giữ nút là robot nghe được ngay
            main.postDelayed({ if (!active && !isFinishing) startConversation() }, 300)
        }
        if (holdMode()) subtitle.text = if (isLearning()) "Đợi tớ tí, rồi giữ nút micro để trả lời nhé!" else
            if (english()) "Hold the mic button and talk to me!" else "Giữ nút micro bên dưới để nói với tớ nhé!"
    }

    private fun updateHint() {
        if (isLearning()) {
            hintView.text = "⏹  Kết thúc buổi học và chấm điểm"
            hintView.setTextColor(Color.WHITE)
            hintView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            hintView.setBackgroundColor(0xFF2A3A66.toInt())
            hintView.setPadding(dp(16), dp(14), dp(16), dp(14))
            return
        }
        hintView.text = (if (english()) "Chế độ: Luyện tiếng Anh" else "Chế độ: Tiếng Việt") +
            " (chạm để đổi)\n" + (if (holdMode()) "Giữ nút micro để nói • Nhấn giữ robot để cài đặt"
            else "Chạm robot để nói • Nhấn giữ robot để cài đặt")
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
        reconnects = 0
        if (liveEnabled() && !liveUnavailable) startLive() else listen()
    }

    // ================= CHẾ ĐỘ LIVE =================

    private fun liveEnabled() = prefs.getBoolean("live", true)
    private fun bargeIn() = prefs.getBoolean("bargeIn", true)

    private fun liveModels(): List<String> {
        val saved = prefs.getString("liveModel38", "").orEmpty()
        return (listOf(saved).filter { it.isNotBlank() } + LiveSession.DEFAULT_MODELS).distinct()
    }

    // ----- Nhấn giữ để nói -----

    private lateinit var micButton: TextView
    @Volatile private var liveManual = false
    @Volatile private var holding = false
    @Volatile private var tailUntil = 0L
    private var pressedBeforeReady = false
    private var releasedAt = 0L

    private fun holdMode() = prefs.getInt("talkMode", 0) == 0

    private fun micStyle(text: String, color: Int) {
        micButton.text = text
        micButton.background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(30).toFloat()
            setColor(color)
        }
    }

    private fun setMicIdle() = micStyle("🎤  Nhấn giữ để nói", 0xFF1F6B4B.toInt())

    private fun pressMic() {
        if (!active) {
            pressedBeforeReady = true
            micStyle("⏳  Đang kết nối… giữ tiếp nhé", 0xFF6B5B1F.toInt())
            startConversation()
            return
        }
        val s = live
        if (s == null || !s.ready) {
            pressedBeforeReady = true
            micStyle("⏳  Đang kết nối… giữ tiếp nhé", 0xFF6B5B1F.toInt())
            return
        }
        beginHold(s)
    }

    private fun beginHold(s: LiveSession) {
        pressedBeforeReady = false
        stream.flush()
        face.speaking = false
        face.mouthLevel = -1f
        s.sendActivityStart()
        holding = true
        face.mood = RobotFaceView.Mood.LISTENING
        micStyle("🔴  Đang nghe… thả tay khi nói xong", 0xFFB03A48.toInt())
        lastActivity = SystemClock.uptimeMillis()
    }

    private fun releaseMic() {
        pressedBeforeReady = false
        if (!holding) {
            setMicIdle()
            return
        }
        holding = false
        val now = SystemClock.uptimeMillis()
        tailUntil = now + 300
        releasedAt = now + 300
        lastUserTextAt = now
        lastActivity = now
        face.mood = RobotFaceView.Mood.THINKING
        setMicIdle()
        val s = live
        main.postDelayed({ if (live === s) s?.sendActivityEnd() }, 330)
    }

    private fun startLive() {
        liveManual = holdMode()
        holding = false
        face.mood = RobotFaceView.Mood.THINKING
        face.speaking = false
        subtitle.text = if (english()) "Waking up…" else "Đợi tớ khởi động tí…"
        liveBargeIn = bargeIn()
        if (liveBargeIn) enterCommMode()
        stream.start(liveBargeIn)
        val mySession = session
        val s = LiveSession(apiKey(), liveListenerFor(mySession))
        live = s
        s.start(liveAttempts())
    }

    private fun post(mySession: Int, block: () -> Unit) {
        main.post { if (session == mySession && active) block() }
    }

    private fun liveAttempts(): List<Pair<String, org.json.JSONObject>> {
        val langs = if (english() || isLearning()) listOf("en-US", "vi-VN") else listOf("vi-VN", "en-US")
        fun setup(variant: Int) = LiveSession.buildSetup(
            voice(), english(), teachPrompt, !isLearning(), variant, langs, vocabulary,
            patient = isLearning(), manual = liveManual
        )
        val full = setup(0)
        val basic = setup(1)
        val models = liveModels()
        val list = ArrayList<Pair<String, org.json.JSONObject>>()
        // Model đã chạy được: thử bản đầy đủ rồi bản cơ bản; sau đó các model khác
        list.add(models[0] to full)
        list.add(models[0] to basic)
        for (m in models.drop(1)) list.add(m to full)
        for (m in models.drop(1)) list.add(m to basic)
        return list
    }

    /** Từ cần nhận diện chính xác (từ vựng bài học / từ trong ngày). */
    private var vocabulary: List<String> = emptyList()

    private fun noiseStrength() = prefs.getInt("noise", 1)

    private fun liveReady(model: String, variant: Int) {
        prefs.edit().putString("liveModel38", model).apply()
        currentModel = model
        if (!isLearning()) {
            updateHint()
            hintView.append("\nĐang dùng: $model")
        }
        gate.reset()
        gate.strength = noiseStrength()
        if (liveManual) {
            if (pressedBeforeReady) live?.let { beginHold(it) } else setMicIdle()
        }
        // Buổi học: robot chủ động mở đầu, không chờ người học nói trước
        if (isLearning() && reconnects == 0 && !pressedBeforeReady && !holding) {
            live?.sendText("(Người học đã sẵn sàng. Hãy chủ động chào và bắt đầu ngay.)")
        }
        flushExchange()
        liveUser.clear()
        liveRobot.clear()
        robotTurnDone = true
        face.mood = RobotFaceView.Mood.LISTENING
        if (reconnects == 0) subtitle.text = if (english()) "I'm here! Say something." else "Tớ đây! Nói gì đi nào."
        lastActivity = SystemClock.uptimeMillis()
        liveMic.start(liveBargeIn)
        scheduleIdleCheck(session)
    }

    private fun liveUserText(text: String) {
        if (robotTurnDone) {
            flushExchange()
            liveUser.clear()
            liveRobot.clear()
            robotTurnDone = false
        }
        liveUser.append(text)
        val now = SystemClock.uptimeMillis()
        lastUserTextAt = now
        lastActivity = now
        if (!face.speaking) face.mood = if (liveManual && !holding) RobotFaceView.Mood.THINKING else RobotFaceView.Mood.LISTENING
        renderLive()
        val mySession = session
        main.postDelayed({
            if (session == mySession && active && lastAudioAt < lastUserTextAt && !stream.playing &&
                SystemClock.uptimeMillis() - lastUserTextAt >= 800
            ) face.mood = RobotFaceView.Mood.THINKING
        }, 850)
    }

    private fun liveRobotText(text: String) {
        robotTurnDone = false
        liveRobot.append(text)
        lastActivity = SystemClock.uptimeMillis()
        if (isLearning() && isEndPhrase(liveRobot.toString())) endRequested = true
        face.mood = moodFor(liveRobot.toString())
        renderLive()
    }

    private fun liveAudioArrived() {
        val now = SystemClock.uptimeMillis()
        // Đo độ trễ: từ chữ cuối cùng bạn nói tới lúc robot bắt đầu trả lời
        val ref = if (liveManual) releasedAt else lastUserTextAt
        if (!isLearning() && lastAudioAt < ref && ref > 0) {
            val sec = (now - ref).coerceAtLeast(0) / 1000.0
            updateHint()
            hintView.append(String.format(java.util.Locale.US, "\n⏱ Robot phản hồi sau %.1f giây · %s", sec, currentModel))
        }
        lastAudioAt = now
        lastActivity = now
        if (!face.speaking) {
            face.speaking = true
            face.mouthLevel = 0f
            face.mood = moodFor(liveRobot.toString())
        }
    }

    private fun onRobotFinishedSpeaking() {
        if (live == null) return
        face.speaking = false
        face.mouthLevel = -1f
        if (endRequested) {
            finishLearning()
            return
        }
        lastActivity = SystemClock.uptimeMillis()
        val mySession = session
        main.postDelayed({
            if (session == mySession && active && !stream.playing) face.mood = RobotFaceView.Mood.LISTENING
        }, 700)
    }

    private fun renderLive() {
        val sb = SpannableStringBuilder()
        val user = cleanHeard(liveUser.toString().trim())
        if (user.isNotEmpty()) appendHeard(sb, user)
        sb.append(liveRobot.toString().trim())
        subtitle.text = sb
        val layout = subtitle.layout
        if (layout != null) {
            val overflow = layout.height - (subtitle.height - subtitle.paddingTop - subtitle.paddingBottom)
            subtitle.scrollTo(0, max(0, overflow))
        }
    }

    private fun moodFor(text: String): RobotFaceView.Mood {
        val t = text.lowercase()
        return when {
            listOf("để tớ tra", "để tớ xem", "let me check", "hold on").any { it in t } && t.length < 60 -> RobotFaceView.Mood.THINKING
            listOf("xin lỗi", "tiếc", "buồn", "sorry", "sad", "unfortunately").any { it in t } -> RobotFaceView.Mood.SAD
            listOf("wow", "trời", "thật á", "really?", "no way", "what?!", "ồ").any { it in t } -> RobotFaceView.Mood.SURPRISED
            else -> RobotFaceView.Mood.HAPPY
        }
    }

    private fun scheduleIdleCheck(mySession: Int) {
        main.postDelayed({
            if (session != mySession || !active || live == null) return@postDelayed
            if (!stream.playing && SystemClock.uptimeMillis() - lastActivity > IDLE_MS) {
                stopConversation(
                    if (english()) "You went quiet, so I'm napping. Tap to wake me up!" else "Cậu im lâu quá nên tớ đi ngủ đây. Chạm để gọi tớ dậy nhé!",
                    RobotFaceView.Mood.SLEEPING
                )
            } else scheduleIdleCheck(mySession)
        }, 5000)
    }

    private fun liveFailed(reason: String) {
        cleanupLive()
        liveUnavailable = true
        toast(
            "Chế độ nhanh (Live) chưa dùng được: ${reason.take(150)}\nTớ chuyển sang chế độ thường."
        )
        listen()
    }

    private fun liveClosed(reason: String) {
        if (reconnects < 3) {
            reconnects++
            liveMic.stop()
            live?.close()
            live = null
            val s = LiveSession(apiKey(), liveListenerFor(session))
            live = s
            s.start(liveAttempts())
        } else {
            showError("Mất kết nối với AI: ${reason.take(150)}")
        }
    }

    private fun liveListenerFor(mySession: Int) = object : LiveSession.Listener {
        override fun onReady(model: String, setupIndex: Int) = post(mySession) { liveReady(model, setupIndex) }
        override fun onUserText(text: String) = post(mySession) { liveUserText(text) }
        override fun onRobotText(text: String) = post(mySession) { liveRobotText(text) }
        override fun onAudio(pcm: ByteArray, rate: Int) {
            stream.enqueue(pcm)
            post(mySession) { liveAudioArrived() }
        }
        override fun onInterrupted() {
            stream.flush()
            post(mySession) { robotTurnDone = true }
        }
        override fun onTurnComplete() = post(mySession) {
            robotTurnDone = true
            lastActivity = SystemClock.uptimeMillis()
        }
        override fun onFailed(reason: String) = post(mySession) { liveFailed(reason) }
        override fun onClosed(reason: String) = post(mySession) { liveClosed(reason) }
    }

    private fun cleanupLive() {
        holding = false
        pressedBeforeReady = false
        if (::micButton.isInitialized) setMicIdle()
        liveMic.stop()
        live?.close()
        live = null
        stream.stop()
        exitCommMode()
    }

    /** Chế độ "cuộc gọi" để điện thoại tự khử tiếng vọng, phát qua loa ngoài. */
    private fun enterCommMode() {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        try {
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            if (Build.VERSION.SDK_INT >= 31) {
                val hasHeadset = am.availableCommunicationDevices.any {
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        it.type == AudioDeviceInfo.TYPE_USB_HEADSET || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                }
                if (!hasHeadset) {
                    am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                        ?.let { am.setCommunicationDevice(it) }
                }
            } else {
                @Suppress("DEPRECATION")
                if (!am.isWiredHeadsetOn) am.isSpeakerphoneOn = true
            }
            volumeControlStream = AudioManager.STREAM_VOICE_CALL
            inCommMode = true
        } catch (_: Exception) {
        }
    }

    private fun exitCommMode() {
        if (!inCommMode) return
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        try {
            if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
            else {
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = false
            }
            am.mode = AudioManager.MODE_NORMAL
        } catch (_: Exception) {
        }
        volumeControlStream = AudioManager.USE_DEFAULT_STREAM_TYPE
        inCommMode = false
    }

    // ================= CHẾ ĐỘ THƯỜNG (dự phòng) =================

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
        val client = gemini ?: GeminiClient(apiKey(), model(), english(), voice(), teachPrompt).also { gemini = it }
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
        sb.append(if (english()) "You: " else "Cậu: ").append(cleanHeard(heard)).append("\n")
        sb.setSpan(ForegroundColorSpan(0xFF8FA0C8.toInt()), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(RelativeSizeSpan(0.72f), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun showReply(reply: Reply) {
        face.mood = reply.mood
        if (isLearning()) {
            transcript.append("Learner: ").append(cleanHeard(reply.heard)).append("\nRobo: ").append(reply.text).append('\n')
            if (isEndPhrase(reply.text)) endRequested = true
        }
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
        if (endRequested) {
            finishLearning()
            return
        }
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
        cleanupLive()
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

    // ---------------- Kết thúc buổi học và chấm điểm ----------------

    /**
     * Người học chỉ nói tiếng Anh hoặc tiếng Việt. Nếu bộ chép lời ra chữ Thái, Trung, Hàn...
     * thì đó là tiếng Anh phát âm chưa chuẩn: không hiện chữ lạ nữa.
     */
    private fun cleanHeard(text: String): String {
        if (text.isEmpty()) return text
        val foreign = FOREIGN_SCRIPT.findAll(text).count()
        if (foreign == 0) return text
        val kept = text.replace(FOREIGN_SCRIPT, "").replace(Regex("\\s+"), " ").trim()
        return if (kept.length >= 3) "$kept (…chưa rõ)" else "(phát âm chưa rõ, Robo đang đoán ý cậu…)"
    }

    private fun isEndPhrase(text: String): Boolean {
        val t = text.lowercase()
        return "bài học hôm nay kết thúc" in t || "bài kiểm tra kết thúc" in t || "trò chơi kết thúc" in t
    }

    private fun flushExchange() {
        if (!isLearning()) return
        val u = cleanHeard(liveUser.toString().trim())
        val r = liveRobot.toString().trim()
        if (u.isEmpty() && r.isEmpty()) return
        transcript.append("Learner: ").append(u).append("\nRobo: ").append(r).append('\n')
        liveUser.clear()
        liveRobot.clear()
    }

    private fun finishLearning() {
        if (finishing) return
        flushExchange()
        endRequested = false
        if (active) stopConversation("Buổi học đã xong!", RobotFaceView.Mood.HAPPY)
        val text = transcript.toString().trim()
        if (!text.contains("Learner: ") || text.replace(Regex("Learner: \\s*\\n"), "").length < 40) {
            AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Chưa có gì để chấm")
                .setMessage("Cậu chưa nói gì trong buổi này nên tớ chưa chấm được. Thoát nhé?")
                .setPositiveButton("Thoát") { _, _ -> finish() }
                .setNegativeButton("Học tiếp", null)
                .show()
            return
        }
        finishing = true
        val waiting = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Robo đang chấm bài…")
            .setMessage("Đợi tớ vài giây nhé.")
            .setCancelable(false)
            .show()
        val kind = when (mode) {
            MODE_PLACEMENT -> "Bài kiểm tra trình độ đầu vào"
            MODE_REVIEW -> "Buổi ôn tập lỗi sai"
            MODE_LESSON_REVIEW -> "Buổi ôn tập phản xạ của bài đã học"
            MODE_DAILY -> "Buổi học từ vựng trong ngày"
            MODE_GAME -> "Trò chơi luyện nói \"${gameDef?.title}\" (chấm theo mức độ người chơi nói đúng, phản xạ và cố gắng)"
            else -> "Bài học"
        }
        val title = lesson?.let { "Bài ${it.id}: ${it.title}" }.orEmpty()
        val client = GeminiClient(apiKey(), model(), false, voice())
        worker.execute {
            val result = runCatching { client.evaluate(TeachPrompts.evaluation(kind, text.takeLast(30000), title)) }
            main.post {
                waiting.dismiss()
                finishing = false
                result.onSuccess { showResult(it) }.onFailure { e ->
                    AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                        .setTitle("Chưa chấm được")
                        .setMessage(e.message ?: "Có lỗi xảy ra.")
                        .setPositiveButton("Thử lại") { _, _ -> finishLearning() }
                        .setNegativeButton("Thoát") { _, _ -> finish() }
                        .show()
                }
            }
        }
    }

    private fun showResult(r: org.json.JSONObject) {
        val score = r.optInt("score", 0).coerceIn(0, 100)
        val mistakes = r.optJSONArray("mistakes")
        val level = r.optString("level").trim()
        val notes = r.optString("notes").trim()
        progress.markStudiedToday()
        when (mode) {
            MODE_PLACEMENT -> {
                if (level.isNotEmpty()) progress.level = level
                progress.startLesson = r.optInt("start_lesson", 1).coerceIn(1, Curriculum.lessons(this).size)
                progress.placementDone = true
                if (notes.isNotEmpty()) progress.learnerNotes = notes
            }
            MODE_REVIEW -> {
                progress.clearMistakes()
                if (notes.isNotEmpty()) progress.learnerNotes = notes
            }
            MODE_LESSON_REVIEW -> {
                lesson?.let { progress.markLessonStudied(it.id, score >= 60, isReview = true) }
                if (notes.isNotEmpty()) progress.learnerNotes = notes
            }
            MODE_GAME -> {
                gameDef?.let { if (progress.saveGameBest(it.id, score)) Toast.makeText(this, "🏆 Kỷ lục mới!", Toast.LENGTH_LONG).show() }
            }
            MODE_DAILY -> {
                progress.markDailyDone()
                dailyJson?.let { progress.addLearnedWords(TeachPrompts.dailyWordList(it)) }
            }
            else -> {
                lesson?.let {
                    progress.saveScore(it.id, score)
                    progress.markLessonStudied(it.id, score >= 60, isReview = false)
                }
                if (notes.isNotEmpty()) progress.learnerNotes = notes
                if (level.isNotEmpty() && progress.level.isBlank()) progress.level = level
            }
        }
        progress.addMistakes(mistakes)

        val sb = StringBuilder()
        if (mode == MODE_PLACEMENT) {
            sb.append("Trình độ của cậu: ").append(level.ifEmpty { "A0" }).append('\n')
            sb.append("Bắt đầu học từ: Bài ").append(progress.startLesson).append("\n\n")
        } else {
            sb.append("Điểm: ").append(score).append("/100").append(if (score >= 60) "  ✅ Đạt" else "  ❌ Cần học lại").append("\n\n")
        }
        sb.append(r.optString("summary")).append('\n')
        if (mistakes != null && mistakes.length() > 0) {
            sb.append("\nLỗi cần nhớ:\n")
            for (i in 0 until mistakes.length()) {
                val m = mistakes.optJSONObject(i) ?: continue
                sb.append("✗ ").append(m.optString("wrong")).append("\n✓ ").append(m.optString("right"))
                val n = m.optString("note")
                if (n.isNotBlank()) sb.append("\n   ").append(n)
                sb.append("\n\n")
            }
        }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(when (mode) { MODE_PLACEMENT -> "Kết quả kiểm tra"; MODE_GAME -> "Kết quả trò chơi"; else -> "Kết quả buổi học" })
            .setMessage(sb.toString().trim())
            .setCancelable(false)
            .setPositiveButton("Xong") { _, _ -> finish() }
            .show()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (isLearning() && transcript.isNotEmpty() || isLearning() && liveUser.isNotEmpty()) {
            finishLearning()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    // ---------------- Cài đặt ----------------

    private fun apiKey(): String = prefs.getString("key", "").orEmpty()
    private fun model(): String = prefs.getString("model", DEFAULT_MODEL).orEmpty().ifBlank { DEFAULT_MODEL }
    private fun english(): Boolean = !isLearning() && prefs.getBoolean("english", false)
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
        val liveBox = CheckBox(this).apply {
            text = "Chế độ nhanh (Gemini Live): trò chuyện thời gian thực"
            isChecked = liveEnabled()
        }
        val noiseGroup = RadioGroup(this)
        listOf("Nhẹ (phòng yên tĩnh)", "Vừa (khuyên dùng)", "Mạnh (nơi ồn: quán cà phê, ngoài đường)").forEachIndexed { i, t ->
            noiseGroup.addView(RadioButton(this).apply { id = 3000 + i; text = t })
        }
        noiseGroup.check(3000 + noiseStrength())
        val talkGroup = RadioGroup(this)
        listOf("Nhấn giữ nút micro để nói (ghi đủ lời, phản hồi nhanh nhất)", "Tự động nghe, rảnh tay (phải chờ khoảng lặng)").forEachIndexed { i, t ->
            talkGroup.addView(RadioButton(this).apply { id = 4000 + i; text = t })
        }
        talkGroup.check(4000 + prefs.getInt("talkMode", 0))
        val bargeBox = CheckBox(this).apply {
            text = "Cho phép nói chen ngắt lời robot (phát loa ngoài kiểu cuộc gọi; tắt nếu robot tự ngắt lời mình)"
            isChecked = bargeIn()
        }

        box.addView(info)
        box.addView(keyInput)
        box.addView(label("Chế độ"))
        box.addView(modeGroup)
        box.addView(label("Cách nói chuyện"))
        box.addView(talkGroup)
        box.addView(label("Tốc độ"))
        box.addView(liveBox)
        box.addView(bargeBox)
        box.addView(label("Lọc tiếng ồn (chống bị tiếng ồn ngắt lời)"))
        box.addView(noiseGroup)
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
                    .putBoolean("live", liveBox.isChecked)
                    .putBoolean("bargeIn", bargeBox.isChecked)
                    .putInt("noise", (noiseGroup.checkedRadioButtonId - 3000).coerceIn(0, 2))
                    .putInt("talkMode", (talkGroup.checkedRadioButtonId - 4000).coerceIn(0, 1))
                    .apply()
                liveUnavailable = false
                micButton.visibility = if (holdMode()) android.view.View.VISIBLE else android.view.View.GONE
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
        cleanupLive()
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
        private const val IDLE_MS = 90_000L
        /** Các hệ chữ không phải Latin/tiếng Việt: Thái, Lào, Khmer, Myanmar, Trung, Nhật, Hàn, Kirin, Ả Rập, Hebrew, Devanagari... */
        private val FOREIGN_SCRIPT = Regex("[\\u0400-\\u04FF\\u0590-\\u06FF\\u0900-\\u0DFF\\u0E00-\\u0EFF\\u1000-\\u109F\\u1780-\\u17FF\\u3040-\\u30FF\\u3400-\\u9FFF\\uAC00-\\uD7AF]")
        const val EXTRA_MODE = "mode"
        const val EXTRA_LESSON = "lesson"
        const val MODE_CHAT = "chat"
        const val MODE_LESSON = "lesson"
        const val MODE_PLACEMENT = "placement"
        const val MODE_REVIEW = "review"
        const val MODE_SETTINGS = "settings"
        const val MODE_LESSON_REVIEW = "lessonReview"
        const val MODE_DAILY = "daily"
        const val MODE_GAME = "game"
        const val EXTRA_GAME = "game"
        private val BG = 0xFF0B1020.toInt()
    }
}
