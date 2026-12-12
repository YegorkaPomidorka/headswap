package com.yegorkapomidorka.headswap.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.math.roundToInt
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import com.yegorkapomidorka.headswap.BridgeService
import com.yegorkapomidorka.headswap.CarLifeState
import com.yegorkapomidorka.headswap.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.compose.foundation.Image
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

/**
 * Корень лаунчера: фон по теме, рейка у начала строки (слева; при арабском языке экран зеркален и рейка справа; кроме
 * полноэкранного YouTube) и область содержимого.
 */
@Composable
fun LauncherRoot(connected: Boolean) {
    val density = LocalDensity.current
    val model = LauncherModel
    // направление языка: до любого Ltr; по нему «Карта слева», окно Алисы и возврат из Ltr (LocaleDir)
    val localeDir = LocalLayoutDirection.current
    LaunchedEffect(Unit) {
        while (true) {
            model.status = withContext(Dispatchers.Default) { StatusReader.read(model.context, model.clock12h, model.dateMdy) }
            // режим фар от ГУ для темы «Авто»
            model.huTheme = CarLifeState.huTheme
            delay(1000)
        }
    }
    // состояние звонка и журнал: на главном потоке (PhoneStateListener берёт Looper потока создания)
    LaunchedEffect(Unit) {
        while (true) {
            PhoneController.tick(model.context)
            delay(1000)
        }
    }
    // «Включать музыку автоматически»: один раз на рабочий стол (новый дисплей = новая сессия), не на каждую рекомпозицию
    LaunchedEffect(connected) {
        if (connected) {
            delay(2000) // первый опрос сессий MusicController
            LauncherActions.autoplay()
        }
    }
    // шайба ГУ двигает фокус Compose этого окна
    val focusManager = LocalFocusManager.current
    DisposableEffect(focusManager) {
        LauncherKnob.attach(focusManager)
        onDispose { LauncherKnob.detach(focusManager) }
    }
    BoxWithConstraints(Modifier.fillMaxSize().knobTouchReset()) {
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val railSize = model.railSize
        val twelveHour = model.clock12h
        val spec = remember(w, h, railSize, twelveHour) { LauncherSpecs.forSize(w, h, railSize, twelveHour) }
        val metrics = remember(spec, density) { LauncherMetrics(spec, density) }
        // раскладка плашек в портрете своя ([LauncherModel.layout]): флаг ведёт модель, спека у каждого экрана своя
        SideEffect { model.portrait = spec.portrait }
        val pal = model.palette
        // обои - только в «Стекле»; null (нет обоев, файла, картинка ещё читается) = всё как без них: градиент и bgSolid справа от рейки
        val wallpaper = rememberWallpaper(model.railStyle == RailStyle.GLASS, model.wallpaper, model.wallpaperVer, w, h, model.context)
        // масштаб, с которым [WallpaperLayer] рисует картинку: карточкам настроек нужен тот же, иначе их вырезка уедет
        val wallpaperScale = remember(w, h, model.wallpaperBlur) {
            val minSide = minOf(w, h)
            WallpaperLogic.overscan(WallpaperLogic.blurPx(model.wallpaperBlur, minSide), minSide)
        }
        CompositionLocalProvider(LocalMetrics provides metrics, LocalAccent provides pal.accent, LocalPalette provides pal,
            LocalLocaleDirection provides localeDir,
            LocalWallpaperBackdrop provides wallpaper?.let { WallpaperBackdrop(it, w, h, wallpaperScale) }) {
            Box(Modifier.fillMaxSize().launcherBackground(pal)) {
                if (wallpaper != null && model.foreign == null) WallpaperLayer(wallpaper, model.wallpaperBlur, model.wallpaperDim, minOf(w, h))
                if (!connected) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Txt(stringResource(R.string.l_connecting), spec.f1, color = Pal.SEC)
                    }
                } else if (model.foreign != null) {
                    // чужой лаунчер: только его окно и наша панель навигации, без рейки и оверлеев звонка
                    ForeignRoot()
                } else {
                    // рейка у начала строки: слева, в RTL справа. «Карта слева» - физическая сторона (HomeScreen).
                    // Полноэкранный YouTube забирает и её место: выход - кнопкой самого YouTube (FullscreenApp)
                    val fullscreen = model.area is Area.App && EmbedHost.app.fullscreen
                    if (spec.portrait) {
                        // вертикальный экран: область на всю ширину, рейка снизу (h921); в «Стекле» - стеклянная полоса (ADR 0054)
                        Column(Modifier.fillMaxSize()) {
                            Box(Modifier.weight(1f).fillMaxWidth().onGloballyPositioned { model.areaRect = it.boundsInRoot() }) {
                                AreaContent()
                            }
                            if (!fullscreen) BottomRail(model.railStyle == RailStyle.GLASS)
                        }
                    } else Row(Modifier.fillMaxSize()) {
                        // «Стекло»: рейка прозрачная поверх общего фона, а область справа от неё - сплошной bgSolid без градиента;
                        // с обоями bgSolid не рисуем, иначе они закрыты
                        val glass = model.railStyle == RailStyle.GLASS
                        val railShown = !fullscreen && !model.railHidden
                        if (railShown) Rail(glass)
                        Box(Modifier.weight(1f).fillMaxHeight().then(if (glass && railShown && wallpaper == null) Modifier.background(pal.bgSolid) else Modifier)
                            .onGloballyPositioned { model.areaRect = it.boundsInRoot() }) {
                            AreaContent()
                        }
                    }
                    run {
                        // слои с пиксельными rect-ами (boundsInRoot + absoluteOffset) - физические: Box создаётся внутри Ltr,
                        // иначе в RTL он ставит детей от правого края и сдвиг уезжает на ширину слоя
                        Ltr {
                            Box(Modifier.fillMaxSize()) {
                                EmbedLayers()
                                HomeTileButtons() // ⇄ и «Слои» ленты - над живыми окнами плашек
                                NavHostOverlay() // шаблоны навигатора на своём хосте Car App - над его картой, в границах области
                                NavPlayerPlateOverlay() // плашка плеера над навигатором на весь экран (ADR 0063), под шторкой
                                Garland(spec) // гирлянда на нижнем краю строки статуса: над окнами плиток, под язычком и шторкой
                                NotificationsOverlay() // язычок и шторка уведомлений телефона из-под строки статуса; касания берёт только сам
                                AliceVoicePill() // скрытая Алиса: слушаю / думаю / говорю / маршрут - снизу по центру
                                VoiceSearchPill() // голосовой поиск в машинном виде навигатора - там же
                                // входящий звонок поверх чужого приложения или экрана без карточки «Телефон»
                                if (PhoneController.callState == CallState.RINGING && (model.area != Area.Home || spec.strip || model.layout.two)) {
                                    val r = metrics.dp(spec.radius)
                                    if (spec.portrait) {
                                        // над нижней рейкой, по ширине области, полный вид карточки; на главном звонок идёт
                                        // полосой вместо нижнего ряда (PortraitCallBar), сюда попадают остальные экраны
                                        Box(Modifier.fillMaxSize().padding(start = metrics.dp(spec.g), end = metrics.dp(spec.g),
                                            bottom = metrics.dp(spec.bottomRailH + spec.padBottom)),
                                            contentAlignment = Alignment.BottomCenter) {
                                            LocaleDir {
                                                PhoneCard(Modifier.fillMaxWidth().height(metrics.dp(spec.bottomRowH)), RoundedCornerShape(r),
                                                    compact = false)
                                            }
                                        }
                                    } else {
                                        // как нижняя полоса главного: прибита к низу справа, скругления только сверху
                                        Box(Modifier.fillMaxSize().padding(end = metrics.dp(spec.m)), contentAlignment = Alignment.BottomEnd) {
                                            LocaleDir {
                                                PhoneCard(Modifier.width(metrics.dp(spec.phone)).height(metrics.dp(spec.bottomH)),
                                                    RoundedCornerShape(topStart = r, topEnd = r))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        RemoveConfirm()
                    }
                }
            }
        }
    }
}

@Composable
private fun AreaContent() {
    when (LauncherModel.area) {
        Area.Home -> HomeScreen()
        Area.AllApps -> AllAppsScreen()
        Area.Picker -> PickerScreen()
        Area.Settings -> LauncherSettingsScreen()
        Area.Calls -> CallsScreen()
        Area.Players -> PlayersScreen()
        Area.Navigator, is Area.App -> EmbedAreaBackdrop()
    }
}


/**
 * Рейка на всю высоту (S-образно распределена) и под ней отдельный золотой блок навигации. Макет v2.
 * [glass] ([RailStyle.GLASS]; в портрете - [BottomRail]): одна стеклянная колонка на весь экран, вместо блока - круглая золотая линза.
 */
@Composable
private fun Rail(glass: Boolean) {
    val m = LocalMetrics.current
    val s = m.spec
    if (glass) {
        Box(Modifier.width(m.dp(s.rail)).fillMaxHeight().glassRail(s.t / 96f)) {
            // кнопки на тех же местах, что в сплошной рейке: верхняя часть - до зазора над рядом навигации
            Column(
                Modifier.fillMaxWidth().height(m.dp(s.h - s.navH - s.g)).padding(top = m.dp(s.g), bottom = m.dp(s.g8)),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) { RailItems(glass = true) }
            // разделитель посередине зазора между рядами плиток
            Box(Modifier.align(Alignment.TopCenter).offset(y = m.dp(s.dividerY)).width(m.dp(s.rb)).height(m.dp(maxOf(1, s.t / 96)))
                .background(Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.4f), Color.Transparent))))
            NavLens(Modifier.align(Alignment.TopCenter).offset(y = m.dp(s.lensTop)))
        }
        return
    }
    Column(Modifier.width(m.dp(s.rail)).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(m.dp(s.g))) {
        Column(
            Modifier.weight(1f).fillMaxWidth()
                .clip(RoundedCornerShape(bottomEnd = m.dp(s.radius))).background(Pal.SURFACE)
                .padding(top = m.dp(s.g), bottom = m.dp(s.g8)),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) { RailItems(glass = false) }
        NavBlock(Modifier.width(m.dp(s.rail)).height(m.dp(s.navH)), RoundedCornerShape(topEnd = m.dp(s.radius)))
    }
}

/** Содержимое рейки сверху вниз: часы, «Назад», лого, настройки, «Вид карточки». Одно и то же в сплошной и стеклянной. */
@Composable
private fun ColumnScope.RailItems(glass: Boolean) {
    val m = LocalMetrics.current
    val s = m.spec
    val accent = LocalAccent.current
    val status = LauncherModel.status
    if (s.clockInRail && !s.clockRailAmPm) Txt(status.time, s.f1, color = Pal.RAIL, weight = FontWeight.SemiBold, mono = true)
    // 12 ч: «9:05», под ним плашка AM/PM с золотой обводкой
    if (s.clockRailAmPm) Column(horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(m.dp(s.clockGap))) {
        Txt(status.time, s.f1, color = Pal.RAIL, weight = FontWeight.SemiBold, mono = true)
        Box(Modifier.height(m.dp(s.amPmPillH)).border(m.dp(s.amPmPillBorder), accent, RoundedCornerShape(m.dp(s.amPmPillH)))
            .padding(horizontal = m.dp(s.amPmPillPadH)), contentAlignment = Alignment.Center) {
            Txt(if (status.pm) "PM" else "AM", s.railAmPmFs, Modifier.wrapContentHeight(unbounded = true),
                color = accent, weight = FontWeight.Bold, mono = true)
        }
    }
    // «Средняя»: часы, золотая чёрточка и минуты столбиком; в «Маленькой» и «Обрезанной» часов нет
    if (s.clockStacked) {
        val parts = status.time.split(":", limit = 2)
        Column(Modifier.height(m.dp(s.clockH)), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(m.dp(s.clockGap))) {
            // строка Txt выше шрифта (lineHeight 1.15): центруем цифры в рамке clockHr, иначе зазоры у чёрточки разные
            Box(Modifier.height(m.dp(s.clockHr)), contentAlignment = Alignment.Center) {
                Txt(parts[0], s.clockHr, Modifier.wrapContentHeight(unbounded = true), color = Pal.RAIL,
                    weight = FontWeight.SemiBold, mono = true)
            }
            if (!s.clockAmPm) Box(Modifier.width(m.dp(s.sepW)).height(m.dp(s.sepH)).clip(RoundedCornerShape(m.dp(s.sepH))).background(accent))
            else {
                // 12 ч: «—PM—» на месте чёрточки; не влезает в ширину рейки - столбиком
                val dash = @Composable {
                    Box(Modifier.width(m.dp(s.amPmSepW)).height(m.dp(s.sepH)).clip(RoundedCornerShape(m.dp(s.sepH))).background(accent))
                }
                val label = @Composable {
                    Box(Modifier.height(m.dp(s.amPmFs)), contentAlignment = Alignment.Center) {
                        Txt(if (status.pm) "PM" else "AM", s.amPmFs, Modifier.wrapContentHeight(unbounded = true),
                            color = accent, weight = FontWeight.Bold, mono = true)
                    }
                }
                if (s.amPmInline) Ltr {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(m.dp(s.clockGap))) {
                        dash(); label(); dash()
                    }
                } else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(m.dp(s.clockGap))) {
                    dash(); label(); dash()
                }
            }
            Box(Modifier.height(m.dp(s.clockHr)), contentAlignment = Alignment.Center) {
                Txt(parts.getOrElse(1) { "" }, s.clockHr, Modifier.wrapContentHeight(unbounded = true), color = Pal.SEC2,
                    weight = FontWeight.SemiBold, mono = true)
            }
        }
    }
    RailBackButton()
    RailLogoButton(glass)
    RailGearButton()
    // «Вид карточки» в рейке; в ленте с обычной рейкой - стеклянная кнопка в углу большой плашки (HomeTileButtons)
    if (s.cardViewInRail) CardViewButton(s.rb, s.ric, Color.Transparent, Pal.SEC2)
}

