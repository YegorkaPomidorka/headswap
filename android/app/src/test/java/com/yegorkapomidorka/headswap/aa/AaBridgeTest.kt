package com.yegorkapomidorka.headswap.aa

import com.yegorkapomidorka.headswap.AnnexB
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import com.yegorkapomidorka.headswap.aa.AapSessionTest.Phone as FakePhone

class FakeLink : CarlifeLink {
    val sent = CopyOnWriteArrayList<ByteArray>()
    val texts = CopyOnWriteArrayList<String>()
    @Volatile var hides = 0
    @Volatile var accept = true
    override fun sendVideo(payload: ByteArray): Boolean {
        if (!accept) return false
        sent.add(payload)
        return true
    }

    override fun showPlaceholder(text: String) {
        texts.add(text)
    }

    override fun hidePlaceholder() {
        hides++
    }

    @Volatile var takeovers = 0
    override fun sendVideoTakeover(payload: ByteArray): Boolean {
        val ok = sendVideo(payload)
        if (ok) takeovers++
        return ok
    }

    class Audio(val chan: Int, val type: Int, val payload: ByteArray)

    val audio = CopyOnWriteArrayList<Audio>()
    override fun sendAudio(channel: Int, type: Int, payload: ByteArray): Boolean {
        if (!accept) return false
        audio.add(Audio(channel, type, payload))
        events.add("A${channel}:0x%x".format(type))
        return true
    }

    val modules = CopyOnWriteArrayList<Pair<Int, Int>>()
    /** Всё аудио-управление в порядке отправки: "A<канал>:0x<тип>" и "M<модуль>=<статус>". */
    val events = CopyOnWriteArrayList<String>()
    override fun sendModuleStatus(module: Int, status: Int): Boolean {
        if (!accept) return false
        modules.add(module to status)
        events.add("M$module=$status")
        return true
    }

    @Volatile var desktops = 0
    override fun goToDesktop() {
        desktops++
    }

    @Volatile var mediaDrops = 0
    override fun dropQueuedMedia(): Int {
        mediaDrops++
        return 0
    }
}

class FakePeer : AaPeer {
    /** Проекция одного пальца (action, x, y) первого указателя - для старых проверок. */
    val touches = CopyOnWriteArrayList<Triple<Int, Int, Int>>()

    /** Полная форма: (action, action_index, пальцы). */
    val events = CopyOnWriteArrayList<Triple<Int, Int, List<TouchPoint>>>()
    @Volatile var keyframes = 0
    override fun sendTouch(action: Int, actionIndex: Int, points: List<TouchPoint>) {
        events.add(Triple(action, actionIndex, points))
        touches.add(Triple(action, points[0].x, points[0].y))
    }

    override fun requestKeyFrame() {
        keyframes++
    }

    val keys = CopyOnWriteArrayList<Int>()
    override fun sendKey(keycode: Int) {
        keys.add(keycode)
    }

    val rotary = CopyOnWriteArrayList<Int>()
    override fun sendRotary(delta: Int) {
        rotary.add(delta)
    }

    @Volatile var natives = 0
    override fun sendVideoFocusNative() {
        natives++
    }

    val nights = CopyOnWriteArrayList<Boolean>()
    override fun sendNightMode(night: Boolean) {
        nights.add(night)
    }
}

class AaBridgeCoreTest {
    private val sps = Golden.hex("00000001 67 42c01f da0140")
    private val pps = Golden.hex("00000001 68 ce3c80")
    private val cfg = sps + pps
    private val idr = Golden.hex("00000001 65") + ByteArray(100) { (it + 1).toByte() }
    private val p1 = Golden.hex("00000001 41") + ByteArray(30) { 0x22 }
    private var now = 0L
    private val link = FakeLink()
    private val logs = CopyOnWriteArrayList<String>()
    private val core = AaBridgeCore({ l, _ -> logs.add(l) }, { now }).also { it.attach(link) }

    private fun types(b: ByteArray) = AnnexB.nalTypes(b)

    @Test
    fun ownIdrIsBlockedByQueueBacklogOrFrameCount() {
        assertFalse(AaBridgeCore.ownIdrBlocked(LinkVideoStats(0.0, 200, 10, 0)))
        assertTrue(AaBridgeCore.ownIdrBlocked(LinkVideoStats(0.0, 201, 0, 0)))
        assertTrue(AaBridgeCore.ownIdrBlocked(LinkVideoStats(0.0, 0, 11, 0)))
    }

    @Test
    fun hyundaiCn7ForcesTranscode() {
        // h638: на CN7 прямой проброс моргает и гаснет
        core.transcodeEnabled = false
        core.onHuInfo("QTI", "sm6150_au for arm64", "other")
        assertFalse(core.huHyundaiCn7)
        assertFalse(core.transcodeEnabled)
        core.onHuInfo("QTI", "sm6150_au for arm64", AaBridgeCore.HYUNDAI_CN7_PRODUCT)
        assertTrue(core.huHyundaiCn7)
        assertTrue(core.transcodeEnabled)
        assertEquals(1, logs.count { it.contains("Hyundai CN7: passthrough отключаю") })
    }

    @Test
    fun lgePiviChannelForcesTranscodeAndResetsOnAttach() {
        // h582/h1721: Range Rover Evoque, VIDEO_DATA > ~16 КиБ вешает чтение USB
        core.onHuStatistic("20622111")
        assertFalse(core.huLgePivi21110001)
        core.transcodeEnabled = false
        core.onHuStatistic("21110001")
        assertTrue(core.huLgePivi21110001)
        assertTrue(core.huMazda20622111)
        assertTrue(core.transcodeEnabled)
        core.attach(link)
        assertFalse(core.huLgePivi21110001)
    }

    @Test
    fun frameLimit15kPrefActsLikeLgePiviOnAnyChannel() {
        core.transcodeEnabled = false
        core.onHuStatistic("20832125")
        assertFalse(core.huLgePivi21110001)
        core.frameLimit15kProvider = { true }
        core.onHuStatistic("20832125")
        assertTrue(core.huLgePivi21110001)
        assertTrue(core.transcodeEnabled)
        core.attach(link)
        assertFalse(core.huLgePivi21110001)
    }

    @Test
    fun mobisFlagFromHuInfoOrChannelForcesTranscode() {
        // h242: Tucson (Mobis CCNC) опознаётся по HU_INFO, запасной признак - канал 20022188
        assertFalse(core.huMobisNx4c)
        core.onHuInfo("Samsung", "SM-A", "a", "exynos")
        core.onHuStatistic("20082122")
        assertFalse(core.huMobisNx4c)
        core.onHuInfo("Mobis", "AVN5", "other", "OTHER")      // другое ГУ Mobis по производителю не включает флаг
        assertFalse(core.huMobisNx4c)
        core.transcodeEnabled = false
        core.onHuInfo("Mobis", "CCNC", "NX4C", "CCNC")
        assertTrue(core.huMobisNx4c)
        assertTrue(core.transcodeEnabled)
        assertEquals(1, logs.count { it == "MOBIS CCNC: режим Baidu включён" })
        core.onHuStatistic("20022188")                        // повторно не пишет строку
        assertEquals(1, logs.count { it == "MOBIS CCNC: режим Baidu включён" })
        core.attach(link)
        assertFalse(core.huMobisNx4c)
        core.onHuStatistic("20022188")
        assertTrue(core.huMobisNx4c)
        core.attach(link)
        core.onHuInfo(null, null, null, "CCNC")               // только board
        assertTrue(core.huMobisNx4c)
    }

    @Test
    fun gacStallFlagFromDisplayOrChannelNotHonda() {
        assertFalse(core.huGacStall)
        core.onHuInfo("Renesas", "G6SH-r8a7796", "g6sh_a08", "g6sh", "PQ2A.190405.003")
        core.onHuStatistic("20082122")
        assertFalse(core.huGacStall)
        core.onHuInfo("Renesas", "G6SH-r8a7796", "g6sh_a08", "g6sh", "GAC_A08_NAV_02_11.60_211123_R")
        assertTrue(core.huGacStall)
        core.attach(link)
        assertFalse(core.huGacStall)
        core.onHuStatistic("20492136")                        // только канал, HU_INFO без display
        assertTrue(core.huGacStall)
        core.attach(link)
        core.onHuInfo(null, null, null, null, "GAC_HONDA")    // GAC Honda: канал Honda снимает флаг
        core.onHuStatistic("20832125")
        assertFalse(core.huGacStall)
        core.attach(link)
        core.onHuInfo(null, null, null, null, null)
        core.onHuStatistic(null)
        assertFalse(core.huGacStall)
    }

    @Test
    fun huThemeDrivesAaNightModeAndSurvivesPeerReconnect() {
        val p = FakePeer()
        core.peer = p
        assertEquals(listOf(false), p.nights.toList())        // до CHANGE_MD_THEME - день
        core.onCarlifeTheme(AaBridgeCore.THEME_DARK)
        core.onCarlifeTheme(AaBridgeCore.THEME_AUTO)
        core.onCarlifeTheme(null)                              // без поля - тему не трогаем
        core.onCarlifeTheme(AaBridgeCore.THEME_DARK)
        assertEquals(listOf(false, true, false, true), p.nights.toList())
        assertEquals(AaBridgeCore.THEME_DARK, core.huTheme)
        val p2 = FakePeer()
        core.peer = p2                                         // новая AA-сессия получает текущую тему сразу
        assertEquals(listOf(true), p2.nights.toList())
    }

    @Test
    fun startsWithPlaceholderAndHidesItOnFirstIdrGluedWithConfig() {
        assertEquals(listOf(AaBridgeCore.TEXT_CONNECTING), link.texts.toList())
        assertEquals(AaBridgeCore.Source.PLACEHOLDER, core.activeSource)
        core.onCarlifeStart()
        core.onCodecConfig(cfg)
        core.onFrame(idr, 1)
        assertEquals(1, link.sent.size)
        assertArrayEquals(cfg + idr, link.sent[0])            // SPS+PPS+IDR в одном сообщении
        assertEquals(listOf(7, 8, 5), types(link.sent[0]))
        assertEquals(1, link.hides)
        assertEquals(1, link.takeovers)                       // первый AA-IDR атомарно отключает кадры заглушки
        assertEquals(AaBridgeCore.Source.AA, core.activeSource)
    }

    @Test
    fun dropsPFramesUntilIdrThenPassesThem() {
        core.onCarlifeStart()
        core.onCodecConfig(cfg)
        core.onFrame(p1, 1)
        core.onFrame(p1, 2)
        assertEquals(0, link.sent.size)
        assertEquals(2L, core.dropped)
        assertEquals(0, link.hides)                           // пока IDR не было, заглушка остаётся
        core.onFrame(idr, 3)
        core.onFrame(p1, 4)
        assertEquals(2, link.sent.size)
        assertArrayEquals(p1, link.sent[1])
        assertEquals(2L, core.dropped)
    }

    @Test
    fun idrWithInlineSpsPpsIsNotGluedTwice() {
        core.onCarlifeStart()
        core.onCodecConfig(cfg)
        core.onFrame(cfg + idr, 1)
        assertArrayEquals(cfg + idr, link.sent[0])
        assertEquals(listOf(7, 8, 5), types(link.sent[0]))
    }

    @Test
    fun threeByteStartCodesAreNormalizedToFour() {
        val cfg3 = Golden.hex("000001 67 42c01f da0140 000001 68 ce3c80")
        val idr3 = Golden.hex("000001 65 aabbcc")
        val p3 = Golden.hex("000001 41 11")
        core.onCarlifeStart()
        core.onCodecConfig(cfg3)
        core.onFrame(idr3, 1)
        core.onFrame(p3, 2)
        assertArrayEquals(cfg + Golden.hex("00000001 65 aabbcc"), link.sent[0])
        assertArrayEquals(Golden.hex("00000001 41 11"), link.sent[1])
    }

    @Test
    fun idrWithoutAnyConfigIsDropped() {
        core.onCarlifeStart()
        core.onFrame(idr, 1)
        assertEquals(0, link.sent.size)
        assertEquals(AaBridgeCore.Source.PLACEHOLDER, core.activeSource)
    }

    @Test
    fun nothingGoesBeforeCarlifeStart() {
        core.onCodecConfig(cfg)
        core.onFrame(idr, 1)
        assertEquals(0, link.sent.size)
        assertEquals(1L, core.dropped)
    }

