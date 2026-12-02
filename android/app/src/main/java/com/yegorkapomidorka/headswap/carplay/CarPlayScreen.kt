package com.yegorkapomidorka.headswap.carplay

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Bundle
import android.os.DeadObjectException
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.yegorkapomidorka.headswap.aa.AaTranscoder
import com.yegorkapomidorka.headswap.aa.DesktopGeometryPolicy
import com.yegorkapomidorka.headswap.aa.DesktopVideoQuality
import com.yegorkapomidorka.headswap.aa.TranscodeOutput
import com.yegorkapomidorka.headswap.dex.DelegatedDesktopAccess
import com.yegorkapomidorka.headswap.dex.DelegatedDesktopService
import com.yegorkapomidorka.headswap.dex.DelegatedInputGateway
import com.yegorkapomidorka.headswap.dex.DexPrefs
import com.yegorkapomidorka.headswap.dex.DexState
import com.yegorkapomidorka.headswap.dex.IDexUserService
import com.yegorkapomidorka.headswap.embed.EmbeddedSessionRegistry
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Экран для CarPlay: виртуальный дисплей рабочего стола (тот же, что в режиме Desktop) -> один H.264-энкодер -> [ScreenSink].
 * Свой лаунчер на дисплее работает без AaBridgeCore: ему нужны DexState.displayId и EmbeddedSessionRegistry.
 * Порядок остановки как у DelegatedDexConnector: закрыть вход -> remote.stop() -> энкодер -> unbind; Surface энкодера
 * нельзя освобождать, пока в него пишет виртуальный дисплей. Нельзя запускать одновременно с режимом Desktop (общий activeGateway).
 */