/**
 * Стекло рейки поверх общего фона: белый градиент под 170° (0.18 -> 0.06 -> 0.03 -> 0.10), светлая линия по краю у
 * области и мягкое свечение рядом с ней (в RTL край слева). [k] - масштаб от макета 1280x720, px макета в px экрана.
 */
private fun Modifier.glassRail(k: Float): Modifier = drawBehind {
    val w = size.width
    val h = size.height
    val rad = Math.toRadians(170.0)
    val dx = kotlin.math.sin(rad).toFloat()
    val dy = (-kotlin.math.cos(rad)).toFloat()
    val len = kotlin.math.abs(w * dx) + kotlin.math.abs(h * dy)
    val c = Offset(w / 2, h / 2)
    drawRect(Brush.linearGradient(
        0f to Color.White.copy(alpha = 0.18f), 0.28f to Color.White.copy(alpha = 0.06f),
        0.72f to Color.White.copy(alpha = 0.03f), 1f to Color.White.copy(alpha = 0.10f),
        start = Offset(c.x - dx * len / 2, c.y - dy * len / 2), end = Offset(c.x + dx * len / 2, c.y + dy * len / 2)))
    val rtl = layoutDirection == LayoutDirection.Rtl
    val glow = 8f * k
    val line = 1.5f * k
    // свечение: от кромки внутрь на 8px, белый 0.18 -> 0
    val edge = if (rtl) 0f else w
    val inner = if (rtl) glow else w - glow
    drawRect(Brush.horizontalGradient(listOf(Color.White.copy(alpha = 0.18f), Color.White.copy(alpha = 0f)), startX = edge, endX = inner),
        topLeft = Offset(if (rtl) 0f else w - glow, 0f), size = Size(glow, h))
    drawRect(Color.White.copy(alpha = 0.5f), Offset(if (rtl) 0f else w - line, 0f), Size(line, h))
}

