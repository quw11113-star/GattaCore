package io.gatta.core.agent.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CancellationException

internal class SpeechPcmOutput(
    private val sampleRate: Int = DEFAULT_SAMPLE_RATE,
    volume: Int = 100,
) : SpeechAudioOutput {
    private var track: AudioTrack? = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
        .setBufferSizeInBytes(maxOf(sampleRate, AudioTrack.getMinBufferSize(sampleRate,
            AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)))
        .setTransferMode(AudioTrack.MODE_STREAM).build()
        .also { it.setVolume(volume.coerceIn(0, 100) / 100f) }
    private var frames = 0L
    private var started = false
    private var finished = false
    private var peakSample = 0
    private var drainLogged = false
    private var totalWrittenBytes = 0L

    override fun write(bytes: ByteArray) {
        var offset = 0
        while (offset < bytes.size) {
            val written = synchronized(this) {
                val audio = track ?: throw CancellationException("Speech playback stopped")
                check(!finished) { "Speech audio input already finished" }
                val remaining = bytes.size - offset
                val count = audio.write(bytes, offset, remaining, AudioTrack.WRITE_NON_BLOCKING)
                if (count < 0) throw SpeechFailure(SpeechErrorCode.AUDIO, "音频播放失败")
                frames += count / BYTES_PER_FRAME
                totalWrittenBytes += count
                var sampleOffset = offset
                val sampleEnd = offset + count - 1
                while (sampleOffset < sampleEnd) {
                    val value = ((bytes[sampleOffset].toInt() and 0xff) or (bytes[sampleOffset + 1].toInt() shl 8)).toShort().toInt()
                    peakSample = maxOf(peakSample, kotlin.math.abs(value))
                    sampleOffset += 2
                }
                // 空音轨提前启动会在等待云端首包时超时停用；写满后再启动，短写也表示已达到可写上限。
                if (!started && frames > 0 && (frames >= audio.bufferSizeInFrames || count < remaining)) {
                    audio.play()
                    started = true
                }
                count
            }
            offset += written
            if (written == 0) Thread.sleep(5)
        }
    }

    @Synchronized override fun finish() {
        val audio = track ?: throw CancellationException("Speech playback stopped")
        if (finished) return
        // 短音频可能永远填不满启动阈值，结束输入时按实际帧数启动，不补静音或截掉正文。
        if (!started && frames > 0) {
            audio.setStartThresholdInFrames(frames.toInt())
            audio.play()
            started = true
        }
        finished = true
        android.util.Log.i("GattaTTSOutput", "finish bytes=$totalWrittenBytes frames=$frames peak=$peakSample initialized=${audio.state} playState=${audio.playState} started=$started rate=$sampleRate")
    }

    @Synchronized override fun drained(): Boolean {
        val audio = track ?: return true
        val head = audio.playbackHeadPosition.toLong() and 0xffffffffL
        val done = finished && head >= frames
        if (done && !drainLogged) {
            drainLogged = true
            android.util.Log.i("GattaTTSOutput", "drained frames=$frames head=$head peak=$peakSample state=${audio.playState} rate=$sampleRate")
        }
        return done
    }

    @Synchronized override fun close() {
        track?.let { it.pause(); it.flush(); it.release() }
        track = null
    }

    private companion object {
        const val DEFAULT_SAMPLE_RATE = 24_000
        const val BYTES_PER_FRAME = 2
    }
}
