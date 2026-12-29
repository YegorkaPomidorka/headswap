package com.yegorkapomidorka.headswap.aa

import android.content.Context
import android.content.SharedPreferences
import com.yegorkapomidorka.headswap.AppLog
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong

/** Настройки AA-режима (отдельный файл prefs). */
class AaPrefs(ctx: Context) {
    private val sp: SharedPreferences = ctx.getSharedPreferences("aa", Context.MODE_PRIVATE)

    /** jvc (по умолчанию, принят AA 17.7 живьём) или hur. */
    var certSet: String
        get() = sp.getString("certSet", "jvc") ?: "jvc"
        set(v) = sp.edit().putString("certSet", v).apply()

    /** Звук AA -> CarLife по USB; по умолчанию вкл. */
    var usbAudio: Boolean
        get() = sp.getBoolean("usbAudio", true)
        set(v) = sp.edit().putBoolean("usbAudio", v).apply()

    /** Частота музыки в CarLife (имя MusicRate, по умолчанию Авто). Мост читает на каждый MEDIA INIT. */
    var musicRate: MusicRate
        get() = MusicRate.parse(sp.getString("musicRate", MusicRate.DEFAULT.name))
        set(v) = sp.edit().putString("musicRate", v.name).apply()

    /** Размер пакета музыки в CarLife (имя MediaChunk, по умолчанию Авто; эксперимент, не входит в пресеты авто). Мост читает на каждый буфер. */
    var mediaChunk: MediaChunk
        get() = MediaChunk.parse(sp.getString("mediaChunk", MediaChunk.DEFAULT.name))
        set(v) = sp.edit().putString("mediaChunk", v.name).apply()

    /**
     * Задержка видео на время воспроизведения в лаунчере, мс (0 = выкл). ГУ играет звук со своим буфером; 500 подобрано
     * на Vezel и стоит у всех (ADR 0088). Мост читает на каждый кадр.
     */
    var videoDelayMs: Int
        get() = sp.getInt("videoDelayMs", DEFAULT_VIDEO_DELAY_MS)
        set(v) = sp.edit().putInt("videoDelayMs", v).apply()

    /** Размер пакета речи в CarLife (имя VoiceChunk, по умолчанию Авто; эксперимент, не входит в пресеты авто). Мост читает на каждый пакет. */
    var voiceChunk: VoiceChunk
        get() = VoiceChunk.parse(sp.getString("voiceChunk", VoiceChunk.DEFAULT.name))
        set(v) = sp.edit().putString("voiceChunk", v.name).apply()

    /** Пре-ролл тишины перед подсказкой TTS (имя TtsPreroll, по умолчанию Авто; эксперимент, не входит в пресеты авто). Мост читает на каждый TTS INIT. */
    var ttsPreroll: TtsPreroll
        get() = TtsPreroll.parse(sp.getString("ttsPreroll", TtsPreroll.DEFAULT.name))
        set(v) = sp.edit().putString("ttsPreroll", v.name).apply()

    /** «Подсказки навигатора» (имя NavChannel VR/TTS/MIX, по умолчанию TTS, ADR 0071; не входит в пресеты авто). */
    var navChannel: NavChannel
        get() = NavChannel.parse(sp.getString("navChannel", NavChannel.DEFAULT.name))
        set(v) = sp.edit().putString("navChannel", v.name).apply()

    /** Яндекс Про (ru.yandex.taximeter) на рабочем столе в канал подсказок, как навигаторы. Читается при старте захвата. */
    var proToNav: Boolean
        get() = sp.getBoolean("proToNav", true)
        set(v) = sp.edit().putBoolean("proToNav", v).apply()

    /** Усиление звука Яндекс Про в канале подсказок, %: 100, 150, 200, 300. 100 = одним миксом с навигаторами. */
    var proGain: Int
        get() = sp.getInt("proGain", 200)
        set(v) = sp.edit().putInt("proGain", v).apply()

    /** Прореживание MOVE тача (имя TouchDecimation, по умолчанию Выкл; эксперимент, не входит в пресеты авто). Мост читает на каждое событие. */
    var touchDecimation: TouchDecimation
        get() = TouchDecimation.parse(sp.getString("touchDecimation", TouchDecimation.DEFAULT.name))
        set(v) = sp.edit().putString("touchDecimation", v.name).apply()

