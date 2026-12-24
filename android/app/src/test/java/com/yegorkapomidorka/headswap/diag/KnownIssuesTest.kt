package com.yegorkapomidorka.headswap.diag

import com.yegorkapomidorka.headswap.aa.CarPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** known/faq в правилах: разбор, совпадение по фактам связки, «справочные» по fixed_in, счёт «действенных» для бейджа. */
class KnownIssuesTest {
    private val json = """
    {"latest":"4.5.0","markers":{},"rules":[],
     "known":[
      {"id":"chan","scope":"car","category":"hu_limit","all":[["channel","==","20022155"]],"title":"T chan","what":"W",
       "steps":[{"text":"s1","text_en":"s1 en","action":"video"},{"text":"s2","url":"https://example.com"}]},
      {"id":"maker","scope":"phone","category":"phone_limit","all":[["maker","==","xiaomi"],["sdk",">=",34]],"title":"T maker",
       "steps":[{"text":"s","action":"battery"}]},
      {"id":"any","scope":"any","category":"note","any":[["model","~","^SM-S9"],["maker","==","oppo"]],"title":"T any","steps":[{"text":"s"}]},
      {"id":"neg","scope":"car","category":"note","all":[["car_make","!=","Honda"]],"title":"T neg","steps":[{"text":"s"}]},
      {"id":"fixed","scope":"any","category":"our_bug_fixed","all":[["maker","==","xiaomi"]],"fixed_in":"4.3.0","title":"T fixed",
       "steps":[{"text":"update","action":"update"}]},
      {"id":"nosteps","scope":"any","category":"note","all":[["maker","==","xiaomi"]],"title":"T nosteps"}
     ],
     "faq":[{"q":"Q","q_en":"Q en","a":"A","a_en":"A en"}]}
    """
    private val rules = LogDiag.parseRules(json)

    private fun ids(facts: Map<String, Any?>, ver: String? = "4.5.0") = KnownIssues.match(rules, facts, ver).map { it.rule.id }

    private fun facts(
        maker: String? = "Xiaomi", model: String? = "23049PCD8G", sdk: Int = 34, carMake: String? = null, hu: String? = null, channel: String? = null,
    ) = KnownIssues.facts(maker, maker, model, sdk, carMake, hu, channel)

    @Test
    fun parsesKnownAndFaq() {
        assertEquals(6, rules.known.size)
        val k = rules.known[0]
        assertEquals("car", k.scope)
        assertEquals("s1 en", k.steps[0].textEn)
        assertEquals("video", k.steps[0].action)
        assertEquals("https://example.com", k.steps[1].url)
        assertEquals(listOf("Q"), rules.faq.map { it.q })
        assertEquals("A en", rules.faq[0].aEn)
    }

    @Test
    fun keysMayBeMissing() {
        val r = LogDiag.parseRules("""{"latest":"1.0.0","markers":{},"rules":[]}""")
        assertTrue(r.known.isEmpty() && r.faq.isEmpty())
    }

    @Test
    fun channelMatchesAsString() {
        assertTrue("chan" in ids(facts(channel = "20022155")))
        assertFalse("chan" in ids(facts(channel = "20022156")))
        // channel неизвестен: условие не выполняется
        assertFalse("chan" in ids(facts(channel = null)))
    }

    @Test
    fun numericChannelInRulesMatchesStringFact() {
        val r = LogDiag.parseRules("""{"latest":"1","markers":{},"rules":[],"known":[{"id":"n","category":"note","title":"t","all":[["channel","==",20022155]]}]}""")
        assertEquals(1, KnownIssues.match(r, facts(channel = "20022155"), null).size)
    }

    @Test
    fun makerIsLowercasedAndSdkCompared() {
        assertTrue("maker" in ids(facts(maker = "Xiaomi", sdk = 34)))
        assertFalse("maker" in ids(facts(maker = "Xiaomi", sdk = 33)))
        assertFalse("maker" in ids(facts(maker = "samsung")))
    }

    @Test
    fun anyNeedsOneOfThem() {
        assertTrue("any" in ids(facts(maker = "samsung", model = "SM-S928B")))
        assertTrue("any" in ids(facts(maker = "oppo", model = "CPH2")))
        assertFalse("any" in ids(facts(maker = "samsung", model = "SM-A546B")))
    }