    @Test
    fun carlifeStartResetsGateAndRequestsKeyframeWhenAaIsAlreadyStreaming() {
        val peer = FakePeer()
        core.peer = peer
        core.onCarlifeStart()
        core.onCodecConfig(cfg)
        core.onFrame(idr, 1)                                  // gate открыт
        core.onFrame(p1, 2)
        assertEquals(2, link.sent.size)
        now = 10_000
        core.onCarlifeStart()                                 // ГУ перезапустил видео: нужен новый IDR
        core.onFrame(p1, 3)                                   // P до IDR отброшен
        assertEquals(2, link.sent.size)
        core.tick()
        assertEquals("ключевой кадр сразу: AA уже играет", 1, peer.keyframes)
        core.tick()
        assertEquals("не чаще раза в 4 с", 1, peer.keyframes)
        now += 4000
        core.tick()
        assertEquals(2, peer.keyframes)
        core.onFrame(idr, 4)                                  // после IDR запросы прекращаются
        assertArrayEquals(cfg + idr, link.sent[2])
        now += AaBridgeCore.SPS_CROP_KICK_MS + 10_000
        core.tick()
        assertEquals("повторный кадр h529 был на первом старте сессии, после второго START его нет", 2, peer.keyframes)
        assertEquals(0, logs.count { it.contains("повторный ключевой кадр") })
    }

    @Test
    fun noRepeatedKeyframeAfterPauseStartAndNewFirstIdr() {
        val peer = FakePeer()
        core.peer = peer
        core.onCarlifeStart()
        core.onCodecConfig(cfg)
        core.onFrame(idr, 1)                                  // первый IDR сессии в now=0
        now = AaBridgeCore.SPS_CROP_KICK_MS
        core.tick()
        assertEquals("повторный кадр на первом старте", 1, peer.keyframes)
        now = 10_000
        core.onCarlifePause()
        core.onCarlifeStart()                                 // цикл NATIVE -> PROJECTED от самого START
        assertEquals("START после PAUSE: цикл от START", 2, peer.keyframes)
        core.onFrame(idr, 2)                                  // новый первый IDR после START
        now += AaBridgeCore.SPS_CROP_KICK_MS + 10_000
        core.tick()
        assertEquals("повторного кадра после PAUSE/START нет", 2, peer.keyframes)
        assertEquals(1, logs.count { it.contains("повторный ключевой кадр") })
    }

    @Test
    fun repeatedKeyframeAgainOnNewCarlifeSession() {
        val peer = FakePeer()
        core.peer = peer
        core.onCarlifeStart()
        core.onCodecConfig(cfg)
        core.onFrame(idr, 1)
        now = AaBridgeCore.SPS_CROP_KICK_MS
        core.tick()
        assertEquals(1, peer.keyframes)
        now = 20_000
        core.attach(FakeLink())                               // USB вернулся при живой AA: новая CarLife-сессия
        core.onCarlifeStart()
        assertEquals("START новой сессии: цикл", 2, peer.keyframes)
        core.onFrame(idr, 2)
        now += AaBridgeCore.SPS_CROP_KICK_MS - 1
        core.tick()
        assertEquals("раньше 2000 мс повторного кадра нет", 2, peer.keyframes)
        now += 1
        core.tick()
        assertEquals("на новой сессии повторный кадр снова есть", 3, peer.keyframes)
        now += 10_000
        core.tick()
        assertEquals("ровно один", 3, peer.keyframes)
        assertEquals(2, logs.count { it.contains("повторный ключевой кадр") })
    }

    @Test
    fun repeatedKeyframe2sAfterFirstIdrWithoutCrop() {
        val peer = FakePeer()
        core.peer = peer
        core.onCarlifeStart()
        core.onCodecConfig(cfg)
        core.onFrame(idr, 1)                                  // passthrough без SPS-кропа (R1080), IDR в now=0
        now = AaBridgeCore.SPS_CROP_KICK_MS - 1
        core.tick()
        assertEquals("раньше 2000 мс повторного кадра нет", 0, peer.keyframes)
        assertTrue(logs.none { it.contains("повторный ключевой кадр") })
        now = AaBridgeCore.SPS_CROP_KICK_MS
        core.tick()
        assertEquals(1, peer.keyframes)
        assertEquals(1, logs.count { it.contains("повторный ключевой кадр") })
        now += 10_000
        core.tick()
        assertEquals("одноразовый", 1, peer.keyframes)
        assertEquals(1, logs.count { it.contains("повторный ключевой кадр") })
    }

    @Test
    fun keyframeRequestWaitsForDelayWhenAaVideoAppearsAfterStart() {
        val peer = FakePeer()
        core.peer = peer
        core.onCarlifeStart()
        now = 1000
        core.onCodecConfig(cfg)                               // AA видео началось, но IDR нет
        core.tick()                                           // отсчёт ожидания
        now = 2000
        core.tick()
        assertEquals(0, peer.keyframes)                       // 1 с < 1.5 с
        now = 2600
        core.tick()
        assertEquals(1, peer.keyframes)
    }

    @Test
    fun touchMapping() {
        val peer = FakePeer()
        core.peer = peer
        core.onCarlifeTouch(0, 40, 675)
        core.onCarlifeTouch(2, 41, 676)
        core.onCarlifeTouch(1, 41, 676)
        core.onCarlifeTouch(3, 1, 1)                          // нет аналога
        assertEquals(listOf(Triple(0, 40, 675), Triple(2, 41, 676), Triple(1, 41, 676)), peer.touches.toList())
        core.peer = null
        core.onCarlifeTouch(0, 5, 5)                          // AA не подключён: игнор без исключений
        assertEquals(3, peer.touches.size)
        assertTrue(logs.any { it.contains("DOWN 40,675") })
    }

    @Test
    fun desktopCancelReleasesBothPointersAndStartsFreshGesture() {
        val peer = FakePeer()
        core.peer = peer
        core.desktopInputEnabled = true
        core.onCarlifeTouch(0, 100, 100)
        core.onCarlifeTouch(261, 100, 100, 300, 300)
        core.onCarlifeTouch(3, 0, 0)
        assertEquals(Triple(3, 0, pts(0, 100, 100, 1, 300, 300)), peer.events.last())
        core.onCarlifeTouch(3, 0, 0) // A second cancellation must not synthesize a contact.
        assertEquals(3, peer.events.size)
        core.onCarlifeTouch(0, 50, 60)
        core.onCarlifeTouch(1, 50, 60)
        assertEquals(Triple(0, 0, pts(0, 50, 60)), peer.events[3])
        assertEquals(Triple(1, 0, pts(0, 50, 60)), peer.events[4])
    }

    @Test
    fun desktopDetachCancelsContactsWithoutReplayingBufferedMoves() {
        val peer = FakePeer()
        core.peer = peer
        core.desktopInputEnabled = true
        core.touchDecimationProvider = { TouchDecimation.X2 }
        core.onCarlifeTouch(0, 10, 10)
        core.onCarlifeTouch(2, 11, 11)
        core.onCarlifeTouch(2, 12, 12) // Buffered, not sent to the desktop yet.
        core.onCarlifeClosed(FakeLink()) // Stale session must not cancel the current gesture.
        assertEquals(2, peer.events.size)
        core.onCarlifeClosed(link)
        assertEquals(Triple(3, 0, pts(0, 11, 11)), peer.events.last())
        core.attach(FakeLink())
        core.onCarlifeTouch(0, 20, 20)
        assertEquals(listOf(0, 2, 3, 0), peer.events.map { it.first })
        assertEquals(Triple(0, 0, pts(0, 20, 20)), peer.events.last())
    }

    @Test
    fun desktopCancelDropsPendingMovePacerTimer() {
        val timers = FakeTimers()
        val c = AaBridgeCore({ _, _ -> }, { timers.now }, audioSchedule = timers::schedule).also { it.attach(link) }
        val peer = FakePeer()
        c.peer = peer
        c.desktopInputEnabled = true
        c.onHuStatistic("20082114") // Delphi smoothing queues the second move.
        c.onCarlifeTouch(0, 10, 10)
        c.onCarlifeTouch(2, 11, 11)
        c.onCarlifeTouch(2, 12, 12)
        c.onCarlifeTouch(3, 0, 0)
        timers.advance(TouchBurstPacer.DEFAULT_INTERVAL_MS * 2)
        assertEquals(listOf(0, 2, 3), peer.events.map { it.first })
    }

    @Test
    fun vwCns2DelphiSpreadsMoveBurst() {
        val timers = FakeTimers()
        val c = AaBridgeCore({ l, _ -> logs.add(l) }, { timers.now }, audioSchedule = timers::schedule).also { it.attach(link) }
        val peer = FakePeer()
        c.peer = peer
        c.onHuStatistic("20082114")                           // h425: ГУ копит MOVE ~190 мс и шлёт пачкой
        c.onCarlifeTouch(0, 10, 10)
        c.onCarlifeTouch(2, 11, 11)                           // первый MOVE пачки уходит сразу
        c.onCarlifeTouch(2, 12, 12)
        c.onCarlifeTouch(2, 13, 13)
        c.onCarlifeTouch(2, 14, 14)
        assertEquals(listOf(Triple(0, 10, 10), Triple(2, 11, 11)), peer.touches.toList())
        timers.advance(TouchBurstPacer.DEFAULT_INTERVAL_MS / 4)  // пачка из 4: шаг = интервал / 4
        assertEquals(Triple(2, 12, 12), peer.touches.last())
        assertEquals(3, peer.touches.size)                    // остальные ещё в очереди
        c.onCarlifeTouch(1, 14, 14)                           // UP: сначала очередь, потом UP
        assertEquals(
            listOf(Triple(0, 10, 10), Triple(2, 11, 11), Triple(2, 12, 12), Triple(2, 13, 13), Triple(2, 14, 14), Triple(1, 14, 14)),
            peer.touches.toList(),
        )
    }

    @Test
    fun touchOnOtherHuDispatchesMovesImmediately() {
        val peer = FakePeer()
        core.peer = peer
        core.onCarlifeTouch(0, 10, 10)
        core.onCarlifeTouch(2, 11, 11)
        core.onCarlifeTouch(2, 12, 12)
        assertEquals(3, peer.touches.size)
    }

    @Test
    fun touchDecimationX2SkipsEverySecondMove() {
        val peer = FakePeer()
        core.peer = peer
        core.touchDecimationProvider = { TouchDecimation.X2 }
        core.onCarlifeTouch(0, 10, 10)
        for (y in 11..14) core.onCarlifeTouch(2, y, y)
        core.onCarlifeTouch(1, 14, 14)
        assertEquals(
            listOf(Triple(0, 10, 10), Triple(2, 11, 11), Triple(2, 13, 13), Triple(2, 14, 14), Triple(1, 14, 14)),
            peer.touches.toList(),
        )
        assertTrue(logs.any { it.contains("прореживание MOVE ×2") })
    }

    private fun pts(vararg p: Int) = p.toList().chunked(3).map { TouchPoint(it[0], it[1], it[2]) }

    @Test
    fun pinchSecondFingerUpFirst() {
        val peer = FakePeer()
        core.peer = peer
        core.onCarlifeTouch(0, 100, 100)
        core.onCarlifeTouch(5 or (1 shl 8), 100, 100, 300, 300)        // 261
        core.onCarlifeTouch(2, 90, 90, 310, 310)
        core.onCarlifeTouch(2, 85, 85)                                 // px/py = 0: второй палец на прежнем месте
        core.onCarlifeTouch(2, 80, 80, 320, 320)
        core.onCarlifeTouch(6 or (1 shl 8), 80, 80, 320, 320)          // 262
        core.onCarlifeTouch(2, 81, 81)
        core.onCarlifeTouch(1, 81, 81)
        assertEquals(
            listOf(
                Triple(0, 0, pts(0, 100, 100)),
                Triple(5, 1, pts(0, 100, 100, 1, 300, 300)),
                Triple(2, 0, pts(0, 90, 90, 1, 310, 310)),
                Triple(2, 0, pts(0, 85, 85, 1, 310, 310)),
                Triple(2, 0, pts(0, 80, 80, 1, 320, 320)),
                Triple(6, 1, pts(0, 80, 80, 1, 320, 320)),
                Triple(2, 0, pts(0, 81, 81)),
                Triple(1, 0, pts(0, 81, 81)),
            ),
            peer.events.toList(),
        )
        assertTrue(logs.any { it.contains("POINTER_DOWN[1] пальцев 2") })
    }

    @Test
    fun pinchFirstFingerUpKeepsId() {
        val peer = FakePeer()
        core.peer = peer
        core.onCarlifeTouch(0, 10, 10)
        core.onCarlifeTouch(261, 10, 10, 50, 50)
        core.onCarlifeTouch(6, 12, 12, 52, 52)                         // поднят палец индекса 0
        core.onCarlifeTouch(2, 55, 55)                                 // оставшийся палец теперь в x,y, id 1
        core.onCarlifeTouch(1, 56, 56)
        core.onCarlifeTouch(0, 7, 7)                                   // новый жест: снова id 0
        core.onCarlifeTouch(1, 7, 7)
        assertEquals(
            listOf(
                Triple(0, 0, pts(0, 10, 10)),
                Triple(5, 1, pts(0, 10, 10, 1, 50, 50)),
                Triple(6, 0, pts(0, 12, 12, 1, 52, 52)),
                Triple(2, 0, pts(1, 55, 55)),
                Triple(1, 0, pts(1, 56, 56)),
                Triple(0, 0, pts(0, 7, 7)),
                Triple(1, 0, pts(0, 7, 7)),
            ),
            peer.events.toList(),
        )
    }

