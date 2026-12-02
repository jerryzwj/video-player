package com.jerryzwj.videoplayer

import org.json.JSONObject

/**
 * 更新清单。放在公共仓库 https://github.com/jerryzwj/video-player
 * 根目录 version.json，App 只读这个文件判断要不要更新，APK 放在 Release 里。
 *
 * 清单会先走 jsDelivr（国内一般能连），拿不到再走 GitHub raw。
 */
object Update {

    private const val REPO = "jerryzwj/video-player"

    private val RAW = "https://raw.githubusercontent.com/$REPO/main/version.json"

    /**
     * 清单地址，按顺序试，每个都只给 8 秒。
     *
     * 实测过的取舍（都在真机上验过）：
     * - GitHub 加速镜像（ghfast / gh-proxy / ghproxy）能实时拿到最新、国内基本可达 → 排前面
     * - `releases/latest/download/version.json` 实时但 GitHub 有时连不上，靠短超时快速跳过
     * - jsDelivr 快，但对 @main 的缓存可能停在很旧的版本（实测见过返回 1.0.1），只当补充
     * - raw 直连与 gitmirror 兜底
     */
    private val LIST_URLS = listOf(
        "https://ghfast.top/$RAW",
        "https://gh-proxy.com/$RAW",
        "https://ghproxy.net/$RAW",
        "https://github.com/$REPO/releases/latest/download/version.json",
        "https://cdn.jsdelivr.net/gh/$REPO@main/version.json",
        RAW,
        "https://raw.gitmirror.com/$REPO/main/version.json"
    )

    data class Info(
        val versionCode: Int,
        val versionName: String,
        val apkUrls: List<String>,
        val size: Long,
        val md5: String,
        val notes: String
    )

    /**
     * 拉清单。
     *
     * 传当前 versionCode 进来：凡是比它大的清单立刻返回，这样就算前两个地址是缓存的旧值，
     * 也会继续读下一个地址，不会把真实的新版本漏掉。
     * 全都拿不到就抛出最后一个异常（调用方据此区分「没网」和「已是最新」）。
     */
    fun check(curCode: Int): Info? {
        var last: Exception? = null
        val got = ArrayList<Info>(3)
        for (u in LIST_URLS) {
            val info = try {
                // 清单只有一两百字节，用短超时：一条地址不通就赶紧换下一条，
                // 别让一个连不上的域名把「检查更新」拖成半分钟
                parse(Http.textQuick(u + "?t=" + System.currentTimeMillis(), 8))
            } catch (e: Exception) {
                last = e
                null
            }
            if (info != null && info.apkUrls.isNotEmpty()) {
                got.add(info)
                // 拿到「有新版」或「就是本机这版」，都能直接定论：
                // 前者要提示更新，后者说明这条地址是新鲜的、已经最新，不必再等后面会超时的地址。
                // 只有明显比本机还旧的（缓存没刷新）才继续往后找。
                if (info.versionCode >= curCode) return info
            }
        }
        val best = pick(got, curCode)
        if (best != null) return best
        if (last != null) throw last
        return null
    }

    /**
     * 从多份清单里挑一份：优先比本机新的，都没有比本机新的就返回第一份（用于提示「已是最新」）。
     * 按 versionCode 取最大，兼容镜像到顶旧缓存的情况。
     */
    fun pick(candidates: List<Info>, curCode: Int): Info? {
        if (candidates.isEmpty()) return null
        var newer: Info? = null
        for (c in candidates) {
            if (c.versionCode > curCode && (newer == null || c.versionCode > newer.versionCode)) {
                newer = c
            }
        }
        if (newer != null) return newer
        return candidates.maxByOrNull { it.versionCode }
    }

    fun parse(txt: String): Info? {
        if (txt.isBlank()) return null
        val o = try {
            JSONObject(txt)
        } catch (e: Exception) {
            return null
        }
        val code = o.optInt("versionCode", 0)
        if (code <= 0) return null
        val urls = ArrayList<String>(3)
        val primary = txt(o, "apkUrl")
        if (primary.isNotEmpty()) urls.add(primary)
        val mirror = txt(o, "apkUrlMirror")
        if (mirror.isNotEmpty()) urls.add(mirror)
        val arr = o.optJSONArray("mirrors")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val m = arr.optString(i).trim()
                if (m.isNotEmpty() && !urls.contains(m)) urls.add(m)
            }
        }
        if (urls.isEmpty()) return null
        return Info(
            versionCode = code,
            versionName = txt(o, "versionName").ifEmpty { code.toString() },
            apkUrls = urls,
            size = o.optLong("size", 0L),
            md5 = txt(o, "md5"),
            notes = txt(o, "notes")
        )
    }

    /** org.json 的 optString 会把 null 读成字符串 "null" */
    private fun txt(o: JSONObject, key: String): String {
        val v = o.optString(key).trim()
        return if (v == "null") "" else v
    }
}
