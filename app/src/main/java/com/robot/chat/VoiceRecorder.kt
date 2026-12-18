package com.robot.chat

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Ghi âm 16 kHz mono và tự phát hiện lúc bạn bắt đầu / ngừng nói.
 * Kết quả là file WAV để gửi thẳng cho Gemini nghe (hiểu cả tiếng Việt lẫn tiếng Anh).
 */
class VoiceRecorder(
    private val onLevel: (Float) -> Unit,      // 0..1, để vẽ sóng âm
    private val onSpeechStart: () -> Unit,
    private val onDone: (ByteArray) -> Unit,   // WAV
    private val onNoSpeech: () -> Unit,
    private val onError: (String) -> Unit
) {
    @Volatile private var gen = 0
    private var thread: Thread? = null

    @SuppressLint("MissingPermission")
    fun start() {
        val my = ++gen
        thread = Thread({ loop(my) }, "voice-recorder").also { it.start() }
    }

    fun stop() {
        gen++
        thread = null
    }

    @SuppressLint("MissingPermission")
    private fun loop(my: Int) {
        val running: () -> Boolean = { gen == my }
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                max(minBuf, FRAME * 2 * 4)
            )
        } catch (e: Exception) {
            onError("Không mở được micro.")
            return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            onError("Không mở được micro.")
            return
        }

        val frame = ShortArray(FRAME)
        val preRoll = ArrayDeque<ShortArray>()
        val speech = ByteArrayOutputStream()
        var noise = 0.0
        var frames = 0
        var speaking = false
        var loudRun = 0
        var silentFrames = 0
        var speechFrames = 0

        try {
            rec.startRecording()
            while (running()) {
                var read = 0
                while (read < FRAME && running()) {
                    val n = rec.read(frame, read, FRAME - read)
                    if (n <= 0) break
                    read += n
                }
                if (!running() || read < FRAME) break
                frames++

                var sum = 0.0
                for (s in frame) sum += s.toDouble() * s
                val rms = sqrt(sum / FRAME)

                // 0,3 giây đầu: đo tiếng ồn nền
                if (frames <= 3) {
                    noise = if (noise == 0.0) rms else (noise + rms) / 2
                    continue
                }
                val threshold = max(noise * 2.5, 450.0)
                onLevel((rms / (threshold * 4)).toFloat().coerceIn(0f, 1f))

                if (!speaking) {
                    preRoll.addLast(frame.copyOf())
                    if (preRoll.size > 4) preRoll.removeFirst()
                    if (rms > threshold) loudRun++ else {
                        loudRun = 0
                        noise = noise * 0.95 + rms * 0.05
                    }
                    if (loudRun >= 2) {
                        speaking = true
                        for (f in preRoll) writeShorts(speech, f)
                        preRoll.clear()
                        onSpeechStart()
                    } else if (frames > NO_SPEECH_FRAMES) {
                        break
                    }
                } else {
                    writeShorts(speech, frame)
                    speechFrames++
                    if (rms < threshold * 0.7) silentFrames++ else silentFrames = 0
                    if (silentFrames >= END_SILENCE_FRAMES || speechFrames >= MAX_FRAMES) break
                }
            }
        } catch (e: Exception) {
            if (running()) onError("Lỗi ghi âm: ${e.message}")
            return
        } finally {
            try { rec.stop() } catch (_: Exception) {}
            rec.release()
        }

        if (!running()) return
        onLevel(0f)
        if (speaking && speechFrames >= 3) onDone(toWav(speech.toByteArray())) else onNoSpeech()
    }

    private fun writeShorts(out: ByteArrayOutputStream, data: ShortArray) {
        val bb = ByteBuffer.allocate(data.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (s in data) bb.putShort(s)
        out.write(bb.array())
    }

    private fun toWav(pcm: ByteArray): ByteArray {
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()); h.putInt(36 + pcm.size); h.put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(1)
        h.putInt(RATE); h.putInt(RATE * 2); h.putShort(2); h.putShort(16)
        h.put("data".toByteArray()); h.putInt(pcm.size)
        return h.array() + pcm
    }

    companion object {
        const val RATE = 16000
        private const val FRAME = 1600              // 100 ms
        private const val NO_SPEECH_FRAMES = 80     // 8 giây không ai nói
        private const val END_SILENCE_FRAMES = 12   // im 1,2 giây là xong câu
        private const val MAX_FRAMES = 300          // tối đa 30 giây
    }
}
