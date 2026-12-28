package com.yegorkapomidorka.headswap.ui

import android.app.AlertDialog
import android.os.Build
import android.view.View
import android.widget.LinearLayout
import com.yegorkapomidorka.headswap.MainActivity
import com.yegorkapomidorka.headswap.R
import com.yegorkapomidorka.headswap.aa.AaPrefs
import com.yegorkapomidorka.headswap.aa.CarPreset
import com.yegorkapomidorka.headswap.diag.DiagFeedback
import com.yegorkapomidorka.headswap.diag.DiagRunner
import com.yegorkapomidorka.headswap.diag.KnownIssues
import com.yegorkapomidorka.headswap.diag.LogDiag
import java.text.DateFormat
import java.util.Date

/**
 * «Известное для вашей ГУ»: записи known из правил, подходящие под телефон и последнюю запомненную магнитолу.
 * Карточка связки сверху, под ней совпавшие записи с шагами и «Помогло?»; отмеченные «Помогло» уезжают в конец своего раздела свёрнутой строкой.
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
        for ((scope, titleRes) in SECTIONS) {
            val (done, open) = matches.filter { it.rule.scope == scope }.partition { key(it) in helped }
            if (done.isEmpty() && open.isEmpty()) continue
            content.addView(c.sectionTitle(c.getString(titleRes)))
            for (m in open) content.addView(card(m), lp(MATCH, WRAP))
            for (m in done) content.addView(helpedRow(m), lp(MATCH, WRAP))
        }
        content.addView(notFoundRow(), lp(MATCH, WRAP))
    }

    // ------------------------------------------------------------ связка

    private fun linkCard(aa: AaPrefs, carKnown: Boolean): View {
        val c = ctx
        val phone = Build.MANUFACTURER.replaceFirstChar { it.uppercase() } + " " + Build.MODEL
        // выбор человека главнее; дальше то, что известно от самой ГУ (у части ГУ имя в HU_INFO пустое, есть только channel)
        val carName = (aa.carPreset ?: CarPreset.byChannel(aa.lastHuChannel))?.let { c.getString(it.titleRes) }
            ?: aa.lastHuName ?: aa.carMake ?: KnownIssues.makeFromChannel(aa.lastHuChannel)
            ?: aa.lastHuChannel?.let { c.getString(R.string.l_s_hu_channel, it) }
        return c.card().apply {
            pad(c, 16, 12, 16, 12)
            addView(infoRow(R.drawable.ic_phone, phone, c.getString(R.string.known_android, Build.VERSION.RELEASE), null), lp(MATCH, WRAP))
            addView(c.divider(), LinearLayout.LayoutParams(MATCH, c.dp(1)).margins(c, 0, 10, 0, 10))
            if (carKnown && carName != null) {
                val sub = aa.lastHuAt.takeIf { it > 0 && DiagRunner.knownCar(aa).connected }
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

    /** Значок, название, необязательная подпись и необязательная кнопка «Изменить» / «Выбрать марку» (список машин). */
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
                    c.linkButton(it, heightDp = 40, sp = 14f).apply { setOnClickListener { pickCar() } },
                    LinearLayout.LayoutParams(WRAP, c.dp(40)),
                )
            }
        }
    }

    /** Список машин прямо здесь: запоминаем только машину, настройки видео и звука не трогаем (их пишет applyCar в онбординге). */
    private fun pickCar() {
        val aa = AaPrefs(ctx)
        val cars = listOf<CarPreset?>(null) + CarPreset.values()
        AlertDialog.Builder(ctx, R.style.Theme_Headswap_Dialog)
            .setTitle(R.string.car_pick_hint)
            .setSingleChoiceItems(cars.map { ctx.getString(it?.titleRes ?: R.string.car_other_title) }.toTypedArray(), cars.indexOf(aa.carPreset)) { d, i ->
                aa.carPreset = cars[i]
                d.dismiss()
                load()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ------------------------------------------------------------ записи

    /** «Учтено с X»: наш баг, исправленный в fixedIn. У остальных записей метки нет, тип понятен по разделу. */
    private fun fixedChip(m: KnownIssues.Match): View? {
        val c = ctx
        val k = m.rule
        if (!m.reference && (k.category != "our_bug_fixed" || k.fixedIn == null)) return null
        return c.chip(c.getString(R.string.known_cat_fixed, k.fixedIn ?: ""), c.clr(R.color.okc), c.clr(R.color.ok))
    }

    /** «Что случилось» и шаги; у справочных записей шагов нет. Заголовок остаётся в свёрнутой строке. */
    private fun details(box: LinearLayout, m: KnownIssues.Match) {
        val c = ctx
        val k = m.rule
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

    /** Свёрнуто: заголовок (у исправленных ещё метка); по нажатию раскрываются описание, шаги и «Помогло?» (как в «Частых вопросах»). */
    private fun card(m: KnownIssues.Match): View {
        val c = ctx
        val id = key(m)
        val body = body(m).apply { visibility = if (id in expanded) View.VISIBLE else View.GONE }
        val chevron = c.icon(R.drawable.ic_chevron, 20, c.clr(R.color.on2)).apply { rotation = c.chevronRotation(id in expanded) }
        return c.card().apply {
            pad(c, 18, 14, 18, 14)
            background = c.rippleBg(c.shape(c.clr(R.color.surf), 20), 20)
            isClickable = true
            isFocusable = true
            addView(c.hbox(12).apply {
                addView(c.vbox(8).apply {
                    fixedChip(m)?.let { addView(it, lp(WRAP, WRAP)) }
                    addView(c.text(title(m.rule), 16f, 600).apply { lineHeight = c.dp(22) }, lp(MATCH, WRAP))
                }, lp(0, WRAP, 1f))
                addView(chevron)
            }, lp(MATCH, WRAP))
            addView(body, lp(MATCH, WRAP))
            setOnClickListener {
                val open = expanded.add(id)
                if (!open) expanded.remove(id)
                body.visibility = if (open) View.VISIBLE else View.GONE
                chevron.rotation = c.chevronRotation(open)
            }
        }
    }

    private fun body(m: KnownIssues.Match): LinearLayout {
        val c = ctx
        val id = key(m)
        return c.vbox().apply {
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
                        expanded.remove(id)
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
                val body = c.vbox()
                details(body, m)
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

    companion object {
        /** Разделы по порядку: scope записи и заголовок. */
        val SECTIONS = listOf(
            "any" to R.string.known_sec_any,
            "phone" to R.string.known_sec_phone,
            "car" to R.string.known_sec_car,
        )
    }
}
