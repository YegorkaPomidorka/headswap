package com.yegorkapomidorka.headswap.launcher

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import com.yegorkapomidorka.headswap.R
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Стеклянная подложка чипа плееров (и кнопки «Вид карточки» на карте в ленте): rgba(14,20,26,.33), обводка белым .16. */
val GlassBg = Color(14, 20, 26, 84)
val GlassBorder = Color(1f, 1f, 1f, 0.16f)

/** Фон без обложки (макет v2): диагональный градиент 150deg, поверх светлое и красно-оранжевое пятна; цвета следуют акценту ([MusicColors]). */
private fun Modifier.musicBackground(mc: MusicColors): Modifier = drawBehind {
    val w = size.width
    val h = size.height
    drawRect(mc.base)
    val rad = Math.toRadians(150.0)
    val dx = sin(rad).toFloat()
    val dy = (-cos(rad)).toFloat()
    val len = abs(w * dx) + abs(h * dy)
    val c = Offset(w / 2, h / 2)
    drawRect(Brush.linearGradient(
        0f to mc.gradFrom, 1f to mc.gradTo,
        start = Offset(c.x - dx * len / 2, c.y - dy * len / 2), end = Offset(c.x + dx * len / 2, c.y + dy * len / 2)))
    // CSS circle: радиус до дальнего угла, пятно гаснет на stop этого радиуса
    fun spot(fx: Float, fy: Float, color: Color, alpha: Float, stop: Float) {
        val cx = w * fx
        val cy = h * fy
        val r = hypot(max(cx, w - cx), max(cy, h - cy))
        drawRect(Brush.radialGradient(
            0f to color.copy(alpha = alpha), stop to color.copy(alpha = 0f), 1f to color.copy(alpha = 0f),
            center = Offset(cx, cy), radius = r))
    }
    spot(0.28f, 0.22f, mc.spotA, 0.9f, 0.42f)
    spot(0.82f, 0.68f, mc.spotB, 0.85f, 0.48f)
}

/**
 * Карточка музыки: фон или обложка, справа сверху чип плееров, внизу название и исполнитель,
 * под ними прогресс волной (если плеер отдал длительность) и prev / play-pause / next.
 */
@Composable
fun MusicCard(modifier: Modifier, compact: Boolean = false) {
    val model = LauncherModel
    val m = LocalMetrics.current
    val s = m.spec
    MusicPolling()
    val st = MusicController.state
    val player = st.pkg ?: model.selectedPlayer
    val colors = MusicColors.of(LocalAccent.current)
    // «Стекло»: только кромка поверх обложки, сама обложка и затемнение не меняются
    CardBox(modifier.homeGlassEdge(RoundedCornerShape(m.dp(s.radius)), s.t / 96f), background = Color.Transparent) {
        if (compact) {
            // 压缩态：封面上、歌名歌手、下一行三个键；只压尺寸，不删内容。
            MusicBodyCompact(MusicController.state, MusicController.state.pkg ?: model.musicPlayer)
            return@CardBox
        }
        MusicCardBody(st, player, colors)
    }
}

/**
 * Опрос сессий плеера раз в секунду, пока на экране карточка музыки или плашка плеера над навигатором ([NavPlayerPlate]),
 * и выбор плеера чипа по тому, что играет. Без него [MusicController.state] стоит на месте.
 */
