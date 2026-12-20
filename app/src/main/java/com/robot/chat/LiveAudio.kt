package com.robot.chat

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.sqrt

private fun rmsLevel(buf: ByteArray, off: Int, len: Int, scale: Double): Float {
    var sum = 0.0
    var i = off
    var n = 0
    while (i + 1 < off + len) {
        val s = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xFF)).toShort().toDouble()
        sum += s * s
        i += 2
        n++
    }
    if (n == 0) return 0f
    return (sqrt(sum / n) / scale).toFloat().coerceIn(0f, 1f)
}

private fun rmsRaw(buf: ByteArray): Double {
    var sum = 0.0
    var i = 0
    while (i + 1 < buf.size) {
        val s = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xFF)).toShort().toDouble()
        sum += s * s
        i += 2
    }
    return sqrt(sum / (buf.size / 2).coerceAtLeast(1))
}

/** Thu micro liên tục (16 kHz), có khử tiếng vọng để robot không tự nghe giọng mình. */
class LiveMic(
    private val onChunk: (ByteArray, Double) -> Unit,   // PCM + độ to (RMS)
    private val onError: (String) -> Unit
) {
    @Volatile private var gen = 0

    fun start(echoCancel: Boolean) {
        val my = ++gen
        Thread({ loop(my, echoCancel) }, "live-mic").start()
    }

    fun stop() {
        gen++
    }

    @SuppressLint("MissingPermission")
    private fun loop(my: Int, echoCancel: Boolean) {
        val rate = 16000
        val source = if (echoCancel) MediaRecorder.AudioSource.VOICE_COMMUNICATION
        else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(minBuf, 1280 * 4))
        } catch (e: Exception) {
            onError("Không mở được micro.")
            return
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            onError("Không mở được micro.")
            return
        }
        var aec: AcousticEchoCanceler? = null
        var ns: NoiseSuppressor? = null
        try {
            if (echoCancel && AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(rec.audioSessionId)?.apply { setEnabled(true) }
            }
            if (NoiseSuppressor.isAvailable()) {
                ns = NoiseSuppressor.create(rec.audioSessionId)?.apply { setEnabled(true) }
            }
        } catch (_: Exception) {
        }

        val buf = ByteArray(1280) // 40 ms
        try {
            rec.startRecording()
            while (gen == my) {
                var read = 0
                while (read < buf.size && gen == my) {
                    val n = rec.read(buf, read, buf.size - read)
                    if (n <= 0) break
                    read += n
                }
                if (read < buf.size) break
                onChunk(buf.copyOf(), rmsRaw(buf))
            }
        } catch (e: Exception) {
            if (gen == my) onError("Lỗi micro: ${e.message}")
        } finally {
            try { rec.stop() } catch (_: Exception) {}
            rec.release()
            try { aec?.release() } catch (_: Exception) {}
            try { ns?.release() } catch (_: Exception) {}
        }
    }
}

/** Phát giọng robot theo luồng: nhận đoạn nào phát đoạn đó, ngắt được ngay khi bị chen lời. */
class StreamPlayer(
    private val onLevel: (Float) -> Unit,
    private val onDrained: () -> Unit
) {
    private val queue = LinkedBlockingQueue<ByteArray>()
    @Volatile private var gen = 0
    @Volatile private var flushRequested = false
    @Volatile var playing = false
        private set

    fun start(communication: Boolean, rate: Int = 24000) {
        stop()
        val my = ++gen
        Thread({ loop(my, communication, rate) }, "stream-player").start()
    }

    fun enqueue(pcm: ByteArray) {
        playing = true
        queue.offer(pcm)
    }

    /** Bỏ hết phần đang chờ phát (khi người dùng chen lời). */
    fun flush() {
        queue.clear()
        flushRequested = true
    }

    fun stop() {
        gen++
        queue.clear()
        playing = false
    }

    private fun loop(my: Int, communication: Boolean, rate: Int) {
        val minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(if (communication) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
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
            return
        }

        var written = 0L // số frame đã ghi
        val piece = (rate / 25) * 2 // 40 ms
        try {
            track.play()
            while (gen == my) {
                if (flushRequested) {
                    flushRequested = false
                    track.pause()
                    track.flush()
                    track.play()
                    written = 0
                    playing = false
                    onLevel(0f)
                    onDrained()
                    continue
                }
                val chunk = queue.poll(40, TimeUnit.MILLISECONDS)
                if (chunk == null) {
                    if (playing && queue.isEmpty() && track.playbackHeadPosition.toLong() >= written) {
                        playing = false
                        onLevel(0f)
                        onDrained()
                    }
                    continue
                }
                var off = 0
                while (off < chunk.size && gen == my && !flushRequested) {
                    val len = minOf(piece, chunk.size - off)
                    onLevel(rmsLevel(chunk, off, len, 6000.0))
                    val n = track.write(chunk, off, len)
                    if (n <= 0) break
                    off += n
                    written += n / 2
                }
            }
        } catch (_: Exception) {
        } finally {
            try { track.stop() } catch (_: Exception) {}
            track.release()
        }
    }
}