    @Test
    fun pinchLostPointerUpAndThirdFinger() {
        val peer = FakePeer()
        core.peer = peer
        core.onCarlifeTouch(0, 10, 10)
        core.onCarlifeTouch(261, 10, 10)                               // без pointer-полей: второй палец в x,y (как Baidu)
        core.onCarlifeTouch(5 or (2 shl 8), 10, 10, 20, 20)            // третий палец: не передаём
        core.onCarlifeTouch(1, 11, 11)                                 // POINTER_UP потерян: сначала снимаем второй
        assertEquals(
            listOf(
                Triple(0, 0, pts(0, 10, 10)),
                Triple(5, 1, pts(0, 10, 10, 1, 10, 10)),
                Triple(6, 1, pts(0, 10, 10, 1, 10, 10)),
                Triple(1, 0, pts(0, 11, 11)),
            ),
            peer.events.toList(),
        )
    }

    @Test
    fun hardKeyMapping() {
        val peer = FakePeer()
        core.peer = peer
        core.onCarlifeHardKey(16)                             // SEEK_ADD
        core.onCarlifeHardKey(15)                             // SEEK_SUB
        core.onCarlifeHardKey(0x1F)                           // MEDIA_START
        core.onCarlifeHardKey(0x2F)                           // DEL: нет аналога
        assertEquals(listOf(87, 88, 126), peer.keys.toList())
        assertTrue(logs.any { it.contains("руль keycode=16 -> AA KEYCODE 87") })
        core.peer = null
        core.onCarlifeHardKey(16)                             // AA не подключён: игнор без исключений
        assertEquals(3, peer.keys.size)
        assertTrue(AaBridgeCore.HARD_KEY_TO_ANDROID.values.all { it in AapMessages.KEYCODES_SUPPORTED })
    }

    @Test
    fun desktopHomeMappingIsOptInAndKeepsMainAndBackKeys() {
        val peer = FakePeer()
        core.peer = peer
        core.onCarlifeHardKey(0x01) // CarLife HOME belongs to the HU in AA mode.
        assertTrue(peer.keys.isEmpty())
        core.onCarlifeHardKey(0x1E) // MAIN already maps to Android HOME.
        assertEquals(listOf(3), peer.keys.toList())

        core.mapHomeKey = true
        core.onCarlifeHardKey(0x01)
        core.onCarlifeHardKey(0x0E)
        assertEquals(listOf(3, 3, 4), peer.keys.toList())

        core.mapHomeKey = false
        core.onCarlifeHardKey(0x01)
        assertEquals(listOf(3, 3, 4), peer.keys.toList())
        core.mapHomeKey = true
        core.peer = null
        core.onCarlifeHardKey(0x01) // Disconnected desktop must not crash or queue a stale key.
        assertEquals(listOf(3, 3, 4), peer.keys.toList())
    }

    @Test
    fun launchPhoneOnlyOnKia20032131() {
        val peer = FakePeer()
        core.peer = peer
        core.onCarlifeLaunchPhone()                           // чужое ГУ: только лог
        assertTrue(peer.keys.isEmpty())
        core.onHuStatistic("20032131")                        // h672 Kia Seltos
        core.onCarlifeLaunchPhone()
        now += 200
        core.onCarlifeLaunchPhone()                           // вторая из пары: глотаем
        now += 5000
        core.onCarlifeLaunchPhone()                           // следующее нажатие
        assertEquals(listOf(5, 5), peer.keys.toList())
        core.attach(link)
        assertTrue("новая сессия - флаг заново", !core.huKia20032131)
    }

    @Test
    fun keyFrameAfterReverseOnlyOnKia20032131() {
        assertTrue("чужое ГУ", !core.onHuGear(5) && !core.onHuGear(3))
        core.onHuStatistic("20032131")
        assertTrue("P -> R", !core.onHuGear(2) && !core.onHuGear(5))
        assertTrue("R -> R", !core.onHuGear(5))
        assertTrue("R -> D", core.onHuGear(3))
        assertTrue("D -> P", !core.onHuGear(2))
        core.onHuGear(5)
        core.attach(link)
        assertTrue("новая сессия - передача заново", !core.onHuGear(3))
    }

    @Test
    fun seekKeysAnswerCall() {
        val peer = FakePeer()
        core.peer = peer
        var call = PhoneCall.RINGING
        core.phoneCallProvider = { call }
        core.onCarlifeHardKey(16)                             // чужое ГУ: перемотка как была
        core.onCarlifeHardKey(0)                              // чужое ГУ: keycode 0 игнор
        assertEquals(listOf(87), peer.keys.toList())
        peer.keys.clear()
        core.onHuStatistic("20082114")                        // VW CNS2 Delphi (Дмитрий)
        core.onCarlifeHardKey(15)                             // звонит: назад (зелёная слева) = принять
        core.onCarlifeHardKey(16)                             // звонит: вперёд (красная справа) = отклонить
        call = PhoneCall.ACTIVE
        core.onCarlifeHardKey(15)                             // разговор: назад глотаем
        core.onCarlifeHardKey(16)                             // разговор: вперёд = положить трубку
        call = PhoneCall.IDLE
        core.onCarlifeHardKey(16)                             // без звонка снова перемотка
        core.onCarlifeHardKey(0)                              // удержание перемотки = пауза/плей
        assertEquals(listOf(5, 6, 6, 87, 85), peer.keys.toList())
        assertTrue(logs.any { it.contains("руль keycode=15 -> AA KEYCODE 5 (звонок RINGING)") })
    }

    @Test
    fun selectorKnobToRotary() {
        val peer = FakePeer()
        core.peer = peer
        core.onCarlifeHardKey(6)                              // SELECTOR_NEXT
        core.onCarlifeHardKey(7)                              // SELECTOR_PREVIOUS
        core.onCarlifeHardKey(0x14)                           // OK: нажатие шайбы
        assertEquals(listOf(1, -1), peer.rotary.toList())
        assertEquals(listOf(23), peer.keys.toList())
        assertTrue(logs.any { it.contains("шайба keycode=6 -> rotary 1") })
        assertTrue(AapMessages.KEYCODE_ROTARY_CONTROLLER in AapMessages.KEYCODES_SUPPORTED)
        core.peer = null
        core.onCarlifeHardKey(6)                              // AA не подключён: игнор без исключений
        assertEquals(2, peer.rotary.size)
    }

    @Test
    fun sourceSwitchPlaceholderToAaAndBackThenToNewAaStream() {
        core.onCarlifeStart()
        core.onCodecConfig(cfg)
        core.onFrame(idr, 1)
        assertEquals(AaBridgeCore.Source.AA, core.activeSource)
        // AA завершилась после установки: заглушка с нужным текстом, CarLife не трогаем
        core.onAaEnded(established = true)
        assertEquals(AaBridgeCore.Source.PLACEHOLDER, core.activeSource)
        assertEquals(AaBridgeCore.TEXT_AA_LOST, link.texts.last())
        // сервер перезапущен: новая сессия с другим config -> новый SPS+PPS+IDR
        core.onAaConnecting()
        val sps2 = Golden.hex("00000001 67 4d401f ac2c a5")
        val cfg2 = sps2 + pps
        core.onFrame(idr, 5)                                  // IDR без config от новой сессии: нечем клеить
        assertEquals(1, link.sent.size)
        core.onCodecConfig(cfg2)
        core.onFrame(p1, 6)
        assertEquals(1, link.sent.size)
        core.onFrame(idr, 7)
        assertEquals(2, link.sent.size)
        assertArrayEquals(cfg2 + idr, link.sent[1])
        assertEquals(AaBridgeCore.Source.AA, core.activeSource)
        assertEquals(2, link.hides)
    }

    @Test
    fun refusedConnectionKeepsConnectingText() {
        core.onAaConnecting()
        core.onAaEnded(established = false)
        assertEquals(listOf(AaBridgeCore.TEXT_CONNECTING), link.texts.toList())
        assertEquals(AaBridgeCore.TEXT_CONNECTING, core.currentPlaceholderText)
    }

    @Test
    fun rejectedFrameClosesGateUntilNextIdr() {
        core.onCarlifeStart()
        core.onCodecConfig(cfg)
        core.onFrame(idr, 1)
        link.accept = false
        core.onFrame(p1, 2)                                   // очередь CarLife переполнена: кадр потерян
        link.accept = true
        core.onFrame(p1, 3)                                   // дальше P нельзя: ждём IDR
        assertEquals(1, link.sent.size)
        core.onFrame(idr, 4)
        assertEquals(2, link.sent.size)
    }

    // --- «Выйти» в AA (VIDEO_FOCUS NATIVE) -> CarLife GO_TO_DESKTOP ---
    @Test
    fun exitRequestSendsGoToDesktopThenNativeOnHuPause() {
        val peer = FakePeer()
        core.peer = peer
        core.onCarlifeStart()
        val keyframesBefore = peer.keyframes
        core.onAaNativeFocusRequest()
        assertEquals(1, link.desktops)
        assertEquals("AA сразу получает цикл NATIVE -> PROJECTED (Desay не шлёт PAUSE/START)", keyframesBefore + 1, peer.keyframes)
        assertEquals("NATIVE уходит в AA только когда ГУ реально вышел (PAUSE)", 0, peer.natives)
        core.onCarlifePause()
        assertEquals(1, peer.natives)
        assertTrue(logs.any { it.contains("«Выйти»") })
        core.onCarlifePause()                                 // повторный PAUSE: флаг уже снят
        assertEquals(1, peer.natives)
    }

    @Test
    fun huPauseWithoutExitRequestSendsNothingToAa() {
        val peer = FakePeer()
        core.peer = peer
        core.onCarlifeStart()
        core.onCarlifePause()
        assertEquals(0, peer.natives)
        assertEquals(0, link.desktops)
    }

    @Test
    fun exitRequestWithoutCarlifeStartOrLinkIsIgnored() {
        val peer = FakePeer()
        core.peer = peer
        core.onAaNativeFocusRequest()                         // CarLife ещё не START
        core.onCarlifePause()
        assertEquals(0, link.desktops)
        assertEquals(0, peer.natives)
        val bare = AaBridgeCore({ _, _ -> }, { now })         // ссылки на CarLife нет вовсе
        bare.peer = peer
        bare.onAaNativeFocusRequest()
        bare.onCarlifePause()
        assertEquals(0, peer.natives)
    }

    @Test
    fun exitPendingIsClearedByCloseAndReattach() {
        val peer = FakePeer()
        core.peer = peer
        core.onCarlifeStart()
        core.onAaNativeFocusRequest()
        core.onCarlifeClosed(link)
        core.attach(link)
        core.onCarlifeStart()
        core.onCarlifePause()
        assertEquals(0, peer.natives)
    }

    @Test
    fun returnToCarlifeAfterExitRequestsKeyFrameCycle() {
        val peer = FakePeer()
        core.peer = peer
        core.onCarlifeStart()
        core.onCodecConfig(cfg)
        core.onFrame(idr, 1)
        core.onAaNativeFocusRequest()
        core.onCarlifePause()
        assertEquals(1, peer.natives)
        val before = peer.keyframes
        core.onCarlifeStart()                                 // ГУ вернулся: цикл NATIVE -> PROJECTED
        assertEquals(before + 1, peer.keyframes)
    }
}

/** Виртуальное время для таймеров аудио ядра: advance(ms) выполняет задачи по порядку, отменённые пропускает. */
class FakeTimers {
    private class T(val at: Long, val task: Runnable) : MicTimerHandle {
        var cancelled = false
        override fun cancel() {
            cancelled = true
        }
    }

    private val list = ArrayList<T>()
    var now = 0L
        private set

    fun schedule(delayMs: Long, task: Runnable): MicTimerHandle = T(now + delayMs, task).also { list.add(it) }

    fun advance(ms: Long) {
        val end = now + ms
        while (true) {
            val t = list.filter { !it.cancelled && it.at <= end }.minByOrNull { it.at } ?: break
            list.remove(t)
            now = t.at
            t.task.run()
        }
        now = end
    }
}

