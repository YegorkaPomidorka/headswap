package com.yegorkapomidorka.headswap.ui

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.provider.Settings
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.yegorkapomidorka.headswap.MainActivity
import com.yegorkapomidorka.headswap.AppLog
import com.yegorkapomidorka.headswap.BuildConfig
import com.yegorkapomidorka.headswap.BridgeService
import com.yegorkapomidorka.headswap.CarLifeState
import com.yegorkapomidorka.headswap.R
import com.yegorkapomidorka.headswap.aa.AaPrefs
import com.yegorkapomidorka.headswap.launcher.LauncherModel
import com.yegorkapomidorka.headswap.launcher.LauncherPrefs
import com.yegorkapomidorka.headswap.aa.AaState
import com.yegorkapomidorka.headswap.aa.CustomResError
import com.yegorkapomidorka.headswap.aa.CustomVideoMode
import com.yegorkapomidorka.headswap.aa.DupDownFilter
import com.yegorkapomidorka.headswap.aa.NaviIconCap
import com.yegorkapomidorka.headswap.aa.PauseHeartbeat
import com.yegorkapomidorka.headswap.aa.IdrCap
import com.yegorkapomidorka.headswap.aa.MediaChunk
import com.yegorkapomidorka.headswap.aa.TouchDecimation
import com.yegorkapomidorka.headswap.aa.TtsPreroll
import com.yegorkapomidorka.headswap.aa.VoiceChunk
import com.yegorkapomidorka.headswap.dex.DexPrefs
import com.yegorkapomidorka.headswap.dex.VdmDesktop
import com.yegorkapomidorka.headswap.dex.VdmHostPolicy
import com.yegorkapomidorka.headswap.iccoa.IccoaBleInfo

/** «Для разработчиков» (Dev.dc.html): отладочные флажки, кнопки, статус и живой лог (последние ~200 строк). */
class DevScreen(host: MainActivity) : Screen(host) {
    private val aa = AaPrefs(ctx)
    private lateinit var statusView: TextView
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var logMeta: TextView
    private var lastLog = ""
    private var customDetail: View? = null
    private var customDivider: View? = null
    private var customWField: EditText? = null
    private var customHField: EditText? = null
    private var customFromHu: View? = null
    private var customFromHuText: TextView? = null
    private var customErr: TextView? = null
    private var customWarn: TextView? = null
    private var customCalc: View? = null
    private val customVals = arrayOfNulls<TextView>(4)
    private var customUpdating = false
    private var iccoaPin: EditText? = null
    /** Ждём ответа на запрос разрешений, чтобы продолжить подключение ICCOA. */
    private var iccoaAwaiting = false
    private val idrCapRows = LinkedHashMap<IdrCap, RadioRow>()

    /** AVC-энкодеры телефона (null = список получить не удалось, тогда размер не проверяем). Список не меняется, считаем один раз. */
    private val avcEncoders: List<MediaCodecInfo.VideoCapabilities>? by lazy {
        try {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { info -> info.isEncoder && info.supportedTypes.any { it.equals("video/avc", ignoreCase = true) } }
                .mapNotNull { info ->
                    try {
                        info.getCapabilitiesForType("video/avc").videoCapabilities
                    } catch (e: Exception) {
                        null
                    }
                }
        } catch (e: Exception) {
            null
        }
    }

    override val view: View

