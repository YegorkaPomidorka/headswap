package com.yegorkapomidorka.headswap.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import com.yegorkapomidorka.headswap.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Подложка карточки главного экрана. Содержимое следует направлению языка; физические куски (медиа-ряд) берут [Ltr] сами. */
@Composable
fun CardBox(modifier: Modifier = Modifier, background: Color = Pal.SURFACE, shape: Shape? = null, content: @Composable BoxScope.() -> Unit) {
    val m = LocalMetrics.current
    Box(modifier.clip(shape ?: RoundedCornerShape(m.dp(m.spec.radius))).background(background), content = content)
}

/**
 * Главный экран: строка статуса и плашки. Четыре плашки - верхний ряд (музыка | большая плашка) и нижний
 * (приложения | телефон). Две плашки (2:1, 1:2) - большая и малая на всю высоту, без нижнего ряда.
 * Большая плашка - навигатор, YouTube, музыка или часы (листают «Слои»), ⇄ на стыке меняет плашки местами.
 */
@Composable
fun HomeScreen() {
    val m = LocalMetrics.current
    val s = m.spec
    val model = LauncherModel
    if (s.portrait) {
        PortraitHome()
        return
    }
    val layout = model.homeLayout
    val tiles = model.tiles
    // «Карта слева» и «2 : 1» - физические стороны экрана при любом языке: в RTL Row кладёт первую плашку справа
    val rtl = localeRtl()
    // нижний ряд прибит к краю экрана, как блок навигации на рейке: снизу без поля
    Column(Modifier.fillMaxSize().padding(start = m.dp(s.g), top = m.dp(s.g8), end = m.dp(s.m),
        bottom = m.dp(if (s.strip || layout.two) s.m else 0))) {
        StatusBar()
        // без строки статуса (Для разработчиков) плитки поднимаются к верхнему полю
        if (!model.hideStatusBar) Spacer(Modifier.height(m.dp(s.statusGap)))
        val bigMod = Modifier.onGloballyPositioned { model.bigTileRect = it.boundsInRoot() }

        // 新组合：导航大卡 + 整列（天气 / 音乐），无底部快捷行
        if (layout.side) {
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(m.dp(s.g))) {
                val nav: @Composable RowScope.() -> Unit = { TileCard(tiles.big, Modifier.weight(1f).fillMaxHeight().then(bigMod)) }
                val sideCol: @Composable RowScope.() -> Unit = {
                    Column(Modifier.width(m.dp(s.tileSmall)).fillMaxHeight(),
                        verticalArrangement = Arrangement.spacedBy(m.dp(s.g))) {
                        WeatherCard(Modifier.fillMaxWidth().weight(1f), compact = true)
                        MusicCard(Modifier.fillMaxWidth().weight(2f), compact = true)
                    }
                }
                for (cell in if (layout.sideLeft != rtl) listOf(nav, sideCol) else listOf(sideCol, nav)) cell(this)
            }
            return@Column
        }
        if (layout.two) {
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(m.dp(s.g))) {
                val cells = listOf<@Composable RowScope.() -> Unit>(
                    { TileCard(tiles.big, Modifier.weight(1f).fillMaxHeight().then(bigMod)) },
                    { TileCard(tiles.small, Modifier.width(m.dp(s.tileSmall)).fillMaxHeight()
                        .onGloballyPositioned { model.smallTileRect = it.boundsInRoot() }, small = true) },
                )
                for (cell in if ((layout == HomeLayout.WIDE_LEFT) != rtl) cells else cells.asReversed()) cell(this)
            }
            return@Column
        }
        // «Карта слева»: оба ряда в обратном порядке (row-reverse); в RTL Row уже кладёт первое справа, порядок обратный
        val mirror = model.mapLeft != rtl
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(m.dp(s.g))) {
            val top = buildList<@Composable RowScope.() -> Unit> {
                add {
                    // 天气约占 3 成半，音乐卡压到约 4 成半，之间留缝，底部留白
                    if (LauncherModel.weatherOn) Column(Modifier.width(m.dp(s.music)).fillMaxHeight(),
                        verticalArrangement = Arrangement.spacedBy(m.dp(s.g))) {
                        WeatherCard(Modifier.fillMaxWidth().weight(0.37f), compact = true)
                        MusicCard(Modifier.fillMaxWidth().weight(0.47f), compact = true)
                        Spacer(Modifier.fillMaxWidth().weight(0.16f))
                    } else MusicCard(Modifier.width(m.dp(s.music)).fillMaxHeight())
                }
                add { TileCard(tiles.big, Modifier.weight(1f).fillMaxHeight().then(bigMod)) }
                if (s.strip) add { CardBox(Modifier.fillMaxHeight()) { AppsGrid(columns = 2, rows = 3) } }
            }
            for (cell in if (mirror) top.asReversed() else top) cell(this)
        }
        if (!s.strip) {
            Spacer(Modifier.height(m.dp(s.g)))
            val r = m.dp(s.radius)
            val topOnly = RoundedCornerShape(topStart = r, topEnd = r)
            Row(Modifier.height(m.dp(s.bottomH)).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(m.dp(s.g))) {
                val bottom = listOf<@Composable RowScope.() -> Unit>(
                    { QuickAppsCard(Modifier.weight(1f).fillMaxHeight(), topOnly) },
                    { PhoneCard(Modifier.width(m.dp(s.phone)).fillMaxHeight(), topOnly) },
                )
                for (cell in if (mirror) bottom.asReversed() else bottom) cell(this)
            }
        }
    }
}

