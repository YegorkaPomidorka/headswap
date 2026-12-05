package com.yegorkapomidorka.headswap.launcher

import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import com.yegorkapomidorka.headswap.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** 心跳 3 分钟：位移超过 2 公里立刻重取，否则满 3 分钟重取。 */
private const val WEATHER_TICK_MS = 3 * 60_000L
private const val WEATHER_REFRESH_MS = 3 * 60_000L
// 定位节流：主动取位会唤醒 GPS/网络，和天气刷新同频（3 分钟）
private const val LOCATE_EVERY_MS = 3 * 60_000L
/** 定位失败后的重试间隔：一次失败不占满整个节流窗口，1 分钟后再来。 */
private const val LOCATE_RETRY_MS = 60_000L
/** 定位漂移阈值：超过这个距离就当换了地方，马上刷新。 */
private const val MOVE_KM = 2.0
/** 最后已知点接受的最大年龄：车里 GPS 常拿不到，放宽到 30 分钟先用旧点保底。 */
private const val FRESH_MS = 30 * 60_000L
/** GPS 优先（准），最多等 8 秒；拿不到转网络（快，1-2 秒）。 */
private const val GPS_WAIT_MS = 8_000L
private const val NET_WAIT_MS = 4_000L

/**
 * Погода над карточкой музыки: город и район, иконка состояния, температура, подпись; справа сверху - обновление.
 * 天气卡：左上城市/区县，中间图标+温度，下面天气文字，右上角刷新按钮。
 */
/**
 * 天气图标：按天气类型给不同动画——晴=缓慢呼吸放大，云=左右漂移，雨=向下落，雪=左右摇，
 * 雷=闪一下，雾/霾=明暗起伏，沙尘=快速横向掠过；下图按资源判定，不认识就退回呼吸。
 */