/**
 * Стекло нижней рейки портрета: то же, что [glassRail], повёрнутое к верхнему краю - белый градиент сверху вниз,
 * светлая линия по верхней кромке и свечение под ней.
 */
private fun Modifier.glassBottom(k: Float): Modifier = drawBehind {
    val w = size.width
    drawRect(Brush.verticalGradient(
        0f to Color.White.copy(alpha = 0.18f), 0.3f to Color.White.copy(alpha = 0.06f),
        0.7f to Color.White.copy(alpha = 0.03f), 1f to Color.White.copy(alpha = 0.10f)))
    val glow = 8f * k
    drawRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.18f), Color.White.copy(alpha = 0f)), startY = 0f, endY = glow),
        size = Size(w, glow))
    drawRect(Color.White.copy(alpha = 0.5f), Offset.Zero, Size(w, 1.5f * k))
}

/** Доля размера иконки, на которую центр масс стрелки Ico.NAV смещён от центра: 1.67 / 24. */
private const val NAV_MASS_SHIFT = 1.67f / 24f

/**
 * Круглая кнопка навигации стеклянной рейки: диаметр rb. Внутри - значок выбранного навигатора (круглая обрезка),
 * сменил карту в настройках - сменился и значок; пока значка нет - нейтральный круг со стрелкой. Тап - как у [NavBlock].
 */
