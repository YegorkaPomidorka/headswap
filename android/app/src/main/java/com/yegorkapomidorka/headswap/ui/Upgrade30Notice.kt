package com.yegorkapomidorka.headswap.ui

import com.yegorkapomidorka.headswap.AppLog
import com.yegorkapomidorka.headswap.MainActivity
import com.yegorkapomidorka.headswap.R

/**
 * Одноразовое окно «Прямой проброс видео» для тех, кто обновился до 3.0: прямой проброс и частота «Авто» теперь по умолчанию.
 * Новички увидят режим в онбординге и настройках, им окно не нужно. Когда показывать - см. [UpgradeNotice.onLaunch].
 */
object Upgrade30Notice {
    fun show(act: MainActivity) {
        AppLog.i("окно «Прямой проброс видео» (3.0): показываю")
        showNotice(
            act, noticeBadge(act, "3.0"), R.string.u30_title, R.string.u30_lead, R.string.u30_ok,
            link = R.string.u30_open,
            onLink = {
                act.showSettings()
                act.showSettingsSection(SettingsSection.VIDEO)
            },
        ) { c ->
            addView(
                noticeSection(c, R.string.u30_pros, R.color.ok, R.color.okc, R.drawable.ic_plus, listOf(R.string.u30_pro_1, R.string.u30_pro_2, R.string.u30_pro_3)),
                lp(MATCH, WRAP),
            )
            addView(
                noticeSection(c, R.string.u30_changed, R.color.on2, R.color.surf2, R.drawable.ic_arrow_right, listOf(R.string.u30_chg_1, R.string.u30_chg_2)),
                lp(MATCH, WRAP),
            )
            // «Если что-то не так»: текст, путь в настройках и картинка переключателя режима с выбранным перекодированием.
            val warn = c.vbox(6)
            warn.addView(noticeHeading(c, R.string.u30_warn, R.color.warn), lp(MATCH, WRAP))
            warn.addView(c.text(c.getText(R.string.u30_warn_text), 14f).apply { lineHeight = c.dp(19) }, lp(MATCH, WRAP))
            warn.addView(
                c.text(c.getString(R.string.u30_where), 12f, 400, c.clr(R.color.on2)),
                lp(MATCH, WRAP).margins(c, 0, 4, 0, 0),
            )
            warn.addView(
                modeSwitchPicture(c, c.getString(R.string.set_transcode_title), c.getString(R.string.set_direct_title)),
                lp(MATCH, c.dp(44)),
            )
            addView(warn, lp(MATCH, WRAP))
        }
    }
}