    /** Фильтр повторного DOWN без UP (имя DupDownFilter, по умолчанию Авто = только Honda). Сессия читает на каждое касание. */
    var dupDownFilter: DupDownFilter
        get() = DupDownFilter.parse(sp.getString("dupDownFilter", DupDownFilter.DEFAULT.name))
        set(v) = sp.edit().putString("dupDownFilter", v.name).apply()

    /** Heartbeat на паузе видео (имя PauseHeartbeat, по умолчанию Авто = по списку ГУ). Сессия читает на каждом тике паузы. */
    var pauseHeartbeat: PauseHeartbeat
        get() = PauseHeartbeat.parse(sp.getString("pauseHeartbeat", PauseHeartbeat.DEFAULT.name))
        set(v) = sp.edit().putString("pauseHeartbeat", v.name).apply()

    /** Лимит веса ключевого кадра ([IdrCap], по умолчанию выключен). Мост читает на каждом IDR. */
    var idrCap: IdrCap
        get() = IdrCap.parse(sp.getString("idrCap", IdrCap.DEFAULT.name))
        set(v) = sp.edit().putString("idrCap", v.name).apply()

    /**
     * Режим моста (ключ BridgeMode, по умолчанию Android Auto): сырое сохранённое значение, на Android ниже 13 оно
     * может быть DESKTOP - применяемый режим даёт [BridgeMode.effective]. Читается один раз на подключение.
     */
    var bridgeMode: BridgeMode
        get() = BridgeMode.parse(sp.getString("bridgeMode", BridgeMode.DEFAULT.key))
        set(v) = sp.edit().putString("bridgeMode", v.key).apply()

    /**
     * Свой IDR раз в 2 с в прямом проброске (IdrSplice, ADR 0005), раздел для разработчиков. По умолчанию включён;
     * выключают на ГУ, которые сами возвращают картинку после камеры (VW). Ключ новый: старый idrSplice был выключен по умолчанию.
     */
    var ownIdr: Boolean
        get() = sp.getBoolean("ownIdr", true)
        set(v) = sp.edit().putBoolean("ownIdr", v).apply()

    /** Лимит кадра 15 КБ (раздел для разработчиков): путь LGE Pivi 21110001 для любого ГУ - перекодирование, кадр > 15000 Б выбрасывается. */
    var frameLimit15k: Boolean
        get() = sp.getBoolean("frameLimit15k", false)
        set(v) = sp.edit().putBoolean("frameLimit15k", v).apply()

    /**
     * Выбрасывать музыку, простоявшую в очереди дольше 300 мс (PR #343, ADR 0088); раздел для разработчиков, по умолчанию выключено:
     * на медленном USB (h1737 Hyundai CN7, h1751 Tucson HSAE) дроп режет музыку за каждым большим кадром.
     */
    var dropStaleMedia: Boolean
        get() = sp.getBoolean("dropStaleMedia", false)
        set(v) = sp.edit().putBoolean("dropStaleMedia", v).apply()

    /** Видео моста: passthrough H.264 AA как есть (по умолчанию с 3.0) или перекодирование. */
    var transcode: Boolean
        get() = sp.getBoolean("transcode", false)
        set(v) = sp.edit().putBoolean("transcode", v).apply()

    /**
     * Одноразовая миграция на 3.0: прямой проброс и частота «Авто» для всех, кто обновился.
     * Зовётся из MainActivity и BridgeService (приложение могло запуститься от USB), идемпотентна.
     * Пресет «Мой автомобиль» не трогаем: он остаётся подписью, настройки пользователь меняет сам.
     */
    fun migrateTo30() {
        if (sp.getBoolean("video30Migrated", false)) return
        sp.edit()
            .putBoolean("transcode", false)
            .putString("fpsSetting", FpsSetting.AUTO.name)
            .putBoolean("video30Migrated", true)
            .apply()
        AppLog.i("миграция 3.0: прямой проброс, частота кадров Авто")
    }

