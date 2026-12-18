package com.jerryzwj.videoplayer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** TV 版自己的一份持久化：采集源列表 + 上次用的源（重开 App 直接续上） */
class TvStore(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("vc_tv", Context.MODE_PRIVATE)

    var sources: List<Api.Source>
        get() {
            val raw = sp.getString("sources", "") ?: ""
            if (raw.isEmpty()) return emptyList()
            return try {
                val arr = JSONArray(raw)
                val out = ArrayList<Api.Source>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val url = o.optString("url").trim()
                    if (url.isNotEmpty()) out.add(Api.Source(o.optString("name").trim().ifEmpty { url }, url))
                }
                out
            } catch (e: Exception) {
                emptyList()
            }
        }
        set(value) {
            val arr = JSONArray()
            value.forEach { arr.put(JSONObject().put("name", it.name).put("url", it.url)) }
            sp.edit().putString("sources", arr.toString()).apply()
        }

    var currentUrl: String
        get() = sp.getString("cur_url", "") ?: ""
        set(v) {
            sp.edit().putString("cur_url", v).apply()
        }

    var currentName: String
        get() = sp.getString("cur_name", "") ?: ""
        set(v) {
            sp.edit().putString("cur_name", v).apply()
        }

    /** DNS 选择：system / ali / dnspod / 114 */
    var dnsMode: String
        get() = sp.getString("dns_mode", "system") ?: "system"
        set(v) {
            sp.edit().putString("dns_mode", v).apply()
        }

    /** 是不是用户在设置里手动选定的 DNS。手动选的才在重启后沿用，自动切换的每次重开都要重新检测 */
    var manualDns: Boolean
        get() = sp.getBoolean("dns_manual", false)
        set(v) {
            sp.edit().putBoolean("dns_manual", v).apply()
        }

    /** 界面模式：auto / tv / phone，见 UiMode */
    var uiMode: String
        get() = sp.getString("ui_mode", UiMode.AUTO) ?: UiMode.AUTO
        set(v) {
            sp.edit().putString("ui_mode", v).apply()
        }

    /** 主题：auto / light / dark，见 AppTheme */
    var themeMode: String
        get() = sp.getString("theme_mode", AppTheme.AUTO) ?: AppTheme.AUTO
        set(v) {
            sp.edit().putString("theme_mode", v).apply()
        }

    /** 播放倍速：0.5 ~ 3.0，按档位存，换集 / 重开 App 都沿用 */
    var playSpeed: Float
        get() = Playback.normalizeSpeed(sp.getFloat("play_speed", 1f))
        set(v) {
            sp.edit().putFloat("play_speed", Playback.normalizeSpeed(v)).apply()
        }

    /** 播放缓冲档位：normal / large / max，见 Playback */
    var bufferMode: String
        get() = sp.getString("buffer_mode", Playback.BUFFER_DEFAULT) ?: Playback.BUFFER_DEFAULT
        set(v) {
            sp.edit().putString("buffer_mode", if (v in Playback.BUFFER_MODES) v else Playback.BUFFER_DEFAULT)
                .apply()
        }

    /** 下载兜底：分片域名解析不到时，用其它几档 DNS 再试一次（不改手动选的 DNS） */
    var fallbackDns: Boolean
        get() = sp.getBoolean("dns_fallback", false)
        set(v) {
            sp.edit().putBoolean("dns_fallback", v).apply()
        }

    /** 分类表缓存（按源 URL 区分），接口抽风时用它兜底，不至于分类条整个消失 */
    fun catsCache(url: String): String =
        sp.getString("cats_${url.hashCode()}", "") ?: ""

    fun saveCatsCache(url: String, raw: String) {
        if (raw.isEmpty()) return
        sp.edit().putString("cats_${url.hashCode()}", raw).apply()
    }

    /** 首页第一页缓存：下次进同一个源先把界面填满，不空等网络 */
    fun homeCache(url: String): String =
        sp.getString("home_${url.hashCode()}", "") ?: ""

    fun saveHomeCache(url: String, raw: String) {
        if (raw.isEmpty()) return
        sp.edit().putString("home_${url.hashCode()}", raw).apply()
    }

    /**
     * 采集源测速结果：url → 毫秒，-1 表示连不上。没测过返回 0。
     * 存成一条 JSON 字符串，重启 App 还在，换源/退出页面都不会丢。
     */
    fun speed(url: String): Int {
        val raw = sp.getString("speed_map", "") ?: ""
        if (raw.isEmpty()) return 0
        return try {
            JSONObject(raw).optInt(url, 0)
        } catch (e: Exception) {
            0
        }
    }

    fun saveSpeed(url: String, ms: Int) {
        if (url.isEmpty()) return
        val o = try {
            val raw = sp.getString("speed_map", "") ?: ""
            if (raw.isEmpty()) JSONObject() else JSONObject(raw)
        } catch (e: Exception) {
            JSONObject()
        }
        try {
            o.put(url, ms)
        } catch (e: Exception) {
            return
        }
        sp.edit().putString("speed_map", o.toString()).apply()
    }

    /** 最近搜索关键词，最多 8 条，最新在前 */
    fun recentSearch(): List<String> {
        val raw = sp.getString("recent_kw", "") ?: ""
        if (raw.isEmpty()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim()
                if (s.isNotEmpty()) out.add(s)
            }
            out
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun addRecentSearch(kw: String) {
        val k = kw.trim()
        if (k.isEmpty()) return
        val list = recentSearch().toMutableList()
        list.removeAll { it == k }
        list.add(0, k)
        while (list.size > 8) list.removeAt(list.size - 1)
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        sp.edit().putString("recent_kw", arr.toString()).apply()
    }
}
