package com.jerryzwj.videoplayer

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.PlayerView
import androidx.media3.ui.TimeBar
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * 选集页：播放列表一般已由列表页解析好放在内存缓存里，直接铺出来；
 * 缓存没命中（比如进程被回收）才回退到再请求一次 ac=detail。
 *
 * 点一集弹「播放 / 下载」：播放不跳浏览器、不跳第三方 App；下载直接进队列，
 * 队列可以随时追加，正在下的不受影响，进度去「下载」页看。
 */
class EpisodesActivity : ThemedActivity() {

    private lateinit var tvTitle: TextView
    private lateinit var tvTip: TextView
    private lateinit var layLines: LinearLayout
    private lateinit var rvEpisodes: RecyclerView
    private lateinit var btnQueue: TextView
    private lateinit var ivCover: android.widget.ImageView
    private lateinit var tvMeta: TextView
    private lateinit var tvActors: TextView
    private lateinit var tvIntro: TextView

    /** 简介全文与展开状态：默认两行，点一下看全 */
    private var introFull = ""
    private var introExpanded = false

    /** 选集是否来自缓存（缓存只有线路、没有简介，所以详情请求照旧要发） */
    private var fromCache = false

    private var api = ""
    private var ids = ""
    private var title = ""
    private var pic = ""
    private var lines: List<Api.Line> = emptyList()
    private lateinit var btnFav: TextView
    private lateinit var shelf: Shelf

    private var pendingName = ""
    private var pendingUrl = ""
    private var epDlg: AlertDialog? = null

    /** 当前这条线路的集数：播放页要整份带走，才能上下集和自动连播 */
    private var curEps: List<Api.Episode> = emptyList()

    /** 从历史记录点进来时想直接播的那一集：解析完线路就自动跳过去，只跳一次 */
    private var resumeEp = ""

    /** 历史里存的直链：详情解析不出来时用它直接开播，别让用户干瞪眼 */
    private var fallbackUrl = ""

    // —— 内嵌播放器 ——
    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var pbLoad2: ProgressBar
    private lateinit var tvError2: TextView
    private lateinit var layCtl2: LinearLayout
    private lateinit var btnPlay2: TextView
    private lateinit var btnFull: TextView
    private lateinit var btnSpeed2: TextView
    private lateinit var timeBar2: DefaultTimeBar
    private lateinit var tvTime2: TextView

    /** 投屏：内嵌和全屏各有一颗按钮，共用一份会话 */
    private lateinit var btnCast: TextView
    private lateinit var fullBtnCast: TextView
    private lateinit var cast: CastHelper

    // —— 同页全屏覆盖层（复用同一个 ExoPlayer，不新开页面、不重新拉流） ——
    private lateinit var fullPlayerView: PlayerView
    private lateinit var fullOverlay: FrameLayout
    private lateinit var fullPbLoad: ProgressBar
    private lateinit var fullTvError: TextView
    private lateinit var fullLayCtl: LinearLayout
    private lateinit var fullBtnPlay: TextView
    private lateinit var fullBtnSpeed: TextView
    private lateinit var fullTimeBar: DefaultTimeBar
    private lateinit var fullTvTime: TextView
    private lateinit var fullBtnExit: TextView
    private lateinit var fullHud: TextView
    private var isFullscreen = false

    // —— 全屏手势：长按 3 倍速、左右滑动快退快进 ——
    private var touchX0 = 0f
    private var touchY0 = 0f
    private var touchBase = 0L
    private var dragging = false
    private var boosting = false
    private var seekPreview = 0L
    private var longPressRun: Runnable? = null
    private var hudRun: Runnable? = null
    private var tipRun: Runnable? = null

    /** 当前内嵌播放的集索引，-1 表示没在播 */
    private var curPlayIdx = -1

    /** 本机偏好：倍速 / 缓冲档位 */
    private lateinit var store: TvStore

    /** 用户选的常速倍速，长按 3 倍速只是临时加速 */
    private var userSpeed = 1f
    /** 整条线路是否已经自动起播过一次，避免缓存铺一遍、详情回来又起播一遍 */
    private var autoPlayed = false
    private var pendingSeek = 0L
    private var wasPlaying = false
    private var scrubbing2 = false
    private var lastSaveAt = 0L

    /** 控制条自动隐藏：内嵌与全屏各一套定时 */
    private var inlineHide: Runnable? = null
    private var fullHide: Runnable? = null

    private val ui = Handler(Looper.getMainLooper())

    private val tick2 = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            refreshCtl2()
            if (::cast.isInitialized) cast.poll()
            val now = SystemClock.elapsedRealtime()
            if (now - lastSaveAt >= 5000L) {
                lastSaveAt = now
                saveProgress2()
            }
            ui.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyOrientation()
        applyImmersive()
        setContentView(
            if (UiMode.isPhoneNow(this)) R.layout.activity_episodes else R.layout.activity_episodes_tv
        )

        val svRoot = findViewById<androidx.core.widget.NestedScrollView>(R.id.svRoot)
        val layContent = findViewById<LinearLayout>(R.id.layContent)
        // 播放器贴边铺满；只有下方信息区留左右边距，手机模式收窄
        if (UiMode.isPhoneNow(this)) {
            val h = dp(14)
            layContent.setPadding(h, 0, h, 0)
        }
        // 进页先回到顶部播放器，别让选集网格把页面顶下去（TV 分栏布局没有滚动容器）
        svRoot?.post { svRoot.scrollTo(0, 0) }

