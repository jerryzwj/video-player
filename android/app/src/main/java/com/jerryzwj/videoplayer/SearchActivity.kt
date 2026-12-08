package com.jerryzwj.videoplayer

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * 搜索页。两种输入方式：
 *  1. 设备有输入法（电视盒子 / 手机）→ 直接聚焦输入框，遥控器操作系统输入法，能输中文；
 *  2. 设备没有输入法 → 页面自己铺一套字母 / 数字键盘，遥控器方向键选键、确定键输入。
 *     注意：接口实测只认中文和英文 / 数字，拼音（如 nianqing）返回 0 条，
 *     所以纯字母键盘只能搜英文片名和数字，中文片名还是得有输入法。
 */
class SearchActivity : ThemedActivity() {

    private lateinit var edit: EditText
    private lateinit var tvHint: TextView
    private lateinit var rvKeys: RecyclerView
    private lateinit var rvRecent: RecyclerView
    private lateinit var tvRecentTitle: TextView
    private lateinit var store: TvStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyOrientation()
        applyImmersive()
        setContentView(R.layout.activity_search)
        applyPhonePadding()
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        store = TvStore(this)

        edit = findViewById(R.id.editSearch)
        tvHint = findViewById(R.id.tvHint)
        rvKeys = findViewById(R.id.rvKeys)
        rvRecent = findViewById(R.id.rvRecent)
        tvRecentTitle = findViewById(R.id.tvRecentTitle)

        edit.setText(intent.getStringExtra("keyword").orEmpty())
        edit.setSelection(edit.text.length)

        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val hasIme = try {
            imm.enabledInputMethodList.isNotEmpty()
        } catch (e: Exception) {
            false
        }

        findViewById<TextView>(R.id.btnGo).setOnClickListener { submit(null) }
        findViewById<TextView>(R.id.btnClear).setOnClickListener {
            edit.setText("")
            tvHint.text = ""
        }
        edit.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                submit(null)
                true
            } else {
                false
            }
        }

        if (hasIme) {
            tvHint.text = if (UiMode.isPhoneNow(this)) {
                "直接输入关键词，输完按键盘上的搜索键"
            } else {
                "用遥控器操作输入法，输完按「搜索」或键盘上的搜索键"
            }
            edit.requestFocus()
            edit.post { imm.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT) }
        } else {
            tvHint.text = "这台设备没有输入法，用下面的字母键盘；只能搜英文 / 数字片名"
            buildKeys()
        }

        buildRecent()
    }

    private fun buildRecent() {
        val list = store.recentSearch()
        if (list.isEmpty()) {
            tvRecentTitle.visibility = View.GONE
            rvRecent.visibility = View.GONE
            return
        }
        tvRecentTitle.visibility = View.VISIBLE
        rvRecent.visibility = View.VISIBLE
        rvRecent.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        rvRecent.adapter = object : RecyclerView.Adapter<KeyVH>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): KeyVH =
                KeyVH(layoutInflater.inflate(R.layout.item_key, parent, false))

            override fun getItemCount(): Int = list.size

            override fun onBindViewHolder(holder: KeyVH, position: Int) {
                val kw = list[position]
                holder.tv.text = kw
                holder.tv.layoutParams = holder.tv.layoutParams.apply {
                    width = ViewGroup.LayoutParams.WRAP_CONTENT
                }
                holder.tv.setPadding(dp(18), 0, dp(18), 0)
                holder.tv.setOnClickListener { submit(kw) }
            }
        }
    }

    private fun buildKeys() {
        val keys = ArrayList<String>()
        for (c in 'A'..'Z') keys.add(c.toString())
        for (c in '0'..'9') keys.add(c.toString())
        keys.add("⌫")
        keys.add("清空")
        keys.add("搜索")

        rvKeys.visibility = View.VISIBLE
        rvKeys.layoutManager = GridLayoutManager(this, 8)
        rvKeys.itemAnimator = null
        rvKeys.adapter = object : RecyclerView.Adapter<KeyVH>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): KeyVH =
                KeyVH(layoutInflater.inflate(R.layout.item_key, parent, false))

            override fun getItemCount(): Int = keys.size

            override fun onBindViewHolder(holder: KeyVH, position: Int) {
                val k = keys[position]
                holder.tv.text = k
                holder.tv.setOnClickListener { onKey(k) }
            }
        }
        tvHint.nextFocusDownId = R.id.rvKeys
        rvKeys.post {
            rvKeys.requestFocus()
            rvKeys.getChildAt(0)?.requestFocus()
        }
    }

    private fun onKey(k: String) {
        when (k) {
            "⌫" -> {
                val t = edit.text.toString()
                if (t.isNotEmpty()) edit.setText(t.substring(0, t.length - 1))
                edit.setSelection(edit.text.length)
            }
            "清空" -> edit.setText("")
            "搜索" -> submit(null)
            else -> {
                edit.append(k)
                edit.setSelection(edit.text.length)
            }
        }
    }

    private fun submit(kwArg: String?) {
        val kw = (kwArg ?: edit.text.toString()).trim()
        if (kw.isEmpty()) {
            tvHint.text = "先输一个关键词再搜"
            return
        }
        store.addRecentSearch(kw)
        // 结果单独开一页（二级页面），不再把主页列表换成搜索结果
        val i = Intent(this, SearchResultActivity::class.java)
        i.putExtra("api", intent.getStringExtra("api").orEmpty())
        i.putExtra("keyword", kw)
        startActivity(i)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private class KeyVH(v: View) : RecyclerView.ViewHolder(v) {
        val tv: TextView = v as TextView
    }
}
