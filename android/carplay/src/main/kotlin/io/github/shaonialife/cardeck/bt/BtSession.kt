package io.github.shaonialife.cardeck.bt

import com.yegorkapomidorka.headswap.carplay.KeyValueStore
import com.yegorkapomidorka.headswap.carplay.PLACEHOLDER_MAC
import io.github.shaonialife.cardeck.iap2.Iap2SenderSession
import io.github.shaonialife.cardeck.transport.Iap2LinkChannel

/**
 * BT 控制会话核心流程（Server/Client 共用，此前两份近乎复制）：
 * 构建发送端会话 → Phase 1 交付端点 → 保活泵（阻塞直至链路断开）。
 * socket 封装 / activeChannel 登记 / 生命周期收尾由两条路径各自处理。
 *
 * @param bluetoothMac источник BT-MAC телефона; вызывается при старте сессии (приложение само решает, как резолвить).
 * @param deviceName имя устройства для 0x4E09.
 * @param store MFi 挑战长度的持久化存储（null = только память процесса）。
 */
internal fun Iap2LinkChannel.runSenderSession(
    store: KeyValueStore?,
    bluetoothMac: () -> String,
    deviceName: String,
    timeoutMillis: Long,
    log: (String) -> Unit,
    onEndpoint: (Iap2SenderSession.CarPlayEndpoint) -> Unit,
    onWifiCredentials: (Iap2SenderSession.WifiConfiguration) -> Unit,
    onEndpointUpdate: (Iap2SenderSession.CarPlayEndpoint) -> Unit,
) {
    val session =
        Iap2SenderSession(
            this,
            { line -> log(line) },
            resolveBluetoothMac(bluetoothMac, log),
            deviceName,
            onWifiCredentials,
            onEndpointUpdate,
            // MFi 挑战长度按车机身份持久化（省掉 20B 静默 6 秒的试探）
            store,
        )
    val endpoint = session.run(timeoutMillis)
    onEndpoint(endpoint)
    // Phase 2 过渡：保持控制通道存活记录配件消息；AirPlay 配对由 onEndpoint 回调发起
    session.pumpIncomingForever()
}

/**
 * 会话启动时解析真实蓝牙 MAC（0x4300 / 0x4E0E 用）。
 *
 * 占位值 `02:00:00:00:00:00` 会让奥迪**静默丢弃**（链路层照常 ACK、CSM 层不再回应）：
 * 它拿 0x4300 的传输标识与 RFCOMM 对端核对。
 * 2026-10-19 奥迪 0.1.7 日志即此：整轮都是占位值，车机始终没下发 0x4301。
 */
private fun resolveBluetoothMac(
    bluetoothMac: () -> String,
    log: (String) -> Unit,
): String {
    val mac = bluetoothMac()
    if (mac == PLACEHOLDER_MAC) {
        log(
            "BT: ⚠ 未能解析真实蓝牙 MAC（仍是占位值）——车机会校验 0x4300 的传输标识，" +
                "占位值可能导致它不下发 0x4301",
        )
    } else {
        log("BT: 本机蓝牙 MAC=$mac（0x4300/0x4E0E 与 ctrl 广播 TXT id 同源）")
    }
    return mac
}
