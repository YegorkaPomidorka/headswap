package com.yegorkapomidorka.headswap.link.box

import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/** Файл прошивки бокса на GitHub: размер и md5 зашиты в код (граница доверия), из сети их не берём. */
class BoxFw(val name: String, val size: Long, val md5: String) {
    val url: String get() = BoxFlashProto.FW_BASE + name
}

/**
 * Протокол панели бокса smartBox (Suding; чипы - [CHIPS]): getversion -> downfile (куски 10 КиБ) -> submition -> reboot.
 * Чистая логика без android.*; эталон - smartbox/relay/flash.sh. Сеть и потоки - в [BoxFlasher].
 */
object BoxFlashProto {
    const val HOST = "http://192.168.1.101"
    const val FW_BASE = "https://github.com/YegorkaPomidorka/headswap/releases/download/smartbox-fw-1/"
    const val CHUNK = 10240
    const val HW501_CHUNK = 32768
    const val HW501_VERSION = 131
    const val BOUNDARY = "----HeadswapBoxFlash"
    const val JSON_CONTENT_TYPE = "application/json"

    enum class Proto { SUDING, HW501 }

    /** Чип бокса (`platform` из getversion / getboxinfos) и его пара прошивок: наша и сток вендора для отката. */
    class Chip(val platform: String, val headswap: BoxFw, val stock: BoxFw, val proto: Proto = Proto.SUDING)

    /** Anyka AK3918AN, ARM. Проверен в Vezel. */
    val AK3918AN = Chip(
        "AK3918AN",
        BoxFw("hs-aaonly7.swu", 1515520L, "f5977f8741c5ad88e44fb5e7d854d684"),
        BoxFw("ak_202610081659.swu", 1507328L, "f386cccb861dd4b8b1662be35acba904"),
    )

    /** AX1800M, MIPS32r2: тот же код Suding, патчи портированы (h1787, ADR 0094). На живом боксе не проверен. */
    val AX1800M = Chip(
        "AX1800M",
        BoxFw("hs-ax-aaonly5.swu", 1812992L, "c91f0117ef7a84c1aed105c24831c088"),
        BoxFw("ax_202610081657.swu", 1812992L, "fa902131b3c7a11fdd00012b8baceb5a"),
    )

    /** Allwinner V821 (HW501, Flyound), RV32IMAC/AndeStar v5: UpdateServer + CPAAProxyEx. Проверен на Citroën C5 X. */
    val HW501 = Chip(
        "HW501",
        BoxFw("hs-hw501-aaonly1.tar", 4475392L, "0f3e4201295f65c705e2748cf099264d"),
        BoxFw("hw501_v131.tar", 4485120L, "ef101896b519cbdcb74e5636bee1396a"),
        Proto.HW501,
    )

    val CHIPS = listOf(AK3918AN, AX1800M, HW501)

    const val CUSTOM = "suding"
    const val HW501_CUSTOM = "flyound"

    /** Чип бокса, если и он, и вендор прошивки нам известны (регистр не важен); иначе null - бокс не трогаем. */
    fun chipOf(v: Map<String, String>): Chip? {
        val custom = v["custom"]?.trim() ?: return null
        val proto = when {
            custom.equals(CUSTOM, true) -> Proto.SUDING
            custom.equals(HW501_CUSTOM, true) -> Proto.HW501
            else -> return null
        }
        val p = v["platform"]?.trim() ?: return null
        return CHIPS.firstOrNull { it.proto == proto && it.platform.equals(p, true) }
    }

    /** Число кусков файла; меньше двух не заливаем: у flash.sh на одном куске имя `.0` без md5 (не проверено на боксе). */
    fun chunks(size: Long): Int = ((size + CHUNK - 1) / CHUNK).toInt().also { require(it >= 2) { "файл меньше двух кусков" } }

    /** Имя куска в `filename=`: первый `.0`, средние `.1`, последний `<name>:<md5>.2` (именно двоеточие). */
    fun chunkName(i: Int, n: Int, name: String, md5: String): String = when (i) {
        0 -> "$name.0"
        n - 1 -> "$name:$md5.2"
        else -> "$name.1"
    }

    /** Тело multipart одного куска: одно поле `chunk`. Заголовок запроса - [contentType]. */
    fun multipart(filename: String, data: ByteArray, off: Int = 0, len: Int = data.size): ByteArray {
        val out = ByteArrayOutputStream(len + 256)
        out.write(
            ("--$BOUNDARY\r\nContent-Disposition: form-data; name=\"chunk\"; filename=\"$filename\"\r\n" +
                "Content-Type: application/octet-stream\r\n\r\n").toByteArray(Charsets.ISO_8859_1),
        )
        out.write(data, off, len)
        out.write("\r\n--$BOUNDARY--\r\n".toByteArray(Charsets.ISO_8859_1))
        return out.toByteArray()
    }

