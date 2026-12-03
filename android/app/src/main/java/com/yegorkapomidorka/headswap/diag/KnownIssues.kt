package com.yegorkapomidorka.headswap.diag

/**
 * «Известное для вашей ГУ»: записи known из tools/logdiag_rules.json, подходящие под связку телефон + машина.
 * Чистая логика без Android; факты собирает DiagRunner.knownFacts.
 */
object KnownIssues {
    /** Префикс id в DiagFeedback: отметки «Помогло» по известным проблемам не путаются с причинами из разбора лога. */
    const val FEEDBACK_PREFIX = "known:"

    /** Действия-кнопки, которые умеет DiagActions; тест сверяет с ними правила, чтобы база не разъехалась с кодом. */
    val ACTIONS = setOf(
        "open_aa", "video", "audio", "battery", "autostart", "app_settings", "wifi", "hotspot", "bluetooth",
        "onboarding", "update", "share_log", "about_phone", "dev_options", "open_url",
    )

    /** [reference] = проблема уже исправлена в этой версии приложения: показываем справкой, без шагов. */
    class Match(val rule: LogDiag.Known, val reference: Boolean) {
        /** Есть что делать: шаги, не справка и пользователь ещё не отметил «Помогло». */
        fun actionable(helped: Set<String>): Boolean =
            !reference && rule.steps.isNotEmpty() && FEEDBACK_PREFIX + rule.id !in helped
    }

    /** Факты связки; maker/brand приводятся к нижнему регистру, channel - строка (как в правилах). */
    fun facts(
        maker: String?, brand: String?, model: String?, sdk: Int, carMake: String?, hu: String?, channel: String?,
    ): Map<String, Any?> = mapOf(
        "maker" to maker?.lowercase(), "brand" to brand?.lowercase(), "model" to model, "sdk" to sdk,
        "car_make" to carMake, "hu" to hu, "channel" to channel,
    )

    /** Марка из пресета онбординга (HONDA_VEZEL_2022 -> Honda), когда «Марку автомобиля» в настройках не выбирали. */
    fun makeFromPreset(preset: String?, makes: List<String>): String? {
        val head = preset?.substringBefore('_') ?: return null
        if (head == "VW") return "Volkswagen"
        return makes.firstOrNull { it.equals(head, ignoreCase = true) }
    }

    fun match(rules: LogDiag.Rules, facts: Map<String, Any?>, appVersion: String?): List<Match> {
        val myVer = LogDiag.vtuple(appVersion)
        val carKnown = facts["hu"] != null || facts["channel"] != null || facts["car_make"] != null
        return rules.known.mapNotNull { k ->
            // запись про магнитолу без известной магнитолы не показываем, даже если условия только «!=»
            if (k.scope == "car" && !carKnown) return@mapNotNull null
            if (!k.all.all { holds(it, facts) }) return@mapNotNull null
            if (k.any.isNotEmpty() && !k.any.any { holds(it, facts) }) return@mapNotNull null
            val fixed = LogDiag.vtuple(k.fixedIn)
            Match(k, reference = myVer != null && fixed != null && LogDiag.cmpVer(myVer, fixed) >= 0)
        }
    }

    fun actionableCount(matches: List<Match>, helped: Set<String>): Int = matches.count { it.actionable(helped) }

    /** Неизвестный факт условие не выполняет (кроме «!=»); число в JSON против строки-факта сравниваем как строки (channel). */
    private fun holds(c: LogDiag.Cond, f: Map<String, Any?>): Boolean {
        val x = f[c.fact] ?: return c.op == "!=" && c.value != null
        val v = c.value
        return LogDiag.check(if (x is String && v is Number) LogDiag.Cond(c.fact, c.op, v.toString()) else c, f)
    }
}
