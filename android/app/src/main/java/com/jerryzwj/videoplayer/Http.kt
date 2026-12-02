package com.jerryzwj.videoplayer

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * 网络层：OkHttp + 可选的自定义 DNS。
 *
 * 为什么要能自己指定 DNS：移动网络下部分采集域名会被系统解析到一个根本连不通的节点
 * （实测 cj.ffzyapi.com 在移动网络被解析到 180.109.0.221，443 不通，而在别的网络上
 * 解析到真实 CDN 就正常）。HttpURLConnection 改不了 DNS，所以这里换成 OkHttp，
 * 由 App 自己向公共 DNS 发 UDP 查询，拿真实 A 记录，绕开系统的劫持结果。
 */
object Http {
    const val UA =
        "Mozilla/5.0 (Linux; Android 9; BRAVIA 4K GB) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/120.0.0.0 Safari/537.36"

    /**
     * 可选的 DNS 服务器：每个档位给主备两个地址，主的超时就试备的。
     * 空列表代表用系统默认。
     */
    private val SERVERS = mapOf(
        "system" to emptyList(),
        "ali" to listOf("223.5.5.5", "223.6.6.6"),
        "dnspod" to listOf("119.29.29.29", "182.254.116.116"),
        "114" to listOf("114.114.114.114", "114.114.115.115"),
        "google" to listOf("8.8.8.8", "8.8.4.4"),
        "cf" to listOf("1.1.1.1", "1.0.0.1")
    )

    /** 可选 DNS 档位，「system」就是不指定、跟着手机走 */
    val MODES = listOf("system", "ali", "dnspod", "114", "google", "cf")

    /** 固定用谷歌 8.8.8.8（主）/ 8.8.4.4（备），不再提供切换入口 */
    val FIXED_MODE = "google"

    @Volatile
    var dnsMode: String = FIXED_MODE
        private set

    @Volatile
    private var client: OkHttpClient = build(SERVERS[FIXED_MODE] ?: emptyList(), loose = false)

    /**
     * 大文件下载专用客户端：放宽超时、不设整次调用总时长上限。
     * 通用 client 的 40s 总上限对几 MB 的 APK 偏短，弱网下还没下完就被掐断；
     * 下载另用一档，避免把接口请求的紧超时套到大文件上。
     */
    @Volatile
    private var downloadClient: OkHttpClient = build(SERVERS[FIXED_MODE] ?: emptyList(), loose = true)

    /**
     * 下载兜底：分片域名用当前这档 DNS 解析不到时，再用其它几档各试一次。
     * 只影响这一次请求的解析，不改 DNS；设置页已不再提供开关，保持关闭。
     */
    @Volatile
    var fallbackEnabled: Boolean = false

    private var fallbackClient: OkHttpClient? = null

    /** 同一个请求最多试几次：网络抽风、连接被重置都靠重试兜住，不再靠换 DNS 瞎猜 */
    private const val MAX_TRIES = 5

    /** 每次重试前等多久：0.6s → 1.2s → 2.0s → 3.0s，别把源站当靶子打，也给网络留恢复时间 */
    private val RETRY_DELAYS = longArrayOf(600L, 1200L, 2000L, 3000L)

    /** 下载停滞判定：连续这么久一个字节都没收到，就算卡住，主动中断换镜像/重试 */
    private const val STALL_MS = 20_000L

    /** 停滞看门狗多久查一次进度 */
    private const val WATCH_INTERVAL_MS = 2_000L

    val okHttp: OkHttpClient
        get() = client

    /** 切换 DNS 后写回本地（由 TvApp 注册） */
    @Volatile
    var persist: ((String) -> Unit)? = null

    /** 切换 DNS 时通知界面（由正在前台的那个页面注册） */
    @Volatile
    var onDnsSwitched: ((from: String, to: String) -> Unit)? = null

    fun label(mode: String): String = when (mode) {
        "system" -> "系统 DNS"
        "ali" -> "阿里 223.5.5.5"
        "dnspod" -> "腾讯 119.29.29.29"
        "114" -> "114.114.114.114"
        "google" -> "谷歌 8.8.8.8"
        "cf" -> "Cloudflare 1.1.1.1"
        else -> mode
    }