/**
 * Главный в портрете (h921, Main.dc.html): строка статуса, колонка с зазором G - большая плитка на остаток высоты,
 * карточка музыки на всю ширину (2,6T) и нижний ряд из быстрых приложений и «Телефона» (на время звонка - полоса звонка). «Справа» - плитка сверху,
 * «Слева» - музыка сверху; 2:1 и 1:2 здесь не бывает ([LauncherModel.layout]). Нижняя рейка рисуется корнем.
 */
@Composable
private fun PortraitHome() {
    val m = LocalMetrics.current
    val s = m.spec
    val model = LauncherModel
    val full = RoundedCornerShape(m.dp(s.radius))
    Column(Modifier.fillMaxSize().padding(start = m.dp(s.g), top = m.dp(s.g8), end = m.dp(s.padEnd), bottom = m.dp(s.padBottom))) {
        StatusBar()
        if (!model.hideStatusBar) Spacer(Modifier.height(m.dp(s.statusGap)))
        Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(m.dp(s.g))) {
            val music = @Composable {
                // 竖屏：天气占上面一截，音乐变矮但内容不动（只压高度，不改字号）
                if (LauncherModel.weatherOn) Column(Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(m.dp(s.g8))) {
                    WeatherCard(Modifier.fillMaxWidth().height(m.dp((s.musicH * 0.45f).toInt())), compact = true)
                    MusicCard(Modifier.fillMaxWidth().height(m.dp((s.musicH * 0.85f).toInt())))
                } else MusicCard(Modifier.fillMaxWidth().height(m.dp(s.musicH)))
            }
            if (model.mapLeft) music()
            TileCard(model.tiles.big, Modifier.fillMaxWidth().weight(1f).onGloballyPositioned { model.bigTileRect = it.boundsInRoot() })
            if (!model.mapLeft) music()
            if (currentPhoneModel().ongoing) {
                // звонок: полоса вместо всего нижнего ряда
                PortraitCallBar(Modifier.fillMaxWidth().height(m.dp(s.bottomRowH)))
            } else Row(Modifier.fillMaxWidth().height(m.dp(s.bottomRowH)), horizontalArrangement = Arrangement.spacedBy(m.dp(s.g))) {
                QuickAppsCard(Modifier.weight(1f).fillMaxHeight(), full)
                PhoneCard(Modifier.width(m.dp(s.phone)).fillMaxHeight(), full)
            }
        }
    }
}

/**
 * Слоты быстрого ряда, всего n+1: приложения и «+» сразу за ними. Когда приложений n+1 и больше, «+» уступает место
 * последнему из них (Егор 04.11: пятое приложение добавлялось, но пряталось за закреплённым «+»).
 */
