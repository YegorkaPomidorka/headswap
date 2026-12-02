package com.yegorkapomidorka.headswap.carplay

import android.content.Context
import android.media.AudioManager
import android.view.KeyEvent
import io.github.shaonialife.cardeck.input.ConsumerKeys

/** Медиаклавиши ГУ -> плеер телефона. Разрешение MEDIA_CONTENT_CONTROL даёт активация доступа. */
object CarPlayMedia {
    fun keyCode(key: ConsumerKeys.Key): Int =
        when (key) {
            ConsumerKeys.Key.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
            ConsumerKeys.Key.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
            ConsumerKeys.Key.FAST_FORWARD -> KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
            ConsumerKeys.Key.REWIND -> KeyEvent.KEYCODE_MEDIA_REWIND
            ConsumerKeys.Key.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            ConsumerKeys.Key.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            ConsumerKeys.Key.STOP -> KeyEvent.KEYCODE_MEDIA_STOP
        }

    fun send(context: Context, key: ConsumerKeys.Key, log: (String) -> Unit) {
        val code = keyCode(key)
        try {
            val audio = context.getSystemService(AudioManager::class.java)
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        } catch (e: Exception) {
            log("CarPlay media key $key: ${e.javaClass.simpleName}: ${e.message}")
        }
    }
}
