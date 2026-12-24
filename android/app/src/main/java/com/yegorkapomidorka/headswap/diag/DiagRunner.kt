package com.yegorkapomidorka.headswap.diag

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.yegorkapomidorka.headswap.AppLog
import com.yegorkapomidorka.headswap.aa.AaPrefs
import com.yegorkapomidorka.headswap.ui.LogShare
import java.io.File
import java.io.RandomAccessFile

/** Обвязка LogDiag для приложения: правила из assets, логи из LogShare, работа в фоне, результат на главном потоке. */
object DiagRunner {
    private const val RULES_ASSET = "logdiag_rules.json"
    private const val MAX_LOGS = 5
    private const val MAX_FILE_BYTES = 4L * 1024 * 1024
    private const val CUT_MARK = "[... начало обрезано ...]"

    fun run(ctx: Context, onDone: (Result<LogDiag.Result>) -> Unit) {
        val app = ctx.applicationContext
        val main = Handler(Looper.getMainLooper())
        Thread({
            val r = runCatching { analyze(app) }
            r.exceptionOrNull()?.let { AppLog.e("диагностика подключения не удалась", it) }
            main.post { onDone(r) }
        }, "logdiag").start()
    }

    @Volatile private var cachedRules: LogDiag.Rules? = null

    /** Правила из assets (файл не меняется за жизнь процесса; кэш нужен бейджу на главном, он считается при каждом показе). */
    fun rules(ctx: Context): LogDiag.Rules = cachedRules
        ?: ctx.assets.open(RULES_ASSET).use { LogDiag.parseRules(it.readBytes().toString(Charsets.UTF_8)) }.also { cachedRules = it }

    fun appVersion(ctx: Context): String? = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
    } catch (_: Exception) {
        null
    }

    fun knownCar(aa: AaPrefs): KnownIssues.Car = KnownIssues.car(aa.carPreset, aa.carMake, aa.lastHuName, aa.lastHuChannel)

    /** Факты связки для known: телефон и машина (выбранная или последняя ГУ, AaPrefs.lastHu*). */
    fun knownFacts(ctx: Context): Map<String, Any?> {
        val car = knownCar(AaPrefs(ctx))
        return KnownIssues.facts(
            Build.MANUFACTURER, Build.BRAND, Build.MODEL, Build.VERSION.SDK_INT,
            car.make, car.hu, car.channel,
        )
    }

    /** ГУ подключалась до того, как приложение научилось её запоминать: один раз берём последнюю из логов. [onFound] на главном потоке. */
    fun backfillHu(ctx: Context, onFound: () -> Unit) {
        val app = ctx.applicationContext
        val aa = AaPrefs(app)
        if (aa.huLogsScanned || aa.lastHuChannel != null) return
        Thread({
            runCatching {
                for (f in LogShare.logFiles(app)) {
                    val (name, channel) = f.useLines { KnownIssues.lastHuInLog(it) } ?: continue
                    if (aa.lastHuChannel == null) aa.saveHuId(name, channel, f.lastModified())      // живая сессия могла успеть раньше
                    AppLog.i("известное для ГУ: из лога ${f.name} взята ГУ ${name ?: "без имени"}, channel $channel")
                    Handler(Looper.getMainLooper()).post(onFound)
                    break
                }
                aa.huLogsScanned = true
            }.onFailure { AppLog.e("известное для ГУ: логи не прочитаны", it) }
        }, "hu-backfill").start()
    }

    /** Совпадения known для этой связки; пусто, если правила не прочитались. */
    fun knownMatches(ctx: Context): List<KnownIssues.Match> =
        runCatching { KnownIssues.match(rules(ctx), knownFacts(ctx), appVersion(ctx)) }
            .onFailure { AppLog.e("известное для ГУ: правила не разобраны", it) }
            .getOrDefault(emptyList())

    private fun analyze(ctx: Context): LogDiag.Result {
        val rules = rules(ctx)
        val logs = LogShare.logFiles(ctx).take(MAX_LOGS).reversed().map { it.name to readTail(it) }
        val ver = appVersion(ctx)
        val env = LogDiag.Env(ver, "${Build.MANUFACTURER} ${Build.MODEL}", Build.VERSION.RELEASE, Build.VERSION.SDK_INT)
        val en = ctx.resources.configuration.locales[0].language != "ru"
        return LogDiag.run(logs, env, rules, en)
    }

    /** Файл целиком или последние MAX_FILE_BYTES: без неполной первой строки, с пометкой в начале (как в zip отчёта). */
    private fun readTail(f: File): String = RandomAccessFile(f, "r").use { raf ->
        val len = raf.length()
        val cut = len > MAX_FILE_BYTES
        if (cut) raf.seek(len - MAX_FILE_BYTES)
        val bytes = ByteArray((if (cut) MAX_FILE_BYTES else len).toInt())
        raf.readFully(bytes)
        val text = bytes.toString(Charsets.UTF_8)
        if (cut) CUT_MARK + "\n" + text.substringAfter('\n', "") else text
    }
}
