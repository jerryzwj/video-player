package com.jerryzwj.videoplayer

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.IOException
import java.io.StringReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.net.URI
import java.util.Collections
import java.util.concurrent.TimeUnit

/**
 * 投屏（DLNA / UPnP AV）——只做「把手里的直链交给电视，让电视自己拉流」这件事。
 *
 * 三段：
 *  1. [discover]  发 SSDP 的 M-SEARCH 组播找 MediaRenderer（电视 / 盒子 / 投影），
 *                 再 BT 每个设备的 desc.xml 拿 AVTransport 的 controlURL；
 *  2. [Session]   对 controlURL 发 SOAP：SetAVTransportURI + Play / Pause / Seek / Stop；
 *  3. [Session.state] 轮询 GetTransportInfo + GetPositionInfo，把电视那边的进度同步回来。
 *
 * 不依赖任何第三方 UPnP 库：协议本身只有「组播发现 + 读一段 XML + POST 一段 SOAP」。
 * 视频数据一个字节都不经过手机，所以手机和电视必须在同一个局域网里，且电视要能直接访问这个直链。
 */
object Dlna {

    private const val SSDP_HOST = "239.255.255.250"
    private const val SSDP_PORT = 1900

    /** AVTransport 的服务类型，SOAPACTION 头里要带全名 */
    const val SVC_AVT = "urn:schemas-upnp-org:service:AVTransport:1"

    private const val RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:1"

    /** 一台可投的接收端 */
    data class Device(
        val name: String,
        val udn: String,
        val location: String,
        val control: String
    ) {
        /** 展示用的地址：192.168.1.5 这样，方便用户认出是哪台电视 */
        val host: String
            get() = runCatching { URI(location).host ?: location }.getOrDefault(location)
    }

    /** 电视那边的播放状态 */
    data class State(
        val positionMs: Long,
        val durationMs: Long,
        val playing: Boolean,
        val raw: String
    )

    private val http: OkHttpClient by lazy {
        Http.okHttp.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    // ---------------------------------------------------------------- 发现

    /**
     * 搜局域网里的 MediaRenderer。多个网卡各开一个 socket 各发一遍（手机可能同时连着 Wi-Fi 和热点）。
     * 全程阻塞，调用方放到后台线程；[timeoutMs] 是收包窗口，UDP 会丢，所以同一网卡发两次。
     */
    fun discover(timeoutMs: Long = 2500L): List<Device> {
        val hits = LinkedHashMap<String, String>()   // location -> USN
        val socks = ArrayList<DatagramSocket>()
        val body = (
            "M-SEARCH * HTTP/1.1\r\n" +
                "HOST: $SSDP_HOST:$SSDP_PORT\r\n" +
                "MAN: \"ssdp:discover\"\r\n" +
                "MX: 2\r\n" +
                "ST: $RENDERER\r\n" +
                "USER-AGENT: Android/UPnP/1.0 jian-video/1.0\r\n\r\n"
            ).toByteArray()

        try {
            for (nif in Collections.list(NetworkInterface.getNetworkInterfaces())) {
                val usable = try {
                    nif.isUp && !nif.isLoopback
                } catch (e: Exception) {
                    false
                }
                if (!usable) continue
                for (addr in Collections.list(nif.inetAddresses)) {
                    if (addr !is Inet4Address || addr.isLoopbackAddress) continue
                    try {
                        val s = DatagramSocket(null)
                        s.reuseAddress = true
                        s.bind(InetSocketAddress(addr, 0))
                        s.soTimeout = 350
                        socks.add(s)
                        val to = InetAddress.getByName(SSDP_HOST)
                        s.send(DatagramPacket(body, body.size, to, SSDP_PORT))
                        s.send(DatagramPacket(body, body.size, to, SSDP_PORT))
                    } catch (e: Exception) {
                        // 这个网卡发不出去就跳过，别拖累别的网卡
                    }
                }
            }
            if (socks.isEmpty()) return emptyList()

            val deadline = System.currentTimeMillis() + timeoutMs
            val buf = ByteArray(8192)
            while (System.currentTimeMillis() < deadline) {
                for (s in socks) {
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        s.receive(pkt)
                        val txt = String(pkt.data, 0, pkt.length)
                        val loc = header(txt, "LOCATION")?.trim().orEmpty()
                        if (loc.isEmpty()) continue
                        val st = header(txt, "ST").orEmpty()
                        // 只认渲染器；个别设备回 ssdp:all 的空 ST，也先收着，后面读 desc 再筛
                        if (st.isNotEmpty() && !st.contains("MediaRenderer", true)) continue
                        if (!hits.containsKey(loc)) hits[loc] = header(txt, "USN").orEmpty()
                    } catch (e: SocketTimeoutException) {
                        // 这一轮没包，继续等
                    } catch (e: Exception) {
                        // socket 被关了就下一轮
                    }
                }
            }
        } finally {
            for (s in socks) runCatching { s.close() }
        }

        return hits.keys.mapNotNull { loc ->
            runCatching { describe(loc) }.getOrNull()
        }
    }

