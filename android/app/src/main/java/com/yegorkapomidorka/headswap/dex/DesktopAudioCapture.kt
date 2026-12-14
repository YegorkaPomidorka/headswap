// Ported from SadykovIV/headswap_desk (GPL-3.0), author Ildar Sadykov.
package com.yegorkapomidorka.headswap.dex

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.yegorkapomidorka.headswap.AppLog
import com.yegorkapomidorka.headswap.aa.AaBridgeCore
import com.yegorkapomidorka.headswap.aa.AaPrefs
import com.yegorkapomidorka.headswap.aa.AapMessages
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

object DesktopAudioAccess {
    fun hasPermission(context: Context): Boolean = context.checkSelfPermission(DesktopAudioPolicy.PERMISSION) ==
        PackageManager.PERMISSION_GRANTED
}

object DesktopAudioState {
    @Volatile var status = "Звук по USB выключен"
    @Volatile var running = false
    @Volatile var error: String? = null
    @Volatile var pcmBytes = 0L
    @Volatile var nonSilentBuffers = 0L
    /** Пик последнего буфера захвата, 0..1: волны плашки «Говорю» по голосу Алисы. */
    @Volatile var level = 0f
}

/** Main-process owner. PCM exists only in memory; the existing CarLife queue enforces backpressure. */
class DesktopAudioCapture(context: Context) {
    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var core: AaBridgeCore? = null
    private var usb = false
    private var canCaptureOutput: (() -> Boolean)? = null
    private var closed = false
    private var failed = false
    private var worker: Capture? = null
    private val sessions = DesktopAudioSessionGate()
    private var generation = 0L
    private val audioManager = this.context.getSystemService(AudioManager::class.java)
    /** Множитель PCM из STREAM_MUSIC (DesktopVolumeGain); 1 - без изменений. Пишет главный поток в reconcile. */
    @Volatile private var gain = 1f
    /**
     * h1796: захват этой связи шёл и снят по истёкшей аренде записи. CarLifeSession.close() закрывает аренду раньше,
     * чем BridgeService дойдёт до паузы, и тик reconcile успевает сбросить running: без флага музыка уходит в динамик.
     */
    var outputLost = false
        private set
    private class Capture(val core: AaBridgeCore, val generation: Long) {
        val cancelled = AtomicBoolean()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (closed) return
            reconcile()
            main.postDelayed(this, 250)
        }
    }

    /** Called only for a live transport, never for the desktop's disconnected grace period. */
    fun attach(value: AaBridgeCore, isUsb: Boolean, canCapture: () -> Boolean) {
        check(Looper.myLooper() == Looper.getMainLooper())
        detach()
        generation = sessions.next()
        core = value
        usb = isUsb
        canCaptureOutput = canCapture
        failed = false
        outputLost = false
        main.removeCallbacks(tick)
        tick.run()
    }

    fun detach() {
        check(Looper.myLooper() == Looper.getMainLooper())
        main.removeCallbacks(tick)
        worker?.cancelled?.set(true)
        sessions.next() // old callbacks must not PAUSE/STOP a newly attached CarLife link
        core?.usbAudioEnabled = false
        core = null
        canCaptureOutput = null
        usb = false
        DesktopAudioState.running = false
        DesktopAudioState.status = if (DexPrefs(context).usbPlaybackAudio) "Звук: ожидаю подключение CarLife по USB" else "Звук по USB выключен"
    }

    fun close() { detach(); closed = true }

    private fun reconcile() {
        val current = core ?: return
        updateGain(current)
        val prefs = DexPrefs(context)
        val enabled = prefs.usbPlaybackAudio
        val delegated = true // PC-activated delegation is the only access backend here
        val ready = DelegatedDesktopAccess.isReady(context)
        val permission = DesktopAudioAccess.hasPermission(context)
        // Enable the CarLife sink only after an explicit setting + scoped activation.
        current.usbAudioEnabled = enabled && delegated && ready && permission && usb
        val outputFresh = runCatching { canCaptureOutput?.invoke() == true }.getOrDefault(false)
        val permitted = outputFresh && DesktopAudioPolicy.mayCapture(enabled, delegated, ready, permission,
            usb, current.isCarlifeStarted && current.hasCarlifeLink, current.audioViaUsb)
        if (!permitted) {
            if (!outputFresh && DesktopAudioState.running) outputLost = true
            if (!outputFresh && worker?.cancelled?.compareAndSet(false, true) == true)
                AppLog.i("DESKTOP AUDIO: USB write lease expired; releasing playback capture", false)
            worker?.cancelled?.set(true)
            failed = false // a user setting/access/session transition allows a fresh attempt
            DesktopAudioState.running = false
            DesktopAudioState.status = when {
                !enabled -> "Звук по USB выключен"
                !delegated -> "Звук по USB доступен в режиме «Доступ с компьютера»"
                !ready -> "Для звука активируйте доступ HeadSwap"
                !permission -> "Для звука повторно активируйте доступ с параметром --audio"
                !usb -> "Звук: ожидаю подключение CarLife по USB"
                !current.isCarlifeStarted -> "Звук: ожидаю запуск CarLife"
                !current.audioViaUsb -> "Магнитола запросила звук по Bluetooth"
                !outputFresh -> "Звук приостановлен: магнитола не принимает USB"
                else -> "Звук: соединение закрыто"
            }
        } else if (worker == null && !failed) {
            val capture = Capture(current, generation)
            worker = capture
            DesktopAudioState.error = null
            DesktopAudioState.pcmBytes = 0
            DesktopAudioState.nonSilentBuffers = 0
            DesktopAudioState.status = "Подключаю звук по USB…"
            Thread({ runCapture(capture) }, "headswap-playback-audio").start()
        }
    }

    /** Жест громкости меняет STREAM_MUSIC, а захват его не видит: громкость накладываем сами. Без жеста звук как раньше. */
    private fun updateGain(current: AaBridgeCore) {
        val next = if (!current.volumeGainEnabled) 1f else runCatching {
            DesktopVolumeGain.forIndex(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC),
                audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
        }.getOrDefault(1f)
        if (next != gain) {
            gain = next
            AppLog.i("DESKTOP AUDIO: громкость по USB x${"%.3f".format(next)}", false)
        }
    }

    // This is a privileged OUTPUT source, not RECORD_AUDIO/microphone. The explicit
    // instrumentation option delegates only CAPTURE_AUDIO_OUTPUT in addition to the desktop grants.
    @SuppressLint("MissingPermission", "WrongConstant") // Privileged public REMOTE_SUBMIX is omitted by the SDK IntDef.
    private fun openRecord(): AudioRecord {
        val minimum = AudioRecord.getMinBufferSize(DesktopAudioPolicy.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0) { "Android не поддерживает PCM 48 кГц, стерео" }
        val builder = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.REMOTE_SUBMIX)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(DesktopAudioPolicy.SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(minimum * 2, DesktopAudioPolicy.READ_BYTES * 4))
        if (Build.VERSION.SDK_INT >= 31) builder.setContext(context)
        return builder.build().also {
            if (it.state != AudioRecord.STATE_INITIALIZED) { it.release(); error("Android не создал источник звука") }
        }
    }

    /** Пик PCM 16 бит little-endian (каждый 4-й сэмпл - хватает для волн), 0..1. */
    private fun peak(pcm: ByteArray): Float {
        var max = 0
        var i = 0
        while (i + 1 < pcm.size) {
            val s = (pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)
            val a = if (s < 0) -s else s
            if (a > max) max = a
            i += 8
        }
        return max / 32768f
    }

    private fun runCapture(capture: Capture) {
        var record: AudioRecord? = null
        var navRecord: AudioRecord? = null
        var loopback: DesktopAudioLoopback? = null
        var navThread: Thread? = null
        val navStop = AtomicBoolean()
        val navFailure = AtomicReference<Throwable?>()
        var started = false
        var failure: Throwable? = null
        try {
            if (context.checkSelfPermission(DesktopAudioPolicy.ROUTING_PERMISSION) == PackageManager.PERMISSION_GRANTED) {
                try {
                    val separateNav = AaPrefs(context).navChannel.separateNavMix
                    if (!separateNav) AppLog.i("DESKTOP: подсказки как в 4.3 (MIX), голос навигатора в MEDIA", false)
                    loopback = DesktopAudioLoopback.open(context, DesktopAudioPolicy.SAMPLE_RATE, withNav = separateNav)
                    record = loopback.record
                    navRecord = loopback.navRecord
                    val pro = loopback.proRecord
                    if (navRecord != null && (!startNav(navRecord) || (pro != null && !startNav(pro)))) {
                        // навигационный микс без читателя глушил бы подсказки: возвращаем старую схему, голос в MEDIA
                        AppLog.i("DESKTOP h1318: микс навигации не стартовал, голос в MEDIA", false)
                        val broken = loopback
                        loopback = null; record = null; navRecord = null
                        broken.release()
                        loopback = DesktopAudioLoopback.open(context, DesktopAudioPolicy.SAMPLE_RATE, withNav = false)
                        record = loopback.record
                    }
                } catch (error: Throwable) {
                    AppLog.i("DESKTOP AUDIO: AudioMix loopback недоступен (${error.javaClass.simpleName}: ${error.message}), беру REMOTE_SUBMIX", false)
                }
            } else AppLog.i("DESKTOP AUDIO: нет MODIFY_AUDIO_ROUTING (активация без нового --audio), беру REMOTE_SUBMIX", false)
            // AudioService propagates new delegated grants to its native permission cache asynchronously.
            for (attempt in 0..2) {
                if (record != null) break
                if (capture.cancelled.get()) return
                try { record = openRecord(); break }
                catch (error: Exception) { if (attempt == 2) throw error; Thread.sleep(150) }
            }
            val audio = checkNotNull(record)
            if (capture.cancelled.get()) return
            audio.startRecording()
            check(audio.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Android не запустил передачу звука" }
            started = true
            // Один START на захват: повторный снял бы huPausedAa, и подсказка уводила бы ГУ с радио.
            // MEDIA INIT/MUSIC=1 уходят с первым MEDIA_DATA, его пускает DesktopSilenceGate (h913).
            sessions.runIfCurrent(capture.generation) {
                if (!capture.cancelled.get()) capture.core.onAudioStart(DesktopAudioPolicy.MEDIA_CHANNEL)
            }
            main.post { if (worker === capture && !capture.cancelled.get()) {
                DesktopAudioState.running = true
                outputLost = false
                DesktopAudioState.status = "Звук передаётся по USB"
            } }
            AppLog.i("DESKTOP AUDIO: ${if (loopback != null) "AudioMix loopback (media/game/unknown)" else "REMOTE_SUBMIX"} PCM 48000 Hz stereo16 started (memory only)")
            navRecord?.let { nav ->
                // отдельная нить: подпор CarLife на MEDIA не должен задерживать подсказки, а подсказки - музыку
                val pro = loopback?.proRecord
                val proMix = pro?.let { NavProMix(loopback!!.proGain) }
                navThread = Thread({ runNav(capture, nav, pro, proMix, navStop, navFailure) }, "headswap-nav-audio").also { it.start() }
            }
            val input = ByteArray(DesktopAudioPolicy.READ_BYTES)
            val frames = DesktopPcmFrames()
            val gate = DesktopSilenceGate()
            var statsAt = SystemClock.elapsedRealtime()
            while (!capture.cancelled.get()) {
                navFailure.get()?.let { throw it }   // читатель навигации умер: микс без него глушит подсказки, закрываем захват целиком
                val now = SystemClock.elapsedRealtime()
                if (now - statsAt >= STATS_MS) {
                    statsAt = now
                    AppLog.i("DESKTOP AUDIO: PCM bytes=${DesktopAudioState.pcmBytes}, non-silent buffers=${DesktopAudioState.nonSilentBuffers}", false)
                }
                val count = audio.read(input, 0, input.size, AudioRecord.READ_NON_BLOCKING)
                check(count >= 0) { "Ошибка чтения звука Android: $count" }
                if (count == 0) { Thread.sleep(5); continue }
                val pcm = frames.append(input, count)
                if (pcm.isEmpty() || capture.cancelled.get()) continue
                DesktopAudioState.pcmBytes += pcm.size
                if (pcm.any { it != 0.toByte() }) DesktopAudioState.nonSilentBuffers++
                DesktopAudioState.level = peak(pcm) // до громкости: волны «Говорю» не гаснут на тихой
                // Слышимость по сырому PCM, до громкости: ползунок не должен открывать MEDIA на тишине (h913).
                val step = gate.step(DesktopSilenceGate.audible(pcm), SystemClock.elapsedRealtime())
                if (step == DesktopSilenceGate.Step.DROP) continue
                if (step == DesktopSilenceGate.Step.START) AppLog.i("DESKTOP AUDIO: звук пошёл, открываю MEDIA на ГУ", false)
                if (step == DesktopSilenceGate.Step.STOP) AppLog.i("DESKTOP AUDIO: тишина ${DesktopSilenceGate.HOLD_MS} мс, закрываю MEDIA на ГУ", false)
                DesktopVolumeGain.apply(pcm, gain)
                sessions.runIfCurrent(capture.generation) {
                    if (capture.cancelled.get()) return@runIfCurrent
                    when (step) {
                        DesktopSilenceGate.Step.START, DesktopSilenceGate.Step.SEND ->
                            capture.core.onAudioData(DesktopAudioPolicy.MEDIA_CHANNEL, pcm, SystemClock.elapsedRealtimeNanos() / 1000)
                        DesktopSilenceGate.Step.STOP -> capture.core.onAudioStop(DesktopAudioPolicy.MEDIA_CHANNEL)
                        DesktopSilenceGate.Step.DROP -> Unit
                    }
                }
            }
        } catch (error: Exception) {
            if (!capture.cancelled.get()) {
                failure = error
                AppLog.e("DESKTOP AUDIO: playback unavailable; desktop remains active", error)
            }
        } finally {
            // Stop rerouting output before notifying CarLife; never retain capture during USB grace.
            navStop.set(true)
            runCatching { navThread?.join(NAV_JOIN_MS) }   // нить сама шлёт SPEECH STOP, если поток был открыт; запись закрываем после неё
            runCatching { navRecord?.stop() }
            runCatching { loopback?.proRecord?.stop() }
            if (started) runCatching { record?.stop() }
            if (loopback != null) loopback.release() else runCatching { record?.release() }
            if (started) runCatching { sessions.runIfCurrent(capture.generation) {
                capture.core.onAudioStop(DesktopAudioPolicy.MEDIA_CHANNEL)
            } }
            val error = failure
            main.post {
                if (worker === capture) {
                    worker = null
                    DesktopAudioState.running = false
                    if (error != null && core === capture.core && !capture.cancelled.get()) {
                        failed = true
                        DesktopAudioState.error = "${error.javaClass.simpleName}: ${error.message}"
                        DesktopAudioState.status = "Звук по USB недоступен; рабочий стол продолжает работать"
                    }
                }
            }
            AppLog.i("DESKTOP AUDIO: stopped; PCM bytes=${DesktopAudioState.pcmBytes}, non-silent buffers=${DesktopAudioState.nonSilentBuffers}", false)
        }
    }

    private fun startNav(nav: AudioRecord): Boolean = runCatching {
        nav.startRecording()
        nav.recordingState == AudioRecord.RECORDSTATE_RECORDING
    }.getOrDefault(false)

    /**
     * h1318: голос навигатора из отдельного микса -> SPEECH ядра (CarLife VR/TTS по navChannelProvider). Моно 16 кГц,
     * без громкости STREAM_MUSIC (подсказки крутит ГУ) и без DesktopAudioState.level. Гейт тишины с коротким удержанием:
     * пауза между фразами закрывает поток, первая слышимая порция открывает его сразу и не теряется.
     */
    private fun runNav(capture: Capture, nav: AudioRecord, pro: AudioRecord?, proMix: NavProMix?,
                       stop: AtomicBoolean, failure: AtomicReference<Throwable?>) {
        val input = ByteArray(DesktopAudioPolicy.READ_BYTES)
        val proInput = ByteArray(DesktopAudioPolicy.READ_BYTES)
        val frames = DesktopPcmFrames()
        val proFrames = DesktopPcmFrames()
        val downmix = NavPcmDownmix()
        val gate = DesktopSilenceGate(NAV_HOLD_MS)
        var open = false
        var burstPeak = 0f
        try {
            while (!capture.cancelled.get() && !stop.get()) {
                val count = nav.read(input, 0, input.size, AudioRecord.READ_NON_BLOCKING)
                check(count >= 0) { "Ошибка чтения звука навигации Android: $count" }
                val proCount = pro?.read(proInput, 0, proInput.size, AudioRecord.READ_NON_BLOCKING) ?: 0
                check(proCount >= 0) { "Ошибка чтения звука Яндекс Про Android: $proCount" }
                if (count == 0 && proCount == 0) { Thread.sleep(5); continue }
                val navStereo = if (count > 0) frames.append(input, count) else null
                val stereo = if (proMix == null) navStereo ?: continue
                    else proMix.push(navStereo, if (proCount > 0) proFrames.append(proInput, proCount) else null)
                if (stereo.isEmpty() || capture.cancelled.get()) continue
                val step = gate.step(DesktopSilenceGate.audible(stereo), SystemClock.elapsedRealtime())
                if (step == DesktopSilenceGate.Step.DROP) continue
                val mono = downmix.process(stereo)
                if (step == DesktopSilenceGate.Step.START) { burstPeak = 0f; proMix?.takeProPeak(); AppLog.i("DESKTOP h1318: голос навигатора пошёл, SPEECH START", false) }
                burstPeak = maxOf(burstPeak, peak(stereo))
                if (step == DesktopSilenceGate.Step.STOP) AppLog.i("DESKTOP h1318: голос навигатора затих ${NAV_HOLD_MS} мс, SPEECH STOP, пик ${"%.2f".format(burstPeak)}" +
                    (proMix?.let { ", Про до усиления ${"%.2f".format(it.takeProPeak())}" } ?: ""), false)
                sessions.runIfCurrent(capture.generation) {
                    if (capture.cancelled.get()) return@runIfCurrent
                    when (step) {
                        DesktopSilenceGate.Step.START -> {
                            open = true
                            capture.core.onAudioStart(AapMessages.CH_AUDIO_SPEECH)
                            capture.core.onAudioData(AapMessages.CH_AUDIO_SPEECH, mono, SystemClock.elapsedRealtimeNanos() / 1000)
                        }
                        DesktopSilenceGate.Step.SEND ->
                            capture.core.onAudioData(AapMessages.CH_AUDIO_SPEECH, mono, SystemClock.elapsedRealtimeNanos() / 1000)
                        DesktopSilenceGate.Step.STOP -> { open = false; capture.core.onAudioStop(AapMessages.CH_AUDIO_SPEECH) }
                        DesktopSilenceGate.Step.DROP -> Unit
                    }
                }
            }
        } catch (error: Throwable) {
            if (!capture.cancelled.get() && !stop.get()) {
                AppLog.e("DESKTOP h1318: чтение голоса навигатора оборвалось", error)
                failure.set(error)
            }
        } finally {
            if (open) runCatching { sessions.runIfCurrent(capture.generation) { capture.core.onAudioStop(AapMessages.CH_AUDIO_SPEECH) } }
        }
    }

    private companion object {
        const val STATS_MS = 5_000L
        const val NAV_HOLD_MS = 400L
        const val NAV_JOIN_MS = 1_000L
    }
}