@Composable
private fun NavLens(modifier: Modifier) {
    val m = LocalMetrics.current
    val s = m.spec
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // navigatorPkg - состояние модели: после смены карты кнопка перерисовывается сама
    val navPkg = LauncherModel.navigatorPkg
    val navIcon by produceState<ImageBitmap?>(initialValue = null, navPkg) {
        value = navPkg?.let { pkg ->
            withContext(Dispatchers.IO) {
                runCatching {
                    val d = ctx.packageManager.getApplicationIcon(pkg)
                    android.graphics.Bitmap.createBitmap(128, 128, android.graphics.Bitmap.Config.ARGB_8888).also { b ->
                        d.setBounds(0, 0, 128, 128); d.draw(android.graphics.Canvas(b))
                    }.asImageBitmap()
                }.getOrNull()
            }
        }
    }
    Pressable(
        // без золотого диска: кнопка - это сам круглый значок выбранного навигатора
        modifier.size(m.dp(s.rb)).clip(CircleShape),
        description = stringResource(R.string.l_navigation), onTap = { LauncherActions.openNavigator() },
        focusShape = CircleShape, ringColor = Color.White,
    ) { pressed ->
        if (pressed) Box(Modifier.matchParentSize().background(Color(0x33000000)))
        Box(Modifier.matchParentSize(), contentAlignment = Alignment.Center) {
            val img = navIcon
            if (img != null) {
                Image(img, null, Modifier.fillMaxSize().clip(CircleShape))
            } else {
                // значок ещё не прочитан или навигатор не выбран: нейтральный круг со стрелкой, без акцента
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f)))
                SvgIcon(Ico.NAV, (s.rb * 0.52f).roundToInt(), Color.White, fill = true,
                    modifier = Modifier.graphicsLayer { translationX = -size.width * NAV_MASS_SHIFT; translationY = size.height * NAV_MASS_SHIFT })
            }
        }
    }
}

