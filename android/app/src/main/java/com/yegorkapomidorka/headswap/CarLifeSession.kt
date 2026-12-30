package com.yegorkapomidorka.headswap

import android.os.Build
import android.os.SystemClock
import android.graphics.Rect
import com.yegorkapomidorka.headswap.aa.AaBridgeCore
import com.yegorkapomidorka.headswap.aa.CarlifeAudio
import com.yegorkapomidorka.headswap.aa.AaTranscoder
import com.yegorkapomidorka.headswap.aa.BitratePolicy
import com.yegorkapomidorka.headswap.aa.BitrateProfile
import com.yegorkapomidorka.headswap.aa.DesktopVideoQuality
import com.yegorkapomidorka.headswap.aa.DupDownFilter
import com.yegorkapomidorka.headswap.aa.PauseHeartbeat
import com.yegorkapomidorka.headswap.aa.IdrCap
import com.yegorkapomidorka.headswap.aa.DesktopVideoSelection
import com.yegorkapomidorka.headswap.aa.DesktopVideoGeometry
import com.yegorkapomidorka.headswap.aa.CallStateSource
import com.yegorkapomidorka.headswap.aa.CarlifeLink
import com.yegorkapomidorka.headswap.aa.FpsSetting
import com.yegorkapomidorka.headswap.aa.IdrBitrateCeiling
import com.yegorkapomidorka.headswap.aa.IdrThrottle
import com.yegorkapomidorka.headswap.aa.CarlifeMediaInfo
import com.yegorkapomidorka.headswap.aa.LinkVideoStats
import com.yegorkapomidorka.headswap.aa.AaMeta
import com.yegorkapomidorka.headswap.aa.NaviField6
import com.yegorkapomidorka.headswap.aa.NaviIconCap
import com.yegorkapomidorka.headswap.aa.NaviTurnInfo
import com.yegorkapomidorka.headswap.aa.ThermalLevel
import com.yegorkapomidorka.headswap.aa.ThermalSource
import com.yegorkapomidorka.headswap.aa.ThermalThrottle
import com.yegorkapomidorka.headswap.aa.TranscodeOutput
import com.yegorkapomidorka.headswap.aa.VideoGeometry
import com.yegorkapomidorka.headswap.aa.VideoQueueLimit
import com.yegorkapomidorka.headswap.aa.VideoTranscoder
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import com.yegorkapomidorka.headswap.dex.DesktopAudioOutputLease
import com.yegorkapomidorka.headswap.dex.DesktopVideoDelivery
import java.util.concurrent.atomic.AtomicBoolean
import com.yegorkapomidorka.headswap.link.CarTransport
import com.yegorkapomidorka.headswap.link.TransportCaps
import com.yegorkapomidorka.headswap.link.diag.WLog

/** Настройки сессии, снятые в момент старта. */
class SessionConfig(
    val screenOn: Boolean = true,
    /** Вместе с MIC_RECORD_* слать MODULE_STATUS VR 1/0, как Baidu (prepareShowVr / prepareCloseVr). */
    val micVrStatus: Boolean = true,
    /** Частота кадров: Авто (как просит ГУ) или фиксированная. В passthrough не действует. */
    val fpsSetting: FpsSetting = FpsSetting.DEFAULT,
    /** Трек, обложка и прогресс из AA (MEDIA_INFO / MEDIA_PROGRESS_BAR). */
    val metaMusic: Boolean = true,
    /** Обложка в MEDIA_INFO не больше [MetaImages.MAX_BYTES_16K] (приборки, которые не берут ~25 КБ). */
    val metaArt16k: Boolean = false,
    /** Подсказки поворотов из AA (NAVI_NEXT_TURN_INFO по подписке ГУ moduleID=0). */
    val metaNavi: Boolean = true,
    /** Поле 6 NAVI_NEXT_TURN_INFO: иконка и/или time. */
    val naviField6: NaviField6 = NaviField6.BOTH,
    /** Лимит веса иконки поворота (Авто = только Toyota Desay). */
    val naviIconCap: NaviIconCap = NaviIconCap.DEFAULT,
    val desktopVideo: DesktopVideoSelection? = null,
)

/**
 * Одна сессия с ГУ поверх транспорта (USB-поток или 6 сокетов): отвечает как MD, отдаёт мосту видео/звук/тач, пишет всё в лог.
 * Потоки: чтение и запись в транспорте (sink и onWritten сериализованы), enc-drain/render (VideoSource заглушки),
 * scheduler (статистика, watchdog тишины, отложенный MODULE_STATUS).
 * Протокол CarLife 2.0 по поведению MD Baidu CarLife 8.6.7, см. docs/carlife-v2-handshake.md.
 */
