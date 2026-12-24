package com.robot.chat

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

/** Ba trò chơi chạm, chạy hoàn toàn trên máy: lật thẻ, nghe chọn nghĩa, xếp câu. */
class TapGameActivity : Activity() {

    private lateinit var root: LinearLayout
    private lateinit var area: LinearLayout
    private lateinit var status: TextView
    private lateinit var progress: Progress
    private lateinit var game: GameDef
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        progress = Progress(this)
        game = Games.def(this, intent.getStringExtra(EXTRA_GAME) ?: "match") ?: run { finish(); return }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(HomeActivity.BG)
            fitsSystemWindows = true
            addView(root)
        })
        root.addView(text("${game.icon}  ${game.title}", 22f, Color.WHITE, true))
        status = text("", 15f, 0xFFFFD45C.toInt()).apply { setPadding(0, dp(4), 0, dp(12)) }
        root.addView(status)
        area = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(area)
        tts = TextToSpeech(this) { st ->
            main.post {
                if (st == TextToSpeech.SUCCESS) {
                    tts?.setLanguage(Locale.US)
                    tts?.setSpeechRate(0.85f)
                    ttsReady = true
                    if (game.id == "listen" && listenIndex == 0 && listenQuestions.isNotEmpty()) say(listenQuestions[0].first)
                }
            }
        }
        when (game.id) {
            "match" -> startMatch()
            "listen" -> startListen()
            else -> startScramble()
        }
    }

    // ================= LẬT THẺ GHÉP CẶP =================

    private class Card(val pair: Int, val label: String, val view: TextView) { var open = false; var done = false }
    private val cards = ArrayList<Card>()
    private var first: Card? = null
    private var busy = false
    private var moves = 0
    private var matched = 0
    private var startAt = 0L

    private fun startMatch() {
        area.removeAllViews()
        cards.clear(); first = null; busy = false; moves = 0; matched = 0
        startAt = SystemClock.uptimeMillis()
        val words = Games.vocab(this, progress).shuffled().take(6)
        val labels = words.flatMapIndexed { i, (en, vi) -> listOf(i to en, i to vi) }.shuffled()
        var row: LinearLayout? = null
        labels.forEachIndexed { idx, (pair, label) ->
            if (idx % 3 == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                area.addView(row)
            }
            val v = TextView(this).apply {
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setPadding(dp(6), dp(6), dp(6), dp(6))
                minHeight = dp(92)
            }
            val c = Card(pair, label, v)
            styleCard(c)
            v.setOnClickListener { flip(c) }
            row?.addView(v, LinearLayout.LayoutParams(0, dp(96), 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
            cards.add(c)
        }
        updateMatchStatus()
    }

    private fun styleCard(c: Card) {
        c.view.text = if (c.open || c.done) c.label else "?"
        c.view.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (c.open || c.done) 15f else 30f)
        c.view.background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(when { c.done -> 0xFF1F6B4B.toInt(); c.open -> 0xFF3D4F8A.toInt(); else -> 0xFF2A3A66.toInt() })
        }
    }

    private fun flip(c: Card) {
        if (busy || c.open || c.done) return
        c.open = true
        styleCard(c)
        val f = first
        if (f == null) {
            first = c
            if (c.label.any { it in 'a'..'z' || it in 'A'..'Z' } && isEnglish(c)) say(c.label)
            return
        }
        moves++
        first = null
        if (f.pair == c.pair) {
            f.done = true; c.done = true
            styleCard(f); styleCard(c)
            matched++
            val en = if (isEnglish(f)) f.label else c.label
            say(en)
            updateMatchStatus()
            if (matched == 6) main.postDelayed({ finishMatch() }, 600)
        } else {
            busy = true
            updateMatchStatus()
            main.postDelayed({
                f.open = false; c.open = false
                styleCard(f); styleCard(c)
                busy = false
            }, 800)
        }
    }

    /** Thẻ tiếng Anh là thẻ có nhãn trùng với từ tiếng Anh trong cặp. */
    private fun isEnglish(c: Card): Boolean =
        Games.vocab(this, progress).any { it.first == c.label }

    private fun updateMatchStatus() {
        status.text = "Đã ghép: $matched/6   •   Lượt lật: $moves"
    }

    private fun finishMatch() {
        val sec = (SystemClock.uptimeMillis() - startAt) / 1000
        val score = (100 - (moves - 6) * 5 - (sec / 4).toInt()).coerceIn(10, 100)
        done(score, "Ghép xong 6 cặp sau $moves lượt lật, $sec giây.") { startMatch() }
    }

    // ================= NGHE VÀ CHỌN NGHĨA =================

    private var listenQuestions: List<Pair<String, String>> = emptyList()
    private var listenIndex = 0
    private var listenScore = 0
    private var answered = false

    private fun startListen() {
        val pool = Games.vocab(this, progress)
        listenQuestions = pool.shuffled().take(10)
        listenIndex = 0
        listenScore = 0
        showListenQuestion(pool)
    }

    private fun showListenQuestion(pool: List<Pair<String, String>> = Games.vocab(this, progress)) {
        area.removeAllViews()
        answered = false
        val (en, vi) = listenQuestions[listenIndex]
        status.text = "Câu ${listenIndex + 1}/${listenQuestions.size}   •   Điểm: $listenScore"
        area.addView(button("🔊  Nghe lại", 0xFF3D2F6B.toInt()) { say(en) }.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f) })
        area.addView(text("Từ bạn nghe được nghĩa là gì?", 15f, 0xFFC8D0E8.toInt()).apply { setPadding(0, dp(14), 0, dp(6)) })
        val options = (pool.map { it.second }.filter { it != vi }.distinct().shuffled().take(3) + vi).shuffled()
        val reveal = text("", 16f, Color.WHITE).apply { setPadding(0, dp(10), 0, 0) }
        options.forEach { opt ->
            val b = button(opt, 0xFF2A3A66.toInt()) {}
            b.setOnClickListener {
                if (answered) return@setOnClickListener
                answered = true
                val right = opt == vi
                if (right) listenScore += 10
                setBg(b, if (right) 0xFF1F6B4B.toInt() else 0xFFB03A48.toInt())
                reveal.text = (if (right) "✅ Chính xác! " else "❌ Đáp án: $vi. ") + "Từ: $en"
                status.text = "Câu ${listenIndex + 1}/${listenQuestions.size}   •   Điểm: $listenScore"
                main.postDelayed({
                    listenIndex++
                    if (listenIndex >= listenQuestions.size) done(listenScore, "Bạn nghe đúng ${listenScore / 10}/${listenQuestions.size} từ.") { startListen() }
                    else { showListenQuestion(); say(listenQuestions[listenIndex].first) }
                }, if (right) 900 else 1800)
            }
            area.addView(b)
        }
        area.addView(reveal)
        if (listenIndex == 0 && ttsReady) say(en)
    }

    // ================= XẾP CÂU =================

    private var sentences: List<Pair<String, String>> = emptyList()
    private var sIndex = 0
    private var sScore = 0
    private var mistakesThis = 0

    private fun startScramble() {
        sentences = Games.phrases(this, progress)
            .filter { it.first.split(" ").size in 3..9 && !it.first.contains("…") && !it.first.contains("/") }
            .shuffled().take(6)
        sIndex = 0
        sScore = 0
        showSentence()
    }

    private fun tokens(s: String) = s.split(" ").filter { it.isNotBlank() }
    private fun norm(s: String) = s.lowercase().replace(Regex("[^a-z0-9' ]"), "").replace(Regex("\\s+"), " ").trim()

    private fun showSentence() {
        area.removeAllViews()
        mistakesThis = 0
        val (en, vi) = sentences[sIndex]
        status.text = "Câu ${sIndex + 1}/${sentences.size}   •   Điểm: $sScore"
        area.addView(text("Xếp thành câu tiếng Anh có nghĩa:", 14f, 0xFFC8D0E8.toInt()))
        area.addView(text("“$vi”", 18f, 0xFFFFD45C.toInt(), true).apply { setPadding(0, dp(4), 0, dp(12)) })
        val built = ArrayList<String>()
        val answer = text("…", 19f, Color.WHITE).apply {
            setPadding(dp(14), dp(14), dp(14), dp(14))
            minHeight = dp(70)
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(0xFF141C33.toInt()) }
        }
        area.addView(answer)
        val chipsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(10), 0, 0) }
        area.addView(chipsBox)
        val words = tokens(en).shuffled()
        val chips = ArrayList<TextView>()
        var row: LinearLayout? = null
        words.forEachIndexed { i, w ->
            if (i % 3 == 0) { row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }; chipsBox.addView(row) }
            val chip = button(w, 0xFF3D4F8A.toInt()) {}
            chip.setOnClickListener {
                if (chip.visibility != View.VISIBLE) return@setOnClickListener
                built.add(w)
                chip.visibility = View.INVISIBLE
                answer.text = built.joinToString(" ")
                if (built.size == words.size) checkSentence(en, built, answer, chips)
            }
            chips.add(chip)
            row?.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        }
        area.addView(text("↺  Xếp lại", 15f, 0xFF7FB0FF.toInt()).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, 0)
            setOnClickListener {
                built.clear(); answer.text = "…"
                chips.forEach { it.visibility = View.VISIBLE }
            }
        })
    }

    private fun checkSentence(en: String, built: List<String>, answer: TextView, chips: List<TextView>) {
        if (norm(built.joinToString(" ")) == norm(en)) {
            val pts = (20 - mistakesThis * 5).coerceAtLeast(5)
            sScore += pts
            answer.text = "✅ $en  (+$pts)"
            say(en)
            main.postDelayed({
                sIndex++
                if (sIndex >= sentences.size) done((sScore * 100 / (sentences.size * 20)).coerceIn(0, 100), "Bạn xếp đúng ${sentences.size} câu.") { startScramble() }
                else showSentence()
            }, 1600)
        } else {
            mistakesThis++
            answer.text = "❌ Chưa đúng, thử lại nhé!"
            main.postDelayed({
                (built as? ArrayList<String>)?.clear()
                answer.text = "…"
                chips.forEach { it.visibility = View.VISIBLE }
            }, 1100)
        }
    }

    // ================= KẾT THÚC =================

    private fun done(score: Int, summary: String, again: () -> Unit) {
        progress.markStudiedToday()
        val record = progress.saveGameBest(game.id, score)
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(if (record) "🏆 Kỷ lục mới!" else "🎉 Hoàn thành!")
            .setMessage("Điểm: $score/100\n$summary\nKỷ lục của bạn: ${progress.gameBest(game.id)}")
            .setCancelable(false)
            .setPositiveButton("Chơi lại") { _, _ -> again() }
            .setNegativeButton("Thoát") { _, _ -> finish() }
            .show()
    }

    private fun say(t: String) {
        if (ttsReady) tts?.speak(t, TextToSpeech.QUEUE_FLUSH, null, "g")
    }

    private fun setBg(v: View, color: Int) {
        v.background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(color) }
    }

    private fun button(label: String, color: Int, onClick: () -> Unit) = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(14), dp(12), dp(14))
        background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(color) }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { setMargins(0, dp(4), 0, dp(4)) }
        setOnClickListener { onClick() }
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    override fun onDestroy() {
        tts?.shutdown()
        super.onDestroy()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_GAME = "game"
    }
}
