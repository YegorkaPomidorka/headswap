package com.yegorkapomidorka.headswap.link.car

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.yegorkapomidorka.headswap.AppLog
import com.yegorkapomidorka.headswap.BridgeService
import com.yegorkapomidorka.headswap.BuildConfig
import com.yegorkapomidorka.headswap.link.bt.CarBtState
import com.yegorkapomidorka.headswap.link.diag.WLog

/**
 * Автостарт беспровода сервисом: общий путь ACL-ресивера ([CarAclReceiver]) и открытия приложения ([onOpen]; во всех
 * режимах, бокс сразу, остальные - если машина на связи по Bluetooth).
 */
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
     * Из MainActivity.onResume (на переднем плане). После force stop ACL второй раз не приходит. Бокс: он рвёт Bluetooth
     * сразу после подъёма Wi-Fi, поэтому сразу шлём [BridgeService.ACTION_BOX_AUTO]. «Не работает» = сервиса нет
     * ([BridgeService.alive]): [BridgeService.onBoxAuto] при идущем подключении или сессии и так ничего не рвёт, но при
     * живом сервисе в паузе перевзвода обнулил бы счётчик неудач. Остальные режимы: машина подключена по Bluetooth
     * ([CarBtState.check]) - шлём [BridgeService.ACTION_WIFI_B_AUTO], как по ACL_CONNECTED; иначе ничего.
     */
    fun onOpen(context: Context) {
        if (!BuildConfig.WIRELESS_BETA) return
        val prefs = WlModePrefs(context)
        val car = CarProfile(context)
        if (WlPolicy.boxOpenStart(prefs.mode, car.isSet, BridgeService.alive, prefs.boxMuted)) {
            if (!permissionsGranted(context)) return
            WLog.ev(WLog.TRIGGER, "box-auto-open")
            send(context, BridgeService.ACTION_BOX_AUTO)
        } else if (WlPolicy.carOpenCheck(prefs.mode, car.isSet, BridgeService.alive, prefs.carMuted)) {
            // BLUETOOTH_CONNECT проверяет сам CarBtState (без него near=false); вход в Wi-Fi машины для старта ожидания не нужен
            val app = context.applicationContext
            CarBtState.check(app, car.btMac) { near ->
                WLog.ev(WLog.TRIGGER, "car-auto-open", "near" to near)
                // пока проверяли, мог прийти ACL или кабель: живой сервис не трогаем
                if (near && !BridgeService.alive) send(app, BridgeService.ACTION_WIFI_B_AUTO)
            }
        }
    }

    /** Те же, что просит кнопка «Подключить»: BLUETOOTH_CONNECT (31+) и вход в Wi-Fi бокса. */
    private fun permissionsGranted(ctx: Context): Boolean {
        fun ok(p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        val wifi = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        return (Build.VERSION.SDK_INT < 31 || ok(Manifest.permission.BLUETOOTH_CONNECT)) && ok(wifi)
    }
}