sealed interface QuickSlot {
    data class App(val ref: AppRef) : QuickSlot
    data object Plus : QuickSlot
    data object Empty : QuickSlot
}

fun quickSlots(apps: List<AppRef>, n: Int): List<QuickSlot> {
    val shown = AppList.quick(apps, n + 1)
    return List(n + 1) { i ->
        when {
            i < shown.size -> QuickSlot.App(shown[i])
            i == shown.size -> QuickSlot.Plus
            else -> QuickSlot.Empty
        }
    }
}

/** Панель быстрых приложений нижнего ряда: в стиле карточки «Телефон» ([homeGlassStyle]), форма и высота те же. */
@Composable
private fun QuickAppsCard(modifier: Modifier, shape: Shape) {
    val s = LocalMetrics.current.spec
    val glass = homeGlassStyle
    CardBox(modifier, background = homeCardBg(), shape = shape) {
        QuickAppsRow(Modifier.fillMaxSize().then(if (glass) Modifier.homeGlass(shape, s.t / 96f) else Modifier), glass)
    }
}

@Composable
private fun QuickAppsRow(modifier: Modifier, glass: Boolean) {
    val m = LocalMetrics.current
    val s = m.spec
    val slots = quickSlots(LauncherModel.visibleApps, s.quickApps)
    Row(
        // в портрете ряд ниже (T + G): иконка с полями почти во всю высоту, без вертикальных отступов
        modifier.padding(horizontal = m.dp(s.g), vertical = m.dp(if (s.portrait) 0 else s.g8)),
        horizontalArrangement = Arrangement.spacedBy(m.dp(s.g4)), verticalAlignment = Alignment.CenterVertically,
    ) {
        for (slot in slots) {
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                when (slot) {
                    // без подписей: в быстром ряду иконок достаточно, подписи только обрезались («Доба…»)
                    is QuickSlot.App -> AppTile(slot.ref, labelled = false, onLong = { LauncherModel.confirmRemove = slot.ref })
                    QuickSlot.Plus -> PlusTile(labelled = false, style = if (glass) RailStyle.GLASS else RailStyle.SOLID)
                    QuickSlot.Empty -> Unit
                }
            }
        }
    }
}

/** Узкая лента: сетка приложений без подписей, первые 5 + «+». */
@Composable
private fun AppsGrid(columns: Int, rows: Int) {
    val m = LocalMetrics.current
    val s = m.spec
    val slots = quickSlots(LauncherModel.visibleApps, columns * rows - 1)
    Column(
        Modifier.fillMaxHeight().padding(m.dp(s.g)),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        for (r in 0 until rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(m.dp(s.g))) {
                for (c in 0 until columns) {
                    when (val slot = slots.getOrNull(r * columns + c)) {
                        is QuickSlot.App -> AppTile(slot.ref, labelled = false, onLong = { LauncherModel.confirmRemove = slot.ref })
                        QuickSlot.Plus -> PlusTile(labelled = false)
                        else -> Spacer(Modifier.size(m.dp(s.appIc)))
                    }
                }
            }
        }
    }
}

@Composable
fun rememberAppIcon(ref: AppRef): ImageBitmap? {
    // initialValue produceState берёт только при первой композиции: при смене ref (листание страниц,
    // слот переиспользуется) value осталась бы иконкой прошлого приложения - сбрасываем сами.
    val icon by produceState(LauncherModel.cachedIcon(ref), ref) {
        value = LauncherModel.cachedIcon(ref)
        if (value == null) value = withContext(Dispatchers.IO) { LauncherModel.loadIcon(ref) }
    }
    return icon
}

