package com.yegorkapomidorka.headswap.launcher

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.BlurMaskFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.yegorkapomidorka.headswap.AppLog
import com.yegorkapomidorka.headswap.R
import java.time.LocalDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Свечение или тень текста: радиус и сдвиг вниз в долях кегля. */
private class Glow(val r: Float, val color: Int, val dy: Float = 0f)

private const val WHITE = 0xFFFFFFFF.toInt()

/** Оформление сцены: слои картинки, цвета и свечения цифр, подписи над цифрами и под ними. */
private class FaceStyle(
    val bg: Int, val fg: Int?, val digits: Int, val glows: List<Glow>,
    val above: Int, val aboveGlow: Glow?, val below: Int, val belowGlow: Glow?,
    val greet: Int, val greetGlow: Glow?,
)

private val DARK_GLOW = Glow(.5f, 0xE6001A18.toInt())
private val PINK_GLOW = Glow(.5f, 0xFFFF2F87.toInt())
private val VIOLET_GLOW = Glow(.5f, 0xFF1C0038.toInt())
private val STYLES = mapOf(
    ClockFaceId.NEON to FaceStyle(R.drawable.clock_neon, null, 0xFFF1FDFF.toInt(),
        listOf(Glow(.5f, 0xBF008CFF.toInt()), Glow(.2f, 0xFF16B4FF.toInt()), Glow(.07f, 0xFF58DCFF.toInt())),
        0xFFFFE3F0.toInt(), PINK_GLOW, 0xFFFFE3F0.toInt(), PINK_GLOW, 0xFFFFE3F0.toInt(), PINK_GLOW),
    ClockFaceId.RETRO to FaceStyle(R.drawable.clock_retro, null, WHITE,
        listOf(Glow(.25f, 0xD918003C.toInt(), .10f), Glow(.01f, 0xFF7A1FD0.toInt(), .07f), Glow(.01f, 0xFFFF3FA4.toInt(), .035f)),
        0xFF2A0640.toInt(), null, WHITE, VIOLET_GLOW, WHITE, VIOLET_GLOW),
    ClockFaceId.ROAD to FaceStyle(R.drawable.clock_road, null, WHITE, listOf(Glow(.35f, 0x59FF965A)),
        0xFFF3DCCF.toInt(), null, 0xFFF3DCCF.toInt(), VIOLET_GLOW, 0xFFFFE9A8.toInt(), VIOLET_GLOW),
    ClockFaceId.AURORA to FaceStyle(R.drawable.clock_aurora, R.drawable.clock_aurora_fg, 0xFFF4FFFB.toInt(), listOf(Glow(.3f, 0x8C001E24.toInt())),
        WHITE, DARK_GLOW, WHITE, DARK_GLOW, 0xFFFFE9A8.toInt(), DARK_GLOW),
    ClockFaceId.HILLS to FaceStyle(R.drawable.clock_hills, R.drawable.clock_hills_fg, 0xFF16404C.toInt(), emptyList(),
        0xFF24505C.toInt(), null, WHITE, Glow(.5f, 0xFF12303A.toInt()), 0xFF16404C.toInt(), null),
)

private fun typeface(ctx: Context, face: ClockFaceId): Typeface = runCatching {
    when (face) {
        ClockFaceId.NEON -> ctx.resources.getFont(R.font.clock_neon)
        ClockFaceId.RETRO -> ctx.resources.getFont(R.font.clock_retro)
        ClockFaceId.HILLS -> Typeface.create(ctx.resources.getFont(R.font.jetbrains_mono), 700, false)
        else -> Typeface.create(ctx.resources.getFont(R.font.golos), if (face == ClockFaceId.ROAD) 600 else 700, false)
    }
}.getOrDefault(Typeface.DEFAULT_BOLD)

private class FaceImages(val bg: android.graphics.Bitmap?, val fg: android.graphics.Bitmap?)