/** «Назад» виден всегда: белый везде, кроме главного, где идти некуда (серый, без анимации). */
@Composable
private fun RailBackButton() {
    val s = LocalMetrics.current.spec
    val canBack = BackNav.enabled(LauncherModel.area)
    val back = rememberPressAnim(600)
    RoundButton(s.rb, stringResource(R.string.l_back), onTap = { LauncherActions.embeddedBack() }, enabled = canBack,
        onPress = back::play) {
        BackIcon(s.backIc, if (canBack) Pal.RAIL else LocalPalette.current.backOff) { back.progress }
    }
}

/** Лого: на главном - «Все приложения», на любом другом экране - домой; долгое нажатие - в меню ГУ (h1061). */
@Composable
private fun RailLogoButton(glass: Boolean = false) {
    val s = LocalMetrics.current.spec
    val accent = LocalAccent.current
    val logo = rememberPressAnim(1000)
    val home = LauncherModel.area == Area.Home
    val ctx = LocalContext.current
    RoundButton(s.rb, stringResource(if (home) R.string.l_all_apps else R.string.l_home), onTap = { LauncherActions.logo() },
        onLong = { BridgeService.requestHuDesktop(ctx) }, longMs = PressLogic.LONG_HU_EXIT_MS, onPress = logo::play) {
        // в стекле золотого свечения за лого нет: он белый, как остальные значки
        Box(Modifier.matchParentSize().then(if (glass) Modifier else Modifier.drawBehind {
            // как CSS circle farthest-corner: радиус 0.707 стороны, стопы 0 / 40% / 70%
            drawCircle(Brush.radialGradient(
                0f to accent.copy(alpha = 0.6f), 0.4f to accent.copy(alpha = 0.25f), 0.7f to accent.copy(alpha = 0f),
                center = center, radius = size.minDimension * 0.7071f))
        }), contentAlignment = Alignment.Center) {
            LogoIcon(s.logoIn, Pal.RAIL) { logo.progress }
        }
    }
}

