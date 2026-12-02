package com.jerryzwj.videoplayer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 播放历史的一条：点它直接续播，不重新解析（m3u8 直链一般一段时间内有效） */
data class HistoryItem(
    val name: String,
    val ep: String,
    val url: String,
    val api: String,
    val ids: String,
    val pic: String,
    val time: Long,
    /** 上次看到哪儿（毫秒）与总时长，0 表示没有记录 */
    val posMs: Long = 0L,
    val durMs: Long = 0L
)

/** 收藏是一部剧，点它进选集页重新解析线路 */
data class FavItem(
    val id: String,
    val name: String,
    val pic: String,
    val api: String
)

/**
 * 播放历史和收藏，都只存本机（SharedPreferences），没有远程同步。
 * 历史保留最近 60 条，收藏最多 200 部。
 */
class Shelf(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("vc_tv_shelf", Context.MODE_PRIVATE)

    fun history(): List<HistoryItem> {
        val raw = sp.getString("history", "") ?: ""
        if (raw.isEmpty()) return emptyList()
        val out = try {
            val arr = JSONArray(raw)
            val list = ArrayList<HistoryItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val url = o.optString("url").trim()
                if (url.isEmpty()) continue
                list.add(
                    HistoryItem(
                        name = o.optString("name"),
                        ep = o.optString("ep"),
                        url = url,
                        api = o.optString("api"),
                        ids = o.optString("ids"),
                        pic = o.optString("pic"),
                        time = o.optLong("time", 0L),
                        posMs = o.optLong("pos", 0L),
                        durMs = o.optLong("dur", 0L)
                    )
                )
            }
            list
        } catch (e: Exception) {
            emptyList<HistoryItem>()
        }
        // 老数据里同一部剧每集各有一条，读的时候先合并：只留最近看的那一集
        val merged = ArrayList<HistoryItem>(out.size)
        val seen = HashMap<String, Int>()
        for (h in out) {
            val key = if (h.ids.isNotEmpty()) "i:" + h.api + "|" + h.ids else "u:" + h.url
            val at = seen[key]
            if (at == null) {
                seen[key] = merged.size
                merged.add(h)
            } else if (h.time > merged[at].time) {
                merged[at] = h
            }
        }
        merged.sortByDescending { it.time }
        return merged
    }

    /** 同一部剧只留一条历史：换集也算同一部，顶掉旧的那条 */
    private fun sameDrama(a: HistoryItem, b: HistoryItem): Boolean =
        if (a.ids.isNotEmpty() && b.ids.isNotEmpty()) {
            a.api == b.api && a.ids == b.ids
        } else {
            a.url == b.url
        }

    fun addHistory(item: HistoryItem) {
        if (item.url.isEmpty()) return
        val list = history().toMutableList()
        list.removeAll { sameDrama(it, item) }
        list.add(0, item)
        while (list.size > 60) list.removeAt(list.size - 1)
        writeHistory(list)
    }

    /**
     * 记播放进度：一部剧只有一条记录，换集播时把这条的集名/直链一起更新，
     * 并把最近看的这部剧提到最前。每 5 秒存一次，再进来直接续播。
     */
    fun saveProgress(ids: String, ep: String, epUrl: String, posMs: Long, durMs: Long) {
        if (ids.isEmpty() && ep.isEmpty()) return
        val list = history().toMutableList()
        val i = if (ids.isNotEmpty()) {
            list.indexOfFirst { it.ids == ids }
        } else {
            list.indexOfFirst { it.url == epUrl }
        }
        if (i < 0) return
        val old = list.removeAt(i)
        list.add(
            0,
            old.copy(
                ep = ep.ifEmpty { old.ep },
                url = epUrl.ifEmpty { old.url },
                posMs = posMs,
                durMs = durMs,
                time = System.currentTimeMillis()
            )
        )
        writeHistory(list)
    }

    /** 上一集的进度：没有就是 0 */
    fun progressOf(ids: String, ep: String): Long {
        val it0 = history().firstOrNull { it.ids == ids && it.ep == ep } ?: return 0L
        // 快看完了就从头开始，别卡在最后几秒；看了一点才续播
        if (it0.posMs <= 5000L) return 0L
        if (it0.durMs > 3000L && it0.posMs > it0.durMs - 5000L) return 0L
        return it0.posMs
    }

    private fun writeHistory(list: List<HistoryItem>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject()
                    .put("name", it.name)
                    .put("ep", it.ep)
                    .put("url", it.url)
                    .put("api", it.api)
                    .put("ids", it.ids)
                    .put("pic", it.pic)
                    .put("time", it.time)
                    .put("pos", it.posMs)
                    .put("dur", it.durMs)
            )
        }
        sp.edit().putString("history", arr.toString()).apply()
    }

    fun clearHistory() {
        sp.edit().putString("history", "").apply()
    }

    fun favs(): List<FavItem> {
        val raw = sp.getString("fav", "") ?: ""
        if (raw.isEmpty()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<FavItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id").trim()
                if (id.isEmpty()) continue
                out.add(FavItem(id, o.optString("name"), o.optString("pic"), o.optString("api")))
            }
            out
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun isFav(id: String): Boolean = id.isNotEmpty() && favs().any { it.id == id }

    /** 收藏 / 取消收藏，返回切换后的状态：true = 已收藏 */
    fun toggleFav(item: FavItem): Boolean {
        val list = favs().toMutableList()
        val had = list.any { it.id == item.id }
        if (had) {
            list.removeAll { it.id == item.id }
        } else {
            list.add(0, item)
            while (list.size > 200) list.removeAt(list.size - 1)
        }
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("name", it.name)
                    .put("pic", it.pic)
                    .put("api", it.api)
            )
        }
        sp.edit().putString("fav", arr.toString()).apply()
        return !had
    }

    fun clearFavs() {
        sp.edit().putString("fav", "").apply()
    }
}