        tvTitle = findViewById(R.id.tvTitle)
        tvTip = findViewById(R.id.tvTip)
        layLines = findViewById(R.id.layLines)
        rvEpisodes = findViewById(R.id.rvEpisodes)
        btnQueue = findViewById(R.id.btnDown)
        rvEpisodes.layoutManager = GridLayoutManager(this, epsSpan())
        rvEpisodes.itemAnimator = null
        ivCover = findViewById(R.id.ivCover)
        tvMeta = findViewById(R.id.tvMeta)
        tvActors = findViewById(R.id.tvActors)
        tvIntro = findViewById(R.id.tvIntro)
        // 分栏大屏的信息区是独立滚动的，展开全文后把它滚到可视位置；手机上外层本身就是 NestedScrollView
        val svInfo = findViewById<android.widget.ScrollView>(R.id.svInfo)
        tvIntro.setOnClickListener {
            if (introFull.isEmpty()) return@setOnClickListener
            introExpanded = !introExpanded
            if (introExpanded) {
                tvIntro.maxLines = 1000
                tvIntro.ellipsize = null
            } else {
                tvIntro.maxLines = introCollapsedLines()
                tvIntro.ellipsize = TextUtils.TruncateAt.END
            }
            // 展开后只滚动「刚好够看到简介末尾」的量，别把标题、封面顶出屏幕
            svInfo?.post {
                val overflow = tvIntro.bottom + dp(8) - svInfo.height
                if (overflow > 0) {
                    svInfo.smoothScrollTo(0, svInfo.scrollY + overflow)
                } else if (!introExpanded) {
                    svInfo.smoothScrollTo(0, 0)
                }
            }
        }

        api = intent.getStringExtra("api").orEmpty()
        ids = intent.getStringExtra("ids").orEmpty()
        pic = intent.getStringExtra("pic").orEmpty()
        title = intent.getStringExtra("title").orEmpty()
        resumeEp = intent.getStringExtra("resumeEp").orEmpty()
        fallbackUrl = intent.getStringExtra("url").orEmpty()
        tvTitle.text = title

        // TV 横屏分栏左栏较窄，封面与标题按大屏分栏尺寸；手机上收窄，字号小一点好放两行
        if (UiMode.isPhoneNow(this)) {
            ivCover.layoutParams = ivCover.layoutParams.apply { width = dp(82); height = dp(112) }
            tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
        } else {
            ivCover.layoutParams = ivCover.layoutParams.apply { width = dp(72); height = dp(100) }
            tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            fitPlayerHeight()
        }
        if (pic.isNotEmpty()) {
            // 封面走同一套内存 + 磁盘缓存，回来不再重新下载
            ImageCache.load(Api.absolute(pic, api), Api.baseOf(api), ivCover)
        } else {
            ivCover.visibility = android.view.View.GONE
        }

        shelf = Shelf(this)
        store = TvStore(this)
        userSpeed = store.playSpeed
        // 手机版布局才有这个按钮（TV 版用遥控器返回键）
        findViewById<android.widget.TextView?>(R.id.btnBack)?.setOnClickListener { finish() }
        btnFav = findViewById(R.id.btnFav)
        renderFav()
        btnFav.setOnClickListener {
            if (ids.isEmpty()) return@setOnClickListener
            val now = shelf.toggleFav(FavItem(ids, title, pic, api))
            renderFav()
            tvTip.text = if (now) "已收藏「$title」" else "已取消收藏"
        }
        btnFav.nextFocusDownId = R.id.rvEpisodes
        rvEpisodes.nextFocusUpId = R.id.btnFav
        if (!UiMode.isPhoneNow(this)) {
            // TV 分栏：左右方向在左栏操作按钮与右栏选集网格之间切换
            btnFav.nextFocusRightId = R.id.rvEpisodes
            rvEpisodes.nextFocusLeftId = R.id.btnFav
        }

        btnQueue.setOnClickListener { openQueue() }

        // —— 内嵌播放器控件 ——
        playerView = findViewById(R.id.playerView)
        pbLoad2 = findViewById(R.id.pbLoad2)
        tvError2 = findViewById(R.id.tvError2)
        layCtl2 = findViewById(R.id.layCtl2)
        btnPlay2 = findViewById(R.id.btnPlay2)
        btnFull = findViewById(R.id.btnFull)
        btnSpeed2 = findViewById(R.id.btnSpeed2)
        timeBar2 = findViewById(R.id.timeBar2)
        tvTime2 = findViewById(R.id.tvTime2)

