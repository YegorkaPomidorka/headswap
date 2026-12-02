package com.yegorkapomidorka.headswap.link.car

import android.content.Context
import android.content.Intent
import com.yegorkapomidorka.headswap.AppLog
import com.yegorkapomidorka.headswap.carplay.CarPlayService
import com.yegorkapomidorka.headswap.dex.DexPrefs
import com.yegorkapomidorka.headswap.link.diag.WLog

/**
 * Выбранная магнитола и автостарт режима [WlMode.CARPLAY]. Живёт отдельно от [CarProfile] и [CarPairing] (CDM, ACL-путь
 * BridgeService, `forgetOnSwitch`): цель лежит в [DexPrefs], ресивер [CarAclReceiver] смотрит её в ветке CARPLAY (ADR 0082).
 */
object CarPlayAuto {
    /** Тумблер «Для разработчиков». Выключение при выбранном CARPLAY: сервис стоп, режим NONE (через set - цель и автостарт тоже забываются). */
    fun setEnabled(ctx: Context, on: Boolean) {
        WLog.ev(WLog.TRIGGER, "carplay-switch", "on" to on)
        if (!on) {
            CarPlayService.stop(ctx)
            val prefs = WlModePrefs(ctx)
            if (prefs.mode == WlMode.CARPLAY) prefs.set(WlMode.NONE)
        }
        DexPrefs(ctx).carPlayEnabled = on
        CarProfile.syncTrigger(ctx)
    }

    /** Выбор «Найти автоматически» (mac = null) или конкретной магнитолы; включает ресивер ACL, если есть кого ждать. */
    fun saveTarget(ctx: Context, mac: String?, name: String?) {
        WLog.ev(WLog.TRIGGER, "carplay-target", "dev" to WLog.maskMac(mac), "auto" to (mac == null))
        val p = DexPrefs(ctx)
        p.carPlayTargetMac = mac
        p.carPlayTargetName = name
        p.carPlayTargetAuto = mac == null
        CarProfile.syncTrigger(ctx)
    }

    /** Цель выбрана: конкретная магнитола или «автоматически». */
    fun chosen(ctx: Context): Boolean = DexPrefs(ctx).let { it.carPlayTargetMac != null || it.carPlayTargetAuto }

    /** Конкретная магнитола, по ACL которой стартуем; null - «автоматически» или не выбрано: автостарта нет. */
    fun autoStartMac(ctx: Context): String? = DexPrefs(ctx).carPlayTargetMac

    /** «Забыть» и уход с CarPlay: остановить сервис, забыть цель, выключить автостарт (если он больше никому не нужен). */
    fun forget(ctx: Context) {
        WLog.ev(WLog.TRIGGER, "carplay-forget")
        CarPlayService.stop(ctx)
        val p = DexPrefs(ctx)
        p.carPlayTargetMac = null
        p.carPlayTargetName = null
        p.carPlayTargetAuto = false
        CarProfile.syncTrigger(ctx)
    }

    /** Старт сервиса по ACL: из фона FGS может быть запрещён - как в [CarAutoStart.send], только лог. Идущую сессию не трогаем. */
    fun start(ctx: Context) {
        if (CarPlayService.alive) return
        try {
            ctx.startForegroundService(Intent(ctx, CarPlayService::class.java).setAction(CarPlayService.ACTION_START))
        } catch (e: Exception) {
            AppLog.e("CarPlay: автостарт сервиса", e)
            WLog.ev(WLog.TRIGGER, "fgs-fail", "err" to e.javaClass.simpleName, "action" to "carplay")
        }
    }
}
