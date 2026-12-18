package com.robot.chat

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.max
import kotlin.math.sqrt

/** Phát âm thanh PCM 16-bit mono, báo độ to theo thời gian thực để robot nhép miệng khớp giọng. */
class VoicePlayer(
    private val onLevel: (Float) -> Unit,
    private val onDone: () -> Unit
) {
    @Volatile private var gen = 0
    private var thread: Thread? = null

    fun play(pcm: ByteArray, rate: Int) {
        thread?.interrupt()
        val my = ++gen
        thread = Thread({ loop(pcm, rate, my) }, "voice-player").also { it.start() }
    }

    fun stop() {
        gen++
        thread?.interrupt()
        thread = null
    }

    private fun loop(pcm: ByteArray, rate: Int, my: Int) {
        val running: () -> Boolean = { gen == my }
        val minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(max(minBuf, rate / 5 * 2))
                .build()
        } catch (e: Exception) {
            finish(my)
            return
        }

        val chunk = (rate / 25) * 2 // 40 ms
        val totalFrames = pcm.size / 2
        try {
            track.play()
            var off = 0
            while (running() && off < pcm.size) {
                val len = minOf(chunk, pcm.size - off)
                var sum = 0.0
                var i = off
                while (i + 1 < off + len) {
                    val s = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort().toDouble()
                    sum += s * s
                    i += 2
                }
                onLevel((sqrt(sum / (len / 2).coerceAtLeast(1)) / 6000.0).toFloat().coerceIn(0f, 1f))
                track.write(pcm, off, len)
                off += len
            }
            // chờ phát hết phần còn trong bộ đệm
            while (running() && track.playbackHeadPosition < totalFrames) Thread.sleep(30)
        } catch (_: InterruptedException) {
        } catch (_: Exception) {
        } finally {
            try { track.stop() } catch (_: Exception) {}
            track.release()
        }
        finish(my)
    }

    private fun finish(my: Int) {
        if (gen != my) return
        onLevel(0f)
        onDone()
    }
}
