package com.yegorkapomidorka.headswap.launcher

import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import com.yegorkapomidorka.headswap.AppLog
import com.yegorkapomidorka.headswap.dex.SleepDiagProbe
import java.util.Calendar
import java.util.concurrent.Executors

/**
 * Что делает Алиса со звуком, из `dump audio` (h1292 test4). Публичные AudioRecordingConfiguration не отличают слушание
 * Алисы от фонового споттера (один AudioRecord), а вот фокус она держит ровно на время диалога: берёт
 * GAIN_TRANSIENT_EXCLUSIVE при старте и отпускает в конце (Android 16, телефон Егора 26.11). Дамп снимает главный процесс
 * через Binder.dump под принятым DUMP ([SleepDiagProbe.dumpService]); нет права - [unavailable], работаем по фазам плашки.
 */
internal object AliceAudio {
    enum class Kind { FOCUS_REQ, FOCUS_ABANDON, MIC_START, MIC_STOP, SPEECH_START, SPEECH_STOP }

    /** [ts] - мс с эпохи (журнал без года), [id] - req / session / piid. */
    data class Event(val ts: Long, val kind: Kind, val id: Int, val raw: String)

    /** [focusHeld] - в стеке фокуса есть Алиса сейчас; [events] - только с метки нажатия; [speechNow] - её речевой плеер играет. */
    data class Snapshot(
        val takenAt: Long, val focusHeld: Boolean, val speechNow: Boolean,
        val events: List<Event>, val hardening: List<String>, val denied: List<String>,
    )

    /** Запас на часы сервиса и нажатие: запрос фокуса приходит через ~40 мс после кнопки, но не раньше неё. */
    const val SLACK_MS = 1_000L

    private val TS = Regex("""^(\d\d)-(\d\d) (\d\d):(\d\d):(\d\d):(\d{3}) (.*)$""")
    private val PACK = Regex("""-- pack: (\S+) --""")
    private val CALLING = Regex("""callingPack=(\S+)""")
    private val REQ = Regex("""\breq=(\d+)""")
    private val REC = Regex("""^rec (start|update|stop) riid:\d+ uid:\d+ session:(\d+) .*pack:(\S+)""")
    private val NEW_PLAYER = Regex("""^new player piid:(\d+) .*package:(\S+) .*content=CONTENT_TYPE_SPEECH""")
    private val PLAYER = Regex("""^player piid:(\d+) event:(started|stopped|paused|released)""")
    private val DENIED = Regex("""(?i)focus.*(denied|failed|rejected)|(denied|failed|rejected).*focus""")

    /** Время строки журнала "MM-dd HH:mm:ss:SSS" (без года, зона устройства). Через Новый год ошибётся на год - диалог не длится так долго. */
    fun parseTs(month: Int, day: Int, h: Int, m: Int, s: Int, ms: Int, year: Int): Long =
        Calendar.getInstance().apply { clear(); set(year, month - 1, day, h, m, s); set(Calendar.MILLISECOND, ms) }.timeInMillis

