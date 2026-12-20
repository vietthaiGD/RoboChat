package com.robot.chat

import kotlin.math.max

/**
 * Cổng chống ồn: chỉ cho tiếng nói rõ ràng đi qua, tiếng ồn nền bị thay bằng im lặng.
 * Khi robot đang nói, cần nói to và lâu hơn mới tính là ngắt lời.
 */
class NoiseGate {
    /** 0 = nhẹ, 1 = vừa, 2 = mạnh */
    @Volatile var strength = 1

    private var floor = 300.0
    private var open = false
    private var loudRun = 0
    private var hang = 0
    private val preRoll = ArrayDeque<ByteArray>()

    fun reset() {
        floor = 300.0
        open = false
        loudRun = 0
        hang = 0
        preRoll.clear()
    }

    /** Trả về các đoạn cần gửi đi (tiếng nói thật, hoặc im lặng thay cho tiếng ồn). */
    fun process(pcm: ByteArray, rms: Double, robotSpeaking: Boolean): List<ByteArray> {
        if (!open) {
            // Mức ồn nền: giảm nhanh khi yên tĩnh, tăng chậm khi ồn kéo dài
            floor = if (rms < floor) floor * 0.85 + rms * 0.15 else floor + (rms - floor) * 0.01
        }
        val k = when (strength) { 0 -> 1.8; 1 -> 2.6; else -> 3.6 } * (if (robotSpeaking) 1.8 else 1.0)
        val minAbs = when (strength) { 0 -> 250.0; 1 -> 420.0; else -> 700.0 } * (if (robotSpeaking) 1.5 else 1.0)
        val threshold = max(floor * k, minAbs)
        val loud = rms > threshold

        if (!open) {
            preRoll.addLast(pcm)
            if (preRoll.size > 7) preRoll.removeFirst()
            loudRun = if (loud) loudRun + 1 else 0
            val need = if (robotSpeaking) 5 else 3 // 200 ms khi robot đang nói, 120 ms khi im
            if (loudRun >= need) {
                open = true
                hang = HANG
                val out = preRoll.toList()
                preRoll.clear()
                return out
            }
            return listOf(ByteArray(pcm.size))
        }
        if (rms > threshold * 0.6) hang = HANG else hang--
        if (hang <= 0) {
            open = false
            loudRun = 0
        }
        return listOf(pcm)
    }

    companion object {
        private const val HANG = 20 // giữ cổng mở thêm 0,8 giây sau tiếng cuối
    }
}