@Composable
fun MusicPolling() {
    val model = LauncherModel
    val ctx = model.context
    // плееры чипа: только их сессии попадают в карточку (Telegram, Teams - нет); второй слот без закрепления - любой онлайн
    val chip = PlayerChip.slots(model.installedPackages, model.musicPlayer, model.lastOnlinePlayer, model.localPlayer,
        model.onlinePlayer, model.onlinePlayers).mapNotNull { it.pkg }.toSet() +
        listOfNotNull(model.lastLocalPlayer) + (if (model.onlinePlayer == null) model.onlinePlayers else emptyList())
    LaunchedEffect(model.selectedPlayer, chip) {
        MusicController.launchApp = { LauncherActions.openPlayerApp(it) }
        while (true) {
            withContext(Dispatchers.Default) { MusicController.refresh(ctx, model.selectedPlayer, chip) }
            delay(1000)
        }
    }
    val st = MusicController.state
    // играет онлайн-плеер - он и становится вторым слотом чипа
    LaunchedEffect(st.pkg) { model.noteOnlinePlayer(st.pkg) }
    // заиграл другой плеер чипа (Я.Музыку включили на телефоне) - выбор переключается на него и запоминается
    LaunchedEffect(st.pkg, st.playing) {
        val pkg = st.pkg
        if (st.playing && pkg != null && pkg != model.selectedPlayer && pkg in chip) LauncherActions.adoptPlayer(pkg)
    }
}

@Composable
private fun BoxScope.MusicCardBody(st: MusicState, player: String?, colors: MusicColors) {
    val model = LauncherModel
    val m = LocalMetrics.current
    val s = m.spec
    val ctx = model.context
    run {
        Box(Modifier.fillMaxSize().musicBackground(colors))
        if (s.portrait) {
            MusicBodyPortrait(st, player, colors)
            return@run
        }
        if (st.art == null) {
            // нота лежит у золотого пятна фона, а оно нарисовано физически: Ltr, чтобы в RTL нота не уезжала от него
            Ltr {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    SvgIcon(Ico.MUSIC, s.cover, Pal.WHITE.copy(alpha = 0.3f), stroke = 1.2f,
                        modifier = Modifier.offset(maxWidth * 0.32f, maxHeight * 0.22f))
                }
            }
        }
        st.art?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        // затемнение под текст: сверху .55, к 38% .25, внизу .82
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
            0f to Color(8, 11, 15, 140), 0.38f to Color(8, 11, 15, 64), 1f to Color(8, 11, 15, 209))))
        // тап по телу открывает приложение плеера на весь экран справа от рейки
        Pressable(Modifier.fillMaxSize(), description = stringResource(R.string.l_music_players), onTap = { LauncherActions.openMusicApp() }) {}
        PlayerChipColumn(Modifier.align(Alignment.TopEnd).padding(end = m.dp(s.g8), top = m.dp(s.g8)))
        // волна между текстом и кнопками; текст поднимается на её высоту
        val progress = st.progress.takeIf { st.hasSession }
        if (progress != null) {
            WaveProgress(progress, st.playing, Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .padding(start = m.dp(s.g), end = m.dp(s.g), bottom = m.dp(s.t + s.g8)).height(m.dp(s.g8)))
        }
        Column(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = m.dp(s.g), end = m.dp(s.g),
                bottom = m.dp(s.titleB + if (progress != null) s.g8 else 0)),
            verticalArrangement = Arrangement.spacedBy(m.dp(s.g4)),
        ) {
            // лента 1280x480: обложка узкая (290T/96), крупный шрифт резал «Ничего не играет» (Егор 09.11) - на ступень мельче
            val titleFs = if (s.strip) s.f2 else s.f1
            val subFs = if (s.strip) s.appLbl else s.f2
            val titleLines = if (s.strip) 2 else 1
            when {
                !st.access -> Txt(stringResource(R.string.l_music_no_access), s.fs, color = Pal.SEC2, maxLines = 4)
                st.hasSession -> {
                    Txt(st.title, titleFs, weight = FontWeight.Bold, maxLines = titleLines)
                    Txt(st.artist, subFs, color = Color(0xFFD9DEF5))
                }
                else -> {
                    Txt(stringResource(R.string.l_music_idle), titleFs, weight = FontWeight.Bold, maxLines = titleLines)
                    player?.let { Txt(LauncherModel.packageLabel(it), subFs, color = Color(0xFFD9DEF5)) }
                }
            }
        }
        // prev / play / next всегда слева направо, как значки плеера: ряд создаётся внутри Ltr
        Ltr {
            Row(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = m.dp(s.g8)).height(m.dp(s.t)),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                if (st.hasSession) {
                    RoundButton(s.tp, stringResource(R.string.l_prev), onTap = { MusicController.previous() }) {
                        SvgIcon(Ico.PREV, s.tpIc, Pal.WHITE, fill = true)
                    }
                }
                if (st.hasSession || (st.access && player != null)) {
                    RoundButton(s.t, stringResource(if (st.playing) R.string.l_pause else R.string.l_play),
                        onTap = { MusicController.playPause(ctx, player) }, background = Color(0x29FFFFFF)) {
                        SvgIcon(if (st.playing) Ico.PAUSE else Ico.PLAY, s.ic, Pal.WHITE, fill = true)
                    }
                }
                if (st.hasSession) {
                    RoundButton(s.tp, stringResource(R.string.l_next), onTap = { MusicController.next() }) {
                        SvgIcon(Ico.NEXT, s.tpIc, Pal.WHITE, fill = true)
                    }
                }
            }
        }
    }
}