    /**
     * Чистый разбор [dump]. [pkgs] - пакеты Алисы, [sinceMs] - метка нажатия (события старше минус [SLACK_MS] отбрасываем),
     * [year] - для журнала без года, [takenAt] - когда снят дамп.
     */
    fun parse(dump: String, pkgs: Set<String>, sinceMs: Long, year: Int, takenAt: Long): Snapshot {
        val lines = dump.lines()
        var focusHeld = false
        val stack = lines.indexOfFirst { it.startsWith("Audio Focus stack entries") }
        if (stack >= 0) {
            for (i in stack + 1 until lines.size) {
                val l = lines[i].trim()
                if (!l.startsWith("source:")) break
                if (PACK.find(l)?.groupValues?.get(1) in pkgs) focusHeld = true
            }
        }
        // речевые плееры Алисы: "new player" и события плеера в журнале идут в разных секциях
        val stamped = lines.mapNotNull { TS.find(it.trim()) }
        val speech = HashSet<Int>()
        for (t in stamped) NEW_PLAYER.find(t.groupValues[7])?.let { if (it.groupValues[2] in pkgs) speech.add(it.groupValues[1].toInt()) }
        val all = ArrayList<Event>()
        val hardening = ArrayList<String>()
        val denied = ArrayList<String>()
        for (t in stamped) {
            val raw = t.value
            val g = t.groupValues
            val ts = parseTs(g[1].toInt(), g[2].toInt(), g[3].toInt(), g[4].toInt(), g[5].toInt(), g[6].toInt(), year)
            val body = g[7]
            fun mine() = pkgs.any { body.contains(it) }
            when {
                body.startsWith("requestAudioFocus()") && CALLING.find(body)?.groupValues?.get(1) in pkgs ->
                    all.add(Event(ts, Kind.FOCUS_REQ, REQ.find(body)?.groupValues?.get(1)?.toInt() ?: 0, raw))
                body.startsWith("abandonAudioFocus()") && CALLING.find(body)?.groupValues?.get(1) in pkgs ->
                    all.add(Event(ts, Kind.FOCUS_ABANDON, 0, raw))
                body.startsWith("AudioHardening") && mine() -> hardening.add(raw)
                DENIED.containsMatchIn(body) && mine() -> denied.add(raw)
                else -> {
                    REC.find(body)?.let { r ->
                        if (r.groupValues[3] in pkgs) all.add(Event(ts, if (r.groupValues[1] == "stop") Kind.MIC_STOP else Kind.MIC_START, r.groupValues[2].toInt(), raw))
                    }
                    PLAYER.find(body)?.let { p ->
                        val piid = p.groupValues[1].toInt()
                        if (piid in speech) all.add(Event(ts, if (p.groupValues[2] == "started") Kind.SPEECH_START else Kind.SPEECH_STOP, piid, raw))
                    }
                }
            }
        }
        // речь играет, если последнее событие хотя бы одного её плеера - started (журнал по времени, плееры независимы)
        val lastPerPlayer = all.filter { it.kind == Kind.SPEECH_START || it.kind == Kind.SPEECH_STOP }.groupBy { it.id }.mapValues { e -> e.value.maxByOrNull { it.ts } }
        val speechNow = lastPerPlayer.values.any { it?.kind == Kind.SPEECH_START }
        val from = sinceMs - SLACK_MS
        return Snapshot(takenAt, focusHeld, speechNow, all.filter { it.ts >= from }.sortedBy { it.ts }, hardening.takeLast(3), denied.takeLast(3))
    }

    /** Последний снимок после [begin]; null - ещё нет. */
    @Volatile var latest: Snapshot? = null
        private set
    /** Нет права DUMP или дамп упал: по-старому, по фазам плашки. Сбрасывается на каждом нажатии. */
    @Volatile var unavailable = false
        private set
    /**
     * Для плашки ([AliceVoice]): true - Алиса держит фокус, false - отпустила после разговора, null - нет данных
     * (дамп недоступен, фокус не появлялся, не Honda с BT).
     */
    @Volatile var focus: Boolean? = null

    @Volatile private var since = 0L
    private var lastStart = 0L
    @Volatile private var inFlight = false
    private var unavailableLogged = false
    private val executor by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "alice-audio-dump").apply { isDaemon = true } } }

    /** Нажатие кнопки голоса: [pressAt] - System.currentTimeMillis(). Главный поток. */
    fun begin(pressAt: Long) {
        since = pressAt
        latest = null
        unavailable = false
        focus = null
    }

    /** Тик voiceHold, главный поток: не чаще раза в [PERIOD_MS] запустить дамп в фоне. */
    fun poll(ctx: Context) {
        val now = SystemClock.uptimeMillis()
        if (inFlight || unavailable || now - lastStart < PERIOD_MS) return
        if (ctx.checkSelfPermission(SleepDiagProbe.PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            fail("нет права DUMP (нужна активация с ПК)"); return
        }
        inFlight = true
        lastStart = now
        val app = ctx.applicationContext
        val pressAt = since
        val pkgs = LauncherActions.ALICE_PACKAGES.toSet()
        executor.execute {
            try {
                val takenAt = System.currentTimeMillis()
                val text = SleepDiagProbe.dumpService(app, "audio", "alicedump.txt")
                check(text.isNotBlank()) { "пустой дамп" }
                val snap = parse(text, pkgs, pressAt, Calendar.getInstance().get(Calendar.YEAR), takenAt)
                if (pressAt == since) latest = snap
            } catch (e: Throwable) {
                fail("${e.javaClass.simpleName}: ${e.message}")
            } finally {
                inFlight = false
            }
        }
    }

    private fun fail(why: String) {
        unavailable = true
        if (!unavailableLogged) { unavailableLogged = true; AppLog.i("ASSIST dump audio недоступен: $why", false) }
    }

    private const val PERIOD_MS = 500L
}
