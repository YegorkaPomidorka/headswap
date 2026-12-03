package com.yegorkapomidorka.headswap.ui

import android.os.Build
import android.view.View
import android.widget.LinearLayout
import com.yegorkapomidorka.headswap.MainActivity
import com.yegorkapomidorka.headswap.R
import com.yegorkapomidorka.headswap.aa.AaPrefs
import com.yegorkapomidorka.headswap.diag.DiagFeedback
import com.yegorkapomidorka.headswap.diag.DiagRunner
import com.yegorkapomidorka.headswap.diag.KnownIssues
import com.yegorkapomidorka.headswap.diag.LogDiag
import java.text.DateFormat
import java.util.Date

/**
 * «Известное для вашей ГУ»: записи known из правил, подходящие под телефон и последнюю запомненную магнитолу.
 * Карточка связки сверху, под ней совпавшие записи с шагами и «Помогло?»; отмеченные «Помогло» уезжают вниз свёрнутой строкой.
 */
class KnownScreen(host: MainActivity) : Screen(host) {
    override val view: View
    private val content: LinearLayout = ctx.vbox(12)
    private val en = ctx.resources.configuration.locales[0].language != "ru"

    private var matches: List<KnownIssues.Match> = emptyList()
    private var helped: MutableSet<String> = HashSet()
    private val notHelped = HashSet<String>()
    private val expanded = HashSet<String>()

    init {
        val c = ctx
        view = scaffold(c, c.getString(R.string.known_title), { host.back() }, c.vbox().apply {
            pad(c, 16, 4, 16, 16)
            addView(content, lp(MATCH, WRAP))
        })
        load()
    }

    /** Вернулись с выбора машины - связка могла поменяться. */
    override fun onShow() = load()

    private fun load() {
        matches = DiagRunner.knownMatches(ctx)
        helped = DiagFeedback.helped(ctx).toMutableSet()
        render()
    }

    private fun key(m: KnownIssues.Match) = KnownIssues.FEEDBACK_PREFIX + m.rule.id

    private fun title(k: LogDiag.Known) = (if (en) k.titleEn else null) ?: k.title

    private fun render() {
        val c = ctx
        content.removeAllViews()
        val aa = AaPrefs(c)
        val carKnown = aa.lastHuName != null || aa.lastHuChannel != null || aa.carMake != null || aa.carPreset != null
        content.addView(linkCard(aa, carKnown), lp(MATCH, WRAP))
        val solved = matches.count { key(it) in helped }
        val count = c.getString(if (carKnown) R.string.known_matched_car else R.string.known_matched_phone, matches.size) +
            if (solved > 0) " " + c.getString(R.string.known_solved, solved) else ""
        content.addView(c.text(count, 14f, 600, c.clr(R.color.on2)).apply { pad(c, 4, 4, 4, 0) }, lp(MATCH, WRAP))
        if (matches.isEmpty()) {
            content.addView(c.text(c.getString(R.string.known_empty), 16f, 400, c.clr(R.color.on2)).apply { pad(c, 4, 8, 4, 8) }, lp(MATCH, WRAP))
        }
        val (done, open) = matches.partition { key(it) in helped }
        for (m in open) content.addView(card(m), lp(MATCH, WRAP))
        for (m in done) content.addView(helpedRow(m), lp(MATCH, WRAP))
        content.addView(notFoundRow(), lp(MATCH, WRAP))
    }

    // ------------------------------------------------------------ связка

