package com.yegorkapomidorka.headswap.launcher

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import com.yegorkapomidorka.headswap.AppLog

/**
 * Страж музыки на время скрытой Алисы (Honda 20772104 со звуком по BT, h1292). ГУ ставит BT-музыку на паузу по VR=1
 * и включает по VR=0, а мы снимаем VR=0 уже когда Алиса начала слушать: музыка заиграла бы поверх неё. Пока Алиса
 * говорит, ставим на паузу все играющие сессии, кроме Алисы; в конце разговора возвращаем ту, что играла до кнопки.
 * Только transportControls сессий: медиаклавиша могла бы попасть в сессию Алисы и заткнуть её.
 */
internal object MusicGuard {
    private var active = false
    private var resumePkg: String? = null
    private var noAccessLogged = false

    /** Пакеты сессий, которые страж трогает: играющие, не сам Headswap и не [skip] (Алиса). */
    fun toPause(playing: List<String>, own: String, skip: Set<String>): List<String> = playing.filter { it != own && it !in skip }

    private fun sessions(ctx: Context): List<MediaController>? {
        val ok = ctx.checkSelfPermission(Manifest.permission.MEDIA_CONTENT_CONTROL) == PackageManager.PERMISSION_GRANTED
        val list = if (ok) runCatching { ctx.getSystemService(MediaSessionManager::class.java).getActiveSessions(null) }.getOrNull() else null
        if (list == null && !noAccessLogged) { noAccessLogged = true; AppLog.i("ASSIST страж музыки: нет доступа к сессиям, не работает", false) }
        return list
    }

    private fun playingPkgs(list: List<MediaController>) = list.filter { it.playbackState?.state == PlaybackState.STATE_PLAYING }.map { it.packageName }

    /** Кнопка голоса, до VR=1: запомнить, играла ли музыка. Страж уже идёт (повторное нажатие) - не перезаписываем. */
    fun begin(ctx: Context, skip: Set<String>) {
        if (active) return
        active = true
        resumePkg = sessions(ctx)?.let { toPause(playingPkgs(it), ctx.packageName, skip).firstOrNull() }
    }

    /** Тик voiceHold: играющие сессии - на паузу. */
    fun tick(ctx: Context, skip: Set<String>) {
        if (!active) return
        val list = sessions(ctx) ?: return
        for (c in list) {
            if (c.playbackState?.state != PlaybackState.STATE_PLAYING || toPause(listOf(c.packageName), ctx.packageName, skip).isEmpty()) continue
            AppLog.i("ASSIST страж музыки: пауза ${c.packageName}", false)
            runCatching { c.transportControls.pause() }
        }
    }

    /** Конец разговора: играла до кнопки - вернуть. */
    fun end(ctx: Context) {
        if (!active) return
        active = false
        val pkg = resumePkg ?: return
        resumePkg = null
        val c = sessions(ctx)?.firstOrNull { it.packageName == pkg } ?: return
        AppLog.i("ASSIST страж музыки: play $pkg", false)
        runCatching { c.transportControls.play() }
    }
}