class AaBridgeAudioTest {
    private val link = FakeLink()
    private val logs = CopyOnWriteArrayList<String>()
    private val timers = FakeTimers()
    private val core = AaBridgeCore({ l, _ -> logs.add(l) }, audioSchedule = timers::schedule).also { it.attach(link) }
    private val MEDIA = AapMessages.CH_AUDIO_MEDIA
    private val SPEECH = AapMessages.CH_AUDIO_SPEECH
    private fun pcm(n: Int, v: Int = 1) = ByteArray(n) { (v + it % 5).toByte() }
    private fun hexs(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    @Test
    fun btAudioAssistantHoldsMusicUntilAnswerEnds() {
        // ADR 0077, лог 30.11 (Vezel, звук по BT): плеер AA вернулся посреди ответа помощника
        val timers = FakeTimers()
        val c = AaBridgeCore({ l, _ -> logs.add(l) }, { timers.now }, audioSchedule = timers::schedule).also { it.attach(link) }
        c.usbAudioEnabled = false
        val peer = FakePeer()
        c.peer = peer
        c.onMediaStatus(AaMediaStatus(2, "YandexMusic", 10, null, null, null))
        c.onMicOpen()
        assertEquals(listOf(AaBridgeCore.KEYCODE_MEDIA_PAUSE), peer.keys.toList())
        c.onMediaStatus(AaMediaStatus(3, "YandexMusic", 10, null, null, null))
        c.onMicClose("тест")
        c.onPhoneSpeech(active = true, nav = true)                // ответ помощника AA - подсказка
        timers.advance(5_000)
        c.onPhoneSpeech(active = false, nav = false)
        timers.advance(AssistantMusicHold.TAIL_MS - 1)
        assertEquals(1, peer.keys.size)
        timers.advance(1)
        assertEquals(listOf(AaBridgeCore.KEYCODE_MEDIA_PAUSE, AaBridgeCore.KEYCODE_MEDIA_PLAY), peer.keys.toList())
    }

    @Test
    fun btAudioHoldNotResumedWhenHuOnOwnSourceOrPlayerStartedItself() {
        val timers = FakeTimers()
        val c = AaBridgeCore({ l, _ -> logs.add(l) }, { timers.now }, audioSchedule = timers::schedule).also { it.attach(link) }
        c.usbAudioEnabled = false
        val peer = FakePeer()
        c.peer = peer
        c.onCarlifeStart()
        c.onMediaStatus(AaMediaStatus(2, "YandexMusic", 10, null, null, null))
        c.assistantActive(true, "тест")
        c.onMediaStatus(AaMediaStatus(2, "YandexMusic", 11, null, null, null))   // «включи музыку»: удержание отпущено
        c.assistantActive(false, "тест")
        timers.advance(AssistantMusicHold.MAX_MS)
        assertEquals(listOf(AaBridgeCore.KEYCODE_MEDIA_PAUSE), peer.keys.toList())

        c.assistantActive(true, "тест")                                        // второй раз: ГУ ушла на радио
        c.onMediaStatus(AaMediaStatus(3, "YandexMusic", 11, null, null, null))
        c.onCarlifeMusicControl(0)
        c.assistantActive(false, "тест")
        timers.advance(AssistantMusicHold.MAX_MS)
        assertFalse(peer.keys.contains(AaBridgeCore.KEYCODE_MEDIA_PLAY))
    }

    @Test
    fun btAudioViaHeadswapAndVrNavPrompt() {
        val timers = FakeTimers()
        val c = AaBridgeCore({ l, _ -> logs.add(l) }, { timers.now }, audioSchedule = timers::schedule).also { it.attach(link) }
        val peer = FakePeer()
        c.peer = peer
        c.onMediaStatus(AaMediaStatus(2, "YandexMusic", 10, null, null, null))
        c.assistantActive(true, "тест")                                        // звук по USB: паузит ГУ, не мост
        c.assistantActive(false, "тест")
        assertTrue(peer.keys.isEmpty())

        c.usbAudioEnabled = false
        c.onPhoneSpeech(active = true, nav = true)                            // режим TTS: Android приглушает сам
        c.onPhoneSpeech(active = false, nav = false)
        assertTrue(peer.keys.isEmpty())
        c.navChannelProvider = { NavChannel.VR }
        c.onPhoneSpeech(active = true, nav = true)
        assertEquals(listOf(AaBridgeCore.KEYCODE_MEDIA_PAUSE), peer.keys.toList())
        c.onMediaStatus(AaMediaStatus(3, "YandexMusic", 10, null, null, null))
        c.onPhoneSpeech(active = false, nav = false)
        timers.advance(AssistantMusicHold.TAIL_MS)
        assertEquals(listOf(AaBridgeCore.KEYCODE_MEDIA_PAUSE, AaBridgeCore.KEYCODE_MEDIA_PLAY), peer.keys.toList())
    }

    @Test
    fun btAudioDesktopAssistantPausesMediaSession() {
        val timers = FakeTimers()
        val c = AaBridgeCore({ l, _ -> logs.add(l) }, { timers.now }, audioSchedule = timers::schedule).also { it.attach(link) }
        val calls = ArrayList<String>()
        var playing = true
        c.desktopMedia = object : DesktopMedia {
            override fun isPlaying() = true                               // речь Алисы по USAGE_MEDIA - не довод
            override fun sessionPlaying() = playing
            override fun pause() { calls.add("pause"); playing = false }
            override fun resume() { calls.add("resume"); playing = true }
        }
        c.audioViaHuProvider = { false }                                  // захват звука рабочего стола не идёт
        c.assistantActive(true, "помощник рабочего стола")
        c.onPhoneSpeech(active = true, nav = false)
        c.onPhoneSpeech(active = false, nav = false)
        c.assistantActive(false, "помощник рабочего стола")
        timers.advance(AssistantMusicHold.TAIL_MS)
        assertEquals(listOf("pause", "resume"), calls)
    }

    @Test
    fun delphiCallPausesMediaAndDropsTail() {
        // h425: хвост музыки AA при входящем забивал USB на ~20 с - пауза сразу, хвост не шлём до play
        core.peer = FakePeer()
        var call = PhoneCall.IDLE
        core.phoneCallProvider = { call }
        core.onHuStatistic("20082114")
        core.onCarlifeStart()
        core.onMediaStatus(AaMediaStatus(2, "YandexMusic", 10, null, null, null))
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 1)
        call = PhoneCall.RINGING
        core.onMediaStatus(AaMediaStatus(3, "YandexMusic", 10, null, null, null))   // плеер встал под рингтон
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 2)                   // хвост буфера AA
        core.onCarlifeHardKey(0x20)                                                 // ГУ ушло в звонок: второй раз не паузим
        core.onAudioStop(AapMessages.CH_AUDIO_MEDIA)
        assertEquals(listOf(0x30001, 0x30006, 0x30003), link.audio.map { it.type })
        call = PhoneCall.IDLE
        core.onAudioStart(AapMessages.CH_AUDIO_MEDIA)                               // после звонка AA заиграл снова
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 3)
        assertEquals(listOf(0x30001, 0x30006, 0x30003, 0x30001, 0x30006), link.audio.map { it.type })
    }

    @Test
    fun delphiTelephonyRingingPausesMediaAtOnce() {
        // h425: телефония сообщает RINGING раньше, чем плеер AA сменит статус и AudioManager.mode станет RINGTONE
        core.peer = FakePeer()
        core.onHuStatistic("20082114")
        core.onCarlifeStart()
        core.onMediaStatus(AaMediaStatus(2, "YandexMusic", 10, null, null, null))
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 1)
        core.onPhoneCallState(1)                                                    // RINGING, статус плеера не менялся, mode ещё NORMAL
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 2)                   // хвост буфера AA
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 3)
        assertEquals(listOf(0x30001, 0x30006, 0x30003), link.audio.map { it.type })
        assertEquals(1, link.mediaDrops)
        assertTrue(logs.any { it.contains("BRIDGE звонок RINGING (телефония)") })
    }

    @Test
    fun delphiTelephonyIdleReleasesPauseWhenPlayerPlaying() {
        // звонок сбросили быстро, плеер AA не успел встать и события play не будет: паузу снимает конец звонка
        core.peer = FakePeer()
        core.onHuStatistic("20082114")
        core.onCarlifeStart()
        core.onMediaStatus(AaMediaStatus(2, "YandexMusic", 10, null, null, null))
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 1)
        core.onPhoneCallState(1)
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 2)
        core.onPhoneCallState(0)                                                    // IDLE, плеер всё это время playing
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 3)
        assertEquals(listOf(0x30001, 0x30006, 0x30003, 0x30001, 0x30006), link.audio.map { it.type })
        assertTrue(logs.any { it.contains("BRIDGE звонок закончен, плеер AA играет") })
    }

    @Test
    fun delphiTelephonyIdleKeepsPauseWhenPlayerStopped() {
        core.peer = FakePeer()
        core.onHuStatistic("20082114")
        core.onCarlifeStart()
        core.onMediaStatus(AaMediaStatus(2, "YandexMusic", 10, null, null, null))
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 1)
        core.onPhoneCallState(1)
        core.onMediaStatus(AaMediaStatus(3, "YandexMusic", 10, null, null, null))   // плеер встал под рингтон
        core.onPhoneCallState(0)
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 2)                   // хвост: плеер стоит, пауза держится
        assertEquals(listOf(0x30001, 0x30006, 0x30003), link.audio.map { it.type })
        core.onMediaStatus(AaMediaStatus(2, "YandexMusic", 10, null, null, null))   // пользователь снова запустил
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 3)
        assertEquals(listOf(0x30001, 0x30006, 0x30003, 0x30001, 0x30006), link.audio.map { it.type })
    }

    @Test
    fun telephonyRingingPausesMediaOnVwCns3_20082122() {
        // h1239: VW CNS3 20082122 (Tharu XR) - звонок по флажку глушит MEDIA, как на Delphi
        core.peer = FakePeer()
        core.onHuStatistic("20082122")
        assertTrue(core.huReportsCalls)
        core.onCarlifeStart()
        core.onMediaStatus(AaMediaStatus(2, "YandexMusic", 10, null, null, null))
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 1)
        core.onPhoneCallState(1)
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 2)                   // хвост буфера AA
        core.onPhoneCallState(0)                                                    // плеер играет - пауза снята
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 3)
        assertEquals(listOf(0x30001, 0x30006, 0x30003, 0x30001, 0x30006), link.audio.map { it.type })
        assertEquals(1, link.mediaDrops)
    }

    @Test
    fun telephonyRingingDoesNotTouchMediaOnOtherHu() {
        core.peer = FakePeer()
        core.onCarlifeStart()
        core.onMediaStatus(AaMediaStatus(2, "YandexMusic", 10, null, null, null))
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 1)
        core.onPhoneCallState(1)
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 2)
        core.onPhoneCallState(0)
        assertEquals(listOf(0x30001, 0x30006, 0x30006), link.audio.map { it.type })
        assertEquals(0, link.mediaDrops)
    }

    @Test
    fun callDoesNotTouchMediaOnOtherHu() {
        core.peer = FakePeer()
        core.phoneCallProvider = { PhoneCall.RINGING }
        core.onCarlifeStart()
        core.onMediaStatus(AaMediaStatus(2, "YandexMusic", 10, null, null, null))
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 1)
        core.onMediaStatus(AaMediaStatus(3, "YandexMusic", 10, null, null, null))
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 2)
        assertEquals(listOf(0x30001, 0x30006, 0x30006), link.audio.map { it.type })
    }

    @Test
    fun mediaInitThenDataOnMediaChannelWithExactCodesAndBodies() {
        core.onCarlifeStart()
        val d = pcm(3840)
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, d, 1)
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, d, 2)
        assertEquals(3, link.audio.size)
        val init = link.audio[0]
        assertEquals(3, init.chan)
        assertEquals(0x00030001, init.type)
        assertEquals("0880f70210021810", hexs(init.payload))           // CarlifeMusicInit{48000, 2, 16}
        assertEquals(3, link.audio[1].chan)
        assertEquals(0x00030006, link.audio[1].type)
        assertArrayEquals(d, link.audio[1].payload)
        assertEquals(0x00030006, link.audio[2].type)                   // второй пакет без повторного INIT
    }

    @Test
    fun mediaChunkSettingSplitsMusicIntoFixedPackets() {
        core.mediaChunkProvider = { MediaChunk.B2048 }
        core.onCarlifeStart()
        val d = pcm(8192)
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, d, 1)
        assertEquals(0x00030001, link.audio[0].type)
        val data = link.audio.drop(1)
        assertEquals(List(4) { 0x00030006 }, data.map { it.type })
        assertEquals(List(4) { 2048 }, data.map { it.payload.size })
        assertArrayEquals(d, data.flatMap { it.payload.toList() }.toByteArray())
        assertEquals(1, logs.count { it.contains("пакеты по 2048 Б") })
    }

    @Test
    fun mediaChunkAutoKeepsAaPacketWhole() {
        core.mediaChunkProvider = { MediaChunk.AUTO }
        core.onCarlifeStart()
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(8192), 1)
        assertEquals(listOf(0x00030001, 0x00030006), link.audio.map { it.type })
        assertEquals(8192, link.audio[1].payload.size)
        assertEquals(0, logs.count { it.contains("пакеты по") })
    }

    @Test
    fun speechGoesToTtsChannel() {
        core.onCarlifeStart()
        core.onAudioData(AapMessages.CH_AUDIO_SPEECH, pcm(640), 1)
        assertEquals(listOf(4 to 0x00040001, 4 to 0x00040003), link.audio.map { it.chan to it.type })
        assertEquals("08807d10011810", hexs(link.audio[0].payload))     // CarlifeTTSInit{16000, 1, 16}
    }

    @Test
    fun bigChunkIsSplitAtTenKib() {
        core.onCarlifeStart()
        val d = pcm(25000)
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, d, 1)
        val data = link.audio.filter { it.type == 0x00030006 }
        assertEquals(listOf(10240, 10240, 4520), data.map { it.payload.size })
        assertArrayEquals(d, data.fold(ByteArray(0)) { a, c -> a + c.payload })
    }

    @Test
    fun mediaAndGuidanceSwitchEachInitOnceAndStopIndependently() {
        core.onCarlifeStart()
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 1)
        core.onAudioData(AapMessages.CH_AUDIO_SPEECH, pcm(100), 2)       // подсказка поверх музыки
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 3)
        core.onAudioData(AapMessages.CH_AUDIO_SPEECH, pcm(100), 4)
        core.onAudioStop(AapMessages.CH_AUDIO_SPEECH)                    // подсказка кончилась
        timers.advance(1500)                                             // TTS_STOP уходит с задержкой 1500 мс
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 5)        // музыка продолжается без нового INIT
        assertEquals(
            listOf(
                3 to 0x30001, 3 to 0x30006, 4 to 0x40001, 4 to 0x40003, 3 to 0x30006, 4 to 0x40003,
                4 to 0x40002, 3 to 0x30006,
            ),
            link.audio.map { it.chan to it.type }
        )
        assertEquals(0, link.audio[6].payload.size)                      // STOP без тела
        // следующая подсказка: новый INIT
        core.onAudioData(AapMessages.CH_AUDIO_SPEECH, pcm(100), 6)
        assertEquals(listOf(4 to 0x40001, 4 to 0x40003), link.audio.takeLast(2).map { it.chan to it.type })
    }

    @Test
    fun mediaStopSendsPauseOnlyIfStreamWasInitedAndNextDataReinits() {
        core.onCarlifeStart()
        core.onAudioStop(AapMessages.CH_AUDIO_MEDIA)                     // ничего не играло: ничего не шлём
        assertEquals(0, link.audio.size)
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 1)
        core.onAudioStop(AapMessages.CH_AUDIO_MEDIA)                     // PAUSE 0x30003, не STOP
        core.onAudioStop(AapMessages.CH_AUDIO_MEDIA)                     // повторный PAUSE не дублируется
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 2)
        assertEquals(listOf(0x30001, 0x30006, 0x30003, 0x30001, 0x30006), link.audio.map { it.type })
        assertEquals(listOf(3 to 1, 3 to 0, 3 to 1), link.modules.toList())   // MUSIC=1 на INIT, 0 на PAUSE
    }

    @Test
    fun aaSessionEndStopsOpenStreams() {
        core.onCarlifeStart()
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 1)
        core.onAudioData(AapMessages.CH_AUDIO_SPEECH, pcm(100), 2)
        core.onAaEnded(established = true)
        assertEquals(setOf(3 to 0x30002, 4 to 0x40002), link.audio.takeLast(2).map { it.chan to it.type }.toSet())
    }

    @Test
    fun carlifeStartAfterPauseResetsInit() {
        core.onCarlifeStart()
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 1)
        core.onCarlifePause()
        core.onCarlifeStart()
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 2)
        assertEquals(listOf(0x30001, 0x30006, 0x30001, 0x30006), link.audio.map { it.type })
    }

    @Test
    fun carlifeStartAfterPauseFlushesPendingTtsStop() {
        // h482: подсказка кончилась на экране ГУ, START пришёл раньше 1500 мс - TTS_STOP терялся, музыка глушилась
        core.onCarlifeStart()
        core.onCarlifePause()
        core.onAudioData(AapMessages.CH_AUDIO_SPEECH, pcm(100), 1)
        core.onAudioStop(AapMessages.CH_AUDIO_SPEECH)
        timers.advance(800)
        core.onCarlifeStart()
        assertEquals(4 to 0x40002, link.audio.last().let { it.chan to it.type })
        timers.advance(1500)
        assertEquals(1, link.audio.count { it.type == 0x40002 })
    }

    @Test
    fun carlifeStartWithoutPauseKeepsAudio() {
        // Desay G6S: START на каждое нажатие NAVI/MEDIA без PAUSE - повторный INIT рвал звук
        core.onCarlifeStart()
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 1)
        core.onCarlifeStart()
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 2)
        assertEquals(listOf(0x30001, 0x30006, 0x30006), link.audio.map { it.type })
        assertEquals(listOf(3 to 1), link.modules.toList())
    }

    @Test
    fun startAfterReattachResetsInit() {
        core.onCarlifeStart()
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 1)
        val link2 = FakeLink()
        core.attach(link2)
        core.onCarlifeStart()
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 2)
        assertEquals(listOf(0x30001, 0x30006), link2.audio.map { it.type })
    }

    @Test
    fun systemChannelAndNotStartedAreDropped() {
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 1)          // CarLife ещё не START
        core.onCarlifeStart()
        core.onAudioData(AapMessages.CH_AUDIO_SYSTEM, pcm(100), 2)
        assertEquals(0, link.audio.size)
        assertEquals(2L, core.audioDropped)
    }

    @Test
    fun bluetoothModeAndUiSwitchStopUsbAudio() {
        assertTrue(core.audioViaUsb)
        core.onHuFeatureConfig(0)
        assertTrue(core.audioViaUsb)
        core.onHuFeatureConfig(1)
        assertFalse(core.audioViaUsb)
        assertTrue(logs.any { it.contains("AUDIO_TRANSMISSION_MODE=1") && it.contains("Bluetooth") })
        core.onCarlifeStart()
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 1)
        assertEquals(0, link.audio.size)
        val c2 = AaBridgeCore({ _, _ -> }).also { it.attach(FakeLink()) }
        c2.usbAudioEnabled = false
        assertFalse(c2.audioViaUsb)
    }

    @Test
    fun rejectedInitIsRetriedOnNextPacket() {
        core.onCarlifeStart()
        link.accept = false
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 1)
        link.accept = true
        core.onAudioData(AapMessages.CH_AUDIO_MEDIA, pcm(100), 2)
        assertEquals(listOf(0x30001, 0x30006), link.audio.map { it.type })
    }

    // ---------------------------------------------------------------- NAVI, debounce TTS, очередь MEDIA, голос
    @Test
    fun naviStatusGoesBeforeFirstTtsInitOnlyOncePerSession() {
        core.onCarlifeStart()
        core.onAudioData(SPEECH, pcm(640), 1)
        core.onAudioData(SPEECH, pcm(640), 2)
        assertEquals(listOf("M2=1", "A4:0x40001", "A4:0x40003", "A4:0x40003"), link.events.toList())
        core.onAudioStop(SPEECH)
        timers.advance(1500)
        core.onAudioData(SPEECH, pcm(640), 3)                            // новый INIT, но NAVI уже держится
        assertEquals(1, link.modules.count { it == 2 to 1 })
    }

    @Test
    fun naviResetByStopAllAndByCarlifeStart() {
        core.onCarlifeStart()
        core.onAudioData(SPEECH, pcm(640), 1)
        core.onAaEnded(established = true)
        assertEquals(listOf("M2=1", "A4:0x40001", "A4:0x40003", "A4:0x40002", "M2=0"), link.events.toList())
        core.onCarlifeStart()
        core.onAudioData(SPEECH, pcm(640), 2)
        assertEquals(2, link.modules.count { it == 2 to 1 })             // флаг сброшен: в новой сессии снова NAVI=1
        core.onCarlifeClosed(link)
        assertEquals(1, link.modules.count { it == 2 to 0 })             // закрытие сессии NAVI=0 не шлёт (USB мёртв)
    }

    @Test
    fun vwCns3TtsGetsSilencePrerollAfterInitOnlyOnRealInit() {
        core.onHuInfo("Volkswagen", "CNS3")
        core.onHuStatistic("20082122")                                   // h222: шипение в начале подсказки
        core.onCarlifeStart()
        val speech = pcm(2048, 7)
        core.onAudioStart(SPEECH)
        core.onAudioData(SPEECH, speech, 1)
        val tts = link.audio.filter { it.chan == 4 }
        assertEquals(0x40001, tts[0].type)
        val pre = tts.drop(1).dropLast(1)
        assertEquals(listOf(4096, 4096, 4096, 512), pre.map { it.payload.size })  // 400 мс 16 кГц моно = 12800 Б кусками Baidu
        assertTrue(pre.all { p -> p.type == 0x40003 && p.payload.all { it == 0.toByte() } })
        assertArrayEquals(speech, tts.last().payload)                    // речь после тишины, без изменений
        // STOP отменён новым START: INIT не повторяется, пре-ролла тоже нет
        core.onAudioStop(SPEECH)
        timers.advance(1000)
        core.onAudioStart(SPEECH)
        core.onAudioData(SPEECH, speech, 2)
        assertEquals(tts.size + 1, link.audio.count { it.chan == 4 })
        // после настоящего TTS_STOP следующий INIT снова с пре-роллом
        core.onAudioStop(SPEECH)
        timers.advance(1500)
        val before = link.audio.size
        core.onAudioData(SPEECH, speech, 3)
        assertEquals(listOf(0x40001) + List(5) { 0x40003 }, link.audio.drop(before).map { it.type })
    }

    @Test
    fun ttsWithoutVwFlagHasNoPreroll() {
        core.onHuInfo("", "")
        core.onHuStatistic("20622116")                                   // Desay: другая ГУ
        core.onCarlifeStart()
        core.onAudioData(SPEECH, pcm(640), 1)
        assertEquals(listOf(0x40001, 0x40003), link.audio.map { it.type })
    }

    @Test
    fun ttsPrerollSettingSendsZerosOnAnyHuAndAutoSkipsNonVw() {
        core.ttsPrerollProvider = { TtsPreroll.MS100 }
        core.onHuStatistic("20622116")                                   // не VW
        core.onCarlifeStart()
        core.onAudioData(SPEECH, pcm(640), 1)
        val tts = link.audio.filter { it.chan == 4 }
        assertEquals(listOf(0x40001, 0x40003, 0x40003), tts.map { it.type })
        assertEquals(3200, tts[1].payload.size)                          // 100 мс 16 кГц моно, одним куском (< 4096)
        assertTrue(tts[1].payload.all { it == 0.toByte() })
        assertEquals(1, logs.count { it.contains("пре-ролл 100 мс тишины (3200 Б)") })
        // Авто на не-VW: пре-ролла нет
        val link2 = FakeLink()
        val c2 = AaBridgeCore({ _, _ -> }, audioSchedule = timers::schedule).also { it.attach(link2) }
        c2.ttsPrerollProvider = { TtsPreroll.AUTO }
        c2.onCarlifeStart()
        c2.onAudioData(SPEECH, pcm(640), 1)
        assertEquals(listOf(0x40001, 0x40003), link2.audio.map { it.type })
    }

    @Test
    fun ttsPrerollOffSkipsPrerollOnVw() {
        core.ttsPrerollProvider = { TtsPreroll.MS0 }
        core.onHuStatistic("20082122")
        core.onCarlifeStart()
        core.onAudioData(SPEECH, pcm(640), 1)
        assertEquals(listOf(0x40001, 0x40003), link.audio.map { it.type })
    }

    @Test
    fun voiceChunkAutoOnDelphiSplitsVrSpeechIntoKib() {
        core.onHuStatistic("20082114")
        core.micModeProvider = { MicMode.CAR }
        core.onCarlifeStart()
        core.onVoiceSession(1)
        val s = pcm(2048, 3)
        core.onAudioData(SPEECH, s, 1)
        val data = link.audio.filter { it.type == 0x50003 }
        assertEquals(listOf(1024, 1024), data.map { it.payload.size })
        assertArrayEquals(s, data.flatMap { it.payload.toList() }.toByteArray())
        assertEquals(1, logs.count { it.contains("BRIDGE голос: пакеты по 1024 Б (авто ГУ)") })
    }

    @Test
    fun voiceChunkSettingSplitsTtsOnNonDelphi() {
        core.voiceChunkProvider = { VoiceChunk.B512 }
        core.onCarlifeStart()
        val s = pcm(2048, 4)
        core.onAudioData(SPEECH, s, 1)
        assertEquals(0x40001, link.audio[0].type)
        val data = link.audio.drop(1)
        assertEquals(List(4) { 0x40003 }, data.map { it.type })
        assertEquals(List(4) { 512 }, data.map { it.payload.size })
        assertArrayEquals(s, data.flatMap { it.payload.toList() }.toByteArray())
        assertEquals(1, logs.count { it.contains("BRIDGE голос: пакеты по 512 Б (настройка)") })
    }

    @Test
    fun voiceChunkAutoOnOtherHuKeepsAaPacketWhole() {
        core.onCarlifeStart()
        core.onAudioData(SPEECH, pcm(2048), 1)
        assertEquals(listOf(0x40001, 0x40003), link.audio.map { it.type })
        assertEquals(2048, link.audio[1].payload.size)
        assertEquals(0, logs.count { it.contains("BRIDGE голос") })
    }

    @Test
    fun voiceChunkSizesPrerollZerosWhenSet() {
        core.voiceChunkProvider = { VoiceChunk.B1024 }
        core.onHuStatistic("20082122")                                   // VW CNS3, Авто пре-ролл 400 мс = 12800 Б
        core.onCarlifeStart()
        core.onAudioData(SPEECH, pcm(640), 1)
        val pre = link.audio.filter { it.chan == 4 }.drop(1).dropLast(1)
        assertEquals(List(12) { 1024 } + 512, pre.map { it.payload.size })
    }

    @Test
    fun ttsStartStopStartWithinOneSecondGivesOneInitAndNoStopBetween() {
        core.onCarlifeStart()
        core.onAudioStart(SPEECH)
        core.onAudioData(SPEECH, pcm(640), 1)
        core.onAudioStop(SPEECH)
        timers.advance(1000)
        core.onAudioStart(SPEECH)                                        // SPEECH START отменяет отложенный STOP
        core.onAudioData(SPEECH, pcm(640), 2)
        timers.advance(5000)
        assertEquals(listOf(0x40001, 0x40003, 0x40003), link.audio.map { it.type })
        // данные ch4 тоже отменяют таймер
        core.onAudioStop(SPEECH)
        timers.advance(1400)
        core.onAudioData(SPEECH, pcm(640), 3)
        timers.advance(5000)
        assertEquals(0, link.audio.count { it.type == 0x40002 })
        // и настоящий STOP наступает ровно через 1500 мс
        core.onAudioStop(SPEECH)
        timers.advance(1499)
        assertEquals(0, link.audio.count { it.type == 0x40002 })
        timers.advance(1)
        assertEquals(1, link.audio.count { it.type == 0x40002 })
    }

    @Test
    fun stopAllAudioSendsTtsStopImmediatelyAndCancelsTimer() {
        core.onCarlifeStart()
        core.onAudioData(SPEECH, pcm(640), 1)
        core.onAudioStop(SPEECH)
        core.onAaEnded(established = true)
        assertEquals(1, link.audio.count { it.type == 0x40002 })
        timers.advance(5000)
        assertEquals(1, link.audio.count { it.type == 0x40002 })         // таймер отменён: второго STOP нет
    }

    @Test
    fun mediaStopDuringTtsWaitsForTtsStopPlus300() {
        core.onCarlifeStart()
        core.onAudioData(MEDIA, pcm(100), 1)
        core.onAudioData(SPEECH, pcm(100), 2)
        core.onAudioStop(MEDIA)                                          // PAUSE откладывается
        assertEquals(0, link.audio.count { it.type == 0x30003 })
        core.onAudioStop(SPEECH)
        timers.advance(1500)                                             // фактический TTS_STOP
        assertEquals(1, link.audio.count { it.type == 0x40002 })
        timers.advance(299)
        assertEquals(0, link.audio.count { it.type == 0x30003 })
        timers.advance(1)
        assertEquals(
            listOf("A3:0x30001", "M3=1", "A3:0x30006", "M2=1", "A4:0x40001", "A4:0x40003", "A4:0x40002", "A3:0x30003", "M3=0"),
            link.events.toList()
        )
    }

    @Test
    fun mediaDataIsDroppedWhileTtsBusyAndMediaNotInitedThenReinitsAfterRelease() {
        core.onCarlifeStart()
        core.onAudioData(MEDIA, pcm(100), 1)
        core.onAudioStop(MEDIA)                                          // PAUSE сразу: TTS не идёт
        core.onAudioData(SPEECH, pcm(100), 2)
        for (i in 0 until 1001) core.onAudioData(MEDIA, pcm(100), 10L + i)   // MEDIA не инициализирован, TTS занят
        assertEquals(listOf(0x30001, 0x30006, 0x30003, 0x40001, 0x40003), link.audio.map { it.type })
        assertEquals(3, logs.count { it.contains("MEDIA данные отброшены") })   // #1, #500, #1000
        core.onAudioStop(SPEECH)
        timers.advance(1500 + 299)
        core.onAudioData(MEDIA, pcm(100), 3)                             // ещё в окне +300
        assertEquals(1, link.audio.count { it.type == 0x30001 })         // повторного INIT пока нет
        timers.advance(1)
        core.onAudioData(MEDIA, pcm(100), 4)
        assertEquals(listOf(0x40002, 0x30001, 0x30006), link.audio.takeLast(3).map { it.type })
    }

    @Test
    fun mediaDataKeepsFlowingWhenInitedAndTtsPlays() {
        core.onCarlifeStart()
        core.onAudioData(MEDIA, pcm(100), 1)
        core.onAudioData(SPEECH, pcm(100), 2)
        core.onAudioData(MEDIA, pcm(100), 3)                             // ГУ сам дакает
        assertEquals(listOf(0x30001, 0x30006, 0x40001, 0x40003, 0x30006), link.audio.map { it.type })
    }

    @Test
    fun vwCns2DelphiRoutesAssistantSpeechToVrDuringVoiceSession() {
        core.onHuStatistic("20082114")                                   // h425: ответ ассистента в TTS не слышно
        core.micModeProvider = { MicMode.CAR }
        core.onCarlifeStart()
        core.onVoiceSession(1)
        val s = pcm(2048, 3)
        core.onAudioStart(SPEECH)
        core.onAudioData(SPEECH, s, 1)
        core.onAudioData(SPEECH, s, 2)
        core.onAudioStop(SPEECH)
        val vr = link.audio.filter { it.chan == 5 }
        assertEquals(listOf(0x50002, 0x50003, 0x50003, 0x50003, 0x50003, 0x50004), vr.map { it.type })
        assertEquals("08807d10011810", hexs(vr[0].payload))             // {16000, 1, 16}
        assertArrayEquals(s.copyOfRange(0, 1024), vr[1].payload)        // Авто на Delphi: пакеты по 1024 Б
        assertArrayEquals(s.copyOfRange(1024, 2048), vr[2].payload)
        assertTrue(link.audio.none { it.chan == 4 })
        assertTrue("VR=0 не раньше выхода из голоса", "M4=0" !in link.events)
        core.onVoiceSession(2)
        timers.advance(1000)
        assertTrue("после голоса и VR STOP - снова VR=0 (громкость)", "M4=0" in link.events)
    }

    @Test
    fun navChannelVrSendsSpeechToVrWithoutNaviAndTtsInit() {
        core.navChannelProvider = { NavChannel.VR }
        core.ttsPrerollProvider = { TtsPreroll.MS0 }                     // пре-ролл VR - в navVrPrerollSilenceBeforeSpeech
        core.onCarlifeStart()
        val s = pcm(2048, 3)
        core.onAudioStart(SPEECH)
        core.onAudioData(SPEECH, s, 1)
        core.onAudioData(SPEECH, s, 2)
        assertEquals(listOf("A5:0x50002", "A5:0x50003", "A5:0x50003"), link.events.toList())   // ни NAVI=1, ни VR=1, ни TTS INIT
        assertEquals("08807d10011810", hexs(link.audio[0].payload))      // {16000, 1, 16}
        assertArrayEquals(s, link.audio[1].payload)                      // не-Delphi: пакет AA целиком
        assertEquals(1, logs.count { it.contains("BRIDGE h1318: подсказка ch${SPEECH} -> CarLife VR INIT 16000Гц 1к 16бит") })
    }

    @Test
    fun navVrPrerollSilenceBeforeSpeech() {
        // ADR 0078, Vezel 30.11: без тишины после VR_INIT ГУ съедала начало подсказки. Авто = 400 мс нулей перед речью.
        core.navChannelProvider = { NavChannel.VR }
        core.onCarlifeStart()
        val s = pcm(2048, 3)
        core.onAudioData(SPEECH, s, 1)
        val data = link.audio.drop(1)
        assertEquals(0x50002, link.audio[0].type)
        val zeros = data.dropLast(1)
        assertEquals(400 * 32, zeros.sumOf { it.payload.size })        // 16 кГц моно 16 бит = 32 Б/мс
        assertTrue(zeros.all { p -> p.type == 0x50003 && p.payload.all { it == 0.toByte() } })
        assertArrayEquals(s, data.last().payload)
        core.onAudioData(SPEECH, s, 2)                                  // внутри фразы тишину не повторяем
        assertArrayEquals(s, link.audio.last().payload)
        assertEquals(data.size + 2, link.audio.size)
    }

    @Test
    fun navChannelVrStopIsDebouncedThenVrStopAndVrOff() {
        core.navChannelProvider = { NavChannel.VR }
        core.ttsPrerollProvider = { TtsPreroll.MS0 }                     // пре-ролл VR - в navVrPrerollSilenceBeforeSpeech
        core.onCarlifeStart()
        core.onAudioStart(SPEECH)
        core.onAudioData(SPEECH, pcm(640), 1)
        core.onAudioStop(SPEECH)
        timers.advance(1499)
        assertTrue(link.audio.none { it.type == 0x50004 })
        timers.advance(1)
        assertEquals(listOf("A5:0x50002", "A5:0x50003", "A5:0x50004", "M4=0"), link.events.toList())
        assertEquals(1, logs.count { it == "BRIDGE h1318: подсказка VR STOP" })
        timers.advance(5000)
        assertEquals(1, link.audio.count { it.type == 0x50004 })
        // следующая подсказка открывает поток заново
        core.onAudioData(SPEECH, pcm(640), 2)
        assertEquals(2, link.audio.count { it.type == 0x50002 })
    }

    @Test
    fun navChannelVrStartAndDataInsideDelayCancelStopWithoutSecondInit() {
        core.navChannelProvider = { NavChannel.VR }
        core.ttsPrerollProvider = { TtsPreroll.MS0 }                     // пре-ролл VR - в navVrPrerollSilenceBeforeSpeech
        core.onCarlifeStart()
        core.onAudioStart(SPEECH)
        core.onAudioData(SPEECH, pcm(640), 1)
        core.onAudioStop(SPEECH)
        timers.advance(1000)
        core.onAudioStart(SPEECH)                                        // SPEECH START отменяет отложенный STOP
        core.onAudioData(SPEECH, pcm(640), 2)
        timers.advance(5000)
        assertEquals(listOf(0x50002, 0x50003, 0x50003), link.audio.map { it.type })
        // данные тоже отменяют таймер
        core.onAudioStop(SPEECH)
        timers.advance(1400)
        core.onAudioData(SPEECH, pcm(640), 3)
        timers.advance(5000)
        assertEquals(0, link.audio.count { it.type == 0x50004 })
        assertEquals(1, link.audio.count { it.type == 0x50002 })
        assertTrue("M4=0" !in link.events)
        // а настоящий STOP наступает ровно через 1500 мс
        core.onAudioStop(SPEECH)
        timers.advance(1500)
        assertEquals(1, link.audio.count { it.type == 0x50004 })
        assertTrue("M4=0" in link.events)
    }

    @Test
    fun navChannelVrSendsVrOffOnAnyHuAndNeverTouchesNaviOrTtsChannel() {
        core.navChannelProvider = { NavChannel.VR }
        core.onHuStatistic("20622116")                                   // не Delphi
        core.onCarlifeStart()
        core.onAudioData(SPEECH, pcm(640), 1)
        core.onAudioStop(SPEECH)
        timers.advance(1500)
        assertTrue(link.audio.none { it.chan == 4 })
        assertTrue(link.modules.none { it.first == 2 })                  // ни NAVI=1, ни NAVI=0
        assertEquals(listOf(4 to 0), link.modules.toList())              // только VR=0 после подсказки
    }

    @Test
    fun navChannelTtsKeepsOldBehaviour() {
        core.navChannelProvider = { NavChannel.TTS }
        core.onCarlifeStart()
        core.onAudioStart(SPEECH)
        core.onAudioData(SPEECH, pcm(640), 1)
        core.onAudioStop(SPEECH)
        timers.advance(1500)
        assertEquals(listOf("M2=1", "A4:0x40001", "A4:0x40003", "A4:0x40002"), link.events.toList())
    }

    @Test
    fun navChannelMixInAaProjectionBehavesLikeTts() {
        core.navChannelProvider = { NavChannel.MIX }
        core.onCarlifeStart()
        core.onAudioStart(SPEECH)
        core.onAudioData(SPEECH, pcm(640), 1)
        core.onAudioStop(SPEECH)
        timers.advance(1500)
        assertEquals(listOf("M2=1", "A4:0x40001", "A4:0x40003", "A4:0x40002"), link.events.toList())
    }

    @Test
    fun elantraNavWithoutMusicGoesToMediaAloneThenPause() {
        core.onHuStatistic("20022191")                                   // Hyundai Elantra (плата IX35): TTS не играет (ADR 0093)
        core.onCarlifeStart()
        core.onAudioStart(SPEECH)
        core.onAudioData(SPEECH, pcm(640), 1)
        assertTrue(link.audio.none { it.chan == 4 })                     // ни TTS INIT, ни данных TTS
        assertTrue(link.modules.none { it.first == 2 })                  // NAVI=1 под подсказку не поднимаем
        val media = link.audio.filter { it.type == CarlifeAudio.dataType(CarlifeAudio.CH_MEDIA) }
        assertEquals(0x30001, link.audio[0].type)                        // MEDIA INIT
        assertEquals((400 * 32 + 640) / 2 * 3 * 4, media.sumOf { it.payload.size })   // 400 мс тишины + речь, 16 кГц моно -> 48 кГц стерео
        core.onAudioStop(SPEECH)
        timers.advance(1499)
        assertEquals(0, link.audio.count { it.type == 0x30003 })
        timers.advance(1)
        assertEquals(1, link.audio.count { it.type == 0x30003 })         // MEDIA открывали только ради подсказки: PAUSE
        assertEquals("M3=0", link.events.last())
    }

    @Test
    fun elantraNavIsMixedIntoPlayingMusic() {
        core.onHuStatistic("20022191")
        core.onCarlifeStart()
        core.onAudioData(MEDIA, ByteArray(8192), 1)
        val before = link.audio.size
        core.onAudioData(SPEECH, ByteArray(640) { if (it % 2 == 0) 0 else 0x10 }, 2)   // сэмплы 0x1000
        assertEquals(before, link.audio.size)                            // речь ждёт пакета музыки
        core.onAudioData(MEDIA, ByteArray(8192), 3)
        val p = link.audio.last().payload
        assertEquals(1, link.audio.count { it.type == 0x30001 })         // второй INIT не нужен
        assertEquals(0x1000, (p[3839].toInt() shl 8) or (p[3838].toInt() and 0xFF))   // последний из 960 кадров речи (R)
        assertEquals(0, p[3840].toInt() or p[3841].toInt())              // дальше музыка как была
        assertTrue(link.audio.none { it.chan == 4 })
    }

    @Test
    fun elantraNavGoesToTtsWhileHuOnItsOwnSource() {
        core.onHuStatistic("20022191")
        core.onCarlifeStart()
        core.onAudioData(MEDIA, pcm(100), 1)
        core.onCarlifeMusicControl(0)                                    // ГУ ушла на радио: MEDIA она не играет
        link.audio.clear()
        core.onAudioData(SPEECH, pcm(640), 2)
        assertEquals(0x40001, link.audio.first { it.chan == 4 }.type)
    }

    @Test
    fun navChannelVrYieldsToDelphiVoiceSessionAndClosesOpenNavStream() {
        core.navChannelProvider = { NavChannel.VR }
        core.ttsPrerollProvider = { TtsPreroll.MS0 }                     // пре-ролл VR - в navVrPrerollSilenceBeforeSpeech
        core.onHuStatistic("20082114")
        core.micModeProvider = { MicMode.CAR }
        core.onCarlifeStart()
        core.onAudioData(SPEECH, pcm(640), 1)                            // подсказка уже открыла VR
        core.onVoiceSession(1)
        assertEquals(listOf("A5:0x50002", "A5:0x50003", "A5:0x50004"), link.events.toList())   // VR_STOP без VR=0
        core.onAudioStart(SPEECH)
        core.onAudioData(SPEECH, pcm(2048), 2)                           // ответ ассистента: прежняя ветка vrReply, свой INIT
        assertEquals(2, link.audio.count { it.type == 0x50002 })
        assertEquals(1, logs.count { it.contains("речь AA ch$SPEECH в голосовой сессии") })
        core.onAudioStop(SPEECH)                                         // vrReply: STOP сразу, без дебаунса
        assertEquals(2, link.audio.count { it.type == 0x50004 })
        timers.advance(5000)
        assertEquals(2, link.audio.count { it.type == 0x50004 })         // таймер подсказки не сработал
    }

    @Test
    fun navChannelVrReinitsMediaAfterPromptSoHuMusicComesBack() {
        // VW CNS3 23.11: на VR-подсказку ГУ гасит музыку и сама не поднимает - после подсказки MEDIA заново через INIT
        core.navChannelProvider = { NavChannel.VR }
        core.onCarlifeStart()
        core.onAudioData(MEDIA, pcm(4096), 1)
        core.onAudioData(SPEECH, pcm(640), 2)
        core.onAudioData(MEDIA, pcm(4096), 3)                            // музыка во время подсказки - тем же потоком
        assertEquals(1, link.audio.count { it.type == 0x30001 })
        core.onAudioStop(SPEECH)
        timers.advance(1500)
        core.onAudioData(MEDIA, pcm(4096), 4)
        assertEquals(2, link.audio.count { it.type == 0x30001 })
        val afterStop = link.events.toList().dropWhile { it != "A5:0x50004" }
        assertEquals(listOf("A5:0x50004", "M4=0", "A3:0x30001"), afterStop.take(3))
        assertTrue("MUSIC=1 заново", afterStop.drop(3).any { it.endsWith("=1") && it.startsWith("M") })
    }

    @Test
    fun navChannelVrSkipsAaVoiceSessionOnNonDelphiHu() {
        // лог CNS3 20082141, 21.11: сигнал «слушаю» в голосовой сессии ушёл в VR-путь, VR=0 погасил открытый микрофон
        core.navChannelProvider = { NavChannel.VR }
        core.onHuStatistic("20082141")
        core.onCarlifeStart()
        core.onVoiceSession(1)
        core.onAudioStart(SPEECH)
        core.onAudioData(SPEECH, pcm(640), 1)
        core.onAudioStop(SPEECH)
        timers.advance(5000)
        assertTrue("в голосовой сессии VR-путь подсказок не открывается", link.audio.none { it.chan == 5 })
        assertTrue("VR=0 подсказка не шлёт", (4 to 0) !in link.modules)
        assertTrue(logs.none { it.contains("BRIDGE h1318: подсказка") })
    }

    @Test
    fun navChannelVrDoesNotSendVrOffWhileLauncherVoicePanelIsOpen() {
        core.navChannelProvider = { NavChannel.VR }
        core.ttsPrerollProvider = { TtsPreroll.MS0 }                     // пре-ролл VR - в navVrPrerollSilenceBeforeSpeech
        core.onCarlifeStart()
        core.desktopVoiceStatus(true)                                    // панель Алисы открыта: VR=1
        core.onAudioStart(SPEECH)
        core.onAudioData(SPEECH, pcm(640), 1)                            // подсказка при открытой панели: данные идут в VR как обычно
        core.onAudioStop(SPEECH)
        timers.advance(1500)
        assertEquals(listOf("M4=1", "A5:0x50002", "A5:0x50003", "A5:0x50004"), link.events.toList())   // VR_STOP есть, VR=0 нет
        assertTrue(logs.any { it.contains("VR=0 после подсказки не шлю: панель Алисы открыта") })
        core.desktopVoiceStatus(false)                                   // VR=0 отправит закрытие панели
        assertEquals(listOf(4 to 1, 4 to 0), link.modules.toList())
        // панель закрыта - следующая подсказка снова снимает VR=0 сама
        core.onAudioStart(SPEECH)
        core.onAudioData(SPEECH, pcm(640), 2)
        core.onAudioStop(SPEECH)
        timers.advance(1500)
        assertEquals(listOf(4 to 1, 4 to 0, 4 to 0), link.modules.toList())
    }

    @Test
    fun desktopCoreSpeechViaNavChannelVrGoesToVrNotTts() {
        core.micModeProvider = { MicMode.CAR }                           // как у desktop-core в BridgeService.createDesktopHost
        core.phoneMic = null
        core.desktopInputEnabled = true
        core.navChannelProvider = { NavChannel.VR }
        core.ttsPrerollProvider = { TtsPreroll.MS0 }                     // пре-ролл VR - в navVrPrerollSilenceBeforeSpeech
        core.voiceChunkProvider = { VoiceChunk.DEFAULT }
        core.onCarlifeStart()
        val s = pcm(640, 5)                                              // 20 мс моно 16 кГц, как отдаёт NavPcmDownmix
        core.onAudioStart(SPEECH)
        core.onAudioData(SPEECH, s, 1)
        core.onAudioData(SPEECH, s, 2)
        core.onAudioStop(SPEECH)
        timers.advance(1500)
        assertEquals(listOf("A5:0x50002", "A5:0x50003", "A5:0x50003", "A5:0x50004", "M4=0"), link.events.toList())
        assertTrue(link.audio.none { it.chan == 4 })                     // TTS не трогали
        assertTrue(link.modules.none { it.first == 2 })                  // и NAVI тоже
        assertArrayEquals(s, link.audio[1].payload)
    }

    @Test
    fun vwCns2DelphiDelaysFirstTtsInitAfterNaviAndKeepsSpeech() {
        val l = FakeLink()
        val c = AaBridgeCore({ m, _ -> logs.add(m) }, clockMs = { timers.now }, audioSchedule = timers::schedule).also { it.attach(l) }
        c.ttsPrerollProvider = { TtsPreroll.MS0 }
        c.onHuStatistic("20082114")                                      // h425: первая подсказка сессии молчит
        c.onCarlifeStart()
        val a = pcm(2048, 1)
        val b = pcm(2048, 2)
        c.onAudioStart(SPEECH)
        c.onAudioData(SPEECH, a, 1)
        timers.advance(100)
        c.onAudioData(SPEECH, b, 2)
        assertTrue(l.audio.none { it.chan == 4 })                          // NAVI=1 ушёл, INIT ещё нет: речь копится
        assertTrue("M2=1" in l.events)
        timers.advance(200)
        val tts = l.audio.filter { it.chan == 4 }
        assertEquals(0x40001, tts[0].type)
        assertArrayEquals(a + b, tts.drop(1).flatMap { it.payload.toList() }.toByteArray())
        // следующая фраза: NAVI=1 давно держится - без задержки
        c.onAudioStop(SPEECH)
        timers.advance(1500)
        val before = l.audio.size
        c.onAudioData(SPEECH, a, 3)
        assertEquals(0x40001, l.audio[before].type)
    }

    @Test
    fun vwCns2DelphiShortPhraseStoppedWhileWaitingForInitStillPlays() {
        val l = FakeLink()
        val c = AaBridgeCore({ m, _ -> logs.add(m) }, clockMs = { timers.now }, audioSchedule = timers::schedule).also { it.attach(l) }
        c.ttsPrerollProvider = { TtsPreroll.MS0 }
        c.onHuStatistic("20082114")
        c.onCarlifeStart()
        c.onAudioStart(SPEECH)
        c.onAudioData(SPEECH, pcm(2048), 1)
        c.onAudioStop(SPEECH)
        timers.advance(300)
        assertEquals(listOf(0x40001, 0x40003, 0x40003), l.audio.filter { it.chan == 4 }.map { it.type })  // Авто на Delphi: по 1024 Б
        timers.advance(1500)
        assertEquals(0x40002, l.audio.last { it.chan == 4 }.type)        // STOP после выдачи, с обычной отсрочкой
    }

    @Test
    fun speechInVoiceSessionStaysOnTtsWithoutDelphiOrWithPhoneMic() {
        core.onCarlifeStart()
        core.onVoiceSession(1)
        core.onAudioData(SPEECH, pcm(2048), 1)
        assertTrue(link.audio.none { it.chan == 5 })
        assertEquals(0x40001, link.audio.first { it.chan == 4 }.type)

        val l2 = FakeLink()
        val c2 = AaBridgeCore({ l, _ -> logs.add(l) }, audioSchedule = timers::schedule).also { it.attach(l2) }
        c2.onHuStatistic("20082114")
        c2.micModeProvider = { MicMode.PHONE }
        c2.onCarlifeStart()
        c2.onVoiceSession(1)
        c2.onAudioData(SPEECH, pcm(2048), 1)
        assertTrue(l2.audio.none { it.chan == 5 })
    }

    @Test
    fun voiceKeyDoubleFromHuIsDebounced() {
        var now = 1_000L
        val c = AaBridgeCore({ l, _ -> logs.add(l) }, clockMs = { now })
        val peer = FakePeer()
        c.peer = peer
        c.onCarlifeHardKey(0x21)                                         // h425: Delphi шлёт VR_START дважды за 1-2 мс
        now += 2
        c.onCarlifeHardKey(0x21)
        assertEquals(listOf(AaBridgeCore.KEYCODE_SEARCH), peer.keys.toList())
        now += 600
        c.onCarlifeHardKey(0x21)
        assertEquals(listOf(AaBridgeCore.KEYCODE_SEARCH, AaBridgeCore.KEYCODE_SEARCH), peer.keys.toList())
    }

    @Test
    fun desktopVoiceKeyGoesToPhoneAssistantNotShadowAa() {
        var now = 1_000L
        val c = AaBridgeCore({ l, _ -> logs.add(l) }, clockMs = { now })
        val peer = FakePeer()
        c.peer = peer                                                    // теневая AA рабочего стола
        var launched = 0
        c.phoneAssistant = { launched++ }
        c.onCarlifeVoiceKey()                                            // MODULE_CONTROL VR=1 (Vezel)
        now += 2
        c.onCarlifeVoiceKey()                                            // дребезг глотаем
        assertEquals(1, launched)
        now += 600
        c.onCarlifeHardKey(0x21)                                         // VR_START с руля
        assertEquals(2, launched)
        assertTrue(peer.keys.isEmpty())
        c.peer = null
        now += 600
        c.onCarlifeVoiceKey()                                            // без AA тоже работает
        assertEquals(3, launched)
        c.phoneAssistant = null                                          // режим AA: снова KEYCODE_SEARCH
        c.peer = peer
        now += 600
        c.onCarlifeVoiceKey()
        assertEquals(listOf(AaBridgeCore.KEYCODE_SEARCH), peer.keys.toList())
    }

    @Test
    fun voiceStartPausesMediaStopsForwardingAndBurstExitsOnce() {
        core.onCarlifeStart()
        core.onAudioData(MEDIA, pcm(100), 1)
        core.onVoiceSession(1)
        assertEquals(listOf("A3:0x30001", "M3=1", "A3:0x30006", "A3:0x30003", "M3=0"), link.events.toList())
        core.onAudioData(MEDIA, pcm(100), 2)                             // идёт голос: MEDIA_DATA не пересылаем
        assertEquals(3, link.audio.size)
        // пачка 2/2/1/2/2: выход один, через 500 мс после последней двойки
        core.onVoiceSession(2)
        timers.advance(200)
        core.onVoiceSession(2)
        timers.advance(200)
        core.onVoiceSession(1)                                           // выход отменён
        timers.advance(1000)
        core.onAudioData(MEDIA, pcm(100), 3)
        assertEquals(3, link.audio.size)                                 // голос всё ещё идёт
        core.onVoiceSession(2)
        timers.advance(100)
        core.onVoiceSession(2)
        timers.advance(399)
        core.onAudioData(MEDIA, pcm(100), 4)
        assertEquals(3, link.audio.size)
        timers.advance(1)
        assertEquals(1, logs.count { it.contains("голосовая сессия: выход, ") })
        core.onAudioData(MEDIA, pcm(100), 5)                             // после выхода: INIT на первых данных
        assertEquals(listOf(0x30001, 0x30006, 0x30003, 0x30001, 0x30006), link.audio.map { it.type })
        timers.advance(5000)
        assertEquals(1, logs.count { it.contains("голосовая сессия: выход, ") })
    }

    @Test
    fun voicePauseWaitsForTtsSerialization() {
        core.onCarlifeStart()
        core.onAudioData(MEDIA, pcm(100), 1)
        core.onAudioData(SPEECH, pcm(100), 2)
        core.onVoiceSession(1)
        assertEquals(0, link.audio.count { it.type == 0x30003 })
        core.onAudioStop(SPEECH)
        timers.advance(1799)
        assertEquals(0, link.audio.count { it.type == 0x30003 })
        timers.advance(1)
        assertEquals(1, link.audio.count { it.type == 0x30003 })
    }

    @Test
    fun ttsFirstPacketsLogPeakAndRms() {
        core.onCarlifeStart()
        val pcm = ByteArray(8)                                           // сэмплы 0, 1000, -2000, 0
        pcm[2] = (1000 and 0xFF).toByte(); pcm[3] = (1000 shr 8).toByte()
        pcm[4] = ((-2000) and 0xFF).toByte(); pcm[5] = ((-2000) shr 8).toByte()
        for (i in 1..5) core.onAudioData(SPEECH, pcm, i.toLong())
        val diag = logs.filter { it.contains("BRIDGE TTS пакет") }
        assertEquals(3, diag.size)
        assertTrue(diag[0].contains("peak=2000") && diag[0].contains("rms=1118"))
        core.onAudioData(SPEECH, ByteArray(8), 6L)
        assertEquals(3, logs.count { it.contains("BRIDGE TTS пакет") })
        // новая TTS-сессия: снова три пакета, нули помечены
        core.onAudioStop(SPEECH)
        timers.advance(1500)
        for (i in 1..4) core.onAudioData(SPEECH, ByteArray(8), i.toLong())
        val diag2 = logs.filter { it.contains("BRIDGE TTS пакет") }.drop(3)
        assertEquals(3, diag2.size)
        assertTrue(diag2.all { it.contains("peak=0") && it.contains("ВСЕ НУЛИ") })
    }

    @Test
    fun mediaInitedFlagFollowsInitAndPause() {
        core.onCarlifeStart()
        assertFalse(core.isMediaInited)
        core.onAudioData(MEDIA, pcm(100), 1)
        assertTrue(core.isMediaInited)
        core.onAudioStop(MEDIA)
        assertFalse(core.isMediaInited)
    }
}

