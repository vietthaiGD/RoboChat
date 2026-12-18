package com.robot.chat

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Mặt robot vẽ bằng Canvas, tự chuyển động (chớp mắt, nhép miệng, sóng âm khi nghe). */
class RobotFaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Mood { SLEEPING, NEUTRAL, LISTENING, THINKING, HAPPY, SAD, SURPRISED, ERROR }

    var mood: Mood = Mood.SLEEPING
        set(value) {
            field = value
            invalidate()
        }

    /** true khi robot đang nói: miệng nhép theo. */
    var speaking = false

    /** Âm lượng micro 0..1, dùng cho hiệu ứng sóng âm khi nghe. */
    var level = 0f

    /** Độ to giọng robot 0..1 khi đang phát; -1 = tự nhép miệng theo nhịp. */
    var mouthLevel = -1f
    private var smoothMouth = 0f

    private val t0 = SystemClock.uptimeMillis()
    private var smoothLevel = 0f

    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1B2540.toInt() }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF3A4C7A.toInt()
        strokeCap = Paint.Cap.ROUND
    }
    private val screenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF070B16.toInt() }
    private val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCCFFFFFF.toInt() }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val cheekPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55FF6FA8 }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFakeBoldText = true }
    private val rect = RectF()
    private val path = Path()

    private fun moodColor(): Int = when (mood) {
        Mood.HAPPY -> 0xFFFFD45C.toInt()
        Mood.SAD -> 0xFF6FA8FF.toInt()
        Mood.SURPRISED -> 0xFFFFA94F.toInt()
        Mood.ERROR -> 0xFFFF5C6C.toInt()
        Mood.SLEEPING -> 0xFF2E7A8C.toInt()
        else -> 0xFF4FE3FF.toInt()
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val t = (SystemClock.uptimeMillis() - t0) / 1000f
        val s = min(w, h)
        val cx = w / 2f
        val bob = sin(t * (if (mood == Mood.SLEEPING) 1.2f else 2f)) * s * 0.01f
        val cy = h / 2f + s * 0.04f + bob

        val color = moodColor()
        eyePaint.color = color
        linePaint.color = color
        glowPaint.color = withAlpha(color, 45)
        rimPaint.strokeWidth = s * 0.012f
        linePaint.strokeWidth = s * 0.03f

        val hw = s * 0.40f
        val hh = s * 0.31f

        // Sóng âm khi đang nghe
        smoothLevel += (level.coerceIn(0f, 1f) - smoothLevel) * 0.25f
        if (mood == Mood.LISTENING) {
            ringPaint.strokeWidth = s * 0.008f
            for (i in 0 until 3) {
                val p = (t * 0.8f + i / 3f) % 1f
                ringPaint.color = withAlpha(color, ((1f - p) * 120).toInt())
                canvas.drawCircle(cx, cy, hw * 1.05f + p * s * 0.12f + smoothLevel * s * 0.05f, ringPaint)
            }
        }

        // Ăng-ten
        val antTop = cy - hh - s * 0.09f
        canvas.drawLine(cx, cy - hh, cx, antTop, rimPaint)
        val antPulse = if (mood == Mood.LISTENING) 1f + smoothLevel * 0.7f else 1f + 0.15f * sin(t * 3f)
        canvas.drawCircle(cx, antTop, s * 0.045f * antPulse, glowPaint)
        canvas.drawCircle(cx, antTop, s * 0.025f * antPulse, eyePaint)

        // Tai
        for (side in intArrayOf(-1, 1)) {
            val ex = cx + side * (hw + s * 0.02f)
            rect.set(ex - s * 0.03f, cy - s * 0.08f, ex + s * 0.03f, cy + s * 0.08f)
            canvas.drawRoundRect(rect, s * 0.02f, s * 0.02f, headPaint)
            canvas.drawRoundRect(rect, s * 0.02f, s * 0.02f, rimPaint)
        }

        // Đầu + màn hình mặt
        rect.set(cx - hw, cy - hh, cx + hw, cy + hh)
        canvas.drawRoundRect(rect, s * 0.1f, s * 0.1f, headPaint)
        canvas.drawRoundRect(rect, s * 0.1f, s * 0.1f, rimPaint)
        rect.set(cx - hw + s * 0.045f, cy - hh + s * 0.045f, cx + hw - s * 0.045f, cy + hh - s * 0.045f)
        canvas.drawRoundRect(rect, s * 0.07f, s * 0.07f, screenPaint)

        // Mắt
        val eyeY = cy - s * 0.06f
        val eyeDx = s * 0.15f
        var lookX = 0f
        var lookY = 0f
        when (mood) {
            Mood.THINKING -> { lookX = s * 0.035f * sin(t * 1.3f); lookY = -s * 0.03f }
            Mood.NEUTRAL, Mood.LISTENING -> lookX = s * 0.015f * sin(t * 0.6f)
            else -> {}
        }
        val blink = blinkFactor(t)
        drawEye(canvas, cx - eyeDx + lookX, eyeY + lookY, s, blink, isLeft = true)
        drawEye(canvas, cx + eyeDx + lookX, eyeY + lookY, s, blink, isLeft = false)

        // Má hồng khi vui
        if (mood == Mood.HAPPY) {
            canvas.drawCircle(cx - eyeDx - s * 0.05f, cy + s * 0.06f, s * 0.04f, cheekPaint)
            canvas.drawCircle(cx + eyeDx + s * 0.05f, cy + s * 0.06f, s * 0.04f, cheekPaint)
        }

        drawMouth(canvas, cx, cy + s * 0.13f, s, t)

        // Ba chấm khi suy nghĩ
        if (mood == Mood.THINKING) {
            for (i in 0 until 3) {
                val a = (0.5f + 0.5f * sin(t * 5f - i * 0.9f))
                dotPaint.color = withAlpha(color, (60 + a * 195).toInt())
                canvas.drawCircle(cx + hw * 0.55f + i * s * 0.06f, cy - hh - s * 0.05f - a * s * 0.015f, s * 0.018f, dotPaint)
            }
        }

        // Zzz khi ngủ
        if (mood == Mood.SLEEPING) {
            for (i in 0 until 3) {
                val p = (t * 0.35f + i / 3f) % 1f
                textPaint.color = withAlpha(color, ((1f - p) * 230).toInt())
                textPaint.textSize = s * (0.04f + 0.035f * p)
                canvas.drawText("z", cx + hw * 0.55f + p * s * 0.12f, cy - hh - p * s * 0.14f, textPaint)
            }
        }

        postInvalidateOnAnimation()
    }

    private fun blinkFactor(t: Float): Float {
        val p = t % 3.7f
        val d = 0.16f
        return if (p < d) abs(cos(p / d * PI.toFloat())) else 1f
    }

    private fun drawEye(c: Canvas, x: Float, y: Float, s: Float, blink: Float, isLeft: Boolean) {
        val r = s * 0.062f
        when (mood) {
            Mood.SLEEPING -> {
                rect.set(x - r, y - r * 0.6f, x + r, y + r * 0.6f)
                c.drawArc(rect, 20f, 140f, false, linePaint)
            }
            Mood.HAPPY -> {
                rect.set(x - r, y - r * 0.6f, x + r, y + r * 1.4f)
                c.drawArc(rect, 200f, 140f, false, linePaint)
            }
            Mood.ERROR -> {
                c.drawLine(x - r * 0.8f, y - r * 0.8f, x + r * 0.8f, y + r * 0.8f, linePaint)
                c.drawLine(x + r * 0.8f, y - r * 0.8f, x - r * 0.8f, y + r * 0.8f, linePaint)
            }
            else -> {
                val scale = when (mood) {
                    Mood.SURPRISED -> 1.3f
                    Mood.LISTENING -> 1.1f
                    Mood.SAD -> 0.9f
                    else -> 1f
                }
                val rw = r * scale
                val rh = max(r * 1.25f * scale * blink, s * 0.006f)
                val ey = if (mood == Mood.SAD) y + r * 0.2f else y
                c.drawCircle(x, ey, rw * 1.7f, glowPaint)
                rect.set(x - rw, ey - rh, x + rw, ey + rh)
                c.drawOval(rect, eyePaint)
                if (blink > 0.6f) {
                    c.drawCircle(x + rw * 0.35f, ey - rh * 0.35f, rw * 0.25f, highlightPaint)
                }
                if (mood == Mood.SAD) {
                    // lông mày chùng xuống: đầu phía trong nhô cao
                    val inner = if (isLeft) 1f else -1f
                    c.drawLine(x - inner * r * 1.1f, ey - r * 1.5f, x + inner * r * 1.1f, ey - r * 2.1f, linePaint)
                }
            }
        }
    }

    private fun drawMouth(c: Canvas, x: Float, y: Float, s: Float, t: Float) {
        val mw = s * 0.11f
        if (speaking) {
            val open = if (mouthLevel >= 0f) {
                smoothMouth += (mouthLevel.coerceIn(0f, 1f) - smoothMouth) * 0.5f
                0.12f + 0.88f * smoothMouth
            } else {
                0.3f + 0.7f * abs(sin(t * 11f)) * (0.6f + 0.4f * abs(sin(t * 3.7f)))
            }
            val mh = s * 0.08f * open
            rect.set(x - mw * 0.8f, y - mh / 2f, x + mw * 0.8f, y + mh / 2f)
            c.drawRoundRect(rect, mh / 2f, mh / 2f, eyePaint)
            return
        }
        when (mood) {
            Mood.HAPPY -> {
                rect.set(x - mw, y - mw * 0.9f, x + mw, y + mw * 0.5f)
                c.drawArc(rect, 20f, 140f, false, linePaint)
            }
            Mood.NEUTRAL, Mood.LISTENING -> {
                rect.set(x - mw * 0.7f, y - mw * 0.5f, x + mw * 0.7f, y + mw * 0.3f)
                c.drawArc(rect, 30f, 120f, false, linePaint)
            }
            Mood.SAD -> {
                rect.set(x - mw * 0.8f, y, x + mw * 0.8f, y + mw * 1.2f)
                c.drawArc(rect, 200f, 140f, false, linePaint)
            }
            Mood.SURPRISED -> c.drawCircle(x, y + s * 0.01f, s * 0.035f, linePaint)
            Mood.THINKING -> c.drawLine(x - mw * 0.5f, y + s * 0.015f, x + mw * 0.4f, y, linePaint)
            Mood.SLEEPING -> c.drawLine(x - mw * 0.3f, y, x + mw * 0.3f, y, linePaint)
            Mood.ERROR -> {
                path.reset()
                path.moveTo(x - mw, y)
                val steps = 6
                for (i in 1..steps) {
                    val px = x - mw + 2f * mw * i / steps
                    val py = if (i % 2 == 1) y - s * 0.02f else y + s * 0.02f
                    path.lineTo(px, py)
                }
                c.drawPath(path, linePaint)
            }
        }
    }
}
