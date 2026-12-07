package com.yegorkapomidorka.headswap.ui

import com.yegorkapomidorka.headswap.AppLog
import com.yegorkapomidorka.headswap.MainActivity
import com.yegorkapomidorka.headswap.R

/**
 * Одноразовое окно «Свой лаунчер на магнитоле» для тех, кто обновился до 4.0: новый режим, Android Auto по умолчанию.
 * Новички выбирают режим в онбординге, им окно не нужно. Когда показывать - см. [UpgradeNotice.onLaunch].
 */
object Upgrade40Notice {
    fun show(act: MainActivity) {
        AppLog.i("окно «Свой лаунчер на магнитоле» (4.0): показываю")
        showNotice(
            act, noticeBadge(act, "4.0"), R.string.u40_title, R.string.u40_lead, R.string.u40_ok,
            link = R.string.u40_try,
            // то же, что `--es cmd onboarding --es step mode`: онбординг сразу с выбора режима
            onLink = { act.showOnboarding(rerun = true, startAt = StepId.MODE) },
        ) { c ->
            addView(
                noticeSection(c, R.string.u40_pros, R.color.ok, R.color.okc, R.drawable.ic_plus, listOf(R.string.u40_pro_1, R.string.u40_pro_2, R.string.u40_pro_3)),
                lp(MATCH, WRAP),
            )
            addView(
                noticeSection(c, R.string.u40_needs, R.color.warn, R.color.warnc, R.drawable.ic_minus, listOf(R.string.u40_need_1, R.string.u40_need_2, R.string.u40_need_3)),
                lp(MATCH, WRAP),
            )
            // Путь в настройках и картинка переключателя режима с выбранным Android Auto.
            val where = c.vbox(6)
            where.addView(c.text(c.getString(R.string.u40_where), 12f, 400, c.clr(R.color.on2)), lp(MATCH, WRAP))
            where.addView(modeSwitchPicture(c, "Android Auto", c.getString(R.string.bm_own_launcher)), lp(MATCH, c.dp(44)))
            addView(where, lp(MATCH, WRAP))
        }
    }
}