/**
 * Карточка музыки в портрете (h921, макет Main.dc.html): на всю ширину, обложка квадратом слева, справа название (F1),
 * исполнитель (F2) и prev / play / next; чип плееров остаётся в правом верхнем углу.
 */
@Composable
private fun BoxScope.MusicBodyPortrait(st: MusicState, player: String?, colors: MusicColors) {
    val model = LauncherModel
    val m = LocalMetrics.current
    val s = m.spec
    val ctx = model.context
    // тап по телу открывает приложение плеера, как в горизонтали
    Pressable(Modifier.fillMaxSize(), description = stringResource(R.string.l_music_players), onTap = { LauncherActions.openMusicApp() }) {}
    Row(Modifier.fillMaxSize().padding(m.dp(s.g)), horizontalArrangement = Arrangement.spacedBy(m.dp(s.g8 * 2))) {
        Box(
            Modifier.size(m.dp(s.musicCover)).clip(RoundedCornerShape(m.dp(s.radius * 3 / 4)))
                .background(Brush.linearGradient(listOf(colors.spotA, colors.spotB))),
            contentAlignment = Alignment.Center,
        ) {
            val art = st.art
            if (art != null) Image(art, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else SvgIcon(Ico.MUSIC, s.musicCover / 3, colors.noteInk, stroke = 2.2f)
        }
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween) {
            // справа от текста место под чип плееров
            Column(Modifier.padding(end = m.dp(s.pcB + s.g8))) {
                when {
                    !st.access -> Txt(stringResource(R.string.l_music_no_access), s.fs, color = Pal.SEC2, maxLines = 3)
                    st.hasSession -> {
                        Txt(st.title, s.f1, weight = FontWeight.Bold)
                        Txt(st.artist, s.f2, color = Color(0xFFD9DEF5))
                    }
                    else -> {
                        Txt(stringResource(R.string.l_music_idle), s.f1, weight = FontWeight.Bold)
                        player?.let { Txt(LauncherModel.packageLabel(it), s.f2, color = Color(0xFFD9DEF5)) }
                    }
                }
                // волна под исполнителем, а не отдельным ребёнком SpaceBetween - иначе повиснет посередине
                st.progress.takeIf { st.hasSession }?.let {
                    WaveProgress(it, st.playing, Modifier.padding(top = m.dp(s.g8)).fillMaxWidth().height(m.dp(s.g8)))
                }
            }
            // prev / play / next всегда слева направо, как значки плеера
            Ltr {
                Row(Modifier.height(m.dp(s.t)), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(m.dp(s.g * 7 / 5))) {
                    if (st.hasSession) {
                        RoundButton(s.tp, stringResource(R.string.l_prev), onTap = { MusicController.previous() }, background = Color(0x1FFFFFFF)) {
                            SvgIcon(Ico.PREV, s.tpIc, Pal.WHITE, fill = true)
                        }
                    }
                    if (st.hasSession || (st.access && player != null)) {
                        RoundButton(s.t, stringResource(if (st.playing) R.string.l_pause else R.string.l_play),
                            onTap = { MusicController.playPause(ctx, player) }, background = LocalAccent.current) {
                            SvgIcon(if (st.playing) Ico.PAUSE else Ico.PLAY, s.ic, Pal.onAccent(LocalAccent.current), fill = true)
                        }
                    }
                    if (st.hasSession) {
                        RoundButton(s.tp, stringResource(R.string.l_next), onTap = { MusicController.next() }, background = Color(0x1FFFFFFF)) {
                            SvgIcon(Ico.NEXT, s.tpIc, Pal.WHITE, fill = true)
                        }
                    }
                }
            }
        }
    }
    PlayerChipColumn(Modifier.align(Alignment.TopEnd).padding(end = m.dp(s.g8), top = m.dp(s.g8)))
}

