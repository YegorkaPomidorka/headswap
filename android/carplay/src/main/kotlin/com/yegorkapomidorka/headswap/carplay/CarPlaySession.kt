package com.yegorkapomidorka.headswap.carplay

import io.github.shaonialife.cardeck.airplay.AirPlayClient
import io.github.shaonialife.cardeck.airplay.PairVerifyClient
import io.github.shaonialife.cardeck.audio.AudioCodec
import io.github.shaonialife.cardeck.audio.AudioProfile
import io.github.shaonialife.cardeck.audio.AudioProfileMemory
import io.github.shaonialife.cardeck.audio.AudioSender
import io.github.shaonialife.cardeck.audio.AudioTuning
import io.github.shaonialife.cardeck.bt.runSenderSession
import io.github.shaonialife.cardeck.iap2.Iap2MessageIds
import io.github.shaonialife.cardeck.iap2.Iap2SenderSession
import io.github.shaonialife.cardeck.iap2.ReceiverProfile
import io.github.shaonialife.cardeck.input.ConsumerKeys
import io.github.shaonialife.cardeck.input.TouchReports
import io.github.shaonialife.cardeck.net.AirPlayFeatures
import io.github.shaonialife.cardeck.net.CarPlayCtrlAdvertiser
import io.github.shaonialife.cardeck.net.EndpointHosts
import io.github.shaonialife.cardeck.transport.DuplexStream
import io.github.shaonialife.cardeck.transport.Iap2LinkChannel
import io.github.shaonialife.cardeck.video.VideoSender
import java.io.IOException
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Оркестратор CarPlay-сессии (порт SessionController из cardeck v0.1.13, MIT): BT iAP2 → Wi-Fi машины →
 * ctrl-приглашение → AirPlay pairing/SETUP → видео/аудио/тач. Всё платформенное — через [CarPlayHost].
 * Порядок шагов и обходы под конкретные ГУ сохранены как в оригинале (комментарии с датами — оттуда же).
 *
 * 进程级会话中枢（原版为 object）：一个实例 = 一条会话管线的唯一持有者。
 */
