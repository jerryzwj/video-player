package com.jerryzwj.videoplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 更新清单解析：字段容错、镜像地址收集 */
class UpdateParseTest {

    @Test
    fun readsAllFields() {
        val txt = """
            {
              "versionCode": 3,
              "versionName": "1.0.2",
              "apkUrl": "https://github.com/jerryzwj/video-player/releases/download/tv-v1.0.2/app.apk",
              "apkUrlMirror": "https://cdn.jsdelivr.net/gh/jerryzwj/video-player@main/apk/app.apk",
              "size": 4342874,
              "md5": "abc123",
              "notes": "修了分类"
            }
        """.trimIndent()
        val info = Update.parse(txt)!!
        assertEquals(3, info.versionCode)
        assertEquals("1.0.2", info.versionName)
        assertEquals(2, info.apkUrls.size)
        assertTrue(info.apkUrls[0].startsWith("https://github.com"))
        assertEquals(4342874L, info.size)
        assertEquals("abc123", info.md5)
        assertEquals("修了分类", info.notes)
    }

    @Test
    fun collectsMirrorsArray() {
        val txt = """
            {"versionCode": 2, "versionName": "1.0.1", "apkUrl": "https://a/1.apk",
             "mirrors": ["https://b/1.apk", "https://c/1.apk", "https://a/1.apk"]}
        """.trimIndent()
        val info = Update.parse(txt)!!
        assertEquals(3, info.apkUrls.size)     // 重复的镜像去掉
    }

    @Test
    fun rejectsManifestWithoutVersionCode() {
        assertNull(Update.parse("""{"versionName":"1.0.1","apkUrl":"https://a/1.apk"}"""))
    }

    @Test
    fun rejectsManifestWithoutApkUrl() {
        assertNull(Update.parse("""{"versionCode":2}"""))
    }

    @Test
    fun jsonNullIsNotTheWordNull() {
        // org.json 会把 null 读成 "null"，不能让这个字符串进版本号或地址
        val txt = """{"versionCode":2,"versionName":null,"apkUrl":"https://a/1.apk","notes":null}"""
        val info = Update.parse(txt)!!
        assertEquals("2", info.versionName)
        assertEquals("", info.notes)
    }

    @Test
    fun garbageReturnsNull() {
        assertNull(Update.parse("<html>404</html>"))
        assertNull(Update.parse(""))
    }

    // ===== 多地址择优：jsDelivr 缓存旧值时不能挡住真实新版本 =====

    private fun info(code: Int, name: String = "1.0.$code") = Update.Info(
        versionCode = code,
        versionName = name,
        apkUrls = listOf("https://a/$code.apk"),
        size = 0L,
        md5 = "",
        notes = ""
    )

    @Test
    fun pickPrefersNewerThanCurrent() {
        // 前两地址是缓存的旧值（等于本机），第三地址才是真新版
        val list = listOf(info(3), info(3), info(4))
        assertEquals(4, Update.pick(list, 3)!!.versionCode)
    }

    @Test
    fun pickTakesHighestWhenSeveralNewer() {
        val list = listOf(info(5), info(7), info(6))
        assertEquals(7, Update.pick(list, 3)!!.versionCode)
    }

    @Test
    fun pickReturnsCurrentWhenNothingNewer() {
        // 没有任何比本机新的，返回最大的一份，调用方据此提示「已是最新」
        val list = listOf(info(3), info(2))
        assertEquals(3, Update.pick(list, 3)!!.versionCode)
    }

    @Test
    fun pickHandlesEmpty() {
        assertNull(Update.pick(emptyList(), 3))
    }
}