/** AA-сессия моста против скриптового телефона по loopback: видео -> CarLife-ссылка, тачи CarLife -> телефон. */
class AaBridgeIntegrationTest {
    @Test
    fun aaVideoReachesCarlifeAndCarlifeTouchReachesPhoneThenPlaceholderOnEnd() {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val link = FakeLink()
        val logs = CopyOnWriteArrayList<String>()
        val core = AaBridgeCore({ l, _ -> logs.add(l) }).also { it.attach(link) }
        core.onCarlifeStart()
        val sessionRef = AtomicReference<AapSession>()
        val sessionCreated = CountDownLatch(1)
        val creds = AapCerts.load(TestAssets.opener, "jvc")
        val connector = AaConnector(
            core, creds, { l, _ -> logs.add(l) },
            options = { AapOptions(port = server.localPort, preVideoTimeoutMs = 10_000) },
            retryMs = 200,
            sessionFactory = { sink, o, lg, end ->
                AapSession(creds, sink, o, lg, onEnd = end).also {
                    if (sessionRef.compareAndSet(null, it)) sessionCreated.countDown()
                }
            },
        )
        connector.start()
        val sock = server.accept()
        assertTrue(sessionCreated.await(5, TimeUnit.SECONDS))
        val phone = FakePhone(sock, "jvc", false, "hu_bye", externalTouch = true)
        phone.session = sessionRef.get()
        phone.start()
        // ждём, пока видео дойдёт до CarLife-ссылки
        val t0 = System.currentTimeMillis()
        while (link.sent.size < 2 && System.currentTimeMillis() - t0 < 20_000) Thread.sleep(20)
        assertEquals("видео не дошло: " + logs.joinToString("\n"), 2, link.sent.size)
        assertArrayEquals(FakePhone.SPS_PPS + FakePhone.IDR, link.sent[0])           // SPS+PPS+IDR склеены
        assertEquals(listOf(7, 8, 5), AnnexB.nalTypes(link.sent[0]))
        assertArrayEquals(FakePhone.SMALL, link.sent[1])
        assertEquals(1, link.hides)
        // тачи ГУ -> AA-телефон
        core.onCarlifeTouch(0, 40, 675)
        core.onCarlifeTouch(1, 40, 675)
        // телефон после двух тачей сам завершает сессию (requestStop -> ByeBye)
        phone.join(20_000)
        assertEquals(null, phone.error)
        assertEquals(listOf(Triple(0, 40, 675), Triple(1, 40, 675)), phone.touches.toList())
        assertTrue(phone.touchTs.all { it > 0 })
        // AA закончилась: заглушка с текстом, USB (link) не закрывается
        val t1 = System.currentTimeMillis()
        while (link.texts.last() != AaBridgeCore.TEXT_AA_LOST && System.currentTimeMillis() - t1 < 10_000) Thread.sleep(20)
        assertEquals(AaBridgeCore.TEXT_AA_LOST, link.texts.last())
        // сервер пропал: connection refused, коннектор повторяет подключение
        server.close()
        val a0 = connector.attempts
        val t2 = System.currentTimeMillis()
        while (connector.attempts < a0 + 3 && System.currentTimeMillis() - t2 < 10_000) Thread.sleep(20)
        assertTrue("повторов подключения нет: ${connector.attempts} (было $a0)", connector.attempts >= a0 + 3)
        assertEquals("после отказов текст остаётся", AaBridgeCore.TEXT_AA_LOST, link.texts.last())
        val stopped = CountDownLatch(1)
        connector.stop { stopped.countDown() }
        assertTrue("коннектор не остановился", stopped.await(10, TimeUnit.SECONDS))
        assertFalse(logs.isEmpty())
    }

