package com.robot.chat

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors

/** Từ vựng thú vị mỗi ngày: 5 từ theo chủ đề, phiên âm, ví dụ, mẹo nhớ, nghe phát âm, luyện với Robo. */
class DailyActivity : Activity() {

    private lateinit var list: LinearLayout
    private lateinit var progress: Progress
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var loading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        progress = Progress(this)
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(HomeActivity.BG)
            fitsSystemWindows = true
            addView(list)
        })
        tts = TextToSpeech(this) { status ->
            main.post {
                if (status == TextToSpeech.SUCCESS) {
                    tts?.setLanguage(Locale.US)
                    tts?.setSpeechRate(0.85f)
                    ttsReady = true
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val words = progress.dailyWords()
        if (words != null) show(words) else generate()
    }

    private fun generate() {
        if (loading) return
        val key = getSharedPreferences("robot", Context.MODE_PRIVATE).getString("key", "").orEmpty()
        if (key.isBlank()) {
            list.removeAllViews()
            list.addView(text("Cần nhập API key trước (màn hình chính → ⚙ Cài đặt).", 16f, Color.WHITE))
            return
        }
        loading = true
        list.removeAllViews()
        list.addView(text("✨ Robo đang chọn từ vựng thú vị cho hôm nay…", 17f, Color.WHITE).apply { setPadding(0, dp(40), 0, 0) })
        val model = getSharedPreferences("robot", Context.MODE_PRIVATE).getString("model", "gemini-2.5-flash").orEmpty().ifBlank { "gemini-2.5-flash" }
        val client = GeminiClient(key, model, false, "Puck")
        val prompt = TeachPrompts.dailyGenerate(TeachPrompts.dailyTheme(), progress.level, progress.learnedWords())
        worker.execute {
            val result = runCatching { client.evaluate(prompt) }
            main.post {
                loading = false
                result.onSuccess {
                    if ((it.optJSONArray("words")?.length() ?: 0) == 0) showError("AI chưa trả về từ nào. Thử lại nhé.")
                    else {
                        progress.saveDailyWords(it)
                        show(it)
                    }
                }.onFailure { showError(it.message ?: "Có lỗi xảy ra.") }
            }
        }
    }

    private fun showError(msg: String) {
        list.removeAllViews()
        list.addView(text(msg, 16f, 0xFFFF8A95.toInt()).apply { setPadding(0, dp(40), 0, dp(16)) })
        list.addView(button("Thử lại", 0xFF2A3A66.toInt()) { generate() })
    }

    private fun show(json: JSONObject) {
        list.removeAllViews()
        list.addView(text("✨ Từ vựng hôm nay", 24f, Color.WHITE, bold = true))
        list.addView(text("Chủ đề: ${json.optString("theme")}" + if (progress.dailyDoneToday()) "   ✅ Đã luyện" else "",
            15f, 0xFFFFD45C.toInt()).apply { setPadding(0, dp(2), 0, dp(12)) })

        val arr = json.optJSONArray("words")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val w = arr.optJSONObject(i) ?: continue
                list.addView(wordCard(w))
            }
        }
        list.addView(button("🎤  Luyện với Robo (5–8 phút)", 0xFF1F6B4B.toInt()) {
            startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_MODE, MainActivity.MODE_DAILY))
        })
        list.addView(text("🔄 Đổi bộ từ khác", 14f, 0xFF7FB0FF.toInt()).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, 0)
            setOnClickListener {
                progress.addLearnedWords(TeachPrompts.dailyWordList(json))
                generate()
            }
        })
    }

    private fun wordCard(w: JSONObject): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(0xFF141C33.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(0, dp(5), 0, dp(5)) }
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(text(w.optString("word"), 22f, Color.WHITE, bold = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(text("🔊", 26f, Color.WHITE).apply {
            setPadding(dp(12), 0, dp(4), 0)
            setOnClickListener { say(w.optString("word") + ". " + w.optString("example")) }
        })
        box.addView(head)
        box.addView(text("${w.optString("ipa")}   ·   ${w.optString("type")}", 14f, 0xFF8FA0C8.toInt()))
        box.addView(text(w.optString("meaning"), 16f, 0xFFFFD45C.toInt()).apply { setPadding(0, dp(6), 0, dp(6)) })
        box.addView(text("“${w.optString("example")}”", 15f, Color.WHITE).apply {
            setOnClickListener { say(w.optString("example")) }
        })
        box.addView(text(w.optString("example_vi"), 14f, 0xFFC8D0E8.toInt()))
        val tip = w.optString("tip")
        if (tip.isNotBlank()) box.addView(text("💡 $tip", 14f, 0xFF9FE3B8.toInt()).apply { setPadding(0, dp(8), 0, 0) })
        return box
    }

    private fun say(t: String) {
        val engine = tts
        if (engine == null || !ttsReady) {
            Toast.makeText(this, "Giọng đọc đang khởi động, thử lại sau giây lát.", Toast.LENGTH_SHORT).show()
            return
        }
        engine.speak(t, TextToSpeech.QUEUE_FLUSH, null, "word")
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun button(label: String, color: Int, onClick: () -> Unit) = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(16), dp(16), dp(16))
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(color)
        }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { setMargins(0, dp(14), 0, 0) }
        setOnClickListener { onClick() }
    }

    override fun onDestroy() {
        tts?.shutdown()
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