    /** Разрешение видео (имя VideoMode, по умолчанию 1280×720). Читается один раз на подключение. */
    var videoMode: VideoMode
        get() = VideoMode.parse(sp.getString("videoMode", VideoMode.DEFAULT.name))
        set(v) = sp.edit().putString("videoMode", v.name).apply()

    /** Своё разрешение (раздел для разработчиков): вместо [videoMode], только с перекодированием. Читается один раз на подключение. */
    var customRes: Boolean
        get() = sp.getBoolean("customRes", false)
        set(v) = sp.edit().putBoolean("customRes", v).apply()

    var customW: Int
        get() = sp.getInt("customW", DEFAULT_CUSTOM_W)
        set(v) = sp.edit().putInt("customW", v).apply()

    var customH: Int
        get() = sp.getInt("customH", DEFAULT_CUSTOM_H)
        set(v) = sp.edit().putInt("customH", v).apply()

    /** Размер, который ГУ просила в VIDEO_ENCODER_INIT в последней сессии; 0 = ещё не было. */
    var lastHuW: Int
        get() = sp.getInt("lastHuW", 0)
        set(v) = sp.edit().putInt("lastHuW", v).apply()

    var lastHuH: Int
        get() = sp.getInt("lastHuH", 0)
        set(v) = sp.edit().putInt("lastHuH", v).apply()

    /** Последний размер от ГУ в виде outLabel («1280×720»); null - ГУ ещё не подключалась. */
    val lastHuLabel: String?
        get() = lastHuW.let { w -> lastHuH.let { h -> if (w > 0 && h > 0) "${w}×$h" else null } }

    /** Сохранить размер, запрошенный ГУ (нули и мусор не пишем). */
    fun saveHuSize(w: Int, h: Int) {
        if (w > 0 && h > 0) sp.edit().putInt("lastHuW", w).putInt("lastHuH", h).apply()
    }

    /** Последняя подключённая ГУ (имя из HU_INFO, channel из STATISTIC_INFO) и когда; для «Известное для вашей ГУ». */
    var lastHuName: String?
        get() = sp.getString("lastHuName", null)
        set(v) = sp.edit().apply { if (v == null) remove("lastHuName") else putString("lastHuName", v) }.apply()

    var lastHuChannel: String?
        get() = sp.getString("lastHuChannel", null)
        set(v) = sp.edit().apply { if (v == null) remove("lastHuChannel") else putString("lastHuChannel", v) }.apply()

    var lastHuAt: Long
        get() = sp.getLong("lastHuAt", 0L)
        set(v) = sp.edit().putLong("lastHuAt", v).apply()

    /** Запомнить ГУ: пишем только то, что пришло (имя и channel приходят разными сообщениями). */
    fun saveHuId(name: String?, channel: String?) = saveHuId(name, channel, System.currentTimeMillis())

    /** ГУ уже искали в старых логах (DiagRunner.backfillHu): второй раз не ищем. */
    var huLogsScanned: Boolean
        get() = sp.getBoolean("huLogsScanned", false)
        set(v) = sp.edit().putBoolean("huLogsScanned", v).apply()

    fun saveHuId(name: String?, channel: String?, at: Long) {
        if (name == null && channel == null) return
        sp.edit().apply {
            name?.let { putString("lastHuName", it) }
            channel?.let { putString("lastHuChannel", it) }
            putLong("lastHuAt", at)
        }.apply()
    }

    /** Итоговая геометрия видео: своё разрешение (если включено и валидно) или [videoMode]. Перекодирование учитывается через effective(). */
    val videoGeometry: VideoGeometry
        get() = CustomVideoMode.resolve(customRes, customW, customH, videoMode)

    /** Ручной DPI интерфейса AA (AaDensity), 0 = авто (density режима). Читается один раз на подключение. */
    var aaDensity: Int
        get() = AaDensity.parse(sp.getInt("aaDensity", AaDensity.AUTO))
        set(v) = sp.edit().putInt("aaDensity", AaDensity.parse(v)).apply()

