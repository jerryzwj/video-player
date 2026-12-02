package com.jerryzwj.videoplayer

import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 采集源测速。
 *
 * 只测一件事：**这条源现在还能不能列出分类**。请求的是 `ac=list`——正是 App 打开首页时
 * 用来填充分类条的那个接口，拿到 200 之后还会把 JSON 解开看一眼：
 * 有 `class`（或有的源直接给 `list`）才算可用，光能连上但接口报错/空表的一律不算。
 *
 * 显示的毫秒数是「发出请求到收到第一块数据」的时间，也就是用户切到这条源后真正要等的那一下，不是带宽。
 * 超时给得很短（5 秒）：测速的意义是让人判断这条源还能不能用，等 40 秒早就没耐心了。
 * 结果不在这里存，交给 [TvStore] 落盘，重启 App 还在。
 */
object SpeedTest {

    /** 连不上 / 返回非 200 / 超时 */
    const val FAILED = -1

    /** 能连上，但拿不到分类（接口报错、空表、返回的不是 JSON） */
    const val NO_CATS = -2

    /** 还没测过 */
    const val UNKNOWN = 0

    private const val TIMEOUT = 5L

    /** 分类表再大也就几十 KB，读满这个量就停，防止某个源回一整部片库把测速拖住 */
    private const val MAX_BODY = 512 * 1024

    /** 正在跑的源，同一条不重复发请求 */
    private val running = ConcurrentHashMap<String, Long>()

    fun isRunning(url: String): Boolean = running.containsKey(url)

    /**
     * 一次测一批源（顶部「测速」按钮用）。
     *
     * 最多 3 条同时跑：10 多条一起发会把本机带宽和运营商连接数都占满，测出来的数字反而不准。
     * 每条开始、结束都回调一次，调用方自己切主线程刷新界面。
     * [onAllDone] 的第二个参数是「不可用」条数（连不上 + 拿不到分类）。
     */
    fun testBatch(
        urls: List<String>,
        onRunning: (String) -> Unit,
        onOne: (String, Int) -> Unit,
        onAllDone: (total: Int, unusable: Int) -> Unit
    ) {
        val list = urls.filter { it.isNotEmpty() && !isRunning(it) }
        if (list.isEmpty()) {
            onAllDone(0, 0)
            return
        }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(minOf(3, list.size))
        val left = java.util.concurrent.atomic.AtomicInteger(list.size)
        val unusable = java.util.concurrent.atomic.AtomicInteger(0)
        list.forEach { url ->
            // 先在主线程占位，界面立刻能显示「测速中」，也挡住重复点击
            running[url] = System.currentTimeMillis()
            pool.execute {
                onRunning(url)
                val ms = try {
                    probe(url)
                } catch (e: Exception) {
                    FAILED
                }
                running.remove(url)
                if (ms < UNKNOWN) unusable.incrementAndGet()
                onOne(url, ms)
                if (left.decrementAndGet() == 0) {
                    pool.shutdown()
                    onAllDone(list.size, unusable.get())
                }
            }
        }
    }

    /**
     * 打 `ac=list`：计时到第一块数据，再把整段读完看有没有分类。
     * 返回可用时的毫秒数，或 [NO_CATS] / [FAILED]。
     */
    fun probe(url: String): Int {
        val client = Http.okHttp.newBuilder()
            .connectTimeout(TIMEOUT, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT, TimeUnit.SECONDS)
            .callTimeout(TIMEOUT * 2, TimeUnit.SECONDS)
            // 测速就是要看这一次到底通不通，不要让 OkHttp 偷偷重发把延迟好看成假的
            .retryOnConnectionFailure(false)
            .build()
        val req = try {
            Request.Builder()
                .url(Api.buildUrl(url, "ac=list"))
                .header("User-Agent", Http.UA)
                .header("Accept", "*/*")
                .build()
        } catch (e: Exception) {
            return FAILED
        }
        val t0 = System.currentTimeMillis()
        return try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return FAILED
                val body = resp.body ?: return FAILED
                // 收字节再统一解码：边读边按块解码会把中文分类名切断，JSON 就解析不动了
                val raw = ByteArrayOutputStream(8192)
                var ttfb = -1L
                body.byteStream().use { input ->
                    val chunk = ByteArray(4096)
                    var total = 0
                    while (total < MAX_BODY) {
                        val n = input.read(chunk)
                        if (n <= 0) break
                        if (ttfb < 0) ttfb = System.currentTimeMillis() - t0
                        raw.write(chunk, 0, n)
                        total += n
                    }
                }
                if (ttfb < 0) return FAILED
                val ms = if (ttfb <= 0) 1 else ttfb.toInt()
                if (hasCats(raw.toString("UTF-8"))) ms else NO_CATS
            }
        } catch (e: Exception) {
            FAILED
        }
    }

    /**
     * 返回的到底是不是一份能用的分类表。
     * 认 `class` 数组（标准苹果 CMS 格式），也容忍少数源在 ac=list 下直接给 `list`；
     * 空表、`code` 报错（比如禁搜的 1002）、HTML 错误页都算拿不到分类。
     */
    internal fun hasCats(text: String): Boolean {
        val body = text.trim()
        if (body.isEmpty() || !body.startsWith("{")) return false
        val o = try {
            JSONObject(body)
        } catch (e: Exception) {
            return false
        }
        val cls = o.optJSONArray("class")
        if (cls != null && cls.length() > 0) return true
        val list = o.optJSONArray("list")
        return list != null && list.length() > 0
    }

    /** 结果区显示什么：没测过是一个破折号，测着写「测速中」，失败/无分类照实说 */
    fun label(ms: Int): String = when (ms) {
        FAILED -> "失败"
        NO_CATS -> "无分类"
        UNKNOWN -> "—"
        else -> "$ms ms"
    }

    /**
     * 排序用的键：可用的按毫秒从小到大排前面；「无分类」「失败」「没测过」依次垫底。
     * 这样测完一遍直接把快的挪到顶上，不用自己一行行比数字。
     */
    fun orderKey(ms: Int): Int = when {
        ms > UNKNOWN -> ms
        ms == NO_CATS -> 100_000
        ms == FAILED -> 100_001
        else -> 100_002
    }

    /**
     * 结果配色分档：越快越绿，超过 300ms 转橙，超过 800ms 或连不上直接红；
     * 「无分类」用橙——能连上但用不了，跟彻底连不上要分开看。
     * 用 ARGB 而不是资源 id，方便单测直接比数值。
     */
    fun colorOf(ms: Int): Long = when {
        ms == FAILED -> 0xFFFF5A5F
        ms == NO_CATS -> 0xFFFFB020
        ms <= UNKNOWN -> 0xFFE8EDF2
        ms <= 300 -> 0xFF34C759
        ms <= 800 -> 0xFFFFB020
        else -> 0xFFFF5A5F
    }
}
