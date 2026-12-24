package com.robot.chat

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Khu học: kiểm tra đầu vào, danh sách bài, ôn lỗi sai, tiến độ. */
class LearnActivity : Activity() {

    private lateinit var list: LinearLayout
    private lateinit var progress: Progress

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        progress = Progress(this)
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(HomeActivity.BG)
            fitsSystemWindows = true
            addView(list)
        }
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        build()
    }

    private fun build() {
        list.removeAllViews()
        val lessons = Curriculum.lessons(this)

        list.addView(text("📚 Học tiếng Anh giao tiếp", 24f, Color.WHITE, bold = true))
        list.addView(text("Giáo trình 30 bài • từ con số 0 đến A2", 14f, 0xFF8FA0C8.toInt()).apply { setPadding(0, dp(2), 0, dp(12)) })

        // Thẻ tiến độ
        val level = progress.level.ifBlank { "Chưa kiểm tra" }
        val done = lessons.count { progress.score(it.id) >= 60 }
        list.addView(card(0xFF141C33.toInt()) {
            addView(text("Trình độ: $level", 16f, Color.WHITE, bold = true))
            addView(text("Đã đạt: $done/${lessons.size} bài   •   🔥 Chuỗi: ${progress.streak} ngày", 14f, 0xFFC8D0E8.toInt()))
            if (progress.learnerNotes.isNotBlank()) {
                addView(text("Robo nhận xét: ${progress.learnerNotes}", 13f, 0xFF8FA0C8.toInt()).apply { setPadding(0, dp(6), 0, 0) })
            }
        })

        list.addView(action(
            if (progress.dailyDoneToday()) "✨  Từ vựng hôm nay  ✅" else "✨  Từ vựng hôm nay",
            "5 từ thú vị chủ đề \"${TeachPrompts.dailyTheme()}\", có phiên âm, mẹo nhớ, luyện với Robo.", 0xFF6B4B1F.toInt()
        ) { startActivity(Intent(this, DailyActivity::class.java)) })

        list.addView(action("🎮  Trò chơi tiếng Anh", "Đoán từ, phản xạ siêu tốc, nối từ, vua phát âm, lật thẻ, xếp câu…", 0xFF2A2F66.toInt()) {
            startActivity(Intent(this, GamesActivity::class.java))
        })

        if (!progress.placementDone) {
            list.addView(action("🎯  Làm bài kiểm tra đầu vào (khoảng 5 phút)",
                "Robo hỏi vài câu từ dễ đến khó để xếp bạn vào đúng bài. Nên làm trước khi học.", 0xFF8A4B1F.toInt()) {
                open(MainActivity.MODE_PLACEMENT)
            })
        } else {
            val next = progress.nextLesson(lessons.size)
            val l = lessons[next - 1]
            list.addView(action("▶  Học tiếp: Bài ${l.id} – ${l.title}", l.goal, 0xFF1F6B4B.toInt()) {
                open(MainActivity.MODE_LESSON, l.id)
            })
        }

        progress.dueReview(lessons)?.let { due ->
            list.addView(action("🔁  Ôn bài đến hạn: Bài ${due.id} – ${due.title}",
                "Đã đến lúc ôn lại để không quên. Mỗi lần ôn là một tình huống hội thoại mới.", 0xFF1F4F6B.toInt()) {
                open(MainActivity.MODE_LESSON_REVIEW, due.id)
            })
        }

        val mistakeCount = progress.mistakes().length()
        if (mistakeCount > 0) {
            list.addView(action("🔁  Ôn tập lỗi sai ($mistakeCount lỗi)", "Robo cho bạn luyện lại đúng những câu từng nói sai.", 0xFF3D2F6B.toInt()) {
                open(MainActivity.MODE_REVIEW)
            })
            list.addView(text("📒 Xem sổ lỗi sai", 14f, 0xFF7FB0FF.toInt()).apply {
                setPadding(dp(4), dp(4), 0, dp(8))
                setOnClickListener { showMistakes() }
            })
        }

        // Danh sách bài
        var currentUnit = ""
        for (l in lessons) {
            if (l.unit != currentUnit) {
                currentUnit = l.unit
                list.addView(text(currentUnit, 16f, 0xFFFFD45C.toInt(), bold = true).apply { setPadding(dp(4), dp(18), 0, dp(6)) })
            }
            val sc = progress.score(l.id)
            val reviews = progress.reviewCount(l.id)
            val status = when {
                sc >= 60 -> "✅ $sc" + if (reviews > 0) " · ôn $reviews" else ""
                sc >= 0 -> "🟡 $sc"
                else -> "○"
            }
            list.addView(card(0xFF141C33.toInt()) {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(text("Bài ${l.id}. ${l.title}", 15f, Color.WHITE), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(text(status, 14f, 0xFFC8D0E8.toInt()))
                setOnClickListener { lessonClicked(l, sc) }
            })
        }

        list.addView(text("Làm lại bài kiểm tra đầu vào", 13f, 0xFF7A86A8.toInt()).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, 0)
            setOnClickListener { open(MainActivity.MODE_PLACEMENT) }
        })
    }

    private fun open(mode: String, lessonId: Int = 0) {
        startActivity(Intent(this, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_MODE, mode)
            .putExtra(MainActivity.EXTRA_LESSON, lessonId))
    }

    private fun lessonClicked(l: Lesson, score: Int) {
        if (score < 0) {
            open(MainActivity.MODE_LESSON, l.id)
            return
        }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Bài ${l.id}: ${l.title}")
            .setItems(arrayOf("🔁  Ôn tập – hội thoại mới để luyện phản xạ", "📖  Học lại từ đầu")) { _, which ->
                open(if (which == 0) MainActivity.MODE_LESSON_REVIEW else MainActivity.MODE_LESSON, l.id)
            }
            .show()
    }

    private fun showMistakes() {
        val m = progress.mistakes()
        val sb = StringBuilder()
        for (i in 0 until m.length()) {
            val o = m.optJSONObject(i) ?: continue
            sb.append("✗ ").append(o.optString("wrong")).append("\n✓ ").append(o.optString("right"))
            val n = o.optString("note")
            if (n.isNotBlank()) sb.append("\n   ").append(n)
            sb.append("\n\n")
        }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Sổ lỗi sai")
            .setMessage(sb.toString().trim().ifEmpty { "Chưa có lỗi nào." })
            .setPositiveButton("Đóng", null)
            .setNeutralButton("Xóa sổ") { _, _ -> progress.clearMistakes(); build() }
            .show()
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun card(color: Int, content: LinearLayout.() -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(color)
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(0, dp(4), 0, dp(4)) }
            content()
        }

    private fun action(title: String, sub: String, color: Int, onClick: () -> Unit) = card(color) {
        addView(text(title, 17f, Color.WHITE, bold = true))
        addView(text(sub, 13f, 0xFFDDE4F5.toInt()).apply { setPadding(0, dp(4), 0, 0) })
        setOnClickListener { onClick() }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
