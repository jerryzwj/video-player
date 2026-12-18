package com.jerryzwj.videoplayer

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.TextView

/**
 * 投屏按钮的交互层：搜索设备、选设备、推流、轮询进度、停止。
 *
 * 协议都在 [Dlna] 里，这里只管「按钮怎么点、状态怎么回显」，播/暂停/进度由调用方
 * 按 [isActive] 分派——本机播还是电视播，两套控制条共用同一份状态。
 */
class CastHelper(
    private val act: Activity,
    private val btn: TextView,
    /** 当前要投的地址与标题；返回 null 表示这集不能投（本地文件） */
    private val target: () -> Pair<String, String>?
) {

    /** 投屏成功后暂停本机播放器 */
    var onPauseLocal: () -> Unit = {}
    /** 停止投屏后把进度接回本机 */
    var onResumeLocal: (Long) -> Unit = { _ -> }
    /** 状态有变化（进度 / 播放中 / 有没有在投）时刷新控制条 */
    var onChange: () -> Unit = {}
    /** 轻提示 */
    var onFlash: (String) -> Unit = {}

    private val ui = Handler(Looper.getMainLooper())
    private var session: Dlna.Session? = null
    private var pollAt = 0L
    private var busy = false

    var devName = ""
        private set
    var playing = false
        private set
    var positionMs = 0L
        private set
    var durationMs = 0L
        private set

    val isActive: Boolean get() = session != null

    /** 点按钮：没投就搜，投了就问要不要停 */
    fun click() {
        val s = session
        if (s != null) {
            Dialogs.list(
                act,
                "正在投屏到 " + devName,
                listOf("停止投屏，回到本机播放"),
                -1,
                "取消",
                onPick = { stop(true) }
            )
            return
        }
        val t = target()
        if (t == null) {
            onFlash("本地文件投不了，选在线线路再投")
            return
        }
        if (!t.first.startsWith("http", true)) {
            onFlash("这一集不是网络地址，投不了")
            return
        }
        onFlash("正在搜电视…")
        Thread {
            val list = runCatching { Dlna.discover(2600L) }.getOrDefault(emptyList())
            ui.post {
                if (act.isFinishing || act.isDestroyed) return@post
                pick(list)
            }
        }.start()
    }

    private fun pick(list: List<Dlna.Device>) {
        if (list.isEmpty()) {
            Dialogs.message(
                act,
                "没搜到可投屏的设备",
                "电视 / 盒子 / 投影要同时满足：\n" +
                    "1. 跟手机连同一个 Wi-Fi（同一网段）\n" +
                    "2. 开着机、支持 DLNA 投屏（多数电视都有）\n" +
                    "3. 没被别的设备占着投屏\n\n" +
                    "路由器开了「AP 隔离」也会搜不到。知道电视 IP 的话可以直接填。",
                "手动输入 IP",
                { manual() },
                negative = "知道了"
            )
            return
        }
        Dialogs.list(
            act,
            "投到哪台设备（共 " + list.size + " 台）",
            list.map { it.name + "  ·  " + it.host },
            -1,
            "取消",
            onPick = { i -> start(list[i]) }
        )
    }

    /** SSDP 搜不到时的兜底：手填 IP */
    private fun manual() {
        Dialogs.input(
            act,
            "电视的 IP",
            listOf(Dialogs.InputField("192.168.1.10（有端口就写 :8080）", "", true)),
            "连接"
        ) { v ->
            val ip = v.firstOrNull().orEmpty()
            if (ip.isEmpty()) {
                onFlash("没填 IP")
                return@input
            }
            onFlash("正在连 " + ip + "…")
            Thread {
                val d = runCatching { Dlna.probe(ip) }.getOrNull()
                ui.post {
                    if (act.isFinishing || act.isDestroyed) return@post
                    if (d == null) {
                        onFlash("连不上这台设备，确认 IP 和是否支持 DLNA")
                    } else {
                        start(d)
                    }
                }
            }.start()
        }
    }

    /** 把当前这一集推给电视；推成功之后本机暂停，两边不同时出声 */
    private fun start(d: Dlna.Device) {
        val t = target() ?: return
        val from = positionMs
        onFlash("正在投到 " + d.name + "…")
        Thread {
            val ses = Dlna.Session(d)
            val err = runCatching { ses.start(t.first, t.second, from) }.exceptionOrNull()
            ui.post {
                if (act.isFinishing || act.isDestroyed) return@post
                if (err != null) {
                    onFlash("投屏失败：" + (err.message ?: "电视没接受，可能不支持这个格式"))
                    return@post
                }
                session = ses
                devName = d.name
                playing = true
                positionMs = from
                durationMs = 0L
                btn.text = "切回本机"
                onPauseLocal()
                onChange()
                onFlash("已投到 " + d.name)
            }
        }.start()
    }

    /** 换集：投屏中换集就把新地址推给电视，本机播放器不动 */
    fun switchTo(url: String, title: String): Boolean {
        val s = session ?: return false
        positionMs = 0L
        durationMs = 0L
        playing = true
        onChange()
        Thread {
            val err = runCatching { s.start(url, title, 0L) }.exceptionOrNull()
            ui.post {
                if (act.isFinishing || act.isDestroyed) return@post
                if (err != null) onFlash("电视切集失败：" + (err.message ?: ""))
                else onFlash("电视正在播 " + title)
            }
        }.start()
        return true
    }

    /** 停投屏；[resumeLocal] 为真时把电视那边的进度接回本机继续播 */
    fun stop(resumeLocal: Boolean) {
        val s = session ?: return
        val at = positionMs
        session = null
        playing = false
        positionMs = 0L
        durationMs = 0L
        btn.text = "投屏"
        Thread {
            runCatching { s.stop() }
            ui.post {
                if (act.isFinishing || act.isDestroyed) return@post
                if (resumeLocal && at > 0) onResumeLocal(at)
                onChange()
                onFlash("已切回本机播放")
            }
        }.start()
    }

    /** 走的时候直接停，不恢复本机（页面已经关了） */
    fun stopSilently() {
        val s = session ?: return
        session = null
        Thread { runCatching { s.stop() } }.start()
    }

    /** 投屏中按「播放 / 暂停」：发的是电视那边的命令 */
    fun toggle() {
        val s = session ?: return
        val want = !playing
        playing = want
        onChange()
        Thread {
            val err = runCatching { if (want) s.play() else s.pause() }.exceptionOrNull()
            if (err != null) {
                ui.post {
                    playing = !want
                    onChange()
                    onFlash("电视没响应：" + (err.message ?: ""))
                }
            }
        }.start()
    }

    /** 投屏中拖进度 / 快进快退：发 Seek 给电视 */
    fun seek(ms: Long) {
        val s = session ?: return
        positionMs = ms
        onChange()
        Thread { runCatching { s.seek(ms) } }.start()
    }

    /** 900ms 问一次电视：在播没有、播到哪了。上一次没回来就这轮跳过 */
    fun poll() {
        val s = session ?: return
        val now = SystemClock.elapsedRealtime()
        if (busy || now - pollAt < 900L) return
        pollAt = now
        busy = true
        Thread {
            val st = runCatching { s.state() }.getOrNull()
            ui.post {
                busy = false
                if (session !== s || act.isFinishing || act.isDestroyed) return@post
                if (st == null) return@post
                if (st.positionMs > 0 || st.durationMs > 0) {
                    positionMs = st.positionMs
                    if (st.durationMs > 0) durationMs = st.durationMs
                }
                // 电视那边自己按了暂停 / 放完了，按钮跟着变
                playing = st.playing || st.raw.equals("TRANSITIONING", true)
                onChange()
            }
        }.start()
    }
}