    private fun linkCard(aa: AaPrefs, carKnown: Boolean): View {
        val c = ctx
        val phone = Build.MANUFACTURER.replaceFirstChar { it.uppercase() } + " " + Build.MODEL
        val carName = aa.lastHuName ?: aa.carPreset?.let { c.getString(it.titleRes) } ?: aa.carMake
        return c.card().apply {
            pad(c, 16, 12, 16, 12)
            addView(infoRow(R.drawable.ic_phone, phone, c.getString(R.string.known_android, Build.VERSION.RELEASE), null), lp(MATCH, WRAP))
            addView(c.divider(), LinearLayout.LayoutParams(MATCH, c.dp(1)).margins(c, 0, 10, 0, 10))
            if (carKnown && carName != null) {
                val sub = aa.lastHuAt.takeIf { aa.lastHuName != null && it > 0 }
                    ?.let { c.getString(R.string.known_connected, DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it))) }
                addView(infoRow(R.drawable.ic_car, carName, sub, c.getString(R.string.known_change)), lp(MATCH, WRAP))
            } else {
                addView(
                    infoRow(R.drawable.ic_car, c.getString(R.string.known_no_car), c.getString(R.string.known_no_car_sub), c.getString(R.string.known_pick_make)),
                    lp(MATCH, WRAP),
                )
            }
        }
    }

    /** Значок, название, необязательная подпись и необязательная кнопка «Изменить» / «Выбрать марку» (экран «Мой автомобиль» в онбординге). */
    private fun infoRow(iconRes: Int, title: String, sub: String?, action: String?): View {
        val c = ctx
        return c.hbox(12).apply {
            addView(c.icon(iconRes, 24, c.clr(R.color.acc)))
            addView(c.vbox(2).apply {
                addView(c.text(title, 16f, 600))
                sub?.let { addView(c.text(it, 13f, 400, c.clr(R.color.on2)).apply { lineHeight = c.dp(18) }) }
            }, lp(0, WRAP, 1f))
            action?.let {
                addView(
                    c.linkButton(it, heightDp = 40, sp = 14f).apply { setOnClickListener { host.showOnboarding(rerun = true, startAt = StepId.CAR) } },
                    LinearLayout.LayoutParams(WRAP, c.dp(40)),
                )
            }
        }
    }

    // ------------------------------------------------------------ записи

    private fun chipFor(m: KnownIssues.Match): View {
        val c = ctx
        val k = m.rule
        // «our_bug_fixed»: наш баг уже исправлен в fixedIn; у тех, кто на этой версии (reference), это справка, у остальных - совет обновиться
        if (m.reference || (k.category == "our_bug_fixed" && k.fixedIn != null)) return c.chip(c.getString(R.string.known_cat_fixed, k.fixedIn ?: ""), c.clr(R.color.okc), c.clr(R.color.ok))
        val (label, fill, fg) = when (k.category) {
            "phone_limit" -> Triple(R.string.known_cat_phone, R.color.warnc, R.color.warn)
            "hu_limit" -> Triple(R.string.known_cat_hu, R.color.warnc, R.color.warn)
            "user_setup" -> Triple(R.string.known_cat_setup, R.color.pric, R.color.onpric)
            else -> Triple(R.string.known_cat_note, R.color.surf2, R.color.on2)
        }
        return c.chip(c.getString(label), c.clr(fill), c.clr(fg))
    }

    /** Метка, заголовок, «что случилось» и шаги; у справочных записей шагов нет. */
    private fun details(box: LinearLayout, m: KnownIssues.Match, withChip: Boolean = true) {
        val c = ctx
        val k = m.rule
        if (withChip) box.addView(chipFor(m), lp(WRAP, WRAP))
        box.addView(c.text(title(k), 19f, 600).apply {
            lineHeight = c.dp(25)
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).margins(c, 0, if (withChip) 10 else 0, 0, 0)
        })
        ((if (en) k.whatEn else null) ?: k.what)?.let { what ->
            box.addView(c.text(what, 16f, 400, c.clr(R.color.on2)).apply {
                lineHeight = c.dp(22)
                layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).margins(c, 0, 8, 0, 0)
            })
        }
        if (m.reference || k.steps.isEmpty()) return
        val steps = c.vbox(14)
        for ((i, s) in k.steps.withIndex()) {
            steps.addView(diagStepRow(host, i + 1, LogDiag.Step((if (en) s.textEn else null) ?: s.text, s.action, s.url)), lp(MATCH, WRAP))
        }
        box.addView(steps, LinearLayout.LayoutParams(MATCH, WRAP).margins(c, 0, 14, 0, 0))
    }

    private fun card(m: KnownIssues.Match): View {
        val c = ctx
        val id = key(m)
        return c.card().apply {
            pad(c, 18, 16, 18, 16)
            details(this, m)
            if (m.reference || m.rule.steps.isEmpty()) return@apply
            if (id in notHelped) {
                addView(c.text(c.getString(R.string.known_not_helped), 15f, 400, c.clr(R.color.on2)).apply { lineHeight = c.dp(21) },
                    LinearLayout.LayoutParams(MATCH, WRAP).margins(c, 0, 16, 0, 0))
                addView(c.primaryButton(c.getString(R.string.help_diag), heightDp = 52, sp = 16f).apply { setOnClickListener { host.showDiag() } },
                    LinearLayout.LayoutParams(MATCH, c.dp(52)).margins(c, 0, 12, 0, 0))
            } else {
                addView(feedbackRow(id), LinearLayout.LayoutParams(MATCH, WRAP).margins(c, 0, 18, 0, 0))
            }
        }
    }

    private fun feedbackRow(id: String): View {
        val c = ctx
        return c.hbox(10).apply {
            addView(c.text(c.getString(R.string.known_helped_q), 15f, 600), lp(WRAP, WRAP))
            addView(View(c), lp(0, 1, 1f))
            addView(
                c.okButton(c.getString(R.string.known_yes)).apply {
                    setOnClickListener {
                        DiagFeedback.record(c, id, true)
                        helped.add(id)
                        render()
                    }
                },
                lp(c.dp(96), c.dp(48)),
            )
            addView(
                c.outlineButton(c.getString(R.string.known_no), heightDp = 48, sp = 16f).apply {
                    setOnClickListener {
                        DiagFeedback.record(c, id, false)
                        notHelped.add(id)
                        render()
                    }
                },
                lp(c.dp(96), c.dp(48)),
            )
        }
    }

    /** «✓ заголовок · Помогло» внизу списка; по нажатию разворачивается в обычную карточку без «Помогло?». */
    private fun helpedRow(m: KnownIssues.Match): View {
        val c = ctx
        val id = key(m)
        val open = id in expanded
        return c.card().apply {
            pad(c, 18, 14, 18, 14)
            background = c.rippleBg(c.shape(c.clr(R.color.surf), 20), 20)
            isClickable = true
            isFocusable = true
            setOnClickListener { if (!expanded.remove(id)) expanded.add(id); render() }
            addView(c.text(c.getString(R.string.known_helped_row, title(m.rule)), 15f, 600, c.clr(R.color.ok)).apply { lineHeight = c.dp(21) })
            if (open) {
                val body = c.vbox().apply { pad(c, 0, 12, 0, 0) }
                details(body, m, withChip = false)
                addView(body, lp(MATCH, WRAP))
            }
        }
    }

    private fun notFoundRow(): View {
        val c = ctx
        return c.vbox(2).apply {
            pad(c, 8, 12, 8, 12)
            background = c.rippleBg(null, 16)
            isClickable = true
            isFocusable = true
            setOnClickListener { host.showDiag() }
            addView(c.text(c.getString(R.string.known_not_found), 14f, 400, c.clr(R.color.on2)))
            addView(c.text(c.getString(R.string.known_not_found_link), 16f, 600, c.clr(R.color.acc)))
        }
    }
}
