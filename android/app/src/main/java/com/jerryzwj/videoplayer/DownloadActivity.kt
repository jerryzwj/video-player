package com.jerryzwj.videoplayer

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * 下载页：把 [TvDown] 的队列铺出来，每 0.6 秒刷新一次进度。
 * 每条都能 暂停 / 继续 / 取消；记录落盘，重启 App 后还在这里。
 */
class DownloadActivity : ThemedActivity() {

    private lateinit var rvDown: RecyclerView
    private lateinit var tvDir: TextView
    private lateinit var tvEmpty: TextView
    private val adapter = DownAdapter(
        onPause = { t -> TvDown.pause(this, t); refresh() },
        onResume = { t -> TvDown.resume(this, t); refresh() },
        onCancel = { t -> TvDown.cancel(this, t); refresh() },
        onPlay = { t -> play(t) },
        onDelete = { t -> askDelete(t) }
    )
    private val ui = Handler(Looper.getMainLooper())

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            ui.postDelayed(this, 600)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyOrientation()
        applyImmersive()
        setContentView(R.layout.activity_download)
        applyPhonePadding()
        TvDown.init(this)

        rvDown = findViewById(R.id.rvDown)
        tvDir = findViewById(R.id.tvDir)
        tvEmpty = findViewById(R.id.tvEmpty)

        rvDown.layoutManager = LinearLayoutManager(this)
        rvDown.itemAnimator = null
        rvDown.adapter = adapter

        findViewById<TextView>(R.id.btnClear).setOnClickListener {
            TvDown.clearFinished(this)
            refresh()
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        ui.postDelayed(tick, 600)
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(tick)
    }

    /**
     * 点已下载的条目 → 拿 SAF 里的本地文件直接播，不走网络。
     * 文件被系统或别的 App 删了就给提示，不白屏。
     */
    private fun play(t: TvDown.Task) {
        val uri = SafDir.find(this, t.fileName)
        if (uri == null) {
            Toast.makeText(this, "本地文件找不到了，可能已被删除，删掉这条记录重新下载", Toast.LENGTH_LONG).show()
            return
        }
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra("url", uri.toString())
                .putExtra("ep", t.name)
                .putExtra("name", t.title.ifEmpty { t.name })
        )
    }

    /** 删记录前问一句：本地文件删不删 */
    private fun askDelete(t: TvDown.Task) {
        Dialogs.list(
            this,
            "删除下载记录\n" + t.label,
            listOf("只删记录（保留本地文件）", "记录和本地文件一起删"),
            -1,
            "取消",
            onPick = { i ->
                TvDown.remove(this, t, i == 1)
                refresh()
                Toast.makeText(
                    this,
                    if (i == 1) "记录和本地文件已删除" else "记录已删除，文件还在",
                    Toast.LENGTH_SHORT
                ).show()
            }
        )
    }

    private fun refresh() {
        if (isFinishing) return
        val list = TvDown.list()
        adapter.setData(list)
        tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        rvDown.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        val dir = SafDir.label(this)
        val paused = list.count { it.state == TvDown.PAUSED }
        val head = if (dir.isEmpty()) {
            "还没选保存目录（在选集页点「下载」时会让你选）"
        } else {
            "保存到：" + dir + " · 在跑 " + TvDown.running() + " 个，已完成 " + TvDown.done() + " 个"
        }
        tvDir.text = if (paused > 0) head + " · 暂停 " + paused + " 个" else head
    }
}