    /**
     * 手动指定 IP 的情况（SSDP 被路由器或电视自己屏蔽时）：先单播 M-SEARCH 到这台设备，
     * 收不到就直接当成「IP:端口」去读 desc.xml（端口不写就试 80 / 49152 这两个常见值）。
     */
    fun probe(input: String): Device? {
        val raw = input.trim().removePrefix("http://").removePrefix("https://").trimEnd('/')
        if (raw.isEmpty()) return null
        val hasPort = raw.contains(':')
        val ip = raw.substringBefore(':')

        // 1) 单播 M-SEARCH：不少电视对这个有回应，能拿到真实 LOCATION 和端口
        runCatching {
            DatagramSocket().use { s ->
                s.soTimeout = 1200
                val body = (
                    "M-SEARCH * HTTP/1.1\r\n" +
                        "HOST: $SSDP_HOST:$SSDP_PORT\r\n" +
                        "MAN: \"ssdp:discover\"\r\n" +
                        "MX: 1\r\n" +
                        "ST: $RENDERER\r\n\r\n"
                    ).toByteArray()
                s.send(DatagramPacket(body, body.size, InetAddress.getByName(ip), SSDP_PORT))
                val buf = ByteArray(8192)
                val end = System.currentTimeMillis() + 1500
                while (System.currentTimeMillis() < end) {
                    val pkt = DatagramPacket(buf, buf.size)
                    s.receive(pkt)
                    val txt = String(pkt.data, 0, pkt.length)
                    val loc = header(txt, "LOCATION")?.trim().orEmpty()
                    if (loc.isNotEmpty()) {
                        describe(loc)?.let { return it }
                    }
                }
            }
        }

        // 2) 直接读描述文件
        val ports = if (hasPort) listOf(raw.substringAfter(':')) else listOf("", "49152", "8080")
        for (p in ports) {
            val base = if (p.isEmpty()) "http://$ip" else "http://$ip:$p"
            for (path in listOf("/desc.xml", "/description.xml", "/rootDesc.xml", "/")) {
                runCatching { describe(base + path) }.getOrNull()?.let { return it }
            }
        }
        return null
    }

    /** 读 desc.xml，拿名字和 AVTransport 的 controlURL */
    fun describe(location: String): Device? {
        val xml = http.newCall(
            Request.Builder().url(location).header("User-Agent", "Android/1.0 UPnP/1.0").build()
        ).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP " + r.code)
            r.body?.string().orEmpty()
        }
        if (xml.isEmpty()) return null