class CarPlaySession(
    private val host: CarPlayHost,
) {
    private companion object {
        /**
         * 等车机 ctrl 邀请的上限（事件驱动，收到即走）。
         * 参考实现以邀请为连接触发点；实测邀请在 ctrl 重注册后 ~1.0-1.3s 到达。
         * 车机不发邀请时（旧机型）由「已发现 _airplay._tcp」提前放行，最坏也只等这么久。
         */
        const val CTRL_INVITE_WAIT_MS = 4_000L

        /** 端点不完整时等 mDNS 缓存命中：绑网时已开始发现，通常几百毫秒内命中。 */
        const val ENDPOINT_RESOLVE_WAIT_MS = 3_000L

        /**
         * 明文 SETUP 被拒后「加密升级」补配对的上限（参考实现 handle_setup_result 路径）。
         * 只在实际被拒时才走到这里，正常车机零成本；不支持配对的接收端会在
         * pair-setup 收到 404/405/455 后立刻放弃，不会等满这个窗口。
         */
        const val PAIRING_UPGRADE_WINDOW_MS = 30_000L

        /**
         * 明文会话初始 SETUP 的重试窗口。pre-HomeKit 车机的 AirPlay 端口常在
         * 「用户点车机上的手机图标」后才开放；端口晚开 1~2 秒不该让整轮失败。
         */
        const val INITIAL_SETUP_WINDOW_MS = 30_000L

        /**
         * 等车机热点绑定的窗口（秒）。
         * 旧值 5s 会在成功前 116ms 误判失败并放弃整轮会话（见 bindCarWifiAndRegister）。
         */
        const val WIFI_BIND_WAIT_S = 15L

        /**
         * 等用户确认「连接车机热点」系统弹窗的上限（应用专属网络）。
         * 系统确认框可能停留很久；用户取消连接时 [connectCancelled] 会即时退出。
         */
        const val SPECIFIER_JOIN_TIMEOUT_MS = 120_000L

        /**
         * 音频「存活窗口」（ms）：超过它才认为该档位可用。
         * 依据 2026-10-19 实测：拆链发生在音频起流后 6.5s；取 20s 留足车机音频通路初始化
         * 与首个欠载周期的余量。
         */
        const val AUDIO_PROFILE_PROBE_MS = 20_000L

        /** iAP2 RFCOMM 会话超时：手机主动连车机 / 车机连入手机（значения Iap2BluetoothClient/Server оригинала）。 */
        const val CLIENT_SESSION_TIMEOUT_MS = 90_000L
        const val SERVER_SESSION_TIMEOUT_MS = 60_000L
    }

    /**
     * 当前已绑定到哪个车机热点（bindCarWifiAndRegister 成功后写入）。
     * 端点交接时若已绑定到同一 SSID，跳过二次绑定——它内部先
     * release() 解绑，会打断刚注册好的 ctrl mDNS 广播并白等系统重连。
     */
    @Volatile
    private var boundCarSsid: String? = null

    /** WiFi 绑定互斥：auto-join 与端点交接两条路径可能同时绑定同一热点。 */
    private val wifiBindLock = Any()

    private val ctrlAdvertiser = CarPlayCtrlAdvertiser(host.mdns, { host.bluetoothMac() }) { line -> appendLog(line) }

    /**
     * 常驻 `_airplay._tcp` 发现器（绑定车机网络后创建）。
     * 加入热点即开始后台发现，交接端点时地址多半已就绪，不再现查现等。
     */
    @Volatile
    private var endpointBrowser: AirplayBrowser? = null

    @Volatile
    private var videoSender: VideoSender? = null

    /** Растёт на каждом [retireSession]: поздние колбэки старого стрима (onEnded, первый кадр) на UI не влияют. */
    @Volatile
    private var streamGeneration = 0

    /** 当前会话的屏幕句柄槽：与 VideoSender 的 onEnded 共用同一个引用，保证 stop 只发生一次。 */
    @Volatile
    private var currentScreen: AtomicReference<ScreenHandle?>? = null

    @Volatile
    private var audioSender: AudioSender? = null

    @Volatile
    private var currentClient: AirPlayClient? = null

    /** 当前会话的共享密钥与接收端地址：音频授权晚于连接时，动态补启音频用。 */
    @Volatile
    private var currentSharedSecret: ByteArray? = null

    @Volatile
    private var currentAudioHost: String? = null

    /** 本次会话是否在车机侧播放声音（由宿主在 [start] 前设置；默认关，与原版一致）。 */
    @Volatile
    var audioEnabledForSession: Boolean = false

    /**
     * 「开启声音（兼容档）」：候选里把非 media 档（compatibility 等）排前面。
     * 2026-10-19 Honda HFT 实测——media 档只声明 44.1k，该车机音频通路只吃得下 48k，
     * 走默认档会「上线几秒后整车机拆链」。
     */
    @Volatile
    var audioPreferCompat: Boolean = false

    /** 本轮真正用上的音频档位（拆链归因与记忆回写用；null = 本次没有音频）。 */
    @Volatile
    private var activeAudioProfile: AudioProfile? = null

    /** 音频档位记忆的键（车机身份文本，见 [AirPlayClient.receiverIdentity]）。 */
    @Volatile
    private var activeAudioReceiverKey: String = ""

    /** 音频通道真正开始推流的时刻（uptimeMillis）；0 = 未开始。 */
    @Volatile
    private var activeAudioStartedAt: Long = 0L

    /** 会话建立互斥（端点交接 → 配对 → 推流全程只允许一条）。 */
    private val sessionStarting = AtomicBoolean(false)

    /**
     * 交接流程已在跑、但 AirPlayClient 尚未创建时收到的晚到端点（0x4301）。
     * 配对线程起步时取用一次后清空——此刻没有 client 可更新，丢了就白等到下一轮。
     */
    @Volatile
    private var pendingEndpointUpdate: Iap2SenderSession.CarPlayEndpoint? = null

    /** 用户取消连接：配对线程在关键检查点看到后中止（mDNS/配对等待无法中途打断，粒度秒级）。 */
    @Volatile
    private var connectCancelled: Boolean = false

    /** [start] 已调用且 [disconnect] 尚未调用（替代原版的 bluetoothClient/Server.isRunning）。 */
    @Volatile
    private var btStarted = false

    /**
     * 会话静默：CarPlay 会话已建立（任一路径成功拿到端点后置位）时宿主的 BT 客户端暂停一切出站连接
     * （原版的 BtSessionGate.sessionActive）。会话结束/手动断开时清除。
     */
    @Volatile
    internal var sessionActive = false

    /** 活跃的 iAP2 控制会话（原版 activeChannel）：用户终态断开时整体关闭。 */
    private val activeLinks = CopyOnWriteArraySet<Iap2LinkChannel>()

    // 车机触摸坐标（通告视图坐标系，如 1160×540）→ 流坐标（如 1450×674）：见 [mapTouchContact]。
    @Volatile
    private var touchViewW = 0

    @Volatile
    private var touchViewH = 0

    @Volatile
    private var touchStreamW = 0

    @Volatile
    private var touchStreamH = 0

    /** 触摸/隧道事件低频计数（保持日志节流行为一致）。 */
    @Volatile
    private var touchLogCount = 0

    /** 车机媒体键「释放」报文计数（值为 0 的 1 字节报告，静默丢弃，仅计数备查）。 */
    @Volatile
    private var consumerReleaseCount = 0

    @Volatile
    private var iapEventMessageCount = 0

    /** 推流是否在进行（原版以 videoSender.isRunning 为准）。 */
    val isStreaming: Boolean get() = videoSender?.isRunning == true

    /** 追加一行日志。 */
    private fun appendLog(message: String) {
        // NUL 会写进日志文件：文本编辑器/文件管理器打不开（Read 工具也会判为二进制），
        // 用户反馈日志时等于白导。0x4301 的定长地址字段曾原样打印出多个 NUL
        // （2026-10-18 实测 216 个），这里替换成可见占位符——顺带让「字符串里有脏字节」
        // 在日志上直接可见，而不是隐形成 InetSocketAddress 的解析失败。
        host.log(if (message.indexOf('\u0000') >= 0) message.replace("\u0000", "␀") else message)
    }

    /** Шаг или ошибка в UI кодом; сырой текст остаётся в логе для диагностики. */
    private fun phase(phase: CarPlayPhase, text: String) {
        appendLog("PHASE: $text")
        host.onPhase(phase)
    }

    /** Короткая фоновая задача (замена Bg.run приложения-оригинала): daemon-нить с именем задачи. */
    private fun runBg(
        name: String,
        block: () -> Unit,
    ) {
        Thread({ runCatching(block).onFailure { appendLog("SESSION: 后台任务 $name 异常 - ${it.message}") } }, name).apply {
            isDaemon = true
            start()
        }
    }

    /** 取消「连接中」：停链路 + 置取消标志，卡在错误网络/等待回连时用户可主动脱身。 */
    fun cancelConnecting() {
        connectCancelled = true
        appendLog("SESSION: 用户取消连接——正在停止蓝牙/WiFi 链路")
        disconnect()
        // 强制释放互斥：配对流程线程可能阻塞在不可中断的连接/mDNS 等待上（如手机
        // 不在热点网段时连热点 IP），finally 遥遥无期——用户显式取消即强制解锁，
        // 否则英雄卡永久「正在连接」（旧流程产出已被 retireSession 清理，无冲突）
        sessionStarting.set(false)
        phase(CarPlayPhase.CANCELLED, "已取消连接")
    }

    /** 车机热点（应用专属网络）被系统断开（车机熄火/离开范围）：明确告知，不让状态在「已连接」与失败之间静默摇摆。 */
    fun onCarNetworkLost() {
        val ssid = boundCarSsid
        boundCarSsid = null
        phase(CarPlayPhase.WIFI_LOST, "车机热点已断开（$ssid）")
        appendLog(">>> 车机热点 \"$ssid\" 已断开——本次会话需重新连接")
    }

    /** 状态行文本。 */
    fun statusLine(): String =
        "wifi=${host.currentCarNetwork() != null} " +
            "bt=$btStarted ctrl=${ctrlAdvertiser.port > 0}"

    /** 会话是否活跃（推流进程或 BT 任一在跑）。 */
    fun isSessionRunning(): Boolean = isStreaming || btStarted

    /**
     * 「启动连接」主体：双向蓝牙 + ctrl 广播。
     * 幂等：已有会话时 BT 不重复启动，不会双开。
     */
    fun start() {
        connectCancelled = false
        phase(CarPlayPhase.BT_READY, "蓝牙就绪，等待车机回连…")
        // 能力发布先于连接（参考实现的做法：ctrl 服务在会话一开始就常驻广播
        // `_carplay-ctrl._tcp`，之后每 1s force_announce，收到车机邀请才建 AirPlay）。
        // 我们此前要等 0x5703 才注册，导致「车机发现手机」这一步总落在热点绑定之后，
        // 每轮多花 1~3 秒；现在启动连接即发布，换网时 ensureForNetwork 会自动重注册。
        ctrlAdvertiser.resetInviteCount()
        // 后台发布：start() 里要解析真实蓝牙 MAC，不能占住调用线程
        runBg("ctrl-publish") { ctrlAdvertiser.start() }
        // 真车路径：手机主动连车机（SDP …caff 配件服务）
        // 测试台路径：监听手机侧 iPhone UUID，等 DiPlay/xcertplay 回连
        if (btStarted) return
        btStarted = true
        host.startBluetooth(busy = { sessionActive || activeLinks.isNotEmpty() }, onLink = ::onBtLink)
    }

    /** RFCOMM 链路交接：在宿主的 BT 线程上阻塞到 iAP2 会话结束（原版 Iap2BluetoothClient/Server.runSession）。 */
    private fun onBtLink(
        stream: DuplexStream,
        peer: String,
        inbound: Boolean,
    ) {
        val source = if (inbound) "车机回连" else "主动连车机"
        val channel =
            Iap2LinkChannel(stream, name = if (inbound) "iap2-bt" else "iap2-bt-car") { line -> appendLog(line) }
        activeLinks.add(channel)
        try {
            channel.runSenderSession(
                host.store,
                { host.bluetoothMac() },
                host.deviceName(),
                if (inbound) SERVER_SESSION_TIMEOUT_MS else CLIENT_SESSION_TIMEOUT_MS,
                { line -> appendLog(line) },
                { endpoint -> onCarPlayEndpoint(endpoint, source) },
                { wifi -> onWifiCredentials(wifi) },
                { endpoint -> onLateEndpoint(endpoint, source) },
            )
        } catch (error: IOException) {
            appendLog(if (inbound) "SESSION 失败: ${error.message}" else "BT-C: SESSION 失败 - ${error.message}")
        } finally {
            activeLinks.remove(channel)
            channel.close()
            appendLog(
                if (inbound) {
                    "SESSION 结束，等待接收端重连（BT 监听仍在运行）"
                } else {
                    "BT-C: 本轮会话结束（客户端仍在运行，将自动重连）"
                },
            )
        }
    }

    /** 「断开连接」。 */
    fun disconnect() {
        pendingEndpointUpdate = null
        retireSession()
        // BT 控制会话只在这里（用户终态）退役，socket close 让保活读循环立刻退出：
        // 否则它阻塞到对端超时（实测 ~24s）才结束，用户取消后英雄卡持续转圈。
        // 配对中绝不能断——DiPlay 在隧道 iAP2 就绪前看到 RFCOMM 断开即判
        // bring-up failed 并拆整轮无线栈（含推流中的 AirPlay 会话，2026-10-16 实测）。
        detachActiveBtSessions()
        phase(CarPlayPhase.DISCONNECTED, "")
        btStarted = false
        host.stopBluetooth()
        ctrlAdvertiser.stop()
        endpointBrowser?.stop()
        endpointBrowser = null
        host.releaseCarWifi()
        boundCarSsid = null
        appendLog("已手动断开")
    }

    /** 会话结束/新周期开始前彻底退役上一代会话（旧管线泄漏会累积编码器/虚拟显示器，最终 dequeueBuffer -19）。 */
    private fun retireSession() {
        streamGeneration++
        videoSender?.stop()
        videoSender = null
        audioSender?.stop()
        audioSender = null
        currentSharedSecret = null
        currentAudioHost = null
        currentScreen?.getAndSet(null)?.stop()
        currentScreen = null
        touchViewW = 0
        touchViewH = 0
        touchStreamW = 0
        touchStreamH = 0
        currentClient?.cancelled = true
        currentClient?.close()
        currentClient = null
        // 注意：这里绝不能 detach BT 控制会话。本方法在每轮配对起步时也会执行，
        // 而 DiPlay 在 WiFi 隧道就绪前看到 RFCOMM 断开即判 bring-up failed、
        // closeWirelessStack 拆掉整轮无线栈（Bonjour/热点/AirPlay 服务），把已建立
        // 甚至正在推流的 AirPlay 会话一起拆掉——「连上约 3 秒即断」循环的根因
        // （2026-10-16 实测）。BT 退役只在用户终态做，见 disconnect()。
        // 解除会话静默：出站探测恢复（下次会话建立时会再次置位）
        sessionActive = false
    }

    /** 会话已建立、但音频尚未启动时，动态补启（音频授权晚于连接的场景）。 */
    @Synchronized
    fun maybeStartAudioNow() {
        val client =
            currentClient ?: run {
                appendLog("MODE: 音频已就绪（当前无会话——下次连接时自动启用音频）")
                return
            }
        val secret = currentSharedSecret
        if (secret == null) {
            appendLog("MODE: 明文会话（未配对）无共享密钥——不补启音频")
            return
        }
        if (audioSender?.isRunning == true) return
        appendLog("MODE: 会话进行中，动态补启音频通道…")
        startAudioChannel(client, secret, currentAudioHost)
    }

    /**
     * 0x5703 到达（拿到车机热点凭据）立即执行——真车 0x4301 的前置条件：
     * 车机在 WiFi 网络上发现手机的 `_carplay-ctrl._tcp`（TXT id=真实蓝牙 MAC）后
     * 主动发 `GET /ctrl-int/1/connect` 邀请，邀请被接受才发 0x4301。
     * 因此这里必须：绑车机 WiFi → 广播 ctrl；晚于 0x4300 则双方互等死锁（Audi 实测）。
     */
    private fun onWifiCredentials(wifi: Iap2SenderSession.WifiConfiguration) {
        // 会话推流中收到的 0x5703 是冗余凭据（DiPlay 控制器周期重连会重发一轮
        // Phase 1，2026-10-15 实测「连上后自动断开」循环的推手之一）：此时再走绑定
        // 流程会 release+重绑进程网络（扰动正在推流的 socket）、force 重注册 ctrl
        // mDNS（DiPlay 视为手机重新上线、再拉一轮 RFCOMM）。
        if (videoSender?.isRunning == true) {
            appendLog("0x5703 冗余凭据（会话推流中）——保持现有 WiFi 绑定与 ctrl 广播不变")
            return
        }
        phase(CarPlayPhase.WIFI_CREDENTIALS, "拿到车机热点凭据，绑定 WiFi…")
        appendLog(">>> 拿到车机热点凭据（0x5703）——立即绑定 WiFi + 广播 _carplay-ctrl")
        // ctrl 广播已在 start 时发布（参考实现：连接前保持发布能力在线）。
        // 这里登记 SSID 并让注册对齐一次；加入热点后 joinCarWifi 还会 force
        // 重注册，把组播落到车机所在网络（真车实测必需）。
        ctrlAdvertiser.ensureForNetwork(wifi.ssid)
        appendLog("CTRL: 广播已在启动连接时发布，此处对齐到热点 ${wifi.ssid}")
        // 绑定与切换统一走自动加入流程：必须先核对真实 SSID 再决定绑定或切换
        // （手机连着公司 WiFi 时盲绑会误判已在车机热点，ctrl 广播落在错误网络 → 双方互等死锁）
        autoJoinCarWifi(wifi)
    }

    /**
     * 加入车机热点：宿主负责切网（应用专属网络）；失败时 [joinCarWifi] 已写入阶段提示，
     * 本轮 0x4301 到达时 onCarPlayEndpoint 会再走一次加入流程。
     * 各环节检查 [connectCancelled]——用户取消后不得继续跑（否则 phase 被覆盖、ctrl 广播被重新拉起，表现为「取消不了」）。
     */
    private fun autoJoinCarWifi(wifi: Iap2SenderSession.WifiConfiguration) {
        runBg("wifi-auto-join") {
            if (connectCancelled) return@runBg
            joinCarWifi(wifi)
        }
    }

    /**
     * 用应用专属网络加入车机热点，成功后宿主已把该网络交给 [CarPlayHost.currentCarNetwork]。
     * 原版里这里还有「询问是否清除系统保存的同名热点」和 Shizuku 回退——属于 UI/Shizuku，已随宿主处理。
     */
    private fun joinCarWifi(wifi: Iap2SenderSession.WifiConfiguration): CarNetworkLink? {
        phase(CarPlayPhase.WIFI_JOINING, "正在加入车机热点 ${wifi.ssid}…（不影响移动数据）")
        appendLog(
            ">>> 以应用专属网络加入 \"${wifi.ssid}\"（不保存为系统 WiFi，其它应用继续走 4G/5G）",
        )
        val link =
            synchronized(wifiBindLock) {
                val existing = host.currentCarNetwork()
                if (boundCarSsid == wifi.ssid && existing != null) {
                    appendLog("WIFI: 应用专属网络已在位——跳过重复加入")
                    existing
                } else {
                    host.joinCarWifi(wifi, SPECIFIER_JOIN_TIMEOUT_MS) { connectCancelled }
                }
            }
        if (link != null) {
            boundCarSsid = wifi.ssid
            phase(CarPlayPhase.WIFI_JOINED, "已加入车机热点")
            // 关键时机：绑定完成后再注册，车机才能看到 ctrl 广播
            ctrlAdvertiser.ensureForNetwork(wifi.ssid, force = true, network = link.id)
            appendLog(">>> WiFi 已加入车机热点（应用专属网络），ctrl 广播已重新注册，等待车机 ctrl 邀请")
        } else if (!connectCancelled) {
            phase(CarPlayPhase.WIFI_JOIN_FAILED, "未能加入车机热点 ${wifi.ssid}——请到 WLAN 设置手动连接")
            appendLog("WIFI: 应用专属网络加入未成功")
        }
        return link
    }

    /**
     * 等手机进入车机热点（用户在系统里手动连上）并重注册 ctrl 广播；绑定超时给出指引。
     *
     * 绑定动作用 [wifiBindLock] 串行化：auto-join 线程与端点交接线程都可能触发，
     * 并发绑定会互相 release（解绑瞬间 mDNS 广播直接失效）。
     *
     * 等待窗口 [WIFI_BIND_WAIT_S] 必须够长：onAvailable
     * 在「手机还没连上任何 WiFi、用户正在系统设置里手动加入热点」时，要等到真正
     * 关联+DCHP 完成才回调。旧值 5s 在奥迪实测中是致命竞态——20:02:09.352 判定
     * 「不在热点」放弃整轮会话，20:02:09.467（**116ms 后**）onAvailable 就到了并
     * 绑定成功；用户被迫多等一轮 BT 重连（+13s）。宁可可中断地多等，也不要假失败。
     *
     * @return 进程网络是否绑定成功
     */
    private fun bindCarWifiAndRegister(ssid: String): Boolean {
        var bound = false
        synchronized(wifiBindLock) {
            // 另一个路径已经绑定同一热点：别再走一遍
            if (boundCarSsid == ssid && host.currentCarNetwork() != null) {
                bound = true
            } else {
                // 分片等待：期间用户取消要能立刻退出，不必等满窗口
                val deadline = uptimeMillis() + WIFI_BIND_WAIT_S * 1_000
                while (!connectCancelled && !bound && uptimeMillis() < deadline) {
                    val current = host.currentCarNetwork()
                    if (current != null && (current.ssid == null || current.ssid == ssid)) {
                        bound = true
                    } else {
                        try {
                            Thread.sleep(200)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                }
                if (bound) boundCarSsid = ssid
            }
        }
        if (bound && !connectCancelled) {
            phase(CarPlayPhase.WIFI_JOINED, "已加入车机热点")
            // 关键时机：绑定完成后再注册，车机才能看到 ctrl 广播
            ctrlAdvertiser.ensureForNetwork(ssid, force = true, network = host.currentCarNetwork()?.id)
            appendLog(">>> WiFi 已绑定车机热点，ctrl 广播已重新注册，等待车机 ctrl 邀请（随后才回 0x4301）")
        } else if (!connectCancelled) {
            phase(CarPlayPhase.NOT_IN_CAR_WIFI, "手机不在车机热点——请到 WLAN 设置加入 $ssid")
            appendLog(
                ">>> 等待 ${WIFI_BIND_WAIT_S}s 仍未绑定到 \"$ssid\"——" +
                    "请在 系统设置>WLAN 手动加入该热点后重新连接",
            )
        }
        return bound
    }

    /** 复现「BT 控制已结束」状态：断开当前任一路径的 iAP2 控制会话（DiPlay 只在此状态应答 RTSP）。 */
    private fun detachActiveBtSessions() {
        activeLinks.forEach { channel ->
            activeLinks.remove(channel)
            channel.close()
            appendLog("BT: 已主动断开当前控制会话")
        }
    }

    /**
     * 等车机 ctrl 邀请（`GET /ctrl-int/1/connect`）——参考实现的连接触发点。
     *
     * 邀请意味着「车机已在 WiFi 上发现我们，且已把 AirPlay 端口打开」，此时连
     * AirPlay 才不会被 Connection refused。旧实现用固定 sleep 1.6s 赌邀请已到：
     * 车机快时白等，慢时又不够。这里事件驱动，并且若 mDNS 已发现 `_airplay._tcp`
     * （端口确定可连）也立即放行，避免旧机型不发邀请时白等满窗口。
     *
     * @return true = 收到邀请 / 已发现端点；false = 等待窗口耗尽
     */
    private fun awaitCtrlInvite(
        ssid: String,
        timeoutMillis: Long,
    ): Boolean {
        val deadline = uptimeMillis() + timeoutMillis
        val startedAt = uptimeMillis()
        var lastLogAt = startedAt
        var reannounced = false
        while (uptimeMillis() < deadline) {
            if (connectCancelled) return false
            val invites = ctrlAdvertiser.inviteCount
            if (invites > 0) {
                appendLog(
                    "CTRL: ✓ 收到车机邀请（${uptimeMillis() - startedAt}ms，第 $invites 次）" +
                        "——立即连接 AirPlay",
                )
                return true
            }
            if (endpointBrowser?.awaitEndpoint(0) != null) {
                appendLog(
                    "CTRL: 已发现 _airplay._tcp（未收到邀请，旧机型行为）——直接连接 AirPlay",
                )
                return true
            }
            val now = uptimeMillis()
            // 实测：iPhone 的 Bonjour 公告常被车机丢弃——它在每次邀请前都
            // force_announce。这里在等待中途补发一次，覆盖「绑网瞬间公告丢失」的情况。
            if (!reannounced && now - startedAt >= 2_000) {
                reannounced = true
                appendLog("CTRL: 2s 未收到邀请——强制重新公告一次（真 iPhone 同款 force_announce）")
                ctrlAdvertiser.ensureForNetwork(ssid, force = true, network = host.currentCarNetwork()?.id)
            }
            if (now - lastLogAt > 1_200) {
                appendLog("CTRL: 等待车机 ctrl 邀请…（已等 ${now - startedAt}ms）")
                lastLogAt = now
            }
            try {
                Thread.sleep(50)
            } catch (_: InterruptedException) {
                return false
            }
        }
        appendLog("CTRL: ${timeoutMillis}ms 未收到邀请——按超时继续连接（可能车机走旧发现路径）")
        return false
    }

    /**
     * 音频通道（手机 → 车机，RTP over UDP）：SETUP type=100 协商 → 播放捕获 → ChaCha 封包推流。
     *
     * 依赖宿主的音频捕获（[CarPlayHost.openPcm]），且需 [audioEnabledForSession]——
     * 音视频同时推流显著增加负载（实测会卡顿/断连）。
     *
     * @return 音频通道是否真正启动（调用方据此决定是否补发 RECORD 激活新加入的流）
     */
    private fun startAudioChannel(
        client: AirPlayClient,
        sharedSecret: ByteArray?,
        receiverHost: String?,
    ): Boolean {
        if (!audioEnabledForSession) {
            appendLog("AUDIO: 本次连接未开启车机侧声音——仅推视频")
            return false
        }
        if (sharedSecret == null) {
            // 明文会话（et=NONE）没有共享密钥可派生 DataStream 输出密钥：
            // 推出去的 RTP 车机无法解密。宁可不推，也不要制造「有包无声」的假象。
            appendLog("AUDIO: 明文会话（未配对）无共享密钥——跳过音频通道")
            return false
        }
        if (receiverHost == null) {
            appendLog("AUDIO: 无接收端可用地址，跳过音频通道")
            return false
        }
        if (!host.pcmAvailable()) {
            appendLog(
                "AUDIO: 缺少音频捕获权限（播放捕获不可用）——音频通道未启动。" +
                    "授权后可即时补启（无需重连）",
            )
            return false
        }
        return try {
            // 车机身份 → 只用于「本车机哪些音频档位踩过雷」的持久化记忆。
            val identity = client.receiverIdentity()
            // 音频封装参数已定案（见 AudioTuning），不再提供切换
            val tuning = AudioTuning.RAW_SPF
            val entry = AudioProfileMemory.load(host.store, identity)
            if (entry.disabled) {
                // 以前「全部档位都导致拆链」会自动退成只推视频，并要用户去弹窗里手点
                // 「清除记忆」。现在音频通路已换成 AAC-LC 且实测能稳定跑满 147s，
                // 旧结论不再可信：用户既然主动选了「开启声音」，就直接清记忆重试。
                AudioProfileMemory.clearAll(host.store)
                appendLog("AUDIO: 本车机（$identity）有「全部档位拆链」的旧记忆，已自动清除并重试")
            }
            val candidates = client.audioCandidates(preferCompat = audioPreferCompat)
            val ordered = AudioProfileMemory.order(candidates, entry)
            if (ordered.isEmpty()) {
                appendLog("AUDIO: 没有可用音频档位（候选=${candidates.map { it.label }}）——仅推视频")
                return false
            }
            appendLog(
                "AUDIO: 音频档位候选=${ordered.map { it.label }}" +
                    "（本车机记忆：${AudioProfileMemory.describe(entry)}；" +
                    "封装=${tuning.detail}）",
            )
            // SETUP 失败不会扰动会话（车机只是不接这条流的请求），所以本会话内就把候选
            // 试完，不必等下一次连接。这一点对当前场景很关键：102/AAC-LC 与 100/PCM 是
            // 两条完全不同的通路，前者不被接受时应当立刻退到后者，而不是让用户白连一次。
            var chosen: AudioProfile? = null
            var streamInfo: AirPlayClient.AudioStreamInfo? = null
            for (candidate in ordered) {
                val result = client.runAudioStream(sharedSecret, candidate, tuning)
                if (result != null) {
                    chosen = candidate
                    streamInfo = result
                    break
                }
                // SETUP 被拒不等于「车机不兼容」：可能只是资源仲裁/网络抖动，
                // 不能据此把整台车机的音频判死（置 disabled 只认「拆链」证据）。
                AudioProfileMemory.recordRejected(
                    host.store,
                    identity,
                    candidate.key,
                    ordered.map { it.key }.toSet(),
                    markExhausted = false,
                )
                appendLog("AUDIO: 档位 ${candidate.label} 协商失败——本会话继续试下一档")
            }
            val profile = chosen
            val audio = streamInfo
            if (profile == null || audio == null) {
                appendLog("AUDIO: 全部候选档位协商失败（共 ${ordered.size} 档）——本次仅推视频")
                return false
            }
            // 采样率只有 SETUP 之后才知道：捕获源在这里才能开
            val pcm = host.openPcm(audio.sampleRate, AudioSender.CHANNELS)
            if (pcm == null) {
                appendLog("AUDIO: 音频捕获未能打开（${audio.sampleRate}Hz）——音频通道未启动")
                return false
            }
            activeAudioProfile = profile
            activeAudioReceiverKey = identity
            activeAudioStartedAt = uptimeMillis()
            val sender =
                AudioSender(
                    host = receiverHost,
                    dataPort = audio.dataPort,
                    streamKey = audio.streamKey,
                    log = { line -> appendLog(line) },
                    muteMedia = { host.muteMedia() },
                    restoreMedia = { host.restoreMedia() },
                    aacEncoder =
                        if (profile.codec == AudioCodec.AAC_LC) {
                            host.aacEncoder(audio.sampleRate, AudioSender.CHANNELS)
                        } else {
                            null
                        },
                    net = host.currentCarNetwork() ?: NetBinding.DEFAULT,
                    sampleRate = audio.sampleRate,
                    codec = profile.codec,
                    streamType = profile.streamType,
                    adtsFrames = tuning.adts,
                    // 同步包目标端口：车机在 SETUP 应答里下发。缺了它就没有 RTP↔NTP 锚点，
                    // 接收端只能「按到达时刻猜」，严格的实现干脆不排播（2026-10-20 实测）。
                    controlPort = audio.controlPort,
                )
            audioSender = sender
            if (!sender.start(pcm)) {
                audioSender = null
                activeAudioProfile = null
                activeAudioStartedAt = 0L
                false
            } else {
                true
            }
        } catch (error: Exception) {
            appendLog("AUDIO: 通道启动异常 - ${error.message}")
            audioSender = null
            activeAudioProfile = null
            activeAudioStartedAt = 0L
            false
        }
    }

    /**
     * 会话结束时的**音频拆链归因**（2026-10-19 Honda HFT / Alpine 实测新增）。
     *
     * 现象：选了「视频+音频」后会话能建立、视频也正常，但音频起流约 6s 后车机把整条
     * AirPlay 会话拆掉（`EVENT: 读取结束 - Connection reset`），只推视频则稳定。
     * 车机侧不会告诉我们「哪一档音频不兼容」，只能用存活时间反推：
     *  - 音频起流后**没跑满** [AUDIO_PROFILE_PROBE_MS] 就整链被拆 → 判该档位不兼容，
     *    记入本车机名单（全部档位都被判死则置 disabled，下次直接只推视频）；
     *  - 跑满了 → 记为该档位可用，下次连接直接首选。
     *
     * 注意只在「确实起过音频」时归因；纯视频会话结束不做任何记忆改写。
     */
    private fun attributeAudioTeardown(report: Boolean = true) {
        val profile = activeAudioProfile ?: return
        val startedAt = activeAudioStartedAt
        val identity = activeAudioReceiverKey
        val lived = if (startedAt > 0) uptimeMillis() - startedAt else -1L
        // 本轮记忆很快失效：下次连接重新按最新记忆选档
        activeAudioProfile = null
        activeAudioStartedAt = 0L
        if (startedAt == 0L || identity.isBlank()) return
        if (lived >= AUDIO_PROFILE_PROBE_MS) {
            AudioProfileMemory.recordWorking(host.store, identity, profile.key)
            appendLog("AUDIO: 档位 ${profile.label} 存活 ${lived / 1000}s——记为本车机可用档位")
            return
        }
        val allKeys = audioCandidateKeys(identity)
        AudioProfileMemory.recordRejected(host.store, identity, profile.key, allKeys)
        val after = AudioProfileMemory.load(host.store, identity)
        appendLog(
            "AUDIO: ⚠ 档位 ${profile.label} 起流 ${lived / 1000}s 后整条会话被车机拆掉——" +
                "判定为本车机不兼容档位（已记入名单）。" +
                if (after.disabled) {
                    "全部档位均不兼容：下次连接将自动只推视频（车机侧无声音）。"
                } else {
                    "下次点「启动连接」会自动换用下一档；也可直接选「开启声音（兼容档）」。"
                },
        )
        if (!report) return
        if (after.disabled) {
            phase(CarPlayPhase.AUDIO_DISABLED, "本车机音频不兼容，下次连接将自动只推视频")
        } else {
            phase(CarPlayPhase.AUDIO_PROFILE_REJECTED, "该音频档位导致断开，已记录；重连会自动换档")
        }
    }

    /** 该车机上「所有可能用到的档位键」——用于判断是否已全部试穿。 */
    private fun audioCandidateKeys(identity: String): Set<String> =
        runCatching {
            val client = currentClient ?: return@runCatching emptySet()
            val preferred = client.audioCandidates(preferCompat = audioPreferCompat).map { it.key }
            val alternate = client.audioCandidates(preferCompat = !audioPreferCompat).map { it.key }
            (preferred + alternate).toSet()
        }.getOrDefault(emptySet())

    /** mDNS 结果里第一个可用地址（原版 NsdServiceInfo 只有一个 host，这里 hosts 是列表）。 */
    private fun AirplayService.usableAddress(): String? =
        hosts.firstOrNull { EndpointHosts.candidates(listOf(it)).isNotEmpty() }

    /**
     * 端点补全：优先吸收 mDNS 解析出的地址，再决定是否等待/兜底。
     *
     * 关键（2026-10-19 奥迪 4851 实车日志）：0x4301 只给了
     * `fe80::3ca8:64ff:fe7c:293e`（IPv6 链路本地），而 `_airplay._tcp` 解析出的是
     * `10.174.189.1:7000`——车机实际用 IPv4 通的。**不能因为 0x4301 带了 IPv6 就不看
     * mDNS**：那样会把唯一验证过的 IPv4 路径丢掉。这里先做一次「零等待」缓存合并，
     * 拿到 IPv4 就按 EndpointHosts 的优先级（IPv4 → IPv6）使用；缓存没命中才按需等。
     */
    private fun resolveEndpointHost(
        endpoint: Iap2SenderSession.CarPlayEndpoint,
        source: String,
    ): Iap2SenderSession.CarPlayEndpoint {
        var effective = endpoint
        val cached = endpointBrowser?.awaitEndpoint(0)
        if (cached != null) {
            effective = mergeBrowserEndpoint(effective, cached, source, needPort = effective.airPlayPort <= 0)
        }
        val needHost = !EndpointHosts.hasUsable(effective.ipAddresses)
        val needPort = effective.airPlayPort <= 0
        if (!needHost && !needPort) return effective

        phase(CarPlayPhase.MDNS_RESOLVE, "mDNS 解析车机地址…")
        appendLog(">>> [$source] 0x4301 端点不完整（port=${effective.airPlayPort} ips=${effective.ipAddresses}），取 mDNS 车机 _airplay._tcp…")
        // 用常驻发现器的缓存（绑网时已开始后台发现，通常此时已命中）。
        // 此前现起一次发现并硬重试 3×6s：车机 mDNS 稳定时白等，不稳定时又拖满 18s。
        // 网段过滤（防误连同网 macOS 接收器）由 browser 的 accept 统一做。
        val info =
            endpointBrowser?.awaitEndpoint(ENDPOINT_RESOLVE_WAIT_MS) ?: run {
                // 兜底：热点场景车机 IP = 网关（Audi 实测 .1，但取网关更通用）。
                // mDNS 在部分网络/机型上不稳定（2026-10-11 实测车机 mDNS 时有时无）；
                // 网关地址 + 默认端口 7000 直接连，AirPlay 端口是固定约定。
                val gateway = host.currentCarNetwork()?.gateway()
                if (gateway != null && EndpointHosts.candidates(listOf(gateway)).isNotEmpty()) {
                    appendLog(">>> [$source] mDNS 未发现，兜底使用网关地址 $gateway:7000（车机热点网关=车机）")
                    return effective.copy(
                        ipAddresses = listOf(gateway) + effective.ipAddresses,
                        airPlayPort = if (needPort) 7000 else effective.airPlayPort,
                    )
                }
                appendLog(">>> [$source] mDNS 未发现车机 AirPlay 服务（车机可能尚未启动无线会话）")
                return effective
            }
        return mergeBrowserEndpoint(effective, info, source, needPort)
    }

    /**
     * 把一次 mDNS 解析结果并入端点：地址**追加到最前**（EndpointHosts 会按
     * IPv4 → 全局 IPv6 → 链路本地 IPv6 重排，顺序只影响同类型内部）。
     * 其余字段只在缺失时补（0x4301 的权威值不覆盖）。
     */
    private fun mergeBrowserEndpoint(
        endpoint: Iap2SenderSession.CarPlayEndpoint,
        info: AirplayService,
        source: String,
        needPort: Boolean,
    ): Iap2SenderSession.CarPlayEndpoint {
        var result = endpoint
        val address = info.usableAddress()
        if (address != null &&
            result.ipAddresses.none { EndpointHosts.stripScope(it) == EndpointHosts.stripScope(address) }
        ) {
            result = result.copy(ipAddresses = listOf(address) + result.ipAddresses)
            appendLog(">>> [$source] mDNS 解析到车机地址 $address:${info.port}")
        }
        if (needPort && info.port > 0) {
            result = result.copy(airPlayPort = info.port)
        }
        // TXT 公钥兜底（pair-verify 校验用；0x4301 缺失时只能从这里拿）
        if (result.publicKey == null) {
            txtValue(info, "pk")?.let { result = result.copy(publicKey = it) }
        }
        if (result.deviceIdentifier == null) {
            txtValue(info, "deviceid")?.let { result = result.copy(deviceIdentifier = it) }
        }
        if (result.sourceVersion == null) {
            txtValue(info, "srcvers")?.let { result = result.copy(sourceVersion = it) }
        }
        if (result.advertisedFeatures == null) {
            AirPlayFeatures.parse(txtValue(info, "features"))?.let {
                result = result.copy(advertisedFeatures = it)
            }
        }
        return result
    }

    /**
     * Phase 1 之后车机补发 0x4301（CarPlay 窗口晚开）时的热更新入口。
     *
     * 三种归属：
     *  - 正在推流：冗余端点，忽略（与 [onCarPlayEndpoint] 同一防护，避免拆掉健康会话）；
     *  - 交接/配对进行中：热更新当前 AirPlayClient 的端点，配对循环下一轮即用新地址；
     *    若 client 尚未创建（还在绑网/等邀请）先暂存，配对线程起步时并入；
     *  - 上一轮已失败（无会话在跑）：按新端点重走一轮完整交接——Audi MMI 9310
     *    实测 0x4301 在 120s 配对窗口耗尽后 28s 才到，旧实现把它当日志垃圾丢掉，
     *    车机等 15s 无人连入即拆链，表现为「连上后自动断开」。
     */
    private fun onLateEndpoint(
        endpoint: Iap2SenderSession.CarPlayEndpoint,
        source: String,
    ) {
        if (connectCancelled) {
            appendLog(">>> [$source] 0x4301 晚到（已取消连接）——忽略")
            return
        }
        if (videoSender?.isRunning == true) {
            appendLog(">>> [$source] 0x4301 晚到（推流中）——忽略冗余端点")
            return
        }
        val client = currentClient
        if (sessionStarting.get()) {
            if (client != null && client.pairingInProgress) {
                // 合并而非替换：0x4301 可能不带 IPv4（Audi MMI 9310 实测端点解析依赖
                // mDNS/网关），直接替换会把已解析到的地址抹掉，配对循环反而连不上。
                val merged = preferEndpoint(endpoint, client.currentEndpoint)
                val changed = client.updateEndpoint(merged, "0x4301 晚到")
                appendLog(
                    if (changed) {
                        ">>> [$source] 0x4301 晚到（配对进行中）——端点已热更新，下一轮重试用新地址"
                    } else {
                        ">>> [$source] 0x4301 晚到（配对进行中）——端点无变化，忽略"
                    },
                )
            } else {
                pendingEndpointUpdate = endpoint
                appendLog(">>> [$source] 0x4301 晚到（交接尚未创建配对客户端）——暂存，配对起步时采用")
            }
            return
        }
        // 用户已断开（BT 组件已停）时不得用晚到消息复活会话
        if (!btStarted) {
            appendLog(">>> [$source] 0x4301 晚到（蓝牙链路已退役）——忽略")
            return
        }
        appendLog(">>> [$source] 0x4301 晚到（上一轮已结束）——按新端点重走一轮连接")
        onCarPlayEndpoint(endpoint, "$source/0x4301 晚到")
    }

    /** 把交接期间暂存的晚到端点并入新建的客户端（建 client 与收到 0x4301 的竞态窗口）。 */
    private fun drainPendingEndpoint(client: AirPlayClient) {
        val late = pendingEndpointUpdate ?: return
        pendingEndpointUpdate = null
        if (client.updateEndpoint(preferEndpoint(late, client.currentEndpoint), "交接期间晚到 0x4301")) {
            appendLog("AIRPLAY: 交界窗口的 0x4301 端点已并入配对客户端")
        }
    }

    /**
     * 配对循环的端点刷新器（非阻塞）：只读浏览器缓存的 `_airplay._tcp`，
     * 有则并入 IP/端口/公钥等字段。返回 null = 无新信息（配对循环继续用当前端点）。
     */
    private fun enrichEndpointFromBrowser(
        endpoint: Iap2SenderSession.CarPlayEndpoint,
        source: String,
    ): Iap2SenderSession.CarPlayEndpoint? {
        val info = endpointBrowser?.awaitEndpoint(0) ?: return null
        var result = endpoint
        val address = info.usableAddress()
        if (address != null &&
            result.ipAddresses.none { EndpointHosts.stripScope(it) == EndpointHosts.stripScope(address) }
        ) {
            result = result.copy(ipAddresses = listOf(address) + result.ipAddresses)
        }
        if (result.airPlayPort <= 0 && info.port > 0) {
            result = result.copy(airPlayPort = info.port)
        }
        if (result.publicKey == null) {
            txtValue(info, "pk")?.let { result = result.copy(publicKey = it) }
        }
        if (result.deviceIdentifier == null) {
            txtValue(info, "deviceid")?.let { result = result.copy(deviceIdentifier = it) }
        }
        if (result.sourceVersion == null) {
            txtValue(info, "srcvers")?.let { result = result.copy(sourceVersion = it) }
        }
        if (result.advertisedFeatures == null) {
            AirPlayFeatures.parse(txtValue(info, "features"))?.let {
                result = result.copy(advertisedFeatures = it)
            }
        }
        if (result == endpoint) return null
        appendLog(
            ">>> [$source] 配对期间 mDNS 刷新端点 → " +
                "${result.ipAddresses.firstOrNull()}:${result.airPlayPort}",
        )
        return result
    }

    private fun txtValue(
        info: AirplayService,
        key: String,
    ): String? =
        info.txt[key]
            ?.trimEnd { it.code == 0 }
            ?.takeIf { it.isNotEmpty() }

    /**
     * 晚到端点优先：车机明确告知的端口/公钥优先于 mDNS 合成值，
     * 但 IP 列表取并集（0x4301 可能不带 IPv4，Audi MMI 9310 实测即如此）。
     */
    private fun preferEndpoint(
        late: Iap2SenderSession.CarPlayEndpoint,
        fallback: Iap2SenderSession.CarPlayEndpoint,
    ): Iap2SenderSession.CarPlayEndpoint =
        late.copy(
            airPlayPort = if (late.airPlayPort > 0) late.airPlayPort else fallback.airPlayPort,
            ipAddresses = (late.ipAddresses + fallback.ipAddresses).distinct(),
            publicKey = late.publicKey ?: fallback.publicKey,
            deviceIdentifier = late.deviceIdentifier ?: fallback.deviceIdentifier,
            sourceVersion = late.sourceVersion ?: fallback.sourceVersion,
            advertisedFeatures = late.advertisedFeatures ?: fallback.advertisedFeatures,
        )

    /**
     * 初始 SETUP（带重连重试）。
     *
     * 已配对路径：配对循环刚连通过，SETUP 一次即可（失败就是真失败，交给降级/收尾）。
     * 明文会话路径：车机的 AirPlay 端口可能要到「用户点车机图标」后才开，
     * 参考实现同样是「收到邀请才连」；这里在 [INITIAL_SETUP_WINDOW_MS] 内每 2s
     * 重连一次并重试 SETUP，避免端口晚开 1~2 秒就整轮失败。
     */
    private fun runInitialSetup(
        client: AirPlayClient,
        plainSession: Boolean,
        noPairing: Boolean,
    ): AirPlayClient.SetupInfo? {
        val first = client.runSetup()
        if (first != null || !plainSession) return first
        val deadline = uptimeMillis() + INITIAL_SETUP_WINDOW_MS
        var attempt = 1
        while (uptimeMillis() < deadline && !connectCancelled) {
            attempt++
            appendLog("AIRPLAY: 明文 SETUP 第 ${attempt - 1} 次未通过——2s 后重连重试（车机 AirPlay 端口可能尚未开放）")
            try {
                Thread.sleep(2_000)
            } catch (_: InterruptedException) {
                return null
            }
            if (connectCancelled) return null
            client.close()
            if (!client.reconnect(2_000)) continue
            val retried = client.runSetup()
            if (retried != null) {
                appendLog("AIRPLAY: ✓ 明文 SETUP 在第 $attempt 次尝试成功")
                return retried
            }
            // 端口开了但 SETUP 仍被拒：TXT 判断可能错了，交给调用方的加密升级路径
            if (!noPairing) return null
        }
        return null
    }

    /** BT 会话交接点：拿到 0x5703/0x4301 后两条路径流程一致——绑 WiFi → AirPlay 配对 → SETUP → 推流。 */
    private fun onCarPlayEndpoint(
        endpoint: Iap2SenderSession.CarPlayEndpoint,
        source: String,
    ) {
        // 冗余端点防护：接收端控制器（DiPlay 实测）在我们配对推流后才完成既有的
        // RFCOMM 重连并重发 0x4301。此时重启配对会 retireSession 掉健康会话
        // （编码器 stop 竞态 = 「连上后自动断开」循环的根因）。推流中的端点一律忽略；
        // 真断连时推流自行终止（isRunning=false），下一个端点自然接续重连。
        if (videoSender?.isRunning == true) {
            appendLog(">>> [$source] 会话推流中——忽略冗余端点（接收端周期重连的重复 0x4301）")
            return
        }
        if (!sessionStarting.compareAndSet(false, true)) {
            appendLog(">>> [$source] 已有会话在处理中，忽略本次端点（等待上一轮结束）")
            return
        }
        // 新一轮交接开始：清掉上一轮（可能中途失败）遗留的晚到端点暂存，
        // 否则它会在本轮的 drain 阶段覆盖掉本会话刚解析出的端点。
        pendingEndpointUpdate = null
        appendLog(
            ">>> [$source] 拿到接收端热点：SSID=${endpoint.ssid}；" +
                "密码=${if (endpoint.passphrase.isEmpty()) "(空)" else "已获取"}",
        )
        phase(CarPlayPhase.BT_CONNECTED, "蓝牙已连上车机，解析热点地址…")
        // 诊断（老车机排查必看）：地址是 IPv4 还是只有 IPv6、TXT features 是否声明配对能力。
        // 奥迪 4xxx 两种「连不上」都源于这里——旧版日志里完全没有这两项。
        val addresses = endpoint.ipAddresses
        val hasIpv4 = addresses.any { EndpointHosts.isIpv4(it) }
        val pairingFlag = AirPlayFeatures.supportsPairing(endpoint.advertisedFeatures)
        appendLog(
            ">>> [$source] 端点诊断：地址=${addresses.ifEmpty { listOf("(无)") }}" +
                "（${if (hasIpv4) {
                    "IPv4"
                } else if (addresses.isEmpty()) {
                    "无地址"
                } else {
                    "仅 IPv6"
                }}）" +
                " features=" + (endpoint.advertisedFeatures?.let { "0x${it.toString(16)}" } ?: "未知") +
                " HomeKit配对=" +
                when (pairingFlag) {
                    true -> "声明支持"
                    false -> "未声明（按 pre-HomeKit 明文会话处理）"
                    null -> "未知（按需配对）"
                },
        )
        // 车机画像（信号收口点）：mDNS 侧信号到达——era 判定 + 依据一行可解释
        appendLog(
            ReceiverProfile.describe(
                ReceiverProfile.classify(
                    ReceiverProfile.Signals(
                        features = endpoint.advertisedFeatures,
                        srcvers = endpoint.sourceVersion,
                    ),
                ),
            ),
        )
        // 先绑网络再解析端点：mDNS 组播跟随绑定的网络，解析放前面
        // 只会拿到旧网络的结果（此前靠 resolveEndpointHost 内部重试掩盖，白等数秒）。
        // 绑定完成后再并行做三件事：ctrl 广播针对新网络重注册、后台发现 _airplay._tcp、
        // 等车机 ctrl 邀请（车机已发现我们的权威信号）。
        val continueWithNetwork: () -> Unit = {
            // 网络绑定完成：ctrl 广播重新注册（落到车机所在网络），同时开始后台 mDNS 发现。
            // 两者都发生在等邀请期间，不额外占用时间。
            val link = host.currentCarNetwork()
            ctrlAdvertiser.ensureForNetwork(endpoint.ssid, force = true, network = link?.id)
            endpointBrowser?.stop()
            endpointBrowser =
                link?.let { network ->
                    host
                        .airplayBrowser(network) { info ->
                            // 手机双归属（连车机热点 + 自己开热点共享给电脑）时 mDNS 会跨网
                            // 发现电脑的 AirPlay 接收器（macOS 自带）——2026-10-11 实测把
                            // MacBook 当成车机连了 120s。非本网段一律不算车机。
                            // 地址判定统一走 EndpointHosts：IPv4 按 /24 前缀，链路本地 IPv6
                            // 天然只在本链路，全局 IPv6 按 /64 比对。旧实现只认 IPv4，会把
                            // 只广播 fe80:: 的奥迪 4xxx 直接丢掉（2026-10-19）。
                            info.hosts.any { ip ->
                                EndpointHosts.isSameNetwork(ip, network.localIpv4(), network.localIpv6())
                            }
                        }.also {
                            it.resetCache()
                            it.start()
                        }
                }
            // 0x4301 自带完整地址+端口 = 接收端已明确告知「连这里」，无需等邀请
            // （DiPlay 测试台路径：本轮直接配对，省掉固定等待）。
            // IPv6 也算地址：奥迪 4xxx 的 0x4301 常只给 fe80::（旧判据只看 IPv4，
            // 会把这类端点当成「不完整」，白等 ctrl 邀请再退回网关兜底）。
            val endpointSelfContained =
                endpoint.airPlayPort > 0 && EndpointHosts.hasUsable(endpoint.ipAddresses)
            runBg("airplay-pairing") {
                try {
                    if (connectCancelled) {
                        appendLog("AIRPLAY: 用户已取消——中止配对")
                        sessionStarting.set(false)
                        return@runBg
                    }
                    if (endpointSelfContained) {
                        appendLog("AIRPLAY: 0x4301 端点完整（${endpoint.ipAddresses.firstOrNull()}:${endpoint.airPlayPort}）——直接配对，不等 ctrl 邀请")
                    } else {
                        // 等 ctrl 邀请（参考实现 ctrl 服务：邀请=车机已发现手机且
                        // AirPlay 窗口已开，收到即刻连接）。此前是「固定睡 1.6s 赌它已到」，
                        // 快的时候白等、慢的时候不够；改为事件驱动。
                        awaitCtrlInvite(endpoint.ssid, CTRL_INVITE_WAIT_MS)
                    }
                    // 端点解析放在邀请之后：车机的 `_airplay._tcp` 常在受邀后才上线，
                    // 且这一步最长 3s——必须在后台线程做，不能占住网络回调线程。
                    var effectiveEndpoint = resolveEndpointHost(endpoint, source)
                    // 交接流程起步期间车机补发的 0x4301（比 mDNS 合成更权威）在此并入。
                    pendingEndpointUpdate?.let { late ->
                        pendingEndpointUpdate = null
                        effectiveEndpoint = preferEndpoint(late, effectiveEndpoint)
                        appendLog(
                            "AIRPLAY: 并入交接期间晚到的 0x4301 端点 → " +
                                "${effectiveEndpoint.ipAddresses.firstOrNull()}:${effectiveEndpoint.airPlayPort}",
                        )
                    }
                    if (connectCancelled) {
                        appendLog("AIRPLAY: 用户已取消——中止配对")
                        sessionStarting.set(false)
                        return@runBg
                    }

                    fun newClient() =
                        AirPlayClient(
                            effectiveEndpoint,
                            log = { line -> appendLog(line) },
                            identityStore = host.store,
                            endpointRefresher = { current -> enrichEndpointFromBrowser(current, source) },
                            retryTick = { attempt ->
                                // 配对重试期间车机仍可能没探测到 ctrl（Bonjour 漏掉首次公告）：
                                // 周期性强制重播一次，并把 mDNS 现状写进日志——否则排查时
                                // 只看得到「端口未开」的重试刷屏，无法判断是车机没邀请还是
                                // 地址不对（2026-10-19 奥迪 0.1.7 日志就缺这两条信息）。
                                ctrlAdvertiser.ensureForNetwork(
                                    endpoint.ssid,
                                    force = true,
                                    network = host.currentCarNetwork()?.id,
                                )
                                val invites = ctrlAdvertiser.inviteCount
                                val found = endpointBrowser?.awaitEndpoint(0)
                                appendLog(
                                    "AIRPLAY: 重试 #$attempt —— 已重新公告 ctrl；" +
                                        "车机邀请=$invites 次，mDNS _airplay._tcp=" +
                                        (found?.let { "${it.hosts.firstOrNull()}:${it.port}" } ?: "未发现"),
                                )
                            },
                            bluetoothMac = { host.bluetoothMac() },
                            net = host.currentCarNetwork() ?: NetBinding.DEFAULT,
                        ).also { created ->
                            // 车机媒体键（iAP2 0x6802 通路）：方向盘/面板的上一曲、下一曲。
                            // 放在这里而不是调用点，保证重连重建 client 时也挂得上。
                            created.onMediaKey = { key ->
                                host.onMediaKey(key)
                                appendLog("EVENT: 车机媒体键（iAP2 0x6802）→ key=$key 已注入")
                            }
                        }
                    retireSession()
                    // 会话静默降噪（2026-10-10）：从交接点起暂停其它接收端的出站连接探测
                    // （典型：连着 DiPlay 测试台时不再噪音式探测 Audi）。会话结束/断开时解除。
                    sessionActive = true
                    // 第一阶段：保持 BT 在位直接配对 + SETUP（协议上正确的形态）
                    phase(CarPlayPhase.PAIRING, "AirPlay 配对中…")
                    var client = newClient()
                    currentClient = client
                    drainPendingEndpoint(client)
                    // pre-HomeKit 老车机（CarPlay 210.81 时代，奥迪 4xxx 固件）在
                    // `_airplay._tcp` 里**不声明** HK_PAIRING_AND_ENCRYPT：它们只接受
                    // 明文 SETUP（et=NONE）+ AES-CTR 屏幕流，走 pair-setup 必然失败。
                    // 参考实现的接收端分类 1 即此形态；旧实现会在这里空转 120s 配对窗口，
                    // 用户看到的就是「连不上」。
                    val noPairing =
                        AirPlayFeatures.supportsPairing(client.currentEndpoint.advertisedFeatures) == false
                    var keys: PairVerifyClient.ControlKeys? =
                        if (noPairing) {
                            client.skipPairing("TXT features 未声明 HK_PAIRING_AND_ENCRYPT")
                            client.reconnect()
                            null
                        } else {
                            client.runPairing()
                        }
                    if (connectCancelled) {
                        retireSession()
                        appendLog("AIRPLAY: 用户已取消——中止配对")
                        sessionStarting.set(false)
                        return@runBg
                    }
                    // 配对失败后的兜底路径（纯函数决策，真机抓包场景由 PairingFallbackTest 钉死）
                    val fallbackAfterFirstRound =
                        pairingFallback(
                            keysEstablished = keys != null,
                            noPairing = noPairing,
                            pairSetupRejected = client.pairSetupRejected,
                            pairingForbidden = client.pairingForbidden,
                            attemptedPairing = client.attemptedPairing,
                            pairingUnsupported = client.pairingUnsupported,
                        )
                    if (fallbackAfterFirstRound.useBtRetireHack) {
                        // 第二阶段（仅测试台 DiPlay）：复现「BT 控制已结束」状态再试一次。
                        // 真车（Audi）绝不能断 BT——真无线 CarPlay 的 BT 控制通道全程保活，
                        // 断开会让车机拆掉整轮 AirPlay 窗口（实车实测）。
                        // pairingForbidden（任意段 403，含 verify/认证段——2026-10-21 真机
                        // sysdiagnose 定谳：首连被 403 是车机固有状态，它 18~20s 后自动
                        // 重邀、第二次即成）时同样禁用：断 BT 会让车机整栈重建、恰好错过
                        // 即将到来的重邀窗口。
                        // 门槛：仅当本轮真的连上过接收端 RTSP（attemptedPairing）才用此 hack；
                        // 端点未解析（无 IP）/端口未开时绝不值得断 BT（2026-10-11 踩过：
                        // mDNS 失败也触发 detach，白白拆掉车机窗口）。
                        detachActiveBtSessions()
                        client = newClient()
                        currentClient = client
                        drainPendingEndpoint(client)
                        keys = client.runPairing()
                        if (connectCancelled) {
                            retireSession()
                            appendLog("AIRPLAY: 用户已取消——中止配对")
                            sessionStarting.set(false)
                            return@runBg
                        }
                    }
                    // keys == null 时仍有合法路径：**参考实现的 et=NONE 明文会话**。
                    //  - 接收端明确不支持配对（pre-HomeKit / TXT 无 HK_PAIRING_AND_ENCRYPT）；
                    //  - 配对彻底失败但 RTSP 确实连上过（有些车只认明文会话，
                    //    pair-setup/pair-verify 全拒——参考实现正是「先试明文、失败才配对」，
                    //    我们反过来：优先配对（保住 DiPlay/已知车机），失败后降级明文兜底）。
                    //  - **403 证据（pairingForbidden）除外**（真机抓包 2026-10-21 定谳，决策
                    //    见 pairingFallback）：车机在等自身就绪、~20s 后重邀即成——明文必被
                    //    拒且消耗重邀窗口，不降级。
                    // hack 段可能已重跑拿到 keys：决策以重跑后的状态为准。
                    val plainSession =
                        pairingFallback(
                            keysEstablished = keys != null,
                            noPairing = noPairing,
                            pairSetupRejected = client.pairSetupRejected,
                            pairingForbidden = client.pairingForbidden,
                            attemptedPairing = client.attemptedPairing,
                            pairingUnsupported = client.pairingUnsupported,
                        ).usePlainSession
                    if (plainSession) {
                        phase(CarPlayPhase.PLAIN_SESSION, "建立明文会话…")
                        appendLog(
                            "AIRPLAY: 配对不可用（${if (client.pairingUnsupported) "接收端不支持" else "配对失败"}）" +
                                "——改用 et=NONE 明文会话 + AES-CTR 屏幕流（接收端分类 1/2）",
                        )
                        // 配对循环结束时 socket 已关/状态机不可用：SETUP 前必须重连一次。
                        // 失败不直接判死：车机 AirPlay 端口可能还没开，下面会按窗口重试。
                        if (!client.reconnect()) {
                            appendLog("AIRPLAY: 明文会话首次重连未成功——继续按窗口重试 SETUP")
                        }
                    }
                    // keys 是 lambda 内的可变捕获变量：Kotlin 无法智能转换，先固化成不可变值。
                    val pairedKeys = keys
                    if (pairedKeys != null || plainSession) {
                        if (pairedKeys != null) {
                            phase(CarPlayPhase.PAIRED_SETUP, "配对完成，建立 CarPlay 会话…")
                        } else {
                            phase(CarPlayPhase.PLAIN_SESSION, "建立明文会话…")
                        }
                        if (pairedKeys != null) {
                            appendLog(
                                "AIRPLAY: ✓ 配对完成 writeKey=" +
                                    pairedKeys.phoneWriteKey.joinToString("") { "%02x".format(it) }.take(16) + "… " +
                                    "readKey=" + pairedKeys.phoneReadKey.joinToString("") { "%02x".format(it) }.take(16) + "…",
                            )
                        }
                        // 已配对 → 共享密钥；明文会话 → null（流加密降级为 AES-CTR 零密钥）
                        var sessionKey = pairedKeys?.sharedSecret
                        var setup = runInitialSetup(client, plainSession, noPairing)
                        if (setup == null && plainSession && noPairing) {
                            // 「加密升级」路径：只有在**我们主动跳过配对**（TXT 未声明
                            // HK_PAIRING_AND_ENCRYPT）且明文 SETUP 仍失败时才补做。
                            // 反过来（配对先试过且失败）再试一次没有意义，只会多等 30s。
                            val upgraded = client.retryWithPairing(PAIRING_UPGRADE_WINDOW_MS)
                            if (upgraded != null) {
                                sessionKey = upgraded.sharedSecret
                                setup = client.runSetup()
                            }
                        }
                        if (setup != null) {
                            // 记录会话凭据：音频授权晚于连接时用于动态补启音频。
                            // 用 client.currentEndpoint 而非 effectiveEndpoint：配对期间
                            // mDNS 刷新过端点时，真正连上的是 client 里的地址（2026-10-18：
                            // 0x4301 的定长 IP 字段带 NUL，mDNS 给的是干净地址，取旧值
                            // 会让视频端口/keepAlive 用脏地址 → 一律解析失败）。
                            currentSharedSecret = sessionKey
                            currentAudioHost =
                                client.activeHost ?: EndpointHosts.candidates(client.currentEndpoint.ipAddresses).firstOrNull()
                            client.connectEventChannel(sessionKey, setup) { command ->
                                when (command["type"]) {
                                    "hidSendReport" -> {
                                        val uuid = command["uuid"]?.toString()
                                        val report = command["hidReport"] as? ByteArray
                                        // 车机媒体键（Consumer Control）走 hidSendReport 通路，
                                        // 判定**以设备描述符为准**（不按 uuid、不按车机型号写死）：
                                        // 描述符声明了 Consumer 页(0x0C)的设备才当媒体键，报告字节是
                                        // Usage 数组下标（HID Array 语义）。触摸/旋钮/电话设备的描述符
                                        // 分别是 Digitizer/GenericDesktop/Telephony 页，一律不走这里——
                                        // DiPlay 的 knob(4B) 与 telephony(1B) 报告长度与媒体键重叠，
                                        // 只靠长度会误判（如 telephony usage 0xB3 会误发「快进」）。
                                        val descriptor = uuid?.let { setup.hidDescriptors[it] }
                                        val keyMap =
                                            descriptor?.let(ConsumerKeys::parseDescriptor)
                                        val rawValue =
                                            report
                                                ?.takeIf { it.isNotEmpty() }
                                                ?.let { it[0].toInt() and 0xFF }
                                        val consumerUsage =
                                            when {
                                                // 有描述符：只有 Consumer 设备才解析（非 Consumer → null）
                                                descriptor != null -> keyMap?.let { rawValue?.let(it::usageFor) }
                                                // 描述符缺失（未知车机）：保守回退——仅 1 字节报告，
                                                // 值当 Usage ID 直读
                                                report != null && report.size == 1 -> rawValue?.takeIf { it != 0 }
                                                else -> null
                                            }
                                        val contacts =
                                            if (consumerUsage == null && report != null) {
                                                // 触摸格式按设备描述符判定（Digitizer 页 + 单指/多槽），
                                                // 描述符不可用时按报文长度回退——不依赖车机型号或 uuid
                                                val touchFormat =
                                                    descriptor?.let(TouchReports::formatFromDescriptor)
                                                TouchReports.parse(report, touchFormat)
                                            } else {
                                                null
                                            }
                                        if (consumerUsage != null) {
                                            val key = ConsumerKeys.keyFor(consumerUsage)
                                            if (key != null) {
                                                host.onMediaKey(key)
                                                appendLog(
                                                    "EVENT: 车机媒体键 ${ConsumerKeys.nameOf(consumerUsage)}" +
                                                        "（uuid=$uuid usage=0x%02x → key=$key）"
                                                            .format(consumerUsage),
                                                )
                                            } else {
                                                appendLog(
                                                    "EVENT: 车机媒体键 ${ConsumerKeys.nameOf(consumerUsage)}" +
                                                        "（uuid=$uuid usage=0x%02x）无对应媒体键，忽略"
                                                            .format(consumerUsage),
                                                )
                                            }
                                        } else if (keyMap != null && report != null) {
                                            // Consumer 设备的「无按键」/释放报文（值为 0 或下标越界）：
                                            // 静默计数，避免释放事件刷屏
                                            consumerReleaseCount++
                                        } else if (contacts != null) {
                                            if (touchLogCount <= 30 || touchLogCount % 50 == 0) {
                                                appendLog(
                                                    "EVENT: 触摸 " +
                                                        contacts.joinToString {
                                                            "#${it.slot}(${it.xPixels},${it.yPixels})${if (it.down) "↓" else "↑"}"
                                                        },
                                                )
                                            }
                                            touchLogCount++
                                            contacts.forEach { onTouchContact(it) }
                                        } else if (report != null) {
                                            appendLog(
                                                "EVENT: 其他 HID 报告 uuid=$uuid bytes=${report.size}" +
                                                    " hex=${report.joinToString(" ") { "%02x".format(it) }}",
                                            )
                                        }
                                    }

                                    "iAPSendMessage" -> {
                                        // 事件通道上的 iAP2 虚拟链路字节（车机先发 marker 开场）。
                                        // 喂给链路引擎：握手 → EA 会话 → 触摸 HID。
                                        val params = command["params"] as? Map<*, *>
                                        val data = params?.get("data") as? ByteArray
                                        if (data == null) {
                                            appendLog("EVENT: iAPSendMessage 无 data（params=$params）")
                                        } else {
                                            iapEventMessageCount++
                                            client.onIapEventBytes(data)
                                        }
                                    }

                                    "forceKeyFrame" -> {
                                        // 车机解不出画面时会要 I 帧。必须立即响应：
                                        // 拖到下一个周期 I 帧（1s）车机可能一直卡在等帧状态。
                                        val forced = videoSender?.requestKeyFrame() == true
                                        appendLog(
                                            "EVENT: 车机请求关键帧（forceKeyFrame）→ " +
                                                if (forced) "已强制编码 I 帧" else "编码器未就绪，等周期 I 帧",
                                        )
                                    }

                                    "changeModes" -> {
                                        // 车机请求资源仲裁（如用户在 MMI 上点了手机）：
                                        // 回 modesChanged 声明手机持有主屏/主音频
                                        appendLog("EVENT: 车机请求 changeModes → 回 modesChanged 接管资源")
                                        client.assertModes()
                                    }

                                    else ->
                                        appendLog(
                                            // 未识别的命令必须带参数：车机的私有命令（如 requestUI）
                                            // 到底要什么，全在 params 里——只打 type 等于没打。
                                            "EVENT: 命令 type=${command["type"]} " +
                                                command.entries
                                                    .filter { it.key?.toString() != "type" }
                                                    .joinToString(" ") { (key, value) ->
                                                        "$key=" +
                                                            when (value) {
                                                                is ByteArray -> value.joinToString("") { "%02x".format(it) }
                                                                else -> value.toString().take(240)
                                                            }
                                                    }.take(600),
                                        )
                                }
                            }
                            // 资源声明（must）：真车对未声明资源的屏幕流 SETUP 直接 400
                            client.assertModes()
                            // HID 输入模式武装：/info hidDevices（奥迪字符串 "0"/"1"，触摸="1"）。
                            // display features=0x08（高保真触摸）已声明，缺这步车机不发 hidSendReport。
                            setup.hidDeviceUuids.forEach { uuid ->
                                client.sendHidSetInputMode(uuid, mode = 0)
                            }
                            val screen = client.runScreenStream(sessionKey, setup.displayUuid)
                            if (screen != null) {
                                // 地址取 client 真正连通的那个（配对期间可能被 mDNS 刷新过）：
                                // 视频数据端口与 keepAlive 都按它建 socket；IPv6 端点也算
                                // 可用地址（EndpointHosts 统一排序：IPv4 → 全局 IPv6 → 链路本地 IPv6）。
                                val receiverHost = client.activeHost ?: EndpointHosts.candidates(client.currentEndpoint.ipAddresses).firstOrNull()
                                // 心跳双保险（缺失任一都会被车机 ~10s 看门狗拆会话，2026-10-11 实测）：
                                //   keepAlive UDP ping（车机 SETUP 返回的 keepAlivePort，10s 周期）
                                //   + RTSP POST /feedback（1s 周期，参考实现 FEEDBACK_INTERVAL）
                                if (receiverHost != null && setup.keepAlivePort != null) {
                                    client.startKeepAlive(receiverHost, setup.keepAlivePort)
                                }
                                client.startFeedbackLoop()
                                // iAP 隧道（type-130）：车机→手机的 iAP2 EA 数据（触摸 HID 载体）。
                                // 建立失败不阻塞会话（触摸不可用但视频照常）。
                                val tunnel = client.runIapTunnel(sessionKey)
                                tunnel?.onIapMessage = { frame ->
                                    // 触摸证据采集：先全量记录
                                    if (frame.messageId != 0x0000) {
                                        val hex = frame.body.joinToString(" ") { "%02x".format(it) }
                                        appendLog(
                                            "TUNNEL: rx 0x${frame.messageId.toString(16)} " +
                                                "(${Iap2MessageIds.nameOf(
                                                    frame.messageId,
                                                )}) ${frame.body.size}B" +
                                                if (frame.body.isNotEmpty()) " hex=${hex.take(120)}" else "",
                                        )
                                    }
                                }
                                // 关键时序（2026-10-17 奥迪定谳）：屏幕 SETUP 后必须尽快连上
                                // dataPort——车机有 ~2s 看门狗。音频 SETUP 实测要 ~2.1s，
                                // 若排在前面，端口连接迟到即触发车机 reset 控制通道
                                // （日志特征：`音频 SETUP 往返 2091ms` 与 `EVENT 读取结束
                                // - Connection reset` 同一毫秒）。故先建 VideoSender 并
                                // openDataPort()，再协商音频，最后 RECORD + 启动编码器。
                                // поколение стрима этого круга: retireSession его двигает, и поздние колбэки отсекаются
                                val generation = streamGeneration
                                var pendingSpec: ScreenSpec? = null
                                var pendingSender: VideoSender? = null
                                if (receiverHost != null) {
                                    // 流画布按车机分辨率（宿主决定缩放与帧率）；
                                    // 向下对齐偶数（H.264 要求）：屏幕/编码器与 VideoSender
                                    // 必须同一尺寸，故在源头对齐（VideoSender 内另有兜底）
                                    val requested = host.screenSpec(setup.displayWidth, setup.displayHeight, setup.maxFps)
                                    val spec =
                                        requested.copy(
                                            width = (requested.width / 2) * 2,
                                            height = (requested.height / 2) * 2,
                                        )
                                    // 车机触摸在通告视图坐标系（如 1160×540），流已按比例
                                    // 缩放（如 1450×674）——注入前需映射，否则点击漂移
                                    touchViewW = setup.displayWidth
                                    touchViewH = setup.displayHeight
                                    touchStreamW = spec.width
                                    touchStreamH = spec.height
                                    appendLog(
                                        "DISPLAY: 流 ${setup.displayWidth}x${setup.displayHeight} → " +
                                            "${spec.width}x${spec.height}@${spec.fps}fps",
                                    )
                                    pendingSpec = spec
                                    val screenRef = AtomicReference<ScreenHandle?>(null)
                                    currentScreen = screenRef
                                    val sender =
                                        VideoSender(
                                            host = receiverHost,
                                            dataPort = screen.dataPort,
                                            frameCipher = screen.cipher,
                                            width = spec.width,
                                            height = spec.height,
                                            log = { line -> appendLog(line) },
                                            onEnded = {
                                                // 会话真实结束：解除静默降噪（客户端恢复探测/重连）
                                                appendLog(">>> CarPlay 会话结束（推流终止）——恢复蓝牙探测")
                                                sessionActive = false
                                                screenRef.getAndSet(null)?.stop()
                                                // onEnded приходит и после нашего же stop (retireSession): тогда это не ошибка для UI
                                                val current = generation == streamGeneration
                                                if (current) phase(CarPlayPhase.STREAM_ENDED, "推流终止")
                                                // 音频拆链归因：起过音频却很快被拆 → 记下该档位
                                                // 不兼容，下次连接自动换档（见 attributeAudioTeardown）。
                                                attributeAudioTeardown(report = current)
                                            },
                                            keepAliveWithStats = setup.keepAliveSendStatsAsBody,
                                            onKeyFrameRequest = { screenRef.get()?.requestKeyFrame() },
                                            net = host.currentCarNetwork() ?: NetBinding.DEFAULT,
                                        )
                                    videoSender = sender
                                    pendingSender = sender
                                    // 先连端口（车机看门狗），编码器等 RECORD 后再启动
                                    sender.openDataPort()
                                }
                                // 先 RECORD 激活会话并起视频，再协商音频（2026-10-17 奥迪定谳）：
                                // 车机在「屏幕流 SETUP 之后」有约 2s 看门狗，等不到 RECORD/数据流即
                                // 拆掉整轮会话。音频 SETUP 实测本身要 ~2.05-2.16s（车机侧音频通路
                                // 初始化），排在 RECORD 之前必然超时——日志里 reset 与音频 SETUP
                                // 返回同一毫秒、且 5 次实测全部复现。故顺序改为：
                                //   屏幕 SETUP → 连数据端口 → RECORD → 起编码器（出帧）→ 音频 SETUP
                                // 音频 SETUP 失败只丢声音，视频会话保持。
                                client.record()
                                val sender = pendingSender
                                val spec = pendingSpec
                                if (sender != null && spec != null && sender.start()) {
                                    val screenRef = currentScreen
                                    phase(CarPlayPhase.SCREEN_START, "启动屏幕…")
                                    // «на экране» = первый ключевой кадр реально ушёл в порт данных ГУ
                                    val firstFrame =
                                        FirstFrameGate {
                                            if (generation == streamGeneration) phase(CarPlayPhase.STREAMING, "首个关键帧已发送")
                                        }
                                    val handle =
                                        host.startScreen(
                                            spec,
                                            object : ScreenSink {
                                                override fun sendConfig(csdAnnexB: ByteArray) = sender.sendConfig(csdAnnexB)

                                                override fun sendFrame(
                                                    annexB: ByteArray,
                                                    keyFrame: Boolean,
                                                    ptsUs: Long,
                                                ) {
                                                    val before = sender.framesSentTotal
                                                    sender.sendFrame(annexB, keyFrame, ptsUs)
                                                    firstFrame.onFrame(keyFrame, before, sender.framesSentTotal)
                                                }
                                            },
                                        )
                                    appendLog("MODE: 屏幕 ${if (handle != null) "已启动" else "启动失败"}")
                                    if (handle == null) {
                                        phase(CarPlayPhase.SCREEN_FAILED, "屏幕不可用：宿主未能启动画面")
                                    } else {
                                        screenRef?.set(handle)
                                        // 推流在这期间已结束（onEnded 没拿到句柄）——这里补收
                                        if (!sender.isRunning) screenRef?.getAndSet(null)?.stop()
                                    }
                                }
                                // 音频通道（可选）：SETUP type=100 → UDP RTP 推流。
                                // 会话已激活（RECORD 完成）后再协商；失败不影响视频主链路。
                                val audioStarted = startAudioChannel(client, sessionKey, receiverHost)
                                if (audioStarted) {
                                    // 流在 RECORD 之后加入：AirPlay 语义要求再发一次 RECORD
                                    // 把新流纳入已激活的会话。缺这一步时车机对 SETUP 回 200
                                    // 并给 dataPort，但不会真正播放（2026-10-17 奥迪实测：
                                    // 音频包持续发送、采集内容非零，车机无声）。
                                    appendLog("AUDIO: 音频流已加入——补发 RECORD 激活（流后加入会话）")
                                    client.record()
                                }
                            }
                        } else {
                            // 会话级 SETUP 被拒（典型：接收端按设备过滤回 403，见
                            // AirPlayClient.runSetup 的 deviceID 说明）。主动关闭控制通道：
                            // 否则接收端要等约 45s 视频超时才拆 BT 链路，用户只看到
                            // 「连上之后自动断开」，无从判断是会话建立失败。
                            phase(CarPlayPhase.SETUP_REJECTED, "接收端拒绝了会话建立（SETUP 未通过）")
                            appendLog("AIRPLAY: 会话建立失败——主动关闭控制通道，本轮结束")
                            appendLog("接收端拒绝了会话建立（SETUP）——请查看日志中的 deviceID 提示")
                            runCatching { client.close() }
                        }
                    }
                } catch (error: Throwable) {
                    // 配对线程任何异常都不能留下「已有会话在处理中」的卡死状态
                    appendLog("AIRPLAY: 配对线程异常 - ${error.message ?: error.javaClass.simpleName}")
                } finally {
                    sessionStarting.set(false)
                    // 配对未成功建立推流（fail/异常/start 失败提前退出）时解除静默降噪，
                    // 否则 BT 客户端会永久停在门闸外、连真车路径失效。
                    // 推流活跃时保持关闭，由 VideoSender.onEnded（推流终止）负责解除。
                    if (videoSender?.isRunning != true) {
                        sessionActive = false
                        // 收尾竞态：晚到 0x4301 若恰好在「配对已失败、互斥尚未释放」的
                        // 窗口内到达，会被暂存但没人消费。此处补投一次——车机等 15s
                        // 无人连入就拆链，错过这一投就是整轮失败（2026-10-18 分析）。
                        val pending = pendingEndpointUpdate
                        if (pending != null && !connectCancelled) {
                            pendingEndpointUpdate = null
                            appendLog(">>> 收尾时发现暂存的晚到 0x4301——立即按新端点重走一轮")
                            runBg("late-endpoint-retry") {
                                onCarPlayEndpoint(pending, "0x4301 晚到（本轮收尾补投）")
                            }
                        }
                    }
                }
            }
        }
        // 已绑定过网络（autoJoinCarWifi 刚绑好并重注册过）就不要再走一遍加入流程：
        // 重新加入内部先 release，会把刚注册好的 ctrl mDNS 广播打断，再等系统重建绑定。
        val wifiConfig =
            Iap2SenderSession.WifiConfiguration(
                endpoint.ssid,
                endpoint.passphrase,
                endpoint.channel,
                endpoint.securityType,
            )
        if (boundCarSsid == endpoint.ssid && host.currentCarNetwork() != null) {
            appendLog(">>> [$source] 已绑定车机热点 ${endpoint.ssid}，跳过重复绑定")
            continueWithNetwork()
        } else {
            // 端点先于 0x5703 到达（或上一轮换网失败）：同样走应用专属网络。
            // 不能再用「绑定当前任意 WiFi」——切网途中会绑到旧网络，
            // AirPlay 必然连不上，且会把无互联网热点留在系统默认网络里。
            runBg("wifi-join-on-endpoint") {
                try {
                    if (connectCancelled) {
                        sessionStarting.set(false)
                        return@runBg
                    }
                    val joined = joinCarWifi(wifiConfig)
                    if (joined != null) {
                        continueWithNetwork()
                        return@runBg
                    }
                    // 宿主没能自己入网（或此安全类型无法用专属网络表达，如 WEP）：
                    // 手动加入的对话框属于 UI，这里只给 15s 窗口等用户在系统 WLAN 里连上，随后绑定。
                    if (!connectCancelled && bindCarWifiAndRegister(wifiConfig.ssid)) {
                        continueWithNetwork()
                    } else {
                        sessionStarting.set(false)
                    }
                } catch (error: Throwable) {
                    sessionStarting.set(false)
                    throw error
                }
            }
        }
    }

    /**
     * Тач ГУ → пиксели потока ([ScreenSpec]) → [CarPlayHost.onTouch].
     * Математика — в [mapTouchContact] (то, что делал TouchRouter.setCoordinateScale + onContact).
     */
    private fun onTouchContact(contact: TouchReports.Contact) {
        val point = mapTouchContact(contact, touchViewW, touchViewH, touchStreamW, touchStreamH) ?: return
        host.onTouch(contact.slot, point.x, point.y, contact.down)
    }
}