    init {
        val c = ctx
        val body = c.vbox(6).apply { pad(c, 16, 4, 16, 24) }

        body.addView(c.sectionTitle(c.getString(R.string.dev_section_mic)))
        body.addView(
            group(listOf(row(c.getString(R.string.dev_mic_vr_title), c.getString(R.string.dev_mic_vr_sub), aa.micVrStatus) { aa.micVrStatus = it })),
        )

        body.addView(c.sectionTitle(c.getString(R.string.dev_section_meta)))
        body.addView(
            group(listOf(
                row(c.getString(R.string.dev_meta_music_title), c.getString(R.string.dev_meta_music_sub), aa.metaMusic) { aa.metaMusic = it },
                row(c.getString(R.string.dev_meta_art16k_title), c.getString(R.string.dev_meta_art16k_sub), aa.metaArt16k) { aa.metaArt16k = it },
                row(c.getString(R.string.dev_meta_navi_title), c.getString(R.string.dev_meta_navi_sub), aa.metaNavi) { aa.metaNavi = it },
                row(c.getString(R.string.dev_meta_icon_title), c.getString(R.string.dev_meta_icon_sub), aa.naviIcon) { aa.naviIcon = it },
                row(c.getString(R.string.dev_meta_time_title), c.getString(R.string.dev_meta_time_sub), aa.naviTime) { aa.naviTime = it },
                row(c.getString(R.string.dev_meta_progress_title), c.getString(R.string.dev_meta_progress_sub), aa.progressSeconds) { aa.progressSeconds = it },
            )),
        )

        radioSection(body, R.string.dev_section_navi_icon_cap, R.string.dev_navi_icon_cap_note, NaviIconCap.values(), { it.titleRes }, { aa.naviIconCap }) { aa.naviIconCap = it }

        radioSection(body, R.string.dev_section_music_chunk, R.string.dev_music_chunk_note, MediaChunk.values(), { it.titleRes }, { aa.mediaChunk }) { aa.mediaChunk = it }

        body.addView(c.sectionTitle(c.getString(R.string.dev_section_video_hold)))
        val holdValue = c.text("", 14f, 500, c.clr(R.color.on2)).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        fun showHold(ms: Int) {
            holdValue.text = if (ms == 0) c.getString(R.string.dev_video_hold_off) else c.getString(R.string.dev_video_hold_ms, ms)
        }
        body.addView(c.hbox(4).apply {
            pad(c, 16, 0, 16, 0)
            addView(SeekBar(c).apply {
                max = 2000 / VIDEO_HOLD_STEP_MS
                progress = aa.videoDelayMs / VIDEO_HOLD_STEP_MS
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        aa.videoDelayMs = progress * VIDEO_HOLD_STEP_MS
                        showHold(progress * VIDEO_HOLD_STEP_MS)
                    }

                    override fun onStartTrackingTouch(sb: SeekBar) {}

                    override fun onStopTrackingTouch(sb: SeekBar) {}
                })
            }, c.lpDp(0, 44, 1f))
            addView(holdValue, c.lpDp(c.dp(72), 44))
        }, lp(MATCH, WRAP))
        showHold(aa.videoDelayMs)
        body.addView(
            c.text(c.getString(R.string.dev_video_hold_note), 13f, 400, c.clr(R.color.on2)),
            lp(WRAP, WRAP).margins(c, 8, 2, 8, 0),
        )

        body.addView(
            group(listOf(row(c.getString(R.string.dev_drop_stale_title), c.getString(R.string.dev_drop_stale_sub), aa.dropStaleMedia) { aa.dropStaleMedia = it })),
        )

        radioSection(body, R.string.dev_section_voice_chunk, R.string.dev_voice_chunk_note, VoiceChunk.values(), { it.titleRes }, { aa.voiceChunk }) { aa.voiceChunk = it }
        radioSection(body, R.string.dev_section_tts_preroll, R.string.dev_tts_preroll_note, TtsPreroll.values(), { it.titleRes }, { aa.ttsPreroll }) { aa.ttsPreroll = it }
        radioSection(body, R.string.dev_section_touch_decimation, R.string.dev_touch_decimation_note, TouchDecimation.values(), { it.titleRes }, { aa.touchDecimation }) { aa.touchDecimation = it }
        body.addView(
            group(listOf(row(c.getString(R.string.dev_volume_swipe_title), c.getString(R.string.dev_volume_swipe_sub), aa.volumeSwipe) { aa.volumeSwipe = it })),
        )
        radioSection(body, R.string.dev_section_dup_down, R.string.dev_dup_down_note, DupDownFilter.values(), { it.titleRes }, { aa.dupDownFilter }) { aa.dupDownFilter = it }
        radioSection(body, R.string.dev_section_pause_heartbeat, R.string.dev_pause_heartbeat_note, PauseHeartbeat.values(), { it.titleRes }, { aa.pauseHeartbeat }) { aa.pauseHeartbeat = it }

        body.addView(c.sectionTitle(c.getString(R.string.dev_section_video)))
        body.addView(
            group(listOf(
                row(c.getString(R.string.dev_own_idr_title), c.getString(R.string.dev_own_idr_sub), aa.ownIdr) { aa.ownIdr = it },
                row(c.getString(R.string.dev_video_time_ms_title), c.getString(R.string.dev_video_time_ms_sub), aa.videoTimeMs) { aa.videoTimeMs = it },
                row(c.getString(R.string.dev_frame_limit_title), c.getString(R.string.dev_frame_limit_sub), aa.frameLimit15k) { aa.frameLimit15k = it },
            )),
        )
        body.addView(customResCard())

        body.addView(c.sectionTitle(c.getString(R.string.set_cert)))
        body.addView(certCard())

        body.addView(c.sectionTitle(c.getString(R.string.dev_section_idr_cap)))
        for (m in IdrCap.values()) {
            val title = if (m == IdrCap.OFF) c.getString(R.string.idr_cap_off) else c.getString(R.string.idr_cap_kb, m.kb)
            val row = RadioRow(c, title, "") { setIdrCap(m) }
            idrCapRows[m] = row
            body.addView(row.view, lp(MATCH, WRAP))
        }
        body.addView(
            c.text(c.getString(R.string.dev_idr_cap_note), 13f, 400, c.clr(R.color.on2)),
            lp(WRAP, WRAP).margins(c, 8, 2, 8, 0),
        )
        refreshIdrCap()

        body.addView(c.sectionTitle(c.getString(R.string.dev_section_desktop)))
        val desktopRows = mutableListOf(
            row(c.getString(R.string.dev_hide_status_title), c.getString(R.string.dev_hide_status_sub),
                LauncherPrefs(c).hideStatusBar) { LauncherModel.chooseHideStatusBar(c, it) },
        )
        // h1091, h1541: хост VirtualDevice на Android 16 включается вручную, на 17 он и так есть
        if (VdmHostPolicy.optInAvailable(Build.VERSION.SDK_INT)) {
            desktopRows += row(c.getString(R.string.dev_vdm_host_title), c.getString(R.string.dev_vdm_host_sub),
                DexPrefs(c).vdmHostOnAndroid16) {
                DexPrefs(c).vdmHostOnAndroid16 = it
                VdmDesktop.hostOnAndroid16 = it
            }
        }
        body.addView(group(desktopRows))

        body.addView(c.sectionTitle(c.getString(R.string.dev_section_actions)))
        val actions = listOf(
            c.getString(R.string.dev_action_scan) to { Actions.scan(c, "кнопка") },
            c.getString(R.string.dev_action_stop_bridge) to { Actions.stopBridge(c) },
            c.getString(R.string.dev_action_aa_settings) to { Actions.openAaSettings(c) },
            c.getString(R.string.dev_action_check_server) to { Actions.checkServer(c) },
            c.getString(R.string.dev_action_aa_selftest) to { Actions.aaSelftest(c) },
            c.getString(R.string.dev_action_mic_test) to { Actions.micTest(c) },
        )
        for (pair in actions.chunked(2)) {
            val r = c.hbox(8)
            for ((label, fn) in pair) {
                r.addView(c.tonalButton(label).apply { setOnClickListener { fn() } }, lp(0, c.dp(52), 1f))
            }
            if (pair.size == 1) r.addView(View(c), lp(0, c.dp(52), 1f))
            body.addView(r, lp(MATCH, WRAP))
        }

        if (BuildConfig.ICCOA) {
            body.addView(c.sectionTitle(c.getString(R.string.dev_section_iccoa)))
            body.addView(iccoaCard(), lp(MATCH, WRAP))
        }

        body.addView(c.sectionTitle(c.getString(R.string.dev_section_status)))
        statusView = c.text("", 12f, 400, c.clr(R.color.on), monospace = true).apply {
            lineHeight = c.dp(18)
            background = c.shape(c.clr(R.color.surf), 16)
            pad(c, 14, 12, 14, 12)
            setTextIsSelectable(true)
        }
        body.addView(statusView, lp(MATCH, WRAP))

        val logHead = c.hbox().apply { pad(c, 8, 12, 8, 4) }
        logHead.addView(c.text(c.getString(R.string.dev_section_log), 14f, 600, c.clr(R.color.acc)), lp(0, WRAP, 1f))
        logMeta = c.text("", 13f, 400, c.clr(R.color.on2))
        logHead.addView(logMeta)
        body.addView(logHead, lp(MATCH, WRAP))

        logView = c.text("", 11f, 400, c.clr(R.color.on2), monospace = true).apply { lineHeight = c.dp(17) }
        logScroll = ScrollView(c).apply {
            background = c.shape(c.clr(R.color.surf), 16)
            pad(c, 14, 12, 14, 12)
            clipToPadding = false
            addView(logView)
            setOnTouchListener { v, e ->
                if (e.actionMasked == MotionEvent.ACTION_DOWN) v.parent.requestDisallowInterceptTouchEvent(true)
                false
            }
        }
        body.addView(logScroll, c.lpDp(MATCH, 330))

        body.addView(
            c.primaryButton(c.getString(R.string.dev_log_share), R.drawable.ic_share, 56, 17f).apply { setOnClickListener { LogShare.shareLog(c) } },
            lp(MATCH, c.dp(56)).margins(c, 0, 8),
        )
        val bottom = c.hbox(8)
        bottom.addView(c.outlineButton(c.getString(R.string.dev_log_save_zip), 0, 48, 15f).apply { setOnClickListener { LogShare.saveZip(c) } }, lp(0, c.dp(48), 1f))
        bottom.addView(c.outlineButton(c.getString(R.string.dev_log_clear), 0, 48, 15f).apply { setOnClickListener { confirmClear() } }, lp(0, c.dp(48), 1f))
        body.addView(bottom, lp(MATCH, WRAP))
        body.addView(
            group(listOf(row(c.getString(R.string.dev_verbose_log_title), c.getString(R.string.dev_verbose_log_sub), aa.verboseLog) {
                aa.verboseLog = it
                AppLog.verbose = it
            })),
            lp(MATCH, WRAP).margins(c, 0, 8),
        )
        body.addView(
            c.text(c.getString(R.string.dev_log_archive_note), 13f, 400, c.clr(R.color.on2))
                .apply { lineHeight = c.dp(18) },
            lp(MATCH, WRAP).margins(c, 8, 4, 8, 0),
        )

        body.addView(c.sectionTitle(c.getString(R.string.dev_section_notes)))
        body.addView(
            c.vbox(10).apply {
                background = c.shape(c.clr(R.color.surf), 20)
                pad(c, 16, 14, 16, 14)
                addView(
                    c.text(
                        c.getString(R.string.dev_notes_adb),
                        14f, 400, c.clr(R.color.on2),
                    ).apply { lineHeight = c.dp(20) },
                )
                addView(c.tonalButton(c.getString(R.string.dev_open_dev_settings)).apply {
                    setOnClickListener {
                        try {
                            c.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        } catch (e: Exception) {
                            Toast.makeText(c, c.getString(R.string.dev_open_failed, e.javaClass.simpleName), Toast.LENGTH_SHORT).show()
                        }
                    }
                }, lp(MATCH, c.dp(52)))
            },
            lp(MATCH, WRAP),
        )

        view = scaffold(c, c.getString(R.string.dev_title), { host.back() }, body)
    }

    /** Раздел с выбором одного значения из [values]: заголовок, строка на значение, примечание; выбор сразу пишется через [set]. */
    private fun <T> radioSection(body: LinearLayout, head: Int, note: Int, values: Array<T>, title: (T) -> Int, get: () -> T, set: (T) -> Unit) {
        val c = ctx
        val rows = LinkedHashMap<T, RadioRow>()
        fun refresh() {
            for ((m, row) in rows) row.setSelected(get() == m)
        }
        body.addView(c.sectionTitle(c.getString(head)))
        for (m in values) {
            val row = RadioRow(c, c.getString(title(m)), "") {
                set(m)
                refresh()
            }
            rows[m] = row
            body.addView(row.view, lp(MATCH, WRAP))
        }
        body.addView(c.text(c.getString(note), 13f, 400, c.clr(R.color.on2)), lp(WRAP, WRAP).margins(c, 8, 2, 8, 0))
        refresh()
    }

    private fun setIdrCap(m: IdrCap) {
        aa.idrCap = m
        refreshIdrCap()
    }

    private fun refreshIdrCap() {
        for ((m, row) in idrCapRows) row.setSelected(aa.idrCap == m)
    }

    private fun row(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) =
        ToggleRow(ctx, title, sub, checked, 64, false, 16f, 13f, onChange)

    /** Карточка из строк-переключателей с разделителями. */
    private fun group(rows: List<ToggleRow>): LinearLayout {
        val c = ctx
        val card = c.card()
        rows.forEachIndexed { i, r ->
            if (i > 0) card.addView(c.divider())
            card.addView(r.view, lp(MATCH, WRAP))
        }
        return card
    }

    /** Карточка «Своё разрешение»: переключатель и, когда включено, поля ширины/высоты с живым расчётом. */
    /** Набор сертификатов ГУ для рукопожатия с Android Auto (JVC или HUR), применяется при следующем подключении. */
    private fun certCard(): View {
        val c = ctx
        val sets = listOf("jvc", "hur")
        lateinit var seg: Segmented
        seg = Segmented(c, sets.map { it.uppercase() }, 16f) {
            aa.certSet = sets[it]
            seg.setSelected(it)
        }
        seg.setSelected(sets.indexOf(aa.certSet))
        return c.vbox(8).apply {
            background = c.shape(c.clr(R.color.surf), 20)
            pad(c, 12, 12, 12, 12)
            addView(seg.view, lp(MATCH, WRAP))
            addView(c.text(c.getString(R.string.set_apply_next), 14f, 400, c.clr(R.color.on2)).apply { pad(c, 6, 0, 6, 0) })
        }
    }

    private fun customResCard(): LinearLayout {
        val c = ctx
        val card = c.card()
        val toggle = ToggleRow(
            c, c.getString(R.string.dev_custom_res_title), c.getString(R.string.dev_custom_res_sub), aa.customRes, 64, false, 16f, 13f,
        ) {
            aa.customRes = it
            customDetail?.visibility = if (it) View.VISIBLE else View.GONE
            customDivider?.visibility = if (it) View.VISIBLE else View.GONE
        }
        card.addView(toggle.view, lp(MATCH, WRAP))
        val divider = c.divider()
        customDivider = divider
        card.addView(divider)

        val wField = customField().also { customWField = it }
        val hField = customField().also { customHField = it }
        fun column(label: String, field: EditText) = c.vbox(4).apply {
            addView(c.text(label, 13f, 400, c.clr(R.color.on2)))
            addView(field, lp(MATCH, c.dp(52)))
        }
        val sizes = c.hbox(8).apply {
            gravity = Gravity.BOTTOM
            addView(column(c.getString(R.string.dev_custom_w), wField), lp(0, WRAP, 1f))
            addView(c.text("×", 18f, 500, c.clr(R.color.on2)).apply { gravity = Gravity.CENTER }, c.lpDp(WRAP, 52))
            addView(column(c.getString(R.string.dev_custom_h), hField), lp(0, WRAP, 1f))
        }

        val fromHu = c.tonalButton("").also { customFromHu = it }
        customFromHuText = fromHu.getChildAt(0) as TextView
        fromHu.setOnClickListener {
            if (aa.lastHuW > 0 && aa.lastHuH > 0) {
                customUpdating = true
                wField.setText(aa.lastHuW.toString())
                hField.setText(aa.lastHuH.toString())
                customUpdating = false
                validateCustom()
            }
        }

        val calc = c.vbox(4).also { customCalc = it }
        val keys = intArrayOf(R.string.dev_custom_k_plate, R.string.dev_custom_k_margins, R.string.dev_custom_k_scale, R.string.dev_custom_k_bitrate)
        keys.forEachIndexed { i, key ->
            val value = c.text("", 14f, 500).apply { gravity = Gravity.END }.also { customVals[i] = it }
            calc.addView(c.hbox(8).apply {
                addView(c.text(c.getString(key), 14f, 400, c.clr(R.color.on2)), lp(0, WRAP, 1f))
                addView(value, lp(WRAP, WRAP))
            }, lp(MATCH, WRAP))
        }
        val err = c.text("", 14f, 500, c.clr(R.color.err)).apply { visibility = View.GONE }.also { customErr = it }
        val warn = c.text("", 13f, 400, c.clr(R.color.warn)).apply { visibility = View.GONE }.also { customWarn = it }

        val detail = c.vbox(10).apply {
            pad(c, 16, 12, 16, 14)
            addView(sizes, lp(MATCH, WRAP))
            addView(c.text(c.getString(R.string.dev_custom_hint), 13f, 400, c.clr(R.color.on2)))
            addView(fromHu, lp(MATCH, c.dp(52)))
            addView(calc, lp(MATCH, WRAP))
            addView(err, lp(MATCH, WRAP))
            addView(warn, lp(MATCH, WRAP))
            addView(c.text(c.getString(R.string.dev_custom_note), 13f, 400, c.clr(R.color.on2)))
        }
        customDetail = detail
        card.addView(detail, lp(MATCH, WRAP))

        wField.setText(aa.customW.toString())
        hField.setText(aa.customH.toString())
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!customUpdating) validateCustom()
            }
        }
        wField.addTextChangedListener(watcher)
        hField.addTextChangedListener(watcher)

        val on = aa.customRes
        detail.visibility = if (on) View.VISIBLE else View.GONE
        divider.visibility = if (on) View.VISIBLE else View.GONE
        refreshCustomFromHu()
        validateCustom()
        return card
    }

    /** Поле ввода числа: как wifiField в настройках, но 18sp/500; высота 52dp задаётся при добавлении. */
    private fun customField(): EditText = EditText(ctx).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        setTextColor(ctx.clr(R.color.on))
        setHintTextColor(ctx.clr(R.color.on2))
        typeface = ctx.sans(500)
        background = ctx.shape(ctx.clr(R.color.surf2), 14)
        pad(ctx, 16, 0, 16, 0)
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_NUMBER
        filters = arrayOf(InputFilter.LengthFilter(4))
    }

    /** ICCOA CarLink по воздуху (бета, ADR 0108): PIN с экрана машины и кнопка. PIN живёт только в поле, не сохраняется. */
    private fun iccoaCard(): LinearLayout {
        val c = ctx
        val pin = customField().apply {
            hint = c.getString(R.string.dev_iccoa_pin_hint)
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            typeface = c.sans(500)      // парольный inputType ставит моноширинный
            filters = arrayOf(InputFilter.LengthFilter(6))
        }
        iccoaPin = pin
        return c.vbox(10).apply {
            background = c.shape(c.clr(R.color.surf), 20)
            pad(c, 16, 14, 16, 14)
            addView(c.text(c.getString(R.string.dev_iccoa_note), 14f, 400, c.clr(R.color.on2)).apply { lineHeight = c.dp(20) })
            addView(pin, lp(MATCH, c.dp(52)))
            addView(c.tonalButton(c.getString(R.string.dev_iccoa_connect)).apply { setOnClickListener { onIccoaConnect() } }, lp(MATCH, c.dp(52)))
        }
    }

    /** Чего не хватает для ICCOA по воздуху: поиск по BLE (до Android 12 — геолокация) и локальная сеть на Android 17+. */
    private fun iccoaMissing(): List<String> {
        val need = if (Build.VERSION.SDK_INT >= 31) mutableListOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            else mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 37) need += Manifest.permission.ACCESS_LOCAL_NETWORK
        return need.filter { ctx.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    }

    private fun onIccoaConnect() {
        val pin = iccoaPin?.text?.toString().orEmpty()
        if (pin.isNotEmpty() && !IccoaBleInfo.validPin(pin)) {
            Toast.makeText(ctx, ctx.getString(R.string.dev_iccoa_pin_bad), Toast.LENGTH_SHORT).show()
            return
        }
        val ask = iccoaMissing()
        if (ask.isNotEmpty()) {
            iccoaAwaiting = true
            host.requestPermissions(ask.toTypedArray(), REQ_ICCOA)
            return
        }
        AppLog.i("кнопка «Подключить ICCOA»")
        ctx.startForegroundService(Intent(ctx, BridgeService::class.java).setAction(BridgeService.ACTION_ICCOA_AIR)
            .putExtra(BridgeService.EXTRA_ICCOA_PIN, pin))
    }

    /** Ответ на запрос разрешений ICCOA: выдали — подключаемся, нет — второй раз не спрашиваем. */
    override fun onPermissionResult() {
        if (!iccoaAwaiting) return
        iccoaAwaiting = false
        if (iccoaMissing().isEmpty()) onIccoaConnect()
        else Toast.makeText(ctx, ctx.getString(R.string.dev_iccoa_no_permission), Toast.LENGTH_LONG).show()
    }

    /** Кнопка «Как просит ГУ» видна, только когда ГУ уже называла размер. */
    private fun refreshCustomFromHu() {
        val ok = aa.lastHuW > 0 && aa.lastHuH > 0
        customFromHu?.visibility = if (ok) View.VISIBLE else View.GONE
        if (ok) customFromHuText?.text = ctx.getString(R.string.dev_custom_from_hu, aa.lastHuW, aa.lastHuH)
    }

    /** Проверка введённого размера: ошибка = не сохраняем, предупреждения сохранению не мешают. */
    private fun validateCustom() {
        val c = ctx
        val w = customWField?.text?.toString()?.toIntOrNull() ?: 0
        val h = customHField?.text?.toString()?.toIntOrNull() ?: 0
        val problem = when (CustomVideoMode.check(w, h)) {
            CustomResError.WIDTH_RANGE -> R.string.dev_custom_err_width
            CustomResError.HEIGHT_RANGE -> R.string.dev_custom_err_height
            CustomResError.ODD -> R.string.dev_custom_err_odd
            null -> if (encoderSupports(w, h)) 0 else R.string.dev_custom_err_encoder
        }
        if (problem != 0) {
            customErr?.text = c.getString(R.string.dev_custom_err_fmt, c.getString(problem))
            customErr?.visibility = View.VISIBLE
            customWarn?.visibility = View.GONE
            customCalc?.visibility = View.GONE
            return
        }
        customErr?.visibility = View.GONE
        aa.customW = w
        aa.customH = h
        val g = CustomVideoMode(w, h)
        val oneToOne = g.areaW == g.outW && g.areaH == g.outH
        customVals[0]?.text = c.getString(R.string.dev_custom_v_size, g.aaW, g.aaH)
        customVals[1]?.text = c.getString(R.string.dev_custom_v_size, g.marginW, g.marginH)
        customVals[2]?.text = if (oneToOne) c.getString(R.string.dev_custom_v_scale_one) else c.getString(R.string.dev_custom_v_scale, g.scale)
        customVals[3]?.text = c.getString(R.string.dev_custom_v_bitrate, g.bitrate / 1_000_000.0)
        customCalc?.visibility = View.VISIBLE
        val warns = buildList {
            if (w % 16 != 0 || h % 16 != 0) add(c.getString(R.string.dev_custom_warn_16))
            if (g.scale > 1.3) add(c.getString(R.string.dev_custom_warn_scale))
            if (!aa.transcode) add(c.getString(R.string.dev_custom_warn_transcode))
        }
        customWarn?.text = warns.joinToString("\n")
        customWarn?.visibility = if (warns.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun encoderSupports(w: Int, h: Int): Boolean {
        val list = avcEncoders ?: return true
        return list.any {
            try {
                it.isSizeSupported(w, h)
            } catch (e: Exception) {
                false
            }
        }
    }

    private fun confirmClear() {
        AlertDialog.Builder(ctx, R.style.Theme_Headswap_Dialog)
            .setTitle(R.string.dev_clear_title)
            .setMessage(R.string.dev_clear_message)
            .setPositiveButton(R.string.dev_clear_confirm) { _, _ ->
                AppLog.clearRing()
                val n = LogShare.deleteOldLogs(ctx)
                lastLog = "\u0000"
                Toast.makeText(ctx, ctx.resources.getQuantityString(R.plurals.dev_deleted_old_files, n, n), Toast.LENGTH_SHORT).show()
                tick()
            }
            .setNegativeButton(R.string.dev_clear_cancel, null)
            .show()
    }

    override fun onShow() {
        refreshCustomFromHu()
        lastLog = "\u0000"
        tick()
    }

    override fun tick() {
        val c = ctx
        statusView.text = CarLifeState.summary() + "\n" + AaState.summary()
        val lines = AppLog.lastLines()
        val joined = lines.joinToString("\n")
        if (joined == lastLog) return
        lastLog = joined
        logMeta.text = c.getString(
            R.string.dev_log_meta,
            c.resources.getQuantityString(R.plurals.dev_log_lines, lines.size, lines.size),
            LogShare.sizeText(c, AppLog.file),
        )
        val atBottom = logScroll.scrollY + logScroll.height + c.dp(40) >= logView.height
        logView.text = colorize(lines)
        if (atBottom) logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
    }

    /** Время приглушено, ошибки/предупреждения/успех окрашены. */
    private fun colorize(lines: List<String>): CharSequence {
        val c = ctx
        val dim = (c.clr(R.color.on2) and 0x00FFFFFF) or 0xBF000000.toInt()
        val sb = SpannableStringBuilder()
        for ((i, l) in lines.withIndex()) {
            if (i > 0) sb.append('\n')
            val split = if (l.length > 13 && l[2] == ':' && l[12] == ' ') 12 else 0
            val start = sb.length
            sb.append(l)
            if (split > 0) sb.setSpan(ForegroundColorSpan(dim), start, start + split, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val msg = l.substring(split)
            val color = when {
                ERR_RE.containsMatchIn(msg) -> c.clr(R.color.err)
                WARN_RE.containsMatchIn(msg) -> c.clr(R.color.warn)
                OK_RE.containsMatchIn(msg) -> c.clr(R.color.ok)
                else -> c.clr(R.color.on)
            }
            sb.setSpan(ForegroundColorSpan(color), start + split, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }

    private companion object {
        /** Разрешения ICCOA; коды 37–44 заняты (MainActivity, SettingsScreen, PhoneActivationBlock). */
        const val REQ_ICCOA = 45
        const val VIDEO_HOLD_STEP_MS = 50
        val ERR_RE = Regex("ERROR|ОШИБКА|FAIL|упал|Exception")
        val WARN_RE = Regex("ОТКАТ|потерян|не пришёл|недоступен|не вышло|!!!|не удалось|отброшен")
        val OK_RE = Regex("\\bOK\\b|загружен|подключена|первый IDR|успеш")
    }
}
