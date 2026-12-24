package com.yegorkapomidorka.headswap

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.yegorkapomidorka.headswap.aa.AaBridgeCore
import com.yegorkapomidorka.headswap.aa.AaMeta
import java.io.ByteArrayOutputStream
import kotlin.math.cos
import kotlin.math.sin

/**
 * Картинки для CarLife: обложка AA (PNG 256x256, 90-127 КБ) -> JPEG < 30720 Б (CarlifeUtil.java:398),
 * стрелки манёвров PNG < 30720 Б (RGEventHUDCollection.compressByte). AA объявлена в режиме ENUM: своих картинок
 * манёвров телефон не шлёт, рисуем сами по nextTurn.
 */
object MetaImages {
    const val MAX_BYTES = 30720
    /** Лимит по переключателю «Обложка трека не больше 16 КБ»: приборка Honda CR-V 2026 (SEMIDRIVE X9) ~25 КБ не показывает. */
    const val MAX_BYTES_16K = 16384
    private const val ART_SIDE = 256
    private const val ART_SMALL = 160
    private const val ICON = 128
    private val ICON_SIDES = intArrayOf(ICON, 96, 80, 64, 48)

    /** Лимит обложки для MEDIA_INFO: Mazda 20622111 строже всех, дальше переключатель 16 КБ, иначе [MAX_BYTES]. */
    fun artLimit(art16k: Boolean, mazda20622111: Boolean): Int = when {
        mazda20622111 -> AaBridgeCore.MAZDA_20622111_ART_BYTES
        art16k -> MAX_BYTES_16K
        else -> MAX_BYTES
    }

    /** Качество 90, 80 ... 10: первый результат [encode] строго меньше [maxBytes]; null, если не влез ни один. */
    internal inline fun fitQuality(maxBytes: Int, encode: (Int) -> ByteArray): ByteArray? {
        var q = 90
        while (q >= 10) {
            val out = encode(q)
            if (out.size < maxBytes) return out
            q -= 10
        }
        return null
    }

    /** Обложка -> JPEG; null, если картинка не декодируется или не влезает в лимит [maxBytes] даже 160x160 q10. */
    fun albumJpeg(src: ByteArray, maxBytes: Int = MAX_BYTES): ByteArray? {
        val bmp = BitmapFactory.decodeByteArray(src, 0, src.size) ?: return null
        try {
            for (side in intArrayOf(ART_SIDE, ART_SMALL)) {
                val scaled = if (bmp.width > side || bmp.height > side) Bitmap.createScaledBitmap(bmp, side, side, true) else bmp
                try {
                    // JPEG без альфы: прозрачное на чёрный фон
                    val opaque = Bitmap.createBitmap(scaled.width, scaled.height, Bitmap.Config.ARGB_8888)
                    Canvas(opaque).apply {
                        drawColor(Color.BLACK)
                        drawBitmap(scaled, 0f, 0f, null)
                    }
                    val out = fitQuality(maxBytes) { q -> compress(opaque, Bitmap.CompressFormat.JPEG, q) }
                    opaque.recycle()
                    if (out != null) return out
                } finally {
                    if (scaled !== bmp) scaled.recycle()
                }
            }
            return null
        } finally {
            bmp.recycle()
        }
    }

    /** Первый результат [encode] по сторонам [sides] не больше [maxBytes]; не влез ни один - самый маленький. */
    internal inline fun fitSide(maxBytes: Int, sides: IntArray, encode: (Int) -> ByteArray): ByteArray {
        var out = encode(sides[0])
        for (i in 1 until sides.size) {
            if (out.size <= maxBytes) break
            out = encode(sides[i])
        }
        return out
    }