/**
 * Чип плееров вертикально в правом верхнем углу: свой плеер («нота») и последний онлайн-плеер. Выбранный слот -
 * полупрозрачное золото, остальные - белый на 55%. Долгий тап по «ноте» - список всех плееров.
 */
@Composable
private fun PlayerChipColumn(modifier: Modifier) {
    val model = LauncherModel
    val m = LocalMetrics.current
    val s = m.spec
    val accent = LocalAccent.current
    val slots = PlayerChip.slots(model.installedPackages, model.musicPlayer, model.lastOnlinePlayer, model.localPlayer, model.onlinePlayer,
        model.onlinePlayers)
    val shape = RoundedCornerShape(m.dp(s.pcB))
    // backdrop-blur макета в Compose не повторить (blur размывает своё содержимое, а не фон) - только стекло и обводка
    Column(
        modifier.clip(shape).background(GlassBg).border(m.dp(1), GlassBorder, shape).padding(m.dp(s.b4)),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(m.dp(s.b4)),
    ) {
        for (slot in slots) {
            val fg = Pal.WHITE.copy(alpha = if (slot.selected) 0.9f else 0.55f)
            val bg = if (slot.selected) accent.copy(alpha = 0.32f) else Color.Transparent
            val desc = when (slot.kind) {
                PlayerChip.Kind.PHONE -> stringResource(R.string.l_player_mine)
                PlayerChip.Kind.YANDEX -> stringResource(R.string.l_player_yandex)
                PlayerChip.Kind.YT_MUSIC -> stringResource(R.string.l_player_ytm)
                PlayerChip.Kind.VK -> stringResource(R.string.l_player_vk)
                PlayerChip.Kind.APP -> LauncherModel.packageLabel(slot.pkg!!)
            }
            RoundButton(
                s.pcB, desc, background = bg,
                onTap = { if (slot.pkg == null) LauncherActions.choosePhonePlayer() else LauncherActions.choosePlayer(slot.pkg) },
                onLong = if (slot.kind == PlayerChip.Kind.PHONE) ({ LauncherActions.openPlayers() }) else null,
            ) {
                // иконка выбранного приложения; «любой плеер» без закрепления - последний свой, что выбирали или слушали
                val iconPkg = slot.pkg ?: model.lastLocalPlayer
                val icon = iconPkg?.let { rememberPackageIcon(it) }
                if (icon != null) {
                    Image(icon, null, Modifier.size(m.dp(s.pcApp)).clip(CircleShape).alpha(if (slot.selected) 1f else 0.55f))
                } else when (slot.kind) {
                    PlayerChip.Kind.PHONE, PlayerChip.Kind.APP -> SvgIcon(Ico.MUSIC, s.pcIc, fg, stroke = 2.4f)
                    PlayerChip.Kind.YANDEX -> Txt("Я", s.pcIc, color = fg, weight = FontWeight.Bold)
                    PlayerChip.Kind.YT_MUSIC -> VectorIcon(VIco.YT_MUSIC, 24f, s.pcIc, fg)
                    PlayerChip.Kind.VK -> Txt("VK", s.pcVk, color = fg, weight = FontWeight.Bold)
                }
            }
        }
    }
}