    /** Частота кадров (имя FpsSetting, по умолчанию Авто). Читается один раз на подключение. */
    var fpsSetting: FpsSetting
        get() = FpsSetting.parse(sp.getString("fpsSetting", FpsSetting.DEFAULT.name))
        set(v) = sp.edit().putString("fpsSetting", v.name).apply()

    /** Марка автомобиля для SDR вместо «Google» (CAR_MAKES); null = по умолчанию. Читается на подключение. */
    var carMake: String?
        get() = sp.getString("carMake", null)?.takeIf { it in CAR_MAKES }
        set(v) = sp.edit().apply { if (v == null) remove("carMake") else putString("carMake", v) }.apply()

    /** Машина из раздела «Мой автомобиль» (имя CarPreset); null = не выбрана. Сам выбор только подпись, настройки пишет [applyCar]. */
    var carPreset: CarPreset?
        get() = CarPreset.parse(sp.getString("carPreset", null))
        set(v) = sp.edit().apply { if (v == null) remove("carPreset") else putString("carPreset", v.name) }.apply()

    /** Текущие значения настроек, которые выставляет выбор машины. */
    val carSettings: CarSettings
        get() = CarSettings(transcode, videoMode, aaDensity, fpsSetting, musicRate)

    /** Выбрать машину и записать её рекомендованные настройки. */
    fun applyCar(p: CarPreset) {
        val s = p.settings
        sp.edit()
            .putString("carPreset", p.name)
            .putBoolean("transcode", s.transcode)
            .putString("videoMode", s.videoMode.name)
            .putInt("aaDensity", s.aaDensity)
            .putString("fpsSetting", s.fps.name)
            .putString("musicRate", s.musicRate.name)
            .apply()
    }

    /** Источник звука для микрофона AA: машина / телефон / авто (ГУ, при молчании 2 с - телефон). */
    var micMode: MicMode
        get() = MicMode.parse(sp.getString("micMode", MicMode.AUTO.key))
        set(v) = sp.edit().putString("micMode", v.key).apply()

    /** Вместе с запросом записи у ГУ слать MODULE_STATUS VR=1/0 (как Baidu). */
    var micVrStatus: Boolean
        get() = sp.getBoolean("micVrStatus", true)
        set(v) = sp.edit().putBoolean("micVrStatus", v).apply()

    /** Рабочий стол: громкость двумя пальцами у правого края. На Honda Vezel 20832125 включена всегда. */
    var volumeSwipe: Boolean
        get() = sp.getBoolean("volumeSwipe", false)
        set(v) = sp.edit().putBoolean("volumeSwipe", v).apply()

    /** Сообщать ГУ о звонках (TelephonyManager -> MODULE_STATUS PHONE + TELE_STATE); по умолчанию выкл. Читается на подключение. */
    var callsToHu: Boolean
        get() = sp.getBoolean("callsToHu", false)
        set(v) = sp.edit().putBoolean("callsToHu", v).apply()

    /** Трек, обложка и прогресс из AA -> MEDIA_INFO / MEDIA_PROGRESS_BAR. Читается на подключение. */
    var metaMusic: Boolean
        get() = sp.getBoolean("metaMusic", true)
        set(v) = sp.edit().putBoolean("metaMusic", v).apply()

    /** Обложка трека в MEDIA_INFO не больше 16 КБ вместо 30 КБ (приборка Honda CR-V 2026, SEMIDRIVE X9, h219/h606). По умолчанию выкл. Читается на подключение. */
    var metaArt16k: Boolean
        get() = sp.getBoolean("metaArt16k", false)
        set(v) = sp.edit().putBoolean("metaArt16k", v).apply()

    /** Расширенное логирование (hexdump, логи не чистятся); по умолчанию выкл, см. [com.yegorkapomidorka.headswap.AppLog]. */
    var verboseLog: Boolean
        get() = sp.getBoolean("verboseLog", false)
        set(v) = sp.edit().putBoolean("verboseLog", v).apply()

    /** Подсказки поворотов из AA -> NAVI_NEXT_TURN_INFO (если ГУ подписалась). Читается на подключение. */
    var metaNavi: Boolean
        get() = sp.getBoolean("metaNavi", true)
        set(v) = sp.edit().putBoolean("metaNavi", v).apply()

