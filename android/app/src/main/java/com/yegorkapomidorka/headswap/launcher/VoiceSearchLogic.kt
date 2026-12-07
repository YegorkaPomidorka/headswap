package com.yegorkapomidorka.headswap.launcher

import android.speech.SpeechRecognizer

/** Что показывает плашка голосового поиска ([VoiceSearch]). */
enum class VoiceSearchPhase { HIDDEN, LISTENING, SEARCHING, NO_SPEECH, UNAVAILABLE, NO_MIC }

/** Чистая логика голосового поиска: адрес для навигатора и разбор ошибок распознавания. */
internal object VoiceSearchLogic {
    /**
     * Фраза навигатору так же, как её отдаёт Google Assistant в Android Auto: NAVIGATE geo:0,0?q=фраза. Навигатор
     * показывает свой список найденного (Я.Навигатор на стенде 07.12: «заправка лукойл» - четыре АЗС с расстоянием).
     */
    fun navigateUri(phrase: String): String =
        "geo:0,0?q=" + java.net.URLEncoder.encode(phrase.trim(), "UTF-8").replace("+", "%20")

    /** Ошибка [SpeechRecognizer] → что сказать водителю. */
    fun phaseFor(error: Int): VoiceSearchPhase = when (error) {
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> VoiceSearchPhase.NO_MIC
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
        SpeechRecognizer.ERROR_SERVER_DISCONNECTED, SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT -> VoiceSearchPhase.UNAVAILABLE
        else -> VoiceSearchPhase.NO_SPEECH // не расслышал, тишина, сеть - пусть водитель скажет ещё раз
    }
}
