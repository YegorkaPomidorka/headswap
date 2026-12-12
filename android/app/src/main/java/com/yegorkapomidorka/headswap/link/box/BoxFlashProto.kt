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
    const val BOUNDARY = "----HeadswapBoxFlash"

    /** Чип бокса (`platform` из getversion) и его пара прошивок: наша и сток вендора для отката. */
    class Chip(val platform: String, val headswap: BoxFw, val stock: BoxFw)

    /** Anyka AK3918AN, ARM. Проверен в Vezel. */
    val AK3918AN = Chip(
        "AK3918AN",
        BoxFw("hs-aaonly6.swu", 1515520L, "85882ad12d98642b7b503018f321be22"),
        BoxFw("ak_202610081659.swu", 1507328L, "f386cccb861dd4b8b1662be35acba904"),
    )

    /** AX1800M, MIPS32r2: тот же код Suding, патчи портированы (h1787, ADR 0094). На живом боксе не проверен. */
    val AX1800M = Chip(
        "AX1800M",
        BoxFw("hs-ax-aaonly1.swu", 1812992L, "45618a34527ece227fd60807ce6b7cf2"),
        BoxFw("ax_202610081657.swu", 1812992L, "fa902131b3c7a11fdd00012b8baceb5a"),
    )

    val CHIPS = listOf(AK3918AN, AX1800M)

    const val CUSTOM = "suding"

    /** Чип бокса, если и он, и вендор прошивки нам известны (регистр не важен); иначе null - бокс не трогаем. */
    fun chipOf(v: Map<String, String>): Chip? {
        if (!v["custom"]?.trim().equals(CUSTOM, true)) return null
        val p = v["platform"]?.trim() ?: return null
        return CHIPS.firstOrNull { it.platform.equals(p, true) }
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
}