    /** Поле 6 NAVI_NEXT_TURN_INFO: bytes-иконка (как 8.6.7). */
    var naviIcon: Boolean
        get() = sp.getBoolean("naviIcon", true)
        set(v) = sp.edit().putBoolean("naviIcon", v).apply()

    /** Поле 6 NAVI_NEXT_TURN_INFO: int32 time (как apollo-DuerOS). */
    var naviTime: Boolean
        get() = sp.getBoolean("naviTime", true)
        set(v) = sp.edit().putBoolean("naviTime", v).apply()

    val naviField6: NaviField6 get() = NaviField6.of(naviIcon, naviTime)

    /** Лимит веса иконки поворота ([NaviIconCap], по умолчанию Авто = только Toyota Desay). Читается на подключение. */
    var naviIconCap: NaviIconCap
        get() = NaviIconCap.parse(sp.getString("naviIconCap", NaviIconCap.DEFAULT.name))
        set(v) = sp.edit().putString("naviIconCap", v.name).apply()

    /** MEDIA_PROGRESS_BAR в секундах вместо мс (если ГУ покажет прогресс в 1000 раз больше). */
    var progressSeconds: Boolean
        get() = sp.getBoolean("progressSeconds", false)
        set(v) = sp.edit().putBoolean("progressSeconds", v).apply()

    /** Время видеопакета CarLife в мс вместо секунд (раздел для разработчиков, по умолчанию выкл). Читается на подключение. */
    var videoTimeMs: Boolean
        get() = sp.getBoolean("videoTimeMs", false)
        set(v) = sp.edit().putBoolean("videoTimeMs", v).apply()

    /** Хоть раз установилась настоящая AA-сессия: сервер ГУ у пользователя работал (для «Сервер ГУ не отвечает», а не «Запустите сервер ГУ»). */
    var serverWorked: Boolean
        get() = sp.getBoolean("serverWorked", false)
        set(v) = sp.edit().putBoolean("serverWorked", v).apply()

    /** Предупреждение про видео в движении на экране «Режим» уже показано (один раз). */
    var appsWarningShown: Boolean
        get() = sp.getBoolean("appsWarningShown", false)
        set(v) = sp.edit().putBoolean("appsWarningShown", v).apply()

    /** Пресет эквалайзера (EqPreset.key); полосы и preamp хранятся отдельно, пресет — только подпись. */
    var eqPreset: EqPreset
        get() = EqPreset.parse(sp.getString("eqPreset", EqPreset.FLAT.key))
        set(v) = sp.edit().putString("eqPreset", v.key).apply()

    /** Полосы (CSV, дБ) и preamp; запись сразу применяется к мосту через EqLive. */
    var eq: EqSettings
        get() = EqSettings(EqSettings.parseBands(sp.getString("eqBands", null)), sp.getInt("eqPreamp", 0)).normalized()
        set(v) {
            val n = v.normalized()
            sp.edit().putString("eqBands", n.bandsCsv()).putInt("eqPreamp", n.preamp).apply()
            EqLive.settings = n
        }

    /** Последние значения «Своего»: возврат к нему после пробы пресетов. */
    var eqCustom: EqSettings
        get() = EqSettings(EqSettings.parseBands(sp.getString("eqCustomBands", null)), sp.getInt("eqCustomPreamp", 0)).normalized()
        set(v) {
            val n = v.normalized()
            sp.edit().putString("eqCustomBands", n.bandsCsv()).putInt("eqCustomPreamp", n.preamp).apply()
        }

    companion object {
        const val DEFAULT_VIDEO_DELAY_MS = 500
        const val DEFAULT_CUSTOM_W = 1920
        const val DEFAULT_CUSTOM_H = 720
    }
}

/** Марки для настройки «Марка автомобиля» (канонические английские написания). */
val CAR_MAKES = listOf(
    "Honda", "Mazda", "Toyota", "Nissan", "Hyundai", "Kia", "Volkswagen", "Skoda", "Ford",
    "Chevrolet", "Mitsubishi", "Subaru", "Lexus", "Changan", "Haval", "Chery", "Geely",
)

