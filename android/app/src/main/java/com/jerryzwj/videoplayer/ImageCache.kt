package com.jerryzwj.videoplayer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * 封面加载：内存 LruCache + 磁盘缓存 + 3 线程池，带 Referer 过防盗链；
 * 同一 ImageView 复用时用 tag 防串图。
 *
 * 只有内存缓存的时候翻几页再翻回来就得重新下载（单张 640px 的位图两兆上下，二十来张就挤爆了），
 * 所以原图再落一份到 filesDir/imgcache，回来直接读盘解码，不重新走网络。
 */
object ImageCache {
    /** 内存上限：按进程可用内存的 1/6 算，最少 24MB、最多 96MB */
    private val cache = object : LruCache<String, Bitmap>(memBudget()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())

    /** 磁盘缓存目录，TvApp 里 init 一次 */
    private var dir: File? = null

    /** 磁盘上限放宽到 300MB（一部短剧几百张封面也就几十兆），淘汰线留 220MB，别每次写盘都掉进淘汰 */
    private const val MAX_DISK = 300L * 1024 * 1024
    private const val KEEP_DISK = 220L * 1024 * 1024

    /** 封面展示尺寸不大，480px 宽足够清晰，内存占用比 640px 少四成 */
    private const val MAX_WIDTH = 480

    fun init(ctx: Context) {
        try {
            val d = File(ctx.filesDir, "imgcache")
            if (!d.exists()) d.mkdirs()
            dir = d
            // 进程刚起来清一次：上次没清干净的临时文件、超出上限的旧图
            d.listFiles()?.forEach { if (it.name.endsWith(".tmp")) it.delete() }
            trim()
        } catch (e: Exception) {
        }
    }

    fun load(url: String, referer: String, target: ImageView) {
        target.tag = url
        if (url.isEmpty()) {
            target.setImageDrawable(null)
            return
        }
        val hit = cache.get(url)
        if (hit != null) {
            target.setImageBitmap(hit)
            return
        }
        val file = dir?.let { File(it, name(url)) }
        target.setImageDrawable(null)
        pool.execute {
            var bmp: Bitmap? = null
            // 先看磁盘：翻回来时走这条路，不用再联网
            if (file != null && file.exists()) {
                bmp = try {
                    decode(file.readBytes())
                } catch (e: Exception) {
                    null
                }
                if (bmp == null) file.delete()
            }
            if (bmp == null) {
                val raw = try {
                    Net.bytes(url, referer)
                } catch (e: Exception) {
                    null
                }
                if (raw != null) {
                    bmp = decode(raw)
                    if (bmp != null && file != null) save(file, raw)
                }
            }
            val got = bmp
            if (got != null) cache.put(url, got)
            main.post {
                if (target.tag == url && got != null) target.setImageBitmap(got)
            }
        }
    }

    private fun decode(raw: ByteArray): Bitmap? {
        val probe = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, probe)
        var sample = 1
        while (probe.outWidth / sample > MAX_WIDTH) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
    }

    /** 写盘：先落临时文件再改名，进程被杀也不会留半张图 */
    private fun save(file: File, raw: ByteArray) {
        try {
            val tmp = File(file.absolutePath + ".tmp")
            tmp.writeBytes(raw)
            if (file.exists()) file.delete()
            tmp.renameTo(file)
            trim()
        } catch (e: Exception) {
        }
    }

    /** 磁盘缓存超上限就按最早读过的先删，别让它无限长 */
    private fun trim() {
        val d = dir ?: return
        val files = d.listFiles()?.filter { !it.name.endsWith(".tmp") } ?: return
        var total = files.fold(0L) { acc, f -> acc + f.length() }
        if (total <= MAX_DISK) return
        files.sortedBy { it.lastModified() }.forEach { f ->
            if (total > KEEP_DISK) {
                total -= f.length()
                f.delete()
            }
        }
    }

    private fun name(url: String): String {
        val md = MessageDigest.getInstance("MD5").digest(url.toByteArray())
        val sb = StringBuilder(md.size * 2)
        md.forEach { sb.append(String.format("%02x", it)) }
        return sb.toString() + ".img"
    }

    private fun memBudget(): Int {
        val kb = (Runtime.getRuntime().maxMemory() / 1024 / 6).toInt()
        return kb.coerceIn(24 * 1024, 96 * 1024)
    }
}
