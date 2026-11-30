package com.yegorkapomidorka.headswap.link.car

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.yegorkapomidorka.headswap.AppLog
import com.yegorkapomidorka.headswap.BridgeService
import com.yegorkapomidorka.headswap.BuildConfig
import com.yegorkapomidorka.headswap.link.diag.WLog

/** Автостарт беспровода сервисом: общий путь ACL-ресивера ([CarAclReceiver]) и открытия приложения ([onOpen]). */
object CarAutoStart {
    /** [action] - [BridgeService.ACTION_BOX_AUTO] или [BridgeService.ACTION_WIFI_B_AUTO]. */
    fun send(context: Context, action: String) {
        try {
            context.startForegroundService(Intent(context, BridgeService::class.java).setAction(action))
        } catch (e: Exception) {      // ForegroundServiceStartNotAllowedException и пр.: из фона без исключений запуск запрещён
            AppLog.e("автостарт: старт сервиса", e)
            WLog.ev(WLog.TRIGGER, "fgs-fail", "err" to e.javaClass.simpleName)
        }
    }

    /**
     * Из MainActivity.onResume (на переднем плане). После force stop ACL бокса второй раз не приходит: он рвёт Bluetooth
     * сразу после подъёма Wi-Fi. «Не работает» = сервиса нет ([BridgeService.alive]): [BridgeService.onBoxAuto] при идущем
     * подключении или сессии и так ничего не рвёт, но при живом сервисе в паузе перевзвода обнулил бы счётчик неудач.
     */
    fun onOpen(context: Context) {
        if (!BuildConfig.WIRELESS_BETA) return
        val prefs = WlModePrefs(context)
        val now = System.currentTimeMillis()
        if (!WlPolicy.boxOpenStart(prefs.mode, CarProfile(context).isSet, BridgeService.alive, prefs.boxMuted, prefs.boxSeenMs, now)) return
        if (!permissionsGranted(context)) return
        prefs.boxMuted = false
        WLog.ev(WLog.TRIGGER, "box-auto-open")
        send(context, BridgeService.ACTION_BOX_AUTO)
    }

    /** Те же, что просит кнопка «Подключить»: BLUETOOTH_CONNECT (31+) и вход в Wi-Fi бокса. */
    private fun permissionsGranted(ctx: Context): Boolean {
        fun ok(p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        val wifi = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        return (Build.VERSION.SDK_INT < 31 || ok(Manifest.permission.BLUETOOTH_CONNECT)) && ok(wifi)
    }
}
