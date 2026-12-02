package com.jerryzwj.videoplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 播放地址解析是这套逻辑最容易出错的地方，拿真实样本钉住 */
class ApiParseTest {

    @Test
    fun multiEpisodeWithNames() {
        val raw = "第01集\$https://a.com/1.m3u8#第02集\$https://a.com/2.m3u8"
        val eps = Api.parseEpisodes(raw)
        assertEquals(2, eps.size)
        assertEquals("第01集", eps[0].name)
        assertEquals("https://a.com/1.m3u8", eps[0].url)
        assertEquals("第02集", eps[1].name)
        assertEquals("https://a.com/2.m3u8", eps[1].url)
    }

    @Test
    fun urlOnlySegments() {
        val eps = Api.parseEpisodes("https://a.com/1.m3u8#https://a.com/2.m3u8")
        assertEquals(2, eps.size)
        assertEquals("第1集", eps[0].name)
        assertEquals("第2集", eps[1].name)
        assertEquals("https://a.com/2.m3u8", eps[1].url)
    }

    @Test
    fun twoLinesLikeFFZY() {
        // 真实样本：feifan 线路给的是网页分享页，ffm3u8 线路才是 m3u8 直链
        val from = "feifan\$\$\$ffm3u8"
        val url = "HD中字\$https://x.com/share/abc\$\$\$HD中字\$https://x.com/20261114/45609_abc/index.m3u8"
        val lines = Api.parseLines(from, url)
        assertEquals(2, lines.size)
        assertEquals("feifan", lines[0].name)
        assertEquals("ffm3u8", lines[1].name)
        assertEquals(1, lines[1].episodes.size)
        assertEquals(0, Api.playableOf(lines[0]).size)
        assertEquals(1, Api.playableOf(lines[1]).size)
    }

    @Test
    fun lineNameFallsBackWhenFromEmpty() {
        val lines = Api.parseLines("", "第1集\$https://a.com/1.m3u8")
        assertEquals(1, lines.size)
        assertEquals("线路1", lines[0].name)
    }

    @Test
    fun emptyInputs() {
        assertEquals(0, Api.parseEpisodes("").size)
        assertEquals(0, Api.parseEpisodes("   ").size)
        assertEquals(0, Api.parseLines("", "").size)
    }

    @Test
    fun buildUrlKeepsExistingQuery() {
        assertEquals("https://a.com/vod?ac=list&pg=1", Api.buildUrl("https://a.com/vod", "ac=list&pg=1"))
        assertEquals("https://a.com/vod?a=1&ac=list", Api.buildUrl("https://a.com/vod?a=1", "ac=list"))
    }

    @Test
    fun playablePrefersM3u8() {
        val line = Api.Line(
            "x",
            listOf(
                Api.Episode("1", "https://a.com/1.mp4"),
                Api.Episode("2", "https://a.com/2.m3u8")
            )
        )
        val out = Api.playableOf(line)
        assertEquals(1, out.size)
        assertTrue(out[0].url.endsWith(".m3u8"))
    }

    @Test
    fun parseSourcesFiltersAndDedups() {
        val body = "{\"sources\":[" +
            "{\"name\":\"A\",\"url\":\"https://a.example/api.php/provide/vod\"}," +
            "{\"name\":\"A2\",\"url\":\"https://a.example/api.php/provide/vod\"}," +
            "{\"name\":\"B\",\"url\":\"http://b.example/api.php/provide/vod\"}," +
            "{\"url\":\"https://c.example/api.php/provide/vod\"}," +
            "{\"name\":\"\",\"url\":\"  \"}]}"
        val list = Api.parseSources(body)
        // 明文 http 丢掉、重复 url 去掉，没名字就用 url 顶上
        assertEquals(2, list.size)
        assertEquals("A", list[0].name)
        assertEquals("https://c.example/api.php/provide/vod", list[1].name)
        // 清单被改坏或改空时一律判空
        assertEquals(0, Api.parseSources("{oops").size)
        assertEquals(0, Api.parseSources("").size)
        assertEquals(0, Api.parseSources("{\"sources\":[]}").size)
    }

    @Test
    fun friendlyErrorExplainsNoSearch() {
        // 自建源把关键词搜索关了，接口回 code 1002，界面得说人话
        assertEquals(
            "这个采集源不支持关键词搜索，换个采集源再搜",
            Api.friendlyError("Current API forbids keyword search.", 1002)
        )
        assertEquals("采集源返回错误码 1002", Api.friendlyError("", 1002))
        assertEquals("接口已过期", Api.friendlyError("接口已过期", 1001))
    }

    @Test
    fun cleanTextStripsHtmlAndSpaces() {
        // 简介里常带 <p> 和 &nbsp;，铺到界面前要清干净
        assertEquals("剧情简介 一段话", Api.cleanText("<p>剧情简介&nbsp;一段话</p>"))
        assertEquals("A & B", Api.cleanText("A &amp; B"))
        assertEquals("", Api.cleanText("   "))
        assertEquals("第一行 第二行", Api.cleanText("第一行\n\n第二行"))
    }

    @Test
    fun homeCacheRoundTrip() {
        val src = Api.ListResult(
            listOf(
                Api.Drama("1", "醉宿迷情", "https://a.com/1.jpg", "更新至41集"),
                Api.Drama("2", "年轻的心", "https://a.com/2.jpg", "HD中字")
            ),
            1, 3, 42
        )
        val back = Api.parseCachedList(Api.dumpList(src))!!
        assertEquals(2, back.items.size)
        assertEquals("醉宿迷情", back.items[0].name)
        assertEquals("https://a.com/2.jpg", back.items[1].pic)
        assertEquals(3, back.pageCount)
    }

    @Test
    fun homeCacheRejectsGarbage() {
        assertNull(Api.parseCachedList(""))
        assertNull(Api.parseCachedList("not json"))
        assertNull(Api.parseCachedList("{}"))
        // 全是没有片名的空条目：等同于没有缓存，别拿它去填界面
        assertNull(Api.parseCachedList("""{"list":[{"id":"1","name":""}]}"""))
    }

    @Test
    fun matchesKeywordFiltersLooseServerResults() {
        // 标题完整包含关键词，命中
        assertTrue(Api.matchesKeyword("万妖图录传", "万妖图录传"))
        assertTrue(Api.matchesKeyword("《万妖图录传》第一季", "万妖图录传"))
        // 去空格、标点、大小写后再比
        assertTrue(Api.matchesKeyword(" 万 妖 图录传 ", "万妖图录传"))
        assertTrue(Api.matchesKeyword("Heroes·X", "heroes x"))
        // 服务端按单字宽松带回的无关条目，滤掉
        assertFalse(Api.matchesKeyword("万字2007", "万妖图录传"))
        assertFalse(Api.matchesKeyword("万人求极品女神", "万妖图录传"))
        // 短别名（≥2 字）被完整关键词包含也保留；单字标题不参与反向包含
        assertTrue(Api.matchesKeyword("万妖", "万妖图录传"))
        assertFalse(Api.matchesKeyword("万", "万妖图录传"))
        // 关键词为空时不拦截
        assertTrue(Api.matchesKeyword("任意片名", ""))
    }

    @Test
    fun searchIgnoredByServerDetectsLooseServer() {
        // 回了 20 条却一条都不命中：关键词被源站忽略，判不支持搜索
        assertTrue(Api.searchIgnoredByServer(20, 0))
        // 服务端本来就空：属于库里没这片，不是忽略搜索
        assertFalse(Api.searchIgnoredByServer(0, 0))
        // 有命中：正常结果
        assertFalse(Api.searchIgnoredByServer(20, 3))
    }
}
