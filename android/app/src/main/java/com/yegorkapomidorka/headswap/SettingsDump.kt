package com.yegorkapomidorka.headswap

import android.content.Context
import com.yegorkapomidorka.headswap.aa.AaPrefs
import java.io.File

/**
 * Все настройки юзера в лог на старте сессии (h1806: по логу не было видно ни выбранного разрешения, ни перекодирования).
 * Читает все файлы SharedPreferences приложения, новые настройки попадают сами. Пароли, токены и nonce не пишутся.
 */
object SettingsDump {
    /** Служебные файлы, не настройки: трассы падений, ответы на подсказки диагноста, кэш найденного обновления. */
    private val SKIP_FILES = setOf("crashlog", "diag_feedback", "update")
    /** Пароли, SSID, ключи в лог не пишутся (инвариант ARCHITECTURE.md, «Логи»): только задан/пусто. */
    private val SECRET = Regex("(?i)pass|ssid|token|nonce|secret|psk")
    private const val VALUE_MAX = 120

    fun log(ctx: Context) {
        val dir = File(ctx.applicationInfo.dataDir, "shared_prefs")
        val names = dir.list()?.filter { it.endsWith(".xml") }?.map { it.removeSuffix(".xml") }.orEmpty()
        val files = names.filter { it !in SKIP_FILES }.associateWith { ctx.getSharedPreferences(it, Context.MODE_PRIVATE).all }
        lines(files).forEach { AppLog.i(it, ui = false) }
        // ключа, которого юзер не трогал, в prefs нет - видео пишем всегда, с умолчаниями и итогом
        val aa = AaPrefs(ctx)
        AppLog.i("НАСТРОЙКИ видео: videoMode=${aa.videoMode.name}, customRes=${aa.customRes}, transcode=${aa.transcode}, " +
            "итог=${aa.videoGeometry.effective(aa.transcode).label}", ui = false)
    }

    /** Строка на файл: «НАСТРОЙКИ aa: key=value, …», файлы и ключи по алфавиту. */
    fun lines(files: Map<String, Map<String, *>>): List<String> =
        files.toSortedMap().filterValues { it.isNotEmpty() }.map { (file, kv) ->
            "НАСТРОЙКИ $file: " + kv.toSortedMap().entries.joinToString(", ") { (k, v) -> "$k=${value(k, v)}" }
        }

    private fun value(key: String, v: Any?): String = when {
        SECRET.containsMatchIn(key) -> if (v == null || v == "") "(пусто)" else "(задан)"
        v is Set<*> -> v.map { it.toString() }.sorted().joinToString("|", "[", "]").short()
        else -> v.toString().replace('\n', ' ').short()
    }

    private fun String.short() = if (length <= VALUE_MAX) this else take(VALUE_MAX) + "…(${length})"
}
