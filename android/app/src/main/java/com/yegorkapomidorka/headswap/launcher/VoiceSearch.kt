package com.yegorkapomidorka.headswap.launcher

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.yegorkapomidorka.headswap.AppLog
import com.yegorkapomidorka.headswap.carapp.CarAppHost
import com.yegorkapomidorka.headswap.carapp.RouteIntent
import com.yegorkapomidorka.headswap.dex.DesktopKeys

/**
 * Голосовой поиск в машинном виде навигатора (свой хост Car App: 2ГИС, Я.Карты, Я.Навигатор): кнопка голоса руля и
 * микрофон справа вверху вместо Алисы. Системное распознавание Android, фраза - навигатору ([VoiceSearchLogic.navigateUri]),
 * он показывает свой список найденного (ADR 0090). Пока слушаем - значок голоса на ГУ и пауза музыки при звуке по BT,
 * как у Алисы. Главный поток.
 */
object VoiceSearch {
    var phase by mutableStateOf(VoiceSearchPhase.HIDDEN); private set
    /** Распознанное: по ходу речи - черновик, потом фраза, ушедшая навигатору. */
    var text by mutableStateOf(""); private set

    private const val SHOW_MS = 3_000L
    private val main = Handler(Looper.getMainLooper())
    private val hide = Runnable { phase = VoiceSearchPhase.HIDDEN; text = "" }
    private var rec: SpeechRecognizer? = null

    /** Кнопка голоса в машинном виде: слушаем; повторное нажатие, пока слушаем, - отмена. */
    fun toggle(ctx: Context) {
        if (phase == VoiceSearchPhase.LISTENING) { AppLog.i("VOICE поиск: отменён повторным нажатием", false); close(); return }
        start(ctx)
    }

    /** Тап по плашке: убрать её (и перестать слушать). */
    fun close() { release(); main.removeCallbacks(hide); hide.run() }

    private fun start(ctx: Context) {
        release()
        main.removeCallbacks(hide)
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return show(VoiceSearchPhase.NO_MIC, "нет разрешения на микрофон")
        }
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) return show(VoiceSearchPhase.UNAVAILABLE, "на телефоне нет распознавания речи")
        val r = runCatching { SpeechRecognizer.createSpeechRecognizer(ctx) }
            .onFailure { AppLog.i("VOICE поиск: распознаватель не создан: ${it.javaClass.simpleName}: ${it.message}", false) }
            .getOrNull() ?: return show(VoiceSearchPhase.UNAVAILABLE, "распознаватель не создан")
        rec = r
        text = ""
        phase = VoiceSearchPhase.LISTENING
        busy(true)
        r.setRecognitionListener(object : RecognitionListener {
            override fun onPartialResults(b: Bundle?) { best(b)?.let { if (rec === r) text = it } }
            override fun onResults(b: Bundle?) {
                if (rec !== r) return
                val s = best(b)
                if (s.isNullOrBlank()) show(VoiceSearchPhase.NO_SPEECH, "пустой результат") else search(s)
            }
            override fun onError(error: Int) {
                if (rec === r) show(VoiceSearchLogic.phaseFor(error), "ошибка распознавания $error")
            }
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rms: Float) {}
            override fun onBufferReceived(buf: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(type: Int, p: Bundle?) {}
        })
        r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName))
        AppLog.i("VOICE поиск: слушаю (${CarAppHost.pkg})", false)
    }

    private fun best(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

    private fun search(phrase: String) {
        release()
        text = phrase.trim()
        val uri = VoiceSearchLogic.navigateUri(phrase)
        val sent = CarAppHost.newIntent(Intent(RouteIntent.ACTION_NAVIGATE, Uri.parse(uri)))
        AppLog.i("VOICE поиск: «$text» -> ${CarAppHost.pkg} ${if (sent) "отдано" else "не отдано: хост не поднят"}", false)
        phase = if (sent) VoiceSearchPhase.SEARCHING else VoiceSearchPhase.UNAVAILABLE
        main.postDelayed(hide, SHOW_MS)
    }

    private fun show(p: VoiceSearchPhase, why: String) {
        release()
        AppLog.i("VOICE поиск: $why -> $p", false)
        phase = p
        main.postDelayed(hide, SHOW_MS)
    }

    private var busy = false
    /** Значок голоса на ГУ и пауза музыки при звуке по BT (ADR 0077) - на время слушания. */
    private fun busy(on: Boolean) {
        if (busy == on) return
        busy = on
        DesktopKeys.voiceStatus?.invoke(on)
        AliceVoice.onActive?.invoke(on)
    }

    private fun release() {
        rec?.let { runCatching { it.cancel() }; runCatching { it.destroy() } }
        rec = null
        busy(false)
    }
}
