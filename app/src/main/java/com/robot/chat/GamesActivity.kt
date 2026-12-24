package com.robot.chat

import android.app.Activity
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

/** Danh sách trò chơi học tiếng Anh. */
class GamesActivity : Activity() {
    private lateinit var list: LinearLayout
    private lateinit var progress: Progress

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
    }

    override fun onResume() {
        super.onResume()
        build()
    }

    private fun build() {
        list.removeAllViews()
        list.addView(text("🎮 Trò chơi tiếng Anh", 24f, Color.WHITE, true))
        list.addView(text("Từ vựng lấy từ những bài bạn đã học", 14f, 0xFF8FA0C8.toInt()).apply { setPadding(0, dp(2), 0, dp(10)) })
        val games = Games.all(this)
        section("🎤 Chơi bằng giọng nói với Robo")
        games.filter { it.kind == "voice" }.forEach { card(it, 0xFF2A2F66.toInt()) }
        section("👆 Chơi chạm (không cần mạng, không tốn lượt AI)")
        games.filter { it.kind == "tap" }.forEach { card(it, 0xFF1F4F4B.toInt()) }
    }

    private fun section(t: String) {
        list.addView(text(t, 16f, 0xFFFFD45C.toInt(), true).apply { setPadding(dp(4), dp(16), 0, dp(6)) })
    }

    private fun card(g: GameDef, color: Int) {
        val best = progress.gameBest(g.id)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(color) }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(0, dp(4), 0, dp(4)) }
            setOnClickListener {
                if (g.kind == "voice") startActivity(Intent(this@GamesActivity, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_MODE, MainActivity.MODE_GAME).putExtra(MainActivity.EXTRA_GAME, g.id))
                else startActivity(Intent(this@GamesActivity, TapGameActivity::class.java).putExtra(TapGameActivity.EXTRA_GAME, g.id))
            }
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(text("${g.icon}  ${g.title}", 18f, Color.WHITE, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (best >= 0) head.addView(text("🏆 $best", 14f, 0xFFFFD45C.toInt()))
        box.addView(head)
        box.addView(text(g.desc, 14f, 0xFFDDE4F5.toInt()).apply { setPadding(0, dp(4), 0, 0) })
        list.addView(box)
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
