// Ported from SadykovIV/headswap_desk (GPL-3.0), author Ildar Sadykov.
package com.yegorkapomidorka.headswap.dex

/** Why a desktop source ended; the host decides whether a recovery attempt is worth making. */
enum class DesktopFailure {
    HELPER_UNAVAILABLE,
    /** h1598: VDM-хост умер вместе с adbd (vivo на каждом гашении экрана); стол пересоздаём и по Wi-Fi, и при погашенном экране. */
    VDM_HOST_RESTARTING,
    /** h1867: стол создан, а первого кадра нет 30 с - пересоздаём, как при смерти помощника. */
    NO_FIRST_FRAME,
    OTHER,
}
