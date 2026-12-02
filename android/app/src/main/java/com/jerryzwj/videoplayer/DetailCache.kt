package com.jerryzwj.videoplayer

/**
 * 列表页已经把播放地址解析好了（ac=detail 一次就带回了 vod_play_url），
 * 进选集页直接从这里取，不用再请求一次接口。内存缓存，进程结束就没了。
 */
object DetailCache {
    private val map = HashMap<String, List<Api.Line>>()

    fun put(id: String, lines: List<Api.Line>) {
        if (id.isEmpty() || lines.isEmpty()) return
        if (map.size > 300) map.clear()
        map[id] = lines
    }

    fun get(id: String): List<Api.Line>? = map[id]
}