/** Иконка-кружок приложения (+ подпись в быстром ряду). Тап запускает; долгий тап в нижнем ряду главного - «Убрать?». */
@Composable
fun AppTile(
    ref: AppRef, labelled: Boolean, onLong: (() -> Unit)? = null, iconPx: Int? = null,
    selected: Boolean = false, onTap: () -> Unit = { LauncherActions.openApp(ref) },
) {
    val m = LocalMetrics.current
    val s = m.spec
    val label = LauncherModel.label(ref) ?: ref.pkg
    val size = iconPx ?: s.appIc
    Pressable(
        Modifier.clip(RoundedCornerShape(m.dp(s.radius)))
            .then(if (selected) Modifier.border(m.dp(s.b4), LocalAccent.current, RoundedCornerShape(m.dp(s.radius))) else Modifier),
        description = label, onLong = onLong, onTap = onTap,
    ) { pressed ->
        if (pressed) Box(Modifier.matchParentSize().background(Pal.SURFACE_PRESSED))
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(m.dp(s.g4)),
            modifier = Modifier.padding(m.dp(s.g4))) {
            AppCircle(ref, size)
            if (labelled) Txt(label, s.appLbl, Modifier.widthIn(max = m.dp(size * 2)), color = Pal.TEXT, weight = FontWeight.Medium,
                align = TextAlign.Center)
        }
    }
}

@Composable
fun AppCircle(ref: AppRef, sizePx: Int) {
    val m = LocalMetrics.current
    val icon = rememberAppIcon(ref)
    Box(Modifier.size(m.dp(sizePx)).clip(CircleShape).background(Pal.SURFACE_HI)) {
        if (icon != null) Image(icon, null, Modifier.fillMaxSize())
    }
}

/**
 * Закреплённый «+»: открывает выбор приложения для нижнего ряда. [style] - стиль быстрого ряда: GLASS - стеклянный круг
 * (градиент 170°, обводка и верхний блик), SOLID - круг [Pal.SURFACE_HI], белый плюс; null - контурный круг (лента).
 */
@Composable
fun PlusTile(labelled: Boolean, iconPx: Int? = null, style: RailStyle? = null, onTap: () -> Unit = { LauncherActions.openPicker() }) {
    val m = LocalMetrics.current
    val s = m.spec
    val size = iconPx ?: s.appIc
    Pressable(Modifier.clip(RoundedCornerShape(m.dp(s.radius))), description = stringResource(R.string.l_add), onTap = onTap) { pressed ->
        if (pressed) Box(Modifier.matchParentSize().background(Pal.SURFACE_PRESSED))
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(m.dp(s.g4)),
            modifier = Modifier.padding(m.dp(s.g4))) {
            val circle = Modifier.size(m.dp(size))
            when (style) {
                RailStyle.GLASS -> Box(circle.glassPlus(s.t / 96f), contentAlignment = Alignment.Center) {
                    SvgIcon(Ico.PLUS, s.appSvg, Pal.WHITE, stroke = 2.4f)
                }
                RailStyle.SOLID -> Box(circle.clip(CircleShape).background(Pal.SURFACE_HI), contentAlignment = Alignment.Center) {
                    SvgIcon(Ico.PLUS, s.appSvg, Pal.WHITE, stroke = 2.4f)
                }
                null -> Box(circle.border(m.dp(s.b4), Color(0xFF5F6C99), CircleShape), contentAlignment = Alignment.Center) {
                    SvgIcon(Ico.PLUS, s.appSvg, Pal.SEC2, stroke = 2.4f)
                }
            }
            if (labelled) Txt(stringResource(R.string.l_add), s.appLbl, color = Pal.SEC2, weight = FontWeight.Medium)
        }
    }
}

/** Стеклянный круг «+»: градиент 170° белый .22 -> .06 (60%) -> .12, обводка 1,5 px макета белым .35, верхний блик 1,5 px белым .6. */
private fun Modifier.glassPlus(k: Float): Modifier = clip(CircleShape).drawBehind {
    drawRect(brush170(0f to Color.White.copy(alpha = 0.22f), 0.6f to Color.White.copy(alpha = 0.06f), 1f to Color.White.copy(alpha = 0.12f)))
    drawCircle(Color.White.copy(alpha = 0.35f), style = Stroke(width = 2f * 1.5f * k))
    drawRect(Color.White.copy(alpha = 0.6f), Offset.Zero, Size(size.width, 1.5f * k))
}