    @Test
    fun refusedConnectionRetriesAndShowsStartServerText() {
        val port = ServerSocket(0).use { it.localPort }        // порт свободен: connection refused
        val link = FakeLink()
        val logs = CopyOnWriteArrayList<String>()
        val core = AaBridgeCore({ l, _ -> logs.add(l) }).also { it.attach(link) }
        val creds = AapCerts.load(TestAssets.opener, "jvc")
        // свой счётчик: общий AaState.serverFailures помнит «сервер работал» из соседних тестов
        val connector = AaConnector(core, creds, { l, _ -> logs.add(l) }, options = { AapOptions(port = port) }, retryMs = 100, failures = ServerFailures())
        connector.start()
        val t0 = System.currentTimeMillis()
        while (connector.attempts < 4 && System.currentTimeMillis() - t0 < 10_000) Thread.sleep(20)
        assertTrue(connector.attempts >= 4)
        // сервер в этом процессе ещё не работал: после первого отказа сразу просим включить
        assertEquals(listOf(AaBridgeCore.TEXT_CONNECTING, AaBridgeCore.TEXT_START_SERVER), link.texts.toList())
        assertEquals(AaBridgeCore.Source.PLACEHOLDER, core.activeSource)
        assertEquals("в логе одна запись про недоступность", 1, logs.count { it.contains("BRIDGE сервер ГУ Android Auto недоступен") })
        val stopped = CountDownLatch(1)
        connector.stop { stopped.countDown() }
        assertTrue(stopped.await(10, TimeUnit.SECONDS))
    }