/** Точка касания в пикселях потока. */
internal data class TouchPoint(
    val x: Int,
    val y: Int,
)

/**
 * 车机触摸坐标（通告视图 [viewW]×[viewH]）→ 流坐标（[streamW]×[streamH]）。
 * 分辨率缩放 ≠100% 时流比视图大，不换算会导致点击整体向右下漂移。
 * 空闲槽占位（未按下且 0,0）返回 null；视图尺寸未知（≤0）按 1:1。
 */
internal fun mapTouchContact(
    contact: TouchReports.Contact,
    viewW: Int,
    viewH: Int,
    streamW: Int,
    streamH: Int,
): TouchPoint? {
    if (!contact.down && contact.xPixels == 0 && contact.yPixels == 0) return null
    val scaleX = if (viewW > 0) streamW.toFloat() / viewW else 1f
    val scaleY = if (viewH > 0) streamH.toFloat() / viewH else 1f
    return TouchPoint(
        (contact.xPixels * scaleX).toInt().coerceAtLeast(0),
        (contact.yPixels * scaleY).toInt().coerceAtLeast(0),
    )
}

/** 配对失败后的兜底路径决策（纯函数，真机抓包场景由 PairingFallbackTest 钉死）。 */
internal data class PairingFallback(
    /** 「断 BT 复现控制结束再试」二段 hack（仅测试台 DiPlay 形态）。 */
    val useBtRetireHack: Boolean,
    /** et=NONE 明文会话降级（pre-HomeKit 老车机 / 配对全拒但 RTSP 连上过的兜底）。 */
    val usePlainSession: Boolean,
)

