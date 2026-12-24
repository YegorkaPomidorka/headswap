package com.yegorkapomidorka.headswap.diag

/** Ссылки в ответах FAQ: [подпись](https://адрес) в правилах, на экране видна только подпись. */
object FaqLinks {
    class Link(val start: Int, val end: Int, val url: String)

    private val RE = Regex("""\[([^\]]+)]\((https://[^)\s]+)\)""")

    /** Текст без разметки и места ссылок в нём. */
    fun parse(src: String): Pair<String, List<Link>> {
        val out = StringBuilder()
        val links = ArrayList<Link>()
        var from = 0
        for (m in RE.findAll(src)) {
            out.append(src, from, m.range.first)
            val start = out.length
            out.append(m.groupValues[1])
            links += Link(start, out.length, m.groupValues[2])
            from = m.range.last + 1
        }
        return out.append(src, from, src.length).toString() to links
    }
}
