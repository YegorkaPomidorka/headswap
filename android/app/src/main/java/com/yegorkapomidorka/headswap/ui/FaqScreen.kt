package com.yegorkapomidorka.headswap.ui

import android.view.View
import android.widget.LinearLayout
import com.yegorkapomidorka.headswap.MainActivity
import com.yegorkapomidorka.headswap.R
import com.yegorkapomidorka.headswap.diag.DiagRunner

/** «Частые вопросы»: список из ключа faq в правилах, ответ раскрывается по нажатию на вопрос. */
class FaqScreen(host: MainActivity) : Screen(host) {
    override val view: View

    init {
        val c = ctx
        val en = c.resources.configuration.locales[0].language != "ru"
        val faq = runCatching { DiagRunner.rules(c).faq }.getOrDefault(emptyList())
        val list = c.vbox(12)
        for (f in faq) list.addView(item((if (en) f.qEn else null) ?: f.q, (if (en) f.aEn else null) ?: f.a), lp(MATCH, WRAP))
        view = scaffold(c, c.getString(R.string.help_faq), { host.back() }, c.vbox().apply {
            pad(c, 16, 4, 16, 16)
            addView(list, lp(MATCH, WRAP))
        })
    }

    private fun item(q: String, a: String): View {
        val c = ctx
        val answer = c.text(a, 14f, 400, c.clr(R.color.on2)).apply {
            lineHeight = c.dp(20)
            visibility = View.GONE
        }
        val chevron = c.icon(R.drawable.ic_chevron, 20, c.clr(R.color.on2)).apply { rotation = c.chevronRotation(false) }
        return c.card().apply {
            pad(c, 18, 14, 18, 14)
            background = c.rippleBg(c.shape(c.clr(R.color.surf), 20), 20)
            isClickable = true
            isFocusable = true
            addView(c.hbox(12).apply {
                addView(c.text(q, 16f, 600).apply { lineHeight = c.dp(22) }, lp(0, WRAP, 1f))
                addView(chevron)
            }, lp(MATCH, WRAP))
            addView(answer, LinearLayout.LayoutParams(MATCH, WRAP).margins(c, 0, 8, 0, 0))
            setOnClickListener {
                val open = answer.visibility != View.VISIBLE
                answer.visibility = if (open) View.VISIBLE else View.GONE
                chevron.rotation = c.chevronRotation(open)
            }
        }
    }
}
