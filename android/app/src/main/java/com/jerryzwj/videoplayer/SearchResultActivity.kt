package com.jerryzwj.videoplayer

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * 搜索结果页（二级页面）：搜索页提交关键词后单独开这一页，结果直接铺成海报网格，
 * 不再把主页列表换成搜索结果再退回来。
 *
 * 点某个结果进选集页，走的是和主页完全一样的数据链路（列表接口已带回线路，进详情不用再请求）。
 */
class SearchResultActivity : ThemedActivity() {

    private lateinit var rvResult: RecyclerView
    private lateinit var tvCount: TextView
    private lateinit var tvKw: TextView
    private lateinit var tvHint: TextView

    private val items = ArrayList<Api.Drama>()
    private var adapter: DramaAdapter? = null
    private var api = ""
    private var keyword = ""
    private var page = 1
    private var pageCount = 1
    private var loading = false
    private var total = 0

    /** 连续几页都没滤到匹配项：超过就判定该源没搜到，停止翻页 */
    private var consecutiveEmpty = 0

    companion object {
        /** 连续无匹配页数上限：超过即停，避免在不支持搜索的源上一页页翻到底 */
        private const val MAX_EMPTY_PAGES = 2
        /** 搜索最多翻几页的硬兜底，防止服务端分页异常导致无限加载 */
        private const val MAX_PAGES = 5
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyOrientation()
        applyImmersive()
        setContentView(R.layout.activity_search_result)
        applyPhonePadding()

        api = intent.getStringExtra("api").orEmpty()
        keyword = intent.getStringExtra("keyword").orEmpty().trim()

        rvResult = findViewById(R.id.rvResult)
        tvCount = findViewById(R.id.tvCount)
        tvKw = findViewById(R.id.tvKw)
        tvHint = findViewById(R.id.tvHint)

        findViewById<TextView>(R.id.btnBack).setOnClickListener { finish() }
        tvKw.text = if (keyword.isEmpty()) "" else "关键词：" + keyword

        rvResult.layoutManager = GridLayoutManager(this, span())
        rvResult.itemAnimator = null
        rvResult.setHasFixedSize(false)

        val a = DramaAdapter(items, api) { d -> openDrama(d) }
        a.onNearEnd = { if (page < pageCount && page < MAX_PAGES && !loading) load(page + 1) }
        adapter = a
        rvResult.adapter = a

        if (keyword.isEmpty()) {
            tvHint.visibility = View.VISIBLE
            tvHint.text = "没有关键词，返回上一页重新搜一下"
        } else if (api.isEmpty()) {
            tvHint.visibility = View.VISIBLE
            tvHint.text = "还没有采集源，请先在采集源里添加"
        } else {
            tvHint.visibility = View.VISIBLE
            tvHint.text = "正在搜索…"
            load(1)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /** 列数跟主页一致：手机竖屏 3 列，电视 4~5 列 */
    private fun span(): Int {
        val w = resources.configuration.screenWidthDp
        if (UiMode.isPhoneNow(this)) {
            return when {
                w >= 900 -> 5
                w >= 600 -> 4
                else -> 3
            }
        }
        return when {
            w >= 1000 -> 6
            w >= 720 -> 5
            else -> 4
        }
    }

    private fun load(pg: Int) {
        if (loading || api.isEmpty()) return
        loading = true
        if (pg == 1) {
            items.clear()
            adapter?.notifyDataSetChanged()
            tvHint.visibility = View.VISIBLE
            tvHint.text = "正在搜索…"
        }
        val a = api
        val kw = keyword
        Thread {
            val r = try {
                Result.success(Api.list(a, pg, "", kw))
            } catch (e: Exception) {
                Result.failure(e)
            }
            runOnUiThread { if (!isFinishing) onLoaded(pg, r) }
        }.start()
    }

    private fun onLoaded(pg: Int, r: Result<Api.ListResult>) {
        loading = false
        val res = r.getOrNull()
        if (res == null) {
            val why = r.exceptionOrNull()?.message.orEmpty()
            if (isUnsupportedMsg(why)) {
                showHint("该站点不支持关键词搜索，换个采集源试试", clickable = false)
            } else {
                showHint("搜不出来：" + why.ifEmpty { "网络错误" } + "\n点这里再试一次", clickable = true)
            }
            return
        }
        page = res.page
        pageCount = res.pageCount
        // 本地按关键词校一遍：滤掉服务端宽松 / 忽略关键词带回的无关条目；跨页按 id 去重
        val exist = items.mapTo(HashSet()) { it.id }
        val fresh = res.items.filter { Api.matchesKeyword(it.name, keyword) && !exist.contains(it.id) }
        val start = items.size
        items.addAll(fresh)
        if (fresh.isNotEmpty()) consecutiveEmpty = 0 else consecutiveEmpty++
        total = items.size
        // 翻页只追加，不整表刷新：整表刷新会重建卡片，遥控器停在的那张焦点就丢了
        val ad = adapter
        if (ad != null && start > 0 && fresh.isNotEmpty()) ad.notifyItemRangeInserted(start, fresh.size)
        else ad?.notifyDataSetChanged()
        tvCount.text = if (items.isEmpty()) "" else "共 " + total + " 部"

        // 第一页就识别关键词被源站忽略：回了一堆条目却没有一条命中，直接提示不支持搜索，不再往后翻
        if (pg == 1 && Api.searchIgnoredByServer(res.items.size, fresh.size)) {
            showHint("该站点不支持关键词搜索，换个采集源试试", clickable = false)
            return
        }
        // 第一页服务端本来就空：库里确实没有，不必再翻第二页
        if (pg == 1 && res.items.isEmpty()) {
            showHint("没搜到「" + keyword + "」，换个词试试，或去设置换一个采集源", clickable = false)
            return
        }

        // 连续几页都滤不到匹配就停止：不支持搜索的源只会一直回首页列表，不能把几千页翻一遍
        val canMore = pg < pageCount && pg < MAX_PAGES && consecutiveEmpty < MAX_EMPTY_PAGES
        when {
            items.isNotEmpty() -> {
                tvHint.visibility = View.GONE
                if (pg == 1) rvResult.post { rvResult.requestFocus() }
            }
            canMore -> load(pg + 1)
            else -> showHint("没搜到「" + keyword + "」，换个词试试，或去设置换一个采集源", clickable = false)
        }
    }

    /** 接口明确声明禁搜 / 不支持搜索（含英文 forbids keyword search） */
    private fun isUnsupportedMsg(m: String): Boolean =
        m.contains("不支持") || m.contains("禁止搜索") || m.contains("forbids", true)

    private fun showHint(text: String, clickable: Boolean) {
        tvHint.visibility = View.VISIBLE
        tvHint.text = text
        tvHint.isClickable = clickable
        if (clickable) {
            tvHint.setOnClickListener {
                itemCountReset()
                load(1)
            }
        } else {
            tvHint.setOnClickListener(null)
        }
    }

    private fun itemCountReset() {
        page = 1
        pageCount = 1
        consecutiveEmpty = 0
    }

    private fun openDrama(d: Api.Drama) {
        DetailCache.put(d.id, d.lines)
        val i = Intent(this, EpisodesActivity::class.java)
        i.putExtra("api", api)
        i.putExtra("ids", d.id)
        i.putExtra("title", d.name)
        i.putExtra("pic", d.pic)
        startActivity(i)
    }
}
