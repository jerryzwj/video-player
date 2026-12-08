package com.jerryzwj.videoplayer

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 播放历史 / 我的收藏，两个列表共用这一个页面（extra: mode = history | fav）。
 * 历史上点一条直接续播；收藏上点一条进选集页重新解析线路。
 */
class ShelfActivity : ThemedActivity() {

    private lateinit var shelf: Shelf
    private lateinit var tvTitle: TextView
    private lateinit var tvEmpty: TextView
    private lateinit var rvShelf: RecyclerView
    private var mode = "history"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyOrientation()
        applyImmersive()
        setContentView(R.layout.activity_shelf)
        applyPhonePadding()
        shelf = Shelf(this)
        mode = intent.getStringExtra("mode") ?: "history"

        tvTitle = findViewById(R.id.tvTitle)
        tvEmpty = findViewById(R.id.tvEmpty)
        rvShelf = findViewById(R.id.rvShelf)
        rvShelf.layoutManager = LinearLayoutManager(this)

        val clear = findViewById<TextView>(R.id.btnClear)
        tvTitle.text = if (mode == "fav") "我的收藏" else "播放历史"
        clear.setOnClickListener { confirmClear() }
        clear.nextFocusDownId = R.id.rvShelf
        rvShelf.nextFocusUpId = R.id.btnClear

        render()
    }

    private fun render() {
        if (mode == "fav") {
            val list = shelf.favs()
            tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            tvEmpty.text = "还没有收藏。在选集页点「☆」就能存下来。"
            rvShelf.adapter = FavAdapter(list) { f ->
                val i = Intent(this, EpisodesActivity::class.java)
                i.putExtra("api", f.api)
                i.putExtra("ids", f.id)
                i.putExtra("title", f.name)
                i.putExtra("pic", f.pic)
                startActivity(i)
            }
        } else {
            val list = shelf.history()
            tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            tvEmpty.text = "还没有播放记录。点一集播放后会自动记在这里。"
            rvShelf.adapter = HistoryAdapter(list) { h ->
                // 有详情 id 就先回选集页把整条线路拉全，再自动播上次那一集：
                // 这样播放页能上下集、能连播，直链过期也顺手重新解析了一遍。
                val i = if (h.ids.isNotEmpty() && h.api.isNotEmpty()) {
                    Intent(this, EpisodesActivity::class.java).apply {
                        putExtra("title", h.name)
                        putExtra("api", h.api)
                        putExtra("ids", h.ids)
                        putExtra("pic", h.pic)
                        putExtra("resumeEp", h.ep)
                        putExtra("url", h.url)
                    }
                } else {
                    Intent(this, PlayerActivity::class.java).apply {
                        putExtra("url", h.url)
                        putExtra("name", h.name)
                        putExtra("ep", h.ep)
                        putExtra("api", h.api)
                        putExtra("ids", h.ids)
                        putExtra("pic", h.pic)
                    }
                }
                startActivity(i)
            }
        }
        if ((rvShelf.adapter?.itemCount ?: 0) > 0) {
            rvShelf.post { rvShelf.requestFocus() }
        }
    }

    private fun confirmClear() {
        val empty = (rvShelf.adapter?.itemCount ?: 0) == 0
        if (empty) return
        Dialogs.message(
            this,
            if (mode == "fav") "清空收藏？" else "清空播放历史？",
            "清掉之后这里就空了，不可恢复。",
            "清空",
            onOk = {
                if (mode == "fav") shelf.clearFavs() else shelf.clearHistory()
                render()
            },
            negative = "取消"
        )
    }

    private class ShelfVH(v: View) : RecyclerView.ViewHolder(v) {
        val name: TextView = v.findViewById(R.id.tvName)
        val sub: TextView = v.findViewById(R.id.tvSub)
        val time: TextView = v.findViewById(R.id.tvTime)
    }

    private abstract class BaseAdapter<T>(var items: List<T>) :
        RecyclerView.Adapter<ShelfVH>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ShelfVH =
            ShelfVH(LayoutInflater.from(parent.context).inflate(R.layout.item_shelf, parent, false))

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: ShelfVH, position: Int) = bind(holder, items[position])

        abstract fun bind(holder: ShelfVH, item: T)
    }

    private class HistoryAdapter(items: List<HistoryItem>, val onClick: (HistoryItem) -> Unit) :
        BaseAdapter<HistoryItem>(items) {

        private val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

        override fun bind(holder: ShelfVH, item: HistoryItem) {
            holder.name.text = item.name
            holder.sub.text = when {
                item.ep.isEmpty() -> "—"
                item.posMs > 0 -> item.ep + " · 看到 " + fmtMs(item.posMs)
                else -> item.ep
            }
            holder.time.text = if (item.time > 0) fmt.format(Date(item.time)) else ""
            holder.itemView.setOnClickListener { onClick(item) }
        }

        private fun fmtMs(ms: Long): String {
            val t = ms / 1000
            val h = t / 3600
            val m = (t % 3600) / 60
            val s = t % 60
            return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
        }
    }

    private class FavAdapter(items: List<FavItem>, val onClick: (FavItem) -> Unit) :
        BaseAdapter<FavItem>(items) {

        override fun bind(holder: ShelfVH, item: FavItem) {
            holder.name.text = item.name
            holder.sub.text = "点开选集"
            holder.time.text = ""
            holder.itemView.setOnClickListener { onClick(item) }
        }
    }
}
