package com.yegorkapomidorka.headswap.link.box

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.PatternMatcher
import com.yegorkapomidorka.headswap.link.car.WlModePrefs
import com.yegorkapomidorka.headswap.link.diag.WLog
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Прошивальщик бокса smartBox: скачать .swu с GitHub, войти в Wi-Fi бокса, залить по протоколу панели ([BoxFlashProto]),
 * применить и дождаться возврата бокса. Состояние для экрана - поля [step], [progress], [boxName], [wrong]
 * (экран опрашивает их в tick, как [com.yegorkapomidorka.headswap.update.Updater]). Вся работа - в одной нити на запуск.
 *
 * Сеть бокса держит свой запрос [Link]; HTTP идёт через `network.openConnection`, процесс к сети не привязываем.
 * Обрыв до submition безопасен: бокс ничего не применил.
 */
object BoxFlasher {
    enum class Step { IDLE, DOWNLOAD, JOIN, CONFIRM, UPLOAD, INSTALL, REBOOT, DONE, FAIL_NET, FAIL_UPLOAD, WRONG, LOST }

    enum class Target { HEADSWAP, STOCK }

    @Volatile
    var step = Step.IDLE
        private set

    /** 0..100, только пока [step] = UPLOAD. */
    @Volatile
    var progress = 0
        private set

    @Volatile
    var target = Target.HEADSWAP
        private set

    /** Имя Wi-Fi бокса (SSID) или null, если система его не отдала. */
    @Volatile
    var boxName: String? = null
        private set

    /** Что ответил неподходящий бокс (пусто - не ответил); null вне [Step.WRONG]. */
    @Volatile
    var wrong: Map<String, String>? = null
        private set

    private class Cancelled : Exception()

    /** Сбой со своим исходным состоянием экрана. */
    private class Failed(val to: Step, message: String, cause: Throwable? = null) : Exception(message, cause)

    @Volatile private var gen = 0
    @Volatile private var thread: Thread? = null
    @Volatile private var confirmed = false
    private lateinit var app: Context
    private var link: Link? = null

    private fun fwOf(c: BoxFlashProto.Chip): BoxFw = if (target == Target.HEADSWAP) c.headswap else c.stock

    /** Прошивка и чип текущего бокса; выбираются после getversion/getboxinfos и сохраняются для recheck. */
    @Volatile private var fw: BoxFw = BoxFlashProto.AK3918AN.headswap
    @Volatile private var activeChip: BoxFlashProto.Chip? = null

    /** Состояния, в которых отмены нет: в бокс уже идёт заливка или установка. */
    val busy: Boolean get() = step == Step.UPLOAD || step == Step.INSTALL || step == Step.REBOOT

    @Synchronized
    fun start(ctx: Context, target: Target) {
        if (step != Step.IDLE) return
        app = ctx.applicationContext
        this.target = target
        boxName = null
        run(Step.DOWNLOAD)
    }

    /** CONFIRM -> UPLOAD: человек согласился прошить. */
    fun confirm() {
        if (step == Step.CONFIRM) confirmed = true
    }

    /** FAIL_UPLOAD - заново с входа в Wi-Fi; FAIL_NET - заново со скачивания. */
    @Synchronized
    fun retry() {
        when (step) {
            Step.FAIL_NET -> run(Step.DOWNLOAD)
            Step.FAIL_UPLOAD -> run(Step.JOIN)
            else -> {}
        }
    }

    /** LOST: войти в сеть бокса и ещё раз спросить версию. */
    @Synchronized
    fun recheck() {
        if (step == Step.LOST) run(Step.JOIN, recheck = true)
    }

    /** Отмена там, где она допустима (не при заливке, установке и перезагрузке). */
    @Synchronized
    fun cancel() {
        if (busy) return
        stop()
        step = Step.IDLE
    }

    /** Закрыть итог (WRONG, DONE) и любое состояние, где отмена допустима. */
    fun reset() = cancel()

    private fun stop() {
        gen++
        thread?.interrupt()
        thread = null
        link?.close()
        link = null
        confirmed = false
        wrong = null
    }

    /** Запуск нити: [from] - первое состояние экрана (DOWNLOAD или JOIN); [recheck] - только войти в сеть и проверить версию. */
    private fun run(from: Step, recheck: Boolean = false) {
        stop()
        val my = gen
        progress = 0
        step = from
        thread = Thread({
            try {
                work(my, recheck)
            } catch (_: Cancelled) {
            } catch (e: Failed) {
                WLog.ev(WLog.LINK, "box-flash-fail", "to" to e.to, "err" to e.message)
                finish(my, e.to)
            } catch (e: InterruptedException) {
            } catch (e: Exception) {
                WLog.ev(WLog.LINK, "box-flash-fail", "err" to e.javaClass.simpleName, "msg" to e.message)
                finish(my, Step.FAIL_UPLOAD)
            }
        }, "box-flash").also { it.start() }
    }

