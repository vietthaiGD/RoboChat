package com.robot.chat

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/** Màn hình chính: chọn Trò chuyện hoặc Học tiếng Anh. */
class HomeActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            fitsSystemWindows = true
            setPadding(dp(20), dp(12), dp(20), dp(20))
        }
        val face = RobotFaceView(this).apply { mood = RobotFaceView.Mood.HAPPY }
        root.addView(face, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(TextView(this).apply {
            text = "Robo"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        })
        root.addView(TextView(this).apply {
            text = "Bạn muốn làm gì hôm nay?"
            setTextColor(0xFF8FA0C8.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(16))
        })
        root.addView(bigButton("💬  Trò chuyện", "Tán gẫu, hỏi đáp, luyện nói tự do", 0xFF2A3A66.toInt()) {
            startActivity(Intent(this, MainActivity::class.java))
        })
        root.addView(bigButton("📚  Học tiếng Anh", "Giáo trình giao tiếp từ con số 0, có chấm điểm", 0xFF3D2F6B.toInt()) {
            startActivity(Intent(this, LearnActivity::class.java))
        })
        root.addView(TextView(this).apply {
            text = "⚙  Cài đặt (API key, giọng nói…)"
            setTextColor(0xFF7A86A8.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, dp(4))
            setOnClickListener {
                startActivity(Intent(this@HomeActivity, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_MODE, MainActivity.MODE_SETTINGS))
            }
        })
        val version = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "" }
        root.addView(TextView(this).apply {
            text = "⬇  Cập nhật app (đang dùng bản $version)"
            setTextColor(0xFF7FB0FF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(4))
            setOnClickListener {
                startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(UPDATE_URL)))
            }
        })
        setContentView(root)
    }

    private fun bigButton(title: String, sub: String, color: Int, onClick: () -> Unit): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(color)
            }
            setOnClickListener { onClick() }
        }
        box.addView(TextView(this).apply {
            text = title
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTypeface(typeface, Typeface.BOLD)
        })
        box.addView(TextView(this).apply {
            text = sub
            setTextColor(0xFFC8D0E8.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(4), 0, 0)
        })
        box.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { setMargins(0, dp(6), 0, dp(6)) }
        return box
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        val BG = 0xFF0B1020.toInt()
        const val UPDATE_URL = "https://github.com/vietthaiGD/RoboChat/releases/latest/download/Robo.apk"
    }
}