    @Test
    fun nullFactFailsConditionExceptNotEquals() {
        assertFalse("maker" in ids(facts(maker = null)))
        // != на неизвестной марке выполняется, но запись про машину без машины не показываем
        assertFalse("neg" in ids(facts(carMake = null)))
        assertTrue("neg" in ids(facts(carMake = null, channel = "1")))
        assertTrue("neg" in ids(facts(carMake = "Kia")))
        assertFalse("neg" in ids(facts(carMake = "Honda")))
    }

    @Test
    fun fixedInMakesReference() {
        val old = KnownIssues.match(rules, facts(), "4.2.9").first { it.rule.id == "fixed" }
        assertFalse(old.reference)
        val same = KnownIssues.match(rules, facts(), "4.3.0").first { it.rule.id == "fixed" }
        assertTrue(same.reference)
        assertTrue(KnownIssues.match(rules, facts(), "4.5.0").first { it.rule.id == "fixed" }.reference)
        // версия неизвестна: справочной не делаем
        assertFalse(KnownIssues.match(rules, facts(), null).first { it.rule.id == "fixed" }.reference)
    }

    @Test
    fun actionableCountSkipsReferenceNoStepsAndHelped() {
        val all = KnownIssues.match(rules, facts(), "4.5.0")
        // совпали maker, fixed (справка), nosteps (без шагов)
        assertEquals(setOf("maker", "fixed", "nosteps"), all.map { it.rule.id }.toSet())
        assertEquals(1, KnownIssues.actionableCount(all, emptySet()))
        assertEquals(0, KnownIssues.actionableCount(all, setOf("known:maker")))
        // отметка без префикса known: относится к причине из разбора лога, а не к этой записи
        assertEquals(1, KnownIssues.actionableCount(all, setOf("maker")))
    }

    @Test
    fun realRulesKnownIsConsistent() {
        var d: File? = File(System.getProperty("user.dir")!!).absoluteFile
        while (d != null && !File(d, "tools/logdiag_rules.json").isFile) d = d.parentFile
        val real = LogDiag.parseRules(File(requireNotNull(d), "tools/logdiag_rules.json").readText(Charsets.UTF_8))
        assumeTrue("known ещё нет в правилах", real.known.isNotEmpty())
        assertEquals(DiagActions.actions, KnownIssues.ACTIONS)
        val bad = real.known.flatMap { k -> k.steps.mapNotNull { s -> s.action?.takeIf { it !in KnownIssues.ACTIONS }?.let { "${k.id}: $it" } } }
        assertTrue("неизвестные действия: $bad", bad.isEmpty())
        val noUrl = real.known.flatMap { k -> k.steps.filter { it.action == "open_url" && it.url?.startsWith("https://") != true }.map { k.id } }
        assertTrue("open_url без https: $noUrl", noUrl.isEmpty())
        assertEquals("id должны быть уникальны", real.known.size, real.known.map { it.id }.toSet().size)
        assertTrue(real.faq.all { it.q.isNotBlank() && it.a.isNotBlank() })
        val sections = com.yegorkapomidorka.headswap.ui.FaqScreen.SECTIONS.map { it.first }
        assertEquals("вопрос из неизвестного раздела не покажется", emptyList<String>(), real.faq.filter { it.section !in sections }.map { it.q })
        val scopes = com.yegorkapomidorka.headswap.ui.KnownScreen.SECTIONS.map { it.first }
        assertEquals("запись с неизвестным scope не покажется", emptyList<String>(), real.known.filter { it.scope !in scopes }.map { it.id })
        val raw = real.faq.flatMap { listOfNotNull(it.a, it.aEn) }.map { FaqLinks.parse(it).first }.filter { "http" in it || "](" in it }
        assertTrue("адрес текстом вместо [подпись](https://...): $raw", raw.isEmpty())
    }

    @Test
    fun lastHuFromLogTakesLastSessionAndEmptyName() {
        val log = """
            09:00:00.000 == HU_INFO: {os="Linux" manufacturer="Desay" model="G6S" product=""}
            09:00:00.001 == STATISTIC_INFO: {cuid="1" channel="20622116" connectCount=0}
            10:22:11.207 == HU_INFO: {os="Linux" manufacturer="" model="" product=""}
            10:22:11.209 == STATISTIC_INFO: {cuid="29032724" versionName="1.1.0" channel="20832125" connectCount=0}
        """.trimIndent().lines()
        assertEquals(null to "20832125", KnownIssues.lastHuInLog(log.asSequence()))
        assertEquals("Desay G6S" to "20622116", KnownIssues.lastHuInLog(log.take(2).asSequence()))
        assertEquals(null, KnownIssues.lastHuInLog(sequenceOf("MainActivity.onCreate")))
    }