    @Synchronized
    fun applyDns(mode: String) {
        if (mode == dnsMode) return
        dnsMode = mode
        val servers = SERVERS[mode] ?: emptyList()
        client = build(servers, loose = false)
        downloadClient = build(servers, loose = true)
    }

    /**
     * 用户手动切换 DNS。
     *
     * 故意把切换权交给用户：自动判断在真实网络里太容易判错（偶发超时、CDN 就近调度都会让
     * 系统 DNS 背锅），一旦判错就会把本来能用的 DNS 换掉。所以默认跟随系统，
     * 只在设置里手动换，并记住这个选择。
     */
    @Synchronized
    fun switchDns(mode: String): String {
        if (mode != dnsMode) {
            val from = dnsMode
            applyDns(mode)
            persist?.invoke(mode)
            onDnsSwitched?.invoke(from, mode)
        }
        return dnsMode
    }

    private fun build(servers: List<String>, loose: Boolean): OkHttpClient {
        val b = OkHttpClient.Builder().retryOnConnectionFailure(true)
        if (loose) {
            // 下载大文件：连接 10s、两次字节间空闲 30s；不设 callTimeout 总时长上限，
            // 否则弱网下还没传完就被 40s 总超时误杀。
            b.connectTimeout(10, TimeUnit.SECONDS)
            b.readTimeout(30, TimeUnit.SECONDS)
        } else {
            b.connectTimeout(8, TimeUnit.SECONDS)
            b.readTimeout(20, TimeUnit.SECONDS)
            b.callTimeout(40, TimeUnit.SECONDS)
        }
        if (servers.isNotEmpty()) b.dns(IpDns(servers))
        return b.build()
    }

