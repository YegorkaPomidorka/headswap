package com.yegorkapomidorka.headswap.link.car

import android.content.Context
import com.yegorkapomidorka.headswap.dex.DexPrefs
import com.yegorkapomidorka.headswap.link.diag.WLog

/** Выбранный способ беспроводного подключения ([WlMode]). Отдельный файл prefs: [CarProfile.clear] его не стирает. */
class WlModePrefs(ctx: Context) {
    private val app = ctx.applicationContext
    private val sp = app.getSharedPreferences("wl_mode", Context.MODE_PRIVATE)

    /** Режим с учётом тумблера CarPlay: выключенный CARPLAY читается как NONE ([WlPolicy.effective]). */
    val mode: WlMode get() = WlPolicy.effective(stored(), DexPrefs(app).carPlayEnabled)

    fun stored(): WlMode = WlMode.entries.firstOrNull { it.name == sp.getString("mode", null) } ?: WlMode.NONE

    /** «Стоп» человеком в режиме BOX: автостарт по ACL бокса молчит ([WlPolicy.boxAutoStart]), пока не снимут ручным стартом. */
    var boxMuted: Boolean
        get() = sp.getBoolean("boxMuted", false)
        set(v) { sp.edit().putBoolean("boxMuted", v).apply() }

    /** «Стоп» человеком в остальных режимах: открытие приложения ожидание машины не поднимает до ACL_CONNECTED или ручного старта. */
    var carMuted: Boolean
        get() = sp.getBoolean("carMuted", false)
        set(v) { sp.edit().putBoolean("carMuted", v).apply() }

    /** Время (System.currentTimeMillis) последнего ACL-события от бокса. */
    var boxSeenMs: Long
        get() = sp.getLong("boxSeenMs", 0L)
        set(v) { sp.edit().putLong("boxSeenMs", v).apply() }

    /** Бокс прошит нашей прошивкой ([com.yegorkapomidorka.headswap.link.box.BoxFlasher] или «Бокс уже прошит»). Ни «Забыть», ни смена режима его не сбрасывают. */
    var boxFlashed: Boolean
        get() = sp.getBoolean("boxFlashed", false)
        set(v) { sp.edit().putBoolean("boxFlashed", v).apply() }

    /** Имя Wi-Fi бокса при прошивке; null - неизвестно (отметили вручную). */
    var boxFlashedName: String?
        get() = sp.getString("boxFlashedName", null)
        set(v) { sp.edit().putString("boxFlashedName", v).apply() }

    /** «Запомнен ⇒ прошит»: через веб прошитость не узнать, а запомненный в режиме BOX бокс уже работал с Headswap. */
    fun flashed(): Boolean {
        if (!boxFlashed && mode == WlMode.BOX && CarProfile(app).isSet) boxFlashed = true
        return boxFlashed
    }

    /**
     * Сменить режим. Переход между BOX и остальными забывает устройство из [CarProfile] ([CarPairing.forget]): MAC бокса
     * не должен считаться машиной и наоборот. Идущий сервис не трогает: остановить его - дело вызывающего (ACTION_STOP).
     */
    fun set(new: WlMode) {
        val old = mode
        if (old == new) return
        WLog.ev(WLog.TRIGGER, "wl-mode", "from" to old.name, "to" to new.name)
        if (WlPolicy.forgetOnSwitch(old, new) && CarProfile(app).isSet) CarPairing.forget(app)
        sp.edit().putString("mode", new.name).apply()
        if (old == WlMode.CARPLAY) CarPlayAuto.forget(app)      // ушли с CarPlay: сервис, цель и автостарт не остаются
    }
}