        var friendly = ""
        var udn = ""
        var control = ""
        var svc = ""
        val p = XmlPullParserFactory.newInstance().newPullParser()
        p.setInput(StringReader(xml))
        var e = p.eventType
        while (e != XmlPullParser.END_DOCUMENT) {
            if (e == XmlPullParser.START_TAG) {
                when {
                    p.name.equals("friendlyName", true) ->
                        if (friendly.isEmpty()) friendly = p.nextText().trim()
                    p.name.equals("UDN", true) ->
                        if (udn.isEmpty()) udn = p.nextText().trim()
                    p.name.equals("serviceType", true) ->
                        svc = p.nextText().trim()
                    p.name.equals("controlURL", true) -> {
                        val c = p.nextText().trim()
                        if (control.isEmpty() && svc.contains("AVTransport", true)) control = c
                    }
                }
            }
            e = p.next()
        }
        if (control.isEmpty()) return null
        return Device(
            name = friendly.ifEmpty { "电视" },
            udn = udn,
            location = location,
            control = abs(location, control)
        )
    }

    // ---------------------------------------------------------------- 控制

    /**
     * 一次投屏会话。所有方法都会阻塞在 HTTP 上，调用方放后台线程。
     * 播放地址是电视自己去拉的，所以本地播放器此时应该暂停，避免两边同时出声。
     */
    class Session(val dev: Device) {

        /** 把这一集推给电视并开播；[startMs] > 0 时会跳到上次看的位置 */
        fun start(url: String, title: String, startMs: Long = 0L) {
            val meta = didl(url, title)
            soap(
                dev, "SetAVTransportURI",
                "<InstanceID>0</InstanceID>" +
                    "<CurrentURI>" + esc(url) + "</CurrentURI>" +
                    "<CurrentURIMetaData>" + esc(meta) + "</CurrentURIMetaData>"
            )
            soap(dev, "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>")
            if (startMs > 0) seek(startMs)
        }

        fun play() = soap(dev, "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>")

        fun pause() = soap(dev, "Pause", "<InstanceID>0</InstanceID>")

        fun stop() = soap(dev, "Stop", "<InstanceID>0</InstanceID>")

        fun seek(ms: Long) = soap(
            dev, "Seek",
            "<InstanceID>0</InstanceID><Unit>REL_TIME</Unit><Target>" + hms(ms) + "</Target>"
        )

        /** 电视那边的进度与播放状态；读失败就返回 [State] 全零，别让 UI 崩 */
        fun state(): State {
            val info = runCatching {
                soap(dev, "GetTransportInfo", "<InstanceID>0</InstanceID>")
            }.getOrDefault("")
            val pos = runCatching {
                soap(dev, "GetPositionInfo", "<InstanceID>0</InstanceID>")
            }.getOrDefault("")
            val raw = tag(info, "CurrentTransportState")
            val playing = raw.equals("PLAYING", true) || raw.equals("TRANSITIONING", true)
            return State(
                positionMs = parseTime(tag(pos, "RelTime")),
                durationMs = parseTime(tag(pos, "TrackDuration")),
                playing = playing,
                raw = raw
            )
        }
    }

    // ---------------------------------------------------------------- 内部

    private fun soap(dev: Device, action: String, args: String): String {
        val body = (
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
                "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
                "<s:Body><u:$action xmlns:u=\"$SVC_AVT\">$args</u:$action></s:Body></s:Envelope>"
            )
        val req = Request.Builder()
            .url(dev.control)
            .header("SOAPACTION", "\"$SVC_AVT#$action\"")
            .header("Content-Type", "text/xml; charset=\"utf-8\"")
            .header("Connection", "close")
            .post(body.toRequestBody("text/xml; charset=utf-8".toMediaType()))
            .build()
        http.newCall(req).execute().use { r ->
            val txt = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IOException("电视拒绝了这个操作（HTTP ${r.code}）")
            return txt
        }
    }

    /** 从 SOAP 返回里取某个标签的文本，取不到给空串 */
    private fun tag(xml: String, name: String): String {
        if (xml.isEmpty()) return ""
        val a = xml.indexOf("<" + name + ">")
        if (a < 0) return ""
        val from = a + name.length + 2
        val b = xml.indexOf("</" + name + ">", from)
        if (b < 0) return ""
        return xml.substring(from, b).trim()
    }

    /** SSDP 响应头：大小写不敏感，值取到行尾 */
    private fun header(packet: String, name: String): String? {
        for (line in packet.lineSequence()) {
            val i = line.indexOf(':')
            if (i <= 0) continue
            if (line.substring(0, i).trim().equals(name, true)) {
                return line.substring(i + 1).trim()
            }
        }
        return null
    }

    private fun abs(base: String, path: String): String {
        if (path.startsWith("http://", true) || path.startsWith("https://", true)) return path
        return runCatching { URI(base).resolve(path).toString() }.getOrDefault(path)
    }

    /** DLNA 投屏要带一份 DIDL-Lite 元数据，不少电视没有它就不认（只显示"未知"或不播） */
    private fun didl(url: String, title: String): String {
        val mime = when {
            url.contains(".m3u8", true) -> "application/vnd.apple.mpegurl"
            url.contains(".ts", true) -> "video/mp2t"
            url.contains(".mkv", true) -> "video/x-matroska"
            else -> "video/mp4"
        }
        return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
            "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
            "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">" +
            "<item id=\"1\" parentID=\"0\" restricted=\"1\">" +
            "<dc:title>" + esc(title) + "</dc:title>" +
            "<upnp:class>object.item.videoItem</upnp:class>" +
            "<res protocolInfo=\"http-get:*:$mime:*\">" + esc(url) + "</res>" +
            "</item></DIDL-Lite>"
    }

    private fun esc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    /** 毫秒 -> SOAP 的 REL_TIME 格式 HH:MM:SS */
    private fun hms(ms: Long): String {
        val t = (ms / 1000).coerceAtLeast(0)
        return String.format("%02d:%02d:%02d", t / 3600, (t % 3600) / 60, t % 60)
    }

    /** SOAP 的时长格式 HH:MM:SS（个别设备给 0:00:00 或 00:00:00.000） */
    private fun parseTime(s: String): Long {
        if (s.isEmpty()) return 0L
        val clean = s.substringBefore('.')
        val parts = clean.split(':')
        if (parts.size < 2) return 0L
        return try {
            val h = parts[parts.size - 3].toLongOrNull() ?: 0L
            val m = parts[parts.size - 2].toLongOrNull() ?: 0L
            val sec = parts[parts.size - 1].toLongOrNull() ?: 0L
            ((h * 60 + m) * 60 + sec) * 1000
        } catch (e: Exception) {
            0L
        }
    }
}