    @Synchronized
    private fun finish(my: Int, to: Step) {
        if (my != gen) return
        link?.close()
        link = null
        if (to == Step.DONE) {
            val p = WlModePrefs(app)
            p.boxFlashed = target == Target.HEADSWAP
            p.boxFlashedName = if (target == Target.HEADSWAP) boxName else null
        }
        step = to
    }

    @Synchronized
    private fun setStep(my: Int, s: Step) {
        if (my == gen) step = s
    }

    private fun alive(my: Int) {
        if (my != gen) throw Cancelled()
    }

    private fun work(my: Int, recheck: Boolean) {
        if (recheck) {
            // «Проверить снова»: бокс не вернулся после ребута, смотрим, появился ли тот же чип
            val l = join(my, Step.LOST)
            val v = version(l, my, 20_000)
            val returned = v?.let { BoxFlashProto.chipOf(it) }
            val expected = activeChip
            if (returned == null || (expected != null && returned != expected)) {
                throw Failed(Step.LOST, "бокс не отвечает или другой чип")
            }
            finish(my, Step.DONE)
            return
        }
        // Чип узнаем только в сети бокса, а интернета там нет: качаем под все чипы. Лежащий в кэше и сошедшийся файл
        // не качается, на retry с JOIN это мгновенно.
        val files = BoxFlashProto.CHIPS.associateWith { download(my, fwOf(it)) }
        setStep(my, Step.JOIN)
        val l = join(my, Step.IDLE)
        val v = version(l, my, 8_000)
        val chip = v?.let { BoxFlashProto.chipOf(it) }
        if (chip == null) {
            wrong = v ?: emptyMap()
            WLog.ev(WLog.LINK, "box-flash-wrong", "answered" to (v != null))
            throw Failed(Step.WRONG, "бокс не подходит")
        }
        activeChip = chip
        fw = fwOf(chip)
        val file = files.getValue(chip)
        WLog.ev(WLog.LINK, "box-flash-chip", "platform" to chip.platform, "fw" to fw.name)
        setStep(my, Step.CONFIRM)
        while (!confirmed) {
            alive(my)
            if (l.lost) throw Failed(Step.FAIL_UPLOAD, "сеть бокса пропала до подтверждения")
            Thread.sleep(100)
        }
        setStep(my, Step.UPLOAD)
        if (chip.proto == BoxFlashProto.Proto.HW501) {
            uploadHw501(l, file, my)
            setStep(my, Step.INSTALL)
            installHw501(l, my)
            setStep(my, Step.REBOOT)
            waitReturn(l, my, chip, dropWaitMs = 60_000L, sendReboot = false)
            finish(my, Step.DONE)
            return
        }
        upload(l, file, my)
        setStep(my, Step.INSTALL)
        val sub = http(l, "GET", BoxFlashProto.submitUrl(fw.name), null, 20_000)
        // WLog режет значение на 120 символах, а команда распаковки стоит в ответе дальше - пишем кусками
        val resp = sub.replace('\n', ' ').take(360).chunked(120)
        WLog.ev(WLog.LINK, "box-flash-submit", "ok" to BoxFlashProto.submitOk(sub),
            "resp" to resp.getOrElse(0) { "" }, "resp2" to resp.getOrElse(1) { "" }, "resp3" to resp.getOrElse(2) { "" })
        if (!BoxFlashProto.submitOk(sub)) throw Failed(Step.FAIL_UPLOAD, "submition без success download")
        setStep(my, Step.REBOOT)
        waitReturn(l, my, chip, dropWaitMs = 10_000L, sendReboot = true)
        finish(my, Step.DONE)
    }

    // --- скачивание ---

