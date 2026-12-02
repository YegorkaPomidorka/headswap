package com.yegorkapomidorka.headswap.carplay

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import com.yegorkapomidorka.headswap.dex.DesktopAudioAccess
import com.yegorkapomidorka.headswap.dex.DesktopAudioLoopback
import com.yegorkapomidorka.headswap.dex.DesktopAudioPolicy

/**
 * Захват звука телефона для CarPlay: AudioMix loopback (нужен MODIFY_AUDIO_ROUTING), иначе REMOTE_SUBMIX
 * (нужен CAPTURE_AUDIO_OUTPUT, даёт активация). Тишину не отбрасывает: CarPlay ждёт непрерывный поток.
 */
class CarPlayPcm(
    private val context: Context,
    private val sampleRate: Int,
    private val channels: Int,
    private val log: (String) -> Unit,
) : PcmSource {
    private var loopback: DesktopAudioLoopback? = null
    private var record: AudioRecord? = null
    @Volatile private var stopped = false

    @SuppressLint("MissingPermission", "WrongConstant") // REMOTE_SUBMIX скрыт из IntDef SDK
    override fun start() {
        require(channels == 1 || channels == 2) { "каналов: $channels" }
        var audio: AudioRecord? = null
        // Loopback-микс стерео; для моно берём REMOTE_SUBMIX с нужной маской.
        if (channels == 2 && context.checkSelfPermission(DesktopAudioPolicy.ROUTING_PERMISSION) == PackageManager.PERMISSION_GRANTED) {
            try {
                val opened = DesktopAudioLoopback.open(context, sampleRate, withNav = false)
                loopback = opened
                audio = opened.record
            } catch (e: Throwable) {
                log("CarPlay PCM: AudioMix loopback недоступен (${e.javaClass.simpleName}: ${e.message}), беру REMOTE_SUBMIX")
            }
        }
        if (audio == null) audio = openSubmix()
        record = audio
        try {
            audio.startRecording()
            check(audio.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Android не запустил захват звука" }
        } catch (e: Throwable) {
            stop()
            throw e
        }
        log("CarPlay PCM: ${if (loopback != null) "AudioMix loopback" else "REMOTE_SUBMIX"} $sampleRate Hz, $channels ch")
    }

    /** Блокирующий поверх NON_BLOCKING (микс-приёмник другого не гарантирует): ждёт полный [length] или stop. */
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val audio = record ?: return AudioRecord.ERROR_INVALID_OPERATION
        var got = 0
        while (got < length) {
            if (stopped) return if (got > 0) got else AudioRecord.ERROR_INVALID_OPERATION
            val n = audio.read(buffer, offset + got, length - got, AudioRecord.READ_NON_BLOCKING)
            if (n < 0) return if (got > 0) got else n
            if (n == 0) Thread.sleep(IDLE_MS) else got += n
        }
        return got
    }

    @Synchronized
    override fun stop() {
        if (stopped) return
        stopped = true
        record?.let { runCatching { it.stop() } }
        val mix = loopback
        if (mix != null) mix.release() else record?.let { runCatching { it.release() } }
        record = null
        loopback = null
    }

    @SuppressLint("MissingPermission", "WrongConstant")
    private fun openSubmix(): AudioRecord {
        val mask = if (channels == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val minimum = AudioRecord.getMinBufferSize(sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0) { "Android не поддерживает PCM $sampleRate Гц, $channels кан." }
        val builder = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.REMOTE_SUBMIX)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(sampleRate).setChannelMask(mask)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(minimum * 2, sampleRate * channels * 2 / 5)) // не меньше 200 мс
        if (Build.VERSION.SDK_INT >= 31) builder.setContext(context)
        return builder.build().also {
            if (it.state != AudioRecord.STATE_INITIALIZED) { it.release(); error("Android не создал источник звука") }
        }
    }

    companion object {
        private const val IDLE_MS = 5L

        /** Захват возможен: активация выдала CAPTURE_AUDIO_OUTPUT. */
        fun available(context: Context): Boolean = DesktopAudioAccess.hasPermission(context)
    }
}
