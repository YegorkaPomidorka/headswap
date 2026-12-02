package com.yegorkapomidorka.headswap.carplay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import com.yegorkapomidorka.headswap.AppLocale
import com.yegorkapomidorka.headswap.AppLog
import com.yegorkapomidorka.headswap.BridgeService
import com.yegorkapomidorka.headswap.MainActivity
import com.yegorkapomidorka.headswap.R
import com.yegorkapomidorka.headswap.dex.DelegatedDesktopAccess
import com.yegorkapomidorka.headswap.dex.DexState
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Режим CarPlay: держит [CarPlaySession] (телефон прикидывается iPhone для штатной магнитолы) в foreground-сервисе.
 * Wake lock и Wi-Fi lock на всё время работы: без них ГУ при погашенном экране считает телефон мёртвым через ~20 с (cardeck).
 * Рабочий стол (режим Desktop) и CarPlay одновременно не работают: общий [DelegatedInputGateway] и виртуальный дисплей.
 */
class CarPlayService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var session: CarPlaySession? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val retrying = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.notif_channel_bridge), NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSession("команда")
            return START_NOT_STICKY
        }
        // startForegroundService требует startForeground в течение 5 с, делаем сразу, отказ - после
        try {
            startForeground(NOTIF_ID, notification(text(R.string.carplay_waiting)), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (e: Exception) {
            log("не получил foreground: ${e.javaClass.simpleName}: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        val live = session
        if (live != null) {
            // «Повторить» после ошибки: сессия жива (BT-клиент ждёт машину), но UI показывает ошибку - начинаем круг заново
            if (status.fault != null) retry(live) else log("сессия уже идёт, повторный старт игнорирую")
            return START_NOT_STICKY
        }
        val refusal = refusal()
        if (refusal != null) {
            log("старт отклонён: ${text(CarPlayText.fault(refusal))}")
            status = CarPlayStatus(fault = refusal)
            stopSelf()
            return START_NOT_STICKY
        }
        startSession(intent)
        return START_NOT_STICKY
    }

    /** Причина отказа или null, если можно стартовать. */
    private fun refusal(): CarPlayFault? = when {
        Build.VERSION.SDK_INT < 33 || !DelegatedDesktopAccess.isReady(this) -> CarPlayFault.NEED_ACTIVATION
        DexState.running || (BridgeService.alive && DexState.desktopSession) -> CarPlayFault.DESKTOP_BUSY
        CarPlayIdentity.bluetoothMac(this) == PLACEHOLDER_MAC -> CarPlayFault.NO_MAC
        else -> null
    }

    /** Повтор на живой сессии: disconnect() оставляет её пригодной для start(), нить своя (stop() экрана блокирует). */
    private fun retry(s: CarPlaySession) {
        if (!retrying.compareAndSet(false, true)) return
        log("повтор после ошибки")
        Thread({
            // за время disconnect() могли нажать «Остановить»: сессия уже не наша, поднимать BT и mDNS на ней нельзя
            runCatching { s.disconnect(); if (session === s) s.start() }.onFailure { log("retry: ${it.javaClass.simpleName}: ${it.message}") }
            retrying.set(false)
        }, "carplay-retry").apply { isDaemon = true; start() }
    }

    private fun startSession(intent: Intent?) {
        if (Build.VERSION.SDK_INT < 33) return      // уже отсечено в refusal(); нужно для проверки lint
        acquireLocks()
        // нити сессии шлют фазы и после остановки (pairing, join Wi-Fi): чужие сессии на статус не влияют
        var self: CarPlaySession? = null
        val host = AndroidCarPlayHost(this, { log(it) }) { phase -> if (session === self) onPhase(phase) }
        val s = CarPlaySession(host)
        self = s
        host.session = s
        s.audioEnabledForSession = intent?.getBooleanExtra(EXTRA_AUDIO, false) == true
        s.audioPreferCompat = intent?.getBooleanExtra(EXTRA_AUDIO_COMPAT, false) == true
        session = s
        alive = true
        audioOn = s.audioEnabledForSession
        videoLabel = null
        status = CarPlayStatus()
        log("старт: audio=${s.audioEnabledForSession} compat=${s.audioPreferCompat}")
        s.start()
    }

    /** Снять сессию с отдельной нити (stop() экрана блокирует до ~16 с), сервис живёт до конца разбора. */
    private fun stopSession(why: String) {
        val s = session
        session = null
        alive = false
        releaseLocks()
        if (s == null) {
            status = CarPlayStatus()
            stopSelf()
            return
        }
        log("стоп: $why")
        Thread({
            runCatching { s.disconnect() }.onFailure { log("disconnect: ${it.javaClass.simpleName}: ${it.message}") }
            status = CarPlayStatus()
            main.post { stopSelf() }
        }, "carplay-stop").apply { isDaemon = true; start() }
    }

    override fun onDestroy() {
        // сервис убит системой или stopSelf: если сессия ещё жива, снимаем её так же, без ожидания
        if (session != null) stopSession("onDestroy")
        else releaseLocks()
        super.onDestroy()
    }

    private fun acquireLocks() {
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "headswap:carplay").apply { setReferenceCounted(false) }
        if (wakeLock?.isHeld != true) wakeLock?.acquire(WAKE_LOCK_MS)
        val wm = applicationContext.getSystemService(WifiManager::class.java)
        wifiLock = wifiLock ?: wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "headswap:carplay").apply { setReferenceCounted(false) }
        if (wifiLock?.isHeld != true) wifiLock?.acquire()
    }

    private fun releaseLocks() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
    }

    private fun onPhase(phase: CarPlayPhase) {
        val st = report(phase)
        val nm = getSystemService(NotificationManager::class.java)
        if (session != null) nm.notify(NOTIF_ID, notification(text(st.fault?.let(CarPlayText::fault) ?: CarPlayText.step(st.step))))
    }

    private fun log(line: String) = AppLog.i("CARPLAY: $line", false)

    private fun text(res: Int): String = AppLocale.wrap(this).getString(res)

    private fun notification(body: String): Notification {
        val loc = AppLocale.wrap(this)
        val stop = PendingIntent.getService(
            this, 0, Intent(this, CarPlayService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_headswap)
            .setColor(0xFFF2B33D.toInt())
            .setContentTitle(loc.getString(R.string.carplay_notif_title))
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setShowWhen(false)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_stop), loc.getString(R.string.action_stop), stop).build())
            .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .build()
    }

    companion object {
        const val ACTION_START = "com.yegorkapomidorka.headswap.CARPLAY_START"
        const val ACTION_STOP = "com.yegorkapomidorka.headswap.CARPLAY_STOP"

        /** Звук в машину (по умолчанию выкл, как в cardeck: аудио + видео заметно грузят канал). */
        const val EXTRA_AUDIO = "audio"
        const val EXTRA_AUDIO_COMPAT = "compat"

        /** Тот же канал, что у моста: создание идемпотентно. */
        private const val CHANNEL = "bridge"
        private const val NOTIF_ID = 7
        private const val WAKE_LOCK_MS = 4 * 60 * 60 * 1000L

        /** Шаг и ошибка для UI и уведомления; отказы старта (нет активации, идёт рабочий стол, нет MAC) тоже здесь. */
        @Volatile var status: CarPlayStatus = CarPlayStatus()
            private set

        /** Сессия поднята (между стартом и остановкой). Отказ старта и конец разбора - false. */
        @Volatile var alive: Boolean = false
            private set

        /** Звук включён для этой сессии (экран «Звук» на главном). */
        @Volatile var audioOn: Boolean = false
            private set

        /** «1280×720» потока, который согласовали с магнитолой; null - ещё нет. */
        @Volatile var videoLabel: String? = null
            private set

        @Synchronized
        private fun report(phase: CarPlayPhase): CarPlayStatus = status.after(phase).also { status = it }

        fun setVideo(spec: ScreenSpec) {
            videoLabel = "${spec.width}×${spec.height}"
        }

        fun start(ctx: Context, audio: Boolean = false, compat: Boolean = false) {
            ctx.startForegroundService(
                Intent(ctx, CarPlayService::class.java).setAction(ACTION_START).putExtra(EXTRA_AUDIO, audio).putExtra(EXTRA_AUDIO_COMPAT, compat),
            )
        }

        /** startService, не foreground. Сервиса нет - поднимать ради стопа незачем, только сбрасываем показанную ошибку. */
        fun stop(ctx: Context) {
            if (!alive) {
                AppLog.i("CARPLAY: стоп запрошен, сервис не запущен", false)
                status = CarPlayStatus()
                return
            }
            ctx.startService(Intent(ctx, CarPlayService::class.java).setAction(ACTION_STOP))
        }
    }
}