    /** 兜底客户端：解析域名时依次试 阿里 / 腾讯 / 114 / CF / 谷歌，谁能解析就用谁 */
    fun fallbackHttp(): OkHttpClient {
        fallbackClient?.let { return it }
        synchronized(this) {
            fallbackClient?.let { return it }
            val tiers = MODES.filter { it != "system" }.mapNotNull { SERVERS[it] }.filter { it.isNotEmpty() }
            val c = OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .callTimeout(60, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .dns(MultiDns(tiers))
                .build()
            fallbackClient = c
            return c
        }
    }

    /** 把异常翻成一句人话，并带上域名 —— 界面上不该只留一句英文 */
    fun describe(t: Throwable?, url: String): String {
        val host = try {
            java.net.URL(url).host ?: ""
        } catch (e: Exception) {
            ""
        }
        val cause = deepest(t)
        return when (cause) {
            is java.net.UnknownHostException ->
                "解析不到域名 " + (host.ifEmpty { cause.message ?: "未知域名" }) + "（当前 DNS：" + label(dnsMode) + "）"
            is javax.net.ssl.SSLException -> "证书校验失败，可能是 DNS 被劫持"
            is java.net.SocketTimeoutException -> "连接超时" + (if (host.isEmpty()) "" else "（" + host + "）")
            is java.net.ConnectException -> "连不上" + (if (host.isEmpty()) "" else " " + host)
            else -> cause?.message ?: t?.message ?: "网络错误"
        }
    }

    private fun deepest(t: Throwable?): Throwable? {
        var cur = t
        var n = 0
        while (cur?.cause != null && n < 8) {
            cur = cur.cause
            n++
        }
        return cur
    }

    /**
     * 用「当前生效的 DNS」解析一个域名，只给界面看。
     * 手动切换完想知道到底有没有生效，就看这里返回的 IP。
     */
    fun resolveNow(host: String): List<String> = try {
        okHttp.dns.lookup(host).map { it.hostAddress ?: "" }.filter { it.isNotEmpty() }
    } catch (e: Exception) {
        emptyList()
    }

    /**
     * 只做检测，不改任何设置：系统 DNS 解析出来的地址如果全是回环 / 私网 / 0.0.0.0，
     * 或者干脆解析不出来，基本就是被本地 DNS 劫持了。
     *
     * 判定为可疑时**不自动切换**，只让界面提示一句「可以去设置里手动换」——
     * 自动切换在真实网络里判错过太多次，代价是把本来正常的 DNS 换掉。
     */
    fun checkHijack(host: String): Boolean {
        if (host.isEmpty()) return false
        val ips = try {
            Dns.SYSTEM.lookup(host).map { it.hostAddress.orEmpty() }
        } catch (e: Exception) {
            emptyList()
        }
        return ips.isEmpty() || ips.all { isSuspiciousIp(it) }
    }

    /** 内网 / 回环 / 未分配地址：正常的公网域解析不会给这些 */
    fun isSuspiciousIp(ip: String): Boolean {
        if (ip.isEmpty()) return true
        if (ip.startsWith("0.") || ip.startsWith("127.") || ip.startsWith("10.") ||
            ip.startsWith("192.168.") || ip.startsWith("169.254.")
        ) return true
        if (ip.startsWith("172.")) {
            val second = ip.split('.').getOrNull(1)?.toIntOrNull()
            if (second != null && second in 16..31) return true
        }
        return false
    }

    /** 这个错误像不像 DNS 被劫持导致的：解析不出域名、证书对不上、连不上 */
    fun isDnsLike(t: Throwable?): Boolean = isHardDns(t) || isSoftNet(t)

    /**
     * 明确的 DNS 问题：域名根本解析不出来，或者解析出来的 IP 跟证书对不上。
     * 这种换 DNS 一定能改观。
     */
    fun isHardDns(t: Throwable?): Boolean = hasCauseOf(
        t, java.net.UnknownHostException::class.java, javax.net.ssl.SSLException::class.java
    )

    /**
     * 也可能是 DNS 问题，但更像网络问题：连不上 / 超时。
     * 系统 DNS 明明能解析时，这类错误不该无脑换 DNS（会把好用的 DNS 换成不好用的）。
     */
    fun isSoftNet(t: Throwable?): Boolean = hasCauseOf(
        t, java.net.ConnectException::class.java, java.net.SocketTimeoutException::class.java
    )

    private fun hasCauseOf(t: Throwable?, vararg types: Class<out Throwable>): Boolean {
        var cur = t
        var n = 0
        while (cur != null && n < 8) {
            for (type in types) if (type.isInstance(cur)) return true
            cur = cur.cause
            n++
        }
        return false
    }

    fun text(url: String, referer: String? = null): String =
        retrying { c -> fetchText(c, url, referer) }

    /**
     * 短超时、不重试的一次性请求。
     *
     * 给「检查更新」这种有多地址兜底的场景用：一条不通就立刻换下一条，
     * 不该为它耗 40 秒 × 3 次。
     */
    fun textQuick(url: String, seconds: Long = 8): String {
        val c = client.newBuilder()
            .connectTimeout(seconds, TimeUnit.SECONDS)
            .readTimeout(seconds, TimeUnit.SECONDS)
            .callTimeout(seconds, TimeUnit.SECONDS)
            .build()
        return fetchText(c, url, null)
    }

    fun bytes(url: String, referer: String? = null): ByteArray =
        retrying { c -> fetchBytes(c, url, referer) }

    /** 流式下载到文件，边下边回调进度；网络中断或停滞会从头重试 */
    fun download(url: String, out: File, onProgress: (Long, Long) -> Unit): File {
        var last: Exception? = null
        for (attempt in 1..MAX_TRIES) {
            try {
                downloadOnce(url, out, onProgress)
                return out
            } catch (e: Exception) {
                last = e
                if (attempt == MAX_TRIES || !isRetryable(e)) break
                try {
                    Thread.sleep(RETRY_DELAYS.getOrElse(attempt - 1) { RETRY_DELAYS.last() })
                } catch (ie: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
        }
        throw last ?: IOException("下载失败")
    }

    /** 单次下载：挂一个停滞看门狗，连续 [STALL_MS] 收不到字节就主动中断，交上层换镜像 */
    private fun downloadOnce(url: String, out: File, onProgress: (Long, Long) -> Unit) {
        val call = downloadClient.newCall(newRequest(url, null))
        val state = object {
            @Volatile var done = 0L
            @Volatile var activeAt = System.currentTimeMillis()
            @Volatile var stalled = false
        }
        val watch = Thread {
            try {
                while (!call.isCanceled()) {
                    Thread.sleep(WATCH_INTERVAL_MS)
                    if (System.currentTimeMillis() - state.activeAt > STALL_MS) {
                        state.stalled = true
                        call.cancel()
                        break
                    }
                }
            } catch (_: InterruptedException) {
            }
        }.apply { isDaemon = true; start() }

        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                val body = resp.body ?: throw IOException("empty body")
                val total = body.contentLength()
                body.byteStream().use { input ->
                    FileOutputStream(out).use { os ->
                        val buf = ByteArray(8192)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            os.write(buf, 0, n)
                            state.done += n
                            state.activeAt = System.currentTimeMillis()
                            onProgress(state.done, total)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            if (state.stalled) {
                throw IOException("下载停滞超过 ${STALL_MS / 1000} 秒，已切换线路重试")
            }
            throw e
        } finally {
            watch.interrupt()
        }
    }

    /**
     * 失败就重试，不换 DNS。
     *
     * 换 DNS 是个很重的决定：一旦判错（偶发超时、连接被掐、CDN 就近调度不一致都会让系统 DNS
     * 背锅），就把本来能用的解析结果换成了不好用的，而且很难自己恢复。所以这里只做重试：
     *
     * 1. 同一个请求最多试 [MAX_TRIES] 次，间隔 0.6s / 1.2s / 2.0s / 3.0s（别把源站打成 DDOS）
     * 2. 只对「网络类」错误重试：解析失败 / 连不上 / 超时 / 5xx。
     *    HTTP 4xx 不重试，那是请求本身的问题，重试也是同样结果
     * 3. OkHttp 自己也有 retryOnConnectionFailure，这里再兜一层，容忍连续两三次抖动
     *
     * GET 幂等，重发安全。
     */
    private fun <T> retrying(block: (OkHttpClient) -> T): T {
        var last: Exception? = null
        for (attempt in 1..MAX_TRIES) {
            try {
                return block(client)
            } catch (e: Exception) {
                last = e
                if (attempt == MAX_TRIES || !isRetryable(e)) break
                val wait = RETRY_DELAYS.getOrElse(attempt - 1) { RETRY_DELAYS.last() }
                try {
                    Thread.sleep(wait)
                } catch (ie: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
        }
        throw last ?: IOException("request failed")
    }

    /** 这类错误值得再试一次：解析不到、连不上、超时、停滞、服务端 5xx */
    fun isRetryable(t: Throwable?): Boolean {
        if (isHardDns(t) || isSoftNet(t)) return true
        val msg = t?.message.orEmpty()
        return msg.startsWith("HTTP 5") || msg.contains("停滞")
    }

    private fun fetchText(c: OkHttpClient, url: String, referer: String?): String {
        val rb = newRequest(url, referer)
        c.newCall(rb).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val b = resp.body ?: throw IOException("empty body")
            return b.string()
        }
    }

    private fun fetchBytes(c: OkHttpClient, url: String, referer: String?): ByteArray {
        val rb = newRequest(url, referer)
        c.newCall(rb).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val b = resp.body ?: throw IOException("empty body")
            return b.bytes()
        }
    }

    private fun newRequest(url: String, referer: String?): Request {
        val rb = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Accept", "*/*")
        if (referer != null && referer.isNotEmpty()) rb.header("Referer", referer)
        return rb.build()
    }
}

/**
 * 用指定 DNS 服务器解析域名；查询失败就回退系统解析，不因为 DNS 挂了就不能上网。
 */
/**
 * 兜底 DNS：按顺序试几档公共 DNS，哪档先解析出来就用哪档的结果。
 * 只给下载兜底用，不动用户手动选的那一档。
 */
class MultiDns(private val tiers: List<List<String>>) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        for (t in tiers) {
            val got = try {
                IpDns(t).queryRaw(hostname)
            } catch (e: Exception) {
                emptyList<InetAddress>()
            }
            if (got.isNotEmpty()) return got
        }
        return Dns.SYSTEM.lookup(hostname)
    }
}

class IpDns(private val servers: List<String>) : Dns {

    constructor(server: String) : this(listOf(server))

    override fun lookup(hostname: String): List<InetAddress> {
        // 主地址查不到就试备用的，都不行才退回系统解析，尽量不让 App 自己成为新的故障点
        for (s in servers) {
            val ips = try {
                query(hostname, s)
            } catch (e: Exception) {
                emptyList()
            }
            if (ips.isNotEmpty()) return ips
        }
        return Dns.SYSTEM.lookup(hostname)
    }

    /** 只用这个 DNS 服务器查，查不到就返回空 —— 用来比较两个 DNS 的解析结果是否真的不同 */
    internal fun queryRaw(host: String): List<InetAddress> = query(host, servers.firstOrNull() ?: "")

    private fun query(host: String, server: String): List<InetAddress> {
        val id = (System.nanoTime() and 0xFFFF).toInt()
        val out = ByteArrayOutputStream()
        out.write(id shr 8)
        out.write(id and 0xFF)
        out.write(0x01)                 // flags: RD
        out.write(0x00)
        out.write(0); out.write(1)      // QDCOUNT = 1
        out.write(0); out.write(0)      // ANCOUNT
        out.write(0); out.write(0)      // NSCOUNT
        out.write(0); out.write(0)      // ARCOUNT
        for (label in host.split('.')) {
            if (label.isEmpty()) continue
            out.write(label.length)
            out.write(label.toByteArray(Charsets.US_ASCII))
        }
        out.write(0)                    // QNAME 结束
        out.write(0); out.write(1)      // QTYPE = A
        out.write(0); out.write(1)      // QCLASS = IN
        val data = out.toByteArray()

        val sock = DatagramSocket()
        try {
            sock.soTimeout = 4000
            sock.send(DatagramPacket(data, data.size, InetAddress.getByName(server), 53))
            val buf = ByteArray(1500)
            val resp = DatagramPacket(buf, buf.size)
            sock.receive(resp)
            return parse(buf, resp.length, host)
        } finally {
            try {
                sock.close()
            } catch (e: Exception) {
            }
        }
    }

    private fun parse(b: ByteArray, len: Int, host: String): List<InetAddress> {
        if (len < 12) return emptyList()
        val anCount = ((b[6].toInt() and 0xFF) shl 8) or (b[7].toInt() and 0xFF)
        var pos = skipName(b, 12)
        pos += 4                                  // qtype + qclass
        val out = ArrayList<InetAddress>(anCount)
        repeat(anCount) {
            if (pos + 10 > len) return out
            pos = skipName(b, pos)
            if (pos + 10 > len) return out
            val type = ((b[pos].toInt() and 0xFF) shl 8) or (b[pos + 1].toInt() and 0xFF)
            val rdLen = ((b[pos + 8].toInt() and 0xFF) shl 8) or (b[pos + 9].toInt() and 0xFF)
            val rdPos = pos + 10
            if (type == 1 && rdLen == 4 && rdPos + 4 <= len) {
                val ip = byteArrayOf(b[rdPos], b[rdPos + 1], b[rdPos + 2], b[rdPos + 3])
                // 带上 hostname：TLS 握手时仍然按域名走 SNI
                out.add(InetAddress.getByAddress(host, ip))
            }
            pos = rdPos + rdLen
        }
        return out
    }

    private fun skipName(b: ByteArray, start: Int): Int {
        var p = start
        while (p < b.size) {
            val c = b[p].toInt() and 0xFF
            if (c == 0) return p + 1
            if ((c and 0xC0) == 0xC0) return p + 2      // 压缩指针
            p += 1 + c
        }
        return p
    }
}