    /** Файл в cacheDir/boxfw; уже лежащий и совпавший по размеру и md5 не качаем. До входа в Wi-Fi бокса: в его сети интернета нет. */
    private fun download(my: Int, fw: BoxFw): File {
        val dir = File(app.cacheDir, "boxfw").apply { mkdirs() }
        val f = File(dir, fw.name)
        if (f.isFile && f.length() == fw.size && md5(f) == fw.md5) return f
        f.delete()
        val part = File(dir, fw.name + ".part")
        try {
            val c = URL(fw.url).openConnection() as HttpURLConnection
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            try {
                if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
                val md = MessageDigest.getInstance("MD5")
                part.outputStream().use { out ->
                    c.inputStream.use { inp ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            alive(my)
                            val n = inp.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            md.update(buf, 0, n)
                        }
                    }
                }
                val sum = BoxFlashProto.hex(md.digest())
                if (part.length() != fw.size || sum != fw.md5) throw IOException("размер ${part.length()}, md5 $sum")
            } finally {
                c.disconnect()
            }
        } catch (e: Cancelled) {
            part.delete()
            throw e
        } catch (e: Exception) {
            part.delete()
            throw Failed(Step.FAIL_NET, "скачивание: ${e.message}", e)
        }
        if (!part.renameTo(f)) throw Failed(Step.FAIL_NET, "переименование .part")
        WLog.ev(WLog.LINK, "box-flash-downloaded", "size" to f.length())
        return f
    }

    private fun md5(f: File): String {
        val md = MessageDigest.getInstance("MD5")
        f.inputStream().use { i ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = i.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return BoxFlashProto.hex(md.digest())
    }

    // --- сеть бокса ---

    /** Запрос сети бокса и то, что колбэк о ней узнал. Поля пишет нить ConnectivityManager, читает наша. */
    private class Link(val cm: ConnectivityManager) {
        @Volatile var net: Network? = null
        @Volatile var ssid: String? = null
        @Volatile var lost = false
        @Volatile var unavailable = false
        var cb: ConnectivityManager.NetworkCallback? = null

        fun onAvail(n: Network) { net = n; lost = false }
        fun onLost(n: Network) { if (n == net) lost = true }
        fun onCaps(c: NetworkCapabilities) {
            val s = (c.transportInfo as? WifiInfo)?.ssid?.trim('"')
            // без FLAG_INCLUDE_LOCATION_INFO (API 31+) система отдаёт заглушку
            if (!s.isNullOrEmpty() && !s.startsWith("<unknown")) ssid = s
        }

        fun close() {
            cb?.let { try { cm.unregisterNetworkCallback(it) } catch (_: Exception) {} }
            cb = null
        }
    }

    /** Войти в Wi-Fi бокса: системный диалог выбора сети. Закрыли диалог или вышло время - состояние [onNone] без ошибки. */
    private fun join(my: Int, onNone: Step): Link {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        // бокс в скане - только его сеть; нет - все по очереди (скан бывает пустым или старым, h1867)
        val seen = pickAp()
        val aps = seen?.let { listOf(it) } ?: APS
        val timeoutMs = if (aps.size == 1) 60_000 else 20_000
        var found: Link? = null
        for (a in aps) {
            ap = a
            WLog.ev(WLog.LINK, "box-flash-ap", "prefix" to a.first, "scan" to (seen != null))
            val t0 = System.currentTimeMillis()
            val cur = request(cm, timeoutMs)
            link?.close()
            link = cur
            while (cur.net == null && !cur.unavailable) {
                alive(my)
                Thread.sleep(100)
            }
            if (cur.net != null) { found = cur; break }
            // раньше срока onUnavailable приходит только от «Отмена» в системном диалоге - дальше не перебираем
            val cancelled = System.currentTimeMillis() - t0 < timeoutMs - 2_000
            WLog.ev(WLog.LINK, "box-flash-join-unavailable", "prefix" to a.first, "cancelled" to cancelled)
            if (cancelled) break
        }
        val l = found ?: run {
            finish(my, onNone)
            throw Cancelled()
        }
        await(my, 1_500) { l.ssid != null }      // SSID приходит отдельным колбэком после onAvailable
        boxName = l.ssid ?: boxName
        WLog.ev(WLog.LINK, "box-flash-joined", "named" to (boxName != null))
        return l
    }

    /** Сети боксов: префикс SSID и заводской пароль. Один запрос - один пароль, поэтому выбираем по скану. */
    private val APS = listOf("Wireless" to "12345678", "smartBox" to "88888888")      // smartBox: AX1800M, h1867

    @Volatile private var ap = APS[0]

    /** Сеть бокса из кэша последнего скана; null - не видно (или нет разрешения). */
    private fun pickAp(): Pair<String, String>? {
        val wm = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
        @Suppress("DEPRECATION")
        val seen = try { wm.scanResults.map { it.SSID.orEmpty() } } catch (_: SecurityException) { emptyList() }
        return APS.firstOrNull { (p, _) -> seen.any { it.startsWith(p, true) } }
    }

    private fun request(cm: ConnectivityManager, timeoutMs: Int): Link {
        val spec = WifiNetworkSpecifier.Builder()
            .setSsidPattern(PatternMatcher(ap.first, PatternMatcher.PATTERN_PREFIX))
            .setWpa2Passphrase(ap.second).build()
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)      // AP бокса без интернета
            .setNetworkSpecifier(spec).build()
        val l = Link(cm)
        val cb = if (Build.VERSION.SDK_INT >= 31) {
            object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                override fun onAvailable(network: Network) = l.onAvail(network)
                override fun onLost(network: Network) = l.onLost(network)
                override fun onUnavailable() { l.unavailable = true }
                override fun onCapabilitiesChanged(network: Network, c: NetworkCapabilities) = l.onCaps(c)
            }
        } else {
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = l.onAvail(network)
                override fun onLost(network: Network) = l.onLost(network)
                override fun onUnavailable() { l.unavailable = true }
                override fun onCapabilitiesChanged(network: Network, c: NetworkCapabilities) = l.onCaps(c)
            }
        }
        l.cb = cb
        cm.requestNetwork(req, cb, timeoutMs)
        return l
    }

    /** getversion (Suding) или getboxinfos (HW501) с повторами: веб-панель поднимается позже Wi-Fi. null - не ответила за [ms]. */
    private fun version(l: Link, my: Int, ms: Long): Map<String, String>? {
        val end = System.currentTimeMillis() + ms
        while (true) {
            alive(my)
            if (l.net != null && !l.lost) {
                try {
                    return BoxFlashProto.parseVersion(http(l, "GET", "${BoxFlashProto.HOST}/cgi-bin/getversion.cgi", null, 4_000))
                } catch (e: IOException) {
                    WLog.ev(WLog.LINK, "box-flash-version-retry", "err" to e.javaClass.simpleName)
                }
                try {
                    val info = BoxFlashProto.parseHw501Info(http(l, "GET", "${BoxFlashProto.HOST}/getboxinfos", null, 4_000))
                    if (info.isNotEmpty()) return info
                } catch (e: IOException) {
                    WLog.ev(WLog.LINK, "box-flash-hw501-retry", "err" to e.javaClass.simpleName)
                }
            }
            if (System.currentTimeMillis() >= end) return null
            Thread.sleep(1_500)
        }
    }

    private fun http(
        l: Link,
        method: String,
        url: String,
        body: ByteArray?,
        readMs: Int,
        contentType: String = BoxFlashProto.CONTENT_TYPE,
    ): String {
        val n = l.net ?: throw IOException("нет сети бокса")
        val c = n.openConnection(URL(url)) as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 5_000
            c.readTimeout = readMs
            c.useCaches = false
            c.setRequestProperty("Connection", "close")
            if (body != null) {
                c.doOutput = true
                c.setFixedLengthStreamingMode(body.size)
                c.setRequestProperty("Content-Type", contentType)
                c.outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            val text = (if (code >= 400) c.errorStream else c.inputStream)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            if (code >= 400) throw IOException("HTTP $code")
            return text
        } finally {
            c.disconnect()
        }
    }

    // --- заливка, ребут ---

    private fun uploadChunks(l: Link, my: Int, n: Int, send: (Int) -> Unit) {
        for (i in 0 until n) {
            alive(my)
            if (l.lost) throw Failed(Step.FAIL_UPLOAD, "сеть бокса пропала на куске ${i + 1}/$n")
            try {
                send(i)
            } catch (e: IOException) {
                throw Failed(Step.FAIL_UPLOAD, "кусок ${i + 1}/$n: ${e.javaClass.simpleName} ${e.message}", e)
            }
            progress = (i + 1) * 100 / n
        }
    }

    private fun upload(l: Link, f: File, my: Int) {
        val data = f.readBytes()
        val n = BoxFlashProto.chunks(data.size.toLong())
        var last = ""
        uploadChunks(l, my, n) { i ->
            val off = i * BoxFlashProto.CHUNK
            val len = minOf(BoxFlashProto.CHUNK, data.size - off)
            val name = BoxFlashProto.chunkName(i, n, fw.name, fw.md5)
            val resp = http(l, "POST", "${BoxFlashProto.HOST}/cgi-bin/downfile.cgi", BoxFlashProto.multipart(name, data, off, len), 20_000)
            if (!BoxFlashProto.chunkOk(resp)) throw Failed(Step.FAIL_UPLOAD, "кусок ${i + 1}/$n без success")
            last = resp
        }
        if (!BoxFlashProto.lastChunkOk(last)) throw Failed(Step.FAIL_UPLOAD, "нет file check success")
        WLog.ev(WLog.LINK, "box-flash-uploaded", "chunks" to n)
    }

    private fun uploadHw501(l: Link, f: File, my: Int) {
        val data = f.readBytes()
        val n = BoxFlashProto.hw501Chunks(data.size.toLong())
        uploadChunks(l, my, n) { i ->
            val body = BoxFlashProto.hw501ChunkJson(BoxFlashProto.HW501_VERSION, i, data)
            val resp = http(l, "POST", "${BoxFlashProto.HOST}/uploadappdatas", body, 20_000, BoxFlashProto.JSON_CONTENT_TYPE)
            if (!BoxFlashProto.hw501ChunkOk(resp, i)) throw Failed(Step.FAIL_UPLOAD, "кусок ${i + 1}/$n: $resp")
        }
        WLog.ev(WLog.LINK, "box-flash-hw501-uploaded", "chunks" to n)
    }

    /** После /requestupdate запись в /dev/by-name/app уже могла начаться, поэтому любой сбой ведёт в LOST, а не FAIL_UPLOAD. */
    private fun installHw501(l: Link, my: Int) {
        val req = try {
            http(l, "POST", "${BoxFlashProto.HOST}/requestupdate", ByteArray(0), 20_000, BoxFlashProto.JSON_CONTENT_TYPE)
        } catch (e: IOException) {
            throw Failed(Step.LOST, "сбой /requestupdate HW501: ${e.message}", e)
        }
        WLog.ev(WLog.LINK, "box-flash-hw501-request", "resp" to req.take(120))
        val end = System.currentTimeMillis() + 90_000
        while (System.currentTimeMillis() < end) {
            alive(my)
            val st = try {
                http(l, "POST", "${BoxFlashProto.HOST}/getupdatestatus", ByteArray(0), 10_000, BoxFlashProto.JSON_CONTENT_TYPE)
            } catch (_: IOException) {
                ""
            }
            val pct = BoxFlashProto.hw501Percent(st)
            if (pct == 100) {
                WLog.ev(WLog.LINK, "box-flash-hw501-done", "pct" to pct)
                return
            }
            Thread.sleep(500)
        }
        throw Failed(Step.LOST, "таймаут /getupdatestatus HW501")
    }

    /**
     * Перезагрузка и проверка возврата того же чипа. Suding перезагружаем через reboot.cgi с повтором;
     * HW501 ждёт ручного переподключения питания (после 100% dd).
     */
    private fun waitReturn(l: Link, my: Int, chip: BoxFlashProto.Chip, dropWaitMs: Long, sendReboot: Boolean) {
        var cur = l
        var dropped = false
        if (sendReboot) {
            sleep(my, 3_000)
            for (attempt in 1..3) {
                try {
                    http(cur, "GET", "${BoxFlashProto.HOST}/cgi-bin/reboot.cgi", null, 5_000)
                } catch (_: IOException) {
                    // бокс мог оборвать ответ, уходя в ребут: исход видно по сети
                }
                WLog.ev(WLog.LINK, "box-flash-reboot-sent", "attempt" to attempt)
                if (await(my, dropWaitMs) { cur.lost }) {
                    dropped = true
                    break
                }
            }
        } else {
            dropped = await(my, dropWaitMs) { cur.lost }
        }
        if (!dropped) throw Failed(Step.LOST, "сеть бокса не пропала после прошивки")
        val end = System.currentTimeMillis() + 90_000
        // тот же запрос обычно сам ловит возвращённую сеть; не поймал за 30 с - просим заново
        if (!await(my, 30_000) { !cur.lost || cur.unavailable }) {
            WLog.ev(WLog.LINK, "box-flash-rerequest")
            cur = request(cur.cm, maxOf(1_000L, end - System.currentTimeMillis()).toInt())
            link?.close()
            link = cur
            val fresh = cur
            await(my, end - System.currentTimeMillis()) { fresh.net != null || fresh.unavailable }
        }
        val v = version(cur, my, maxOf(0L, end - System.currentTimeMillis()))
        if (v == null || BoxFlashProto.chipOf(v) != chip) throw Failed(Step.LOST, "бокс не вернулся")
    }

    private fun sleep(my: Int, ms: Long) {
        await(my, ms) { false }
    }

    /** Ждать условия до [ms] мс; false - не дождались. Отмена прерывает ожидание. */
    private fun await(my: Int, ms: Long, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (!cond()) {
            alive(my)
            if (System.currentTimeMillis() >= end) return false
            Thread.sleep(100)
        }
        return true
    }
}