/** На экране настроек шестерёнка подсвечена: текущий экран. */
@Composable
private fun RailGearButton() {
    val s = LocalMetrics.current.spec
    val accent = LocalAccent.current
    val gear = rememberPressAnim(900)
    val inSettings = LauncherModel.area == Area.Settings
    RoundButton(s.rb, stringResource(R.string.l_settings), onTap = { LauncherActions.openSettings() }, onPress = gear::play,
        background = if (inSettings) accent.copy(alpha = 0.32f) else Color.Transparent) {
        GearIcon(s.ric, if (inSettings) Pal.RAIL else Pal.SEC2) { gear.progress }
    }
}

/** Блок навигации акцентом: под рейкой слева, в портрете - справа в нижней рейке. [shape] - скругление угла у края. */
@Composable
private fun NavBlock(modifier: Modifier, shape: Shape) {
    val s = LocalMetrics.current.spec
    val accent = LocalAccent.current
    Pressable(
        modifier.clip(shape).background(accent),
        description = stringResource(R.string.l_navigation), onTap = { LauncherActions.openNavigator() },
        // на золоте золотая рамка не видна
        focusShape = shape, ringColor = Color.White,
    ) { pressed ->
        if (pressed) Box(Modifier.matchParentSize().background(Color(0x33000000)))
        Box(Modifier.matchParentSize(), contentAlignment = Alignment.Center) {
            SvgIcon(Ico.NAV, s.icBig, Pal.onAccent(accent), fill = true)
        }
    }
}

/**
 * Нижняя рейка портрета (h921): слева панель цвета карточек с «Назад», лого, настройками, «Видом карточки» и громкостью
 * «−»/«+» (капсула), справа блок навигации шириной рейки. Скругление сверху, прибита к низу экрана.
 * [glass] ([RailStyle.GLASS]): одна стеклянная полоса на всю ширину, навигация - золотая линза у правого края (ADR 0054).
 */
@Composable
private fun BottomRail(glass: Boolean) {
    val m = LocalMetrics.current
    val s = m.spec
    if (glass) {
        Row(Modifier.fillMaxWidth().height(m.dp(s.bottomRailH)).glassBottom(s.t / 96f).padding(horizontal = m.dp(s.g)),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            RailBackButton()
            RailLogoButton(glass = true)
            RailGearButton()
            CardViewButton(s.rb, s.ric, Color.Transparent, Pal.SEC2)
            VolumeGroup()
            // разделитель перед линзой, как в боковой стеклянной рейке
            Box(Modifier.width(m.dp(maxOf(1, s.t / 96))).height(m.dp(s.rb * 3 / 4))
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.4f), Color.Transparent))))
            NavLens(Modifier)
        }
        return
    }
    val r = m.dp(s.radius)
    val top = RoundedCornerShape(topStart = r, topEnd = r)
    Row(Modifier.fillMaxWidth().height(m.dp(s.bottomRailH)).padding(horizontal = m.dp(s.g)),
        horizontalArrangement = Arrangement.spacedBy(m.dp(s.g))) {
        Row(Modifier.weight(1f).fillMaxHeight().clip(top).background(Pal.SURFACE),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceAround) {
            RailBackButton()
            RailLogoButton()
            RailGearButton()
            CardViewButton(s.rb, s.ric, Color.Transparent, Pal.SEC2)
            VolumeGroup()
        }
        NavBlock(Modifier.width(m.dp(s.rail)).fillMaxHeight(), top)
    }
}

/** «−» и «+» громкости медиа в одной капсуле: тот же ±1 шаг, что у жеста двумя пальцами ([LauncherActions.adjustVolume]). */
@Composable
private fun VolumeGroup() {
    val m = LocalMetrics.current
    val s = m.spec
    Row(Modifier.clip(RoundedCornerShape(50)).background(Pal.SURFACE_HI).padding(horizontal = m.dp(s.b4)),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(m.dp(s.b4))) {
        RoundButton(s.volBtn, stringResource(R.string.l_volume_down), onTap = { LauncherActions.adjustVolume(-1) }) {
            SvgIcon(Ico.VOLUME_DOWN, (s.volBtn * 0.45f).toInt(), Pal.RAIL)
        }
        RoundButton(s.volBtn, stringResource(R.string.l_volume_up), onTap = { LauncherActions.adjustVolume(1) }) {
            SvgIcon(Ico.VOLUME_UP, (s.volBtn * 0.45f).toInt(), Pal.RAIL)
        }
    }
}

