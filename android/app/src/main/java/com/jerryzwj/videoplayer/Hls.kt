package com.jerryzwj.videoplayer

import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * m3u8 解析 + 分片取数据 + AES-128 解密，给「下载」用。
 *
 * 这里只负责把清单翻译成分片列表、把分片拿到手并解密；真正的落盘在 TvDown。
 * 所有请求都走 [Http.okHttp]，所以设置里的手动 DNS 照样对下载生效。
 */
object Hls {

    data class Segment(val url: String, val rangeStart: Long, val rangeLen: Long, val seq: Int)

    data class Media(
        val segments: List<Segment>,
        val keyUri: String?,
        val keyIv: ByteArray?,
        val mapUri: String?,
        val mapStart: Long,
        val mapLen: Long
    )

    fun loadMedia(url: String, depth: Int = 0): Media {
        val text = Http.text(url)
        if (text.contains("#EXT-X-STREAM-INF")) {
            if (depth > 2) throw IOException("清单嵌套过深")
            var bestUrl = ""
            var bestBw = -1L
            val lines = text.split('\n')
            var i = 0
            while (i < lines.size) {
                val l = lines[i].trim()
                if (l.startsWith("#EXT-X-STREAM-INF")) {
                    val bw = Regex("BANDWIDTH=(\\d+)").find(l)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                    var j = i + 1
                    while (j < lines.size && (lines[j].trim().isEmpty() || lines[j].trim().startsWith("#"))) j++
                    if (j < lines.size) {
                        val abs = URL(URL(url), lines[j].trim()).toString()
                        if (bw > bestBw) {
                            bestBw = bw
                            bestUrl = abs
                        }
                    }
                    i = j
                }
                i++
            }
            if (bestUrl.isEmpty()) throw IOException("主清单里没有子清单")
            return loadMedia(bestUrl, depth + 1)
        }
        return parseMedia(text, url)
    }

    fun parseMedia(text: String, baseUrl: String): Media {
        val segs = ArrayList<Segment>()
        var mediaSeq = 0
        var keyUri: String? = null
        var keyIv: ByteArray? = null
        var mapUri: String? = null
        var mapStart = -1L
        var mapLen = 0L
        var pendingStart = -1L
        var pendingLen = 0L
        var lastEnd = 0L
        var idx = 0

        for (raw in text.split('\n')) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                mediaSeq = line.substringAfter(':').trim().toIntOrNull() ?: 0
                continue
            }
            if (line.startsWith("#EXT-X-KEY:")) {
                val attrs = parseAttrs(line.substringAfter(':'))
                val method = (attrs["METHOD"] ?: "").uppercase()
                if (method == "AES-128") {
                    keyUri = attrs["URI"]?.let { URL(URL(baseUrl), it).toString() }
                    val ivHex = attrs["IV"]
                    keyIv = if (ivHex != null) {
                        hexToBytes(ivHex.removePrefix("0x").removePrefix("0X"))
                    } else null
                } else {
                    keyUri = null
                    keyIv = null
                }
                continue
            }
            if (line.startsWith("#EXT-X-MAP:")) {
                val attrs = parseAttrs(line.substringAfter(':'))
                mapUri = attrs["URI"]?.let { URL(URL(baseUrl), it).toString() }
                val br = attrs["BYTERANGE"]
                if (br != null) {
                    val parts = br.split('@')
                    mapLen = parts[0].toLongOrNull() ?: 0L
                    mapStart = parts.getOrNull(1)?.toLongOrNull() ?: 0L
                } else {
                    mapStart = -1L
                    mapLen = 0L
                }
                continue
            }
            if (line.startsWith("#EXT-X-BYTERANGE:")) {
                val v = line.substringAfter(':').trim()
                val parts = v.split('@')
                pendingLen = parts[0].toLongOrNull() ?: 0L
                pendingStart = parts.getOrNull(1)?.toLongOrNull() ?: lastEnd
                continue
            }
            if (line.startsWith("#")) continue