/**
 * Прогресс трека волной, как в Android Auto (h1449): серая неподвижная синусоида на всю длину, белая по ней закрывает пройденное.
 * На паузе волна выпрямляется. Рисуется слева направо, как кнопки плеера.
 */
@Composable
private fun WaveProgress(progress: Float, playing: Boolean, modifier: Modifier) {
    // край шагает раз в секунду (опрос) без анимации: плавный ход перерисовывал стол каждый кадр и гнал видео в ГУ
    val amp by animateFloatAsState(if (playing) 1f else 0f, tween(400), label = "waveAmp")
    // волна неподвижна (фаза привязана к началу дорожки), двигается только её конец
    Canvas(modifier) {
        val h = size.height
        val stroke = h / 4
        val a = (h - stroke) / 2 * amp
        val k = (2 * Math.PI / (h * 2.4f)).toFloat()
        val cy = h / 2
        val x0 = stroke / 2
        val x1 = size.width - stroke / 2
        fun wave(to: Float, color: Color) {
            val path = Path()
            var x = x0
            path.moveTo(x, cy + a * sin(k * x))
            while (x < to) {
                x = minOf(x + 2f, to)
                path.lineTo(x, cy + a * sin(k * x))
            }
            drawPath(path, color, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        // серая волна на всю длину, белая по той же волне закрывает пройденное
        wave(x1, Color.White.copy(alpha = 0.3f))
        val fx = x0 + (x1 - x0) * progress
        if (fx > x0) wave(fx, Color.White)
    }
}

@Composable
fun rememberPackageIcon(pkg: String): ImageBitmap? {
    val icon by produceState<ImageBitmap?>(null, pkg) {
        value = withContext(Dispatchers.IO) { LauncherModel.loadPackageIcon(pkg) }
    }
    return icon
}

/** Список медиаприложений: тап делает плеер текущим и запускает его; выбор запоминается. */
@Composable
fun PlayersScreen() {
    val model = LauncherModel
    var page by remember { mutableIntStateOf(0) }
    val f1 = LocalMetrics.current.spec.f1
    val players = remember { MusicController.players(model.context) }
    PagedApps(
        players, page, onPage = { page = it },
        leading = {
            Txt(stringResource(if (players.isEmpty()) R.string.l_music_no_players else R.string.l_music_choose), f1, color = Pal.SEC2)
        },
    ) { pkg, iconPx -> PackageTile(pkg, iconPx, selected = pkg == model.musicPlayer, onTap = { LauncherActions.choosePlayer(pkg) }) }
}

@Composable
private fun PackageTile(pkg: String, iconPx: Int, selected: Boolean, onTap: () -> Unit) {
    val m = LocalMetrics.current
    val s = m.spec
    val label = LauncherModel.packageLabel(pkg)
    val icon = rememberPackageIcon(pkg)
    Pressable(
        Modifier.clip(RoundedCornerShape(m.dp(s.radius)))
            .then(if (selected) Modifier.border(m.dp(s.b4), LocalAccent.current, RoundedCornerShape(m.dp(s.radius))) else Modifier),
        description = label, onTap = onTap,
    ) { pressed ->
        if (pressed) Box(Modifier.matchParentSize().background(Pal.SURFACE_PRESSED))
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(m.dp(s.g4)),
            modifier = Modifier.padding(m.dp(s.g4))) {
            Box(Modifier.size(m.dp(iconPx)).clip(CircleShape).background(Pal.SURFACE_HI)) {
                if (icon != null) Image(icon, null, Modifier.fillMaxSize())
            }
            Txt(label, s.appLbl, color = Pal.TEXT, weight = FontWeight.Medium, align = TextAlign.Center)
        }
    }
}

/**
 * Карточка музыки в портрете (h921, макет Main.dc.html): на всю ширину, обложка квадратом слева, справа название (F1),
 * исполнитель (F2) и prev / play / next; чип плееров остаётся в правом верхнем углу.
 */
/**
 * Сжатая карточка музыки (погода сверху): обложка, название, исполнитель и три кнопки - всё в один столбец,
 * размеры считаются от фактической высоты плашки, поэтому текст не наезжает на кнопки.
 * 压缩态音乐卡：封面 + 歌名 + 歌手 + 上一首/暂停/下一首，尺寸按实际高度算，不会互相压住。
 */
@Composable
private fun BoxScope.MusicBodyCompact(st: MusicState, player: String?) {
    val model = LauncherModel
    val m = LocalMetrics.current
    val s = m.spec
    val ctx = model.context
    // 与原横屏卡同一套构图：封面铺满 + 渐变、右下标题/歌手、底部三键、右上播放器芯片；只按卡片高度整体缩放
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val hp = with(LocalDensity.current) { maxHeight.toPx() }
        val k = (hp / 520f).coerceIn(0.5f, 1f)
        if (st.art == null) {
            Ltr {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    SvgIcon(Ico.MUSIC, (s.cover * 0.6f * k).toInt(), Pal.WHITE.copy(alpha = 0.3f), stroke = 1.2f,
                        modifier = Modifier.offset(maxWidth * 0.32f, maxHeight * 0.22f))
                }
            }
        }
        st.art?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
            0f to Color(8, 11, 15, 140), 0.38f to Color(8, 11, 15, 64), 1f to Color(8, 11, 15, 209))))
        Pressable(Modifier.fillMaxSize(), description = stringResource(R.string.l_music_players), onTap = { LauncherActions.openMusicApp() }) {}
        PlayerChipColumn(Modifier.align(Alignment.TopEnd).padding(end = m.dp(s.g8), top = m.dp(s.g8)))
        val btnH = (s.tp * k).toInt()
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .padding(start = m.dp(s.g), end = m.dp(s.g), bottom = m.dp(s.g8) + m.dp(btnH + s.g8)),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(m.dp(s.g4)),
        ) {
            // 歌名和歌手同一字号（两者的中间值），整体居中
            val fs = ((s.f2 + s.f3) / 2f * k).toInt()
            when {
                !st.access -> Txt(stringResource(R.string.l_music_no_access), fs, color = Pal.SEC2, maxLines = 2, align = TextAlign.Center)
                st.hasSession -> {
                    Txt(st.title, fs, color = Color.White, weight = FontWeight.Bold, maxLines = 1, align = TextAlign.Center)
                    Txt(st.artist, fs, color = Color.White, align = TextAlign.Center)
                }
                else -> {
                    Txt(stringResource(R.string.l_music_idle), fs, weight = FontWeight.Bold, maxLines = 1, align = TextAlign.Center)
                    player?.let { Txt(LauncherModel.packageLabel(it), fs, color = Color(0xFFD9DEF5), align = TextAlign.Center) }
                }
            }
        }
        Ltr {
            Row(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = m.dp(s.g8)).height(m.dp(btnH)),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                if (st.hasSession) {
                    RoundButton(btnH, stringResource(R.string.l_prev), onTap = { MusicController.previous() }) {
                        SvgIcon(Ico.PREV, (s.tpIc * k).toInt(), Pal.WHITE, fill = true)
                    }
                }
                if (st.hasSession || (st.access && player != null)) {
                    RoundButton((s.t * 0.8f * k).toInt(), stringResource(if (st.playing) R.string.l_pause else R.string.l_play),
                        onTap = { MusicController.playPause(ctx, player) }, background = Color(0x29FFFFFF)) {
                        SvgIcon(if (st.playing) Ico.PAUSE else Ico.PLAY, (s.ic * k).toInt(), Pal.WHITE, fill = true)
                    }
                }
                if (st.hasSession) {
                    RoundButton(btnH, stringResource(R.string.l_next), onTap = { MusicController.next() }) {
                        SvgIcon(Ico.NEXT, (s.tpIc * k).toInt(), Pal.WHITE, fill = true)
                    }
                }
            }
        }
    }
}