class CarLifeSession(
    private val transport: CarTransport,
    private val cfg: SessionConfig,
    private val bridge: AaBridgeCore,
    /** Нагрев телефона: по нему перекодирование снижает fps и битрейт. */
    private val thermal: ThermalSource = ThermalSource.NONE,
    /** Состояние звонка телефона: о нём сообщаем ГУ, как Baidu (h428). */
    private val calls: CallStateSource = CallStateSource.NONE,
    /** Размер кадра из VIDEO_ENCODER_INIT ГУ (для подсказки «Как просит ГУ» в разделе для разработчиков). */
    private val onHuSize: (Int, Int) -> Unit = { _, _ -> },
    /** Имя ГУ (HU_INFO) или channel (STATISTIC_INFO): запоминаем для «Известное для вашей ГУ». */
    private val onHuId: (name: String?, channel: String?) -> Unit = { _, _ -> },
    private val onClosed: (String) -> Unit,
) : VideoSource.Listener, CarlifeLink {

    /** Видео-режим хоста, снятый при подключении: одинаков для INIT_DONE, энкодера и тача в течение всей сессии. */
    @Volatile private var mode: VideoGeometry = bridge.videoMode

    /** Транспорт сессии: usb-aoa, tcp-debug или tcp6. */
    val transportKind: String get() = transport.caps.kind

    /** Воздух (6 сокетов): своя лесенка битрейта, PAUSE-keepalive чаще, WL-строки видео. USB и tcp-debug - как было. */
    private val air = transport.caps == TransportCaps.TCP6
    private val bitrateProfile = if (air) BitrateProfile.WIFI else BitrateProfile.USB
    private val legacyBitratePolicy = BitratePolicy(mode.bitrate, profile = bitrateProfile)
    private val surfaceBitratePolicy: BitratePolicy by lazy { DesktopVideoQuality.bitratePolicy(bitrateProfile, mode.bitrate, crv = bridge.crvDesktopPacing) }
    @Volatile private var encodingSurface = false
    // The source starts after this session is constructed. Select its independent policy
    // only when the direct Surface encoder is requested, never from an early source flag.
    private val bitratePolicy: BitratePolicy get() = if (encodingSurface) surfaceBitratePolicy else legacyBitratePolicy
    @Volatile private var vwIdrCutMs = NEVER_MS
    @Volatile private var hondaIdrCutMs = NEVER_MS
    @Volatile private var idrCapCutMs = NEVER_MS
    private val thermalThrottle = ThermalThrottle()
    private var thermalStatus = 0                       // только нить cl-sched
    private var thermalHeadroom = Float.NaN
    private var headroomAtMs = NEVER_MS
    private var thermalPassthroughLogged = false
    private val pauseKeepaliveMs = if (air) PAUSE_KEEPALIVE_AIR_MS else PAUSE_KEEPALIVE_MS
    private var overflows = 0
    private var maxQueueFrames = 0
    private val placeholderIdr = IdrThrottle()
    @Volatile private var lastOverflowMs = NEVER_MS
    private var passthroughBitrateLogged = false
    private var spsFixLogged = false
    private var splitLogged = false
    private val closed = AtomicBoolean(false)
    private val sched: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "cl-sched") }
    private val metaExec = Executors.newSingleThreadExecutor { r -> Thread(r, "cl-meta").also { it.isDaemon = true } }
    private var lastArtSrc: ByteArray? = null          // только нить cl-meta
    private var lastArtJpeg = ByteArray(0)
    private var mediaInfoSeq = 0                        // только нить cl-meta: номер последнего MEDIA_INFO для повтора X9
    private val turnIcons = HashMap<Int, ByteArray>()
    @Volatile private var metaMusicOffLogged = false

    private val t0 = SystemClock.elapsedRealtime()
    private val desktopAudioOutputLease = DesktopAudioOutputLease(t0)
    private val desktopVideoDelivery = DesktopVideoDelivery()

    /** No enqueue/capture counter can substitute for successful transport writes. */
    fun canCaptureDesktopAudio(): Boolean = !closed.get() &&
        desktopAudioOutputLease.canCapture(SystemClock.elapsedRealtime())
    fun hasFreshDesktopVideo(): Boolean = !closed.get() &&
        desktopVideoDelivery.isFlowing(SystemClock.elapsedRealtime())

    // протокол
    @Volatile private var matchSent = false
    private val protocolHandshake = ProtocolHandshake(cfg.screenOn, ::deviceInfo)
    private var pendingW = 0
    private var pendingH = 0
    private var pendingFps = FPS

    /** Целевой fps транскодера: из INIT (по настройке), в Авто меняется по FRAME_RATE_CHANGE; новый транскодер стартует с него. */
    @Volatile private var targetFps = FPS
    private var videoInited = false
    private var source: VideoSource? = null
    @Volatile private var csd: ByteArray? = null
    @Volatile private var stubCropped = false      // заглушка в кадре AA, её SPS режется как у AA (h529)
    @Volatile private var csdPending = true
    @Volatile private var paused = false

    // Mobis CCNC (h242)
    private var mobisApplied = false                    // нить чтения: реакции флага уже включены
    private var mobisMicScheduled = false
    @Volatile private var huFeatureItems: List<Pair<String, Int>>? = null
    private var mobisBeatLogged = false
    private var mobisAdaptLogged = false
    // потолок размера IDR (h242): у транскодера и заглушки свой, каждый ведёт битрейт своего энкодера
    private val mobisAaCeiling = IdrBitrateCeiling(AaBridgeCore.MOBIS_BITRATE)
    private val mobisStubCeiling = IdrBitrateCeiling(AaBridgeCore.MOBIS_BITRATE)

    // сторож тишины после STATISTIC_INFO (GAC A08): Handshake.stallStep
    @Volatile private var statAtMs = 0L                 // 0 - STATISTIC_INFO ещё не было
    @Volatile private var huSpokeAfterStat = false
    private var stallRetried = false                    // только нить cl-sched
    // GAC A08: CarLife в фоне после запуска ГУ - просим вывести его (Handshake.foregroundAskStep)
    @Volatile private var huVideoRequested = false      // пришёл VIDEO_ENCODER_INIT
    @Volatile private var foregroundAsks = 0            // сколько REQUEST_GO_TO_FOREGROUND ушло; пишет только cl-sched

    // находки для итогового резюме
    private var huVersion = "-"
    private var sawAuthRequest = false
    private var authRandom: String? = null
    /** brand + model + sdk из отправленного MD_INFO: ключ ветки авторизации 2.0. */
    private var mdInfoKey = ""
    private var huAuthResult: String? = null
    private var touchMode = "не было тачей"
    private var touchCount = 0
    private var maxFingers = 0
    private var lastMoveFingers = 0
    private var singleDownHeld = false
    private var singleDownX = -1
    private var singleDownY = -1
    private var singleDownMs = 0L
    private var dupDownCount = 0
    private val rxByType = java.util.TreeMap<Int, Int>()
    private var huInfo: String? = null
    private var huStatistic: String? = null
    private var huFeature: String? = null
    private var encryptionNeeded: Boolean? = null
    private var requested = "-"
    private var chosen = "-"

    // видео статистика
    @Volatile private var lastVideoTx = 0L
    private var idleBeatLogged = false
    private var vFrames = 0L
    private var vBytes = 0L
    private var vKeys = 0L
    @Volatile private var vMaxWin = 0        // макс. кадр за окно статистики, Б (h1111)
    @Volatile private var vMaxKeyWin = 0     // макс. ключевой кадр за окно статистики, Б
    @Volatile private var vSplitWin = 0      // кадров, порезанных на куски за окно статистики
    private var vBeats = 0L
    private var vDropped = 0L
    private var audioTx = 0L
    private var ttsTxSinceInit = 0       // TTS_DATA после последнего TTS_INIT: первые TTS_TX_LOGGED с временем отправки
    @Volatile private var micRxPackets = 0L
    @Volatile private var micRxBytes = 0L
    /** Когда сами слали MODULE_STATUS VR=1: ответный MODULE_CONTROL VR=1 сразу после него считаем эхом. */
    @Volatile private var lastOwnVrOnMs = 0L

    // заглушка (VideoSource с текстом) или AA-видео; переключается ядром моста
    private val videoLock = Any()
    private val srcLock = Any()
    @Volatile private var bannerText: String? = null
    @Volatile private var acceptEncoder = true
    @Volatile private var carlifeStarted = false
    private val vrReassembler = DataReassembler()  // h425: Delphi режет VR MIC_DATA на кадры по 256 Б

    fun start() {
        bridge.attach(this)
        AppLog.i("сессия: старт")
        CarLifeState.resetSession()
        CarLifeState.videoMode = mode
        CarLifeState.densityOverride = bridge.densityOverride
        AppLog.i(mode.describe(bridge.densityOverride))
        AppLog.i("сессия: транспорт=${transport.caps.kind} (${transport.label})")
        WLog.ev(WLog.LINK, "session", "transport" to transport.caps.kind)
        if (air) {
            WLog.ev(WLog.VIDEO, "policy", "profile" to bitratePolicy.profile.name, "startKbps" to bitratePolicy.startBps / 1000,
                "ceilingKbps" to bitratePolicy.ceilingBps / 1000, "mode" to mode.label, "transcode" to bridge.transcodeEnabled)
        }
        CarLifeState.status = "соединено, жду HU_PROTOCOL_VERSION"
        transport.start(::dispatch, ::logTx, ::close)
        sched.scheduleWithFixedDelay({ tick() }, 1, 1, TimeUnit.SECONDS)
        sched.scheduleWithFixedDelay({ pauseHeartbeat() }, PAUSE_HEARTBEAT_MS, PAUSE_HEARTBEAT_MS, TimeUnit.MILLISECONDS)
        sched.scheduleWithFixedDelay({ adaptBitrate() }, 1000, BITRATE_POLL_MS, TimeUnit.MILLISECONDS)
        sched.scheduleWithFixedDelay({ mobisKeepalive() }, MOBIS_KEEPALIVE_POLL_MS, MOBIS_KEEPALIVE_POLL_MS, TimeUnit.MILLISECONDS)
        val callsOn = calls.start { state ->
            try {
                sched.execute { onCallState(state) }
            } catch (_: java.util.concurrent.RejectedExecutionException) {   // сессия уже закрывается
            }
        }
        AppLog.i("звонки: ${if (callsOn) "слежу (VW CNS2 Delphi, VW CNS3 20082122: сообщаю ГУ MODULE_STATUS PHONE + TELE_STATE)" else "не слежу (флажок выкл или нет READ_PHONE_STATE)"}")
    }

    /** Нить cl-sched. Последнее состояние звонка, отправленное ГУ. */
    private var callState = CallStateSource.IDLE

    /**
     * Как Baidu PhoneManager.onCallStateChanged: RINGING - MODULE_STATUS PHONE=1 + TELE_STATE_CHANGE_INCOMING,
     * OFFHOOK - PHONE=2 + OUTGOING, IDLE - PHONE=0 + IDLE + FOREGROUND. Номер в INCOMING не кладём (нет READ_CALL_LOG).
     * Первое IDLE при подписке не шлём: PHONE=0 уже ушёл в стартовом списке модулей.
     */
    private fun onCallState(state: Int) {
        if (closed.get()) return
        // h425: мост узнаёт о звонке первым и независимо от рукопожатия и дедупа ниже: на VW CNS2 Delphi хвост музыки
        // надо гасить до того, как ГУ уйдёт в своё окно звонка; стартовое состояние новой сессии тоже должно дойти до моста
        bridge.onPhoneCallState(state)
        if (state == callState) return
        callState = state
        if (!matchSent) {
            AppLog.i("звонки: state=$state до рукопожатия, ГУ не сообщаю")
            return
        }
        if (!bridge.huReportsCalls) {       // h428-путь: VW CNS2 Delphi (h425), VW CNS3 20082122 (h1239); другим ГУ звонок не сообщаем
            AppLog.i("звонки: state=$state, ГУ не VW CNS2 Delphi/CNS3 20082122, не сообщаю")
            return
        }
        when (state) {
            CallStateSource.RINGING -> {
                AppLog.i("-> ГУ: звонок входящий: MODULE_STATUS PHONE=1 + TELE_STATE_CHANGE_INCOMING", true)
                sendCmd(Msg.MODULE_STATUS, Msgs.moduleStatusSingle(MODULE_PHONE, 1))
                sendCmd(Msg.TELE_STATE_CHANGE_INCOMING, null)
            }
            CallStateSource.OFFHOOK -> {
                AppLog.i("-> ГУ: звонок разговор/исходящий: MODULE_STATUS PHONE=2 + TELE_STATE_CHANGE_OUTGOING", true)
                sendCmd(Msg.MODULE_STATUS, Msgs.moduleStatusSingle(MODULE_PHONE, 2))
                sendCmd(Msg.TELE_STATE_CHANGE_OUTGOING, null)
            }
            else -> {
                AppLog.i("-> ГУ: звонок закончен: MODULE_STATUS PHONE=0 + TELE_STATE_CHANGE_IDLE + FOREGROUND", true)
                sendCmd(Msg.MODULE_STATUS, Msgs.moduleStatusSingle(MODULE_PHONE, 0))
                sendCmd(Msg.TELE_STATE_CHANGE_IDLE, null)
                sendCmd(Msg.FOREGROUND, null)
            }
        }
    }

    fun close(reason: String) {
        if (!closed.compareAndSet(false, true)) return
        desktopVideoDelivery.close()
        desktopAudioOutputLease.close()
        AppLog.i("сессия: закрытие, причина: $reason")
        bridge.onCarlifeClosed(this)
        if (air) {
            WLog.ev(WLog.VIDEO, "summary", "frames" to vFrames, "dropped" to vDropped, "overflows" to overflows, "maxQueue" to maxQueueFrames,
                "downs" to bitratePolicy.downs, "ups" to bitratePolicy.ups, "minKbps" to bitratePolicy.minBps / 1000,
                "lastKbps" to bitratePolicy.current / 1000)
        }
        WLog.ev(WLog.LINK, "session-end", "transport" to transport.caps.kind, "aliveS" to (SystemClock.elapsedRealtime() - t0) / 1000, "why" to reason)
        logSummary(reason)
        calls.stop()
        CarLifeState.status = "закрыто: $reason"
        try {
            sched.shutdownNow()
            metaExec.shutdownNow()
        } catch (_: Exception) {
        }
        try {
            source?.stop()
        } catch (e: Exception) {
            AppLog.e("остановка видео", e)
        }
        source = null
        transport.close()
        AppLog.i("сессия: закрыта")
        onClosed(reason)
    }

    // ---------------- чтение ----------------

    private fun dispatch(chan: Int, inner: ByteArray) {
        if (statAtMs != 0L && !huSpokeAfterStat) {
            huSpokeAfterStat = true
            if (bridge.huGacStall) AppLog.i("сторож: ГУ ответила через ${SystemClock.elapsedRealtime() - statAtMs} мс после STATISTIC_INFO")
        }
        if (Ch.isCmdStyle(chan)) {
            val m = Wire.parseCmd(inner)
            if (m == null) {
                AppLog.i("RX ${Ch.name(chan)} слишком короткое inner (${inner.size} байт): ${Hex.compact(inner, 32)}")
                AppLog.detail(Hex.dump(inner))
                return
            }
            rxByType.merge(m.type, 1, Int::plus)
            val decoded = if (m.body.isEmpty()) null else PbText.render(m.body, Schemas.byType[m.type])
            val note = (if (m.truncated) " [TRUNCATED declared=${m.declaredLen}]" else "") +
                (if (m.resv != 0) " [resv=${m.resv}]" else "") +
                (if (Schemas.byType[m.type] == null && m.body.isNotEmpty()) " [схемы нет]" else "")
            val quiet = m.type == Msg.TOUCH_ACTION_MOVE || (m.type == Msg.TOUCH_ACTION && touchCount > 20 && isMove(m.body))
            AppLog.msg("RX", chan, inner.size, m.type, m.declaredLen, decoded, inner, ui = !quiet, note = note)
            if (chan == Ch.CMD) onCmd(m) else onTouch(m)
        } else {
            val whole = if (chan == Ch.VR) vrReassembler.feed(inner) ?: return else inner
            if (chan == Ch.VR && vrReassembler.assembled == 1 && whole !== inner) {
                AppLog.i("RX VR: ГУ режет сообщение на кадры по ${vrReassembler.firstFragment} Б, собираю (${whole.size} Б)")
            }
            val m = Wire.parseData(whole)
            if (m == null) {
                AppLog.i("RX ${Ch.name(chan)} слишком короткое inner (${inner.size} байт): ${Hex.compact(inner, 32)}")
                return
            }
            rxByType.merge(m.type, 1, Int::plus)
            if (chan == Ch.VR && m.type == Msg.VR_MIC_DATA) {
                onMicData(m)
                return
            }
            val note = " time=${m.time}" + (if (m.truncated) " [TRUNCATED declared=${m.declaredLen}]" else "")
            AppLog.msg("RX", chan, inner.size, m.type, m.declaredLen, null, inner, note = note)
        }
    }

    /** Микрофон ГУ (VR 0x58001): тело = PCM16 mono 16 кГц, шифрования нет. В лог: первый пакет и каждый 200-й. */
    private fun onMicData(m: DataMsg) {
        micRxPackets++
        micRxBytes += m.data.size
        if (micRxPackets == 1L || micRxPackets % 200 == 0L) {
            AppLog.i("RX VR MIC_DATA len=${m.data.size} time=${m.time}${if (m.truncated) " [TRUNCATED declared=${m.declaredLen}]" else ""} #$micRxPackets, всего $micRxBytes Б", ui = micRxPackets == 1L)
        }
        if (m.truncated || m.data.isEmpty()) return
        bridge.onCarlifeMicData(m.data)
    }

    private fun isMove(body: ByteArray): Boolean {
        val f = PbReader.parse(body) ?: return false
        return ((PbReader.int(f, 1) ?: -1) and 0xFF) == 2
    }

    // ---------------- CMD ----------------

    private fun onCmd(m: CmdMsg) {
        when (m.type) {
            Msg.HU_PROTOCOL_VERSION -> {
                val reply = protocolHandshake.accept(m)
                if (reply == null) {
                    AppLog.i("== HU_PROTOCOL_VERSION некорректен или отличается от принятой версии $huVersion; игнор")
                    return
                }
                if (reply.repeated) {
                    if (cfg.desktopVideo == null) {
                        // Baidu: ConnectClient.geHasMatch() -> второй MATCH не шлём (CarlifeConnectHsgHandler :308-310)
                        AppLog.i("== ПОВТОРНЫЙ HU_PROTOCOL_VERSION $huVersion, второй MATCH не шлю (как Baidu)")
                        return
                    }
                    // Software reconnect can leave AOA open. Replay our greeting, preserving
                    // the active display/encoder; the following START requests a fresh IDR.
                    AppLog.i("== ПОВТОРНЫЙ HU_PROTOCOL_VERSION $huVersion: повторяю стартовую пачку без перезапуска рабочего стола")
                    for (c in reply.commands) sendCmd(c.type, c.body)
                    return
                }
                huVersion = "${reply.major}.${reply.minor}"
                CarLifeState.protocol = "ГУ шлёт версию $huVersion"
                // бокс: TCP до бокса был LINK, ГУ заговорила - сессия идёт
                if (CarLifeState.wlStage == com.yegorkapomidorka.headswap.link.car.WlStage.LINK) CarLifeState.wlStage = com.yegorkapomidorka.headswap.link.car.WlStage.UP
                AppLog.i("== ВЕРСИЯ ПРОТОКОЛА ГУ: major=${reply.major} minor=${reply.minor}")
                WLog.ev(WLog.HS, "HU_PROTOCOL_VERSION", "version" to huVersion)
                matchSent = true
                // стартовая пачка сразу, ничего не ждём от ГУ: MATCH, FOREGROUND, SCREEN_ON, MD_INFO
                mdInfoKey = reply.mdInfoKey
                for (c in reply.commands) sendCmd(c.type, c.body)
                val mod = Handshake.moduleStatus(reply.major)
                try {
                    sched.schedule({
                        sendCmd(mod.type, mod.body)
                        bridge.onModuleListSent()   // пачка всё обнулила: вернуть MUSIC/NAVI, если уже подняты (h1054)
                    }, Handshake.MODULE_STATUS_DELAY_MS, TimeUnit.MILLISECONDS)
                } catch (_: java.util.concurrent.RejectedExecutionException) {
                    // сессия уже закрывается
                }
                CarLifeState.status = "handshake: стартовая пачка отправлена"
            }
            Msg.HU_INFO -> {
                huInfo = PbText.render(m.body, Schemas.deviceInfo)
                AppLog.i("== HU_INFO: $huInfo")
                PbReader.parse(m.body)?.let {
                    WLog.ev(WLog.HS, "HU_INFO", "manufacturer" to PbReader.str(it, 13), "model" to PbReader.str(it, 14))
                    bridge.onHuInfo(PbReader.str(it, 13), PbReader.str(it, 14), PbReader.str(it, 15), PbReader.str(it, 2), PbReader.str(it, 8))
                    CarLifeState.huName = listOfNotNull(PbReader.str(it, 13), PbReader.str(it, 14))
                        .filter { s -> s.isNotBlank() }.joinToString(" ").ifEmpty { null }
                    CarLifeState.huName?.let { n -> onHuId(n, null) }
                    CarLifeState.huCarlifeVersion = PbReader.str(it, 24)?.takeIf { s -> s.isNotBlank() }
                }
                applyMobis()
                logDesay()
                // ответа нет: Baidu только сохраняет (CarlifeDeviceInfoManager.setCarDeviceInfo)
            }
            Msg.STATISTIC_INFO -> {
                huStatistic = PbText.render(m.body, Schemas.statisticsInfo)
                AppLog.i("== STATISTIC_INFO: $huStatistic")
                PbReader.parse(m.body)?.let {
                    WLog.ev(WLog.HS, "STATISTIC_INFO", "channel" to PbReader.str(it, 4))
                    bridge.onHuStatistic(PbReader.str(it, 4))
                    CarLifeState.huChannel = PbReader.str(it, 4)?.takeIf { s -> s.isNotBlank() }
                    CarLifeState.huChannel?.let { ch -> onHuId(null, ch) }
                    CarLifeState.huStatVersion = PbReader.str(it, 2)?.takeIf { s -> s.isNotBlank() }
                }
                applyMobis()
                scheduleMobisMic()
                logDesay()
                for (c in Handshake.onStatisticInfo(sendFeatureConfigRequest = true)) sendCmd(c.type, c.body)
                if (bridge.huGacStall && statAtMs == 0L) armStallWatch()
            }
            Msg.HU_AUTHEN_REQUEST -> {
                sawAuthRequest = true
                val f = PbReader.parse(m.body)
                val rnd = f?.firstOrNull { it.number == 1 && it.wire == 2 }?.data
                val rndStr = rnd?.toString(Charsets.UTF_8)
                authRandom = rnd?.let { PbText.quote(it) + " hex=" + Hex.compact(it, 64) }
                val v2 = Handshake.isAuthV2(rndStr)
                AppLog.i("== ГУ ШЛЁТ HU_AUTHEN_REQUEST randomValue=$authRandom")
                AppLog.i("== AUTHEN randomValue ${if (v2) "начинается с \"2.0;\"" else "не начинается с \"2.0;\""}")
                CarLifeState.auth = "HU_AUTHEN_REQUEST пришёл, ${if (v2) "2.0;" else "не 2.0;"}"
                // как Baidu 8.6.7 (PrivateKeyManager.encryptContentProcess): сразу по запросу подпись приватным ключом Baidu,
                // для "2.0;" md5-код от MD_INFO; MD_AUTHEN_RESULT{true} по-прежнему уходит после STATISTIC_INFO
                // Mobis CCNC (h242) шлёт "1": у Baidu versionVerify падает на substring(-1), ответа нет вовсе - делаем так же
                val baiduSilent = bridge.huMobisNx4c && rndStr != null && !HuAuth.isV2Branch(rndStr) && !rndStr.contains('_')
                val enc = if (rndStr == null || baiduSilent) null else try {
                    HuAuth.encryptValue(rndStr, mdInfoKey)
                } catch (e: Exception) {
                    AppLog.e("подпись HU_AUTHEN_REQUEST", e)
                    null
                }
                if (enc == null) {
                    AppLog.i("на HU_AUTHEN_REQUEST не отвечаю (${when {
                        rndStr == null -> "нет randomValue"
                        baiduSilent -> "Mobis CCNC: randomValue без \"2.0;\" и \"_\", Baidu тут молчит"
                        else -> "подпись не вышла"
                    }})")
                } else {
                    if (rndStr != null && HuAuth.isV2Branch(rndStr)) AppLog.i("== AUTHEN 2.0: md5 от \"CARLIFE\" + \"$mdInfoKey\" + дата")
                    AppLog.i("== отвечаю MD_AUTHEN_RESPONSE encryptValue=$enc")
                    CarLifeState.auth += ", MD_AUTHEN_RESPONSE отправлен"
                    sendCmd(Msg.MD_AUTHEN_RESPONSE, Msgs.authenResponse(enc))
                }
            }
            Msg.HU_FEATURE_CONFIG_RESPONSE -> onFeatureConfig(m)
            Msg.BT_START_IDENTIFY_REQ -> {
                // Baidu BtDeviceManager :436-457: без HFP с ГУ и BLUETOOTH_AUTO_CONNECT - status=0 с адресом ГУ.
                // Остальным ГУ не отвечаем, как раньше (живут и без ответа)
                val addr = PbReader.parse(m.body)?.let { PbReader.str(it, 1) }
                if (bridge.huMobisNx4c && !addr.isNullOrEmpty()) {
                    AppLog.i("== BT_START_IDENTIFY_REQ $addr: Mobis CCNC, отвечаю BT_IDENTIFY_RESULT_IND status=0")
                    sendCmd(Msg.BT_IDENTIFY_RESULT_IND, Msgs.btIdentifyResult(0, addr))
                }
            }
            Msg.CARLIFE_DATA_SUBSCRIBE -> {
                val done = Msgs.subscribeDone(m.body)
                if (done == null) {
                    AppLog.i("== CARLIFE_DATA_SUBSCRIBE не разобрался, не отвечаю (как Baidu)")
                } else {
                    AppLog.i("== CARLIFE_DATA_SUBSCRIBE moduleID=${Msgs.subscribeIds(m.body)}, отвечаю DONE")
                    sendCmd(Msg.CARLIFE_DATA_SUBSCRIBE_DONE, done)
                }
            }
            Msg.CARLIFE_DATA_SUBSCRIBE_START, Msg.CARLIFE_DATA_SUBSCRIBE_STOP -> {
                val on = m.type == Msg.CARLIFE_DATA_SUBSCRIBE_START
                val ids = Msgs.subscribeIds(m.body)
                // навигация выключена в настройках: подписку ГУ не передаём, NAVI_NEXT_TURN_INFO не уйдёт
                val pass = ids.filter { it != SUB_NAVI || cfg.metaNavi }
                AppLog.i("== SUBSCRIBE_${if (on) "START" else "STOP"} moduleID=$ids" +
                    (if (pass.size != ids.size) ", навигация выключена в настройках" else ""))
                bridge.onCarlifeSubscribe(pass, on)
            }
            Msg.VIDEO_ENCODER_JPEG -> {
                AppLog.i("== ГУ просит JPEG-режим видео: отвечаю ACK, но шлю только H.264")
                sendCmd(Msg.VIDEO_ENCODER_JPEG_ACK, null)
            }
            Msg.REQUEST_MD_THEME_STATE -> {
                // наша тема = последняя, что прислало ГУ (её же показывает AA), до CHANGE_MD_THEME - светлая
                val mode = bridge.huTheme
                AppLog.i("== REQUEST_MD_THEME_STATE: отвечаю themeModes=$mode (${AaBridgeCore.themeName(mode)})")
                sendCmd(Msg.RESPONSE_MD_THEME_STATE, Msgs.themeState(mode))
            }
            Msg.CHANGE_MD_THEME -> {
                AppLog.i("== CHANGE_MD_THEME ${PbText.render(m.body, Schemas.themeState)}")
                val mode = PbReader.parse(m.body)?.let { PbReader.int(it, 1) }
                if (mode != null) CarLifeState.huTheme = mode
                bridge.onCarlifeTheme(mode)
            }
            Msg.HU_AUTHEN_RESULT -> {
                val f = PbReader.parse(m.body)
                val ok = f?.let { PbReader.int(it, 1) }
                huAuthResult = "authenResult=$ok"
                AppLog.i("== HU_AUTHEN_RESULT: $ok")
                CarLifeState.auth += " -> HU_AUTHEN_RESULT=$ok"
            }
            Msg.VIDEO_ENCODER_INIT -> {
                huVideoRequested = true
                onVideoInit(m)
            }
            Msg.VIDEO_ENCODER_START -> onVideoStart()
            Msg.VIDEO_ENCODER_PAUSE -> {
                paused = true
                desktopVideoDelivery.pause()
                if (pauseHeartbeatHu) { // первый heartbeat сразу; Desay по USB - как раньше, через 2 с
                    lastVideoTx = 0L
                    pauseHeartbeat()
                }
                bridge.onCarlifePause()
                AppLog.i("видео: PAUSE, кадры не шлю")
            }
            Msg.VIDEO_ENCODER_RESET -> {
                AppLog.i("видео: RESET, прошу ключевой кадр")
                source?.requestKeyFrame()
                bridge.onCarlifeKeyFrameRequest()
            }
            Msg.VIDEO_ENCODER_FRAME_RATE_CHANGE -> {
                // Legacy AA accepts 3..30; the direct desktop also supports requests through 60 fps.
                val fps = PbReader.parse(m.body)?.let { PbReader.int(it, 1) } ?: -1
                val allowed = if (cfg.desktopVideo != null) DesktopVideoQuality.frameRateChangeAllowed(fps)
                    else Handshake.frameRateChangeAllowed(fps)
                if (allowed) {
                    onFrameRateChange(fps)
                    sendCmd(Msg.VIDEO_ENCODER_FRAME_RATE_CHANGE_DONE, Msgs.frameRate(fps))
                    // h1254: CN7 после камеры ждёт SPS/PPS; второй раз через 2 с, если первый IDR съела очередь
                    bridge.onCarlifeFrameRateChange()
                    sched.schedule({ bridge.onCarlifeFrameRateChange() }, FRC_IDR_REPEAT_MS, TimeUnit.MILLISECONDS)
                } else {
                    AppLog.i("видео: FRAME_RATE_CHANGE fps=$fps вне 3..${if (cfg.desktopVideo != null) 60 else 30}, игнор")
                }
            }
            Msg.MODULE_CONTROL -> {
                // ГУ спрашивает состояние модуля (moduleID=3 MUSIC; Desay G6S шлёт пачку status=1 после хендшейка и
                // при возврате на CarLife-музыку): отвечаем по факту, играет ли MEDIA, или по решению моста
                val f = PbReader.parse(m.body)
                val module = f?.let { PbReader.int(it, 1) }
                val status = f?.let { PbReader.int(it, 2) }
                if (module == CarlifeAudio.MODULE_MUSIC) {
                    val on = bridge.onCarlifeMusicControl(status)
                    AppLog.i("== MODULE_CONTROL MUSIC status=$status, отвечаю MODULE_STATUS MUSIC=${if (on) 1 else 0}", ui = false)
                    sendModuleStatus(CarlifeAudio.MODULE_MUSIC, if (on) 1 else 0)
                } else if (module == MODULE_VR) {
                    // Кнопка голоса на ГУ/руле: Baidu на VR=1 открывает голосовой ввод (openVrAndDialog), 0/3 - закрывает
                    val sinceOwn = SystemClock.elapsedRealtime() - lastOwnVrOnMs
                    when {
                        status != 1 -> AppLog.i("== MODULE_CONTROL VR status=$status: игнор")
                        sinceOwn < VR_ECHO_MS -> AppLog.i("== MODULE_CONTROL VR=1 через $sinceOwn мс после нашего VR=1: эхо, игнор")
                        else -> bridge.onCarlifeVoiceKey()
                    }
                }
            }
            Msg.BT_HFP_CONNECTION -> {
                // поле 1: 2 = телефон подключился к ГУ по BT, 0 = отключился; после подключения AA сам запускает автоплей
                val state = PbReader.parse(m.body)?.let { PbReader.int(it, 1) }
                bridge.onHuBtHfpConnection(state)
            }
            Msg.BT_HFP_INDICATION -> {
                // схемы нет; f1: 1 входящий, 2 исходящий, 3 разговор, 4 звонок закончен (логи h1049, Hyundai CN7)
                val state = PbReader.parse(m.body)?.let { PbReader.int(it, 1) }
                bridge.onHuBtHfpIndication(state)
            }
            Msg.LAUNCH_MODE_PHONE -> bridge.onCarlifeLaunchPhone()
            Msg.HU_GEAR_INFO -> {
                val gear = PbReader.parse(m.body)?.let { PbReader.int(it, 1) }
                if (bridge.onHuGear(gear)) {
                    for (d in AaBridgeCore.GEAR_IDR_DELAYS_MS) sched.schedule({
                        source?.requestKeyFrame()
                        bridge.onCarlifeKeyFrameRequest()
                    }, d, TimeUnit.MILLISECONDS)
                }
            }
            Msg.MD_EXIT -> close("ГУ прислало MD_EXIT")
            Msg.GO_TO_FOREGROUND -> if (foregroundAsks > 0) AppLog.i("== ГУ ответила GO_TO_FOREGROUND на наш REQUEST_GO_TO_FOREGROUND", true)
            else -> Unit // всё остальное только в логе
        }
    }

    /** Авто: целевой fps транскодера = max(fps ГУ, 10) на лету; фиксированная настройка: только ответ DONE. Passthrough не трогаем (выброс P-кадров ломает поток). */
    private fun onFrameRateChange(fps: Int) {
        if (bridge.huMobisNx4c) {
            AppLog.i("видео: FRAME_RATE_CHANGE fps=$fps, Mobis CCNC: отвечаю DONE, энкодер держит ${AaBridgeCore.MOBIS_FPS} fps, как Baidu")
            return
        }
        if (!bridge.transcodeEnabled) {
            AppLog.i("видео: FRAME_RATE_CHANGE fps=$fps, passthrough: частота не регулируется, энкодер AA не трогаю")
            return
        }
        val fixed = cfg.fpsSetting.fixed
        if (fixed != null) {
            AppLog.i("видео: FRAME_RATE_CHANGE fps=$fps, настройка фиксирована на $fixed: отвечаю DONE, частоту не меняю")
            return
        }
        val wanted = maxOf(fps, Handshake.MIN_APPLIED_FPS)
        val applied = Handshake.capFps(wanted, huMaxFps())
        val old = targetFps
        targetFps = applied
        val capped = thermalThrottle.capFps(applied)
        val live = bridge.setTargetFps(capped)
        val hu = if (applied != wanted) ", потолок ГУ $applied" else ""
        val heat = if (capped != applied) ", из-за нагрева $capped" else ""
        AppLog.i("видео: FRAME_RATE_CHANGE fps=$fps, целевой fps $old -> $applied$hu$heat${if (live) "" else " (транскодер ещё не создан, применится при старте)"}")
    }

    private fun resolveDesktopGeometry(width: Int = 0, height: Int = 0) {
        val selection = cfg.desktopVideo ?: return
        mode = selection.resolve(width, height)
        bridge.configureDesktopVideo(this, mode, selection.densityFor(mode))
        CarLifeState.videoMode = mode
        CarLifeState.densityOverride = selection.densityFor(mode)
    }

    private fun chooseVideoFps(requested: Int): Int = if (cfg.desktopVideo != null)
        DesktopVideoQuality.chooseFps(cfg.fpsSetting, requested, huMaxFps(), cap30 = bridge.crvDesktopPacing)
        else Handshake.chooseFps(cfg.fpsSetting, requested, huMaxFps())

    @Synchronized private fun onVideoInit(m: CmdMsg) {
        val f = PbReader.parse(m.body)
        val rw = f?.let { PbReader.int(it, 1) } ?: 0
        val rh = f?.let { PbReader.int(it, 2) } ?: 0
        val rf = f?.let { PbReader.int(it, 3) } ?: 0
        requested = "${rw}x$rh fps=$rf"
        if (rw > 0 && rh > 0) onHuSize(rw, rh)
        AppLog.i("== ГУ ПРОСИТ РАЗРЕШЕНИЕ: ${rw}x$rh fps=$rf")
        WLog.ev(WLog.HS, "VIDEO_ENCODER_INIT", "size" to "${rw}x$rh", "fps" to rf)
        if (videoInited && pendingW > 0) {
            // как VideoMsgHandler (:84-88): повторный INIT -> только INIT_DONE с прежним размером
            AppLog.i("== повторный INIT, отвечаю INIT_DONE ${pendingW}x$pendingH fps=$pendingFps")
            sendCmd(Msg.VIDEO_ENCODER_INIT_DONE, Msgs.videoEncoderInfo(pendingW, pendingH, pendingFps))
            return
        }
        resolveDesktopGeometry(rw, rh)
        // размер задаёт видео-режим (по умолчанию 1280x720 fps 30: ГУ Honda принимает и показывает целиком, проверено в машине)
        val (w, h, why) = Triple(mode.outW, mode.outH, "мост: режим ${mode.label}")
        // Mobis CCNC (h242): INIT_DONE с тем fps, что просила ГУ, а энкодер Baidu при этом идёт на 20 fps
        val mobis = bridge.huMobisNx4c
        val fps = if (mobis) (if (rf in 1..30) rf else Handshake.DEFAULT_FPS) else chooseVideoFps(rf)
        pendingW = w
        pendingH = h
        pendingFps = fps
        targetFps = if (mobis) AaBridgeCore.MOBIS_FPS else fps
        if (mobis) AppLog.i("видео: Mobis CCNC, INIT_DONE fps=$fps, энкодер ${AaBridgeCore.MOBIS_FPS} fps ${AaBridgeCore.MOBIS_BITRATE / 1000} кбит/с VBR")
        videoInited = true
        chosen = "${w}x$h ($why)"
        AppLog.i("== ОТВЕЧАЮ INIT_DONE ${w}x$h fps=$fps ($why; ГУ просит fps=$rf, настройка ${cfg.fpsSetting.name}${if (bridge.transcodeEnabled) "" else ", passthrough: частота не регулируется"})")
        CarLifeState.video = "ГУ просит $requested, кодирую ${w}x$h"
        sendCmd(Msg.VIDEO_ENCODER_INIT_DONE, Msgs.videoEncoderInfo(w, h, fps))
        sendCmd(Msg.FOREGROUND, null)
        // VW Tharu XR 2026 (CarLife 2.1) после INIT_DONE START не шлёт, ждёт видео и через ~5.5 с рвёт USB
        try {
            sched.schedule({
                if (!closed.get() && !carlifeStarted) {
                    AppLog.i("== START не пришёл за ${Handshake.START_FALLBACK_MS} мс после INIT_DONE: стартую видео сам")
                    onVideoStart()
                }
            }, Handshake.START_FALLBACK_MS, TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // сессия уже закрывается
        }
    }

    /**
     * GAC A08: сторож тишины после STATISTIC_INFO (решения - [Handshake.stallStep]). Проверки на cl-sched в моменты
     * [Handshake.STALL_RETRY_MS] и [Handshake.STALL_CLOSE_MS]; закрытие с [Handshake.STALL_CLOSE_REASON] -
     * BridgeService переоткроет аксессуар, если он ещё на месте.
     */
    private fun armStallWatch() {
        statAtMs = SystemClock.elapsedRealtime()
        AppLog.i("сторож: жду ответа ГУ после STATISTIC_INFO, повтор через ${Handshake.STALL_RETRY_MS} мс, переподключение через ${Handshake.STALL_CLOSE_MS} мс")
        try {
            for (at in longArrayOf(Handshake.STALL_RETRY_MS, Handshake.STALL_CLOSE_MS)) {
                sched.schedule({ stallCheck() }, at, TimeUnit.MILLISECONDS)
            }
            for (at in Handshake.FOREGROUND_ASK_AT_MS) {
                sched.schedule({ foregroundCheck() }, at, TimeUnit.MILLISECONDS)
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // сессия уже закрывается
        }
    }

    /** Нить cl-sched. CarLife на ГУ в фоне (видео не просила): просим вывести его на экран. */
    private fun foregroundCheck() {
        if (closed.get()) return
        val elapsed = SystemClock.elapsedRealtime() - statAtMs
        if (!Handshake.foregroundAskStep(elapsed, huVideoRequested, foregroundAsks)) return
        foregroundAsks++
        AppLog.i("ГУ не просит видео $elapsed мс после STATISTIC_INFO: CarLife в фоне? шлю REQUEST_GO_TO_FOREGROUND (#$foregroundAsks)", true)
        sendCmd(Msg.REQUEST_GO_TO_FOREGROUND, null)
    }

    /** Нить cl-sched. */
    private fun stallCheck() {
        if (closed.get()) return
        val elapsed = SystemClock.elapsedRealtime() - statAtMs
        when (Handshake.stallStep(elapsed, huSpokeAfterStat, stallRetried)) {
            Handshake.StallAction.NONE -> Unit
            Handshake.StallAction.RETRY -> {
                stallRetried = true
                AppLog.i("сторож: ГУ молчит $elapsed мс после STATISTIC_INFO, повторяю FOREGROUND + MD_FEATURE_CONFIG_REQUEST", true)
                sendCmd(Msg.FOREGROUND, null)
                sendCmd(Msg.MD_FEATURE_CONFIG_REQUEST, null)
            }
            Handshake.StallAction.CLOSE -> {
                AppLog.i("сторож: ГУ молчит $elapsed мс после STATISTIC_INFO и после повтора, закрываю сессию для переподключения", true)
                // не с cl-sched: close() зовёт sched.shutdownNow(), прерывание задело бы остановку видео и транспорта
                Thread({ close(Handshake.STALL_CLOSE_REASON) }, "cl-stall-close").start()
            }
        }
    }

    private var desayLogged = false

    private fun logDesay() {
        if (!bridge.huDesayG6S || desayLogged) return
        desayLogged = true
        AppLog.i("== ГУ Desay G6S: маршрутный NAVI=1 выключен")
    }

    /**
     * Mobis CCNC (h242): реакции режима Baidu, которым нужен флаг ещё до STATISTIC_INFO. Флаг приходит по HU_INFO
     * (запасной признак - канал в STATISTIC_INFO), поэтому зовётся после обоих. Один раз за сессию.
     */
    private fun applyMobis() {
        if (!bridge.huMobisNx4c || mobisApplied) return
        mobisApplied = true
        transport.setWholeWrites(true)
        AppLog.i("== Mobis CCNC: запись в AOA как у Baidu (8 байт заголовка и весь inner по одному write), пустой VIDEO_DATA после ${MOBIS_KEEPALIVE_MS} мс тишины")
    }

    /** Через [Handshake.MIC_INIT_DELAY_MS] после STATISTIC_INFO Baidu инициализирует голос (CarlifeConnectHsgHandler :490-495). */
    private fun scheduleMobisMic() {
        if (!bridge.huMobisNx4c || mobisMicScheduled) return
        mobisMicScheduled = true
        try {
            sched.schedule({ sendMobisMic() }, Handshake.MIC_INIT_DELAY_MS, TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // сессия уже закрывается
        }
    }

    private fun sendMobisMic() {
        if (closed.get()) return
        val items = huFeatureItems
        val what = Handshake.baiduMicStart(items ?: emptyList())
        val src = if (items == null) "FEATURE_CONFIG ещё не пришёл, решаю по умолчаниям Baidu" else "FEATURE_CONFIG: ${huFeature ?: "пусто"}"
        when (what) {
            Handshake.MicStart.END -> {
                AppLog.i("MIC -> ГУ: Mobis CCNC, MIC_RECORD_END как Baidu ($src)")
                sendCmd(Msg.MIC_RECORD_END, null)
            }
            Handshake.MicStart.WAKEUP_START -> {
                AppLog.i("MIC -> ГУ: Mobis CCNC, MIC_RECORD_WAKEUP_START как Baidu ($src)")
                sendCmd(Msg.MIC_RECORD_WAKEUP_START, null)
            }
            Handshake.MicStart.NONE -> AppLog.i("MIC: Mobis CCNC, Baidu тут ГУ ничего не шлёт ($src)")
        }
    }

    private fun onFeatureConfig(m: CmdMsg) {
        val fc = FeatureConfig.parse(m.body)
        if (fc == null) {
            AppLog.i("== FEATURE_CONFIG не разобрался: ${Hex.compact(m.body, 64)}")
            return
        }
        huFeature = fc.items.joinToString(" ") { "${it.first}=${it.second}" }
        huFeatureItems = fc.items
        bridge.onHuFeatureConfig(fc.value("AUDIO_TRANSMISSION_MODE"))
        // Baidu FeatureConfigManager.excute :241-243: VOICE_MIC -> MODULE_STATUS{moduleID=6, statusID=значение} сразу
        val voiceMic = fc.value("VOICE_MIC")
        if (bridge.huMobisNx4c && voiceMic != null) {
            AppLog.i("== VOICE_MIC=$voiceMic: Mobis CCNC, шлю MODULE_STATUS moduleID=$MODULE_MIC statusID=$voiceMic, как Baidu")
            sendCmd(Msg.MODULE_STATUS, Msgs.moduleStatusSingle(MODULE_MIC, voiceMic))
        }
        AppLog.i("== HU FEATURE_CONFIG (${fc.items.size} ключей), btAudio=${fc.huBtAudioSupport} btName=${fc.huBtName} btMAC=${fc.huBtMac}")
        for ((k, v) in fc.items) AppLog.i("   feature $k = $v")
        val enc = fc.value(FEATURE_CONTENT_ENCRYPTION)
        encryptionNeeded = enc?.let { it == 1 }
        AppLog.i("== CONTENT_ENCRYPTION=${enc ?: "нет в списке"}, CONNECT_TYPE=${fc.value("CONNECT_TYPE") ?: "нет"}")
        WLog.ev(WLog.HS, "FEATURE_CONFIG", "keys" to fc.items.size, "CONNECT_TYPE" to fc.value("CONNECT_TYPE"), "CONTENT_ENCRYPTION" to enc)
        if (enc == 1) {
            AppLog.i("== !!! ГУ ТРЕБУЕТ ШИФРОВАНИЕ КАНАЛА (CONTENT_ENCRYPTION=1): нужна цепочка RSA/AES (0x1006A..0x1006E), пока не реализована")
        }
    }

    /** START: гейт AA сбрасывается, заглушка (если активна) стартует с SPS+PPS+IDR. */
    @Synchronized private fun onVideoStart() {
        paused = false
        desktopVideoDelivery.start(SystemClock.elapsedRealtime())
        if (pendingW <= 0) {
            resolveDesktopGeometry()
            if (cfg.desktopVideo != null) {
                pendingFps = chooseVideoFps(0)
                targetFps = pendingFps
                videoInited = true // A late INIT must not resize a running Surface.
            }
            pendingW = mode.outW
            pendingH = mode.outH
            chosen = "${mode.outW}x${mode.outH} (START без INIT, мост, режим ${mode.label})"
        }
        carlifeStarted = true
        synchronized(videoLock) {
            csdPending = true
            lastVideoTx = SystemClock.elapsedRealtime()
        }
        CarLifeState.status = "видео: мост"
        bridge.onCarlifeStart()
        if (bannerText != null) startOrUpdatePlaceholder()
    }

    private fun startOrUpdatePlaceholder() {
        synchronized(srcLock) {
            val text = bannerText ?: return
            val cur = source
            if (cur != null) {
                cur.banner = text
                cur.requestKeyFrame()
                return
            }
            // Pioneer RM56E8B (h277), Mazda 20622111 (h359): и заглушка на USB не выше потолка ГУ (без setEncoderBitrate: тут держим srcLock)
            val stubBps = when {
                bridge.huPioneerRm56 -> minOf(mode.bitrate, AaBridgeCore.PIONEER_RM56_CEILING_BPS)
                bridge.huLgePivi21110001 -> minOf(mode.bitrate, AaBridgeCore.LGE_PIVI_21110001_CEILING_BPS)
                bridge.huMazda20622111 -> minOf(mode.bitrate, AaBridgeCore.MAZDA_20622111_CEILING_BPS)
                bridge.huBonAuto20362105 -> minOf(mode.bitrate, AaBridgeCore.BONAUTO_20362105_CEILING_BPS)
                bridge.huHonda20772122 -> minOf(mode.bitrate, AaBridgeCore.HONDA_20772122_CEILING_BPS)
                else -> mode.bitrate
            }
            // h529: в passthrough с SPS-кропом заглушка в кадре AA с теми же полями, ГУ не видит смены размера на AA.
            // На воздухе тоже: с галкой «И по Wi-Fi» там passthrough (stubInAaGeometry сам проверяет перекодирование)
            val mobis = bridge.huMobisNx4c
            stubCropped = !mobis && bridge.stubInAaGeometry
            val s = if (mobis) {
                VideoSource(pendingW, pendingH, AaBridgeCore.MOBIS_FPS, mobisStubCeiling.current, this, baidu = true)
            } else if (stubCropped) {
                val (x, y) = bridge.spsCropOrigin
                VideoSource(mode.aaW, mode.aaH, pendingFps, stubBps, this, Rect(x, y, x + mode.outW, y + mode.outH))
            } else {
                VideoSource(pendingW, pendingH, pendingFps, if (air) bitratePolicy.current else stubBps, this,
                    matchDesktopSps = cfg.desktopVideo != null)
            }
            s.banner = text
            try {
                s.start()
                source = s
                AppLog.i("BRIDGE заглушка: энкодер ${s.encoderName} ${s.width}x${s.height}" +
                    (if (stubCropped) " (кадр AA, SPS-кроп до ${mode.outW}x${mode.outH})" else "") + ", текст '$text'")
            } catch (e: Exception) {
                AppLog.e("не удалось запустить энкодер заглушки", e)
                s.stop()
            }
        }
    }

    override fun sendVideo(payload: ByteArray): Boolean {
        if (closed.get() || paused) return false
        synchronized(videoLock) {
            if (videoOverflow() || tooBigForHu(payload)) return false
            lastVideoTx = SystemClock.elapsedRealtime()
            sendVideoData(withFixedSps(payload))
            return true
        }
    }

    override val isAir: Boolean get() = air

    override fun sendVideoTakeover(payload: ByteArray): Boolean {
        if (closed.get() || paused) return false
        synchronized(videoLock) {
            if (videoOverflow() || tooBigForHu(payload)) return false
            // под тем же замком, что и onFrame заглушки: после AA-IDR ни один её кадр уже не уйдёт
            acceptEncoder = false
            lastVideoTx = SystemClock.elapsedRealtime()
            sendVideoData(withFixedSps(payload))
            return true
        }
    }

    /**
     * Mazda 20622111 (h238/h359): на VIDEO_DATA больше ~16 КиБ ГУ перестаёт читать USB целиком. Кадр режется на куски
     * по [AaBridgeCore.MAZDA_20622111_MAX_VIDEO_PACKET] байт, каждый отдельным VIDEO_DATA подряд (расчёт на то, что ГУ
     * склеивает поток перед декодером). Остальные ГУ получают кадр одним пакетом, как раньше.
     */
    /**
     * LGE Pivi 21110001 (h582/h1721): кадр больше лимита пакета ГУ не режем (куски она декодирует как отдельные кадры - кубики),
     * а отказываем, как при переполнении очереди: вызывающий выбросит кадр, запросит IDR и до него P не пошлёт.
     */
    private fun tooBigForHu(payload: ByteArray): Boolean {
        if (!bridge.huLgePivi21110001 || payload.size <= AaBridgeCore.MAZDA_20622111_MAX_VIDEO_PACKET) return false
        oversizeDropped++
        // h1721test1: на 1 Мбит/с IDR выходили 16-32 КБ подряд, ГУ ~12 с без видео рвёт USB. Режем битрейт, пока IDR не влезет.
        val old = bitratePolicy.current
        val cut = bitratePolicy.lowerCeiling(maxOf(AaBridgeCore.LGE_PIVI_21110001_MIN_BPS, (minOf(bitratePolicy.ceilingBps, old) * 0.7).toInt()))
        if (cut && bitratePolicy.current != old) bridge.setEncoderBitrate(bitratePolicy.current)
        if (cut || oversizeDropped <= 10 || oversizeDropped % 50 == 0L)
            AppLog.i("видео: LGE Pivi, кадр ${payload.size} Б больше лимита ГУ, выбрасываю и жду IDR (всего $oversizeDropped, потолок ${bitratePolicy.ceilingBps / 1000} кбит/с)")
        return true
    }
    private var oversizeDropped = 0L

    /** ГУ, которые режут/вешают USB на пакетах больше ~16 КиБ: Mazda 20622111 (h359), Bon-Auto 20362105 (h1111: IDR > ~18 КБ = каша, потом ГУ перестаёт читать). */
    private val huSmallPackets get() = bridge.huMazda20622111 || bridge.huBonAuto20362105

    private fun sendVideoData(data: ByteArray) {
        // размер кадра целиком, до нарезки: на TX видны только куски, там максимум всегда упирается в лимит (h1063)
        if (data.size > vMaxWin) vMaxWin = data.size
        if (data.size > vMaxKeyWin && AnnexB.nalTypes(data).contains(5)) vMaxKeyWin = data.size
        val max = AaBridgeCore.MAZDA_20622111_MAX_VIDEO_PACKET
        if (huSmallPackets && data.size > max) vSplitWin++
        if (!huSmallPackets || data.size <= max) {
            send(Ch.VIDEO, Wire.dataInner(Msg.VIDEO_DATA, videoTimeMs(), data))
            return
        }
        if (!splitLogged) {
            splitLogged = true
            AppLog.i("видео: ${if (bridge.huBonAuto20362105) "Bon-Auto 20362105" else "Mazda 20622111"}, кадр ${data.size} Б режу на ${(data.size + max - 1) / max} VIDEO_DATA по ≤ $max Б")
        }
        val ts = videoTimeMs()
        var off = 0
        while (off < data.size) {
            val end = minOf(off + max, data.size)
            send(Ch.VIDEO, Wire.dataInner(Msg.VIDEO_DATA, ts, data.copyOfRange(off, end)))
            off = end
        }
    }

    /** Весь H.264 в ГУ (мост, перехват, заглушка) идёт через AnnexB.fixSps: подпись SPS Exynos ГУ не принимает. */
    private fun withFixedSps(payload: ByteArray): ByteArray {
        val out = AnnexB.fixSps(payload, pendingW, pendingH)
        if (out !== payload && !spsFixLogged) {
            spsFixLogged = true
            val i = payload.indices.firstOrNull { payload[it] != out[it] } ?: return out
            val from = maxOf(0, i - 4)
            AppLog.i("видео: SPS в ГУ исправлен под ${pendingW}x$pendingH: ${Hex.compact(payload.copyOfRange(from, i + 4), 8)}" +
                " -> ${Hex.compact(out.copyOfRange(from, i + 4), 8)}")
        }
        return out
    }

    /**
     * Видео-очередь переполнена: уже стоящих кадров больше 30 или их байт больше ~500 мс слива (пока слив не измерен - 512 КБ).
     * Проверяется до добавления нового кадра: в пустую очередь IDR принимается всегда. Отказ = вызывающий выбрасывает кадр
     * и ждёт IDR (мост: outGotIdr=false; заглушка: csdPending=true), P после потерянного кадра слать нельзя.
     */
    private fun videoOverflow(): Boolean {
        val over = VideoQueueLimit.overflow(transport.queuedVideoFrames, transport.queuedVideoBytes, transport.drainBytesPerSec)
        if (over) {
            lastOverflowMs = SystemClock.elapsedRealtime()
            overflows++
        }
        return over
    }

    override fun videoStats(): LinkVideoStats {
        val bytes = transport.queuedVideoBytes
        val rate = transport.drainBytesPerSec
        return LinkVideoStats(rate, VideoQueueLimit.backlogMs(bytes, rate), transport.queuedVideoFrames, bytes)
    }

    /**
     * Адаптация битрейта энкодера (раз в 100 мс): бэклог и слив -> BitratePolicy -> MediaCodec.setParameters на лету.
     * Только перекодирование: в passthrough H.264 AA идёт как есть, битрейт не менялся бы.
     */
    private fun adaptBitrate() {
        try {
            if (closed.get() || !carlifeStarted) return
            if (bridge.huMobisNx4c) {
                if (!mobisAdaptLogged) {
                    mobisAdaptLogged = true
                    AppLog.i("видео: Mobis CCNC, адаптация по бэклогу выключена: энкодер ${AaBridgeCore.MOBIS_BITRATE / 1000} кбит/с VBR, как Baidu, вниз только по размеру IDR > ${IdrBitrateCeiling.LIMIT_BYTES / 1024} КБ")
                }
                return
            }
            if (!bridge.transcodeEnabled) {
                if (!passthroughBitrateLogged) {
                    passthroughBitrateLogged = true
                    AppLog.i("видео: passthrough, адаптация битрейта недоступна (H.264 AA идёт как есть)")
                }
                return
            }
            // на воздухе политика ведёт и заглушку (CBR на потолке, пока AA стартует); на USB заглушку не трогаем
            val placeholder = if (air && !bridge.isTranscoding) source else null
            if (!bridge.isTranscoding && placeholder == null) return
            val now = SystemClock.elapsedRealtime()
            val rate = transport.drainBytesPerSec
            val qf = transport.queuedVideoFrames
            if (qf > maxQueueFrames) maxQueueFrames = qf
            val real = VideoQueueLimit.backlogMs(transport.queuedVideoBytes, rate)
            val sinceOverflow = lastOverflowMs.let { if (it == NEVER_MS) -1L else now - it }
            applyHuCeilings()
            val old = bitratePolicy.current
            val bps = bitratePolicy.update(now, VideoQueueLimit.policyBacklogMs(real, sinceOverflow), rate) ?: return
            if (placeholder?.setBitrate(bps) ?: bridge.setEncoderBitrate(bps)) {
                val who = if (placeholder != null) "заглушки" else "энкодера"
                AppLog.i("видео: битрейт $who ${old / 1000} -> ${bps / 1000} кбит/с (${bitratePolicy.lastReason}; потолок ${bitratePolicy.ceilingBps / 1000})")
                if (air) WLog.ev(WLog.VIDEO, "bitrate", "fromKbps" to old / 1000, "toKbps" to bps / 1000,
                    "src" to if (placeholder != null) "placeholder" else "aa", "why" to bitratePolicy.lastReason)
            }
        } catch (e: Exception) {
            AppLog.e("адаптация битрейта", e)
        }
    }

    /** Потолок битрейта под флагом ГУ. Флаг мог прийти после старта энкодера, поэтому битрейт снижается и на лету. */
    private fun lowerHuCeiling(on: Boolean, bps: Int, who: String) {
        if (!on) return
        val old = bitratePolicy.current
        if (!bitratePolicy.lowerCeiling(bps)) return
        AppLog.i("$who: потолок битрейта ${bitratePolicy.ceilingBps / 1000} кбит/с")
        if (bitratePolicy.current != old) bridge.setEncoderBitrate(bitratePolicy.current)
    }

    /**
     * VW ID (h196): ГУ рвёт USB EIO на IDR > ~600 КиБ. Потолок перекодирования 2 Мбит/с. С 4 Мбит/с сессия рвалась
     * в первые 10-15 с, пока страховка опускала потолок; за поездку он сам сходился к 1,7 Мбит/с.
     */
    private fun applyVwCeiling() = lowerHuCeiling(bridge.huVw20082138, VW_20082138_CEILING_BPS, "VW ID")

    /** Лимит веса IDR ([IdrCap]): выученный за процесс потолок, чтобы после реконнекта не стартовать снова с полного битрейта. */
    private fun applyIdrCapCeiling() {
        val cap = bridge.idrCap()
        if (cap == IdrCap.OFF || idrCapLearnedFor != cap) return
        val old = bitratePolicy.current
        if (!bitratePolicy.lowerCeiling(idrCapLearnedBps)) return
        bridge.idrCapAtFloor = bitratePolicy.ceilingBps <= IdrCap.MIN_BPS
        AppLog.i("IDR cap: лимит ${cap.kb} КБ, выученный потолок битрейта ${bitratePolicy.ceilingBps / 1000} кбит/с")
        if (bitratePolicy.current != old) bridge.setEncoderBitrate(bitratePolicy.current)
    }

    /** Лимит веса IDR: IDR больше 3/4 лимита - потолок = min(потолок, текущий) ×0,75 (пол 1,5 Мбит/с), не чаще раза в секунду. */
    private fun idrCapKeyFrame(size: Int, cap: IdrCap) {
        if (size <= cap.cutBytes) return
        val now = SystemClock.elapsedRealtime()
        if (idrCapCutMs != NEVER_MS && now - idrCapCutMs < VW_20082138_CUT_INTERVAL_MS) return
        val old = bitratePolicy.current
        val target = maxOf(IdrCap.MIN_BPS, (minOf(bitratePolicy.ceilingBps, old) * 0.75).toInt())
        val lowered = bitratePolicy.lowerCeiling(target)
        val atFloor = bitratePolicy.ceilingBps <= IdrCap.MIN_BPS
        if (atFloor && !bridge.idrCapAtFloor) AppLog.i("IDR cap: потолок битрейта на полу ${IdrCap.MIN_BPS / 1000} кбит/с, IDR $size Б")
        bridge.idrCapAtFloor = atFloor
        if (!lowered) return
        idrCapCutMs = now
        idrCapLearnedFor = cap
        idrCapLearnedBps = bitratePolicy.ceilingBps
        AppLog.i("IDR cap: IDR $size Б > ${cap.cutBytes} (лимит ${cap.kb} КБ), потолок битрейта -> ${bitratePolicy.ceilingBps / 1000} кбит/с")
        if (bitratePolicy.current != old) bridge.setEncoderBitrate(bitratePolicy.current)
    }

    /**
     * Honda XR-V 2022 (channel 20772122, h1235): ГУ сбрасывает USB (EIO, VBUS пропадает) в 4 с после IDR ≥ ~605 КиБ,
     * IDR ≤ 597 КиБ живут. Навигатор на весь экран при 8 Мбит/с VBR даёт 600-700 КиБ, на 6 Мбит/с ~440. Стартуем с 6.
     */
    private fun applyHonda20772122Ceiling() = lowerHuCeiling(bridge.huHonda20772122,
        minOf(AaBridgeCore.HONDA_20772122_CEILING_BPS, AaBridgeCore.hondaLearnedCeilingBps), "Honda 20772122")

    /** Потолки по флагам ГУ; остальные ГУ не затрагиваются. */
    private fun applyHuCeilings() {
        applyVwCeiling()
        // Pioneer RM56E8B (h277): ГУ рвёт USB EIO за 25-30 с на 4-5 Мбит/с, на ~2 Мбит/с прожила 195 с, стабильно только
        // на 800 кбит/с. Тепловой потолок (BitratePolicy.thermalCapBps) живёт отдельно и берётся через min в update().
        lowerHuCeiling(bridge.huPioneerRm56, AaBridgeCore.PIONEER_RM56_CEILING_BPS, "Pioneer RM56E8B")
        // Mazda 20622111 (h238/h359): 1,5 Мбит/с, чтобы IDR реже вылезали за лимит пакета ГУ.
        if (bridge.huLgePivi21110001) bitratePolicy.lowerFloor(AaBridgeCore.LGE_PIVI_21110001_MIN_BPS)
        lowerHuCeiling(bridge.huLgePivi21110001, AaBridgeCore.LGE_PIVI_21110001_CEILING_BPS, "LGE Pivi 21110001")
        lowerHuCeiling(bridge.huMazda20622111, AaBridgeCore.MAZDA_20622111_CEILING_BPS, "Mazda 20622111")
        // Bon-Auto 20362105 (h1111): 1 Мбит/с, чтобы кадры (особенно IDR) были поменьше.
        lowerHuCeiling(bridge.huBonAuto20362105, AaBridgeCore.BONAUTO_20362105_CEILING_BPS, "Bon-Auto 20362105")
        applyHonda20772122Ceiling()
        applyIdrCapCeiling()
    }

    /** Honda 20772122: IDR > 450 КБ - потолок = min(потолок, текущий) ×0,75 (не ниже 3 Мбит/с), не чаще раза в секунду. */
    private fun honda20772122KeyFrame(size: Int) {
        if (size <= AaBridgeCore.HONDA_20772122_IDR_LIMIT) return
        val now = SystemClock.elapsedRealtime()
        if (hondaIdrCutMs != NEVER_MS && now - hondaIdrCutMs < VW_20082138_CUT_INTERVAL_MS) return
        applyHonda20772122Ceiling()
        val old = bitratePolicy.current
        val target = maxOf(AaBridgeCore.HONDA_20772122_MIN_BPS, (minOf(bitratePolicy.ceilingBps, old) * 0.75).toInt())
        if (!bitratePolicy.lowerCeiling(target)) return
        AaBridgeCore.hondaLearnedCeilingBps = bitratePolicy.ceilingBps
        hondaIdrCutMs = now
        AppLog.i("Honda 20772122: IDR $size Б > ${AaBridgeCore.HONDA_20772122_IDR_LIMIT}, потолок битрейта -> ${bitratePolicy.ceilingBps}")
        if (bitratePolicy.current != old) bridge.setEncoderBitrate(bitratePolicy.current)
    }

    /** Потолок fps под ГУ (Pioneer RM56E8B: 15), null = без ограничения. */
    private fun huMaxFps(): Int? = if (bridge.huPioneerRm56) AaBridgeCore.PIONEER_RM56_MAX_FPS else null

    /**
     * Mobis CCNC (h242): ГУ уходит в цикл START -> EIO на IDR > ~600 КБ, а IDR qti VBR на движении растёт каждую
     * секунду (200 -> 712 КБ при 3,84 Мбит/с). Каждый IDR > 300 КБ режет битрейт энкодера ×0,7 (пол 1 Мбит/с), несколько
     * маленьких подряд возвращают его ×1,15 ([IdrBitrateCeiling]). [apply] применяет новый битрейт к энкодеру-источнику.
     */
    private fun mobisKeyFrame(size: Int, ceiling: IdrBitrateCeiling, who: String, apply: (Int) -> Unit) {
        val old = ceiling.current
        val bps = ceiling.onKeyFrame(size)
        if (bps == null) {
            if (ceiling.stuckAtFloor == 1) {
                AppLog.i("Mobis: IDR ${size / 1024} КБ > ${IdrBitrateCeiling.LIMIT_BYTES / 1024}, битрейт $who ${old / 1000} кбит/с уже на полу")
            }
            return
        }
        try {
            apply(bps)
        } catch (e: Exception) {
            AppLog.e("Mobis: битрейт $who", e)
        }
        if (bps < old) {
            AppLog.i("Mobis: IDR ${size / 1024} КБ > ${IdrBitrateCeiling.LIMIT_BYTES / 1024}, битрейт $who ${old / 1000} -> ${bps / 1000} кбит/с")
        } else {
            AppLog.i("Mobis: ${IdrBitrateCeiling.CALM_COUNT} IDR подряд < ${IdrBitrateCeiling.CALM_BYTES / 1024} КБ, битрейт $who ${old / 1000} -> ${bps / 1000} кбит/с")
        }
    }

    /** Страховка VW ID: IDR > 450 КБ - потолок ×0,75 (не ниже 1,5 Мбит/с), не чаще раза в секунду; кадр уже ушёл. */
    override fun onEncodedKeyFrame(size: Int) {
        if (bridge.huMobisNx4c) {
            mobisKeyFrame(size, mobisAaCeiling, "энкодера") { bridge.setEncoderBitrate(it) }
            return
        }
        if (bridge.huHonda20772122) {
            honda20772122KeyFrame(size)
            return
        }
        val cap = bridge.idrCap()
        if (cap != IdrCap.OFF && !bridge.huVw20082138) {
            idrCapKeyFrame(size, cap)
            return
        }
        if (size <= VW_20082138_IDR_LIMIT) return
        val now = SystemClock.elapsedRealtime()
        if (vwIdrCutMs != NEVER_MS && now - vwIdrCutMs < VW_20082138_CUT_INTERVAL_MS) return
        applyVwCeiling()
        val old = bitratePolicy.current
        if (!bitratePolicy.lowerCeiling(maxOf(VW_20082138_MIN_BPS, (bitratePolicy.ceilingBps * 0.75).toInt()))) return
        vwIdrCutMs = now
        AppLog.i("VW ID: IDR $size Б > $VW_20082138_IDR_LIMIT, потолок битрейта -> ${bitratePolicy.ceilingBps}")
        if (bitratePolicy.current != old) bridge.setEncoderBitrate(bitratePolicy.current)
    }

    /** Аудио моста: канал MEDIA/TTS, заголовок 12 байт; time = millis & 0xFFFFFFFF в DATA, 0 в INIT/STOP (как Baidu). */
    private var audioQueueDrops = 0L

    override fun sendAudio(channel: Int, type: Int, payload: ByteArray): Boolean {
        if (closed.get()) return false
        // Музыку по возрасту режет сам транспорт (300 мс), счётный лимит ей мешает на мелких пакетах: остаётся только защита памяти.
        val cap = if (type == CarlifeAudio.MEDIA_DATA && transport.dropsStaleMedia) MEDIA_QUEUE_GUARD else MAX_AUDIO_QUEUE
        if (payload.isNotEmpty() && transport.queueSize(channel) > cap) {   // звук не должен душить видео в очереди
            if (++audioQueueDrops == 1L || audioQueueDrops % 100 == 0L) {
                AppLog.i("звук: очередь ${transport.queueSize(channel)} > $cap, отброшено пакетов $audioQueueDrops (${Ch.name(channel)})")
            }
            return false
        }
        val isData = type == CarlifeAudio.MEDIA_DATA || type == CarlifeAudio.TTS_DATA || type == CarlifeAudio.VR_DATA
        val time = if (isData) (System.currentTimeMillis() and 0xFFFFFFFFL).toInt() else 0
        send(channel, Wire.dataInner(type, time, payload))
        return true
    }

    /** h425: хвост MEDIA_DATA, ещё не записанный в USB, выбрасываем (ГУ ушло в звонок и не читает). Очередь общая: другие каналы не трогаем. */
    override fun dropQueuedMedia(): Int {
        if (closed.get()) return 0
        return transport.dropQueued(Ch.MEDIA) { it.size >= 12 && Wire.u32(it, 8) == CarlifeAudio.MEDIA_DATA }
    }

    /** MODULE_STATUS об одном модуле (NAVI перед TTS, MUSIC при MEDIA INIT/PAUSE), как Baidu ModuleStatusManage. */
    override fun sendModuleStatus(module: Int, status: Int): Boolean {
        if (closed.get()) return false
        sendCmd(Msg.MODULE_STATUS, Msgs.moduleStatusSingle(module, status))
        return true
    }

    /** CMD GO_TO_DESKTOP (MD -> ГУ, пустое тело): ГУ показывает свой рабочий стол. */
    override fun goToDesktop() {
        if (closed.get()) return
        AppLog.i("-> ГУ: GO_TO_DESKTOP")
        sendCmd(Msg.GO_TO_DESKTOP, null)
    }

    /**
     * Запись микрофона на ГУ как у Baidu MD: старт = MIC_RECORD_RECOG_START (VrManager.sendStartRecogMsgToVehicle)
     * и MODULE_STATUS VR=1 (prepareShowVr); стоп = MIC_RECORD_END (sendRecordEndMsgToVehicle) и VR=0 (prepareCloseVr).
     */
    override fun requestMicRecord(start: Boolean): Boolean {
        if (closed.get()) return false
        if (start) {
            micRxPackets = 0
            micRxBytes = 0
            AppLog.i("MIC -> ГУ: MIC_RECORD_RECOG_START${if (cfg.micVrStatus) " + MODULE_STATUS VR=1" else ""}")
            sendCmd(Msg.MIC_RECORD_RECOG_START, null)
            if (cfg.micVrStatus) {
                lastOwnVrOnMs = SystemClock.elapsedRealtime()
                sendCmd(Msg.MODULE_STATUS, Msgs.moduleStatusSingle(MODULE_VR, 1))
            }
        } else {
            AppLog.i("MIC -> ГУ: MIC_RECORD_END${if (cfg.micVrStatus) " + MODULE_STATUS VR=0" else ""}; с ГУ принято $micRxPackets пакетов, $micRxBytes Б")
            sendCmd(Msg.MIC_RECORD_END, null)
            if (cfg.micVrStatus) sendCmd(Msg.MODULE_STATUS, Msgs.moduleStatusSingle(MODULE_VR, 0))
        }
        return true
    }

    // ---------------- метаданные AA -> CarLife ----------------
    // Все три сообщения идут через одну нить metaExec: порядок MEDIA_INFO -> PROGRESS сохраняется, а перекодирование
    // обложки и рисование стрелки не держат монитор моста (зовут из нити AA-сессии под ним).

    private fun metaSubmit(what: String, task: () -> Unit): Boolean {
        if (closed.get()) return false
        return try {
            metaExec.execute {
                try {
                    if (!closed.get()) task()
                } catch (e: Throwable) {
                    AppLog.e("метаданные: $what", e)
                }
            }
            true
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            false
        }
    }

    override fun sendMediaInfo(info: CarlifeMediaInfo): Boolean {
        if (!cfg.metaMusic) {
            if (!metaMusicOffLogged) AppLog.i("метаданные: музыка выключена в настройках, MEDIA_INFO не шлю")
            metaMusicOffLogged = true
            return false
        }
        return metaSubmit("MEDIA_INFO") {
            val art = info.art
            val jpeg = when {
                art == null || art.isEmpty() -> ByteArray(0)
                art.contentEquals(lastArtSrc) -> lastArtJpeg
                else -> {
                    val t = SystemClock.elapsedRealtime()
                    // Mazda 20622111 (h359): пакет > ~16 КиБ вешает USB, обложка 24 КБ убила сессию через 3 с после картинки;
                    // Bon-Auto 20362105 (h1063) под тем же лимитом
                    val limit = MetaImages.artLimit(cfg.metaArt16k || bridge.huSemidriveX9, huSmallPackets)
                    val j = MetaImages.albumJpeg(art, limit) ?: ByteArray(0)
                    AppLog.i("метаданные: обложка ${PbText.blob(art)} -> ${PbText.blob(j)} за ${SystemClock.elapsedRealtime() - t} мс", ui = false)
                    lastArtSrc = art
                    lastArtJpeg = j
                    j
                }
            }
            val pb = Msgs.mediaInfo(info, jpeg)
            sendCmd(Msg.MEDIA_INFO, pb)
            val seq = ++mediaInfoSeq
            // SEMIDRIVE X9 (CR-V 6, ADR 0067): иконку на приборке обновляет только второй MEDIA_INFO; повтор через cl-meta
            // и только если новее ничего не ушло - иначе копия старого трека легла бы поверх нового
            if (bridge.huSemidriveX9) try {
                sched.schedule({
                    metaSubmit("MEDIA_INFO повтор") { if (seq == mediaInfoSeq) sendCmd(Msg.MEDIA_INFO, pb) }
                }, MEDIA_INFO_REPEAT_MS, TimeUnit.MILLISECONDS)
            } catch (_: java.util.concurrent.RejectedExecutionException) {
            }
        }
    }

    override fun sendMediaProgress(progressBar: Int): Boolean {
        if (!cfg.metaMusic) return false
        return metaSubmit("MEDIA_PROGRESS_BAR") { sendCmd(Msg.MEDIA_PROGRESS_BAR, Msgs.mediaProgress(progressBar)) }
    }

    private var hondaRoadLogged = false

    /** Honda (channel 2077xxxx/2083xxxx): roadName под ≤24 клетки / ≤31 Б, иначе приборка отбрасывает строку. Остальные ГУ - без изменений. */
    private fun fitRoad(info: NaviTurnInfo): NaviTurnInfo {
        if (!bridge.huHonda) return info
        if (!hondaRoadLogged) {
            hondaRoadLogged = true
            AppLog.i("== Honda приборка: roadName подгоняю под ≤24 клетки / ≤31 Б")
        }
        val road = HondaClusterRoad.fit(info.roadName)
        if (road == info.roadName) return info
        AppLog.i("метаданные: road→\"$road\" (${road.toByteArray(Charsets.UTF_8).size} Б)", ui = false)
        return NaviTurnInfo(info.action, info.nextTurn, road, info.totalDistance, info.remainDistance, info.timeSeconds)
    }

    override fun sendNaviTurn(info: NaviTurnInfo): Boolean {
        if (!cfg.metaNavi) return false
        val road = fitRoad(info)
        val sent = if (!bridge.huToyotaDesay) road else
            NaviTurnInfo(road.action, AaMeta.toyotaDesayTurn(road.nextTurn), road.roadName, road.totalDistance, road.remainDistance, road.timeSeconds)
        return metaSubmit("NAVI_NEXT_TURN_INFO") {
            // конец маршрута (action 3) - иконка пустая, как Baidu onNaviStateChange(false)
            val icon = if (!cfg.naviField6.icon || info.action == 3) ByteArray(0) else turnIcons.getOrPut(info.nextTurn) {
                val cap = NaviIconCap.bytes(cfg.naviIconCap, bridge.huToyotaDesay)
                MetaImages.turnIcon(info.nextTurn, cap).also {
                    AppLog.i("метаданные: стрелка nextTurn=${info.nextTurn} ${PbText.blob(it)}${if (cap > 0) ", лимит $cap Б" else ""}", ui = false)
                }
            }
            sendCmd(Msg.NAVI_NEXT_TURN_INFO, Msgs.naviNextTurn(sent, cfg.naviField6, icon))
        }
    }

    /** Транскодер моста: декодер AA (кадр режима) -> кроп -> Surface энкодера (выход режима). null, если MediaCodec не поднялся. */
    override fun createTranscoder(out: TranscodeOutput): VideoTranscoder? = createBridgeEncoder(out, false)

    override fun createSurfaceEncoder(out: TranscodeOutput): VideoTranscoder? = createBridgeEncoder(out, true)

    private fun createBridgeEncoder(out: TranscodeOutput, directSurface: Boolean): VideoTranscoder? = try {
        if (directSurface) {
            require(DesktopVideoGeometry.matchesNative(mode)) { "Desktop encoder requires native ${DesktopVideoGeometry.outLabel} geometry" }
            encodingSurface = true
        }
        applyHuCeilings()
        val mobis = bridge.huMobisNx4c   // Baidu: 20 fps, VBR до 3,84 Мбит/с, битрейт ведёт только потолок IDR (mobisKeyFrame)
        if (directSurface) {
            // A thermal transition may have happened while the lower-bitrate placeholder
            // was active. Apply that same level to the newly selected Surface policy.
            bitratePolicy.setThermalCap(if (thermalThrottle.level == ThermalLevel.NORMAL) Int.MAX_VALUE
                else thermalThrottle.capBitrate(bitratePolicy.ceilingBps))
        }
        val actualBps = if (mobis) mobisAaCeiling.current else bitratePolicy.current
        if (directSurface) {
            AppLog.i("DEX video quality native=${mode.outW}x${mode.outH} singleEncode=true " +
                "targetKbps=${actualBps / 1000} ceilingKbps=${bitratePolicy.ceilingBps / 1000} " +
                "profile=${bitratePolicy.profile.name} adaptive=true", false)
        }
        val fps = thermalThrottle.capFps(if (mobis) AaBridgeCore.MOBIS_FPS else targetFps)
        AaTranscoder(
            mode.outW, mode.outH, fps, actualBps, out, { AppLog.i(it, false) },
            srcWidth = if (directSurface) mode.outW else mode.aaW,
            srcHeight = if (directSurface) mode.outH else mode.aaH,
            crop = if (directSurface) com.yegorkapomidorka.headswap.aa.VideoCrop.NONE else mode.cropFor(bridge.marginsAtBottom),
            tuning = when {   // флаг ГУ ставится по STATISTIC_INFO до создания энкодера; qti: битрейт размер IDR не держит (h1018)
                bridge.huHonda20772122 -> "iqpmin=${AaBridgeCore.HONDA_20772122_I_QP_MIN}"
                bridge.huLgePivi21110001 -> "iqpmin=${AaBridgeCore.LGE_PIVI_21110001_I_QP_MIN}"
                bridge.idrCap() != IdrCap.OFF -> "iqpmin=${IdrCap.I_QP_MIN}"
                else -> ""
            },
            baidu = mobis, directSurface = directSurface,
            capabilityFps = if (mobis) AaBridgeCore.MOBIS_FPS else targetFps,
            limitedRange = bridge.videoLimitedRange,
            pacer30 = bridge.crvDesktopPacing,
        ).also { it.start() }
    } catch (e: Exception) {
        AppLog.e("BRIDGE транскодер не создан", e)
        null
    }

    override fun showPlaceholder(text: String) {
        bannerText = text
        synchronized(videoLock) {
            if (!acceptEncoder) csdPending = true
            acceptEncoder = true
        }
        if (carlifeStarted && !closed.get()) {
            synchronized(videoLock) { csdPending = true }
            startOrUpdatePlaceholder()
        }
    }

    override fun placeholderSnapshot(): android.graphics.Bitmap? = try {
        synchronized(srcLock) { source }?.snapshot()
    } catch (e: Exception) {
        AppLog.e("снимок заглушки для перехода", e)
        null
    }

    override fun hidePlaceholder() {
        synchronized(videoLock) { acceptEncoder = false }
        bannerText = null
        val old = synchronized(srcLock) {
            val o = source
            source = null
            o
        }
        if (old != null) Thread({ old.stop() }, "cl-placeholder-stop").start()
    }

    // ---------------- TOUCH ----------------

    private fun onTouch(m: CmdMsg) {
        if (m.type == Msg.TOUCH_CAR_HARD_KEY_CODE) {
            val code = PbReader.parse(m.body)?.let { PbReader.int(it, 1) }
            AppLog.i("== HARD KEY keycode=$code")
            if (code != null) bridge.onCarlifeHardKey(code)
            return
        }
        val t = CarlifeTouch.parse(m.type, m.body) ?: return
        setTouchMode(
            if (m.type == Msg.TOUCH_ACTION) "TOUCH_ACTION (прозрачный, TRANSPARENT_SEND_TOUCH_EVENT=true)"
            else "жестовый (отдельные коды 0x68002..0x6800D)"
        )
        touchCount++
        val n = t.fingers
        if (n > 1 && maxFingers < 2) AppLog.i("== МУЛЬТИТАЧ: ГУ шлёт второй палец (action=${t.action} тело=${m.body.size} байт)")
        maxFingers = maxOf(maxFingers, n)
        // для чек-листа щипка: сырой action, пальцы, длина тела; MOVE только при смене числа пальцев, иначе лог раздует
        if (t.masked != 2 || n != lastMoveFingers) {
            AppLog.i("TOUCH action=${t.action} пальцев=$n тело=${m.body.size} байт", false)
            lastMoveFingers = if (t.masked == 2) n else 0
        }
        // Honda (h725 Civic 20772104, h864 XR-V 20772122) шлёт каждое касание как DOWN, DOWN, UP с теми же x,y.
        // Повтор DOWN без UP лаунчер считает вторым нажатием: «Настройки» мигают, «Назад» двойное.
        // Авто = любая ГУ, но только повтор в окне DupDownFilter.AUTO_WINDOW_MS: у ГУ, теряющей UP, следующий
        // тап в ту же точку приходит позже и проходит. Переопределяется в «Для разработчиков» (DupDownFilter).
        val dupMode = bridge.dupDownFilter()
        if (dupMode == DupDownFilter.OFF) {
            singleDownHeld = false
        } else if (n == 1 && t.masked == 0) {
            val now = SystemClock.elapsedRealtime()
            val same = singleDownHeld && t.x == singleDownX && t.y == singleDownY
            if (DupDownFilter.drop(dupMode, same, now - singleDownMs)) {
                if (dupDownCount++ == 0) AppLog.i("TOUCH повторный DOWN без UP через ${now - singleDownMs} мс (x=${t.x} y=${t.y}) — отбрасываю, дальше молча")
                return
            }
            singleDownHeld = true
            singleDownX = t.x
            singleDownY = t.y
            singleDownMs = now
        } else if (n > 1 || t.masked == 1 || t.masked == 3) {
            singleDownHeld = false
        }
        // Gesture opcodes also normalize to action 3; only raw TOUCH_ACTION means CANCEL.
        val desktopCancel = bridge.desktopInputEnabled && m.type == Msg.TOUCH_ACTION && t.masked == 3
        if (t.masked in TOUCH_TO_AA || desktopCancel) bridge.onCarlifeTouch(t.action, t.x, t.y, t.px, t.py)
        CarLifeState.touch = "$touchMode; событий=$touchCount; пальцев макс=$maxFingers; последний act=${t.action} x=${t.x} y=${t.y}" +
            (if (n > 1) " px=${t.px} py=${t.py}" else "")
    }

    private fun setTouchMode(mode: String) {
        if (touchMode != mode) {
            touchMode = mode
            AppLog.i("== РЕЖИМ ТАЧА: $mode")
        }
    }

    // ---------------- запись ----------------

    private fun sendCmd(type: Int, body: ByteArray?) = send(Ch.CMD, Wire.cmdInner(type, body))

    private fun send(chan: Int, inner: ByteArray) {
        if (closed.get()) return
        if (huSmallPackets && inner.size > AaBridgeCore.MAZDA_20622111_MAX_VIDEO_PACKET + 12) {
            // страховка h359: VIDEO_DATA уже нарезан, всё прочее больше лимита ГУ не шлём - иначе ГУ перестаёт читать USB
            AppLog.i("Mazda 20622111: пакет ch$chan ${inner.size} Б больше лимита ГУ, не отправляю")
            return
        }
        transport.send(chan, inner)
    }

    /** После записи в транспорт (нить писателя). */
    private fun logTx(chan: Int, inner: ByteArray) {
        desktopAudioOutputLease.writeCompleted(SystemClock.elapsedRealtime())
        if (Ch.isCmdStyle(chan)) {
            val m = Wire.parseCmd(inner) ?: return
            val decoded = if (m.body.isEmpty()) null else PbText.render(m.body, Schemas.byType[m.type])
            // прогресс трека - раз в секунду, обновление дистанции (action 2) - тоже: в файл, не в UI
            val quiet = m.type == Msg.MEDIA_PROGRESS_BAR ||
                (m.type == Msg.NAVI_NEXT_TURN_INFO && PbReader.parse(m.body)?.let { PbReader.int(it, 1) } == 2)
            AppLog.msg("TX", chan, inner.size, m.type, m.declaredLen, decoded, inner, ui = !quiet)
        } else {
            val m = Wire.parseData(inner) ?: return
            desktopVideoDelivery.writeCompleted(chan, m.type, m.data.size, SystemClock.elapsedRealtime())
            if (chan != Ch.VIDEO) { // аудио моста: INIT/STOP всегда, DATA - первые и каждый 200-й
                audioTx++
                if (m.type == CarlifeAudio.TTS_INIT) ttsTxSinceInit = 0
                val ttsHead = m.type == CarlifeAudio.TTS_DATA && ++ttsTxSinceInit <= TTS_TX_LOGGED
                if (m.data.size <= 16 || audioTx <= 3 || audioTx % 200 == 0L || ttsHead) {
                    AppLog.i(
                        "TX ${Ch.name(chan)} ${Msg.hex(m.type)} ${Msg.name(m.type)} len=${m.data.size} time=${m.time} #$audioTx" +
                            (if (m.data.size <= 16) " ${Hex.compact(m.data, 16)}" else ""), ui = false
                    )
                }
                return
            }
            if (m.data.isEmpty()) { // keepalive на PAUSE: пустой VIDEO_DATA (Desay) или VIDEO_HEARTBEAT (VW 20082120)
                vBeats++
                if (vBeats <= 3) AppLog.msg("TX", chan, inner.size, m.type, m.declaredLen, null, inner)
                return
            }
            vFrames++
            vBytes += m.data.size
            if (vFrames == 1L) WLog.ev(WLog.HS, "first-video", "bytes" to m.data.size)
            val key = AnnexB.nalTypes(m.data).contains(5)
            if (key) vKeys++
            val nals = AnnexB.nalTypes(m.data)
            if (vFrames <= 5 || key) {
                AppLog.msg("TX", chan, inner.size, m.type, m.declaredLen, "nal=$nals", inner, ui = vFrames <= 5)
            }
        }
    }

    // ---------------- видео из энкодера ----------------

    override fun onConfig(csd: ByteArray) {
        this.csd = csd
        val types = AnnexB.nalTypes(csd)
        var prof = ""
        if (csd.size > 8 && types.firstOrNull() == 7) {
            // [00 00 00 01][SPS header][profile_idc][constraints][level_idc]
            prof = " profile_idc=${csd[5].toInt() and 0xFF} constraints=0x%02X level_idc=${csd[7].toInt() and 0xFF}".format(csd[6].toInt() and 0xFF)
        }
        AppLog.i("энкодер: codec config ${csd.size} байт nal=$types$prof")
        AppLog.detail(Hex.dump(csd, 128))
    }

    override fun onFrame(data: ByteArray, key: Boolean) {
        if (closed.get() || paused) return
        synchronized(videoLock) {
            if (!acceptEncoder) return   // заглушка скрыта (идёт AA-видео): остаток кадров кодера не нужен
            onEncoderFrame(data, key)
        }
    }

    private fun onEncoderFrame(data: ByteArray, key: Boolean) {
        if (key && bridge.huMobisNx4c) mobisKeyFrame(data.size, mobisStubCeiling, "заглушки") { source?.setBitrate(it) }
        if (!key && csdPending) {
            vDropped++
            return // до первого IDR ничего не шлём (первый пакет обязан начинаться с SPS)
        }
        if (videoOverflow() || tooBigForHu(data)) {
            // кадр потерян: P после него слать нельзя, снова ждём IDR (csdPending), запрос IDR не чаще раза в 1.5 с
            vDropped++
            csdPending = true
            if (placeholderIdr.tryRequest(SystemClock.elapsedRealtime())) source?.requestKeyFrame()
            return
        }
        var payload = data
        if (key) {
            val c = csd
            if (csdPending && c != null && !AnnexB.startsWithSps(data)) payload = AnnexB.glue(c, data)
            csdPending = false
            if (stubCropped) payload = bridge.stubSpsCrop(payload)
        }
        lastVideoTx = SystemClock.elapsedRealtime()
        sendVideoData(withFixedSps(payload))
    }

    override fun onError(msg: String, t: Throwable?) {
        AppLog.e(msg, t)
        CarLifeState.status = "ОШИБКА: $msg: ${t?.message}"
    }

    // ---------------- таймер ----------------

    private var lastStatsAt = 0L
    private var lastStatsFrames = 0L

    // Пустых keepalive при идущем видео НЕТ: кадры обеспечивает энкодер (repeat-previous-frame-after 100 мс).
    // На PAUSE (ГУ в своём меню/на своём источнике) канал иначе молчит:
    // - Desay G6S (Mazda CX-5) через ~22 с тишины рвёт USB (EIO, лог Ивана 2026-10-12): пустой VIDEO_DATA 0x20001,
    //   как Baidu sendEmptyPacketBackground, раз в 2 с по USB и раз в ~1 с на воздухе (ГУ на Wi-Fi рвут видео-сокет быстрее);
    // - VW channel 20082120 рвёт канал через 3,6-4 с после PAUSE даже при 0x20001 раз в 1-2 с (h93, логи 2026-10-15 USB
    //   и 2026-10-16 Wi-Fi), реконнект с FOREGROUND выдёргивал юзера из меню ГУ в CarLife: VIDEO_HEARTBEAT 0x20002 сразу
    //   и раз в 100 мс, как Baidu Recorder.sendEmptyPacketBackground (~50 мс). VW CNS3 channel 20082122 так же,
    //   через ~5,6 с (h222, 2026-10-17 USB).
    // - Desay G6S на воздухе (h211, задний ход): пустой VIDEO_DATA раз в 900 мс не держит, через 24-28 с ГУ снимает
    //   Wi-Fi Direct; переживали только паузы до 25 с. Baidu на паузе шлёт именно VIDEO_HEARTBEAT (Recorder:906-926),
    //   ставим его раз в 100 мс, по USB у Desay остаётся VIDEO_DATA.
    /**
     * ГУ, которым на PAUSE нужен VIDEO_HEARTBEAT раз в 100 мс: VW 20082120/20082122 (h93, h222), VW BT 1420 по воздуху
     * (Павел 2026-10-18: без keepalive на PAUSE ГУ закрыла сокет через ~1 мин, с пустым VIDEO_DATA рвала на START)
     * и Desay G6S по воздуху (h211).
     */
    private val pauseHeartbeatHu: Boolean
        get() = PauseHeartbeat.on(
            bridge.pauseHeartbeat(),
            bridge.huVw20082120 || (air && (bridge.huVwBt1420 || bridge.huDesayG6S)),
        )

    private fun pauseHeartbeat() {
        if (closed.get()) return
        if (!paused) {
            idleHeartbeat()
            return
        }
        val (type, period) =
            if (pauseHeartbeatHu) Msg.VIDEO_HEARTBEAT to PAUSE_HEARTBEAT_MS else Msg.VIDEO_DATA to pauseKeepaliveMs
        val now = SystemClock.elapsedRealtime()
        if (now - lastVideoTx < period) return
        if (vBeats == 0L) AppLog.i("видео: PAUSE, шлю пустой ${Msg.name(type)} раз в $period мс, чтобы ГУ не рвало USB")
        lastVideoTx = now
        send(Ch.VIDEO, Wire.dataInner(type, videoTimeMs(), ByteArray(0)))
    }

    /**
     * VW CNS2 Delphi 20082114 (h425, лог 2026-10-24): AA на статичном экране не шлёт кадров, через 6,4 с без видео ГУ
     * порвала USB (EIO), паузы до 5,1 с проходили. Вне PAUSE после [IDLE_HEARTBEAT_MS] без кадров шлём VIDEO_HEARTBEAT,
     * как на PAUSE, и дальше с тем же шагом, пока AA молчит. Skoda CNS3 21290002 так же (h625, 2026-10-30: EIO через
     * 5,7 с простоя AA).
     */
    private fun idleHeartbeat() {
        if (!bridge.huIdleVideoHeartbeat || !carlifeStarted || vFrames == 0L) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastVideoTx < IDLE_HEARTBEAT_MS) return
        if (!idleBeatLogged) {
            idleBeatLogged = true
            AppLog.i("видео: AA молчит ${now - lastVideoTx} мс, шлю пустой VIDEO_HEARTBEAT раз в $IDLE_HEARTBEAT_MS мс, чтобы ГУ не рвало USB")
        }
        lastVideoTx = now
        send(Ch.VIDEO, Wire.dataInner(Msg.VIDEO_HEARTBEAT, videoTimeMs(), ByteArray(0)))
    }

    /**
     * Mobis CCNC (h242): как Baidu (Recorder.sendEmptyPacketForeground, VideoOutputThread :404-410, :545-581) -
     * после START и пока нет PAUSE, если VIDEO_DATA не уходил >= 200 мс, шлём пустой VIDEO_DATA (длина 0, time = unix-секунды)
     * и повторяем каждые 200 мс тишины. Включая промежуток между START и первым IDR (lastVideoTx ставит onVideoStart).
     * Не VIDEO_HEARTBEAT 0x20002. На PAUSE работает прежний [pauseHeartbeat].
     */
    private fun mobisKeepalive() {
        if (closed.get() || !bridge.huMobisNx4c || !carlifeStarted || paused) return
        synchronized(videoLock) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastVideoTx < MOBIS_KEEPALIVE_MS) return
            if (!mobisBeatLogged) {
                mobisBeatLogged = true
                AppLog.i("видео: Mobis CCNC, ${now - lastVideoTx} мс без VIDEO_DATA, шлю пустой VIDEO_DATA 0x20001 раз в $MOBIS_KEEPALIVE_MS мс тишины, как Baidu")
            }
            lastVideoTx = now
            send(Ch.VIDEO, Wire.dataInner(Msg.VIDEO_DATA, videoTimeMs(), ByteArray(0)))
        }
    }

    private fun tick() {
        if (closed.get()) return
        val now = SystemClock.elapsedRealtime()
        checkThermal(now)
        if (transport.rxBytes == 0L && now - t0 > SILENCE_MS && (now - t0) % 10_000 < 1000) {
            AppLog.i("ГУ не прислало ни одного байта за ${(now - t0) / 1000} с (ждём HU_PROTOCOL_VERSION)")
            CarLifeState.status = "ГУ молчит, байт от него нет"
        }
        if (now - lastStatsAt >= 5000 && (vFrames > 0 || vBeats > 0)) {
            AppLog.i("видео: отправлено кадров=$vFrames (ключевых=$vKeys) байт=$vBytes heartbeat=$vBeats сброшено=$vDropped очередь=${transport.queueSize(Ch.VIDEO)} (+${vFrames - lastStatsFrames} за ${(now - lastStatsAt) / 1000}с) макс кадр=$vMaxWin Б, макс ключевой=$vMaxKeyWin Б" +
                if (huSmallPackets) ", порезано кадров=$vSplitWin" else "")
            vMaxWin = 0
            vMaxKeyWin = 0
            vSplitWin = 0
            lastStatsAt = now
            lastStatsFrames = vFrames
            CarLifeState.video = "$chosen; кадров=$vFrames hb=$vBeats"
        }
    }

    /**
     * Раз в секунду: статус нагрева (прогноз headroom - раз в 10 с, чаще PowerManager отдаёт NaN) -> ThermalThrottle.
     * Сменилась ступень - потолок fps и битрейта перекодирования на лету. В passthrough разгружать нечего, только лог.
     */
    private fun checkThermal(now: Long) {
        try {
            val status = thermal.status()
            if (headroomAtMs == NEVER_MS || now - headroomAtMs >= HEADROOM_POLL_MS) {
                headroomAtMs = now
                thermalHeadroom = thermal.headroom()
            }
            if (status != thermalStatus) {
                AppLog.i("нагрев: статус телефона ${thermalName(thermalStatus)} -> ${thermalName(status)} (headroom ${headroomText()})")
                thermalStatus = status
            }
            val level = thermalThrottle.update(now, status, thermalHeadroom) ?: return
            applyThermal(level)
        } catch (e: Exception) {
            AppLog.e("нагрев", e)
        }
    }

    private fun applyThermal(level: ThermalLevel) {
        val why = "статус ${thermalName(thermalStatus)}, headroom ${headroomText()}"
        if (!bridge.transcodeEnabled) {
            if (level != ThermalLevel.NORMAL && !thermalPassthroughLogged) {
                thermalPassthroughLogged = true
                AppLog.i("нагрев: ступень ${level.name} ($why), но видео passthrough: fps и битрейт не регулируются")
            }
            return
        }
        val fps = thermalThrottle.capFps(targetFps)
        val live = bridge.setTargetFps(fps)
        if (bridge.huMobisNx4c) {
            // Mobis CCNC: битрейт энкодера не трогаем (Baidu держит фиксированный), от нагрева только потолок fps
            AppLog.i("нагрев: ступень ${level.name} ($why): Mobis CCNC, fps $fps (цель $targetFps), битрейт не меняю")
            return
        }
        val old = bitratePolicy.current
        val cap = if (level == ThermalLevel.NORMAL) Int.MAX_VALUE else thermalThrottle.capBitrate(bitratePolicy.ceilingBps)
        if (bitratePolicy.setThermalCap(cap)) bridge.setEncoderBitrate(bitratePolicy.current)
        val capText = if (cap == Int.MAX_VALUE) "снят" else "${bitratePolicy.thermalCapBps / 1000} кбит/с"
        AppLog.i("нагрев: ступень ${level.name} ($why): fps $fps (ГУ/настройка $targetFps), потолок битрейта $capText, " +
            "битрейт ${old / 1000} -> ${bitratePolicy.current / 1000} кбит/с${if (live) "" else " (транскодера нет, применится при старте)"}")
        if (air) WLog.ev(WLog.VIDEO, "thermal", "level" to level.name, "status" to thermalStatus, "fps" to fps,
            "capKbps" to if (cap == Int.MAX_VALUE) 0 else bitratePolicy.thermalCapBps / 1000)
    }

    private fun headroomText(): String = if (thermalHeadroom.isNaN()) "н/д" else "%.2f".format(thermalHeadroom)

    private fun thermalName(status: Int): String = THERMAL_NAMES.getOrElse(status) { "$status" }

    private fun logSummary(reason: String) {
        val sb = StringBuilder("== РЕЗЮМЕ СЕССИИ (${(SystemClock.elapsedRealtime() - t0) / 1000} с, причина: $reason)\n")
        sb.append("  принято байт: ${transport.rxBytes}\n")
        sb.append("  версия протокола ГУ: $huVersion\n")
        sb.append("  HU_AUTHEN_REQUEST: ${if (sawAuthRequest) "ПРИШЁЛ randomValue=$authRandom" else "не приходил"}\n")
        sb.append("  HU_AUTHEN_RESULT: ${huAuthResult ?: "не приходил"}\n")
        sb.append("  запрошенное разрешение: $requested; ответ: $chosen\n")
        sb.append("  тач: $touchMode, событий=$touchCount\n")
        sb.append("  видео: кадров=$vFrames ключевых=$vKeys heartbeat=$vBeats сброшено=$vDropped\n")
        sb.append("  нагрев: статус ${thermalName(thermalStatus)}, макс. ступень ${thermalThrottle.maxLevel.name}, разгрузка ${thermalThrottle.throttledMs / 1000} с\n")
        sb.append("  HU_INFO: ${huInfo ?: "не приходил"}\n")
        sb.append("  принятые типы: ")
        for ((t, c) in rxByType) sb.append("${Msg.hex(t)} ${Msg.name(t)} x$c; ")
        AppLog.i(sb.toString().trimEnd(), ui = false)
        AppLog.i("резюме записано в лог (сессия ${reason})")
    }

    private fun deviceInfo(): DeviceInfo {
        // SDK_INT >= 33: как в 8.6.7 врём "29"/29
        val (sdk, sdkInt) = DeviceInfo.reportedSdk(Build.VERSION.SDK_INT)
        return DeviceInfo(
            os = "Android",
            board = Build.BOARD,
            bootloader = Build.BOOTLOADER,
            brand = Build.BRAND,
            cpuAbi = Build.SUPPORTED_ABIS.getOrElse(0) { "" },
            cpuAbi2 = Build.SUPPORTED_ABIS.getOrElse(1) { "" },
            device = Build.DEVICE,
            display = Build.DISPLAY,
            fingerprint = Build.FINGERPRINT,
            hardware = Build.HARDWARE,
            host = Build.HOST,
            cid = Build.ID,
            manufacturer = Build.MANUFACTURER,
            model = Build.MODEL,
            product = Build.PRODUCT,
            serial = "unknown",
            codename = Build.VERSION.CODENAME,
            incremental = Build.VERSION.INCREMENTAL,
            release = Build.VERSION.RELEASE,
            sdk = sdk,
            sdkInt = sdkInt,
            btaddress = "unknown", // BT-адрес нам недоступен; Baidu шлёт "unknown", если не получил
            carlifeVersion = Handshake.MD_VERSION,
            carlifeType = Handshake.MD_TYPE_CARLIFE_APP,
        )
    }

    companion object {
        const val FPS = Handshake.DEFAULT_FPS

        /** action&255 тача, которые мост переводит в AA: DOWN, UP, MOVE, POINTER_DOWN, POINTER_UP. */
        private val TOUCH_TO_AA = setOf(0, 1, 2, 5, 6)
        private const val TTS_TX_LOGGED = 8           // TTS_DATA после INIT с временем записи в транспорт (h222)
        private const val MAX_AUDIO_QUEUE = 180       // звук не принимается, если в общей очереди больше пакетов
        private const val MEDIA_QUEUE_GUARD = 4000    // музыка при транспорте с дропом по возрасту: только чтобы очередь не росла без конца, если писатель встал
        private const val BITRATE_POLL_MS = 100L
        /** Вторая копия MEDIA_INFO: ГУ обновляет иконку на приборке только при перечитывании медиасессии. */
        private const val MEDIA_INFO_REPEAT_MS = 700L
        private const val VW_20082138_CEILING_BPS = 2_000_000
        private const val VW_20082138_MIN_BPS = 1_500_000
        private const val VW_20082138_IDR_LIMIT = 450_000
        private const val VW_20082138_CUT_INTERVAL_MS = 1000L
        private const val NEVER_MS = Long.MIN_VALUE

        /** Потолок битрейта, выученный по [IdrCap], живёт до конца процесса; другое значение настройки - учимся заново. */
        @Volatile private var idrCapLearnedFor = IdrCap.OFF
        @Volatile private var idrCapLearnedBps = Int.MAX_VALUE

        /** getThermalHeadroom чаще раза в секунду отдаёт NaN, прогноз на 10 с - хватает раза в 10 с. */
        private const val HEADROOM_POLL_MS = 10_000L

        /** PowerManager.THERMAL_STATUS_* по порядку. */
        private val THERMAL_NAMES = listOf("NONE", "LIGHT", "MODERATE", "SEVERE", "CRITICAL", "EMERGENCY", "SHUTDOWN")
        private const val SILENCE_MS = 10_000L
        private const val PAUSE_KEEPALIVE_MS = 2_000L  // Desay G6S: пустой VIDEO_DATA
        private const val PAUSE_HEARTBEAT_MS = 100L    // VW 20082120: пустой VIDEO_HEARTBEAT
        private const val IDLE_HEARTBEAT_MS = 1_000L   // Delphi 20082114: AA без кадров дольше секунды

        /** На воздухе раз в ~1 с: ГУ на Wi-Fi рвут видео-сокет быстрее (план 5.2 п.4). */
        private const val PAUSE_KEEPALIVE_AIR_MS = 900L

        private const val FEATURE_CONTENT_ENCRYPTION = "CONTENT_ENCRYPTION"

        /** moduleID подписки CARLIFE_DATA_SUBSCRIBE на навигацию (CarlifeDataSubscribe: 0 навигация, 2 музыка). */
        private const val SUB_NAVI = 0

        /** moduleID голосового помощника в MODULE_STATUS (ModuleStatusManage: 4 = VR). */
        private const val MODULE_VR = 4

        /** moduleID телефона в MODULE_STATUS (ModuleStatusManage: 1 = PHONE; 0 idle, 1 входящий, 2 исходящий/разговор). */
        private const val MODULE_PHONE = 1
        private const val VR_ECHO_MS = 1500L
        /** h1254: повтор SPS-IDR после FRAME_RATE_CHANGE на CN7; не чаще IdrThrottle (1,5 с), чтобы не забить канал. */
        private const val FRC_IDR_REPEAT_MS = 2000L

        /** moduleID микрофона ГУ в MODULE_STATUS (ModuleStatusManage.setCarlifeModuleStatus(6, VOICE_MIC)). */
        private const val MODULE_MIC = 6

        /** Mobis CCNC: пустой VIDEO_DATA после >= 200 мс без видео (Baidu Recorder/VideoOutputThread), опрос чаще шага. */
        private const val MOBIS_KEEPALIVE_MS = 200L
        private const val MOBIS_KEEPALIVE_POLL_MS = 50L

        /**
         * Время видеопакета в мс (раздел для разработчиков, по умолчанию выкл). Выставляет BridgeService на подключение
         * из AaPrefs.videoTimeMs; эксперимент: проверяем, лечит ли это видео на проблемных ГУ.
         */
        @Volatile @JvmStatic var VIDEO_TIME_MS = false

        /**
         * Поле time видеопакета. По умолчанию unix-секунды, как в оригинале (Recorder.sendVideoData :930-962):
         * у всех кадров одной секунды одинаковый time. С [VIDEO_TIME_MS] - младшие 32 бита unix-миллисекунд,
         * как у MEDIA/TTS/VR_DATA (sendAudio).
         */
        internal fun videoTime(nowMs: Long, ms: Boolean): Int =
            if (ms) (nowMs and 0xFFFFFFFFL).toInt() else (nowMs / 1000).toInt()

        private fun videoTimeMs() = videoTime(System.currentTimeMillis(), VIDEO_TIME_MS)
    }
}
