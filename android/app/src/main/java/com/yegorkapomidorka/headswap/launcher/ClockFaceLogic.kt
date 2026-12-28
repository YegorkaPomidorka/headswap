package com.yegorkapomidorka.headswap.launcher

/**
 * Вид плитки «Часы» (ADR 0101): статичная картинка-сцена и живые цифры; [PLAIN] - просто время и дата на фоне плитки.
 * [centerY] - середина цифр в долях высоты картинки, [digitH] - кегль в тех же долях: цифры привязаны к сцене (кольцо неона,
 * солнце, лес поверх цифр), поэтому масштабируются вместе с ней.
 */
enum class ClockFaceId(val centerY: Float, val digitH: Float) {
    NEON(.470f, .345f), RETRO(.425f, .285f), ROAD(.275f, .36f), AURORA(.455f, .46f), HILLS(.565f, .46f), PLAIN(.5f, 0f);

    companion object {
        fun restore(name: String?): ClockFaceId = entries.firstOrNull { it.name == name } ?: NEON
    }
}

/** Куда в плитке w x h лечь картинке 5:3 и цифрам, px. */
data class ClockFaceLayout(val imgLeft: Float, val imgTop: Float, val imgW: Float, val imgH: Float, val centerY: Float, val maxFont: Float) {
    companion object {
        const val ASPECT = 1920f / 1152f
        /** Плитка-лента (1280x480 и уже): трасса начинается ниже цифр и без сдвига не видна. */
        private const val STRIP = 3f
        private const val ROAD_STRIP_CENTER = .43f

        /** Картинка закрывает плитку целиком (crop) и сдвинута по вертикали так, чтобы цифры не ушли за край. */
        fun of(face: ClockFaceId, w: Float, h: Float): ClockFaceLayout {
            val imgH = maxOf(h, w / ASPECT)
            val c = if (face == ClockFaceId.ROAD && w > STRIP * h) ROAD_STRIP_CENTER else face.centerY
            val target = h * (.5f + (c - .5f) * (h / imgH))
            val top = (target - c * imgH).coerceIn(h - imgH, 0f)
            val imgW = imgH * ASPECT
            return ClockFaceLayout((w - imgW) / 2, top, imgW, imgH, top + c * imgH, minOf(face.digitH * imgH, .62f * h))
        }
    }
}