    const val CONTENT_TYPE = "multipart/form-data; boundary=$BOUNDARY"

    /** `key:value` по строкам; ключ в нижнем регистре, значения обрезаны. Строки без двоеточия пропускаем. */
    fun parseVersion(text: String): Map<String, String> {
        val m = LinkedHashMap<String, String>()
        for (line in text.lineSequence()) {
            val i = line.indexOf(':')
            if (i <= 0) continue
            m[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
        }
        return m
    }

    fun isCompatible(v: Map<String, String>): Boolean = chipOf(v) != null

    fun chunkOk(resp: String): Boolean = resp.contains("success", true)

    fun lastChunkOk(resp: String): Boolean = resp.contains("file check success", true)

    fun submitOk(resp: String): Boolean = resp.contains("success download", true)

    fun submitUrl(name: String) = "$HOST/cgi-bin/submition.cgi?filename=$name&"

    fun md5Hex(bytes: ByteArray): String = hex(MessageDigest.getInstance("MD5").digest(bytes))

    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    // --- протокол HW501 (UpdateServer): /getboxinfos -> /uploadappdatas -> /requestupdate -> /getupdatestatus ---

    private val JSON_NUM = Regex(""""(\w+)"\s*:\s*(-?\d+)""")
    private val JSON_STR = Regex(""""(\w+)"\s*:\s*"([^"]*)"""")

    /** Разобрать JSON от `/getboxinfos` в общую карту версии (`platform=HW501`, `custom=flyound` для известного `hwtype`). */
    fun parseHw501Info(json: String): Map<String, String> {
        val m = LinkedHashMap<String, String>()
        for (match in JSON_NUM.findAll(json)) m[match.groupValues[1].lowercase()] = match.groupValues[2]
        for (match in JSON_STR.findAll(json)) m[match.groupValues[1].lowercase()] = match.groupValues[2]
        val hw = m["hwtype"] ?: return emptyMap()
        m["platform"] = "HW$hw"
        if (hw == "501") m["custom"] = HW501_CUSTOM
        val ver = listOfNotNull(m["appversionstr"]?.takeIf { it.isNotEmpty() }, m["sysversionstr"]?.takeIf { it.isNotEmpty() })
            .joinToString(" / ")
        if (ver.isNotEmpty()) m["system_version"] = ver
        return m
    }

    fun hw501Chunks(size: Long): Int =
        ((size + HW501_CHUNK - 1) / HW501_CHUNK).toInt().also { require(it >= 1) { "пустой файл" } }

    fun hw501ChunkJson(version: Int, pos: Int, data: ByteArray): ByteArray {
        val count = hw501Chunks(data.size.toLong())
        require(pos in 0 until count) { "pos $pos вне 0..${count - 1}" }
        val off = pos * HW501_CHUNK
        val len = minOf(HW501_CHUNK, data.size - off)
        val b64 = encodeBase64(data, off, len)
        return ("""{"result":1,"version":$version,"pos":$pos,"itemsize":$HW501_CHUNK,"count":$count,""" +
            """"filesize":${data.size},"datasize":$len,"data":"$b64"}""").toByteArray(Charsets.UTF_8)
    }

    fun hw501ChunkOk(resp: String, pos: Int): Boolean {
        val nums = JSON_NUM.findAll(resp).associate { it.groupValues[1].lowercase() to it.groupValues[2].toIntOrNull() }
        return nums["result"] == 1 && nums["pos"] == pos
    }

    fun hw501Percent(resp: String): Int? =
        JSON_NUM.findAll(resp)
            .firstOrNull { it.groupValues[1].equals("percent", true) }
            ?.groupValues?.get(2)?.toIntOrNull()
            ?.takeIf { it in 0..100 }

    private const val B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    private fun encodeBase64(src: ByteArray, off: Int, len: Int): String {
        val sb = StringBuilder(((len + 2) / 3) * 4)
        var i = off
        val end = off + len
        while (i < end) {
            val b0 = src[i].toInt() and 0xff
            val b1 = if (i + 1 < end) src[i + 1].toInt() and 0xff else 0
            val b2 = if (i + 2 < end) src[i + 2].toInt() and 0xff else 0
            val rem = end - i
            sb.append(B64[b0 ushr 2])
            sb.append(B64[((b0 and 3) shl 4) or (b1 ushr 4)])
            sb.append(if (rem > 1) B64[((b1 and 0xf) shl 2) or (b2 ushr 6)] else '=')
            sb.append(if (rem > 2) B64[b2 and 0x3f] else '=')
            i += 3
        }
        return sb.toString()
    }
}