private fun decode(ctx: Context, id: Int, w: Int, h: Int): android.graphics.Bitmap? = runCatching {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeResource(ctx.resources, id, opts)
    BitmapFactory.decodeResource(ctx.resources, id, BitmapFactory.Options().apply {
        inSampleSize = WallpaperLogic.sampleSize(opts.outWidth, opts.outHeight, w, h); inScaled = false
    })
}.onFailure { AppLog.i("LAUNCHER часы: картинка не прочиталась: $it", false) }.getOrNull()

/**
 * Сцена вида [face] с временем [time] и датой [date]; новогодний [mode] (ADR 0063) работает в каждой сцене: отсчёт вместо
 * времени или поздравление над цифрами. [minPx], [maxPx] - границы кегля подписей. [amPm] - «PM» под цифрами по центру, при 24 ч пусто.
 * [bare] - миниатюра в настройках: без даты.
 */
@Composable
internal fun SceneClock(
    face: ClockFaceId, mode: NewYearMode, now: LocalDateTime, time: String, date: String, amPm: String, minPx: Int, maxPx: Int,
    modifier: Modifier = Modifier, bare: Boolean = false,
) {
    val ctx = LocalContext.current
    val st = STYLES.getValue(face)
    val digitFont = remember(face) { typeface(ctx, face) }
    val textFont = remember { runCatching { Typeface.create(ctx.resources.getFont(R.font.golos), 600, false) }.getOrDefault(Typeface.DEFAULT_BOLD) }
    val countdown = stringResource(R.string.l_ny_countdown)
    val greeting = (mode as? NewYearMode.Greeting)?.let { stringResource(R.string.l_ny_greeting, it.year.toString()) }
    val twelveHour = LauncherModel.clock12h
    BoxWithConstraints(modifier.fillMaxSize().clipToBounds()) {
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val images by produceState<FaceImages?>(null, face, w, h) {
            val l = ClockFaceLayout.of(face, w.toFloat(), h.toFloat())
            value = withContext(Dispatchers.IO) {
                FaceImages(decode(ctx, st.bg, l.imgW.toInt(), l.imgH.toInt()), st.fg?.let { decode(ctx, it, l.imgW.toInt(), l.imgH.toInt()) })
            }
        }
        // отдельный слой: свечения и картинка перерисовываются раз в минуту, а не вместе с соседями
        Canvas(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
            val img = images ?: return@Canvas
            val l = ClockFaceLayout.of(face, size.width, size.height)
            drawIntoCanvas { cv ->
                val c = cv.nativeCanvas
                val dst = RectF(l.imgLeft, l.imgTop, l.imgLeft + l.imgW, l.imgTop + l.imgH)
                val filter = Paint(Paint.FILTER_BITMAP_FLAG)
                if (img.bg != null) c.drawBitmap(img.bg, null, dst, filter) else c.drawColor(0xFF1B1C20.toInt())
                val cx = size.width / 2
                val text = (mode as? NewYearMode.Countdown)?.text ?: time
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = digitFont; textAlign = Paint.Align.CENTER; textSize = 100f }
                // ширина - по «00:00»: в 12-часовом «2:05» цифры того же размера
                val fs = minOf(l.maxFont, .82f * size.width / (maxOf(p.measureText("00:00"), p.measureText(text)) / 100f))
                p.textSize = fs
                val b = Rect().also { p.getTextBounds("0", 0, 1, it) }
                val half = b.height() / 2f
                val base = l.centerY - (b.top + b.bottom) / 2f
                val floor = l.imgTop + l.imgH * NEON_FLOOR
                if (face == ClockFaceId.NEON && floor < size.height) {
                    val save = c.save()
                    c.clipRect(0f, floor, size.width, size.height)
                    c.scale(1f, -1f, cx, floor)
                    val r = Paint(p).apply { color = 0x807FE6FF.toInt(); textSize = fs * .9f; maskFilter = BlurMaskFilter(fs * .03f, BlurMaskFilter.Blur.NORMAL) }
                    c.drawText(text, cx, floor - fs * .06f, r)
                    c.restoreToCount(save)
                }
                for (g in st.glows) {
                    p.color = st.digits
                    p.setShadowLayer(g.r * fs, 0f, g.dy * fs, g.color)
                    c.drawText(text, cx, base, p)
                }
                p.clearShadowLayer(); p.color = st.digits
                c.drawText(text, cx, base, p)
                if (img.fg != null) c.drawBitmap(img.fg, null, dst, filter)
                val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = textFont; textAlign = Paint.Align.CENTER }
                val px = if (bare) fs * .26f else (fs * .19f).coerceIn(minPx.toFloat(), maxOf(minPx, maxPx).toFloat())
                // внутри неонового кольца подпись не длиннее хорды
                val ringW = if (face == ClockFaceId.NEON) l.imgH * NEON_CHORD else size.width * .92f
                fun label(s: String, y: Float, want: Float, maxW: Float, color: Int, glow: Glow?) {
                    tp.textSize = want
                    val mw = tp.measureText(s)
                    if (mw > maxW) tp.textSize = want * maxW / mw
                    tp.color = color
                    if (glow != null) tp.setShadowLayer(glow.r * tp.textSize, 0f, 0f, glow.color) else tp.clearShadowLayer()
                    c.drawText(s, cx, y + tp.textSize * .35f, tp)
                }
                val up = l.centerY - half - px * 1.05f
                val down = l.centerY + half + px * 1.05f
                // лента: над цифрами места нет - подпись под ними
                val upFits = up - px * .6f >= 0f
                // место под цифрами занято датой - AM/PM в одной строке с ней
                val dateAmPm = if (amPm.isEmpty()) date else "$date · $amPm"
                when (mode) {
                    is NewYearMode.Countdown -> {
                        if (upFits) label(countdown, up, px, ringW, st.above, st.aboveGlow)
                        val bw = minOf(size.width * .5f, fs * 1.35f, ringW)
                        val bh = maxOf(3f, fs * .035f)
                        val y = l.centerY + half + px * .55f
                        val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55FFFFFF }
                        c.drawRoundRect(cx - bw / 2, y, cx + bw / 2, y + bh, bh, bh, bar)
                        bar.color = st.below
                        st.belowGlow?.let { bar.setShadowLayer(bh, 0f, 0f, it.color) }
                        c.drawRoundRect(cx - bw / 2, y, cx - bw / 2 + bw * mode.progress, y + bh, bh, bh, bar)
                        label(NewYearMode.timeWithSeconds(now.toLocalTime(), twelveHour), y + bh + px * .8f, px * .85f, ringW * .8f, st.below, st.belowGlow)
                    }
                    is NewYearMode.Greeting -> {
                        // неон: кольцо под поздравление узкое, оно над кольцом; ретровейв - над солнцем
                        val top = when (face) { ClockFaceId.NEON -> l.imgTop + l.imgH * .10f; ClockFaceId.RETRO -> l.imgTop + l.imgH * .17f; else -> up }
                        val big = minOf(px * 1.3f, maxPx * 1.3f)
                        label(greeting.orEmpty(), maxOf(top, big * .75f), big, size.width * .92f, st.greet, st.greetGlow)
                        label(dateAmPm, down, px, ringW, st.below, st.belowGlow)
                    }
                    NewYearMode.None ->
                        if (upFits || bare) {
                            label(date, up, px, ringW, st.above, st.aboveGlow)
                            if (amPm.isNotEmpty()) label(amPm, down, px, ringW, st.below, st.belowGlow)
                        } else label(dateAmPm, down, px, ringW, st.below, st.belowGlow)
                }
            }
        }
    }
}

/** Линия пола и ширина надписи внутри кольца на картинке «Неон», в долях её высоты. */
private const val NEON_FLOOR = .838f
private const val NEON_CHORD = .36f
