package com.jerryzwj.videoplayer

import android.content.Context
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * 下载队列：任务先进列表，两个线程并行跑，随时可以再加新任务，正在跑的也不受影响。
 *
 * 队列落盘在 filesDir/downloads.json：重启 App 后记录还在，没下完的标成「已暂停」，
 * 点继续就接着下（m3u8 从断掉的那片续、直链按 Range 续），不用整集重来。
 * 每条任务支持 暂停 / 继续 / 取消，取消会顺手删掉已经写了一半的文件。
 *
 * 目标目录是用户在系统文件选择器里点选的位置（[SafDir]），不需要存储权限。
 */
object TvDown {

    const val QUEUED = 0
    const val RUNNING = 1
    const val DONE = 2
    const val FAILED = 3
    const val PAUSED = 4

    private const val FILE_NAME = "downloads.json"

    class Task(
        val id: Long,
        val title: String,
        val name: String,
        val url: String
    ) {
        @Volatile
        var state: Int = QUEUED

        /** 0~100，未知总量时按分片进度算 */
        @Volatile
        var progress: Int = 0

        @Volatile
        var detail: String = "排队中"

        /** 落盘文件名，续传和取消删除都靠它定位 */
        @Volatile
        var fileName: String = ""

        /** m3u8 已写完的分片数 */
        @Volatile
        var doneSeg: Int = 0

        /** 直链已写入的字节数（续传的 Range 起点） */
        @Volatile
        var doneBytes: Long = 0L

        @Volatile
        var totalBytes: Long = 0L

        /** 暂停 / 取消信号；[runId] 一变，在跑的那条线程自己就退出 */
        @Volatile
        var stop: Boolean = false

        @Volatile
        var runId: Long = 0L

        /** 线程还活着。暂停后马上继续时要等旧线程放手，避免两个流同时写一个文件 */
        @Volatile
        var alive: Boolean = false

        val label: String
            get() = if (title.isEmpty()) name else title + " · " + name

        val paused: Boolean get() = state == PAUSED
        val active: Boolean get() = state == QUEUED || state == RUNNING
    }

    private class Stop : Exception()

    private val tasks = CopyOnWriteArrayList<Task>()
    private val pool = Executors.newFixedThreadPool(2)
    private var seq = 0L
    private var app: Context? = null

    @Volatile
    private var loaded = false

    private var lastSave = 0L

    /** 首页 onCreate 调一次，把上次的记录读回来 */
    fun init(ctx: Context) {
        ensure(ctx)
    }

