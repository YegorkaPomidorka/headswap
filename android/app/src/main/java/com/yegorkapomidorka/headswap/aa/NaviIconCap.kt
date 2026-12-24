package com.yegorkapomidorka.headswap.aa

import com.yegorkapomidorka.headswap.R

/**
 * Настройка «Лимит иконки поворота» (раздел для разработчиков, ADR 0103): потолок веса PNG в поле 6 NAVI_NEXT_TURN_INFO.
 * Toyota Desay G6SA (h1824) перестаёт читать USB через секунду после стрелки кольца 5340 Б, а 1,8-3,6 КБ принимает.
 * Авто = [TOYOTA_DESAY_KB] только для этой ГУ, остальным без лимита. Читается на подключение.
 */
enum class NaviIconCap(val titleRes: Int, val kb: Int) {
    AUTO(R.string.navi_icon_cap_auto, 0),
    OFF(R.string.navi_icon_cap_off, 0),
    K4(R.string.navi_icon_cap_k4, 4),
    K3(R.string.navi_icon_cap_k3, 3),
    K2(R.string.navi_icon_cap_k2, 2);

    companion object {
        val DEFAULT = AUTO
        const val TOYOTA_DESAY_KB = 3

        /** По имени из prefs; неизвестное/пустое = по умолчанию. */
        fun parse(key: String?): NaviIconCap = values().firstOrNull { it.name == key } ?: DEFAULT

        /** Лимит в байтах, 0 = без лимита. */
        fun bytes(mode: NaviIconCap, toyotaDesay: Boolean): Int = when (mode) {
            AUTO -> if (toyotaDesay) TOYOTA_DESAY_KB * 1024 else 0
            else -> mode.kb * 1024
        }
    }
}
