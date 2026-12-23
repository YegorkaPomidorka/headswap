package com.yegorkapomidorka.headswap.launcher

import android.speech.SpeechRecognizer

/** Что показывает плашка голосового поиска ([VoiceSearch]). */
enum class VoiceSearchPhase { HIDDEN, LISTENING, SEARCHING, NO_SPEECH, UNAVAILABLE, NO_MIC }

/** Чистая логика голосового поиска: адрес для навигатора и разбор ошибок распознавания. */
internal object VoiceSearchLogic {
    /**
     * Фраза навигатору так же, как её отдаёт Google Assistant в Android Auto: NAVIGATE geo:<точка>?q=фраза. Навигатор
     * показывает свой список найденного (Я.Навигатор на стенде 07.12: «заправка лукойл» - четыре АЗС с расстоянием).
     * Точка - центр поиска: с 0,0 машинная часть Я.Навигатора нашла «Карла Маркса 62» за 3000 км (h1702),
     * поэтому отдаём, где телефон, если знаем. Без точки - 0,0, как раньше.
     */
    fun navigateUri(phrase: String, lat: Double? = null, lon: Double? = null): String {
        val at = if (lat != null && lon != null) String.format(java.util.Locale.ROOT, "%.5f,%.5f", lat, lon) else "0,0"
        return "geo:$at?q=" + java.net.URLEncoder.encode(query(phrase), "UTF-8").replace("+", "%20")
    }

    /** «Построй маршрут на …», «поехали на …»: Навигатор ищет по ним организации, а не адрес (07.12) - отрезаем. */
    private val COMMAND = Regex(
        "^(построй(те)?|проложи(те)?|сделай|найди)?\\s*(маршрут|путь|дорогу)\\s+((на|до|в|к)\\s+)?|" +
            "^(поехали|поедем|едем|вези|отвези|веди)\\s+(на|до|в|к)\\s+",
        RegexOption.IGNORE_CASE)

    fun query(phrase: String): String {
        val p = phrase.trim()
        return COMMAND.replaceFirst(p, "").trim().ifEmpty { p }
    }

    /** Ошибка [SpeechRecognizer] → что сказать водителю. */
    fun phaseFor(error: Int): VoiceSearchPhase = when (error) {
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> VoiceSearchPhase.NO_MIC
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
        SpeechRecognizer.ERROR_SERVER_DISCONNECTED, SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT -> VoiceSearchPhase.UNAVAILABLE
        else -> VoiceSearchPhase.NO_SPEECH // не расслышал, тишина, сеть - пусть водитель скажет ещё раз
    }
}
