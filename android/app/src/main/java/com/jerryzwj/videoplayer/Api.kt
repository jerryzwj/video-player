package com.jerryzwj.videoplayer

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * 采集接口（苹果 CMS 风格）。
 *
 * 两个实测结论决定了这里的写法：
 *  1. `ac=list` 的 list 里 vod_pic 恒为 null（封面只有 `ac=detail` 才带），
 *     所以列表改走 `ac=detail&pg=N`，一次就能拿到封面 + 播放地址。
 *  2. `ac=detail` 的响应里没有 class，分类表只能另外用 `ac=list` 拿一次。
 */
object Api {

    /**
     * 解析集合清单（用户粘贴的 GitHub JSON）：只认 https、按 url 去重、至少要有一条才算数。
     * 本应用不内置任何采集源，所有源都由用户自行添加。
     */
    fun parseSources(body: String): List<Source> {
        if (body.isBlank()) return emptyList()
        val arr = try {
            JSONObject(body).optJSONArray("sources")
        } catch (e: Exception) {
            null
        } ?: return emptyList()
        val out = ArrayList<Source>(arr.length())
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = str(o, "url").trim()
            if (!url.startsWith("https://")) continue
            if (!seen.add(url)) continue
            out.add(Source(str(o, "name").trim().ifEmpty { url }, url))
        }
        return out
    }


    data class Source(val name: String, val url: String)
    data class Cat(val id: String, val pid: String, val name: String)
    data class Drama(
        val id: String,
        val name: String,
        val pic: String,
        val remarks: String,
        val lines: List<Line> = emptyList()
    )
    data class ListResult(
        val items: List<Drama>,
        val page: Int,
        val pageCount: Int,
        val total: Int
    )

    data class Episode(val name: String, val url: String)
    data class Line(val name: String, val episodes: List<Episode>)

    /** 详情：线路之外，把简介、上映信息、主演一起带回来（豪华资源的 ac=detail 都给） */
    data class DetailResult(
        val lines: List<Line>,
        val intro: String = "",
        val meta: String = "",
        val actors: String = ""
    )

    fun buildUrl(api: String, query: String): String =
        api + (if (api.contains('?')) "&" else "?") + query

    /**
     * 首页列表缓存：只存第 1 页的裸数据（标题 / 封面 / 备注），够先把界面填满。
     * 存的是 JSON 字符串，落在 SharedPreferences 里，进程重启也还在。
     */
    fun dumpList(res: ListResult): String {
        val arr = JSONArray()
        for (d in res.items.take(40)) {
            arr.put(
                JSONObject()
                    .put("id", d.id)
                    .put("name", d.name)
                    .put("pic", d.pic)
                    .put("remarks", d.remarks)
            )
        }
        return JSONObject()
            .put("page", res.page)
            .put("pageCount", res.pageCount)
            .put("total", res.total)
            .put("list", arr)
            .toString()
    }

    /** 读回 [dumpList] 存下的首页缓存；坏数据一律当没有 */
    fun parseCachedList(raw: String): ListResult? {
        if (raw.isBlank()) return null
        return try {
            val o = JSONObject(raw)
            val arr = o.optJSONArray("list") ?: return null
            val out = ArrayList<Drama>(arr.length())
            for (i in 0 until arr.length()) {
                val d = arr.optJSONObject(i) ?: continue
                val name = str(d, "name")
                if (name.isEmpty()) continue
                out.add(
                    Drama(
                        id = str(d, "id"),
                        name = name,
                        pic = str(d, "pic"),
                        remarks = str(d, "remarks")
                    )
                )
            }
            if (out.isEmpty()) return null
            ListResult(out, o.optInt("page", 1), o.optInt("pageCount", 1), o.optInt("total", 0))
        } catch (e: Exception) {
            null
        }
    }

    /** JSON 里的 null 会被 optString 读成 "null"，统一按空字符串处理 */
    private fun str(o: JSONObject, key: String): String = when (val v = o.opt(key)) {
        null, JSONObject.NULL -> ""
        else -> v.toString().trim()
    }

    /**
     * 搜索相关性兜底判断。
     *
     * 不少采集源服务端搜索很宽松：要么按单个字 LIKE（搜"万妖图录传"返回所有带"万"字的片），
     * 要么干脆忽略关键词回首页列表。这里在本地再按标题校一遍：归一化后互相包含才算命中，
     * 把服务端宽松带回的无关条目滤掉。关键词或标题为空时不拦截（交由列表本身展示）。
     */
    fun matchesKeyword(name: String, kw: String): Boolean {
        val n = normalize(name)
        val k = normalize(kw)
        if (n.isEmpty() || k.isEmpty()) return true
        if (n.contains(k)) return true
        // 短标题（别名 / 简称）被完整关键词包含也保留，避免漏片；单字标题不参与反向包含
        return k.contains(n) && n.length >= 2
    }

    /** 归一化：小写、去掉所有空白与标点（含中文标点），便于做包含比较 */
    private fun normalize(s: String): String =
        s.lowercase().replace(Regex("[\\s\\p{P}\\p{S}]+"), "")

    /**
     * 服务端返回了条目，但本地关键词过滤后一条都没命中 → 关键词被源站忽略（接口不支持检索，
     * 只是把首页列表又回了一遍）。这种情况不再往后翻页，直接提示该站点不支持搜索。
     */
    fun searchIgnoredByServer(rawSize: Int, matchedSize: Int): Boolean =
        rawSize > 0 && matchedSize == 0

    /** 图片防盗链常要 Referer，用采集接口的站点根 */
    fun baseOf(api: String): String = try {
        val u = java.net.URL(api)
        "${u.protocol}://${u.host}/"
    } catch (e: Exception) {
        ""
    }

    fun absolute(url: String, api: String): String = when {
        url.isEmpty() -> ""
        url.startsWith("http://") || url.startsWith("https://") -> url
        url.startsWith("//") -> "https:$url"
        else -> baseOf(api).trimEnd('/') + "/" + url.trimStart('/')
    }

    /** 分类表：只有 ac=list 的响应里带 class，每个源取一次就够 */
    fun cats(api: String): List<Cat> = parseCats(catsRaw(api))

    /** 分类表的原始 JSON（本地缓存用），取不到返回空串 */
    fun catsRaw(api: String): String {
        val o = JSONObject(Net.text(buildUrl(api, "ac=list&pg=1")))
        return o.optJSONArray("class")?.toString().orEmpty()
    }

    /** 把缓存下来的 class JSON 解析回分类表 */
    fun parseCats(raw: String): List<Cat> {
        if (raw.isEmpty()) return emptyList()
        val arr = try {
            JSONArray(raw)
        } catch (e: Exception) {
            return emptyList()
        }
        val out = ArrayList<Cat>(arr.length())
        for (i in 0 until arr.length()) {
            val c = arr.optJSONObject(i) ?: continue
            val id = str(c, "type_id").ifEmpty { str(c, "id") }
            val name = str(c, "type_name").ifEmpty { str(c, "name") }
            if (id.isNotEmpty() && name.isNotEmpty()) out.add(Cat(id, str(c, "type_pid"), name))
        }
        return out
    }

    /** 列表走 ac=detail 分页：带封面、带播放地址 */
    fun list(api: String, pg: Int, tid: String, keyword: String): ListResult {
        var q = "ac=detail&pg=$pg"
        if (tid.isNotEmpty()) q += "&t=" + URLEncoder.encode(tid, "UTF-8")
        if (keyword.isNotEmpty()) q += "&wd=" + URLEncoder.encode(keyword, "UTF-8")
        val o = JSONObject(Net.text(buildUrl(api, q)))
        val code = o.optInt("code", 1)
        val arr = o.optJSONArray("list")
        // 有的源会直接回一句密码错误 / 禁搜（比如 code 1002），别静悄悄显示成「没有内容」
        if (arr == null && code != 1) {
            throw IllegalStateException(friendlyError(str(o, "msg"), code))
        }
        val items = ArrayList<Drama>(arr?.length() ?: 0)
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val v = arr.optJSONObject(i) ?: continue
                val id = str(v, "vod_id")
                if (id.isEmpty()) continue
                items.add(
                    Drama(
                        id = id,
                        name = str(v, "vod_name"),
                        pic = absolute(str(v, "vod_pic"), api),
                        remarks = str(v, "vod_remarks"),
                        lines = playableLines(str(v, "vod_play_from"), str(v, "vod_play_url"))
                    )
                )
            }
        }
        return ListResult(
            items = items,
            page = o.optInt("page", pg),
            pageCount = maxOf(1, o.optInt("pagecount", 1)),
            total = o.optInt("total", items.size)
        )
    }

    fun detail(api: String, ids: String): DetailResult {
        val body = Net.text(buildUrl(api, "ac=detail&ids=" + URLEncoder.encode(ids, "UTF-8")))
        val o = JSONObject(body)
        val arr = o.optJSONArray("list")
        if (arr == null) {
            val code = o.optInt("code", 1)
            if (code != 1) throw IllegalStateException(friendlyError(str(o, "msg"), code))
            return DetailResult(emptyList())
        }
        val v = arr.optJSONObject(0) ?: return DetailResult(emptyList())
        return DetailResult(
            lines = playableLines(str(v, "vod_play_from"), str(v, "vod_play_url")),
            intro = cleanText(str(v, "vod_content").ifEmpty { str(v, "vod_blurb") }),
            meta = metaOf(v),
            actors = cleanText(str(v, "vod_actor")).replace(",", "、")
        )
    }

    /** 简介里常带 HTML 标签和 &nbsp; / 换行，铺到界面前统一清一遍 */
    fun cleanText(s: String): String = s
        .replace(Regex("<[^>]*>"), " ")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#039;", "'")
        .replace(Regex("\\s+"), " ")
        .trim()

    /** 接口回的业务错误统一过一道：禁搜这类有固定说法的就翻译成人话，其它原样透出 */
    fun friendlyError(msg: String, code: Int): String {
        val m = cleanText(msg)
        val noSearch = m.contains("forbids keyword search", true) ||
            m.contains("禁止搜索", true) ||
            m.contains("不支持搜索", true)
        return when {
            noSearch -> "这个采集源不支持关键词搜索，换个采集源再搜"
            m.isNotEmpty() -> m
            else -> "采集源返回错误码 $code"
        }
    }

    /** 「2026 · 韩国 · 韩语 · 评分 8.0 · 第39集」这样的一行信息，缺哪个就跳过 */
    private fun metaOf(v: JSONObject): String {
        val bits = ArrayList<String>(5)
        val year = str(v, "vod_year")
        if (year.isNotEmpty()) bits.add(year)
        val area = str(v, "vod_area")
        if (area.isNotEmpty()) bits.add(area)
        val lang = str(v, "vod_lang")
        if (lang.isNotEmpty()) bits.add(lang)
        val score = str(v, "vod_score")
        if (score.isNotEmpty() && score != "0" && score != "0.0") bits.add("评分 $score")
        val remarks = str(v, "vod_remarks")
        if (remarks.isNotEmpty()) bits.add(remarks)
        return bits.joinToString(" · ")
    }

    /** 解析线路，并丢掉「一集都播不了」的线路（有的源第一条线路给的是网页分享页） */
    fun playableLines(from: String, playUrl: String): List<Line> =
        parseLines(from, playUrl).filter { playableOf(it).isNotEmpty() }

    /** vod_play_from 用 $$$ 分线路；vod_play_url 同样 $$$ 分线路，线路内 # 分集，集内 名称$链接 */
    fun parseLines(from: String, playUrl: String): List<Line> {
        if (playUrl.isBlank()) return emptyList()
        val froms = from.split("$$$")
        val parts = playUrl.split("$$$")
        val lines = ArrayList<Line>()
        for ((i, part) in parts.withIndex()) {
            val eps = parseEpisodes(part)
            if (eps.isEmpty()) continue
            val name = froms.getOrNull(i)?.trim().orEmpty().ifEmpty { "线路${i + 1}" }
            lines.add(Line(name, eps))
        }
        return lines
    }

    fun parseEpisodes(raw: String): List<Episode> {
        val out = ArrayList<Episode>()
        var n = 0
        for (segRaw in raw.split("#")) {
            val seg = segRaw.trim()
            if (seg.isEmpty()) continue
            n++
            val idx = seg.lastIndexOf('$')
            if (idx > 0 && idx < seg.length - 1) {
                val epName = seg.substring(0, idx).trim().ifEmpty { "第${n}集" }
                out.add(Episode(epName, seg.substring(idx + 1).trim()))
            } else {
                out.add(Episode("第${n}集", seg))
            }
        }
        return out
    }

    /**
     * 挑出真正能播的链接。优先级 m3u8 > mp4 > 其他媒体扩展名。
     * 不能把所有 http 链接都算可播——有的源第一条线路给的是网页分享页（.../share/xxx），
     * 点进去只会打不开，所以兜底只认明确的媒体扩展名。
     */
    fun playableOf(line: Line): List<Episode> {
        val m3u8 = line.episodes.filter { it.url.contains(".m3u8", true) }
        if (m3u8.isNotEmpty()) return m3u8
        val mp4 = line.episodes.filter { it.url.contains(".mp4", true) }
        if (mp4.isNotEmpty()) return mp4
        return line.episodes.filter { isMediaUrl(it.url) }
    }

    private val MEDIA_EXTS = listOf(".ts", ".flv", ".mkv", ".mov", ".mpd", ".m4s", ".avi", ".wmv")

    fun isMediaUrl(url: String): Boolean {
        if (!url.startsWith("http", true)) return false
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return MEDIA_EXTS.any { path.endsWith(it) }
    }
}