/** Состояние AA-режима для экрана; пишет сервис, читает activity (один процесс). */
object AaState {
    @Volatile var status: String = "не запущено"
    @Volatile var running: Boolean = false
    @Volatile var cert: String = "-"
    val frames = AtomicLong(0)
    @Volatile var bytes: Long = 0
    @Volatile var codecConfigs: Long = 0
    @Volatile var selftest: String = "-"
    @Volatile var bridgeSent: Long = 0
    @Volatile var bridgeDropped: Long = 0
    @Volatile var audioBytes: Long = 0

    /** Ошибка настройки, из-за которой мост не стартует (например, нет сертификата head unit); null = всё в порядке. */
    @Volatile var setupError: String? = null

    /** Отказы сервера ГУ при настоящих подключениях моста: источник состояния «Сервер ГУ не отвечает» на главном экране. */
    val serverFailures = ServerFailures()

    fun reset() {
        frames.set(0)
        bytes = 0
        codecConfigs = 0
        bridgeSent = 0
        bridgeDropped = 0
        audioBytes = 0
    }

    fun summary(): String =
        "AA: $status\nAA cert: $cert  selftest: $selftest\nAA кадров: ${frames.get()} (config $codecConfigs, ${bytes / 1024} КиБ)\nМОСТ: в CarLife отправлено $bridgeSent, отброшено $bridgeDropped, звук ${audioBytes / 1024} КиБ"
}

/** Ни один набор сертификата head unit не найден в assets. */
class AaCertsMissingException(message: String) : Exception(message)

/** Загрузка сертификатов из assets с откатом на второй набор и крупным логом отката. */
object AaCreds {
    const val MISSING_TEXT = "Нет сертификата head unit: положите cert.pem и key.pem в app/src/main/assets/aa/jvc/ (см. README)"

    /** @throws AaCertsMissingException если файлов сертификата нет ни в одном наборе */
    fun load(ctx: Context, preferred: String): AapCerts.Loaded {
        val opener: (String) -> InputStream = { ctx.assets.open(it) }
        val loaded = try {
            AapCerts.loadWithFallback(opener, preferred)
        } catch (e: FileNotFoundException) {
            AppLog.i("AA !!!!!! $MISSING_TEXT", true)
            throw AaCertsMissingException(MISSING_TEXT)
        }
        if (loaded.error != null) {
            AppLog.i("AA !!!!!! ${loaded.error}", true)
            AppLog.i("AA !!!!!! ОТКАТ НА СЕРТИФИКАТ '${loaded.creds.certSet}' (запрошен '$preferred') !!!!!!", true)
        } else {
            AppLog.i("AA сертификат '${loaded.creds.certSet}' загружен: ${loaded.creds.chain[0].subjectX500Principal}", true)
        }
        return loaded
    }

    /** notBefore/notAfter отдельно: у JVC формат UTCTime с зоной, парсится не везде. Только для лога. */
    fun describeValidity(creds: AapCredentials): String = try {
        val c = creds.chain[0]
        "notBefore=${c.notBefore} notAfter=${c.notAfter}"
    } catch (e: Throwable) {
        "notBefore/notAfter не читаются: ${e.javaClass.simpleName}: ${e.message}"
    }

    /** Самопроверка без сети: in-memory TLS-handshake обоими наборами, результат в лог. */
    fun selfTest(ctx: Context) {
        val opener: (String) -> InputStream = { ctx.assets.open(it) }
        val parts = ArrayList<String>()
        for (set in AapCerts.SETS) {
            try {
                AppLog.i("AA selftest [$set]: ${describeValidity(AapCerts.load(opener, set))}", true)
            } catch (e: Throwable) {
                AppLog.i("AA selftest [$set]: сертификат/ключ не загрузились: ${e.javaClass.simpleName}: ${e.message}", true)
            }
            val r = AapTlsSelfTest.run(opener, set)
            AppLog.i("AA selftest [$set]: TLS in-memory ${if (r.ok) "OK" else "FAIL"} ${r.detail}", true)
            parts.add("$set=${if (r.ok) "OK" else "FAIL"}")
        }
        AaState.selftest = parts.joinToString(" ")
    }
}
