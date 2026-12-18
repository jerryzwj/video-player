package com.jerryzwj.videoplayer

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/** 分类横条 */
class CatAdapter(
    private val items: List<Api.Cat>,
    private var selectedId: String,
    private val onClick: (Api.Cat) -> Unit
) : RecyclerView.Adapter<CatAdapter.VH>() {

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val tv: TextView = v as TextView
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val layout = if (UiMode.isPhoneNow(parent.context)) R.layout.item_cat_phone else R.layout.item_cat
        val v = LayoutInflater.from(parent.context).inflate(layout, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val c = items[position]
        holder.tv.text = c.name
        holder.tv.isSelected = c.id == selectedId
        holder.tv.setOnClickListener { onClick(c) }
    }

    override fun getItemCount(): Int = items.size

    fun setSelected(id: String) {
        selectedId = id
        notifyDataSetChanged()
    }
}

/** 剧集卡片网格；滚到接近末尾时回调加载下一页（TV 遥控器一直往下按也能不断出内容） */
class DramaAdapter(
    private val items: ArrayList<Api.Drama>,
    val api: String,
    private val onClick: (Api.Drama) -> Unit
) : RecyclerView.Adapter<DramaAdapter.VH>() {

    var onNearEnd: (() -> Unit)? = null

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val iv: ImageView = v.findViewById(R.id.ivPoster)
        val name: TextView = v.findViewById(R.id.tvName)
        val rem: TextView = v.findViewById(R.id.tvRem)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        // 手机模式用竖版海报卡（片名压在海报底部），TV 模式用原来的图+文字上下排
        val phone = UiMode.isPhoneNow(parent.context)
        val v = LayoutInflater.from(parent.context)
            .inflate(if (phone) R.layout.item_drama_phone else R.layout.item_drama, parent, false)
        // 手机卡片的圆角得靠裁剪：海报是直角图，不裁的话上半截直角、下半截圆角，看着是断的
        if (phone) v.clipToOutline = true
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val d = items[position]
        holder.name.text = d.name
        holder.rem.text = d.remarks.ifEmpty { "点开选集" }
        val phone = UiMode.isPhoneNow(holder.itemView.context)
        // 列表接口基本不返回封面（只有 ac=detail 才带图），没图就把图片位置收掉，卡片变纯文字。
        // 手机模式的卡片靠图片撑高度，所以留一块底色占位，不能收掉。
        if (d.pic.isEmpty()) {
            holder.iv.setImageDrawable(null)
            holder.iv.visibility = if (phone) View.VISIBLE else View.GONE
        } else {
            holder.iv.visibility = View.VISIBLE
            ImageCache.load(d.pic, Api.baseOf(api), holder.iv)
        }
        holder.itemView.setOnClickListener { onClick(d) }
        if (position >= itemCount - 4) onNearEnd?.invoke()
    }

    override fun getItemCount(): Int = items.size
}

/** 集数按钮：点一下弹出「播放 / 下载」 */
class EpisodeAdapter(
    private val items: List<Api.Episode>,
    private val onClick: (Api.Episode) -> Unit
) : RecyclerView.Adapter<EpisodeAdapter.VH>() {

    /** 当前正在播放的集索引，-1 表示没有 */
    var currentIdx = -1
        private set

    fun setCurrent(i: Int) {
        val old = currentIdx
        currentIdx = i
        if (old >= 0) notifyItemChanged(old)
        if (i >= 0) notifyItemChanged(i)
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val tv: TextView = v as TextView
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_episode, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val e = items[position]
        holder.tv.text = e.name
        holder.tv.isSelected = position == currentIdx
        holder.tv.setOnClickListener { onClick(e) }
    }

    override fun getItemCount(): Int = items.size
}

/** 下载队列的进度行：未完成是 暂停 / 继续 / 取消，已完成是 播放 / 删除 */
class DownAdapter(
    private val onPause: (TvDown.Task) -> Unit,
    private val onResume: (TvDown.Task) -> Unit,
    private val onCancel: (TvDown.Task) -> Unit,
    private val onPlay: (TvDown.Task) -> Unit,
    private val onDelete: (TvDown.Task) -> Unit
) : RecyclerView.Adapter<DownAdapter.VH>() {

    private var items: List<TvDown.Task> = emptyList()

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val name: TextView = v.findViewById(R.id.tvName)
        val status: TextView = v.findViewById(R.id.tvStatus)
        val pb: android.widget.ProgressBar = v.findViewById(R.id.pb)
        val action: TextView = v.findViewById(R.id.btnPauseResume)
        val cancel: TextView = v.findViewById(R.id.btnCancel)
    }

    fun setData(list: List<TvDown.Task>) {
        items = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_download, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val t = items[position]
        holder.name.text = t.label
        holder.pb.progress = t.progress

        holder.status.text = when (t.state) {
            TvDown.QUEUED -> "排队中"
            TvDown.RUNNING -> t.detail
            TvDown.PAUSED -> t.detail.ifEmpty { "已暂停" }
            // 已完成：提示这一行点下去就播本地文件
            TvDown.DONE -> "已完成 · 点这行直接播"
            else -> t.detail
        }
        holder.status.setTextColor(
            holder.itemView.context.getColor(
                if (t.state == TvDown.FAILED) android.R.color.holo_red_light else R.color.tv_text_sub
            )
        )

        val done = t.state == TvDown.DONE
        val retry = t.state == TvDown.PAUSED || t.state == TvDown.FAILED
        holder.action.visibility = View.VISIBLE
        holder.cancel.visibility = View.VISIBLE
        if (done) {
            // 已完成：整行能点着直接播本地文件，右边是播放和删除记录
            holder.action.text = "播放"
            holder.action.setOnClickListener { onPlay(t) }
            holder.cancel.text = "删除"
            holder.cancel.setOnClickListener { onDelete(t) }
            holder.itemView.isClickable = true
            holder.itemView.setOnClickListener { onPlay(t) }
        } else {
            holder.action.text = if (retry) "继续" else "暂停"
            holder.action.setOnClickListener { if (retry) onResume(t) else onPause(t) }
            holder.cancel.text = "取消"
            holder.cancel.setOnClickListener { onCancel(t) }
            holder.itemView.isClickable = false
            holder.itemView.setOnClickListener(null)
        }
    }

    override fun getItemCount(): Int = items.size
}
