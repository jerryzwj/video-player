package com.jerryzwj.videoplayer

/** 旧调用点保留这个名字，实际请求交给 Http（OkHttp + 可选自定义 DNS） */
object Net {
    const val UA: String = Http.UA

    fun text(url: String, referer: String? = null, timeoutMs: Int = 15000): String =
        Http.text(url, referer)

    fun bytes(url: String, referer: String? = null, timeoutMs: Int = 15000): ByteArray =
        Http.bytes(url, referer)
}