            val abs = URL(URL(baseUrl), line).toString()
            segs.add(Segment(abs, pendingStart, pendingLen, mediaSeq + idx))
            if (pendingLen > 0) lastEnd = pendingStart + pendingLen
            pendingStart = -1L
            pendingLen = 0L
            idx++
        }
        return Media(segs, keyUri, keyIv, mapUri, mapStart, mapLen)
    }

    fun parseAttrs(s: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val re = Regex("([A-Za-z0-9-]+)=(\"[^\"]*\"|[^,]*)")
        for (m in re.findAll(s)) {
            var v = m.groupValues[2].trim()
            if (v.length >= 2 && v.startsWith("\"") && v.endsWith("\"")) v = v.substring(1, v.length - 1)
            out[m.groupValues[1].uppercase()] = v
        }
        return out
    }

    fun hexToBytes(hex: String): ByteArray {
        val clean = hex.filter { !it.isWhitespace() }
        val n = clean.length / 2
        val out = ByteArray(n)
        for (i in 0 until n) {
            out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    /** 清单没写 IV 时按分片序号派生（16 字节，最后 4 字节是序号） */
    fun deriveIv(sequence: Int): ByteArray {
        val iv = ByteArray(16)
        iv[12] = ((sequence ushr 24) and 0xFF).toByte()
        iv[13] = ((sequence ushr 16) and 0xFF).toByte()
        iv[14] = ((sequence ushr 8) and 0xFF).toByte()
        iv[15] = (sequence and 0xFF).toByte()
        return iv
    }

    fun decrypt(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        try {
            val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            return c.doFinal(data)
        } catch (e: Exception) {
            val c = Cipher.getInstance("AES/CBC/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            return c.doFinal(data)
        }
    }

    /**
     * 取一段字节；start/len 给了就走 Range，服务器不支持 200 时自行截取。
     *
     * 重试用和主请求同一套节奏（0.6/1.2/2/3s，最多 5 次）；如果还是解析不到域名，
     * 且用户开了「下载 DNS 兜底」，再换其它几档 DNS 兜一次 —— 只影响这次请求。
     */
    fun getBytes(url: String, start: Long = -1L, len: Long = 0L, retries: Int = 5): ByteArray {
        var last: Exception? = null
        val delays = longArrayOf(600L, 1200L, 2000L, 3000L, 3000L)
        for (i in 0 until retries) {
            try {
                return fetchOnce(Http.okHttp, url, start, len)
            } catch (e: Exception) {
                last = e
                if (i < retries - 1) {
                    try {
                        Thread.sleep(delays[minOf(i, delays.size - 1)])
                    } catch (ie: InterruptedException) {
                    }
                }
            }
        }
        if (Http.fallbackEnabled && (Http.isHardDns(last) || Http.isSoftNet(last))) {
            try {
                return fetchOnce(Http.fallbackHttp(), url, start, len)
            } catch (e: Exception) {
                last = e
            }
        }
        throw IOException(Http.describe(last, url), last)
    }

    private fun fetchOnce(
        client: okhttp3.OkHttpClient,
        url: String,
        start: Long,
        len: Long
    ): ByteArray {
        val rb = Request.Builder()
            .url(url)
            .header("User-Agent", Http.UA)
            .header("Accept", "*/*")
        if (start >= 0 && len > 0) rb.header("Range", "bytes=$start-${start + len - 1}")
        client.newCall(rb.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("empty body")
            val all = body.bytes()
            if (start >= 0 && len > 0 && resp.code == 200 && all.size > start) {
                val from = start.toInt()
                val to = minOf(all.size, from + len.toInt())
                return all.copyOfRange(from, to)
            }
            return all
        }
    }

    fun readAll(ins: java.io.InputStream): ByteArray {
        val bos = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = ins.read(buf)
            if (n <= 0) break
            bos.write(buf, 0, n)
        }
        return bos.toByteArray()
    }
}
