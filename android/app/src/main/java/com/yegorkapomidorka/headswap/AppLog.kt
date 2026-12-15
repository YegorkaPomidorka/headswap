package com.yegorkapomidorka.headswap

import android.content.Context
import android.util.Log
import com.yegorkapomidorka.headswap.aa.AaPrefs
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * Лог в три места: logcat (тег Headswap), файл headswap-<timestamp>.log в getExternalFilesDir(null)
 * и кольцо последних строк для экрана. Подробности (hexdump) идут только в logcat и файл.
 *
 * Обычный режим (ADR 0099): без hexdump сообщений и SLEEPDIAG, файл больше [MAX_FILE_BYTES] закрывается и начинается
 * новый, на диске остаются новейшие логи в пределах [KEEP_BYTES]. Расширенный ([verbose], «Для разработчиков») - всё пишется и копится.
 */
object AppLog {
    const val TAG = "Headswap"
    private const val RING = 200
    /** Ротация в обычном режиме; столько же берёт zip с конца файла, так что в архив файл идёт целиком. */
    const val MAX_FILE_BYTES = 4L * 1024 * 1024
    const val KEEP_BYTES = 20L * 1024 * 1024

    /** Расширенное логирование: hexdump сообщений и сырого потока, без чистки старых файлов. */
    @Volatile
    var verbose = false

    private val ring = ArrayDeque<String>()
    private val tsFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private var out: FileOutputStream? = null
    private var dir: File? = null
    private var written = 0L
    var file: File? = null
        private set

    @Synchronized
    fun init(ctx: Context) {
        verbose = AaPrefs(ctx).verboseLog
        if (out != null) return
        dir = (ctx.getExternalFilesDir(null) ?: ctx.filesDir).also { it.mkdirs() }
        open()
        CrashLog.install(ctx)
    }

    private fun open() {
        val d = dir ?: return
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val f = File(d, "headswap-$stamp.log")
        try {
            out = FileOutputStream(f, true)
            file = f
            written = f.length()
        } catch (e: Exception) {
            Log.e(TAG, "не открыть файл лога $f", e)
        }
        i("лог: ${f.absolutePath}${if (verbose) " (расширенный)" else ""}")
        if (!verbose) Thread({ prune(d, f) }, "log-prune").start()
    }

    /** Удалить старые headswap-*.log сверх [KEEP_BYTES]; текущий не трогаем. */
    private fun prune(d: File, cur: File) {
        val files = d.listFiles { f -> f.name.startsWith("headswap-") && f.name.endsWith(".log") }
            ?.sortedByDescending { it.name } ?: return
        val keep = keepNewest(files.map { it.length() }, KEEP_BYTES)
        var n = 0
        for (f in files.drop(keep)) if (f != cur && f.delete()) n++
        if (n > 0) i("лог: удалено старых файлов $n", false)
    }

    /** Сколько новейших файлов (размеры от новых к старым) влезает в [budget]; хотя бы один. */
    fun keepNewest(sizes: List<Long>, budget: Long): Int {
        var sum = 0L
        sizes.forEachIndexed { i, s ->
            sum += s
            if (sum > budget) return maxOf(i, 1)
        }
        return sizes.size
    }

    /** Строка для всех приёмников (экран тоже, если ui=true). */
    @Synchronized
    fun i(line: String, ui: Boolean = true) {
        Log.i(TAG, line)
        write(line)
        if (ui) {
            ring.addLast(tsFmt.format(Date()) + " " + line)
            while (ring.size > RING) ring.removeFirst()
        }
    }

    /** Подробности: только logcat и файл. */
    @Synchronized
    fun detail(text: String) {
        for (l in text.split('\n')) Log.d(TAG, l)
        write(text)
    }

    @Synchronized
    fun e(line: String, t: Throwable? = null) {
        Log.e(TAG, line, t)
        val full = if (t != null) "$line: ${t.javaClass.simpleName}: ${t.message}" else line
        write("ERROR $full")
        ring.addLast(tsFmt.format(Date()) + " ERROR " + full)
        while (ring.size > RING) ring.removeFirst()
    }

    @Synchronized
    fun lastLines(): List<String> = ring.toList()

    /** Очистить строки на экране (файл лога не трогаем). */
    @Synchronized
    fun clearRing() = ring.clear()

    private fun write(text: String) {
        val o = out ?: return
        try {
            val b = (tsFmt.format(Date()) + " " + text + "\n").toByteArray(Charsets.UTF_8)
            o.write(b)
            o.flush()
            written += b.size
        } catch (_: Exception) {
        }
        if (!verbose && written > MAX_FILE_BYTES) {
            out = null
            runCatching { o.close() }
            open()
        }
    }

    /** Лог одного сообщения: заголовок; в расширенном режиме ещё hexdump первых 256 байт inner. */
    fun msg(dir: String, chan: Int, outerLen: Int, type: Int, len: Int, decoded: String?, inner: ByteArray, ui: Boolean = true, note: String = "") {
        // в BT OOB-сообщениях passKey/hash/randomizer, а лог уходит пользователю в zip
        if (type == Msg.HU_BT_OOB_INFO || type == Msg.MD_BT_OOB_INFO) {
            i("$dir ${Ch.name(chan)} ${Msg.hex(type)} ${Msg.name(type)} len=$len <скрыто>", ui)
            return
        }
        val head = "$dir ${Ch.name(chan)} ${Msg.hex(type)} ${Msg.name(type)} len=$len" +
            (if (decoded != null) " $decoded" else "") + note
        i(head, ui)
        if (verbose) detail("    outer: chan=$chan len=$outerLen\n" + Hex.dump(inner, 256).prependIndent("    "))
    }
}