    /**
     * Стрелка манёвра nextTurn (коды CarLife): белая с тёмной обводкой на прозрачном фоне, PNG 128x128.
     * [maxBytes] > 0 - лимит веса ([com.yegorkapomidorka.headswap.aa.NaviIconCap]): тяжёлую уменьшаем по [ICON_SIDES].
     */
    fun turnIcon(nextTurn: Int, maxBytes: Int = 0): ByteArray {
        val bmp = Bitmap.createBitmap(ICON, ICON, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val g = AaMeta.glyph(nextTurn)
        val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 22f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = Color.argb(200, 0, 0, 0)
        }
        val stroke = Paint(outline).apply {
            strokeWidth = 14f
            color = Color.WHITE
        }
        val fillOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL_AND_STROKE
            strokeWidth = 8f
            strokeJoin = Paint.Join.ROUND
            color = Color.argb(200, 0, 0, 0)
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
        fun both(p: Path, head: Path?) {
            c.drawPath(p, outline)
            head?.let { c.drawPath(it, fillOutline) }
            c.drawPath(p, stroke)
            head?.let { c.drawPath(it, fill) }
        }
        val cx = ICON / 2f
        when (g.kind) {
            AaMeta.GlyphKind.ARROW -> {
                val bend = PointF2(cx, 66f)
                val len = 38f
                val (ex, ey) = dir(bend, g.angle, len)
                val p = Path().apply {
                    moveTo(cx, 116f)
                    lineTo(bend.x, bend.y)
                    lineTo(ex, ey)
                }
                both(p, head(ex, ey, g.angle))
            }
            AaMeta.GlyphKind.U_TURN -> {
                val p = Path().apply {
                    moveTo(80f, 116f)
                    lineTo(80f, 56f)
                    arcTo(RectF(40f, 36f, 80f, 76f), 0f, -180f, false)
                    lineTo(40f, 80f)
                }
                both(p, head(40f, 92f, 180))
            }
            AaMeta.GlyphKind.RING, AaMeta.GlyphKind.RING_OUT -> {
                val ring = Path().apply { addCircle(cx, 58f, 22f, Path.Direction.CW) }
                c.drawPath(ring, outline)
                c.drawPath(ring, stroke)
                val start = PointF2(cx, 80f)
                val stem = Path().apply {
                    moveTo(cx, 118f)
                    lineTo(start.x, start.y)
                }
                both(stem, null)
                val out = PointF2(cx + 22f * sin(Math.toRadians(45.0)).toFloat(), 58f - 22f * cos(Math.toRadians(45.0)).toFloat())
                val (ex, ey) = dir(out, 45, 26f)
                val exit = Path().apply {
                    moveTo(out.x, out.y)
                    lineTo(ex, ey)
                }
                both(exit, head(ex, ey, 45))
            }
            AaMeta.GlyphKind.DEST -> {
                val pin = Path().apply {
                    moveTo(cx, 116f)
                    lineTo(cx - 26f, 64f)
                    arcTo(RectF(cx - 30f, 14f, cx + 30f, 74f), 150f, 240f, false)
                    close()
                }
                c.drawPath(pin, fillOutline)
                c.drawPath(pin, fill)
                c.drawCircle(cx, 44f, 11f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(220, 0, 0, 0) })
            }
            AaMeta.GlyphKind.START -> {
                val p = Path().apply {
                    moveTo(cx, 116f)
                    lineTo(cx, 40f)
                }
                both(p, head(cx, 40f, 0))
                c.drawCircle(cx, 112f, 10f, fill)
            }
        }
        // shortcut: вес сбиваем только размером картинки; не влезла и 48x48 - уходит она, тогда нужна палитра или упрощённый рисунок
        val png = fitSide(if (maxBytes > 0) maxBytes else Int.MAX_VALUE, ICON_SIDES) { side ->
            if (side == ICON) compress(bmp, Bitmap.CompressFormat.PNG, 100)
            else Bitmap.createScaledBitmap(bmp, side, side, true).let { s -> compress(s, Bitmap.CompressFormat.PNG, 100).also { s.recycle() } }
        }
        bmp.recycle()
        return png
    }

    private class PointF2(val x: Float, val y: Float)

    /** Точка на расстоянии len от p в направлении angle (0 вверх, + по часовой). */
    private fun dir(p: PointF2, angle: Int, len: Float): Pair<Float, Float> {
        val a = Math.toRadians(angle.toDouble())
        return Pair(p.x + len * sin(a).toFloat(), p.y - len * cos(a).toFloat())
    }

    /** Наконечник: треугольник с вершиной чуть дальше (x, y) по направлению angle. */
    private fun head(x: Float, y: Float, angle: Int): Path {
        val a = Math.toRadians(angle.toDouble())
        val fx = sin(a).toFloat()
        val fy = -cos(a).toFloat()
        val tipX = x + fx * 16f
        val tipY = y + fy * 16f
        val bx = x - fx * 6f
        val by = y - fy * 6f
        val w = 20f
        return Path().apply {
            moveTo(tipX, tipY)
            lineTo(bx - fy * w, by + fx * w)
            lineTo(bx + fy * w, by - fx * w)
            close()
        }
    }

    private fun compress(b: Bitmap, f: Bitmap.CompressFormat, q: Int): ByteArray {
        val out = ByteArrayOutputStream()
        b.compress(f, q, out)
        return out.toByteArray()
    }
}
