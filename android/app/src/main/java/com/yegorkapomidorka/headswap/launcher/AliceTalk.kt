package com.yegorkapomidorka.headswap.launcher

import com.yegorkapomidorka.headswap.launcher.AliceAudio.Kind

/**
 * Один разговор с Алисой от кнопки голоса (Honda 20772104 со звуком по BT, h1292 test4): конец определяют по фокусу,
 * а не по фазам плашки. Алиса держит фокус весь диалог и отпускает в конце; микрофон закрывается, когда она начинает
 * говорить, и висит открытым в фоне после, так что по нему конец не поймать.
 * - фокус появился после нажатия - конец, когда его нет два снимка подряд ([FOCUS_CONFIRM_MS]);
 * - фокус так и не появился - фолбэк: Алиса слушала/говорила, и [FALLBACK_QUIET_MS] нет её речи и нового микрофона;
 *   потолок [VoiceHold.MAX_MS]; ни звука за [VoiceHold.NO_START_MS] - не начала.
 * Чистая логика: время - System.currentTimeMillis() ([pressAt] и [AliceAudio.Snapshot.takenAt]), события - из журнала звука.
 */
internal class AliceTalk(private val pressAt: Long, private val log: (String) -> Unit) {
    /** Алиса взяла фокус после нажатия. */
    var focusSeen = false; private set
    /** После нажатия открыт микрофон Алисы (rec start/update) - повод снять VR=1. */
    var micStarted = false; private set
    /** null - разговор идёт; иначе причина конца для лога. */
    var ended: String? = null; private set
    /** Для плашки: true - фокус у Алисы, false - отпустила (подтверждено), null - фокус не появлялся. */
    var focusState: Boolean? = null; private set

    private var lastActivity = 0L
    private var activity = false
    private var focusLostAt = 0L
    private val logged = HashSet<String>()

    /** Новый снимок; true - разговор окончен ([ended] заполнено). */
    fun update(s: AliceAudio.Snapshot): Boolean {
        if (ended != null) return true
        if (s.takenAt < pressAt) return false // снимок прошлого нажатия
        for (line in s.hardening + s.denied) if (logged.add(line)) log("ASSIST ${if (line in s.hardening) "AudioHardening" else "Алиса фокус отказ"}: $line")
        for (e in s.events) {
            if (e.ts < pressAt - AliceAudio.SLACK_MS) continue
            if (logged.add(e.raw)) log(describe(e))
            when (e.kind) {
                Kind.MIC_START -> { micStarted = true; activity = true; lastActivity = maxOf(lastActivity, e.ts) }
                Kind.SPEECH_START, Kind.SPEECH_STOP -> { activity = true; lastActivity = maxOf(lastActivity, e.ts) }
                else -> Unit
            }
        }
        val req = s.events.any { it.kind == Kind.FOCUS_REQ && it.ts >= pressAt - AliceAudio.SLACK_MS }
        val elapsed = s.takenAt - pressAt
        if (req && s.focusHeld && !focusSeen) { focusSeen = true; focusState = true; log("ASSIST разговор: режим по фокусу") }
        if (focusSeen) {
            // конец - только когда Алиса сама отпустила фокус; отнятый (музыка по AVRCP play от ГУ, test5) - не конец
            val lastReq = s.events.lastOrNull { it.kind == Kind.FOCUS_REQ }?.ts
            val lastAb = s.events.lastOrNull { it.kind == Kind.FOCUS_ABANDON }?.ts
            val abandoned = lastAb != null && (lastReq == null || lastAb >= lastReq)
            if (s.focusHeld) { focusLostAt = 0L; focusState = true; return false }
            if (abandoned) {
                if (focusLostAt == 0L) focusLostAt = s.takenAt
                if (s.takenAt - focusLostAt >= FOCUS_CONFIRM_MS) { focusState = false; return end("по фокусу", elapsed) }
                return false
            }
            focusLostAt = 0L
            if (focusState != null) { focusState = null; log("ASSIST разговор: фокус у Алисы отняли, жду её или тишину") }
            // дальше как без фокуса: тишина / потолок
        }
        return when {
            elapsed >= VoiceHold.MAX_MS -> end("фолбэк без фокуса, потолок", elapsed)
            activity && !s.speechNow && s.takenAt - lastActivity >= FALLBACK_QUIET_MS -> end("фолбэк без фокуса", elapsed)
            !activity && elapsed >= VoiceHold.NO_START_MS -> end("фолбэк без фокуса, Алиса не начала", elapsed)
            else -> false
        }
    }

    private fun end(how: String, elapsed: Long): Boolean {
        ended = how
        log("ASSIST разговор окончен: $how через $elapsed мс")
        return true
    }

    private fun describe(e: AliceAudio.Event) = when (e.kind) {
        Kind.FOCUS_REQ -> "ASSIST Алиса фокус: взяла req=${e.id}"
        Kind.FOCUS_ABANDON -> "ASSIST Алиса фокус: отпустила"
        Kind.MIC_START -> "ASSIST Алиса микрофон: старт session ${e.id}"
        Kind.MIC_STOP -> "ASSIST Алиса микрофон: стоп session ${e.id}"
        Kind.SPEECH_START -> "ASSIST Алиса речь: старт"
        Kind.SPEECH_STOP -> "ASSIST Алиса речь: стоп"
    }

    companion object {
        /** Фокуса нет в двух снимках подряд (раз в ~0,5 с): не реагировать на мигание между репликами. */
        const val FOCUS_CONFIRM_MS = 500L
        /** Фолбэк: тишина после последней речи/микрофона Алисы. */
        const val FALLBACK_QUIET_MS = 8_000L
    }
}