    @Test
    fun faqLinksHideUrl() {
        val (text, links) = FaqLinks.parse("Код на [GitHub](https://github.com/x), справка [тут](https://a.b/c).")
        assertEquals("Код на GitHub, справка тут.", text)
        assertEquals(listOf("GitHub" to "https://github.com/x", "тут" to "https://a.b/c"), links.map { text.substring(it.start, it.end) to it.url })
    }

    @Test
    fun chosenCarBeatsLastHeadUnit() {
        // выбрали Citroen, а последней подключалась Honda Vezel: от Honda ничего не остаётся
        val c = KnownIssues.car(CarPreset.CITROEN_C5_X, "Honda", "HU", "20832125")
        assertEquals(listOf(null, null, "20582118"), listOf(c.make, c.hu, c.channel))
        assertFalse(c.connected)
        // та же машина: данные ГУ остаются
        val v = KnownIssues.car(CarPreset.HONDA_VEZEL_2022, null, null, "20832125")
        assertEquals(listOf("Honda", "20832125"), listOf(v.make, v.channel))
        assertTrue(v.connected)
        assertEquals("Honda", KnownIssues.car(null, null, null, "20832125").make)
        assertEquals("20082124", KnownIssues.car(CarPreset.JETTA_VS, null, null, "20082124").channel)
        assertEquals("20082122", KnownIssues.car(CarPreset.SKODA_OCTAVIA_PRO, null, null, "20082122").channel)
        assertEquals(null, KnownIssues.car(CarPreset.PEUGEOT_5008_2024, null, null, "20832125").channel)
    }

    @Test
    fun realRulesForCitroenHaveNoHonda() {
        var d: File? = File(System.getProperty("user.dir")!!).absoluteFile
        while (d != null && !File(d, "tools/logdiag_rules.json").isFile) d = d.parentFile
        val real = LogDiag.parseRules(File(requireNotNull(d), "tools/logdiag_rules.json").readText(Charsets.UTF_8))
        val c = KnownIssues.car(CarPreset.CITROEN_C5_X, null, null, "20832125")
        val got = KnownIssues.match(real, facts(carMake = c.make, hu = c.hu, channel = c.channel), "4.5.0").filter { it.rule.scope == "car" }.map { it.rule.id }
        assertEquals(listOf("c5x_wide_3_1_borders"), got)
        // выбран вертикальный Tucson: карточка про окно 16:9 и прошивку ГУ на месте
        val t = KnownIssues.car(CarPreset.HYUNDAI_TUCSON_NX4C, null, null, "20832125")
        val tucson = KnownIssues.match(real, facts(carMake = t.make, hu = t.hu, channel = t.channel), "4.5.0").map { it.rule.id }
        assertTrue("$tucson", "hyundai_fixed_16x9_window" in tucson)
        assertEquals(null, CarPreset.byChannel("20022188"))
        // Mazda выбрана в списке и ни разу не подключалась: карточки её ГУ видны
        fun ids(p: CarPreset) = KnownIssues.car(p, null, null, "20832125").let { m ->
            KnownIssues.match(real, facts(carMake = m.make, hu = m.hu, channel = m.channel), "4.5.0").filter { it.rule.scope == "car" }.map { it.rule.id }
        }
        assertEquals(6, ids(CarPreset.MAZDA_CX5_2025).count { it.startsWith("mazda_") })
        assertEquals(listOf("mazda_resolution"), ids(CarPreset.MAZDA_CX50).filter { it.startsWith("mazda_") })
        assertEquals("any_resolution_mismatch", KnownIssues.match(real, facts(carMake = "Mazda", hu = null, channel = null), "4.5.0").first { it.rule.scope == "any" }.rule.id)
    }

    @Test
    fun makeFromHuChannel() {
        assertEquals("Honda", KnownIssues.makeFromChannel("20832125"))
        assertEquals(null, KnownIssues.makeFromChannel("21290002"))
        assertEquals(null, KnownIssues.makeFromChannel(null))
    }

    @Test
    fun makeFromOnboardingPreset() {
        val makes = listOf("Honda", "Volkswagen", "Skoda")
        assertEquals("Honda", KnownIssues.makeFromPreset("HONDA_VEZEL_2022", makes))
        assertEquals("Volkswagen", KnownIssues.makeFromPreset("VW_ID_UNYX", makes))
        assertEquals(null, KnownIssues.makeFromPreset("JETTA_VS", makes))
        assertEquals(null, KnownIssues.makeFromPreset(null, makes))
    }
}