/** «Вид карточки навигации»: на рейке прозрачная, в ленте - стеклянная на карте. По DOWN падает новая плитка. */
@Composable
fun CardViewButton(sizePx: Int, iconPx: Int, background: Color, color: Color, modifier: Modifier = Modifier) {
    val anim = rememberPressAnim(700)
    RoundButton(sizePx, stringResource(R.string.l_card_view), onTap = { LauncherActions.cycleCardView() }, modifier = modifier,
        background = background, onPress = anim::play) {
        LayersIcon(iconPx, color) { anim.progress }
    }
}

/**
 * Строка статуса справа сверху: дата, Bluetooth, Wi-Fi, сеть, громкость медиа. Ничего не нажимается, погоды нет.
 * Стоит на сплошной полосе цвета панелей темы от рейки до края экрана и от верха: фон рисуется за отступами родителя
 * (все три экрана со строкой - start g, top g8, end m). Нижний край полосы уходит в модель: к нему крепится язычок
 * уведомлений ([NotificationsOverlay]); золотая полоска живёт там же, по центру области.
 */
@Composable
fun StatusBar(title: String? = null, showNet: Boolean = true) {
    val m = LocalMetrics.current
    val s = m.spec
    val st = LauncherModel.status
    val model = LauncherModel
    val bar = LocalPalette.current.bar
    if (model.hideStatusBar) {
        // строка скрыта (Для разработчиков): полосы и значков нет, остаётся только заголовок экрана; чёлка уведомлений - от верха экрана
        DisposableEffect(Unit) { model.statusBottom = null; model.statusSlot = true; onDispose { model.statusSlot = false } }
        if (title != null) Row(Modifier.fillMaxWidth().height(m.dp(s.statusH)), verticalAlignment = Alignment.CenterVertically) {
            Txt(title, s.statusFs, Modifier.weight(1f), color = Pal.TEXT, weight = FontWeight.SemiBold)
        }
        return
    }
    DisposableEffect(Unit) { onDispose { model.statusBottom = null; model.statusBusyX = emptyList() } }
    val glassStatus = homeGlassStyle
    // где на строке текст: полоска уведомлений встаёт над стыком плиток и наезжала на дату (Vezel, 08.11)
    var timeX by remember { mutableStateOf<ClosedFloatingPointRange<Float>?>(null) }
    var iconsX by remember { mutableStateOf<ClosedFloatingPointRange<Float>?>(null) }
    var titleX by remember { mutableStateOf<ClosedFloatingPointRange<Float>?>(null) }
    LaunchedEffect(timeX, iconsX, titleX) { model.statusBusyX = listOfNotNull(timeX, titleX, iconsX) }
    fun Modifier.busy(set: (ClosedFloatingPointRange<Float>) -> Unit) =
        onGloballyPositioned { val b = it.boundsInRoot(); set(b.left..b.right) }
    Row(
        Modifier.fillMaxWidth().height(m.dp(s.statusH))
            .onGloballyPositioned { model.statusBottom = it.boundsInRoot().top - s.g8 + s.statusBandH }
            .drawBehind {
                // отступ start (g) у рейки, end (m) у края экрана; в RTL рейка справа - полоса выходит влево на m
                // в портрете рейки сбоку нет: поля с обеих сторон экранные (g и padEnd)
                val rtl = layoutDirection == LayoutDirection.Rtl
                val left = if (rtl) s.padEnd else s.g
                val right = if (rtl) s.g else s.padEnd
                if (!glassStatus) drawRect(bar, Offset(-left.toFloat(), -s.g8.toFloat()), Size(size.width + left + right, s.statusBandH.toFloat()))
                // в стекле сплошной полосы нет: строка лежит прямо на фоне (Егор 20.11); вид в стекле решаем в макете
            }
            // строка по центру полосы: родитель опускает её на g8, полоса ниже строки на 3/4 g8
            .offset(y = -m.dp(s.g8 / 4))
            // стекло, вариант Г (макет 20.11): полосы нет, текст и значки приглушены до 70%, чтобы не спорили с плитками
            .then(if (glassStatus) Modifier.graphicsLayer { alpha = 0.7f } else Modifier),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(m.dp(s.g), Alignment.End),
    ) {
        // в узкой рейке часов нет: время слева, прижато к краю (перед заголовком, если он есть)
        if (s.clockInStatus) {
            // 12 ч: «9:17 PM», AM/PM тем же кеглем, золотом (вариант J, Егор 16.11)
            if (s.twelveHour) Ltr {
                Row(Modifier.busy { timeX = it }, horizontalArrangement = Arrangement.spacedBy(m.dp(maxOf(4, s.statusFs / 4)))) {
                    Txt(st.time, s.statusFs, color = Pal.TEXT, weight = FontWeight.SemiBold, mono = true)
                    Txt(if (st.pm) "PM" else "AM", s.statusFs, color = LocalAccent.current, weight = FontWeight.SemiBold, mono = true)
                }
            } else Txt(st.time, s.statusFs, Modifier.busy { timeX = it }, color = Pal.TEXT, weight = FontWeight.SemiBold, mono = true)
            if (title == null) Spacer(Modifier.weight(1f))
        }
        // заголовок экрана у начала (слева; в RTL справа), статус у конца; сам ряд значков всегда слева направо (создан внутри Ltr)
        // ширину самого текста заголовка - в занятое: на экранах без стыка (настройки) полоска уведомлений встаёт к левому краю
        if (title != null) Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            Txt(title, s.statusFs, Modifier.busy { titleX = it }, color = Pal.TEXT, weight = FontWeight.SemiBold)
        }
        Ltr { Box(Modifier.busy { iconsX = it }) { StatusIcons(st, showNet, model.showBattery) } }
    }
}