/**
 * 决策依据（2026-10-21 真机 sysdiagnose，docs/PROTOCOL-NOTES.md §13a）：
 * 任意阶段 403 = 「iAP2 信任已建立的车机在等自身就绪」——首连被拒是车机固有状态，
 * 它 18~20s 后自动重邀、第二次即成。此状态下断 BT（整栈重建 30~40s，恰好错过重邀
 * 窗口）与明文降级（必被拒且空耗重邀窗口）都是反向操作，两条兜底一律禁用；
 * 配对循环以 5s 退避在窗口内原地重试（见 pairingRetryBackoffMs）。
 */
internal fun pairingFallback(
    keysEstablished: Boolean,
    noPairing: Boolean,
    pairSetupRejected: Boolean,
    pairingForbidden: Boolean,
    attemptedPairing: Boolean,
    pairingUnsupported: Boolean,
): PairingFallback {
    if (keysEstablished) return PairingFallback(useBtRetireHack = false, usePlainSession = false)
    val useBtRetireHack = !noPairing && !pairSetupRejected && !pairingForbidden && attemptedPairing
    val usePlainSession = !pairingForbidden && (pairingUnsupported || attemptedPairing)
    return PairingFallback(useBtRetireHack = useBtRetireHack, usePlainSession = usePlainSession)
}