    private fun ensure(ctx: Context) {
        if (app == null) app = ctx.applicationContext
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            loaded = true
            load(app!!)
        }
    }

    fun list(): List<Task> = tasks.toList()

    /** 排队 + 正在下的一共几个 */
    fun running(): Int = tasks.count { it.state == QUEUED || it.state == RUNNING }

    fun done(): Int = tasks.count { it.state == DONE }

    /** 只清已完成和失败的记录，暂停中的留着 */
    fun clearFinished(ctx: Context) {
        ensure(ctx)
        tasks.removeIf { it.state == DONE || it.state == FAILED }
        save(ctx, true)
    }

    @Synchronized
    fun add(ctx: Context, title: String, name: String, url: String): Task {
        ensure(ctx)
        val t = Task(++seq, title, name, url)
        tasks.add(0, t)
        save(ctx, true)
        startTask(ctx, t)
        return t
    }

    private fun startTask(ctx: Context, t: Task) {
        pool.execute {
            // 上一次的线程可能还在收尾（暂停后立刻点继续），先等它放手，最多 1 秒
            val t0 = System.currentTimeMillis()
            while (t.alive && System.currentTimeMillis() - t0 < 1000L) {
                try {
                    Thread.sleep(50)
                } catch (e: InterruptedException) {
                }
            }
            try {
                run(ctx, t)
            } catch (e: Exception) {
                t.state = FAILED
                t.detail = "失败：" + Http.describe(e, t.url)
                save(ctx, true)
            }
        }
    }

    fun pause(ctx: Context, t: Task) {
        if (!t.active) return
        t.stop = true
        t.runId++
        t.state = PAUSED
        t.detail = if (t.progress > 0) "已暂停（" + t.progress + "%），点继续接着下" else "已暂停，点继续接着下"
        save(ctx, true)
    }

    fun resume(ctx: Context, t: Task) {
        if (t.state == RUNNING || t.state == DONE) return
        t.stop = false
        t.state = QUEUED
        t.detail = if (t.doneSeg > 0 || t.doneBytes > 0) "等待续传…" else "排队中"
        save(ctx, true)
        startTask(ctx, t)
    }

    /** 取消：从列表移除，并把已经写了一半的文件删掉 */
    fun cancel(ctx: Context, t: Task) {
        t.stop = true
        t.runId++
        tasks.remove(t)
        save(ctx, true)
        val f = t.fileName
        if (f.isNotEmpty()) {
            Thread {
                try {
                    SafDir.delete(ctx, f)
                } catch (e: Exception) {
                }
            }.start()
        }
    }

    /**
     * 删除一条记录：只删记录，或连落盘的视频一起删。
     *
     * 已完成 / 失败的任务走这里；正在跑的先按取消处理，避免线程还在写文件。
     */
    fun remove(ctx: Context, t: Task, deleteFile: Boolean) {
        ensure(ctx)
        t.stop = true
        t.runId++
        tasks.remove(t)
        save(ctx, true)
        if (!deleteFile) return
        val f = t.fileName
        if (f.isNotEmpty()) {
            Thread {
                try {
                    SafDir.delete(ctx, f)
                } catch (e: Exception) {
                }
            }.start()
        }
    }

    private fun run(ctx: Context, t: Task) {
        val my = ++t.runId
        t.alive = true
        val check = {
            if (t.stop || t.runId != my) throw Stop()
        }
        t.state = RUNNING
        t.detail = "准备中…"
        save(ctx, true)
        try {
            if (t.url.contains(".m3u8", ignoreCase = true)) {
                runHls(ctx, t, check)
            } else {
                runDirect(ctx, t, check)
            }
            t.progress = 100
            t.detail = "已完成"
            t.doneSeg = 0
            t.doneBytes = 0
            t.state = DONE
            save(ctx, true)
        } catch (e: Stop) {
            // 暂停时 pause() 已经把 state 和 detail 设好了，这里只把进度落盘
            save(ctx, true)
        } catch (e: Exception) {
            if (t.stop || t.runId != my) {
                save(ctx, true)
                return
            }
            t.state = FAILED
            t.detail = "失败：" + Http.describe(e, t.url) +
                "\n到 设置 → DNS 换一档后点「继续」，或回选集页换一条线路重下"
            save(ctx, true)
        } finally {
            t.alive = false
        }
    }

    private fun runHls(ctx: Context, t: Task, check: () -> Unit) {
        // 每一步单独包一层，失败信息里能直接看出是读清单、取密钥、取分片还是写盘出了问题
        val media = try {
            Hls.loadMedia(t.url)
        } catch (e: Exception) {
            throw IOException("读播放清单失败：" + (e.message ?: "网络错误"))
        }
        val n = media.segments.size
        if (n == 0) throw IOException("清单里没有分片，这条链接可能不是 m3u8 视频")
        val key = try {
            media.keyUri?.let { Hls.getBytes(it) }
        } catch (e: Exception) {
            throw IOException("取解密密钥失败：" + (e.message ?: "网络错误"))
        }
        val map = try {
            media.mapUri?.let { Hls.getBytes(it, media.mapStart, media.mapLen) }
        } catch (e: Exception) {
            throw IOException("取初始化段失败：" + (e.message ?: "网络错误"))
        }
        val fname = t.fileName.ifEmpty { safeName(t.label) + ".ts" }
        t.fileName = fname

        var start = if (t.doneSeg in 1 until n) t.doneSeg else 0
        var stream: OutputStream? = if (start > 0) SafDir.append(ctx, fname) else null
        if (start > 0 && stream == null) {
            // 这个存储不支持追加写，只能从头来
            start = 0
            t.doneSeg = 0
        }
        val out: OutputStream = stream ?: SafDir.open(ctx, fname)

        try {
            if (start == 0 && map != null) out.write(map)
            for (k in start until n) {
                check()
                val seg = media.segments[k]
                val raw = try {
                    Hls.getBytes(seg.url, seg.rangeStart, seg.rangeLen)
                } catch (e: Exception) {
                    throw IOException(
                        "第 " + (k + 1) + "/" + n + " 片取不下来：" + (e.message ?: "网络错误")
                    )
                }
                val data = if (key != null) {
                    Hls.decrypt(raw, key, media.keyIv ?: Hls.deriveIv(seg.seq))
                } else {
                    raw
                }
                try {
                    out.write(data)
                    out.flush()
                } catch (e: Exception) {
                    throw IOException("写第 " + (k + 1) + " 片失败：" + (e.message ?: "存储错误"))
                }
                t.doneSeg = k + 1
                t.progress = ((k + 1) * 100) / n
                t.detail = "下载中 " + (k + 1) + "/" + n + " 片 · " + t.progress + "%"
                save(ctx, false)
            }
        } finally {
            try {
                out.close()
            } catch (e: Exception) {
            }
        }
    }

    private fun runDirect(ctx: Context, t: Task, check: () -> Unit) {
        val known = t.fileName
        val rb = Request.Builder()
            .url(t.url)
            .header("User-Agent", Http.UA)
            .header("Accept", "*/*")
        val wantsResume = t.doneBytes > 0 && known.isNotEmpty()
        if (wantsResume) rb.header("Range", "bytes=" + t.doneBytes + "-")

        Http.okHttp.newCall(rb.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("HTTP " + resp.code + "（链接可能已过期或被服务器拒绝）")
            }
            val body = resp.body ?: throw IOException("empty body")
            val ct = body.contentType()?.toString().orEmpty().lowercase()
            val part = resp.code == 206
            val total = if (part) t.doneBytes + body.contentLength() else body.contentLength()
            val fname = known.ifEmpty { safeName(t.label) + extOf(t.url, ct) }
            t.fileName = fname
            t.totalBytes = if (total > 0) total else 0L

            var resume = part && wantsResume
            var stream: OutputStream? = null
            if (resume) {
                stream = SafDir.append(ctx, fname)
                if (stream == null) {
                    resume = false
                    t.doneBytes = 0L
                }
            }
            val out: OutputStream = stream ?: SafDir.open(ctx, fname)

            var doneBytes = if (resume) t.doneBytes else 0L
            try {
                body.byteStream().use { ins ->
                    val buf = ByteArray(64 * 1024)
                    var tick = 0L
                    while (true) {
                        check()
                        val r = ins.read(buf)
                        if (r <= 0) break
                        out.write(buf, 0, r)
                        doneBytes += r
                        t.doneBytes = doneBytes
                        if (doneBytes - tick > 1L * 1024 * 1024) {
                            tick = doneBytes
                            t.progress = if (total > 0) {
                                ((doneBytes * 100) / total).toInt().coerceIn(0, 99)
                            } else {
                                0
                            }
                            t.detail = if (total > 0) {
                                "下载中 " + fmt(doneBytes) + " / " + fmt(total)
                            } else {
                                "下载中 " + fmt(doneBytes)
                            }
                            save(ctx, false)
                        }
                    }
                    out.flush()
                }
            } finally {
                try {
                    out.close()
                } catch (e: Exception) {
                }
            }
            t.doneBytes = doneBytes
        }
    }

    // ===== 记录落盘 =====

    private fun load(ctx: Context) {
        val f = File(ctx.filesDir, FILE_NAME)
        if (!f.exists()) return
        try {
            val arr = JSONArray(f.readText())
            val restored = ArrayList<Task>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val t = Task(
                    o.optLong("id", 0L),
                    o.optString("title", ""),
                    o.optString("name", ""),
                    o.optString("url", "")
                )
                t.fileName = o.optString("file", "")
                t.doneSeg = o.optInt("seg", 0)
                t.doneBytes = o.optLong("bytes", 0L)
                t.totalBytes = o.optLong("total", 0L)
                val st = o.optInt("state", PAUSED)
                t.progress = o.optInt("progress", 0)
                if (st == RUNNING || st == QUEUED) {
                    // 上次进程被杀时正在下：标成暂停，让用户自己决定继续
                    t.state = PAUSED
                    t.detail = "上次没下完，点继续接着下"
                } else {
                    t.state = st
                    t.detail = o.optString("detail", "")
                }
                if (t.id > seq) seq = t.id
                restored.add(t)
            }
            tasks.clear()
            tasks.addAll(restored)
        } catch (e: Exception) {
        }
    }

    private fun save(ctx: Context, force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastSave < 2000L) return
        lastSave = now
        try {
            val arr = JSONArray()
            for (t in tasks) {
                val o = JSONObject()
                o.put("id", t.id)
                o.put("title", t.title)
                o.put("name", t.name)
                o.put("url", t.url)
                o.put("state", t.state)
                o.put("progress", t.progress)
                o.put("detail", t.detail)
                o.put("file", t.fileName)
                o.put("seg", t.doneSeg)
                o.put("bytes", t.doneBytes)
                o.put("total", t.totalBytes)
                arr.put(o)
            }
            val f = File(ctx.filesDir, FILE_NAME)
            val tmp = File(ctx.filesDir, FILE_NAME + ".tmp")
            tmp.writeText(arr.toString())
            if (f.exists()) f.delete()
            if (!tmp.renameTo(f)) {
                f.writeText(arr.toString())
                tmp.delete()
            }
        } catch (e: Exception) {
        }
    }

    private fun extOf(url: String, ct: String): String {
        val path = try {
            java.net.URL(url).path.lowercase()
        } catch (e: Exception) {
            ""
        }
        return when {
            path.endsWith(".mp4") -> ".mp4"
            path.endsWith(".mkv") -> ".mkv"
            path.endsWith(".flv") -> ".flv"
            path.endsWith(".m4v") -> ".m4v"
            path.endsWith(".ts") -> ".ts"
            ct.contains("mp4") -> ".mp4"
            ct.contains("matroska") -> ".mkv"
            ct.contains("mp2t") -> ".ts"
            else -> ".mp4"
        }
    }

    private fun safeName(raw: String): String {
        var n = raw.replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]"), "_")
        n = n.replace(Regex("[\\s\\u3000]+"), "")
        n = n.trim().trimStart('.')
        if (n.isEmpty()) n = "视频"
        if (n.length > 100) n = n.substring(0, 100)
        return n
    }

    fun fmt(n: Long): String = when {
        n <= 0 -> "0 B"
        n < 1024 -> n.toString() + " B"
        n < 1048576 -> String.format("%.1f KB", n / 1024.0)
        n < 1073741824 -> String.format("%.1f MB", n / 1048576.0)
        else -> String.format("%.2f GB", n / 1073741824.0)
    }
}