/** Дата, Bluetooth, Wi-Fi, сеть, громкость и заряд телефона: порядок слева направо при любом языке ([Ltr] снаружи, чтобы ряд создался в нём). */
@Composable
private fun StatusIcons(st: StatusInfo, showNet: Boolean, showBattery: Boolean) {
    val m = LocalMetrics.current
    val s = m.spec
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(m.dp(s.g))) {
        Txt(st.date, s.statusFs, color = Pal.SEC2)
        SvgIcon(Ico.BT, s.statusFs, if (st.bluetooth) Pal.SEC2 else Pal.SEC2.copy(alpha = 0.3f))
        SvgIcon(Ico.WIFI, s.statusFs, if (st.wifi) Pal.SEC2 else Pal.SEC2.copy(alpha = 0.3f))
        // сеть с уровнем сигнала - здесь, рядом с Wi-Fi, а не в рейке
        if (showNet && st.signal >= 0) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(m.dp(s.g4))) {
            VectorIcon(VIco.signal(st.signal), 24f, s.statusFs, Pal.SEC2)
            Txt(st.net, s.statusFs, color = Pal.SEC2)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(m.dp(s.g4))) {
            SvgIcon(Ico.VOLUME, s.statusFs, Pal.SEC2)
            Txt(st.volume.toString(), s.statusFs, color = Pal.SEC2)
        }
        // заряд телефона в конце ряда: цифра внутри батарейки, молния справа - на зарядке.
        // Нет данных или выключено в «Вид» - ничего не рисуем
        if (showBattery && st.battery >= 0) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(m.dp(s.g4))) {
            BatteryBadge(st.battery, s.statusFs, Pal.SEC2)
            if (st.charging) VectorIcon(VIco.BOLT, 24f, s.statusFs, Pal.SEC2)
        }
    }
}

/** Батарейка с цифрой заряда внутри (без «%»): контур со скруглением и «носик» справа. Высота - [fs], ширина - 2·fs. */
@Composable
private fun BatteryBadge(percent: Int, fs: Int, color: Color) {
    val m = LocalMetrics.current
    val nub = maxOf(2, fs / 9)
    Box(
        Modifier.width(m.dp(fs * 2)).height(m.dp(fs)).drawBehind {
            val sw = maxOf(1.5f, size.height / 11f)
            val nubW = nub * size.width / (fs * 2)
            val bodyW = size.width - nubW - sw
            drawRoundRect(color, Offset(sw / 2, sw / 2), Size(bodyW - sw / 2, size.height - sw),
                androidx.compose.ui.geometry.CornerRadius(size.height * 0.25f),
                style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
            val nubH = size.height * 0.36f
            drawRoundRect(color, Offset(bodyW + sw * 0.5f, (size.height - nubH) / 2), Size(nubW, nubH),
                androidx.compose.ui.geometry.CornerRadius(nubW / 2))
        }.padding(end = m.dp(nub)),
        contentAlignment = Alignment.Center,
    ) {
        Txt(percent.toString(), (fs * 0.68f).toInt(), color = color, weight = FontWeight.SemiBold)
    }
}