    @Test
    fun fullAudioSinksAreAnnouncedAndPcmReachesCarlifeChannels() {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val link = FakeLink()
        val logs = CopyOnWriteArrayList<String>()
        val core = AaBridgeCore({ l, _ -> logs.add(l) }).also { it.attach(link) }
        core.onCarlifeStart()
        val sessionRef = AtomicReference<AapSession>()
        val created = CountDownLatch(1)
        val creds = AapCerts.load(TestAssets.opener, "jvc")
        val connector = AaConnector(
            core, creds, { l, _ -> logs.add(l) },
            options = { AapOptions(port = server.localPort, sdProvider = { AapSdOptions(fullAudio = core.audioViaUsb) }) },
            retryMs = 200,
            sessionFactory = { sink, o, lg, end ->
                AapSession(creds, sink, o, lg, onEnd = end).also { if (sessionRef.compareAndSet(null, it)) created.countDown() }
            },
        )
        connector.start()
        val sock = server.accept()
        assertTrue(created.await(5, TimeUnit.SECONDS))
        val phone = FakePhone(sock, "jvc", false, "hu_bye", externalTouch = true, fullAudio = true)
        phone.session = sessionRef.get()
        phone.start()
        val t0 = System.currentTimeMillis()
        while (link.audio.size < 4 && System.currentTimeMillis() - t0 < 20_000) Thread.sleep(20)
        // телефон ждёт два тача, потом сам завершает сессию
        core.onCarlifeTouch(0, 1, 1)
        core.onCarlifeTouch(1, 1, 1)
        phone.join(20_000)
        assertEquals("ошибка телефона (SDR с аудио / ack): ${phone.error}\n" + logs.joinToString("\n"), null, phone.error)
        // порядок как у телефона: MEDIA init+data, SPEECH init+data, MEDIA stop (-> CarLife PAUSE, TTS идёт: пауза ждёт); SYSTEM (ch5) не пересылается
        val seq = link.audio.map { it.chan to it.type }
        assertEquals(listOf(3 to 0x30001, 3 to 0x30006, 4 to 0x40001, 4 to 0x40003), seq.take(4))
        val t1 = System.currentTimeMillis()
        while (link.audio.size < 6 && System.currentTimeMillis() - t1 < 10_000) Thread.sleep(20)     // конец AA: stopAllAudio -> MEDIA_STOP + TTS_STOP
        assertEquals(setOf(3 to 0x30002, 4 to 0x40002), link.audio.drop(4).take(2).map { it.chan to it.type }.toSet())
        assertEquals(3840, link.audio[1].payload.size)
        assertEquals(640, link.audio[3].payload.size)
        assertEquals("0880f70210021810", link.audio[0].payload.joinToString("") { "%02x".format(it) })
        val stopped = CountDownLatch(1)
        server.close()
        connector.stop { stopped.countDown() }
        assertTrue(stopped.await(15, TimeUnit.SECONDS))
    }
}