@Composable
private fun WeatherIcon(res: Int, sizePx: Float) {
    val m = LocalMetrics.current
    val tr = rememberInfiniteTransition(label = "weather")
    val kind = when (res) {
        R.drawable.w_sunny, R.drawable.w_sunny_night -> IconAnim.PULSE
        R.drawable.w_light_rain, R.drawable.w_moderate_rain, R.drawable.w_heavy_rain,
        R.drawable.w_rainstorm, R.drawable.w_freezing_rain -> IconAnim.FALL
        R.drawable.w_thunder_shower, R.drawable.w_thunderstorm_with_hail -> IconAnim.FLASH
        R.drawable.w_light_snow, R.drawable.w_moderate_snow, R.drawable.w_heavy_snow,
        R.drawable.w_snow_shower -> IconAnim.SWAY
        R.drawable.w_fog, R.drawable.w_haze -> IconAnim.BREATHE
        R.drawable.w_dust, R.drawable.w_sand, R.drawable.w_sandstorm,
        R.drawable.w_strong_sandstorm -> IconAnim.SLIDE
        else -> IconAnim.DRIFT
    }
    val scale by tr.animateFloat(
        0.94f, 1.08f,
        infiniteRepeatable(tween(if (kind == IconAnim.PULSE) 1800 else 2600, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "scale",
    )
    val dy by tr.animateFloat(
        if (kind == IconAnim.FALL) 6f else 2f,
        0f, infiniteRepeatable(tween(if (kind == IconAnim.FALL) 1200 else 3000, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "dy",
    )
    val dx by tr.animateFloat(
        if (kind == IconAnim.SLIDE) 7f else 4f,
        0f, infiniteRepeatable(tween(if (kind == IconAnim.SLIDE) 1400 else 3200, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "dx",
    )
    val alpha by tr.animateFloat(
        if (kind == IconAnim.FLASH) 0.55f else 0.9f,
        1f, infiniteRepeatable(tween(if (kind == IconAnim.FLASH) 900 else 2600, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "alpha",
    )
    Image(
        painterResource(res), null,
        Modifier
            .size(m.dp(sizePx.toInt()))
            .graphicsLayer {
                when (kind) {
                    IconAnim.PULSE -> { scaleX = scale; scaleY = scale }
                    IconAnim.BREATHE -> { this.alpha = alpha }
                    IconAnim.FLASH -> { this.alpha = alpha; scaleX = scale; scaleY = scale }
                    else -> Unit
                }
            }
            .offset(
                x = m.dp((if (kind == IconAnim.DRIFT || kind == IconAnim.SLIDE || kind == IconAnim.SWAY) dx else 0f).toInt()),
                y = m.dp((if (kind == IconAnim.FALL || kind == IconAnim.SWAY || kind == IconAnim.DRIFT) dy else 0f).toInt()),
            ),
        contentScale = ContentScale.Fit,
    )
}

private enum class IconAnim { PULSE, DRIFT, FALL, SWAY, FLASH, BREATHE, SLIDE }

@Composable
fun WeatherCard(modifier: Modifier = Modifier, compact: Boolean = false) {
    val m = LocalMetrics.current
    val s = m.spec
    val ctx = LauncherModel.context
    val scope = rememberCoroutineScope()
    // 卡片出现（含每次上车连上后回到桌面）先取一次，之后每分钟检查定位和时限
    // 后台循环只起一次（重绘不再重复请求）；刷新按钮单独强制刷
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { WeatherData.ensureStarted(ctx) } }
    val d = WeatherData
    LaunchedEffect(d.notice) {
        if (d.notice.isNotEmpty()) { kotlinx.coroutines.delay(3000); d.notice = "" }
    }
    CardBox(modifier, background = Color(0xFF18202E)) {
        Image(painterResource(d.bg), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = 0.9f)
        Box(Modifier.fillMaxSize().background(Color(0x66101826)))
        // 卡片高度不固定：所有尺寸按实际高度换算，矮的时候少画一行，绝不裁字
        BoxWithConstraints(Modifier.fillMaxSize().padding(m.dp(s.g8))) {
            val hp = with(LocalDensity.current) { maxHeight.toPx() }
            val k = (hp / 260f).coerceIn(0.55f, 1.25f)
            val fs = (s.f3 * k).toInt().coerceAtLeast(10)
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Txt(d.cityLabel, fs, Modifier.weight(1f), color = Color(0xFFE6ECFF), ellipsis = true)
                    if (d.notice.isNotEmpty()) {
                        Txt(d.notice, (fs * 0.9f).toInt(), color = Color(0xFF9FE0B0),
                            ellipsis = false, maxLines = 1)
                    }
                    val btn = (hp * 0.22f).coerceIn(24f, (s.f1 * 2).toFloat()).toInt()
                    Pressable(
                        Modifier.size(m.dp(btn)).clip(CircleShape).background(Color(0x33FFFFFF)),
                        description = "刷新天气", focusShape = CircleShape,
                        onTap = { scope.launch { withContext(Dispatchers.IO) { WeatherData.tick(ctx, force = true) } } },
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            SvgIcon(Ico.REFRESH, (btn * 0.7f).toInt(), Pal.WHITE.copy(alpha = 0.9f), stroke = 2f)
                        }
                    }
                }
                // 剩余面积左右平分：左边两层（描述 / 温度 + 最低最高），右边彩色图标（静态）
                Row(
                    Modifier.fillMaxWidth().weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        Modifier.weight(1.45f).fillMaxHeight(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(-m.dp((hp * 0.035f).toInt()), Alignment.CenterVertically),
                    ) {
                        // 字号保持原来大小；只在行距上压缩（0.9），空间不够时整体等比缩一点，避免被裁
                        val wantText = ((hp / 5.7f).coerceIn(20f, s.f2 * 2.2f))
                        val wantTemp = ((hp / 5f).coerceIn(22f, s.f1 * 2.2f))
                        val totalWant = (wantText + wantTemp * 2f) * 0.82f
                        val kFit = if (totalWant > hp * 0.88f) hp * 0.88f / totalWant else 1f
                        val fsText = (wantText * kFit).toInt()
                        val fsTemp = (wantTemp * kFit).toInt()
                        val fsRange = fsTemp
                        if (d.condition != "待接入数据") {
                            Txt(d.condition, fsText, color = Color(0xFFE6ECFF),
                                align = TextAlign.Center, ellipsis = true, maxLines = 1)
                        }
                        Txt(d.tempText, fsTemp, weight = FontWeight.SemiBold,
                            align = TextAlign.Center, ellipsis = false, maxLines = 1)
                        val range = d.rangeText
                        if (range.isNotEmpty()) {
                            Txt(range, fsRange, color = Color(0xFFB9C6E6),
                                align = TextAlign.Center, ellipsis = false, maxLines = 1)
                        }
                    }
                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        Image(
                            painterResource(d.icon), null,
                            Modifier.size(m.dp(((hp * 0.95f).coerceIn(32f, s.f1 * 4f)).toInt())),
                            contentScale = ContentScale.Fit,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Погода по фактической позиции: координаты -> обратное геокодирование (город и район) -> 中国天气网实况.
 * Без разрешения или без точки - координаты Сианя по умолчанию. Результат кэшируем в prefs.
 * 天气数据：按手机实际定位取坐标，反查市+区县名，再取天气；没权限就用默认西安坐标。
 */
object WeatherData {
    @Volatile var cityLabel: String = "西安"
    @Volatile var tempText: String = "—℃"
    @Volatile var condition: String = "待接入数据"
    @Volatile var tempMin: Int = Int.MIN_VALUE
    @Volatile var tempMax: Int = Int.MIN_VALUE

    /** 「低℃/高℃」，还没取到时为空串，不画这一行。 */
    val rangeText: String
        get() = if (tempMin == Int.MIN_VALUE) "" else "${tempMin}℃/${if (tempMax == Int.MIN_VALUE) "--" else tempMax.toString()}℃"
    /** 刷新结果提示：空串=不显示；点刷新后 3 秒自动消失。 */
    var notice by mutableStateOf("")

    @Volatile var icon: Int = R.drawable.w_cloudy
    @Volatile var bg: Int = R.drawable.w_bg_cloudy

    private const val LAT = 34.34
    private const val LON = 108.94
    private const val CITY_ID_FALLBACK = "101110101"   // 西安
    private var lat = LAT
    private var lon = LON
    private var cityId: String? = null
    private var cityName: String? = null
    private var lastFetchMs = 0L
    private var lastLocateMs = 0L
    /** 有没有可信坐标：没有就不取天气（首次安装、定位权限被拒时停在占位状态，不编造城市） */
    @Volatile private var haveCoords = false
    private var loaded = false
    @Volatile private var started = false
    private const val KEY_TEMP = "weather_temp"
    private const val KEY_TEXT = "weather_text"
    private const val KEY_ICON = "weather_icon"
    private const val KEY_CITY = "weather_city"
    private const val KEY_LAT = "weather_lat"
    private const val KEY_LON = "weather_lon"
    private const val KEY_HAVE_COORDS = "weather_have_coords"

    /** 只起一次后台循环：按 3 分钟心跳看定位和时限；定位失败 1 分钟后重试，不白等一整轮。 */
    fun ensureStarted(ctx: Context) {
        if (started) return
        started = true
        Thread {
            var delay = if (tick(ctx, force = true)) WEATHER_TICK_MS else LOCATE_RETRY_MS
            while (true) {
                try { Thread.sleep(delay) } catch (t: InterruptedException) { return@Thread }
                // tick 返回定位是否成功：失败就 1 分钟后再来，不等满 3 分钟
                delay = if (runCatching { tick(ctx, force = false) }.getOrDefault(true)) WEATHER_TICK_MS else LOCATE_RETRY_MS
            }
        }.start()
    }

    /** 一次心跳：先看定位有没有漂移，再看时限。返回本轮定位是否成功。 */
    fun tick(ctx: Context, force: Boolean): Boolean {
        if (!loaded) { loadCache(ctx); loaded = true }
        // 没连车机不更新：桌面没人看，定位和联网都停掉；连上后第一轮 force=true 会立刻取新的
        val connected = com.yegorkapomidorka.headswap.CarLifeState.running
        if (!connected && !force) return true
        val nowMs = System.currentTimeMillis()
        // 定位节流：到期才主动取一次位置，否则这轮心跳不碰 GPS
        val needLocate = force || nowMs - lastLocateMs >= LOCATE_EVERY_MS
        val loc = if (needLocate) locate(ctx) else null
        // 只有真拿到位置才算用掉了节流窗口：失败不再锁死 5 分钟
        if (needLocate && loc != null) lastLocateMs = nowMs
        var moved = false
        if (loc != null && (loc.latitude != 0.0 || loc.longitude != 0.0)) {
            moved = distanceKm(lat, lon, loc.latitude, loc.longitude) > MOVE_KM
            lat = loc.latitude; lon = loc.longitude   // 坐标始终跟着实走，天气按位移决定要不要重取
            haveCoords = true
        } else if (needLocate) {
            // 定位失败以前是完全静默的，日志里只看到同一个 adcode 反复出现，分不清"没动"还是"没定位到"
            val age = if (lastLocateMs == 0L) -1L else (nowMs - lastLocateMs) / 60_000L
            val where = if (cityLabel.isNotEmpty()) cityLabel else "未知"
            val perm = buildString {
                append("F=").append(if (ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) "+" else "-")
                append(" C=").append(if (ctx.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) "+" else "-")
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    append(" BG=").append(if (ctx.checkSelfPermission(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED) "+" else "-")
                }
            }
            com.yegorkapomidorka.headswap.AppLog.i(
                "погода: 定位失败，沿用旧坐标 $where（坐标已 ${if (age < 0) "无" else "${age} 分钟"}），权限 $perm，1 分钟后重试"
            )
        }
        // 没有任何可信坐标时不去取：界面停在“待接入数据”，等定位/连接后再取，不落写死的城市
        if (!haveCoords) return loc != null
        if (force || moved || System.currentTimeMillis() - lastFetchMs >= WEATHER_REFRESH_MS) refresh(ctx, lat, lon)
        return loc != null
    }

    private fun locate(ctx: Context): Location? {
        val fine = ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ctx.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) return null
        return try {
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val best = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
                .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
                .maxByOrNull { it.time }
            // 精度优先：GPS 最多等 8 秒（准，车内冷启动慢）；拿不到转网络（1-2 秒）；
            // 都不行才用 30 分钟内的最后已知点，避免整轮空转
            fresh(lm, LocationManager.GPS_PROVIDER, GPS_WAIT_MS)
                ?: fresh(lm, LocationManager.NETWORK_PROVIDER, NET_WAIT_MS)
                ?: best?.takeIf { System.currentTimeMillis() - it.time < FRESH_MS }
        } catch (t: Throwable) {
            null
        }
    }

    /** 主动取一次当前位置：单个 provider，最多等 waitMs 毫秒。 */
    private fun fresh(lm: LocationManager, provider: String, waitMs: Long): Location? = try {
        if (!lm.isProviderEnabled(provider)) null else {
            val latch = java.util.concurrent.CountDownLatch(1)
            val box = arrayOfNulls<Location>(1)
            lm.getCurrentLocation(provider, null, java.util.concurrent.Executor { it.run() }) { loc ->
                if (loc != null) box[0] = loc
                latch.countDown()
            }
            latch.await(waitMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            box[0]
        }
    } catch (t: Throwable) {
        null
    }

    private fun refresh(ctx: Context, latitude: Double, longitude: Double) {
        // 防抖：30 秒内不重复打接口（重绘/强制刷新都会打到这儿）
        if (System.currentTimeMillis() - lastFetchMs < 30_000L) return
        // 1) 定位 -> 市/区县名（反查失败不阻断，只是没有细地名）
        val geo = amapGeo(latitude, longitude)
        val label = if (geo != null) (geo.district?.let { "${geo.city} · $it" } ?: geo.city)
        else reverseCity(ctx, latitude, longitude)
        if (label != null) cityLabel = label
        // 区县 adcode 直接取天气：温度、天气、高低温都在区县级
        if (geo?.adcode != null && fetchAmap(geo.adcode)) {
            lastFetchMs = System.currentTimeMillis(); lat = latitude; lon = longitude
            notice = "已更新 " + java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(java.util.Date())
            save(ctx)
            return
        }
        // 2) 中国天气网：先按地名查城市编号，再取实况
        val area = areaName(label)
        if (area != null) {
            val fresh = searchCityId(area)
            if (fresh != null && fresh != cityId) { cityId = fresh; cityName = area }
        }
        val id = cityId ?: CITY_ID_FALLBACK
        if (fetchCn(ctx, id, label)) {
            lastFetchMs = System.currentTimeMillis(); lat = latitude; lon = longitude
            notice = "已更新 " + java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(java.util.Date())
        } else {
            notice = "更新失败，稍后重试"
        }
        // 只用国内源：取不到就保留上次的值，不引入境外接口
    }

    /** 中国天气网实况：var dataSK={...}。 */
    private fun fetchCn(ctx: Context, id: String, label: String?): Boolean = try {
        val body = get("http://d1.weather.com.cn/sk_2d/$id.html?_=${System.currentTimeMillis()}",
            mapOf("Referer" to "http://www.weather.com.cn/")) ?: return false
        val json = body.substring(body.indexOf('{'), body.lastIndexOf('}') + 1)
        val o = JSONObject(json)
        val t = o.optString("temp", "")
        if (t.isEmpty()) return false
        val text = o.optString("weather", "多云")
        val city = o.optString("cityname", "")
        tempText = "${t}℃"
        condition = text
        icon = iconOf(text, isNight())
        bg = bgOf(icon)
        if (city.isNotEmpty()) {
            val area = areaName(label)
            cityLabel = if (area != null && area != city) "$city · $area" else city
        }
        fetchRange(id)
        save(ctx)
        com.yegorkapomidorka.headswap.AppLog.i("погода: 中国天气网 $id -> $tempText $condition, " +
            "$tempMin..$tempMax ($cityLabel)")
        true
    } catch (t: Throwable) {
        com.yegorkapomidorka.headswap.AppLog.i("погода: 中国天气网 ошибка ${t.javaClass.simpleName}: ${t.message}")
        false
    }

    /** 今日最低/最高：从 7 天预报页取第一段温度块（<i>=低，<span>=高）。夜里只有低温时，用明天的最高补。 */
    private fun fetchRange(id: String) {
        try {
            val html = get("http://www.weather.com.cn/weather/$id.shtml",
                mapOf("Referer" to "http://www.weather.com.cn/", "User-Agent" to "Mozilla/5.0 (Linux; Android)"))
                ?: return
            val blocks = Regex("<p class=\"tem\">([\\s\\S]*?)</p>").findAll(html)
                .map { it.groupValues[1] }.take(3).toList()
            if (blocks.isEmpty()) return
            val lows = Regex("<i>(-?\\d+)℃</i>")
            val highs = Regex("<span>(-?\\d+)℃</span>")
            val de = blocks[0]
            val low0 = lows.find(de)?.groupValues?.get(1)?.toIntOrNull()
            val high0 = highs.find(de)?.groupValues?.get(1)?.toIntOrNull()
            tempMin = low0 ?: tempMin
            tempMax = high0 ?: blocks.getOrNull(1)?.let { highs.find(it)?.groupValues?.get(1)?.toIntOrNull() } ?: tempMax
        } catch (t: Throwable) {
            com.yegorkapomidorka.headswap.AppLog.i("погода: 高低温 ошибка ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    /** 地名 -> 中国天气网城市编号：先带后缀查（长安区），再裸名查（长安）；优先同名、优先陕西。 */
    private fun searchCityId(name: String): String? = try {
        val tries = listOf(name, name.replace("县", "").replace("区", "").replace("市", ""))
            .distinct().filter { it.isNotBlank() }
        var found: String? = null
        for (q in tries) {
            val body = get("http://toy1.weather.com.cn/search?cityname=" + java.net.URLEncoder.encode(q, "UTF-8"),
                mapOf("Referer" to "http://www.weather.com.cn/")) ?: continue
            val arr = JSONObject("{\"a\":$body}").getJSONArray("a")
            val candidates = (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                val ref = o.optString("ref", "")
                val id = ref.substringBefore('~')
                val nm = ref.split("~").getOrNull(2) ?: ""
                val prov = ref.split("~").lastOrNull() ?: ""
                Triple(id, nm, prov)
            }.filter { it.first.startsWith("101") && it.first.length >= 9 }
            found = candidates.firstOrNull { it.second == q && it.third.contains("陕西") }?.first
                ?: candidates.firstOrNull { it.second == q }?.first
                ?: candidates.firstOrNull { it.third.contains("陕西") }?.first
            if (found != null) break
        }
        com.yegorkapomidorka.headswap.AppLog.i("погода: 城市编号 $name -> $found")
        found
    } catch (t: Throwable) {
        com.yegorkapomidorka.headswap.AppLog.i("погода: 城市编号 ошибка ${t.javaClass.simpleName}: ${t.message}")
        null
    }

    private fun get(url: String, headers: Map<String, String>): String? = try {
        var cur = url
        var text: String? = null
        // http -> https 的 301 默认不会被跟随（跨协议），这里自己跟，最多 3 跳
        repeat(3) {
            val conn = URL(cur).openConnection() as HttpURLConnection
            conn.connectTimeout = 6000
            conn.readTimeout = 8000
            conn.instanceFollowRedirects = false
            conn.requestMethod = "GET"
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android)")
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            val code = conn.responseCode
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                val to = conn.getHeaderField("Location")
                conn.disconnect()
                if (to.isNullOrBlank()) return null
                cur = if (to.startsWith("http")) to else java.net.URI(cur).resolve(to).toString()
            } else {
                text = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                return text
            }
        }
        text
    } catch (t: Throwable) {
        null
    }

    /** 反查「市 · 区县」：高德逆地理优先，其次系统 Geocoder；不再走境外 OSM 服务。 */
    private fun reverseCity(ctx: Context, latitude: Double, longitude: Double): String? {
        amapLabel(latitude, longitude)?.let { if (it.contains("·")) return it }
        val fromGeocoder = geocoderLabel(ctx, latitude, longitude)
        if (fromGeocoder != null && fromGeocoder.contains("·")) return fromGeocoder
        return fromGeocoder
    }

    private fun geocoderLabel(ctx: Context, latitude: Double, longitude: Double): String? = try {
        if (!Geocoder.isPresent()) null else {
            val results = (runCatching { Geocoder(ctx, Locale.SIMPLIFIED_CHINESE).getFromLocation(latitude, longitude, 3) }.getOrNull()
                ?: runCatching { Geocoder(ctx, Locale.CHINA).getFromLocation(latitude, longitude, 3) }.getOrNull())
                ?.filterNotNull().orEmpty()
            var city: String? = null
            var district: String? = null
            for (a in results) {
                val c = listOfNotNull(a.locality, a.adminArea).firstOrNull { it.isNotBlank() && !it.endsWith("省") }?.trim()
                if (city == null && c != null) city = c
                if (district == null) {
                    district = listOfNotNull(a.subAdminArea, a.subLocality, a.featureName, a.thoroughfare)
                        .map { it.trim() }
                        .firstOrNull { it.isNotBlank() && it != city && !it.endsWith("省") && it.length <= 8 }
                }
            }
            com.yegorkapomidorka.headswap.AppLog.i("погода: geocoder city=$city district=$district")
            when {
                city != null && district != null -> "$city · $district"
                else -> city
            }
        }
    } catch (t: Throwable) {
        com.yegorkapomidorka.headswap.AppLog.i("погода: geocoder ошибка ${t.javaClass.simpleName}: ${t.message}")
        null
    }

    private data class Geo(val city: String, val district: String?, val adcode: String?)

    /** 高德逆地理（免 key）：市、区县、区县 adcode（天气按 adcode 取，正好跟区县走）。 */
    private fun amapGeo(latitude: Double, longitude: Double): Geo? = try {
        // GPS 是 WGS84，高德要 GCJ02，这里粗转换（区县级误差可忽略）
        val (gLon, gLat) = wgs2gcj(longitude, latitude)
        val body = get("https://ditu.amap.com/service/regeo?longitude=$gLon&latitude=$gLat",
            mapOf("User-Agent" to "Mozilla/5.0 (Linux; Android)", "Referer" to "https://ditu.amap.com/"))
        if (body.isNullOrBlank()) null else {
            val r = JSONObject(body).optJSONObject("data")?.optJSONObject("data")
            // 结构可能不同，两种都试
            val obj = r ?: JSONObject(body).optJSONObject("data")
            val city = obj?.optString("city", "")?.trim().orEmpty()
            val district = obj?.optString("district", "")?.trim().orEmpty()
            val adcode = obj?.optString("districtadcode", "")?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: obj?.optString("adcode", "")?.trim()?.takeIf { it.isNotBlank() }
            com.yegorkapomidorka.headswap.AppLog.i("погода: amap city=$city district=$district adcode=$adcode")
            when {
                city.isEmpty() -> null
                district.isNotEmpty() && district != city -> Geo(city, district, adcode)
                else -> Geo(city, null, adcode)
            }
        }
    } catch (t: Throwable) {
        com.yegorkapomidorka.headswap.AppLog.i("погода: amap ошибка ${t.javaClass.simpleName}: ${t.message}")
        null
    }

    private fun amapLabel(latitude: Double, longitude: Double): String? =
        amapGeo(latitude, longitude)?.let { g -> g.district?.let { "$g.city · $it" } ?: g.city }

    /** 高德天气（免 key）：adcode 定位到区县，一次给实况温度、天气、今日最低/最高。 */
    private fun fetchAmap(adcode: String): Boolean = try {
        val body = get("https://ditu.amap.com/service/weather?adcode=$adcode",
            mapOf("User-Agent" to "Mozilla/5.0 (Linux; Android)", "Referer" to "https://ditu.amap.com/"))
            ?: return false
        val root = JSONObject(body)
        val arr = root.optJSONObject("data")?.optJSONArray("data") ?: return false
        val day = arr.optJSONObject(0) ?: return false
        val live = day.optJSONObject("live")
        val t = live?.optString("temperature", "")?.trim().orEmpty()
        if (t.isEmpty()) return false
        val name = live.optString("weather_name", "多云").trim()
        val fc = day.optJSONArray("forecast_data")?.optJSONObject(0)
        tempText = "${t}℃"
        condition = name
        tempMin = fc?.optString("min_temp", "")?.toIntOrNull() ?: tempMin
        tempMax = fc?.optString("max_temp", "")?.toIntOrNull() ?: tempMax
        icon = iconOf(name, isNight())
        bg = bgOf(icon)
        com.yegorkapomidorka.headswap.AppLog.i("погода: 高德 $adcode -> $tempText $condition, $tempMin..$tempMax")
        true
    } catch (t: Throwable) {
        com.yegorkapomidorka.headswap.AppLog.i("погода: 高德天气 ошибка ${t.javaClass.simpleName}: ${t.message}")
        false
    }

    /** WGS84 -> GCJ02 粗转换（只在国境内需要）。 */
    private fun wgs2gcj(lon: Double, lat: Double): Pair<Double, Double> {
        val a = 6378245.0; val ee = 0.00669342162296594323
        fun tfLat(x: Double, y: Double): Double {
            var r = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * Math.sqrt(Math.abs(x))
            r += (20.0 * Math.sin(6.0 * x * Math.PI) + 20.0 * Math.sin(2.0 * x * Math.PI)) * 2.0 / 3.0
            r += (20.0 * Math.sin(y * Math.PI) + 40.0 * Math.sin(y / 3.0 * Math.PI)) * 2.0 / 3.0
            r += (160.0 * Math.sin(y / 12.0 * Math.PI) + 320 * Math.sin(y * Math.PI / 30.0)) * 2.0 / 3.0
            return r
        }
        fun tfLon(x: Double, y: Double): Double {
            var r = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * Math.sqrt(Math.abs(x))
            r += (20.0 * Math.sin(6.0 * x * Math.PI) + 20.0 * Math.sin(2.0 * x * Math.PI)) * 2.0 / 3.0
            r += (20.0 * Math.sin(x * Math.PI) + 40.0 * Math.sin(x / 3.0 * Math.PI)) * 2.0 / 3.0
            r += (150.0 * Math.sin(x / 12.0 * Math.PI) + 300.0 * Math.sin(x / 30.0 * Math.PI)) * 2.0 / 3.0
            return r
        }
        val dLat = tfLat(lon - 105.0, lat - 35.0)
        val dLon = tfLon(lon - 105.0, lat - 35.0)
        val radLat = lat / 180.0 * Math.PI
        var magic = Math.sin(radLat); magic = 1 - ee * magic * magic
        val sqrtMagic = Math.sqrt(magic)
        val mgLat = lat + (dLat * 180.0) / ((a * (1 - ee)) / (magic * sqrtMagic) * Math.PI)
        val mgLon = lon + (dLon * 180.0) / (a / sqrtMagic * Math.cos(radLat) * Math.PI)
        return mgLon to mgLat
    }

    /** Photon(OSM) 反向地理编码：免 key，返回 city/district/county/local ity 等字段。 */

    /** 取完整的区县名（保留“区/县/市”后缀），用于查城市编号。 */
    private fun districtName(label: String?): String? = label?.split("·")?.lastOrNull()?.trim()
        ?.takeIf { it.isNotEmpty() && it.length <= 8 }

    /** 从「西安市 · 蓝田县」里取区县名（查城市编号用），没有就用市名。 */
    private fun areaName(label: String?): String? = label?.split("·")?.lastOrNull()?.trim()
        ?.replace("县", "")?.replace("区", "")?.replace("市", "")?.takeIf { it.isNotEmpty() }

    private fun loadCache(ctx: Context) {
        val p = ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE)
        tempText = p.getString(KEY_TEMP, null) ?: tempText
        condition = p.getString(KEY_TEXT, null) ?: condition
        cityLabel = p.getString(KEY_CITY, null) ?: cityLabel
        p.getInt(KEY_ICON, 0).takeIf { it != 0 }?.let { icon = it }
        bg = bgOf(icon)
        tempMin = p.getInt("weather_min", tempMin)
        tempMax = p.getInt("weather_max", tempMax)
        // 上一次成功取到的坐标：有就先用它，避免把兜底落到某个写死的城市
        p.getString(KEY_LAT, null)?.toDoubleOrNull()?.let { lat = it }
        p.getString(KEY_LON, null)?.toDoubleOrNull()?.let { lon = it }
        haveCoords = p.getBoolean(KEY_HAVE_COORDS, p.getString(KEY_LAT, null) != null)
    }

    private fun save(ctx: Context) {
        ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE).edit()
            .putString(KEY_TEMP, tempText).putString(KEY_TEXT, condition)
            .putString(KEY_CITY, cityLabel).putInt(KEY_ICON, icon)
            .putInt("weather_min", tempMin).putInt("weather_max", tempMax)
            // 记住最后一次成功的坐标：定位失败时用它兜底，而不是写死某个城市
            .putString(KEY_LAT, lat.toString()).putString(KEY_LON, lon.toString())
            .putBoolean(KEY_HAVE_COORDS, haveCoords).apply()
    }

    private fun distanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val h = Math.sin(dLat / 2).let { it * it } +
            Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.sin(dLon / 2).let { it * it }
        return r * 2 * Math.atan2(Math.sqrt(h), Math.sqrt(1 - h))
    }

    private fun iconOf(text: String, night: Boolean): Int = when {
        text.contains("雷") && text.contains("雨") -> R.drawable.w_thunder_shower
        text.contains("雷") -> R.drawable.w_thunderstorm_with_hail
        text.contains("暴雨") -> R.drawable.w_rainstorm
        text.contains("大雨") -> R.drawable.w_heavy_rain
        text.contains("中雨") -> R.drawable.w_moderate_rain
        text.contains("雨") -> R.drawable.w_light_rain
        text.contains("大雪") || text.contains("暴雪") -> R.drawable.w_heavy_snow
        text.contains("中雪") -> R.drawable.w_moderate_snow
        text.contains("雪") -> R.drawable.w_light_snow
        text.contains("雾") -> R.drawable.w_fog
        text.contains("霾") -> R.drawable.w_haze
        text.contains("沙尘暴") -> R.drawable.w_sandstorm
        text.contains("扬沙") || text.contains("沙") -> R.drawable.w_sand
        text.contains("浮尘") -> R.drawable.w_dust
        text.contains("阴") -> R.drawable.w_overcast
        text.contains("多云") -> if (night) R.drawable.w_cloudy_night else R.drawable.w_cloudy
        text.contains("晴") -> if (night) R.drawable.w_sunny_night else R.drawable.w_sunny
        else -> R.drawable.w_cloudy
    }

    /** 19:00–05:59 算夜间，用于晴/多云换月亮、深色云。 */
    private fun isNight(): Boolean {
        val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        return h >= 19 || h < 6
    }

    private fun bgOf(icon: Int): Int = when (icon) {
        R.drawable.w_sunny, R.drawable.w_sunny_night -> R.drawable.w_bg_sunny
        R.drawable.w_light_rain, R.drawable.w_moderate_rain, R.drawable.w_heavy_rain,
        R.drawable.w_rainstorm, R.drawable.w_freezing_rain, R.drawable.w_thunder_shower,
        R.drawable.w_thunderstorm_with_hail -> R.drawable.w_bg_rain
        R.drawable.w_light_snow, R.drawable.w_moderate_snow, R.drawable.w_heavy_snow,
        R.drawable.w_snow_shower -> R.drawable.w_bg_snow
        R.drawable.w_fog, R.drawable.w_haze -> R.drawable.w_bg_fog
        R.drawable.w_dust, R.drawable.w_sand, R.drawable.w_sandstorm,
        R.drawable.w_strong_sandstorm -> R.drawable.w_bg_dust
        else -> R.drawable.w_bg_cloudy
    }
}
