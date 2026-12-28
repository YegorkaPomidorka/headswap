package com.yegorkapomidorka.headswap.launcher

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.yegorkapomidorka.headswap.AppLog
import com.yegorkapomidorka.headswap.BridgeService
import com.yegorkapomidorka.headswap.dex.DesktopPick
import com.yegorkapomidorka.headswap.dex.DexPrefs

/** Стенд без машины: экран, раздел настроек, тема и сторона карты лаунчера из adb (MainActivity --es cmd launcher). */
internal object LauncherDebug {
    fun apply(ctx: Context, intent: Intent) {
        LauncherModel.init(ctx)
        val model = LauncherModel
        Handler(Looper.getMainLooper()).post {
            intent.getStringExtra("theme")?.let { t -> ThemeChoice.entries.firstOrNull { it.name.equals(t, true) }?.let(model::chooseTheme) }
            intent.getStringExtra("map")?.let { model.chooseMapLeft(it == "left") }
            // раскладка главного (QUAD, WIDE_LEFT, WIDE_RIGHT) и ⇄ - прогон стенда по раскладкам без кликов
            intent.getStringExtra("layout")?.let { l -> HomeLayout.entries.firstOrNull { it.name.equals(l, true) }?.let { model.chooseHomeLayout(it) } }
            if (intent.getBooleanExtra("swap", false)) model.swapTiles()
            intent.getStringExtra("page")?.let { p -> SettingsPage.entries.firstOrNull { it.name.equals(p, true) }?.let { model.settingsPage = it } }
            // лаунчер на ГУ «пакет/класс» (DexPrefs); "own" - наш. Применяется тем же путём, что из настроек:
            // showDesktop -> LauncherActivity.onNewIntent перечитывает выбор
            intent.getStringExtra("desktop")?.let { d ->
                if (d == "own" || DesktopPick.isComponent(d)) {
                    DexPrefs(ctx).desktopComponent = d.takeUnless { it == "own" }
                    BridgeService.requestDesktopHome(ctx)
                }
            }
            when (intent.getStringExtra("area")) {
                "home" -> LauncherActions.home()
                "settings" -> model.go(Area.Settings)
                "apps" -> model.go(Area.AllApps)
                "nav" -> LauncherActions.openNavigator()
            }
            // шторка уведомлений для снимков стенда (--es shade open|close)
            when (intent.getStringExtra("shade")) {
                "open" -> NotificationsRepo.openShade()
                "close" -> NotificationsRepo.closeShade()
            }
            // подмена времени плитки «Часы» для новогоднего отсчёта: --es now 2026-12-31T23:59:50 (сбросить: --es now off)
            intent.getStringExtra("now")?.let { n ->
                NewYearClock.shiftMs = if (n == "off") 0L else runCatching {
                    java.time.Duration.between(java.time.LocalDateTime.now(), java.time.LocalDateTime.parse(n)).toMillis()
                }.getOrDefault(0L)
            }
            // вид плитки «Часы» для снимков стенда: --es clock neon|retro|road|aurora|hills|plain
            intent.getStringExtra("clock")?.let { model.chooseClockFace(ClockFaceId.restore(it.uppercase())) }
            // набор цветов для снимков стенда: --es preset default|tree|new_year (как тап по «Готовым»)
            intent.getStringExtra("preset")?.let { id -> ColorPreset.ALL.firstOrNull { it.id == id }?.let(model::applyPreset) }
            AppLog.i("LAUNCHER debug: экран=${model.area} раздел=${model.settingsPage} тема=${model.theme} карта слева=${model.mapLeft}", false)
        }
    }
}