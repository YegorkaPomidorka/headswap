package com.yegorkapomidorka.headswap.aa

/**
 * Звук по Bluetooth: пауза плеера на время помощника AA (ADR 0077). AA играет на телефоне сама и на время микрофона
 * отнимает у плеера фокус только кратковременно, а ответ помощника играет как подсказку (MAY_DUCK) - плеер
 * возвращается посреди ответа. Мост ставит плеер на паузу клавишей при открытии микрофона и возвращает,
 * когда речь кончилась. Без Android и потоков: время снаружи, вызовы под блокировкой ядра.
 */
class AssistantMusicHold(
    private val tailMs: Long = TAIL_MS,
    private val noSpeechMs: Long = NO_SPEECH_MS,
    private val maxMs: Long = MAX_MS,
) {
    /** Паузу поставили мы и музыку надо вернуть. */
    var held = false
        private set
    private var micOpen = false
    private var speaking = false
    private var spoke = false          // после последнего микрофона речь уже была
    private var heldSince = 0L
    private var quietSince = 0L        // микрофон закрылся или речь кончилась
    private var repaused = false

    /** AA открыла микрофон. true = поставить плеер на паузу. */
    fun micOpened(btAudio: Boolean, playing: Boolean, now: Long): Boolean {
        micOpen = true
        spoke = false                  // новый вопрос: ждём ответ на него
        if (held || !btAudio || !playing) return false
        held = true
        heldSince = now
        repaused = false
        return true
    }

    fun micClosed(now: Long) {
        if (!micOpen) return
        micOpen = false
        quietSince = now
    }

    /** Играет ли на телефоне речь (подсказка / помощник, CONTENT_TYPE_SPEECH). */
    fun speech(active: Boolean, now: Long) {
        if (active) {
            speaking = true
            spoke = true
        } else if (speaking) {
            speaking = false
            quietSince = now
        }
    }

    /**
     * Плеер заиграл, пока держим паузу. Ввод пользователя после нашей паузы - его выбор, отпускаем.
     * Иначе это возврат фокуса мимо нашей паузы: true = повторить паузу (один раз за удержание).
     */
    fun playerStarted(lastUserInputMs: Long): Boolean {
        if (!held) return false
        if (lastUserInputMs > heldSince || repaused) {
            held = false
            return false
        }
        repaused = true
        return true
    }

    /** null - не держим; 0 - пора вернуть музыку (удержание снято); иначе через сколько мс спросить снова. */
    fun resumeInMs(now: Long): Long? {
        if (!held) return null
        val deadline = heldSince + maxMs
        val at = if (micOpen || speaking) deadline
            else minOf(quietSince + if (spoke) tailMs else noSpeechMs, deadline)
        if (at > now) return at - now
        held = false
        return 0
    }

    companion object {
        /** Тишина после речи: AA рвёт фразу на куски, следующий вопрос открывает микрофон за ~0,5 с. */
        const val TAIL_MS = 1_500L
        /** Микрофон закрылся, а речи нет (помощник молча открыл приложение): возвращаем. */
        const val NO_SPEECH_MS = 8_000L
        /** Потолок удержания: микрофон завис или речь не кончается. */
        const val MAX_MS = 60_000L
    }
}