        playerView.setUseController(false)
        playerView.setOnClickListener { toggleInlineCtl() }
        timeBar2.setKeyTimeIncrement(10_000L)
        timeBar2.addListener(object : TimeBar.OnScrubListener {
            override fun onScrubStart(timeBar: TimeBar, position: Long) { scrubbing2 = true; showInlineCtl(false) }
            override fun onScrubMove(timeBar: TimeBar, position: Long) {
                tvTime2.text = fmt(position) + "/" + fmt(player?.duration ?: 0)
            }
            override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) {
                scrubbing2 = false
                if (!canceled) {
                    if (cast.isActive) cast.seek(position) else player?.seekTo(position)
                }
                showInlineCtl()
            }
        })

        btnPlay2.setOnClickListener {
            if (cast.isActive) {
                cast.toggle()
                return@setOnClickListener
            }
            val p = player ?: return@setOnClickListener
            if (p.isPlaying) p.pause() else p.play()
        }
        btnFull.setOnClickListener { enterFullscreen() }
        btnSpeed2.setOnClickListener { showSpeed() }

        // —— 投屏：把当前这一集的直链交给电视，本机暂停 ——
        btnCast = findViewById(R.id.btnCast)
        cast = CastHelper(this, btnCast) {
            val ep = curEps.getOrNull(curPlayIdx)
            if (ep == null) null else (ep.url to (if (title.isEmpty()) ep.name else "$title · ${ep.name}"))
        }
        cast.onPauseLocal = { player?.pause() }
        cast.onResumeLocal = { at ->
            player?.seekTo(at)
            player?.play()
        }
        cast.onChange = { refreshCtl2() }
        cast.onFlash = { castNote(it) }
        btnCast.setOnClickListener { cast.click() }
        findViewById<TextView>(R.id.btnShare).setOnClickListener { shareCurrent() }

        // —— 全屏覆盖层控件（与内嵌共用同一播放器、同一进度状态） ——
        fullOverlay = findViewById(R.id.fullOverlay)
        fullPlayerView = findViewById(R.id.fullPlayerView)
        fullPbLoad = findViewById(R.id.fullPbLoad)
        fullTvError = findViewById(R.id.fullTvError)
        fullLayCtl = findViewById(R.id.fullLayCtl)
        fullBtnPlay = findViewById(R.id.fullBtnPlay)
        fullBtnSpeed = findViewById(R.id.fullBtnSpeed)
        fullTimeBar = findViewById(R.id.fullTimeBar)
        fullTvTime = findViewById(R.id.fullTvTime)
        fullBtnExit = findViewById(R.id.fullBtnExit)

        fullPlayerView.setUseController(false)
        fullTimeBar.setKeyTimeIncrement(10_000L)
        fullTimeBar.addListener(object : TimeBar.OnScrubListener {
            override fun onScrubStart(timeBar: TimeBar, position: Long) { scrubbing2 = true; showFullCtl(false) }
            override fun onScrubMove(timeBar: TimeBar, position: Long) {
                fullTvTime.text = fmt(position) + "/" + fmt(player?.duration ?: 0)
            }
            override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) {
                scrubbing2 = false
                if (!canceled) {
                    if (cast.isActive) cast.seek(position) else player?.seekTo(position)
                }
                showFullCtl()
            }
        })

        fullBtnPlay.setOnClickListener {
            if (cast.isActive) {
                cast.toggle()
                return@setOnClickListener
            }
            val p = player ?: return@setOnClickListener
            if (p.isPlaying) p.pause() else p.play()
        }
        fullBtnExit.setOnClickListener { exitFullscreen() }
        fullBtnSpeed.setOnClickListener { showSpeed() }
        fullBtnCast = findViewById(R.id.fullBtnCast)
        fullBtnCast.setOnClickListener { cast.click() }
        fullHud = findViewById(R.id.fullHud)
        fullPlayerView.setOnTouchListener { _, ev -> onFullTouch(ev) }

        // 全屏层的焦点圈：控制条按钮 ↔ 右上角投屏，别让方向键把焦点带到被盖住的那一层去
        fullBtnPlay.nextFocusUpId = R.id.fullBtnCast
        fullBtnSpeed.nextFocusUpId = R.id.fullBtnCast
        fullBtnExit.nextFocusUpId = R.id.fullBtnCast
        fullBtnCast.nextFocusDownId = R.id.fullBtnPlay

        // 电视上进度条要能被遥控器选中（左右键微调进度），同时内嵌控制条也要常驻
        if (tvUi()) {
            // 触摸模式下 requestFocus 会被系统拒掉（电视盒子接了鼠标 / 调试时点过屏就会进这个模式），
            // 全屏后要焦点就等于白要，遥控器一点反应都没有，所以这里的按钮都允许触摸模式拿焦点
            listOf(
                btnCast, btnPlay2, btnSpeed2, btnFull, btnFav, btnQueue,
                fullBtnPlay, fullBtnSpeed, fullBtnExit, fullBtnCast
            ).forEach { it.isFocusableInTouchMode = true }
            bindTvSeek(timeBar2)
            bindTvSeek(fullTimeBar)
            showInlineCtl()
        }

        // 播放器按 16:9 折算高度，避免竖屏被压扁
        findViewById<View>(R.id.playerBox).post {
            val box = findViewById<View>(R.id.playerBox)
            val w = box.width
            if (w > 0) box.layoutParams = box.layoutParams.apply { height = w * 9 / 16 }
        }

        buildPlayer()

        // TV 遥控器进页焦点直接落在选集网格，左右键可回到左栏操作按钮
        if (!UiMode.isPhoneNow(this)) {
            rvEpisodes.post { if (!isFinishing) rvEpisodes.requestFocus() }
        }

        // 选集快、简介慢：缓存命中就先铺选集，简介照旧后台补一次，不影响点播
        val cached = DetailCache.get(ids)
        if (cached != null && cached.isNotEmpty()) {
            fromCache = true
            lines = cached
            renderLines()
            showLine(0)
        } else {
            tvTip.text = "正在解析播放地址…"
        }
        Thread {
            val r = try {
                Result.success(Api.detail(api, ids))
            } catch (e: Exception) {
                Result.failure(e)
            }
            runOnUiThread { if (!isFinishing) onDetail(r) }
        }.start()
    }

    // —— 控制条显隐：播放后自动隐藏，点画面唤出；暂停时常驻 ——

    private fun showInlineCtl(autoHide: Boolean = true) {
        layCtl2.visibility = View.VISIBLE
        inlineHide?.let { ui.removeCallbacks(it) }
        // TV：控制条常驻。遥控器焦点就在这几个按钮上，一自动收起焦点跟着 gone，之后整屏按不动
        if (autoHide && !tvUi() && player?.isPlaying == true) {
            inlineHide = Runnable { if (!isFinishing) layCtl2.visibility = View.GONE }
            ui.postDelayed(inlineHide!!, 3500L)
        }
    }

    private fun toggleInlineCtl() {
        if (layCtl2.visibility == View.VISIBLE) {
            layCtl2.visibility = View.GONE
            inlineHide?.let { ui.removeCallbacks(it) }
        } else showInlineCtl()
    }

    private fun showFullCtl(autoHide: Boolean = true) {
        fullLayCtl.visibility = View.VISIBLE
        fullHide?.let { ui.removeCallbacks(it) }
        if (autoHide && !tvUi() && player?.isPlaying == true) {
            fullHide = Runnable { if (!isFinishing) fullLayCtl.visibility = View.GONE }
            ui.postDelayed(fullHide!!, 3500L)
        }
    }

    /** 当前是不是电视 / 投影那套界面（遥控器、不能触屏） */
    private fun tvUi(): Boolean = !UiMode.isPhoneNow(this)

    /**
     * 遥控器操作播放：左右键 10 秒一档快退快进（按住连发变 30 秒一档）、OK 暂停 / 播放。
     *
     * 进度条本身是个普通 View，默认不可聚焦也没处理方向键，不接这一层的话电视上根本没法调进度。
     */
    private fun bindTvSeek(bar: DefaultTimeBar) {
        bar.isFocusable = true
        bar.isFocusableInTouchMode = true
        bar.setBackgroundResource(R.drawable.bg_timebar_focus)
        bar.setOnKeyListener { _, code, ev ->
            if (ev.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            val step = if (ev.repeatCount > 2) 30_000L else 10_000L
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    seekBy(-step)
                    true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    seekBy(step)
                    true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    togglePlay()
                    true
                }
                else -> false
            }
        }
    }

    /** 快退快进；投屏中发的是电视那边的 seek */
    private fun seekBy(delta: Long) {
        val word = if (delta > 0) "快进 → " else "快退 → "
        if (cast.isActive) {
            val upTo = if (cast.durationMs > 0) cast.durationMs else Long.MAX_VALUE
            val to = (cast.positionMs + delta).coerceIn(0L, upTo)
            cast.seek(to)
            hud(word + fmt(to))
            return
        }
        val p = player ?: return
        val dur = p.duration
        val upTo = if (dur > 0) dur else Long.MAX_VALUE
        val to = (p.currentPosition + delta).coerceIn(0L, upTo)
        p.seekTo(to)
        refreshCtl2()
        hud(word + fmt(to))
    }

    /** 播放 / 暂停；投屏中发给电视。返回操作后是否在播 */
    private fun togglePlay() {
        if (cast.isActive) {
            cast.toggle()
            return
        }
        val p = player ?: return
        if (p.isPlaying) p.pause() else p.play()
        refreshCtl2()
    }

    /** 快进快退的提示：全屏走浮层，内嵌落在剧名下面那一行，1.8 秒后回到原提示 */
    private fun hud(msg: String) {
        if (isFullscreen) {
            showFullHud(msg)
            return
        }
        tvTip.text = msg
        tipRun?.let { ui.removeCallbacks(it) }
        val r = Runnable {
            if (isFinishing || isDestroyed) return@Runnable
            tvTip.text = if (cast.isActive) {
                "已投到「" + cast.devName + "」"
            } else {
                "共 " + curEps.size + " 集 · 点一集选择播放或下载"
            }
        }
        tipRun = r
        ui.postDelayed(r, 1800L)
    }

    private fun toggleFullCtl() {
        if (fullLayCtl.visibility == View.VISIBLE) {
            fullLayCtl.visibility = View.GONE
            fullHide?.let { ui.removeCallbacks(it) }
        } else showFullCtl()
    }

    /** 全屏手势：长按 0.5s 三倍速；左右滑动快退快进；轻点切换控制条 */
    private fun onFullTouch(ev: MotionEvent): Boolean {
        val p = player
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (p == null) return false
                touchX0 = ev.x
                touchY0 = ev.y
                touchBase = p.currentPosition
                dragging = false
                val r = Runnable {
                    if (!isFinishing && !isDestroyed && !dragging && !boosting && p.isPlaying) {
                        boosting = true
                        p.setPlaybackSpeed(SPEED_BOOST)
                        showFullHud("3 倍速播放中 · 松手回到 " + Playback.speedLabel(userSpeed))
                    }
                }
                longPressRun = r
                ui.postDelayed(r, 500)
            }

            MotionEvent.ACTION_MOVE -> {
                if (p == null) return false
                val dx = ev.x - touchX0
                val dy = ev.y - touchY0
                if (Math.abs(dx) > dp(20) && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                    longPressRun?.let { ui.removeCallbacks(it) }
                    longPressRun = null
                    if (boosting) {
                        boosting = false
                        p.setPlaybackSpeed(userSpeed)
                    }
                    dragging = true
                    val dur = if (p.duration > 0) p.duration else 0L
                    val w = fullPlayerView.width.takeIf { it > 0 } ?: 1
                    val shift = (dx / w) * SPAN_MS
                    val upTo = if (dur > 0) dur else Long.MAX_VALUE
                    seekPreview = (touchBase + shift.toLong()).coerceIn(0L, upTo)
                    val arrow = if (shift >= 0) "快进 " else "快退 "
                    showFullHud(arrow + fmt(Math.abs(shift.toLong())) + "  →  " + fmt(seekPreview), autoHide = false)
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                longPressRun?.let { ui.removeCallbacks(it) }
                longPressRun = null
                if (p != null) {
                    if (boosting) {
                        boosting = false
                        p.setPlaybackSpeed(userSpeed)
                        showFullHud("已回到 " + Playback.speedLabel(userSpeed))
                    } else if (dragging) {
                        p.seekTo(seekPreview)
                        showFullHud("已跳到 " + fmt(seekPreview))
                        refreshCtl2()
                    } else if (ev.actionMasked == MotionEvent.ACTION_UP) {
                        toggleFullCtl()
                    }
                }
                dragging = false
            }
        }
        return true
    }

    /** 手势浮动提示，autoHide=false 时由后续手势覆盖或松手时收起 */
    private fun showFullHud(msg: String, autoHide: Boolean = true) {
        hudRun?.let { ui.removeCallbacks(it) }
        fullHud.text = msg
        fullHud.visibility = View.VISIBLE
        if (autoHide) {
            val r = Runnable { if (!isFinishing && !isDestroyed) fullHud.visibility = View.GONE }
            hudRun = r
            ui.postDelayed(r, 1400)
        }
    }

    // —— 内嵌播放器：构建 / 刷新 / 存进度 ——

    private fun buildPlayer() {
        player?.release()
        // 统一走 Playback：缓冲档位与本地文件播放都在这层
        val p = Playback.build(this, store.bufferMode)
        player = p
        playerView.player = p
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                pbLoad2.visibility = View.GONE
                fullPbLoad.visibility = View.GONE
                tvError2.text = "播放失败：" + error.errorCodeName
                tvError2.visibility = View.VISIBLE
                fullTvError.text = tvError2.text
                fullTvError.visibility = View.VISIBLE
            }

            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_BUFFERING -> {
                        pbLoad2.visibility = View.VISIBLE
                        fullPbLoad.visibility = View.VISIBLE
                    }
                    Player.STATE_READY -> {
                        pbLoad2.visibility = View.GONE
                        fullPbLoad.visibility = View.GONE
                        tvError2.visibility = View.GONE
                        fullTvError.visibility = View.GONE
                        if (pendingSeek > 0) {
                            val at = pendingSeek
                            pendingSeek = 0
                            p.seekTo(at)
                        }
                    }
                    Player.STATE_ENDED -> {
                        pbLoad2.visibility = View.GONE
                        fullPbLoad.visibility = View.GONE
                        // 一集放完自动接下一集
                        if (curPlayIdx + 1 < curEps.size) playEp(curPlayIdx + 1)
                    }
                    else -> {
                        pbLoad2.visibility = View.GONE
                        fullPbLoad.visibility = View.GONE
                    }
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width <= 0 || videoSize.height <= 0) return
                // 只在全屏时按视频方向转屏；内嵌详情页保持原方向，不打乱滚动布局
                if (!isFullscreen || !UiMode.isPhoneNow(this@EpisodesActivity)) return
                val portrait = videoSize.height > videoSize.width
                requestedOrientation = if (portrait) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                refreshCtl2()
                if (isPlaying) {
                    if (isFullscreen) showFullCtl() else showInlineCtl()
                } else {
                    if (isFullscreen) showFullCtl(autoHide = false) else showInlineCtl(autoHide = false)
                }
            }
        })
    }

    private fun refreshCtl2() {
        if (cast.isActive) {
            // 投屏中：两颗控制条都显示电视那边的时间与播放状态
            val dur = cast.durationMs
            if (dur > 0) {
                timeBar2.setDuration(dur)
                fullTimeBar.setDuration(dur)
                if (!scrubbing2) {
                    val pos = cast.positionMs.coerceAtMost(dur)
                    timeBar2.setPosition(pos)
                    fullTimeBar.setPosition(pos)
                    val t = fmt(cast.positionMs) + "/" + fmt(dur)
                    tvTime2.text = t
                    fullTvTime.text = t
                }
            } else {
                tvTime2.text = "--:--/--:--"
                fullTvTime.text = "--:--/--:--"
            }
            timeBar2.setBufferedPosition(0L)
            fullTimeBar.setBufferedPosition(0L)
            val castText = if (cast.playing) "暂停" else "播放"
            btnPlay2.text = castText
            fullBtnPlay.text = castText
            val speedText0 = Playback.speedLabel(userSpeed)
            btnSpeed2.text = speedText0
            fullBtnSpeed.text = speedText0
            return
        }
        val p = player ?: return
        val dur = p.duration
        if (dur > 0) {
            timeBar2.setDuration(dur)
            fullTimeBar.setDuration(dur)
            if (!scrubbing2) {
                val pos = p.currentPosition.coerceAtMost(dur)
                timeBar2.setPosition(pos)
                fullTimeBar.setPosition(pos)
                val t = fmt(p.currentPosition) + "/" + fmt(dur)
                tvTime2.text = t
                fullTvTime.text = t
            }
            timeBar2.setBufferedPosition(p.bufferedPosition)
            fullTimeBar.setBufferedPosition(p.bufferedPosition)
        } else {
            tvTime2.text = "--:--/--:--"
            fullTvTime.text = "--:--/--:--"
        }
        val playText = if (p.isPlaying) "暂停" else "播放"
        btnPlay2.text = playText
        fullBtnPlay.text = playText
        val speedText = Playback.speedLabel(userSpeed)
        btnSpeed2.text = speedText
        fullBtnSpeed.text = speedText
        syncKeepAwake()
    }

    /** 用户选的常速倍速落到播放器；长按 3 倍速时不覆盖 */
    private fun applyUserSpeed() {
        if (boosting) return
        player?.setPlaybackSpeed(userSpeed)
        if (::btnSpeed2.isInitialized) btnSpeed2.text = Playback.speedLabel(userSpeed)
        if (::fullBtnSpeed.isInitialized) fullBtnSpeed.text = Playback.speedLabel(userSpeed)
    }

    /** 倍速选择：选完存本机，换集 / 下次打开都沿用 */
    private fun showSpeed() {
        val idx = Playback.SPEEDS.indexOfFirst { it == userSpeed }.coerceAtLeast(0)
        Dialogs.list(
            this,
            "播放倍速（当前 " + Playback.speedLabel(userSpeed) + "）",
            Playback.SPEEDS.map { Playback.speedLabel(it) },
            idx,
            "取消",
            onPick = { i ->
                userSpeed = Playback.SPEEDS[i]
                store.playSpeed = userSpeed
                boosting = false
                applyUserSpeed()
                tvTip.text = "倍速已切到 " + Playback.speedLabel(userSpeed)
            }
        )
    }

    /** 播放中（含缓冲）保持常亮，暂停 / 播完 / 退出就交回系统息屏 */
    private fun syncKeepAwake() {
        val p = player
        val on = p != null && p.playWhenReady && p.playbackState != Player.STATE_IDLE &&
            p.playbackState != Player.STATE_ENDED
        if (on) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun saveProgress2() {
        try {
            val ep = curEps.getOrNull(curPlayIdx) ?: return
            // 投屏中播的是电视，进度以电视为准
            if (cast.isActive) {
                if (cast.positionMs > 0) {
                    shelf.saveProgress(ids, ep.name, ep.url, cast.positionMs, cast.durationMs)
                }
                return
            }
            val p = player ?: return
            val pos = p.currentPosition
            if (pos <= 0) return
            shelf.saveProgress(ids, ep.name, ep.url, pos, if (p.duration > 0) p.duration else 0L)
        } catch (e: Exception) {
            // 存进度失败不影响播放
        }
    }

    /** 投屏相关的提示：内嵌时落在剧名下方的提示行，全屏时用浮层提示 */
    private fun castNote(msg: String) {
        tvTip.text = msg
        if (isFullscreen) {
            fullHud.text = msg
            fullHud.visibility = View.VISIBLE
            ui.postDelayed({
                if (!isFinishing && !isDestroyed) fullHud.visibility = View.GONE
            }, 2200)
        }
    }

    /** 新的一集写进历史；同一集已有进度就带过去，别被新记录冲掉 */
    private fun addHistory(ep: Api.Episode) {
        try {
            val old = shelf.history().firstOrNull { it.ids == ids && it.ep == ep.name }
            shelf.addHistory(
                HistoryItem(
                    title, ep.name, ep.url, api, ids, pic, System.currentTimeMillis(),
                    old?.posMs ?: 0L, old?.durMs ?: 0L
                )
            )
        } catch (e: Exception) {
            // 历史写失败不挡播放
        }
    }

    private fun fmt(ms: Long): String {
        if (ms <= 0) return "00:00"
        val total = ms / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s)
        else String.format("%02d:%02d", m, s)
    }

    override fun onResume() {
        super.onResume()
        ui.post(tick2)
        // 进后台前在播的，回来接着播；本来手动暂停的不强行拉起
        if (wasPlaying) player?.play()
    }

    override fun onPause() {
        super.onPause()
        saveProgress2()
        boosting = false
        player?.setPlaybackSpeed(userSpeed)
        longPressRun?.let { ui.removeCallbacks(it) }
        ui.removeCallbacks(tick2)
    }

    override fun onStop() {
        super.onStop()
        wasPlaying = player?.isPlaying == true
        player?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        // 退出详情页就把电视那边停掉，不然它会一直放着没人管
        if (::cast.isInitialized) cast.stopSilently()
        ui.removeCallbacks(tick2)
        inlineHide?.let { ui.removeCallbacks(it) }
        fullHide?.let { ui.removeCallbacks(it) }
        longPressRun?.let { ui.removeCallbacks(it) }
        hudRun?.let { ui.removeCallbacks(it) }
        fullPlayerView.player = null
        playerView.player = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        player?.release()
        player = null
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // 全屏时返回键先退出全屏，不直接离开详情页
        if (keyCode == KeyEvent.KEYCODE_BACK && isFullscreen) {
            exitFullscreen()
            return true
        }
        // 遥控器上的播放 / 快进 / 快退硬键：不管焦点在哪都直接作用于播放器
        when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> {
                togglePlay()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                seekBy(30_000L)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_REWIND -> {
                seekBy(-30_000L)
                return true
            }
        }
        // 全屏时控制条已经收起来了（自动隐藏 / 被收起）：遥控器按方向键或 OK 先把它叫回来，
        // 否则焦点所在控件是 GONE，方向键无处可去，看起来就是「遥控器完全失灵」
        if (isFullscreen && fullLayCtl.visibility != View.VISIBLE) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    showFullCtl(autoHide = false)
                    fullBtnPlay.requestFocus()
                    return true
                }
            }
        }
        // 内嵌控制条同理想法：TV 上常驻，万一被收起，按方向键也先唤回来
        if (!isFullscreen && tvUi() && layCtl2.visibility != View.VISIBLE) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    showInlineCtl(autoHide = false)
                    btnPlay2.requestFocus()
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    /** 剧情简介默认两行，点一下展开全文、再点收起 */
    private fun renderIntro(d: Api.DetailResult) {
        tvMeta.text = d.meta
        tvMeta.visibility = if (d.meta.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
        tvActors.text = if (d.actors.isEmpty()) "" else "主演 " + d.actors
        tvActors.visibility = if (d.actors.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
        introFull = d.intro
        if (d.intro.isEmpty()) {
            tvIntro.visibility = android.view.View.GONE
            return
        }
        introExpanded = false
        tvIntro.maxLines = introCollapsedLines()
        tvIntro.ellipsize = TextUtils.TruncateAt.END
        tvIntro.text = d.intro
        tvIntro.visibility = android.view.View.VISIBLE
    }

    /** 收起时的行数：分栏大屏给 3 行，手机竖屏 2 行；点开都变成全文，靠外层滚动看全 */
    private fun introCollapsedLines(): Int = if (UiMode.isPhoneNow(this)) 2 else 2

    private fun renderFav() {
        // 只留符号：标题区被海报挤得很窄，写字就被截成省略号
        val fav = ids.isNotEmpty() && shelf.isFav(ids)
        btnFav.text = if (fav) "★" else "☆"
        btnFav.contentDescription = if (fav) "已收藏" else "收藏"
        btnFav.visibility = if (ids.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
    }

    /**
     * 横屏分栏里播放框的高度：最多占左栏 62%，并且必须给信息区留出「封面到简介（收起两行）」的位置。
     *
     * 宽度保持铺满左栏：控制条（播放 / 进度 / 倍速 / 全屏）是按整栏宽度排的，
     * 把框收窄成 16:9 会让「全屏」被框边裁掉，所以只压高度、由 PlayerView 自己按 fit 居中留黑边。
     * 电视 16:9 屏幕上这个高度基本就是 16:9，横屏比例极端的手机（20:9）才会有左右黑边。
     *
     * 用 OnGlobalLayout 而不是一次性 post：分屏 / 旋转 / 换主题后系统会重新量一次，
     * 只在第一次量到的尺寸上算会把框按错误基准定死（曾算出 511×287 的怪尺寸）。
     * 尺寸没变化时直接返回，避免反复 requestLayout 死循环。
     */
    private fun fitPlayerHeight() {
        val left = findViewById<android.view.View>(R.id.layLeft) ?: return
        val box = findViewById<android.view.View>(R.id.playerBox) ?: return
        val content = findViewById<android.view.View>(R.id.layContent) ?: return
        val intro = findViewById<android.view.View>(R.id.tvIntro) ?: return
        left.viewTreeObserver.addOnGlobalLayoutListener {
            val colW = left.width
            val colH = left.height
            if (colW <= 0 || colH <= 0) return@addOnGlobalLayoutListener
            // 信息区至少要放得下「封面 / 标题 / 简介（收起两行）」
            val need = if (intro.visibility == android.view.View.VISIBLE && intro.top > 0) {
                intro.top + intro.height
            } else {
                content.height
            }
            val budget = colH - need - dp(10) - dp(20)
            val minH = dp(150)
            val cap = (colH * 0.62f).toInt()
            val h = budget.coerceAtLeast(minH).coerceAtMost(maxOf(cap, minH)).coerceAtLeast(dp(130))
            val lp = box.layoutParams
            if (lp.width == colW && lp.height == h) return@addOnGlobalLayoutListener
            lp.width = colW
            lp.height = h
            box.layoutParams = lp
        }
    }

    private fun epsSpan(): Int {
        val w = resources.configuration.screenWidthDp
        if (UiMode.isPhoneNow(this)) {
            // 手机竖屏一屏 4~5 颗，每颗 70dp 上下，手指点得准
            return if (w >= 600) 5 else 4
        }
        // TV 右栏只占约一半宽度，3 列便于遥控器上下左右选片
        return 3
    }

    private fun onDetail(r: Result<Api.DetailResult>) {
        val d = r.getOrNull()
        if (d != null) renderIntro(d)
        // 选集已经用缓存铺好了：这里只要简介，别重复铺一遍
        if (fromCache) return
        if (d == null || d.lines.isEmpty()) {
            // 详情拉不到但历史里留着直链：先把那一集播了，别让用户卡在这
            if (fallbackUrl.isNotEmpty() && resumeEp.isNotEmpty()) {
                curEps = listOf(Api.Episode(resumeEp, fallbackUrl))
                autoPlayed = true
                playEp(0)
                return
            }
            tvTip.text = "没有解析到可播放的地址：" +
                (r.exceptionOrNull()?.message ?: "这个源没返回播放列表")
            return
        }
        lines = d.lines
        renderLines()
        showLine(0)
    }

    private fun renderLines() {
        layLines.removeAllViews()
        if (lines.size <= 1) return
        for ((i, line) in lines.withIndex()) {
            val btn = TextView(this).apply {
                text = line.name
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                setTextColor(resources.getColorStateList(R.color.sel_button_text, theme))
                setBackgroundResource(R.drawable.sel_button)
                isFocusable = true
                isClickable = true
                setPadding(dp(20), dp(9), dp(20), dp(9))
                setOnClickListener { showLine(i) }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(14) }
            layLines.addView(btn, lp)
        }
    }

    private fun showLine(idx: Int) {
        val line = lines.getOrNull(idx) ?: return
        val eps = Api.playableOf(line)
        if (eps.isEmpty()) {
            tvTip.text = "「${line.name}」这条线路没有可用链接"
            return
        }
        tvTip.text = "共 " + eps.size + " 集 · 点一集选择播放或下载"
        curEps = eps
        rvEpisodes.adapter = EpisodeAdapter(eps) { ep -> askPlayOrDownload(ep) }

        // 进页自动起播：优先续播上次那一集，没有记录就播第一集；整条线路只自动起播一次
        val startIdx = if (resumeEp.isNotEmpty()) {
            val hit = eps.indexOfFirst { it.name == resumeEp }
            resumeEp = ""
            if (hit >= 0) hit else 0
        } else 0
        if (!autoPlayed) {
            autoPlayed = true
            rvEpisodes.post { if (!isFinishing) playEp(startIdx) }
        }
    }

    /** 点集数：弹两选一，播放 或 加入下载队列 */
    private fun askPlayOrDownload(ep: Api.Episode) {
        if (epDlg?.isShowing == true) return
        val dlg = Dialogs.list(
            this,
            if (title.isEmpty()) ep.name else title + " · " + ep.name,
            listOf("播放", "下载"),
            -1,
            "取消",
            maxWidthDp = 280,
            onPick = { which ->
                if (which == 0) {
                    val idx = curEps.indexOfFirst { it.url == ep.url }
                    if (idx >= 0) playEp(idx)
                } else {
                    queueDownload(ep)
                }
            }
        )
        epDlg = dlg
        dlg.setOnDismissListener { epDlg = null }
    }

    /** 在内嵌播放器里播第 idx 集 */
    private fun playEp(idx: Int) {
        val ep = curEps.getOrNull(idx) ?: return
        curPlayIdx = idx
        (rvEpisodes.adapter as? EpisodeAdapter)?.setCurrent(idx)
        // 投屏中换集：新地址推给电视，本机播放器不动
        if (cast.switchTo(ep.url, if (title.isEmpty()) ep.name else "$title · ${ep.name}")) {
            addHistory(ep)
            return
        }
        val p = player ?: return
        pendingSeek = try {
            shelf.progressOf(ids, ep.name)
        } catch (ex: Exception) {
            0L
        }
        tvError2.visibility = View.GONE
        boosting = false
        applyUserSpeed()
        p.setMediaItem(MediaItem.fromUri(ep.url))
        p.prepare()
        p.playWhenReady = true
        addHistory(ep)
    }

    /** 进入同页全屏：把当前播放器从内嵌框解绑、绑到覆盖层，缓冲 / 进度 / 播放状态全部保留，不重新拉流 */
    private fun enterFullscreen() {
        val p = player ?: return
        playerView.player = null
        fullPlayerView.player = p
        fullOverlay.visibility = View.VISIBLE
        isFullscreen = true
        applyImmersive(force = true)
        // TV：控制条必须常驻。焦点就在控制条里，一自动隐藏焦点就没了，遥控器之后完全按不动
        val tv = tvUi()
        showFullCtl()
        // 覆盖层刚从 GONE 变 VISIBLE，这一帧还没测量布局，立刻 requestFocus 会失败（焦点留在被盖住的内嵌框上），
        // 所以要等这一帧画完再要焦点
        fullOverlay.post {
            if (!isFullscreen || isFinishing || isDestroyed) return@post
            if (tv) {
                fullLayCtl.visibility = View.VISIBLE
                fullBtnPlay.requestFocus()
            }
        }
        refreshCtl2()
    }

    /** 退出全屏：把播放器绑回内嵌框 */
    private fun exitFullscreen() {
        val p = player
        fullPlayerView.player = null
        if (p != null) playerView.player = p
        fullOverlay.visibility = View.GONE
        isFullscreen = false
        fullHide?.let { ui.removeCallbacks(it) }
        longPressRun?.let { ui.removeCallbacks(it) }
        if (boosting) {
            boosting = false
            p?.setPlaybackSpeed(userSpeed)
        }
        applyOrientation()
        applyImmersive()
        showInlineCtl()
        // TV：焦点还给「全屏」按钮，不然遥控器停在已经 GONE 的覆盖层上
        if (!UiMode.isPhoneNow(this)) btnFull.post { btnFull.requestFocus() }
    }

    /** 分享当前集：系统转发标题 + 直链 */
    private fun shareCurrent() {
        val ep = curEps.getOrNull(curPlayIdx) ?: curEps.firstOrNull() ?: return
        val text = buildString {
            if (title.isNotEmpty()) append(title).append("\n")
            append(ep.name).append("\n").append(ep.url)
        }
        val i = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, text)
        try {
            startActivity(Intent.createChooser(i, "分享"))
        } catch (e: Exception) {
            tvTip.text = "没有可处理分享的应用"
        }
    }

    private fun queueDownload(ep: Api.Episode) {
        if (SafDir.uri(this) == null) {
            pendingName = ep.name
            pendingUrl = ep.url
            tvTip.text = "先选一个保存目录"
            pickDir()
            return
        }
        addToQueue(ep.name, ep.url)
    }

    private fun addToQueue(name: String, url: String) {
        TvDown.add(this, title, name, url)
        tvTip.text = "已加入下载队列：" + name + "（当前 " + TvDown.running() + " 个在跑，进度去「下载」页看）"
    }

    private fun openQueue() {
        startActivity(Intent(this, DownloadActivity::class.java))
    }

    private fun pickDir() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_DIR)
        } catch (e: Exception) {
            pendingName = ""
            pendingUrl = ""
            tvTip.text = "这台设备没有文件选择器，选不了目录"
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_DIR) return
        val u = data?.data
        if (resultCode == RESULT_OK && u != null) {
            SafDir.keepPermission(this, u)
            SafDir.save(this, u)
            tvTip.text = "保存到：" + SafDir.label(this)
            if (pendingUrl.isNotEmpty()) {
                val n = pendingName
                val url = pendingUrl
                pendingName = ""
                pendingUrl = ""
                addToQueue(n, url)
            }
        } else {
            pendingName = ""
            pendingUrl = ""
            tvTip.text = "没选目录，暂时不能下载"
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQ_DIR = 21
        /** 长按加速倍数 */
        private const val SPEED_BOOST = 3f
        /** 横向滑过整屏宽对应的时长：90 秒 */
        private const val SPAN_MS = 90_000f
    }
}