class CarPlayScreen private constructor(
    private val context: Context,
    private val spec: ScreenSpec,
    private val sink: ScreenSink,
    private val log: (String) -> Unit,
    private val onEnded: (String) -> Unit,
) : ScreenHandle {
    private val main = Handler(Looper.getMainLooper())
    private val gateway = DelegatedInputGateway(context)
    private val bindAction = DelegatedDesktopService.BIND_ACTION_PREFIX + UUID.randomUUID()
    private val connected = CountDownLatch(1)
    private val serviceDied = CountDownLatch(1)
    private val finished = CountDownLatch(1)
    private val tornDown = AtomicBoolean()
    private val failure = AtomicReference<String?>()
    private val stateLock = Any()
    private val touchLock = Any()
    private val tracker = CarPlayTouch(spec.width, spec.height)

    // Binder-транзакции не отменяются Future.cancel(): start/stop идут по порядку через одну нить, как в коннекторе.
    private val binderCalls = Executors.newSingleThreadExecutor { r -> Thread(r, "carplay-binder").apply { isDaemon = true } }
    private val input = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue(128),
        { r -> Thread(r, "carplay-touch").apply { isDaemon = true } })
    private val watchdog = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "carplay-watch").apply { isDaemon = true } }

    @Volatile private var transcoder: AaTranscoder? = null
    @Volatile private var service: IDexUserService? = null
    @Volatile private var serviceBinder: IBinder? = null
    private var bindRequested = false // только на главной нити
    @Volatile private var gatewayBegun = false
    @Volatile private var displayId = -1
    @Volatile private var live = false
    @Volatile private var stopEncoderOnDeath = false
    @Volatile private var inputErrorLogged = false

    private val death = IBinder.DeathRecipient {
        EmbeddedSessionRegistry.producerStopped(this)
        serviceDied.countDown()
        if (stopEncoderOnDeath) transcoder?.stop()
        fail("служба рабочего стола завершилась")
    }
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            try {
                serviceBinder = binder
                binder.linkToDeath(death, 0)
                service = IDexUserService.Stub.asInterface(binder)
            } catch (e: Exception) {
                fail("не открылась служба рабочего стола: ${e.message}")
            } finally {
                connected.countDown()
            }
        }

        override fun onServiceDisconnected(name: ComponentName) = fail("служба рабочего стола отключилась")

        override fun onBindingDied(name: ComponentName) {
            connected.countDown()
            fail("служба рабочего стола умерла")
        }

        override fun onNullBinding(name: ComponentName) {
            connected.countDown()
            fail("служба рабочего стола не отдала binder")
        }
    }
    private val encoderOut = object : TranscodeOutput {
        override fun onEncoderConfig(csd: ByteArray) = deliver { sink.sendConfig(csd) }

        override fun onEncoderFrame(data: ByteArray, key: Boolean) = deliver { sink.sendFrame(data, key, 0L) }

        override fun onEncoderFrame(data: ByteArray, key: Boolean, ptsUs: Long) = deliver { sink.sendFrame(data, key, ptsUs) }

        override fun onTranscodeError(msg: String) = fail("энкодер: $msg")

        override fun onNeedAaKeyFrame() {}
    }

    private inline fun deliver(block: () -> Unit) {
        if (tornDown.get()) return
        try { block() } catch (e: Exception) { fail("отправка кадра: ${e.javaClass.simpleName}: ${e.message}") }
    }

    /** Поднимает всё; false - ничего не осталось (откат сделан). Блокирующий, не с главной нити. */
    private fun start(): Boolean {
        try {
            check(Looper.myLooper() !== Looper.getMainLooper()) { "startScreen нельзя звать с главной нити" }
            check(DelegatedDesktopAccess.isReady(context)) { "доступ с компьютера не активирован" }
            gateway.preflight()
            val encoder = AaTranscoder(spec.width, spec.height, spec.fps, DesktopVideoQuality.DEFAULT_BITRATE_BPS, encoderOut, log,
                directSurface = true, capabilityFps = spec.fps, limitedRange = false)
            transcoder = encoder
            encoder.start()
            val surface = checkNotNull(encoder.surfaceInput) { "энкодер не отдал Surface" }.surface
            watchdog.scheduleWithFixedDelay({
                if (!DelegatedDesktopAccess.isReady(context)) fail("доступ с компьютера завершён")
            }, 500, 500, TimeUnit.MILLISECONDS)
            bind()
            check(connected.await(12, TimeUnit.SECONDS)) { "служба рабочего стола не ответила за 12 с" }
            check(failure.get() == null) { failure.get()!! }
            val remote = checkNotNull(service) { "служба рабочего стола недоступна" }
            val prefs = DexPrefs(context)
            val density = prefs.desktopDensity.takeIf { it != 0 } ?: DesktopGeometryPolicy.density(spec.width, spec.height)
            val lifetime = Binder()
            synchronized(stateLock) {
                check(failure.get() == null) { "остановлено" }
                gateway.beginGeneration(generation.incrementAndGet(), lifetime)
                gatewayBegun = true
            }
            val id = bounded(25) {
                check(remote.protocolVersion() == 5) { "версия службы рабочего стола не 5" }
                remote.startDesktopSized(surface, lifetime, spec.width, spec.height, density, prefs.desktopMode)
            }
            check(id > 0) { "не создан виртуальный экран" }
            displayId = id
            synchronized(stateLock) {
                check(failure.get() == null) { "остановлено" }
                DexState.displayId = id
                EmbeddedSessionRegistry.activate(this, remote, id, input)
                live = true
            }
            log("CarPlay screen: дисплей=$id ${spec.width}x${spec.height}@${spec.fps} density=$density")
            return true
        } catch (e: Exception) {
            val reason = e.cause?.message ?: e.message ?: e.javaClass.simpleName
            log("CarPlay screen: не поднялся: $reason")
            failure.compareAndSet(null, reason)
            teardown()
            return false
        }
    }

    private fun bind() {
        main.post {
            try {
                if (failure.get() != null) { connected.countDown(); return@post }
                val intent = Intent(context, DelegatedDesktopService::class.java).setAction(bindAction)
                    .putExtras(Bundle().apply { putBinder(DelegatedInputGateway.EXTRA_BINDER, gateway) })
                bindRequested = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
                check(bindRequested) { "bindService отказал" }
            } catch (e: Exception) {
                connected.countDown()
                fail("bind: ${e.message}")
            }
        }
    }

    private fun <T> bounded(seconds: Long, block: () -> T): T = binderCalls.submit<T> { block() }.get(seconds, TimeUnit.SECONDS)

    /** Сбой после старта: остановить и сообщить [onEnded]; во время старта только записать причину. Нить своя: зовут с нитей энкодера и binder. */
    private fun fail(reason: String) {
        if (!failure.compareAndSet(null, reason)) return
        log("CarPlay screen: $reason")
        Thread({
            teardown()
            if (synchronized(stateLock) { live }) onEnded(reason)
        }, "carplay-screen-fail").apply { isDaemon = true; start() }
    }

    override fun requestKeyFrame() {
        transcoder?.requestSyncFrame()
    }

    /** Идемпотентный; возвращается, когда всё остановлено. Явная остановка [onEnded] не зовёт. */
    override fun stop() {
        failure.compareAndSet(null, "остановлено")
        teardown()
    }

    /** Касание в пикселях потока; слот 0..1. Очередь одна, порядок событий сохраняется. */
    fun touch(slot: Int, x: Int, y: Int, down: Boolean) {
        if (!live || failure.get() != null) return
        synchronized(touchLock) {
            for (event in tracker.update(slot, x, y, down)) {
                try {
                    input.execute { inject(event) }
                } catch (_: RejectedExecutionException) {
                    // очередь полна или идёт остановка; потерянный UP исправит следующий DOWN (сервис сам отменяет жест)
                }
            }
        }
    }

    private fun inject(event: CarPlayTouch.Event) {
        if (failure.get() != null) return
        try {
            service?.injectTouchPoints(event.action, event.actionIndex, event.ids, event.xs, event.ys)
        } catch (e: DeadObjectException) {
            fail("служба рабочего стола умерла при вводе")
        } catch (e: Exception) {
            if (!inputErrorLogged) { inputErrorLogged = true; log("CarPlay screen: ввод: ${e.javaClass.simpleName}: ${e.message}") }
        }
    }

    private fun teardown() {
        if (!tornDown.compareAndSet(false, true)) {
            finished.await()
            return
        }
        try {
            log("CarPlay screen: стоп 1/5 закрываю ввод и реестр встроенных окон")
            synchronized(stateLock) {
                EmbeddedSessionRegistry.deactivate(this)
                if (gatewayBegun) gateway.deactivate()
                if (displayId > 0 && DexState.displayId == displayId) DexState.displayId = -1
            }
            watchdog.shutdownNow()
            input.shutdownNow().forEach { (it as? Future<*>)?.cancel(false) }
            val remote = service
            val binder = serviceBinder
            var released = true
            if (remote != null && binder?.isBinderAlive == true && serviceDied.count != 0L) {
                log("CarPlay screen: стоп 2/5 remote.stop()")
                released = stopProducer(remote, binder)
            } else log("CarPlay screen: стоп 2/5 производитель уже не жив, remote.stop() не нужен")
            if (released) {
                EmbeddedSessionRegistry.producerStopped(this)
                log("CarPlay screen: стоп 3/5 останавливаю энкодер")
                transcoder?.stop()
            } else {
                // Surface энкодера держит живой производитель: энкодер остановит DeathRecipient.
                stopEncoderOnDeath = true
                log("CarPlay screen: стоп 3/5 остановка производителя не подтверждена, энкодер остановится по его смерти")
            }
            log("CarPlay screen: стоп 4/5 unbind")
            unbind(unlink = released)
            binderCalls.shutdownNow()
            log("CarPlay screen: стоп 5/5 готово")
        } finally {
            finished.countDown()
        }
    }

    /** true - производитель освободил Surface (stop/destroy подтверждены или процесс мёртв). */
    private fun stopProducer(remote: IDexUserService, binder: IBinder): Boolean {
        try {
            bounded(8) { remote.stop() }
            return true
        } catch (e: Exception) {
            log("CarPlay screen: remote.stop() не прошёл (${e.javaClass.simpleName}), пробую destroy()")
        }
        if (runCatching { bounded(8) { remote.destroy() } }.isSuccess) return true
        return try {
            serviceDied.await(6, TimeUnit.SECONDS) || !binder.isBinderAlive
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            !binder.isBinderAlive
        }
    }

    private fun unbind(unlink: Boolean) {
        main.post {
            if (unlink) {
                serviceBinder?.let { runCatching { it.unlinkToDeath(death, 0) } }
                service = null
                serviceBinder = null
            }
            if (bindRequested) {
                bindRequested = false
                runCatching { context.unbindService(connection) }
                    .onFailure { log("CarPlay screen: unbind: ${it.javaClass.simpleName}") }
            }
        }
    }

    companion object {
        private val generation = AtomicLong()

        /**
         * Вписывает размер ГУ в пределы виртуального дисплея с сохранением пропорций, стороны чётные.
         * [prefsFps] - частота из настроек рабочего стола (null = авто = 30); потолок - частота ГУ и 60.
         */
        fun screenSpecFor(displayW: Int, displayH: Int, displayMaxFps: Int, prefsFps: Int?): ScreenSpec {
            val fps = min(min(prefsFps ?: 30, if (displayMaxFps > 0) displayMaxFps else 60), DesktopVideoQuality.MAX_FPS).coerceAtLeast(1)
            if (displayW <= 0 || displayH <= 0) return ScreenSpec(1280, 720, fps)
            val portrait = displayH > displayW
            val maxW = if (portrait) DesktopGeometryPolicy.PORTRAIT_MAX_WIDTH else DesktopGeometryPolicy.MAX_WIDTH
            val maxH = if (portrait) DesktopGeometryPolicy.PORTRAIT_MAX_HEIGHT else DesktopGeometryPolicy.MAX_HEIGHT
            val minW = if (portrait) DesktopGeometryPolicy.PORTRAIT_MIN_WIDTH else DesktopGeometryPolicy.MIN_WIDTH
            val minH = if (portrait) 0 else DesktopGeometryPolicy.MIN_HEIGHT
            var scale = min(1.0, min(maxW.toDouble() / displayW, maxH.toDouble() / displayH))
            if (displayW * scale < minW || displayH * scale < minH) scale = maxOf(minW.toDouble() / displayW, minH.toDouble() / displayH)
            val w = even(displayW * scale).coerceIn(minW, maxW)
            val h = even(displayH * scale).coerceIn(maxOf(minH, if (portrait) w + 2 else 0), maxH)
            return if (DesktopGeometryPolicy.acceptsNative(w, h)) ScreenSpec(w, h, fps) else ScreenSpec(1280, 720, fps)
        }

        private fun even(value: Double): Int = (value.roundToInt() / 2) * 2

        /** null - не поднялось, ничего не осталось. Блокирующий (до ~40 с), не с главной нити. */
        fun startScreen(
            context: Context,
            spec: ScreenSpec,
            sink: ScreenSink,
            log: (String) -> Unit,
            onEnded: (String) -> Unit,
        ): CarPlayScreen? = CarPlayScreen(context.applicationContext, spec, sink, log, onEnded).takeIf { it.start() }
    }
}
